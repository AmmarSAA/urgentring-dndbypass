package com.dndbypass.urgentring.permissions

import android.app.NotificationManager
import android.app.role.RoleManager
import android.content.Context
import android.content.Intent
import android.net.Uri
import android.os.Build
import android.os.PowerManager
import android.provider.Settings
import androidx.core.app.NotificationManagerCompat
import com.dndbypass.urgentring.screening.WhatsAppCallListener

object PermissionsHelper {

    fun isCallScreeningRoleHeld(context: Context): Boolean {
        val roleManager = context.getSystemService(Context.ROLE_SERVICE) as? RoleManager ?: return false
        return roleManager.isRoleHeld(RoleManager.ROLE_CALL_SCREENING)
    }

    fun requestCallScreeningRoleIntent(context: Context): Intent {
        val roleManager = context.getSystemService(Context.ROLE_SERVICE) as RoleManager
        return roleManager.createRequestRoleIntent(RoleManager.ROLE_CALL_SCREENING)
    }

    fun isIgnoringBatteryOptimizations(context: Context): Boolean {
        val powerManager = context.getSystemService(Context.POWER_SERVICE) as PowerManager
        return powerManager.isIgnoringBatteryOptimizations(context.packageName)
    }

    fun ignoreBatteryOptimizationsIntent(context: Context): Intent =
        Intent(Settings.ACTION_REQUEST_IGNORE_BATTERY_OPTIMIZATIONS).apply {
            data = Uri.parse("package:${context.packageName}")
        }

    // Android 14+ requires explicit user grant for a non-calling-role app to launch a
    // full-screen intent; before that it was allowed by default with the manifest
    // permission alone.
    fun canUseFullScreenIntent(context: Context): Boolean {
        if (Build.VERSION.SDK_INT < Build.VERSION_CODES.UPSIDE_DOWN_CAKE) return true
        val notificationManager = context.getSystemService(Context.NOTIFICATION_SERVICE) as NotificationManager
        return notificationManager.canUseFullScreenIntent()
    }

    fun fullScreenIntentSettingsIntent(context: Context): Intent =
        Intent(Settings.ACTION_MANAGE_APP_USE_FULL_SCREEN_INTENT).apply {
            data = Uri.parse("package:${context.packageName}")
        }

    // Some OEM skins (MIUI in particular) gate launching an Activity from a background
    // context — like our CallScreeningService — behind their own extra permission
    // ("Display pop-up windows while running in the background", or similar) that has
    // no standard Android API to check or request. The app's own settings page is the
    // most reliable place to send the user looking for it, since the exact menu path
    // and wording varies by OEM and OS version.
    fun appInfoIntent(context: Context): Intent =
        Intent(Settings.ACTION_APPLICATION_DETAILS_SETTINGS).apply {
            data = Uri.parse("package:${context.packageName}")
        }

    // Undocumented but widely-used deep link straight to MIUI's own per-app permission
    // editor (where "Display pop-up windows while running in the background" lives).
    // Not guaranteed to exist on every MIUI version/region; OemCompat.backgroundPopupIntents
    // has the full fallback chain.
    fun miuiPermissionEditorIntent(context: Context): Intent = OemCompat.backgroundPopupIntents(context).first()()

    /**
     * "Display over other apps" (SYSTEM_ALERT_WINDOW). Granting it is what lets Android 10+
     * start the urgent call screen while another app is in front; Urgent Ring only draws over
     * other apps while an urgent call is ringing.
     */
    fun canDrawOverlays(context: Context): Boolean = Settings.canDrawOverlays(context)

    /** The overlay switch for this app, then the list of all apps, then app details. */
    fun overlaySettingsIntents(context: Context): List<() -> Intent> = listOf(
        { Intent(Settings.ACTION_MANAGE_OVERLAY_PERMISSION, Uri.parse("package:${context.packageName}")) },
        { Intent(Settings.ACTION_MANAGE_OVERLAY_PERMISSION) },
        { appInfoIntent(context) }
    )

    // Notification access for WhatsAppCallListener (WhatsApp calls ringing through). The user
    // grants it on a system Settings page; it can be revoked there at any time.
    fun isNotificationListenerEnabled(context: Context): Boolean =
        NotificationManagerCompat.getEnabledListenerPackages(context).contains(context.packageName)

    /** Android 11+: straight to this app's Notification-access switch. */
    fun notificationListenerDetailIntent(context: Context): Intent {
        if (Build.VERSION.SDK_INT < Build.VERSION_CODES.R) return notificationListenerSettingsIntent()
        return Intent(Settings.ACTION_NOTIFICATION_LISTENER_DETAIL_SETTINGS).apply {
            putExtra(
                Settings.EXTRA_NOTIFICATION_LISTENER_COMPONENT_NAME,
                WhatsAppCallListener.componentName(context).flattenToString()
            )
        }
    }

    /**
     * Whether Android's "restricted settings" block can apply to this install: Android 13+ only
     * restricts Notification access for apps not installed from an app store (sideloaded APKs).
     * A Google Play install never hits it, so its workaround is only shown to other installs.
     */
    fun mayHitRestrictedSettings(context: Context): Boolean {
        if (Build.VERSION.SDK_INT < Build.VERSION_CODES.TIRAMISU) return false
        val installer = runCatching {
            context.packageManager.getInstallSourceInfo(context.packageName).installingPackageName
        }.getOrNull()
        return installer != PLAY_STORE_PACKAGE
    }

    private const val PLAY_STORE_PACKAGE = "com.android.vending"

    /** The list of every app with Notification access. */
    fun notificationListenerSettingsIntent(): Intent = Intent(Settings.ACTION_NOTIFICATION_LISTENER_SETTINGS)
}
