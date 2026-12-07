package app.hopline.core.transport

import app.hopline.core.Clock
import java.util.PriorityQueue
import kotlin.random.Random

/** Impairments applied to one undirected simulated link. */
data class LinkProfile(
    val lossRate: Double = 0.0,
    val delayMs: Long = 5,
    val jitterMs: Long = 0,
)

/**
 * A deterministic, single-threaded network simulator driven by a virtual clock.
 *
 * Nodes are [SimTransport]s joined by undirected links with configurable loss, delay and jitter.
 * Nothing happens until [advanceBy] is called, so tests never sleep.
 */
class SimNetwork(seed: Long) : Clock {
    private class Event(val at: Long, val order: Long, val action: () -> Unit)

    private val random = Random(seed)
    private val queue = PriorityQueue<Event>(compareBy<Event>({ it.at }, { it.order }))
    private val nodes = LinkedHashMap<PeerId, SimTransport>()
    private val links = HashMap<Set<PeerId>, LinkProfile>()
    private val sent = HashMap<Pair<PeerId, PeerId>, Int>()
    private var now = 0L
    private var order = 0L

    override fun nowMs(): Long = now

    /** Returns the node called [id], creating it on first use. */
    fun node(id: PeerId): SimTransport = nodes.getOrPut(id) { SimTransport(id, this) }

    /** Creates or replaces the link between [a] and [b]. */
    fun connect(a: PeerId, b: PeerId, profile: LinkProfile = LinkProfile()) {
        require(a != b) { "a node cannot link to itself" }
        val isNew = links.put(setOf(a, b), profile) == null
        if (isNew) notifyPeers(a, b)
    }

    /** Removes the link between [a] and [b]; packets in flight on it are lost. */
    fun disconnect(a: PeerId, b: PeerId) {
        if (links.remove(setOf(a, b)) != null) notifyPeers(a, b)
    }

    /** Links every consecutive pair of [ids] into a chain. */
    fun chain(ids: List<PeerId>, profile: LinkProfile = LinkProfile()) {
        ids.zipWithNext().forEach { (a, b) -> connect(a, b, profile) }
    }

    /** Runs [action] after [delayMs] of virtual time. */
    fun schedule(delayMs: Long, action: () -> Unit) {
        queue.add(Event(now + delayMs, order++, action))
    }

    /** Processes every event due within the next [ms] of virtual time. */
    fun advanceBy(ms: Long) {
        val end = now + ms
        while (true) {
            val next = queue.peek() ?: break
            if (next.at > end) break
            queue.poll()
            now = next.at
            next.action()
        }
        now = end
    }

    /** Number of packets [from] has handed to the link towards [to], before loss. */
    fun sentCount(from: PeerId, to: PeerId): Int = sent[from to to] ?: 0

    internal fun peersOf(id: PeerId): Set<PeerId> =
        links.keys.filter { id in it }.map { key -> key.first { it != id } }.toSet()

    internal fun transmit(from: PeerId, to: PeerId, bytes: ByteArray) {
        val key = setOf(from, to)
        val profile = links[key] ?: return
        sent.merge(from to to, 1, Int::plus)
        if (random.nextDouble() < profile.lossRate) return
        val delay = profile.delayMs + if (profile.jitterMs > 0) random.nextLong(profile.jitterMs + 1) else 0
        val copy = bytes.copyOf()
        schedule(delay) {
            if (links.containsKey(key)) nodes[to]?.deliver(from, copy)
        }
    }

    private fun notifyPeers(a: PeerId, b: PeerId) {
        nodes[a]?.peersChanged()
        nodes[b]?.peersChanged()
    }
}

/** One simulated phone's transport inside a [SimNetwork]. */
class SimTransport internal constructor(
    val id: PeerId,
    private val network: SimNetwork,
) : Transport {
    private var listener: TransportListener? = null

    override val peers: Set<PeerId> get() = network.peersOf(id)

    override val state: LinkState
        get() = when {
            listener == null -> LinkState.IDLE
            peers.isEmpty() -> LinkState.SEARCHING
            else -> LinkState.CONNECTED
        }

    override fun start(listener: TransportListener) {
        this.listener = listener
        listener.onStateChanged(state)
        listener.onPeersChanged(peers)
    }

    override fun stop() {
        listener = null
    }

    override fun send(to: Collection<PeerId>, bytes: ByteArray) {
        if (listener == null) return
        to.forEach { network.transmit(id, it, bytes) }
    }

    /** The group tag this node advertises; the simulator links nodes by hand and ignores it. */
    var groupTag: ByteArray? = null
        private set

    override fun disconnect(peer: PeerId) = network.disconnect(id, peer)

    override fun retag(groupTag: ByteArray) {
        this.groupTag = groupTag.copyOf()
    }

    /** Reports a re-rated link to [peer], as a radio would after switching medium. */
    fun reportLinkQuality(peer: PeerId, quality: LinkQuality) {
        listener?.onLinkQuality(peer, quality)
    }

    internal fun deliver(from: PeerId, bytes: ByteArray) {
        listener?.onReceive(from, bytes)
    }

    internal fun peersChanged() {
        val current = listener ?: return
        current.onPeersChanged(peers)
        current.onStateChanged(state)
    }
}
