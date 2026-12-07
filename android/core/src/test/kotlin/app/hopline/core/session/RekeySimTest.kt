package app.hopline.core.session

import app.hopline.core.audio.FakeCodec
import app.hopline.core.crypto.GroupKeys
import app.hopline.core.mesh.ControlMessage
import app.hopline.core.mesh.ControlSource
import app.hopline.core.mesh.MeshListener
import app.hopline.core.mesh.MeshRouter
import app.hopline.core.mesh.VoiceFrame
import app.hopline.core.transport.LinkState
import app.hopline.core.transport.PeerId
import app.hopline.core.transport.SimNetwork
import java.util.Random
import kotlin.test.Test
import kotlin.test.assertContentEquals
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertTrue

class KeySuccessionTest {
    private fun offer(issuer: Int, parent: Long = 1) =
        KeyOffer(issuer, parent, emptyList(), setOf(issuer), byteArrayOf(issuer.toByte()))

    @Test
    fun `the lowest issuer wins in whatever order updates arrive`() {
        listOf(listOf(5, 3, 9), listOf(9, 5, 3), listOf(3, 9, 5)).forEach { order ->
            val round = KeySuccession(graceMs = 10_000)
            order.forEach { round.consider(offer(it), currentTag = 1, nowMs = 0) }
            assertEquals(3, round.settle(10_000)?.issuer, "order $order")
        }
    }

    @Test
    fun `an update for another key is ignored and a round ends only after the grace time`() {
        val round = KeySuccession(graceMs = 10_000)
        assertEquals(null, round.consider(offer(1, parent = 7), currentTag = 1, nowMs = 0))
        assertEquals(4, round.consider(offer(4), currentTag = 1, nowMs = 0)?.issuer)
        assertEquals(null, round.settle(9_999))
        assertEquals(4, round.settle(10_000)?.issuer)
        assertEquals(null, round.settle(20_000), "nothing left to settle")
    }
}

/** Removing riders, competing key changes and private talk, on the full stack over a simulated radio. */
class RekeySimTest {
    private class Events : SessionEvents {
        val riderEvents = mutableListOf<RiderEvent>()
        val keyChanges = mutableListOf<Triple<ByteArray, List<String>, List<String>>>()
        val excluded = mutableListOf<Boolean>()

        override fun onRiderEvent(event: RiderEvent) {
            riderEvents += event
        }

        override fun onBitrateChanged(bitsPerSecond: Int) = Unit

        override fun onSignal(riderName: String?, signal: GroupSignal) = Unit

        override fun onSos(rider: RiderSnapshot, active: Boolean) = Unit

        override fun onGroupKeyChanged(secret: ByteArray, removed: List<String>, leftOut: List<String>) {
            keyChanges += Triple(secret, removed, leftOut)
        }

        override fun onExcluded(removed: Boolean) {
            excluded += removed
        }
    }

    private class Rider(val name: String, val session: Session, val events: Events) {
        val sender: Int get() = session.snapshot().senderId

        fun sees(): Set<String> = session.snapshot().riders.map { it.name }.toSet()
    }

    /** A phone before 0.6.0: relays and sends heartbeats, but announces no key. */
    private class OldPhone(net: SimNetwork, val name: String, sender: Int) : MeshListener {
        val router = MeshRouter(net.node(name), GroupKeys.derive(SECRET), sender, 1, net, Random(sender.toLong()), this)

        fun heartbeat() = router.broadcast(ControlMessage.Heartbeat(router.epochs, name, 50, emptyList()))

        override fun onVoice(frame: VoiceFrame) = Unit

        override fun onControl(source: ControlSource, message: ControlMessage) = Unit

        override fun onNeighboursChanged(peers: Set<PeerId>) = Unit

        override fun onLinkStateChanged(state: LinkState) = Unit

        override fun onSenderIdCollision() = Unit

        override fun onClockSkew(sender: Int, skewMs: Long) = Unit

        override fun onVersionMismatch(version: Int) = Unit
    }

    private val net = SimNetwork(seed = 21)
    private val everyone = mutableListOf<Rider>()
    private val oldPhones = mutableListOf<OldPhone>()

    private fun rider(name: String, sender: Int): Rider {
        val events = Events()
        val identity = SessionIdentity(name, SECRET, sender, bootId = 500L + sender)
        val session = Session(net.node(name), identity, FakeCodec(), net, net, Random(sender.toLong()), { 70 }, events)
        return Rider(name, session, events).also { everyone += it }
    }

    /** Starts everyone and runs heartbeats for the whole test, so riders know each other first. */
    private fun ride(untilMs: Long = 80_000) {
        everyone.forEach { it.session.start() }
        oldPhones.forEach { it.router.start() }
        var t = 0L
        while (t < untilMs) {
            net.schedule(t) {
                everyone.forEach { it.session.periodic() }
                oldPhones.forEach { it.heartbeat() }
            }
            t += Session.HEARTBEAT_INTERVAL_MS
        }
        net.advanceBy(6_000)
    }

    private fun afterChange() = net.advanceBy(Session.REKEY_GRACE_MS + 2 * Session.HEARTBEAT_INTERVAL_MS)

