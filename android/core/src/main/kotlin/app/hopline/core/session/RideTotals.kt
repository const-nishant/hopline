package app.hopline.core.session

import app.hopline.core.audio.AudioFormat
import app.hopline.core.audio.JitterStats

/** What one ride amounted to, shown after it ends. */
data class RideSummary(
    /** Wall-clock start, in milliseconds since the epoch. */
    val startedAtMs: Long,
    val durationS: Long,
    /** Every rider heard during the ride, by name, in the order they were first heard. */
    val riders: List<String>,
    /** The most riders in range at the same moment, not counting this one. */
    val mostRidersAtOnce: Int,
    /** Seconds of this rider's voice sent. */
    val talkS: Int,
    /** Seconds of other riders' voices played. */
    val heardS: Int,
    /** Share of received voice that played cleanly, or null if nothing was heard. */
    val audioQualityPct: Int?,
    /** Battery percentage points used, or null if unknown or the phone was charging. */
    val batteryUsedPct: Int?,
    /** Packets this phone relayed for others. */
    val relayed: Long,
    /** Why the ride ended, when the rider did not leave it: e.g. removed from the group. */
    val endedBecause: String? = null,
)

/**
 * Running totals for [RideSummary], fed once per heartbeat period and per frame sent.
 *
 * Received-audio counts must be the ones drained from the playout for the same period, shared
 * with the metrics log, because draining resets them. Confined to the session thread.
 */
class RideTotals(private val startedAtMs: Long, private val startBatteryPct: Int?) {
    private val names = LinkedHashSet<String>()
    private var mostAtOnce = 0
    private var framesSent = 0
    private var received = JitterStats()
    private var relayed = 0L

    fun onFrameSent() {
        framesSent++
    }

    fun onPeriod(snapshot: SessionSnapshot, drained: JitterStats) {
        snapshot.riders.mapNotNullTo(names) { it.name.ifEmpty { null } }
        mostAtOnce = maxOf(mostAtOnce, snapshot.riders.count { !it.lost })
        received += drained
        relayed = snapshot.relayed
    }

    /** The summary as of [nowMs] (wall clock), with the battery at [batteryPct] if known. */
    fun summary(nowMs: Long, batteryPct: Int?): RideSummary {
        val r = received
        val due = r.played + r.stalled + r.lost + r.late + r.skipped
        val used = if (startBatteryPct != null && batteryPct != null) startBatteryPct - batteryPct else null
        return RideSummary(
            startedAtMs = startedAtMs,
            durationS = (nowMs - startedAtMs).coerceAtLeast(0) / 1000,
            riders = names.toList(),
            mostRidersAtOnce = mostAtOnce,
            talkS = framesSent * AudioFormat.FRAME_MS / 1000,
            heardS = r.played * AudioFormat.FRAME_MS / 1000,
            audioQualityPct = if (due == 0) null else r.played * 100 / due,
            batteryUsedPct = used?.takeIf { it >= 0 },
            relayed = relayed,
        )
    }
}
