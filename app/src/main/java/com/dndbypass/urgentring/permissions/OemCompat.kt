package com.dndbypass.urgentring.permissions

import android.app.AppOpsManager
import android.content.ComponentName
import android.content.Context
import android.content.Intent
import android.net.Uri
import android.os.Build
import android.os.Process
import android.provider.Settings

/**
 * Phone-maker quirks Android has no public API for. Today: Xiaomi, Redmi and POCO phones
 * (MIUI / HyperOS).
 *
 * MIUI blocks an app's background parts until the user turns on its **Autostart** switch. On a
 * Redmi, `AutoStartManagerService: Reject service ... WhatsAppCallListener` kept Notification
 * access from ever binding the WhatsApp call listener (MIUI app-op 10008). MIUI also has its own
 * **Display pop-up windows while running in the background** (10021) and **Show on Lock screen**
 * (10020) switches, which decide whether the urgent call screen may open over other apps.
 *
 * None of these can be requested. We can only read them best-effort ([miuiOp], by reflection on a
 * hidden AppOpsManager method, which may be blocked) and deep-link to the page that has them.
 */
object OemCompat {
    private val XIAOMI_FAMILY = setOf("xiaomi", "redmi", "poco")

    /** Pure, for tests: whether either build value names a Xiaomi-family phone (any case). */
    fun isXiaomiFamily(manufacturer: String?, brand: String?): Boolean =
        listOf(manufacturer, brand).any { it?.trim()?.lowercase() in XIAOMI_FAMILY }

    fun isXiaomiFamily(): Boolean = isXiaomiFamily(Build.MANUFACTURER, Build.BRAND)

    enum class OpState { ALLOWED, DENIED, UNKNOWN }

    const val OP_AUTO_START = 10008
    const val OP_SHOW_WHEN_LOCKED = 10020
    const val OP_BACKGROUND_START_ACTIVITY = 10021

    /** Pure, for tests: maps an AppOpsManager mode (null = could not be read) to an [OpState]. */
    fun opStateForMode(mode: Int?): OpState = when (mode) {
        AppOpsManager.MODE_ALLOWED -> OpState.ALLOWED
        AppOpsManager.MODE_IGNORED, AppOpsManager.MODE_ERRORED -> OpState.DENIED
        else -> OpState.UNKNOWN
    }

    /** Pure, for tests: both pop-up ops together, as the Setup check shows them. */
    fun combine(vararg states: OpState): OpState = when {
        states.any { it == OpState.DENIED } -> OpState.DENIED
        states.isNotEmpty() && states.all { it == OpState.ALLOWED } -> OpState.ALLOWED
        else -> OpState.UNKNOWN
    }

    /**
     * Best effort: MIUI's own app-op [op] for this app, through the hidden
     * `AppOpsManager.checkOpNoThrow(int, int, String)`. Any failure (not MIUI, method missing,
     * hidden-API block) is [OpState.UNKNOWN]. Never throws.
     */
    fun miuiOp(context: Context, op: Int): OpState {
        if (!isXiaomiFamily()) return OpState.UNKNOWN
        val mode = runCatching {
            val appOps = context.getSystemService(Context.APP_OPS_SERVICE) as AppOpsManager
            val method = AppOpsManager::class.java.getMethod(
                "checkOpNoThrow", Int::class.javaPrimitiveType, Int::class.javaPrimitiveType, String::class.java
            )
            method.invoke(appOps, op, Process.myUid(), context.packageName) as? Int
        }.getOrNull()
        return opStateForMode(mode)
    }

    fun autostartState(context: Context): OpState = miuiOp(context, OP_AUTO_START)

    fun backgroundPopupState(context: Context): OpState =
        combine(miuiOp(context, OP_BACKGROUND_START_ACTIVITY), miuiOp(context, OP_SHOW_WHEN_LOCKED))

    /** The Autostart page, most specific first. Callers launch the first one that resolves. */
    fun autostartIntents(context: Context): List<() -> Intent> = listOf(
        {
            Intent().setComponent(
                ComponentName("com.miui.securitycenter", "com.miui.permcenter.autostart.AutoStartManagementActivity")
            )
        },
        { Intent("miui.intent.action.OP_AUTO_START").addCategory(Intent.CATEGORY_DEFAULT) },
        {
            // MIUI's own app-info page, which has an Autostart switch.
            Intent().setComponent(
                ComponentName("com.miui.securitycenter", "com.miui.appmanager.ApplicationsDetailsActivity")
            ).putExtra("package_name", context.packageName)
                .putExtra("package_label", appLabel(context))
        },
        { appDetails(context) }
    )

    /**
     * MIUI's per-app permission editor ("Display pop-up windows while running in the background",
     * "Show on Lock screen"), most specific first.
     */
    fun backgroundPopupIntents(context: Context): List<() -> Intent> = listOf(
        {
            Intent().setComponent(
                ComponentName("com.miui.securitycenter", "com.miui.permcenter.permissions.PermissionsEditorActivity")
            ).putExtra("extra_pkgname", context.packageName)
        },
        { Intent("miui.intent.action.APP_PERM_EDITOR").putExtra("extra_pkgname", context.packageName) },
        {
            Intent().setComponent(
                ComponentName("com.miui.securitycenter", "com.miui.permcenter.permissions.AppPermissionsEditorActivity")
            ).putExtra("extra_pkgname", context.packageName)
        },
        { appDetails(context) }
    )

    private fun appDetails(context: Context): Intent =
        Intent(Settings.ACTION_APPLICATION_DETAILS_SETTINGS).setData(Uri.parse("package:${context.packageName}"))

    private fun appLabel(context: Context): String =
        runCatching { context.applicationInfo.loadLabel(context.packageManager).toString() }.getOrDefault("")
}
