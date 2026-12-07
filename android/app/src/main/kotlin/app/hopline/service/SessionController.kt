package app.hopline.service

import android.Manifest
import android.app.PendingIntent
import android.content.Context
import android.os.BatteryManager
import android.os.Handler
import android.os.HandlerThread
import android.os.Looper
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
import app.hopline.core.geo.Geo
import app.hopline.core.session.GroupSignal
import app.hopline.core.session.RideTotals
import app.hopline.core.session.RiderEvent
import app.hopline.core.session.RiderSnapshot
import app.hopline.core.session.Session
import app.hopline.core.session.SessionEvents
import app.hopline.core.session.SessionIdentity
import app.hopline.core.session.SessionSnapshot
import app.hopline.metrics.MetricsLog
import app.hopline.nearby.NearbyTransport
import app.hopline.safety.RideSafety
import java.io.File
import java.security.SecureRandom
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit

/**
 * Runs one ride: owns the session thread, the radio transport, the audio threads, audio routing,
 * spoken alerts, the helmet button, location and crash safety, the wake lock and the metrics log.
 *
 * Created, controlled and stopped by [HoplineService] and its callers on the main thread.
 * [onControlsChanged] runs on the main thread after mute, talk, talk mode or the help call
 * change, so the notification and the Quick Settings tile can follow.
 */
