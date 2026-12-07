package app.hopline.core.session

import app.hopline.core.audio.AudioFormat
import app.hopline.core.audio.FakeCodec
import app.hopline.core.crypto.GroupKeys
import app.hopline.core.geo.GeoFix
import app.hopline.core.mesh.ControlMessage
import app.hopline.core.mesh.EpochPair
import app.hopline.core.transport.LinkProfile
import app.hopline.core.transport.LinkQuality
import app.hopline.core.transport.SimNetwork
import java.util.Random
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNull
import kotlin.test.assertTrue

class LinkHealthTest {
    @Test
    fun `loss meter reports missing sequence numbers per period`() {
        val meter = LossMeter()
        (0 until 20).filter { it % 4 != 0 }.forEach { meter.record(7, 1, it) }
        val report = meter.drainReports().single()
        assertEquals(7, report.sender)
        assertEquals(21, report.lossPct)
        assertTrue(meter.drainReports().isEmpty(), "period reset")
    }

    @Test
    fun `loss meter ignores tiny samples`() {
        val meter = LossMeter()
        meter.record(1, 1, 0)
        meter.record(1, 1, 3)
        assertTrue(meter.drainReports().isEmpty())
    }

    @Test
    fun `bitrate drops after sustained loss and recovers after sustained quiet`() {
        val policy = BitratePolicy()
        assertEquals(false, policy.update(0, 20))
        assertEquals(false, policy.update(4_000, 20))
        assertEquals(true, policy.update(6_000, 20))
        assertEquals(AudioFormat.LOW_BITRATE, policy.bitrate)

        policy.update(8_000, 1)
        assertEquals(false, policy.update(16_000, 1))
        assertEquals(true, policy.update(18_000, 1))
        assertEquals(AudioFormat.HIGH_BITRATE, policy.bitrate)
    }

    @Test
    fun `battery saver holds the low bitrate until turned off`() {
        val policy = BitratePolicy()
        policy.forcedLow = true
        assertEquals(AudioFormat.LOW_BITRATE, policy.bitrate)
        assertEquals(false, policy.update(0, 0))
        policy.forcedLow = false
        assertEquals(AudioFormat.HIGH_BITRATE, policy.bitrate)
    }

    @Test
    fun `a single good report resets the degrade timer`() {
        val policy = BitratePolicy()
        policy.update(0, 20)
        policy.update(4_000, 0)
        assertEquals(false, policy.update(6_000, 20))
        assertEquals(AudioFormat.HIGH_BITRATE, policy.bitrate)
    }
}

class RiderTableTest {
    private val hb = ControlMessage.Heartbeat(EpochPair(1, 2, 0), "Ravi", 55, emptyList())

    @Test
    fun `heartbeats build the rider list with full signal`() {
        val table = RiderTable()
        (0..4).forEach { table.onHeartbeat(it * 2_000L, 9, 2, hb) }
        val rider = table.snapshot(9_000).single()
        assertEquals("Ravi", rider.name)
        assertEquals(2, rider.hops)
        assertEquals(RiderTable.MAX_BARS, rider.signalBars)
        assertEquals(55, rider.batteryPct)
    }

    @Test
    fun `missing heartbeats lower the signal`() {
        val table = RiderTable()
        table.onHeartbeat(0, 9, 1, hb)
        table.onHeartbeat(8_000, 9, 1, hb)
        assertEquals(2, table.snapshot(9_000).single().signalBars)
    }

    @Test
    fun `silent rider is reported lost once, then returned`() {
        val table = RiderTable()
        table.onHeartbeat(0, 9, 1, hb)
        assertTrue(table.tick(10_000).isEmpty())
        assertEquals(listOf<RiderEvent>(RiderEvent.Lost("Ravi")), table.tick(10_001))
        assertTrue(table.tick(12_000).isEmpty())
        table.onHeartbeat(13_000, 9, 1, hb)
        assertEquals(listOf<RiderEvent>(RiderEvent.Returned("Ravi")), table.tick(13_000))
    }

