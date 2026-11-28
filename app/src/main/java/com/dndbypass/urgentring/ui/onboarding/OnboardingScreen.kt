package com.dndbypass.urgentring.ui.onboarding

import android.Manifest
import android.content.Context
import android.content.Intent
import android.content.res.Configuration
import android.os.Build
import android.provider.Settings
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.ActivityResultLauncher
import androidx.activity.result.contract.ActivityResultContracts
import androidx.annotation.StringRes
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.statusBarsPadding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.OpenInNew
import androidx.compose.material.icons.filled.BatteryChargingFull
import androidx.compose.material.icons.filled.Call
import androidx.compose.material.icons.filled.Contacts
import androidx.compose.material.icons.filled.Fullscreen
import androidx.compose.material.icons.filled.History
import androidx.compose.material.icons.filled.Layers
import androidx.compose.material.icons.filled.NotificationsActive
import androidx.compose.material.icons.filled.Shield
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
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.ProgressBarRangeInfo
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.progressBarRangeInfo
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.tooling.preview.Preview
import androidx.compose.ui.unit.dp
import androidx.lifecycle.viewmodel.compose.viewModel
import com.dndbypass.urgentring.R
import com.dndbypass.urgentring.permissions.PermissionsHelper
import com.dndbypass.urgentring.ui.common.BlockButton
import com.dndbypass.urgentring.ui.common.BottomActionBar
import com.dndbypass.urgentring.ui.common.CardTone
import com.dndbypass.urgentring.ui.common.IconTile
import com.dndbypass.urgentring.ui.common.Importance
import com.dndbypass.urgentring.ui.common.ImportanceBadge
import com.dndbypass.urgentring.ui.common.OnResumeEffect
import com.dndbypass.urgentring.ui.common.TileTone
import com.dndbypass.urgentring.ui.common.UrCard
import com.dndbypass.urgentring.ui.common.appDetailsSettingsIntent
import com.dndbypass.urgentring.ui.common.isPermissionGranted
import com.dndbypass.urgentring.ui.common.launchFirstAvailable
import com.dndbypass.urgentring.ui.theme.PillShape
import com.dndbypass.urgentring.ui.theme.UrgentRingTheme

