package app.hopline.core.session

import app.hopline.core.crypto.Aead
import app.hopline.core.crypto.PairKeys
import app.hopline.core.crypto.RiderKeyPair

/**
 * Other riders' public keys and the pairwise ciphers derived from them.
 *
 * The first key heard from a sender in one boot is kept; a later boot replaces it. Heartbeats are
 * only sealed with the group key, so a rider holding the group QR and running a modified app could
 * announce a key under another rider's id: this protects private talk and key updates from
 * outsiders and removed riders, not from such an insider.
 */
class PeerKeys(private val own: RiderKeyPair) {
    private class Pinned(val bootId: Long, val publicKey: ByteArray, val shared: ByteArray)

    private data class CacheKey(val me: Int, val other: Int, val outgoing: Boolean, val purpose: PairKeys.Purpose)

    private val pinned = HashMap<Int, Pinned>()
    private val ciphers = HashMap<CacheKey, Aead>()

    val ownPublicKey: ByteArray get() = own.publicKey

    fun announce(sender: Int, bootId: Long, publicKey: ByteArray) {
        val old = pinned[sender]
        if (old != null && bootId <= old.bootId) return
        val shared = own.agree(publicKey) ?: return
        pinned[sender] = Pinned(bootId, publicKey.copyOf(), shared)
        ciphers.keys.removeIf { it.other == sender }
    }

    fun has(sender: Int): Boolean = sender in pinned

    /**
     * The cipher for [purpose] between this phone (now [me]) and [other]: for what this phone
     * sends if [outgoing], else for what it receives. Null until [other] has announced a key.
     */
    fun cipher(me: Int, other: Int, outgoing: Boolean, purpose: PairKeys.Purpose): Aead? {
        val peer = pinned[other] ?: return null
        return ciphers.getOrPut(CacheKey(me, other, outgoing, purpose)) {
            val key = if (outgoing) {
                PairKeys.derive(peer.shared, purpose, me, other, own.publicKey, peer.publicKey)
            } else {
                PairKeys.derive(peer.shared, purpose, other, me, peer.publicKey, own.publicKey)
            }
            Aead(key)
        }
    }
}

/**
 * One key update as this phone sees it.
 *
 * @property parentTag group tag of the key it replaces.
 * @property members riders given the new key, plus the issuer.
 * @property secret the new group secret, or null if this phone was not given it.
 */
class KeyOffer(
    val issuer: Int,
    val parentTag: Long,
    val removed: List<Int>,
    val members: Set<Int>,
    val secret: ByteArray?,
)

/**
 * Picks one successor when riders change the key at the same time.
 *
 * Updates that replace the same key form a round. The one from the lowest rider id wins, so every
 * phone that hears the same updates picks the same key, in whatever order they arrive. The round
 * ends [graceMs] after it began; a rider whose removal lost the round then issues it again on top
 * of the winning key.
 */
class KeySuccession(private val graceMs: Long) {
    private var parent: Long? = null
    private var startedAtMs = 0L
    private var winner: KeyOffer? = null

    /**
     * Adds [offer] to the round for the key tagged [currentTag] (this phone's key now). Returns the
     * offer if it now leads its round, else null: also for offers replacing some other key.
     */
    fun consider(offer: KeyOffer, currentTag: Long, nowMs: Long): KeyOffer? {
        if (offer.parentTag != parent) {
            if (offer.parentTag != currentTag) return null
            parent = currentTag
            startedAtMs = nowMs
            winner = null
        }
        val best = winner
        if (best != null && best.issuer <= offer.issuer) return null
        winner = offer
        return offer
    }

    /** Ends the open round once [graceMs] has passed since it began, returning its winner. */
    fun settle(nowMs: Long): KeyOffer? {
        if (parent == null || nowMs - startedAtMs < graceMs) return null
        parent = null
        return winner.also { winner = null }
    }
}
