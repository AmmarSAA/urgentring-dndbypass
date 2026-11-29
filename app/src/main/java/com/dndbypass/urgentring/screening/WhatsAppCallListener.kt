package com.dndbypass.urgentring.screening

import com.dndbypass.urgentring.BuildConfig
import android.app.Notification
import android.app.PendingIntent
import android.app.Person
import android.content.ComponentName
import android.content.Context
import android.content.pm.PackageManager
import android.os.SystemClock
import android.service.notification.NotificationListenerService
import android.service.notification.StatusBarNotification
import androidx.core.os.BundleCompat
import com.dndbypass.urgentring.data.AppCoroutineScope
import com.dndbypass.urgentring.data.AppDatabase
import com.dndbypass.urgentring.data.DEFAULT_RULE_KEY
import com.dndbypass.urgentring.data.DebugLogger
import com.dndbypass.urgentring.data.SettingsRepository
import com.dndbypass.urgentring.data.VoipCallerHints
import com.dndbypass.urgentring.data.VoipCallerResolver
import com.dndbypass.urgentring.permissions.OemCompat
import com.dndbypass.urgentring.permissions.PermissionsHelper
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.launch

/**
 * Lets WhatsApp (and WhatsApp Business) voice/video calls ring through Silent/DND with the same
 * rules as SIM calls. WhatsApp has no API for this; the only on-device signal is its incoming-
 * call notification, so this listener needs the user to grant Notification access.
 *
 * Every app's notifications are delivered here, so anything not from WhatsApp is dropped on the
 * first line, and of WhatsApp's only call notifications are looked at — structurally (category,
 * CallStyle call type, full-screen intent, buttons), never by their localized text. Nothing is
 * stored except the per-caller call count every SIM call also gets, and nothing leaves the phone
 * except a family location share the user set up (below).
 *
 * Flow for a ringing call, mirroring UrgentCallScreeningService: capture whether the user is
 * already in a call, check the master switch and the WhatsApp switch, resolve the caller to a
 * rule (VoipCallerResolver), count it (CallCounter.recordAndEvaluateVoip), and if it crosses the
 * threshold start AlertController's alert as a [CallSource.WHATSAPP] alert. The alert stops when
 * the call notification is removed or becomes an ongoing call (answered, declined, ended), or on
 * AlertController's usual timeout.
 *
 * A WhatsApp call that rang and ended unanswered (see WhatsAppMissedCallLogic) from a number in
 * the Location sharing list with an automatic channel starts the same AutoLocationWorker as a
 * missed SIM call, when "Also after missed WhatsApp calls" is on (WhatsAppMissedCallHandler).
 * Every ringing call is tracked for that, even while the master ring-through switch is off.
 */
class WhatsAppCallListener : NotificationListenerService() {

    private lateinit var settingsRepository: SettingsRepository
    private lateinit var callCounter: CallCounter
    private lateinit var callerResolver: VoipCallerResolver
    // Watches the WhatsApp switch while connected (main thread only).
    private var settingJob: Job? = null

    override fun onCreate() {
        super.onCreate()
        val db = AppDatabase.get(applicationContext)
        settingsRepository = SettingsRepository(applicationContext)
        callCounter = CallCounter(db.callerRuleDao(), db.callEventDao(), settingsRepository)
        callerResolver = VoipCallerResolver(applicationContext, db.callerRuleDao())
    }

