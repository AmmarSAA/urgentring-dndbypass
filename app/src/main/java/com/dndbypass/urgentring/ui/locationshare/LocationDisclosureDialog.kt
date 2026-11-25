package com.dndbypass.urgentring.ui.locationshare

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.LocationOn
import androidx.compose.material.icons.filled.Sms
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
import androidx.compose.material.icons.filled.CloudUpload
import androidx.compose.ui.platform.LocalContext
import com.dndbypass.urgentring.R
import com.dndbypass.urgentring.backend.BackendConfig
import com.dndbypass.urgentring.locationshare.channel.SmsLocationChannel

/**
 * Prominent disclosure required by Google Play before requesting any location permission or
 * turning on location sharing. It says plainly that location can be sent automatically (by
 * SMS, or encrypted via the ntfy relay to a paired phone) as well as by tap-to-send. It must be
 * accepted explicitly ("Continue"); back or "No thanks" leaves everything off and requests nothing.
 */
@Composable
fun LocationDisclosureDialog(onContinue: () -> Unit, onDecline: () -> Unit) {
    val serverConfigured = BackendConfig.get(LocalContext.current).isConfigured
    AlertDialog(
        onDismissRequest = onDecline,
        properties = DialogProperties(dismissOnClickOutside = false),
        icon = { Icon(Icons.Filled.LocationOn, contentDescription = null) },
        title = { Text(stringResource(R.string.location_disclosure_title)) },
        text = {
            Column(
                modifier = Modifier.verticalScroll(rememberScrollState()),
                verticalArrangement = Arrangement.spacedBy(8.dp)
            ) {
                listOfNotNull(
                    R.string.location_disclosure_collect,
                    // Automatic texts exist only in builds that may hold SEND_SMS.
                    R.string.location_disclosure_auto_sms.takeIf { SmsLocationChannel.availableInBuild },
                    R.string.location_disclosure_family,
                    // Server channels exist only once a backend is configured for this build.
                    R.string.location_disclosure_server.takeIf { serverConfigured },
                    R.string.location_disclosure_auto_limits,
                    R.string.location_disclosure_tap,
                    R.string.location_disclosure_privacy,
                    R.string.location_disclosure_revoke
                ).forEach { Text(stringResource(it), style = MaterialTheme.typography.bodyMedium) }
            }
        },
        confirmButton = { Button(onClick = onContinue) { Text(stringResource(R.string.location_disclosure_continue)) } },
        dismissButton = { TextButton(onClick = onDecline) { Text(stringResource(R.string.location_disclosure_decline)) } }
    )
}

/**
 * Per-caller consent for automatic texts, shown every time "Automatic text message" is turned
 * on for someone, before the SEND_SMS permission is requested.
 */
@Composable
fun AutoSmsConsentDialog(
    callerName: String,
    callerNumber: String,
    windowMinutes: Int,
    needsPermission: Boolean,
    needsBackgroundLocation: Boolean,
    onContinue: () -> Unit,
    onCancel: () -> Unit
) {
    AlertDialog(
        onDismissRequest = onCancel,
        properties = DialogProperties(dismissOnClickOutside = false),
        icon = { Icon(Icons.Filled.Sms, contentDescription = null) },
        title = { Text(stringResource(R.string.auto_sms_consent_title)) },
        text = {
            Column(
                modifier = Modifier.verticalScroll(rememberScrollState()),
                verticalArrangement = Arrangement.spacedBy(8.dp)
            ) {
                Text(
                    stringResource(R.string.auto_sms_consent_body, callerName, callerNumber, windowMinutes),
                    style = MaterialTheme.typography.bodyMedium
                )
                if (needsPermission) {
                    Text(stringResource(R.string.auto_sms_consent_permission), style = MaterialTheme.typography.bodyMedium)
                }
                if (needsBackgroundLocation) {
                    Text(stringResource(R.string.auto_sms_consent_background), style = MaterialTheme.typography.bodyMedium)
                }
            }
        },
        confirmButton = { Button(onClick = onContinue) { Text(stringResource(R.string.auto_sms_consent_continue)) } },
        dismissButton = { TextButton(onClick = onCancel) { Text(stringResource(R.string.auto_sms_consent_cancel)) } }
    )
}

/**
 * Per-caller consent for automatic WhatsApp / Telegram, shown every time one is turned on for
 * someone. Says plainly what goes to Urgent Ring's server and which number the message comes from.
 */
@Composable
fun ServerChannelConsentDialog(
    callerName: String,
    callerNumber: String,
    telegram: Boolean,
    pro: Boolean,
    senderName: String,
    windowMinutes: Int,
    onContinue: () -> Unit,
    onCancel: () -> Unit
) {
    AlertDialog(
        onDismissRequest = onCancel,
        properties = DialogProperties(dismissOnClickOutside = false),
        icon = { Icon(Icons.Filled.CloudUpload, contentDescription = null) },
        title = { Text(stringResource(R.string.server_consent_title)) },
        text = {
            Column(
                modifier = Modifier.verticalScroll(rememberScrollState()),
                verticalArrangement = Arrangement.spacedBy(8.dp)
            ) {
                val body = if (telegram) {
                    stringResource(R.string.server_consent_telegram_body, callerName)
                } else {
                    stringResource(R.string.server_consent_whatsapp_body, callerName, callerNumber)
                }
                Text(body, style = MaterialTheme.typography.bodyMedium)
                if (!telegram) {
                    Text(
                        stringResource(if (pro) R.string.server_consent_whatsapp_pro else R.string.server_consent_whatsapp_basic),
                        style = MaterialTheme.typography.bodyMedium
                    )
                }
                Text(stringResource(R.string.server_consent_message, senderName), style = MaterialTheme.typography.bodyMedium)
                Text(stringResource(R.string.server_consent_limits, windowMinutes), style = MaterialTheme.typography.bodyMedium)
            }
        },
        confirmButton = { Button(onClick = onContinue) { Text(stringResource(R.string.server_consent_continue)) } },
        dismissButton = { TextButton(onClick = onCancel) { Text(stringResource(R.string.server_consent_cancel)) } }
    )
}
