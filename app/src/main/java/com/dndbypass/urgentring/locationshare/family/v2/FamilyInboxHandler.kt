package com.dndbypass.urgentring.locationshare.family.v2

import android.content.Context
import com.dndbypass.urgentring.backend.FamilyInboxMessage
import com.dndbypass.urgentring.data.AppCoroutineScope
import com.dndbypass.urgentring.data.AppDatabase
import com.dndbypass.urgentring.data.ContactLookup
import com.dndbypass.urgentring.data.DebugLogger
import com.dndbypass.urgentring.data.FamilyPeer
import com.dndbypass.urgentring.data.FamilyRequest
import com.dndbypass.urgentring.locationshare.family.FamilyAlertNotifier
import com.dndbypass.urgentring.locationshare.family.FamilyPairingRepository
import com.dndbypass.urgentring.locationshare.family.NtfyEvent
import kotlinx.coroutines.launch

/**
 * Handles one message on this install's private Family v2 inbox topic (app plan 4.5). Anyone
 * who learned the topic could post to it, so nothing is trusted until the envelope opens with
 * our key AND the sender's key is the one the directory has for the number inside it. Never
 * logs numbers, names or locations.
 */
object FamilyInboxHandler {

    /** True if [event] was on the inbox topic (handled or dropped here); false = not ours. */
    suspend fun handle(context: Context, event: NtfyEvent): Boolean {
        val app = context.applicationContext
        val identity = FamilyIdentity.get(app)
        if (event.topic != identity.inboxTopic) return false
        if (event.time > 0) identity.lastInboxSeconds = event.time
        when (val message = FamilyInboxMessage.parse(event.message)) {
            null -> DebugLogger.log(app, "Family v2: unreadable inbox message — ignored")
            is FamilyInboxMessage.Sys -> AppCoroutineScope.io.launch {
                // A hint only: refresh over the authenticated API.
                runCatching { FamilyVerification.refresh(app) }
                runCatching { FamilyRequests.sync(app) }
            }
            is FamilyInboxMessage.Envelope -> handleEnvelope(app, message)
        }
        return true
    }

    private suspend fun handleEnvelope(app: Context, message: FamilyInboxMessage.Envelope) {
        val payload = openAndVerify(app, message.envelope, message.senderPublicKey) ?: return
        val dao = AppDatabase.get(app).familyPeerDao()
        val now = System.currentTimeMillis()
        val peer = dao.find(payload.from) ?: return
        val recent = InboxPolicy.decodeRecent(peer.recentIds, now)
        val freshness = InboxPolicy.freshness(payload, FamilyIdentity.get(app).verifiedNumber, recent, now, peer.lastPeerSentAtMillis)
        if (freshness != InboxPolicy.Freshness.ACCEPT) {
            DebugLogger.log(app, "Family v2: ${payload.kind.wire} ignored ($freshness)")
            return
        }
        // Claim atomically: the stream and the poll worker may both see this message.
        if (dao.claim(payload.from, peer.recentIds, InboxPolicy.withRecent(peer.recentIds, payload.id, now), payload.atMillis) != 1) return

        when (payload.kind) {
            FamilyPayload.Kind.LOCATION -> showLocation(app, payload, peer)
            FamilyPayload.Kind.ADD_REQUEST -> {
                val requestId = message.requestIdHint ?: run {
                    // No id: the authenticated list has it.
                    runCatching { FamilyRequests.sync(app) }
                    return
                }
                FamilyRequests.upsertIncoming(app, requestId, payload, expiresAtMillis = null, notify = true)
            }
            FamilyPayload.Kind.ADD_RESPONSE -> FamilyRequests.onAccepted(app, payload, message.requestIdHint)
        }
    }

