package app.hopline.core.crypto

import java.math.BigInteger
import java.security.GeneralSecurityException
import java.security.KeyFactory
import java.security.KeyPair
import java.security.KeyPairGenerator
import java.security.SecureRandom
import java.security.interfaces.ECPublicKey
import java.security.spec.ECFieldFp
import java.security.spec.ECGenParameterSpec
import java.security.spec.ECParameterSpec
import java.security.spec.ECPoint
import java.security.spec.ECPublicKeySpec
import javax.crypto.KeyAgreement

/**
 * This phone's P-256 key pair for one ride. The private key lives only in memory and is dropped
 * with the session, so recorded private talk cannot be opened later, even with the group QR.
 */
class RiderKeyPair(random: SecureRandom) {
    private val pair: KeyPair = KeyPairGenerator.getInstance("EC").run {
        initialize(ECGenParameterSpec("secp256r1"), random)
        generateKeyPair()
    }
    private val params: ECParameterSpec = (pair.public as ECPublicKey).params

    /** Uncompressed point: 0x04 | X(32) | Y(32). */
    val publicKey: ByteArray = encode((pair.public as ECPublicKey).w)

    /**
     * The ECDH shared secret with the holder of [theirPublic], or null if it is not a point on
     * P-256. The point is checked here rather than trusted to the crypto provider.
     */
    fun agree(theirPublic: ByteArray): ByteArray? {
        val point = decode(theirPublic) ?: return null
        return try {
            val key = KeyFactory.getInstance("EC").generatePublic(ECPublicKeySpec(point, params))
            KeyAgreement.getInstance("ECDH").run {
                init(pair.private)
                doPhase(key, true)
                generateSecret()
            }
        } catch (_: GeneralSecurityException) {
            null
        }
    }

    private fun decode(raw: ByteArray): ECPoint? {
        if (raw.size != PUBLIC_KEY_SIZE || raw[0] != UNCOMPRESSED) return null
        val x = BigInteger(1, raw.copyOfRange(1, 1 + COORD_SIZE))
        val y = BigInteger(1, raw.copyOfRange(1 + COORD_SIZE, PUBLIC_KEY_SIZE))
        val curve = params.curve
        val p = (curve.field as ECFieldFp).p
        if (x >= p || y >= p) return null
        val rhs = (x.pow(3) + curve.a * x + curve.b).mod(p)
        return if (y.modPow(TWO, p) == rhs) ECPoint(x, y) else null
    }

    companion object {
        const val PUBLIC_KEY_SIZE = 65
        private const val COORD_SIZE = 32
        private const val UNCOMPRESSED: Byte = 4
        private val TWO = BigInteger.valueOf(2) // BigInteger.TWO is missing before Android 13

        private fun encode(point: ECPoint): ByteArray =
            byteArrayOf(UNCOMPRESSED) + fixed(point.affineX) + fixed(point.affineY)

        /** Big-endian, left-padded to 32 bytes (BigInteger may add a sign byte or drop zeros). */
        private fun fixed(n: BigInteger): ByteArray {
            val bytes = n.toByteArray()
            val out = ByteArray(COORD_SIZE)
            val take = minOf(bytes.size, COORD_SIZE)
            bytes.copyInto(out, COORD_SIZE - take, bytes.size - take, bytes.size)
            return out
        }
    }
}

/**
 * Keys between two riders, derived from their ECDH secret. Each purpose and each direction gets
 * its own key, bound to both rider ids and both public keys, so no two uses ever share one.
 */
object PairKeys {
    enum class Purpose(val label: String) {
        PRIVATE_VOICE("hopline private voice"),
        KEY_UPDATE("hopline key update"),
    }

    private val SALT = "hopline-pair-v1".encodeToByteArray()

    fun derive(
        shared: ByteArray,
        purpose: Purpose,
        from: Int,
        to: Int,
        fromKey: ByteArray,
        toKey: ByteArray,
    ): ByteArray {
        val info = purpose.label.encodeToByteArray() + u16(from) + u16(to) + fromKey + toKey
        return Hkdf.sha256(shared, SALT, info, KEY_SIZE)
    }

    private const val KEY_SIZE = 32

    private fun u16(v: Int) = byteArrayOf((v ushr 8).toByte(), v.toByte())
}
