package app.hopline.core.mesh

import app.hopline.core.Clock
import app.hopline.core.crypto.Aead
import app.hopline.core.crypto.GroupKeys
import app.hopline.core.crypto.VoiceNonce
import app.hopline.core.packet.Flags
import app.hopline.core.packet.Packet
import app.hopline.core.packet.PacketCodec
import app.hopline.core.packet.PacketHeader
import app.hopline.core.transport.LinkQuality
import app.hopline.core.transport.LinkState
import app.hopline.core.transport.PeerId
import app.hopline.core.transport.Transport
import app.hopline.core.transport.TransportListener
import java.util.Random
import kotlin.math.abs

/** A verified, first-seen voice frame from another rider. */
class VoiceFrame(
    val sender: Int,
    val epoch: Long,
    val seq: Int,
    val lowBitrate: Boolean,
    val payload: ByteArray,
    val distance: Int,
    /** Addressed to one rider; still delivered so every phone's loss accounting sees the seq. */
    val isPrivate: Boolean = false,
)

/** Receives verified traffic and link events from a [MeshRouter], on the router's thread. */
interface MeshListener {
    fun onVoice(frame: VoiceFrame)

    /** [distance] is the number of radio hops the message travelled; [via] is the neighbour it came from. */
    fun onControl(sender: Int, distance: Int, via: PeerId, message: ControlMessage)

    fun onNeighboursChanged(peers: Set<PeerId>)

    fun onLinkStateChanged(state: LinkState)

    /** Another rider uses this phone's sender id; the session should pick a new one. */
    fun onSenderIdCollision()

    /** A control message was dropped because its sender's clock is [skewMs] away from ours. */
    fun onClockSkew(sender: Int, skewMs: Long)

    /** A neighbour sent a packet in protocol [version], which this phone cannot read. */
    fun onVersionMismatch(version: Int)

    /** The link to neighbour [peer] was re-rated by the radio layer. */
    fun onLinkQuality(peer: PeerId, quality: LinkQuality) = Unit
}

/** Counters for diagnostics; only touched on the router's thread. */
class RouterStats {
    var delivered = 0L
    var relayed = 0L
    var duplicates = 0L
    var rejected = 0L
}

/**
 * Flooding relay for voice and control packets.
 *
 * Receive order: parse, then authenticate (AES-GCM), then replay check, then dedup, then deliver,
 * then forward to every neighbour except the one the packet came from, with one less hop.
 * Dedup entries are only created for authenticated packets. A duplicate that arrives with a larger
 * hop budget than the copy already forwarded is re-forwarded but not played again, so a slow long
 * path cannot cut the reach of a faster short one.
 *
 * Control messages of types added by newer versions are verified and relayed like any other, but
 * not delivered here. Private voice is delivered flagged, so the session can count it for loss.
 *
 * Control messages more than [MAX_CLOCK_SKEW_MS] away from this phone's wall clock are rejected,
 * so traffic recorded on an earlier ride with the same group key cannot be replayed later.
 *
 * Not thread-safe: call every method, and let the transport deliver, on one thread.
 */
