package com.dndbypass.urgentring.screening

import android.content.Context
import android.media.AudioManager
import android.telephony.TelephonyManager
import com.dndbypass.urgentring.data.AppCoroutineScope
import com.dndbypass.urgentring.data.ContactLookup
import com.dndbypass.urgentring.data.DebugLogger
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.launch

/** Where the ringing call is: a normal SIM call, or a WhatsApp (VoIP) call. */
enum class CallSource { SIM, WHATSAPP }

/**
 * The urgent alert currently in progress. [id] is unique per alert within this process.
 * [voipKey] is the WhatsApp call notification's key (see VoipCallTracker), null for SIM calls.
 */
data class UrgentAlert(
    val id: Long,
    val callerName: String?,
    val callerNumber: String?,
    val userWasInCall: Boolean,
    val source: CallSource = CallSource.SIM,
    val voipKey: String? = null
)

/**
 * Process-wide owner of the urgent alert (sound, call screen, notification, call-state watch
 * and the safety-net timeout).
 *
 * Telecom binds a fresh UrgentCallScreeningService for each call and unbinds it right after
 * the screening response, so none of this can live in a service instance: an overlapping or
 * redialled call would otherwise stack a second player, save MAX as the "original" alarm
 * volume, or have the first call's timer cut the second alert short. Everything here is
 * keyed by the alert id, so a stale timer or listener from an earlier alert can never stop
 * a newer one. Timers run in the app-wide [AppCoroutineScope], not the service's scope.
 *
 * IncomingUrgentCallActivity observes [activeAlert] and closes itself when it becomes null.
 *
 * WhatsApp alerts ([CallSource.WHATSAPP]) are never watched for idle through telephony — a WhatsApp
 * call never makes the phone's call state RINGING, so CallStateWatcher's "never rang" timeout would
 * stop them at once. WhatsAppCallListener stops them instead ([stopVoipAlert]) when WhatsApp's
 * call notification goes away or turns into an ongoing call, with the same safety-net timeout.
 * An alarm-stream WhatsApp alert is still watched for a SIM call going OFFHOOK (the user answered
 * or placed a phone call), so it never keeps blaring into the user's ear during that call.
 */
object AlertController {
    // Safety-net ceiling in case CallStateWatcher can't run (e.g. READ_PHONE_STATE not
    // granted) — normally the watcher stops things sooner, as soon as the call is actually
    // answered or ends (or never rings at all).
    private const val ALERT_DURATION_MS = 45_000L

    // Lock order: soundLock, then lock — never the other way round.
    // [lock] guards the alert state below and is only ever held briefly, because stopAlert runs on
    // the main thread (Answer/Decline buttons, call-state callback).
    private val lock = Any()
    // [soundLock] serializes the slow sound work (MediaPlayer.prepare over several candidate
    // sounds, posting the notification / launching the call screen) and the matching restore,
    // so a restore can never interleave with a newer alert's start. Never taken on the main thread.
    private val soundLock = Any()
    private val _activeAlert = MutableStateFlow<UrgentAlert?>(null)
    val activeAlert: StateFlow<UrgentAlert?> = _activeAlert.asStateFlow()

    // Guarded by lock.
    private var nextId = 1L
    private var timeoutJob: Job? = null
    private var callStateWatcher: CallStateWatcher? = null
    private var notifier: FullScreenCallNotifier? = null

    /**
     * Whether the user is already on a call (cellular or VoIP). Call this while screening,
     * before the new call starts ringing, so the new call itself doesn't count.
     */
    fun isUserInCall(context: Context): Boolean {
        val audioManager = context.getSystemService(Context.AUDIO_SERVICE) as? AudioManager
        val mode = runCatching { audioManager?.mode }.getOrNull()
        if (mode == AudioManager.MODE_IN_CALL || mode == AudioManager.MODE_IN_COMMUNICATION) return true
        return CallStateWatcher.currentCallState(context) == TelephonyManager.CALL_STATE_OFFHOOK
    }

