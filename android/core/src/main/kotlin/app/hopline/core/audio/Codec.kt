package app.hopline.core.audio

/**
 * PCM formats, all mono 16-bit in 20 ms frames. Capture runs at 16 kHz, or at 48 kHz when noise
 * reduction is on (it needs that rate); encoded audio is wideband either way. Decoders output
 * 48 kHz, the usual native speaker rate, so playback can take Android's low-latency path.
 */
object AudioFormat {
    const val SAMPLE_RATE = 16_000
    const val NOISE_REDUCTION_RATE = 48_000
    const val FRAME_MS = 20
    const val FRAME_SAMPLES = SAMPLE_RATE * FRAME_MS / 1000
    const val PLAYBACK_RATE = 48_000
    const val PLAYBACK_FRAME_SAMPLES = PLAYBACK_RATE * FRAME_MS / 1000
    const val HIGH_BITRATE = 16_000
    const val LOW_BITRATE = 8_000
}

/** Encodes 20 ms PCM frames. Confined to the capture thread. */
interface VoiceEncoder : AutoCloseable {
    fun encode(pcm: ShortArray): ByteArray

    fun setBitrate(bitsPerSecond: Int)

    /** Tells the encoder how much loss to protect against with in-band FEC. */
    fun setExpectedLossPct(percent: Int)
}

/** Decodes one sender's stream to [AudioFormat.PLAYBACK_RATE] frames; keeps state for concealment. */
interface VoiceDecoder : AutoCloseable {
    fun decode(packet: ByteArray): ShortArray

    /** Recovers the frame before [nextPacket] from the forward error correction data in it. */
    fun decodeFec(nextPacket: ByteArray): ShortArray

    /** Synthesises a replacement for a lost frame (packet-loss concealment). */
    fun conceal(): ShortArray
}

/** Creates codec instances; one decoder per remote talker. */
interface CodecFactory {
    /** An encoder for 20 ms frames captured at [inputRate] Hz. */
    fun encoder(inputRate: Int = AudioFormat.SAMPLE_RATE): VoiceEncoder

    fun decoder(): VoiceDecoder
}
