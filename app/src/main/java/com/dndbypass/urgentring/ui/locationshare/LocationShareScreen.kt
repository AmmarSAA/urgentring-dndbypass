@file:OptIn(androidx.compose.material3.ExperimentalMaterial3Api::class)

package com.dndbypass.urgentring.ui.locationshare

import android.Manifest
import android.content.ActivityNotFoundException
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.net.Uri
import android.os.Build
import android.provider.ContactsContract
import android.provider.Settings
import android.text.format.DateUtils
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.selection.toggleable
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.ArrowBack
import androidx.compose.material.icons.filled.Delete
import androidx.compose.material3.Button
import androidx.compose.material3.Card
import androidx.compose.material3.CardDefaults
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
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.unit.dp
import androidx.core.content.ContextCompat
import androidx.lifecycle.viewmodel.compose.viewModel
import com.dndbypass.urgentring.data.LocationShareContact
import com.dndbypass.urgentring.locationshare.LocationFetcher
import com.dndbypass.urgentring.locationshare.LocationShareManager
import com.dndbypass.urgentring.permissions.PermissionsHelper
import com.dndbypass.urgentring.ui.common.OnResumeEffect

/** What to do once the location disclosure has been accepted. */
private enum class PendingLocationStep { ENABLE, FOREGROUND, BACKGROUND }

/** Current state of everything the feature depends on, re-read after each permission/settings result. */
private data class LocationShareChecks(
    val location: Boolean,
    val preciseLocation: Boolean,
    val backgroundLocation: Boolean,
    val phoneState: Boolean,
    val notifications: Boolean,
    val callScreeningRole: Boolean,
    val contacts: Boolean
)

private class Requirement(val text: String, val actionLabel: String, val action: () -> Unit)

