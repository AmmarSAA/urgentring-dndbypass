package com.dndbypass.urgentring.screening

import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class ListenerHealthTest {

    private fun warn(
        enabled: Boolean = true,
        accessGranted: Boolean = true,
        connected: Boolean = false,
        now: Long,
        lastRebind: Long = 0L,
        processStart: Long = 1_000L
    ) = ListenerHealth.shouldWarn(enabled, accessGranted, connected, now, lastRebind, processStart)

    @Test
    fun noWarning_withinGracePeriodAfterProcessStart() {
        assertFalse(warn(now = 1_000L))
        assertFalse(warn(now = 6_000L)) // exactly 5 s: still within
    }

    @Test
    fun warning_afterGracePeriod() {
        assertTrue(warn(now = 6_001L))
        assertTrue(warn(now = 60_000L))
    }

    @Test
    fun noWarning_whenConnected() {
        assertFalse(warn(connected = true, now = 60_000L))
    }

    @Test
    fun noWarning_whenSwitchOffOrAccessMissing() {
        assertFalse(warn(enabled = false, now = 60_000L))
        assertFalse(warn(accessGranted = false, now = 60_000L))
    }

    @Test
    fun newestRebindRequest_restartsGracePeriod() {
        assertTrue(warn(now = 30_000L, lastRebind = 20_000L))
        assertFalse(warn(now = 30_000L, lastRebind = 27_000L))
        // A rebind older than the process start doesn't shorten the grace period.
        assertFalse(warn(now = 5_500L, lastRebind = 100L, processStart = 1_000L))
    }

    @Test
    fun forceRebind_onlyAfterWait_andAtMostEveryFiveMinutes() {
        // Connected: never.
        assertFalse(ListenerHealth.shouldForceRebind(true, 100_000L, 0L, null))
        // Normal rebind asked 5 s ago: wait.
        assertFalse(ListenerHealth.shouldForceRebind(false, 100_000L, 95_000L, null))
        // 10 s later, never forced before: yes.
        assertTrue(ListenerHealth.shouldForceRebind(false, 100_000L, 90_000L, null))
        // Forced 1 minute ago: no.
        assertFalse(ListenerHealth.shouldForceRebind(false, 100_000L, 90_000L, 40_000L))
        // Forced 5 minutes ago: yes again.
        assertTrue(ListenerHealth.shouldForceRebind(false, 400_000L, 390_000L, 100_000L))
    }

    private fun persisted(
        connected: Boolean = false,
        nowWall: Long = 10_000_000L,
        lastForceWall: Long? = null,
        failures: Int = 0,
        autostartBlocked: Boolean = false
    ) = ListenerHealth.shouldForceRebindPersisted(
        connected = connected,
        nowElapsed = 100_000L,
        lastRebindElapsed = 80_000L,
        nowWallMillis = nowWall,
        lastForceWallMillis = lastForceWall,
        consecutiveFailures = failures,
        autostartBlocked = autostartBlocked
    )

    @Test
    fun persistedForceRebind_backsOffExponentially_andSkipsWhileAutostartIsOff() {
        assertTrue(persisted())
        assertFalse(persisted(connected = true))
        assertFalse(persisted(autostartBlocked = true))
        // After one failed toggle: 10 minutes; after three: 40 minutes.
        val now = 10_000_000L
        assertFalse(persisted(lastForceWall = now - 9 * 60_000L, failures = 1))
        assertTrue(persisted(lastForceWall = now - 10 * 60_000L, failures = 1))
        assertFalse(persisted(lastForceWall = now - 39 * 60_000L, failures = 3))
        assertTrue(persisted(lastForceWall = now - 40 * 60_000L, failures = 3))
        // Capped at 6 hours however often it failed.
        assertTrue(ListenerHealth.forceBackoffMs(50) == ListenerHealth.FORCE_MAX_INTERVAL_MS)
        // A clock set backwards doesn't block it forever.
        assertTrue(persisted(lastForceWall = now + 60_000L, failures = 5))
    }

    @Test
    fun autostartBlocked_onlyOnXiaomiWhenDeniedOrUnconfirmed() {
        val s = com.dndbypass.urgentring.permissions.OemCompat.OpState.entries
        for (state in s) assertFalse(ListenerHealth.autostartBlocked(false, state, userConfirmed = false))
        assertFalse(ListenerHealth.autostartBlocked(true, com.dndbypass.urgentring.permissions.OemCompat.OpState.ALLOWED, false))
        assertTrue(ListenerHealth.autostartBlocked(true, com.dndbypass.urgentring.permissions.OemCompat.OpState.DENIED, true))
        assertTrue(ListenerHealth.autostartBlocked(true, com.dndbypass.urgentring.permissions.OemCompat.OpState.UNKNOWN, false))
        assertFalse(ListenerHealth.autostartBlocked(true, com.dndbypass.urgentring.permissions.OemCompat.OpState.UNKNOWN, true))
    }
}
