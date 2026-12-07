package app.hopline.core.crypto

import app.hopline.core.mesh.OutboundStream
import app.hopline.core.packet.PacketCodec
import app.hopline.core.packet.PacketHeader
import java.util.Random
import kotlin.test.Test
import kotlin.test.assertContentEquals
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNotEquals
import kotlin.test.assertNull

class CryptoTest {
    private val keys = GroupKeys.derive(ByteArray(GroupKeys.SECRET_SIZE) { 7 })
    private val header = PacketHeader(PacketCodec.VERSION, 0, sender = 42, seq = 9, hops = 4)
    private val nonce = VoiceNonce.build(epoch = 0x0102030405060708, sender = 42, seq = 9)
    private val voice = "opus-frame".encodeToByteArray()

    @Test
    fun `hkdf matches RFC 5869 test case 1`() {
        val ikm = ByteArray(22) { 0x0b }
        val salt = ByteArray(13) { it.toByte() }
        val info = ByteArray(10) { (0xf0 + it).toByte() }
        val okm = Hkdf.sha256(ikm, salt, info, 42)
        assertEquals(
            "3cb25f25faacd57a90434f64d0362f2a2d2d0a90cf1a5a4c5db02d56ecc4c5bf34007208d5b887185865",
            okm.toHex(),
        )
    }

    @Test
    fun `derived keys are distinct and deterministic`() {
        val again = GroupKeys.derive(ByteArray(GroupKeys.SECRET_SIZE) { 7 })
        assertContentEquals(keys.voiceKey, again.voiceKey)
        assertFalse(keys.voiceKey.contentEquals(keys.controlKey))
        assertEquals(GroupKeys.GROUP_TAG_SIZE, keys.groupTag.size)
    }

    @Test
    fun `voice nonce is epoch then sender then seq`() {
        assertEquals("0102030405060708002a0009", nonce.toHex())
    }

    @Test
    fun `seal then open returns the plaintext`() {
        val aead = Aead(keys.voiceKey)
        val sealed = aead.seal(nonce, PacketCodec.aad(header), voice)
        assertEquals(voice.size + PacketCodec.TAG_SIZE, sealed.size)
        assertContentEquals(voice, Aead(keys.voiceKey).open(nonce, PacketCodec.aad(header), sealed))
    }

    @Test
    fun `tampering with header, body or tag is rejected`() {
        val sealed = Aead(keys.voiceKey).seal(nonce, PacketCodec.aad(header), voice)
        val opener = Aead(keys.voiceKey)

        assertNull(opener.open(nonce, PacketCodec.aad(header.copy(seq = 10)), sealed))
        assertNull(opener.open(nonce, PacketCodec.aad(header.copy(sender = 43)), sealed))
        assertNull(opener.open(nonce, PacketCodec.aad(header), sealed.flip(0)))
        assertNull(opener.open(nonce, PacketCodec.aad(header), sealed.flip(sealed.size - 1)))
    }

    @Test
    fun `wrong key or nonce is rejected`() {
        val sealed = Aead(keys.voiceKey).seal(nonce, PacketCodec.aad(header), voice)
        assertNull(Aead(keys.controlKey).open(nonce, PacketCodec.aad(header), sealed))
        assertNull(Aead(keys.voiceKey).open(VoiceNonce.build(1, 42, 9), PacketCodec.aad(header), sealed))
    }

    @Test
    fun `a relay changing hops does not break authentication`() {
        val sealed = Aead(keys.voiceKey).seal(nonce, PacketCodec.aad(header), voice)
        val relayed = header.copy(hops = 1)
        assertContentEquals(voice, Aead(keys.voiceKey).open(nonce, PacketCodec.aad(relayed), sealed))
    }

    @Test
    fun `nonces never repeat across sequence wrap and epoch rotation`() {
        val stream = OutboundStream(Random(1))
        val seen = HashSet<String>()
        repeat(3 * (OutboundStream.MAX_SEQ + 1)) {
            val slot = stream.next()
            val added = seen.add(VoiceNonce.build(slot.epoch, 42, slot.seq).toHex())
            if (!added) error("nonce repeated at frame $it")
        }
    }

    @Test
    fun `stream switches to the pre-announced slot when seq would wrap`() {
        val stream = OutboundStream(Random(1))
        repeat(OutboundStream.MAX_SEQ + 1) { stream.next() }
        val announced = stream.announcement
        val after = stream.next()

        assertEquals(1, after.keyPhase)
        assertEquals(0, after.seq)
        assertEquals(announced.slot1, after.epoch)
        repeat(OutboundStream.REFRESH_AT) { stream.next() }
        assertNotEquals(announced.slot0, stream.announcement.slot0, "idle slot refreshed halfway")
    }

    private fun ByteArray.flip(i: Int) = copyOf().also { it[i] = (it[i].toInt() xor 1).toByte() }

    private fun ByteArray.toHex() = joinToString("") { "%02x".format(it) }
}
