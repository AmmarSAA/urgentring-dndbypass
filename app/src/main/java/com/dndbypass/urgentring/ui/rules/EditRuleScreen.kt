@file:OptIn(
    androidx.compose.material3.ExperimentalMaterial3Api::class,
    androidx.compose.foundation.layout.ExperimentalLayoutApi::class
)

package com.dndbypass.urgentring.ui.rules

import android.Manifest
import android.content.ActivityNotFoundException
import android.content.Context
import android.net.Uri
import android.widget.Toast
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.consumeWindowInsets
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.imePadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.selection.toggleable
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.ArrowBack
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Slider
import androidx.compose.material3.Switch
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.TopAppBar
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.unit.dp
import androidx.lifecycle.viewmodel.compose.viewModel
import com.dndbypass.urgentring.ui.common.PickPhoneNumber
import com.dndbypass.urgentring.ui.common.isPermissionGranted
import com.dndbypass.urgentring.ui.common.resolvePickedContact

@Composable
fun EditRuleScreen(ruleKey: String, onDone: () -> Unit, viewModel: EditRuleViewModel = viewModel()) {
    val context = LocalContext.current
    val state by viewModel.uiState.collectAsState()
    var showDeleteConfirm by rememberSaveable { mutableStateOf(false) }

    // load() ignores repeat calls for the same key, so this never wipes unsaved edits.
    LaunchedEffect(ruleKey) { viewModel.load(ruleKey) }

    // Picks a specific phone number (the user chooses mobile vs. home etc.), not a whole
    // contact; the picker grants read access to the row it returns.
    val phonePicker = rememberLauncherForActivityResult(PickPhoneNumber()) { uri: Uri? ->
        uri ?: return@rememberLauncherForActivityResult
        val (name, number) = resolvePickedContact(context, uri)
        if (number == null) {
            Toast.makeText(context, "That contact has no phone number to use.", Toast.LENGTH_LONG).show()
        }
        viewModel.update {
            it.copy(
                displayName = name ?: it.displayName,
                phoneNumber = number ?: it.phoneNumber,
                numberError = if (number != null) null else it.numberError
            )
        }
    }

    fun launchPhonePicker() {
        try {
            phonePicker.launch(Unit)
        } catch (e: ActivityNotFoundException) {
            Toast.makeText(context, "No contacts app found. Type the number instead.", Toast.LENGTH_LONG).show()
        }
    }

    // Contacts access isn't needed for the picker itself, but it is needed for calls from
    // saved contacts to be screened at all, so ask for it here — and open the picker
    // whatever the answer.
    val contactsPermission = rememberLauncherForActivityResult(ActivityResultContracts.RequestPermission()) {
        launchPhonePicker()
    }

    fun pickContact() {
        if (isPermissionGranted(context, Manifest.permission.READ_CONTACTS)) {
            launchPhonePicker()
        } else {
            contactsPermission.launch(Manifest.permission.READ_CONTACTS)
        }
    }

    if (showDeleteConfirm) {
        AlertDialog(
            onDismissRequest = { showDeleteConfirm = false },
            title = { Text("Delete this rule?") },
            text = { Text("Calls from ${ruleLabel(state)} will follow the \"All callers\" rule again.") },
            confirmButton = {
                TextButton(onClick = {
                    showDeleteConfirm = false
                    viewModel.delete(onDone)
                }) { Text("Delete") }
            },
            dismissButton = {
                TextButton(onClick = { showDeleteConfirm = false }) { Text("Cancel") }
            }
        )
    }

    if (state.duplicateKey != null) {
        AlertDialog(
            onDismissRequest = viewModel::dismissDuplicate,
            title = { Text("Rule already exists") },
            text = {
                Text(
                    "There is already a rule for ${state.duplicateKey}. Saving here would replace it " +
                        "(including a \"never ring through\" exclusion). Edit the existing rule instead?"
                )
            },
            confirmButton = {
                TextButton(onClick = viewModel::editExistingDuplicate) { Text("Edit existing rule") }
            },
            dismissButton = {
                TextButton(onClick = viewModel::dismissDuplicate) { Text("Cancel") }
            }
        )
    }

    Scaffold(
        topBar = {
            TopAppBar(
                title = { Text(if (state.isDefaultRule) "All callers" else "Caller rule") },
                navigationIcon = {
                    IconButton(onClick = onDone) { Icon(Icons.AutoMirrored.Filled.ArrowBack, contentDescription = "Back") }
                }
            )
        }
    ) { padding ->
        Column(
            modifier = Modifier
                .fillMaxSize()
                .padding(padding)
                .consumeWindowInsets(padding)
                .imePadding()
                .verticalScroll(rememberScrollState())
                .padding(16.dp),
            verticalArrangement = Arrangement.spacedBy(16.dp)
        ) {
            if (!state.isDefaultRule) {
                val numberError = state.numberError
                OutlinedTextField(
                    value = state.phoneNumber,
                    onValueChange = { value -> viewModel.update { it.copy(phoneNumber = value, numberError = null) } },
                    label = { Text("Phone number") },
                    modifier = Modifier.fillMaxWidth(),
                    enabled = state.isNewRule,
                    singleLine = true,
                    isError = numberError != null,
                    supportingText = if (numberError != null) {
                        { Text(numberError) }
                    } else {
                        null
                    },
                    keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Phone)
                )
                OutlinedTextField(
                    value = state.displayName,
                    onValueChange = { value -> viewModel.update { it.copy(displayName = value) } },
                    label = { Text("Name (optional)") },
                    modifier = Modifier.fillMaxWidth(),
                    singleLine = true
                )
                if (state.isNewRule) {
                    OutlinedButton(onClick = { pickContact() }, modifier = Modifier.fillMaxWidth()) {
                        Text("Pick from contacts")
                    }
                }
            }

            Text("Ring through after ${state.thresholdCalls} call(s) within ${state.windowMinutes} minute(s)")

            Text("Call threshold")
            Slider(
                value = state.thresholdCalls.toFloat(),
                onValueChange = { value -> viewModel.update { it.copy(thresholdCalls = value.toInt()) } },
                valueRange = 1f..10f,
                steps = 8
            )

            Text("Time window (minutes)")
            Slider(
                value = state.windowMinutes.toFloat(),
                onValueChange = { value -> viewModel.update { it.copy(windowMinutes = value.toInt()) } },
                valueRange = 1f..60f,
                steps = 58
            )

            LabeledSwitch(
                label = "Enabled",
                checked = state.enabled,
                onCheckedChange = { value -> viewModel.update { it.copy(enabled = value) } }
            )

            if (!state.isDefaultRule) {
                LabeledSwitch(
                    label = "Never ring through (exclude from this feature)",
                    checked = state.neverOverride,
                    onCheckedChange = { value -> viewModel.update { it.copy(neverOverride = value) } }
                )
            }

            Button(
                onClick = { viewModel.save(onDone) },
                enabled = !state.isSaving && !state.isLoading,
                modifier = Modifier.fillMaxWidth()
            ) {
                Text("Save")
            }

            if (!state.isNewRule && !state.isDefaultRule) {
                OutlinedButton(
                    onClick = { showDeleteConfirm = true },
                    enabled = !state.isSaving && !state.isLoading,
                    colors = ButtonDefaults.outlinedButtonColors(contentColor = MaterialTheme.colorScheme.error),
                    modifier = Modifier.fillMaxWidth()
                ) {
                    Text("Delete rule")
                }
            }
        }
    }
}

/** A switch whose whole row is one toggle, so TalkBack reads the label with the state. */
@Composable
private fun LabeledSwitch(label: String, checked: Boolean, onCheckedChange: (Boolean) -> Unit) {
    Row(
        modifier = Modifier
            .fillMaxWidth()
            .toggleable(value = checked, role = Role.Switch, onValueChange = onCheckedChange)
            .padding(vertical = 4.dp),
        verticalAlignment = Alignment.CenterVertically
    ) {
        Text(label, modifier = Modifier.weight(1f))
        Switch(checked = checked, onCheckedChange = null)
    }
}

private fun ruleLabel(state: EditRuleUiState): String =
    state.displayName.ifBlank { state.phoneNumber }.ifBlank { "this number" }

/**
 * Resolves a contact-picker result to (displayName, phoneNumber). Works for both a picked
 * phone row ([PickPhoneNumber]) and a whole-contact URI. Never throws.
 */
internal fun resolveContactPhoneNumber(context: Context, contactUri: Uri): Pair<String?, String?> =
    resolvePickedContact(context, contactUri)
