package com.dndbypass.urgentring.screening

import android.app.NotificationManager
import android.telecom.Call
import android.telecom.CallScreeningService
import android.telecom.TelecomManager
import com.dndbypass.urgentring.data.AppCoroutineScope
import com.dndbypass.urgentring.data.AppDatabase
import com.dndbypass.urgentring.data.DEFAULT_RULE_KEY
import com.dndbypass.urgentring.data.DebugLogger
import com.dndbypass.urgentring.data.PhoneNumberNormalizer
import com.dndbypass.urgentring.data.SettingsRepository
import com.dndbypass.urgentring.locationshare.LocationShareManager
import com.dndbypass.urgentring.permissions.PermissionsHelper
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineExceptionHandler
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.launch

/**
 * Bound by the system Telecom framework for every incoming call once the user has
 * granted this app the ROLE_CALL_SCREENING role. onScreenCall() runs before the call
 * rings and must respond quickly via respondToCall().
 *
 * We never disallow or reject a call here — calls under the threshold stay silent
 * only because the device's own ringer/DND state is already silent; they still show
 * up as a normal (if quiet) missed call. Calls at/above the threshold get a loud
 * alert played over the top via RingerOverrideManager, without changing the device's
 * ringer mode or Do Not Disturb state.
 *
 * Only the decision (settings + call-count lookup) runs before respondToCall(); the alert,
 * call screen and call-state watching start after it, in the app-wide scope via
 * AlertController, because Telecom unbinds (and may destroy) this service right after the
 * response. Telecom also binds a new instance per call, so nothing here holds alert state.
 */
class UrgentCallScreeningService : CallScreeningService() {

    // Only for the pre-response screening work; cancelled in onDestroy. Anything that must
    // outlive the binding (alert, timers, location watch, DB housekeeping) uses AppCoroutineScope.
    private val serviceScope = CoroutineScope(
        SupervisorJob() + Dispatchers.IO + CoroutineExceptionHandler { _, throwable ->
            DebugLogger.log(applicationContext, "Screening task failed: ${throwable.javaClass.simpleName}")
        }
    )
    private lateinit var callCounter: CallCounter
    private lateinit var settingsRepository: SettingsRepository
    private lateinit var locationShareManager: LocationShareManager

    override fun onCreate() {
        super.onCreate()
        val db = AppDatabase.get(applicationContext)
        settingsRepository = SettingsRepository(applicationContext)
        callCounter = CallCounter(db.callerRuleDao(), db.callEventDao(), settingsRepository)
        locationShareManager = LocationShareManager(applicationContext)
        DebugLogger.log(applicationContext, "Service created (fresh process or first bind)")
        // If the process died mid-alert, put the alarm volume back and clear the notification.
        AppCoroutineScope.io.launch { AlertController.restoreIfProcessDied(applicationContext) }
    }

    override fun onDestroy() {
        serviceScope.cancel()
        super.onDestroy()
    }

