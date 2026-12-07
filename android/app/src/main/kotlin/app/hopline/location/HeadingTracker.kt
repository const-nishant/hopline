package app.hopline.location

import android.content.Context
import android.hardware.GeomagneticField
import android.hardware.Sensor
import android.hardware.SensorEvent
import android.hardware.SensorEventListener
import android.hardware.SensorManager
import android.location.Location
import android.os.SystemClock
import kotlin.math.abs

/**
 * Which way the rider faces, in degrees from true north.
 *
 * While moving, the GPS course is used: a compass on a motorcycle is thrown off by the engine and
 * the frame. When stopped or slow, the rotation-vector sensor gives the direction the phone's top
 * points when it lies flat, or its back points when it stands upright on a mount, corrected from
 * magnetic to true north.
 */
class HeadingTracker(context: Context) : SensorEventListener {
    private val sensors = context.getSystemService(SensorManager::class.java)
    private val rotation = sensors.getDefaultSensor(Sensor.TYPE_ROTATION_VECTOR)
    private val matrix = FloatArray(9)
    private val remapped = FloatArray(9)
    private val angles = FloatArray(3)

    @Volatile private var compassDeg: Float? = null
    @Volatile private var declinationDeg = 0f
    @Volatile private var course: Pair<Float, Long>? = null

    /** Degrees clockwise from true north, or null when neither GPS course nor compass is available. */
    val headingDeg: Int?
        get() {
            val moving = course?.takeIf { SystemClock.elapsedRealtime() - it.second < COURSE_VALID_MS }
            val deg = moving?.first ?: compassDeg?.let { it + declinationDeg } ?: return null
            return ((deg % 360 + 360) % 360).toInt()
        }

    /** Starts, or restarts at the new rate, about 15 compass readings a second, or 5 when [saving]. */
    fun start(saving: Boolean) {
        sensors.unregisterListener(this)
        val rate = if (saving) SensorManager.SENSOR_DELAY_NORMAL else SensorManager.SENSOR_DELAY_UI
        rotation?.let { sensors.registerListener(this, it, rate) }
    }

    fun stop() = sensors.unregisterListener(this)

    /** Main thread. */
    fun onFix(location: Location) {
        declinationDeg = GeomagneticField(
            location.latitude.toFloat(), location.longitude.toFloat(), location.altitude.toFloat(), location.time,
        ).declination
        if (location.hasBearing() && location.hasSpeed() && location.speed >= MIN_COURSE_SPEED_MPS) {
            course = location.bearing to SystemClock.elapsedRealtime()
        }
    }

    override fun onSensorChanged(event: SensorEvent) {
        SensorManager.getRotationMatrixFromVector(matrix, event.values)
        SensorManager.getOrientation(matrix, angles)
        if (abs(angles[1]) > UPRIGHT_PITCH_RAD) {
            SensorManager.remapCoordinateSystem(matrix, SensorManager.AXIS_X, SensorManager.AXIS_Z, remapped)
            SensorManager.getOrientation(remapped, angles)
        }
        compassDeg = Math.toDegrees(angles[0].toDouble()).toFloat()
    }

    override fun onAccuracyChanged(sensor: Sensor, accuracy: Int) = Unit

    private companion object {
        const val MIN_COURSE_SPEED_MPS = 3f
        const val COURSE_VALID_MS = 5_000L
        const val UPRIGHT_PITCH_RAD = 0.785f
    }
}
