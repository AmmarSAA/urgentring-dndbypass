@file:OptIn(androidx.compose.material3.ExperimentalMaterial3Api::class)

package com.dndbypass.urgentring.ui.plans

import android.content.ClipData
import android.content.ClipboardManager
import android.content.Context
import android.os.SystemClock
import android.widget.Toast
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.selection.toggleable
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.ErrorOutline
import androidx.compose.material.icons.filled.Info
import androidx.compose.material.icons.filled.Link
import androidx.compose.material.icons.filled.LinkOff
import androidx.compose.material.icons.filled.Timer
import androidx.compose.material.icons.filled.Warning
import androidx.compose.material.icons.filled.WorkspacePremium
import androidx.compose.material3.Button
import androidx.compose.material3.Checkbox
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.Icon
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableLongStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import androidx.lifecycle.viewmodel.compose.viewModel
import com.dndbypass.urgentring.R
import com.dndbypass.urgentring.backend.WhatsAppLinkState
import com.dndbypass.urgentring.billing.LinkFormat
import com.dndbypass.urgentring.ui.common.BlockButton
import com.dndbypass.urgentring.ui.common.CalloutCard
import com.dndbypass.urgentring.ui.common.CardTone
import com.dndbypass.urgentring.ui.common.HeroStatusCard
import com.dndbypass.urgentring.ui.common.HeroTone
import com.dndbypass.urgentring.ui.common.StatusLine
import com.dndbypass.urgentring.ui.common.UrAlertDialog
import com.dndbypass.urgentring.ui.common.UrCard
import com.dndbypass.urgentring.ui.common.UrTopAppBar
import com.dndbypass.urgentring.ui.theme.UrMono
import kotlinx.coroutines.delay

