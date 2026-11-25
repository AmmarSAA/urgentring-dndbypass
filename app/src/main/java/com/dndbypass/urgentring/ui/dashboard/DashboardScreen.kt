@file:OptIn(androidx.compose.material3.ExperimentalMaterial3Api::class)

package com.dndbypass.urgentring.ui.dashboard

import android.Manifest
import android.annotation.SuppressLint
import android.app.StatusBarManager
import android.content.ComponentName
import android.content.Context
import android.graphics.drawable.Icon as SystemIcon
import android.os.Build
import android.widget.Toast
import androidx.annotation.RequiresApi
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.selection.toggleable
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.HelpOutline
import androidx.compose.material.icons.filled.Close
import androidx.compose.material.icons.filled.Call
import androidx.compose.material.icons.filled.Favorite
import androidx.compose.material.icons.filled.History
import androidx.compose.material.icons.filled.LocationOn
import androidx.compose.material.icons.filled.NotificationsActive
import androidx.compose.material.icons.filled.PersonSearch
import androidx.compose.material.icons.filled.Shield
import androidx.compose.material.icons.filled.ToggleOn
import androidx.compose.material.icons.filled.Warning
import androidx.compose.material.icons.filled.WorkspacePremium
import com.dndbypass.urgentring.ui.plans.PlanBadge
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.Card
import androidx.compose.material3.CardDefaults
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Switch
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.TopAppBar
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
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.res.pluralStringResource
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.semantics.stateDescription
import androidx.compose.ui.unit.dp
import androidx.core.app.NotificationManagerCompat
import androidx.lifecycle.viewmodel.compose.viewModel
import com.dndbypass.urgentring.R
import com.dndbypass.urgentring.permissions.PermissionsHelper
import com.dndbypass.urgentring.tile.AddTileOutcome
import com.dndbypass.urgentring.tile.TileLogic
import com.dndbypass.urgentring.tile.UrgentRingTileService
import com.dndbypass.urgentring.ui.common.OnResumeEffect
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
        AlertDialog(
            onDismissRequest = { showRoleDialog = false },
            title = { Text("Call screening needed") },
            text = {
                Text(
                    "Urgent Ring can only see incoming calls while it is your phone's call-screening app. " +
                        "Until then no caller can ring through, so the feature stays off."
                )
            },
            confirmButton = {
                TextButton(onClick = {
                    showRoleDialog = false
                    enableAfterRoleGrant = true
                    val launched = roleLauncher.launchFirstAvailable({
                        PermissionsHelper.requestCallScreeningRoleIntent(context)
                    })
                    if (!launched) {
                        enableAfterRoleGrant = false
                        onOpenPermissions()
                    }
                }) { Text("Grant") }
            },
            dismissButton = {
                TextButton(onClick = { showRoleDialog = false }) { Text("Not now") }
            }
        )
    }

    Scaffold(topBar = { TopAppBar(title = { Text("Urgent Ring") }) }) { padding ->
        Column(
            modifier = Modifier
                .fillMaxSize()
                .padding(padding)
                .verticalScroll(rememberScrollState())
                .padding(16.dp),
            verticalArrangement = Arrangement.spacedBy(20.dp)
        ) {
            Card(
                modifier = Modifier.fillMaxWidth(),
                colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.primaryContainer)
            ) {
                Row(
                    modifier = Modifier
                        .fillMaxWidth()
                        .toggleable(value = featureEnabled, role = Role.Switch, onValueChange = ::onFeatureToggle)
                        .padding(16.dp),
                    horizontalArrangement = Arrangement.SpaceBetween,
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    Row(
                        modifier = Modifier.weight(1f),
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(12.dp)
                    ) {
                        Icon(Icons.Filled.NotificationsActive, contentDescription = null)
                        Column {
                            Text("Urgent Ring", style = MaterialTheme.typography.titleMedium)
                            Text(
                                when {
                                    !featureEnabled -> stringResource(R.string.dashboard_status_off)
                                    !roleHeld && whatsAppWorking -> stringResource(R.string.dashboard_status_whatsapp_only)
                                    !roleHeld -> stringResource(R.string.dashboard_status_missing_role)
                                    whatsAppWorking -> stringResource(R.string.dashboard_status_with_whatsapp)
                                    else -> stringResource(R.string.dashboard_status_ok)
                                },
                                style = MaterialTheme.typography.bodyMedium
                            )
                        }
                    }
                    // The whole row is the toggle (one TalkBack label: "Urgent Ring, switch, on").
                    Switch(checked = featureEnabled, onCheckedChange = null)
                }
            }

            if (featureEnabled && (!roleHeld || !contactsGranted || !notificationsEnabled || whatsAppNeedsAccess)) {
                NotReadyCard(
                    roleHeld = roleHeld,
                    contactsGranted = contactsGranted,
                    notificationsEnabled = notificationsEnabled,
                    whatsAppNeedsAccess = whatsAppNeedsAccess,
                    onFix = onOpenPermissions
                )
            }

            if (autoSharingCount > 0) {
                // Automatic location sharing must always be visible to the person whose location it is.
                Card(
                    modifier = Modifier
                        .fillMaxWidth()
                        .clickable(onClick = onOpenLocationShare),
                    colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.secondaryContainer)
                ) {
                    Row(
                        modifier = Modifier.padding(16.dp),
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(12.dp)
                    ) {
                        Icon(Icons.Filled.LocationOn, contentDescription = null)
                        Text(
                            pluralStringResource(R.plurals.dashboard_auto_sharing, autoSharingCount, autoSharingCount),
                            style = MaterialTheme.typography.bodyMedium
                        )
                    }
                }
            }

            DashboardSection(title = "Manage") {
                DashboardRow(Icons.Filled.PersonSearch, "Manage caller rules", onOpenRules)
                DashboardRow(Icons.Filled.History, "View call activity", onOpenActivityLog)
                DashboardRow(Icons.Filled.LocationOn, "Location sharing on missed calls", onOpenLocationShare)
                DashboardRow(Icons.Filled.Shield, "Permissions setup", onOpenPermissions)
            }

            DashboardSection(title = stringResource(R.string.dashboard_section_membership)) {
                Row(
                    modifier = Modifier
                        .fillMaxWidth()
                        .clickable(onClick = onOpenPlans)
                        .padding(horizontal = 16.dp, vertical = 14.dp),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(16.dp)
                ) {
                    Icon(
                        Icons.Filled.WorkspacePremium,
                        contentDescription = null,
                        modifier = Modifier.size(22.dp),
                        tint = MaterialTheme.colorScheme.primary
                    )
                    Column(modifier = Modifier.weight(1f)) {
                        Text(stringResource(R.string.dashboard_plans_row), style = MaterialTheme.typography.bodyLarge)
                        if (restoreSuggested) {
                            Text(
                                stringResource(R.string.dashboard_restore_hint),
                                style = MaterialTheme.typography.bodySmall,
                                color = MaterialTheme.colorScheme.error
                            )
                        }
                    }
                    PlanBadge(tier)
                }
            }

            DashboardSection(title = "Settings") {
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
                }
                WhatsAppCallsRow(
                    enabled = whatsAppCallsEnabled,
                    needsAccess = whatsAppNeedsAccess,
                    onToggle = ::onWhatsAppToggle,
                    // Through the disclosure again: access may have been revoked long after it was shown.
                    onGrantAccess = requestWhatsAppAccess
                )
                Row(
                    modifier = Modifier
                        .fillMaxWidth()
                        .toggleable(
                            value = countWithheldCallers,
                            role = Role.Switch,
                            onValueChange = viewModel::setCountWithheldCallers
                        )
                        .padding(horizontal = 16.dp, vertical = 14.dp),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(16.dp)
                ) {
                    Column(modifier = Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(4.dp)) {
                        Text("Count hidden / withheld numbers", style = MaterialTheme.typography.bodyLarge)
                        Text(
                            "Off (recommended): calls with no caller ID never count and never ring through. " +
                                "On: they count under the \"All callers\" rule, but every hidden caller shares " +
                                "one counter, so unrelated private or spam calls can add up and ring through.",
                            style = MaterialTheme.typography.bodySmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant
                        )
                    }
                    Switch(checked = countWithheldCallers, onCheckedChange = null)
                }
            }

            DashboardSection(title = "Support") {
                DashboardRow(Icons.AutoMirrored.Filled.HelpOutline, "Help & feedback", onOpenHelpFeedback)
                DashboardRow(Icons.Filled.Favorite, stringResource(R.string.support_dashboard_row), onOpenSupport)
            }

            Text(
                if (versionName.isNotEmpty()) "Urgent Ring — version $versionName" else "Urgent Ring",
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(top = 8.dp)
                    .clickable {
                        versionTapCount++
                        if (versionTapCount >= TAPS_TO_REVEAL_DEBUG_LOG) {
                            versionTapCount = 0
                            onOpenDebugLog()
                        }
                    }
            )
        }
    }
}

