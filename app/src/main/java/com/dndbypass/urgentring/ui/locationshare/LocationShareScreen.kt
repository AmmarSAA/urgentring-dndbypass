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
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.Chat
import androidx.compose.material.icons.filled.Call
import androidx.compose.material.icons.filled.CloudUpload
import androidx.compose.material.icons.filled.Contacts
import androidx.compose.material.icons.filled.FamilyRestroom
import androidx.compose.material.icons.filled.Info
import androidx.compose.material.icons.filled.LocationOn
import androidx.compose.material.icons.filled.PersonAdd
import androidx.compose.material.icons.filled.PrivacyTip
import androidx.compose.material.icons.filled.Sms
import androidx.compose.material.icons.filled.Speed
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.TopAppBarDefaults
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.input.nestedscroll.nestedScroll
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.pluralStringResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.input.KeyboardType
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
import com.dndbypass.urgentring.billing.TierRepository
import com.dndbypass.urgentring.permissions.PermissionsHelper
import com.dndbypass.urgentring.ui.common.BlockButton
import com.dndbypass.urgentring.ui.common.CardTone
import com.dndbypass.urgentring.ui.common.ChevronTrailing
import com.dndbypass.urgentring.ui.common.EmptyState
import com.dndbypass.urgentring.ui.common.HeroStatusCard
import com.dndbypass.urgentring.ui.common.HeroSwitchBar
import com.dndbypass.urgentring.ui.common.HeroTone
import com.dndbypass.urgentring.ui.common.IconTile
import com.dndbypass.urgentring.ui.common.ListDivider
import com.dndbypass.urgentring.ui.common.OnResumeEffect
import com.dndbypass.urgentring.ui.common.SectionLabel
import com.dndbypass.urgentring.ui.common.SectionList
import com.dndbypass.urgentring.ui.common.SwitchListItem
import com.dndbypass.urgentring.ui.common.TileTone
import com.dndbypass.urgentring.ui.common.UrCard
import com.dndbypass.urgentring.ui.common.UrListItem
import com.dndbypass.urgentring.ui.common.UrTopAppBar
import com.dndbypass.urgentring.ui.plans.PlanBadge

