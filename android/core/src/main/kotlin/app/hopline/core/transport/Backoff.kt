package app.hopline.core.transport

import java.util.Random

/**
 * Exponential reconnect delay with up to 25% random jitter, so phones that lost each other at the
 * same moment do not retry in lockstep.
 */
class Backoff(
    private val random: Random,
    private val baseMs: Long = 1_000,
    private val maxMs: Long = 30_000,
) {
    private var failures = 0

    /** Delay before the next attempt; each call counts as one more failure. */
    fun nextDelayMs(): Long {
        val exponential = (baseMs shl failures.coerceAtMost(MAX_SHIFT)).coerceAtMost(maxMs)
        failures++
        return exponential + random.nextInt((exponential / 4).toInt() + 1)
    }

    fun reset() {
        failures = 0
    }

    private companion object {
        const val MAX_SHIFT = 20
    }
}