@Composable
fun WhatsAppLinkScreen(
    onBack: () -> Unit,
    onOpenPlans: () -> Unit,
    viewModel: WhatsAppLinkViewModel = viewModel()
) {
    val context = LocalContext.current
    val state by viewModel.state.collectAsState()
    val featureOn by viewModel.featureOnState.collectAsState()
    var accepted by rememberSaveable { mutableStateOf(false) }
    var phone by rememberSaveable { mutableStateOf("") }
    var phoneError by remember { mutableStateOf(false) }
    var confirmUnlink by remember { mutableStateOf(false) }

    // Ticks once a second while a code is showing, for the countdown.
    var now by remember { mutableLongStateOf(SystemClock.elapsedRealtime()) }
    LaunchedEffect(state.pairingCode) {
        while (state.pairingCode != null) {
            now = SystemClock.elapsedRealtime()
            delay(1_000L)
        }
    }
    val remaining = LinkFormat.remainingSec(state.codeReceivedAtElapsed, state.codeExpiresInSec, now)
    val pairing = state.status == WhatsAppLinkState.PAIRING || state.status == WhatsAppLinkState.CONNECTING
    val codeShowing = state.pairingCode != null && pairing && remaining > 0
    val expired = state.status == WhatsAppLinkState.EXPIRED || (state.pairingCode != null && pairing && remaining == 0L)
    val linkedish = state.status == WhatsAppLinkState.OPEN || state.status == WhatsAppLinkState.CLOSED ||
        state.status == WhatsAppLinkState.BANNED

    if (confirmUnlink) {
        UrAlertDialog(
            title = stringResource(R.string.wa_link_unlink_title),
            text = stringResource(R.string.wa_link_unlink_body),
            confirmLabel = stringResource(R.string.wa_link_unlink_confirm),
            onConfirm = {
                confirmUnlink = false
                viewModel.unlink()
            },
            onDismiss = { confirmUnlink = false },
            dismissLabel = stringResource(R.string.wa_link_cancel),
            icon = Icons.Filled.LinkOff,
            destructive = true
        )
    }

    Scaffold(
        topBar = { UrTopAppBar(title = stringResource(R.string.wa_link_title), onBack = onBack) }
    ) { padding ->
        Column(
            modifier = Modifier
                .fillMaxSize()
                .padding(padding)
                .verticalScroll(rememberScrollState())
                .padding(horizontal = 16.dp, vertical = 8.dp),
            verticalArrangement = Arrangement.spacedBy(12.dp)
        ) {
            Text(
                stringResource(R.string.wa_link_intro),
                style = MaterialTheme.typography.bodyLarge,
                color = MaterialTheme.colorScheme.onSurfaceVariant
            )

            if (!viewModel.tierAllows) {
                CalloutCard(
                    tone = CardTone.Secondary,
                    icon = Icons.Filled.WorkspacePremium,
                    title = null,
                    body = stringResource(R.string.wa_link_needs_pro)
                ) {
                    Button(onClick = onOpenPlans) { Text(stringResource(R.string.telegram_open_plans)) }
                }
                return@Column
            }

            if (state.loading) LinearProgressIndicator(modifier = Modifier.fillMaxWidth())

            state.notice?.let {
                CalloutCard(tone = CardTone.Error, icon = Icons.Filled.ErrorOutline, title = null, body = noticeText(it))
            }
            if (state.conflict) {
                OutlinedButton(onClick = viewModel::startOver, enabled = !state.busy) { Text(stringResource(R.string.wa_link_start_over)) }
            }

            // Switched off on the server: an existing link stays visible so it can be removed.
            if (!featureOn && (linkedish || pairing || expired)) {
                CalloutCard(
                    tone = CardTone.Tertiary,
                    icon = Icons.Filled.Info,
                    title = null,
                    body = stringResource(R.string.wa_link_unavailable)
                )
            }

            when {
                linkedish -> StatusCard(
                    text = when (state.status) {
                        WhatsAppLinkState.OPEN -> state.phoneMasked?.let { stringResource(R.string.wa_link_status_open, it) }
                            ?: stringResource(R.string.wa_link_status_open_no_number)
                        WhatsAppLinkState.CLOSED -> stringResource(R.string.wa_link_status_closed)
                        else -> stringResource(R.string.wa_link_status_banned)
                    },
                    warn = state.status != WhatsAppLinkState.OPEN,
                    busy = state.busy,
                    onUnlink = { confirmUnlink = true }
                )

                codeShowing -> PairingCodeCard(
                    code = state.pairingCode.orEmpty(),
                    remainingSec = remaining,
                    connecting = state.status == WhatsAppLinkState.CONNECTING,
                    onCopy = { copyCode(context, state.pairingCode.orEmpty()) },
                    onOpenWhatsApp = { openWhatsApp(context) }
                )

                expired -> UrCard(tone = CardTone.Low) {
                    Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                        StatusLine(text = stringResource(R.string.wa_link_expired), icon = Icons.Filled.Timer)
                        if (featureOn) {
                            Button(onClick = {
                                viewModel.startOver()
                                // Same number again if we still have it; otherwise the form asks for it.
                                if (LinkFormat.toE164(phone) != null) viewModel.requestCode(phone)
                            }, enabled = !state.busy) { Text(stringResource(R.string.wa_link_new_code)) }
                        } else {
                            // Switched off on the server: a new code would only fail, so just clear the old one.
                            OutlinedButton(onClick = viewModel::unlink, enabled = !state.busy) {
                                Text(stringResource(R.string.wa_link_start_over))
                            }
                        }
                    }
                }

                pairing -> UrCard(tone = CardTone.Low) {
                    // Pairing started earlier (e.g. before the app was closed) and its code is gone.
                    Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                        Text(stringResource(R.string.wa_link_waiting), style = MaterialTheme.typography.bodyMedium)
                        OutlinedButton(onClick = viewModel::unlink, enabled = !state.busy) { Text(stringResource(R.string.wa_link_start_over)) }
                    }
                }

                // Nothing linked and linking is switched off: no form to fill in.
                !featureOn -> CalloutCard(
                    tone = CardTone.Low,
                    icon = Icons.Filled.Info,
                    title = null,
                    body = stringResource(R.string.feature_unavailable_now)
                )

                else -> {
                    if (state.status == WhatsAppLinkState.LOGGED_OUT) {
                        CalloutCard(
                            tone = CardTone.Error,
                            icon = Icons.Filled.LinkOff,
                            title = null,
                            body = stringResource(R.string.wa_link_status_logged_out)
                        )
                    } else if (!state.loading) {
                        StatusLine(
                            text = stringResource(R.string.wa_link_status_none),
                            icon = Icons.Filled.Link,
                            color = MaterialTheme.colorScheme.onSurfaceVariant
                        )
                    }
                    // Said plainly, and accepted explicitly, before anything is linked.
                    UrCard(tone = CardTone.Tertiary) {
                        Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                            Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(12.dp)) {
                                Icon(Icons.Filled.Warning, contentDescription = null)
                                Text(stringResource(R.string.wa_link_warning_title), style = MaterialTheme.typography.titleMedium)
                            }
                            Text(stringResource(R.string.wa_link_warning_unofficial), style = MaterialTheme.typography.bodyMedium)
                            Text(stringResource(R.string.wa_link_warning_data), style = MaterialTheme.typography.bodyMedium)
                            Row(
                                modifier = Modifier
                                    .fillMaxWidth()
                                    .toggleable(value = accepted, role = Role.Checkbox, onValueChange = { accepted = it }),
                                verticalAlignment = Alignment.CenterVertically
                            ) {
                                Checkbox(checked = accepted, onCheckedChange = null)
                                Text(
                                    stringResource(R.string.wa_link_accept),
                                    style = MaterialTheme.typography.bodyMedium,
                                    modifier = Modifier.padding(start = 8.dp)
                                )
                            }
                        }
                    }
                    OutlinedTextField(
                        value = phone,
                        onValueChange = {
                            phone = it
                            phoneError = false
                        },
                        label = { Text(stringResource(R.string.wa_link_phone_label)) },
                        supportingText = {
                            Text(stringResource(if (phoneError) R.string.wa_link_phone_invalid else R.string.wa_link_phone_help))
                        },
                        isError = phoneError,
                        singleLine = true,
                        keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Phone),
                        modifier = Modifier.fillMaxWidth()
                    )
                    BlockButton(
                        text = stringResource(R.string.wa_link_get_code),
                        onClick = { if (!viewModel.requestCode(phone)) phoneError = true },
                        enabled = accepted && phone.isNotBlank() && !state.busy
                    )
                }
            }
        }
    }
}