@Composable
private fun NotReadyCard(
    roleHeld: Boolean,
    contactsGranted: Boolean,
    notificationsEnabled: Boolean,
    whatsAppNeedsAccess: Boolean,
    onFix: () -> Unit
) {
    Card(
        modifier = Modifier.fillMaxWidth(),
        colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.errorContainer)
    ) {
        Column(modifier = Modifier.padding(16.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
            Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                Icon(Icons.Filled.Warning, contentDescription = null)
                Text("Not fully set up", style = MaterialTheme.typography.titleMedium)
            }
            if (!roleHeld) {
                Text(
                    "• Call screening is not granted (or another app took it) — no call can ring through.",
                    style = MaterialTheme.typography.bodyMedium
                )
            }
            if (!contactsGranted) {
                Text(
                    "• Contacts access is off — calls from people saved in your contacts can't be screened.",
                    style = MaterialTheme.typography.bodyMedium
                )
            }
            if (!notificationsEnabled) {
                Text(
                    "• Notifications are off — the incoming-call alert can't be shown.",
                    style = MaterialTheme.typography.bodyMedium
                )
            }
            if (whatsAppNeedsAccess) {
                Text(stringResource(R.string.dashboard_not_ready_notification_access), style = MaterialTheme.typography.bodyMedium)
            }
            Button(onClick = onFix) { Text("Fix in Permissions") }
        }
    }
}

