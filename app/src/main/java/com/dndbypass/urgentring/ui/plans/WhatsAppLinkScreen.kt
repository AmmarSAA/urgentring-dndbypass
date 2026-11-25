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
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.selection.toggleable
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.ArrowBack
import androidx.compose.material.icons.filled.Warning
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.Card
import androidx.compose.material3.CardDefaults
import androidx.compose.material3.Checkbox
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.TopAppBar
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
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.unit.dp
import androidx.lifecycle.viewmodel.compose.viewModel
import com.dndbypass.urgentring.R
import com.dndbypass.urgentring.backend.WhatsAppLinkState
import com.dndbypass.urgentring.billing.LinkFormat
import kotlinx.coroutines.delay

@Composable
fun WhatsAppLinkScreen(
    onBack: () -> Unit,
    onOpenPlans: () -> Unit,
    viewModel: WhatsAppLinkViewModel = viewModel()
) {
    val context = LocalContext.current
    val state by viewModel.state.collectAsState()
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
        AlertDialog(
            onDismissRequest = { confirmUnlink = false },
            title = { Text(stringResource(R.string.wa_link_unlink_title)) },
            text = { Text(stringResource(R.string.wa_link_unlink_body)) },
            confirmButton = {
                Button(onClick = {
                    confirmUnlink = false
                    viewModel.unlink()
                }) { Text(stringResource(R.string.wa_link_unlink_confirm)) }
            },
            dismissButton = { TextButton(onClick = { confirmUnlink = false }) { Text(stringResource(R.string.wa_link_cancel)) } }
        )
    }

    Scaffold(
        topBar = {
            TopAppBar(
                title = { Text(stringResource(R.string.wa_link_title)) },
                navigationIcon = {
                    IconButton(onClick = onBack) {
                        Icon(Icons.AutoMirrored.Filled.ArrowBack, contentDescription = stringResource(R.string.plans_back))
                    }
                }
            )
        }
    ) { padding ->
        Column(
            modifier = Modifier
                .fillMaxSize()
                .padding(padding)
                .verticalScroll(rememberScrollState())
                .padding(16.dp),
            verticalArrangement = Arrangement.spacedBy(16.dp)
        ) {
            Text(stringResource(R.string.wa_link_intro), style = MaterialTheme.typography.bodyMedium)

            if (!viewModel.tierAllows) {
                Card(
                    modifier = Modifier.fillMaxWidth(),
                    colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.secondaryContainer)
                ) {
                    Column(modifier = Modifier.padding(16.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                        Text(stringResource(R.string.wa_link_needs_pro), style = MaterialTheme.typography.bodyMedium)
                        Button(onClick = onOpenPlans) { Text(stringResource(R.string.telegram_open_plans)) }
                    }
                }
                return@Column
            }

            if (state.loading) CircularProgressIndicator()

            state.notice?.let {
                Text(noticeText(it), color = MaterialTheme.colorScheme.error, style = MaterialTheme.typography.bodyMedium)
            }
            if (state.conflict) {
                OutlinedButton(onClick = viewModel::startOver, enabled = !state.busy) { Text(stringResource(R.string.wa_link_start_over)) }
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

                expired -> Card(modifier = Modifier.fillMaxWidth()) {
                    Column(modifier = Modifier.padding(16.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                        Text(stringResource(R.string.wa_link_expired), style = MaterialTheme.typography.bodyMedium)
                        Button(onClick = {
                            viewModel.startOver()
                            // Same number again if we still have it; otherwise the form asks for it.
                            if (LinkFormat.toE164(phone) != null) viewModel.requestCode(phone)
                        }, enabled = !state.busy) { Text(stringResource(R.string.wa_link_new_code)) }
                    }
                }

                pairing -> Card(modifier = Modifier.fillMaxWidth()) {
                    // Pairing started earlier (e.g. before the app was closed) and its code is gone.
                    Column(modifier = Modifier.padding(16.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                        Text(stringResource(R.string.wa_link_waiting), style = MaterialTheme.typography.bodyMedium)
                        OutlinedButton(onClick = viewModel::unlink, enabled = !state.busy) { Text(stringResource(R.string.wa_link_start_over)) }
                    }
                }

                else -> {
                    if (state.status == WhatsAppLinkState.LOGGED_OUT) {
                        Text(stringResource(R.string.wa_link_status_logged_out), color = MaterialTheme.colorScheme.error)
                    } else if (!state.loading) {
                        Text(stringResource(R.string.wa_link_status_none), style = MaterialTheme.typography.bodyMedium)
                    }
                    // Said plainly, and accepted explicitly, before anything is linked.
                    Card(
                        modifier = Modifier.fillMaxWidth(),
                        colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.errorContainer)
                    ) {
                        Column(modifier = Modifier.padding(16.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                            Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(8.dp)) {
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
                    Button(
                        onClick = { if (!viewModel.requestCode(phone)) phoneError = true },
                        enabled = accepted && phone.isNotBlank() && !state.busy,
                        modifier = Modifier.fillMaxWidth()
                    ) { Text(stringResource(R.string.wa_link_get_code)) }
                }
            }
        }
    }
}

@Composable
private fun StatusCard(text: String, warn: Boolean, busy: Boolean, onUnlink: () -> Unit) {
    Card(
        modifier = Modifier.fillMaxWidth(),
        colors = CardDefaults.cardColors(
            containerColor = if (warn) MaterialTheme.colorScheme.errorContainer else MaterialTheme.colorScheme.primaryContainer
        )
    ) {
        Column(modifier = Modifier.padding(16.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
            Text(text, style = MaterialTheme.typography.bodyLarge)
            OutlinedButton(onClick = onUnlink, enabled = !busy) { Text(stringResource(R.string.wa_link_unlink)) }
        }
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
    Card(modifier = Modifier.fillMaxWidth()) {
        Column(
            modifier = Modifier.padding(16.dp),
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
                            color = MaterialTheme.colorScheme.surfaceVariant,
                            modifier = Modifier.width(32.dp)
                        ) {
                            Text(
                                char.toString(),
                                style = MaterialTheme.typography.headlineSmall,
                                fontFamily = FontFamily.Monospace,
                                fontWeight = FontWeight.Bold,
                                modifier = Modifier.padding(vertical = 8.dp),
                                textAlign = androidx.compose.ui.text.style.TextAlign.Center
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
                Text(stringResource(R.string.wa_link_steps_title), style = MaterialTheme.typography.labelLarge)
                Text(stringResource(R.string.wa_link_step1), style = MaterialTheme.typography.bodyMedium)
                Text(stringResource(R.string.wa_link_step2), style = MaterialTheme.typography.bodyMedium)
                Text(stringResource(R.string.wa_link_step3), style = MaterialTheme.typography.bodyMedium)
                Text(stringResource(R.string.wa_link_step4), style = MaterialTheme.typography.bodyMedium)
            }
            Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                CircularProgressIndicator(modifier = Modifier.width(20.dp))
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
