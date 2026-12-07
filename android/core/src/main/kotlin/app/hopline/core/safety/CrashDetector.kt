package app.hopline.core.safety

import kotlin.math.sqrt

/**
 * Flags a possible crash from accelerometer samples: a hard impact, then, after a settle period, a
 * window in which the phone lies almost still (as on the road), rather than the vibration of
 * riding on. A pothole is followed by riding; a crash usually is not.
 *
 * The thresholds are educated guesses that have not been tuned on real crashes, which is why a
 * detection only starts a cancellable countdown. A dropped phone left on the floor also triggers it.
 */
class CrashDetector(
    private val impactMs2: Double = 4 * GRAVITY,
    private val settleMs: Long = 3_000,
    private val stillWindowMs: Long = 10_000,
    private val stillStdDevMs2: Double = 0.8,
) {
    private var impactAt: Long? = null
    private var count = 0
    private var sum = 0.0
    private var sumSquares = 0.0

    /** Feeds one sample (m/s², time in ms); returns true once per detected crash. */
    fun onSample(timeMs: Long, x: Float, y: Float, z: Float): Boolean {
        val magnitude = sqrt((x * x + y * y + z * z).toDouble())
        if (magnitude >= impactMs2) {
            impactAt = timeMs
            count = 0
            sum = 0.0
            sumSquares = 0.0
            return false
        }
        val since = timeMs - (impactAt ?: return false)
        if (since < settleMs) return false
        count++
        sum += magnitude
        sumSquares += magnitude * magnitude
        if (since < settleMs + stillWindowMs) return false
        impactAt = null
        val mean = sum / count
        return sqrt(maxOf(0.0, sumSquares / count - mean * mean)) < stillStdDevMs2
    }

    companion object {
        const val GRAVITY = 9.81
    }
}
