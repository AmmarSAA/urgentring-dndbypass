@file:OptIn(androidx.compose.material3.ExperimentalMaterial3Api::class)

package com.dndbypass.urgentring.ui.family

import android.Manifest
import android.app.Activity
import android.content.ActivityNotFoundException
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.os.Build
import android.provider.ContactsContract
import android.provider.Settings
import android.view.WindowManager
import androidx.activity.compose.BackHandler
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ColumnScope
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.RowScope
import androidx.compose.foundation.layout.consumeWindowInsets
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.CheckCircle
import androidx.compose.material.icons.filled.ContactPhone
import androidx.compose.material.icons.filled.FamilyRestroom
import androidx.compose.material.icons.filled.HourglassTop
import androidx.compose.material.icons.filled.LinkOff
import androidx.compose.material.icons.filled.LocationOff
import androidx.compose.material.icons.filled.NotificationsOff
import androidx.compose.material.icons.filled.PrivacyTip
import androidx.compose.material.icons.filled.QrCode2
import androidx.compose.material.icons.filled.QrCodeScanner
import androidx.compose.material.icons.filled.Sync
import androidx.compose.material3.Button
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.LiveRegionMode
import androidx.compose.ui.semantics.liveRegion
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.unit.dp
import androidx.core.content.ContextCompat
import androidx.lifecycle.viewmodel.compose.viewModel
import com.dndbypass.urgentring.R
import com.dndbypass.urgentring.data.FamilyPairing
import com.dndbypass.urgentring.data.LocationShareContact
import com.dndbypass.urgentring.data.SettingsRepository
import com.dndbypass.urgentring.locationshare.LocationFetcher
import com.dndbypass.urgentring.locationshare.LocationShareManager
import com.dndbypass.urgentring.locationshare.channel.ChannelSelector
import com.dndbypass.urgentring.locationshare.channel.ChannelSetCodec
import com.dndbypass.urgentring.locationshare.channel.LocationChannelType
import com.dndbypass.urgentring.locationshare.family.PairingInvite
import com.dndbypass.urgentring.ui.common.BlockButton
import com.dndbypass.urgentring.ui.common.BottomActionBar
import com.dndbypass.urgentring.ui.common.CalloutCard
import com.dndbypass.urgentring.ui.common.CardTone
import com.dndbypass.urgentring.ui.common.IconTile
import com.dndbypass.urgentring.ui.common.InitialsAvatar
import com.dndbypass.urgentring.ui.common.ListDivider
import com.dndbypass.urgentring.ui.common.OnResumeEffect
import com.dndbypass.urgentring.ui.common.SectionLabel
import com.dndbypass.urgentring.ui.common.StatusLine
import com.dndbypass.urgentring.ui.common.SwitchListItem
import com.dndbypass.urgentring.ui.common.TileTone
import com.dndbypass.urgentring.ui.common.UrAlertDialog
import com.dndbypass.urgentring.ui.common.UrCard
import com.dndbypass.urgentring.ui.common.UrListItem
import com.dndbypass.urgentring.ui.common.UrTopAppBar
import com.dndbypass.urgentring.ui.locationshare.LocationDisclosureDialog
import com.dndbypass.urgentring.ui.locationshare.resolvePickedPhone
import com.dndbypass.urgentring.ui.theme.UrgentRingTheme
import com.journeyapps.barcodescanner.ScanContract
import com.journeyapps.barcodescanner.ScanOptions
import java.net.URI

/**
 * Family: after a missed call from a family member, this phone sends them its location
 * automatically, and shows theirs when they miss its call. By default through verified numbers
 * (Family v2: app to app, end-to-end encrypted, relayed by the Urgent Ring server; or by
 * WhatsApp when they don't use Urgent Ring), with add-requests both ways. Pairing in person by QR
 * code (v1, ntfy relay only, no server) stays as an option further down.
 */
