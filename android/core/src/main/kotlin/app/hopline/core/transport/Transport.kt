package app.hopline.core.transport

/** Opaque identifier of a directly connected neighbour link, assigned by the transport. */
typealias PeerId = String

/** Coarse state of a transport's radio activity. */
enum class LinkState { IDLE, SEARCHING, CONNECTED }

/** Receives events from a [Transport]. Calls may arrive on any thread the transport chooses. */
interface TransportListener {
    /** A datagram arrived from the direct neighbour [from]. */
    fun onReceive(from: PeerId, bytes: ByteArray)

    /** The set of directly connected neighbours changed. */
    fun onPeersChanged(peers: Set<PeerId>)

    /** The transport's overall state changed. */
    fun onStateChanged(state: LinkState)
}

/**
 * A datagram link to the directly connected neighbours of this phone.
 *
 * Delivery is best effort; ordering is not guaranteed across neighbours.
 */
interface Transport {
    /** Currently connected direct neighbours. */
    val peers: Set<PeerId>

    /** Current overall state. */
    val state: LinkState

    /** Starts discovery/connection and begins delivering events to [listener]. */
    fun start(listener: TransportListener)

    /** Disconnects from all neighbours and stops all radio activity. */
    fun stop()

    /** Sends [bytes] to every neighbour in [to]. Unknown neighbours are ignored. */
    fun send(to: Collection<PeerId>, bytes: ByteArray)
}
