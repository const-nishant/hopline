package app.hopline.audio

/** JNI entry points implemented in `src/main/cpp/denoise_jni.c`. */
internal object DenoiseNative {
    init {
        System.loadLibrary("hopline_audio")
    }

    external fun create(): Long

    external fun process(handle: Long, pcm: ShortArray): Float

    external fun destroy(handle: Long)
}

/**
 * RNNoise, a small neural network that removes steady noise such as wind and engine drone from
 * speech. Works on 20 ms frames of 48 kHz audio. Confined to the capture thread.
 */
class NoiseReducer private constructor(private var handle: Long) : AutoCloseable {
    /** Cleans [frame] in place; returns RNNoise's estimate (0 to 1) that it holds speech. */
    fun process(frame: ShortArray): Float {
        val voice = DenoiseNative.process(handle, frame)
        check(voice >= 0f) { "noise reduction needs ${FRAME_SAMPLES}-sample frames, got ${frame.size}" }
        return voice
    }

    override fun close() {
        if (handle != 0L) DenoiseNative.destroy(handle)
        handle = 0L
    }

    companion object {
        const val FRAME_SAMPLES = 960

        /** A new reducer, or null if RNNoise could not be set up. */
        fun create(): NoiseReducer? = DenoiseNative.create().takeIf { it != 0L }?.let(::NoiseReducer)
    }
}
