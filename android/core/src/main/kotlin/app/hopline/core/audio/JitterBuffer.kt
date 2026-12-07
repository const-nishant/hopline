package app.hopline.core.audio

import java.util.TreeMap

/** What the playout clock should do for one 20 ms tick. */
sealed interface Pull {
    /** Decode and play this packet. */
    class Play(val packet: ByteArray) : Pull

    /** The frame is missing: recover it from [next]'s FEC data if present, else conceal. */
    class Lost(val next: ByteArray?) : Pull

    /** Nothing to play; the talker is idle. */
    data object Idle : Pull
}

/**
 * Per-talker reorder buffer driven by a 20 ms playout tick.
 *
 * Playback starts once [targetFrames] are buffered, or after waiting that many ticks for a short
 * burst. A frame that arrives after its slot has played is dropped. If buffered audio spans more
 * than [maxFrames], the oldest frames are skipped so latency returns to the target instead of
 * growing. After [endAfterMisses] empty ticks the talkspurt is considered over.
 *
 * Not thread-safe; [Playout] serialises access.
 */
class JitterBuffer(
    private val targetFrames: Int = 3,
    private val maxFrames: Int = 5,
    private val endAfterMisses: Int = 3,
) {
    private val frames = TreeMap<Int, ByteArray>()
    private var playing = false
    private var nextSeq = 0
    private var lastPlayed = -1
    private var waited = 0
    private var misses = 0

    /** Frames waiting to be played. */
    val depth: Int get() = frames.size

    /** Buffers [packet]; returns false if it arrived too late or is a duplicate. */
    fun push(seq: Int, packet: ByteArray): Boolean {
        if (seq <= lastPlayed || frames.containsKey(seq)) return false
        frames[seq] = packet
        trim()
        return true
    }

    fun pull(): Pull {
        if (!playing && !tryStart()) return Pull.Idle
        val packet = frames.remove(nextSeq)
        lastPlayed = nextSeq++
        if (packet != null) {
            misses = 0
            return Pull.Play(packet)
        }
        if (frames.isEmpty() && ++misses >= endAfterMisses) {
            playing = false
            return Pull.Idle
        }
        return Pull.Lost(frames[nextSeq])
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
        if (newest - oldestAllowed + 1 <= maxFrames) return
        val keepFrom = newest - targetFrames + 1
        frames.headMap(keepFrom).clear()
        if (playing) {
            lastPlayed = keepFrom - 1
            nextSeq = keepFrom
        }
    }
}
