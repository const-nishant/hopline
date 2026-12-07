package app.hopline.service

import android.content.ComponentName
import android.content.Context
import android.os.Build
import android.service.quicksettings.Tile
import android.service.quicksettings.TileService
import android.util.Log
import app.hopline.R

/** Quick Settings tile that mutes and unmutes the microphone during a ride. */
class MicTileService : TileService() {
    override fun onStartListening() = render()

    override fun onClick() {
        HoplineService.controller?.toggleMute()
        render()
    }

    private fun render() {
        val tile = qsTile ?: return
        val controller = HoplineService.controller
        tile.label = getString(R.string.tile_label)
        tile.state = when {
            controller == null -> Tile.STATE_UNAVAILABLE
            controller.muted -> Tile.STATE_INACTIVE
            else -> Tile.STATE_ACTIVE
        }
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
            tile.subtitle = getString(
                when {
                    controller == null -> R.string.tile_no_ride
                    controller.muted -> R.string.tile_muted
                    else -> R.string.tile_live
                },
            )
        }
        tile.updateTile()
    }

    companion object {
        /**
         * Asks the system to redraw the tile after the ride or the mute state changed. A tile that
         * cannot be refreshed (for example one the rider never added) must not disturb the ride.
         */
        fun refresh(context: Context) {
            try {
                requestListeningState(context, ComponentName(context, MicTileService::class.java))
            } catch (e: RuntimeException) {
                Log.w(TAG, "could not refresh the Quick Settings tile", e)
            }
        }

        private const val TAG = "MicTileService"
    }
}
