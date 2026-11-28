package com.dndbypass.urgentring.screening

import android.app.KeyguardManager
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.content.Context
import android.content.Intent
import android.os.Build
import android.os.PowerManager
import androidx.core.app.NotificationCompat
import com.dndbypass.urgentring.R
import com.dndbypass.urgentring.data.AppCoroutineScope
import com.dndbypass.urgentring.data.DebugLogger
import com.dndbypass.urgentring.permissions.PermissionsHelper
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.launch
import kotlinx.coroutines.withTimeoutOrNull

/**
 * Shows a full-screen, incoming-call-style alert over the lock screen for a
 * threshold-crossing call, via Notification.setFullScreenIntent() launching
 * IncomingUrgentCallActivity — the same mechanism real calling apps use.
 *
 * Some OEM skins (MIUI confirmed) silently swallow third-party full-screen notification
 * intents at the SystemUI level regardless of channel importance or permission grants —
 * dumpsys/logcat show the notification posted successfully but no activity launch is
 * ever attempted by the system. As a fallback, we also try starting the activity
 * directly from this (bound, telecom-triggered) context; on stock Android this may be
 * blocked by background-activity-launch restrictions, which is fine since the
 * notification path already covers that case there.
 *
 * This is deliberately independent of RingerOverrideManager's alarm-stream sound: if
 * neither path can show the call screen (permission not granted, OEM restriction, etc.)
 * the audible alert still fires on its own, so the visual UI here is a bonus, not a
 * single point of failure for the feature actually working.
 *
 * The activity itself shows whatever AlertController.activeAlert currently holds and
 * closes itself when that becomes null, so [dismiss] (called when the alert stops) only
 * needs to cancel the notification and remove any overlay window.
 *
 * "Full-screen urgent alert" (on by default, see AlertPresentation): on an unlocked phone MIUI
 * dropped the direct start even though startActivity "worked", leaving only the heads-up. So
 * with the setting on and "Display over other apps" granted, the direct start is exempt from
 * Android's background-start block (on Android 15+ only while a small overlay banner is visible,
 * which [show] puts up first), and if the call screen still isn't in front 1.5 s later the same
 * screen is shown as an overlay window (UrgentCallOverlay). With the setting off only the
 * notification is posted: a heads-up while the phone is in use.
 */
class FullScreenCallNotifier(context: Context) {
    private val context = context.applicationContext
    private val notificationManager = this.context.getSystemService(Context.NOTIFICATION_SERVICE) as NotificationManager

    init {
        val channel = NotificationChannel(CHANNEL_ID, "Urgent incoming calls", NotificationManager.IMPORTANCE_HIGH).apply {
            description = "Full-screen alert shown when a repeat caller crosses your threshold"
        }
        notificationManager.createNotificationChannel(channel)
    }

    /**
     * Puts [alert] on screen as [AlertPresentation.plan] decides for the "Full-screen urgent
     * alert" setting ([fullScreenSetting]). Returns whether any path (direct start, notification,
     * overlay) worked. Blocking for up to ~600 ms on Android 15+ (the pre-start banner); call off
     * the main thread.
     */
    fun show(alert: UrgentAlert, fullScreenSetting: Boolean): Boolean {
        val callerDisplayName = alert.callerName
        val callerNumber = alert.callerNumber
        val canOverlay = PermissionsHelper.canDrawOverlays(context)
        val canFsi = PermissionsHelper.canUseFullScreenIntent(context)
        val plan = AlertPresentation.plan(
            fullScreenSetting = fullScreenSetting,
            userInCall = false,
            canOverlay = canOverlay,
            canFsi = canFsi,
            sdk = Build.VERSION.SDK_INT
        )
        DebugLogger.log(
            context,
            "Alert #${alert.id} presentation setting=$fullScreenSetting overlayAllowed=$canOverlay fsiAllowed=$canFsi " +
                "banner=${plan.preOverlayBanner} direct=${plan.directStart} fsi=${plan.useFullScreenIntent} " +
                "overlayFallback=${plan.overlayFallback}"
        )
        val activityIntent = Intent(context, IncomingUrgentCallActivity::class.java).apply {
            flags = Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_CLEAR_TOP
            putExtra(IncomingUrgentCallActivity.EXTRA_NAME, callerDisplayName)
            putExtra(IncomingUrgentCallActivity.EXTRA_NUMBER, callerNumber)
        }

        // Android 15+: a background start from an overlay app needs a visible overlay window.
        val bannerShown = plan.preOverlayBanner && UrgentCallOverlay.showBanner(context, alert)

        var directLaunchWorked = false
        if (plan.directStart) {
            directLaunchWorked = runCatching {
                // With "Display over other apps" granted, Android 10+ exempts this start from the
                // background-activity-start block (Android 15+: while the banner is visible).
                context.startActivity(activityIntent)
            }.onFailure {
                DebugLogger.log(context, "Direct startActivity for call UI FAILED (${it.javaClass.simpleName}): ${it.message}")
            }.isSuccess
            // "worked" only means Android accepted the call; MIUI may still drop it silently,
            // which the overlay fallback below covers.
            DebugLogger.log(context, "Direct startActivity for call UI worked=$directLaunchWorked")
        }

        val notifyWorked = plan.postNotification && postNotification(alert, activityIntent, plan.useFullScreenIntent)

        if (plan.overlayFallback) armOverlayFallback(alert, plan)

        return directLaunchWorked || notifyWorked || bannerShown
    }

