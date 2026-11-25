package com.dndbypass.urgentring.tile

import android.annotation.SuppressLint
import android.app.PendingIntent
import android.content.ComponentName
import android.content.Context
import android.content.Intent
import android.os.Build
import android.service.quicksettings.Tile
import android.service.quicksettings.TileService
import com.dndbypass.urgentring.MainActivity
import com.dndbypass.urgentring.R
import com.dndbypass.urgentring.data.SettingsRepository
import com.dndbypass.urgentring.permissions.PermissionsHelper
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.launch

/**
 * Quick Settings tile that mirrors and flips the master switch (SettingsRepository.featureEnabled)
 * without opening the app. Not an "active" tile: the system binds it every time the Quick Settings
 * panel opens and we re-read DataStore then, so it can never show a stale state. While the panel
 * is open, in-app changes are pushed through [requestUpdate].
 */
class UrgentRingTileService : TileService() {

    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Main.immediate)
    private val settingsRepository by lazy { SettingsRepository(applicationContext) }
    private var listeningJob: Job? = null

    override fun onStartListening() {
        super.onStartListening()
        listeningJob?.cancel()
        // Follow the stored value for as long as the panel is open, so a change made elsewhere
        // (or our own click's write) shows up immediately.
        listeningJob = scope.launch {
            combine(settingsRepository.featureEnabled, settingsRepository.whatsAppCallsEnabled) { enabled, whatsApp ->
                enabled to whatsApp
            }.collect { (enabled, whatsApp) -> render(enabled, whatsApp) }
        }
    }

    override fun onStopListening() {
        listeningJob?.cancel()
        listeningJob = null
        super.onStopListening()
    }

    override fun onClick() {
        super.onClick()
        // A tile works on the lock screen too; don't let whoever holds the phone switch the
        // protection off (or on) without unlocking it first.
        if (isLocked) unlockAndRun { handleClick() } else handleClick()
    }

    override fun onTileAdded() {
        super.onTileAdded()
        scope.launch { settingsRepository.setQsTileAdded(true) }
    }

    override fun onTileRemoved() {
        scope.launch { settingsRepository.setQsTileAdded(false) }
        super.onTileRemoved()
    }

    override fun onDestroy() {
        scope.cancel()
        super.onDestroy()
    }

    private fun handleClick() {
        scope.launch {
            val enabled = settingsRepository.featureEnabled.first()
            val whatsApp = settingsRepository.whatsAppCallsEnabled.first()
            val roleHeld = PermissionsHelper.isCallScreeningRoleHeld(applicationContext)
            val access = PermissionsHelper.isNotificationListenerEnabled(applicationContext)
            when (TileLogic.onClick(enabled, roleHeld, whatsApp, access)) {
                TileClickAction.TURN_OFF -> settingsRepository.setFeatureEnabled(false)
                TileClickAction.TURN_ON -> settingsRepository.setFeatureEnabled(true)
                TileClickAction.OPEN_SETUP -> openSetup()
            }
            // Render right away in case the click came in while not listening.
            render(settingsRepository.featureEnabled.first(), whatsApp)
        }
    }

    private fun render(featureEnabled: Boolean, whatsAppCallsEnabled: Boolean) {
        val tile = qsTile ?: return
        val display = TileLogic.display(
            featureEnabled,
            roleHeld = PermissionsHelper.isCallScreeningRoleHeld(applicationContext),
            whatsAppCallsEnabled = whatsAppCallsEnabled,
            notificationAccessGranted = PermissionsHelper.isNotificationListenerEnabled(applicationContext)
        )
        val subtitle = getString(
            when (display.subtitle) {
                TileSubtitle.ON -> R.string.qs_tile_subtitle_on
                TileSubtitle.OFF -> R.string.qs_tile_subtitle_off
                TileSubtitle.NEEDS_SETUP -> R.string.qs_tile_subtitle_needs_setup
                TileSubtitle.WHATSAPP_ONLY -> R.string.qs_tile_subtitle_whatsapp_only
            }
        )
        tile.state = if (display.active) Tile.STATE_ACTIVE else Tile.STATE_INACTIVE
        tile.label = getString(R.string.qs_tile_label)
        tile.subtitle = subtitle
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.R) tile.stateDescription = subtitle
        tile.updateTile()
    }

    // The call-screening role can only be requested from an Activity, so turning on with nothing
    // able to ring through opens the app's Permissions screen instead of saving a switch that can't work.
    @SuppressLint("StartActivityAndCollapseDeprecated")
    private fun openSetup() {
        val intent = MainActivity.openPermissionsIntent(this)
        try {
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.UPSIDE_DOWN_CAKE) {
                // The Intent overload throws on Android 14+ for apps targeting 34+.
                startActivityAndCollapse(
                    PendingIntent.getActivity(
                        this,
                        REQUEST_OPEN_SETUP,
                        intent,
                        PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE
                    )
                )
            } else {
                @Suppress("DEPRECATION")
                startActivityAndCollapse(intent)
            }
        } catch (e: RuntimeException) {
            // Never crash the system UI's tile; the user can still open the app themselves.
        }
    }

    companion object {
        private const val REQUEST_OPEN_SETUP = 3001

        /** Asks the system to rebind the tile so it re-reads the switch (no-op if the tile isn't added). */
        fun requestUpdate(context: Context) {
            try {
                requestListeningState(context, ComponentName(context, UrgentRingTileService::class.java))
            } catch (e: RuntimeException) {
                // Some ROMs throw (e.g. no QS service, or the tile was never added); nothing to update then.
            }
        }
    }
}
