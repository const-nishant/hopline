package app.hopline.audio

import android.Manifest
import android.media.AudioRecord
import android.media.MediaRecorder
import android.os.Build
import android.os.SystemClock
import android.util.Log
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import app.hopline.core.audio.AudioFormat
import app.hopline.core.audio.VoiceGate
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Assume.assumeTrue
import org.junit.Test
import org.junit.runner.RunWith
import java.util.Random
import kotlin.math.PI
import kotlin.math.abs
import kotlin.math.sin
import android.media.AudioFormat as AndroidAudioFormat

/** Runs the real RNNoise build and the 48 kHz capture path on a device. */
@RunWith(AndroidJUnit4::class)
class NoiseReducerDeviceTest {
    private val frameSamples = NoiseReducer.FRAME_SAMPLES

    @Test
    fun steadyNoiseIsReducedWellWithinRealTime() {
        val random = Random(7)
        val reducer = checkNotNull(NoiseReducer.create())
        reducer.use {
            var nanos = 0L
            var lastIn = 0.0
            var lastOut = 0.0
            repeat(250) {
                val frame = ShortArray(frameSamples) { (random.nextGaussian() * 1500).toInt().toShort() }
                lastIn = VoiceGate.levelDbfs(frame)
                val start = SystemClock.elapsedRealtimeNanos()
                reducer.process(frame)
                nanos += SystemClock.elapsedRealtimeNanos() - start
                lastOut = VoiceGate.levelDbfs(frame)
            }
            val msPerFrame = nanos / 250 / 1e6
            Log.i(TAG, "RNNoise: %.2f ms per 20 ms frame; noise %.1f -> %.1f dBFS".format(msPerFrame, lastIn, lastOut))
            assertTrue("noise only fell from $lastIn to $lastOut dBFS", lastIn - lastOut > 10)
            // Half a frame: real time even on a slow little core, where about 6 ms was seen.
            assertTrue("$msPerFrame ms per frame", msPerFrame < 10)
        }
    }

    @Test
    fun fortyEightKilohertzCaptureEncodesToTheSameWidebandStream() {
        val codecs = OpusCodecFactory()
        codecs.encoder(AudioFormat.NOISE_REDUCTION_RATE).use { enc ->
            codecs.decoder().use { dec ->
                var level = 0.0
                var bytes = 0
                repeat(50) { i ->
                    val tone = ShortArray(frameSamples) {
                        val t = (i * frameSamples + it).toDouble() / AudioFormat.NOISE_REDUCTION_RATE
                        (8000 * sin(2 * PI * 300 * t)).toInt().toShort()
                    }
                    val packet = enc.encode(tone)
                    bytes += packet.size
                    level = VoiceGate.levelDbfs(dec.decode(packet)) - VoiceGate.levelDbfs(tone)
                }
                val kbps = bytes * 8.0 / 1000 / (50 * AudioFormat.FRAME_MS / 1000.0)
                assertTrue("level off by $level dB", abs(level) < 6)
                assertTrue("$kbps kbps", kbps < AudioFormat.HIGH_BITRATE / 1000.0 * 1.5)
            }
        }
    }

    @Test
    fun voiceCaptureOpensAtFortyEightKilohertz() {
        assumeTrue(Build.VERSION.SDK_INT >= Build.VERSION_CODES.P)
        val instrumentation = InstrumentationRegistry.getInstrumentation()
        instrumentation.uiAutomation.grantRuntimePermission(instrumentation.targetContext.packageName, Manifest.permission.RECORD_AUDIO)
        val min = AudioRecord.getMinBufferSize(
            AudioFormat.NOISE_REDUCTION_RATE, AndroidAudioFormat.CHANNEL_IN_MONO, AndroidAudioFormat.ENCODING_PCM_16BIT,
        )
        assertTrue(min > 0)
        @Suppress("MissingPermission")
        val record = AudioRecord(
            MediaRecorder.AudioSource.VOICE_COMMUNICATION, AudioFormat.NOISE_REDUCTION_RATE,
            AndroidAudioFormat.CHANNEL_IN_MONO, AndroidAudioFormat.ENCODING_PCM_16BIT, maxOf(min, frameSamples * 8),
        )
        try {
            assertEquals(AudioRecord.STATE_INITIALIZED, record.state)
            assertEquals(AudioFormat.NOISE_REDUCTION_RATE, record.sampleRate)
            record.startRecording()
            val frame = ShortArray(frameSamples)
            var read = 0
            repeat(10) { read += record.read(frame, 0, frame.size) }
            assertEquals(10 * frameSamples, read)
            assertNotNull(NoiseReducer.create()?.also { it.process(frame); it.close() })
        } finally {
            record.release()
        }
    }

    private companion object {
        const val TAG = "HoplineDenoiseTest"
    }
}
