package com.dndbypass.urgentring.screening

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class AlertPresentationTest {

    private val sdks = listOf(29, 33, 34, 35, 36)
    private val bools = listOf(false, true)

    @Test
    fun inCall_neverFullScreen_anyCombination() {
        for (setting in bools) for (overlay in bools) for (fsi in bools) for (sdk in sdks) {
            val plan = AlertPresentation.plan(setting, userInCall = true, canOverlay = overlay, canFsi = fsi, sdk = sdk)
            assertFalse(plan.directStart)
            assertFalse(plan.preOverlayBanner)
            assertFalse(plan.overlayFallback)
            assertFalse(plan.useFullScreenIntent)
            assertTrue(plan.postNotification)
            assertTrue(plan.headsUpOnly)
        }
    }

    @Test
    fun settingOff_neverDirectStartOrOverlay() {
        for (overlay in bools) for (fsi in bools) for (sdk in sdks) {
            val plan = AlertPresentation.plan(false, userInCall = false, canOverlay = overlay, canFsi = fsi, sdk = sdk)
            assertFalse(plan.directStart)
            assertFalse(plan.preOverlayBanner)
            assertFalse(plan.overlayFallback)
            assertTrue(plan.postNotification)
            // The lock-screen path stays when allowed.
            assertEquals(fsi, plan.useFullScreenIntent)
        }
    }

    @Test
    fun settingOff_withoutFsi_isHeadsUpOnly() {
        assertTrue(AlertPresentation.plan(false, false, canOverlay = true, canFsi = false, sdk = 34).headsUpOnly)
        assertFalse(AlertPresentation.plan(false, false, canOverlay = true, canFsi = true, sdk = 34).headsUpOnly)
    }

    @Test
    fun settingOn_withOverlay_api35Plus_bannerFirst() {
        for (sdk in listOf(35, 36)) {
            val plan = AlertPresentation.plan(true, false, canOverlay = true, canFsi = true, sdk = sdk)
            assertEquals(PresentationPlan(true, true, true, true, true), plan)
        }
    }

    @Test
    fun settingOn_withOverlay_api34AndBelow_noBanner() {
        for (sdk in listOf(29, 33, 34)) {
            val plan = AlertPresentation.plan(true, false, canOverlay = true, canFsi = true, sdk = sdk)
            assertEquals(PresentationPlan(false, true, true, true, true), plan)
        }
    }

    @Test
    fun settingOn_withoutOverlay_stillDirectStartAndNotification() {
        for (sdk in sdks) {
            val plan = AlertPresentation.plan(true, false, canOverlay = false, canFsi = true, sdk = sdk)
            assertTrue(plan.directStart)
            assertFalse(plan.preOverlayBanner)
            assertFalse(plan.overlayFallback)
            assertTrue(plan.postNotification)
            assertTrue(plan.useFullScreenIntent)
        }
    }

    @Test
    fun settingOn_withoutFsi_notificationWithoutFullScreenIntent() {
        val plan = AlertPresentation.plan(true, false, canOverlay = true, canFsi = false, sdk = 36)
        assertTrue(plan.directStart)
        assertTrue(plan.postNotification)
        assertFalse(plan.useFullScreenIntent)
        assertTrue(plan.overlayFallback)
        assertTrue(plan.preOverlayBanner)
        assertFalse(plan.headsUpOnly)
    }

    @Test
    fun overlayFallback_onlyWhenUnlockedInteractiveAndScreenNotUp() {
        val on = AlertPresentation.plan(true, false, canOverlay = true, canFsi = true, sdk = 36)
        fun fallback(
            plan: PresentationPlan = on,
            active: Boolean = true,
            resumed: Boolean = false,
            locked: Boolean = false,
            interactive: Boolean = true,
            canOverlay: Boolean = true
        ) = AlertPresentation.shouldShowOverlayFallback(plan, active, resumed, locked, interactive, canOverlay)

        assertTrue(fallback())
        assertFalse(fallback(active = false))
        assertFalse(fallback(resumed = true))
        assertFalse(fallback(locked = true))
        assertFalse(fallback(interactive = false))
        assertFalse(fallback(canOverlay = false))
        assertFalse(fallback(plan = AlertPresentation.plan(false, false, true, true, 36)))
        assertFalse(fallback(plan = AlertPresentation.plan(true, true, true, true, 36)))
    }
}
