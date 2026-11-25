package com.dndbypass.urgentring.locationshare.channel

/**
 * The single place that decides whether the user's plan allows a channel. The app installs a
 * tier-backed gate at start (billing.TierChannelGate via TierRepository.installGate), so Free /
 * Basic / Pro are enforced here; the server enforces the same rules again on every send.
 *
 * Both the dispatcher (before sending) and the UI (to show a "needs Basic" hint) ask the
 * gate, so a tier check only has to be made in one place: [ChannelGates.current].
 */
fun interface ChannelGate {
    fun isAllowed(channel: LocationChannelType): Boolean
}

/** Every channel allowed (tests, and anything that runs before the tier gate is installed). */
object AllowAllChannelGate : ChannelGate {
    override fun isAllowed(channel: LocationChannelType): Boolean = true
}

object ChannelGates {
    @Volatile
    var current: ChannelGate = AllowAllChannelGate
}