@Composable
fun FamilyScreen(
    onBack: () -> Unit,
    onOpenLocationShare: () -> Unit,
    viewModel: FamilyViewModel = viewModel(),
    v2: FamilyV2ViewModel = viewModel()
) {
    val step by viewModel.step.collectAsState()
    val error by viewModel.error.collectAsState()

    BackHandler(enabled = step != PairingStep.Idle) { viewModel.cancel() }

    Scaffold(
        topBar = {
            UrTopAppBar(
                title = stringResource(R.string.family_title),
                onBack = { if (step == PairingStep.Idle) onBack() else viewModel.cancel() }
            )
        }
    ) { padding ->
        Box(
            modifier = Modifier
                .fillMaxSize()
                .padding(padding)
                .consumeWindowInsets(padding)
        ) {
            when (val current = step) {
                PairingStep.Idle -> Column(
                    modifier = Modifier
                        .fillMaxSize()
                        .verticalScroll(rememberScrollState())
                        .padding(horizontal = 16.dp, vertical = 8.dp),
                    verticalArrangement = Arrangement.spacedBy(12.dp)
                ) { PairingList(viewModel, v2, onOpenLocationShare) }
                is PairingStep.Consent -> ConsentStep(viewModel, current.role)
                PairingStep.EnterPeer -> EnterPeerStep(viewModel, error)
                is PairingStep.Showing -> ShowingStep(viewModel, current, error)
                PairingStep.Scan -> ScanStep(viewModel, error)
                is PairingStep.ConfirmScanned -> ConfirmScannedStep(viewModel, current.invite, error)
                is PairingStep.Done -> DoneStep(viewModel, current, onOpenLocationShare)
            }
        }
    }
}

/** A pairing step: scrolling body, with its buttons pinned in a bottom bar. */
@Composable
private fun StepLayout(
    actions: @Composable RowScope.() -> Unit,
    body: @Composable ColumnScope.() -> Unit
) {
    Column(Modifier.fillMaxSize()) {
        Column(
            modifier = Modifier
                .weight(1f)
                .fillMaxWidth()
                .verticalScroll(rememberScrollState())
                .padding(16.dp),
            verticalArrangement = Arrangement.spacedBy(16.dp),
            content = body
        )
        BottomActionBar(content = actions)
    }
}

@Composable
private fun StepTitle(text: String) {
    Text(text, style = MaterialTheme.typography.headlineSmall, color = MaterialTheme.colorScheme.onSurface)
}

@Composable
private fun StepBody(text: String) {
    Text(text, style = MaterialTheme.typography.bodyLarge, color = MaterialTheme.colorScheme.onSurfaceVariant)
}

// ---------------------------------------------------------------------------------------------
// List of pairings (the screen's normal state)
// ---------------------------------------------------------------------------------------------

