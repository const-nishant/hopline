package app.hopline.core.audio

/**
 * Test codec: a "packet" is one sample value repeated, so tests can tell which frame played.
 * FEC recovery returns [FEC_MARK]; concealment returns silence.
 */
class FakeCodec : CodecFactory {
    var bitrate = AudioFormat.HIGH_BITRATE

    override fun encoder(inputRate: Int): VoiceEncoder = object : VoiceEncoder {
        override fun encode(pcm: ShortArray): ByteArray = packetOf(pcm[0].toInt())

        override fun setBitrate(bitsPerSecond: Int) {
            bitrate = bitsPerSecond
        }

        override fun setExpectedLossPct(percent: Int) = Unit

        override fun close() = Unit
    }

    override fun decoder(): VoiceDecoder = object : VoiceDecoder {
        override fun decode(packet: ByteArray) = playbackFrameOf(valueOf(packet))

        override fun decodeFec(nextPacket: ByteArray) = playbackFrameOf(FEC_MARK)

        override fun conceal() = playbackFrameOf(0)

        override fun close() = Unit
    }

    companion object {
        const val FEC_MARK = -7

        fun packetOf(value: Int) = byteArrayOf((value ushr 8).toByte(), value.toByte())

        fun valueOf(packet: ByteArray) = ((packet[0].toInt() shl 8) or (packet[1].toInt() and 0xFF)).toShort().toInt()

        /** A captured 16 kHz frame. */
        fun frameOf(value: Int) = ShortArray(AudioFormat.FRAME_SAMPLES) { value.toShort() }

        /** A decoded 48 kHz frame, as real decoders return. */
        fun playbackFrameOf(value: Int) = ShortArray(AudioFormat.PLAYBACK_FRAME_SAMPLES) { value.toShort() }
    }
}
