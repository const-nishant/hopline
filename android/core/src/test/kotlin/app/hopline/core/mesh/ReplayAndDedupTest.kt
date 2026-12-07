package app.hopline.core.mesh

import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNull
import kotlin.test.assertTrue

class ReplayAndDedupTest {
    @Test
    fun `replay window accepts each index once`() {
        val w = ReplayWindow()
        assertTrue(w.accept(5))
        assertFalse(w.accept(5))
        assertTrue(w.accept(6))
        assertFalse(w.accept(6))
    }

    @Test
    fun `replay window accepts late indices inside the window only`() {
        val w = ReplayWindow()
        assertTrue(w.accept(100))
        assertTrue(w.accept(90))
        assertFalse(w.accept(90))
        assertTrue(w.accept(100L - ReplayWindow.WIDTH + 1))
        assertFalse(w.accept(100 - ReplayWindow.WIDTH.toLong()))
    }

    @Test
    fun `replay window survives large jumps`() {
        val w = ReplayWindow()
        assertTrue(w.accept(1))
        assertTrue(w.accept(10_000))
        assertFalse(w.accept(1))
        assertTrue(w.accept(9_999))
    }

    @Test
    fun `control guard rejects older boots and repeated counters`() {
        val g = ControlReplayGuard()
        assertTrue(g.accept(sender = 1, bootId = 10, counter = 1))
        assertFalse(g.accept(sender = 1, bootId = 10, counter = 1))
        assertTrue(g.accept(sender = 1, bootId = 11, counter = 1), "new boot restarts counters")
        assertFalse(g.accept(sender = 1, bootId = 10, counter = 2), "old boot is replay")
        assertTrue(g.accept(sender = 2, bootId = 10, counter = 1), "senders are independent")
    }

    @Test
    fun `dedup evicts the least recently used entry beyond capacity`() {
        val cache = DedupCache<Int>(DedupCache.DEFAULT_CAPACITY)
        repeat(DedupCache.DEFAULT_CAPACITY) { cache.record(it, 4) }
        cache.hopsFor(0)
        cache.record(DedupCache.DEFAULT_CAPACITY, 4)

        assertEquals(DedupCache.DEFAULT_CAPACITY, cache.size)
        assertEquals(4, cache.hopsFor(0), "recently touched entry kept")
        assertNull(cache.hopsFor(1), "oldest untouched entry evicted")
    }

    @Test
    fun `dedup remembers the best hop budget`() {
        val cache = DedupCache<String>(4)
        cache.record("a", 1)
        cache.record("a", 3)
        assertEquals(3, cache.hopsFor("a"))
        cache.removeIf { it == "a" }
        assertNull(cache.hopsFor("a"))
    }

    @Test
    fun `epoch book resets the replay window when an epoch changes`() {
        val book = EpochBook()
        book.announce(7, EpochPair(100, 200, 0))
        assertTrue(book.acceptSeq(7, 0, 3))
        assertFalse(book.acceptSeq(7, 0, 3))

        assertEquals(listOf(0), book.announce(7, EpochPair(101, 200, 0)))
        assertTrue(book.acceptSeq(7, 0, 3), "fresh window for the new epoch")
        assertEquals(emptyList(), book.announce(7, EpochPair(101, 200, 1)))
    }

    @Test
    fun `epoch book rejects senders it has no epoch for`() {
        val book = EpochBook()
        assertNull(book.epoch(3, 0))
        assertFalse(book.acceptSeq(3, 0, 0))
    }
}
