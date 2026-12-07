package app.hopline.core.safety

import app.hopline.core.safety.HelpCall.Action.Broadcast
import app.hopline.core.safety.HelpCall.Action.Say
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertTrue

class HelpCallTest {
    /** Ticks every second from [from] to [to] (exclusive) and collects the broadcasts. */
    private fun HelpCall.run(from: Long, to: Long): List<Pair<Long, HelpCall.Action>> =
        (from until to step 1000).flatMap { t -> tick(t).map { t to it } }

    @Test
    fun `a crash counts down, warns at ten seconds, then calls and repeats`() {
        val call = HelpCall()
        assertTrue(call.onCrash(0).single() is Say)
        assertEquals(30, call.countdownLeftS(0))
        val actions = call.run(1000, 51_000)
        assertEquals(listOf(20_000L to Say("Alerting the group in 10 seconds.")), actions.filter { it.first < 30_000 })
        assertEquals(listOf(30_000L, 40_000L, 50_000L), actions.filter { it.second == Broadcast(true) }.map { it.first })
        assertTrue(call.active)
    }

    @Test
    fun `cancelling the countdown sends nothing to the group`() {
        val call = HelpCall()
        call.onCrash(0)
        assertEquals(listOf<HelpCall.Action>(Say("Crash alert cancelled.")), call.cancel(5_000))
        assertEquals(emptyList(), call.run(6_000, 60_000))
        assertFalse(call.pending)
    }

    @Test
    fun `cancelling an active call tells the group twice`() {
        val call = HelpCall()
        call.callNow(0)
        val cancel = call.cancel(4_000)
        assertEquals(Broadcast(false), cancel.first())
        assertEquals(listOf(7_000L to Broadcast(false)), call.run(5_000, 30_000))
    }

    @Test
    fun `a second crash during a countdown does not restart it`() {
        val call = HelpCall()
        call.onCrash(0)
        assertEquals(emptyList(), call.onCrash(10_000))
        assertEquals(20, call.countdownLeftS(10_000))
    }
}
