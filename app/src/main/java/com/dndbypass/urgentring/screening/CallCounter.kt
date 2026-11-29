package com.dndbypass.urgentring.screening

import com.dndbypass.urgentring.data.CALL_EVENT_MAX_ROWS
import com.dndbypass.urgentring.data.CALL_EVENT_RETENTION_MILLIS
import com.dndbypass.urgentring.data.CallEvent
import com.dndbypass.urgentring.data.CallEventDao
import com.dndbypass.urgentring.data.CallerRule
import com.dndbypass.urgentring.data.CallerRuleDao
import com.dndbypass.urgentring.data.DEFAULT_RULE_KEY
import com.dndbypass.urgentring.data.SettingsRepository
import java.util.concurrent.TimeUnit

// eventId is null when no event was recorded (no rule, disabled, excluded, or a withheld
// number that isn't counted), and is what the caller marks as "rang through" — only after
// the alert actually sounded, not just because the threshold was crossed.
data class ScreeningDecision(val shouldRingAudibly: Boolean, val rule: CallerRule?, val eventId: Long?)

/**
 * Resolves the rule for a caller and counts calls in that rule's rolling window.
 * Counting is per normalized number — every caller keeps an independent count. Old events
 * are removed by [pruneHistory] with a fixed retention, never with the current caller's
 * window (that would delete other callers' still-relevant events).
 *
 * Withheld / private / unknown numbers (normalized to null) are never counted unless the
 * user turned on "Count hidden / withheld numbers"; when they are, they share one pooled
 * count under the default rule, since there is no way to tell them apart.
 *
 * WhatsApp calls ([recordAndEvaluateVoip]) share the rules but count under separate "wa:" keys.
 */
class CallCounter(
    private val ruleDao: CallerRuleDao,
    private val eventDao: CallEventDao,
    private val settings: SettingsRepository
) {
    suspend fun recordAndEvaluate(normalizedNumber: String?, nowMillis: Long): ScreeningDecision {
        if (normalizedNumber == null && !settings.countWithheldCallersNow()) {
            return ScreeningDecision(false, null, null)
        }
        return evaluate(ruleNumberKey = normalizedNumber, countKey = normalizedNumber ?: UNKNOWN_CALLER_KEY, nowMillis)
    }

    /**
     * Same as [recordAndEvaluate] for a WhatsApp call. The rule is looked up by the caller's
     * normalized number ([ruleNumberKey], so per-contact rules and exclusions apply to WhatsApp
     * too), but the call is counted under its own "wa:" [countKey], so SIM and WhatsApp calls
     * from one person keep separate counts. A caller with no identity at all (null [countKey])
     * is handled like a withheld SIM number: pooled, and only when hidden callers count.
     */
    suspend fun recordAndEvaluateVoip(ruleNumberKey: String?, countKey: String?, nowMillis: Long): ScreeningDecision {
        if (countKey == null && !settings.countWithheldCallersNow()) {
            return ScreeningDecision(false, null, null)
        }
        return evaluate(ruleNumberKey, countKey ?: WhatsAppCallLogic.UNKNOWN_COUNT_KEY, nowMillis)
    }

    private suspend fun evaluate(ruleNumberKey: String?, countKey: String, nowMillis: Long): ScreeningDecision {
        val rule = resolveRule(ruleNumberKey) ?: return ScreeningDecision(false, null, null)
        if (!rule.enabled || rule.neverOverride) return ScreeningDecision(false, rule, null)

        val windowStart = nowMillis - TimeUnit.MINUTES.toMillis(rule.windowMinutes.toLong())

        val eventId = eventDao.insert(CallEvent(normalizedNumber = countKey, timestampMillis = nowMillis, ringOverridden = false))

        val countInWindow = eventDao.countInWindow(countKey, windowStart)
        val shouldRing = countInWindow >= rule.thresholdCalls
        return ScreeningDecision(shouldRingAudibly = shouldRing, rule = rule, eventId = eventId)
    }

    suspend fun markRingOverridden(eventId: Long) {
        eventDao.markRingOverridden(eventId)
    }

    /** Fixed-retention housekeeping, independent of any rule's window. */
    suspend fun pruneHistory(nowMillis: Long) {
        eventDao.pruneOlderThan(nowMillis - CALL_EVENT_RETENTION_MILLIS)
        eventDao.trimToNewest(CALL_EVENT_MAX_ROWS)
    }

    // A disabled per-number rule doesn't silence that caller — it falls back to the
    // default "all callers" rule, the same as if the per-number rule didn't exist.
    private suspend fun resolveRule(normalizedNumber: String?): CallerRule? {
        if (normalizedNumber != null) {
            ruleDao.findByKey(normalizedNumber)?.takeIf { it.enabled }?.let { return it }
        }
        return ruleDao.findByKey(DEFAULT_RULE_KEY)
    }

    companion object {
        const val UNKNOWN_CALLER_KEY = "__unknown__"
    }
}
