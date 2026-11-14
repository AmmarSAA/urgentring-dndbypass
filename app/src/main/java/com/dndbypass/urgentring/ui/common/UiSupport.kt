package com.dndbypass.urgentring.ui.common

import android.app.Activity
import android.content.ActivityNotFoundException
import android.content.Context
import android.content.ContextWrapper
import android.content.Intent
import android.content.pm.PackageManager
import android.net.Uri
import android.provider.Settings
import android.widget.Toast
import androidx.activity.result.ActivityResultLauncher
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.ui.platform.LocalLifecycleOwner
import androidx.core.app.ActivityCompat
import androidx.core.content.ContextCompat
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.LifecycleEventObserver

/** Hosted privacy policy (GitHub Pages build of docs/index.html). */
const val PRIVACY_POLICY_URL = "https://ammarsaa.github.io/urgentring-dndbypass/"

fun Context.findActivity(): Activity? {
    var current: Context? = this
    while (current is ContextWrapper) {
        if (current is Activity) return current
        current = current.baseContext
    }
    return null
}

fun isPermissionGranted(context: Context, permission: String): Boolean =
    ContextCompat.checkSelfPermission(context, permission) == PackageManager.PERMISSION_GRANTED

/**
 * True when a runtime permission request for [permission] was just denied and Android will no
 * longer show its dialog ("Don't ask again", or denied twice) — only Settings can grant it now.
 * Only meaningful right after a denied request result.
 */
fun isPermanentlyDenied(context: Context, permission: String): Boolean {
    if (isPermissionGranted(context, permission)) return false
    val activity = context.findActivity() ?: return false
    return !ActivityCompat.shouldShowRequestPermissionRationale(activity, permission)
}

/** Settings page with this app's notification toggles. */
fun appNotificationSettingsIntent(context: Context): Intent =
    Intent(Settings.ACTION_APP_NOTIFICATION_SETTINGS).apply {
        putExtra(Settings.EXTRA_APP_PACKAGE, context.packageName)
    }

fun appDetailsSettingsIntent(context: Context): Intent =
    Intent(Settings.ACTION_APPLICATION_DETAILS_SETTINGS).apply {
        data = Uri.parse("package:${context.packageName}")
    }

/**
 * Launches the first intent that both builds and resolves to an activity. Some ROMs ship
 * without a handler for a given Settings action, which would otherwise crash the app.
 * Returns false (nothing was launched) if every candidate failed.
 */
fun ActivityResultLauncher<Intent>.launchFirstAvailable(vararg candidates: () -> Intent): Boolean {
    for (candidate in candidates) {
        try {
            launch(candidate())
            return true
        } catch (e: ActivityNotFoundException) {
            // try the next candidate
        } catch (e: SecurityException) {
            // try the next candidate
        } catch (e: RuntimeException) {
            // e.g. a system service the intent builder needs is missing on this ROM
        }
    }
    return false
}

/** startActivity that never crashes; shows [fallbackMessage] if nothing can handle the intent. */
fun startActivitySafely(context: Context, intent: Intent, fallbackMessage: String): Boolean = try {
    context.startActivity(intent)
    true
} catch (e: ActivityNotFoundException) {
    Toast.makeText(context, fallbackMessage, Toast.LENGTH_LONG).show()
    false
} catch (e: SecurityException) {
    Toast.makeText(context, fallbackMessage, Toast.LENGTH_LONG).show()
    false
}

/**
 * Runs [onResume] every time the current lifecycle owner (the screen's back stack entry)
 * resumes — including when the user comes back from a Settings page or a permission dialog —
 * so permission/role status shown on screen never goes stale.
 */
@Composable
fun OnResumeEffect(onResume: () -> Unit) {
    val lifecycleOwner = LocalLifecycleOwner.current
    val currentOnResume by rememberUpdatedState(onResume)
    DisposableEffect(lifecycleOwner) {
        val observer = LifecycleEventObserver { _, event ->
            if (event == Lifecycle.Event.ON_RESUME) currentOnResume()
        }
        lifecycleOwner.lifecycle.addObserver(observer)
        onDispose { lifecycleOwner.lifecycle.removeObserver(observer) }
    }
}
