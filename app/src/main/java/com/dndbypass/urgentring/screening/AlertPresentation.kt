package com.dndbypass.urgentring.screening

import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow

/**
 * How one urgent alert is put on screen. Pure (see [AlertPresentation.plan]); carried out by
 * FullScreenCallNotifier.
 */
data class PresentationPlan(
    /** Android 15+ with "Display over other apps": a small visible overlay first, because
     *  Android 15 only lets an overlay app start an activity from the background while it has a
     *  visible overlay window. */
    val preOverlayBanner: Boolean,
    /** startActivity(IncomingUrgentCallActivity) straight away. */
    val directStart: Boolean,
    /** Post the urgent-call notification (always, so the alert is never invisible). */
    val postNotification: Boolean,
    /** Give that notification its full-screen intent (the lock-screen path; Android 14+ needs
     *  the user's grant). Without it the notification is a heads-up. */
    val useFullScreenIntent: Boolean,
    /** If the call screen still isn't in front shortly after, show it as a full-screen overlay
     *  window instead (an OEM skin such as MIUI dropped the activity start). */
    val overlayFallback: Boolean
) {
    /** Nothing beyond the notification, and that only as a heads-up. */
    val headsUpOnly: Boolean get() = !directStart && !overlayFallback && !preOverlayBanner && !useFullScreenIntent
}

object AlertPresentation {
    const val SDK_VANILLA_ICE_CREAM = 35

    /**
     * @param fullScreenSetting the "Full-screen urgent alert" setting (default on)
     * @param userInCall the user was already on a call when this one rang
     * @param canOverlay "Display over other apps" is granted
     * @param canFsi full-screen intents are allowed (always below Android 14)
     */
    fun plan(fullScreenSetting: Boolean, userInCall: Boolean, canOverlay: Boolean, canFsi: Boolean, sdk: Int): PresentationPlan = when {
        // Never a full-screen screen over the in-call UI: a heads-up notice only.
        userInCall -> PresentationPlan(
            preOverlayBanner = false,
            directStart = false,
            postNotification = true,
            useFullScreenIntent = false,
            overlayFallback = false
        )
        // Setting off: just the notification. Android shows it full screen on the lock screen
        // (when allowed) and as a heads-up while the phone is in use.
        !fullScreenSetting -> PresentationPlan(
            preOverlayBanner = false,
            directStart = false,
            postNotification = true,
            useFullScreenIntent = canFsi,
            overlayFallback = false
        )
        else -> PresentationPlan(
            preOverlayBanner = canOverlay && sdk >= SDK_VANILLA_ICE_CREAM,
            directStart = true,
            postNotification = true,
            useFullScreenIntent = canFsi,
            overlayFallback = canOverlay
        )
    }

    /**
     * Whether the full-screen overlay should replace a call screen that didn't come up.
     * An overlay can't draw over the keyguard, so a locked phone relies on the full-screen
     * notification and the activity's show-when-locked instead.
     */
    fun shouldShowOverlayFallback(
        plan: PresentationPlan,
        alertStillActive: Boolean,
        callScreenResumed: Boolean,
        keyguardLocked: Boolean,
        screenInteractive: Boolean,
        canOverlayNow: Boolean
    ): Boolean = plan.overlayFallback && alertStillActive && !callScreenResumed &&
        !keyguardLocked && screenInteractive && canOverlayNow
}

/** Which alert IncomingUrgentCallActivity is showing in the foreground right now, if any. */
object AlertUiState {
    private val _resumedAlertId = MutableStateFlow<Long?>(null)
    val resumedAlertId: StateFlow<Long?> = _resumedAlertId.asStateFlow()

    fun markResumed(alertId: Long?) {
        _resumedAlertId.value = alertId
    }

    fun markPaused() {
        _resumedAlertId.value = null
    }
}