@Composable
private fun PairingList(viewModel: FamilyViewModel, v2: FamilyV2ViewModel, onOpenLocationShare: () -> Unit) {
    val context = LocalContext.current
    val pairings by viewModel.pairings.collectAsState()
    val contacts by viewModel.contacts.collectAsState()
    val listening by viewModel.listenerRunning.collectAsState()
    val sharingOn by viewModel.locationShareEnabled.collectAsState()
    var refreshTick by remember { mutableIntStateOf(0) }
    OnResumeEffect { refreshTick++ }
    val backgroundLocation = remember(refreshTick) { LocationFetcher.hasBackgroundLocationPermission(context) }
    val notificationsOk = remember(refreshTick) { LocationShareManager.promptsAllowed(context) }
    var unpairTarget by remember { mutableStateOf<FamilyPairing?>(null) }
    val notificationLauncher = rememberLauncherForActivityResult(ActivityResultContracts.RequestPermission()) { refreshTick++ }

    UrCard(tone = CardTone.Primary) {
        Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(16.dp)) {
            IconTile(icon = Icons.Filled.FamilyRestroom, tone = TileTone.Primary, size = 48.dp)
            Text(
                stringResource(R.string.family_intro_title),
                style = MaterialTheme.typography.titleMedium,
                modifier = Modifier.weight(1f)
            )
        }
        Text(
            stringResource(R.string.family_intro),
            style = MaterialTheme.typography.bodyMedium,
            modifier = Modifier.padding(top = 12.dp)
        )
    }

    val hasFamily = pairings.isNotEmpty() ||
        contacts.any { ChannelSelector.hasAutomatic(ChannelSetCodec.decode(it.channels)) }
    if (hasFamily) {
        val problems = buildList {
            if (!sharingOn) add(R.string.family_warn_sharing_off)
            if (!backgroundLocation) add(R.string.family_warn_background_location)
        }
        if (problems.isNotEmpty()) {
            CalloutCard(
                tone = CardTone.Tertiary,
                icon = Icons.Filled.LocationOff,
                title = null,
                body = problems.map { stringResource(it) }.joinToString("\n\n")
            ) {
                TextButton(onClick = onOpenLocationShare) { Text(stringResource(R.string.family_finish_location_setup)) }
            }
        }
        if (!notificationsOk) {
            CalloutCard(
                tone = CardTone.Tertiary,
                icon = Icons.Filled.NotificationsOff,
                title = null,
                body = stringResource(R.string.family_warn_notifications)
            ) {
                TextButton(onClick = { requestNotifications(context) { notificationLauncher.launch(it) } }) {
                    Text(stringResource(R.string.family_action_allow))
                }
            }
        }
        StatusLine(
            text = stringResource(if (listening) R.string.family_status_listening else R.string.family_status_polling),
            icon = Icons.Filled.Sync,
            color = MaterialTheme.colorScheme.onSurfaceVariant
        )
    }

    // Verified numbers (the default way): your number, family list, requests.
    FamilyV2Section(v2, pairings, onOpenLocationShare)

    // QR pairing stays as an optional, in-person alternative that needs no server and no number.
    SectionLabel(stringResource(R.string.family_paired_section), count = pairings.size.takeIf { it > 0 })
    if (pairings.isEmpty()) {
        Text(
            stringResource(R.string.family_qr_optional_desc),
            style = MaterialTheme.typography.bodyMedium,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
            modifier = Modifier.padding(horizontal = 8.dp)
        )
    }
    pairings.forEach { pairing ->
        PairingCard(
            pairing = pairing,
            contact = contacts.firstOrNull { it.normalizedNumber == pairing.peerNormalizedNumber },
            onSend = { viewModel.setSendEnabled(pairing, it) },
            onReceive = { viewModel.setReceiveEnabled(pairing, it) },
            onUnpair = { unpairTarget = pairing }
        )
    }

    BlockButton(
        text = stringResource(R.string.family_show_code),
        icon = Icons.Filled.QrCode2,
        tonal = true,
        onClick = { viewModel.begin(PairingRole.SHOW) }
    )
    BlockButton(
        text = stringResource(R.string.family_scan_code),
        icon = Icons.Filled.QrCodeScanner,
        tonal = true,
        onClick = { viewModel.begin(PairingRole.SCAN) }
    )
    if (pairings.isNotEmpty()) {
        Text(
            stringResource(R.string.family_how_to_pair),
            style = MaterialTheme.typography.bodySmall,
            color = MaterialTheme.colorScheme.onSurfaceVariant
        )
    }

    ServerSection(viewModel)

    unpairTarget?.let { target ->
        UrAlertDialog(
            title = stringResource(R.string.family_unpair_title, target.peerName),
            text = stringResource(R.string.family_unpair_body, target.peerName),
            confirmLabel = stringResource(R.string.family_unpair_confirm),
            onConfirm = {
                viewModel.unpair(target)
                unpairTarget = null
            },
            onDismiss = { unpairTarget = null },
            dismissLabel = stringResource(R.string.family_cancel),
            icon = Icons.Filled.LinkOff,
            destructive = true
        )
    }
}

