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
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.consumeWindowInsets
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.imePadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Add
import androidx.compose.material.icons.filled.Block
import androidx.compose.material.icons.filled.Check
import androidx.compose.material.icons.filled.ContactPhone
import androidx.compose.material.icons.filled.Delete
import androidx.compose.material.icons.filled.Groups
import androidx.compose.material.icons.filled.NotificationsActive
import androidx.compose.material.icons.filled.Remove
import androidx.compose.material3.FilledTonalIconButton
import androidx.compose.material3.FilterChip
import androidx.compose.material3.FilterChipDefaults
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Scaffold
import androidx.compose.material3.SegmentedButton
import androidx.compose.material3.SegmentedButtonDefaults
import androidx.compose.material3.SingleChoiceSegmentedButtonRow
import androidx.compose.material3.Slider
import androidx.compose.material3.Text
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
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.LiveRegionMode
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.liveRegion
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import androidx.lifecycle.viewmodel.compose.viewModel
import com.dndbypass.urgentring.R
import com.dndbypass.urgentring.ui.common.BlockButton
import com.dndbypass.urgentring.ui.common.BottomActionBar
import com.dndbypass.urgentring.ui.common.CalloutCard
import com.dndbypass.urgentring.ui.common.CardTone
import com.dndbypass.urgentring.ui.common.IconTile
import com.dndbypass.urgentring.ui.common.ListDivider
import com.dndbypass.urgentring.ui.common.PickPhoneNumber
import com.dndbypass.urgentring.ui.common.SectionLabel
import com.dndbypass.urgentring.ui.common.SectionList
import com.dndbypass.urgentring.ui.common.SwitchListItem
import com.dndbypass.urgentring.ui.common.TileTone
import com.dndbypass.urgentring.ui.common.UrAlertDialog
import com.dndbypass.urgentring.ui.common.UrCard
import com.dndbypass.urgentring.ui.common.UrTopAppBar
import com.dndbypass.urgentring.ui.common.isPermissionGranted
import com.dndbypass.urgentring.ui.common.resolvePickedContact

/** Same limits as before the redesign (the old sliders): 1..10 calls, 1..60 minutes. */
private val CALLS_RANGE = 1..10
private val WINDOW_RANGE = 1..60
private val WINDOW_QUICK_PICKS = listOf(5, 10, 15, 30)

