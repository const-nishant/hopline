package app.hopline.core.mesh

import app.hopline.core.geo.GeoFix
import app.hopline.core.geo.SharedLocation
import java.nio.Buffer
import java.nio.BufferUnderflowException
import java.nio.ByteBuffer

/** A receiver's measured loss for one talker over the last report period. */
data class LossReport(val sender: Int, val lossPct: Int)

/** The two voice epochs a sender may use; [current] selects the active slot. */
data class EpochPair(val slot0: Long, val slot1: Long, val current: Int) {
    fun epoch(slot: Int): Long = if (slot == 0) slot0 else slot1
}

/** A byte string compared by content, so messages holding bytes keep value equality. */
class Bytes(val value: ByteArray) {
    val size: Int get() = value.size

    override fun equals(other: Any?): Boolean = other is Bytes && value.contentEquals(other.value)

    override fun hashCode(): Int = value.contentHashCode()

    override fun toString(): String = "Bytes(${value.size})"
}

/** The new group secret for one rider, sealed under the issuer→rider key-update key. */
data class KeyGrant(val recipient: Int, val sealed: Bytes)

/** Messages on the encrypted control plane. */
sealed interface ControlMessage {
    /** Flooded every few seconds by each rider; drives the rider list and epoch announcements. */
    data class Heartbeat(
        val epochs: EpochPair,
        val name: String,
        val batteryPct: Int,
        val lossReports: List<LossReport>,
        /** Sent as a tagged extension; phones before 0.4.0 skip it. */
        val location: SharedLocation? = null,
        /** This boot's P-256 public key, for private talk and key updates; phones before 0.6.0 skip it. */
        val publicKey: Bytes? = null,
    ) : ControlMessage

    /** Sent to one direct neighbour to measure round-trip time. */
    data class Ping(val token: Int) : ControlMessage

    /** Reply to [Ping], echoing its token. */
    data class Pong(val token: Int) : ControlMessage

    /** A one-tap group signal; [code] is a [app.hopline.core.session.GroupSignal] code. */
    data class Signal(val code: Int) : ControlMessage

    /**
     * A rider needs help ([active]) or has cancelled the call ([active] false). Repeated while
     * active, so riders who come into range later still hear it.
     */
    data class Sos(val active: Boolean, val location: SharedLocation?) : ControlMessage

    /**
     * The sender replaces the group key, which removes the riders in [removed]. Every other rider
     * the sender knows gets the new secret in a [KeyGrant]; [nonce] is shared by all grants, each
     * of which has its own key. Phones before 0.6.0 relay it without reading it.
     */
    data class KeyUpdate(val removed: List<Int>, val nonce: Bytes, val grants: List<KeyGrant>) : ControlMessage

    /** A type added by a newer version: relayed for other riders, otherwise ignored. */
    data class Unsupported(val type: Int) : ControlMessage
}

/**
 * The decrypted control payload: which boot of the sender produced it, its position in that boot's
 * monotonic counter, and the sender's wall-clock time. All three serve replay protection.
 */
data class ControlEnvelope(val bootId: Long, val counter: Long, val sentAtMs: Long, val message: ControlMessage)

/**
 * Binary encoding of [ControlEnvelope].
 *
 * Forward compatible within protocol version 2: a heartbeat ends with tagged extensions
 * (tag u8, length u8, value) that older phones skip, and unknown message types decode as
 * [ControlMessage.Unsupported] so they are still relayed.
 *
 * Buffer positions are moved through [Buffer], not [ByteBuffer]: the covariant ByteBuffer
 * overloads are missing from older Android versions.
 */
object ControlCodec {
    const val MAX_NAME_BYTES = 32
    const val MAX_REPORTS = 16
    const val MAX_REMOVED = 8
    const val MAX_GRANTS = 16
    const val GRANT_SEALED_SIZE = 48
    const val GRANT_NONCE_SIZE = 12

    /** Largest plaintext that still fits a [app.hopline.core.packet.PacketCodec.MAX_PACKET_SIZE] packet. */
    const val MAX_PLAIN_SIZE = 960
    private const val TYPE_HEARTBEAT = 1
    private const val TYPE_PING = 2
    private const val TYPE_PONG = 3
    private const val TYPE_SIGNAL = 4
    private const val TYPE_SOS = 5
    private const val TYPE_KEY_UPDATE = 6
    private const val TAG_LOCATION = 1
    private const val TAG_PUBLIC_KEY = 2
    private const val PUBLIC_KEY_SIZE = 65
    private const val LOCATION_SIZE = 11
    private const val SOS_ACTIVE = 1
    private const val SOS_HAS_LOCATION = 2

