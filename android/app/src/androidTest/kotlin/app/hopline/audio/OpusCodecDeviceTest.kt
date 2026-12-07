package app.hopline.audio

import androidx.test.ext.junit.runners.AndroidJUnit4
import app.hopline.core.audio.AudioFormat
import app.hopline.core.audio.VoiceGate
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import kotlin.math.PI
import kotlin.math.abs
import kotlin.math.sin

/** Runs the real libopus build on a device: encode a tone, decode it, check level and size. */
@RunWith(AndroidJUnit4::class)
class OpusCodecDeviceTest {
    private val codecs = OpusCodecFactory()

    private fun tone(frame: Int) = ShortArray(AudioFormat.FRAME_SAMPLES) {
        val t = (frame * AudioFormat.FRAME_SAMPLES + it).toDouble() / AudioFormat.SAMPLE_RATE
        (8000 * sin(2 * PI * 300 * t)).toInt().toShort()
    }

    @Test
    fun toneSurvivesEncodeDecodeAtBothBitrates() {
        listOf(AudioFormat.HIGH_BITRATE, AudioFormat.LOW_BITRATE).forEach { bitrate ->
            codecs.encoder().use { enc ->
                codecs.decoder().use { dec ->
                    enc.setBitrate(bitrate)
                    var bytes = 0
                    var lastLevel = 0.0
                    repeat(50) { i ->
                        val packet = enc.encode(tone(i))
                        bytes += packet.size
                        lastLevel = VoiceGate.levelDbfs(dec.decode(packet))
                    }
                    val kbps = bytes * 8.0 / 1000 / (50 * AudioFormat.FRAME_MS / 1000.0)
                    assertTrue("level $lastLevel dBFS at $bitrate", abs(lastLevel - VoiceGate.levelDbfs(tone(49))) < 6)
                    assertTrue("$kbps kbps at $bitrate", kbps < bitrate / 1000.0 * 1.5)
                }
            }
        }
    }

    @Test
    fun fecAndConcealmentProduceFullFrames() {
        codecs.encoder().use { enc ->
            codecs.decoder().use { dec ->
                val packets = List(20) { enc.encode(tone(it)) }
                packets.take(10).forEach { dec.decode(it) }
                assertTrue(dec.decodeFec(packets[11]).size == AudioFormat.PLAYBACK_FRAME_SAMPLES)
                assertTrue(dec.conceal().size == AudioFormat.PLAYBACK_FRAME_SAMPLES)
                assertTrue(dec.decode(byteArrayOf(1, 2, 3)).size == AudioFormat.PLAYBACK_FRAME_SAMPLES)
            }
        }
    }
}
