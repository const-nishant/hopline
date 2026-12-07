package app.hopline.core.mesh

import app.hopline.core.crypto.Aead
import app.hopline.core.packet.PacketCodec

/** Where a private frame goes and the sender→recipient key that seals it. */
class PrivateTarget(val recipient: Int, val aead: Aead)

/**
 * The inner layer of a private voice frame: recipient(2) | AES-GCM(opus) under the key from the
 * sender to that recipient, with the recipient id as associated data. The outer group-key layer
 * still wraps it, so every rider can verify and relay the frame but only the recipient can play it.
 *
 * The inner layer reuses the frame's voice nonce. That is safe because the inner key belongs to
 * one sender and one recipient, and the sender's voice nonces never repeat.
 */
object PrivateVoice {
    private const val RECIPIENT_SIZE = 2
    const val OVERHEAD = RECIPIENT_SIZE + PacketCodec.TAG_SIZE

    fun seal(target: PrivateTarget, nonce: ByteArray, payload: ByteArray): ByteArray {
        val recipient = u16(target.recipient)
        return recipient + target.aead.seal(nonce, recipient, payload)
    }

    /** The rider a private frame's inner layer is addressed to, or null if it is too short. */
    fun recipientOf(body: ByteArray): Int? {
        if (body.size < OVERHEAD) return null
        return ((body[0].toInt() and 0xFF) shl 8) or (body[1].toInt() and 0xFF)
    }

    /** The opus payload, or null if [aead] is not the key it was sealed under. */
    fun open(aead: Aead, nonce: ByteArray, body: ByteArray): ByteArray? {
        if (body.size < OVERHEAD) return null
        val recipient = body.copyOfRange(0, RECIPIENT_SIZE)
        return aead.open(nonce, recipient, body.copyOfRange(RECIPIENT_SIZE, body.size))
    }

    private fun u16(v: Int) = byteArrayOf((v ushr 8).toByte(), v.toByte())
}
