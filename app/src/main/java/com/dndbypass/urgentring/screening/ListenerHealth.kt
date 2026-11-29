package com.dndbypass.urgentring.screening

/**
 * Whether WhatsAppCallListener is bound right now. Times are SystemClock.elapsedRealtime().
 * [lastRebindRequestElapsed] is 0 until the app first asked the system to rebind it.
 */
data class ListenerState(
    val connected: Boolean,
    val changedAtElapsed: Long,
    val lastRebindRequestElapsed: Long
)

/** Pure decision for the Home "WhatsApp calls aren't being detected" warning. */
object ListenerHealth {
    const val GRACE_MS = 5_000L

    /**
     * True when the WhatsApp switch is on, Notification access is granted, but the listener is
     * still not connected more than [graceMs] after the newest of the last rebind request and the
     * process start. Within the grace period the system is usually still binding it.
     */
    fun shouldWarn(
        enabled: Boolean,
        accessGranted: Boolean,
        connected: Boolean,
        nowElapsed: Long,
        lastRebindElapsed: Long,
        processStartElapsed: Long,
        graceMs: Long = GRACE_MS
    ): Boolean {
        if (!enabled || !accessGranted || connected) return false
        val since = maxOf(lastRebindElapsed, processStartElapsed)
        return nowElapsed - since > graceMs
    }

    /**
     * Whether a normal rebind request failed for long enough that the component toggle is worth
     * trying, at most once per [minForceIntervalMs].
     */
    fun shouldForceRebind(
        connected: Boolean,
        nowElapsed: Long,
        lastRebindElapsed: Long,
        lastForceElapsed: Long?,
        waitMs: Long = 10_000L,
        minForceIntervalMs: Long = 5 * 60_000L
    ): Boolean {
        if (connected) return false
        if (nowElapsed - lastRebindElapsed < waitMs) return false
        return lastForceElapsed == null || nowElapsed - lastForceElapsed >= minForceIntervalMs
    }

    const val FORCE_BASE_INTERVAL_MS = 5 * 60_000L
    const val FORCE_MAX_INTERVAL_MS = 6 * 60 * 60_000L

    /**
     * How long to wait after the last component toggle, given how many toggles in a row did not
     * get the listener connected: 5 min, 10, 20, ... up to 6 h. Survives process restarts (the
     * caller stores it), so MIUI killing and restarting the process doesn't reset it.
     */
    fun forceBackoffMs(consecutiveFailures: Int): Long {
        val shift = consecutiveFailures.coerceIn(0, 12)
        return (FORCE_BASE_INTERVAL_MS shl shift).coerceAtMost(FORCE_MAX_INTERVAL_MS)
    }

    /**
     * Whether to toggle the listener component now. Never while a Xiaomi-family phone's Autostart
     * permission is denied (or unknown and not confirmed by the user): MIUI rejects the binding
     * until it is allowed, so toggling would only waste battery. Times are wall clock (millis),
     * because they are persisted across processes.
     */
    fun shouldForceRebindPersisted(
        connected: Boolean,
        nowElapsed: Long,
        lastRebindElapsed: Long,
        nowWallMillis: Long,
        lastForceWallMillis: Long?,
        consecutiveFailures: Int,
        autostartBlocked: Boolean,
        waitMs: Long = 10_000L
    ): Boolean {
        if (connected || autostartBlocked) return false
        if (nowElapsed - lastRebindElapsed < waitMs) return false
        if (lastForceWallMillis == null) return true
        val since = nowWallMillis - lastForceWallMillis
        // A clock set backwards: don't wait forever.
        return since < 0 || since >= forceBackoffMs(consecutiveFailures)
    }

    /** Autostart counts as blocked on a Xiaomi-family phone when denied, or unknown and not confirmed. */
    fun autostartBlocked(xiaomiFamily: Boolean, state: com.dndbypass.urgentring.permissions.OemCompat.OpState, userConfirmed: Boolean): Boolean =
        xiaomiFamily && when (state) {
            com.dndbypass.urgentring.permissions.OemCompat.OpState.ALLOWED -> false
            com.dndbypass.urgentring.permissions.OemCompat.OpState.DENIED -> true
            com.dndbypass.urgentring.permissions.OemCompat.OpState.UNKNOWN -> !userConfirmed
        }
}
