package app.hopline.core.audio

import java.util.TreeMap

/** What the playout clock should do for one 20 ms tick. */
sealed interface Pull {
    /** Decode and play this packet. */
    class Play(val packet: ByteArray) : Pull

    /** The frame is missing but later ones are here: recover it from [next]'s FEC data, else conceal. */
    class Lost(val next: ByteArray?) : Pull

    /** The buffer ran dry mid-talkspurt: conceal one frame and keep waiting for the delayed ones. */
    data object Stall : Pull

    /** Nothing to play; the talker is idle. */
    data object Idle : Pull
}

/** Frame counts since the last [JitterBuffer.drainStats]. */
data class JitterStats(
    val played: Int = 0,
    /** Concealed because the buffer ran dry while frames were delayed. */
    val stalled: Int = 0,
    /** Concealed (or rebuilt from FEC) because the frame never arrived but later ones did. */
    val lost: Int = 0,
    /** Arrived after their turn and dropped. */
    val late: Int = 0,
    /** Dropped to cut a backlog that grew past twice the target depth. */
    val skipped: Int = 0,
) {
    operator fun plus(o: JitterStats) =
        JitterStats(played + o.played, stalled + o.stalled, lost + o.lost, late + o.late, skipped + o.skipped)
}

/**
 * Per-talker adaptive reorder buffer driven by a 20 ms playout tick.
 *
 * The depth adapts to how unevenly frames arrive: the spread of (tick − seq) over the current
 * talkspurt, between [minTarget] (60 ms, a steady link) and [maxTarget] (200 ms, a bursty
 * Bluetooth link). It rises at once when a delay spike is seen and falls back by one frame per
 * talkspurt.
 *
 * When the buffer runs dry mid-talkspurt it reports [Pull.Stall] and waits, so frames delayed by a
 * radio hiccup are still played rather than dropped. A missing frame with later frames already
 * here is reported [Pull.Lost] and skipped. If buffered audio spans more than twice the target the
 * oldest frames are skipped back to the target, bounding latency. The talkspurt ends after the
 * buffer has been empty for longer than the target.
 *
 * Not thread-safe; [Playout] serialises access.
 */
class JitterBuffer(
    private val minTarget: Int = 3,
    private val maxTarget: Int = 10,
    private val window: Int = 250,
) {
    private val frames = TreeMap<Int, ByteArray>()
    private val delays = ArrayDeque<Int>()
    private var ticks = 0
    private var playing = false
    private var nextSeq = 0
    private var lastPlayed = -1
    private var waited = 0
    private var misses = 0
    private var carried = minTarget
    private var stats = JitterStats()

    /** Frames waiting to be played. */
    val depth: Int get() = frames.size

    /** Current playout depth in frames. */
    var targetFrames: Int = minTarget
        private set

    /** Buffers [packet]; returns false if it arrived too late or is a duplicate. */
    fun push(seq: Int, packet: ByteArray): Boolean {
        if (!playing && frames.isEmpty()) startTalkspurt()
        recordDelay(seq)
        if (seq <= lastPlayed) {
            stats = stats.copy(late = stats.late + 1)
            return false
        }
        if (frames.containsKey(seq)) return false
        frames[seq] = packet
        trim()
        return true
    }

    fun pull(): Pull {
        ticks++
        if (!playing && !tryStart()) return Pull.Idle
        val packet = frames.remove(nextSeq)
        if (packet != null) return play(packet)
        if (frames.isNotEmpty()) return skipLost()
        if (++misses > targetFrames + 1) {
            playing = false
            return Pull.Idle
        }
        stats = stats.copy(stalled = stats.stalled + 1)
        return Pull.Stall
    }

    /** Returns the counts since the previous call and resets them. */
    fun drainStats(): JitterStats = stats.also { stats = JitterStats() }

    private fun play(packet: ByteArray): Pull {
        lastPlayed = nextSeq++
        misses = 0
        stats = stats.copy(played = stats.played + 1)
        return Pull.Play(packet)
    }

    private fun skipLost(): Pull {
        lastPlayed = nextSeq++
        misses = 0
        stats = stats.copy(lost = stats.lost + 1)
        return Pull.Lost(frames[nextSeq])
    }

    private fun startTalkspurt() {
        carried = maxOf(minTarget, targetFrames - 1)
        targetFrames = carried
        delays.clear()
    }

    private fun recordDelay(seq: Int) {
        delays.addLast(ticks - seq)
        if (delays.size > window) delays.removeFirst()
        val spread = delays.max() - delays.min() + 1
        targetFrames = spread.coerceIn(carried, maxTarget)
    }

    private fun tryStart(): Boolean {
        if (frames.isEmpty()) return false
        waited++
        if (frames.size < targetFrames && waited < targetFrames) return false
        playing = true
        waited = 0
        misses = 0
        nextSeq = frames.firstKey()
        return true
    }

    private fun trim() {
        val newest = frames.lastKey()
        val oldestAllowed = if (playing) nextSeq else frames.firstKey()
        if (newest - oldestAllowed + 1 <= 2 * targetFrames) return
        val keepFrom = newest - targetFrames + 1
        val dropped = frames.headMap(keepFrom)
        stats = stats.copy(skipped = stats.skipped + dropped.size)
        dropped.clear()
        if (playing) {
            lastPlayed = keepFrom - 1
            nextSeq = keepFrom
        }
    }
}
