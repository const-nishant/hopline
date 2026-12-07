package app.hopline.audio

import android.Manifest
import android.media.AudioRecord
import android.media.AudioTrack
import android.media.MediaRecorder
import android.media.audiofx.AcousticEchoCanceler
import android.media.audiofx.AudioEffect
import android.media.audiofx.NoiseSuppressor
import android.os.Process
import android.os.SystemClock
import android.util.Log
import androidx.annotation.RequiresPermission
import app.hopline.core.audio.AudioFormat
import app.hopline.core.audio.CodecFactory
import app.hopline.core.audio.Playout
import app.hopline.core.audio.VoiceEncoder
import app.hopline.core.audio.VoiceGate
import android.media.AudioFormat as AndroidAudioFormat

/**
 * Microphone and speaker threads.
 *
 * Capture: AudioRecord (VOICE_COMMUNICATION, mono) → optional [NoiseReducer] → [VoiceGate] → Opus
 * → [onFrame]. Nothing is encoded or sent while the gate is closed. Capture runs at 16 kHz, or at
 * 48 kHz with noise reduction; if the phone refuses 48 kHz, it falls back to 16 kHz without it.
 * Changing [noiseReduction] reopens the microphone at the right rate.
 * Playout: every 20 ms, [Playout.tick] → AudioTrack (voice communication, low latency). The track
 * is paused after one second of silence so the audio path can sleep.
 */
