package app.hopline.metrics

import android.os.BatteryManager
import android.util.Log
import app.hopline.core.audio.AudioFormat
import app.hopline.core.audio.JitterStats
import app.hopline.core.session.SessionSnapshot
import java.io.File
import java.io.IOException
import java.io.Writer
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

/**
 * CSV logs for manual field tests, written under the app's external files dir in `logs/`.
 *
 * latency-*.csv has one row per [LATENCY_ROW_PERIODS] heartbeat periods with any voice activity.
 * Mouth-to-ear is an estimate: one frame of capture, plus this phone's capture-to-send time (as a
 * stand-in for the talker's), plus talker hops times half the neighbour round-trip time, plus jitter
 * buffer depth, plus output buffer length. Driver and radio latency the app cannot see is not
 * included; README describes a clap test that measures the whole path.
 *
 * battery-*.csv has one row per [BATTERY_ROW_PERIODS] periods and a summary row with %/hour.
 *
 * Confined to the session thread. An I/O failure turns logging off for the rest of the ride.
 */
class MetricsLog(dir: File, private val battery: BatteryManager?, private val nowMs: () -> Long) {
    private var latency: Writer? = null
    private var batteryLog: Writer? = null
    private val startMs = nowMs()
    private val startLevel = level()
    private var periods = 0
    private var txFrames = 0
    private var txNanosSum = 0L
    private var txNanosMax = 0L
    private var rxSamples = 0
    private var jitterFramesSum = 0
    private var outputMs = 0
    private var talkerHopsMax = 0
    private var rttSum = 0L
    private var rttCount = 0
    private var rx = JitterStats()
    private var targetFramesMax = 0

    init {
        try {
            dir.mkdirs()
            val stamp = SimpleDateFormat("yyyyMMdd-HHmmss", Locale.US).format(Date(startMs))
            latency = File(dir, "latency-$stamp.csv").bufferedWriter().also {
                it.write("time,tx_frames,capture_to_send_ms_avg,capture_to_send_ms_max,jitter_ms_avg,output_ms,talker_hops,neighbour_rtt_ms_avg,estimated_mouth_to_ear_ms,rx_played,rx_stalled,rx_lost,rx_late,rx_skipped,jitter_target_ms_max\n")
            }
            batteryLog = File(dir, "battery-$stamp.csv").bufferedWriter().also {
                it.write("time,level_pct,charge_uah,elapsed_min,drain_pct_per_hour\n")
            }
        } catch (e: IOException) {
            disable(e)
        }
    }

    /** Records the time from microphone to handing a frame to the radio. */
    fun onFrameSent(captureToSendNanos: Long) {
        txFrames++
        txNanosSum += captureToSendNanos
        txNanosMax = maxOf(txNanosMax, captureToSendNanos)
    }

    /** Called once per heartbeat period with the current state. */
    fun onPeriod(snapshot: SessionSnapshot, jitterFrames: Int, outputBufferMs: Int, received: JitterStats, targetFrames: Int) {
        periods++
        outputMs = outputBufferMs
        rx += received
        targetFramesMax = maxOf(targetFramesMax, targetFrames)
        val talkers = snapshot.riders.filter { it.talking }
        if (talkers.isNotEmpty()) {
            rxSamples++
            jitterFramesSum += jitterFrames
            talkerHopsMax = maxOf(talkerHopsMax, talkers.maxOf { it.hops })
        }
        snapshot.riders.mapNotNull { it.rttMs }.forEach {
            rttSum += it
            rttCount++
        }
        if (periods % LATENCY_ROW_PERIODS == 0) writeLatencyRow()
        if (periods % BATTERY_ROW_PERIODS == 0) writeBatteryRow(summary = false)
    }

    fun close() {
        writeBatteryRow(summary = true)
        listOfNotNull(latency, batteryLog).forEach { runCatching { it.close() } }
        latency = null
        batteryLog = null
    }

    private fun writeLatencyRow() {
        if (txFrames == 0 && rxSamples == 0 && rx.played == 0) return
        val txAvg = if (txFrames > 0) txNanosSum / txFrames / 1e6 else 0.0
        val jitterMs = if (rxSamples > 0) jitterFramesSum * AudioFormat.FRAME_MS.toDouble() / rxSamples else 0.0
        val rtt = if (rttCount > 0) rttSum.toDouble() / rttCount else 0.0
        val estimate = if (rxSamples > 0) {
            AudioFormat.FRAME_MS + txAvg + talkerHopsMax * rtt / 2 + jitterMs + outputMs
        } else {
            Double.NaN
        }
        write(latency, listOf(time(), txFrames, fmt(txAvg), fmt(txNanosMax / 1e6), fmt(jitterMs), outputMs, talkerHopsMax, fmt(rtt), fmt(estimate), rx.played, rx.stalled, rx.lost, rx.late, rx.skipped, targetFramesMax * AudioFormat.FRAME_MS))
        rx = JitterStats()
        targetFramesMax = 0
        txFrames = 0
        txNanosSum = 0
        txNanosMax = 0
        rxSamples = 0
        jitterFramesSum = 0
        talkerHopsMax = 0
        rttSum = 0
        rttCount = 0
    }

    private fun writeBatteryRow(summary: Boolean) {
        val level = level()
        val elapsedMin = (nowMs() - startMs) / 60_000.0
        val perHour = if (summary && elapsedMin > 0 && level >= 0 && startLevel >= 0) {
            (startLevel - level) / (elapsedMin / 60)
        } else {
            Double.NaN
        }
        val charge = battery?.getLongProperty(BatteryManager.BATTERY_PROPERTY_CHARGE_COUNTER) ?: -1
        write(batteryLog, listOf(time(), level, charge, fmt(elapsedMin), fmt(perHour)))
    }

    private fun level(): Int = battery?.getIntProperty(BatteryManager.BATTERY_PROPERTY_CAPACITY) ?: -1

    private fun write(writer: Writer?, values: List<Any>) {
        if (writer == null) return
        try {
            writer.write(values.joinToString(",", postfix = "\n"))
            writer.flush()
        } catch (e: IOException) {
            disable(e)
        }
    }

    private fun disable(e: IOException) {
        Log.w(TAG, "metrics logging disabled", e)
        latency = null
        batteryLog = null
    }

    private fun time() = SimpleDateFormat("HH:mm:ss", Locale.US).format(Date(nowMs()))

    private fun fmt(v: Double) = if (v.isNaN()) "" else String.format(Locale.US, "%.1f", v)

    private companion object {
        const val TAG = "HoplineMetrics"
        const val LATENCY_ROW_PERIODS = 5
        const val BATTERY_ROW_PERIODS = 30
    }
}