    fun encode(envelope: ControlEnvelope): ByteArray {
        val buf = ByteBuffer.allocate(MAX_PLAIN_SIZE)
        buf.put(typeOf(envelope.message).toByte())
        buf.putLong(envelope.bootId)
        buf.putInt(envelope.counter.toInt())
        buf.putLong(envelope.sentAtMs)
        when (val m = envelope.message) {
            is ControlMessage.Heartbeat -> putHeartbeat(buf, m)
            is ControlMessage.Ping -> buf.putInt(m.token)
            is ControlMessage.Pong -> buf.putInt(m.token)
            is ControlMessage.Signal -> buf.put(m.code.toByte())
            is ControlMessage.Sos -> putSos(buf, m)
            is ControlMessage.KeyUpdate -> putKeyUpdate(buf, m)
            is ControlMessage.Unsupported -> error("cannot encode unsupported type ${m.type}")
        }
        return buf.array().copyOf(buf.position())
    }

    /** Parses [bytes]; returns null if truncated or of an unknown type. */
    fun decode(bytes: ByteArray): ControlEnvelope? =
        try {
            val buf = ByteBuffer.wrap(bytes)
            val type = buf.get().toInt()
            val bootId = buf.getLong()
            val counter = buf.getInt().toLong() and 0xFFFF_FFFFL
            val sentAtMs = buf.getLong()
            val message = when (type) {
                TYPE_HEARTBEAT -> getHeartbeat(buf)
                TYPE_PING -> ControlMessage.Ping(buf.getInt())
                TYPE_PONG -> ControlMessage.Pong(buf.getInt())
                TYPE_SIGNAL -> ControlMessage.Signal(buf.get().toInt() and 0xFF)
                TYPE_SOS -> getSos(buf)
                TYPE_KEY_UPDATE -> getKeyUpdate(buf)
                else -> ControlMessage.Unsupported(type and 0xFF)
            }
            message?.let { ControlEnvelope(bootId, counter, sentAtMs, it) }
        } catch (_: BufferUnderflowException) {
            null
        }

    private fun typeOf(m: ControlMessage) = when (m) {
        is ControlMessage.Heartbeat -> TYPE_HEARTBEAT
        is ControlMessage.Ping -> TYPE_PING
        is ControlMessage.Pong -> TYPE_PONG
        is ControlMessage.Signal -> TYPE_SIGNAL
        is ControlMessage.Sos -> TYPE_SOS
        is ControlMessage.KeyUpdate -> TYPE_KEY_UPDATE
        is ControlMessage.Unsupported -> m.type
    }

    private fun putHeartbeat(buf: ByteBuffer, m: ControlMessage.Heartbeat) {
        buf.putLong(m.epochs.slot0)
        buf.putLong(m.epochs.slot1)
        buf.put(m.epochs.current.toByte())
        buf.put(m.batteryPct.coerceIn(0, 255).toByte())
        val name = truncateUtf8(m.name, MAX_NAME_BYTES)
        buf.put(name.size.toByte())
        buf.put(name)
        val reports = m.lossReports.take(MAX_REPORTS)
        buf.put(reports.size.toByte())
        reports.forEach {
            buf.putShort(it.sender.toShort())
            buf.put(it.lossPct.coerceIn(0, 100).toByte())
        }
        m.location?.let {
            buf.put(TAG_LOCATION.toByte())
            buf.put(LOCATION_SIZE.toByte())
            putLocation(buf, it)
        }
        m.publicKey?.let {
            require(it.size == PUBLIC_KEY_SIZE) { "public key must be $PUBLIC_KEY_SIZE bytes" }
            buf.put(TAG_PUBLIC_KEY.toByte())
            buf.put(PUBLIC_KEY_SIZE.toByte())
            buf.put(it.value)
        }
    }

    private fun putKeyUpdate(buf: ByteBuffer, m: ControlMessage.KeyUpdate) {
        require(m.removed.size <= MAX_REMOVED && m.grants.size <= MAX_GRANTS) { "key update too large" }
        require(m.nonce.size == GRANT_NONCE_SIZE) { "grant nonce must be $GRANT_NONCE_SIZE bytes" }
        buf.put(m.removed.size.toByte())
        m.removed.forEach { buf.putShort(it.toShort()) }
        buf.put(m.nonce.value)
        buf.put(m.grants.size.toByte())
        m.grants.forEach {
            require(it.sealed.size == GRANT_SEALED_SIZE) { "sealed grant must be $GRANT_SEALED_SIZE bytes" }
            buf.putShort(it.recipient.toShort())
            buf.put(it.sealed.value)
        }
    }

