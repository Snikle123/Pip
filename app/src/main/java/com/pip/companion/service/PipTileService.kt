package com.pip.companion.service

import android.app.PendingIntent
import android.content.Intent
import android.os.Build
import android.service.quicksettings.Tile
import android.service.quicksettings.TileService
import com.pip.companion.MainActivity

class PipTileService : TileService() {

    override fun onStartListening() {
        super.onStartListening()
        refreshTile()
    }

    override fun onClick() {
        super.onClick()
        val service = PipAccessibilityService.activeInstance
        if (service != null) {
            service.toggleManualOverlay()
            refreshTile()
        } else {
            val intent = Intent(this, MainActivity::class.java).apply {
                addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
            }
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.UPSIDE_DOWN_CAKE) {
                val pending = PendingIntent.getActivity(
                    this,
                    0,
                    intent,
                    PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT
                )
                startActivityAndCollapse(pending)
            } else {
                @Suppress("DEPRECATION")
                startActivityAndCollapse(intent)
            }
        }
    }

    private fun refreshTile() {
        val tile = qsTile ?: return
        val running = PipAccessibilityService.isRunning.value
        val pinned = PipAccessibilityService.isManualOverlayEnabled.value

        tile.state = when {
            !running -> Tile.STATE_INACTIVE
            pinned -> Tile.STATE_ACTIVE
            else -> Tile.STATE_INACTIVE
        }
        tile.label = "Pip Overlay"
        tile.subtitle = when {
            !running -> "Tap to enable"
            pinned -> "Pinned On"
            else -> "Auto"
        }
        tile.updateTile()
    }
}