    override fun onListenerConnected() {
        super.onListenerConnected()
        VoipCallTracker.listenerConnected = true
        onConnectedResetBackoff(applicationContext)
        DebugLogger.log(applicationContext, "WhatsApp call listener connected")
        AppCoroutineScope.io.launch { AlertController.restoreIfProcessDied(applicationContext) }

        // Calls already ringing when we (re)connect were posted while we weren't listening and
        // may already have been counted before a rebind: track them so their removal stops an
        // alert, but never count them now. Calls that ended while we were away are dropped.
        val ringingNow = runCatching { activeNotifications }.getOrNull().orEmpty()
            .filter { it.packageName in WHATSAPP_PACKAGES && WhatsAppCallLogic.classify(factsOf(it)) == WhatsAppCallKind.INCOMING }
        // Calls that ended while we were away (EndCause.LISTENER_GAP) are never treated as missed:
        // how they ended is unknown.
        VoipCallTracker.retainOnly(ringingNow.map { it.key }.toSet()).forEach { endedKey ->
            AlertController.stopVoipAlert(applicationContext, endedKey, "WhatsApp call ended while the listener was away")
        }
        ringingNow.forEach { VoipCallTracker.onIncomingPosted(it.key, intentsOf(it.notification)) }

        // While the WhatsApp switch is off there is nothing to listen for: step back so no
        // notifications are delivered to the app at all. Turning it on asks for a rebind.
        settingJob?.cancel()
        settingJob = AppCoroutineScope.io.launch {
            settingsRepository.whatsAppCallsEnabled.distinctUntilChanged().collect { enabled ->
                if (!enabled) {
                    DebugLogger.log(applicationContext, "WhatsApp calls are off — unbinding the listener")
                    runCatching { requestUnbind() }
                }
            }
        }
    }

    override fun onListenerDisconnected() {
        VoipCallTracker.listenerConnected = false
        settingJob?.cancel()
        settingJob = null
        DebugLogger.log(applicationContext, "WhatsApp call listener disconnected")
        // Some OEM skins (MIUI) drop listeners under memory/battery pressure; ask to come back
        // when the user still wants WhatsApp calls (an intentional unbind leaves it off). Any
        // alert still sounding meanwhile ends on AlertController's timeout.
        AppCoroutineScope.io.launch {
            if (settingsRepository.whatsAppCallsEnabled.first()) requestRebind(applicationContext)
        }
        super.onListenerDisconnected()
    }

    override fun onDestroy() {
        settingJob?.cancel()
        super.onDestroy()
    }

