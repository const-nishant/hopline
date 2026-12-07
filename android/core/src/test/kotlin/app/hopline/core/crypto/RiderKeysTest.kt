package app.hopline.core.crypto

import java.security.SecureRandom
import kotlin.test.Test
import kotlin.test.assertContentEquals
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNotNull
import kotlin.test.assertNull

class RiderKeysTest {
    private val alice = RiderKeyPair(SecureRandom())
    private val bob = RiderKeyPair(SecureRandom())

    @Test
    fun `both riders derive the same shared secret`() {
        assertEquals(RiderKeyPair.PUBLIC_KEY_SIZE, alice.publicKey.size)
        assertEquals(4, alice.publicKey[0].toInt())
        val ab = assertNotNull(alice.agree(bob.publicKey))
        assertContentEquals(ab, bob.agree(alice.publicKey))
        assertEquals(32, ab.size)
    }

    @Test
    fun `agreeing with the generator point gives the rider's own public x`() {
        val generator = byteArrayOf(4) + hex(
            "6b17d1f2e12c4247f8bce6e563a440f277037d812deb33a0f4a13945d898c296" +
                "4fe342e2fe1a7f9b8ee7eb4a7c0f9e162bce33576b315ececbb6406837bf51f5",
        )
        assertContentEquals(alice.publicKey.copyOfRange(1, 33), alice.agree(generator))
    }

    private fun hex(s: String) = ByteArray(s.length / 2) { s.substring(2 * it, 2 * it + 2).toInt(16).toByte() }

    @Test
    fun `points off the curve or badly encoded are refused`() {
        val offCurve = bob.publicKey.copyOf().also { it[64] = (it[64] + 1).toByte() }
        assertNull(alice.agree(offCurve))
        assertNull(alice.agree(bob.publicKey.copyOf(64)))
        assertNull(alice.agree(bob.publicKey.copyOf().also { it[0] = 2 }))
        assertNull(alice.agree(ByteArray(65).also { it[0] = 4; it.fill(-1, 1) }), "coordinates above the field prime")
    }

    @Test
    fun `pair keys differ by direction and purpose but agree across the two phones`() {
        val shared = assertNotNull(alice.agree(bob.publicKey))
        fun key(purpose: PairKeys.Purpose, from: Int, to: Int, fromKey: ByteArray, toKey: ByteArray) =
            PairKeys.derive(shared, purpose, from, to, fromKey, toKey)
        val aToB = key(PairKeys.Purpose.PRIVATE_VOICE, 1, 2, alice.publicKey, bob.publicKey)
        val bToA = key(PairKeys.Purpose.PRIVATE_VOICE, 2, 1, bob.publicKey, alice.publicKey)
        val aToBUpdate = key(PairKeys.Purpose.KEY_UPDATE, 1, 2, alice.publicKey, bob.publicKey)
        val sharedAtBob = assertNotNull(bob.agree(alice.publicKey))

        assertFalse(aToB.contentEquals(bToA))
        assertFalse(aToB.contentEquals(aToBUpdate))
        assertContentEquals(aToB, PairKeys.derive(sharedAtBob, PairKeys.Purpose.PRIVATE_VOICE, 1, 2, alice.publicKey, bob.publicKey))
    }
}
