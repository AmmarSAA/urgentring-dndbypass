@file:OptIn(androidx.compose.material3.ExperimentalMaterial3Api::class)

package com.dndbypass.urgentring.ui.permissions

import android.Manifest
import android.content.Intent
import android.os.Build
import android.provider.Settings
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.BatteryChargingFull
import androidx.compose.material.icons.filled.Call
import androidx.compose.material.icons.filled.Contacts
import androidx.compose.material.icons.filled.Fullscreen
import androidx.compose.material.icons.filled.History
import androidx.compose.material.icons.filled.Layers
import androidx.compose.material.icons.filled.NotificationsActive
import androidx.compose.material.icons.filled.RestartAlt
import androidx.compose.material.icons.filled.Shield
import androidx.compose.material.icons.filled.Smartphone
import androidx.compose.material.icons.automirrored.filled.Chat
import androidx.compose.material3.FilledTonalButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Text
import androidx.compose.material3.TopAppBarDefaults
import androidx.compose.runtime.Composable
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.key
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateListOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.listSaver
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.runtime.snapshots.SnapshotStateList
import androidx.compose.runtime.toMutableStateList
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.input.nestedscroll.nestedScroll
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.pluralStringResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.unit.dp
import androidx.core.app.NotificationManagerCompat
import com.dndbypass.urgentring.R
import com.dndbypass.urgentring.data.AppCoroutineScope
import com.dndbypass.urgentring.data.SettingsRepository
import com.dndbypass.urgentring.permissions.OemCompat
import com.dndbypass.urgentring.permissions.PermissionsHelper
import com.dndbypass.urgentring.screening.WhatsAppCallListener
import com.dndbypass.urgentring.ui.common.CalloutCard
import com.dndbypass.urgentring.ui.common.CardTone
import com.dndbypass.urgentring.ui.common.ChecklistProgress
import com.dndbypass.urgentring.ui.common.IconTile
import com.dndbypass.urgentring.ui.common.SwitchListItem
import com.dndbypass.urgentring.ui.common.Importance
import com.dndbypass.urgentring.ui.common.ListDivider
import com.dndbypass.urgentring.ui.common.OnResumeEffect
import com.dndbypass.urgentring.ui.common.PermissionRow
import com.dndbypass.urgentring.ui.common.PermissionState
import com.dndbypass.urgentring.ui.common.SectionLabel
import com.dndbypass.urgentring.ui.common.SectionList
import com.dndbypass.urgentring.ui.common.UrCard
import com.dndbypass.urgentring.ui.common.UrTopAppBar
import com.dndbypass.urgentring.ui.common.appDetailsSettingsIntent
import com.dndbypass.urgentring.ui.common.appNotificationSettingsIntent
import com.dndbypass.urgentring.ui.common.isPermanentlyDenied
import com.dndbypass.urgentring.ui.common.isPermissionGranted
import com.dndbypass.urgentring.ui.common.launchFirstAvailable
import com.dndbypass.urgentring.ui.whatsapp.rememberWhatsAppAccessRequest
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.launch

/** One row of the Setup check. Built fresh on every refresh; holds no logic of its own. */
private data class SetupItem(
    val icon: ImageVector,
    val title: String,
    val reason: String,
    val state: PermissionState,
    val importance: Importance,
    val actionLabel: String,
    val onAction: () -> Unit,
    /** Only for [PermissionState.Unverified] rows: the user's own "It's on". */
    val confirmLabel: String? = null,
    val onConfirm: (() -> Unit)? = null
) {
    // Unverified is not done: the row's "It's on" turns it into Granted once the user confirms.
    val done: Boolean get() = state == PermissionState.Granted || state == PermissionState.NotNeeded
}

