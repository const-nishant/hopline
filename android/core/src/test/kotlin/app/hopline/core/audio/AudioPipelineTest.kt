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
    private fun JitterBuffer.playedValue(): Int? = (pull() as? Pull.Play)?.packet?.let(FakeCodec::valueOf)

    @Test
    fun `waits for the target depth, then plays in order`() {
        val jb = JitterBuffer()
        jb.push(10, packetOf(10))
        jb.push(11, packetOf(11))
        assertIs<Pull.Idle>(jb.pull())
        jb.push(12, packetOf(12))
        assertEquals(listOf(10, 11, 12), List(3) { jb.playedValue() })
    }

    @Test
    fun `reorders frames that arrive out of order`() {
        val jb = JitterBuffer()
        listOf(3, 1, 2).forEach { jb.push(it, packetOf(it)) }
        assertEquals(listOf(1, 2, 3), List(3) { jb.playedValue() })
    }

    @Test
    fun `a short burst plays after waiting the target time`() {
        val jb = JitterBuffer()
        jb.push(0, packetOf(0))
        assertIs<Pull.Idle>(jb.pull())
        assertIs<Pull.Idle>(jb.pull())
        assertEquals(0, jb.playedValue())
    }

    @Test
    fun `a gap is reported lost with the next packet for FEC`() {
        val jb = JitterBuffer()
        listOf(0, 2, 3).forEach { jb.push(it, packetOf(it)) }
        assertEquals(0, jb.playedValue())
        val lost = assertIs<Pull.Lost>(jb.pull())
        assertEquals(2, lost.next?.let(FakeCodec::valueOf))
        assertEquals(2, jb.playedValue())
    }

    @Test
    fun `late frames are dropped instead of queued`() {
        val jb = JitterBuffer()
        listOf(0, 1, 2).forEach { jb.push(it, packetOf(it)) }
        repeat(3) { jb.pull() }
        assertFalse(jb.push(1, packetOf(1)))
        assertFalse(jb.push(2, packetOf(2)))
    }

    @Test
    fun `a backlog beyond 100 ms is skipped back to the target depth`() {
        val jb = JitterBuffer()
        listOf(0, 1, 2).forEach { jb.push(it, packetOf(it)) }
        assertEquals(0, jb.playedValue())
        (3..9).forEach { jb.push(it, packetOf(it)) }
        assertEquals(listOf(7, 8, 9), List(3) { jb.playedValue() })
    }

    @Test
    fun `talkspurt ends after three empty ticks and the next one restarts cleanly`() {
        val jb = JitterBuffer()
        listOf(0, 1, 2).forEach { jb.push(it, packetOf(it)) }
        repeat(3) { jb.pull() }
        assertIs<Pull.Lost>(jb.pull())
        assertIs<Pull.Lost>(jb.pull())
        assertIs<Pull.Idle>(jb.pull())
        listOf(40, 41, 42).forEach { jb.push(it, packetOf(it)) }
        assertEquals(40, jb.playedValue())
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
        assertEquals(listOf(1, 2, 3), p.activeTalkers())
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
        listOf(0, 2, 3).forEach { p.push(1, 1, it, packetOf(5)) }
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
