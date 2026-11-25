package com.dndbypass.urgentring.locationshare.channel

/** Why a selected automatic channel is not used for this missed call. */
enum class SkipReason {
    /** The membership plan doesn't include it ([ChannelGate]). */
    NOT_IN_PLAN,

    /** Needs setup on this phone (permission, pairing, ...). */
    NOT_READY,

    /** Not implemented in this version. */
    COMING_SOON,

    /** No "Allow all the time" location, so no fix can be taken without the user. */
    NO_BACKGROUND_LOCATION,

    /**
     * The "miss" was a waiting call during another call, which may actually have been answered
     * (Android can't tell). Never send anything automatically on a guess.
     */
    UNCERTAIN_MISS,

    /**
     * The user accepted an older location disclosure that didn't cover automatic sending; they
     * must accept the current one first. Tap-to-send keeps working meanwhile.
     */
    CONSENT_OUTDATED,

    /**
     * The call rang for less than [ChannelSelector.MIN_RING_MILLIS] (the caller hung up quickly,
     * or it was declined at once). A caller must not be able to fetch someone's location on
     * demand with a quick ring; the tap-to-send prompt is used instead.
     */
    SHORT_RING,

    /**
     * The "Location sent automatically" notice (or all app notifications) is switched off, so
     * the user would not see that their location was sent. Never send silently.
     */
    NOTICE_OFF,

    /**
     * Android delayed the work so long that the "missed call" is old news; sending a location
     * now would surprise the user. Only the prompt is posted.
     */
    TOO_LATE
}

data class DispatchPlan(
    /** Automatic channels to try, in order. */
    val automatic: List<LocationChannelType>,
    /** Selected automatic channels that won't be used, and why. */
    val skipped: Map<LocationChannelType, SkipReason>,
    /** The user also wants the tap-to-send prompt even when an automatic send works. */
    val tapToSendSelected: Boolean
)

/** Pure channel selection for one missed call; see LocationDispatcher for the side effects. */
object ChannelSelector {
    /** A call must ring at least this long before a miss may send a location automatically. */
    const val MIN_RING_MILLIS = 15_000L

    /** An automatic send that could not start within this long after the miss is dropped. */
    const val MAX_DELAY_MILLIS = 10 * 60_000L

    fun plan(
        selected: Set<LocationChannelType>,
        gate: ChannelGate,
        availability: (LocationChannelType) -> ChannelAvailability,
        hasBackgroundLocation: Boolean,
        uncertainMiss: Boolean,
        consentCurrent: Boolean = true,
        ringMillis: Long = Long.MAX_VALUE,
        autoNoticeVisible: Boolean = true,
        delayMillis: Long = 0L
    ): DispatchPlan {
        val automatic = mutableListOf<LocationChannelType>()
        val skipped = linkedMapOf<LocationChannelType, SkipReason>()
        for (type in LocationChannelType.entries) {
            if (!type.automatic || type !in selected) continue
            val reason = when {
                !gate.isAllowed(type) -> SkipReason.NOT_IN_PLAN
                else -> when (availability(type)) {
                    ChannelAvailability.ComingSoon -> SkipReason.COMING_SOON
                    is ChannelAvailability.NeedsSetup -> SkipReason.NOT_READY
                    ChannelAvailability.Available -> when {
                        uncertainMiss -> SkipReason.UNCERTAIN_MISS
                        !consentCurrent -> SkipReason.CONSENT_OUTDATED
                        ringMillis < MIN_RING_MILLIS -> SkipReason.SHORT_RING
                        !autoNoticeVisible -> SkipReason.NOTICE_OFF
                        delayMillis > MAX_DELAY_MILLIS -> SkipReason.TOO_LATE
                        !hasBackgroundLocation -> SkipReason.NO_BACKGROUND_LOCATION
                        else -> null
                    }
                }
            }
            if (reason == null) automatic += type else skipped[type] = reason
        }
        return DispatchPlan(
            automatic = automatic,
            skipped = skipped,
            tapToSendSelected = LocationChannelType.TAP_TO_SEND in selected
        )
    }

    /**
     * Tap-to-send is the fallback: shown whenever no automatic channel accepted the location,
     * and also alongside a successful automatic send if the user selected it for this caller.
     */
    fun shouldPostPrompt(plan: DispatchPlan, anyAutomaticAccepted: Boolean): Boolean =
        plan.tapToSendSelected || !anyAutomaticAccepted

    /** True if a missed call from this caller could lead to any automatic attempt (used to skip cheap early exits). */
    fun hasAutomatic(selected: Set<LocationChannelType>): Boolean = selected.any { it.automatic }
}
