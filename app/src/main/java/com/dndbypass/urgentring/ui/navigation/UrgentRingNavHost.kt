package com.dndbypass.urgentring.ui.navigation

import android.net.Uri
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.platform.LocalContext
import androidx.lifecycle.Lifecycle
import androidx.navigation.NavBackStackEntry
import androidx.navigation.NavHostController
import androidx.navigation.compose.NavHost
import androidx.navigation.compose.composable
import androidx.navigation.compose.rememberNavController
import com.dndbypass.urgentring.data.SettingsRepository
import com.dndbypass.urgentring.ui.activitylog.ActivityLogScreen
import com.dndbypass.urgentring.ui.dashboard.DashboardScreen
import com.dndbypass.urgentring.ui.debuglog.DebugLogScreen
import com.dndbypass.urgentring.ui.donate.DonateScreen
import com.dndbypass.urgentring.ui.help.HelpFeedbackScreen
import com.dndbypass.urgentring.ui.locationshare.LocationShareScreen
import com.dndbypass.urgentring.ui.onboarding.OnboardingScreen
import com.dndbypass.urgentring.ui.permissions.PermissionsScreen
import com.dndbypass.urgentring.ui.rules.EditRuleScreen
import com.dndbypass.urgentring.ui.rules.NEW_RULE_KEY
import com.dndbypass.urgentring.ui.rules.RulesListScreen
import kotlinx.coroutines.flow.first

object Routes {
    const val ONBOARDING = "onboarding"
    const val DASHBOARD = "dashboard"
    const val RULES = "rules"
    const val EDIT_RULE = "rules/edit/{ruleKey}"
    const val ACTIVITY_LOG = "activity"
    const val PERMISSIONS = "permissions"
    const val DEBUG_LOG = "debug_log"
    const val HELP_FEEDBACK = "help_feedback"
    const val DONATE = "donate"
    const val LOCATION_SHARE = "location_share"

    // Rule keys are E.164 ("+92...") so encode them for the path segment.
    fun editRule(ruleKey: String) = "rules/edit/${Uri.encode(ruleKey)}"
}

private fun NavBackStackEntry.isResumed(): Boolean = lifecycle.currentState == Lifecycle.State.RESUMED

/**
 * Pops [entry] only while it is the resumed (top, interactive) screen and something sits
 * below it. A second tap on Back/Save while the exit transition is still running is
 * ignored instead of popping the screen underneath (or the start destination, which would
 * leave a blank NavHost).
 */
private fun NavHostController.popFrom(entry: NavBackStackEntry) {
    if (!entry.isResumed()) return
    if (previousBackStackEntry == null) return
    popBackStack()
}

/** Navigates from [entry] only while it is resumed, so double taps don't push twice. */
private fun NavHostController.navigateFrom(entry: NavBackStackEntry, route: String) {
    if (!entry.isResumed()) return
    navigate(route) { launchSingleTop = true }
}

@Composable
fun UrgentRingNavHost(navController: NavHostController = rememberNavController()) {
    val context = LocalContext.current
    val settingsRepository = remember(context) { SettingsRepository(context.applicationContext) }

    // The start destination is decided once (from the stored flag) and then kept fixed,
    // including across configuration changes, so finishing onboarding never rebuilds the
    // graph. Until it's known nothing is shown, so a first-time user never flashes the
    // Dashboard before landing on Onboarding.
    var startDestination by rememberSaveable { mutableStateOf<String?>(null) }
    LaunchedEffect(Unit) {
        if (startDestination == null) {
            val completed = settingsRepository.onboardingCompleted.first()
            startDestination = if (completed) Routes.DASHBOARD else Routes.ONBOARDING
        }
    }
    val start = startDestination ?: return

    NavHost(navController = navController, startDestination = start) {
        composable(Routes.ONBOARDING) {
            OnboardingScreen(
                onFinished = {
                    if (navController.currentDestination?.route == Routes.ONBOARDING) {
                        navController.navigate(Routes.DASHBOARD) {
                            popUpTo(Routes.ONBOARDING) { inclusive = true }
                            launchSingleTop = true
                        }
                    }
                }
            )
        }
        composable(Routes.DASHBOARD) { entry ->
            DashboardScreen(
                onOpenRules = { navController.navigateFrom(entry, Routes.RULES) },
                onOpenActivityLog = { navController.navigateFrom(entry, Routes.ACTIVITY_LOG) },
                onOpenPermissions = { navController.navigateFrom(entry, Routes.PERMISSIONS) },
                onOpenLocationShare = { navController.navigateFrom(entry, Routes.LOCATION_SHARE) },
                onOpenDebugLog = { navController.navigateFrom(entry, Routes.DEBUG_LOG) },
                onOpenHelpFeedback = { navController.navigateFrom(entry, Routes.HELP_FEEDBACK) },
                onOpenDonate = { navController.navigateFrom(entry, Routes.DONATE) }
            )
        }
        composable(Routes.RULES) { entry ->
            RulesListScreen(
                onAddRule = { navController.navigateFrom(entry, Routes.editRule(NEW_RULE_KEY)) },
                onEditRule = { key -> navController.navigateFrom(entry, Routes.editRule(key)) },
                onOpenPermissions = { navController.navigateFrom(entry, Routes.PERMISSIONS) },
                onBack = { navController.popFrom(entry) }
            )
        }
        composable(Routes.EDIT_RULE) { entry ->
            val ruleKey = entry.arguments?.getString("ruleKey") ?: NEW_RULE_KEY
            EditRuleScreen(ruleKey = ruleKey, onDone = { navController.popFrom(entry) })
        }
        composable(Routes.ACTIVITY_LOG) { entry ->
            ActivityLogScreen(onBack = { navController.popFrom(entry) })
        }
        composable(Routes.PERMISSIONS) { entry ->
            PermissionsScreen(onBack = { navController.popFrom(entry) })
        }
        composable(Routes.LOCATION_SHARE) { entry ->
            LocationShareScreen(onBack = { navController.popFrom(entry) })
        }
        composable(Routes.DEBUG_LOG) { entry ->
            DebugLogScreen(onBack = { navController.popFrom(entry) })
        }
        composable(Routes.HELP_FEEDBACK) { entry ->
            HelpFeedbackScreen(onBack = { navController.popFrom(entry) })
        }
        composable(Routes.DONATE) { entry ->
            DonateScreen(onBack = { navController.popFrom(entry) })
        }
    }
}
