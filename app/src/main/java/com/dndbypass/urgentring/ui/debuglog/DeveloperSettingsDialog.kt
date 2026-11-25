package com.dndbypass.urgentring.ui.debuglog

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.selection.selectable
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.RadioButton
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.unit.dp
import com.dndbypass.urgentring.R
import com.dndbypass.urgentring.backend.BackendClient
import com.dndbypass.urgentring.backend.BackendConfig
import com.dndbypass.urgentring.backend.Tier
import com.dndbypass.urgentring.billing.TierRepository
import com.dndbypass.urgentring.ui.plans.planNameRes

/**
 * Debug builds only (reached from the hidden Debug logs screen): which backend the app talks to,
 * and a local plan override for testing the channel gating without a real subscription.
 */
@Composable
fun DeveloperSettingsDialog(onDismiss: () -> Unit) {
    val context = LocalContext.current
    val config = remember(context) { BackendConfig.get(context) }
    val tiers = remember(context) { TierRepository.get(context) }
    var url by remember { mutableStateOf(config.baseUrlOverride) }
    var override by remember { mutableStateOf(tiers.state.value.debugOverride) }
    val deviceId = remember(context) { BackendClient.get(context).deviceIdOrNull() }

    AlertDialog(
        onDismissRequest = onDismiss,
        title = { Text(stringResource(R.string.dev_settings_title)) },
        text = {
            Column(modifier = Modifier.verticalScroll(rememberScrollState()), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                OutlinedTextField(
                    value = url,
                    onValueChange = { url = it },
                    singleLine = true,
                    label = { Text(stringResource(R.string.dev_base_url_label)) },
                    modifier = Modifier.fillMaxWidth()
                )
                Text(
                    if (config.isConfigured) {
                        stringResource(R.string.dev_base_url_in_use, config.baseUrl)
                    } else {
                        stringResource(R.string.dev_base_url_not_configured)
                    },
                    style = MaterialTheme.typography.bodySmall
                )
                Text(
                    deviceId?.let { stringResource(R.string.dev_device_id, it) } ?: stringResource(R.string.dev_device_none),
                    style = MaterialTheme.typography.bodySmall
                )
                Text(stringResource(R.string.dev_plan_override), style = MaterialTheme.typography.labelLarge)
                (listOf<Tier?>(null) + Tier.entries).forEach { option ->
                    Row(
                        modifier = Modifier
                            .fillMaxWidth()
                            .selectable(selected = override == option, role = Role.RadioButton, onClick = { override = option }),
                        verticalAlignment = Alignment.CenterVertically
                    ) {
                        RadioButton(selected = override == option, onClick = null)
                        Text(
                            if (option == null) stringResource(R.string.dev_plan_none) else stringResource(planNameRes(option)),
                            modifier = Modifier.fillMaxWidth()
                        )
                    }
                }
            }
        },
        confirmButton = {
            Button(onClick = {
                val before = config.baseUrl
                config.setBaseUrlOverride(url)
                // Another server knows nothing about this install: forget the cached plan too.
                if (config.baseUrl != before) tiers.clear()
                tiers.setDebugOverride(override)
                onDismiss()
            }) { Text(stringResource(R.string.dev_save)) }
        },
        dismissButton = { TextButton(onClick = onDismiss) { Text(stringResource(R.string.dev_close)) } }
    )
}