@Composable
fun LocationShareScreen(onBack: () -> Unit, viewModel: LocationShareViewModel = viewModel()) {
    val context = LocalContext.current
    val enabled by viewModel.enabled.collectAsState()
    val smsEnabled by viewModel.smsEnabled.collectAsState()
    val whatsAppEnabled by viewModel.whatsAppEnabled.collectAsState()
    val disclosureAccepted by viewModel.disclosureAccepted.collectAsState()
    val contacts by viewModel.contacts.collectAsState()
    var refreshTick by remember { mutableIntStateOf(0) }
    var manualNumber by remember { mutableStateOf("") }
    var numberError by remember { mutableStateOf(false) }
    var pickerMessage by remember { mutableStateOf<String?>(null) }
    var showDisclosure by remember { mutableStateOf(false) }
    var pendingStep by remember { mutableStateOf<PendingLocationStep?>(null) }
    var enableWhenLocationGranted by remember { mutableStateOf(false) }
    var notificationsAsked by remember { mutableStateOf(false) }

    fun granted(permission: String) =
        ContextCompat.checkSelfPermission(context, permission) == PackageManager.PERMISSION_GRANTED

    fun readChecks() = LocationShareChecks(
        location = LocationFetcher.hasLocationPermission(context),
        preciseLocation = LocationFetcher.hasPreciseLocationPermission(context),
        backgroundLocation = LocationFetcher.hasBackgroundLocationPermission(context),
        phoneState = granted(Manifest.permission.READ_PHONE_STATE),
        notifications = LocationShareManager.promptsAllowed(context),
        callScreeningRole = PermissionsHelper.isCallScreeningRoleHeld(context),
        contacts = granted(Manifest.permission.READ_CONTACTS)
    )

    // Everything that must be in place before the master switch may turn on.
    fun hardRequirementsMet(disclosureOk: Boolean): Boolean {
        val now = readChecks()
        return disclosureOk && now.location && now.phoneState && now.notifications && now.callScreeningRole &&
            (smsEnabled || whatsAppEnabled)
    }

    val foregroundLocationLauncher =
        rememberLauncherForActivityResult(ActivityResultContracts.RequestMultiplePermissions()) {
            refreshTick++
            if (enableWhenLocationGranted) {
                enableWhenLocationGranted = false
                if (hardRequirementsMet(disclosureOk = true)) viewModel.setEnabled(true)
            }
        }
    // Background location is always its own, later step (Android requires foreground first).
    val backgroundLocationLauncher =
        rememberLauncherForActivityResult(ActivityResultContracts.RequestPermission()) { refreshTick++ }
    val permissionLauncher = rememberLauncherForActivityResult(ActivityResultContracts.RequestPermission()) { refreshTick++ }
    val settingsLauncher = rememberLauncherForActivityResult(ActivityResultContracts.StartActivityForResult()) { refreshTick++ }

    fun launchSettings(intent: Intent) {
        try {
            settingsLauncher.launch(intent)
        } catch (e: ActivityNotFoundException) {
            try {
                settingsLauncher.launch(PermissionsHelper.appInfoIntent(context))
            } catch (e2: ActivityNotFoundException) {
                pickerMessage = "Couldn't open settings on this phone"
            }
        }
    }

    fun requestForegroundLocation() {
        foregroundLocationLauncher.launch(
            arrayOf(Manifest.permission.ACCESS_FINE_LOCATION, Manifest.permission.ACCESS_COARSE_LOCATION)
        )
    }

    fun runStep(step: PendingLocationStep) {
        when (step) {
            PendingLocationStep.ENABLE -> when {
                hardRequirementsMet(disclosureOk = true) -> viewModel.setEnabled(true)
                !LocationFetcher.hasLocationPermission(context) -> {
                    enableWhenLocationGranted = true
                    requestForegroundLocation()
                }
                // Otherwise the "To turn this on" card below lists what's still missing.
                else -> Unit
            }
            PendingLocationStep.FOREGROUND -> requestForegroundLocation()
            PendingLocationStep.BACKGROUND -> if (LocationFetcher.hasLocationPermission(context)) {
                backgroundLocationLauncher.launch(Manifest.permission.ACCESS_BACKGROUND_LOCATION)
            }
        }
    }

    // The prominent disclosure always comes before any location permission request and before
    // the switch is first turned on.
    fun withDisclosure(step: PendingLocationStep) {
        if (disclosureAccepted) {
            runStep(step)
        } else {
            pendingStep = step
            showDisclosure = true
        }
    }

    val phonePicker = rememberLauncherForActivityResult(ActivityResultContracts.StartActivityForResult()) { result ->
        val uri = result.data?.data ?: return@rememberLauncherForActivityResult
        val (name, number) = resolvePickedPhone(context, uri)
        pickerMessage = if (number.isNullOrBlank()) {
            "That contact has no phone number"
        } else if (!viewModel.addContact(name, number)) {
            "That number can't be used"
        } else {
            null
        }
    }

    if (showDisclosure) {
        LocationDisclosureDialog(
            onContinue = {
                showDisclosure = false
                val step = pendingStep
                pendingStep = null
                if (step == PendingLocationStep.ENABLE && hardRequirementsMet(disclosureOk = true)) {
                    viewModel.acceptDisclosure(thenEnable = true)
                } else {
                    viewModel.acceptDisclosure()
                    if (step != null) runStep(step)
                }
            },
            onDecline = {
                showDisclosure = false
                pendingStep = null
            }
        )
    }

    // Also re-read on every resume: the user may change permissions, notifications or the call
    // screening app in system settings and come back with Back.
    OnResumeEffect { refreshTick++ }
    val checks = remember(refreshTick) { readChecks() }
    val missing = buildList {
        if (!disclosureAccepted) {
            add(Requirement("Accept the location disclosure", "Review") { withDisclosure(PendingLocationStep.FOREGROUND) })
        }
        if (!checks.location) {
            add(Requirement("Allow location", "Allow") { withDisclosure(PendingLocationStep.FOREGROUND) })
        }
        if (!checks.phoneState) {
            add(Requirement("Allow detecting missed calls", "Allow") {
                permissionLauncher.launch(Manifest.permission.READ_PHONE_STATE)
            })
        }
        if (!checks.notifications) {
            add(Requirement("Allow notifications (the prompt is a notification)", "Allow") {
                requestNotifications(
                    context,
                    notificationsAsked,
                    markAsked = { notificationsAsked = true },
                    requestPermission = { permissionLauncher.launch(it) },
                    openSettings = { launchSettings(it) }
                )
            })
        }
        if (!checks.contacts) {
            // Without it Android doesn't let the app screen calls from saved contacts, so callers
            // picked from contacts would never get a prompt.
            add(Requirement("Allow contacts access (needed for callers saved in your contacts)", "Allow") {
                permissionLauncher.launch(Manifest.permission.READ_CONTACTS)
            })
        }
        if (!checks.callScreeningRole) {
            add(Requirement("Set Urgent Ring as your call screening app", "Set") {
                runCatching { PermissionsHelper.requestCallScreeningRoleIntent(context) }.getOrNull()
                    ?.let { launchSettings(it) }
            })
        }
        if (!smsEnabled && !whatsAppEnabled) {
            add(Requirement("Choose SMS or WhatsApp under \"How to send\"", "") {})
        }
    }
    val ready = missing.isEmpty()

    Scaffold(
        topBar = {
            TopAppBar(
                title = { Text("Location sharing") },
                navigationIcon = {
                    IconButton(onClick = onBack) { Icon(Icons.AutoMirrored.Filled.ArrowBack, contentDescription = "Back") }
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
            Card(
                modifier = Modifier.fillMaxWidth(),
                colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.primaryContainer)
            ) {
                Column(modifier = Modifier.padding(16.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                    Row(
                        modifier = Modifier
                            .fillMaxWidth()
                            .toggleable(
                                value = enabled,
                                role = Role.Switch,
                                onValueChange = { on ->
                                    if (on) withDisclosure(PendingLocationStep.ENABLE) else viewModel.setEnabled(false)
                                }
                            ),
                        verticalAlignment = Alignment.CenterVertically
                    ) {
                        Column(modifier = Modifier.weight(1f)) {
                            Text("Offer to share my location after missed calls", style = MaterialTheme.typography.titleMedium)
                            Text(
                                when {
                                    enabled && ready -> "On — you'll get a tap-to-send prompt"
                                    enabled -> "On, but not ready — see below"
                                    else -> "Off"
                                },
                                style = MaterialTheme.typography.bodyMedium
                            )
                        }
                        Switch(checked = enabled, onCheckedChange = null)
                    }
                    Text(
                        "When you miss a call from someone listed below, Urgent Ring shows a notification. " +
                            "Tap it to open your messaging app (SMS or WhatsApp) with your current location " +
                            "filled in as a map link. Nothing is sent until you press Send yourself. You get " +
                            "at most one prompt per caller every 15 minutes. Declining a call from your phone's " +
                            "call screen counts as missing it.",
                        style = MaterialTheme.typography.bodyMedium
                    )
                    Text(
                        "Caller ID can be faked, so only add people you trust.",
                        style = MaterialTheme.typography.bodyMedium,
                        color = MaterialTheme.colorScheme.error
                    )
                }
            }

            if (!ready || (enabled && contacts.isEmpty())) {
                Card(
                    modifier = Modifier.fillMaxWidth(),
                    colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.errorContainer)
                ) {
                    Column(modifier = Modifier.padding(16.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                        Text(
                            if (enabled) "Not ready yet" else "To turn this on",
                            style = MaterialTheme.typography.titleMedium
                        )
                        missing.forEach { requirement ->
                            Row(modifier = Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
                                Text("• " + requirement.text, modifier = Modifier.weight(1f), style = MaterialTheme.typography.bodyMedium)
                                if (requirement.actionLabel.isNotEmpty()) {
                                    TextButton(onClick = requirement.action) { Text(requirement.actionLabel) }
                                }
                            }
                        }
                        if (contacts.isEmpty()) {
                            Text(
                                "• Add at least one caller below (nobody gets a prompt until you do)",
                                style = MaterialTheme.typography.bodyMedium
                            )
                        }
                    }
                }
            }

            SectionTitle("How to send")
            ToggleRow("Text message (SMS)", smsEnabled, viewModel::setSmsEnabled)
            ToggleRow("WhatsApp", whatsAppEnabled, viewModel::setWhatsAppEnabled)

            SectionTitle("Permissions")
            PermissionRow(
                title = "Location",
                description = "Needed to find where you are when you tap the prompt. Approximate location works too.",
                status = when {
                    checks.preciseLocation -> "Granted (precise)"
                    checks.location -> "Granted (approximate)"
                    else -> "Not granted"
                },
                buttonLabel = when {
                    checks.preciseLocation -> null
                    checks.location -> "Use precise"
                    else -> "Grant"
                },
                onClick = { withDisclosure(PendingLocationStep.FOREGROUND) }
            )
            PermissionRow(
                title = "Location, all the time (optional)",
                description = "Lets Urgent Ring look up your location as soon as a call is missed, even when " +
                    "the app is closed or not in use, so the message is ready when you tap. Without it, your " +
                    "location is found when you tap the prompt. Choose \"Allow all the time\". Grant Location first.",
                status = if (checks.backgroundLocation) "Granted" else "Not granted",
                buttonLabel = if (checks.backgroundLocation) null else "Grant",
                enabled = checks.location,
                onClick = { withDisclosure(PendingLocationStep.BACKGROUND) }
            )
            PermissionRow(
                title = "Notifications",
                description = "Needed to show the \"tap to send your location\" prompt after a missed call.",
                status = if (checks.notifications) "Allowed" else "Blocked",
                buttonLabel = if (checks.notifications) null else "Allow",
                onClick = {
                    requestNotifications(
                        context,
                        notificationsAsked,
                        markAsked = { notificationsAsked = true },
                        requestPermission = { permissionLauncher.launch(it) },
                        openSettings = { launchSettings(it) }
                    )
                }
            )
            PermissionRow(
                title = "Detect missed calls",
                description = "Lets Urgent Ring tell a missed call from an answered one.",
                status = if (checks.phoneState) "Granted" else "Not granted",
                buttonLabel = if (checks.phoneState) null else "Grant",
                onClick = { permissionLauncher.launch(Manifest.permission.READ_PHONE_STATE) }
            )
            if (disclosureAccepted) {
                Column(verticalArrangement = Arrangement.spacedBy(4.dp)) {
                    Text(
                        "You agreed to the location disclosure. Withdrawing turns location sharing off; to remove " +
                            "location access completely, also turn off Location for Urgent Ring in system settings.",
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant
                    )
                    TextButton(onClick = { viewModel.withdrawDisclosure() }) { Text("Withdraw location consent") }
                }
            }

            SectionTitle("Selected callers")
            if (contacts.isEmpty()) {
                Text(
                    "No one yet. Nobody is offered your location until you add them here.",
                    style = MaterialTheme.typography.bodyMedium
                )
            }
            contacts.forEach { contact ->
                ContactRow(contact = contact, onRemove = { viewModel.remove(contact) })
            }

            OutlinedButton(
                onClick = {
                    // Picking a phone number row lets the user choose which of the contact's numbers
                    // to use, and grants temporary read access to just that row (no contacts permission).
                    val pick = Intent(Intent.ACTION_PICK).setType(ContactsContract.CommonDataKinds.Phone.CONTENT_TYPE)
                    try {
                        phonePicker.launch(pick)
                    } catch (e: ActivityNotFoundException) {
                        pickerMessage = "No contacts app found — type the number below instead"
                    }
                },
                modifier = Modifier.fillMaxWidth()
            ) { Text("Add from contacts") }
            pickerMessage?.let {
                Text(it, style = MaterialTheme.typography.bodyMedium, color = MaterialTheme.colorScheme.error)
            }

            OutlinedTextField(
                value = manualNumber,
                onValueChange = {
                    manualNumber = it
                    numberError = false
                },
                label = { Text("Or type a phone number") },
                isError = numberError,
                supportingText = if (numberError) ({ Text("Enter a valid phone number") }) else null,
                modifier = Modifier.fillMaxWidth()
            )
            Button(
                onClick = {
                    if (viewModel.addContact(null, manualNumber)) manualNumber = "" else numberError = true
                },
                enabled = manualNumber.isNotBlank(),
                modifier = Modifier.fillMaxWidth()
            ) { Text("Add number") }
        }
    }
}

/** Android 13+: ask once in-app; after that (or on older versions) open the app's notification settings. */
private fun requestNotifications(
    context: Context,
    alreadyAsked: Boolean,
    markAsked: () -> Unit,
    requestPermission: (String) -> Unit,
    openSettings: (Intent) -> Unit
) {
    val permissionMissing = Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU &&
        ContextCompat.checkSelfPermission(context, Manifest.permission.POST_NOTIFICATIONS) != PackageManager.PERMISSION_GRANTED
    if (permissionMissing && !alreadyAsked) {
        markAsked()
        requestPermission(Manifest.permission.POST_NOTIFICATIONS)
    } else {
        openSettings(
            Intent(Settings.ACTION_APP_NOTIFICATION_SETTINGS).putExtra(Settings.EXTRA_APP_PACKAGE, context.packageName)
        )
    }
}

/** Reads the name and number of a row picked with Phone.CONTENT_TYPE. */
private fun resolvePickedPhone(context: Context, uri: Uri): Pair<String?, String?> = try {
    context.contentResolver.query(
        uri,
        arrayOf(ContactsContract.CommonDataKinds.Phone.DISPLAY_NAME, ContactsContract.CommonDataKinds.Phone.NUMBER),
        null,
        null,
        null
    )?.use { cursor ->
        if (!cursor.moveToFirst()) {
            null to null
        } else {
            val nameIndex = cursor.getColumnIndex(ContactsContract.CommonDataKinds.Phone.DISPLAY_NAME)
            val numberIndex = cursor.getColumnIndex(ContactsContract.CommonDataKinds.Phone.NUMBER)
            (if (nameIndex >= 0) cursor.getString(nameIndex) else null) to
                (if (numberIndex >= 0) cursor.getString(numberIndex) else null)
        }
    } ?: (null to null)
} catch (e: Exception) {
    // SecurityException if the picker didn't grant access, or a provider failure.
    null to null
}

@Composable
private fun SectionTitle(text: String) {
    Text(text, style = MaterialTheme.typography.labelLarge, color = MaterialTheme.colorScheme.primary)
}

@Composable
private fun ToggleRow(label: String, checked: Boolean, onChange: (Boolean) -> Unit) {
    // The whole row is one accessible switch, so TalkBack reads the label with its state.
    Row(
        modifier = Modifier
            .fillMaxWidth()
            .toggleable(value = checked, role = Role.Switch, onValueChange = onChange),
        verticalAlignment = Alignment.CenterVertically
    ) {
        Text(label, modifier = Modifier.weight(1f), style = MaterialTheme.typography.bodyLarge)
        Switch(checked = checked, onCheckedChange = null)
    }
}

@Composable
private fun PermissionRow(
    title: String,
    description: String,
    status: String,
    buttonLabel: String?,
    onClick: () -> Unit,
    enabled: Boolean = true
) {
    Card(modifier = Modifier.fillMaxWidth()) {
        Row(modifier = Modifier.padding(16.dp), verticalAlignment = Alignment.CenterVertically) {
            Column(modifier = Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(4.dp)) {
                Text(title, style = MaterialTheme.typography.titleMedium)
                Text(description, style = MaterialTheme.typography.bodyMedium)
                Text(status, style = MaterialTheme.typography.labelLarge)
            }
            if (buttonLabel != null) {
                Button(onClick = onClick, enabled = enabled, modifier = Modifier.padding(start = 12.dp)) { Text(buttonLabel) }
            }
        }
    }
}

@Composable
private fun ContactRow(contact: LocationShareContact, onRemove: () -> Unit) {
    Card(modifier = Modifier.fillMaxWidth()) {
        Row(modifier = Modifier.padding(start = 16.dp, top = 8.dp, bottom = 8.dp, end = 4.dp), verticalAlignment = Alignment.CenterVertically) {
            Column(modifier = Modifier.weight(1f)) {
                Text(contact.displayName ?: contact.normalizedNumber, style = MaterialTheme.typography.titleMedium)
                if (contact.displayName != null) {
                    Text(contact.normalizedNumber, style = MaterialTheme.typography.bodyMedium)
                }
                Text(
                    if (contact.lastSentMillis > 0) {
                        "Last prompted " + DateUtils.getRelativeTimeSpanString(
                            contact.lastSentMillis,
                            System.currentTimeMillis(),
                            DateUtils.MINUTE_IN_MILLIS
                        )
                    } else {
                        "Not prompted yet"
                    },
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant
                )
            }
            IconButton(onClick = onRemove) {
                Icon(Icons.Filled.Delete, contentDescription = "Remove ${contact.displayName ?: contact.normalizedNumber}")
            }
        }
    }
}
