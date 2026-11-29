package com.dndbypass.urgentring.screening

import com.dndbypass.urgentring.data.VoipCallerHints

// Pure decision logic for "was this WhatsApp call missed, and is the caller family?", kept free
// of Android calls so it can be unit-tested on the JVM. WhatsAppCallListener / VoipCallTracker
// feed it what they saw; WhatsAppMissedCallHandler acts on the result.

/**
 * What is known about one ringing WhatsApp call, kept in memory by VoipCallTracker from its
 * first incoming-call post until its notification goes away. [startedElapsed] is
 * SystemClock.elapsedRealtime() at the first post; [startedWallMillis] is the wall clock then
 * (used only to build a per-call key). [userInCallAtStart]: the user was already in a phone or
 * VoIP call when this one started ringing (a waiting call: Android can't say whether it was
 * answered). [interacted]: the user tapped Answer or Decline on Urgent Ring's own call screen.
 * [inProgressSeen]: while it rang, a WhatsApp call in progress was seen (on any notification key).
 */
data class TrackedCall(
    val startedElapsed: Long,
    val startedWallMillis: Long,
    val hints: VoipCallerHints,
    val userInCallAtStart: Boolean,
    val interacted: Boolean = false,
    val inProgressSeen: Boolean = false
)

/**
 * A WhatsApp notification that looks like its missed-call notice, seen at [postedElapsed]
 * (elapsedRealtime). Only structural data and the caller identifiers needed to match it to the
 * ringing call; kept in memory for a minute.
 */
data class MissedCallNotice(
    val postedElapsed: Long,
    val shortcutId: String?,
    val title: String?
) {
    // Never print the caller's name.
    override fun toString(): String = "MissedCallNotice(at=$postedElapsed)"
}

/** How a tracked ringing call's notification stopped being a ringing call. */
enum class EndCause {
    /**
     * The call notification was removed: rang out, declined in WhatsApp, the caller hung up, or
     * it was answered (here, or on a linked device, which posts nothing here).
     */
    REMOVED,

    /** The ringing notification was replaced in place by something that isn't a call (e.g. a missed-call notice). */
    REPLACED_BY_NON_CALL,

    /**
     * A WhatsApp call in progress was posted on this phone (answered here, or the user is
     * calling out). An answer on a linked device does NOT show up as this.
     */
    IN_PROGRESS,

    /** The user answered or declined it on Urgent Ring's own call screen. */
    INTERACTED,

    /** The listener wasn't connected when it ended, so how it ended is unknown. */
    LISTENER_GAP
}

sealed interface MissVerdict {
    data class Missed(val kind: MissKind, val ringMillis: Long) : MissVerdict
    data class NotMissed(val reason: String) : MissVerdict
}

/**
 * Every number a WhatsApp caller resolved to (see VoipCallerResolver.resolveCandidates).
 * [exactNumbers] come from the caller's WhatsApp id, a tel: / contacts URI on the call's Person,
 * or a title that is itself a phone number. [nameNumbers] come from the contacts whose name equals
 * the title; [nameUnambiguous] is whether exactly one contact has that name. [isPushName]: the
 * title is WhatsApp's "~" push name, chosen by the caller.
 */
data class VoipCandidates(
    val exactNumbers: List<String>,
    val nameNumbers: List<String>,
    val nameUnambiguous: Boolean,
    val isPushName: Boolean
)

/** Result of matching a caller against the family numbers; [reason] never contains a name or number. */
data class FamilyPick(val number: String?, val reason: String)

object WhatsAppMissedCallLogic {

    /**
     * How long after a ringing notification goes away the listener waits for a sign the call
     * was answered (an ongoing-call notification, or the audio mode switching to a VoIP call)
     * before calling it missed.
     */
    const val GRACE_MS = 3_000L

    /**
     * An in-progress post this long before the ringing notification went away still counts
     * (WhatsApp may post the ongoing call just before removing the ringing one).
     */
    const val IN_PROGRESS_LOOKBACK_MS = 1_000L

    /**
     * How long after the ringing notification went away WhatsApp's missed-call notice may still
     * arrive and count (it is usually posted together with the removal).
     */
    const val MISS_NOTICE_WAIT_MS = 6_000L

    /** A missed-call notice this long before the ring ended still counts (posted just before the removal). */
    const val MISS_NOTICE_LOOKBACK_MS = 2_000L

    /** Notification.CATEGORY_MISSED_CALL (API 30), as a literal so it compiles for every API level. */
    const val CATEGORY_MISSED_CALL = "missed_call"

    /**
     * Whether a WhatsApp notification that is NOT a call looks like its missed-call notice,
     * structurally (never by its localized text): the missed-call category, or a notification
     * channel whose id names missed calls.
     */
    fun isMissedCallNotice(category: String?, channelId: String?): Boolean =
        category == CATEGORY_MISSED_CALL || channelId?.lowercase()?.contains("missed") == true

    /**
     * Whether one of [notices] is WhatsApp's missed-call notice for [call]: posted between
     * [MISS_NOTICE_LOOKBACK_MS] before the ring ended and [untilElapsed], and for the same
     * caller (same conversation shortcut, else the same cleaned title). A notice with nothing to
     * compare (for example a "2 missed calls" summary) doesn't count: then the miss is uncertain.
     */
    fun missedNoticeFor(call: TrackedCall, notices: List<MissedCallNotice>, endedElapsed: Long, untilElapsed: Long): Boolean =
        notices.any { n ->
            n.postedElapsed >= endedElapsed - MISS_NOTICE_LOOKBACK_MS &&
                n.postedElapsed <= untilElapsed &&
                sameCaller(call.hints, n)
        }

