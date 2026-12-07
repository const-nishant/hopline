package app.hopline.audio

import android.content.Context
import android.media.AudioManager
import android.media.ToneGenerator
import android.speech.tts.TextToSpeech
import android.speech.tts.UtteranceProgressListener
import android.util.Log
import java.util.Locale

/**
 * Speaks ride alerts ("Asha is out of range", "Ravi: regroup") on the call audio route, so they
 * reach a helmet headset. Uses an English voice because the app's text is English. Falls back to a
 * chime when spoken alerts are off, or when no speech engine or English voice is installed.
 */
class Announcer(context: Context, private val ducker: FocusDucker) : TextToSpeech.OnInitListener {
    @Volatile var spoken = true

    @Volatile private var ready = false
    private var utterance = 0
    private val tts = TextToSpeech(context, this)
    private val tones: ToneGenerator? = try {
        ToneGenerator(AudioManager.STREAM_VOICE_CALL, TONE_VOLUME)
    } catch (e: RuntimeException) {
        Log.w(TAG, "no tone generator", e)
        null
    }

    override fun onInit(status: Int) {
        if (status != TextToSpeech.SUCCESS) {
            Log.w(TAG, "text-to-speech unavailable: $status")
            return
        }
        val english = listOf(Locale.getDefault()).filter { it.language == "en" } + listOf(Locale.US, Locale.UK)
        ready = english.any { tts.setLanguage(it) >= TextToSpeech.LANG_AVAILABLE }
        tts.setAudioAttributes(VOICE_ATTRIBUTES)
        tts.setOnUtteranceProgressListener(object : UtteranceProgressListener() {
            override fun onStart(utteranceId: String) = ducker.hold(DUCK_HOLDER, playing = true)

            override fun onDone(utteranceId: String) = ducker.hold(DUCK_HOLDER, playing = false)

            @Suppress("OVERRIDE_DEPRECATION")
            override fun onError(utteranceId: String) = ducker.hold(DUCK_HOLDER, playing = false)
        })
    }

    /** Speaks [text] after anything already queued, or chimes if speech is off or unavailable. */
    @Synchronized
    fun announce(text: String) {
        if (spoken && ready) {
            tts.speak(text, TextToSpeech.QUEUE_ADD, null, "alert-${utterance++}")
        } else {
            chime(on = true)
        }
    }

    /** A short confirmation tone: [on] rises, otherwise it falls. */
    fun chime(on: Boolean) {
        tones?.startTone(if (on) ToneGenerator.TONE_PROP_ACK else ToneGenerator.TONE_PROP_NACK, CHIME_MS)
    }

    fun close() {
        tts.stop()
        tts.shutdown()
        tones?.release()
    }

    private companion object {
        const val TAG = "Announcer"
        const val DUCK_HOLDER = "alert"
        const val TONE_VOLUME = 80
        const val CHIME_MS = 250
    }
}
