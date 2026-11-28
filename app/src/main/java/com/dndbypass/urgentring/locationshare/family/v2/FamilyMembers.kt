package com.dndbypass.urgentring.locationshare.family.v2

import com.dndbypass.urgentring.data.FamilyPeer
import com.dndbypass.urgentring.locationshare.channel.ChannelSelector
import com.dndbypass.urgentring.locationshare.channel.LocationChannelType

/**
 * Pure rules for the Family list (app plan 4.4 and 4.8): which ways of sending a newly added
 * family member gets, and how each member's row is described.
 */
object FamilyMembers {

    /**
     * Owner rule: a verified Urgent Ring user gets the location in the app (end-to-end
     * encrypted, free); anyone else by automatic WhatsApp from Urgent Ring's number when the plan
     * includes it, else the tap-to-send prompt. Auto SMS is never picked here.
     */
    fun defaultChannels(isAppUser: Boolean, whatsAppUsable: Boolean): Set<LocationChannelType> = when {
        isAppUser -> setOf(LocationChannelType.FAMILY_PUSH)
        whatsAppUsable -> setOf(LocationChannelType.WHATSAPP_SERVER)
        else -> setOf(LocationChannelType.TAP_TO_SEND)
    }

    /**
     * Channels after adding someone who may already be in the Location sharing list: what they
     * had stays, the defaults are added. A plain tap-to-send default isn't added to someone who
     * already has an automatic way (it would only add a prompt next to it).
     */
    fun mergedChannels(existing: Set<LocationChannelType>?, defaults: Set<LocationChannelType>): Set<LocationChannelType> {
        if (existing == null) return defaults
        val tapOnly = defaults == setOf(LocationChannelType.TAP_TO_SEND)
        return if (tapOnly && ChannelSelector.hasAutomatic(existing)) existing else existing + defaults
    }

    /**
     * Accepting an add-request adds in-app delivery and keeps whatever else was chosen. Someone
     * new gets only in-app delivery (no extra tap-to-send prompt next to every automatic send).
     */
    fun acceptedChannels(existing: Set<LocationChannelType>?): Set<LocationChannelType> =
        if (existing == null) setOf(LocationChannelType.FAMILY_PUSH) else existing + LocationChannelType.FAMILY_PUSH

    /**
     * True only when it is KNOWN that [peer] doesn't use Urgent Ring, so the "WhatsApp them from
     * Urgent Ring's number" fallback may be used (owner rule: only "if they don't have the app"):
     * this phone is verified, the number was looked up and not found, it was never an app user
     * here before (a pinned key that later disappears may be a block, a removed number or an
     * outage: never a reason to switch to WhatsApp, which isn't end-to-end encrypted), and there
     * is no QR pairing. An unverified phone can't look anyone up, so it never knows. A number
     * that blocked this user before it was ever looked up looks the same as a non-user; the
     * server can't say more without revealing who blocked whom.
     */
    fun knownNotAppUser(qrPaired: Boolean, verified: Boolean, peer: FamilyPeer?): Boolean =
        !qrPaired && verified && peer != null &&
            peer.lastLookupMillis > 0 &&
            peer.status == FamilyPeer.STATUS_NOT_USER &&
            peer.pinnedMillis == 0L &&
            peer.keyChangedMillis == 0L

    /**
     * Automatic in-app sends to a peer whose security key changed are paused until the user
     * confirms the new key on the Family screen: someone who took over their number (for example
     * by reading one WhatsApp code) must not silently start receiving locations.
     */
    fun keyChangeUnconfirmed(peer: FamilyPeer?): Boolean = peer != null && peer.keyChangedMillis > 0

    enum class MemberStatus {
        /** Paired in person by QR code (v1): wins, no server needed. */
        QR_PAIRED,

        /** A verified Urgent Ring user: gets the location in their app. */
        APP_USER,

        /** Looked up: not a verified Urgent Ring user. */
        NOT_APP_USER,

        /** Not looked up yet (or this phone isn't verified, so it can't look anyone up). */
        UNKNOWN
    }

    fun status(qrPaired: Boolean, lookedUp: Boolean, isAppUser: Boolean): MemberStatus = when {
        qrPaired -> MemberStatus.QR_PAIRED
        isAppUser -> MemberStatus.APP_USER
        lookedUp -> MemberStatus.NOT_APP_USER
        else -> MemberStatus.UNKNOWN
    }
}
