package app.hopline.core.mesh

import java.nio.BufferUnderflowException
import java.nio.ByteBuffer

/** A receiver's measured loss for one talker over the last report period. */
data class LossReport(val sender: Int, val lossPct: Int)

/** The two voice epochs a sender may use; [current] selects the active slot. */
data class EpochPair(val slot0: Long, val slot1: Long, val current: Int) {
    fun epoch(slot: Int): Long = if (slot == 0) slot0 else slot1
}

/** Messages on the encrypted control plane. */
sealed interface ControlMessage {
    /** Flooded every few seconds by each rider; drives the rider list and epoch announcements. */
    data class Heartbeat(
        val epochs: EpochPair,
        val name: String,
        val batteryPct: Int,
        val lossReports: List<LossReport>,
    ) : ControlMessage

    /** Sent to one direct neighbour to measure round-trip time. */
    data class Ping(val token: Int) : ControlMessage

    /** Reply to [Ping], echoing its token. */
    data class Pong(val token: Int) : ControlMessage
}

/**
 * The decrypted control payload: which boot of the sender produced it, its position in that boot's
 * monotonic counter, and the sender's wall-clock time. All three serve replay protection.
 */
data class ControlEnvelope(val bootId: Long, val counter: Long, val sentAtMs: Long, val message: ControlMessage)

/** Binary encoding of [ControlEnvelope]. */
object ControlCodec {
    const val MAX_NAME_BYTES = 32
    const val MAX_REPORTS = 16
    private const val TYPE_HEARTBEAT = 1
    private const val TYPE_PING = 2
    private const val TYPE_PONG = 3

    fun encode(envelope: ControlEnvelope): ByteArray {
        val buf = ByteBuffer.allocate(512)
        buf.put(typeOf(envelope.message).toByte())
        buf.putLong(envelope.bootId)
        buf.putInt(envelope.counter.toInt())
        buf.putLong(envelope.sentAtMs)
        when (val m = envelope.message) {
            is ControlMessage.Heartbeat -> putHeartbeat(buf, m)
            is ControlMessage.Ping -> buf.putInt(m.token)
            is ControlMessage.Pong -> buf.putInt(m.token)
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
                else -> null
            }
            message?.let { ControlEnvelope(bootId, counter, sentAtMs, it) }
        } catch (_: BufferUnderflowException) {
            null
        }

    private fun typeOf(m: ControlMessage) = when (m) {
        is ControlMessage.Heartbeat -> TYPE_HEARTBEAT
        is ControlMessage.Ping -> TYPE_PING
        is ControlMessage.Pong -> TYPE_PONG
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
        return ControlMessage.Heartbeat(epochs, name, battery, reports)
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
