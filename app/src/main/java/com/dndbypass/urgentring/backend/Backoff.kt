package com.dndbypass.urgentring.backend

import kotlinx.coroutines.delay
import kotlin.math.min
import kotlin.random.Random

/**
 * Exponential backoff for retrying a backend call (API.md: retry network errors and 5xx with the
 * same idempotency key). Pure apart from [retryWithBackoff]'s injectable sleep.
 */
data class RetryPolicy(
    /** Total tries, including the first one. */
    val maxAttempts: Int = 3,
    val initialDelayMillis: Long = 1_000L,
    val multiplier: Double = 2.0,
    val maxDelayMillis: Long = 15_000L,
    /** 0.2 = each delay is randomly up to 20% shorter, so many phones don't retry in lockstep. */
    val jitter: Double = 0.2
) {
    init {
        require(maxAttempts >= 1) { "maxAttempts must be at least 1" }
        require(jitter in 0.0..1.0) { "jitter must be within 0..1" }
    }

    /**
     * Delay before retry number [retry] (1 = the wait after the first failure). [random] in 0..1
     * picks the jitter; [serverHintMillis] (Retry-After) is honoured when longer, up to the cap.
     */
    fun delayBefore(retry: Int, random: Double = 0.0, serverHintMillis: Long? = null): Long {
        require(retry >= 1)
        var base = initialDelayMillis.toDouble()
        repeat(retry - 1) { base *= multiplier }
        val capped = min(base, maxDelayMillis.toDouble())
        val jittered = (capped * (1.0 - jitter * random.coerceIn(0.0, 1.0))).toLong()
        val hint = serverHintMillis?.coerceAtMost(maxDelayMillis) ?: 0L
        return maxOf(jittered, hint)
    }

    companion object {
        /** For the missed-call send: quick, since the whole job should finish within about a minute. */
        val SEND = RetryPolicy(maxAttempts = 3, initialDelayMillis = 2_000L, maxDelayMillis = 10_000L)

        /** Interactive screens: one quick retry, the user can tap again. */
        val INTERACTIVE = RetryPolicy(maxAttempts = 2, initialDelayMillis = 1_000L, maxDelayMillis = 3_000L)
    }
}

/**
 * Runs [block] until it succeeds, fails with a non-retryable error, or [policy] runs out of
 * attempts. Returns the last result.
 */
suspend fun <T> retryWithBackoff(
    policy: RetryPolicy,
    sleep: suspend (Long) -> Unit = { delay(it) },
    random: () -> Double = { Random.nextDouble() },
    block: suspend (attempt: Int) -> ApiResult<T>
): ApiResult<T> {
    var attempt = 1
    while (true) {
        val result = block(attempt)
        val error = (result as? ApiResult.Failure)?.error ?: return result
        if (!error.retryable || attempt >= policy.maxAttempts) return result
        sleep(policy.delayBefore(attempt, random(), error.retryAfterSec?.let { it * 1000L }))
        attempt++
    }
}