    private fun played(listener: Rider, talker: Rider, frames: Int): List<Int> {
        repeat(frames) { i -> net.schedule(i * 20L) { talker.session.sendVoice(FakeCodec.packetOf(i + 1)) } }
        val out = mutableListOf<Int>()
        repeat(frames + 30) {
            net.advanceBy(20)
            listener.session.playout.tick()?.let { pcm -> pcm[0].toInt().takeIf { it != 0 }?.let(out::add) }
        }
        return out
    }

    @Test
    fun `removing a rider moves the others to a new key and cuts the removed phone off`() {
        val (a, b, c, x) = listOf(rider("a", 1), rider("b", 2), rider("c", 3), rider("x", 8))
        net.chain(listOf("a", "b", "c"))
        net.connect("b", "x")
        ride()

        a.session.removeRider(x.sender)
        afterChange()

        val secrets = listOf(a, b, c).map { it.session.groupSecret }
        secrets.forEach { assertContentEquals(secrets[0], it) }
        assertFalse(secrets[0].contentEquals(SECRET))
        assertEquals(listOf(true), x.events.excluded, "the removed phone is told")
        assertTrue("x" !in net.node("b").peers, "the removed phone's link is dropped")
        assertContentEquals(GroupKeys.derive(secrets[0]).groupTag, net.node("c").groupTag)
        listOf(a, b, c).forEach { assertEquals(setOf("a", "b", "c") - it.name, it.sees(), it.name) }
        assertEquals(listOf("x"), b.events.keyChanges.single().second)
        assertTrue(listOf(a, b, c).all { it.events.riderEvents.isEmpty() }, "no lost alert for the removed rider")
        assertEquals((1..10).toList(), played(c, a, frames = 10).take(10), "the group still talks")
    }

    @Test
    fun `two riders removing different riders at the same time both succeed`() {
        val all = listOf(rider("a", 1), rider("b", 2), rider("c", 3), rider("x", 8), rider("y", 9))
        val (a, b, c, x, y) = all
        all.forEach { p -> all.filter { it.name > p.name }.forEach { net.connect(p.name, it.name) } }
        ride()

        b.session.removeRider(y.sender)
        a.session.removeRider(x.sender)
        afterChange()
        afterChange()

        listOf(b, c).forEach { assertContentEquals(a.session.groupSecret, it.session.groupSecret) }
        assertEquals(listOf(true), x.events.excluded)
        assertEquals(listOf(true), y.events.excluded)
        assertEquals(setOf("b", "c"), a.sees())
    }

    @Test
    fun `two riders removing the same rider settle on one key`() {
        val all = listOf(rider("a", 1), rider("b", 2), rider("c", 3), rider("x", 8))
        val (a, b, c, x) = all
        net.chain(listOf("a", "c", "b"))
        net.connect("c", "x")
        ride()

        b.session.removeRider(x.sender)
        a.session.removeRider(x.sender)
        afterChange()

        listOf(b, c).forEach { assertContentEquals(a.session.groupSecret, it.session.groupSecret) }
        assertEquals(listOf(true), x.events.excluded)
        assertEquals((1..10).toList(), played(b, a, frames = 10).take(10))
    }

    @Test
    fun `a phone without a key is left out, named, and disconnected`() {
        val (a, b) = listOf(rider("a", 1), rider("b", 2))
        val old = OldPhone(net, "old", 7).also { oldPhones += it }
        net.connect("a", "b")
        net.connect("b", "old")
        ride()
        assertEquals(false, b.session.snapshot().riders.single { it.name == "old" }.hasKey)

        a.session.removeRider(b.sender + 100) // nobody: just change the key
        afterChange()

        assertEquals(listOf("old"), b.events.keyChanges.single().third)
        assertTrue("old" !in net.node("b").peers)
        assertEquals(setOf("a"), b.sees())
    }

    @Test
    fun `private voice plays only at the addressed rider`() {
        val (a, b, c) = listOf(rider("a", 1), rider("b", 2), rider("c", 3))
        net.chain(listOf("a", "b", "c"))
        ride()

        a.session.privateTarget = c.sender
        assertTrue(a.session.snapshot().privateReady)
        val atC = played(c, a, frames = 10)
        val atB = b.session.playout.tick()

        assertEquals((1..10).toList(), atC.take(10))
        assertEquals(null, atB, "the relay in between plays nothing")
        net.schedule(0) { a.session.sendVoice(FakeCodec.packetOf(1)) }
        net.advanceBy(50)
        assertTrue(c.session.snapshot().riders.single { it.name == "a" }.talkingPrivately)
        assertFalse(b.session.snapshot().riders.single { it.name == "a" }.talking)
    }

    @Test
    fun `private talk to a rider whose key is unknown sends nothing at all`() {
        val (a, b) = listOf(rider("a", 1), rider("b", 2))
        net.connect("a", "b")
        ride()

        a.session.privateTarget = 4242
        assertFalse(a.session.snapshot().privateReady)
        assertTrue(played(b, a, frames = 10).isEmpty())
    }

    private companion object {
        val SECRET = ByteArray(GroupKeys.SECRET_SIZE) { 5 }
    }
}
