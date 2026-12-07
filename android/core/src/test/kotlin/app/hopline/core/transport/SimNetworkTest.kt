package app.hopline.core.transport

import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertTrue

class SimNetworkTest {
    private class Recorder : TransportListener {
        val received = mutableListOf<Pair<PeerId, String>>()
        var peers: Set<PeerId> = emptySet()
        var state = LinkState.IDLE

        override fun onReceive(from: PeerId, bytes: ByteArray) {
            received += from to bytes.decodeToString()
        }

        override fun onPeersChanged(peers: Set<PeerId>) {
            this.peers = peers
        }

        override fun onStateChanged(state: LinkState) {
            this.state = state
        }
    }

    @Test
    fun `delivers after link delay, not before`() {
        val net = SimNetwork(seed = 1)
        val a = net.node("a")
        val b = net.node("b")
        val rb = Recorder()
        a.start(Recorder())
        b.start(rb)
        net.connect("a", "b", LinkProfile(delayMs = 30))

        a.send(listOf("b"), "hi".encodeToByteArray())
        net.advanceBy(29)
        assertTrue(rb.received.isEmpty())
        net.advanceBy(1)
        assertEquals(listOf("a" to "hi"), rb.received)
    }

    @Test
    fun `reports peers and state on connect and disconnect`() {
        val net = SimNetwork(seed = 1)
        val ra = Recorder()
        net.node("a").start(ra)
        assertEquals(LinkState.SEARCHING, ra.state)

        net.connect("a", "b")
        assertEquals(setOf("b"), ra.peers)
        assertEquals(LinkState.CONNECTED, ra.state)

        net.disconnect("a", "b")
        assertEquals(emptySet(), ra.peers)
        assertEquals(LinkState.SEARCHING, ra.state)
    }

    @Test
    fun `loss rate drops roughly that fraction of packets`() {
        val net = SimNetwork(seed = 42)
        val rb = Recorder()
        net.node("a").start(Recorder())
        net.node("b").start(rb)
        net.connect("a", "b", LinkProfile(lossRate = 0.3))

        repeat(2000) { net.node("a").send(listOf("b"), byteArrayOf(1)) }
        net.advanceBy(100)

        val delivered = rb.received.size / 2000.0
        assertTrue(delivered in 0.66..0.74, "delivered fraction $delivered")
    }

    @Test
    fun `packets in flight on a removed link are lost`() {
        val net = SimNetwork(seed = 1)
        val rb = Recorder()
        net.node("a").start(Recorder())
        net.node("b").start(rb)
        net.connect("a", "b", LinkProfile(delayMs = 50))

        net.node("a").send(listOf("b"), byteArrayOf(1))
        net.advanceBy(10)
        net.disconnect("a", "b")
        net.advanceBy(100)

        assertTrue(rb.received.isEmpty())
    }
}

class BackoffTest {
    @Test
    fun `delays double up to the cap with bounded jitter, and reset`() {
        val backoff = Backoff(java.util.Random(3))
        val bases = listOf(1_000L, 2_000, 4_000, 8_000, 16_000, 30_000, 30_000)
        bases.forEach { base ->
            val delay = backoff.nextDelayMs()
            assertTrue(delay in base..base + base / 4, "delay $delay for base $base")
        }
        backoff.reset()
        assertTrue(backoff.nextDelayMs() in 1_000L..1_250L)
    }
}