    @Test
    fun `voice marks a known rider as talking`() {
        val table = RiderTable()
        table.onHeartbeat(0, 9, 1, hb)
        table.onVoice(1_000, 9)
        table.onVoice(1_000, 42)
        assertTrue(table.snapshot(1_100).single().talking)
        assertEquals(false, table.snapshot(2_000).single().talking)
    }
}

/** Full stack (session, router, playout) for several riders on a simulated radio network. */
class SessionSimTest {
    private class Events : SessionEvents {
        val riderEvents = mutableListOf<RiderEvent>()
        val bitrates = mutableListOf<Int>()
        val signals = mutableListOf<Pair<String?, GroupSignal>>()
        val sos = mutableListOf<Pair<String?, Boolean>>()

        override fun onSos(rider: RiderSnapshot, active: Boolean) {
            sos += rider.name to active
        }

        override fun onSignal(riderName: String?, signal: GroupSignal) {
            signals += riderName to signal
        }

        override fun onRiderEvent(event: RiderEvent) {
            riderEvents += event
        }

        override fun onBitrateChanged(bitsPerSecond: Int) {
            bitrates += bitsPerSecond
        }

        val keyChanges = mutableListOf<Triple<ByteArray, List<String>, List<String>>>()
        val excluded = mutableListOf<Boolean>()

        override fun onGroupKeyChanged(secret: ByteArray, removed: List<String>, leftOut: List<String>) {
            keyChanges += Triple(secret, removed, leftOut)
        }

        override fun onExcluded(removed: Boolean) {
            excluded += removed
        }
    }

    private val net = SimNetwork(seed = 11)
    private val secret = ByteArray(GroupKeys.SECRET_SIZE) { 9 }

    private class Rider(val session: Session, val events: Events)

    private fun rider(id: String, sender: Int): Rider {
        val events = Events()
        val identity = SessionIdentity(id, secret, sender, bootId = 1000L + sender)
        val session = Session(net.node(id), identity, FakeCodec(), net, net, Random(sender.toLong()), { 80 }, events)
        return Rider(session, events)
    }

    private fun runPeriodic(riders: List<Rider>, untilMs: Long) {
        var t = 0L
        while (t < untilMs) {
            net.schedule(t) { riders.forEach { it.session.periodic() } }
            t += Session.HEARTBEAT_INTERVAL_MS
        }
    }

    private fun talk(rider: Rider, fromMs: Long, frames: Int) = repeat(frames) { i ->
        net.schedule(fromMs + i * 20L) { rider.session.sendVoice(FakeCodec.packetOf(i + 1)) }
    }

    @Test
    fun `a signal reaches riders two hops away with the sender's name`() {
        val riders = listOf(rider("a", 1), rider("b", 2), rider("c", 3))
        net.chain(listOf("a", "b", "c"))
        riders.forEach { it.session.start() }
        runPeriodic(riders, untilMs = 4_000)
        net.advanceBy(3_000)

        riders[0].session.sendSignal(GroupSignal.REGROUP)
        net.advanceBy(200)

        assertEquals(listOf<Pair<String?, GroupSignal>>("a" to GroupSignal.REGROUP), riders[2].events.signals)
        assertEquals(riders[2].events.signals, riders[1].events.signals)
        assertTrue(riders[0].events.signals.isEmpty(), "no echo to the sender")
    }

    @Test
    fun `link quality is shown for the direct neighbour only`() {
        val riders = listOf(rider("a", 1), rider("b", 2), rider("c", 3))
        net.chain(listOf("a", "b", "c"))
        riders.forEach { it.session.start() }
        runPeriodic(riders, untilMs = 4_000)
        net.advanceBy(3_000)
        net.node("a").reportLinkQuality("b", LinkQuality.HIGH)

        val seen = riders[0].session.snapshot().riders.associateBy { it.name }
        assertEquals(LinkQuality.HIGH, seen.getValue("b").link)
        assertNull(seen.getValue("c").link, "two hops away")

        net.disconnect("a", "b")
        assertTrue(riders[0].session.snapshot().riders.all { it.link == null })
    }

