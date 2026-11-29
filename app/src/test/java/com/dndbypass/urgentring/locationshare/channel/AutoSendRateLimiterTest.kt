package com.dndbypass.urgentring.locationshare.channel

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class AutoSendRateLimiterTest {
    private val hour = AutoSendRateLimiter.ONE_HOUR_MS
    private val now = 10 * hour

    @Test
    fun noHistory_allows() {
        assertTrue(AutoSendRateLimiter().allows(emptyList(), now))
    }

    @Test
    fun belowLimit_allows_atLimit_blocks() {
        val limiter = AutoSendRateLimiter(maxPerWindow = 3)
        assertTrue(limiter.allows(listOf(now - 1_000, now - 2_000), now))
        assertFalse(limiter.allows(listOf(now - 1_000, now - 2_000, now - 3_000), now))
    }

    @Test
    fun attemptsOlderThanWindow_dontCount() {
        val limiter = AutoSendRateLimiter(maxPerWindow = 1)
        assertTrue(limiter.allows(listOf(now - hour), now))
        assertTrue(limiter.allows(listOf(now - hour - 5), now))
        assertFalse(limiter.allows(listOf(now - hour + 1), now))
    }

    @Test
    fun slidingWindow_freesASlotAsTheOldestAges() {
        val limiter = AutoSendRateLimiter(maxPerWindow = 2)
        val history = listOf(now - 50 * 60_000L, now - 10 * 60_000L)
        assertFalse(limiter.allows(history, now))
        assertTrue(limiter.allows(history, now + 11 * 60_000L))
    }

    @Test
    fun futureTimestamps_stillCount() {
        // The clock moved back: an attempt "in the future" must not free up extra sends.
        val limiter = AutoSendRateLimiter(maxPerWindow = 1)
        assertFalse(limiter.allows(listOf(now + 30 * 60_000L), now))
    }

    @Test
    fun attemptsInWindow_andWindowStart() {
        val limiter = AutoSendRateLimiter(maxPerWindow = 3)
        assertEquals(2, limiter.attemptsInWindow(listOf(now - 1, now - 2, now - 2 * hour), now))
        assertEquals(now - hour, limiter.windowStart(now))
    }

    @Test(expected = IllegalArgumentException::class)
    fun zeroLimit_isRejected() {
        AutoSendRateLimiter(maxPerWindow = 0)
    }
}