    override fun onScreenCall(callDetails: Call.Details) {
        // Outgoing calls can also be screened (for caller identification); never count them
        // or let them trigger anything.
        if (callDetails.callDirection != Call.Details.DIRECTION_INCOMING) {
            DebugLogger.log(applicationContext, "onScreenCall direction=${callDetails.callDirection} — not incoming, allowing")
            respondSafely(callDetails)
            return
        }

        // A restricted / unknown / payphone presentation is withheld even if the handle still
        // carries a (placeholder) number: only counted when "Count hidden / withheld numbers" is on.
        val presentationAllowed = callDetails.handlePresentation == TelecomManager.PRESENTATION_ALLOWED
        val rawNumber = callDetails.handle?.schemeSpecificPart?.takeIf { presentationAllowed }
        val normalized = PhoneNumberNormalizer.normalize(rawNumber)
        // Captured now, before this call starts ringing, so the new call itself doesn't count.
        val userInCall = AlertController.isUserInCall(applicationContext)
        val notificationManager = applicationContext.getSystemService(NotificationManager::class.java)
        DebugLogger.log(
            applicationContext,
            "onScreenCall number=$rawNumber normalized=$normalized presentation=${callDetails.handlePresentation} " +
                "userInCall=$userInCall " +
                "callScreeningRole=${PermissionsHelper.isCallScreeningRoleHeld(applicationContext)} " +
                "batteryExempt=${PermissionsHelper.isIgnoringBatteryOptimizations(applicationContext)} " +
                "interruptionFilter=${notificationManager.currentInterruptionFilter} (informational only, not touched)"
        )

        // Independent of the urgent-ring toggle below, and isolated so a failure here can
        // never affect the call or the urgent alert. App-scoped: it must outlive this binding.
        AppCoroutineScope.io.launch {
            runCatching { locationShareManager.watchCallIfEligible(callDetails) }.onFailure {
                DebugLogger.log(applicationContext, "LocationShare watch ERROR ${it.javaClass.simpleName}: ${it.message}")
            }
        }

        serviceScope.launch {
            val nowMillis = System.currentTimeMillis()
            var decision: ScreeningDecision? = null
            try {
                val featureOn = settingsRepository.featureEnabled.first()
                DebugLogger.log(applicationContext, "featureEnabled=$featureOn")
                if (featureOn) {
                    decision = callCounter.recordAndEvaluate(normalized, nowMillis)
                    DebugLogger.log(
                        applicationContext,
                        // Only non-identifying rule fields: names aren't masked by DebugLogger.
                        "decision shouldRingAudibly=${decision.shouldRingAudibly} " +
                            "rule=${decision.rule?.let { if (it.numberOrDefault == DEFAULT_RULE_KEY) "default" else "per-number" }} " +
                            "threshold=${decision.rule?.thresholdCalls} window=${decision.rule?.windowMinutes}"
                    )
                }
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                // Without this, an exception here would skip respondToCall() entirely
                // (see finally below) — logged so a real-device failure is visible.
                DebugLogger.log(applicationContext, "onScreenCall ERROR ${e.javaClass.simpleName}: ${e.message}")
            } finally {
                // Always respond, and respond before any alert work — an unanswered (or slow)
                // screening request delays the call or leaves it in limbo.
                respondSafely(callDetails)
            }

            val result = decision ?: return@launch
            AppCoroutineScope.io.launch { callCounter.pruneHistory(nowMillis) }
            if (result.shouldRingAudibly) {
                AppCoroutineScope.io.launch { startUrgentAlert(result, rawNumber, userInCall) }
            }
        }
    }

    private suspend fun startUrgentAlert(decision: ScreeningDecision, rawNumber: String?, userInCall: Boolean) {
        // The default "all callers" rule's own label ("All callers") isn't the caller's
        // identity — only pass a saved name for a per-number rule; AlertController falls
        // back to a contacts lookup, then finally just the number.
        val ruleDisplayName = decision.rule
            ?.takeIf { it.numberOrDefault != DEFAULT_RULE_KEY }
            ?.displayName
        val alertSounded = AlertController.startUrgentAlert(
            applicationContext,
            ruleDisplayName,
            rawNumber,
            userInCall,
            fullScreen = settingsRepository.fullScreenAlertEnabled.first()
        )
        DebugLogger.log(applicationContext, "alertSounded=$alertSounded")
        val eventId = decision.eventId
        if (alertSounded && eventId != null) {
            callCounter.markRingOverridden(eventId)
        }
    }

    private fun respondSafely(callDetails: Call.Details) {
        runCatching { respondToCall(callDetails, ALLOW_RESPONSE) }.onFailure {
            DebugLogger.log(applicationContext, "respondToCall FAILED ${it.javaClass.simpleName}: ${it.message}")
        }
    }

    companion object {
        private val ALLOW_RESPONSE = CallResponse.Builder()
            .setDisallowCall(false)
            .setRejectCall(false)
            .setSkipCallLog(false)
            .setSkipNotification(false)
            .build()
    }
}
