package app.hopline.audio

import android.content.Context
import android.media.AudioFocusRequest
import android.media.AudioManager

/**
 * Holds transient "may duck" audio focus while a rider's voice or a spoken alert is playing, so
 * music from another app dips instead of drowning it out, then lets the music come back.
 * Safe to call from any thread.
 */
class FocusDucker(context: Context) {
    private val audio = context.getSystemService(AudioManager::class.java)
    private val request = AudioFocusRequest.Builder(AudioManager.AUDIOFOCUS_GAIN_TRANSIENT_MAY_DUCK)
        .setAudioAttributes(VOICE_ATTRIBUTES)
        .build()
    private val holders = HashSet<String>()

    /** Marks [holder] as playing or not; focus is held while any holder is playing. */
    @Synchronized
    fun hold(holder: String, playing: Boolean) {
        val wasHeld = holders.isNotEmpty()
        if (playing) holders += holder else holders -= holder
        when {
            !wasHeld && holders.isNotEmpty() -> audio.requestAudioFocus(request)
            wasHeld && holders.isEmpty() -> audio.abandonAudioFocusRequest(request)
        }
    }

    @Synchronized
    fun release() {
        if (holders.isNotEmpty()) audio.abandonAudioFocusRequest(request)
        holders.clear()
    }
}
