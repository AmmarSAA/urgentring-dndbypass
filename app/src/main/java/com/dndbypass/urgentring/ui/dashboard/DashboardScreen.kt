@file:OptIn(androidx.compose.material3.ExperimentalMaterial3Api::class)

package com.dndbypass.urgentring.ui.dashboard

import android.Manifest
import android.annotation.SuppressLint
import android.app.StatusBarManager
import android.content.ComponentName
import android.content.Context
import android.content.Intent
import android.graphics.drawable.Icon as SystemIcon
import android.os.Build
import android.provider.Settings
import android.widget.Toast
import androidx.annotation.RequiresApi
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.IntrinsicSize
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.HelpOutline
import androidx.compose.material.icons.filled.Favorite
import androidx.compose.material.icons.filled.History
import androidx.compose.material.icons.filled.LocationOn
import androidx.compose.material.icons.filled.People
import androidx.compose.material.icons.filled.PersonAdd
import androidx.compose.material.icons.filled.Shield
import androidx.compose.material.icons.filled.TaskAlt
import androidx.compose.material.icons.filled.WorkspacePremium
import com.dndbypass.urgentring.ui.plans.PlanBadge
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.TopAppBarDefaults
import androidx.compose.runtime.Composable
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.input.nestedscroll.nestedScroll
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.res.pluralStringResource
import androidx.compose.ui.unit.dp
import androidx.core.app.NotificationManagerCompat
import androidx.lifecycle.viewmodel.compose.viewModel
import com.dndbypass.urgentring.R
import com.dndbypass.urgentring.permissions.OemCompat
import com.dndbypass.urgentring.permissions.PermissionsHelper
import com.dndbypass.urgentring.tile.AddTileOutcome
import com.dndbypass.urgentring.tile.TileLogic
import com.dndbypass.urgentring.tile.UrgentRingTileService
import com.dndbypass.urgentring.ui.common.BrandTopAppBar
import com.dndbypass.urgentring.ui.common.ChevronTrailing
import com.dndbypass.urgentring.ui.common.IconTile
import com.dndbypass.urgentring.ui.common.ListDivider
import com.dndbypass.urgentring.ui.common.OnResumeEffect
import com.dndbypass.urgentring.ui.common.SectionLabel
import com.dndbypass.urgentring.ui.common.SectionList
import com.dndbypass.urgentring.ui.common.UrAlertDialog
import com.dndbypass.urgentring.ui.common.UrListItem
import com.dndbypass.urgentring.ui.common.isPermissionGranted
import com.dndbypass.urgentring.ui.common.launchFirstAvailable
import com.dndbypass.urgentring.ui.whatsapp.rememberWhatsAppAccessRequest

private const val TAPS_TO_REVEAL_DEBUG_LOG = 7