private data class OnboardingStep(
    @StringRes val title: Int,
    @StringRes val description: Int,
    /** One line telling the user what Android will show next. Display only. */
    @StringRes val hint: Int,
    val icon: ImageVector,
    val importance: Importance,
    /** Label of the primary button. */
    @StringRes val actionLabel: Int,
    /** The step opens a Settings page (shows an external-link icon on the button). */
    val opensSettings: Boolean = false,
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
            title = R.string.g1_onb_screening_title,
            description = R.string.g1_onb_screening_desc,
            hint = R.string.g1_onb_screening_hint,
            icon = Icons.Filled.Shield,
            importance = Importance.Required,
            actionLabel = R.string.g1_onb_continue,
            isGranted = { PermissionsHelper.isCallScreeningRoleHeld(it) },
            launch = { settingsLauncher, _ ->
                settingsLauncher.launchFirstAvailable({ PermissionsHelper.requestCallScreeningRoleIntent(context) })
            }
        )
    )
    add(
        OnboardingStep(
            title = R.string.g1_onb_contacts_title,
            description = R.string.g1_onb_contacts_desc,
            hint = R.string.g1_onb_contacts_hint,
            icon = Icons.Filled.Contacts,
            importance = Importance.Required,
            actionLabel = R.string.g1_onb_allow,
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
                title = R.string.g1_onb_notifications_title,
                description = R.string.g1_onb_notifications_desc,
                hint = R.string.g1_onb_notifications_hint,
                icon = Icons.Filled.NotificationsActive,
                importance = Importance.Recommended,
                actionLabel = R.string.g1_onb_allow,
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
                title = R.string.g1_onb_fullscreen_title,
                description = R.string.g1_onb_fullscreen_desc,
                hint = R.string.g1_onb_fullscreen_hint,
                icon = Icons.Filled.Fullscreen,
                importance = Importance.Recommended,
                actionLabel = R.string.open_settings,
                opensSettings = true,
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
    // "Full-screen urgent alert" is on by default; this is what lets the call screen open while
    // another app is in front (skipped once granted).
    add(
        OnboardingStep(
            title = R.string.g1_onb_overlay_title,
            description = R.string.g1_onb_overlay_desc,
            hint = R.string.g1_onb_overlay_hint,
            icon = Icons.Filled.Layers,
            importance = Importance.Required,
            actionLabel = R.string.open_settings,
            opensSettings = true,
            isGranted = { PermissionsHelper.canDrawOverlays(it) },
            launch = { settingsLauncher, _ ->
                settingsLauncher.launchFirstAvailable(*PermissionsHelper.overlaySettingsIntents(context).toTypedArray())
            }
        )
    )
    add(
        OnboardingStep(
            title = R.string.g1_onb_answer_title,
            description = R.string.g1_onb_answer_desc,
            hint = R.string.g1_onb_phone_hint,
            icon = Icons.Filled.Call,
            importance = Importance.Optional,
            actionLabel = R.string.g1_onb_allow,
            isGranted = { isPermissionGranted(it, Manifest.permission.ANSWER_PHONE_CALLS) },
            launch = { _, permissionLauncher ->
                permissionLauncher.launch(Manifest.permission.ANSWER_PHONE_CALLS)
                true
            }
        )
    )
    add(
        OnboardingStep(
            title = R.string.g1_onb_callend_title,
            description = R.string.g1_onb_callend_desc,
            hint = R.string.g1_onb_phone_hint,
            icon = Icons.Filled.History,
            importance = Importance.Optional,
            actionLabel = R.string.g1_onb_allow,
            isGranted = { isPermissionGranted(it, Manifest.permission.READ_PHONE_STATE) },
            launch = { _, permissionLauncher ->
                permissionLauncher.launch(Manifest.permission.READ_PHONE_STATE)
                true
            }
        )
    )
    add(
        OnboardingStep(
            title = R.string.g1_onb_battery_title,
            description = R.string.g1_onb_battery_desc,
            hint = R.string.g1_onb_battery_hint,
            icon = Icons.Filled.BatteryChargingFull,
            importance = Importance.Recommended,
            actionLabel = R.string.g1_onb_allow,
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

    OnboardingStepContent(
        step = step,
        stepNumber = stepIndex + 1,
        stepCount = steps.size,
        isLastStep = isLastStep,
        onAllow = {
            launchedStep = stepIndex
            if (!step.launch(settingsLauncher, permissionLauncher)) {
                // Nothing on this ROM can handle the request; move on rather than crash or stall.
                onLaunchResult()
            }
        },
        onSkip = { advancePast(stepIndex) }
    )
}

@Composable
private fun OnboardingStepContent(
    step: OnboardingStep,
    stepNumber: Int,
    stepCount: Int,
    isLastStep: Boolean,
    onAllow: () -> Unit,
    onSkip: () -> Unit
) {
    val primaryLabel = if (isLastStep && !step.opensSettings) {
        stringResource(R.string.g1_onb_allow_finish)
    } else {
        stringResource(step.actionLabel)
    }
    Scaffold(
        topBar = { StepsTopBar(current = stepNumber, total = stepCount) },
        bottomBar = {
            BottomActionBar {
                Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(4.dp)) {
                    BlockButton(
                        text = primaryLabel,
                        onClick = onAllow,
                        icon = if (step.opensSettings) Icons.AutoMirrored.Filled.OpenInNew else null
                    )
                    TextButton(
                        onClick = onSkip,
                        modifier = Modifier
                            .fillMaxWidth()
                            .heightIn(min = 48.dp)
                    ) {
                        Text(stringResource(if (isLastStep) R.string.g1_onb_skip_finish else R.string.g1_onb_not_now))
                    }
                }
            }
        }
    ) { padding ->
        Column(
            modifier = Modifier
                .fillMaxSize()
                .padding(padding)
                .verticalScroll(rememberScrollState())
                .padding(start = 24.dp, end = 24.dp, top = 12.dp, bottom = 24.dp),
            verticalArrangement = Arrangement.spacedBy(16.dp)
        ) {
            IconTile(
                icon = step.icon,
                tone = TileTone.Primary,
                size = 96.dp,
                shape = RoundedCornerShape(30.dp)
            )
            Column(verticalArrangement = Arrangement.spacedBy(12.dp)) {
                ImportanceBadge(step.importance)
                Text(
                    stringResource(step.title),
                    style = MaterialTheme.typography.headlineSmall,
                    color = MaterialTheme.colorScheme.onSurface
                )
                Text(
                    stringResource(step.description),
                    style = MaterialTheme.typography.bodyLarge,
                    color = MaterialTheme.colorScheme.onSurfaceVariant
                )
            }
            UrCard(tone = CardTone.Low) {
                Text(
                    stringResource(R.string.g1_onb_next_title),
                    style = MaterialTheme.typography.titleSmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant
                )
                Text(
                    stringResource(step.hint),
                    style = MaterialTheme.typography.bodyMedium,
                    modifier = Modifier.padding(top = 8.dp)
                )
            }
        }
    }
}

/** `.steps`: one segment per step plus the "1 of 7" counter. */
@Composable
private fun StepsTopBar(current: Int, total: Int) {
    val counter = stringResource(R.string.common_steps_progress, current, total)
    val description = stringResource(R.string.g1_onb_steps_cd)
    Row(
        modifier = Modifier
            .fillMaxWidth()
            .statusBarsPadding()
            .heightIn(min = 64.dp)
            .padding(start = 24.dp, end = 20.dp),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(12.dp)
    ) {
        Row(
            modifier = Modifier
                .weight(1f)
                .semantics(mergeDescendants = true) {
                    contentDescription = description
                    progressBarRangeInfo = ProgressBarRangeInfo(current.toFloat(), 0f..total.toFloat(), total)
                },
            horizontalArrangement = Arrangement.spacedBy(4.dp)
        ) {
            repeat(total) { i ->
                Box(
                    Modifier
                        .weight(1f)
                        .height(4.dp)
                        .clip(PillShape)
                        .background(
                            if (i < current) MaterialTheme.colorScheme.primary
                            else MaterialTheme.colorScheme.surfaceContainerHighest
                        )
                )
            }
        }
        Text(
            counter,
            style = MaterialTheme.typography.labelLarge,
            color = MaterialTheme.colorScheme.onSurfaceVariant
        )
    }
}

@Preview(name = "Onboarding step light")
@Preview(name = "Onboarding step dark", uiMode = Configuration.UI_MODE_NIGHT_YES)
@Composable
private fun OnboardingStepPreview() {
    UrgentRingTheme {
        OnboardingStepContent(
            step = OnboardingStep(
                title = R.string.g1_onb_fullscreen_title,
                description = R.string.g1_onb_fullscreen_desc,
                hint = R.string.g1_onb_fullscreen_hint,
                icon = Icons.Filled.Fullscreen,
                importance = Importance.Recommended,
                actionLabel = R.string.open_settings,
                opensSettings = true,
                isGranted = { false },
                launch = { _, _ -> true }
            ),
            stepNumber = 4,
            stepCount = 7,
            isLastStep = false,
            onAllow = {},
            onSkip = {}
        )
    }
}
