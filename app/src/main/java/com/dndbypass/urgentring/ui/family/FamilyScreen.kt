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
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.selection.toggleable
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.ArrowBack
import androidx.compose.material.icons.filled.FamilyRestroom
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.Card
import androidx.compose.material3.CardDefaults
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Switch
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.TopAppBar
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
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.LiveRegionMode
import androidx.compose.ui.semantics.Role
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
import com.dndbypass.urgentring.locationshare.channel.ChannelSetCodec
import com.dndbypass.urgentring.locationshare.channel.LocationChannelType
import com.dndbypass.urgentring.locationshare.family.PairingInvite
import com.dndbypass.urgentring.ui.common.OnResumeEffect
import com.dndbypass.urgentring.ui.locationshare.LocationDisclosureDialog
import com.dndbypass.urgentring.ui.locationshare.resolvePickedPhone
import com.journeyapps.barcodescanner.ScanContract
import com.journeyapps.barcodescanner.ScanOptions
import java.net.URI

/**
 * Family push: pair with a family member's Urgent Ring by QR code. After a missed call from
 * them, this phone sends them its location automatically (encrypted, via the ntfy relay), and
 * this phone shows their location when they miss its call.
 */
@Composable
fun FamilyScreen(
    onBack: () -> Unit,
    onOpenLocationShare: () -> Unit,
    viewModel: FamilyViewModel = viewModel()
) {
    val step by viewModel.step.collectAsState()
    val error by viewModel.error.collectAsState()

    BackHandler(enabled = step != PairingStep.Idle) { viewModel.cancel() }

    Scaffold(
        topBar = {
            TopAppBar(
                title = { Text(stringResource(R.string.family_title)) },
                navigationIcon = {
                    IconButton(onClick = { if (step == PairingStep.Idle) onBack() else viewModel.cancel() }) {
                        Icon(Icons.AutoMirrored.Filled.ArrowBack, contentDescription = stringResource(R.string.family_back))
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
            when (val current = step) {
                PairingStep.Idle -> PairingList(viewModel, onOpenLocationShare)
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

// ---------------------------------------------------------------------------------------------
// List of pairings (the screen's normal state)
// ---------------------------------------------------------------------------------------------

@Composable
private fun PairingList(viewModel: FamilyViewModel, onOpenLocationShare: () -> Unit) {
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

    Card(
        modifier = Modifier.fillMaxWidth(),
        colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.primaryContainer)
    ) {
        Column(modifier = Modifier.padding(16.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
            Row(verticalAlignment = Alignment.CenterVertically) {
                Icon(Icons.Filled.FamilyRestroom, contentDescription = null)
                Text(
                    stringResource(R.string.family_intro_title),
                    style = MaterialTheme.typography.titleMedium,
                    modifier = Modifier.padding(start = 12.dp)
                )
            }
            Text(stringResource(R.string.family_intro), style = MaterialTheme.typography.bodyMedium)
        }
    }

    if (pairings.isNotEmpty()) {
        val problems = buildList {
            if (!sharingOn) add(R.string.family_warn_sharing_off)
            if (!backgroundLocation) add(R.string.family_warn_background_location)
        }
        if (problems.isNotEmpty()) {
            WarningCard {
                problems.forEach { Text(stringResource(it), style = MaterialTheme.typography.bodyMedium) }
                TextButton(onClick = onOpenLocationShare) { Text(stringResource(R.string.family_finish_location_setup)) }
            }
        }
        if (!notificationsOk) {
            WarningCard {
                Text(stringResource(R.string.family_warn_notifications), style = MaterialTheme.typography.bodyMedium)
                TextButton(onClick = { requestNotifications(context) { notificationLauncher.launch(it) } }) {
                    Text(stringResource(R.string.family_action_allow))
                }
            }
        }
        Text(
            stringResource(if (listening) R.string.family_status_listening else R.string.family_status_polling),
            style = MaterialTheme.typography.bodySmall,
            color = MaterialTheme.colorScheme.onSurfaceVariant
        )
    }

    SectionTitle(stringResource(R.string.family_paired_section))
    if (pairings.isEmpty()) {
        Text(stringResource(R.string.family_none_paired), style = MaterialTheme.typography.bodyMedium)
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

    Button(onClick = { viewModel.begin(PairingRole.SHOW) }, modifier = Modifier.fillMaxWidth()) {
        Text(stringResource(R.string.family_show_code))
    }
    OutlinedButton(onClick = { viewModel.begin(PairingRole.SCAN) }, modifier = Modifier.fillMaxWidth()) {
        Text(stringResource(R.string.family_scan_code))
    }
    Text(stringResource(R.string.family_how_to_pair), style = MaterialTheme.typography.bodySmall)

    ServerSection(viewModel)

    unpairTarget?.let { target ->
        AlertDialog(
            onDismissRequest = { unpairTarget = null },
            title = { Text(stringResource(R.string.family_unpair_title, target.peerName)) },
            text = { Text(stringResource(R.string.family_unpair_body, target.peerName)) },
            confirmButton = {
                Button(onClick = {
                    viewModel.unpair(target)
                    unpairTarget = null
                }) { Text(stringResource(R.string.family_unpair_confirm)) }
            },
            dismissButton = { TextButton(onClick = { unpairTarget = null }) { Text(stringResource(R.string.family_cancel)) } }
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
    Card(modifier = Modifier.fillMaxWidth()) {
        Column(modifier = Modifier.padding(16.dp), verticalArrangement = Arrangement.spacedBy(4.dp)) {
            Text(pairing.peerName, style = MaterialTheme.typography.titleMedium)
            Text(pairing.peerNormalizedNumber, style = MaterialTheme.typography.bodyMedium)
            Text(
                stringResource(R.string.family_via_server, hostOf(pairing.server)),
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant
            )
            if (!pairing.confirmed) {
                Text(
                    stringResource(R.string.family_not_confirmed),
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.error
                )
            }
            HorizontalDivider(modifier = Modifier.padding(vertical = 4.dp))
            SwitchRow(
                title = stringResource(R.string.family_send_switch),
                subtitle = stringResource(R.string.family_send_switch_desc, pairing.peerName),
                checked = sending,
                onChange = onSend
            )
            SwitchRow(
                title = stringResource(R.string.family_receive_switch),
                subtitle = stringResource(R.string.family_receive_switch_desc, pairing.peerName),
                checked = pairing.receiveEnabled,
                onChange = onReceive
            )
            TextButton(onClick = onUnpair) { Text(stringResource(R.string.family_unpair)) }
        }
    }
}

@Composable
private fun ServerSection(viewModel: FamilyViewModel) {
    val server by viewModel.server.collectAsState()
    var field by rememberSaveable { mutableStateOf<String?>(null) }
    var invalid by remember { mutableStateOf(false) }
    SectionTitle(stringResource(R.string.family_server_section))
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

    Text(stringResource(R.string.family_consent_title), style = MaterialTheme.typography.headlineSmall)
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

    Button(
        onClick = { if (disclosureAccepted) viewModel.consentGiven(role) else showDisclosure = true },
        modifier = Modifier.fillMaxWidth()
    ) { Text(stringResource(R.string.family_consent_agree)) }
    TextButton(onClick = { viewModel.cancel() }, modifier = Modifier.fillMaxWidth()) {
        Text(stringResource(R.string.family_cancel))
    }
}

// ---------------------------------------------------------------------------------------------
// Showing phone
// ---------------------------------------------------------------------------------------------

@Composable
private fun EnterPeerStep(viewModel: FamilyViewModel, error: Int?) {
    var name by rememberSaveable { mutableStateOf("") }
    var number by rememberSaveable { mutableStateOf("") }
    Text(stringResource(R.string.family_enter_peer_title), style = MaterialTheme.typography.headlineSmall)
    Text(stringResource(R.string.family_enter_peer_body), style = MaterialTheme.typography.bodyMedium)
    PeerFields(name, number, onName = { name = it }, onNumber = { number = it }, onPicked = { n, num ->
        if (!n.isNullOrBlank()) name = n
        number = num
    })
    SenderNameField(viewModel, R.string.family_my_name_help_show)
    ErrorText(error)
    Button(onClick = { viewModel.showCode(name, number) }, modifier = Modifier.fillMaxWidth()) {
        Text(stringResource(R.string.family_show_code_button))
    }
    TextButton(onClick = { viewModel.cancel() }, modifier = Modifier.fillMaxWidth()) {
        Text(stringResource(R.string.family_cancel))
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

    Text(stringResource(R.string.family_showing_title, showing.peerName), style = MaterialTheme.typography.headlineSmall)
    Text(stringResource(R.string.family_showing_body, showing.peerName), style = MaterialTheme.typography.bodyMedium)
    Column(modifier = Modifier.fillMaxWidth(), horizontalAlignment = Alignment.CenterHorizontally) {
        QrCode(
            text = code,
            contentDescription = stringResource(R.string.family_qr_description, showing.peerName),
            modifier = Modifier.widthIn(max = 300.dp).fillMaxWidth()
        )
    }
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
    TextButton(onClick = { viewModel.finishWithoutConfirmation() }, modifier = Modifier.fillMaxWidth()) {
        Text(stringResource(R.string.family_finish_manually, showing.peerName))
    }
    TextButton(onClick = { viewModel.cancel() }, modifier = Modifier.fillMaxWidth()) {
        Text(stringResource(R.string.family_cancel))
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

    Text(stringResource(R.string.family_scan_title), style = MaterialTheme.typography.headlineSmall)
    Text(stringResource(R.string.family_scan_body), style = MaterialTheme.typography.bodyMedium)
    Button(onClick = { launchScanner() }, modifier = Modifier.fillMaxWidth()) {
        Text(stringResource(R.string.family_scan_open_camera))
    }
    ErrorText(error)
    TextButton(onClick = { viewModel.cancel() }, modifier = Modifier.fillMaxWidth()) {
        Text(stringResource(R.string.family_cancel))
    }
}

@Composable
private fun ConfirmScannedStep(viewModel: FamilyViewModel, invite: PairingInvite, error: Int?) {
    var name by rememberSaveable(invite.topic) { mutableStateOf(invite.name) }
    var number by rememberSaveable(invite.topic) { mutableStateOf("") }
    val shownName = invite.name.ifBlank { stringResource(R.string.family_unnamed_peer) }
    Text(stringResource(R.string.family_confirm_title, shownName), style = MaterialTheme.typography.headlineSmall)
    Text(stringResource(R.string.family_confirm_body), style = MaterialTheme.typography.bodyMedium)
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
    Button(onClick = { viewModel.confirmScanned(name, number) }, modifier = Modifier.fillMaxWidth()) {
        Text(stringResource(R.string.family_pair_button))
    }
    TextButton(onClick = { viewModel.cancel() }, modifier = Modifier.fillMaxWidth()) {
        Text(stringResource(R.string.family_cancel))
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

    Text(stringResource(R.string.family_done_title, done.peerName), style = MaterialTheme.typography.headlineSmall)
    Text(stringResource(R.string.family_done_body, done.peerName), style = MaterialTheme.typography.bodyMedium)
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
        WarningCard {
            if (!sharingOn) {
                Text(stringResource(R.string.family_warn_sharing_off), style = MaterialTheme.typography.bodyMedium)
            }
            if (!backgroundLocation) {
                Text(stringResource(R.string.family_warn_background_location), style = MaterialTheme.typography.bodyMedium)
            }
            TextButton(onClick = {
                viewModel.done()
                onOpenLocationShare()
            }) { Text(stringResource(R.string.family_finish_location_setup)) }
        }
    }
    Button(onClick = { viewModel.done() }, modifier = Modifier.fillMaxWidth()) {
        Text(stringResource(R.string.family_done_button))
    }
}

// ---------------------------------------------------------------------------------------------
// Shared pieces
// ---------------------------------------------------------------------------------------------

@Composable
private fun PeerFields(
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
    OutlinedButton(
        onClick = {
            val pick = Intent(Intent.ACTION_PICK).setType(ContactsContract.CommonDataKinds.Phone.CONTENT_TYPE)
            try {
                picker.launch(pick)
            } catch (e: ActivityNotFoundException) {
                pickError = R.string.location_share_no_contacts_app
            }
        },
        modifier = Modifier.fillMaxWidth()
    ) { Text(stringResource(R.string.family_pick_contact)) }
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
private fun SwitchRow(title: String, subtitle: String, checked: Boolean, onChange: (Boolean) -> Unit) {
    Row(
        modifier = Modifier
            .fillMaxWidth()
            .toggleable(value = checked, role = Role.Switch, onValueChange = onChange)
            .padding(vertical = 4.dp),
        verticalAlignment = Alignment.CenterVertically
    ) {
        Column(modifier = Modifier.weight(1f).padding(end = 8.dp)) {
            Text(title, style = MaterialTheme.typography.bodyLarge)
            Text(subtitle, style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
        }
        Switch(checked = checked, onCheckedChange = null)
    }
}

@Composable
private fun WarningCard(content: @Composable () -> Unit) {
    Card(
        modifier = Modifier.fillMaxWidth(),
        colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.errorContainer)
    ) {
        Column(modifier = Modifier.padding(16.dp), verticalArrangement = Arrangement.spacedBy(4.dp)) { content() }
    }
}

@Composable
private fun SectionTitle(text: String) {
    Text(text, style = MaterialTheme.typography.labelLarge, color = MaterialTheme.colorScheme.primary)
}

@Composable
private fun ErrorText(res: Int?) {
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
