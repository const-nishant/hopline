package app.hopline.audio

import app.hopline.core.audio.AudioFormat
import app.hopline.core.audio.CodecFactory
import app.hopline.core.audio.VoiceDecoder
import app.hopline.core.audio.VoiceEncoder

/** JNI entry points implemented in `src/main/cpp/opus_jni.c`. */
internal object OpusNative {
    init {
        System.loadLibrary("hopline_audio")
    }

    external fun encoderCreate(bitrate: Int, sampleRate: Int): Long

    external fun encode(handle: Long, pcm: ShortArray, out: ByteArray): Int

    external fun encoderSetBitrate(handle: Long, bitrate: Int): Int

    external fun encoderSetLoss(handle: Long, percent: Int): Int

    external fun encoderDestroy(handle: Long)

    external fun decoderCreate(): Long

    external fun decode(handle: Long, packet: ByteArray?, fec: Boolean, out: ShortArray): Int

    external fun decoderDestroy(handle: Long)
}

/**
 * Opus mono VoIP codec with in-band FEC: encodes wideband from 16 or 48 kHz capture, decodes to
 * 48 kHz for playback.
 */
class OpusCodecFactory : CodecFactory {
    override fun encoder(inputRate: Int): VoiceEncoder = OpusVoiceEncoder(inputRate)

    override fun decoder(): VoiceDecoder = OpusVoiceDecoder()
}

private class OpusVoiceEncoder(inputRate: Int) : VoiceEncoder {
    private var handle = OpusNative.encoderCreate(AudioFormat.HIGH_BITRATE, inputRate)
    private val buffer = ByteArray(MAX_PACKET_BYTES)

    init {
        check(handle != 0L) { "opus_encoder_create failed" }
    }

    override fun encode(pcm: ShortArray): ByteArray {
        val n = OpusNative.encode(handle, pcm, buffer)
        check(n > 0) { "opus_encode failed: $n" }
        return buffer.copyOf(n)
    }

    override fun setBitrate(bitsPerSecond: Int) {
        OpusNative.encoderSetBitrate(handle, bitsPerSecond)
    }

    override fun setExpectedLossPct(percent: Int) {
        OpusNative.encoderSetLoss(handle, percent)
    }

    override fun close() {
        if (handle != 0L) OpusNative.encoderDestroy(handle)
        handle = 0L
    }
}

private class OpusVoiceDecoder : VoiceDecoder {
    private var handle = OpusNative.decoderCreate()

    init {
        check(handle != 0L) { "opus_decoder_create failed" }
    }

    override fun decode(packet: ByteArray): ShortArray = run(packet, fec = false)

    override fun decodeFec(nextPacket: ByteArray): ShortArray = run(nextPacket, fec = true)

    override fun conceal(): ShortArray = run(null, fec = false)

    override fun close() {
        if (handle != 0L) OpusNative.decoderDestroy(handle)
        handle = 0L
    }

    /** Corrupt input decodes as concealment rather than crashing the playout thread. */
    private fun run(packet: ByteArray?, fec: Boolean): ShortArray {
        val out = ShortArray(AudioFormat.PLAYBACK_FRAME_SAMPLES)
        val n = OpusNative.decode(handle, packet, fec, out)
        if (n < 0 && packet != null) OpusNative.decode(handle, null, false, out)
        return out
    }
}

private const val MAX_PACKET_BYTES = 400