@Composable
private fun PairingCard(
    pairing: FamilyPairing,
    contact: LocationShareContact?,
    onSend: (Boolean) -> Unit,
    onReceive: (Boolean) -> Unit,
    onUnpair: () -> Unit
) {
    val sending = contact != null && LocationChannelType.FAMILY_PUSH in ChannelSetCodec.decode(contact.channels)
    UrCard(tone = CardTone.Low, contentPadding = PaddingValues(0.dp)) {
        UrListItem(
            headline = pairing.peerName,
            supporting = pairing.peerNormalizedNumber + "\n" + stringResource(R.string.family_via_server, hostOf(pairing.server)),
            leading = { InitialsAvatar(label = pairing.peerName) }
        )
        Box(Modifier.padding(start = 16.dp, end = 16.dp, bottom = 12.dp)) {
            if (pairing.confirmed) {
                StatusLine(
                    text = stringResource(R.string.g2_family_paired_confirmed),
                    icon = Icons.Filled.CheckCircle,
                    color = UrgentRingTheme.extendedColors.success
                )
            } else {
                // A pending step, not an error: icon plus words.
                Row(horizontalArrangement = Arrangement.spacedBy(8.dp), verticalAlignment = Alignment.Top) {
                    Icon(
                        Icons.Filled.HourglassTop,
                        contentDescription = null,
                        tint = MaterialTheme.colorScheme.tertiary,
                        modifier = Modifier.size(18.dp)
                    )
                    Text(
                        stringResource(R.string.family_not_confirmed),
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant
                    )
                }
            }
        }
        ListDivider()
        SwitchListItem(
            headline = stringResource(R.string.family_send_switch),
            supporting = stringResource(R.string.family_send_switch_desc, pairing.peerName),
            checked = sending,
            onCheckedChange = onSend
        )
        ListDivider()
        SwitchListItem(
            headline = stringResource(R.string.family_receive_switch),
            supporting = stringResource(R.string.family_receive_switch_desc, pairing.peerName),
            checked = pairing.receiveEnabled,
            onCheckedChange = onReceive
        )
        ListDivider()
        TextButton(onClick = onUnpair, modifier = Modifier.padding(horizontal = 8.dp, vertical = 4.dp)) {
            Icon(Icons.Filled.LinkOff, contentDescription = null, modifier = Modifier.size(18.dp))
            Text(stringResource(R.string.family_unpair), modifier = Modifier.padding(start = 8.dp))
        }
    }
}

@Composable
private fun ServerSection(viewModel: FamilyViewModel) {
    val server by viewModel.server.collectAsState()
    var field by rememberSaveable { mutableStateOf<String?>(null) }
    var invalid by remember { mutableStateOf(false) }
    SectionLabel(stringResource(R.string.family_server_section))
    OutlinedTextField(
        value = field ?: server,
        onValueChange = {
            field = it
            invalid = false
        },
        singleLine = true,
        label = { Text(stringResource(R.string.family_server_label)) },
        isError = invalid,
        supportingText = {
            Text(stringResource(if (invalid) R.string.family_server_invalid else R.string.family_server_help))
        },
        keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Uri),
        modifier = Modifier.fillMaxWidth()
    )
    Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
        Button(
            onClick = {
                val value = field ?: return@Button
                if (viewModel.setServer(value)) field = null else invalid = true
            },
            enabled = field != null && field != server
        ) { Text(stringResource(R.string.family_server_save)) }
        TextButton(onClick = {
            viewModel.setServer("")
            field = null
            invalid = false
        }) { Text(stringResource(R.string.family_server_reset)) }
    }
}

// ---------------------------------------------------------------------------------------------
// Consent (pairing is the consent step for automatic sending)
// ---------------------------------------------------------------------------------------------

@Composable
private fun ConsentStep(viewModel: FamilyViewModel, role: PairingRole) {
    val disclosureAccepted by viewModel.disclosureAccepted.collectAsState()
    val sharingOn by viewModel.locationShareEnabled.collectAsState()
    val contacts by viewModel.contacts.collectAsState()
    var showDisclosure by remember { mutableStateOf(false) }

    if (showDisclosure) {
        LocationDisclosureDialog(
            onContinue = {
                showDisclosure = false
                viewModel.acceptDisclosure()
                viewModel.consentGiven(role)
            },
            onDecline = { showDisclosure = false }
        )
    }

    StepLayout(
        actions = {
            TextButton(onClick = { viewModel.cancel() }) { Text(stringResource(R.string.family_cancel)) }
            Button(onClick = { if (disclosureAccepted) viewModel.consentGiven(role) else showDisclosure = true }) {
                Text(stringResource(R.string.family_consent_agree))
            }
        }
    ) {
        IconTile(icon = Icons.Filled.PrivacyTip, tone = TileTone.Primary, size = 56.dp)
        StepTitle(stringResource(R.string.family_consent_title))
        UrCard(tone = CardTone.Low) {
            Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                buildList {
                    add(R.string.family_consent_send)
                    add(R.string.family_consent_receive)
                    add(R.string.family_consent_encryption)
                    add(R.string.family_consent_listener)
                    add(R.string.family_consent_background)
                    add(R.string.family_consent_fallback)
                    // Pairing switches Location sharing on only when nobody else is in the list; otherwise it
                    // would also resume sharing with callers the user paused (see savePairing).
                    if (!sharingOn) add(if (contacts.isEmpty()) R.string.family_consent_turns_on else R.string.family_consent_stays_off)
                    if (role == PairingRole.SCAN) add(R.string.family_consent_camera)
                    add(R.string.family_consent_revoke)
                }.forEach { Text(stringResource(it), style = MaterialTheme.typography.bodyMedium) }
            }
        }
    }
}

