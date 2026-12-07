package app.hopline.audio

import android.content.Context
import android.content.Intent
import android.media.AudioAttributes
import android.media.AudioFormat
import android.media.AudioTrack
import android.media.session.MediaSession
import android.media.session.PlaybackState
import android.os.Handler
import android.os.Looper
import android.view.KeyEvent
import androidx.core.content.IntentCompat

/**
 * Turns a headset's play/pause or call button into [onPress], through a media session.
 *
 * Experimental. Android gives media buttons to the app that most recently played media audio, and
 * voice-call audio does not count, so switching this on plays a moment of silence as media to claim
 * them. A music app started later takes them over. Many helmet units also send their button as a
 * call answer over the hands-free profile while call audio is on, which never reaches a media session.
 */
class HelmetButton(context: Context, private val onPress: () -> Unit) {
    private val session = MediaSession(context, "hopline-helmet-button")

    init {
        session.setCallback(
            object : MediaSession.Callback() {
                override fun onMediaButtonEvent(mediaButtonIntent: Intent): Boolean {
                    val key = IntentCompat.getParcelableExtra(mediaButtonIntent, Intent.EXTRA_KEY_EVENT, KeyEvent::class.java)
                    if (key == null || key.keyCode !in BUTTONS) return super.onMediaButtonEvent(mediaButtonIntent)
                    if (key.action == KeyEvent.ACTION_DOWN && key.repeatCount == 0) onPress()
                    return true
                }
            },
            Handler(Looper.getMainLooper()),
        )
        session.setPlaybackState(
            PlaybackState.Builder()
                .setActions(PlaybackState.ACTION_PLAY_PAUSE)
                .setState(PlaybackState.STATE_PLAYING, PlaybackState.PLAYBACK_POSITION_UNKNOWN, 1f)
                .build(),
        )
        session.isActive = true
        claimMediaButtons()
    }

    private fun claimMediaButtons() {
        val silence = ShortArray(CLAIM_SAMPLES)
        val track = AudioTrack.Builder()
            .setAudioAttributes(
                AudioAttributes.Builder()
                    .setUsage(AudioAttributes.USAGE_MEDIA)
                    .setContentType(AudioAttributes.CONTENT_TYPE_MUSIC)
                    .build(),
            )
            .setAudioFormat(
                AudioFormat.Builder()
                    .setSampleRate(CLAIM_RATE)
                    .setChannelMask(AudioFormat.CHANNEL_OUT_MONO)
                    .setEncoding(AudioFormat.ENCODING_PCM_16BIT)
                    .build(),
            )
            .setBufferSizeInBytes(silence.size * 2)
            .setTransferMode(AudioTrack.MODE_STATIC)
            .build()
        track.write(silence, 0, silence.size)
        track.play()
        Handler(Looper.getMainLooper()).postDelayed(track::release, CLAIM_RELEASE_MS)
    }

    fun close() {
        session.isActive = false
        session.release()
    }

    private companion object {
        const val CLAIM_RATE = 48_000
        const val CLAIM_SAMPLES = CLAIM_RATE / 10
        const val CLAIM_RELEASE_MS = 500L

        val BUTTONS = setOf(
            KeyEvent.KEYCODE_HEADSETHOOK,
            KeyEvent.KEYCODE_MEDIA_PLAY_PAUSE,
            KeyEvent.KEYCODE_MEDIA_PLAY,
            KeyEvent.KEYCODE_MEDIA_PAUSE,
        )
    }
}
