package app.hopline.core.packet

/** Bit flags carried in the second header byte. */
object Flags {
    /** Set on control-plane packets (heartbeat, ping, pong); clear on voice. */
    const val CONTROL = 0x01

    /** Which of the sender's two live epochs encrypted this voice packet. */
    const val KEY_PHASE = 0x02

    /** The sender is currently encoding at the reduced bitrate. */
    const val LOW_BITRATE = 0x04

    /**
     * Voice for one rider only. The group-key layer is still there, so every rider can verify and
     * relay it; inside it is a second layer only the addressed rider can open.
     */
    const val PRIVATE = 0x08

    internal const val KNOWN = CONTROL or KEY_PHASE or LOW_BITRATE or PRIVATE
}

/**
 * Fixed 7-byte header: version(1) flags(1) sender(2) seq(2) hops(1).
 *
 * @property sender 16-bit rider id of the originating phone.
 * @property seq 16-bit sequence number within the sender's current stream.
 * @property hops remaining relay budget; not authenticated because relays decrement it.
 */
data class PacketHeader(
    val version: Int,
    val flags: Int,
    val sender: Int,
    val seq: Int,
    val hops: Int,
) {
    val isControl: Boolean get() = flags and Flags.CONTROL != 0
    val keyPhase: Int get() = if (flags and Flags.KEY_PHASE != 0) 1 else 0
    val isPrivate: Boolean get() = flags and Flags.PRIVATE != 0
}

/** A parsed packet; [body] is the sealed payload including the 16-byte GCM tag. */
class Packet(val header: PacketHeader, val body: ByteArray)

/** Encodes and parses the on-air packet format. */
object PacketCodec {
    /** 2: tagged heartbeat extensions, relaying of unknown control types, private voice. */
    const val VERSION = 2
    const val HEADER_SIZE = 7
    const val TAG_SIZE = 16
    const val MAX_HOPS = 4
    const val MAX_PACKET_SIZE = 1024
    private const val AAD_SIZE = 6

    fun encode(packet: Packet): ByteArray {
        val h = packet.header
        val out = ByteArray(HEADER_SIZE + packet.body.size)
        out[0] = h.version.toByte()
        out[1] = h.flags.toByte()
        putU16(out, 2, h.sender)
        putU16(out, 4, h.seq)
        out[6] = h.hops.toByte()
        packet.body.copyInto(out, HEADER_SIZE)
        return out
    }

    /** Parses [bytes], returning null for anything malformed, oversized or from another version. */
    fun decode(bytes: ByteArray): Packet? {
        if (bytes.size < HEADER_SIZE + TAG_SIZE || bytes.size > MAX_PACKET_SIZE) return null
        val version = u8(bytes, 0)
        val flags = u8(bytes, 1)
        val hops = u8(bytes, 6)
        if (version != VERSION || flags and Flags.KNOWN.inv() != 0 || hops > MAX_HOPS) return null
        val header = PacketHeader(version, flags, u16(bytes, 2), u16(bytes, 4), hops)
        return Packet(header, bytes.copyOfRange(HEADER_SIZE, bytes.size))
    }

    /**
     * The version byte of something shaped like a Hopline packet from another version, or null.
     * Unauthenticated: used only to tell the rider that phones need updating.
     */
    fun foreignVersion(bytes: ByteArray): Int? {
        if (bytes.size < HEADER_SIZE + TAG_SIZE || bytes.size > MAX_PACKET_SIZE) return null
        return u8(bytes, 0).takeIf { it != VERSION && it in 1..MAX_KNOWN_VERSION }
    }

    private const val MAX_KNOWN_VERSION = 15

    /** Authenticated header bytes: everything except the mutable hop count. */
    fun aad(header: PacketHeader): ByteArray {
        val out = ByteArray(AAD_SIZE)
        out[0] = header.version.toByte()
        out[1] = header.flags.toByte()
        putU16(out, 2, header.sender)
        putU16(out, 4, header.seq)
        return out
    }

    private fun u8(b: ByteArray, i: Int) = b[i].toInt() and 0xFF

    private fun u16(b: ByteArray, i: Int) = (u8(b, i) shl 8) or u8(b, i + 1)

    private fun putU16(b: ByteArray, i: Int, v: Int) {
        b[i] = (v ushr 8).toByte()
        b[i + 1] = v.toByte()
    }
}
