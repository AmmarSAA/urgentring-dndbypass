package com.dndbypass.urgentring.locationshare.family

import android.content.Context
import com.dndbypass.urgentring.data.AppDatabase
import com.dndbypass.urgentring.data.DebugLogger
import com.dndbypass.urgentring.data.LocationShareStatus
import com.dndbypass.urgentring.locationshare.LocationShareManager
import com.dndbypass.urgentring.locationshare.channel.ChannelAvailability
import com.dndbypass.urgentring.locationshare.channel.LocationChannel
import com.dndbypass.urgentring.locationshare.channel.LocationChannelType
import com.dndbypass.urgentring.locationshare.channel.LocationSendRequest
import com.dndbypass.urgentring.locationshare.channel.SendOutcome
import com.dndbypass.urgentring.locationshare.channel.SetupReason
import com.dndbypass.urgentring.locationshare.family.v2.FamilyDirectory
import com.dndbypass.urgentring.locationshare.family.v2.FamilyIdentity
import com.dndbypass.urgentring.locationshare.family.v2.FamilyMembers
import com.dndbypass.urgentring.locationshare.family.v2.FamilyPayload
import com.dndbypass.urgentring.locationshare.family.v2.FamilyRelayClient
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.delay
import java.io.IOException

/**
 * "Urgent Ring app (encrypted)" (free): sends the location end-to-end encrypted to the family
 * member's Urgent Ring. Two ways, same channel:
 * - QR pairing (v1): sealed with the pairing's key and posted to the shared ntfy topic. Wins
 *   when it exists, because it needs no Urgent Ring server at all.
 * - Verified numbers (Family v2): when both people verified their number, sealed with the
 *   recipient's public key (X25519) and relayed by the server, which never sees the location.
 */
class FamilyPushChannel : LocationChannel {
    override val type = LocationChannelType.FAMILY_PUSH

    override fun availability(context: Context): ChannelAvailability {
        val any = FamilyPairingRepository.get(context).pairings.value.orEmpty().isNotEmpty() ||
            FamilyIdentity.get(context).isVerified
        return if (any) ChannelAvailability.Available else ChannelAvailability.NeedsSetup(SetupReason.NOT_PAIRED)
    }

    override fun availabilityFor(context: Context, normalizedNumber: String): ChannelAvailability = when {
        FamilyPairingRepository.get(context).isPairedNow(normalizedNumber) -> ChannelAvailability.Available
        // Paused until the user confirms the new key (someone may have taken over the number).
        FamilyIdentity.get(context).isVerified &&
            FamilyMembers.keyChangeUnconfirmed(FamilyDirectory.get(context).cachedNow(normalizedNumber)) ->
            ChannelAvailability.NeedsSetup(SetupReason.KEY_CHANGED)
        isVerifiedAppUser(context, normalizedNumber) -> ChannelAvailability.Available
        else -> ChannelAvailability.NeedsSetup(SetupReason.NOT_PAIRED)
    }

    private fun isVerifiedAppUser(context: Context, number: String): Boolean =
        FamilyIdentity.get(context).isVerified && FamilyDirectory.get(context).cachedNow(number)?.isAppUser == true

    override suspend fun send(context: Context, request: LocationSendRequest): SendOutcome {
        val pairing = FamilyPairingRepository.get(context).forNumber(request.normalizedNumber)
            ?: return sendV2(context, request)
        val key = FamilyPairingRepository.keyOf(pairing) ?: return SendOutcome.Failed("pairing key unreadable")
        // Sealed once: a retry after a lost response re-posts the identical message, which the
        // other phone recognizes (same sentAt) and drops instead of alerting twice.
        val sealed = FamilyPublisher.seal(
            context,
            pairing.topic,
            key,
            FamilyMessage.Kind.LOCATION,
            location = request.location,
            senderName = request.senderName
        )
        var lastError: Exception? = null
        repeat(ATTEMPTS) { attempt ->
            try {
                FamilyPublisher.post(pairing.server, pairing.topic, sealed)
                AppDatabase.get(context).locationShareLogDao().transition(
                    request.logId,
                    listOf(LocationShareStatus.PENDING),
                    LocationShareStatus.SENT,
                    System.currentTimeMillis(),
                    null
                )
                DebugLogger.log(context, "Family: location sent to ${request.normalizedNumber}")
                LocationShareManager(context).notifyAutoSent(
                    request.normalizedNumber,
                    request.contactName ?: pairing.peerName,
                    viaFamilyPush = true
                )
                return SendOutcome.Accepted
            } catch (e: CancellationException) {
                throw e
            } catch (e: IOException) {
                lastError = e
                // The phone may be switching networks right after the call; try once more.
                if (attempt < ATTEMPTS - 1) delay(RETRY_DELAY_MS)
            }
        }
        val detail = lastError?.message?.takeIf { it.startsWith("HTTP") } ?: "network"
        DebugLogger.log(context, "Family: send to ${request.normalizedNumber} FAILED ($detail)")
        return SendOutcome.Failed(detail)
    }

    /** Family v2: both numbers verified; end-to-end encrypted through the server relay. */
    private suspend fun sendV2(context: Context, request: LocationSendRequest): SendOutcome {
        if (!FamilyIdentity.get(context).isVerified) return SendOutcome.Failed("not paired")
        val peer = FamilyDirectory.get(context).peerFor(request.normalizedNumber)
        if (peer == null || !peer.isAppUser) return SendOutcome.Failed(DETAIL_NOT_APP_USER)
        if (FamilyMembers.keyChangeUnconfirmed(peer)) {
            DebugLogger.log(context, "Family v2: not sent — security key changed, waiting for the user to confirm it")
            return SendOutcome.Failed(DETAIL_KEY_CHANGED)
        }
        val callSource = if (request.callKey.startsWith("wa:")) FamilyPayload.CALL_WHATSAPP else FamilyPayload.CALL_SIM
        val result = FamilyRelayClient.sendLocation(
            context,
            peer,
            request.location,
            request.senderName.takeIf { it.isNotBlank() },
            callSource,
            FamilyRelayClient.idempotencyKey(request.callKey)
        )
        return when (result) {
            FamilyRelayClient.Result.Sent -> {
                AppDatabase.get(context).locationShareLogDao().transition(
                    request.logId,
                    listOf(LocationShareStatus.PENDING),
                    LocationShareStatus.SENT,
                    System.currentTimeMillis(),
                    null
                )
                DebugLogger.log(context, "Family v2: location sent to ${request.normalizedNumber} (end-to-end encrypted)")
                LocationShareManager(context).notifyAutoSent(request.normalizedNumber, request.contactName, viaFamilyPush = true)
                SendOutcome.Accepted
            }
            FamilyRelayClient.Result.NotAppUser -> SendOutcome.Failed(DETAIL_NOT_APP_USER)
            FamilyRelayClient.Result.KeyChanged -> SendOutcome.Failed(DETAIL_KEY_CHANGED)
            is FamilyRelayClient.Result.Failed -> {
                DebugLogger.log(context, "Family v2: send to ${request.normalizedNumber} FAILED (${result.detail})")
                SendOutcome.Failed(result.detail)
            }
        }
    }

    companion object {
        /** The recipient isn't a verified Urgent Ring user: the WhatsApp fallback may take over. */
        const val DETAIL_NOT_APP_USER = "NOT_APP_USER"

        /** Not sent: the recipient's security key changed and the user hasn't confirmed it. */
        const val DETAIL_KEY_CHANGED = "KEY_CHANGED_UNCONFIRMED"
        private const val ATTEMPTS = 2
        private const val RETRY_DELAY_MS = 4_000L
    }
}
