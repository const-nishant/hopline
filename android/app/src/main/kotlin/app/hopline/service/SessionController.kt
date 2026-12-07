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
import app.hopline.audio.Announcer
import app.hopline.audio.AudioEngine
import app.hopline.audio.AudioRoute
import app.hopline.audio.AudioRouter
import app.hopline.audio.FocusDucker
import app.hopline.audio.HelmetButton
import app.hopline.audio.OpusCodecFactory
import app.hopline.core.audio.TalkMode
import app.hopline.core.audio.VoiceGate
import app.hopline.core.crypto.GroupKeys
import app.hopline.core.session.GroupSignal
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
 * spoken alerts, the helmet button, the wake lock and the metrics log.
 *
 * Created, controlled and stopped by [HoplineService] and its callers on the main thread.
 * [onControlsChanged] runs on the main thread after mute, talk or talk mode change, so the
 * notification and the Quick Settings tile can follow.
 */
class SessionController(
    private val context: Context,
    private val group: GroupConfig,
    private val prefs: RidePrefs,
    private val onControlsChanged: () -> Unit,
) : SessionEvents {
    private val random = SecureRandom()
    private val thread = HandlerThread("hopline-session", Process.THREAD_PRIORITY_AUDIO).apply { start() }
    private val handler = Handler(thread.looper)
    private val gate = VoiceGate().apply { mode = prefs.talkMode }
    private val ducker = FocusDucker(context)
    private val announcer = Announcer(context, ducker).apply { spoken = prefs.spokenAlerts }
    @Volatile private var helmetButton: HelmetButton? = null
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
            prefs.nextBootId(System.currentTimeMillis(), random),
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
        onPlaying = { ducker.hold(VOICE_HOLDER, it) },
    )

    @Volatile private var route = AudioRoute.SPEAKER
    private val router = AudioRouter(context) { route = it }
    private var ticks = 0

    val muted: Boolean get() = gate.muted

    @RequiresPermission(Manifest.permission.RECORD_AUDIO)
    fun start() {
        wakeLock.acquire(MAX_RIDE_MS)
        router.start()
        setHelmetButton(prefs.helmetButton)
        handler.post {
            session.start()
            handler.post(statusTick)
        }
        audio.start()
    }

    fun stop() {
        audio.stop()
        helmetButton?.close()
        helmetButton = null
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
        announcer.close()
        ducker.release()
        if (wakeLock.isHeld) wakeLock.release()
    }

    val mode: TalkMode get() = gate.mode

    val talking: Boolean get() = gate.pushToTalkHeld

    fun setMode(mode: TalkMode) {
        prefs.talkMode = mode
        gate.mode = mode
        if (mode != TalkMode.PUSH_TO_TALK) gate.pushToTalkHeld = false
        onControlsChanged()
    }

    fun setPushToTalk(held: Boolean) {
        gate.pushToTalkHeld = held
        onControlsChanged()
    }

    fun setMuted(muted: Boolean) {
        gate.muted = muted
        onControlsChanged()
    }

    fun toggleMute() = setMuted(!gate.muted)

    /** Latches push-to-talk on or off, for buttons that cannot be held. */
    fun toggleTalk() = setPushToTalk(!gate.pushToTalkHeld)

    /** Switching on speaks a sample so the rider can check the volume; switching off chimes. */
    fun setSpokenAlerts(enabled: Boolean) {
        prefs.spokenAlerts = enabled
        announcer.spoken = enabled
        if (enabled) announcer.announce("Spoken alerts on") else announcer.chime(on = false)
    }

    fun setHelmetButton(enabled: Boolean) {
        prefs.helmetButton = enabled
        helmetButton?.close()
        helmetButton = if (enabled) HelmetButton(context, ::onHelmetButton) else null
    }

    fun sendSignal(signal: GroupSignal) {
        handler.post { session.sendSignal(signal) }
    }

    override fun onRiderEvent(event: RiderEvent) = when (event) {
        is RiderEvent.Lost -> alert("lost", event.name, "${event.name} is out of range")
        is RiderEvent.Returned -> alert("returned", event.name, "${event.name} is back")
    }

    override fun onSignal(riderName: String?, signal: GroupSignal) {
        val name = riderName?.ifEmpty { null } ?: UNKNOWN_RIDER
        alert("signal", name, "$name: ${signal.phrase}")
    }

    override fun onBitrateChanged(bitsPerSecond: Int) = Unit

    private fun alert(kind: String, name: String, text: String) {
        StatusHub.publishAlert(kind, name, text)
        announcer.announce(text)
    }

    /** Push-to-talk mode: latch talking. Voice mode: mute. A rising tone means the mic is now live. */
    private fun onHelmetButton() {
        if (gate.mode == TalkMode.PUSH_TO_TALK) toggleTalk() else toggleMute()
        val live = !gate.muted && (gate.mode != TalkMode.PUSH_TO_TALK || gate.pushToTalkHeld)
        announcer.chime(on = live)
    }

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
        "spokenAlerts" to announcer.spoken,
        "helmetButton" to (helmetButton != null),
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
        const val VOICE_HOLDER = "voice"
        const val UNKNOWN_RIDER = "A rider"

        fun logDir(context: Context): File =
            File(context.getExternalFilesDir(null) ?: context.filesDir, "logs")
    }
}
