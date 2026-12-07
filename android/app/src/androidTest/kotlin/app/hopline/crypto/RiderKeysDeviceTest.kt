package app.hopline.crypto

import androidx.test.ext.junit.runners.AndroidJUnit4
import app.hopline.core.crypto.Aead
import app.hopline.core.crypto.Hkdf
import app.hopline.core.crypto.PairKeys
import app.hopline.core.crypto.RiderKeyPair
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test
import org.junit.runner.RunWith
import java.security.SecureRandom

/** P-256, HKDF and AES-GCM on the phone's own crypto provider, which the JVM tests cannot cover. */
@RunWith(AndroidJUnit4::class)
class RiderKeysDeviceTest {
    private val alice = RiderKeyPair(SecureRandom())
    private val bob = RiderKeyPair(SecureRandom())

    @Test
    fun ecdhAgreesAndRefusesPointsOffTheCurve() {
        val shared = checkNotNull(alice.agree(bob.publicKey))
        assertArrayEquals(shared, bob.agree(alice.publicKey))
        val offCurve = bob.publicKey.copyOf().also { it[64] = (it[64] + 1).toByte() }
        assertNull(alice.agree(offCurve))
    }

    @Test
    fun agreeingWithTheGeneratorGivesOwnPublicX() {
        // d·G has the x coordinate of the public key d·G: a fixed check of the provider's ECDH.
        val shared = checkNotNull(alice.agree(P256_GENERATOR))
        assertArrayEquals(alice.publicKey.copyOfRange(1, 33), shared)
    }

    @Test
    fun hkdfMatchesRfc5869() {
        val okm = Hkdf.sha256(ByteArray(22) { 0x0b }, ByteArray(13) { it.toByte() }, ByteArray(10) { (0xf0 + it).toByte() }, 42)
        assertEquals(
            "3cb25f25faacd57a90434f64d0362f2a2d2d0a90cf1a5a4c5db02d56ecc4c5bf34007208d5b887185865",
            okm.joinToString("") { "%02x".format(it) },
        )
    }

    @Test
    fun aPairKeySealsWhatTheOtherPhoneOpens() {
        val atAlice = PairKeys.derive(alice.agree(bob.publicKey)!!, PairKeys.Purpose.KEY_UPDATE, 1, 2, alice.publicKey, bob.publicKey)
        val atBob = PairKeys.derive(bob.agree(alice.publicKey)!!, PairKeys.Purpose.KEY_UPDATE, 1, 2, alice.publicKey, bob.publicKey)
        val nonce = ByteArray(12) { 3 }
        val sealed = Aead(atAlice).seal(nonce, byteArrayOf(9), ByteArray(32) { 1 })
        assertArrayEquals(ByteArray(32) { 1 }, Aead(atBob).open(nonce, byteArrayOf(9), sealed))
    }

    private companion object {
        val P256_GENERATOR: ByteArray = byteArrayOf(4) + hex(
            "6b17d1f2e12c4247f8bce6e563a440f277037d812deb33a0f4a13945d898c296" +
                "4fe342e2fe1a7f9b8ee7eb4a7c0f9e162bce33576b315ececbb6406837bf51f5",
        )

        fun hex(s: String) = ByteArray(s.length / 2) { s.substring(2 * it, 2 * it + 2).toInt(16).toByte() }
    }
}
