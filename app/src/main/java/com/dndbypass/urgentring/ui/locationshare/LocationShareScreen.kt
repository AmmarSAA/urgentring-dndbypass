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
import androidx.annotation.StringRes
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
import androidx.compose.material3.Checkbox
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
import androidx.compose.runtime.LaunchedEffect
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
import androidx.compose.ui.res.pluralStringResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.unit.dp
import androidx.core.content.ContextCompat
import androidx.lifecycle.viewmodel.compose.viewModel
import com.dndbypass.urgentring.R
import com.dndbypass.urgentring.data.LocationShareContact
import com.dndbypass.urgentring.data.SettingsRepository
import com.dndbypass.urgentring.locationshare.LocationFetcher
import com.dndbypass.urgentring.locationshare.LocationShareManager
import com.dndbypass.urgentring.locationshare.channel.AutoSendRateLimiter
import com.dndbypass.urgentring.locationshare.channel.ChannelAvailability
import com.dndbypass.urgentring.locationshare.channel.ChannelGates
import com.dndbypass.urgentring.locationshare.channel.ChannelSelector
import com.dndbypass.urgentring.locationshare.channel.ChannelSetCodec
import com.dndbypass.urgentring.locationshare.channel.LocationChannelRegistry
import com.dndbypass.urgentring.locationshare.channel.LocationChannelType
import com.dndbypass.urgentring.locationshare.channel.SetupReason
import com.dndbypass.urgentring.locationshare.channel.SmsLocationChannel
import com.dndbypass.urgentring.locationshare.channel.ServerSendLogic
import com.dndbypass.urgentring.backend.BackendConfig
import com.dndbypass.urgentring.backend.Tier
import com.dndbypass.urgentring.billing.MembershipLogic
import com.dndbypass.urgentring.billing.PlanCatalog
import com.dndbypass.urgentring.billing.TierRepository
import com.dndbypass.urgentring.permissions.PermissionsHelper
import com.dndbypass.urgentring.ui.common.OnResumeEffect
import com.dndbypass.urgentring.ui.plans.PlanBadge
import com.dndbypass.urgentring.ui.plans.planNameRes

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
    val contacts: Boolean,
    val sendSms: Boolean
)

private class Requirement(val text: String, val actionLabel: String, val action: () -> Unit)