@Composable
fun EditRuleScreen(ruleKey: String, onDone: () -> Unit, viewModel: EditRuleViewModel = viewModel()) {
    val context = LocalContext.current
    val state by viewModel.uiState.collectAsState()
    var showDeleteConfirm by rememberSaveable { mutableStateOf(false) }

    val msgNoNumber = stringResource(R.string.g2_rule_contact_no_number)
    val msgNoContactsApp = stringResource(R.string.g2_rule_no_contacts_app)

    // load() ignores repeat calls for the same key, so this never wipes unsaved edits.
    LaunchedEffect(ruleKey) { viewModel.load(ruleKey) }

    // Picks a specific phone number (the user chooses mobile vs. home etc.), not a whole
    // contact; the picker grants read access to the row it returns.
    val phonePicker = rememberLauncherForActivityResult(PickPhoneNumber()) { uri: Uri? ->
        uri ?: return@rememberLauncherForActivityResult
        val (name, number) = resolvePickedContact(context, uri)
        if (number == null) {
            Toast.makeText(context, msgNoNumber, Toast.LENGTH_LONG).show()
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
            Toast.makeText(context, msgNoContactsApp, Toast.LENGTH_LONG).show()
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
        UrAlertDialog(
            title = stringResource(R.string.g2_rule_delete_title),
            text = stringResource(R.string.g2_rule_delete_body, ruleLabel(state, stringResource(R.string.g2_rule_this_number))),
            confirmLabel = stringResource(R.string.g2_rule_delete_confirm),
            onConfirm = {
                showDeleteConfirm = false
                viewModel.delete(onDone)
            },
            onDismiss = { showDeleteConfirm = false },
            dismissLabel = stringResource(R.string.g2_cancel),
            icon = Icons.Filled.Delete,
            destructive = true
        )
    }

    state.duplicateKey?.let { duplicate ->
        UrAlertDialog(
            title = stringResource(R.string.g2_rule_duplicate_title),
            text = stringResource(R.string.g2_rule_duplicate_body, duplicate),
            confirmLabel = stringResource(R.string.g2_rule_duplicate_edit),
            onConfirm = viewModel::editExistingDuplicate,
            onDismiss = viewModel::dismissDuplicate,
            dismissLabel = stringResource(R.string.g2_cancel)
        )
    }

    val busy = state.isSaving || state.isLoading
    val title = when {
        state.isDefaultRule -> stringResource(R.string.g2_rules_all_callers)
        state.isNewRule -> stringResource(R.string.g2_rule_new_title)
        else -> state.displayName.ifBlank { state.phoneNumber }.ifBlank { stringResource(R.string.g2_rule_edit_title) }
    }

    Scaffold(
        topBar = {
            UrTopAppBar(
                title = title,
                onBack = onDone,
                actions = {
                    if (!state.isNewRule && !state.isDefaultRule) {
                        IconButton(onClick = { showDeleteConfirm = true }, enabled = !busy) {
                            Icon(Icons.Filled.Delete, contentDescription = stringResource(R.string.g2_rule_delete_action))
                        }
                    }
                }
            )
        },
        bottomBar = {
            BottomActionBar {
                BlockButton(
                    text = stringResource(if (state.isNewRule) R.string.g2_rule_save_new else R.string.g2_rule_save_changes),
                    onClick = { viewModel.save(onDone) },
                    enabled = !busy
                )
            }
        }
    ) { padding ->
        Column(
            modifier = Modifier
                .fillMaxSize()
                .padding(padding)
                .consumeWindowInsets(padding)
                .imePadding()
                .verticalScroll(rememberScrollState())
                .padding(horizontal = 16.dp, vertical = 8.dp),
            verticalArrangement = Arrangement.spacedBy(12.dp)
        ) {
            if (state.isDefaultRule) {
                CalloutCard(
                    tone = CardTone.Low,
                    icon = Icons.Filled.Groups,
                    title = null,
                    body = stringResource(R.string.g2_rule_default_explainer)
                )
            } else {
                SectionLabel(stringResource(R.string.g2_rule_section_who))
                val numberError = state.numberError
                OutlinedTextField(
                    value = state.phoneNumber,
                    onValueChange = { value -> viewModel.update { it.copy(phoneNumber = value, numberError = null) } },
                    label = { Text(stringResource(R.string.g2_rule_phone_label)) },
                    modifier = Modifier.fillMaxWidth(),
                    enabled = state.isNewRule,
                    singleLine = true,
                    isError = numberError != null,
                    supportingText = when {
                        numberError != null -> {
                            { Text(numberError) }
                        }
                        !state.isNewRule -> {
                            { Text(stringResource(R.string.g2_rule_number_locked)) }
                        }
                        else -> null
                    },
                    trailingIcon = if (state.isNewRule) {
                        {
                            IconButton(onClick = { pickContact() }) {
                                Icon(Icons.Filled.ContactPhone, contentDescription = stringResource(R.string.g2_rule_pick_contact))
                            }
                        }
                    } else {
                        null
                    },
                    keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Phone)
                )
                OutlinedTextField(
                    value = state.displayName,
                    onValueChange = { value -> viewModel.update { it.copy(displayName = value) } },
                    label = { Text(stringResource(R.string.g2_rule_name_label)) },
                    modifier = Modifier.fillMaxWidth(),
                    singleLine = true
                )
            }

            SectionLabel(stringResource(R.string.g2_rule_section_what))
            if (!state.isDefaultRule) {
                // One-to-one with the existing "never ring through" setting; "Use this rule" stays separate.
                SingleChoiceSegmentedButtonRow(modifier = Modifier.fillMaxWidth()) {
                    SegmentedButton(
                        selected = !state.neverOverride,
                        onClick = { viewModel.update { it.copy(neverOverride = false) } },
                        shape = SegmentedButtonDefaults.itemShape(index = 0, count = 2),
                        icon = { SegmentedButtonDefaults.Icon(active = !state.neverOverride) }
                    ) { Text(stringResource(R.string.g2_rule_choice_rings)) }
                    SegmentedButton(
                        selected = state.neverOverride,
                        onClick = { viewModel.update { it.copy(neverOverride = true) } },
                        shape = SegmentedButtonDefaults.itemShape(index = 1, count = 2),
                        icon = {
                            SegmentedButtonDefaults.Icon(
                                active = state.neverOverride,
                                activeContent = {
                                    Icon(Icons.Filled.Block, contentDescription = null, modifier = Modifier.size(SegmentedButtonDefaults.IconSize))
                                }
                            )
                        }
                    ) { Text(stringResource(R.string.g2_rule_choice_never)) }
                }
            }

            val never = !state.isDefaultRule && state.neverOverride
            WhenToRingCard(
                never = never,
                thresholdCalls = state.thresholdCalls,
                windowMinutes = state.windowMinutes,
                onThreshold = { value -> viewModel.update { it.copy(thresholdCalls = value) } },
                onWindow = { value -> viewModel.update { it.copy(windowMinutes = value) } }
            )

            SectionLabel(stringResource(R.string.g2_rule_section_status))
            SectionList {
                SwitchListItem(
                    headline = stringResource(R.string.g2_rule_use_rule),
                    supporting = stringResource(
                        if (state.isDefaultRule) R.string.g2_rule_use_rule_default_desc else R.string.g2_rule_use_rule_desc
                    ),
                    checked = state.enabled,
                    onCheckedChange = { value -> viewModel.update { it.copy(enabled = value) } }
                )
            }
        }
    }
}

