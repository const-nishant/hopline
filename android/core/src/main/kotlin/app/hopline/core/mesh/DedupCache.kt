package app.hopline.core.mesh

/**
 * Bounded LRU set of packets already handled, remembering the largest hop budget each was
 * forwarded with.
 *
 * Only verified packets may be recorded, so a forger cannot use it to suppress real traffic.
 */
class DedupCache<K>(private val capacity: Int) {
    private val entries = object : LinkedHashMap<K, Int>(capacity, 0.75f, true) {
        override fun removeEldestEntry(eldest: MutableMap.MutableEntry<K, Int>?) = size > capacity
    }

    val size: Int get() = entries.size

    /** Hop budget recorded for [key], or null if not seen recently. */
    fun hopsFor(key: K): Int? = entries[key]

    fun record(key: K, hops: Int) {
        entries[key] = hops
    }

    fun removeIf(predicate: (K) -> Boolean) {
        entries.keys.removeIf(predicate)
    }

    companion object {
        const val DEFAULT_CAPACITY = 512
    }
}
