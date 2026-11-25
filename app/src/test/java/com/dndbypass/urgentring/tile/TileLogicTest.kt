package com.dndbypass.urgentring.tile

import android.app.StatusBarManager
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class TileLogicTest {

    @Test
    fun display_off_isInactive() {
        assertEquals(TileDisplay(active = false, subtitle = TileSubtitle.OFF), TileLogic.display(false, roleHeld = true))
        assertEquals(TileDisplay(active = false, subtitle = TileSubtitle.OFF), TileLogic.display(false, roleHeld = false))
    }

    @Test
    fun display_onWithRole_isActiveOn() {
        assertEquals(TileDisplay(active = true, subtitle = TileSubtitle.ON), TileLogic.display(true, roleHeld = true))
    }

    @Test
    fun display_onWithoutRole_isActiveNeedsSetup() {
        assertEquals(
            TileDisplay(active = true, subtitle = TileSubtitle.NEEDS_SETUP),
            TileLogic.display(true, roleHeld = false)
        )
    }

    @Test
    fun click_whenOn_alwaysTurnsOff() {
        assertEquals(TileClickAction.TURN_OFF, TileLogic.onClick(featureEnabled = true, roleHeld = true))
        assertEquals(TileClickAction.TURN_OFF, TileLogic.onClick(featureEnabled = true, roleHeld = false))
    }

    @Test
    fun click_whenOffWithRole_turnsOn() {
        assertEquals(TileClickAction.TURN_ON, TileLogic.onClick(featureEnabled = false, roleHeld = true))
    }

    @Test
    fun click_whenOffWithoutRole_opensSetupInsteadOfEnabling() {
        assertEquals(TileClickAction.OPEN_SETUP, TileLogic.onClick(featureEnabled = false, roleHeld = false))
    }

    // --- WhatsApp calls (must agree with the Dashboard) ---

    @Test
    fun display_onWithoutRoleButWhatsAppWorking_isWhatsAppOnly() {
        assertEquals(
            TileDisplay(active = true, subtitle = TileSubtitle.WHATSAPP_ONLY),
            TileLogic.display(true, roleHeld = false, whatsAppCallsEnabled = true, notificationAccessGranted = true)
        )
    }

    @Test
    fun display_whatsAppOptedInWithoutAccess_needsSetupEvenWithRole() {
        assertEquals(
            TileDisplay(active = true, subtitle = TileSubtitle.NEEDS_SETUP),
            TileLogic.display(true, roleHeld = true, whatsAppCallsEnabled = true, notificationAccessGranted = false)
        )
        assertEquals(
            TileDisplay(active = true, subtitle = TileSubtitle.NEEDS_SETUP),
            TileLogic.display(true, roleHeld = false, whatsAppCallsEnabled = true, notificationAccessGranted = false)
        )
    }

    @Test
    fun display_accessGrantedButWhatsAppOff_isPlainOn() {
        // Notification access alone (switch off) is not an opted-in part, so it changes nothing.
        assertEquals(
            TileDisplay(active = true, subtitle = TileSubtitle.ON),
            TileLogic.display(true, roleHeld = true, whatsAppCallsEnabled = false, notificationAccessGranted = true)
        )
        assertEquals(
            TileDisplay(active = true, subtitle = TileSubtitle.NEEDS_SETUP),
            TileLogic.display(true, roleHeld = false, whatsAppCallsEnabled = false, notificationAccessGranted = true)
        )
    }

    @Test
    fun click_whenOffWithoutRoleButWhatsAppWorking_turnsOn() {
        assertEquals(
            TileClickAction.TURN_ON,
            TileLogic.onClick(false, roleHeld = false, whatsAppCallsEnabled = true, notificationAccessGranted = true)
        )
    }

    @Test
    fun click_whenOffWithoutRoleAndWhatsAppBroken_opensSetup() {
        assertEquals(
            TileClickAction.OPEN_SETUP,
            TileLogic.onClick(false, roleHeld = false, whatsAppCallsEnabled = true, notificationAccessGranted = false)
        )
        assertEquals(
            TileClickAction.OPEN_SETUP,
            TileLogic.onClick(false, roleHeld = false, whatsAppCallsEnabled = false, notificationAccessGranted = true)
        )
    }

    @Test
    fun addTilePrompt_hiddenBelowAndroid13() {
        assertFalse(TileLogic.shouldShowAddTilePrompt(sdkInt = 32, tileAdded = false, promptDismissed = false))
        assertFalse(TileLogic.shouldShowAddTilePrompt(sdkInt = 29, tileAdded = false, promptDismissed = false))
    }

    @Test
    fun addTilePrompt_shownOnAndroid13UntilAddedOrDismissed() {
        assertTrue(TileLogic.shouldShowAddTilePrompt(sdkInt = 33, tileAdded = false, promptDismissed = false))
        assertTrue(TileLogic.shouldShowAddTilePrompt(sdkInt = 36, tileAdded = false, promptDismissed = false))
        assertFalse(TileLogic.shouldShowAddTilePrompt(sdkInt = 36, tileAdded = true, promptDismissed = false))
        assertFalse(TileLogic.shouldShowAddTilePrompt(sdkInt = 36, tileAdded = false, promptDismissed = true))
    }

    @Test
    fun addTileOutcome_mapsSystemResultCodes() {
        assertEquals(AddTileOutcome.ADDED, TileLogic.addTileOutcome(StatusBarManager.TILE_ADD_REQUEST_RESULT_TILE_ADDED))
        assertEquals(
            AddTileOutcome.ALREADY_ADDED,
            TileLogic.addTileOutcome(StatusBarManager.TILE_ADD_REQUEST_RESULT_TILE_ALREADY_ADDED)
        )
        assertEquals(
            AddTileOutcome.DECLINED,
            TileLogic.addTileOutcome(StatusBarManager.TILE_ADD_REQUEST_RESULT_TILE_NOT_ADDED)
        )
        assertEquals(
            AddTileOutcome.FAILED,
            TileLogic.addTileOutcome(StatusBarManager.TILE_ADD_REQUEST_ERROR_APP_NOT_IN_FOREGROUND)
        )
        assertEquals(
            AddTileOutcome.FAILED,
            TileLogic.addTileOutcome(StatusBarManager.TILE_ADD_REQUEST_ERROR_REQUEST_IN_PROGRESS)
        )
    }
}
