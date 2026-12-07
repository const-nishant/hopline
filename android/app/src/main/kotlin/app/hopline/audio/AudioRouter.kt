package app.hopline.audio

import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import android.media.AudioDeviceCallback
import android.media.AudioDeviceInfo
import android.media.AudioManager
import android.os.Build
import android.os.Handler
import android.os.Looper
import androidx.annotation.RequiresApi
import androidx.core.content.ContextCompat

/** Where call audio is currently going. */
enum class AudioRoute { BLUETOOTH, WIRED, SPEAKER }

/**
 * Puts the phone in communication mode and sends mic and speaker audio to the best device:
 * a Bluetooth helmet headset, then a wired headset, then the loudspeaker.
 *
 * API 31+ uses [AudioManager.setCommunicationDevice]; older versions use Bluetooth SCO. The
 * route is re-chosen whenever an audio device connects or disconnects.
 */
class AudioRouter(private val context: Context, private val onRouteChanged: (AudioRoute) -> Unit) {
    private val audio = context.getSystemService(AudioManager::class.java)
    private val handler = Handler(Looper.getMainLooper())
    private var previousMode = AudioManager.MODE_NORMAL
    private var scoRequested = false
    private var started = false

    private val deviceCallback = object : AudioDeviceCallback() {
        override fun onAudioDevicesAdded(addedDevices: Array<out AudioDeviceInfo>) = selectRoute()

        override fun onAudioDevicesRemoved(removedDevices: Array<out AudioDeviceInfo>) = selectRoute()
    }

    private val scoReceiver = object : BroadcastReceiver() {
        override fun onReceive(context: Context, intent: Intent) {
            when (intent.getIntExtra(AudioManager.EXTRA_SCO_AUDIO_STATE, AudioManager.SCO_AUDIO_STATE_ERROR)) {
                AudioManager.SCO_AUDIO_STATE_CONNECTED -> onRouteChanged(AudioRoute.BLUETOOTH)
                AudioManager.SCO_AUDIO_STATE_DISCONNECTED -> if (scoRequested) fallBackFromSco()
            }
        }
    }

    fun start() {
        if (started) return
        started = true
        previousMode = audio.mode
        audio.mode = AudioManager.MODE_IN_COMMUNICATION
        if (Build.VERSION.SDK_INT < Build.VERSION_CODES.S) {
            ContextCompat.registerReceiver(
                context, scoReceiver, IntentFilter(AudioManager.ACTION_SCO_AUDIO_STATE_UPDATED),
                ContextCompat.RECEIVER_NOT_EXPORTED,
            )
        }
        audio.registerAudioDeviceCallback(deviceCallback, handler)
        selectRoute()
    }

    fun stop() {
        if (!started) return
        started = false
        audio.unregisterAudioDeviceCallback(deviceCallback)
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) {
            audio.clearCommunicationDevice()
        } else {
            context.unregisterReceiver(scoReceiver)
            releaseLegacyRoute()
        }
        audio.mode = previousMode
    }

    private fun selectRoute() {
        if (!started) return
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) selectModern() else selectLegacy()
    }

    @RequiresApi(Build.VERSION_CODES.S)
    private fun selectModern() {
        val candidates = audio.availableCommunicationDevices
        val chosen = MODERN_PRIORITY.firstNotNullOfOrNull { type -> candidates.firstOrNull { it.type == type } }
            ?: return
        if (audio.communicationDevice?.id != chosen.id) audio.setCommunicationDevice(chosen)
        onRouteChanged(routeOf(chosen.type))
    }

    @Suppress("DEPRECATION")
    private fun selectLegacy() {
        val outputs = audio.getDevices(AudioManager.GET_DEVICES_OUTPUTS).map { it.type }
        when {
            AudioDeviceInfo.TYPE_BLUETOOTH_SCO in outputs && audio.isBluetoothScoAvailableOffCall -> {
                audio.isSpeakerphoneOn = false
                if (!scoRequested) {
                    scoRequested = true
                    audio.startBluetoothSco()
                    audio.isBluetoothScoOn = true
                }
            }
            outputs.any { it in WIRED_TYPES } -> {
                releaseLegacyRoute()
                onRouteChanged(AudioRoute.WIRED)
            }
            else -> {
                releaseLegacyRoute()
                audio.isSpeakerphoneOn = true
                onRouteChanged(AudioRoute.SPEAKER)
            }
        }
    }

    @Suppress("DEPRECATION")
    private fun fallBackFromSco() {
        scoRequested = false
        audio.isBluetoothScoOn = false
        audio.isSpeakerphoneOn = true
        onRouteChanged(AudioRoute.SPEAKER)
    }

    @Suppress("DEPRECATION")
    private fun releaseLegacyRoute() {
        if (scoRequested) {
            scoRequested = false
            audio.isBluetoothScoOn = false
            audio.stopBluetoothSco()
        }
        audio.isSpeakerphoneOn = false
    }

    private fun routeOf(type: Int) = when (type) {
        in BLUETOOTH_TYPES -> AudioRoute.BLUETOOTH
        in WIRED_TYPES -> AudioRoute.WIRED
        else -> AudioRoute.SPEAKER
    }

    private companion object {
        val WIRED_TYPES = setOf(
            AudioDeviceInfo.TYPE_WIRED_HEADSET,
            AudioDeviceInfo.TYPE_WIRED_HEADPHONES,
            AudioDeviceInfo.TYPE_USB_HEADSET,
        )

        @RequiresApi(Build.VERSION_CODES.S)
        val BLUETOOTH_TYPES = setOf(AudioDeviceInfo.TYPE_BLE_HEADSET, AudioDeviceInfo.TYPE_BLUETOOTH_SCO)

        @RequiresApi(Build.VERSION_CODES.S)
        val MODERN_PRIORITY = listOf(
            AudioDeviceInfo.TYPE_BLE_HEADSET,
            AudioDeviceInfo.TYPE_BLUETOOTH_SCO,
            AudioDeviceInfo.TYPE_WIRED_HEADSET,
            AudioDeviceInfo.TYPE_USB_HEADSET,
            AudioDeviceInfo.TYPE_BUILTIN_SPEAKER,
        )
    }
}
