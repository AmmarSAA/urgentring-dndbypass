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
    TOO_LATE,

    /**
     * Urgent Ring app: the family member's security key changed and the user hasn't confirmed
     * it yet. Never a reason for the WhatsApp fallback; tap-to-send is used instead.
     */
    KEY_CHANGED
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
                else -> when (val state = availability(type)) {
                    ChannelAvailability.ComingSoon -> SkipReason.COMING_SOON
                    is ChannelAvailability.NeedsSetup ->
                        if (state.reason == SetupReason.KEY_CHANGED) SkipReason.KEY_CHANGED else SkipReason.NOT_READY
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

    /**
     * True when the "Urgent Ring app" channel was chosen for this caller but they are KNOWN not
     * to use Urgent Ring: it was skipped as NOT_READY and [peerKnownNotAppUser] (the directory
     * says "not a verified user", they were never an app user before, and there is no QR
     * pairing; see FamilyMembers.knownNotAppUser). Automatic WhatsApp must not have been chosen
     * as well (then it already ran).
     *
     * Never for an app user whose in-app send failed (relay rate limit, ntfy or server outage,
     * network, a QR push that failed), nor while their security key change is unconfirmed: their
     * location must not go out by WhatsApp, which isn't end-to-end encrypted, because of a passing
     * problem. The tap-to-send prompt covers those. Pure; see [fallbackPlan].
     */
    fun wantsAppFallback(
        plan: DispatchPlan,
        selected: Set<LocationChannelType>,
        accepted: Collection<LocationChannelType>,
        fallbackSetting: Boolean,
        peerKnownNotAppUser: Boolean
    ): Boolean {
        val app = LocationChannelType.FAMILY_PUSH
        if (!fallbackSetting || !peerKnownNotAppUser) return false
        if (app !in selected || LocationChannelType.WHATSAPP_SERVER in selected) return false
        if (app in accepted || app in plan.automatic) return false
        return plan.skipped[app] == SkipReason.NOT_READY
    }

    /**
     * The owner's rule "if they don't have the app, WhatsApp them from my number": a plan with
     * only automatic WhatsApp, under exactly the same checks as any automatic send (plan, setup,
     * uncertain miss, consent, ring time, notice, delay, background location). Null when the
     * fallback doesn't apply or WhatsApp can't be used either (for example on Free).
     */
    fun fallbackPlan(
        plan: DispatchPlan,
        selected: Set<LocationChannelType>,
        accepted: Collection<LocationChannelType>,
        fallbackSetting: Boolean,
        peerKnownNotAppUser: Boolean,
        gate: ChannelGate,
        availability: (LocationChannelType) -> ChannelAvailability,
        hasBackgroundLocation: Boolean,
        uncertainMiss: Boolean,
        consentCurrent: Boolean = true,
        ringMillis: Long = Long.MAX_VALUE,
        autoNoticeVisible: Boolean = true,
        delayMillis: Long = 0L
    ): DispatchPlan? {
        if (!wantsAppFallback(plan, selected, accepted, fallbackSetting, peerKnownNotAppUser)) return null
        val whatsApp = plan(
            selected = setOf(LocationChannelType.WHATSAPP_SERVER),
            gate = gate,
            availability = availability,
            hasBackgroundLocation = hasBackgroundLocation,
            uncertainMiss = uncertainMiss,
            consentCurrent = consentCurrent,
            ringMillis = ringMillis,
            autoNoticeVisible = autoNoticeVisible,
            delayMillis = delayMillis
        )
        return whatsApp.copy(skipped = emptyMap()).takeIf { it.automatic.isNotEmpty() }
    }

    /** True if a missed call from this caller could lead to any automatic attempt (used to skip cheap early exits). */
    fun hasAutomatic(selected: Set<LocationChannelType>): Boolean = selected.any { it.automatic }
}