    private suspend fun showLocation(app: Context, payload: FamilyPayload, peer: FamilyPeer) {
        val fix = payload.location ?: return
        if (!FamilyIdentity.get(app).inboxAlertsEnabled) {
            DebugLogger.log(app, "Family v2: location received, alerts off — not shown")
            return
        }
        val contactName = ContactLookup.displayNameFor(app, payload.from)
        val known = contactName != null ||
            AppDatabase.get(app).locationShareContactDao().find(payload.from) != null ||
            FamilyPairingRepository.get(app).forNumber(payload.from) != null ||
            AppDatabase.get(app).familyRequestDao().byDirection(FamilyRequest.DIR_OUT)
                .any { it.peerNormalizedNumber == payload.from && it.state == FamilyRequestState.ACCEPTED } ||
            AppDatabase.get(app).familyRequestDao().byDirection(FamilyRequest.DIR_IN)
                .any { it.peerNormalizedNumber == payload.from && it.state == FamilyRequestState.ACCEPTED }
        val name = contactName ?: payload.name ?: payload.from
        val whatsAppCall = payload.call == FamilyPayload.CALL_WHATSAPP
        when (InboxPolicy.presentation(known, peer.trust)) {
            InboxPolicy.Presentation.ALERT -> FamilyAlertNotifier.showLocationV2(app, name, payload.from, fix, whatsAppCall)
            InboxPolicy.Presentation.QUIET -> FamilyAlertNotifier.showUnknownSenderLocation(app, name, payload.from, fix)
            InboxPolicy.Presentation.DROP -> return
        }
        DebugLogger.log(app, "Family v2: location alert shown")
    }

    /**
     * Opens an envelope addressed to this install and binds it to the number inside: the
     * sender's key ([senderPublicKeyB64], copied in by the server from its directory) must be
     * pinned for that number, or a fresh lookup of the number must return it. Updates the pin
     * (and flags a key change). Null = drop.
     */
    internal suspend fun openAndVerify(app: Context, envelope: String, senderPublicKeyB64: String): FamilyPayload? {
        val identity = FamilyIdentity.get(app)
        val me = identity.verified ?: return null
        val keys = identity.keyPair() ?: return null
        val header = FamilyEnvelope.parseHeader(envelope) ?: run {
            DebugLogger.log(app, "Family v2: malformed envelope — ignored")
            return null
        }
        if (header.recipientKeyId != me.keyId) {
            DebugLogger.log(app, "Family v2: message for an old key — ignored")
            return null
        }
        val spk = FamilyEnvelope.unb64(senderPublicKeyB64)?.takeIf { it.size == FamilyEnvelope.KEY_BYTES } ?: return null
        if (FamilyEnvelope.keyIdString(spk) != header.senderKeyId) return null
        val plaintext = FamilyEnvelope.open(keys.privateKey, keys.publicKey, envelope, spk) ?: run {
            DebugLogger.log(app, "Family v2: message failed to decrypt — ignored")
            return null
        }
        val payload = FamilyPayload.decode(plaintext) ?: run {
            DebugLogger.log(app, "Family v2: unreadable message — ignored")
            return null
        }
        if (payload.to != me.number || payload.from == me.number) return null

        val directory = FamilyDirectory.get(app)
        val dao = AppDatabase.get(app).familyPeerDao()
        val existing = dao.find(payload.from)
        val pinned = existing?.keyId?.takeIf { existing.pinnedMillis > 0 }
        // Sender-bound and free on the server: a forged "from" can't use up our lookup quota.
        val directoryKeyId = if (pinned == header.senderKeyId) pinned else directory.verifySender(payload.from, header.senderKeyId)
        val check = InboxPolicy.keyCheck(pinned, header.senderKeyId, directoryKeyId)
        if (check == InboxPolicy.KeyCheck.MISMATCH) {
            DebugLogger.log(app, "Family v2: sender key doesn't match their number — ignored")
            return null
        }
        // The lookup (if any) already stored and pinned the key; make sure the row exists.
        val now = System.currentTimeMillis()
        val row = dao.find(payload.from) ?: FamilyPeer.unknown(payload.from)
        if (row.keyId != header.senderKeyId || row.pinnedMillis == 0L) {
            dao.upsert(
                row.copy(
                    status = FamilyPeer.STATUS_APP_USER,
                    keyId = header.senderKeyId,
                    publicKeyB64 = senderPublicKeyB64,
                    pinnedMillis = now,
                    keyChangedMillis = if (check == InboxPolicy.KeyCheck.CHANGED_CONFIRMED) now else row.keyChangedMillis,
                    lastLookupMillis = maxOf(row.lastLookupMillis, now)
                )
            )
            if (check == InboxPolicy.KeyCheck.CHANGED_CONFIRMED) {
                runCatching { FamilyAlertNotifier.showKeyChanged(app, payload.from) }
            }
        }
        return payload
    }
}
