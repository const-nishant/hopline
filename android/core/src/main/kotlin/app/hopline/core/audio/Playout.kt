package app.hopline.core.audio

import kotlin.math.abs
import kotlin.math.sign
import kotlin.math.tanh

/**
 * Turns incoming voice frames from many riders into one 20 ms PCM frame per [tick].
 *
 * Each sender gets a [JitterBuffer] and its own decoder. At most [maxTalkers] are mixed, in the
 * order they started talking; a fourth waits until a slot frees up. Thread-safe: frames are
 * pushed from the network thread and ticks come from the audio thread.
 */
class Playout(
    private val codecs: CodecFactory,
    private val maxTalkers: Int = 3,
    private val idleTicksBeforeRelease: Int = 1500,
) {
    private class Stream(val epoch: Long, val decoder: VoiceDecoder) {
        val buffer = JitterBuffer()
        var idleTicks = 0
    }

    private val streams = HashMap<Int, Stream>()
    private val talkers = ArrayList<Int>()

    /** Queues one frame from [sender]. A new [epoch] restarts that sender's sequence space. */
    @Synchronized
    fun push(sender: Int, epoch: Long, seq: Int, packet: ByteArray): Boolean {
        val stream = streams[sender]?.takeIf { it.epoch == epoch } ?: openStream(sender, epoch)
        return stream.buffer.push(seq, packet)
    }

    /** Produces the next mixed frame, or null when nobody is talking. */
    @Synchronized
    fun tick(): ShortArray? {
        val decoded = HashMap<Int, ShortArray>()
        val iterator = streams.entries.iterator()
        while (iterator.hasNext()) {
            val (sender, stream) = iterator.next()
            val pcm = decodeNext(stream)
            if (pcm != null) {
                stream.idleTicks = 0
                decoded[sender] = pcm
                if (sender !in talkers && talkers.size < maxTalkers) talkers += sender
            } else {
                talkers.remove(sender)
                if (++stream.idleTicks > idleTicksBeforeRelease) {
                    stream.decoder.close()
                    iterator.remove()
                }
            }
        }
        val mixed = talkers.mapNotNull { decoded[it] }
        return if (mixed.isEmpty()) null else Mixer.mix(mixed)
    }

    /** Frame counts across all talkers since the previous call; for the latency log. */
    @Synchronized
    fun drainStats(): JitterStats = streams.values.fold(JitterStats()) { sum, s -> sum + s.buffer.drainStats() }

    /** Largest adaptive playout depth among the talkers being played, in frames. */
    @Synchronized
    fun targetFrames(): Int = talkers.maxOfOrNull { streams[it]?.buffer?.targetFrames ?: 0 } ?: 0

    /** Deepest jitter buffer among the talkers being played, in frames; for latency logging. */
    @Synchronized
    fun bufferedFrames(): Int = talkers.maxOfOrNull { streams[it]?.buffer?.depth ?: 0 } ?: 0

    /** Senders currently being played. */
    @Synchronized
    fun activeTalkers(): List<Int> = talkers.toList()

    @Synchronized
    fun close() {
        streams.values.forEach { it.decoder.close() }
        streams.clear()
        talkers.clear()
    }

    private fun openStream(sender: Int, epoch: Long): Stream {
        streams.remove(sender)?.decoder?.close()
        return Stream(epoch, codecs.decoder()).also { streams[sender] = it }
    }

    private fun decodeNext(stream: Stream): ShortArray? =
        when (val pull = stream.buffer.pull()) {
            is Pull.Play -> stream.decoder.decode(pull.packet)
            is Pull.Lost -> pull.next?.let(stream.decoder::decodeFec) ?: stream.decoder.conceal()
            Pull.Stall -> stream.decoder.conceal()
            Pull.Idle -> null
        }
}

/** Sums talkers and soft-limits peaks instead of hard clipping. */
object Mixer {
    private const val KNEE = 16_384.0
    private const val HEADROOM = Short.MAX_VALUE - KNEE

    fun mix(frames: List<ShortArray>): ShortArray {
        require(frames.isNotEmpty()) { "nothing to mix" }
        if (frames.size == 1) return frames[0]
        val length = frames.maxOf { it.size }
        return ShortArray(length) { i ->
            var sum = 0
            for (f in frames) if (i < f.size) sum += f[i]
            softLimit(sum.toDouble()).toInt().toShort()
        }
    }

    internal fun softLimit(x: Double): Double {
        val magnitude = abs(x)
        if (magnitude <= KNEE) return x
        return sign(x) * (KNEE + HEADROOM * tanh((magnitude - KNEE) / HEADROOM))
    }
}
