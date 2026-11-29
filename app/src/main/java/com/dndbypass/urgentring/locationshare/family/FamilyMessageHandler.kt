package com.dndbypass.urgentring.locationshare.family

import android.content.Context
import com.dndbypass.urgentring.data.AppDatabase
import com.dndbypass.urgentring.data.DebugLogger
import com.dndbypass.urgentring.data.SettingsRepository
import com.dndbypass.urgentring.locationshare.family.v2.FamilyInboxHandler
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.withContext

/**
 * Handles one message from a paired topic (from the listener service or the poll worker):
 * decrypts it, drops own / replayed / stale ones, and acts on the rest. Safe to call twice
 * for the same message: the database claim lets only the first one through.
 */
object FamilyMessageHandler {

    suspend fun handle(context: Context, event: NtfyEvent) {
        val app = context.applicationContext
        // Family v2: the verified number's private inbox uses its own format (never mixed with pairings).
        if (FamilyInboxHandler.handle(app, event)) return
        val dao = AppDatabase.get(app).familyPairingDao()
        val pairing = dao.findByTopic(event.topic) ?: return
        if (event.time > 0) dao.advanceReceived(pairing.topic, event.time)

        val key = FamilyPairingRepository.keyOf(pairing) ?: return
        val plaintext = FamilyCrypto.open(key, event.message, pairing.topic)
        if (plaintext == null) {
            // Not from the paired phone (or corrupted): anyone who guessed the topic could post.
            DebugLogger.log(app, "Family: message on a paired topic failed to decrypt — ignored")
            return
        }
        val message = FamilyMessage.decode(plaintext.toString(Charsets.UTF_8)) ?: run {
            DebugLogger.log(app, "Family: unreadable message — ignored")
            return
        }
        val decision = FamilyMessagePolicy.decide(
            message,
            SettingsRepository(app).familyDeviceId(),
            pairing.lastPeerSentAtMillis,
            System.currentTimeMillis()
        )
        if (decision != FamilyMessagePolicy.Decision.ACCEPT) {
            if (decision != FamilyMessagePolicy.Decision.OWN_MESSAGE) {
                DebugLogger.log(app, "Family: ${message.kind.wire} ignored ($decision)")
            }
            return
        }
        if (dao.claimPeerMessage(pairing.topic, message.sentAtMillis) != 1) return

        when (message.kind) {
            FamilyMessage.Kind.LOCATION -> {
                val location = message.location ?: return
                if (!pairing.receiveEnabled) {
                    DebugLogger.log(app, "Family: location from ${pairing.peerNormalizedNumber} received, alerts off — not shown")
                    return
                }
                FamilyAlertNotifier.showLocation(app, pairing, location)
                DebugLogger.log(app, "Family: location alert shown for ${pairing.peerNormalizedNumber}")
            }
            FamilyMessage.Kind.HELLO -> {
                dao.markConfirmed(pairing.topic)
                DebugLogger.log(app, "Family: pairing with ${pairing.peerNormalizedNumber} confirmed")
            }
            FamilyMessage.Kind.BYE -> {
                FamilyAlertNotifier.showUnpaired(app, pairing)
                // Deleting the pairing changes the listener's subscriptions, which cancels the
                // stream coroutine this runs in (and stops the service after the last pairing).
                // The unpair must still finish, or the contact would keep family push selected.
                withContext(NonCancellable) {
                    FamilyPairingRepository.get(app).unpair(pairing, tellPeer = false)
                }
            }
        }
    }
}
