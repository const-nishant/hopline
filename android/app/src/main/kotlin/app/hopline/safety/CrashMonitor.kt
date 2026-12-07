package app.hopline.safety

import android.content.Context
import android.hardware.Sensor
import android.hardware.SensorEvent
import android.hardware.SensorEventListener
import android.hardware.SensorManager
import android.os.Handler
import app.hopline.core.safety.CrashDetector

/** Feeds the accelerometer (about 50 Hz) to a [CrashDetector] on [handler]'s thread. */
class CrashMonitor(context: Context, private val handler: Handler, private val onCrash: () -> Unit) :
    SensorEventListener {
    private val sensors = context.getSystemService(SensorManager::class.java)
    private val accelerometer = sensors.getDefaultSensor(Sensor.TYPE_ACCELEROMETER)
    private val detector = CrashDetector()

    /** False when the phone has no accelerometer. */
    fun start(): Boolean {
        val sensor = accelerometer ?: return false
        return sensors.registerListener(this, sensor, SensorManager.SENSOR_DELAY_GAME, handler)
    }

    fun stop() = sensors.unregisterListener(this)

    override fun onSensorChanged(event: SensorEvent) {
        val v = event.values
        if (detector.onSample(event.timestamp / NANOS_PER_MS, v[0], v[1], v[2])) onCrash()
    }

    override fun onAccuracyChanged(sensor: Sensor, accuracy: Int) = Unit

    private companion object {
        const val NANOS_PER_MS = 1_000_000L
    }
}
