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
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.delay
import java.io.IOException

/**
 * Family push (free): sends the location, encrypted with the pairing's key, to the paired
 * family member's phone through their shared ntfy topic. Only available for a caller whose
 * number was paired; the relay sees only the sealed text.
 */
class FamilyPushChannel : LocationChannel {
    override val type = LocationChannelType.FAMILY_PUSH

    override fun availability(context: Context): ChannelAvailability {
        val any = FamilyPairingRepository.get(context).pairings.value.orEmpty().isNotEmpty()
        return if (any) ChannelAvailability.Available else ChannelAvailability.NeedsSetup(SetupReason.NOT_PAIRED)
    }

    override fun availabilityFor(context: Context, normalizedNumber: String): ChannelAvailability =
        if (FamilyPairingRepository.get(context).isPairedNow(normalizedNumber)) {
            ChannelAvailability.Available
        } else {
            ChannelAvailability.NeedsSetup(SetupReason.NOT_PAIRED)
        }

    override suspend fun send(context: Context, request: LocationSendRequest): SendOutcome {
        val pairing = FamilyPairingRepository.get(context).forNumber(request.normalizedNumber)
            ?: return SendOutcome.Failed("not paired")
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

    private companion object {
        const val ATTEMPTS = 2
        const val RETRY_DELAY_MS = 4_000L
    }
}
