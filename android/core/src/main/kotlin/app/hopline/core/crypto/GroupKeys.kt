package app.hopline.core.crypto

import java.security.SecureRandom
import javax.crypto.Mac
import javax.crypto.spec.SecretKeySpec

/**
 * Keys derived from the group secret shared by QR code.
 *
 * @property voiceKey AES-256 key for voice frames (deterministic nonces).
 * @property controlKey AES-256 key for control messages (random nonces), kept separate so the two
 *   nonce schemes can never collide.
 * @property groupTag public 8-byte tag advertised over the radio so phones only connect to their
 *   own group; it reveals nothing about the keys.
 */
class GroupKeys private constructor(
    val voiceKey: ByteArray,
    val controlKey: ByteArray,
    val groupTag: ByteArray,
) {
    companion object {
        const val SECRET_SIZE = 32
        const val GROUP_TAG_SIZE = 8
        private val SALT = "hopline-v1".encodeToByteArray()

        fun newSecret(random: SecureRandom = SecureRandom()): ByteArray =
            ByteArray(SECRET_SIZE).also(random::nextBytes)

        fun derive(secret: ByteArray): GroupKeys {
            require(secret.size == SECRET_SIZE) { "group secret must be $SECRET_SIZE bytes" }
            return GroupKeys(
                voiceKey = Hkdf.sha256(secret, SALT, "voice".encodeToByteArray(), 32),
                controlKey = Hkdf.sha256(secret, SALT, "control".encodeToByteArray(), 32),
                groupTag = Hkdf.sha256(secret, SALT, "group-tag".encodeToByteArray(), GROUP_TAG_SIZE),
            )
        }
    }
}

/** HKDF (RFC 5869) over HMAC-SHA256. */
object Hkdf {
    private const val HASH_LEN = 32

    fun sha256(ikm: ByteArray, salt: ByteArray, info: ByteArray, length: Int): ByteArray {
        require(length in 1..255 * HASH_LEN) { "invalid HKDF output length" }
        val prk = hmac(salt, ikm)
        val out = ByteArray(length)
        var previous = ByteArray(0)
        var offset = 0
        var counter = 1
        while (offset < length) {
            previous = hmac(prk, previous + info + byteArrayOf(counter.toByte()))
            val n = minOf(HASH_LEN, length - offset)
            previous.copyInto(out, offset, 0, n)
            offset += n
            counter++
        }
        return out
    }

    private fun hmac(key: ByteArray, data: ByteArray): ByteArray {
        val mac = Mac.getInstance("HmacSHA256")
        mac.init(SecretKeySpec(key, "HmacSHA256"))
        return mac.doFinal(data)
    }
}
