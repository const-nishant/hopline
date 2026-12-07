package app.hopline.core.session

import app.hopline.core.audio.AudioFormat
import app.hopline.core.mesh.LossReport

/**
 * Measures, per remote talker, the fraction of voice frames that never arrived during one
 * report period, from gaps in the sequence numbers.
 */
class LossMeter(private val minExpected: Int = 10) {
    private class Window(val epoch: Long, val first: Int) {
        var highest = first
        var received = 0
    }

    private val windows = HashMap<Int, Window>()

    fun record(sender: Int, epoch: Long, seq: Int) {
        val w = windows[sender]?.takeIf { it.epoch == epoch && seq >= it.first }
            ?: Window(epoch, seq).also { windows[sender] = it }
        w.received++
        if (seq > w.highest) w.highest = seq
    }

    /** Returns loss for every talker with enough frames this period, then starts a new period. */
    fun drainReports(): List<LossReport> {
        val reports = windows.mapNotNull { (sender, w) ->
            val expected = w.highest - w.first + 1
            if (expected < minExpected) return@mapNotNull null
            val lost = (expected - w.received).coerceAtLeast(0)
            LossReport(sender, lost * 100 / expected)
        }
        windows.clear()
        return reports
    }
}

/**
 * Chooses the encoder bitrate from loss that other riders report about this phone.
 *
 * Drops to the low rate after loss stays above [degradePct] for [degradeAfterMs]; returns to the
 * high rate after it stays below [recoverPct] for [recoverAfterMs]. Periods with no reports
 * (nobody heard this rider talk) keep the current choice and restart the timers.
 * [forcedLow] (battery saver) holds the low rate whatever the reports say.
 */
class BitratePolicy(
    private val degradePct: Int = 10,
    private val recoverPct: Int = 3,
    private val degradeAfterMs: Long = 5_000,
    private val recoverAfterMs: Long = 10_000,
) {
    @Volatile private var adaptive: Int = AudioFormat.HIGH_BITRATE

    /** Holds the low rate regardless of loss, to save battery. */
    @Volatile var forcedLow: Boolean = false

    /** The rate to encode at now. */
    val bitrate: Int get() = if (forcedLow) AudioFormat.LOW_BITRATE else adaptive

    private var since: Long? = null

    val isLow: Boolean get() = bitrate == AudioFormat.LOW_BITRATE

    /**
     * Feeds the worst loss reported about this rider in the latest period; returns true if the
     * loss-driven rate changed.
     */
    fun update(nowMs: Long, worstLossPct: Int?): Boolean {
        val low = adaptive == AudioFormat.LOW_BITRATE
        val pressing = when {
            worstLossPct == null -> false
            low -> worstLossPct < recoverPct
            else -> worstLossPct > degradePct
        }
        if (!pressing) {
            since = null
            return false
        }
        val start = since ?: nowMs.also { since = it }
        val wait = if (low) recoverAfterMs else degradeAfterMs
        if (nowMs - start < wait) return false
        adaptive = if (low) AudioFormat.HIGH_BITRATE else AudioFormat.LOW_BITRATE
        since = null
        return true
    }
}