    private fun getKeyUpdate(buf: ByteBuffer): ControlMessage.KeyUpdate? {
        val removedCount = buf.get().toInt() and 0xFF
        if (removedCount > MAX_REMOVED) return null
        val removed = List(removedCount) { buf.getShort().toInt() and 0xFFFF }
        val nonce = Bytes(ByteArray(GRANT_NONCE_SIZE).also { buf.get(it) })
        val grantCount = buf.get().toInt() and 0xFF
        if (grantCount > MAX_GRANTS) return null
        val grants = List(grantCount) {
            val recipient = buf.getShort().toInt() and 0xFFFF
            KeyGrant(recipient, Bytes(ByteArray(GRANT_SEALED_SIZE).also { buf.get(it) }))
        }
        if (buf.hasRemaining()) return null
        return ControlMessage.KeyUpdate(removed, nonce, grants)
    }

    private fun putSos(buf: ByteBuffer, m: ControlMessage.Sos) {
        val flags = (if (m.active) SOS_ACTIVE else 0) or (if (m.location != null) SOS_HAS_LOCATION else 0)
        buf.put(flags.toByte())
        m.location?.let { putLocation(buf, it) }
    }

    private fun getSos(buf: ByteBuffer): ControlMessage.Sos {
        val flags = buf.get().toInt()
        val location = if (flags and SOS_HAS_LOCATION != 0) getLocation(buf) else null
        return ControlMessage.Sos(flags and SOS_ACTIVE != 0, location)
    }

    private fun putLocation(buf: ByteBuffer, location: SharedLocation) {
        buf.putInt(location.fix.latE7)
        buf.putInt(location.fix.lonE7)
        buf.putShort(location.fix.accuracyM.coerceIn(0, 0xFFFF).toShort())
        buf.put(location.ageS.coerceIn(0, 255).toByte())
    }

    private fun getLocation(buf: ByteBuffer): SharedLocation {
        val fix = GeoFix(buf.getInt(), buf.getInt(), buf.getShort().toInt() and 0xFFFF)
        return SharedLocation(fix, buf.get().toInt() and 0xFF)
    }

    private fun getHeartbeat(buf: ByteBuffer): ControlMessage.Heartbeat? {
        val epochs = EpochPair(buf.getLong(), buf.getLong(), buf.get().toInt())
        if (epochs.current !in 0..1) return null
        val battery = buf.get().toInt() and 0xFF
        val nameLen = buf.get().toInt() and 0xFF
        if (nameLen > MAX_NAME_BYTES) return null
        val name = ByteArray(nameLen).also { buf.get(it) }.decodeToString()
        val count = buf.get().toInt() and 0xFF
        if (count > MAX_REPORTS) return null
        val reports = List(count) {
            LossReport(buf.getShort().toInt() and 0xFFFF, buf.get().toInt() and 0xFF)
        }
        var location: SharedLocation? = null
        var publicKey: Bytes? = null
        while (buf.remaining() >= 2) {
            val tag = buf.get().toInt() and 0xFF
            val length = buf.get().toInt() and 0xFF
            if (length > buf.remaining()) return null
            val end = buf.position() + length
            if (tag == TAG_LOCATION && length >= LOCATION_SIZE) location = getLocation(buf)
            if (tag == TAG_PUBLIC_KEY && length == PUBLIC_KEY_SIZE) {
                publicKey = Bytes(ByteArray(PUBLIC_KEY_SIZE).also { buf.get(it) })
            }
            (buf as Buffer).position(end) // skips the rest of a known tag and every unknown one
        }
        if (buf.hasRemaining()) return null
        return ControlMessage.Heartbeat(epochs, name, battery, reports, location, publicKey)
    }

    /** UTF-8 encodes [s], cutting at a character boundary so the result fits in [max] bytes. */
    internal fun truncateUtf8(s: String, max: Int): ByteArray {
        var end = s.length
        var bytes = s.encodeToByteArray()
        while (bytes.size > max) {
            end--
            if (end > 0 && Character.isLowSurrogate(s[end])) end--
            bytes = s.substring(0, end).encodeToByteArray()
        }
        return bytes
    }
}
