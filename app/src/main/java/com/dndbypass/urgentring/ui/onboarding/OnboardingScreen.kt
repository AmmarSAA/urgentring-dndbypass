package com.dndbypass.urgentring.ui.onboarding

import android.Manifest
import android.content.Context
import android.content.Intent
import android.os.Build
import android.provider.Settings
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.ActivityResultLauncher
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.BatteryChargingFull
import androidx.compose.material.icons.filled.Call
import androidx.compose.material.icons.filled.Fullscreen
import androidx.compose.material.icons.filled.History
import androidx.compose.material.icons.filled.NotificationsActive
import androidx.compose.material.icons.filled.PersonSearch
import androidx.compose.material.icons.filled.Shield
import androidx.compose.material3.Button
import androidx.compose.material3.Icon
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import androidx.lifecycle.viewmodel.compose.viewModel
import com.dndbypass.urgentring.permissions.PermissionsHelper
import com.dndbypass.urgentring.ui.common.OnResumeEffect
import com.dndbypass.urgentring.ui.common.appDetailsSettingsIntent
import com.dndbypass.urgentring.ui.common.isPermissionGranted
import com.dndbypass.urgentring.ui.common.launchFirstAvailable

private data class OnboardingStep(
    val title: String,
    val description: String,
    val icon: ImageVector,
    /** Already satisfied, so the step is skipped (checked live, e.g. after returning from Settings). */
    val isGranted: (Context) -> Boolean,
    /** Returns false if nothing could be launched (the step is then simply advanced). */
    val launch: (
        settingsLauncher: ActivityResultLauncher<Intent>,
        permissionLauncher: ActivityResultLauncher<String>
    ) -> Boolean
)

private fun buildOnboardingSteps(context: Context): List<OnboardingStep> = buildList {
    add(
        OnboardingStep(
            title = "Call screening",
            description = "Lets Urgent Ring see incoming caller numbers before the phone rings, " +
                "so it can detect repeat callers. This is the core permission the app needs to work.",
            icon = Icons.Filled.Shield,
            isGranted = { PermissionsHelper.isCallScreeningRoleHeld(it) },
            launch = { settingsLauncher, _ ->
                settingsLauncher.launchFirstAvailable({ PermissionsHelper.requestCallScreeningRoleIntent(context) })
            }
        )
    )
    add(
        OnboardingStep(
            title = "Contacts",
            description = "Required for rules on people saved in your contacts: Android only lets a " +
                "call-screening app see calls from saved contacts if it has Contacts access. Without it, " +
                "only unknown numbers can ring through. Also used to show the caller's saved name.",
            icon = Icons.Filled.PersonSearch,
            isGranted = { isPermissionGranted(it, Manifest.permission.READ_CONTACTS) },
            launch = { _, permissionLauncher ->
                permissionLauncher.launch(Manifest.permission.READ_CONTACTS)
                true
            }
        )
    )
    if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
        add(
            OnboardingStep(
                title = "Notifications",
                description = "Needed to show the full-screen incoming-call alert when a repeat caller rings " +
                    "through, and the \"tap to send your location\" prompt after a missed call.",
                icon = Icons.Filled.NotificationsActive,
                isGranted = { isPermissionGranted(it, Manifest.permission.POST_NOTIFICATIONS) },
                launch = { _, permissionLauncher ->
                    permissionLauncher.launch(Manifest.permission.POST_NOTIFICATIONS)
                    true
                }
            )
        )
    }
    if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.UPSIDE_DOWN_CAKE) {
        add(
            OnboardingStep(
                title = "Full-screen alerts",
                description = "Lets the incoming-call screen show over your lock screen, like a real call.",
                icon = Icons.Filled.Fullscreen,
                isGranted = { PermissionsHelper.canUseFullScreenIntent(it) },
                launch = { settingsLauncher, _ ->
                    settingsLauncher.launchFirstAvailable(
                        { PermissionsHelper.fullScreenIntentSettingsIntent(context) },
                        { appDetailsSettingsIntent(context) }
                    )
                }
            )
        )
    }
    add(
        OnboardingStep(
            title = "Answer/end calls",
            description = "Lets the incoming-call screen's Answer/Decline buttons act on the real call.",
            icon = Icons.Filled.Call,
            isGranted = { isPermissionGranted(it, Manifest.permission.ANSWER_PHONE_CALLS) },
            launch = { _, permissionLauncher ->
                permissionLauncher.launch(Manifest.permission.ANSWER_PHONE_CALLS)
                true
            }
        )
    )
    add(
        OnboardingStep(
            title = "Detect when the call ends",
            description = "Lets Urgent Ring stop the alert as soon as you answer or the call ends, " +
                "instead of always waiting out a fixed timer.",
            icon = Icons.Filled.History,
            isGranted = { isPermissionGranted(it, Manifest.permission.READ_PHONE_STATE) },
            launch = { _, permissionLauncher ->
                permissionLauncher.launch(Manifest.permission.READ_PHONE_STATE)
                true
            }
        )
    )
    add(
        OnboardingStep(
            title = "Battery optimization exemption",
            description = "Keeps the call-screening service reliable on phones that aggressively kill background apps.",
            icon = Icons.Filled.BatteryChargingFull,
            isGranted = { PermissionsHelper.isIgnoringBatteryOptimizations(it) },
            launch = { settingsLauncher, _ ->
                settingsLauncher.launchFirstAvailable(
                    { PermissionsHelper.ignoreBatteryOptimizationsIntent(context) },
                    { Intent(Settings.ACTION_IGNORE_BATTERY_OPTIMIZATION_SETTINGS) },
                    { appDetailsSettingsIntent(context) }
                )
            }
        )
    )
}

