package app.hopline.core.mesh

/**
 * Sliding anti-replay window over a monotonically increasing index (RFC 4303 style).
 *
 * Accepts each index at most once, and rejects anything more than [WIDTH] behind the highest
 * index seen.
 */
class ReplayWindow {
    private var highest = -1L
    private var seen = 0L

    /** Returns true and records [index] if it is new and inside the window. */
    fun accept(index: Long): Boolean {
        require(index >= 0) { "index must be non-negative" }
        if (index > highest) {
            val shift = index - highest
            seen = if (highest < 0 || shift >= WIDTH) 1L else (seen shl shift.toInt()) or 1L
            highest = index
            return true
        }
        val behind = highest - index
        if (behind >= WIDTH) return false
        val bit = 1L shl behind.toInt()
        if (seen and bit != 0L) return false
        seen = seen or bit
        return true
    }

    companion object {
        const val WIDTH = 64
    }
}

/**
 * Replay protection for control messages: per sender, a newer boot replaces the older one, and
 * within a boot each counter is accepted once.
 *
 * Boot ids must increase across a sender's restarts, so a captured message from an earlier run is
 * rejected even after the sender restarts.
 */
class ControlReplayGuard {
    private class State(val bootId: Long) {
        val window = ReplayWindow()
    }

    private val states = HashMap<Int, State>()

    fun accept(sender: Int, bootId: Long, counter: Long): Boolean {
        val current = states[sender]
        val state = when {
            current == null || bootId > current.bootId -> State(bootId).also { states[sender] = it }
            bootId < current.bootId -> return false
            else -> current
        }
        return state.window.accept(counter)
    }

    fun forget(sender: Int) {
        states.remove(sender)
    }
}
