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
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.ArrowBack
import androidx.compose.material3.Button
import androidx.compose.material3.Card
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Text
import androidx.compose.material3.TopAppBar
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
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.unit.dp
import androidx.core.app.NotificationManagerCompat
import com.dndbypass.urgentring.R
import com.dndbypass.urgentring.data.AppCoroutineScope
import com.dndbypass.urgentring.data.SettingsRepository
import com.dndbypass.urgentring.permissions.PermissionsHelper
import com.dndbypass.urgentring.screening.WhatsAppCallListener
import com.dndbypass.urgentring.ui.common.OnResumeEffect
import com.dndbypass.urgentring.ui.common.appDetailsSettingsIntent
import com.dndbypass.urgentring.ui.common.appNotificationSettingsIntent
import com.dndbypass.urgentring.ui.common.isPermanentlyDenied
import com.dndbypass.urgentring.ui.common.isPermissionGranted
import com.dndbypass.urgentring.ui.common.launchFirstAvailable
import com.dndbypass.urgentring.ui.whatsapp.rememberWhatsAppAccessRequest
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.launch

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

    fun runtimeButtonLabel(permission: String) = if (permission in permanentlyDenied) "Open settings" else "Grant"

    Scaffold(
        topBar = {
            TopAppBar(
                title = { Text("Permissions") },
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
            key(refreshTick) {
                PermissionCard(
                    title = "Call screening",
                    description = "Lets Urgent Ring see incoming caller numbers before the phone rings. " +
                        "Only one app can hold this role; if another app takes it, grant it here again.",
                    granted = PermissionsHelper.isCallScreeningRoleHeld(context),
                    onRequest = {
                        settingsLauncher.launchFirstAvailable({ PermissionsHelper.requestCallScreeningRoleIntent(context) })
                    }
                )
                PermissionCard(
                    title = "Contacts",
                    description = "Required for rules on people saved in your contacts: Android only lets a " +
                        "call-screening app see calls from saved contacts if it has Contacts access. " +
                        "Without it, only unknown numbers can ring through. Also used to show caller names.",
                    granted = isPermissionGranted(context, Manifest.permission.READ_CONTACTS),
                    buttonLabel = runtimeButtonLabel(Manifest.permission.READ_CONTACTS),
                    onRequest = { requestRuntime(Manifest.permission.READ_CONTACTS) }
                )
                PermissionCard(
                    title = "Notifications",
                    description = "Needed for the full-screen incoming-call alert and the \"tap to send your " +
                        "location\" prompt after a missed call. Without it these are silently dropped.",
                    granted = NotificationManagerCompat.from(context).areNotificationsEnabled(),
                    buttonLabel = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
                        runtimeButtonLabel(Manifest.permission.POST_NOTIFICATIONS)
                    } else {
                        "Open settings"
                    },
                    onRequest = {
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
                PermissionCard(
                    title = "Battery optimization exemption",
                    description = "Keeps the call-screening service reliable on phones that aggressively kill background apps.",
                    granted = PermissionsHelper.isIgnoringBatteryOptimizations(context),
                    onRequest = {
                        settingsLauncher.launchFirstAvailable(
                            { PermissionsHelper.ignoreBatteryOptimizationsIntent(context) },
                            { Intent(Settings.ACTION_IGNORE_BATTERY_OPTIMIZATION_SETTINGS) },
                            { appDetailsSettingsIntent(context) }
                        )
                    }
                )
                PermissionCard(
                    title = "Full-screen alerts",
                    description = "Lets Urgent Ring show a full-screen incoming-call style alert over the lock screen.",
                    granted = PermissionsHelper.canUseFullScreenIntent(context),
                    onRequest = {
                        settingsLauncher.launchFirstAvailable(
                            { PermissionsHelper.fullScreenIntentSettingsIntent(context) },
                            { appDetailsSettingsIntent(context) }
                        )
                    }
                )
                PermissionCard(
                    title = "Answer/end calls",
                    description = "Lets the incoming-call screen's Answer/Decline buttons act on the real call.",
                    granted = isPermissionGranted(context, Manifest.permission.ANSWER_PHONE_CALLS),
                    buttonLabel = runtimeButtonLabel(Manifest.permission.ANSWER_PHONE_CALLS),
                    onRequest = { requestRuntime(Manifest.permission.ANSWER_PHONE_CALLS) }
                )
                PermissionCard(
                    title = "Detect when the call ends",
                    description = "Lets Urgent Ring stop the alert as soon as the call is answered or ends, " +
                        "instead of always waiting out a fixed timer.",
                    granted = isPermissionGranted(context, Manifest.permission.READ_PHONE_STATE),
                    buttonLabel = runtimeButtonLabel(Manifest.permission.READ_PHONE_STATE),
                    onRequest = { requestRuntime(Manifest.permission.READ_PHONE_STATE) }
                )
                // Only needed for WhatsApp calls, so only shown once the user opted in (or already
                // granted it). The button goes through the same prominent disclosure as the
                // Dashboard switch, never straight to the system page.
                if (whatsAppCallsEnabled || PermissionsHelper.isNotificationListenerEnabled(context)) {
                    PermissionCard(
                        title = stringResource(R.string.perm_notification_access_title),
                        description = notificationAccessDescription,
                        granted = PermissionsHelper.isNotificationListenerEnabled(context),
                        buttonLabel = stringResource(R.string.open_settings),
                        onRequest = requestWhatsAppAccess
                    )
                }
                OemBackgroundPopupCard(
                    onOpenAppSettings = {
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
private fun OemBackgroundPopupCard(onOpenAppSettings: () -> Unit) {
    Card(modifier = Modifier.fillMaxWidth()) {
        Column(modifier = Modifier.padding(16.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
            Text(stringResource(R.string.perm_oem_popup_title), style = MaterialTheme.typography.titleMedium)
            Text(stringResource(R.string.perm_oem_popup_desc), style = MaterialTheme.typography.bodyMedium)
            Button(onClick = onOpenAppSettings) { Text(stringResource(R.string.perm_oem_popup_button)) }
        }
    }
}

@Composable
private fun PermissionCard(
    title: String,
    description: String,
    granted: Boolean,
    buttonLabel: String = "Grant",
    onRequest: () -> Unit
) {
    Card(modifier = Modifier.fillMaxWidth()) {
        Column(modifier = Modifier.padding(16.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
            Text(title, style = MaterialTheme.typography.titleMedium)
            Text(description, style = MaterialTheme.typography.bodyMedium)
            Row {
                Text(if (granted) "Granted" else "Not granted", style = MaterialTheme.typography.labelLarge)
            }
            if (!granted) {
                Button(onClick = onRequest) { Text(buttonLabel) }
            }
        }
    }
}