@Composable
fun DashboardScreen(
    onOpenRules: () -> Unit,
    onOpenActivityLog: () -> Unit,
    onOpenPermissions: () -> Unit,
    onOpenLocationShare: () -> Unit,
    onOpenDebugLog: () -> Unit,
    onOpenHelpFeedback: () -> Unit,
    onOpenSupport: () -> Unit,
    onOpenPlans: () -> Unit = {},
    viewModel: DashboardViewModel = viewModel()
) {
    val context = LocalContext.current
    val tier by viewModel.tier.collectAsState()
    val restoreSuggested by viewModel.restoreSuggested.collectAsState()
    val featureEnabled by viewModel.featureEnabled.collectAsState()
    val countWithheldCallers by viewModel.countWithheldCallers.collectAsState()
    val showAddTilePrompt by viewModel.showAddTilePrompt.collectAsState()
    val whatsAppCallsEnabled by viewModel.whatsAppCallsEnabled.collectAsState()
    val autoSharingCount by viewModel.autoSharingCount.collectAsState()
    var versionTapCount by remember { mutableIntStateOf(0) }
    val versionName = remember(context) { appVersionName(context) }
    var showHiddenNumbersInfo by rememberSaveable { mutableStateOf(false) }

    // Requirement status is re-read every time the screen resumes (e.g. back from Settings,
    // or another app took the call-screening role).
    var refreshTick by remember { mutableIntStateOf(0) }
    OnResumeEffect {
        refreshTick++
        viewModel.rebindWhatsAppListenerIfNeeded()
    }
    val roleHeld = remember(refreshTick) { PermissionsHelper.isCallScreeningRoleHeld(context) }
    val contactsGranted = remember(refreshTick) { isPermissionGranted(context, Manifest.permission.READ_CONTACTS) }
    val notificationsEnabled = remember(refreshTick) { NotificationManagerCompat.from(context).areNotificationsEnabled() }
    val notificationAccessGranted = remember(refreshTick) { PermissionsHelper.isNotificationListenerEnabled(context) }
    val whatsAppNeedsAccess = whatsAppCallsEnabled && !notificationAccessGranted
    val whatsAppWorking = whatsAppCallsEnabled && notificationAccessGranted
    val fullScreenAlertEnabled by viewModel.fullScreenAlertEnabled.collectAsState()
    val whatsAppListenerStopped by viewModel.whatsAppListenerStopped.collectAsState()
    // "Full-screen urgent alert" is on but the call screen can't open over other apps.
    val canDrawOverlays = remember(refreshTick) { PermissionsHelper.canDrawOverlays(context) }
    val overlayMissing = fullScreenAlertEnabled && !canDrawOverlays
    val listenerStopped = whatsAppListenerStopped && !whatsAppNeedsAccess

    // Fix for a stopped WhatsApp listener: on Xiaomi the Autostart page, elsewhere the battery
    // optimization exemption; on return, ask for the listener again.
    val listenerFixLauncher = rememberLauncherForActivityResult(ActivityResultContracts.StartActivityForResult()) {
        refreshTick++
        viewModel.rebindWhatsAppListenerAfterFix()
    }
    fun fixWhatsAppListener() {
        val candidates: List<() -> Intent> = if (OemCompat.isXiaomiFamily()) {
            OemCompat.autostartIntents(context)
        } else {
            listOf(
                { PermissionsHelper.ignoreBatteryOptimizationsIntent(context) },
                { Intent(Settings.ACTION_IGNORE_BATTERY_OPTIMIZATION_SETTINGS) },
                { PermissionsHelper.appInfoIntent(context) }
            )
        }
        if (!listenerFixLauncher.launchFirstAvailable(*candidates.toTypedArray())) onOpenPermissions()
    }

    // Notification access is sensitive: always through the disclosure first (shared with the
    // Permissions screen so neither path can skip it).
    val requestWhatsAppAccess = rememberWhatsAppAccessRequest(
        onEnable = { viewModel.setWhatsAppCallsEnabled(true) },
        onResult = { refreshTick++ },
        onNoSettingsPage = onOpenPermissions
    )

    fun onWhatsAppToggle(enable: Boolean) {
        when {
            !enable -> viewModel.setWhatsAppCallsEnabled(false)
            !PermissionsHelper.isNotificationListenerEnabled(context) -> requestWhatsAppAccess()
            else -> viewModel.setWhatsAppCallsEnabled(true)
        }
    }

    var showRoleDialog by rememberSaveable { mutableStateOf(false) }
    var enableAfterRoleGrant by rememberSaveable { mutableStateOf(false) }

    val roleLauncher = rememberLauncherForActivityResult(ActivityResultContracts.StartActivityForResult()) {
        refreshTick++
        if (enableAfterRoleGrant && PermissionsHelper.isCallScreeningRoleHeld(context)) {
            viewModel.setFeatureEnabled(true)
        }
        enableAfterRoleGrant = false
    }

    fun onFeatureToggle(enable: Boolean) {
        // With neither the call-screening role nor working WhatsApp calls nothing can ever ring
        // through, so don't let the switch claim it works — ask for the role first. (Same gate
        // as the Quick Settings tile, TileLogic.onClick.)
        val canRingThrough = PermissionsHelper.isCallScreeningRoleHeld(context) ||
            (whatsAppCallsEnabled && PermissionsHelper.isNotificationListenerEnabled(context))
        if (enable && !canRingThrough) {
            showRoleDialog = true
        } else {
            viewModel.setFeatureEnabled(enable)
        }
    }

    if (showRoleDialog) {
        UrAlertDialog(
            title = stringResource(R.string.g1_home_role_dialog_title),
            text = stringResource(R.string.g1_home_role_dialog_text),
            icon = Icons.Filled.Shield,
            confirmLabel = stringResource(R.string.g1_home_role_dialog_confirm),
            onConfirm = {
                showRoleDialog = false
                enableAfterRoleGrant = true
                val launched = roleLauncher.launchFirstAvailable({
                    PermissionsHelper.requestCallScreeningRoleIntent(context)
                })
                if (!launched) {
                    enableAfterRoleGrant = false
                    onOpenPermissions()
                }
            },
            dismissLabel = stringResource(R.string.g1_home_role_dialog_dismiss),
            onDismiss = { showRoleDialog = false }
        )
    }

    if (showHiddenNumbersInfo) {
        HiddenNumbersSheet(onDismiss = { showHiddenNumbersInfo = false })
    }

    val heroTone = homeHeroTone(
        featureEnabled = featureEnabled,
        roleHeld = roleHeld,
        whatsAppWorking = whatsAppWorking,
        contactsGranted = contactsGranted,
        notificationsEnabled = notificationsEnabled,
        whatsAppNeedsAccess = whatsAppNeedsAccess,
        whatsAppListenerStopped = listenerStopped,
        overlayMissing = overlayMissing
    )
    val heroBody = when {
        !featureEnabled -> stringResource(R.string.g1_home_body_off)
        !roleHeld && whatsAppWorking -> stringResource(R.string.dashboard_status_whatsapp_only)
        !roleHeld -> stringResource(R.string.dashboard_status_missing_role)
        whatsAppWorking -> stringResource(R.string.dashboard_status_with_whatsapp)
        else -> stringResource(R.string.dashboard_status_ok)
    }
    val missingCount = listOf(
        !roleHeld, !contactsGranted, !notificationsEnabled, whatsAppNeedsAccess, listenerStopped, overlayMissing
    ).count { it }

    val scrollBehavior = TopAppBarDefaults.pinnedScrollBehavior()

    Scaffold(
        modifier = Modifier.nestedScroll(scrollBehavior.nestedScrollConnection),
        topBar = { BrandTopAppBar(title = stringResource(R.string.g1_home_title), scrollBehavior = scrollBehavior) }
    ) { padding ->
        Column(
            modifier = Modifier
                .fillMaxSize()
                .padding(padding)
                .verticalScroll(rememberScrollState())
                .padding(start = 16.dp, end = 16.dp, top = 4.dp, bottom = 16.dp),
            verticalArrangement = Arrangement.spacedBy(12.dp)
        ) {
            HomeHero(
                tone = heroTone,
                body = heroBody,
                featureEnabled = featureEnabled,
                onFeatureToggle = ::onFeatureToggle
            )

            if (featureEnabled && missingCount > 0) {
                FinishSetupCard(
                    roleHeld = roleHeld,
                    contactsGranted = contactsGranted,
                    notificationsEnabled = notificationsEnabled,
                    whatsAppNeedsAccess = whatsAppNeedsAccess,
                    onFix = onOpenPermissions,
                    whatsAppListenerStopped = listenerStopped,
                    overlayMissing = overlayMissing
                )
            }

            if (autoSharingCount > 0) {
                // Automatic location sharing must always be visible to the person whose location it is.
                AutoSharingCard(
                    text = pluralStringResource(R.plurals.dashboard_auto_sharing, autoSharingCount, autoSharingCount),
                    onClick = onOpenLocationShare
                )
            }

            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .height(IntrinsicSize.Min),
                horizontalArrangement = Arrangement.spacedBy(12.dp)
            ) {
                QuickActionTile(
                    icon = Icons.Filled.PersonAdd,
                    title = stringResource(R.string.g1_home_quick_add),
                    subtitle = stringResource(R.string.g1_home_quick_add_sub),
                    onClick = onOpenRules,
                    modifier = Modifier
                        .weight(1f)
                        .fillMaxHeight()
                )
                QuickActionTile(
                    icon = Icons.Filled.TaskAlt,
                    title = stringResource(R.string.g1_home_quick_setup),
                    subtitle = if (missingCount > 0) {
                        pluralStringResource(R.plurals.g1_home_quick_setup_missing, missingCount, missingCount)
                    } else {
                        stringResource(R.string.g1_home_quick_setup_ok)
                    },
                    onClick = onOpenPermissions,
                    modifier = Modifier
                        .weight(1f)
                        .fillMaxHeight()
                )
            }

            Column {
                SectionLabel(stringResource(R.string.g1_home_section_features))
                SectionList {
                    UrListItem(
                        headline = stringResource(R.string.g1_home_rules),
                        supporting = stringResource(R.string.g1_home_rules_sub),
                        leading = { IconTile(Icons.Filled.People) },
                        trailing = { ChevronTrailing() },
                        onClick = onOpenRules
                    )
                    ListDivider()
                    UrListItem(
                        headline = stringResource(R.string.g1_home_activity),
                        supporting = stringResource(R.string.g1_home_activity_sub),
                        leading = { IconTile(Icons.Filled.History) },
                        trailing = { ChevronTrailing() },
                        onClick = onOpenActivityLog
                    )
                    ListDivider()
                    UrListItem(
                        headline = stringResource(R.string.g1_home_location),
                        supporting = stringResource(R.string.g1_home_location_sub),
                        leading = { IconTile(Icons.Filled.LocationOn) },
                        trailing = { ChevronTrailing() },
                        onClick = onOpenLocationShare
                    )
                    ListDivider()
                    UrListItem(
                        headline = stringResource(R.string.dashboard_plans_row),
                        // Restore hint is a real problem (a paid plan isn't applied), so it stays error-coloured.
                        supporting = null,
                        leading = { IconTile(Icons.Filled.WorkspacePremium) },
                        trailing = {
                            Row(verticalAlignment = Alignment.CenterVertically) {
                                PlanBadge(tier)
                                ChevronTrailing()
                            }
                        },
                        onClick = onOpenPlans
                    )
                    if (restoreSuggested) {
                        Text(
                            stringResource(R.string.dashboard_restore_hint),
                            style = MaterialTheme.typography.bodySmall,
                            color = MaterialTheme.colorScheme.error,
                            modifier = Modifier.padding(start = 72.dp, end = 16.dp, bottom = 12.dp)
                        )
                    }
                }
            }

            Column {
                SectionLabel(stringResource(R.string.g1_home_section_preferences))
                SectionList {
                    // showAddTilePrompt is only ever true on Android 13+ (see TileLogic).
                    if (showAddTilePrompt && Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
                        AddTileRow(
                            onAdd = {
                                requestAddTile(context) { outcome ->
                                    when (outcome) {
                                        AddTileOutcome.ADDED -> {
                                            viewModel.setQsTileAdded()
                                            Toast.makeText(context, R.string.add_qs_tile_added, Toast.LENGTH_SHORT).show()
                                        }
                                        AddTileOutcome.ALREADY_ADDED -> {
                                            viewModel.setQsTileAdded()
                                            Toast.makeText(context, R.string.add_qs_tile_already_added, Toast.LENGTH_SHORT).show()
                                        }
                                        AddTileOutcome.DECLINED -> viewModel.dismissAddTilePrompt()
                                        AddTileOutcome.FAILED ->
                                            Toast.makeText(context, R.string.add_qs_tile_failed, Toast.LENGTH_LONG).show()
                                    }
                                }
                            },
                            onDismiss = viewModel::dismissAddTilePrompt
                        )
                        ListDivider()
                    }
                    WhatsAppCallsRow(
                        enabled = whatsAppCallsEnabled,
                        needsAccess = whatsAppNeedsAccess,
                        onToggle = ::onWhatsAppToggle,
                        // Through the disclosure again: access may have been revoked long after it was shown.
                        onGrantAccess = requestWhatsAppAccess,
                        listenerStopped = listenerStopped,
                        onFix = ::fixWhatsAppListener
                    )
                    ListDivider()
                    HiddenNumbersRow(
                        checked = countWithheldCallers,
                        onCheckedChange = viewModel::setCountWithheldCallers,
                        onInfo = { showHiddenNumbersInfo = true }
                    )
                }
            }

            Column {
                SectionLabel(stringResource(R.string.g1_home_section_help))
                SectionList {
                    UrListItem(
                        headline = stringResource(R.string.g1_home_help),
                        supporting = stringResource(R.string.g1_home_help_sub),
                        leading = { IconTile(Icons.AutoMirrored.Filled.HelpOutline) },
                        trailing = { ChevronTrailing() },
                        onClick = onOpenHelpFeedback
                    )
                    ListDivider()
                    UrListItem(
                        headline = stringResource(R.string.support_dashboard_row),
                        supporting = stringResource(R.string.g1_home_support_sub),
                        leading = { IconTile(Icons.Filled.Favorite) },
                        trailing = { ChevronTrailing() },
                        onClick = onOpenSupport
                    )
                }
            }

            TextButton(
                onClick = {
                    versionTapCount++
                    if (versionTapCount >= TAPS_TO_REVEAL_DEBUG_LOG) {
                        versionTapCount = 0
                        onOpenDebugLog()
                    }
                },
                colors = ButtonDefaults.textButtonColors(contentColor = MaterialTheme.colorScheme.onSurfaceVariant),
                modifier = Modifier.align(Alignment.CenterHorizontally)
            ) {
                Text(
                    if (versionName.isNotEmpty()) {
                        stringResource(R.string.g1_home_version, versionName)
                    } else {
                        stringResource(R.string.g1_home_title)
                    },
                    style = MaterialTheme.typography.bodySmall
                )
            }
        }
    }
}

/**
 * Shows the system "Add tile to Quick Settings?" dialog. Must be called while the app is in the
 * foreground (it is: from a tap on the Dashboard). [onResult] runs on the main thread.
 */
@RequiresApi(Build.VERSION_CODES.TIRAMISU)
@SuppressLint("WrongConstant")
private fun requestAddTile(context: Context, onResult: (AddTileOutcome) -> Unit) {
    val statusBarManager = context.getSystemService(StatusBarManager::class.java)
    if (statusBarManager == null) {
        onResult(AddTileOutcome.FAILED)
        return
    }
    try {
        statusBarManager.requestAddTileService(
            ComponentName(context, UrgentRingTileService::class.java),
            context.getString(R.string.qs_tile_label),
            SystemIcon.createWithResource(context, R.drawable.ic_qs_tile),
            context.mainExecutor
        ) { resultCode -> onResult(TileLogic.addTileOutcome(resultCode)) }
    } catch (e: RuntimeException) {
        onResult(AddTileOutcome.FAILED)
    }
}

@Suppress("DEPRECATION")
private fun appVersionName(context: Context): String =
    runCatching { context.packageManager.getPackageInfo(context.packageName, 0).versionName }
        .getOrNull()
        .orEmpty()
