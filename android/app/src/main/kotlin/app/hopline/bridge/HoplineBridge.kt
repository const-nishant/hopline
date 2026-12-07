package app.hopline.bridge

import android.bluetooth.BluetoothManager
import android.content.Context
import android.os.Build
import app.hopline.core.audio.TalkMode
import app.hopline.core.audio.VoiceGate
import app.hopline.core.session.RideSummary
import app.hopline.core.session.GroupSignal
import app.hopline.nearby.TransportCapabilities
import app.hopline.safety.RideSafety
import app.hopline.service.GroupConfig
import app.hopline.service.HoplineService
import app.hopline.service.RidePrefs
import app.hopline.service.StatusHub
import io.flutter.plugin.common.BinaryMessenger
import io.flutter.plugin.common.EventChannel
import io.flutter.plugin.common.MethodCall
import io.flutter.plugin.common.MethodChannel

/**
 * Flutter ↔ native bridge.
 *
 * `app.hopline/control` (MethodChannel) carries commands; `app.hopline/status` (EventChannel)
 * streams [StatusHub] events. Runs on the main thread.
 */
class HoplineBridge(private val context: Context, messenger: BinaryMessenger) :
    MethodChannel.MethodCallHandler, EventChannel.StreamHandler {

    private val prefs = RidePrefs(context)

    init {
        MethodChannel(messenger, CONTROL_CHANNEL).setMethodCallHandler(this)
        EventChannel(messenger, STATUS_CHANNEL).setStreamHandler(this)
    }

    override fun onMethodCall(call: MethodCall, result: MethodChannel.Result) {
        when (call.method) {
            "capabilities" -> result.success(
                TransportCapabilities.detect(context).toMap() + ("sdkInt" to Build.VERSION.SDK_INT),
            )
            "bluetoothEnabled" -> result.success(
                context.getSystemService(BluetoothManager::class.java)?.adapter?.isEnabled == true,
            )
            "lastGroup" -> result.success(prefs.lastGroup?.toMap())
            "talkMode" -> result.success(prefs.talkMode.name)
            "startRide" -> startRide(call, result)
            "stopRide" -> {
                HoplineService.stop(context)
                result.success(null)
            }
            "forgetGroup" -> {
                prefs.lastGroup = null
                result.success(null)
            }
            "setTalkMode" -> setTalkMode(call, result)
            "setPushToTalk" -> {
                HoplineService.controller?.setPushToTalk(call.argument<Boolean>("held") == true)
                result.success(null)
            }
            "sendSignal" -> sendSignal(call, result)
            "setSpokenAlerts" -> {
                val enabled = call.argument<Boolean>("enabled") == true
                prefs.spokenAlerts = enabled
                HoplineService.controller?.setSpokenAlerts(enabled)
                result.success(null)
            }
            "setHelmetButton" -> {
                val enabled = call.argument<Boolean>("enabled") == true
                prefs.helmetButton = enabled
                HoplineService.controller?.setHelmetButton(enabled)
                result.success(null)
            }
            "setLocationSharing" -> setLocationSharing(call, result)
            "setCrashDetection" -> {
                val enabled = call.argument<Boolean>("enabled") == true
                prefs.crashDetection = enabled
                result.success(HoplineService.controller?.setCrashDetection(enabled) ?: true)
            }
            "callForHelp" -> {
                HoplineService.controller?.callForHelp()
                result.success(null)
            }
            "imOk" -> {
                HoplineService.controller?.imOk()
                result.success(null)
            }
            "setVoiceSensitivity" -> {
                val margin = (call.argument<Int>("marginDb") ?: VoiceGate.DEFAULT_MARGIN_DB.toInt())
                    .coerceIn(VoiceGate.MIN_MARGIN_DB.toInt(), VoiceGate.MAX_MARGIN_DB.toInt())
                prefs.voiceMarginDb = margin
                HoplineService.controller?.setVoiceSensitivity(margin)
                result.success(null)
            }
            "setNoiseReduction" -> {
                val enabled = call.argument<Boolean>("enabled") == true
                prefs.noiseReduction = enabled
                HoplineService.controller?.setNoiseReduction(enabled)
                result.success(null)
            }
            "setBatterySaver" -> {
                val enabled = call.argument<Boolean>("enabled") == true
                prefs.batterySaver = enabled
                HoplineService.controller?.setBatterySaver(enabled)
                result.success(null)
            }
            "setRiderVolume" -> {
                val rider = call.argument<Int>("rider") ?: return result.error("bad_rider", "rider missing", null)
                val volume = call.argument<Double>("volume") ?: 1.0
                HoplineService.controller?.setRiderVolume(rider, volume.toFloat())
                result.success(null)
            }
            "lastRideSummary" -> result.success(prefs.lastRideSummary?.let(::summaryMap))
            "setPrivateTarget" -> {
                HoplineService.controller?.setPrivateTarget(call.argument<Int>("rider"))
                result.success(null)
            }
            "removeRider" -> {
                val rider = call.argument<Int>("rider") ?: return result.error("bad_rider", "rider missing", null)
                val ride = HoplineService.controller ?: return result.error("no_ride", "no ride is running", null)
                ride.removeRider(rider)
                result.success(null)
            }
            "setMuted" -> {
                HoplineService.controller?.setMuted(call.argument<Boolean>("muted") == true)
                result.success(null)
            }
            else -> result.notImplemented()
        }
    }

    override fun onListen(arguments: Any?, events: EventChannel.EventSink) {
        StatusHub.attach(events::success)
    }

    override fun onCancel(arguments: Any?) {
        StatusHub.detach()
    }

    private fun startRide(call: MethodCall, result: MethodChannel.Result) {
        val secret = call.argument<ByteArray>("secret")
        val groupName = call.argument<String>("groupName").orEmpty()
        val riderName = call.argument<String>("riderName").orEmpty()
        val group = try {
            GroupConfig(secret ?: ByteArray(0), groupName, riderName)
        } catch (e: IllegalArgumentException) {
            return result.error("bad_group", e.message, null)
        }
        prefs.lastGroup = group
        HoplineService.start(context, group)
        result.success(null)
    }

    /** Answers false if precise location is missing, so the UI can explain. */
    private fun setLocationSharing(call: MethodCall, result: MethodChannel.Result) {
        val enabled = call.argument<Boolean>("enabled") == true
        if (enabled && !RideSafety.hasPreciseLocation(context)) return result.success(false)
        prefs.locationSharing = enabled
        HoplineService.controller?.setLocationSharing(enabled)
        if (enabled) HoplineService.refreshForegroundTypes(context)
        result.success(true)
    }

    private fun sendSignal(call: MethodCall, result: MethodChannel.Result) {
        val signal = GroupSignal.fromCode(call.argument<Int>("code") ?: 0)
            ?: return result.error("bad_signal", "unknown signal", null)
        val ride = HoplineService.controller ?: return result.error("no_ride", "no ride is running", null)
        ride.sendSignal(signal)
        result.success(null)
    }

    private fun setTalkMode(call: MethodCall, result: MethodChannel.Result) {
        val mode = TalkMode.entries.firstOrNull { it.name == call.argument<String>("mode") }
            ?: return result.error("bad_mode", "unknown talk mode", null)
        prefs.talkMode = mode
        HoplineService.controller?.setMode(mode)
        result.success(null)
    }

    private fun summaryMap(s: RideSummary): Map<String, Any?> = mapOf(
        "startedAtMs" to s.startedAtMs,
        "durationS" to s.durationS,
        "riders" to s.riders,
        "mostRidersAtOnce" to s.mostRidersAtOnce,
        "talkS" to s.talkS,
        "heardS" to s.heardS,
        "audioQualityPct" to s.audioQualityPct,
        "batteryUsedPct" to s.batteryUsedPct,
        "relayed" to s.relayed,
        "endedBecause" to s.endedBecause,
    )

    private companion object {
        const val CONTROL_CHANNEL = "app.hopline/control"
        const val STATUS_CHANNEL = "app.hopline/status"
    }
}
