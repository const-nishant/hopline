package app.hopline.core.session

import app.hopline.core.mesh.ControlMessage

/** What the UI shows for one other rider. */
data class RiderSnapshot(
    val sender: Int,
    val name: String,
    val hops: Int,
    val signalBars: Int,
    val batteryPct: Int,
    val talking: Boolean,
    val lost: Boolean,
    val rttMs: Long?,
)

/** A rider went silent long enough to be considered out of range, or came back. */
sealed interface RiderEvent {
    val name: String

    data class Lost(override val name: String) : RiderEvent

    data class Returned(override val name: String) : RiderEvent
}

/**
 * Everyone this phone has heard, built from flooded heartbeats and voice.
 *
 * Signal is estimated from how many of the expected heartbeats arrived recently, since the radio
 * layer exposes no signal strength. A round-trip time over [slowRttMs] to a direct neighbour costs
 * one bar.
 */
class RiderTable(
    private val heartbeatMs: Long = 2_000,
    private val lostAfterMs: Long = 10_000,
    private val talkingHoldMs: Long = 400,
    private val slowRttMs: Long = 400,
) {
    private class Rider(val sender: Int) {
        var name = ""
        var hops = 0
        var batteryPct = 0
        var lastHeard = 0L
        var lastVoice = Long.MIN_VALUE / 2
        var lost = false
        var rttMs: Long? = null
        val beats = ArrayDeque<Long>()
    }

    private val riders = LinkedHashMap<Int, Rider>()

    fun onHeartbeat(nowMs: Long, sender: Int, distance: Int, heartbeat: ControlMessage.Heartbeat) {
        val r = riders.getOrPut(sender) { Rider(sender) }
        r.name = heartbeat.name
        r.hops = distance
        r.batteryPct = heartbeat.batteryPct
        r.lastHeard = nowMs
        r.beats.addLast(nowMs)
        if (distance > 1) r.rttMs = null
    }

    /** Voice only counts for riders already introduced by a heartbeat. */
    fun onVoice(nowMs: Long, sender: Int) {
        val r = riders[sender] ?: return
        r.lastVoice = nowMs
        r.lastHeard = nowMs
    }

    /** The rider's announced name, or null before their first heartbeat. */
    fun nameOf(sender: Int): String? = riders[sender]?.name

    fun onRtt(sender: Int, rttMs: Long) {
        riders[sender]?.rttMs = rttMs
    }

    /** Re-evaluates lost state; returns riders that were just lost or just came back. */
    fun tick(nowMs: Long): List<RiderEvent> = riders.values.mapNotNull { r ->
        val silent = nowMs - r.lastHeard > lostAfterMs
        when {
            silent && !r.lost -> RiderEvent.Lost(r.name).also { r.lost = true }
            !silent && r.lost -> RiderEvent.Returned(r.name).also { r.lost = false }
            else -> null
        }
    }

    fun snapshot(nowMs: Long): List<RiderSnapshot> = riders.values.map { r ->
        while (r.beats.isNotEmpty() && nowMs - r.beats.first() > lostAfterMs) r.beats.removeFirst()
        RiderSnapshot(
            sender = r.sender,
            name = r.name,
            hops = r.hops,
            signalBars = if (r.lost) 0 else bars(r),
            batteryPct = r.batteryPct,
            talking = nowMs - r.lastVoice < talkingHoldMs,
            lost = r.lost,
            rttMs = r.rttMs,
        )
    }

    fun forget(sender: Int) {
        riders.remove(sender)
    }

    private fun bars(r: Rider): Int {
        val expected = lostAfterMs / heartbeatMs
        val ratio = r.beats.size.toDouble() / expected
        val fromBeats = Math.round(ratio.coerceAtMost(1.0) * MAX_BARS).toInt()
        val slow = r.rttMs?.let { it > slowRttMs } == true
        return (fromBeats - if (slow) 1 else 0).coerceIn(0, MAX_BARS)
    }

    companion object {
        const val MAX_BARS = 4
    }
}