/**
 * Walks a first-time user through every permission the app can use, one at a time, right
 * after install — rather than leaving them to discover the Permissions screen on their own
 * and wonder why the feature doesn't work. Steps that are already granted are skipped.
 * Declining a step just skips it (everything can be granted later from the Permissions
 * screen); RingerOverrideManager and friends degrade gracefully when a permission is
 * missing. Location is deliberately not requested here: it is only asked for from the
 * Location sharing screen, after its prominent disclosure.
 *
 * The current step survives rotation and process death (e.g. MIUI killing the app while a
 * Settings page is open), so the user never has to repeat earlier steps.
 */
@Composable
fun OnboardingScreen(onFinished: () -> Unit, viewModel: OnboardingViewModel = viewModel()) {
    val context = LocalContext.current
    val steps = remember { buildOnboardingSteps(context) }
    var stepIndex by rememberSaveable { mutableIntStateOf(0) }
    // Index of the step whose permission dialog / Settings page is currently open, so its
    // result advances from that step even if ON_RESUME already moved past it.
    var launchedStep by rememberSaveable { mutableIntStateOf(-1) }

    fun firstPendingFrom(index: Int): Int {
        var i = index.coerceAtLeast(0)
        while (i < steps.size && steps[i].isGranted(context)) i++
        return i
    }

    fun advancePast(index: Int) {
        stepIndex = maxOf(stepIndex, firstPendingFrom(index + 1))
    }

    fun onLaunchResult() {
        val from = if (launchedStep >= 0) launchedStep else stepIndex
        launchedStep = -1
        advancePast(from)
    }

    val settingsLauncher = rememberLauncherForActivityResult(
        ActivityResultContracts.StartActivityForResult()
    ) { onLaunchResult() }
    val permissionLauncher = rememberLauncherForActivityResult(
        ActivityResultContracts.RequestPermission()
    ) { onLaunchResult() }

    // Skip steps that are already satisfied: on first show, and whenever the user returns
    // to the app (they may have granted something from Settings directly).
    OnResumeEffect {
        if (stepIndex < steps.size) stepIndex = firstPendingFrom(stepIndex)
    }

    LaunchedEffect(stepIndex) {
        if (stepIndex >= steps.size) {
            viewModel.markCompleted()
            onFinished()
        }
    }

    if (stepIndex >= steps.size) return

    val step = steps[stepIndex]
    val isLastStep = firstPendingFrom(stepIndex + 1) >= steps.size

    Scaffold { padding ->
        Column(
            modifier = Modifier
                .fillMaxSize()
                .padding(padding)
                .verticalScroll(rememberScrollState())
                .padding(24.dp),
            verticalArrangement = Arrangement.spacedBy(32.dp)
        ) {
            Column(verticalArrangement = Arrangement.spacedBy(24.dp)) {
                LinearProgressIndicator(
                    progress = { (stepIndex + 1f) / steps.size },
                    modifier = Modifier.fillMaxWidth()
                )
                Text(
                    "Step ${stepIndex + 1} of ${steps.size}",
                    style = MaterialTheme.typography.labelLarge,
                    color = MaterialTheme.colorScheme.primary
                )
                Column(
                    modifier = Modifier.fillMaxWidth().padding(top = 32.dp),
                    horizontalAlignment = Alignment.CenterHorizontally,
                    verticalArrangement = Arrangement.spacedBy(16.dp)
                ) {
                    Icon(
                        step.icon,
                        contentDescription = null,
                        modifier = Modifier.size(64.dp),
                        tint = MaterialTheme.colorScheme.primary
                    )
                    Text(step.title, style = MaterialTheme.typography.headlineSmall)
                    Text(
                        step.description,
                        style = MaterialTheme.typography.bodyLarge,
                        textAlign = TextAlign.Center
                    )
                }
            }

            Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                Button(
                    onClick = {
                        launchedStep = stepIndex
                        if (!step.launch(settingsLauncher, permissionLauncher)) {
                            // Nothing on this ROM can handle the request; move on rather than crash or stall.
                            onLaunchResult()
                        }
                    },
                    modifier = Modifier.fillMaxWidth()
                ) {
                    Text("Allow")
                }
                TextButton(onClick = { advancePast(stepIndex) }, modifier = Modifier.fillMaxWidth()) {
                    Text(if (isLastStep) "Finish" else "Skip for now")
                }
            }
        }
    }
}
