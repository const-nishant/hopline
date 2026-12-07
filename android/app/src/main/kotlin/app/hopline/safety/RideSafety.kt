package app.hopline.safety

import android.Manifest
import android.annotation.SuppressLint
import android.content.Context
import android.content.pm.PackageManager
import android.location.Location
import android.os.Handler
import android.os.SystemClock
import androidx.core.content.ContextCompat
import app.hopline.audio.Announcer
import app.hopline.core.geo.GeoFix
import app.hopline.core.safety.HelpCall
import app.hopline.core.session.Session
import app.hopline.location.HeadingTracker
import app.hopline.location.LocationTracker

/**
 * Location sharing, heading, crash detection and this rider's call for help, for one ride.
 *
 * Switches are flipped on the main thread; session work and the help-call clock run on [handler]'s
 * thread. [onHelpChanged] runs on the main thread when the countdown or the call changes.
 */
class RideSafety(
    private val context: Context,
    private val handler: Handler,
    private val session: Session,
    private val announcer: Announcer,
    private val onHelpChanged: () -> Unit,
) {
    private val main = Handler(context.mainLooper)
    private val heading = HeadingTracker(context)
    private val location = LocationTracker(context, ::onFix) { gpsOn = it }
    private val crash = CrashMonitor(context, handler) { run(helpCall.onCrash(now())) }
    private val helpCall = HelpCall()

    @Volatile var sharing = false
        private set

    /** Whether the phone's location setting allows GPS; meaningful while [sharing]. */
    @Volatile var gpsOn = false
        private set

    @Volatile var crashDetection = false
        private set

    @Volatile var countdownLeftS: Int? = null
        private set

    @Volatile var helpCallActive = false
        private set

    /** A countdown or a call is running, so a helmet-button press means "I'm OK". */
    val helpPending: Boolean get() = countdownLeftS != null || helpCallActive

    val headingDeg: Int? get() = if (sharing) heading.headingDeg else null

    /** Battery saver: slower GPS and compass while sharing. */
    var saving = false
        private set

    /** Returns false, changing nothing, if precise location has not been granted. */
    @SuppressLint("MissingPermission") // checked by hasPreciseLocation
    fun setSharing(enabled: Boolean): Boolean {
        if (enabled == sharing) return true
        if (enabled) {
            if (!hasPreciseLocation(context)) return false
            location.start(saving)
            heading.start(saving)
        } else {
            location.stop()
            heading.stop()
            handler.post { session.setLocation(null, 0) }
        }
        sharing = enabled
        return true
    }

    /** Main thread. Restarts GPS and compass at the new pace if sharing. */
    @SuppressLint("MissingPermission") // sharing only starts with precise location granted
    fun setSaving(enabled: Boolean) {
        if (enabled == saving) return
        saving = enabled
        if (sharing && hasPreciseLocation(context)) {
            location.start(enabled)
            heading.start(enabled)
        }
    }

    /** Returns false if the phone has no accelerometer. */
    fun setCrashDetection(enabled: Boolean): Boolean {
        if (enabled == crashDetection) return true
        if (enabled && !crash.start()) return false
        if (!enabled) crash.stop()
        crashDetection = enabled
        return true
    }

    fun callForHelp() = handler.post { run(helpCall.callNow(now())) }

    fun imOk() = handler.post { run(helpCall.cancel(now())) }

    /** Advances the countdown and repeats; call about once a second on [handler]'s thread. */
    fun tick() = run(helpCall.tick(now()))

    fun stop() {
        setSharing(false)
        setCrashDetection(false)
    }

    private fun run(actions: List<HelpCall.Action>) {
        actions.forEach {
            when (it) {
                is HelpCall.Action.Say -> announcer.announce(it.text)
                is HelpCall.Action.Broadcast -> session.sendSos(it.active)
            }
        }
        val left = helpCall.countdownLeftS(now())
        if (left != countdownLeftS || helpCall.active != helpCallActive) {
            countdownLeftS = left
            helpCallActive = helpCall.active
            main.post(onHelpChanged)
        }
    }

    private fun onFix(fix: Location) {
        heading.onFix(fix)
        val geo = GeoFix.of(fix.latitude, fix.longitude, fix.accuracy)
        val takenAt = fix.elapsedRealtimeNanos / NANOS_PER_MS
        handler.post { session.setLocation(geo, takenAt) }
    }

    private fun now() = SystemClock.elapsedRealtime()

    companion object {
        private const val NANOS_PER_MS = 1_000_000L

        fun hasPreciseLocation(context: Context): Boolean =
            ContextCompat.checkSelfPermission(context, Manifest.permission.ACCESS_FINE_LOCATION) ==
                PackageManager.PERMISSION_GRANTED
    }
}