@Composable
private fun WhatsAppCallsRow(
    enabled: Boolean,
    needsAccess: Boolean,
    onToggle: (Boolean) -> Unit,
    onGrantAccess: () -> Unit
) {
    // TalkBack: "On, Notification access off" rather than just "On" while access is missing.
    val accessOffState = stringResource(R.string.whatsapp_calls_state_access_off)
    Column {
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .toggleable(value = enabled, role = Role.Switch, onValueChange = onToggle)
                .then(if (needsAccess) Modifier.semantics { stateDescription = accessOffState } else Modifier)
                .padding(horizontal = 16.dp, vertical = 14.dp),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(16.dp)
        ) {
            Icon(
                Icons.Filled.Call,
                contentDescription = null,
                modifier = Modifier.size(22.dp),
                tint = MaterialTheme.colorScheme.primary
            )
            Column(modifier = Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(4.dp)) {
                Text(stringResource(R.string.whatsapp_calls_title), style = MaterialTheme.typography.bodyLarge)
                Text(
                    stringResource(R.string.whatsapp_calls_desc),
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant
                )
                if (needsAccess) {
                    Text(
                        stringResource(R.string.whatsapp_calls_access_missing),
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.error
                    )
                }
            }
            Switch(checked = enabled, onCheckedChange = null)
        }
        if (needsAccess) {
            TextButton(onClick = onGrantAccess, modifier = Modifier.padding(start = 54.dp, bottom = 4.dp)) {
                Text(stringResource(R.string.whatsapp_calls_grant_access))
            }
        }
    }
}

@Composable
private fun AddTileRow(onAdd: () -> Unit, onDismiss: () -> Unit) {
    Row(
        modifier = Modifier
            .fillMaxWidth()
            .clickable(
                role = Role.Button,
                onClickLabel = stringResource(R.string.add_qs_tile_title),
                onClick = onAdd
            )
            .padding(start = 16.dp, top = 6.dp, bottom = 6.dp, end = 4.dp),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(16.dp)
    ) {
        Icon(
            Icons.Filled.ToggleOn,
            contentDescription = null,
            modifier = Modifier.size(22.dp),
            tint = MaterialTheme.colorScheme.primary
        )
        Column(modifier = Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(2.dp)) {
            Text(stringResource(R.string.add_qs_tile_title), style = MaterialTheme.typography.bodyLarge)
            Text(
                stringResource(R.string.add_qs_tile_desc),
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant
            )
        }
        IconButton(onClick = onDismiss) {
            Icon(Icons.Filled.Close, contentDescription = stringResource(R.string.add_qs_tile_dismiss))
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

@Composable
private fun DashboardSection(title: String, content: @Composable () -> Unit) {
    Column(verticalArrangement = Arrangement.spacedBy(4.dp)) {
        Text(
            title,
            style = MaterialTheme.typography.labelLarge,
            color = MaterialTheme.colorScheme.primary,
            modifier = Modifier.padding(start = 4.dp, bottom = 4.dp)
        )
        Card(modifier = Modifier.fillMaxWidth()) {
            Column { content() }
        }
    }
}

@Composable
private fun DashboardRow(icon: ImageVector, label: String, onClick: () -> Unit) {
    Row(
        modifier = Modifier
            .fillMaxWidth()
            .clickable(onClick = onClick)
            .padding(horizontal = 16.dp, vertical = 14.dp),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(16.dp)
    ) {
        Icon(icon, contentDescription = null, modifier = Modifier.size(22.dp), tint = MaterialTheme.colorScheme.primary)
        Text(label, style = MaterialTheme.typography.bodyLarge)
    }
}

@Suppress("DEPRECATION")
private fun appVersionName(context: Context): String =
    runCatching { context.packageManager.getPackageInfo(context.packageName, 0).versionName }
        .getOrNull()
        .orEmpty()