@Composable
fun LocationShareScreen(
    onBack: () -> Unit,
    onOpenFamily: () -> Unit = {},
    onOpenPlans: () -> Unit = {},
    viewModel: LocationShareViewModel = viewModel()
) {
    val context = LocalContext.current
    // Read so the channel list recomposes when the plan or the Telegram link changes.
    val membership by TierRepository.get(context).state.collectAsState()
    val tier = MembershipLogic.effectiveTier(membership, System.currentTimeMillis())
    val serverConfigured = BackendConfig.get(context).isConfigured
    // Caller waiting for the server-channel consent dialog (WhatsApp / Telegram automatic).
    var serverConsent by remember { mutableStateOf<Pair<LocationShareContact, LocationChannelType>?>(null) }
    val enabled by viewModel.enabled.collectAsState()
    val smsEnabled by viewModel.smsEnabled.collectAsState()
    val whatsAppEnabled by viewModel.whatsAppEnabled.collectAsState()
    val disclosureAccepted by viewModel.disclosureAccepted.collectAsState()
    val consentAnyVersion by viewModel.consentAnyVersion.collectAsState()
    val consentOutdated by viewModel.consentOutdated.collectAsState()
    val senderName by viewModel.senderName.collectAsState()
    val contacts by viewModel.contacts.collectAsState()
    // Read here so the caller cards recompose when a pairing is added or removed.
    val familyPairings by viewModel.familyPairings.collectAsState()
    var refreshTick by remember { mutableIntStateOf(0) }
    var manualNumber by remember { mutableStateOf("") }
    var numberError by remember { mutableStateOf(false) }
    var pickerMessage by remember { mutableStateOf<String?>(null) }
    var showDisclosure by remember { mutableStateOf(false) }
    var pendingStep by remember { mutableStateOf<PendingLocationStep?>(null) }
    var enableWhenLocationGranted by remember { mutableStateOf(false) }
    var notificationsAsked by remember { mutableStateOf(false) }
    // Edited locally so typing isn't disturbed by the DataStore round trip.
    var senderNameField by rememberSaveable { mutableStateOf<String?>(null) }
    // Caller waiting for the automatic-text consent dialog / the SEND_SMS permission result.
    var autoSmsContact by remember { mutableStateOf<LocationShareContact?>(null) }
    var autoSmsAwaitingPermission by remember { mutableStateOf<LocationShareContact?>(null) }

    val msgSettingsFailed = stringResource(R.string.location_share_settings_failed)
    val msgNoNumber = stringResource(R.string.location_share_no_number)
    val msgUnusableNumber = stringResource(R.string.location_share_unusable_number)
    val msgNoContactsApp = stringResource(R.string.location_share_no_contacts_app)
    val msgSmsDenied = stringResource(R.string.auto_sms_permission_denied)
    val msgKeepOne = stringResource(R.string.location_share_keep_one)

    fun granted(permission: String) =
        ContextCompat.checkSelfPermission(context, permission) == PackageManager.PERMISSION_GRANTED

    fun readChecks() = LocationShareChecks(
        location = LocationFetcher.hasLocationPermission(context),
        preciseLocation = LocationFetcher.hasPreciseLocationPermission(context),
        backgroundLocation = LocationFetcher.hasBackgroundLocationPermission(context),
        phoneState = granted(Manifest.permission.READ_PHONE_STATE),
        notifications = LocationShareManager.promptsAllowed(context),
        callScreeningRole = PermissionsHelper.isCallScreeningRoleHeld(context),
        contacts = granted(Manifest.permission.READ_CONTACTS),
        sendSms = SmsLocationChannel.hasSendSmsPermission(context)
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
    val smsPermissionLauncher = rememberLauncherForActivityResult(ActivityResultContracts.RequestPermission()) { ok ->
        refreshTick++
        val contact = autoSmsAwaitingPermission
        autoSmsAwaitingPermission = null
        if (contact != null) {
            if (ok) {
                viewModel.setChannel(contact, LocationChannelType.AUTO_SMS, true)
                pickerMessage = null
            } else {
                pickerMessage = msgSmsDenied
            }
        }
    }

    fun launchSettings(intent: Intent) {
        try {
            settingsLauncher.launch(intent)
        } catch (e: ActivityNotFoundException) {
            try {
                settingsLauncher.launch(PermissionsHelper.appInfoIntent(context))
            } catch (e2: ActivityNotFoundException) {
                pickerMessage = msgSettingsFailed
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

    fun onChannelToggle(contact: LocationShareContact, type: LocationChannelType, on: Boolean) {
        if (on && type.automatic && !disclosureAccepted) {
            // Automatic sending needs the current disclosure (an older acceptance didn't cover it).
            pendingStep = null
            showDisclosure = true
            return
        }
        if (on && !ChannelGates.current.isAllowed(type)) {
            // Locked by the plan: show what unlocks it instead of ticking.
            onOpenPlans()
            return
        }
        if (on && type == LocationChannelType.AUTO_SMS) {
            // Explicit per-caller consent first; the SEND_SMS request (if needed) comes after it.
            autoSmsContact = contact
            return
        }
        if (on && type in SERVER_CHANNEL_TYPES) {
            // Says what goes to the server, and from which number, before it is switched on.
            serverConsent = contact to type
            return
        }
        if (!viewModel.setChannel(contact, type, on)) pickerMessage = msgKeepOne
    }

    val phonePicker = rememberLauncherForActivityResult(ActivityResultContracts.StartActivityForResult()) { result ->
        val uri = result.data?.data ?: return@rememberLauncherForActivityResult
        val (name, number) = resolvePickedPhone(context, uri)
        pickerMessage = if (number.isNullOrBlank()) {
            msgNoNumber
        } else if (!viewModel.addContact(name, number)) {
            msgUnusableNumber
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

    // Accepted an older disclosure (v0.2.0: tap-to-send only) and sharing is on: show the
    // updated one once on opening, since automatic sending is a new use of location. Tap-to-send
    // keeps working until then; automatic channels stay off.
    var outdatedConsentShown by rememberSaveable { mutableStateOf(false) }
    LaunchedEffect(enabled, consentOutdated) {
        if (enabled && consentOutdated && !outdatedConsentShown) {
            outdatedConsentShown = true
            pendingStep = null
            showDisclosure = true
        }
    }

    // Also re-read on every resume: the user may change permissions, notifications or the call
    // screening app in system settings and come back with Back.
    OnResumeEffect { refreshTick++ }
    val checks = remember(refreshTick) { readChecks() }

    autoSmsContact?.let { contact ->
        AutoSmsConsentDialog(
            callerName = contact.displayName ?: contact.normalizedNumber,
            callerNumber = contact.normalizedNumber,
            windowMinutes = AutoSendRateLimiter.PER_CALLER_WINDOW_MINUTES,
            needsPermission = !checks.sendSms,
            needsBackgroundLocation = !checks.backgroundLocation,
            onContinue = {
                autoSmsContact = null
                if (SmsLocationChannel.hasSendSmsPermission(context)) {
                    viewModel.setChannel(contact, LocationChannelType.AUTO_SMS, true)
                } else {
                    autoSmsAwaitingPermission = contact
                    smsPermissionLauncher.launch(Manifest.permission.SEND_SMS)
                }
            },
            onCancel = { autoSmsContact = null }
        )
    }

    serverConsent?.let { (contact, type) ->
        ServerChannelConsentDialog(
            callerName = contact.displayName ?: contact.normalizedNumber,
            callerNumber = contact.normalizedNumber,
            telegram = type == LocationChannelType.TELEGRAM_SERVER,
            pro = tier.includes(Tier.PRO),
            senderName = senderName.trim().ifEmpty { stringResource(R.string.location_share_sender_example_name) },
            windowMinutes = AutoSendRateLimiter.PER_CALLER_WINDOW_MINUTES,
            onContinue = {
                serverConsent = null
                if (!viewModel.setChannel(contact, type, true)) pickerMessage = msgKeepOne
            },
            onCancel = { serverConsent = null }
        )
    }

    val labelReview = stringResource(R.string.location_share_action_review)
    val labelAllow = stringResource(R.string.location_share_action_allow)
    val labelSet = stringResource(R.string.location_share_action_set)
    val reqDisclosure = stringResource(R.string.location_share_req_disclosure)
    val reqLocation = stringResource(R.string.location_share_req_location)
    val reqPhone = stringResource(R.string.location_share_req_phone_state)
    val reqNotifications = stringResource(R.string.location_share_req_notifications)
    val reqContacts = stringResource(R.string.location_share_req_contacts)
    val reqRole = stringResource(R.string.location_share_req_role)
    val reqComposer = stringResource(R.string.location_share_req_composer)
    val missing = buildList {
        if (!disclosureAccepted) {
            add(Requirement(reqDisclosure, labelReview) { withDisclosure(PendingLocationStep.FOREGROUND) })
        }
        if (!checks.location) {
            add(Requirement(reqLocation, labelAllow) { withDisclosure(PendingLocationStep.FOREGROUND) })
        }
        if (!checks.phoneState) {
            add(Requirement(reqPhone, labelAllow) {
                permissionLauncher.launch(Manifest.permission.READ_PHONE_STATE)
            })
        }
        if (!checks.notifications) {
            add(Requirement(reqNotifications, labelAllow) {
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
            add(Requirement(reqContacts, labelAllow) {
                permissionLauncher.launch(Manifest.permission.READ_CONTACTS)
            })
        }
        if (!checks.callScreeningRole) {
            add(Requirement(reqRole, labelSet) {
                runCatching { PermissionsHelper.requestCallScreeningRoleIntent(context) }.getOrNull()
                    ?.let { launchSettings(it) }
            })
        }
        if (!smsEnabled && !whatsAppEnabled) {
            add(Requirement(reqComposer, "") {})
        }
    }
    val ready = missing.isEmpty()

    Scaffold(
        topBar = {
            TopAppBar(
                title = { Text(stringResource(R.string.location_share_title)) },
                navigationIcon = {
                    IconButton(onClick = onBack) {
                        Icon(Icons.AutoMirrored.Filled.ArrowBack, contentDescription = stringResource(R.string.location_share_back))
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
                            Text(stringResource(R.string.location_share_switch_title), style = MaterialTheme.typography.titleMedium)
                            Text(
                                stringResource(
                                    when {
                                        enabled && ready -> R.string.location_share_state_on_ready
                                        enabled -> R.string.location_share_state_on_not_ready
                                        else -> R.string.location_share_state_off
                                    }
                                ),
                                style = MaterialTheme.typography.bodyMedium
                            )
                        }
                        Switch(checked = enabled, onCheckedChange = null)
                    }
                    Text(
                        stringResource(
                            if (SmsLocationChannel.availableInBuild) R.string.location_share_intro else R.string.location_share_intro_no_sms
                        ),
                        style = MaterialTheme.typography.bodyMedium
                    )
                    Text(
                        stringResource(R.string.location_share_limits, AutoSendRateLimiter.PER_CALLER_WINDOW_MINUTES, ChannelSelector.MIN_RING_MILLIS / 1000),
                        style = MaterialTheme.typography.bodyMedium
                    )
                    Text(
                        stringResource(R.string.location_share_caller_id_warning),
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
                            stringResource(
                                if (enabled) R.string.location_share_not_ready_title else R.string.location_share_to_turn_on_title
                            ),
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
                            Text(stringResource(R.string.location_share_req_add_caller), style = MaterialTheme.typography.bodyMedium)
                        }
                    }
                }
            }

            SectionTitle(stringResource(R.string.channel_family_push))
            Card(modifier = Modifier.fillMaxWidth()) {
                Column(modifier = Modifier.padding(16.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                    Text(stringResource(R.string.location_share_family_desc), style = MaterialTheme.typography.bodyMedium)
                    Text(
                        if (familyPairings.isEmpty()) {
                            stringResource(R.string.location_share_family_none)
                        } else {
                            pluralStringResource(R.plurals.location_share_family_count, familyPairings.size, familyPairings.size)
                        },
                        style = MaterialTheme.typography.labelLarge
                    )
                    OutlinedButton(onClick = onOpenFamily, modifier = Modifier.fillMaxWidth()) {
                        Text(stringResource(R.string.location_share_family_open))
                    }
                }
            }

            if (serverConfigured) {
                SectionTitle(stringResource(R.string.location_share_server_section))
                Card(modifier = Modifier.fillMaxWidth()) {
                    Column(modifier = Modifier.padding(16.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                        PlanBadge(tier)
                        Text(stringResource(R.string.location_share_server_desc), style = MaterialTheme.typography.bodyMedium)
                        OutlinedButton(onClick = onOpenPlans, modifier = Modifier.fillMaxWidth()) {
                            Text(stringResource(R.string.location_share_server_open))
                        }
                    }
                }
            }

            SectionTitle(stringResource(R.string.location_share_callers_section))
            if (contacts.isEmpty()) {
                Text(stringResource(R.string.location_share_no_callers), style = MaterialTheme.typography.bodyMedium)
            }
            val senderNameOk = ServerSendLogic.isValidSenderName(senderNameField ?: senderName)
            contacts.forEach { contact ->
                ContactCard(
                    contact = contact,
                    checks = checks,
                    availability = { type ->
                        val state = LocationChannelRegistry.availability(context, type, contact.normalizedNumber)
                        // The server needs a valid sender name: say so on the caller instead of failing later.
                        if (type in SERVER_CHANNEL_TYPES && state == ChannelAvailability.Available && !senderNameOk) {
                            ChannelAvailability.NeedsSetup(SetupReason.SENDER_NAME)
                        } else {
                            state
                        }
                    },
                    onToggle = { type, on -> onChannelToggle(contact, type, on) },
                    onRemove = { viewModel.remove(contact) }
                )
            }
            pickerMessage?.let {
                Text(it, style = MaterialTheme.typography.bodyMedium, color = MaterialTheme.colorScheme.error)
            }

            OutlinedButton(
                onClick = {
                    // Picking a phone number row lets the user choose which of the contact's numbers
                    // to use, and grants temporary read access to just that row (no contacts permission).
                    val pick = Intent(Intent.ACTION_PICK).setType(ContactsContract.CommonDataKinds.Phone.CONTENT_TYPE)
                    try {
                        phonePicker.launch(pick)
                    } catch (e: ActivityNotFoundException) {
                        pickerMessage = msgNoContactsApp
                    }
                },
                modifier = Modifier.fillMaxWidth()
            ) { Text(stringResource(R.string.location_share_add_from_contacts)) }

            OutlinedTextField(
                value = manualNumber,
                onValueChange = {
                    manualNumber = it
                    numberError = false
                },
                label = { Text(stringResource(R.string.location_share_type_number)) },
                isError = numberError,
                supportingText = if (numberError) ({ Text(stringResource(R.string.location_share_invalid_number)) }) else null,
                modifier = Modifier.fillMaxWidth()
            )
            Button(
                onClick = {
                    if (viewModel.addContact(null, manualNumber)) manualNumber = "" else numberError = true
                },
                enabled = manualNumber.isNotBlank(),
                modifier = Modifier.fillMaxWidth()
            ) { Text(stringResource(R.string.location_share_add_number)) }

            SectionTitle(stringResource(R.string.location_share_sender_section))
            val shownName = senderNameField ?: senderName
            val serverChannelsInUse = contacts.any { c -> ChannelSetCodec.decode(c.channels).any { it in SERVER_CHANNEL_TYPES } }
            OutlinedTextField(
                value = shownName,
                onValueChange = {
                    val trimmed = it.take(SettingsRepository.MAX_SENDER_NAME_LENGTH)
                    senderNameField = trimmed
                    viewModel.setSenderName(trimmed)
                },
                singleLine = true,
                label = { Text(stringResource(R.string.location_share_sender_label)) },
                isError = serverChannelsInUse && !ServerSendLogic.isValidSenderName(shownName),
                supportingText = {
                    if (serverChannelsInUse && !ServerSendLogic.isValidSenderName(shownName)) {
                        Text(stringResource(R.string.location_share_sender_invalid))
                    } else {
                        Text(
                            stringResource(
                                R.string.location_share_sender_help,
                                shownName.trim().ifEmpty { stringResource(R.string.location_share_sender_example_name) }
                            )
                        )
                    }
                },
                modifier = Modifier.fillMaxWidth()
            )

            SectionTitle(stringResource(R.string.location_share_composer_section))
            ToggleRow(stringResource(R.string.location_share_composer_sms), smsEnabled, viewModel::setSmsEnabled)
            ToggleRow(stringResource(R.string.location_share_composer_whatsapp), whatsAppEnabled, viewModel::setWhatsAppEnabled)

            SectionTitle(stringResource(R.string.location_share_permissions_section))
            PermissionRow(
                title = stringResource(R.string.location_share_perm_location_title),
                description = stringResource(R.string.location_share_perm_location_desc),
                status = stringResource(
                    when {
                        checks.preciseLocation -> R.string.location_share_perm_granted_precise
                        checks.location -> R.string.location_share_perm_granted_approx
                        else -> R.string.location_share_perm_not_granted
                    }
                ),
                buttonLabel = when {
                    checks.preciseLocation -> null
                    checks.location -> stringResource(R.string.location_share_perm_use_precise)
                    else -> stringResource(R.string.location_share_action_grant)
                },
                onClick = { withDisclosure(PendingLocationStep.FOREGROUND) }
            )
            PermissionRow(
                title = stringResource(R.string.location_share_perm_background_title),
                description = stringResource(R.string.location_share_perm_background_desc),
                status = grantedText(checks.backgroundLocation),
                buttonLabel = if (checks.backgroundLocation) null else stringResource(R.string.location_share_action_grant),
                enabled = checks.location,
                onClick = { withDisclosure(PendingLocationStep.BACKGROUND) }
            )
            PermissionRow(
                title = stringResource(R.string.location_share_perm_notifications_title),
                description = stringResource(R.string.location_share_perm_notifications_desc),
                status = stringResource(
                    if (checks.notifications) R.string.location_share_perm_allowed else R.string.location_share_perm_blocked
                ),
                buttonLabel = if (checks.notifications) null else labelAllow,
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
                title = stringResource(R.string.location_share_perm_phone_title),
                description = stringResource(R.string.location_share_perm_phone_desc),
                status = grantedText(checks.phoneState),
                buttonLabel = if (checks.phoneState) null else stringResource(R.string.location_share_action_grant),
                onClick = { permissionLauncher.launch(Manifest.permission.READ_PHONE_STATE) }
            )
            // SEND_SMS is only requested from a caller's "Automatic text message" consent dialog,
            // so it is always tied to a specific person the user chose.
            if (SmsLocationChannel.availableInBuild) {
                PermissionRow(
                    title = stringResource(R.string.location_share_perm_sms_title),
                    description = stringResource(R.string.location_share_perm_sms_desc),
                    status = grantedText(checks.sendSms),
                    buttonLabel = null,
                    onClick = {}
                )
            }
            if (consentAnyVersion) {
                Column(verticalArrangement = Arrangement.spacedBy(4.dp)) {
                    Text(
                        stringResource(R.string.location_share_withdraw_info),
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant
                    )
                    TextButton(onClick = { viewModel.withdrawDisclosure() }) {
                        Text(stringResource(R.string.location_share_withdraw))
                    }
                }
            }
        }
    }
}

@Composable
private fun grantedText(granted: Boolean): String =
    stringResource(if (granted) R.string.location_share_perm_granted else R.string.location_share_perm_not_granted)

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
internal fun resolvePickedPhone(context: Context, uri: Uri): Pair<String?, String?> = try {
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

@StringRes
private fun channelTitle(type: LocationChannelType): Int = when (type) {
    LocationChannelType.FAMILY_PUSH -> R.string.channel_family_push
    LocationChannelType.AUTO_SMS -> R.string.channel_auto_sms
    LocationChannelType.WHATSAPP_SERVER -> R.string.channel_whatsapp_auto
    LocationChannelType.TELEGRAM_SERVER -> R.string.channel_telegram
    LocationChannelType.TAP_TO_SEND -> R.string.channel_tap_to_send
}

@Composable
private fun ContactCard(
    contact: LocationShareContact,
    checks: LocationShareChecks,
    availability: (LocationChannelType) -> ChannelAvailability,
    onToggle: (LocationChannelType, Boolean) -> Unit,
    onRemove: () -> Unit
) {
    val label = contact.displayName ?: contact.normalizedNumber
    val selected = ChannelSetCodec.decode(contact.channels)
    Card(modifier = Modifier.fillMaxWidth()) {
        Column(modifier = Modifier.padding(start = 16.dp, top = 8.dp, bottom = 8.dp, end = 4.dp)) {
            Row(verticalAlignment = Alignment.CenterVertically) {
                Column(modifier = Modifier.weight(1f)) {
                    Text(label, style = MaterialTheme.typography.titleMedium)
                    if (contact.displayName != null) {
                        Text(contact.normalizedNumber, style = MaterialTheme.typography.bodyMedium)
                    }
                    Text(
                        if (contact.lastSentMillis > 0) {
                            stringResource(
                                R.string.location_share_last_prompted,
                                DateUtils.getRelativeTimeSpanString(
                                    contact.lastSentMillis,
                                    System.currentTimeMillis(),
                                    DateUtils.MINUTE_IN_MILLIS
                                ).toString()
                            )
                        } else {
                            stringResource(R.string.location_share_not_prompted)
                        },
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant
                    )
                }
                IconButton(onClick = onRemove) {
                    Icon(Icons.Filled.Delete, contentDescription = stringResource(R.string.location_share_remove, label))
                }
            }
            HorizontalDivider(modifier = Modifier.padding(vertical = 8.dp, horizontal = 0.dp))
            Text(stringResource(R.string.location_share_send_by), style = MaterialTheme.typography.labelLarge)
            LocationChannelType.entries.forEach { type ->
                val isSelected = type in selected
                val allowed = ChannelGates.current.isAllowed(type)
                val state = availability(type)
                // Channels not in this version aren't listed at all (unless somehow selected).
                if (state == ChannelAvailability.ComingSoon && !isSelected) return@forEach
                // Unavailable channels can still be unticked if they were selected earlier. A channel
                // locked by the plan stays tappable: the tap opens Plans (see onChannelToggle).
                val canTick = !allowed || when (state) {
                    ChannelAvailability.ComingSoon -> false
                    is ChannelAvailability.NeedsSetup ->
                        type == LocationChannelType.AUTO_SMS && state.reason == SetupReason.SMS_PERMISSION
                    ChannelAvailability.Available -> true
                }
                val hint: String? = when {
                    !allowed -> stringResource(
                        R.string.channel_needs_plan,
                        stringResource(planNameRes(PlanCatalog.requiredTier(type)))
                    )
                    state == ChannelAvailability.ComingSoon -> stringResource(R.string.channel_coming_soon)
                    state is ChannelAvailability.NeedsSetup -> stringResource(
                        when (state.reason) {
                            SetupReason.NOT_PAIRED -> R.string.channel_family_push_needs_pairing
                            SetupReason.NO_TELEPHONY -> R.string.channel_auto_sms_no_telephony
                            SetupReason.SMS_PERMISSION ->
                                if (isSelected) R.string.channel_auto_sms_needs_permission else R.string.channel_auto_sms_desc
                            SetupReason.TELEGRAM_NOT_LINKED -> R.string.channel_telegram_needs_link
                            SetupReason.SENDER_NAME -> R.string.channel_needs_sender_name
                            SetupReason.NUMBER_FORMAT -> R.string.channel_needs_e164
                        }
                    )
                    type.automatic && isSelected && !checks.backgroundLocation ->
                        stringResource(R.string.channel_auto_sms_needs_background)
                    type == LocationChannelType.AUTO_SMS -> stringResource(R.string.channel_auto_sms_desc)
                    type == LocationChannelType.FAMILY_PUSH -> stringResource(R.string.channel_family_push_desc)
                    type == LocationChannelType.WHATSAPP_SERVER -> stringResource(R.string.channel_whatsapp_auto_desc)
                    type == LocationChannelType.TELEGRAM_SERVER -> stringResource(R.string.channel_telegram_desc)
                    type == LocationChannelType.TAP_TO_SEND -> stringResource(R.string.channel_tap_to_send_desc)
                    else -> null
                }
                // Selected but won't be used as things stand: highlight why.
                val warn = isSelected &&
                    (!allowed || state is ChannelAvailability.NeedsSetup || (type.automatic && !checks.backgroundLocation))
                ChannelRow(
                    title = stringResource(channelTitle(type)),
                    hint = hint,
                    warn = warn,
                    checked = isSelected,
                    enabled = canTick || isSelected,
                    onChange = { onToggle(type, it) }
                )
            }
        }
    }
}

private val SERVER_CHANNEL_TYPES = setOf(LocationChannelType.WHATSAPP_SERVER, LocationChannelType.TELEGRAM_SERVER)

@Composable
private fun ChannelRow(
    title: String,
    hint: String?,
    warn: Boolean,
    checked: Boolean,
    enabled: Boolean,
    onChange: (Boolean) -> Unit
) {
    Row(
        modifier = Modifier
            .fillMaxWidth()
            .toggleable(value = checked, enabled = enabled, role = Role.Checkbox, onValueChange = onChange)
            .padding(vertical = 4.dp),
        verticalAlignment = Alignment.CenterVertically
    ) {
        Checkbox(checked = checked, onCheckedChange = null, enabled = enabled)
        Column(modifier = Modifier.weight(1f).padding(start = 8.dp, end = 8.dp)) {
            Text(
                title,
                style = MaterialTheme.typography.bodyLarge,
                color = if (enabled) MaterialTheme.colorScheme.onSurface else MaterialTheme.colorScheme.onSurfaceVariant
            )
            if (hint != null) {
                Text(
                    hint,
                    style = MaterialTheme.typography.bodySmall,
                    color = if (warn) MaterialTheme.colorScheme.error else MaterialTheme.colorScheme.onSurfaceVariant
                )
            }
        }
    }
}