// ---------------------------------------------------------------------------------------------
// Showing phone
// ---------------------------------------------------------------------------------------------

@Composable
private fun EnterPeerStep(viewModel: FamilyViewModel, error: Int?) {
    var name by rememberSaveable { mutableStateOf("") }
    var number by rememberSaveable { mutableStateOf("") }
    StepLayout(
        actions = {
            TextButton(onClick = { viewModel.cancel() }) { Text(stringResource(R.string.family_cancel)) }
            Button(onClick = { viewModel.showCode(name, number) }) { Text(stringResource(R.string.family_show_code_button)) }
        }
    ) {
        StepTitle(stringResource(R.string.family_enter_peer_title))
        StepBody(stringResource(R.string.family_enter_peer_body))
        PeerFields(name, number, onName = { name = it }, onNumber = { number = it }, onPicked = { n, num ->
            if (!n.isNullOrBlank()) name = n
            number = num
        })
        SenderNameField(viewModel, R.string.family_my_name_help_show)
        ErrorText(error)
    }
}

@Composable
private fun ShowingStep(viewModel: FamilyViewModel, showing: PairingStep.Showing, error: Int?) {
    val context = LocalContext.current
    val code = remember(showing.invite) { showing.invite.encode() }

    // The code holds the pairing key: keep it out of screenshots and the Recents preview.
    DisposableEffect(Unit) {
        val window = (context as? Activity)?.window
        window?.addFlags(WindowManager.LayoutParams.FLAG_SECURE)
        onDispose { window?.clearFlags(WindowManager.LayoutParams.FLAG_SECURE) }
    }

    StepLayout(
        actions = {
            TextButton(onClick = { viewModel.cancel() }) { Text(stringResource(R.string.family_cancel)) }
        }
    ) {
        StepTitle(stringResource(R.string.family_showing_title, showing.peerName))
        StepBody(stringResource(R.string.family_showing_body, showing.peerName))
        Column(modifier = Modifier.fillMaxWidth(), horizontalAlignment = Alignment.CenterHorizontally) {
            // Always black on white with a white quiet zone, so scanners read it in dark theme too.
            Surface(
                color = Color.White,
                shape = MaterialTheme.shapes.medium,
                modifier = Modifier.widthIn(max = 320.dp).fillMaxWidth()
            ) {
                QrCode(
                    text = code,
                    contentDescription = stringResource(R.string.family_qr_description, showing.peerName),
                    modifier = Modifier.padding(12.dp).fillMaxWidth()
                )
            }
        }
        // A real security warning (the code carries the key), so it keeps the error colour.
        Text(stringResource(R.string.family_showing_private), style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.error)
        Row(verticalAlignment = Alignment.CenterVertically) {
            CircularProgressIndicator(modifier = Modifier.size(20.dp), strokeWidth = 2.dp)
            Text(
                stringResource(R.string.family_waiting, showing.peerName),
                style = MaterialTheme.typography.bodyMedium,
                modifier = Modifier
                    .padding(start = 12.dp)
                    .semantics { liveRegion = LiveRegionMode.Polite }
            )
        }
        ErrorText(error)
        OutlinedButton(onClick = { viewModel.finishWithoutConfirmation() }, modifier = Modifier.fillMaxWidth()) {
            Text(stringResource(R.string.family_finish_manually, showing.peerName))
        }
    }
}