    @Test
    fun `battery saver measures round trips less often but keeps heartbeats`() {
        fun packetsFromA(saver: Boolean): Int {
            val n = SimNetwork(seed = 5)
            val secretHere = ByteArray(GroupKeys.SECRET_SIZE) { 3 }
            val sessions = listOf("a", "b").mapIndexed { i, id ->
                Session(n.node(id), SessionIdentity(id, secretHere, i + 1, 10L + i), FakeCodec(), n, n, Random(i.toLong()), { 80 }, Events())
            }
            n.connect("a", "b")
            sessions[0].batterySaver = saver
            sessions.forEach { it.start() }
            repeat(20) { k -> n.schedule(k * Session.HEARTBEAT_INTERVAL_MS) { sessions.forEach { it.periodic() } } }
            n.advanceBy(39_000)
            assertEquals(RiderTable.MAX_BARS, sessions[1].snapshot().riders.single().signalBars)
            return n.sentCount("a", "b")
        }
        val normal = packetsFromA(saver = false)
        val saver = packetsFromA(saver = true)
        assertEquals(normal - 16, saver, "16 of 20 pings skipped")
    }

    @Test
    fun `shared locations give distance and bearing two hops away`() {
        val riders = listOf(rider("a", 1), rider("b", 2), rider("c", 3))
        net.chain(listOf("a", "b", "c"))
        riders.forEach { it.session.start() }
        riders[0].session.setLocation(GeoFix.of(18.5204, 73.8567, 5f), net.nowMs())
        riders[2].session.setLocation(GeoFix.of(18.5304, 73.8567, 5f), net.nowMs())
        runPeriodic(riders, untilMs = 4_000)
        net.advanceBy(3_000)

        val aSeenFromC = riders[2].session.snapshot().riders.single { it.name == "a" }
        assertEquals(1112.0, aSeenFromC.distanceM!!.toDouble(), 2.0)
        assertEquals(180, aSeenFromC.bearingDeg)
        val aSeenFromB = riders[1].session.snapshot().riders.single { it.name == "a" }
        assertEquals(null, aSeenFromB.distanceM, "b has no position of its own")
        assertTrue(aSeenFromB.locationAgeS!! <= 2)
    }

    @Test
    fun `an sos is reported once per change and carries the position`() {
        val riders = listOf(rider("a", 1), rider("b", 2), rider("c", 3))
        net.chain(listOf("a", "b", "c"))
        riders.forEach { it.session.start() }
        runPeriodic(riders, untilMs = 4_000)
        net.advanceBy(3_000)
        riders[0].session.setLocation(GeoFix.of(18.5204, 73.8567, 5f), net.nowMs())
        riders[2].session.setLocation(GeoFix.of(18.5204, 73.8667, 5f), net.nowMs())

        repeat(3) {
            riders[0].session.sendSos(active = true)
            net.advanceBy(500)
        }
        val during = riders[2].session.snapshot().riders.single { it.name == "a" }
        riders[0].session.sendSos(active = false)
        net.advanceBy(500)

        assertEquals(listOf<Pair<String?, Boolean>>("a" to true, "a" to false), riders[2].events.sos)
        assertTrue(during.sos)
        assertEquals(270, during.bearingDeg)
        assertTrue(riders[2].session.snapshot().riders.none { it.sos })
    }

    @Test
    fun `voice crosses two hops and plays at the far end`() {
        val riders = listOf(rider("a", 1), rider("b", 2), rider("c", 3))
        net.chain(listOf("a", "b", "c"))
        riders.forEach { it.session.start() }
        runPeriodic(riders, untilMs = 10_000)
        net.advanceBy(3_000)

        talk(riders[0], fromMs = 0, frames = 10)
        val played = mutableListOf<Int>()
        repeat(40) {
            net.advanceBy(20)
            riders[2].session.playout.tick()?.let { played += it[0].toInt() }
        }

        assertEquals((1..10).toList(), played.take(10))
        assertTrue(played.drop(10).all { it == 0 }, "only a short concealment tail follows")
        val a = riders[2].session.snapshot().riders.single { it.name == "a" }
        assertEquals(2, a.hops)
        assertTrue(a.signalBars > 0)
    }