/** The "what happens" card: a live one-sentence summary, then calls needed and the time window. */
@Composable
private fun WhenToRingCard(
    never: Boolean,
    thresholdCalls: Int,
    windowMinutes: Int,
    onThreshold: (Int) -> Unit,
    onWindow: (Int) -> Unit
) {
    UrCard(tone = CardTone.Low) {
        Column(verticalArrangement = Arrangement.spacedBy(12.dp)) {
            Row(verticalAlignment = Alignment.Top, horizontalArrangement = Arrangement.spacedBy(12.dp)) {
                IconTile(
                    icon = if (never) Icons.Filled.Block else Icons.Filled.NotificationsActive,
                    tone = if (never) TileTone.Neutral else TileTone.Primary
                )
                Column(
                    modifier = Modifier
                        .weight(1f)
                        .semantics { liveRegion = LiveRegionMode.Polite }
                ) {
                    Text(
                        if (never) stringResource(R.string.g2_rule_never_sentence) else ringSentence(thresholdCalls, windowMinutes),
                        style = MaterialTheme.typography.titleMedium
                    )
                    Text(
                        stringResource(if (never) R.string.g2_rule_never_explainer else R.string.g2_rule_rings_explainer),
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant
                    )
                }
            }
            // "Never rings" ignores the call counts, so they're hidden (and kept) while it's chosen.
            if (!never) {
                ListDivider()
                Row(verticalAlignment = Alignment.CenterVertically) {
                    Column(Modifier.weight(1f)) {
                        Text(stringResource(R.string.g2_rule_calls_needed), style = MaterialTheme.typography.titleSmall)
                        Text(
                            stringResource(R.string.g2_rule_calls_needed_help),
                            style = MaterialTheme.typography.bodySmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant
                        )
                    }
                    FilledTonalIconButton(
                        onClick = { onThreshold((thresholdCalls - 1).coerceIn(CALLS_RANGE)) },
                        enabled = thresholdCalls > CALLS_RANGE.first
                    ) { Icon(Icons.Filled.Remove, contentDescription = stringResource(R.string.g2_rule_fewer_calls)) }
                    Text(
                        thresholdCalls.toString(),
                        style = MaterialTheme.typography.titleLarge,
                        textAlign = TextAlign.Center,
                        modifier = Modifier
                            .widthIn(min = 40.dp)
                            .semantics { liveRegion = LiveRegionMode.Polite }
                    )
                    FilledTonalIconButton(
                        onClick = { onThreshold((thresholdCalls + 1).coerceIn(CALLS_RANGE)) },
                        enabled = thresholdCalls < CALLS_RANGE.last
                    ) { Icon(Icons.Filled.Add, contentDescription = stringResource(R.string.g2_rule_more_calls)) }
                }
                ListDivider()
                Row(verticalAlignment = Alignment.CenterVertically) {
                    Text(
                        stringResource(R.string.g2_rule_within),
                        style = MaterialTheme.typography.titleSmall,
                        modifier = Modifier.weight(1f)
                    )
                    Text(
                        stringResource(R.string.g2_rule_minutes_value, windowMinutes),
                        style = MaterialTheme.typography.titleLarge,
                        color = MaterialTheme.colorScheme.primary
                    )
                }
                val windowLabel = stringResource(R.string.g2_rule_time_window)
                Slider(
                    value = windowMinutes.toFloat(),
                    onValueChange = { value -> onWindow(value.toInt()) },
                    valueRange = WINDOW_RANGE.first.toFloat()..WINDOW_RANGE.last.toFloat(),
                    steps = WINDOW_RANGE.last - WINDOW_RANGE.first - 1,
                    modifier = Modifier.semantics { contentDescription = windowLabel }
                )
                FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    WINDOW_QUICK_PICKS.forEach { minutes ->
                        val selected = windowMinutes == minutes
                        FilterChip(
                            selected = selected,
                            onClick = { onWindow(minutes) },
                            label = { Text(stringResource(R.string.g2_rule_minutes_value, minutes)) },
                            leadingIcon = if (selected) {
                                { Icon(Icons.Filled.Check, contentDescription = null, modifier = Modifier.size(FilterChipDefaults.IconSize)) }
                            } else {
                                null
                            }
                        )
                    }
                }
            }
        }
    }
}

private fun ruleLabel(state: EditRuleUiState, fallback: String): String =
    state.displayName.ifBlank { state.phoneNumber }.ifBlank { fallback }

/**
 * Resolves a contact-picker result to (displayName, phoneNumber). Works for both a picked
 * phone row ([PickPhoneNumber]) and a whole-contact URI. Never throws.
 */
internal fun resolveContactPhoneNumber(context: Context, contactUri: Uri): Pair<String?, String?> =
    resolvePickedContact(context, contactUri)