/** A Xiaomi switch Android may not let us read: read state, else the user's own confirmation. */
private fun oemRowState(state: OemCompat.OpState, confirmed: Boolean): PermissionState = when (state) {
    OemCompat.OpState.ALLOWED -> PermissionState.Granted
    OemCompat.OpState.DENIED -> PermissionState.Missing
    OemCompat.OpState.UNKNOWN -> if (confirmed) PermissionState.Granted else PermissionState.Unverified
}

@Composable
fun PermissionsScreen(onBack: () -> Unit) {
    val context = LocalContext.current
    var refreshTick by rememberSaveable { mutableIntStateOf(0) }
    // Runtime permissions Android will no longer prompt for (denied twice / "Don't ask
    // again"); their button opens the app's settings page instead of doing nothing.
    val permanentlyDenied = rememberSaveable(
        saver = listSaver<SnapshotStateList<String>, String>(save = { it.toList() }, restore = { it.toMutableStateList() })
    ) { mutableStateListOf<String>() }
    var lastRequested by rememberSaveable { mutableStateOf<String?>(null) }

    // Re-check everything whenever the screen resumes: the user may have granted or revoked
    // something in Settings, or another app may have taken the call-screening role.
    OnResumeEffect { refreshTick++ }

    val settingsLauncher = rememberLauncherForActivityResult(
        ActivityResultContracts.StartActivityForResult()
    ) { refreshTick++ }
    val runtimePermissionLauncher = rememberLauncherForActivityResult(
        ActivityResultContracts.RequestPermission()
    ) { granted ->
        val permission = lastRequested
        lastRequested = null
        if (permission != null) {
            if (granted) {
                permanentlyDenied.remove(permission)
            } else if (isPermanentlyDenied(context, permission) && permission !in permanentlyDenied) {
                permanentlyDenied.add(permission)
            }
        }
        refreshTick++
    }

    val settingsRepository = remember(context) { SettingsRepository(context.applicationContext) }
    val whatsAppCallsEnabled by settingsRepository.whatsAppCallsEnabled.collectAsState(initial = false)
    val fullScreenAlertEnabled by settingsRepository.fullScreenAlertEnabled.collectAsState(initial = true)
    val miuiAutostartConfirmed by settingsRepository.miuiAutostartConfirmed.collectAsState(initial = false)
    val miuiPopupConfirmed by settingsRepository.miuiPopupConfirmed.collectAsState(initial = false)
    val isXiaomi = remember { OemCompat.isXiaomiFamily() }
    // Back from Autostart: the listener may only now be allowed to bind.
    val autostartLauncher = rememberLauncherForActivityResult(ActivityResultContracts.StartActivityForResult()) {
        refreshTick++
        AppCoroutineScope.io.launch {
            WhatsAppCallListener.rebindAfterUserFix(context.applicationContext, settingsRepository.whatsAppCallsEnabled.first())
        }
    }
    val requestWhatsAppAccess = rememberWhatsAppAccessRequest(
        onEnable = {
            AppCoroutineScope.io.launch {
                settingsRepository.setWhatsAppCallsEnabled(true)
                WhatsAppCallListener.requestRebind(context.applicationContext)
            }
        },
        onResult = {
            refreshTick++
            // Access may have just been granted: bind the listener now, not only on the next Dashboard visit.
            AppCoroutineScope.io.launch {
                WhatsAppCallListener.rebindIfNeeded(context.applicationContext, settingsRepository.whatsAppCallsEnabled.first())
            }
        }
    )
    // Android 13+ blocks Notification access for sideloaded apps ("restricted settings"); a Play
    // install never sees that, so the workaround is only mentioned for other installs.
    val notificationAccessDescription = if (PermissionsHelper.mayHitRestrictedSettings(context)) {
        stringResource(R.string.perm_notification_access_desc) + "\n\n" +
            stringResource(R.string.perm_notification_access_restricted_hint)
    } else {
        stringResource(R.string.perm_notification_access_desc)
    }

    fun openAppSettings() {
        settingsLauncher.launchFirstAvailable({ appDetailsSettingsIntent(context) })
    }

    fun requestRuntime(permission: String) {
        if (permission in permanentlyDenied) {
            openAppSettings()
        } else {
            lastRequested = permission
            runtimePermissionLauncher.launch(permission)
        }
    }

    val allowLabel = stringResource(R.string.g1_perm_allow)
    val openSettingsLabel = stringResource(R.string.open_settings)

    fun runtimeState(permission: String): PermissionState = when {
        isPermissionGranted(context, permission) -> PermissionState.Granted
        permission in permanentlyDenied -> PermissionState.Blocked
        else -> PermissionState.Missing
    }

    fun runtimeButtonLabel(permission: String) = if (permission in permanentlyDenied) openSettingsLabel else allowLabel

    val screeningTitle = stringResource(R.string.g1_perm_screening_title)
    val screeningDesc = stringResource(R.string.g1_perm_screening_desc)
    val contactsTitle = stringResource(R.string.g1_perm_contacts_title)
    val contactsDesc = stringResource(R.string.g1_perm_contacts_desc)
    val notificationsTitle = stringResource(R.string.g1_perm_notifications_title)
    val notificationsDesc = stringResource(R.string.g1_perm_notifications_desc)
    val batteryTitle = stringResource(R.string.g1_perm_battery_title)
    val batteryDesc = stringResource(R.string.g1_perm_battery_desc)
    val fullScreenTitle = stringResource(R.string.g1_perm_fullscreen_title)
    val fullScreenDesc = stringResource(R.string.g1_perm_fullscreen_desc)
    val answerTitle = stringResource(R.string.g1_perm_answer_title)
    val answerDesc = stringResource(R.string.g1_perm_answer_desc)
    val callEndTitle = stringResource(R.string.g1_perm_callend_title)
    val callEndDesc = stringResource(R.string.g1_perm_callend_desc)
    val notificationAccessTitle = stringResource(R.string.perm_notification_access_title)
    val overlayTitle = stringResource(R.string.perm_overlay_title)
    val overlayDesc = stringResource(R.string.perm_overlay_desc)
    val autostartTitle = stringResource(R.string.perm_miui_autostart_title)
    val autostartDesc = stringResource(R.string.perm_miui_autostart_desc)
    val popupTitle = stringResource(R.string.perm_miui_popup_title)
    val popupDesc = stringResource(R.string.perm_miui_popup_desc)
    val confirmLabel = stringResource(R.string.perm_unverified_confirm)

    val scrollBehavior = TopAppBarDefaults.pinnedScrollBehavior()

    Scaffold(
        modifier = Modifier.nestedScroll(scrollBehavior.nestedScrollConnection),
        topBar = {
            UrTopAppBar(title = stringResource(R.string.g1_perm_title), onBack = onBack, scrollBehavior = scrollBehavior)
        }
    ) { padding ->
        Column(
            modifier = Modifier
                .fillMaxSize()
                .padding(padding)
                .verticalScroll(rememberScrollState())
                .padding(start = 16.dp, end = 16.dp, top = 4.dp, bottom = 24.dp),
            verticalArrangement = Arrangement.spacedBy(12.dp)
        ) {
            SectionLabel(stringResource(R.string.alert_style_section))
            SectionList {
                SwitchListItem(
                    headline = stringResource(R.string.alert_fullscreen_title),
                    supporting = stringResource(R.string.alert_fullscreen_desc),
                    checked = fullScreenAlertEnabled,
                    onCheckedChange = { enabled ->
                        AppCoroutineScope.io.launch { settingsRepository.setFullScreenAlertEnabled(enabled) }
                    },
                    leading = { IconTile(Icons.Filled.Fullscreen) }
                )
            }
            key(refreshTick) {
                // Same checks, intents and launchers as before; only the presentation changed.
                val items = buildList {
                    add(
                        SetupItem(
                            icon = Icons.Filled.Shield,
                            title = screeningTitle,
                            reason = screeningDesc,
                            state = if (PermissionsHelper.isCallScreeningRoleHeld(context)) PermissionState.Granted else PermissionState.Missing,
                            importance = Importance.Required,
                            actionLabel = allowLabel,
                            onAction = {
                                settingsLauncher.launchFirstAvailable({ PermissionsHelper.requestCallScreeningRoleIntent(context) })
                            }
                        )
                    )
                    add(
                        SetupItem(
                            icon = Icons.Filled.Contacts,
                            title = contactsTitle,
                            reason = contactsDesc,
                            state = runtimeState(Manifest.permission.READ_CONTACTS),
                            importance = Importance.Required,
                            actionLabel = runtimeButtonLabel(Manifest.permission.READ_CONTACTS),
                            onAction = { requestRuntime(Manifest.permission.READ_CONTACTS) }
                        )
                    )
                    val notificationsOn = NotificationManagerCompat.from(context).areNotificationsEnabled()
                    add(
                        SetupItem(
                            icon = Icons.Filled.NotificationsActive,
                            title = notificationsTitle,
                            reason = notificationsDesc,
                            state = when {
                                notificationsOn -> PermissionState.Granted
                                Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU &&
                                    Manifest.permission.POST_NOTIFICATIONS in permanentlyDenied -> PermissionState.Blocked
                                else -> PermissionState.Missing
                            },
                            importance = Importance.Recommended,
                            actionLabel = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
                                runtimeButtonLabel(Manifest.permission.POST_NOTIFICATIONS)
                            } else {
                                openSettingsLabel
                            },
                            onAction = {
                                val needsRuntimeRequest = Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU &&
                                    !isPermissionGranted(context, Manifest.permission.POST_NOTIFICATIONS) &&
                                    Manifest.permission.POST_NOTIFICATIONS !in permanentlyDenied
                                if (needsRuntimeRequest) {
                                    requestRuntime(Manifest.permission.POST_NOTIFICATIONS)
                                } else {
                                    // Permission granted but notifications switched off, or permanently denied.
                                    settingsLauncher.launchFirstAvailable(
                                        { appNotificationSettingsIntent(context) },
                                        { appDetailsSettingsIntent(context) }
                                    )
                                }
                            }
                        )
                    )
                    add(
                        SetupItem(
                            icon = Icons.Filled.BatteryChargingFull,
                            title = batteryTitle,
                            reason = batteryDesc,
                            state = if (PermissionsHelper.isIgnoringBatteryOptimizations(context)) PermissionState.Granted else PermissionState.Missing,
                            importance = Importance.Recommended,
                            actionLabel = allowLabel,
                            onAction = {
                                settingsLauncher.launchFirstAvailable(
                                    { PermissionsHelper.ignoreBatteryOptimizationsIntent(context) },
                                    { Intent(Settings.ACTION_IGNORE_BATTERY_OPTIMIZATION_SETTINGS) },
                                    { appDetailsSettingsIntent(context) }
                                )
                            }
                        )
                    )
                    add(
                        SetupItem(
                            icon = Icons.Filled.Fullscreen,
                            title = fullScreenTitle,
                            reason = fullScreenDesc,
                            state = when {
                                // Below Android 14 there is nothing to grant: say so instead of a fake "Allowed".
                                Build.VERSION.SDK_INT < Build.VERSION_CODES.UPSIDE_DOWN_CAKE -> PermissionState.NotNeeded
                                PermissionsHelper.canUseFullScreenIntent(context) -> PermissionState.Granted
                                else -> PermissionState.Missing
                            },
                            // Play pre-grants this only to calling / alarm apps. With "Display over other
                            // apps" the call screen is started directly anyway (also over the lock
                            // screen), so then it is only a recommended backup.
                            importance = if (fullScreenAlertEnabled && !PermissionsHelper.canDrawOverlays(context)) {
                                Importance.Required
                            } else {
                                Importance.Recommended
                            },
                            actionLabel = openSettingsLabel,
                            onAction = {
                                settingsLauncher.launchFirstAvailable(
                                    { PermissionsHelper.fullScreenIntentSettingsIntent(context) },
                                    { appDetailsSettingsIntent(context) }
                                )
                            }
                        )
                    )
                    // Only while "Full-screen urgent alert" is on: what lets the call screen open
                    // over other apps (Android's background-start rule, MIUI's own pop-up switch).
                    if (fullScreenAlertEnabled) {
                        add(
                            SetupItem(
                                icon = Icons.Filled.Layers,
                                title = overlayTitle,
                                reason = overlayDesc,
                                state = if (PermissionsHelper.canDrawOverlays(context)) PermissionState.Granted else PermissionState.Missing,
                                importance = Importance.Required,
                                actionLabel = openSettingsLabel,
                                onAction = {
                                    settingsLauncher.launchFirstAvailable(*PermissionsHelper.overlaySettingsIntents(context).toTypedArray())
                                }
                            )
                        )
                        if (isXiaomi) {
                            add(
                                SetupItem(
                                    icon = Icons.Filled.Smartphone,
                                    title = popupTitle,
                                    reason = popupDesc,
                                    state = oemRowState(OemCompat.backgroundPopupState(context), miuiPopupConfirmed),
                                    importance = Importance.Required,
                                    actionLabel = openSettingsLabel,
                                    onAction = {
                                        settingsLauncher.launchFirstAvailable(*OemCompat.backgroundPopupIntents(context).toTypedArray())
                                    },
                                    confirmLabel = confirmLabel,
                                    onConfirm = {
                                        AppCoroutineScope.io.launch { settingsRepository.setMiuiPopupConfirmed(true) }
                                    }
                                )
                            )
                        }
                    }
                    if (isXiaomi) {
                        add(
                            SetupItem(
                                icon = Icons.Filled.RestartAlt,
                                title = autostartTitle,
                                reason = autostartDesc,
                                state = oemRowState(OemCompat.autostartState(context), miuiAutostartConfirmed),
                                // Without it MIUI refuses to bind the WhatsApp call listener at all.
                                importance = if (whatsAppCallsEnabled) Importance.Required else Importance.Recommended,
                                actionLabel = openSettingsLabel,
                                onAction = {
                                    autostartLauncher.launchFirstAvailable(*OemCompat.autostartIntents(context).toTypedArray())
                                },
                                confirmLabel = confirmLabel,
                                onConfirm = {
                                    AppCoroutineScope.io.launch { settingsRepository.setMiuiAutostartConfirmed(true) }
                                }
                            )
                        )
                    }
                    add(
                        SetupItem(
                            icon = Icons.Filled.Call,
                            title = answerTitle,
                            reason = answerDesc,
                            state = runtimeState(Manifest.permission.ANSWER_PHONE_CALLS),
                            importance = Importance.Optional,
                            actionLabel = runtimeButtonLabel(Manifest.permission.ANSWER_PHONE_CALLS),
                            onAction = { requestRuntime(Manifest.permission.ANSWER_PHONE_CALLS) }
                        )
                    )
                    add(
                        SetupItem(
                            icon = Icons.Filled.History,
                            title = callEndTitle,
                            reason = callEndDesc,
                            state = runtimeState(Manifest.permission.READ_PHONE_STATE),
                            importance = Importance.Optional,
                            actionLabel = runtimeButtonLabel(Manifest.permission.READ_PHONE_STATE),
                            onAction = { requestRuntime(Manifest.permission.READ_PHONE_STATE) }
                        )
                    )
                    // Only needed for WhatsApp calls, so only shown once the user opted in (or already
                    // granted it). The button goes through the same prominent disclosure as the
                    // Dashboard switch, never straight to the system page.
                    val notificationAccessOn = PermissionsHelper.isNotificationListenerEnabled(context)
                    if (whatsAppCallsEnabled || notificationAccessOn) {
                        add(
                            SetupItem(
                                icon = Icons.AutoMirrored.Filled.Chat,
                                title = notificationAccessTitle,
                                reason = notificationAccessDescription,
                                state = if (notificationAccessOn) PermissionState.Granted else PermissionState.Missing,
                                importance = Importance.Optional,
                                actionLabel = openSettingsLabel,
                                onAction = requestWhatsAppAccess
                            )
                        )
                    }
                }

                SetupContent(
                    items = items,
                    // On Xiaomi the Autostart and pop-up rows above replace the generic note.
                    showOemCallout = !isXiaomi,
                    onOpenOemSettings = {
                        settingsLauncher.launchFirstAvailable(
                            { PermissionsHelper.miuiPermissionEditorIntent(context) },
                            { appDetailsSettingsIntent(context) }
                        )
                    }
                )
            }
        }
    }
}

