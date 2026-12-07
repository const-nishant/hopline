package app.hopline.core.session

import app.hopline.core.audio.JitterStats
import app.hopline.core.transport.LinkState
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNull

class RideTotalsTest {
    private fun rider(sender: Int, name: String, lost: Boolean = false) =
        RiderSnapshot(sender, name, 1, 4, 80, talking = false, lost = lost, rttMs = null)

    private fun snapshot(vararg riders: RiderSnapshot, relayed: Long = 0) =
        SessionSnapshot(LinkState.CONNECTED, 1, 1, riders.toList(), 16_000, relayed, null, null)

    @Test
    fun `a ride sums who was heard, talk time, audio quality and battery`() {
        val totals = RideTotals(startedAtMs = 1_000_000, startBatteryPct = 90)
        repeat(150) { totals.onFrameSent() }
        totals.onPeriod(snapshot(rider(1, "Asha")), JitterStats(played = 90, lost = 10))
        totals.onPeriod(snapshot(rider(1, "Asha"), rider(2, "Ravi"), relayed = 40), JitterStats(played = 100))
        totals.onPeriod(snapshot(rider(1, "Asha", lost = true), rider(2, "Ravi"), relayed = 40), JitterStats())

        val summary = totals.summary(nowMs = 1_000_000 + 3_600_000, batteryPct = 78)
        assertEquals(3_600, summary.durationS)
        assertEquals(listOf("Asha", "Ravi"), summary.riders)
        assertEquals(2, summary.mostRidersAtOnce)
        assertEquals(3, summary.talkS)
        assertEquals(3, summary.heardS)
        assertEquals(95, summary.audioQualityPct)
        assertEquals(12, summary.batteryUsedPct)
        assertEquals(40, summary.relayed)
    }

    @Test
    fun `nothing heard and a charging phone leave those fields empty`() {
        val totals = RideTotals(startedAtMs = 0, startBatteryPct = 50)
        val summary = totals.summary(nowMs = 60_000, batteryPct = 55)
        assertNull(summary.audioQualityPct)
        assertNull(summary.batteryUsedPct)
        assertEquals(emptyList(), summary.riders)
    }
}