class MeshRouter(
    private val transport: Transport,
    keys: GroupKeys,
    senderId: Int,
    private val bootId: Long,
    private val wallClock: Clock,
    private val random: Random,
    private val listener: MeshListener,
) : TransportListener {
    private data class ControlKey(val sender: Int, val bootId: Long, val counter: Long)

    var senderId: Int = senderId
        private set

    private val ownSenderIds = mutableSetOf(senderId)

    val stats = RouterStats()

    private val voiceAead = Aead(keys.voiceKey)
    private val controlAead = Aead(keys.controlKey)
    private val outbound = OutboundStream(random)
    private val epochBook = EpochBook()
    private val voiceSeen = DedupCache<Long>(DedupCache.DEFAULT_CAPACITY)
    private val controlSeen = DedupCache<ControlKey>(CONTROL_DEDUP_CAPACITY)
    private val controlGuard = ControlReplayGuard()
    private var controlCounter = 0L

    /** The epochs this phone announces in its heartbeats. */
    val epochs: EpochPair get() = outbound.announcement

    val neighbours: Set<PeerId> get() = transport.peers

    fun start() = transport.start(this)

    fun stop() = transport.stop()

    /** Switches to [newId], still recognising echoes of packets sent under earlier ids. */
    fun changeSenderId(newId: Int) {
        senderId = newId and 0xFFFF
        ownSenderIds += senderId
    }

    /** Encrypts one encoded voice payload and sends it to every neighbour. */
    fun sendVoice(payload: ByteArray, lowBitrate: Boolean) {
        val slot = outbound.next()
        var flags = if (slot.keyPhase == 1) Flags.KEY_PHASE else 0
        if (lowBitrate) flags = flags or Flags.LOW_BITRATE
        val header = PacketHeader(PacketCodec.VERSION, flags, senderId, slot.seq, PacketCodec.MAX_HOPS)
        val nonce = VoiceNonce.build(slot.epoch, senderId, slot.seq)
        val body = voiceAead.seal(nonce, PacketCodec.aad(header), payload)
        transport.send(transport.peers, PacketCodec.encode(Packet(header, body)))
    }

    /** Floods [message] to the whole group. */
    fun broadcast(message: ControlMessage) {
        transport.send(transport.peers, sealControl(message, PacketCodec.MAX_HOPS))
    }

    /** Sends [message] to one neighbour only; it is never relayed. */
    fun sendDirect(peer: PeerId, message: ControlMessage) {
        transport.send(listOf(peer), sealControl(message, hops = 1))
    }

    override fun onReceive(from: PeerId, bytes: ByteArray) {
        val packet = PacketCodec.decode(bytes)
        when {
            packet == null -> {
                stats.rejected++
                PacketCodec.foreignVersion(bytes)?.let(listener::onVersionMismatch)
            }
            packet.header.isControl -> receiveControl(from, packet)
            else -> receiveVoice(from, packet)
        }
    }

    override fun onPeersChanged(peers: Set<PeerId>) = listener.onNeighboursChanged(peers)

    override fun onStateChanged(state: LinkState) = listener.onLinkStateChanged(state)

    override fun onLinkQuality(peer: PeerId, quality: LinkQuality) = listener.onLinkQuality(peer, quality)

    private fun receiveVoice(from: PeerId, packet: Packet) {
        val h = packet.header
        if (h.sender in ownSenderIds) return
        val key = voiceKey(h.keyPhase, h.sender, h.seq)
        val seenHops = voiceSeen.hopsFor(key)
        if (seenHops != null) {
            stats.duplicates++
            if (h.hops > seenHops && openVoice(packet) != null) {
                voiceSeen.record(key, h.hops)
                relay(from, packet)
            }
            return
        }
        val payload = openVoice(packet)
        if (payload == null || !epochBook.acceptSeq(h.sender, h.keyPhase, h.seq)) {
            stats.rejected++
            return
        }
        voiceSeen.record(key, h.hops)
        stats.delivered++
        val epoch = checkNotNull(epochBook.epoch(h.sender, h.keyPhase))
        val lowBitrate = h.flags and Flags.LOW_BITRATE != 0
        listener.onVoice(VoiceFrame(h.sender, epoch, h.seq, lowBitrate, payload, distanceOf(h.hops), h.isPrivate))
        relay(from, packet)
    }

    private fun receiveControl(from: PeerId, packet: Packet) {
        val envelope = openControl(packet)
        if (envelope == null) {
            stats.rejected++
            return
        }
        val h = packet.header
        if (h.sender in ownSenderIds) {
            if (envelope.bootId != bootId && h.sender == senderId) listener.onSenderIdCollision()
            return
        }
        val skew = envelope.sentAtMs - wallClock.nowMs()
        if (abs(skew) > MAX_CLOCK_SKEW_MS) {
            stats.rejected++
            listener.onClockSkew(h.sender, skew)
            return
        }
        val key = ControlKey(h.sender, envelope.bootId, envelope.counter)
        val seenHops = controlSeen.hopsFor(key)
        if (seenHops != null) {
            stats.duplicates++
            if (h.hops > seenHops) {
                controlSeen.record(key, h.hops)
                relay(from, packet)
            }
            return
        }
        if (!controlGuard.accept(h.sender, envelope.bootId, envelope.counter)) {
            stats.rejected++
            return
        }
        controlSeen.record(key, h.hops)
        val message = envelope.message
        if (message !is ControlMessage.Unsupported) {
            stats.delivered++
            if (message is ControlMessage.Heartbeat) applyEpochs(h.sender, message.epochs)
            listener.onControl(h.sender, distanceOf(h.hops), from, message)
        }
        relay(from, packet)
    }

    private fun openVoice(packet: Packet): ByteArray? {
        val h = packet.header
        val epoch = epochBook.epoch(h.sender, h.keyPhase) ?: return null
        return voiceAead.open(VoiceNonce.build(epoch, h.sender, h.seq), PacketCodec.aad(h), packet.body)
    }

    private fun openControl(packet: Packet): ControlEnvelope? {
        val body = packet.body
        if (body.size < Aead.NONCE_SIZE + PacketCodec.TAG_SIZE) return null
        val nonce = body.copyOfRange(0, Aead.NONCE_SIZE)
        val sealed = body.copyOfRange(Aead.NONCE_SIZE, body.size)
        val plain = controlAead.open(nonce, PacketCodec.aad(packet.header), sealed) ?: return null
        return ControlCodec.decode(plain)
    }

    private fun sealControl(message: ControlMessage, hops: Int): ByteArray {
        val counter = ++controlCounter
        val header = PacketHeader(PacketCodec.VERSION, Flags.CONTROL, senderId, (counter and 0xFFFF).toInt(), hops)
        val nonce = ByteArray(Aead.NONCE_SIZE).also(random::nextBytes)
        val plain = ControlCodec.encode(ControlEnvelope(bootId, counter, wallClock.nowMs(), message))
        val body = nonce + controlAead.seal(nonce, PacketCodec.aad(header), plain)
        return PacketCodec.encode(Packet(header, body))
    }

    private fun applyEpochs(sender: Int, pair: EpochPair) {
        epochBook.announce(sender, pair).forEach { slot ->
            voiceSeen.removeIf { (it ushr 32).toInt() == slot && ((it ushr 16) and 0xFFFF).toInt() == sender }
        }
    }

    private fun relay(from: PeerId, packet: Packet) {
        val remaining = packet.header.hops - 1
        if (remaining <= 0) return
        val targets = transport.peers - from
        if (targets.isEmpty()) return
        stats.relayed++
        val forwarded = Packet(packet.header.copy(hops = remaining), packet.body)
        transport.send(targets, PacketCodec.encode(forwarded))
    }

    private fun voiceKey(phase: Int, sender: Int, seq: Int): Long =
        (phase.toLong() shl 32) or (sender.toLong() shl 16) or seq.toLong()

    private fun distanceOf(hops: Int) = PacketCodec.MAX_HOPS - hops + 1

    companion object {
        const val MAX_CLOCK_SKEW_MS = 5 * 60_000L
        private const val CONTROL_DEDUP_CAPACITY = 128
    }
}
