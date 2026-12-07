package app.hopline.core.audio

import kotlin.math.log10
import kotlin.math.max
import kotlin.math.min
import kotlin.math.sqrt

/** How the rider chooses when to transmit. */
enum class TalkMode { VOICE_ACTIVATED, PUSH_TO_TALK }

/**
 * Decides per 20 ms frame whether to transmit.
 *
 * Voice-activated mode opens when frame energy rises [marginDb] above a tracked noise floor (and
 * above an absolute speech floor) and stays open for [hangFrames] after the last loud frame. The floor
 * falls quickly and rises slowly, more slowly while the gate is open, so steady wind noise is
 * learned without closing on a long sentence. Push-to-talk ignores energy. Mute wins over both.
 *
 * A smaller margin is more sensitive: quieter speech opens the gate, but so does more wind. The
 * absolute floor moves with the margin ([speechFloorDbfs]), so the setting still matters when
 * noise reduction has pushed the background far below any speech.
 *
 * Not thread-safe; the setters may be called from any thread as single volatile writes.
 */
class VoiceGate(
    private val hangFrames: Int = 15,
    marginDb: Double = DEFAULT_MARGIN_DB,
) {
    /** How far above the noise floor a frame must be to count as voice, in dB. */
    @Volatile var marginDb: Double = marginDb.coerceIn(MIN_MARGIN_DB, MAX_MARGIN_DB)
        set(value) {
            field = value.coerceIn(MIN_MARGIN_DB, MAX_MARGIN_DB)
        }

    @Volatile var mode: TalkMode = TalkMode.VOICE_ACTIVATED

    @Volatile var pushToTalkHeld: Boolean = false

    @Volatile var muted: Boolean = false

    /** The quietest level that can count as speech: -50 dBFS at the default margin. */
    val speechFloorDbfs: Double get() = SPEECH_FLOOR_AT_ZERO_MARGIN_DBFS + marginDb

    /** False when nothing captured now could be sent: muted, or push-to-talk not held. */
    val listening: Boolean get() = !muted && (mode == TalkMode.VOICE_ACTIVATED || pushToTalkHeld)

    private var noiseDbfs = INITIAL_NOISE_DBFS
    private var hangLeft = 0

    /** Returns true if [frame] should be sent. */
    fun process(frame: ShortArray): Boolean {
        val level = levelDbfs(frame)
        val loud = level > max(noiseDbfs + marginDb, speechFloorDbfs)
        trackNoise(level, gateOpen = hangLeft > 0)
        val voice = when {
            loud -> true.also { hangLeft = hangFrames }
            hangLeft > 0 -> true.also { hangLeft-- }
            else -> false
        }
        return when {
            muted -> false
            mode == TalkMode.PUSH_TO_TALK -> pushToTalkHeld
            else -> voice
        }
    }

    private fun trackNoise(level: Double, gateOpen: Boolean) {
        noiseDbfs = if (level < noiseDbfs) {
            noiseDbfs + FALL_RATE * (level - noiseDbfs)
        } else {
            noiseDbfs + min(level - noiseDbfs, if (gateOpen) RISE_DB_OPEN else RISE_DB_CLOSED)
        }
    }

    companion object {
        const val DEFAULT_MARGIN_DB = 12.0
        const val MIN_MARGIN_DB = 6.0
        const val MAX_MARGIN_DB = 18.0
        private const val SPEECH_FLOOR_AT_ZERO_MARGIN_DBFS = -62.0
        private const val INITIAL_NOISE_DBFS = -70.0
        private const val FLOOR_DBFS = -96.0
        private const val FALL_RATE = 0.2
        private const val RISE_DB_CLOSED = 0.1
        private const val RISE_DB_OPEN = 0.01

        /** RMS level of [frame] relative to full scale, floored at -96 dBFS. */
        fun levelDbfs(frame: ShortArray): Double {
            if (frame.isEmpty()) return FLOOR_DBFS
            var sum = 0.0
            for (s in frame) sum += s.toDouble() * s
            val rms = sqrt(sum / frame.size) / Short.MAX_VALUE
            return if (rms <= 0.0) FLOOR_DBFS else max(FLOOR_DBFS, 20 * log10(rms))
        }
    }
}