/** What to do once the location disclosure has been accepted. */
private enum class PendingLocationStep { ENABLE, FOREGROUND, BACKGROUND }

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
    val whatsAppCallsShare by viewModel.whatsAppCallsShare.collectAsState()
    val whatsAppRingThrough by viewModel.whatsAppRingThrough.collectAsState()
    val disclosureAccepted by viewModel.disclosureAccepted.collectAsState()
    val consentAnyVersion by viewModel.consentAnyVersion.collectAsState()
    val consentOutdated by viewModel.consentOutdated.collectAsState()
    val senderName by viewModel.senderName.collectAsState()
    val contacts by viewModel.contacts.collectAsState()
    // Read here so the caller cards recompose when a pairing is added or removed.
    val familyPairings by viewModel.familyPairings.collectAsState()
    // Family v2: read here too, so "Urgent Ring app" follows the directory cache.
    val familyVerified by viewModel.familyVerified.collectAsState()
    val familyPeers by viewModel.familyPeers.collectAsState()
    val familyWhatsAppFallback by viewModel.familyWhatsAppFallback.collectAsState()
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

    // Missed WhatsApp calls are noticed by the WhatsApp call listener, which only runs while
    // WhatsApp ring-through and Notification access are both on. When that path is on, the
    // call-screening role is optional: without it only phone (SIM) calls can't trigger a share.
    fun whatsAppMissPathOn(): Boolean =
        whatsAppCallsShare && whatsAppRingThrough && PermissionsHelper.isNotificationListenerEnabled(context)

    // Everything that must be in place before the master switch may turn on.
    fun hardRequirementsMet(disclosureOk: Boolean): Boolean {
        val now = readChecks()
        return disclosureOk && now.location && now.phoneState && now.notifications &&
            (now.callScreeningRole || whatsAppMissPathOn()) &&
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
                // Otherwise the setup checklist below lists what's still missing.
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
    val whatsAppMissPathOnNow = remember(refreshTick, whatsAppCallsShare, whatsAppRingThrough) { whatsAppMissPathOn() }
    val missing = buildList {
        if (!disclosureAccepted) {
            add(Requirement(RequirementIcons.disclosure, reqDisclosure, labelReview) { withDisclosure(PendingLocationStep.FOREGROUND) })
        }
        if (!checks.location) {
            add(Requirement(RequirementIcons.location, reqLocation, labelAllow) { withDisclosure(PendingLocationStep.FOREGROUND) })
        }
        if (!checks.phoneState) {
            add(Requirement(RequirementIcons.phone, reqPhone, labelAllow) {
                permissionLauncher.launch(Manifest.permission.READ_PHONE_STATE)
            })
        }
        if (!checks.notifications) {
            add(Requirement(RequirementIcons.notifications, reqNotifications, labelAllow) {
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
            add(Requirement(RequirementIcons.contacts, reqContacts, labelAllow) {
                permissionLauncher.launch(Manifest.permission.READ_CONTACTS)
            })
        }
        if (!checks.callScreeningRole && !whatsAppMissPathOnNow) {
            add(Requirement(RequirementIcons.role, reqRole, labelSet) {
                runCatching { PermissionsHelper.requestCallScreeningRoleIntent(context) }.getOrNull()
                    ?.let { launchSettings(it) }
            })
        }
        if (!smsEnabled && !whatsAppEnabled) {
            add(Requirement(RequirementIcons.composer, reqComposer, "") {})
        }
    }
    val ready = missing.isEmpty()
    val scrollBehavior = TopAppBarDefaults.pinnedScrollBehavior()

    Scaffold(
        modifier = Modifier.nestedScroll(scrollBehavior.nestedScrollConnection),
        topBar = {
            UrTopAppBar(
                title = stringResource(R.string.location_share_title),
                onBack = onBack,
                scrollBehavior = scrollBehavior
            )
        }
    ) { padding ->
        Column(
            modifier = Modifier
                .fillMaxSize()
                .padding(padding)
                .verticalScroll(rememberScrollState())
                .padding(horizontal = 16.dp, vertical = 8.dp),
            verticalArrangement = Arrangement.spacedBy(12.dp)
        ) {
            // Status and the switch live together, so the screen can't say "ready" and "not ready" at once.
            HeroStatusCard(
                tone = when {
                    !enabled -> HeroTone.Off
                    ready && contacts.isNotEmpty() -> HeroTone.Ready
                    else -> HeroTone.Attention
                },
                icon = Icons.Filled.LocationOn,
                status = stringResource(
                    when {
                        enabled && ready -> R.string.location_share_state_on_ready
                        enabled -> R.string.location_share_state_on_not_ready
                        else -> R.string.location_share_state_off
                    }
                ),
                title = stringResource(R.string.location_share_switch_title),
                body = stringResource(
                    if (SmsLocationChannel.availableInBuild) R.string.location_share_intro else R.string.location_share_intro_no_sms
                )
            ) {
                HeroSwitchBar(
                    label = stringResource(R.string.g2_loc_switch_label),
                    checked = enabled,
                    onCheckedChange = { on ->
                        if (on) withDisclosure(PendingLocationStep.ENABLE) else viewModel.setEnabled(false)
                    }
                )
            }

            // Was red error text: it's advice, so it's a quiet note now.
            QuietNote(Icons.Filled.Info, stringResource(R.string.location_share_caller_id_warning))
            if (!checks.callScreeningRole && whatsAppMissPathOnNow) {
                // Not a blocker: missed WhatsApp calls still share. Say what phone calls need.
                QuietNote(Icons.Filled.Info, stringResource(R.string.location_share_role_optional_whatsapp))
            }
            QuietNote(
                Icons.Filled.Speed,
                stringResource(R.string.location_share_limits, AutoSendRateLimiter.PER_CALLER_WINDOW_MINUTES, ChannelSelector.MIN_RING_MILLIS / 1000)
            )

            // Missed WhatsApp calls are noticed by the WhatsApp call listener, which only runs
            // while WhatsApp ring-through and Notification access are both on.
            val whatsAppListenerOn = remember(refreshTick, whatsAppRingThrough) {
                whatsAppRingThrough && PermissionsHelper.isNotificationListenerEnabled(context)
            }
            SectionList {
                SwitchListItem(
                    headline = stringResource(R.string.location_share_whatsapp_calls_title),
                    supporting = stringResource(
                        if (whatsAppListenerOn) R.string.location_share_whatsapp_calls_desc
                        else R.string.location_share_whatsapp_calls_needs_listener
                    ),
                    checked = whatsAppCallsShare && whatsAppListenerOn,
                    onCheckedChange = viewModel::setWhatsAppCallsShare,
                    enabled = whatsAppListenerOn,
                    leading = { IconTile(icon = Icons.Filled.Call) }
                )
            }

            if (!ready || (enabled && contacts.isEmpty())) {
                SetupChecklistCard(
                    title = stringResource(
                        if (enabled) R.string.location_share_not_ready_title else R.string.location_share_to_turn_on_title
                    ),
                    missing = missing,
                    needsCaller = contacts.isEmpty()
                )
            }

            // People
            SectionLabel(
                stringResource(R.string.location_share_callers_section),
                count = contacts.size.takeIf { it > 0 }
            )
            if (contacts.isEmpty()) {
                UrCard(tone = CardTone.Low, contentPadding = PaddingValues(0.dp)) {
                    EmptyState(
                        icon = Icons.Filled.PersonAdd,
                        title = stringResource(R.string.g2_loc_people_empty_title),
                        body = stringResource(R.string.location_share_no_callers)
                    )
                }
            }
            val senderNameOk = ServerSendLogic.isValidSenderName(senderNameField ?: senderName)
            contacts.forEach { contact ->
                val isAppUser = familyVerified && familyPeers?.get(contact.normalizedNumber)?.isAppUser == true
                ContactCard(
                    contact = contact,
                    checks = checks,
                    familyVerified = familyVerified || familyPairings.isNotEmpty(),
                    availability = { type ->
                        val state = if (type == LocationChannelType.FAMILY_PUSH && isAppUser) {
                            ChannelAvailability.Available
                        } else {
                            LocationChannelRegistry.availability(context, type, contact.normalizedNumber)
                        }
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

            BlockButton(
                text = stringResource(R.string.location_share_add_from_contacts),
                icon = Icons.Filled.Contacts,
                tonal = contacts.isNotEmpty(),
                onClick = {
                    // Picking a phone number row lets the user choose which of the contact's numbers
                    // to use, and grants temporary read access to just that row (no contacts permission).
                    val pick = Intent(Intent.ACTION_PICK).setType(ContactsContract.CommonDataKinds.Phone.CONTENT_TYPE)
                    try {
                        phonePicker.launch(pick)
                    } catch (e: ActivityNotFoundException) {
                        pickerMessage = msgNoContactsApp
                    }
                }
            )
            pickerMessage?.let {
                Text(it, style = MaterialTheme.typography.bodyMedium, color = MaterialTheme.colorScheme.error)
            }

            OutlinedTextField(
                value = manualNumber,
                onValueChange = {
                    manualNumber = it
                    numberError = false
                },
                label = { Text(stringResource(R.string.location_share_type_number)) },
                isError = numberError,
                singleLine = true,
                keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Phone),
                supportingText = if (numberError) ({ Text(stringResource(R.string.location_share_invalid_number)) }) else null,
                modifier = Modifier.fillMaxWidth()
            )
            BlockButton(
                text = stringResource(R.string.location_share_add_number),
                tonal = true,
                enabled = manualNumber.isNotBlank(),
                onClick = {
                    if (viewModel.addContact(null, manualNumber)) manualNumber = "" else numberError = true
                }
            )

            // How tap-to-send opens (pick one or both).
            SectionLabel(stringResource(R.string.location_share_composer_section))
            SectionList {
                SwitchListItem(
                    headline = stringResource(R.string.location_share_composer_sms),
                    checked = smsEnabled,
                    onCheckedChange = viewModel::setSmsEnabled,
                    leading = { IconTile(icon = Icons.Filled.Sms) }
                )
                ListDivider()
                SwitchListItem(
                    headline = stringResource(R.string.location_share_composer_whatsapp),
                    checked = whatsAppEnabled,
                    onCheckedChange = viewModel::setWhatsAppEnabled,
                    leading = { IconTile(icon = Icons.AutoMirrored.Filled.Chat) }
                )
            }

            // Family push
            SectionLabel(stringResource(R.string.channel_family_push))
            SectionList {
                Text(
                    stringResource(R.string.location_share_family_desc),
                    style = MaterialTheme.typography.bodyMedium,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                    modifier = Modifier.padding(16.dp)
                )
                ListDivider()
                UrListItem(
                    headline = stringResource(R.string.location_share_family_open),
                    supporting = when {
                        familyVerified && familyPairings.isNotEmpty() -> stringResource(R.string.location_share_family_verified) + "\n" +
                            pluralStringResource(R.plurals.location_share_family_count, familyPairings.size, familyPairings.size)
                        familyVerified -> stringResource(R.string.location_share_family_verified)
                        familyPairings.isEmpty() -> stringResource(R.string.location_share_family_none)
                        else -> pluralStringResource(R.plurals.location_share_family_count, familyPairings.size, familyPairings.size)
                    },
                    leading = { IconTile(icon = Icons.Filled.FamilyRestroom, tone = TileTone.Primary) },
                    trailing = { ChevronTrailing() },
                    onClick = onOpenFamily
                )
                if (serverConfigured) {
                    ListDivider()
                    SwitchListItem(
                        headline = stringResource(R.string.location_share_whatsapp_fallback_title),
                        supporting = stringResource(R.string.location_share_whatsapp_fallback_desc),
                        checked = familyWhatsAppFallback,
                        onCheckedChange = viewModel::setFamilyWhatsAppFallback,
                        leading = { IconTile(icon = Icons.AutoMirrored.Filled.Chat) }
                    )
                }
            }

            if (serverConfigured) {
                SectionLabel(stringResource(R.string.location_share_server_section))
                SectionList {
                    Text(
                        stringResource(R.string.location_share_server_desc),
                        style = MaterialTheme.typography.bodyMedium,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                        modifier = Modifier.padding(16.dp)
                    )
                    ListDivider()
                    UrListItem(
                        headline = stringResource(R.string.location_share_server_open),
                        leading = { IconTile(icon = Icons.Filled.CloudUpload, tone = TileTone.Primary) },
                        trailing = {
                            PlanBadge(tier)
                            ChevronTrailing()
                        },
                        onClick = onOpenPlans
                    )
                }
            }

            SectionLabel(stringResource(R.string.location_share_sender_section))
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

            SectionLabel(stringResource(R.string.location_share_permissions_section))
            LocationPermissionsList(
                checks = checks,
                onLocation = { withDisclosure(PendingLocationStep.FOREGROUND) },
                onNotifications = {
                    requestNotifications(
                        context,
                        notificationsAsked,
                        markAsked = { notificationsAsked = true },
                        requestPermission = { permissionLauncher.launch(it) },
                        openSettings = { launchSettings(it) }
                    )
                },
                onPhoneState = { permissionLauncher.launch(Manifest.permission.READ_PHONE_STATE) }
            )
            BackgroundLocationCard(
                granted = checks.backgroundLocation,
                enabled = checks.location,
                onAllow = { withDisclosure(PendingLocationStep.BACKGROUND) }
            )

            if (consentAnyVersion) {
                SectionLabel(stringResource(R.string.g2_loc_privacy_section))
                SectionList {
                    UrListItem(
                        headline = stringResource(R.string.g2_loc_consent_title),
                        supporting = stringResource(R.string.location_share_withdraw_info),
                        leading = { IconTile(icon = Icons.Filled.PrivacyTip) }
                    )
                    TextButton(
                        onClick = { viewModel.withdrawDisclosure() },
                        modifier = Modifier.padding(start = 64.dp, bottom = 8.dp)
                    ) { Text(stringResource(R.string.location_share_withdraw)) }
                }
            }
        }
    }
}

private val SERVER_CHANNEL_TYPES = setOf(LocationChannelType.WHATSAPP_SERVER, LocationChannelType.TELEGRAM_SERVER)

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
