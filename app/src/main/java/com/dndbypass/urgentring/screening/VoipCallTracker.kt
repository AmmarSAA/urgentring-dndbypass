package com.dndbypass.urgentring.screening

import android.app.ActivityOptions
import android.app.PendingIntent
import android.content.Context
import android.os.Build
import android.os.Bundle
import android.os.SystemClock
import com.dndbypass.urgentring.data.DebugLogger
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update

/** WhatsApp's own PendingIntents for one ringing call, taken from its call notification. */
data class WhatsAppCallIntents(
    val fullScreenIntent: PendingIntent?,
    val contentIntent: PendingIntent?,
    val declineIntent: PendingIntent?
)

/**
 * Process-wide memory of the WhatsApp calls that are ringing right now, keyed by the call
 * notification's key (StatusBarNotification.key), like AlertController holds the alert.
 *
 * WhatsApp posts and then updates the same call notification several times while one call
 * rings; only the first post of a key is a new call ([onIncomingPosted] returns true once), so
 * one call is counted once. The key is forgotten when the notification goes away or turns into
 * an ongoing call, so the next call (which may reuse the key) counts again.
 *
 * Nothing here is persisted: only the notification key, WhatsApp's PendingIntents and, for
 * missed-call detection, a [TrackedCall] (when it started, the caller hints from the
 * notification, whether the user was in a call or tapped Answer/Decline), in memory, for as long
 * as the call rings.
 */
object VoipCallTracker {
    private val lock = Any()

    private class Entry(var intents: WhatsAppCallIntents, var call: TrackedCall?)

    // Guarded by lock.
    private val ringing = HashMap<String, Entry>()

    // When a WhatsApp call in progress was last seen (elapsedRealtime). Guarded by lock.
    private var lastInProgressElapsed: Long? = null

    // When this process started (SystemClock.elapsedRealtime), for ListenerHealth's grace period.
    @Volatile var processStartElapsed: Long = SystemClock.elapsedRealtime()
        private set

    private val _listenerState = MutableStateFlow(ListenerState(false, processStartElapsed, 0L))

    /** Whether WhatsAppCallListener is bound by the system, and since when. */
    val listenerState: StateFlow<ListenerState> = _listenerState.asStateFlow()

    /** Whether WhatsAppCallListener is currently connected (bound by the system). */
    var listenerConnected: Boolean
        get() = _listenerState.value.connected
        set(value) {
            _listenerState.update {
                if (it.connected == value) it else it.copy(connected = value, changedAtElapsed = SystemClock.elapsedRealtime())
            }
        }

    /** Records that the app just asked the system to rebind the listener (restarts the grace period). */
    fun markRebindRequested() {
        val now = SystemClock.elapsedRealtime()
        _listenerState.update { it.copy(lastRebindRequestElapsed = now) }
    }

    /** Called from Application.onCreate, as early as possible. */
    fun markProcessStart(elapsed: Long) {
        processStartElapsed = elapsed
    }

    /**
     * Records that [key] is a ringing WhatsApp call (refreshing its intents on every update).
     * Returns true only for the first post of the call — the one that should be counted.
     * [call] is stored on the first post only (later updates keep the original start time);
     * null for a call first seen after a listener gap, which then can never count as missed.
     */
    fun onIncomingPosted(key: String, intents: WhatsAppCallIntents, call: TrackedCall? = null): Boolean = synchronized(lock) {
        val existing = ringing[key]
        if (existing == null) {
            ringing[key] = Entry(intents, call)
            true
        } else {
            existing.intents = intents
            false
        }
    }

    /** Forgets [key]; returns whether it was a ringing call being tracked. */
    fun forget(key: String): Boolean = synchronized(lock) { ringing.remove(key) != null }

    /**
     * Forgets [key] and returns what is known about it for missed-call detection: null if it
     * wasn't a tracked ringing call, else an [Ended] whose call may be null (first seen after a
     * listener gap).
     */
    fun end(key: String): Ended? = synchronized(lock) {
        ringing.remove(key)?.let {
            lastEndedElapsed = SystemClock.elapsedRealtime()
            Ended(it.call)
        }
    }

    // When a tracked ringing call last ended (elapsedRealtime). Guarded by lock.
    private var lastEndedElapsed: Long? = null

    /** A call is ringing, or one ended in the last 30 s (debug logging of what WhatsApp posts next). */
    fun hasTrackedOrRecentCall(nowElapsed: Long = SystemClock.elapsedRealtime()): Boolean = synchronized(lock) {
        ringing.isNotEmpty() || lastEndedElapsed?.let { nowElapsed - it < 30_000L } == true
    }

    data class Ended(val call: TrackedCall?)

