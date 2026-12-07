package app.hopline.core.audio

import app.hopline.core.audio.FakeCodec.Companion.frameOf
import app.hopline.core.audio.FakeCodec.Companion.packetOf
import kotlin.math.PI
import kotlin.math.sin
import kotlin.random.Random
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertIs
import kotlin.test.assertNull
import kotlin.test.assertTrue

class VoiceGateTest {
    private fun tone(amplitude: Double) = ShortArray(AudioFormat.FRAME_SAMPLES) {
        (amplitude * sin(2 * PI * 440 * it / AudioFormat.SAMPLE_RATE)).toInt().toShort()
    }

    private val noise = Random(1).let { r -> ShortArray(AudioFormat.FRAME_SAMPLES) { r.nextInt(-60, 60).toShort() } }
    private val speech = tone(8000.0)

    @Test
    fun `silence and steady noise never transmit`() {
        val gate = VoiceGate()
        repeat(500) { assertFalse(gate.process(noise)) }
        assertFalse(gate.process(ShortArray(AudioFormat.FRAME_SAMPLES)))
    }

    @Test
    fun `speech opens the gate and it hangs open for 300 ms`() {
        val gate = VoiceGate()
        repeat(50) { gate.process(noise) }
        assertTrue(gate.process(speech))
        repeat(15) { assertTrue(gate.process(noise), "hang frame $it") }
        assertFalse(gate.process(noise))
    }

    @Test
    fun `a long sentence keeps the gate open`() {
        val gate = VoiceGate()
        repeat(50) { gate.process(noise) }
        repeat(500) { assertTrue(gate.process(speech), "frame $it of a 10 s sentence") }
    }

    @Test
    fun `push to talk follows the button, not the voice`() {
        val gate = VoiceGate()
        gate.mode = TalkMode.PUSH_TO_TALK
        assertFalse(gate.process(speech))
        gate.pushToTalkHeld = true
        assertTrue(gate.process(noise))
    }

    @Test
    fun `a smaller margin opens on quieter speech`() {
        val quiet = tone(250.0)
        val sensitive = VoiceGate(marginDb = VoiceGate.MIN_MARGIN_DB)
        val strict = VoiceGate(marginDb = VoiceGate.MAX_MARGIN_DB)
        repeat(200) {
            sensitive.process(noise)
            strict.process(noise)
        }
        assertTrue(sensitive.process(quiet))
        assertFalse(strict.process(quiet))
    }

    @Test
    fun `sensitivity still matters when noise reduction leaves digital silence`() {
        val quiet = tone(100.0) // about -53 dBFS
        val gates = listOf(VoiceGate.MIN_MARGIN_DB, VoiceGate.DEFAULT_MARGIN_DB, VoiceGate.MAX_MARGIN_DB)
            .map { VoiceGate(marginDb = it) }
        val silence = ShortArray(AudioFormat.FRAME_SAMPLES)
        repeat(200) { gates.forEach { g -> g.process(silence) } }
        assertEquals(listOf(true, false, false), gates.map { it.process(quiet) })
    }

    @Test
    fun `the margin is kept within its range`() {
        val gate = VoiceGate()
        gate.marginDb = 40.0
        assertEquals(VoiceGate.MAX_MARGIN_DB, gate.marginDb)
        assertEquals(-44.0, gate.speechFloorDbfs)
    }

    @Test
    fun `the gate listens only when a frame could be sent`() {
        val gate = VoiceGate()
        assertTrue(gate.listening)
        gate.mode = TalkMode.PUSH_TO_TALK
        assertFalse(gate.listening)
        gate.pushToTalkHeld = true
        assertTrue(gate.listening)
        gate.muted = true
        assertFalse(gate.listening)
    }

    @Test
    fun `mute overrides everything`() {
        val gate = VoiceGate()
        gate.muted = true
        assertFalse(gate.process(speech))
        gate.mode = TalkMode.PUSH_TO_TALK
        gate.pushToTalkHeld = true
        assertFalse(gate.process(speech))
    }
}

