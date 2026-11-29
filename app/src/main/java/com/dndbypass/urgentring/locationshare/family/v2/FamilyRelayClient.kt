package com.dndbypass.urgentring.locationshare.family.v2

import android.content.Context
import com.dndbypass.urgentring.backend.ApiResult
import com.dndbypass.urgentring.backend.BackendClient
import com.dndbypass.urgentring.backend.FamilyErrorCode
import com.dndbypass.urgentring.data.DebugLogger
import com.dndbypass.urgentring.data.FamilyPeer
import com.dndbypass.urgentring.locationshare.channel.LocationFix
import kotlinx.coroutines.delay
import java.security.MessageDigest

/**
 * Sends a location to another verified Urgent Ring user, end-to-end encrypted: sealed here with
 * their public key (FamilyEnvelope), relayed by the server to their private inbox as an opaque
 * blob. The server never sees the location.
 */
object FamilyRelayClient {
    sealed interface Result {
        data object Sent : Result

        /** They aren't (or are no longer) a verified Urgent Ring user. */
        data object NotAppUser : Result

        /**
         * Their security key changed (for example they reinstalled, or someone else verified
         * their number) and the user hasn't confirmed it: locations are not sent to the new key.
         */
        data object KeyChanged : Result

        data class Failed(val detail: String) : Result
    }

    private const val ATTEMPTS = 2
    private const val RETRY_DELAY_MS = 4_000L

    /** The server's idempotency key for one missed call (same call → same key on retries). */
    fun idempotencyKey(callKey: String): String {
        val digest = MessageDigest.getInstance("SHA-256").digest("$callKey:family".toByteArray(Charsets.UTF_8))
        return FamilyEnvelope.b64(digest).take(32)
    }

    suspend fun sendLocation(
        context: Context,
        peer: FamilyPeer,
        fix: LocationFix,
        senderName: String?,
        callSource: String?,
        idempotencyKey: String
    ): Result {
        val app = context.applicationContext
        val identity = FamilyIdentity.get(app)
        val me = identity.verified ?: return Result.Failed("not verified")
        val keys = identity.keyPair() ?: return Result.Failed("identity key unreadable")
        val payload = FamilyPayload(
            kind = FamilyPayload.Kind.LOCATION,
            id = FamilyPayload.newId(),
            atMillis = System.currentTimeMillis(),
            from = me.number,
            to = peer.normalizedNumber,
            name = senderName,
            location = fix,
            call = callSource
        )
        return send(app, peer, keys, FamilyPayload.encode(payload), idempotencyKey, pauseOnKeyChange = true) { to, env, key ->
            BackendClient.get(app).familyRelay(to, env, key)
        }
    }

    /**
     * Seals [plaintext] for [peer] and posts it with [post]. A stale recipient key is looked up
     * once more and retried once; network / 5xx errors are retried once with the same envelope
     * and idempotency key, so the server posts at most one copy. With [pauseOnKeyChange]
     * (locations), nothing is sealed for a key the user hasn't confirmed after a change, including
     * one learned from the refresh after KEY_MISMATCH.
     */
    internal suspend fun <T> send(
        app: Context,
        initialPeer: FamilyPeer,
        keys: FamilyEnvelope.KeyPair,
        plaintext: ByteArray,
        idempotencyKey: String,
        pauseOnKeyChange: Boolean = false,
        post: suspend (toKeyId: String, envelope: String, idempotencyKey: String) -> ApiResult<T>
    ): Result {
        var peer = initialPeer
        var refreshedRecipient = false
        var attempt = 0
        var lastDetail = "network"
        while (true) {
            if (pauseOnKeyChange && FamilyMembers.keyChangeUnconfirmed(peer)) return Result.KeyChanged
            val recipientKey = peer.publicKeyB64?.let { FamilyEnvelope.unb64(it) }
            val recipientKeyId = peer.keyId
            if (!peer.isAppUser || recipientKey == null || recipientKeyId == null) return Result.NotAppUser
            val envelope = try {
                FamilyEnvelope.seal(keys.privateKey, keys.publicKey, recipientKey, plaintext)
            } catch (e: Exception) {
                return Result.Failed("seal ${e.javaClass.simpleName}")
            }
            // The same envelope for the network retry, so a replayed response matches what was sent.
            while (attempt < ATTEMPTS) {
                when (val r = post(recipientKeyId, envelope, idempotencyKey)) {
                    is ApiResult.Success -> return Result.Sent
                    is ApiResult.Failure -> {
                        val error = r.error
                        lastDetail = error.detail()
                        when {
                            error.code == FamilyErrorCode.KEY_MISMATCH && error.which == "recipient" && !refreshedRecipient -> {
                                refreshedRecipient = true
                                val fresh = FamilyDirectory.get(app).lookup(listOf(peer.normalizedNumber), force = true)[peer.normalizedNumber]
                                if (fresh == null || !fresh.isAppUser) return Result.NotAppUser
                                peer = fresh
                                break // re-seal for the new key
                            }
                            error.code == FamilyErrorCode.KEY_MISMATCH -> {
                                // Our own identity is stale (re-verified elsewhere): refresh and stop.
                                runCatching { FamilyVerification.refresh(app) }
                                return Result.Failed(lastDetail)
                            }
                            error.code == FamilyErrorCode.NOT_VERIFIED -> {
                                runCatching { FamilyVerification.refresh(app) }
                                return Result.Failed(lastDetail)
                            }
                            error.retryable -> {
                                attempt++
                                if (attempt < ATTEMPTS) delay(RETRY_DELAY_MS)
                            }
                            else -> return Result.Failed(lastDetail)
                        }
                    }
                }
            }
            if (attempt >= ATTEMPTS) {
                DebugLogger.log(app, "Family v2: relay failed ($lastDetail)")
                return Result.Failed(lastDetail)
            }
        }
    }
}
