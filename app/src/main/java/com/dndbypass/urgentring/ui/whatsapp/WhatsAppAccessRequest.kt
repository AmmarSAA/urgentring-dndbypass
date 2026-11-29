package com.dndbypass.urgentring.ui.whatsapp

import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.platform.LocalContext
import com.dndbypass.urgentring.permissions.PermissionsHelper
import com.dndbypass.urgentring.ui.common.appDetailsSettingsIntent
import com.dndbypass.urgentring.ui.common.launchFirstAvailable

/**
 * The one way into the system Notification-access page for WhatsApp calls, shared by the
 * Dashboard switch and the Permissions screen so neither can skip the prominent disclosure
 * (Play's User Data policy: disclosure first, the consent request right after it).
 *
 * Returns a function that shows [WhatsAppDisclosureDialog]. Only its "Continue" runs [onEnable]
 * (turn the WhatsApp switch on) and then opens the settings page; "Not now" changes and opens
 * nothing. [onResult] runs when the user comes back from the settings page; [onNoSettingsPage]
 * when no settings page could be opened at all.
 */
@Composable
fun rememberWhatsAppAccessRequest(
    onEnable: () -> Unit,
    onResult: () -> Unit,
    onNoSettingsPage: () -> Unit = {}
): () -> Unit {
    val context = LocalContext.current
    val currentOnEnable by rememberUpdatedState(onEnable)
    val currentOnResult by rememberUpdatedState(onResult)
    val currentOnNoSettingsPage by rememberUpdatedState(onNoSettingsPage)
    var showDisclosure by rememberSaveable { mutableStateOf(false) }
    val launcher = rememberLauncherForActivityResult(ActivityResultContracts.StartActivityForResult()) {
        currentOnResult()
    }

    if (showDisclosure) {
        WhatsAppDisclosureDialog(
            onContinue = {
                showDisclosure = false
                currentOnEnable()
                val launched = launcher.launchFirstAvailable(
                    { PermissionsHelper.notificationListenerDetailIntent(context) },
                    { PermissionsHelper.notificationListenerSettingsIntent() },
                    { appDetailsSettingsIntent(context) }
                )
                if (!launched) currentOnNoSettingsPage()
            },
            onDecline = { showDisclosure = false }
        )
    }

    return remember { { showDisclosure = true } }
}