class JitterBufferTest {
    /**
     * Runs [jb] on a simulated link: at tick t the frames in [arrivals][t] arrive, then one frame
     * is played. Returns one token per tick: P<seq> played, L lost, S stall, - idle.
     */
    private fun run(jb: JitterBuffer, arrivals: List<List<Int>>): List<String> = arrivals.map { batch ->
        batch.forEach { jb.push(it, packetOf(it)) }
        when (val pull = jb.pull()) {
            is Pull.Play -> "P${FakeCodec.valueOf(pull.packet)}"
            is Pull.Lost -> "L"
            Pull.Stall -> "S"
            Pull.Idle -> "-"
        }
    }

    private fun steady(seqs: IntRange) = seqs.map { listOf(it) }

    private fun played(tokens: List<String>) = tokens.filter { it.startsWith("P") }.map { it.drop(1).toInt() }

    @Test
    fun `a steady link plays in order after 60 ms and keeps the minimum depth`() {
        val jb = JitterBuffer()
        val tokens = run(jb, steady(0..9))
        assertEquals(listOf("-", "-", "P0", "P1", "P2"), tokens.take(5))
        assertEquals(3, jb.targetFrames)
    }

    @Test
    fun `reorders frames that arrive out of order`() {
        val jb = JitterBuffer()
        val tokens = run(jb, listOf(listOf(1), listOf(0), listOf(2), listOf(3), listOf(4), emptyList(), emptyList()))
        assertEquals(listOf(0, 1, 2, 3, 4), played(tokens))
    }

    @Test
    fun `a radio stall is waited out and the delayed frames are still played`() {
        val jb = JitterBuffer()
        val arrivals = steady(0..5) + List(4) { emptyList<Int>() } + listOf((6..10).toList()) +
            steady(11..19) + List(12) { emptyList<Int>() }
        val tokens = run(jb, arrivals)

        assertEquals((0..19).toList(), played(tokens))
        assertTrue("S" in tokens)
        assertTrue("L" !in tokens)
        assertEquals(JitterStats(played = 20, stalled = tokens.count { it == "S" }), jb.drainStats())
    }

    @Test
    fun `the depth grows after a burst and relaxes over later talkspurts`() {
        val jb = JitterBuffer()
        run(jb, steady(0..3) + List(3) { emptyList<Int>() } + listOf((4..8).toList()) + List(20) { emptyList<Int>() })
        val grown = jb.targetFrames
        assertTrue(grown > 3, "target was $grown")

        run(jb, List(100) { emptyList<Int>() } + steady(100..110) + List(20) { emptyList<Int>() })
        assertEquals(grown - 1, jb.targetFrames)
    }

    @Test
    fun `a missing frame is reported lost with the next packet for FEC`() {
        val jb = JitterBuffer()
        val arrivals = listOf(listOf(0), listOf(1), listOf(2), emptyList(), listOf(4), listOf(5), listOf(6))
        var lost: Pull.Lost? = null
        arrivals.forEach { batch ->
            batch.forEach { jb.push(it, packetOf(it)) }
            (jb.pull() as? Pull.Lost)?.let { lost = it }
        }
        assertEquals(4, lost?.next?.let(FakeCodec::valueOf))
    }

    @Test
    fun `frames older than what has played are dropped and counted late`() {
        val jb = JitterBuffer()
        run(jb, steady(0..5))
        assertFalse(jb.push(1, packetOf(1)))
        assertEquals(1, jb.drainStats().late)
    }

    @Test
    fun `a talkspurt ends once the buffer has been empty longer than the target`() {
        val jb = JitterBuffer()
        val tokens = run(jb, steady(0..4) + List(8) { emptyList<Int>() })
        assertEquals(listOf("P4", "S", "S", "S", "S", "-"), tokens.subList(6, 12))
        assertEquals(listOf("-", "-", "P40"), run(jb, steady(40..42)))
    }

    @Test
    fun `a backlog beyond twice the largest depth is skipped`() {
        val jb = JitterBuffer()
        run(jb, steady(0..2) + List(10) { emptyList<Int>() })
        jb.drainStats()
        val tokens = run(jb, listOf((3..27).toList()) + List(20) { emptyList<Int>() })
        // The depth grows with the burst to its 10-frame cap; past 20 buffered frames the oldest go.
        assertEquals((14..27).toList(), played(tokens))
        assertEquals(11, jb.drainStats().skipped)
    }
}

