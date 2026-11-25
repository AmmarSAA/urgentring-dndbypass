package com.dndbypass.urgentring.screening

import android.app.ActivityOptions
import android.app.PendingIntent
import android.content.Context
import android.os.Build
import android.os.Bundle
import com.dndbypass.urgentring.data.DebugLogger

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
 * Nothing here is persisted: only the notification key and WhatsApp's PendingIntents, in memory,
 * for as long as the call rings.
 */
object VoipCallTracker {
    private val lock = Any()

    // Guarded by lock.
    private val ringing = HashMap<String, WhatsAppCallIntents>()

    /** Whether WhatsAppCallListener is currently connected (bound by the system). */
    @Volatile var listenerConnected: Boolean = false

    /**
     * Records that [key] is a ringing WhatsApp call (refreshing its intents on every update).
     * Returns true only for the first post of the call — the one that should be counted.
     */
    fun onIncomingPosted(key: String, intents: WhatsAppCallIntents): Boolean = synchronized(lock) {
        ringing.put(key, intents) == null
    }

    /** Forgets [key]; returns whether it was a ringing call being tracked. */
    fun forget(key: String): Boolean = synchronized(lock) { ringing.remove(key) != null }

    /** Forgets every tracked call not in [stillRinging]; returns the keys it forgot. */
    fun retainOnly(stillRinging: Set<String>): List<String> = synchronized(lock) {
        val ended = ringing.keys.filter { it !in stillRinging }
        ended.forEach(ringing::remove)
        ended
    }

    fun isRinging(key: String?): Boolean = key != null && synchronized(lock) { key in ringing }

    private fun intentsFor(key: String?): WhatsAppCallIntents? =
        key?.let { synchronized(lock) { ringing[it] } }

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
