package app.hopline.nearby

import android.bluetooth.BluetoothManager
import android.content.Context
import android.content.pm.PackageManager
import com.google.android.gms.common.ConnectionResult
import com.google.android.gms.common.GoogleApiAvailability

/**
 * Which radio transports this phone could use, detected at runtime.
 *
 * Only Nearby Connections is implemented. Wi-Fi Aware and BLE Coded PHY are reported so field
 * testers can see which phones could use them later.
 */
data class TransportCapabilities(
    val nearbyAvailable: Boolean,
    val wifiAware: Boolean,
    val bleCodedPhy: Boolean,
) {
    fun toMap(): Map<String, Boolean> = mapOf(
        "nearby" to nearbyAvailable,
        "wifiAware" to wifiAware,
        "bleCodedPhy" to bleCodedPhy,
    )

    companion object {
        fun detect(context: Context): TransportCapabilities {
            val playServices = GoogleApiAvailability.getInstance().isGooglePlayServicesAvailable(context)
            val adapter = context.getSystemService(BluetoothManager::class.java)?.adapter
            return TransportCapabilities(
                nearbyAvailable = playServices == ConnectionResult.SUCCESS,
                wifiAware = context.packageManager.hasSystemFeature(PackageManager.FEATURE_WIFI_AWARE),
                bleCodedPhy = adapter?.isLeCodedPhySupported == true,
            )
        }
    }
}