class SessionController(
    private val context: Context,
    private val group: GroupConfig,
    private val prefs: RidePrefs,
    private val onControlsChanged: () -> Unit,
    private val imOkIntent: PendingIntent,
) : SessionEvents {
    private val random = SecureRandom()
    private val thread = HandlerThread("hopline-session", Process.THREAD_PRIORITY_AUDIO).apply { start() }
    private val handler = Handler(thread.looper)
    private val main = Handler(Looper.getMainLooper())
    @Volatile private var endedBecause: String? = null
    private val gate = VoiceGate(marginDb = prefs.voiceMarginDb.toDouble()).apply { mode = prefs.talkMode }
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

    private val totals = RideTotals(System.currentTimeMillis(), batteryPctOrNull())

    private val notifier = AlertNotifier(context)
    private val safety = RideSafety(context, handler, session, announcer, ::onHelpChanged)
    private val ridersNeedingHelp = HashSet<Int>()

    @Volatile private var route = AudioRoute.SPEAKER
    private val router = AudioRouter(context) { route = it }
    private var ticks = 0

    val muted: Boolean get() = gate.muted

    @RequiresPermission(Manifest.permission.RECORD_AUDIO)
    fun start() {
        wakeLock.acquire(MAX_RIDE_MS)
        router.start()
        setHelmetButton(prefs.helmetButton)
        safety.setSaving(prefs.batterySaver)
        safety.setSharing(prefs.locationSharing)
        safety.setCrashDetection(prefs.crashDetection)
        val saver = prefs.batterySaver
        handler.post {
            session.batterySaver = saver
            session.start()
            handler.post(statusTick)
        }
        audio.noiseReduction = prefs.noiseReduction
        audio.start()
    }

    fun stop() {
        audio.stop()
        helmetButton?.close()
        helmetButton = null
        safety.stop()
        router.stop()
        val stopped = CountDownLatch(1)
        handler.post {
            handler.removeCallbacks(statusTick)
            prefs.lastRideSummary = totals.summary(System.currentTimeMillis(), batteryPctOrNull())
                .copy(endedBecause = endedBecause)
            session.stop()
            metrics.close()
            stopped.countDown()
        }
        stopped.await(STOP_TIMEOUT_MS, TimeUnit.MILLISECONDS)
        thread.quitSafely()
        announcer.close()
        ducker.release()
        notifier.clearOwnHelp()
        synchronized(ridersNeedingHelp) { ridersNeedingHelp.forEach(notifier::clearRiderNeedsHelp) }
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

    /** False if precise location is not granted; the choice is remembered either way. */
    fun setLocationSharing(enabled: Boolean): Boolean {
        prefs.locationSharing = enabled
        return safety.setSharing(enabled)
    }

    /** False if the phone has no accelerometer. */
    fun setCrashDetection(enabled: Boolean): Boolean {
        prefs.crashDetection = enabled
        return safety.setCrashDetection(enabled)
    }

    /** [marginDb] above the noise floor opens voice activation; lower is more sensitive. */
    fun setVoiceSensitivity(marginDb: Int) {
        prefs.voiceMarginDb = marginDb
        gate.marginDb = marginDb.toDouble()
    }

    fun setNoiseReduction(enabled: Boolean) {
        prefs.noiseReduction = enabled
        audio.noiseReduction = enabled
    }

    fun setBatterySaver(enabled: Boolean) {
        prefs.batterySaver = enabled
        safety.setSaving(enabled)
        handler.post { session.batterySaver = enabled }
    }

    /** For this ride only: rider ids are not kept between rides. 0 mutes the rider. */
    fun setRiderVolume(sender: Int, gain: Float) = session.playout.setGain(sender, gain)

    /** Sends this phone's voice to [sender] alone, or to the whole group again when null. */
    fun setPrivateTarget(sender: Int?) {
        handler.post { session.privateTarget = sender }
    }

    /** Changes the group key without [sender]; the result arrives as [onGroupKeyChanged]. */
    fun removeRider(sender: Int) {
        handler.post { session.removeRider(sender) }
    }

    fun callForHelp() = safety.callForHelp()

    fun imOk() = safety.imOk()

    val helpPending: Boolean get() = safety.helpPending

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

    /** Session thread. The new secret replaces the saved one, so Rejoin and the QR use it. */
    override fun onGroupKeyChanged(secret: ByteArray, removed: List<String>, leftOut: List<String>) {
        prefs.lastGroup = GroupConfig(secret, group.groupName, group.riderName)
        alert("keyChanged", removed.firstOrNull().orEmpty(), keyChangeText(removed, leftOut))
    }

    /** Session thread. The saved group no longer works, so it is forgotten and the ride ends. */
    override fun onExcluded(removed: Boolean) {
        val text = if (removed) REMOVED_TEXT else LOCKED_OUT_TEXT
        endedBecause = text
        prefs.lastGroup = null
        alert("excluded", "", text)
        main.post { HoplineService.stop(context) }
    }

    override fun onSos(rider: RiderSnapshot, active: Boolean) {
        val name = rider.name.ifEmpty { UNKNOWN_RIDER }
        if (!active) {
            synchronized(ridersNeedingHelp) { ridersNeedingHelp -= rider.sender }
            notifier.clearRiderNeedsHelp(rider.sender)
            return alert("sosCancelled", name, "$name is OK")
        }
        val distance = rider.distanceM
        val bearing = rider.bearingDeg
        val where = if (distance != null && bearing != null) {
            ", ${Geo.spokenDistance(distance)} to the ${Geo.cardinal(bearing)}"
        } else {
            ""
        }
        val text = "$name needs help$where"
        synchronized(ridersNeedingHelp) { ridersNeedingHelp += rider.sender }
        notifier.showRiderNeedsHelp(rider.sender, text)
        alert("sos", name, text)
    }

    /** Main thread. */
    private fun onHelpChanged() {
        if (safety.helpPending) notifier.showOwnHelp(safety.countdownLeftS, imOkIntent) else notifier.clearOwnHelp()
        onControlsChanged()
    }

    private fun alert(kind: String, name: String, text: String) {
        StatusHub.publishAlert(kind, name, text)
        announcer.announce(text)
    }

    /**
     * During a crash countdown or help call: "I'm OK". Otherwise push-to-talk mode latches talking
     * and voice mode mutes; a rising tone means the mic is now live.
     */
    private fun onHelmetButton() {
        if (safety.helpPending) {
            safety.imOk()
            return
        }
        if (gate.mode == TalkMode.PUSH_TO_TALK) toggleTalk() else toggleMute()
        val live = !gate.muted && (gate.mode != TalkMode.PUSH_TO_TALK || gate.pushToTalkHeld)
        announcer.chime(on = live)
    }

    private val statusTick = object : Runnable {
        override fun run() {
            if (ticks % TICKS_PER_SECOND == 0) safety.tick()
            if (ticks++ % TICKS_PER_PERIOD == 0) {
                session.periodic()
                val snapshot = session.snapshot()
                val received = session.playout.drainStats()
                metrics.onPeriod(
                    snapshot, session.playout.bufferedFrames(), audio.outputBufferMs, received,
                    session.playout.targetFrames(),
                )
                totals.onPeriod(snapshot, received)
            }
            StatusHub.publishStatus(statusMap(session.snapshot()))
            handler.postDelayed(this, STATUS_INTERVAL_MS)
        }
    }

    private fun onCapturedFrame(packet: ByteArray, capturedAtNanos: Long) {
        handler.post {
            session.sendVoice(packet)
            metrics.onFrameSent(SystemClock.elapsedRealtimeNanos() - capturedAtNanos)
            totals.onFrameSent()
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
        "locationSharing" to safety.sharing,
        "gpsOn" to safety.gpsOn,
        "hasFix" to (s.ownFix != null),
        "heading" to safety.headingDeg,
        "crashDetection" to safety.crashDetection,
        "crashCountdown" to safety.countdownLeftS,
        "helpCallActive" to safety.helpCallActive,
        "voiceMarginDb" to gate.marginDb.toInt(),
        "noiseReduction" to audio.noiseReduction,
        "noiseReductionActive" to audio.noiseReductionActive,
        "batterySaver" to safety.saving,
        "route" to route.name.lowercase(),
        "bitrate" to s.bitrate,
        "relayed" to s.relayed,
        "clockSkewMinutes" to s.clockSkewMs?.let { Math.round(it / 60_000.0).toInt() },
        "foreignVersion" to s.foreignVersion,
        "privateTarget" to s.privateTarget?.let { id ->
            mapOf(
                "id" to id,
                "name" to s.riders.firstOrNull { it.sender == id }?.name.orEmpty(),
                "ready" to s.privateReady,
            )
        },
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
                "distanceM" to it.distanceM,
                "bearingDeg" to it.bearingDeg,
                "locationAgeS" to it.locationAgeS,
                "sos" to it.sos,
                "volume" to session.playout.gain(it.sender).toDouble(),
                "link" to it.link?.name?.lowercase(),
                "talkingPrivately" to it.talkingPrivately,
                "hasKey" to it.hasKey,
            )
        },
    )

    private fun batteryPct(): Int = batteryPctOrNull() ?: 255

    private fun batteryPctOrNull(): Int? =
        battery?.getIntProperty(BatteryManager.BATTERY_PROPERTY_CAPACITY)?.takeIf { it in 0..100 }

    private companion object {
        const val STATUS_INTERVAL_MS = 250L
        const val TICKS_PER_PERIOD = (Session.HEARTBEAT_INTERVAL_MS / STATUS_INTERVAL_MS).toInt()
        const val TICKS_PER_SECOND = (1_000 / STATUS_INTERVAL_MS).toInt()
        const val MAX_RIDE_MS = 12 * 60 * 60 * 1000L
        const val STOP_TIMEOUT_MS = 1_000L
        const val VOICE_HOLDER = "voice"
        const val UNKNOWN_RIDER = "A rider"
        const val REMOVED_TEXT = "A rider removed you from this group. Ask them for the new group QR to ride together again."
        const val LOCKED_OUT_TEXT =
            "The group key changed while this phone was out of range or out of date. Scan the group's new QR to rejoin."

        fun keyChangeText(removed: List<String>, leftOut: List<String>): String {
            val parts = mutableListOf<String>()
            if (removed.isNotEmpty()) {
                parts += "${names(removed)} ${if (removed.size == 1) "was" else "were"} removed from the ride."
            }
            if (leftOut.isNotEmpty()) {
                val needs = if (leftOut.size == 1) "needs" else "need"
                parts += "${names(leftOut)} did not get the new key and $needs the new group QR."
            }
            return parts.joinToString(" ").ifEmpty { "The group key changed." }
        }

        private fun names(list: List<String>): String =
            list.map { it.ifEmpty { UNKNOWN_RIDER } }.let { if (it.size == 1) it[0] else it.dropLast(1).joinToString(", ") + " and " + it.last() }

        fun logDir(context: Context): File =
            File(context.getExternalFilesDir(null) ?: context.filesDir, "logs")
    }
}