class PlayoutTest {
    private fun Playout.feed(sender: Int, value: Int, frames: IntRange) =
        frames.forEach { push(sender, epoch = 1, seq = it, packet = packetOf(value)) }

    @Test
    fun `silence when nobody talks`() {
        assertNull(Playout(FakeCodec()).tick())
    }

    @Test
    fun `mixes up to three talkers and holds back the fourth`() {
        val p = Playout(FakeCodec())
        p.feed(1, 100, 0..9)
        p.feed(2, 20, 0..9)
        p.feed(3, 3, 0..9)
        p.feed(4, 1000, 0..9)

        val mixed = p.tick()
        assertEquals(123, mixed?.get(0)?.toInt())
        assertEquals(AudioFormat.PLAYBACK_FRAME_SAMPLES, mixed?.size, "a full 20 ms at the playback rate")
        assertEquals(listOf(1, 2, 3), p.activeTalkers())
    }

    @Test
    fun `a muted rider is silent and leaves the slot for a fourth talker`() {
        val p = Playout(FakeCodec())
        p.setGain(1, 0f)
        p.feed(1, 100, 0..9)
        p.feed(2, 20, 0..9)
        p.feed(3, 3, 0..9)
        p.feed(4, 1000, 0..9)

        assertEquals(1023, p.tick()?.get(0)?.toInt())
        assertEquals(listOf(2, 3, 4), p.activeTalkers())
    }

    @Test
    fun `a rider's volume scales their voice`() {
        val p = Playout(FakeCodec())
        p.setGain(1, 0.5f)
        p.feed(1, 100, 0..9)
        assertEquals(50, p.tick()?.get(0)?.toInt())
        p.setGain(1, 1f)
        assertEquals(1f, p.gain(1))
    }

    @Test
    fun `the waiting talker is mixed when a slot frees`() {
        val p = Playout(FakeCodec())
        val mixes = List(12) { tick ->
            if (tick < 3) p.push(1, 1, tick, packetOf(100))
            listOf(2 to 20, 3 to 3, 4 to 1000).forEach { (sender, value) -> p.push(sender, 1, tick, packetOf(value)) }
            p.tick()?.get(0)?.toInt()
        }
        assertEquals(123, mixes[4], "first three talkers mixed")
        assertEquals(1023, mixes.last(), "fourth takes the freed slot")
    }

    @Test
    fun `lost frames are recovered with FEC`() {
        val p = Playout(FakeCodec())
        listOf(0, 2).forEach {
            p.push(1, 1, it, packetOf(5))
            assertNull(p.tick())
        }
        p.push(1, 1, 3, packetOf(5))
        assertEquals(5, p.tick()?.get(0)?.toInt())
        assertEquals(FakeCodec.FEC_MARK, p.tick()?.get(0)?.toInt())
    }

    @Test
    fun `a new epoch restarts the sender's sequence space`() {
        val p = Playout(FakeCodec())
        p.feed(1, 5, 1000..1002)
        repeat(3) { p.tick() }
        (0..2).forEach { p.push(1, epoch = 2, seq = it, packet = packetOf(6)) }
        repeat(2) { p.tick() }
        assertEquals(6, p.tick()?.get(0)?.toInt())
    }
}

class MixerTest {
    @Test
    fun `quiet signals add linearly`() {
        assertEquals(300, Mixer.mix(listOf(frameOf(100), frameOf(200)))[0].toInt())
    }

    @Test
    fun `loud sums are limited without wrapping`() {
        val out = Mixer.mix(listOf(frameOf(30000), frameOf(30000), frameOf(30000)))[0].toInt()
        assertTrue(out in 30000..Short.MAX_VALUE.toInt(), "got $out")
        val negative = Mixer.mix(listOf(frameOf(-30000), frameOf(-30000)))[0].toInt()
        assertTrue(negative in Short.MIN_VALUE.toInt()..-30000, "got $negative")
    }

    @Test
    fun `soft limit is monotonic`() {
        val samples = (0..100_000 step 500).map { Mixer.softLimit(it.toDouble()) }
        assertEquals(samples, samples.sorted())
    }
}