// ---------------------------------------------------------------------------------------------
// Scanning phone
// ---------------------------------------------------------------------------------------------

@Composable
private fun ScanStep(viewModel: FamilyViewModel, error: Int?) {
    val prompt = stringResource(R.string.family_scan_prompt)
    val scanner = rememberLauncherForActivityResult(ScanContract()) { result ->
        result.contents?.let { viewModel.onScanned(it) }
    }
    fun launchScanner() {
        scanner.launch(
            ScanOptions()
                .setDesiredBarcodeFormats(ScanOptions.QR_CODE)
                .setPrompt(prompt)
                .setBeepEnabled(false)
                .setOrientationLocked(false)
        )
    }

    StepLayout(
        actions = {
            TextButton(onClick = { viewModel.cancel() }) { Text(stringResource(R.string.family_cancel)) }
            Button(onClick = { launchScanner() }) { Text(stringResource(R.string.family_scan_open_camera)) }
        }
    ) {
        IconTile(icon = Icons.Filled.QrCodeScanner, tone = TileTone.Primary, size = 56.dp)
        StepTitle(stringResource(R.string.family_scan_title))
        StepBody(stringResource(R.string.family_scan_body))
        ErrorText(error)
    }
}

@Composable
private fun ConfirmScannedStep(viewModel: FamilyViewModel, invite: PairingInvite, error: Int?) {
    var name by rememberSaveable(invite.topic) { mutableStateOf(invite.name) }
    var number by rememberSaveable(invite.topic) { mutableStateOf("") }
    val shownName = invite.name.ifBlank { stringResource(R.string.family_unnamed_peer) }
    StepLayout(
        actions = {
            TextButton(onClick = { viewModel.cancel() }) { Text(stringResource(R.string.family_cancel)) }
            Button(onClick = { viewModel.confirmScanned(name, number) }) { Text(stringResource(R.string.family_pair_button)) }
        }
    ) {
        StepTitle(stringResource(R.string.family_confirm_title, shownName))
        StepBody(stringResource(R.string.family_confirm_body))
        Text(
            stringResource(R.string.family_via_server, hostOf(invite.server)),
            style = MaterialTheme.typography.bodySmall,
            color = MaterialTheme.colorScheme.onSurfaceVariant
        )
        PeerFields(name, number, onName = { name = it }, onNumber = { number = it }, onPicked = { n, num ->
            if (!n.isNullOrBlank() && name.isBlank()) name = n
            number = num
        })
        SenderNameField(viewModel, R.string.family_my_name_help_scan)
        ErrorText(error)
    }
}

// ---------------------------------------------------------------------------------------------
// Done
// ---------------------------------------------------------------------------------------------

@Composable
private fun DoneStep(viewModel: FamilyViewModel, done: PairingStep.Done, onOpenLocationShare: () -> Unit) {
    val context = LocalContext.current
    val sharingOn by viewModel.locationShareEnabled.collectAsState()
    var refreshTick by remember { mutableIntStateOf(0) }
    OnResumeEffect { refreshTick++ }
    val backgroundLocation = remember(refreshTick) { LocationFetcher.hasBackgroundLocationPermission(context) }

    StepLayout(
        actions = {
            Button(onClick = { viewModel.done() }) { Text(stringResource(R.string.family_done_button)) }
        }
    ) {
        IconTile(icon = Icons.Filled.CheckCircle, tone = TileTone.Success, size = 56.dp)
        StepTitle(stringResource(R.string.family_done_title, done.peerName))
        StepBody(stringResource(R.string.family_done_body, done.peerName))
        if (!done.confirmed) {
            Text(stringResource(R.string.family_done_unconfirmed, done.peerName), style = MaterialTheme.typography.bodyMedium)
        }
        if (done.relayUnreachable) {
            Text(
                stringResource(R.string.family_done_relay_unreachable, done.peerName),
                style = MaterialTheme.typography.bodyMedium,
                color = MaterialTheme.colorScheme.error
            )
        }
        if (!sharingOn || !backgroundLocation) {
            val problems = buildList {
                if (!sharingOn) add(stringResource(R.string.family_warn_sharing_off))
                if (!backgroundLocation) add(stringResource(R.string.family_warn_background_location))
            }
            CalloutCard(
                tone = CardTone.Tertiary,
                icon = Icons.Filled.LocationOff,
                title = null,
                body = problems.joinToString("\n\n")
            ) {
                TextButton(onClick = {
                    viewModel.done()
                    onOpenLocationShare()
                }) { Text(stringResource(R.string.family_finish_location_setup)) }
            }
        }
    }
}

