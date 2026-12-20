package com.neptype.voice.service

import android.service.quicksettings.Tile
import android.service.quicksettings.TileService
import com.neptype.voice.overlay.OverlayCoordinator

/**
 * Quick Settings Tile that summons or hides the NepType floating overlay from anywhere.
 */
class NepTypeTileService : TileService() {

    override fun onStartListening() {
        super.onStartListening()
        syncTile()
    }

    override fun onClick() {
        super.onClick()
        OverlayCoordinator.toggleOverlayManually(applicationContext)
        syncTile()
    }

    private fun syncTile() {
        val tile = qsTile ?: return
        val active = OverlayCoordinator.state.value.overlayVisible || OverlayCoordinator.state.value.manuallySummoned
        tile.state = if (active) Tile.STATE_ACTIVE else Tile.STATE_INACTIVE
        tile.updateTile()
    }
}