    /**
     * Starts (or, for an overlapping call, takes over) the urgent alert. Blocking work
     * (contact lookup, MediaPlayer.prepare), so call it off the main thread.
     *
     * When [userInCall] is true no max-volume alarm is played and no full-screen screen is
     * launched over the in-call UI — just a short in-call beep and a heads-up notification.
     * [fullScreen] is the "Full-screen urgent alert" setting (see FullScreenCallNotifier).
     *
     * Returns whether the alert actually sounded (alarm-stream ring or in-call beep).
     */
    fun startUrgentAlert(
        context: Context,
        ruleDisplayName: String?,
        rawNumber: String?,
        userInCall: Boolean,
        source: CallSource = CallSource.SIM,
        voipKey: String? = null,
        fullScreen: Boolean = true
    ): Boolean {
        val appContext = context.applicationContext
        val callerName = ruleDisplayName ?: ContactLookup.displayNameFor(appContext, rawNumber)

        synchronized(soundLock) {
            // 1. Publish the alert (brief, under the state lock).
            val (alert, previous, alertNotifier) = synchronized(lock) {
                timeoutJob?.cancel()
                timeoutJob = null
                val previousAlert = _activeAlert.value
                val newAlert = UrgentAlert(nextId++, callerName, rawNumber, userInCall, source, voipKey)
                // Published before the call screen launches, which shows this alert's details.
                _activeAlert.value = newAlert
                DebugLogger.log(
                    appContext,
                    "Urgent alert #${newAlert.id} starting source=$source userInCall=$userInCall " +
                        "replacing=${previousAlert?.id}"
                )
                Triple(newAlert, previousAlert, obtainNotifier(appContext))
            }

            // 2. The slow part, outside the state lock so stopAlert never waits for it.
            val audible: Boolean
            val shown: Boolean
            if (userInCall) {
                // Never leave an earlier alarm-stream alert playing over the conversation.
                if (previous != null) RingerOverrideManager.restore(appContext)
                audible = RingerOverrideManager.playInCallBeep(appContext)
                shown = alertNotifier.showInCallNotice(callerName, rawNumber, source)
            } else {
                audible = RingerOverrideManager.overrideForUrgentCall(appContext)
                shown = alertNotifier.show(alert, fullScreen)
            }
            DebugLogger.log(appContext, "Urgent alert #${alert.id} audible=$audible shown=$shown")

            // 3. Arm the timeout and watcher only if the alert is still the current one.
            // Starts are serialized by soundLock, so the only way it isn't is that it was
            // stopped (Answer/Decline, call ended) while the sound was being set up.
            var stoppedWhileStarting = false
            synchronized(lock) {
                if (_activeAlert.value?.id != alert.id) {
                    stoppedWhileStarting = true
                } else if (!audible && !shown) {
                    clearLocked(appContext, "nothing could be played or shown")
                    return false
                } else {
                    val alertId = alert.id
                    timeoutJob = AppCoroutineScope.io.launch {
                        delay(ALERT_DURATION_MS)
                        stopAlert(appContext, alertId, "Fixed timeout reached")
                    }
                    // Whichever fires first — the call being answered/ending (or never ringing), or
                    // the fixed timeout above as a safety net — stops the alert. A WhatsApp call is
                    // invisible to telephony; its listener stops the alert instead (see class doc).
                    if (source == CallSource.SIM) {
                        obtainWatcher(appContext).waitForIdle {
                            stopAlert(appContext, alertId, "Call answered, ended, or never rang")
                        }
                    } else if (!userInCall) {
                        // Replaces any watch a SIM alert this one replaced had armed. Only OFFHOOK
                        // counts: the user answered or placed a phone call over the alarm.
                        obtainWatcher(appContext).waitForOffhook {
                            stopVoipAlert(appContext, null, "SIM call went off-hook")
                        }
                    } else {
                        // The in-call beep is meant to play during a call; just drop any watch a
                        // replaced SIM alert had armed.
                        callStateWatcher?.stop()
                    }
                }
                Unit // keeps the if/else above a statement, not the lambda's result
            }
            if (stoppedWhileStarting) {
                // Roll back what started after the stop had already cleaned up.
                RingerOverrideManager.restore(appContext)
                alertNotifier.dismiss()
                DebugLogger.log(appContext, "Urgent alert #${alert.id} was stopped while starting — rolled back")
            }
            return audible
        }
    }

    /**
     * Stops the alert with [alertId], or whatever alert is active when [alertId] is null.
     * A stale id (an earlier alert's timer or listener) is ignored. Safe from any thread,
     * including the main thread: it never waits for a sound that is still being prepared.
     */
    fun stopAlert(context: Context, alertId: Long?, reason: String) {
        val appContext = context.applicationContext
        synchronized(lock) {
            val current = _activeAlert.value ?: return
            if (alertId != null && current.id != alertId) return
            clearLocked(appContext, reason)
        }
    }

    /**
     * Stops the active WhatsApp alert — only the one for WhatsApp call notification [voipKey], or
     * any WhatsApp alert when [voipKey] is null. Never stops a SIM alert. Safe from any thread.
     */
    fun stopVoipAlert(context: Context, voipKey: String?, reason: String) {
        val appContext = context.applicationContext
        synchronized(lock) {
            val current = _activeAlert.value ?: return
            if (current.source != CallSource.WHATSAPP) return
            if (voipKey != null && current.voipKey != voipKey) return
            clearLocked(appContext, reason)
        }
    }

    /**
     * Restores the alarm volume and removes the ongoing notification if the process died
     * while an alert was playing. Does nothing while an alert is active in this process.
     * Call early at process start (Application/service onCreate), off the main thread.
     */
    fun restoreIfProcessDied(context: Context) {
        val appContext = context.applicationContext
        synchronized(soundLock) {
            val alertNotifier = synchronized(lock) {
                if (_activeAlert.value != null) return
                obtainNotifier(appContext)
            }
            RingerOverrideManager.restoreStaleOverride(appContext)
            alertNotifier.dismiss()
        }
    }

    private fun clearLocked(appContext: Context, reason: String) {
        val current = _activeAlert.value
        timeoutJob?.cancel()
        timeoutJob = null
        callStateWatcher?.stop()
        obtainNotifier(appContext).dismiss()
        _activeAlert.value = null
        DebugLogger.log(appContext, "Urgent alert #${current?.id} stopped: $reason")
        // The sound is stopped off this thread (often the main thread): RingerOverrideManager may
        // still be busy preparing a player for an alert that is starting.
        AppCoroutineScope.io.launch { restoreSoundIfIdle(appContext) }
    }

    private fun restoreSoundIfIdle(appContext: Context) {
        synchronized(soundLock) {
            // A newer alert took over meanwhile and owns the sound now.
            val idle = synchronized(lock) { _activeAlert.value == null }
            if (idle) RingerOverrideManager.restore(appContext)
        }
    }

    private fun obtainWatcher(appContext: Context): CallStateWatcher =
        callStateWatcher ?: CallStateWatcher(appContext).also { callStateWatcher = it }

    private fun obtainNotifier(appContext: Context): FullScreenCallNotifier =
        notifier ?: FullScreenCallNotifier(appContext).also { notifier = it }
}
