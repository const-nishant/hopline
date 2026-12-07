package app.hopline.core.transport

/** Opaque identifier of a directly connected neighbour link, assigned by the transport. */
typealias PeerId = String

/** Coarse state of a transport's radio activity. */
enum class LinkState { IDLE, SEARCHING, CONNECTED }

/**
 * How much data a neighbour link can carry, as the radio layer reports it. It mostly tells
 * Bluetooth ([LOW]) from Wi-Fi ([HIGH]); it is not signal strength.
 */
enum class LinkQuality { UNKNOWN, LOW, MEDIUM, HIGH }

/** Receives events from a [Transport]. Calls may arrive on any thread the transport chooses. */
interface TransportListener {
    /** A datagram arrived from the direct neighbour [from]. */
    fun onReceive(from: PeerId, bytes: ByteArray)

    /** The set of directly connected neighbours changed. */
    fun onPeersChanged(peers: Set<PeerId>)

    /** The transport's overall state changed. */
    fun onStateChanged(state: LinkState)

    /** The radio layer re-rated the link to [peer]; transports that cannot tell never call this. */
    fun onLinkQuality(peer: PeerId, quality: LinkQuality) = Unit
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

    /** Drops the link to [peer] and does not reconnect to it under the current group tag. */
    fun disconnect(peer: PeerId)

    /** Advertises and accepts [groupTag] from now on. Existing links stay up. */
    fun retag(groupTag: ByteArray)
}
