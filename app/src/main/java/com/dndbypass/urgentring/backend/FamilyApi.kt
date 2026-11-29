package com.dndbypass.urgentring.backend

import org.json.JSONArray
import org.json.JSONObject

/**
 * Family v2 wire models (backend/FAMILY_V2.md section 1, the /v1/family endpoints) and their JSON. Pure, so
 * every response and error is unit tested on the JVM. The server never sees plaintext
 * locations here: envelopes are opaque base64url strings sealed by the app.
 */
data class FamilyInbox(val server: String, val topic: String) {
    // The topic is a capability (anyone who knows it can post); keep it out of logs.
    override fun toString(): String = "FamilyInbox(server=$server)"
}

data class FamilyMe(
    val verified: Boolean,
    val moved: Boolean,
    val numberMasked: String? = null,
    val keyId: String? = null,
    val inbox: FamilyInbox? = null,
    val verifiedAtMillis: Long? = null,
    val inboxAlerts: Boolean = true,
    val pendingIncomingRequests: Int = 0
)

data class FamilyVerifyStart(
    val verificationId: String,
    val expiresInSec: Int,
    val resendAfterSec: Int,
    /** whatsapp_cloud, whatsapp_pool or dev_log (non-production servers only). */
    val deliveredVia: String?
)

data class FamilyLookupResult(
    val number: String,
    val found: Boolean,
    val keyId: String? = null,
    val publicKey: String? = null,
    val caps: List<String> = emptyList()
) {
    override fun toString(): String = "FamilyLookupResult(found=$found)"
}

data class FamilyRequestCreated(val requestId: String, val expiresAtMillis: Long?)

data class FamilyRequestView(
    val requestId: String,
    /** "in" or "out". */
    val dir: String,
    val state: String,
    val peerKeyId: String?,
    val createdAtMillis: Long?,
    val expiresAtMillis: Long?,
    /** Only for dir=in and state=pending. */
    val envelope: String? = null,
    val senderPublicKey: String? = null
) {
    override fun toString(): String = "FamilyRequestView(dir=$dir, state=$state)"
}

/** Error codes the family endpoints add (FAMILY_V2.md 1.11), read from [ApiError.code]. */
object FamilyErrorCode {
    const val NOT_VERIFIED = "not_verified"
    const val KEY_MISMATCH = "key_mismatch"
    const val REQUEST_EXISTS = "request_exists"
    const val OTP_INVALID = "otp_invalid"
    const val OTP_EXPIRED = "otp_expired"
    const val OTP_LOCKED = "otp_locked"
    const val DELIVERY_BLOCKED = "delivery_blocked"
    const val NOT_ON_WHATSAPP = "not_on_whatsapp"
    const val DELIVERY_UNAVAILABLE = "delivery_unavailable"
    const val ENVELOPE_INVALID = "envelope_invalid"
    const val FEATURE_DISABLED = "feature_disabled"
    const val RATE_LIMITED = "rate_limited"
    const val NOT_FOUND = "not_found"
    const val CONFLICT = "conflict"
}

object FamilyApiJson {
    fun verifyStartRequest(phoneNumber: String, locale: String?): String = JSONObject().apply {
        put("phoneNumber", phoneNumber)
        put("channel", "whatsapp")
        locale?.takeIf { LOCALE.matches(it) }?.let { put("locale", it) }
    }.toString()

    fun verifyConfirmRequest(verificationId: String, code: String, publicKey: String, inboxAlerts: Boolean): String =
        JSONObject().apply {
            put("verificationId", verificationId)
            put("code", code)
            put("publicKey", publicKey)
            put("inboxAlerts", inboxAlerts)
        }.toString()

    fun keyRequest(publicKey: String): String = JSONObject().put("publicKey", publicKey).toString()

    fun lookupRequest(numbers: List<String>, senderKeyId: String? = null): String = JSONObject().apply {
        put("numbers", JSONArray(numbers))
        if (senderKeyId != null) put("senderKeyId", senderKeyId)
    }.toString()

    fun relayRequest(toKeyId: String, envelope: String, idempotencyKey: String): String = JSONObject().apply {
        put("to", toKeyId)
        put("envelope", envelope)
        put("idempotencyKey", idempotencyKey)
    }.toString()

    fun respondRequest(decision: String, envelope: String?): String = JSONObject().apply {
        put("decision", decision)
        envelope?.let { put("envelope", it) }
    }.toString()

    fun numberRequest(number: String): String = JSONObject().put("number", number).toString()