    private fun sameCaller(hints: VoipCallerHints, notice: MissedCallNotice): Boolean {
        val a = hints.shortcutId
        val b = notice.shortcutId
        if (!a.isNullOrBlank() && !b.isNullOrBlank()) return a == b
        val t1 = WhatsAppCallLogic.cleanName(hints.title)
        val t2 = WhatsAppCallLogic.cleanName(notice.title)
        return t1 != null && t1 == t2
    }

    /** Location-send call keys of missed WhatsApp calls start with this (phone calls start with the number). */
    const val CALL_KEY_PREFIX = "wa:"

    /** The per-call key AutoLocationWorker and the Activity log use for a missed WhatsApp call. */
    fun callKey(normalizedNumber: String, startedWallMillis: Long): String =
        "$CALL_KEY_PREFIX$normalizedNumber@$startedWallMillis"

    fun isWhatsAppCallKey(callKey: String): Boolean = callKey.startsWith(CALL_KEY_PREFIX)

    /**
     * Whether a call in progress was seen around the end of the ring: at most
     * [IN_PROGRESS_LOOKBACK_MS] before [endedElapsed], up to the end of the grace period.
     */
    fun inProgressSeenAround(lastInProgressElapsed: Long?, endedElapsed: Long, graceEndElapsed: Long): Boolean =
        lastInProgressElapsed != null &&
            lastInProgressElapsed >= endedElapsed - IN_PROGRESS_LOOKBACK_MS &&
            lastInProgressElapsed <= graceEndElapsed

    /**
     * Whether [call] was missed. Conservative by design: any sign it was answered (or that the
     * user dealt with it on Urgent Ring's screen, or that we didn't see how it ended) is not a
     * miss. Like a SIM call, declining it on WhatsApp's own screen can't be told apart from a
     * miss. The ring time is reported, not filtered: ChannelSelector turns a short ring into
     * SHORT_RING so the Activity log says why nothing was sent.
     *
     * A call answered on a linked device (WhatsApp Web / Desktop, a companion phone) just
     * removes the ringing notification here, with no call in progress and no audio change. So a
     * plain removal is only a sure miss when WhatsApp also posted its missed-call notice for the
     * same caller ([missedNoticeSeen]); without one it is [MissKind.UNCERTAIN_NO_MISS_NOTICE],
     * which never sends automatically (the tap-to-send prompt is used).
     */
    fun verdict(
        call: TrackedCall,
        cause: EndCause,
        endedElapsed: Long,
        inProgressSeenInGrace: Boolean,
        inCommunicationAtGraceEnd: Boolean,
        missedNoticeSeen: Boolean
    ): MissVerdict = when {
        cause == EndCause.IN_PROGRESS || call.inProgressSeen -> MissVerdict.NotMissed("answered or a call in progress")
        cause == EndCause.INTERACTED || call.interacted -> MissVerdict.NotMissed("answered or declined on Urgent Ring's screen")
        cause == EndCause.LISTENER_GAP -> MissVerdict.NotMissed("ended while the listener was away")
        inProgressSeenInGrace -> MissVerdict.NotMissed("a call in progress was posted right after the ring")
        inCommunicationAtGraceEnd -> MissVerdict.NotMissed("a VoIP call is active after the ring")
        else -> MissVerdict.Missed(
            kind = when {
                call.userInCallAtStart -> MissKind.UNCERTAIN_WAITING_CALL
                !missedNoticeSeen -> MissKind.UNCERTAIN_NO_MISS_NOTICE
                else -> MissKind.MISSED
            },
            ringMillis = (endedElapsed - call.startedElapsed).coerceAtLeast(0L)
        )
    }

    /**
     * The one family number (a Location sharing contact with an automatic channel) this caller
     * is, or null. A "~" push name is never matched by name, though an exact number from the
     * same notification (the WhatsApp id *is* the account's number) still counts. A name match
     * is used only when exactly one contact has that name. With no family number among the
     * candidates, or two or more different ones, nothing is picked.
     */
    fun pickFamilyNumber(candidates: VoipCandidates, familyNumbers: Set<String>): FamilyPick {
        if (familyNumbers.isEmpty()) return FamilyPick(null, "no family numbers")
        val useName = !candidates.isPushName && candidates.nameUnambiguous
        val pool = (candidates.exactNumbers + if (useName) candidates.nameNumbers else emptyList()).distinct()
        if (pool.isEmpty()) {
            return FamilyPick(
                null,
                when {
                    candidates.isPushName -> "push name without a number"
                    candidates.nameNumbers.isNotEmpty() && !candidates.nameUnambiguous -> "name shared by several contacts"
                    else -> "caller has no number"
                }
            )
        }
        val family = pool.filter { it in familyNumbers }
        return when (family.size) {
            0 -> FamilyPick(null, "caller is not on the Location sharing list with an automatic channel")
            1 -> FamilyPick(family.single(), if (candidates.exactNumbers.contains(family.single())) "exact number" else "contact name")
            else -> FamilyPick(null, "caller matches ${family.size} family numbers")
        }
    }
}
