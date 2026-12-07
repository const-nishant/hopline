package app.hopline.audio

import android.media.AudioAttributes

/** Attributes for everything Hopline plays, so voice, alerts and chimes share the call audio route. */
internal val VOICE_ATTRIBUTES: AudioAttributes = AudioAttributes.Builder()
    .setUsage(AudioAttributes.USAGE_VOICE_COMMUNICATION)
    .setContentType(AudioAttributes.CONTENT_TYPE_SPEECH)
    .build()
