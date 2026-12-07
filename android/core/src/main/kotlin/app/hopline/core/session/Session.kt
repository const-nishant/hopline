package app.hopline.core.session

import app.hopline.core.Clock
import app.hopline.core.audio.CodecFactory
import app.hopline.core.audio.Playout
import app.hopline.core.crypto.GroupKeys
import app.hopline.core.mesh.ControlMessage
import app.hopline.core.mesh.MeshListener
import app.hopline.core.mesh.MeshRouter
import app.hopline.core.mesh.VoiceFrame
import app.hopline.core.transport.LinkState
import app.hopline.core.transport.PeerId
import app.hopline.core.transport.Transport
import java.util.Random

/**
 * Who this phone is in the group.
 *
 * @property bootId must be larger than any bootId this phone used before in the same group, so
 *   peers can tell a restart from a replay.
 */
class SessionIdentity(val riderName: String, val groupSecret: ByteArray, val senderId: Int, val bootId: Long)

/** Callbacks for events the rider should notice right away. */
interface SessionEvents {
    fun onRiderEvent(event: RiderEvent)

    fun onBitrateChanged(bitsPerSecond: Int)

    /** Another rider sent [signal]; [riderName] is null if their heartbeat has not arrived yet. */
    fun onSignal(riderName: String?, signal: GroupSignal)
}

/** Everything the UI needs, captured at one moment. */
data class SessionSnapshot(
    val linkState: LinkState,
    val neighbours: Int,
    val senderId: Int,
    val riders: List<RiderSnapshot>,
    val bitrate: Int,
    val relayed: Long,
    /** Recent clock difference to a rider whose messages had to be dropped, or null. */
    val clockSkewMs: Long?,
    /** Recent protocol version of a neighbour this phone cannot talk to, or null. */
    val foreignVersion: Int?,
)

/**
 * One rider's membership in a group: routing, heartbeats, rider list, link measurements and
 * adaptive bitrate, independent of Android.
 *
 * Every method except [playout] access must be called on one thread (the session thread);
 * [Playout] is safe to tick from the audio thread.
 */
class Session(
    transport: Transport,
    private val identity: SessionIdentity,
    codecs: CodecFactory,
    private val clock: Clock,
    wallClock: Clock,
    private val random: Random,
    private val batteryPct: () -> Int,
    private val events: SessionEvents,
) : MeshListener {
    val playout = Playout(codecs)
    val bitrate = BitratePolicy()

    private val router = MeshRouter(
        transport, GroupKeys.derive(identity.groupSecret), identity.senderId, identity.bootId, wallClock, random, this,
    )
    private val riders = RiderTable()
    private val loss = LossMeter()
    private val pendingPings = HashMap<Int, Pair<PeerId, Long>>()
    private val neighbourSenders = HashMap<PeerId, Int>()
    private var knownNeighbours: Set<PeerId> = emptySet()
    private var worstLossAboutMe: Int? = null
    private var linkState = LinkState.IDLE
    private var lastSkewMs = 0L
    private var lastSkewAt: Long? = null
    private var foreignVersion = 0
    private var foreignVersionAt: Long? = null

    fun start() = router.start()

    fun stop() {
        router.stop()
        playout.close()
    }

    /** Sends one encoded voice frame from the local microphone. */
    fun sendVoice(packet: ByteArray) = router.sendVoice(packet, bitrate.isLow)

    /** Floods [signal] to every rider in range. */
    fun sendSignal(signal: GroupSignal) = router.broadcast(ControlMessage.Signal(signal.code))

    /** Runs the once-per-heartbeat work: heartbeat, pings, lost detection, bitrate. */
    fun periodic() {
        val now = clock.nowMs()
        heartbeat()
        pingNeighbours(now)
        riders.tick(now).forEach(events::onRiderEvent)
        if (bitrate.update(now, worstLossAboutMe)) events.onBitrateChanged(bitrate.bitrate)
        worstLossAboutMe = null
    }

    fun snapshot(): SessionSnapshot = SessionSnapshot(
        linkState = linkState,
        neighbours = knownNeighbours.size,
        senderId = router.senderId,
        riders = riders.snapshot(clock.nowMs()),
        bitrate = bitrate.bitrate,
        relayed = router.stats.relayed,
        clockSkewMs = lastSkewAt?.takeIf { clock.nowMs() - it < SKEW_WARNING_MS }?.let { lastSkewMs },
        foreignVersion = foreignVersionAt?.takeIf { clock.nowMs() - it < SKEW_WARNING_MS }?.let { foreignVersion },
    )

    override fun onVoice(frame: VoiceFrame) {
        if (!frame.isPrivate) riders.onVoice(clock.nowMs(), frame.sender)
        loss.record(frame.sender, frame.epoch, frame.seq)
        if (frame.isPrivate) return
        playout.push(frame.sender, frame.epoch, frame.seq, frame.payload)
    }

    override fun onControl(sender: Int, distance: Int, via: PeerId, message: ControlMessage) {
        when (message) {
            is ControlMessage.Heartbeat -> onHeartbeat(sender, distance, via, message)
            is ControlMessage.Ping -> router.sendDirect(via, ControlMessage.Pong(message.token))
            is ControlMessage.Pong -> onPong(message.token)
            is ControlMessage.Signal -> GroupSignal.fromCode(message.code)?.let { events.onSignal(riders.nameOf(sender), it) }
            is ControlMessage.Unsupported -> Unit // the router never delivers these
        }
    }

    override fun onNeighboursChanged(peers: Set<PeerId>) {
        val arrived = peers - knownNeighbours
        knownNeighbours = peers
        neighbourSenders.keys.retainAll(peers)
        pendingPings.values.removeIf { it.first !in peers }
        if (arrived.isNotEmpty()) heartbeat()
    }

    override fun onLinkStateChanged(state: LinkState) {
        linkState = state
    }

    override fun onVersionMismatch(version: Int) {
        foreignVersion = version
        foreignVersionAt = clock.nowMs()
    }

    override fun onClockSkew(sender: Int, skewMs: Long) {
        lastSkewMs = skewMs
        lastSkewAt = clock.nowMs()
    }

    override fun onSenderIdCollision() {
        router.changeSenderId(random.nextInt(0x10000))
    }

    private fun onHeartbeat(sender: Int, distance: Int, via: PeerId, heartbeat: ControlMessage.Heartbeat) {
        riders.onHeartbeat(clock.nowMs(), sender, distance, heartbeat)
        if (distance == 1) neighbourSenders[via] = sender
        heartbeat.lossReports.filter { it.sender == router.senderId }.forEach {
            worstLossAboutMe = maxOf(worstLossAboutMe ?: 0, it.lossPct)
        }
    }

    private fun onPong(token: Int) {
        val (peer, sentAt) = pendingPings.remove(token) ?: return
        val sender = neighbourSenders[peer] ?: return
        riders.onRtt(sender, clock.nowMs() - sentAt)
    }

    private fun heartbeat() {
        val hb = ControlMessage.Heartbeat(router.epochs, identity.riderName, batteryPct(), loss.drainReports())
        router.broadcast(hb)
    }

    private fun pingNeighbours(now: Long) {
        pendingPings.values.removeIf { now - it.second > PING_TIMEOUT_MS }
        knownNeighbours.forEach { peer ->
            val token = random.nextInt()
            pendingPings[token] = peer to now
            router.sendDirect(peer, ControlMessage.Ping(token))
        }
    }

    companion object {
        const val HEARTBEAT_INTERVAL_MS = 2_000L
        private const val PING_TIMEOUT_MS = 5_000L
        private const val SKEW_WARNING_MS = 10_000L
    }
}
