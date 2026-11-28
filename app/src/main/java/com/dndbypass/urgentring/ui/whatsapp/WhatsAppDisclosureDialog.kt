package com.dndbypass.urgentring.ui.whatsapp

import android.content.res.Configuration
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.NotificationsActive
import androidx.compose.runtime.Composable
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.tooling.preview.Preview
import com.dndbypass.urgentring.R
import com.dndbypass.urgentring.ui.locationshare.ConsentDialogFrame
import com.dndbypass.urgentring.ui.theme.UrgentRingTheme
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text

/**
 * Prominent disclosure shown before the user is sent to the system Notification-access page for
 * WhatsApp calls. Notification access lets an app read every notification, so it says plainly
 * what is read, what is used, and that nothing leaves the phone except a family location share
 * the user set up in Location sharing. Only "Continue" proceeds; back
 * or "Not now" leaves the WhatsApp switch off and opens nothing. Policy wording: restyle only.
 */
@Composable
fun WhatsAppDisclosureDialog(onContinue: () -> Unit, onDecline: () -> Unit) {
    ConsentDialogFrame(
        icon = Icons.Filled.NotificationsActive,
        title = stringResource(R.string.whatsapp_disclosure_title),
        confirmLabel = stringResource(R.string.whatsapp_disclosure_continue),
        dismissLabel = stringResource(R.string.whatsapp_disclosure_decline),
        onConfirm = onContinue,
        onDismiss = onDecline
    ) {
        listOf(
            R.string.whatsapp_disclosure_body_access,
            R.string.whatsapp_disclosure_body_use,
            R.string.whatsapp_disclosure_body_privacy,
            R.string.whatsapp_disclosure_location_line,
            R.string.whatsapp_disclosure_body_revoke
        ).forEach {
            Text(
                stringResource(it),
                style = MaterialTheme.typography.bodyMedium,
                color = MaterialTheme.colorScheme.onSurfaceVariant
            )
        }
    }
}

@Preview(name = "WhatsApp disclosure light")
@Preview(name = "WhatsApp disclosure dark", uiMode = Configuration.UI_MODE_NIGHT_YES)
@Composable
private fun WhatsAppDisclosurePreview() {
    UrgentRingTheme { WhatsAppDisclosureDialog(onContinue = {}, onDecline = {}) }
}
