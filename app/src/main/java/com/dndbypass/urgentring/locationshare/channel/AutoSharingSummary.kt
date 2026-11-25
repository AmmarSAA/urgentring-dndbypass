package com.dndbypass.urgentring.locationshare.channel

/**
 * Who would get this phone's location automatically after a missed call right now, for the
 * Dashboard's "automatically sharing your location" banner. Pure, so it can be unit tested.
 */
object AutoSharingSummary {

    /** One caller in the Location sharing list: number and selected channels (encoded). */
    data class Caller(val normalizedNumber: String, val channels: String?)

    /**
     * Number of callers with at least one automatic channel that would actually be used:
     * family push only for a paired number, automatic texts only where the build has them.
     * Zero while location sharing is off or the current disclosure isn't accepted.
     */
    fun count(
        callers: List<Caller>,
        pairedNumbers: Set<String>,
        autoSmsInBuild: Boolean,
        sharingEnabled: Boolean,
        consentCurrent: Boolean,
        /** Server channels (WhatsApp / Telegram) the plan includes and that are set up right now. */
        usableServerChannels: Set<LocationChannelType> = emptySet()
    ): Int {
        if (!sharingEnabled || !consentCurrent) return 0
        return callers.count { caller ->
            val selected = ChannelSetCodec.decode(caller.channels)
            (LocationChannelType.FAMILY_PUSH in selected && caller.normalizedNumber in pairedNumbers) ||
                (LocationChannelType.AUTO_SMS in selected && autoSmsInBuild) ||
                selected.any { it in usableServerChannels }
        }
    }
}