    @Test
    fun `after one talkspurt the buffer has adapted to 120 ms of jitter and drops almost nothing`() {
        val riders = listOf(rider("a", 1), rider("b", 2))
        net.connect("a", "b", LinkProfile(delayMs = 30, jitterMs = 120))
        riders.forEach { it.session.start() }
        runPeriodic(riders, untilMs = 20_000)
        net.advanceBy(3_000)

        fun spurt(frames: Int): List<Int> {
            talk(riders[0], fromMs = 0, frames = frames)
            val played = mutableListOf<Int>()
            repeat(frames + 50) {
                net.advanceBy(20)
                riders[1].session.playout.tick()?.let { pcm -> pcm[0].toInt().takeIf { it > 0 }?.let(played::add) }
            }
            return played
        }

        val first = spurt(150)
        val learning = riders[1].session.playout.drainStats()
        val second = spurt(150)
        val adapted = riders[1].session.playout.drainStats()

        assertEquals(first.sorted(), first, "played in order")
        assertTrue(first.size >= 135, "first talkspurt played ${first.size} of 150; $learning")
        assertTrue(second.size >= 148, "adapted talkspurt played ${second.size} of 150; $adapted")
        assertEquals(0, learning.skipped + adapted.skipped)
    }

    @Test
    fun `a rider out of range raises a lost alert, then a returned alert`() {
        val riders = listOf(rider("a", 1), rider("b", 2))
        net.connect("a", "b")
        riders.forEach { it.session.start() }
        runPeriodic(riders, untilMs = 60_000)
        net.advanceBy(5_000)
        net.disconnect("a", "b")
        net.advanceBy(15_000)

        assertEquals(listOf<RiderEvent>(RiderEvent.Lost("a")), riders[1].events.riderEvents)

        net.connect("a", "b")
        net.advanceBy(5_000)
        assertEquals(RiderEvent.Returned("a"), riders[1].events.riderEvents.last())
    }

    @Test
    fun `a rider with a wrong clock produces a skew warning instead of silence`() {
        val skewed = Session(
            net.node("late"), SessionIdentity("late", secret, 9, 9), FakeCodec(), net,
            { net.nowMs() - 20 * 60_000 }, Random(9), { 50 }, Events(),
        )
        val me = rider("me", 1)
        net.connect("late", "me")
        skewed.start()
        me.session.start()
        net.schedule(0) { skewed.periodic() }
        net.advanceBy(1_000)

        assertEquals(-20 * 60_000L - LinkProfile().delayMs, me.session.snapshot().clockSkewMs)
        assertTrue(me.session.snapshot().riders.isEmpty())
        net.advanceBy(11_000)
        assertNull(me.session.snapshot().clockSkewMs, "warning clears once the skewed messages stop")
    }

    @Test
    fun `direct neighbours get a round trip time`() {
        val riders = listOf(rider("a", 1), rider("b", 2))
        net.connect("a", "b", LinkProfile(delayMs = 40))
        riders.forEach { it.session.start() }
        runPeriodic(riders, untilMs = 10_000)
        net.advanceBy(9_000)

        assertEquals(80L, riders[0].session.snapshot().riders.single().rttMs)
    }

    @Test
    fun `talker drops to low bitrate when listeners report heavy loss`() {
        val riders = listOf(rider("a", 1), rider("b", 2))
        net.connect("a", "b", LinkProfile(lossRate = 0.3))
        riders.forEach { it.session.start() }
        runPeriodic(riders, untilMs = 40_000)
        talk(riders[0], fromMs = 2_000, frames = 1_500)
        net.advanceBy(40_000)

        assertEquals(listOf(AudioFormat.LOW_BITRATE), riders[0].events.bitrates)
        assertNull(riders[1].events.bitrates.firstOrNull(), "a listener never changes its own rate")
    }
}