class AudioEngine(
    private val codecs: CodecFactory,
    private val gate: VoiceGate,
    private val playout: Playout,
    private val targetBitrate: () -> Int,
    private val onFrame: (packet: ByteArray, capturedAtNanos: Long) -> Unit,
    private val onFailure: (String) -> Unit,
    /** Called on the playout thread when the speaker starts or stops playing riders' voices. */
    private val onPlaying: (Boolean) -> Unit,
) {
    @Volatile var transmitting: Boolean = false
        private set

    /** Whether the rider wants noise reduction; takes effect within one frame. */
    @Volatile var noiseReduction: Boolean = false

    /** Whether noise reduction is actually running (false if the phone could not do it). */
    @Volatile var noiseReductionActive: Boolean = false
        private set

    /** Output buffer length in milliseconds, for latency logging. */
    @Volatile var outputBufferMs: Int = 0
        private set

    @Volatile private var running = false
    private var captureThread: Thread? = null
    private var playoutThread: Thread? = null

    @RequiresPermission(Manifest.permission.RECORD_AUDIO)
    fun start() {
        check(!running) { "already started" }
        running = true
        captureThread = audioThread("hopline-capture") { captureUntilStopped() }
        playoutThread = audioThread("hopline-playout") { playoutLoop(openTrack()) }
    }

    fun stop() {
        running = false
        listOfNotNull(captureThread, playoutThread).forEach { it.join(THREAD_JOIN_MS) }
        captureThread = null
        playoutThread = null
        transmitting = false
    }

    private fun audioThread(name: String, body: () -> Unit) = Thread({
        Process.setThreadPriority(Process.THREAD_PRIORITY_URGENT_AUDIO)
        try {
            body()
        } catch (e: RuntimeException) {
            Log.e(TAG, "$name stopped", e)
            onFailure("$name: ${e.message}")
        }
    }, name).also { it.start() }

    /** An open microphone at [rate] Hz, with RNNoise when [reducer] is set. */
    private class Capture(val record: AudioRecord, val rate: Int, val reducer: NoiseReducer?) : AutoCloseable {
        override fun close() {
            record.release()
            reducer?.close()
        }
    }

    /** Captures until stopped, reopening the microphone whenever [noiseReduction] changes. */
    @RequiresPermission(Manifest.permission.RECORD_AUDIO)
    private fun captureUntilStopped() {
        while (running) {
            val wanted = noiseReduction
            openCapture(wanted).use { capture ->
                noiseReductionActive = capture.reducer != null
                captureLoop(capture) { running && noiseReduction == wanted }
            }
        }
        noiseReductionActive = false
    }

    @RequiresPermission(Manifest.permission.RECORD_AUDIO)
    private fun openCapture(denoise: Boolean): Capture {
        if (denoise) {
            val record = openRecord(AudioFormat.NOISE_REDUCTION_RATE)
            val reducer = record?.let { NoiseReducer.create() }
            if (record != null && reducer != null) return Capture(record, AudioFormat.NOISE_REDUCTION_RATE, reducer)
            record?.release()
            Log.w(TAG, "noise reduction unavailable, capturing at ${AudioFormat.SAMPLE_RATE} Hz")
        }
        val record = checkNotNull(openRecord(AudioFormat.SAMPLE_RATE)) { "AudioRecord failed to initialise" }
        return Capture(record, AudioFormat.SAMPLE_RATE, reducer = null)
    }

    /** A voice-communication recorder at [rate] Hz, or null if the phone refuses that rate. */
    @RequiresPermission(Manifest.permission.RECORD_AUDIO)
    private fun openRecord(rate: Int): AudioRecord? {
        val minBytes = AudioRecord.getMinBufferSize(
            rate, AndroidAudioFormat.CHANNEL_IN_MONO, AndroidAudioFormat.ENCODING_PCM_16BIT,
        )
        if (minBytes <= 0) return null
        val record = AudioRecord(
            MediaRecorder.AudioSource.VOICE_COMMUNICATION,
            rate,
            AndroidAudioFormat.CHANNEL_IN_MONO,
            AndroidAudioFormat.ENCODING_PCM_16BIT,
            maxOf(minBytes, frameSamples(rate) * 2 * 4),
        )
        if (record.state == AudioRecord.STATE_INITIALIZED) return record
        record.release()
        return null
    }

    private fun openTrack(): AudioTrack {
        val minBytes = AudioTrack.getMinBufferSize(
            AudioFormat.PLAYBACK_RATE, AndroidAudioFormat.CHANNEL_OUT_MONO, AndroidAudioFormat.ENCODING_PCM_16BIT,
        )
        return AudioTrack.Builder()
            .setAudioAttributes(VOICE_ATTRIBUTES)
            .setAudioFormat(
                AndroidAudioFormat.Builder()
                    .setSampleRate(AudioFormat.PLAYBACK_RATE)
                    .setChannelMask(AndroidAudioFormat.CHANNEL_OUT_MONO)
                    .setEncoding(AndroidAudioFormat.ENCODING_PCM_16BIT)
                    .build(),
            )
            .setBufferSizeInBytes(maxOf(minBytes, AudioFormat.PLAYBACK_FRAME_SAMPLES * 2 * 2))
            .setTransferMode(AudioTrack.MODE_STREAM)
            .setPerformanceMode(AudioTrack.PERFORMANCE_MODE_LOW_LATENCY)
            .build()
    }

    private fun captureLoop(capture: Capture, keepGoing: () -> Boolean) {
        val record = capture.record
        val effects = enableEffects(record.audioSessionId)
        val frame = ShortArray(frameSamples(capture.rate))
        var bitrate = AudioFormat.HIGH_BITRATE
        codecs.encoder(capture.rate).use { encoder ->
            record.startRecording()
            try {
                while (keepGoing() && readFrame(record, frame)) {
                    val capturedAt = SystemClock.elapsedRealtimeNanos() - FRAME_NANOS
                    // RNNoise costs about a third of a small CPU core, so it only runs when the
                    // frame could be sent.
                    if (gate.listening) capture.reducer?.process(frame)
                    transmitting = gate.process(frame)
                    if (!transmitting) continue
                    val wanted = targetBitrate()
                    if (wanted != bitrate) bitrate = applyBitrate(encoder, wanted)
                    onFrame(encoder.encode(frame), capturedAt)
                }
            } finally {
                transmitting = false
                record.stop()
                effects.forEach(AudioEffect::release)
            }
        }
    }

    private fun applyBitrate(encoder: VoiceEncoder, bitrate: Int): Int {
        encoder.setBitrate(bitrate)
        encoder.setExpectedLossPct(if (bitrate == AudioFormat.LOW_BITRATE) LOSSY_LINK_PCT else NORMAL_LINK_PCT)
        return bitrate
    }

    private fun readFrame(record: AudioRecord, frame: ShortArray): Boolean {
        var offset = 0
        while (offset < frame.size) {
            val n = record.read(frame, offset, frame.size - offset)
            check(n >= 0) { "AudioRecord.read failed: $n" }
            offset += n
            if (!running) return false
        }
        return true
    }

    /**
     * Writes one mixed frame per tick. Blocking writes pace the loop, so audio waits behind whatever
     * the track holds: only [INITIAL_OUTPUT_FRAMES] of its buffer is used at first, growing by a
     * frame each time the track underruns.
     */
    private fun playoutLoop(track: AudioTrack) {
        setOutputFrames(track, INITIAL_OUTPUT_FRAMES * AudioFormat.PLAYBACK_FRAME_SAMPLES)
        val silence = ShortArray(AudioFormat.PLAYBACK_FRAME_SAMPLES)
        var underruns = track.underrunCount
        var playing = false
        var silentTicks = 0
        try {
            while (running) {
                val pcm = playout.tick()
                when {
                    pcm != null -> {
                        silentTicks = 0
                        if (!playing) {
                            onPlaying(true)
                            track.play()
                            track.write(silence, 0, silence.size)
                            playing = true
                        }
                        track.write(pcm, 0, pcm.size)
                        underruns = growOnUnderrun(track, underruns)
                    }
                    playing && ++silentTicks < PAUSE_AFTER_SILENT_TICKS ->
                        track.write(silence, 0, silence.size)
                    else -> {
                        if (playing) {
                            track.pause()
                            track.flush()
                            playing = false
                            onPlaying(false)
                        }
                        SystemClock.sleep(AudioFormat.FRAME_MS.toLong())
                    }
                }
            }
        } finally {
            if (playing) onPlaying(false)
            track.release()
        }
    }

    private fun enableEffects(sessionId: Int): List<AudioEffect> = buildList {
        if (AcousticEchoCanceler.isAvailable()) AcousticEchoCanceler.create(sessionId)?.let { add(it) }
        if (NoiseSuppressor.isAvailable()) NoiseSuppressor.create(sessionId)?.let { add(it) }
        forEach { it.enabled = true }
    }

    private fun growOnUnderrun(track: AudioTrack, seen: Int): Int {
        val now = track.underrunCount
        if (now > seen) setOutputFrames(track, track.bufferSizeInFrames + AudioFormat.PLAYBACK_FRAME_SAMPLES)
        return now
    }

    /** Uses [frames] of the track's buffer (clamped by the platform to its capacity). */
    private fun setOutputFrames(track: AudioTrack, frames: Int) {
        val actual = track.setBufferSizeInFrames(frames)
        if (actual > 0) outputBufferMs = actual * 1000 / AudioFormat.PLAYBACK_RATE
    }

    private companion object {
        const val TAG = "HoplineAudio"
        const val FRAME_NANOS = AudioFormat.FRAME_MS * 1_000_000L
        const val PAUSE_AFTER_SILENT_TICKS = 50
        const val INITIAL_OUTPUT_FRAMES = 2
        const val NORMAL_LINK_PCT = 10
        const val LOSSY_LINK_PCT = 25
        const val THREAD_JOIN_MS = 500L

        fun frameSamples(rate: Int) = rate * AudioFormat.FRAME_MS / 1000
    }
}
