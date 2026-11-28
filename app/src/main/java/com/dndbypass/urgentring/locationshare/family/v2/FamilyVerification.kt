package com.dndbypass.urgentring.locationshare.family.v2

import android.content.Context
import com.dndbypass.urgentring.backend.ApiError
import com.dndbypass.urgentring.backend.ApiResult
import com.dndbypass.urgentring.backend.BackendClient
import com.dndbypass.urgentring.backend.FamilyErrorCode
import com.dndbypass.urgentring.data.AppDatabase
import com.dndbypass.urgentring.data.DebugLogger
import com.dndbypass.urgentring.data.PhoneNumberNormalizer
import com.dndbypass.urgentring.locationshare.family.FamilyListener
import java.util.Locale

/** Result of a verification step, for the UI. */
sealed interface FamilyOutcome {
    data object Ok : FamilyOutcome

    /** [error] null = a local problem (bad number, Keystore unavailable…), see [localReason]. */
    data class Failed(val error: ApiError?, val localReason: LocalReason? = null) : FamilyOutcome

    enum class LocalReason { BAD_NUMBER, NO_CODE_PENDING, KEYSTORE, NOT_VERIFIED, NOT_APP_USER, ALREADY_ASKED }
}

/**
 * Verifying this install's own phone number once, with a 6-digit code the Urgent Ring server
 * sends to it by WhatsApp (FAMILY_V2.md 1.2–1.6). Confirming registers a fresh X25519 public
 * key and gets a private inbox topic. The number goes to the server only here; it is stored
 * there as a keyed hash plus a masked form.
 */
object FamilyVerification {

    /** E.164 for the server, or null. */
    fun toE164(raw: String): String? =
        PhoneNumberNormalizer.normalize(raw.trim())?.takeIf { FamilyPayload.isE164(it) }

    suspend fun start(context: Context, rawNumber: String): FamilyOutcome {
        val app = context.applicationContext
        val number = toE164(rawNumber) ?: return FamilyOutcome.Failed(null, FamilyOutcome.LocalReason.BAD_NUMBER)
        val locale = Locale.getDefault().language.takeIf { it.length in 2..3 }
        return when (val r = BackendClient.get(app).familyVerifyStart(number, locale)) {
            is ApiResult.Success -> {
                val now = System.currentTimeMillis()
                FamilyIdentity.get(app).setPending(
                    IdentityState.Pending(
                        number = number,
                        verificationId = r.value.verificationId,
                        expiresAtMillis = now + r.value.expiresInSec * 1000L,
                        resendAtMillis = now + r.value.resendAfterSec * 1000L,
                        deliveredVia = r.value.deliveredVia
                    )
                )
                DebugLogger.log(app, "Family v2: verification code sent (${r.value.deliveredVia ?: "?"})")
                FamilyOutcome.Ok
            }
            is ApiResult.Failure -> {
                DebugLogger.log(app, "Family v2: verification start failed (${r.error.detail()})")
                FamilyOutcome.Failed(r.error)
            }
        }
    }

    /** Confirms the pending code with a brand-new key pair (one per confirm, never reused). */
    suspend fun confirm(context: Context, code: String, inboxAlerts: Boolean = true): FamilyOutcome {
        val app = context.applicationContext
        val identity = FamilyIdentity.get(app)
        val pending = identity.pending.value ?: return FamilyOutcome.Failed(null, FamilyOutcome.LocalReason.NO_CODE_PENDING)
        val digits = code.filter { it.isDigit() }
        val backend = BackendClient.get(app)
        var attempt = 0
        while (true) {
            val keyPair = FamilyEnvelope.generateKeyPair()
            val r = backend.familyVerifyConfirm(pending.verificationId, digits, FamilyEnvelope.b64(keyPair.publicKey), inboxAlerts)
            when (r) {
                is ApiResult.Success -> {
                    if (!r.value.verified || r.value.keyId != FamilyEnvelope.keyIdString(keyPair.publicKey)) {
                        DebugLogger.log(app, "Family v2: confirm answer didn't match the key sent")
                        return FamilyOutcome.Failed(null, FamilyOutcome.LocalReason.KEYSTORE)
                    }
                    try {
                        identity.saveVerified(pending.number, r.value, keyPair)
                    } catch (e: Exception) {
                        DebugLogger.log(app, "Family v2: could not store the key (${e.javaClass.simpleName})")
                        runCatching { backend.familyDelete() }
                        return FamilyOutcome.Failed(null, FamilyOutcome.LocalReason.KEYSTORE)
                    }
                    identity.inboxAlertsEnabled = inboxAlerts
                    DebugLogger.log(app, "Family v2: number verified")
                    afterIdentityChange(app)
                    // Who in the Location sharing list uses Urgent Ring? (Only those numbers.)
                    runCatching { FamilyDirectory.get(app).lookup(locationShareNumbers(app), force = true) }
                    runCatching { FamilyRequests.sync(app) }
                    return FamilyOutcome.Ok
                }
                is ApiResult.Failure -> {
                    // 409 conflict: that public key is registered elsewhere (astronomically unlikely): new key, once.
                    if (r.error.code == FamilyErrorCode.CONFLICT && attempt++ == 0) continue
                    if (r.error.code == FamilyErrorCode.OTP_EXPIRED || r.error.code == FamilyErrorCode.OTP_LOCKED ||
                        r.error.code == FamilyErrorCode.NOT_FOUND
                    ) {
                        identity.clearPending()
                    }
                    DebugLogger.log(app, "Family v2: confirm failed (${r.error.detail()})")
                    return FamilyOutcome.Failed(r.error)
                }
            }
        }
    }

    fun cancelPending(context: Context) = FamilyIdentity.get(context).clearPending()

    /** "Remove my number": DELETE /v1/family/me, then forget everything local. */
    suspend fun remove(context: Context): FamilyOutcome {
        val app = context.applicationContext
        return when (val r = BackendClient.get(app).familyDelete()) {
            is ApiResult.Success -> {
                wipeLocal(app)
                DebugLogger.log(app, "Family v2: number removed")
                FamilyOutcome.Ok
            }
            is ApiResult.Failure -> FamilyOutcome.Failed(r.error)
        }
    }

    /** Local wipe only (after "Delete server data", which already removed the server rows). */
    suspend fun wipeLocal(context: Context) {
        val app = context.applicationContext
        FamilyIdentity.get(app).wipeLocal(moved = false)
        val db = AppDatabase.get(app)
        db.familyPeerDao().deleteAll()
        db.familyRequestDao().deleteAll()
        afterIdentityChange(app)
    }

    /** GET /v1/family/me: picks up a rotated inbox or "your number moved to another phone". */
    suspend fun refresh(context: Context) {
        val app = context.applicationContext
        val identity = FamilyIdentity.get(app)
        if (!identity.isVerified) return
        val r = BackendClient.get(app).familyMe()
        if (r is ApiResult.Success) {
            val before = identity.inboxTopic
            identity.applyServerState(r.value)
            if (!identity.isVerified) {
                DebugLogger.log(app, "Family v2: this number is no longer verified here (moved=${r.value.moved})")
                AppDatabase.get(app).familyRequestDao().deleteAll()
            }
            if (before != identity.inboxTopic) afterIdentityChange(app)
        }
    }

    private suspend fun afterIdentityChange(app: Context) {
        FamilyListener.sync(app)
    }

    internal suspend fun locationShareNumbers(app: Context): List<String> =
        AppDatabase.get(app).locationShareContactDao().all().map { it.normalizedNumber }.filter { FamilyPayload.isE164(it) }
}
