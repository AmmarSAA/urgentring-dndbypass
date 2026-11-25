package com.dndbypass.urgentring.tile

import android.app.StatusBarManager

// Pure decision logic for the Quick Settings tile and the Dashboard "Add to Quick Settings"
// prompt, kept free of Android calls so it can be unit-tested on the JVM.

/** What the tile shows. [active] maps to Tile.STATE_ACTIVE / STATE_INACTIVE. */
data class TileDisplay(val active: Boolean, val subtitle: TileSubtitle)

enum class TileSubtitle {
    ON,
    OFF,
    NEEDS_SETUP,

    /** On, call screening missing, but WhatsApp calls work (the Dashboard's "Only WhatsApp calls…"). */
    WHATSAPP_ONLY
}

/** What a tap on the tile should do. */
enum class TileClickAction {
    TURN_ON,
    TURN_OFF,

    /** Turning on would leave a broken state (nothing at all can ring through), so open the app's setup instead. */
    OPEN_SETUP
}

object TileLogic {

    /**
     * The tile always mirrors the master switch, and agrees with the Dashboard. "Needs setup" flags
     * a switch that is on but where nothing can ring through (no call-screening role and no working
     * WhatsApp calls), or where a part the user opted into is broken (WhatsApp calls on but
     * Notification access off). With only WhatsApp working it says so ("WhatsApp only").
     */
    fun display(
        featureEnabled: Boolean,
        roleHeld: Boolean,
        whatsAppCallsEnabled: Boolean = false,
        notificationAccessGranted: Boolean = false
    ): TileDisplay {
        val whatsAppWorking = whatsAppCallsEnabled && notificationAccessGranted
        val whatsAppNeedsAccess = whatsAppCallsEnabled && !notificationAccessGranted
        return when {
            !featureEnabled -> TileDisplay(active = false, subtitle = TileSubtitle.OFF)
            !roleHeld && !whatsAppWorking -> TileDisplay(active = true, subtitle = TileSubtitle.NEEDS_SETUP)
            whatsAppNeedsAccess -> TileDisplay(active = true, subtitle = TileSubtitle.NEEDS_SETUP)
            !roleHeld -> TileDisplay(active = true, subtitle = TileSubtitle.WHATSAPP_ONLY)
            else -> TileDisplay(active = true, subtitle = TileSubtitle.ON)
        }
    }

    /**
     * Same gate as the Dashboard switch: turning off is always allowed; turning on needs something
     * that can ring through — the call-screening role (which can only be requested from an
     * Activity, not from a tile) or working WhatsApp calls.
     */
    fun onClick(
        featureEnabled: Boolean,
        roleHeld: Boolean,
        whatsAppCallsEnabled: Boolean = false,
        notificationAccessGranted: Boolean = false
    ): TileClickAction = when {
        featureEnabled -> TileClickAction.TURN_OFF
        roleHeld || (whatsAppCallsEnabled && notificationAccessGranted) -> TileClickAction.TURN_ON
        else -> TileClickAction.OPEN_SETUP
    }

    /** StatusBarManager.requestAddTileService exists from Android 13 (API 33). */
    const val MIN_SDK_ADD_TILE_REQUEST = 33

    fun shouldShowAddTilePrompt(sdkInt: Int, tileAdded: Boolean, promptDismissed: Boolean): Boolean =
        sdkInt >= MIN_SDK_ADD_TILE_REQUEST && !tileAdded && !promptDismissed

    /** Maps a StatusBarManager.requestAddTileService result code to what the app should do next. */
    fun addTileOutcome(resultCode: Int): AddTileOutcome = when (resultCode) {
        StatusBarManager.TILE_ADD_REQUEST_RESULT_TILE_ADDED -> AddTileOutcome.ADDED
        StatusBarManager.TILE_ADD_REQUEST_RESULT_TILE_ALREADY_ADDED -> AddTileOutcome.ALREADY_ADDED
        // The user said no in the system dialog: treat it as a dismissal so we stop asking
        // (the system also rate-limits repeat requests after a refusal).
        StatusBarManager.TILE_ADD_REQUEST_RESULT_TILE_NOT_ADDED -> AddTileOutcome.DECLINED
        // Any TILE_ADD_REQUEST_ERROR_* (request already showing, app not in foreground,
        // no status bar service, ...): keep the prompt and point at the manual route.
        else -> AddTileOutcome.FAILED
    }
}

enum class AddTileOutcome { ADDED, ALREADY_ADDED, DECLINED, FAILED }
