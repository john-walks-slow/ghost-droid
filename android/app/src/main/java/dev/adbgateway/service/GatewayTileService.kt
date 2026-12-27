package dev.adbgateway.service

import android.service.quicksettings.Tile
import android.service.quicksettings.TileService

class GatewayTileService : TileService() {
    override fun onStartListening() {
        super.onStartListening()
        syncTile()
    }

    override fun onClick() {
        super.onClick()
        if (GatewayForegroundService.running.value) {
            GatewayForegroundService.stop(this)
        } else {
            GatewayForegroundService.start(this)
        }
        syncTile()
    }

    private fun syncTile() {
        val tile = qsTile ?: return
        val active = GatewayForegroundService.running.value
        tile.state = if (active) Tile.STATE_ACTIVE else Tile.STATE_INACTIVE
        tile.subtitle = if (active) "Online" else "Stopped"
        tile.updateTile()
    }
}
