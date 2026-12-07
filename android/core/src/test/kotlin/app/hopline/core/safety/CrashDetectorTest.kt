package app.hopline.core.safety

import java.util.Random
import kotlin.test.Test
import kotlin.test.assertEquals

class CrashDetectorTest {
    private val g = CrashDetector.GRAVITY.toFloat()
    private val random = Random(5)

    /** Runs [seconds] of 50 Hz samples of [z] (m/s²) from [startMs]; returns the times flagged. */
    private fun CrashDetector.feed(startMs: Long, seconds: Int, z: (Long) -> Float): List<Long> =
        (0 until seconds * 50).mapNotNull { i ->
            val t = startMs + i * 20L
            t.takeIf { onSample(t, 0f, 0f, z(t)) }
        }

    private fun riding(): Float = g + (random.nextGaussian() * 3).toFloat()

    private fun lyingStill(): Float = g + (random.nextGaussian() * 0.05).toFloat()

    @Test
    fun `an impact followed by stillness is flagged once`() {
        val d = CrashDetector()
        d.feed(0, 10) { riding() }
        val flagged = d.feed(10_000, 1) { if (it == 10_000L) 6 * g else lyingStill() } +
            d.feed(11_000, 20) { lyingStill() }
        assertEquals(1, flagged.size)
        assertEquals(23_000.0, flagged.single().toDouble(), 100.0)
    }

    @Test
    fun `a pothole while riding on is not a crash`() {
        val d = CrashDetector()
        val flagged = d.feed(0, 30) { if (it == 5_000L) 5 * g else riding() }
        assertEquals(emptyList(), flagged)
    }

    @Test
    fun `a parked phone without an impact is not a crash`() {
        assertEquals(emptyList(), CrashDetector().feed(0, 60) { lyingStill() })
    }
}