    fun parseMe(body: String): FamilyMe {
        val json = JSONObject(body)
        val verified = json.getBoolean("verified")
        val moved = json.optBoolean("moved", false)
        if (!verified) return FamilyMe(verified = false, moved = moved)
        val inbox = json.optJSONObject("inbox")?.let { FamilyInbox(it.getString("server"), it.getString("topic")) }
        return FamilyMe(
            verified = true,
            moved = moved,
            numberMasked = json.str("numberMasked"),
            keyId = json.getString("keyId"),
            inbox = inbox ?: throw org.json.JSONException("inbox missing"),
            verifiedAtMillis = ApiJson.parseInstant(json.str("verifiedAt")),
            inboxAlerts = json.optBoolean("inboxAlerts", true),
            pendingIncomingRequests = json.optInt("pendingIncomingRequests", 0)
        )
    }

    fun parseVerifyStart(body: String): FamilyVerifyStart {
        val json = JSONObject(body)
        return FamilyVerifyStart(
            verificationId = json.getString("verificationId"),
            expiresInSec = json.optInt("expiresInSec", 600),
            resendAfterSec = json.optInt("resendAfterSec", 60),
            deliveredVia = json.str("deliveredVia")
        )
    }

    fun parseKey(body: String): String = JSONObject(body).getString("keyId")

    fun parseInbox(body: String): FamilyInbox {
        val inbox = JSONObject(body).getJSONObject("inbox")
        return FamilyInbox(inbox.getString("server"), inbox.getString("topic"))
    }

    fun parseLookup(body: String): List<FamilyLookupResult> {
        val array = JSONObject(body).getJSONArray("results")
        return (0 until array.length()).map { i ->
            val r = array.getJSONObject(i)
            val found = r.optBoolean("found", false)
            FamilyLookupResult(
                number = r.getString("number"),
                found = found && r.str("publicKey") != null && r.str("keyId") != null,
                keyId = r.str("keyId"),
                publicKey = r.str("publicKey"),
                caps = r.optJSONArray("caps")?.let { caps -> (0 until caps.length()).map { caps.optString(it) } }.orEmpty()
            )
        }
    }

    fun parseRelay(body: String): String = JSONObject(body).getString("id")

    fun parseRequestCreated(body: String): FamilyRequestCreated {
        val json = JSONObject(body)
        return FamilyRequestCreated(json.getString("requestId"), ApiJson.parseInstant(json.str("expiresAt")))
    }

    fun parseRequests(body: String): List<FamilyRequestView> {
        val array = JSONObject(body).getJSONArray("requests")
        return (0 until array.length()).map { i ->
            val r = array.getJSONObject(i)
            FamilyRequestView(
                requestId = r.getString("requestId"),
                dir = r.getString("dir"),
                state = r.getString("state"),
                peerKeyId = r.str("peerKeyId"),
                createdAtMillis = ApiJson.parseInstant(r.str("createdAt")),
                expiresAtMillis = ApiJson.parseInstant(r.str("expiresAt")),
                envelope = r.str("envelope"),
                senderPublicKey = r.str("senderPublicKey")
            )
        }
    }

    /** `{ "requestId", "state" }`: the state after responding. */
    fun parseRespond(body: String): String = JSONObject(body).getString("state")

    private val LOCALE = Regex("^[A-Za-z]{2,3}([-_][A-Za-z0-9]{2,8})?$")

    private fun JSONObject.str(name: String): String? =
        if (!has(name) || isNull(name)) null else optString(name, "").takeIf { it.isNotEmpty() }
}

/** One inbox line (the ntfy message body) as the server wraps it (FAMILY_V2.md 6.4). */
sealed interface FamilyInboxMessage {
    data class Envelope(val relayId: String?, val senderPublicKey: String, val envelope: String, val requestIdHint: String?) : FamilyInboxMessage {
        override fun toString(): String = "Envelope(request=${requestIdHint != null})"
    }

    /** A hint only: never trusted, it just triggers an authenticated refresh. */
    data class Sys(val event: String) : FamilyInboxMessage

    companion object {
        private val REQUEST_ID = Regex("^req_[A-Za-z0-9_-]{16}$")

        fun parse(text: String): FamilyInboxMessage? = try {
            val json = JSONObject(text)
            if (json.optInt("v", -1) != 2) {
                null
            } else {
                when (json.optString("type")) {
                    "env" -> {
                        val spk = json.optString("spk", "").takeIf { it.isNotEmpty() && it.length <= 64 }
                        val env = json.optString("env", "").takeIf { it.isNotEmpty() }
                        if (spk == null || env == null) {
                            null
                        } else {
                            Envelope(
                                relayId = json.optString("id", "").takeIf { it.isNotEmpty() },
                                senderPublicKey = spk,
                                envelope = env,
                                requestIdHint = json.optString("rq", "").takeIf { REQUEST_ID.matches(it) }
                            )
                        }
                    }
                    "sys" -> json.optString("event", "").takeIf { it.isNotEmpty() && it.length <= 40 }?.let { Sys(it) }
                    else -> null
                }
            }
        } catch (e: org.json.JSONException) {
            null
        }
    }
}
