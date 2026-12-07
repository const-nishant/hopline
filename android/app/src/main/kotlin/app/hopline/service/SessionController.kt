package app.hopline.service

import android.Manifest
import android.content.Context
import android.os.BatteryManager
import android.os.Handler
import android.os.HandlerThread
import android.os.PowerManager
import android.os.Process
import android.os.SystemClock
import androidx.annotation.RequiresPermission
import app.hopline.audio.AudioEngine
import app.hopline.audio.AudioRoute
import app.hopline.audio.AudioRouter
import app.hopline.audio.OpusCodecFactory
import app.hopline.core.audio.TalkMode
import app.hopline.core.audio.VoiceGate
import app.hopline.core.crypto.GroupKeys
import app.hopline.core.session.RiderEvent
import app.hopline.core.session.Session
import app.hopline.core.session.SessionEvents
import app.hopline.core.session.SessionIdentity
import app.hopline.core.session.SessionSnapshot
import app.hopline.metrics.MetricsLog
import app.hopline.nearby.NearbyTransport
import java.io.File
import java.security.SecureRandom
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit

/**
 * Runs one ride: owns the session thread, the radio transport, the audio threads, audio routing,
 * the wake lock and the metrics log. Created and stopped by [HoplineService] on the main thread.
 */
class SessionController(context: Context, private val group: GroupConfig, initialMode: TalkMode) : SessionEvents {
    private val random = SecureRandom()
    private val thread = HandlerThread("hopline-session", Process.THREAD_PRIORITY_AUDIO).apply { start() }
    private val handler = Handler(thread.looper)
    private val gate = VoiceGate().apply { mode = initialMode }
    private val codecs = OpusCodecFactory()
    private val battery = context.getSystemService(BatteryManager::class.java)
    private val metrics = MetricsLog(logDir(context), battery, System::currentTimeMillis)
    private val wakeLock = context.getSystemService(PowerManager::class.java)
        .newWakeLock(PowerManager.PARTIAL_WAKE_LOCK, "hopline:ride")

    private val transport = NearbyTransport(
        context, GroupKeys.derive(group.secret).groupTag, random, handler, StatusHub::publishError,
    )
    private val session = Session(
        transport = transport,
        identity = SessionIdentity(
            group.riderName, group.secret, random.nextInt(0x10000),
            RidePrefs(context).nextBootId(System.currentTimeMillis(), random),
        ),
        codecs = codecs,
        clock = SystemClock::elapsedRealtime,
        wallClock = System::currentTimeMillis,
        random = random,
        batteryPct = ::batteryPct,
        events = this,
    )
    private val audio = AudioEngine(
        codecs, gate, session.playout, { session.bitrate.bitrate }, ::onCapturedFrame, StatusHub::publishError,
    )

    @Volatile private var route = AudioRoute.SPEAKER
    private val router = AudioRouter(context) { route = it }
    private var ticks = 0

    val muted: Boolean get() = gate.muted

    @RequiresPermission(Manifest.permission.RECORD_AUDIO)
    fun start() {
        wakeLock.acquire(MAX_RIDE_MS)
        router.start()
        handler.post {
            session.start()
            handler.post(statusTick)
        }
        audio.start()
    }

    fun stop() {
        audio.stop()
        router.stop()
        val stopped = CountDownLatch(1)
        handler.post {
            handler.removeCallbacks(statusTick)
            session.stop()
            metrics.close()
            stopped.countDown()
        }
        stopped.await(STOP_TIMEOUT_MS, TimeUnit.MILLISECONDS)
        thread.quitSafely()
        if (wakeLock.isHeld) wakeLock.release()
    }

    fun setMode(mode: TalkMode) {
        gate.mode = mode
    }

    fun setPushToTalk(held: Boolean) {
        gate.pushToTalkHeld = held
    }

    fun setMuted(muted: Boolean) {
        gate.muted = muted
    }

    override fun onRiderEvent(event: RiderEvent) = when (event) {
        is RiderEvent.Lost -> StatusHub.publishAlert("lost", event.name)
        is RiderEvent.Returned -> StatusHub.publishAlert("returned", event.name)
    }

    override fun onBitrateChanged(bitsPerSecond: Int) = Unit

    private val statusTick = object : Runnable {
        override fun run() {
            if (ticks++ % TICKS_PER_PERIOD == 0) {
                session.periodic()
                metrics.onPeriod(
                    session.snapshot(), session.playout.bufferedFrames(), audio.outputBufferMs,
                    session.playout.drainStats(), session.playout.targetFrames(),
                )
            }
            StatusHub.publishStatus(statusMap(session.snapshot()))
            handler.postDelayed(this, STATUS_INTERVAL_MS)
        }
    }

    private fun onCapturedFrame(packet: ByteArray, capturedAtNanos: Long) {
        handler.post {
            session.sendVoice(packet)
            metrics.onFrameSent(SystemClock.elapsedRealtimeNanos() - capturedAtNanos)
        }
    }

    private fun statusMap(s: SessionSnapshot): Map<String, Any?> = mapOf(
        "running" to true,
        "groupName" to group.groupName,
        "riderName" to group.riderName,
        "link" to s.linkState.name.lowercase(),
        "neighbours" to s.neighbours,
        "transmitting" to audio.transmitting,
        "mode" to gate.mode.name,
        "muted" to gate.muted,
        "pushToTalk" to gate.pushToTalkHeld,
        "route" to route.name.lowercase(),
        "bitrate" to s.bitrate,
        "relayed" to s.relayed,
        "clockSkewMinutes" to s.clockSkewMs?.let { Math.round(it / 60_000.0).toInt() },
        "foreignVersion" to s.foreignVersion,
        "riders" to s.riders.map {
            mapOf(
                "id" to it.sender,
                "name" to it.name,
                "hops" to it.hops,
                "signal" to it.signalBars,
                "battery" to it.batteryPct,
                "talking" to it.talking,
                "lost" to it.lost,
                "rttMs" to it.rttMs,
            )
        },
    )

    private fun batteryPct(): Int = battery?.getIntProperty(BatteryManager.BATTERY_PROPERTY_CAPACITY) ?: 255

    private companion object {
        const val STATUS_INTERVAL_MS = 250L
        const val TICKS_PER_PERIOD = (Session.HEARTBEAT_INTERVAL_MS / STATUS_INTERVAL_MS).toInt()
        const val MAX_RIDE_MS = 12 * 60 * 60 * 1000L
        const val STOP_TIMEOUT_MS = 1_000L

        fun logDir(context: Context): File =
            File(context.getExternalFilesDir(null) ?: context.filesDir, "logs")
    }
}