    // Runs on the main thread for every notification of every app: keep the non-WhatsApp path
    // to one set lookup.
    override fun onNotificationPosted(sbn: StatusBarNotification) {
        if (sbn.packageName !in WHATSAPP_PACKAGES) return
        val facts = factsOf(sbn)
        val action = WhatsAppCallLogic.postedAction(facts, VoipCallTracker.isRinging(sbn.key))
        if (BuildConfig.DEBUG && facts.category == WhatsAppCallLogic.CATEGORY_CALL) {
            // Debug builds only: proves whether call notifications reach the listener at all.
            DebugLogger.log(
                applicationContext,
                "WA posted pkg=${sbn.packageName} callType=${facts.callType} fsi=${facts.hasFullScreenIntent} " +
                    "actions=${facts.actionCount} chrono=${facts.showsChronometer} -> $action"
            )
        }
        // WhatsApp's own missed-call notice: the positive sign a removed ringing call was missed
        // (not answered on a linked device). Structural check only; the text is never read.
        if (action == PostedAction.IGNORE || action == PostedAction.STOP_THIS_CALL) {
            val n = sbn.notification
            if (WhatsAppMissedCallLogic.isMissedCallNotice(n.category, n.channelId)) {
                VoipCallTracker.recordMissedNotice(
                    MissedCallNotice(
                        postedElapsed = SystemClock.elapsedRealtime(),
                        shortcutId = n.shortcutId,
                        title = n.extras?.getCharSequence(Notification.EXTRA_TITLE)?.toString()
                    )
                )
                DebugLogger.log(applicationContext, "WhatsApp missed-call notice seen")
            } else if (BuildConfig.DEBUG && VoipCallTracker.hasTrackedOrRecentCall()) {
                // Debug builds only, structure only: helps confirm how this WhatsApp version marks missed calls.
                DebugLogger.log(applicationContext, "WA non-call posted category=${n.category} channel=${n.channelId}")
            }
        }
        when (action) {
            PostedAction.NEW_INCOMING_CALL -> {
                // Captured now, before this call's own ringing could change the audio mode.
                val userInCall = AlertController.isUserInCall(applicationContext)
                val hints = hintsOf(sbn.notification)
                // Tracked for missed-call detection too (in memory only, until it stops ringing).
                VoipCallTracker.onIncomingPosted(
                    sbn.key,
                    intentsOf(sbn.notification),
                    TrackedCall(
                        startedElapsed = SystemClock.elapsedRealtime(),
                        startedWallMillis = System.currentTimeMillis(),
                        hints = hints,
                        userInCallAtStart = userInCall
                    )
                )
                logStructure(sbn, facts, userInCall)
                AppCoroutineScope.io.launch {
                    runCatching { handleIncomingCall(sbn.key, hints, userInCall) }.onFailure {
                        DebugLogger.log(applicationContext, "WhatsApp call ERROR ${it.javaClass.simpleName}: ${it.message}")
                    }
                }
            }
            // An update of a call that is already counted.
            PostedAction.UPDATE_RINGING -> VoipCallTracker.onIncomingPosted(sbn.key, intentsOf(sbn.notification))
            PostedAction.STOP_THIS_CALL -> {
                val ended = VoipCallTracker.end(sbn.key)
                AlertController.stopVoipAlert(applicationContext, sbn.key, "WhatsApp call notification replaced")
                ended?.call?.let { WhatsAppMissedCallHandler.onEnded(applicationContext, it, EndCause.REPLACED_BY_NON_CALL) }
            }
            PostedAction.STOP_ALL_WHATSAPP_ALERTS -> {
                // A call in progress: no call ringing now (or whose ring just ended) counts as missed.
                VoipCallTracker.markAllInProgress()
                VoipCallTracker.forget(sbn.key)
                // Answered here, or the user is placing a WhatsApp call:
                // either way no WhatsApp alert should keep sounding.
                AlertController.stopVoipAlert(applicationContext, null, "WhatsApp call answered, or an outgoing call")
            }
            PostedAction.IGNORE -> Unit
        }
    }

    override fun onNotificationRemoved(sbn: StatusBarNotification) {
        if (sbn.packageName !in WHATSAPP_PACKAGES) return
        val ended = VoipCallTracker.end(sbn.key) ?: return
        AlertController.stopVoipAlert(
            applicationContext, sbn.key, "WhatsApp call notification removed (answered, declined or ended)"
        )
        // Missed, or answered? WhatsAppMissedCallHandler waits a moment for an ongoing call to show.
        ended.call?.let { WhatsAppMissedCallHandler.onEnded(applicationContext, it, EndCause.REMOVED) }
    }

    private suspend fun handleIncomingCall(key: String, hints: VoipCallerHints, userInCall: Boolean) {
        val featureOn = settingsRepository.featureEnabled.first()
        val whatsAppOn = settingsRepository.whatsAppCallsEnabled.first()
        DebugLogger.log(applicationContext, "WhatsApp incoming call featureEnabled=$featureOn whatsAppCalls=$whatsAppOn")
        if (!featureOn || !whatsAppOn) return

        val nowMillis = System.currentTimeMillis()
        val caller = callerResolver.resolve(hints)
        val decision = callCounter.recordAndEvaluateVoip(caller.ruleNumberKey, caller.countKey, nowMillis)
        AppCoroutineScope.io.launch { callCounter.pruneHistory(nowMillis) }
        DebugLogger.log(
            applicationContext,
            // Never the caller's name or key: DebugLogger only masks digits.
            "WhatsApp decision shouldRingAudibly=${decision.shouldRingAudibly} " +
                "identity=${identityKind(caller.ruleNumberKey, caller.countKey)} " +
                "rule=${decision.rule?.let { if (it.numberOrDefault == DEFAULT_RULE_KEY) "default" else "per-number" }} " +
                "threshold=${decision.rule?.thresholdCalls} window=${decision.rule?.windowMinutes}"
        )
        if (!decision.shouldRingAudibly) return
        if (!VoipCallTracker.isRinging(key)) {
            DebugLogger.log(applicationContext, "WhatsApp call stopped ringing before the alert — not alerting")
            return
        }

        // Same as UrgentCallScreeningService: the "All callers" label isn't the caller's identity.
        val ruleDisplayName = decision.rule
            ?.takeIf { it.numberOrDefault != DEFAULT_RULE_KEY }
            ?.displayName
        val alertSounded = AlertController.startUrgentAlert(
            applicationContext,
            ruleDisplayName ?: caller.displayName,
            caller.ruleNumberKey,
            userInCall,
            CallSource.WHATSAPP,
            key,
            fullScreen = settingsRepository.fullScreenAlertEnabled.first()
        )
        // The call may have been answered or ended while the sound was being set up.
        if (!VoipCallTracker.isRinging(key)) {
            AlertController.stopVoipAlert(applicationContext, key, "WhatsApp call ended while the alert was starting")
        }
        DebugLogger.log(applicationContext, "WhatsApp alertSounded=$alertSounded")
        val eventId = decision.eventId
        if (alertSounded && eventId != null) callCounter.markRingOverridden(eventId)
    }

