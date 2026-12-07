package app.hopline.core

/** Monotonic millisecond time source, injectable so logic can run on a virtual clock in tests. */
fun interface Clock {
    fun nowMs(): Long
}
