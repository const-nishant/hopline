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

/**
 * Where a verified control message came from.
 *
 * @property distance radio hops the message travelled.
 * @property via the neighbour it arrived from.
 * @property bootId the sender's boot, which tells a restarted phone from a replay.
 * @property keyTag group tag of the key that opened it: the current key, or one just replaced.
 */
data class ControlSource(val sender: Int, val distance: Int, val via: PeerId, val bootId: Long, val keyTag: Long)

/** Receives verified traffic and link events from a [MeshRouter], on the router's thread. */
interface MeshListener {
    fun onVoice(frame: VoiceFrame)

    fun onControl(source: ControlSource, message: ControlMessage)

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
 * After [rekey], packets under the replaced keys are still accepted from the new key's members
 * until [finishRekey], so frames in flight and competing key updates are not lost.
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

    /** One group key with its ciphers. */
    private class KeySet(keys: GroupKeys) {
        val voice = Aead(keys.voiceKey)
        val control = Aead(keys.controlKey)
        val tag = tagOf(keys.groupTag)
    }

    private var current = KeySet(keys)
    private val retired = ArrayDeque<KeySet>()
    private var graceSenders: Set<Int> = emptySet()
    private val unverified = HashSet<PeerId>()
    private val outbound = OutboundStream(random)
    private val epochBook = EpochBook()
    private val voiceSeen = DedupCache<Long>(DedupCache.DEFAULT_CAPACITY)
    private val controlSeen = DedupCache<ControlKey>(CONTROL_DEDUP_CAPACITY)
    private val controlGuard = ControlReplayGuard()
    private var controlCounter = 0L

    /** The epochs this phone announces in its heartbeats. */
    val epochs: EpochPair get() = outbound.announcement

    val neighbours: Set<PeerId> get() = transport.peers

    /** Group tag of the key this phone sends with. */
    val keyTag: Long get() = current.tag

    /**
     * Sends with [keys] from now on. The replaced keys stay readable for packets from [members]
     * until [finishRekey]; neighbours connected now must prove they hold the new key by then.
     */
    fun rekey(keys: GroupKeys, members: Set<Int>) {
        retired.addFirst(current)
        while (retired.size > MAX_RETIRED_KEYS) retired.removeLast()
        current = KeySet(keys)
        graceSenders = members
        unverified.clear()
        unverified += transport.peers
        transport.retag(keys.groupTag)
    }

    /**
     * Stops reading the replaced keys and disconnects every neighbour that sent nothing under the
     * new key since [rekey], such as a removed rider's phone. Returns those neighbours.
     */
    fun finishRekey(): Set<PeerId> {
        retired.clear()
        graceSenders = emptySet()
        val silent = unverified intersect transport.peers
        unverified.clear()
        silent.forEach(transport::disconnect)
        return silent
    }

    fun start() = transport.start(this)

    fun stop() = transport.stop()

    /** Switches to [newId], still recognising echoes of packets sent under earlier ids. */
    fun changeSenderId(newId: Int) {
        senderId = newId and 0xFFFF
        ownSenderIds += senderId
    }

    /**
     * Encrypts one encoded voice payload and sends it to every neighbour; with a [target], only
     * that rider can play it.
     */
    fun sendVoice(payload: ByteArray, lowBitrate: Boolean, target: PrivateTarget? = null) {
        val slot = outbound.next()
        var flags = if (slot.keyPhase == 1) Flags.KEY_PHASE else 0
        if (lowBitrate) flags = flags or Flags.LOW_BITRATE
        if (target != null) flags = flags or Flags.PRIVATE
        val header = PacketHeader(PacketCodec.VERSION, flags, senderId, slot.seq, PacketCodec.MAX_HOPS)
        val nonce = VoiceNonce.build(slot.epoch, senderId, slot.seq)
        val inner = if (target != null) PrivateVoice.seal(target, nonce, payload) else payload
        val body = current.voice.seal(nonce, PacketCodec.aad(header), inner)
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
            if (h.hops > seenHops && openVoice(from, packet) != null) {
                voiceSeen.record(key, h.hops)
                relay(from, packet)
            }
            return
        }
        val payload = openVoice(from, packet)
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
        val opened = openControl(from, packet)
        if (opened == null) {
            stats.rejected++
            return
        }
        val (envelope, keyTag) = opened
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
            listener.onControl(ControlSource(h.sender, distanceOf(h.hops), from, envelope.bootId, keyTag), message)
        }
        relay(from, packet)
    }

    private fun openVoice(from: PeerId, packet: Packet): ByteArray? {
        val h = packet.header
        val epoch = epochBook.epoch(h.sender, h.keyPhase) ?: return null
        val nonce = VoiceNonce.build(epoch, h.sender, h.seq)
        val aad = PacketCodec.aad(h)
        return openWithAnyKey(from, h.sender) { it.voice.open(nonce, aad, packet.body) }?.first
    }

    private fun openControl(from: PeerId, packet: Packet): Pair<ControlEnvelope, Long>? {
        val body = packet.body
        if (body.size < Aead.NONCE_SIZE + PacketCodec.TAG_SIZE) return null
        val nonce = body.copyOfRange(0, Aead.NONCE_SIZE)
        val sealed = body.copyOfRange(Aead.NONCE_SIZE, body.size)
        val aad = PacketCodec.aad(packet.header)
        val (plain, keyTag) = openWithAnyKey(from, packet.header.sender) { it.control.open(nonce, aad, sealed) } ?: return null
        return ControlCodec.decode(plain)?.let { it to keyTag }
    }

    /**
     * Tries the current key, then, for members of the new key only, the keys it just replaced.
     * Returns the plaintext and the tag of the key that opened it.
     */
    private fun openWithAnyKey(from: PeerId, sender: Int, open: (KeySet) -> ByteArray?): Pair<ByteArray, Long>? {
        open(current)?.let {
            unverified -= from
            return it to current.tag
        }
        if (sender !in graceSenders) return null
        for (keys in retired) open(keys)?.let { return it to keys.tag }
        return null
    }

    private fun sealControl(message: ControlMessage, hops: Int): ByteArray {
        val counter = ++controlCounter
        val header = PacketHeader(PacketCodec.VERSION, Flags.CONTROL, senderId, (counter and 0xFFFF).toInt(), hops)
        val nonce = ByteArray(Aead.NONCE_SIZE).also(random::nextBytes)
        val plain = ControlCodec.encode(ControlEnvelope(bootId, counter, wallClock.nowMs(), message))
        val body = nonce + current.control.seal(nonce, PacketCodec.aad(header), plain)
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
        private const val MAX_RETIRED_KEYS = 3

        /** A group tag as a number, to compare keys cheaply. */
        fun tagOf(groupTag: ByteArray): Long = groupTag.fold(0L) { acc, b -> (acc shl 8) or (b.toLong() and 0xFF) }
    }
}