    private fun logStructure(sbn: StatusBarNotification, facts: CallNotificationFacts, userInCall: Boolean) {
        val n = sbn.notification
        DebugLogger.log(
            applicationContext,
            "WhatsApp incoming call notification business=${sbn.packageName != "com.whatsapp"} " +
                "category=${facts.category} callType=${facts.callType} fullScreen=${facts.hasFullScreenIntent} " +
                "actions=${facts.actionCount} declineIntent=${intentsOf(n).declineIntent != null} " +
                "channel=${n.channelId} userInCall=$userInCall listenerConnected=${VoipCallTracker.listenerConnected}"
        )
    }

    companion object {
        private const val EXTRA_CALL_TYPE = "android.callType"
        private const val EXTRA_CALL_PERSON = "android.callPerson"
        private const val EXTRA_DECLINE_INTENT = "android.declineIntent"

        fun componentName(context: Context) = ComponentName(context, WhatsAppCallListener::class.java)

        /**
         * Asks the system to bind the listener again (after an OEM killed it, or once the WhatsApp
         * switch is turned on). Only does anything when Notification access is granted.
         */
        fun requestRebind(context: Context) {
            if (!PermissionsHelper.isNotificationListenerEnabled(context)) return
            VoipCallTracker.markRebindRequested()
            runCatching { NotificationListenerService.requestRebind(componentName(context)) }.onFailure {
                DebugLogger.log(context, "WhatsApp listener requestRebind FAILED ${it.javaClass.simpleName}")
            }
        }

        // Guarded by rebindLock.
        private val rebindLock = Any()
        private var followUpJob: Job? = null

        private const val REBIND_PREFS = "whatsapp_listener_rebind"
        private const val PREF_LAST_FORCE_WALL = "last_force_wall"
        private const val PREF_FORCE_FAILURES = "force_failures"

        private fun rebindPrefs(context: Context) =
            context.applicationContext.getSharedPreferences(REBIND_PREFS, Context.MODE_PRIVATE)

        /** The listener connected: the next disconnect starts the force-rebind back-off from 5 minutes again. */
        fun onConnectedResetBackoff(context: Context) {
            runCatching { rebindPrefs(context).edit().putInt(PREF_FORCE_FAILURES, 0).apply() }
        }

        /**
         * Rebinds if the WhatsApp switch is on but the listener isn't connected (e.g. after MIUI
         * killed it, at process start, after boot or an app update). If the normal request hasn't
         * connected it 10 s later, tries [forceRebind], with a back-off stored across process
         * restarts (5 min, doubling to 6 h while it keeps failing), and never while MIUI's
         * Autostart is off (it can't succeed until the user allows it).
         */
        fun rebindIfNeeded(context: Context, whatsAppCallsEnabled: Boolean) {
            if (!whatsAppCallsEnabled || VoipCallTracker.listenerConnected) return
            if (!PermissionsHelper.isNotificationListenerEnabled(context)) return
            val appContext = context.applicationContext
            requestRebind(appContext)
            synchronized(rebindLock) {
                if (followUpJob?.isActive == true) return
                followUpJob = AppCoroutineScope.io.launch {
                    delay(FORCE_REBIND_WAIT_MS)
                    val stillWanted = SettingsRepository(appContext).whatsAppCallsEnabled.first() &&
                        PermissionsHelper.isNotificationListenerEnabled(appContext)
                    if (!stillWanted) return@launch
                    val state = VoipCallTracker.listenerState.value
                    val autostartBlocked = ListenerHealth.autostartBlocked(
                        xiaomiFamily = OemCompat.isXiaomiFamily(),
                        state = OemCompat.autostartState(appContext),
                        userConfirmed = SettingsRepository(appContext).miuiAutostartConfirmed.first()
                    )
                    val prefs = rebindPrefs(appContext)
                    val nowWall = System.currentTimeMillis()
                    val force = synchronized(rebindLock) {
                        val lastForce = prefs.getLong(PREF_LAST_FORCE_WALL, 0L).takeIf { it > 0L }
                        val failures = prefs.getInt(PREF_FORCE_FAILURES, 0)
                        ListenerHealth.shouldForceRebindPersisted(
                            connected = state.connected,
                            nowElapsed = SystemClock.elapsedRealtime(),
                            lastRebindElapsed = state.lastRebindRequestElapsed,
                            nowWallMillis = nowWall,
                            lastForceWallMillis = lastForce,
                            consecutiveFailures = failures,
                            autostartBlocked = autostartBlocked,
                            waitMs = FORCE_REBIND_WAIT_MS
                        ).also {
                            // Counted as failed until onListenerConnected resets it.
                            if (it) prefs.edit().putLong(PREF_LAST_FORCE_WALL, nowWall).putInt(PREF_FORCE_FAILURES, failures + 1).apply()
                        }
                    }
                    if (autostartBlocked && !state.connected) {
                        DebugLogger.log(appContext, "WhatsApp listener not connected — Autostart is off on this phone, not forcing a rebind")
                    }
                    if (force) forceRebind(appContext)
                }
            }
        }

        /**
         * Toggles the listener component off and on (DONT_KILL_APP), which makes the system's
         * NotificationManagerService drop and rebind it: a known workaround when an OEM skin
         * keeps refusing the plain [requestRebind]. Use only through [rebindIfNeeded].
         */
        fun forceRebind(context: Context) {
            val pm = context.packageManager
            val component = componentName(context)
            DebugLogger.log(context, "WhatsApp listener still disconnected — toggling the component to force a rebind")
            runCatching {
                pm.setComponentEnabledSetting(component, PackageManager.COMPONENT_ENABLED_STATE_DISABLED, PackageManager.DONT_KILL_APP)
                pm.setComponentEnabledSetting(component, PackageManager.COMPONENT_ENABLED_STATE_ENABLED, PackageManager.DONT_KILL_APP)
            }.onFailure {
                DebugLogger.log(context, "WhatsApp listener force rebind FAILED ${it.javaClass.simpleName}")
                // Never leave the listener disabled.
                runCatching {
                    pm.setComponentEnabledSetting(component, PackageManager.COMPONENT_ENABLED_STATE_ENABLED, PackageManager.DONT_KILL_APP)
                }
            }
            requestRebind(context)
        }

        private const val FORCE_REBIND_WAIT_MS = 10_000L
        private const val USER_FIX_WAIT_MS = 2_500L

        /**
         * The user just came back from the page that fixes the listener (MIUI Autostart, battery
         * exemption, Notification access). MIUI remembers its earlier refusal, so a plain
         * [requestRebind] often isn't enough until the app restarts: if the listener hasn't
         * connected after a short wait and Autostart is now allowed, toggle the component right
         * away, skipping the background back-off (this is a user action, not a retry loop).
         */
        fun rebindAfterUserFix(context: Context, whatsAppCallsEnabled: Boolean) {
            if (!whatsAppCallsEnabled || VoipCallTracker.listenerConnected) return
            if (!PermissionsHelper.isNotificationListenerEnabled(context)) return
            val appContext = context.applicationContext
            requestRebind(appContext)
            AppCoroutineScope.io.launch {
                delay(USER_FIX_WAIT_MS)
                if (VoipCallTracker.listenerConnected) return@launch
                val blocked = ListenerHealth.autostartBlocked(
                    xiaomiFamily = OemCompat.isXiaomiFamily(),
                    state = OemCompat.autostartState(appContext),
                    userConfirmed = SettingsRepository(appContext).miuiAutostartConfirmed.first()
                )
                if (blocked) {
                    DebugLogger.log(appContext, "WhatsApp listener: back from the fix page but Autostart is still off")
                    return@launch
                }
                synchronized(rebindLock) {
                    rebindPrefs(appContext).edit().putLong(PREF_LAST_FORCE_WALL, System.currentTimeMillis()).apply()
                }
                forceRebind(appContext)
            }
        }

        private fun factsOf(sbn: StatusBarNotification): CallNotificationFacts {
            val n = sbn.notification
            val extras = n.extras
            return CallNotificationFacts(
                packageName = sbn.packageName,
                category = n.category,
                template = extras?.getString(Notification.EXTRA_TEMPLATE),
                callType = callTypeOf(n),
                hasFullScreenIntent = n.fullScreenIntent != null,
                actionCount = n.actions?.size ?: 0,
                showsChronometer = extras?.getBoolean(Notification.EXTRA_SHOW_CHRONOMETER) == true,
                isGroupSummary = (n.flags and Notification.FLAG_GROUP_SUMMARY) != 0
            )
        }

        private fun callTypeOf(n: Notification): Int? =
            n.extras?.takeIf { it.containsKey(EXTRA_CALL_TYPE) }?.getInt(EXTRA_CALL_TYPE)

        private fun intentsOf(n: Notification): WhatsAppCallIntents = WhatsAppCallIntents(
            fullScreenIntent = n.fullScreenIntent,
            contentIntent = n.contentIntent,
            declineIntent = n.extras?.let { runCatching { BundleCompat.getParcelable(it, EXTRA_DECLINE_INTENT, PendingIntent::class.java) }.getOrNull() }
        )

        private fun hintsOf(n: Notification): VoipCallerHints {
            val extras = n.extras
            val persons = buildList {
                extras?.let { e ->
                    runCatching { BundleCompat.getParcelable(e, EXTRA_CALL_PERSON, Person::class.java) }.getOrNull()?.let(::add)
                    runCatching { BundleCompat.getParcelableArrayList(e, Notification.EXTRA_PEOPLE_LIST, Person::class.java) }
                        .getOrNull()?.let(::addAll)
                }
            }
            @Suppress("DEPRECATION") // EXTRA_PEOPLE: still filled by some builds alongside EXTRA_PEOPLE_LIST
            val legacyPeople = runCatching { extras?.getStringArray(Notification.EXTRA_PEOPLE) }.getOrNull().orEmpty()
            val title = extras?.getCharSequence(Notification.EXTRA_TITLE)?.toString()
                ?: persons.firstNotNullOfOrNull { it.name?.toString() }
            return VoipCallerHints(
                title = title,
                personUris = persons.mapNotNull { it.uri } + legacyPeople,
                personKeys = persons.mapNotNull { it.key },
                shortcutId = n.shortcutId
            )
        }

        private fun identityKind(ruleNumberKey: String?, countKey: String?) = when {
            ruleNumberKey != null -> "number"
            countKey != null -> "name"
            else -> "none"
        }
    }
}
