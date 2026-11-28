package com.dndbypass.urgentring.locationshare.channel

import android.content.Context

/** A location fix as plain values, so message building and tests don't need android.location. */
data class LocationFix(
    val latitude: Double,
    val longitude: Double,
    /** Meters, or null if the provider gave no accuracy. */
    val accuracyMeters: Float?,
    val timeMillis: Long
)

/** Everything an automatic channel needs to deliver one missed-call location message. */
data class LocationSendRequest(
    /** Identifies the missed call; with the channel it makes the send idempotent. */
    val callKey: String,
    val normalizedNumber: String,
    /** The number exactly as the call arrived, used as the reply address. */
    val replyNumber: String,
    val contactName: String?,
    val senderName: String,
    val location: LocationFix,
    /** Ready-to-send text (see LocationMessageFormatter). Server channels may format their own. */
    val messageText: String,
    /** SIM the call came in on, if known (SMS replies from the same SIM). */
    val subscriptionId: Int?,
    /** Row in the location-share log for this attempt; channels report delivery against it. */
    val logId: Long
)

/** Whether a channel can be used right now on this device. */
sealed interface ChannelAvailability {
    object Available : ChannelAvailability

    /** Implemented, but needs something first (a permission, a pairing, ...). */
    data class NeedsSetup(val reason: SetupReason) : ChannelAvailability

    /** Not implemented in this version (server channels). */
    object ComingSoon : ChannelAvailability
}

enum class SetupReason {
    SMS_PERMISSION,
    NO_TELEPHONY,
    NOT_PAIRED,

    /** Telegram: no chat connected to the Urgent Ring bot yet. */
    TELEGRAM_NOT_LINKED,

    /** Server channels: the sender name is empty or not accepted by the server. */
    SENDER_NAME,

    /** WhatsApp: the caller's number isn't in international form, so the server can't address it. */
    NUMBER_FORMAT,

    /** Server channels: the server owner switched the route off for now ("Not available right now"). */
    UNAVAILABLE_NOW,

    /**
     * Urgent Ring app: this family member's security key changed and the user hasn't confirmed
     * the new one on the Family screen yet; automatic in-app sends to them are paused.
     */
    KEY_CHANGED
}

sealed interface SendOutcome {
    /** Handed off; the channel may still report delivery or failure later (SMS sent/delivered). */
    object Accepted : SendOutcome

    data class Failed(val detail: String) : SendOutcome
}

/**
 * One automatic way to deliver a location. Server channels (WhatsApp / Telegram) implement this
 * against the backend API ([ServerLocationChannel]); all are registered in [LocationChannelRegistry].
 */
interface LocationChannel {
    val type: LocationChannelType

    fun availability(context: Context): ChannelAvailability

    /**
     * Availability for one caller. Most channels don't depend on who it is; family push does
     * (only a paired family member's number can get it).
     */
    fun availabilityFor(context: Context, normalizedNumber: String): ChannelAvailability = availability(context)

    suspend fun send(context: Context, request: LocationSendRequest): SendOutcome
}
