@file:OptIn(androidx.compose.material3.ExperimentalMaterial3Api::class)

package com.dndbypass.urgentring.ui.dashboard

import android.Manifest
import android.content.Context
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
import androidx.compose.material.icons.filled.Favorite
import androidx.compose.material.icons.filled.History
import androidx.compose.material.icons.filled.LocationOn
import androidx.compose.material.icons.filled.NotificationsActive
import androidx.compose.material.icons.filled.PersonSearch
import androidx.compose.material.icons.filled.Shield
import androidx.compose.material.icons.filled.Warning
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.Card
import androidx.compose.material3.CardDefaults
import androidx.compose.material3.Icon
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
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.unit.dp
import androidx.core.app.NotificationManagerCompat
import androidx.lifecycle.viewmodel.compose.viewModel
import com.dndbypass.urgentring.permissions.PermissionsHelper
import com.dndbypass.urgentring.ui.common.OnResumeEffect
import com.dndbypass.urgentring.ui.common.isPermissionGranted
import com.dndbypass.urgentring.ui.common.launchFirstAvailable

private const val TAPS_TO_REVEAL_DEBUG_LOG = 7

@Composable
fun DashboardScreen(
    onOpenRules: () -> Unit,
    onOpenActivityLog: () -> Unit,
    onOpenPermissions: () -> Unit,
    onOpenLocationShare: () -> Unit,
    onOpenDebugLog: () -> Unit,
    onOpenHelpFeedback: () -> Unit,
    onOpenDonate: () -> Unit,
    viewModel: DashboardViewModel = viewModel()
) {
    val context = LocalContext.current
    val featureEnabled by viewModel.featureEnabled.collectAsState()
    val countWithheldCallers by viewModel.countWithheldCallers.collectAsState()
    var versionTapCount by remember { mutableIntStateOf(0) }
    val versionName = remember(context) { appVersionName(context) }

    // Requirement status is re-read every time the screen resumes (e.g. back from Settings,
    // or another app took the call-screening role).
    var refreshTick by remember { mutableIntStateOf(0) }
    OnResumeEffect { refreshTick++ }
    val roleHeld = remember(refreshTick) { PermissionsHelper.isCallScreeningRoleHeld(context) }
    val contactsGranted = remember(refreshTick) { isPermissionGranted(context, Manifest.permission.READ_CONTACTS) }
    val notificationsEnabled = remember(refreshTick) { NotificationManagerCompat.from(context).areNotificationsEnabled() }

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
        // Without the call-screening role nothing can ever ring through, so don't let the
        // switch claim it works — ask for the role first.
        if (enable && !PermissionsHelper.isCallScreeningRoleHeld(context)) {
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
                                    !featureEnabled -> "Feature is off"
                                    !roleHeld -> "Not working — call screening permission is missing"
                                    else -> "Repeat callers can ring through"
                                },
                                style = MaterialTheme.typography.bodyMedium
                            )
                        }
                    }
                    // The whole row is the toggle (one TalkBack label: "Urgent Ring, switch, on").
                    Switch(checked = featureEnabled, onCheckedChange = null)
                }
            }

            if (featureEnabled && (!roleHeld || !contactsGranted || !notificationsEnabled)) {
                NotReadyCard(
                    roleHeld = roleHeld,
                    contactsGranted = contactsGranted,
                    notificationsEnabled = notificationsEnabled,
                    onFix = onOpenPermissions
                )
            }

            DashboardSection(title = "Manage") {
                DashboardRow(Icons.Filled.PersonSearch, "Manage caller rules", onOpenRules)
                DashboardRow(Icons.Filled.History, "View call activity", onOpenActivityLog)
                DashboardRow(Icons.Filled.LocationOn, "Location sharing on missed calls", onOpenLocationShare)
                DashboardRow(Icons.Filled.Shield, "Permissions setup", onOpenPermissions)
            }

            DashboardSection(title = "Settings") {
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
                DashboardRow(Icons.Filled.Favorite, "Donate now", onOpenDonate)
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
            Button(onClick = onFix) { Text("Fix in Permissions") }
        }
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
