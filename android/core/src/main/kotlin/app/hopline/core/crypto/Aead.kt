package app.hopline.core.crypto

import java.security.GeneralSecurityException
import javax.crypto.Cipher
import javax.crypto.spec.GCMParameterSpec
import javax.crypto.spec.SecretKeySpec

/**
 * AES-256-GCM with a 16-byte tag. Not thread-safe: confine each instance to one thread.
 *
 * Callers own nonce uniqueness; see [VoiceNonce] for the voice scheme.
 */
class Aead(key: ByteArray) {
    private val keySpec = SecretKeySpec(key, "AES")
    private val cipher = Cipher.getInstance("AES/GCM/NoPadding")

    fun seal(nonce: ByteArray, aad: ByteArray, plaintext: ByteArray): ByteArray {
        cipher.init(Cipher.ENCRYPT_MODE, keySpec, GCMParameterSpec(TAG_BITS, nonce))
        cipher.updateAAD(aad)
        return cipher.doFinal(plaintext)
    }

    /** Returns the plaintext, or null if the tag does not verify. */
    fun open(nonce: ByteArray, aad: ByteArray, sealed: ByteArray): ByteArray? =
        try {
            cipher.init(Cipher.DECRYPT_MODE, keySpec, GCMParameterSpec(TAG_BITS, nonce))
            cipher.updateAAD(aad)
            cipher.doFinal(sealed)
        } catch (_: GeneralSecurityException) {
            null
        }

    companion object {
        const val NONCE_SIZE = 12
        private const val TAG_BITS = 128
    }
}

/**
 * Voice nonce = epoch(8) | sender(2) | seq(2).
 *
 * The sender draws a fresh random 64-bit epoch at start-up and before its 16-bit seq would wrap,
 * so (epoch, sender, seq) never repeats under the voice key.
 */
object VoiceNonce {
    fun build(epoch: Long, sender: Int, seq: Int): ByteArray {
        val n = ByteArray(Aead.NONCE_SIZE)
        for (i in 0 until 8) n[i] = (epoch ushr (56 - 8 * i)).toByte()
        n[8] = (sender ushr 8).toByte()
        n[9] = sender.toByte()
        n[10] = (seq ushr 8).toByte()
        n[11] = seq.toByte()
        return n
    }
}
