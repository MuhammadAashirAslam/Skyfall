package com.skyfall.android.accessibility

import android.accessibilityservice.AccessibilityService
import android.app.PendingIntent
import android.content.Intent
import android.os.Build
import android.os.Handler
import android.os.Looper
import android.service.quicksettings.Tile
import android.service.quicksettings.TileService
import com.skyfall.android.core.ServiceBridge
import com.skyfall.android.ui.MainActivity

/**
 * Quick Settings tile to trigger Skyfall voice input when connected,
 * or open MainActivity for setup when Accessibility is disconnected.
 */
class SkyfallTileService : TileService() {

    private val mainHandler = Handler(Looper.getMainLooper())

    override fun onStartListening() {
        super.onStartListening()
        syncTileState()
    }

    override fun onClick() {
        super.onClick()
        val connected = ServiceBridge.accessibilityConnected.value
        syncTileState()

        if (!connected) {
            launchMainActivityAndCollapse()
            return
        }

        val collapsedViaService = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) {
            runCatching {
                SkyfallAccessibilityService.instance
                    ?.performGlobalAction(AccessibilityService.GLOBAL_ACTION_DISMISS_NOTIFICATION_SHADE)
                    ?: false
            }.getOrDefault(false)
        } else {
            false
        }

        if (!collapsedViaService) {
            launchMainActivityAndCollapse()
        }

        mainHandler.postDelayed(
            {
                ServiceBridge.onStartListeningRequest?.invoke()
            },
            START_LISTENING_DELAY_MS,
        )
    }

    private fun syncTileState() {
        val tile = qsTile ?: return
        val connected = ServiceBridge.accessibilityConnected.value
        tile.state = if (connected) Tile.STATE_ACTIVE else Tile.STATE_INACTIVE
        tile.label = TILE_LABEL
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
            tile.subtitle = if (connected) "Ready" else "Setup"
        }
        tile.updateTile()
    }

    private fun launchMainActivityAndCollapse() {
        val intent = Intent(this, MainActivity::class.java).apply {
            addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_SINGLE_TOP)
        }
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.UPSIDE_DOWN_CAKE) {
            val pendingIntent = PendingIntent.getActivity(
                this,
                0,
                intent,
                PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE,
            )
            startActivityAndCollapse(pendingIntent)
        } else {
            @Suppress("DEPRECATION")
            startActivityAndCollapse(intent)
        }
    }

    private companion object {
        const val TILE_LABEL = "Skyfall"
        const val START_LISTENING_DELAY_MS = 250L
    }
}
