package com.dndbypass.urgentring.locationshare.channel

/**
 * Caps automatic sends per contact and channel: at most [maxPerWindow] attempts in any
 * sliding [windowMillis]. Each missed call is also sent at most once per channel (enforced by
 * the log's unique (callKey, channel) index), so this only limits repeated missed calls.
 */
class AutoSendRateLimiter(
    private val maxPerWindow: Int = DEFAULT_MAX_PER_HOUR,
    private val windowMillis: Long = ONE_HOUR_MS
) {
    init {
        require(maxPerWindow > 0) { "maxPerWindow must be positive" }
        require(windowMillis > 0) { "windowMillis must be positive" }
    }

    /** [previousAttemptMillis]: when earlier attempts for the same contact and channel were made. */
    fun allows(previousAttemptMillis: List<Long>, nowMillis: Long): Boolean =
        attemptsInWindow(previousAttemptMillis, nowMillis) < maxPerWindow

    /**
     * Attempts that still count against the limit. A timestamp in the future (clock moved back)
     * counts too, so changing the clock can't be used to send more.
     */
    fun attemptsInWindow(previousAttemptMillis: List<Long>, nowMillis: Long): Int =
        previousAttemptMillis.count { it > nowMillis - windowMillis }

    /** Earliest time the start of the window would need to be for a lookup query. */
    fun windowStart(nowMillis: Long): Long = nowMillis - windowMillis

    companion object {
        const val DEFAULT_MAX_PER_HOUR = 3
        const val ONE_HOUR_MS = 60 * 60_000L

        /**
         * What the app uses: one automatic send per caller and channel every 15 minutes, so
         * repeated calls can't be used to follow someone's movements closely.
         */
        const val PER_CALLER_WINDOW_MINUTES = 15

        fun perCaller() = AutoSendRateLimiter(maxPerWindow = 1, windowMillis = PER_CALLER_WINDOW_MINUTES * 60_000L)
    }
}
