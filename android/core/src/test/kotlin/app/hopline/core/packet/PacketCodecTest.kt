package app.hopline.core.packet

import kotlin.test.Test
import kotlin.test.assertContentEquals
import kotlin.test.assertEquals
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.test.assertTrue

class PacketCodecTest {
    private val body = ByteArray(40) { it.toByte() }
    private val header = PacketHeader(PacketCodec.VERSION, Flags.KEY_PHASE, sender = 0xBEEF, seq = 0x1234, hops = 3)

    @Test
    fun `round trips header and body`() {
        val bytes = PacketCodec.encode(Packet(header, body))
        assertEquals(PacketCodec.HEADER_SIZE + body.size, bytes.size)

        val decoded = assertNotNull(PacketCodec.decode(bytes))
        assertEquals(header, decoded.header)
        assertContentEquals(body, decoded.body)
    }

    @Test
    fun `wire layout is version flags sender seq hops`() {
        val bytes = PacketCodec.encode(Packet(header, body))
        assertContentEquals(
            byteArrayOf(PacketCodec.VERSION.toByte(), Flags.KEY_PHASE.toByte(), 0xBE.toByte(), 0xEF.toByte(), 0x12, 0x34, 3),
            bytes.copyOf(PacketCodec.HEADER_SIZE),
        )
    }

    @Test
    fun `rejects input too short to hold a tag`() {
        val bytes = PacketCodec.encode(Packet(header, ByteArray(PacketCodec.TAG_SIZE - 1)))
        assertNull(PacketCodec.decode(bytes))
        assertNull(PacketCodec.decode(ByteArray(0)))
    }

    @Test
    fun `rejects oversized input`() {
        assertNull(PacketCodec.decode(ByteArray(PacketCodec.MAX_PACKET_SIZE + 1) { if (it == 0) 1 else 0 }))
    }

    @Test
    fun `rejects other versions, unknown flags and inflated hop counts`() {
        val good = PacketCodec.encode(Packet(header, body))
        assertNull(PacketCodec.decode(good.copyOf().also { it[0] = 1 }))
        assertNull(PacketCodec.decode(good.copyOf().also { it[1] = 0x80.toByte() }))
        assertNull(PacketCodec.decode(good.copyOf().also { it[6] = (PacketCodec.MAX_HOPS + 1).toByte() }))
    }

    @Test
    fun `packets from another protocol version are recognised for the update warning`() {
        val good = PacketCodec.encode(Packet(header, body))
        assertNull(PacketCodec.foreignVersion(good))
        assertEquals(1, PacketCodec.foreignVersion(good.copyOf().also { it[0] = 1 }))
        assertEquals(3, PacketCodec.foreignVersion(good.copyOf().also { it[0] = 3 }))
        assertNull(PacketCodec.foreignVersion(good.copyOf().also { it[0] = 0x47 }), "not a Hopline packet")
        assertNull(PacketCodec.foreignVersion(ByteArray(3)))
    }

    @Test
    fun `private flag is understood and authenticated`() {
        val private = header.copy(flags = Flags.PRIVATE)
        val decoded = assertNotNull(PacketCodec.decode(PacketCodec.encode(Packet(private, body))))
        assertTrue(decoded.header.isPrivate)
        assertEquals(Flags.PRIVATE.toByte(), PacketCodec.aad(private)[1])
    }

    @Test
    fun `aad covers everything except hops`() {
        val aad = PacketCodec.aad(header)
        assertContentEquals(aad, PacketCodec.aad(header.copy(hops = 0)))
        assertContentEquals(PacketCodec.encode(Packet(header, body)).copyOf(6), aad)
    }
}
