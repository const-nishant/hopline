package app.hopline.location

import android.Manifest
import android.content.Context
import android.location.Location
import android.location.LocationListener
import android.location.LocationManager
import android.os.Bundle
import android.os.Looper
import androidx.annotation.RequiresPermission

/**
 * GPS fixes every 2 s from the platform location manager (no Google location service needed).
 * [onFix] and [onAvailability] run on the main thread.
 */
class LocationTracker(
    context: Context,
    private val onFix: (Location) -> Unit,
    private val onAvailability: (Boolean) -> Unit,
) {
    private val manager = context.getSystemService(LocationManager::class.java)

    /** Every callback is implemented: before Android 11 the platform declares them abstract. */
    private val listener = object : LocationListener {
        override fun onLocationChanged(location: Location) = onFix(location)

        override fun onProviderEnabled(provider: String) = onAvailability(true)

        override fun onProviderDisabled(provider: String) = onAvailability(false)

        @Suppress("OVERRIDE_DEPRECATION")
        override fun onStatusChanged(provider: String?, status: Int, extras: Bundle?) = Unit
    }

    @RequiresPermission(Manifest.permission.ACCESS_FINE_LOCATION)
    fun start() {
        onAvailability(manager.isProviderEnabled(LocationManager.GPS_PROVIDER))
        manager.requestLocationUpdates(LocationManager.GPS_PROVIDER, INTERVAL_MS, 0f, listener, Looper.getMainLooper())
    }

    fun stop() = manager.removeUpdates(listener)

    private companion object {
        const val INTERVAL_MS = 2_000L
    }
}
