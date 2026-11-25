package com.dndbypass.urgentring.ui.whatsapp

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.NotificationsActive
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.unit.dp
import androidx.compose.ui.window.DialogProperties
import com.dndbypass.urgentring.R

/**
 * Prominent disclosure shown before the user is sent to the system Notification-access page for
 * WhatsApp calls. Notification access lets an app read every notification, so it says plainly
 * what is read, what is used, and that nothing leaves the phone. Only "Continue" proceeds; back
 * or "Not now" leaves the WhatsApp switch off and opens nothing.
 */
@Composable
fun WhatsAppDisclosureDialog(onContinue: () -> Unit, onDecline: () -> Unit) {
    AlertDialog(
        onDismissRequest = onDecline,
        properties = DialogProperties(dismissOnClickOutside = false),
        icon = { Icon(Icons.Filled.NotificationsActive, contentDescription = null) },
        title = { Text(stringResource(R.string.whatsapp_disclosure_title)) },
        text = {
            Column(
                modifier = Modifier.verticalScroll(rememberScrollState()),
                verticalArrangement = Arrangement.spacedBy(8.dp)
            ) {
                Text(stringResource(R.string.whatsapp_disclosure_body_access), style = MaterialTheme.typography.bodyMedium)
                Text(stringResource(R.string.whatsapp_disclosure_body_use), style = MaterialTheme.typography.bodyMedium)
                Text(stringResource(R.string.whatsapp_disclosure_body_privacy), style = MaterialTheme.typography.bodyMedium)
                Text(stringResource(R.string.whatsapp_disclosure_body_revoke), style = MaterialTheme.typography.bodyMedium)
            }
        },
        confirmButton = { Button(onClick = onContinue) { Text(stringResource(R.string.whatsapp_disclosure_continue)) } },
        dismissButton = { TextButton(onClick = onDecline) { Text(stringResource(R.string.whatsapp_disclosure_decline)) } }
    )
}