// ---------------------------------------------------------------------------------------------
// Shared pieces
// ---------------------------------------------------------------------------------------------

@Composable
internal fun PeerFields(
    name: String,
    number: String,
    onName: (String) -> Unit,
    onNumber: (String) -> Unit,
    onPicked: (String?, String) -> Unit
) {
    val context = LocalContext.current
    var pickError by remember { mutableStateOf<Int?>(null) }
    val picker = rememberLauncherForActivityResult(ActivityResultContracts.StartActivityForResult()) { result ->
        val uri = result.data?.data ?: return@rememberLauncherForActivityResult
        val (pickedName, pickedNumber) = resolvePickedPhone(context, uri)
        if (pickedNumber.isNullOrBlank()) {
            pickError = R.string.location_share_no_number
        } else {
            pickError = null
            onPicked(pickedName, pickedNumber)
        }
    }
    OutlinedTextField(
        value = name,
        onValueChange = { onName(it.take(PairingInvite.MAX_NAME_LENGTH)) },
        singleLine = true,
        label = { Text(stringResource(R.string.family_peer_name_label)) },
        modifier = Modifier.fillMaxWidth()
    )
    OutlinedTextField(
        value = number,
        onValueChange = onNumber,
        singleLine = true,
        label = { Text(stringResource(R.string.family_peer_number_label)) },
        supportingText = { Text(stringResource(R.string.family_peer_number_help)) },
        keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Phone),
        modifier = Modifier.fillMaxWidth()
    )
    BlockButton(
        text = stringResource(R.string.family_pick_contact),
        icon = Icons.Filled.ContactPhone,
        tonal = true,
        onClick = {
            val pick = Intent(Intent.ACTION_PICK).setType(ContactsContract.CommonDataKinds.Phone.CONTENT_TYPE)
            try {
                picker.launch(pick)
            } catch (e: ActivityNotFoundException) {
                pickError = R.string.location_share_no_contacts_app
            }
        }
    )
    ErrorText(pickError)
}

@Composable
private fun SenderNameField(viewModel: FamilyViewModel, helpRes: Int) {
    val stored by viewModel.senderName.collectAsState()
    var field by rememberSaveable { mutableStateOf<String?>(null) }
    OutlinedTextField(
        value = field ?: stored,
        onValueChange = {
            val trimmed = it.take(SettingsRepository.MAX_SENDER_NAME_LENGTH)
            field = trimmed
            viewModel.setSenderName(trimmed)
        },
        singleLine = true,
        label = { Text(stringResource(R.string.family_my_name_label)) },
        supportingText = { Text(stringResource(helpRes)) },
        modifier = Modifier.fillMaxWidth()
    )
}

@Composable
internal fun ErrorText(res: Int?) {
    if (res != null) {
        Text(
            stringResource(res),
            style = MaterialTheme.typography.bodyMedium,
            color = MaterialTheme.colorScheme.error,
            modifier = Modifier.semantics { liveRegion = LiveRegionMode.Assertive }
        )
    }
}

private fun hostOf(server: String): String = runCatching { URI(server).host }.getOrNull() ?: server

/** Android 13+: ask in-app if not granted yet, otherwise open the app's notification settings. */
private fun requestNotifications(context: Context, requestPermission: (String) -> Unit) {
    val missing = Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU &&
        ContextCompat.checkSelfPermission(context, Manifest.permission.POST_NOTIFICATIONS) != PackageManager.PERMISSION_GRANTED
    if (missing) {
        requestPermission(Manifest.permission.POST_NOTIFICATIONS)
    } else {
        runCatching {
            context.startActivity(
                Intent(Settings.ACTION_APP_NOTIFICATION_SETTINGS)
                    .putExtra(Settings.EXTRA_APP_PACKAGE, context.packageName)
                    .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
            )
        }
    }
}
