package com.dndbypass.urgentring.locationshare.channel

import android.content.Context
import com.dndbypass.urgentring.locationshare.family.FamilyPushChannel
import java.util.concurrent.ConcurrentHashMap

/**
 * The automatic channels the dispatcher can use. Tap-to-send is handled by LocationShareManager.
 * The server channels report "coming soon" by themselves while no backend is configured.
 */
object LocationChannelRegistry {
    private val channels = ConcurrentHashMap<LocationChannelType, LocationChannel>().apply {
        listOf(
            FamilyPushChannel(),
            SmsLocationChannel(),
            WhatsAppServerChannel(),
            TelegramServerChannel()
        ).forEach { put(it.type, it) }
    }

    /** Installs (or replaces) the implementation for [channel]'s type. */
    fun register(channel: LocationChannel) {
        require(channel.type.automatic) { "Only automatic channels are dispatched" }
        channels[channel.type] = channel
    }

    fun channel(type: LocationChannelType): LocationChannel? = channels[type]

    /** [normalizedNumber] = the caller it is for, or null for "in general" (any caller). */
    fun availability(context: Context, type: LocationChannelType, normalizedNumber: String? = null): ChannelAvailability {
        if (type == LocationChannelType.TAP_TO_SEND) return ChannelAvailability.Available
        val channel = channels[type] ?: return ChannelAvailability.ComingSoon
        return if (normalizedNumber == null) channel.availability(context) else channel.availabilityFor(context, normalizedNumber)
    }
}
