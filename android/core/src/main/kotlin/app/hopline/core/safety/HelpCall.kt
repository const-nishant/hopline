package app.hopline.core.safety

/**
 * This rider's own call for help.
 *
 * A detected crash starts a countdown the rider can cancel; when it runs out, or when the rider
 * calls for help directly, the call is broadcast and repeated so riders who come into range later
 * still get it. Cancelling broadcasts "OK" twice, a few seconds apart, in case one copy is lost.
 * Drive it with [tick] about once a second; every method returns what to do now.
 */
class HelpCall(
    private val countdownMs: Long = 30_000,
    private val repeatMs: Long = 10_000,
    private val cancelRepeatMs: Long = 3_000,
) {
    sealed interface Action {
        data class Say(val text: String) : Action

        data class Broadcast(val active: Boolean) : Action
    }

    private var countdownEndsAt: Long? = null
    private var nextRepeatAt: Long? = null
    private var cancelRepeatAt: Long? = null
    private var lastWarned: Long? = null

    /** Seconds left before the call goes out, while a crash countdown runs. */
    fun countdownLeftS(nowMs: Long): Int? = countdownEndsAt?.let { ((it - nowMs + 999) / 1000).toInt().coerceAtLeast(0) }

    /** The call has gone out and has not been cancelled. */
    val active: Boolean get() = nextRepeatAt != null

    /** Whether there is anything for the rider to cancel. */
    val pending: Boolean get() = countdownEndsAt != null || active

    fun onCrash(nowMs: Long): List<Action> {
        if (pending) return emptyList()
        countdownEndsAt = nowMs + countdownMs
        return listOf(
            Action.Say("Possible crash. Alerting the group in ${countdownMs / 1000} seconds. Tap I'm OK to cancel."),
        )
    }

    fun callNow(nowMs: Long): List<Action> {
        if (active) return emptyList()
        countdownEndsAt = null
        cancelRepeatAt = null
        nextRepeatAt = nowMs + repeatMs
        return listOf(Action.Broadcast(active = true), Action.Say("Help call sent to the group."))
    }

    fun cancel(nowMs: Long): List<Action> {
        val wasActive = active
        if (!pending) return emptyList()
        countdownEndsAt = null
        nextRepeatAt = null
        if (!wasActive) return listOf(Action.Say("Crash alert cancelled."))
        cancelRepeatAt = nowMs + cancelRepeatMs
        return listOf(Action.Broadcast(active = false), Action.Say("Help call cancelled. The group knows you are OK."))
    }

    fun tick(nowMs: Long): List<Action> {
        countdownEndsAt?.let { endsAt ->
            if (nowMs >= endsAt) return callNow(nowMs)
            val left = countdownLeftS(nowMs)
            if (left == WARNING_S && lastWarned != endsAt) {
                lastWarned = endsAt
                return listOf(Action.Say("Alerting the group in $WARNING_S seconds."))
            }
        }
        nextRepeatAt?.let {
            if (nowMs >= it) {
                nextRepeatAt = nowMs + repeatMs
                return listOf(Action.Broadcast(active = true))
            }
        }
        cancelRepeatAt?.let {
            if (nowMs >= it) {
                cancelRepeatAt = null
                return listOf(Action.Broadcast(active = false))
            }
        }
        return emptyList()
    }

    private companion object {
        const val WARNING_S = 10
    }
}