    /** The user tapped Answer or Decline for [key] on Urgent Ring's own screen: never a miss. */
    fun markInteracted(key: String?) {
        if (key == null) return
        synchronized(lock) { ringing[key]?.let { e -> e.call = e.call?.copy(interacted = true) } }
    }

    // Recent WhatsApp missed-call notices (elapsedRealtime + who), newest last. Guarded by lock.
    private val missedNotices = ArrayDeque<MissedCallNotice>()

    /**
     * WhatsApp posted what looks like its own missed-call notice (see
     * WhatsAppMissedCallLogic.isMissedCallNotice): the positive signal a removed ringing call
     * was really missed. Kept for a minute, in memory only.
     */
    fun recordMissedNotice(notice: MissedCallNotice) {
        synchronized(lock) {
            missedNotices.addLast(notice)
            while (missedNotices.size > MAX_NOTICES ||
                (missedNotices.isNotEmpty() && notice.postedElapsed - missedNotices.first().postedElapsed > NOTICE_KEEP_MS)
            ) {
                missedNotices.removeFirst()
            }
        }
    }

    fun missedNotices(): List<MissedCallNotice> = synchronized(lock) { missedNotices.toList() }

    private const val MAX_NOTICES = 16
    private const val NOTICE_KEEP_MS = 60_000L

    /**
     * A WhatsApp call in progress was seen on THIS phone (answered here, or an outgoing call).
     * Conservative: no call ringing now, nor one whose ring ends within the grace period, may
     * count as missed. Keeps tracking them as ringing, so their counting and alerts are unchanged.
     * A call answered on a linked device (WhatsApp Web / Desktop, a companion phone) posts no
     * call-in-progress notification here; that case is handled by requiring WhatsApp's own
     * missed-call notice (WhatsAppMissedCallLogic.verdict).
     */
    fun markAllInProgress(nowElapsed: Long = SystemClock.elapsedRealtime()) {
        synchronized(lock) {
            lastInProgressElapsed = nowElapsed
            ringing.values.forEach { e -> e.call = e.call?.copy(inProgressSeen = true) }
        }
    }

    fun lastInProgressElapsed(): Long? = synchronized(lock) { lastInProgressElapsed }

    /** Forgets every tracked call not in [stillRinging]; returns the keys it forgot. */
    fun retainOnly(stillRinging: Set<String>): List<String> = synchronized(lock) {
        val ended = ringing.keys.filter { it !in stillRinging }
        ended.forEach(ringing::remove)
        ended
    }

    fun isRinging(key: String?): Boolean = key != null && synchronized(lock) { key in ringing }

    private fun intentsFor(key: String?): WhatsAppCallIntents? =
        key?.let { synchronized(lock) { ringing[it]?.intents } }

    /**
     * Brings WhatsApp's own incoming-call screen to the front (where the user answers it), from
     * the call notification's full-screen intent, else its tap action. Call from a visible
     * Activity. Returns false if WhatsApp's intents are gone (the call stopped ringing) or failed.
     */
    fun openWhatsAppCallScreen(context: Context, key: String?): Boolean {
        val intents = intentsFor(key) ?: return false
        return listOfNotNull(intents.fullScreenIntent, intents.contentIntent).any { send(context, it, "open call screen") }
    }

    /**
     * Declines the WhatsApp call with WhatsApp's own Decline action, when its notification
     * exposes one (CallStyle's decline intent). Never guesses between notification buttons —
     * pressing Answer by mistake would connect the call. Returns false when there is none.
     */
    fun declineWhatsAppCall(context: Context, key: String?): Boolean {
        val decline = intentsFor(key)?.declineIntent ?: return false
        return send(context, decline, "decline")
    }

    private fun send(context: Context, pendingIntent: PendingIntent, what: String): Boolean = runCatching {
        pendingIntent.send(context, 0, null, null, null, null, backgroundStartOptions())
    }.onFailure {
        DebugLogger.log(context, "WhatsApp $what FAILED ${it.javaClass.simpleName}")
    }.isSuccess

    // Since Android 14 a PendingIntent created by another app (WhatsApp) no longer borrows the
    // sender's (our visible call screen's) right to start an activity unless the sender opts in.
    @Suppress("DEPRECATION") // ALLOWED: the ALLOW_IF_VISIBLE replacement needs API 36
    private fun backgroundStartOptions(): Bundle? {
        if (Build.VERSION.SDK_INT < Build.VERSION_CODES.UPSIDE_DOWN_CAKE) return null
        return ActivityOptions.makeBasic()
            .setPendingIntentBackgroundActivityStartMode(ActivityOptions.MODE_BACKGROUND_ACTIVITY_START_ALLOWED)
            .toBundle()
    }
}