@Composable
private fun StatusCard(text: String, warn: Boolean, busy: Boolean, onUnlink: () -> Unit) {
    HeroStatusCard(
        tone = if (warn) HeroTone.Attention else HeroTone.Ready,
        icon = Icons.Filled.Link,
        status = stringResource(if (warn) R.string.g2_link_status_attention else R.string.g2_link_status_linked),
        title = stringResource(R.string.wa_link_title),
        body = text
    ) {
        OutlinedButton(onClick = onUnlink, enabled = !busy) { Text(stringResource(R.string.wa_link_unlink)) }
    }
}

@Composable
private fun PairingCodeCard(
    code: String,
    remainingSec: Long,
    connecting: Boolean,
    onCopy: () -> Unit,
    onOpenWhatsApp: () -> Unit
) {
    val description = stringResource(R.string.wa_link_code_description, code.toList().joinToString(" "))
    UrCard(tone = CardTone.Tonal) {
        Column(
            modifier = Modifier.fillMaxWidth(),
            verticalArrangement = Arrangement.spacedBy(12.dp),
            horizontalAlignment = Alignment.CenterHorizontally
        ) {
            Text(stringResource(R.string.wa_link_code_title), style = MaterialTheme.typography.titleMedium)
            // Shown like a one-time code: one box per character, in the server's groups.
            Row(
                horizontalArrangement = Arrangement.spacedBy(4.dp),
                verticalAlignment = Alignment.CenterVertically,
                modifier = Modifier.semantics(mergeDescendants = true) { contentDescription = description }
            ) {
                LinkFormat.codeGroups(code).forEachIndexed { index, group ->
                    if (index > 0) Text("–", style = MaterialTheme.typography.headlineSmall, modifier = Modifier.padding(horizontal = 4.dp))
                    group.forEach { char ->
                        Surface(
                            shape = MaterialTheme.shapes.small,
                            color = MaterialTheme.colorScheme.surfaceContainerLowest,
                            modifier = Modifier.width(32.dp)
                        ) {
                            Text(
                                char.toString(),
                                style = MaterialTheme.typography.headlineSmall,
                                fontFamily = UrMono,
                                fontWeight = FontWeight.Bold,
                                color = MaterialTheme.colorScheme.primary,
                                modifier = Modifier.padding(vertical = 8.dp),
                                textAlign = TextAlign.Center
                            )
                        }
                    }
                }
            }
            Text(
                stringResource(R.string.wa_link_expires_in, LinkFormat.countdown(remainingSec)),
                style = MaterialTheme.typography.labelLarge,
                color = if (remainingSec <= 30) MaterialTheme.colorScheme.error else MaterialTheme.colorScheme.onSurfaceVariant
            )
            Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                OutlinedButton(onClick = onCopy) { Text(stringResource(R.string.wa_link_copy)) }
                Button(onClick = onOpenWhatsApp) { Text(stringResource(R.string.wa_link_open_whatsapp)) }
            }
            Column(modifier = Modifier.fillMaxWidth(), verticalArrangement = Arrangement.spacedBy(4.dp)) {
                Text(stringResource(R.string.wa_link_steps_title), style = MaterialTheme.typography.titleSmall)
                Text(stringResource(R.string.wa_link_step1), style = MaterialTheme.typography.bodyMedium)
                Text(stringResource(R.string.wa_link_step2), style = MaterialTheme.typography.bodyMedium)
                Text(stringResource(R.string.wa_link_step3), style = MaterialTheme.typography.bodyMedium)
                Text(stringResource(R.string.wa_link_step4), style = MaterialTheme.typography.bodyMedium)
            }
            Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                CircularProgressIndicator(modifier = Modifier.size(20.dp), strokeWidth = 2.dp)
                Text(
                    stringResource(if (connecting) R.string.wa_link_connecting else R.string.wa_link_waiting),
                    style = MaterialTheme.typography.bodyMedium
                )
            }
        }
    }
}

private fun copyCode(context: Context, code: String) {
    val clipboard = context.getSystemService(Context.CLIPBOARD_SERVICE) as? ClipboardManager ?: return
    clipboard.setPrimaryClip(ClipData.newPlainText(context.getString(R.string.wa_link_code_title), code))
    Toast.makeText(context, R.string.wa_link_copied, Toast.LENGTH_SHORT).show()
}

private fun openWhatsApp(context: Context) {
    val pm = context.packageManager
    val intent = WHATSAPP_PACKAGES.firstNotNullOfOrNull { pm.getLaunchIntentForPackage(it) }
    if (intent == null) {
        Toast.makeText(context, R.string.wa_link_no_whatsapp, Toast.LENGTH_LONG).show()
        return
    }
    try {
        context.startActivity(intent)
    } catch (e: Exception) {
        Toast.makeText(context, R.string.wa_link_no_whatsapp, Toast.LENGTH_LONG).show()
    }
}

private val WHATSAPP_PACKAGES = listOf("com.whatsapp", "com.whatsapp.w4b")
