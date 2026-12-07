package app.hopline.service

import android.Manifest
import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.app.Service
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.content.pm.ServiceInfo
import android.os.Build
import android.os.Handler
import android.os.IBinder
import android.os.Looper
import android.util.Log
import androidx.core.app.NotificationCompat
import androidx.core.app.NotificationManagerCompat
import androidx.core.app.ServiceCompat
import androidx.core.content.ContextCompat
import app.hopline.MainActivity
import app.hopline.R
import app.hopline.core.audio.TalkMode
import app.hopline.safety.RideSafety

/**
 * Foreground service that keeps a ride going with the screen off.
 *
 * Declared as microphone + connectedDevice. Because microphone access is a while-in-use
 * permission, the service is only started from a visible activity (Android 14 rule) and is
 * START_NOT_STICKY: the system must not restart it from the background, where it could not use
 * the microphone. Its notification offers Talk (in push-to-talk mode), Mute and Leave, and follows
 * their state.
 */
class HoplineService : Service() {
    private val main = Handler(Looper.getMainLooper())
    private var group: GroupConfig? = null

    override fun onBind(intent: Intent?): IBinder? = null

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        when (intent?.action) {
            ACTION_START -> handleStart(intent)
            ACTION_TOGGLE_MUTE -> controller?.toggleMute() ?: endRide()
            ACTION_TOGGLE_TALK -> controller?.toggleTalk() ?: endRide()
            ACTION_IM_OK -> controller?.imOk() ?: endRide()
            ACTION_REFRESH_TYPES -> group?.let { if (controller != null) enterForeground(it) }
            else -> endRide()
        }
        return START_NOT_STICKY
    }

    override fun onDestroy() {
        controller?.stop()
        controller = null
        super.onDestroy()
    }

    private fun handleStart(intent: Intent) {
        val group = GroupConfig.fromIntent(intent) ?: return endRide()
        this.group = group
        if (!enterForeground(group)) return endRide()
        if (controller != null) return
        if (ContextCompat.checkSelfPermission(this, Manifest.permission.RECORD_AUDIO) != PackageManager.PERMISSION_GRANTED) {
            StatusHub.publishError("Microphone permission is required to ride")
            return endRide()
        }
        controller = SessionController(
            applicationContext, group, RidePrefs(this), ::onControlsChanged, selfIntent(ACTION_IM_OK, 4),
        ).also { it.start() }
        onControlsChanged()
    }

    private fun onControlsChanged() {
        main.post {
            val current = group
            val notifications = NotificationManagerCompat.from(this)
            if (controller != null && current != null && notifications.areNotificationsEnabled()) {
                getSystemService(NotificationManager::class.java).notify(NOTIFICATION_ID, notification(current))
            }
            MicTileService.refresh(this)
        }
    }

    private fun enterForeground(group: GroupConfig): Boolean =
        try {
            ServiceCompat.startForeground(this, NOTIFICATION_ID, notification(group), serviceTypes())
            true
        } catch (e: RuntimeException) {
            // ForegroundServiceStartNotAllowedException and SecurityException both land here.
            Log.e(TAG, "could not enter the foreground", e)
            StatusHub.publishError("Android refused to start the ride service: ${e.message}")
            false
        }

    private fun endRide() {
        controller?.stop()
        controller = null
        ServiceCompat.stopForeground(this, ServiceCompat.STOP_FOREGROUND_REMOVE)
        stopSelf()
        StatusHub.publishIdle()
        MicTileService.refresh(this)
    }

    /** Location is added only once precise location is granted: Android 14+ refuses it otherwise. */
    private fun serviceTypes(): Int {
        val location = if (RideSafety.hasPreciseLocation(this)) ServiceInfo.FOREGROUND_SERVICE_TYPE_LOCATION else 0
        return when {
            Build.VERSION.SDK_INT >= Build.VERSION_CODES.R ->
                ServiceInfo.FOREGROUND_SERVICE_TYPE_MICROPHONE or ServiceInfo.FOREGROUND_SERVICE_TYPE_CONNECTED_DEVICE or location
            Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q -> ServiceInfo.FOREGROUND_SERVICE_TYPE_CONNECTED_DEVICE or location
            else -> 0
        }
    }

    private fun notification(group: GroupConfig): Notification {
        val manager = getSystemService(NotificationManager::class.java)
        manager.createNotificationChannel(
            NotificationChannel(CHANNEL_ID, getString(R.string.ride_channel), NotificationManager.IMPORTANCE_LOW),
        )
        val open = PendingIntent.getActivity(
            this, 0, Intent(this, MainActivity::class.java), PendingIntent.FLAG_IMMUTABLE,
        )
        val ride = controller
        val builder = NotificationCompat.Builder(this, CHANNEL_ID)
            .setSmallIcon(R.drawable.ic_stat_hopline)
            .setContentTitle(getString(R.string.ride_notification_title, group.groupName))
            .setContentText(getString(stateText(ride)))
            .setOngoing(true)
            .setOnlyAlertOnce(true)
            .setContentIntent(open)
            .setForegroundServiceBehavior(NotificationCompat.FOREGROUND_SERVICE_IMMEDIATE)
        if (ride?.mode == TalkMode.PUSH_TO_TALK) {
            val talk = if (ride.talking) R.string.action_stop_talking else R.string.action_talk
            builder.addAction(0, getString(talk), selfIntent(ACTION_TOGGLE_TALK, 3))
        }
        val mute = if (ride?.muted == true) R.string.action_unmute else R.string.action_mute
        return builder
            .addAction(0, getString(mute), selfIntent(ACTION_TOGGLE_MUTE, 1))
            .addAction(0, getString(R.string.action_leave), selfIntent(ACTION_STOP, 2))
            .build()
    }

    private fun stateText(ride: SessionController?): Int = when {
        ride == null -> R.string.ride_notification_text
        ride.muted -> R.string.ride_state_muted
        ride.mode == TalkMode.PUSH_TO_TALK && ride.talking -> R.string.ride_state_talking
        ride.mode == TalkMode.PUSH_TO_TALK -> R.string.ride_state_listening
        else -> R.string.ride_notification_text
    }

    private fun selfIntent(action: String, requestCode: Int): PendingIntent =
        PendingIntent.getService(
            this, requestCode, Intent(this, HoplineService::class.java).setAction(action), PendingIntent.FLAG_IMMUTABLE,
        )

    companion object {
        private const val TAG = "HoplineService"
        private const val CHANNEL_ID = "ride"
        private const val NOTIFICATION_ID = 1
        private const val ACTION_START = "app.hopline.action.START"
        private const val ACTION_STOP = "app.hopline.action.STOP"
        private const val ACTION_TOGGLE_MUTE = "app.hopline.action.TOGGLE_MUTE"
        private const val ACTION_TOGGLE_TALK = "app.hopline.action.TOGGLE_TALK"
        private const val ACTION_IM_OK = "app.hopline.action.IM_OK"
        private const val ACTION_REFRESH_TYPES = "app.hopline.action.REFRESH_TYPES"

        /** The running ride, if any. Only touched on the main thread. */
        var controller: SessionController? = null
            private set

        /** Must be called while the app is in the foreground. */
        fun start(context: Context, group: GroupConfig) {
            val intent = group.writeTo(Intent(context, HoplineService::class.java).setAction(ACTION_START))
            ContextCompat.startForegroundService(context, intent)
        }

        /**
         * Re-enters the foreground with the current service types, e.g. adding location after the
         * rider granted it. Must be called while the app is in the foreground.
         */
        fun refreshForegroundTypes(context: Context) {
            if (controller == null) return
            context.startService(Intent(context, HoplineService::class.java).setAction(ACTION_REFRESH_TYPES))
        }

        fun stop(context: Context) {
            if (controller == null) {
                StatusHub.publishIdle()
                return
            }
            context.startService(Intent(context, HoplineService::class.java).setAction(ACTION_STOP))
        }
    }
}
