package app.hopline.core.session

import app.hopline.core.Clock
import app.hopline.core.audio.CodecFactory
import app.hopline.core.audio.Playout
import app.hopline.core.crypto.Aead
import app.hopline.core.crypto.GroupKeys
import app.hopline.core.crypto.PairKeys
import app.hopline.core.crypto.RiderKeyPair
import app.hopline.core.crypto.VoiceNonce
import app.hopline.core.geo.GeoFix
import app.hopline.core.geo.SharedLocation
import app.hopline.core.mesh.Bytes
import app.hopline.core.mesh.ControlCodec
import app.hopline.core.mesh.ControlMessage
import app.hopline.core.mesh.ControlSource
import app.hopline.core.mesh.KeyGrant
import app.hopline.core.mesh.MeshListener
import app.hopline.core.mesh.MeshRouter
import app.hopline.core.mesh.PrivateTarget
import app.hopline.core.mesh.PrivateVoice
import app.hopline.core.mesh.VoiceFrame
import app.hopline.core.transport.LinkQuality
import app.hopline.core.transport.LinkState
import app.hopline.core.transport.PeerId
import app.hopline.core.transport.Transport
import java.nio.ByteBuffer
import java.security.SecureRandom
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

    /** [rider] called for help ([active]) or cancelled the call. Only changes are reported. */
    fun onSos(rider: RiderSnapshot, active: Boolean)

    /**
     * The group now uses [secret]. [removed] riders were removed on purpose; [leftOut] riders could
     * not be given the new key (out of range, or an app before 0.6.0) and need the new QR.
     */
    fun onGroupKeyChanged(secret: ByteArray, removed: List<String>, leftOut: List<String>)

    /** This phone is out of the group: [removed] by a rider, or a key change did not reach it. */
    fun onExcluded(removed: Boolean)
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
    /** This phone's position, if location sharing is on and a fix is recent. */
    val ownFix: GeoFix? = null,
    /** The rider this phone's voice goes to alone, or null when talking to the group. */
    val privateTarget: Int? = null,
    /** The private target's key is known, so private voice is being sent. */
    val privateReady: Boolean = false,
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
    private val keyRandom: SecureRandom = SecureRandom(),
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
    private var ownFix: GeoFix? = null
    private var ownFixAtMs = 0L
    private val linkQuality = HashMap<PeerId, LinkQuality>()
    private var periods = 0
    private val peerKeys = PeerKeys(RiderKeyPair(keyRandom))
    private val succession = KeySuccession(REKEY_GRACE_MS)
    private val pendingRemovals = LinkedHashSet<Int>()
    private var secret = identity.groupSecret.copyOf()

    /** The current group secret: the QR's, until a rider changes the key. */
    val groupSecret: ByteArray get() = secret.copyOf()

    /**
     * Sends voice to this rider alone, or to everyone when null. Until the rider's key is known
     * nothing is sent, never the group.
     */
    var privateTarget: Int? = null

    /**
     * Battery saver: holds the low bitrate and measures neighbour round trips less often.
     * Heartbeats keep their pace, because other riders' signal bars and lost alerts count them.
     */
    var batterySaver: Boolean = false
        set(value) {
            field = value
            bitrate.forcedLow = value
        }

    fun start() = router.start()

    fun stop() {
        router.stop()
        playout.close()
    }

    /** Sends one encoded voice frame from the local microphone. */
    fun sendVoice(packet: ByteArray) {
        val to = privateTarget ?: return router.sendVoice(packet, bitrate.isLow)
        val aead = pairCipher(to, outgoing = true, PairKeys.Purpose.PRIVATE_VOICE) ?: return
        router.sendVoice(packet, bitrate.isLow, PrivateTarget(to, aead))
    }

    /**
     * Replaces the group key with one every other reachable rider gets, except [rider]. Riders who
     * are out of range, or whose key is unknown (apps before 0.6.0), are left out too; [snapshot]
     * shows which ([RiderSnapshot.lost], [RiderSnapshot.hasKey]).
     */
    fun removeRider(rider: Int) {
        pendingRemovals += rider
        issueKeyUpdate()
    }

    /** Records this phone's latest position, taken at [fixAtMs] on the session clock; null clears it. */
    fun setLocation(fix: GeoFix?, fixAtMs: Long) {
        ownFix = fix
        ownFixAtMs = fixAtMs
    }

    /** Floods a call for help, or its cancellation, with this phone's position if known. */
    fun sendSos(active: Boolean) = router.broadcast(ControlMessage.Sos(active, sharedLocation()))

    /** Floods [signal] to every rider in range. */
    fun sendSignal(signal: GroupSignal) = router.broadcast(ControlMessage.Signal(signal.code))

    /** Runs the once-per-heartbeat work: heartbeat, pings, lost detection, bitrate. */
    fun periodic() {
        val now = clock.nowMs()
        heartbeat()
        if (!batterySaver || periods % SAVER_PING_EVERY == 0) pingNeighbours(now)
        periods++
        riders.tick(now).forEach(events::onRiderEvent)
        succession.settle(now)?.let(::onRoundSettled)
        if (bitrate.update(now, worstLossAboutMe)) events.onBitrateChanged(bitrate.bitrate)
        worstLossAboutMe = null
    }

    fun snapshot(): SessionSnapshot = SessionSnapshot(
        linkState = linkState,
        neighbours = knownNeighbours.size,
        senderId = router.senderId,
        riders = riders.snapshot(clock.nowMs(), freshFix()).map {
            it.copy(link = linkOf(it), hasKey = peerKeys.has(it.sender))
        },
        bitrate = bitrate.bitrate,
        relayed = router.stats.relayed,
        clockSkewMs = lastSkewAt?.takeIf { clock.nowMs() - it < SKEW_WARNING_MS }?.let { lastSkewMs },
        foreignVersion = foreignVersionAt?.takeIf { clock.nowMs() - it < SKEW_WARNING_MS }?.let { foreignVersion },
        ownFix = freshFix(),
        privateTarget = privateTarget,
        privateReady = privateTarget?.let(peerKeys::has) == true,
    )

    override fun onVoice(frame: VoiceFrame) {
        loss.record(frame.sender, frame.epoch, frame.seq)
        val payload = if (frame.isPrivate) openPrivate(frame) ?: return else frame.payload
        riders.onVoice(clock.nowMs(), frame.sender, privately = frame.isPrivate)
        playout.push(frame.sender, frame.epoch, frame.seq, payload)
    }

    override fun onControl(source: ControlSource, message: ControlMessage) {
        val sender = source.sender
        when (message) {
            is ControlMessage.Heartbeat -> onHeartbeat(source, message)
            is ControlMessage.Ping -> router.sendDirect(source.via, ControlMessage.Pong(message.token))
            is ControlMessage.Pong -> onPong(message.token)
            is ControlMessage.Signal -> GroupSignal.fromCode(message.code)?.let { events.onSignal(riders.nameOf(sender), it) }
            is ControlMessage.Sos ->
                if (riders.onSos(clock.nowMs(), sender, message.active, message.location)) {
                    riders.snapshot(clock.nowMs(), freshFix()).firstOrNull { it.sender == sender }
                        ?.let { events.onSos(it, message.active) }
                }
            is ControlMessage.KeyUpdate -> onKeyUpdate(source, message)
            is ControlMessage.Unsupported -> Unit // the router never delivers these
        }
    }

    override fun onNeighboursChanged(peers: Set<PeerId>) {
        val arrived = peers - knownNeighbours
        knownNeighbours = peers
        neighbourSenders.keys.retainAll(peers)
        linkQuality.keys.retainAll(peers)
        pendingPings.values.removeIf { it.first !in peers }
        if (arrived.isNotEmpty()) heartbeat()
    }

    override fun onLinkStateChanged(state: LinkState) {
        linkState = state
    }

    override fun onLinkQuality(peer: PeerId, quality: LinkQuality) {
        if (peer in knownNeighbours) linkQuality[peer] = quality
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

    private fun onHeartbeat(source: ControlSource, heartbeat: ControlMessage.Heartbeat) {
        val sender = source.sender
        riders.onHeartbeat(clock.nowMs(), sender, source.distance, heartbeat)
        heartbeat.publicKey?.let { peerKeys.announce(sender, source.bootId, it.value) }
        if (source.distance == 1) neighbourSenders[source.via] = sender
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
        val hb = ControlMessage.Heartbeat(
            router.epochs, identity.riderName, batteryPct(), loss.drainReports(), sharedLocation(),
            Bytes(peerKeys.ownPublicKey),
        )
        router.broadcast(hb)
    }

    private fun pairCipher(other: Int, outgoing: Boolean, purpose: PairKeys.Purpose): Aead? =
        peerKeys.cipher(router.senderId, other, outgoing, purpose)

    private fun openPrivate(frame: VoiceFrame): ByteArray? {
        if (PrivateVoice.recipientOf(frame.payload) != router.senderId) return null
        val aead = pairCipher(frame.sender, outgoing = false, PairKeys.Purpose.PRIVATE_VOICE) ?: return null
        return PrivateVoice.open(aead, VoiceNonce.build(frame.epoch, frame.sender, frame.seq), frame.payload)
    }

    private fun issueKeyUpdate() {
        val removed = pendingRemovals.take(ControlCodec.MAX_REMOVED)
        val recipients = riders.snapshot(clock.nowMs())
            .filter { !it.lost && it.sender !in removed && peerKeys.has(it.sender) }
            .take(ControlCodec.MAX_GRANTS)
        val newSecret = ByteArray(GroupKeys.SECRET_SIZE).also(keyRandom::nextBytes)
        val nonce = ByteArray(ControlCodec.GRANT_NONCE_SIZE).also(keyRandom::nextBytes)
        val parent = router.keyTag
        val grants = recipients.mapNotNull { r ->
            val aead = pairCipher(r.sender, outgoing = true, PairKeys.Purpose.KEY_UPDATE) ?: return@mapNotNull null
            KeyGrant(r.sender, Bytes(aead.seal(nonce, grantAad(parent, r.sender, removed), newSecret)))
        }
        router.broadcast(ControlMessage.KeyUpdate(removed, Bytes(nonce), grants))
        val members = grants.map { it.recipient }.toSet() + router.senderId
        consider(KeyOffer(router.senderId, parent, removed, members, newSecret))
    }

    private fun onKeyUpdate(source: ControlSource, update: ControlMessage.KeyUpdate) {
        val grant = update.grants.firstOrNull { it.recipient == router.senderId }
        // A grant that does not open was not sealed by the holder of the issuer's announced key.
        val granted = grant?.let { openGrant(source, update, it) ?: return }
        val members = update.grants.map { it.recipient }.toSet() + source.sender
        consider(KeyOffer(source.sender, source.keyTag, update.removed, members, granted))
    }

    private fun openGrant(source: ControlSource, update: ControlMessage.KeyUpdate, grant: KeyGrant): ByteArray? {
        val aead = pairCipher(source.sender, outgoing = false, PairKeys.Purpose.KEY_UPDATE) ?: return null
        val aad = grantAad(source.keyTag, grant.recipient, update.removed)
        return aead.open(update.nonce.value, aad, grant.sealed.value)?.takeIf { it.size == GroupKeys.SECRET_SIZE }
    }

    private fun consider(offer: KeyOffer) {
        val leader = succession.consider(offer, router.keyTag, clock.nowMs()) ?: return
        leader.secret?.let { adopt(it, leader) } // otherwise this phone is out, unless a lower id grants it
    }

    private fun adopt(newSecret: ByteArray, offer: KeyOffer) {
        secret = newSecret.copyOf()
        router.rekey(GroupKeys.derive(newSecret), offer.members)
        val gone = riders.snapshot(clock.nowMs()).filter { it.sender !in offer.members }
        gone.forEach { riders.forget(it.sender) }
        if (privateTarget !in offer.members) privateTarget = null
        val (removed, leftOut) = gone.partition { it.sender in offer.removed }
        events.onGroupKeyChanged(groupSecret, removed.map { it.name }, leftOut.map { it.name })
        heartbeat()
    }

    private fun onRoundSettled(winner: KeyOffer) {
        router.finishRekey()
        if (winner.secret == null) return events.onExcluded(removed = router.senderId in winner.removed)
        pendingRemovals.retainAll(winner.members)
        if (pendingRemovals.isNotEmpty()) issueKeyUpdate()
    }

    private fun linkOf(rider: RiderSnapshot): LinkQuality? {
        if (rider.hops != 1 || rider.lost) return null
        val peer = neighbourSenders.entries.firstOrNull { it.value == rider.sender }?.key ?: return null
        return linkQuality[peer]
    }

    private fun freshFix(): GeoFix? = ownFix?.takeIf { clock.nowMs() - ownFixAtMs < MAX_FIX_AGE_MS }

    private fun sharedLocation(): SharedLocation? =
        freshFix()?.let { SharedLocation(it, ((clock.nowMs() - ownFixAtMs) / 1000).toInt()) }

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
        private const val SAVER_PING_EVERY = 5

        /** How long a key change waits for competing changes and accepts the replaced key. */
        const val REKEY_GRACE_MS = 10_000L

        /** Binds a grant to the key it replaces, its recipient and the riders it removes. */
        private fun grantAad(parentTag: Long, recipient: Int, removed: List<Int>): ByteArray =
            ByteBuffer.allocate(Long.SIZE_BYTES + Short.SIZE_BYTES * (1 + removed.size)).apply {
                putLong(parentTag)
                putShort(recipient.toShort())
                removed.forEach { putShort(it.toShort()) }
            }.array()

        /** Older fixes are not shared or used for distances: at riding speed they are far off. */
        const val MAX_FIX_AGE_MS = 30_000L
    }
}