    /**
     * 1.5 s after the start: if the call screen still isn't in front while the phone is unlocked
     * and in use, an OEM skin dropped it — show the same screen as an overlay instead. Either way
     * the banner goes once it has done its job.
     */
    private fun armOverlayFallback(alert: UrgentAlert, plan: PresentationPlan) {
        AppCoroutineScope.io.launch {
            delay(OVERLAY_FALLBACK_DELAY_MS)
            val keyguard = context.getSystemService(Context.KEYGUARD_SERVICE) as? KeyguardManager
            val power = context.getSystemService(Context.POWER_SERVICE) as? PowerManager
            val resumed = AlertUiState.resumedAlertId.value == alert.id
            val showOverlay = AlertPresentation.shouldShowOverlayFallback(
                plan = plan,
                alertStillActive = AlertController.activeAlert.value?.id == alert.id,
                callScreenResumed = resumed,
                keyguardLocked = keyguard?.isKeyguardLocked == true,
                screenInteractive = power?.isInteractive != false,
                canOverlayNow = PermissionsHelper.canDrawOverlays(context)
            )
            if (showOverlay) {
                UrgentCallOverlay.showFullScreen(context, alert)
            } else if (!resumed) {
                // Give the call screen a little longer to come up (e.g. after unlocking).
                withTimeoutOrNull(BANNER_MAX_MS - OVERLAY_FALLBACK_DELAY_MS) {
                    AlertUiState.resumedAlertId.first { it == alert.id }
                }
                UrgentCallOverlay.removeBanner()
            } else {
                UrgentCallOverlay.removeBanner()
            }
        }
    }

    private fun postNotification(alert: UrgentAlert, activityIntent: Intent, withFullScreenIntent: Boolean): Boolean {
        val callerDisplayName = alert.callerName
        val callerNumber = alert.callerNumber
        val source = alert.source
        return runCatching {
            // FLAG_UPDATE_CURRENT so a second urgent caller's details replace the first's.
            val fullScreenPendingIntent = PendingIntent.getActivity(
                context,
                0,
                activityIntent,
                PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE
            )

            val builder = NotificationCompat.Builder(context, CHANNEL_ID)
                .setContentTitle(
                    if (source == CallSource.WHATSAPP) context.getString(R.string.whatsapp_urgent_call_title) else context.getString(R.string.urgent_call_title)
                )
                .setContentText(callerDisplayName ?: callerNumber ?: context.getString(R.string.unknown_caller))
                .setSmallIcon(R.drawable.ic_notification)
                .setPriority(NotificationCompat.PRIORITY_MAX)
                .setCategory(NotificationCompat.CATEGORY_CALL)
                .setContentIntent(fullScreenPendingIntent)
                .setOngoing(true)
            // Without it (setting off and not allowed, or Android 14+ grant missing) it is a heads-up.
            if (withFullScreenIntent) builder.setFullScreenIntent(fullScreenPendingIntent, true)

            notificationManager.notify(NOTIFICATION_ID, builder.build())
        }.onSuccess {
            DebugLogger.log(context, "Incoming-call notification posted fullScreenIntent=$withFullScreenIntent")
        }.onFailure {
            DebugLogger.log(context, "Incoming-call notification FAILED: ${it.message}")
        }.isSuccess
    }

    /**
     * Used instead of [show] while the user is already on a call: a plain heads-up
     * notification, never a full-screen screen launched over the in-call UI.
     */
    fun showInCallNotice(callerDisplayName: String?, callerNumber: String?, source: CallSource = CallSource.SIM): Boolean =
        runCatching {
            val notification = NotificationCompat.Builder(context, CHANNEL_ID)
                .setContentTitle(
                    if (source == CallSource.WHATSAPP) {
                        context.getString(R.string.whatsapp_urgent_call_waiting_title)
                    } else {
                        context.getString(R.string.urgent_call_waiting_title)
                    }
                )
                .setContentText(callerDisplayName ?: callerNumber ?: context.getString(R.string.unknown_caller))
                .setSmallIcon(R.drawable.ic_notification)
                .setPriority(NotificationCompat.PRIORITY_HIGH)
                .setCategory(NotificationCompat.CATEGORY_CALL)
                .setAutoCancel(true)
                .build()
            notificationManager.notify(NOTIFICATION_ID, notification)
        }.onSuccess {
            DebugLogger.log(context, "In-call urgent notice posted")
        }.onFailure {
            DebugLogger.log(context, "In-call urgent notice FAILED: ${it.message}")
        }.isSuccess

    fun dismiss() {
        runCatching { notificationManager.cancel(NOTIFICATION_ID) }
        UrgentCallOverlay.dismiss()
    }

    companion object {
        private const val OVERLAY_FALLBACK_DELAY_MS = 1_500L
        private const val BANNER_MAX_MS = 5_000L
        private const val CHANNEL_ID = "urgent_incoming_call"
        private const val NOTIFICATION_ID = 1001
    }
}