@Composable
private fun SetupContent(items: List<SetupItem>, showOemCallout: Boolean, onOpenOemSettings: () -> Unit) {
    val missing = items.filterNot { it.done }
    val ready = items.filter { it.done }
    val requiredMissing = missing.any { it.importance == Importance.Required }

    UrCard(tone = CardTone.Tonal, contentPadding = PaddingValues(20.dp)) {
        Text(
            if (missing.isEmpty()) {
                stringResource(R.string.g1_perm_all_set)
            } else {
                pluralStringResource(R.plurals.g1_perm_need_attention, missing.size, missing.size)
            },
            style = MaterialTheme.typography.titleLarge
        )
        ChecklistProgress(
            done = ready.size,
            total = items.size,
            label = stringResource(R.string.g1_perm_progress_label),
            modifier = Modifier.padding(top = 12.dp)
        )
        Text(
            stringResource(
                when {
                    missing.isEmpty() -> R.string.g1_perm_summary_all_set
                    requiredMissing -> R.string.g1_perm_summary_required
                    else -> R.string.g1_perm_summary_optional
                }
            ),
            style = MaterialTheme.typography.bodyMedium,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
            modifier = Modifier.padding(top = 12.dp)
        )
    }

    // Missing items first, as full rows with their action; ready items below, by importance.
    if (missing.isNotEmpty()) {
        SectionLabel(stringResource(R.string.g1_perm_section_attention), count = missing.size)
        SetupList(missing.sortedBy { it.importance.ordinal })
    }
    listOf(
        Importance.Required to R.string.common_importance_required,
        Importance.Recommended to R.string.common_importance_recommended,
        Importance.Optional to R.string.common_importance_optional
    ).forEach { (importance, label) ->
        val group = ready.filter { it.importance == importance }
        if (group.isNotEmpty()) {
            SectionLabel(stringResource(label))
            SetupList(group)
        }
    }

    if (!showOemCallout) return
    SectionLabel(stringResource(R.string.g1_perm_section_phone))
    // Android has no API to check these OEM switches, so this stays a note, not a checklist row.
    CalloutCard(
        tone = CardTone.Tertiary,
        icon = Icons.Filled.Smartphone,
        title = stringResource(R.string.perm_oem_popup_title),
        body = stringResource(R.string.perm_oem_popup_desc)
    ) {
        FilledTonalButton(onClick = onOpenOemSettings, modifier = Modifier.padding(top = 8.dp)) {
            Text(stringResource(R.string.perm_oem_popup_button))
        }
    }
}

@Composable
private fun SetupList(items: List<SetupItem>) {
    SectionList {
        items.forEachIndexed { index, item ->
            if (index > 0) ListDivider()
            PermissionRow(
                icon = item.icon,
                title = item.title,
                reason = item.reason,
                state = item.state,
                importance = item.importance,
                actionLabel = if (item.done) null else item.actionLabel,
                onAction = if (item.done) null else item.onAction,
                secondaryActionLabel = item.confirmLabel.takeIf { item.state == PermissionState.Unverified },
                onSecondaryAction = item.onConfirm.takeIf { item.state == PermissionState.Unverified }
            )
        }
    }
}
