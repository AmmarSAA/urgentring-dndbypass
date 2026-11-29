package com.dndbypass.urgentring.backend

import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class BackoffTest {
    private val policy = RetryPolicy(maxAttempts = 4, initialDelayMillis = 1_000, multiplier = 2.0, maxDelayMillis = 5_000, jitter = 0.2)

    @Test
    fun delaysGrowExponentiallyAndAreCapped() {
        assertEquals(1_000L, policy.delayBefore(1))
        assertEquals(2_000L, policy.delayBefore(2))
        assertEquals(4_000L, policy.delayBefore(3))
        assertEquals(5_000L, policy.delayBefore(4))
        assertEquals(5_000L, policy.delayBefore(10))
    }

    @Test
    fun jitterOnlyShortens_upToItsFraction() {
        assertEquals(800L, policy.delayBefore(1, random = 1.0))
        assertEquals(900L, policy.delayBefore(1, random = 0.5))
    }

    @Test
    fun serverHintIsHonoured_butCapped() {
        assertEquals(3_000L, policy.delayBefore(1, serverHintMillis = 3_000))
        assertEquals(5_000L, policy.delayBefore(1, serverHintMillis = 60_000))
    }

    @Test
    fun retriesRetryableErrorsUntilSuccess() = runBlocking {
        val sleeps = mutableListOf<Long>()
        var calls = 0
        val result = retryWithBackoff(policy, sleep = { sleeps += it }, random = { 0.0 }) {
            calls++
            if (calls < 3) ApiResult.Failure(ApiError.network()) else ApiResult.Success("ok")
        }
        assertEquals(ApiResult.Success("ok"), result)
        assertEquals(3, calls)
        assertEquals(listOf(1_000L, 2_000L), sleeps)
    }

    @Test
    fun stopsAtMaxAttempts() = runBlocking {
        var calls = 0
        val result = retryWithBackoff(policy, sleep = {}, random = { 0.0 }) {
            calls++
            ApiResult.Failure(ApiError.fromResponse(500, null, null))
        }
        assertEquals(4, calls)
        assertTrue(result is ApiResult.Failure)
    }

    @Test
    fun doesNotRetryClientErrors() = runBlocking {
        var calls = 0
        retryWithBackoff(policy, sleep = {}, random = { 0.0 }) {
            calls++
            ApiResult.Failure(ApiError.fromResponse(422, """{"error":{"code":"purchase_invalid"}}""", null))
        }
        assertEquals(1, calls)
    }
}
