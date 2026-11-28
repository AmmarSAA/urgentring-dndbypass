package com.dndbypass.urgentring.ui.locationshare

import android.content.res.Configuration
import android.widget.Toast
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.CloudUpload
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
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.tooling.preview.Preview
import androidx.compose.ui.unit.dp
import androidx.compose.ui.window.DialogProperties
import com.dndbypass.urgentring.R
import com.dndbypass.urgentring.backend.BackendConfig
import com.dndbypass.urgentring.locationshare.channel.SmsLocationChannel
import com.dndbypass.urgentring.ui.common.PRIVACY_POLICY_URL
import com.dndbypass.urgentring.ui.plans.openUrl
import com.dndbypass.urgentring.ui.theme.UrgentRingTheme

/**
 * M3 dialog look shared by the consent dialogs: secondary icon, centred title, surfaceContainerHigh,
 * 28dp corners. Outside taps are ignored; only the confirm button proceeds. The wording passed in
 * is policy text and must not be changed here.
 */
@Composable
internal fun ConsentDialogFrame(
    icon: ImageVector,
    title: String,
    confirmLabel: String,
    dismissLabel: String,
    onConfirm: () -> Unit,
    onDismiss: () -> Unit,
    body: @Composable () -> Unit
) {
    val c = MaterialTheme.colorScheme
    AlertDialog(
        onDismissRequest = onDismiss,
        properties = DialogProperties(dismissOnClickOutside = false),
        icon = { Icon(icon, contentDescription = null, tint = c.secondary) },
        title = { Text(title, textAlign = TextAlign.Center, modifier = Modifier.fillMaxWidth()) },
        text = {
            Column(
                modifier = Modifier.verticalScroll(rememberScrollState()),
                verticalArrangement = Arrangement.spacedBy(8.dp)
            ) { body() }
        },
        confirmButton = { Button(onClick = onConfirm) { Text(confirmLabel) } },
        dismissButton = { TextButton(onClick = onDismiss) { Text(dismissLabel) } },
        containerColor = c.surfaceContainerHigh,
        shape = MaterialTheme.shapes.extraLarge
    )
}

@Composable
private fun DialogParagraph(text: String) {
    Text(text, style = MaterialTheme.typography.bodyMedium, color = MaterialTheme.colorScheme.onSurfaceVariant)
}

/**
 * Prominent disclosure required by Google Play before requesting any location permission or
 * turning on location sharing. It says plainly that location can be sent automatically (by
 * SMS, or encrypted via the ntfy relay to a paired phone) as well as by tap-to-send. It must be
 * accepted explicitly ("Continue"); back or "No thanks" leaves everything off and requests nothing.
 * The wording is Play-reviewed and must match the live policy: restyle only.
 */
@Composable
fun LocationDisclosureDialog(onContinue: () -> Unit, onDecline: () -> Unit) {
    val context = LocalContext.current
    val serverConfigured = BackendConfig.get(context).isConfigured
    val noBrowser = stringResource(R.string.g2_privacy_no_browser, PRIVACY_POLICY_URL)
    ConsentDialogFrame(
        icon = Icons.Filled.LocationOn,
        title = stringResource(R.string.location_disclosure_title),
        confirmLabel = stringResource(R.string.location_disclosure_continue),
        dismissLabel = stringResource(R.string.location_disclosure_decline),
        onConfirm = onContinue,
        onDismiss = onDecline
    ) {
        listOfNotNull(
            R.string.location_disclosure_collect,
            // Automatic texts exist only in builds that may hold SEND_SMS.
            R.string.location_disclosure_auto_sms.takeIf { SmsLocationChannel.availableInBuild },
            R.string.location_disclosure_family,
            // Server channels exist only once a backend is configured for this build.
            R.string.location_disclosure_server.takeIf { serverConfigured },
            R.string.location_disclosure_whatsapp_calls,
            R.string.location_disclosure_auto_limits,
            R.string.location_disclosure_tap,
            R.string.location_disclosure_privacy,
            R.string.location_disclosure_revoke
        ).forEach { DialogParagraph(stringResource(it)) }
        TextButton(onClick = {
            if (!openUrl(context, PRIVACY_POLICY_URL)) Toast.makeText(context, noBrowser, Toast.LENGTH_LONG).show()
        }) { Text(stringResource(R.string.g2_privacy_policy)) }
    }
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
    ConsentDialogFrame(
        icon = Icons.Filled.Sms,
        title = stringResource(R.string.auto_sms_consent_title),
        confirmLabel = stringResource(R.string.auto_sms_consent_continue),
        dismissLabel = stringResource(R.string.auto_sms_consent_cancel),
        onConfirm = onContinue,
        onDismiss = onCancel
    ) {
        DialogParagraph(stringResource(R.string.auto_sms_consent_body, callerName, callerNumber, windowMinutes))
        if (needsPermission) {
            DialogParagraph(stringResource(R.string.auto_sms_consent_permission))
        }
        if (needsBackgroundLocation) {
            DialogParagraph(stringResource(R.string.auto_sms_consent_background))
        }
    }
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
    ConsentDialogFrame(
        icon = Icons.Filled.CloudUpload,
        title = stringResource(R.string.server_consent_title),
        confirmLabel = stringResource(R.string.server_consent_continue),
        dismissLabel = stringResource(R.string.server_consent_cancel),
        onConfirm = onContinue,
        onDismiss = onCancel
    ) {
        val body = if (telegram) {
            stringResource(R.string.server_consent_telegram_body, callerName)
        } else {
            stringResource(R.string.server_consent_whatsapp_body, callerName, callerNumber)
        }
        DialogParagraph(body)
        if (!telegram) {
            DialogParagraph(
                stringResource(if (pro) R.string.server_consent_whatsapp_pro else R.string.server_consent_whatsapp_basic)
            )
        }
        DialogParagraph(stringResource(R.string.server_consent_message, senderName))
        DialogParagraph(stringResource(R.string.server_consent_limits, windowMinutes))
    }
}

@Preview(name = "Auto SMS consent light")
@Preview(name = "Auto SMS consent dark", uiMode = Configuration.UI_MODE_NIGHT_YES)
@Composable
private fun AutoSmsConsentPreview() {
    UrgentRingTheme {
        AutoSmsConsentDialog(
            callerName = "Ammi",
            callerNumber = "+923001234567",
            windowMinutes = 30,
            needsPermission = true,
            needsBackgroundLocation = true,
            onContinue = {},
            onCancel = {}
        )
    }
}
