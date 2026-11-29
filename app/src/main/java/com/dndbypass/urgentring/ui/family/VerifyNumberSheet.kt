package com.dndbypass.urgentring.ui.family

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.VerifiedUser
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableLongStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.res.pluralStringResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.LiveRegionMode
import androidx.compose.ui.semantics.liveRegion
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.unit.dp
import com.dndbypass.urgentring.R
import com.dndbypass.urgentring.locationshare.family.v2.IdentityState
import kotlinx.coroutines.delay

/** Renders a [UiText]. */
@Composable
internal fun UiText.asString(): String =
    if (plural != 0) {
        pluralStringResource(plural, quantity, *args.toTypedArray())
    } else {
        stringResource(res, *args.toTypedArray())
    }

/**
 * Verifying this install's number: first the disclosure and the number (the number goes to
 * Urgent Ring's server only after the user taps Send code), then the 6-digit code that arrives
 * by WhatsApp, with a resend countdown and the attempts left.
 */
@Composable
internal fun VerifyNumberDialog(
    pending: IdentityState.Pending?,
    busy: Boolean,
    message: UiText?,
    onSendCode: (String) -> Unit,
    onConfirm: (String) -> Unit,
    onUseAnotherNumber: () -> Unit,
    onDismiss: () -> Unit
) {
    var number by rememberSaveable { mutableStateOf("") }
    var code by rememberSaveable(pending?.verificationId) { mutableStateOf("") }
    var now by remember { mutableLongStateOf(System.currentTimeMillis()) }
    val resendAt = pending?.resendAtMillis ?: 0L
    LaunchedEffect(resendAt) {
        while (true) {
            now = System.currentTimeMillis()
            if (now >= resendAt) break
            delay(1_000)
        }
    }
    val secondsLeft = ((resendAt - now + 999) / 1000).coerceAtLeast(0)

    AlertDialog(
        onDismissRequest = onDismiss,
        icon = { Icon(Icons.Filled.VerifiedUser, contentDescription = null, tint = MaterialTheme.colorScheme.secondary) },
        title = { Text(stringResource(R.string.family_verify_title)) },
        text = {
            Column(
                modifier = Modifier.verticalScroll(rememberScrollState()),
                verticalArrangement = Arrangement.spacedBy(12.dp)
            ) {
                if (pending == null) {
                    Text(stringResource(R.string.family_verify_disclosure), style = MaterialTheme.typography.bodyMedium)
                    OutlinedTextField(
                        value = number,
                        onValueChange = { number = it.take(MAX_NUMBER_CHARS) },
                        singleLine = true,
                        label = { Text(stringResource(R.string.family_verify_number_label)) },
                        supportingText = { Text(stringResource(R.string.family_verify_number_help)) },
                        keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Phone),
                        modifier = Modifier.fillMaxWidth()
                    )
                } else {
                    Text(stringResource(R.string.family_verify_code_sent, pending.number), style = MaterialTheme.typography.bodyMedium)
                    if (pending.deliveredVia == DELIVERED_DEV_LOG) {
                        Text(
                            stringResource(R.string.family_verify_code_sent_dev),
                            style = MaterialTheme.typography.bodySmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant
                        )
                    }
                    OutlinedTextField(
                        value = code,
                        onValueChange = { value -> code = value.filter { it.isDigit() }.take(FamilyV2ViewModel.CODE_LENGTH) },
                        singleLine = true,
                        label = { Text(stringResource(R.string.family_verify_code_label)) },
                        keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.NumberPassword),
                        modifier = Modifier.fillMaxWidth()
                    )
                    TextButton(onClick = { onSendCode(pending.number) }, enabled = !busy && secondsLeft == 0L) {
                        Text(
                            if (secondsLeft > 0) {
                                stringResource(R.string.family_verify_resend_in, secondsLeft.toInt())
                            } else {
                                stringResource(R.string.family_verify_resend)
                            }
                        )
                    }
                    TextButton(onClick = onUseAnotherNumber, enabled = !busy) {
                        Text(stringResource(R.string.family_verify_other_number))
                    }
                }
                if (message != null) {
                    Text(
                        message.asString(),
                        style = MaterialTheme.typography.bodyMedium,
                        color = MaterialTheme.colorScheme.error,
                        modifier = Modifier.semantics { liveRegion = LiveRegionMode.Assertive }
                    )
                }
            }
        },
        confirmButton = {
            if (pending == null) {
                TextButton(onClick = { onSendCode(number) }, enabled = !busy && number.isNotBlank()) {
                    Text(stringResource(R.string.family_verify_send_code))
                }
            } else {
                TextButton(onClick = { onConfirm(code) }, enabled = !busy && code.length == FamilyV2ViewModel.CODE_LENGTH) {
                    Text(stringResource(R.string.family_verify_confirm))
                }
            }
        },
        dismissButton = {
            TextButton(onClick = onDismiss) { Text(stringResource(R.string.family_cancel)) }
        },
        containerColor = MaterialTheme.colorScheme.surfaceContainerHigh,
        shape = MaterialTheme.shapes.extraLarge
    )
}

private const val MAX_NUMBER_CHARS = 24
private const val DELIVERED_DEV_LOG = "dev_log"
