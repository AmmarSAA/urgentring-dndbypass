package com.dndbypass.urgentring.locationshare.family.v2

import com.dndbypass.urgentring.locationshare.channel.LocationFix
import org.json.JSONException
import org.json.JSONObject
import java.security.SecureRandom
import java.util.Base64

/**
 * The plaintext inside a Family v2 envelope (backend/FAMILY_V2.md section 6.4): UTF-8 JSON,
 * padded with a "p" filler to the next 256-byte boundary so the length doesn't show the kind.
 * [from] and [to] are E.164 numbers inside the ciphertext; the receiver checks both.
 */
data class FamilyPayload(
    val kind: Kind,
    /** 16 random bytes, base64url: replay protection together with [atMillis]. */
    val id: String,
    val atMillis: Long,
    val from: String,
    val to: String,
    /** The sender's name for themselves (display only; the receiver prefers its own contact name). */
    val name: String? = null,
    /** [Kind.LOCATION] only. */
    val location: LocationFix? = null,
    /** [Kind.LOCATION]: "sim" or "whatsapp" (which kind of call was missed; display only). */
    val call: String? = null,
    /** [Kind.ADD_REQUEST] / [Kind.ADD_RESPONSE]: client nonce, echoed in the response. */
    val req: String? = null,
    /** [Kind.ADD_REQUEST]: optional note, plain text, at most [MAX_MESSAGE_LENGTH] characters. */
    val message: String? = null,
    /** [Kind.ADD_RESPONSE]: "accept". */
    val decision: String? = null
) {
    enum class Kind(val wire: String) {
        LOCATION("loc"),
        ADD_REQUEST("addreq"),
        ADD_RESPONSE("addresp");

        companion object {
            fun fromWire(value: String?): Kind? = entries.firstOrNull { it.wire == value }
        }
    }

    override fun toString(): String = "FamilyPayload(kind=${kind.wire}, at=$atMillis)"

    companion object {
        const val VERSION = 2
        const val PAD_BLOCK = 256
        const val MAX_NAME_LENGTH = 40
        const val MAX_MESSAGE_LENGTH = 80
        const val CALL_SIM = "sim"
        const val CALL_WHATSAPP = "whatsapp"
        const val DECISION_ACCEPT = "accept"
        private const val MAX_PLAINTEXT_BYTES = 1024
        private val E164 = Regex("^\\+[1-9]\\d{6,14}$")
        private val ID = Regex("^[A-Za-z0-9_-]{8,64}$")
        private val random = SecureRandom()

        fun newId(): String = Base64.getUrlEncoder().withoutPadding()
            .encodeToString(ByteArray(16).also { random.nextBytes(it) })

        fun isE164(number: String?): Boolean = number != null && E164.matches(number)

        fun encode(payload: FamilyPayload): ByteArray {
            val json = JSONObject()
            json.put("v", VERSION)
            json.put("kind", payload.kind.wire)
            json.put("id", payload.id)
            json.put("at", payload.atMillis)
            json.put("from", payload.from)
            json.put("to", payload.to)
            payload.name?.trim()?.take(MAX_NAME_LENGTH)?.takeIf { it.isNotEmpty() }?.let { json.put("name", it) }
            payload.location?.let {
                val loc = JSONObject()
                loc.put("lat", it.latitude)
                loc.put("lng", it.longitude)
                it.accuracyMeters?.let { acc -> loc.put("acc", acc.toDouble()) }
                loc.put("fix", it.timeMillis)
                json.put("loc", loc)
            }
            payload.call?.let { json.put("call", it) }
            payload.req?.let { json.put("req", it) }
            payload.message?.let { json.put("msg", sanitizeMessage(it)) }
            payload.decision?.let { json.put("decision", it) }
            return pad(json.toString())
        }

        /** Adds `"p":"000…"` so the UTF-8 length is a multiple of [PAD_BLOCK]. */
        internal fun pad(json: String): ByteArray {
            require(json.endsWith("}"))
            val base = json.toByteArray(Charsets.UTF_8).size
            val overhead = ",\"p\":\"\"".length
            val filler = (PAD_BLOCK - (base + overhead) % PAD_BLOCK) % PAD_BLOCK
            val padded = json.substring(0, json.length - 1) + ",\"p\":\"" + "0".repeat(filler) + "\"}"
            return padded.toByteArray(Charsets.UTF_8)
        }

        /** Plain text only: no line breaks or control characters, at most 80 characters. */
        fun sanitizeMessage(text: String): String =
            text.replace(Regex("[\\p{Cntrl}\\u2028\\u2029]+"), " ").trim().take(MAX_MESSAGE_LENGTH)

        /** Strict decode; null for anything malformed, oversized or of an unknown version. Never throws. */
        fun decode(bytes: ByteArray): FamilyPayload? {
            if (bytes.isEmpty() || bytes.size > MAX_PLAINTEXT_BYTES) return null
            return try {
                val json = JSONObject(String(bytes, Charsets.UTF_8))
                if (json.optInt("v", -1) != VERSION) return null
                val kind = Kind.fromWire(json.optString("kind")) ?: return null
                val id = json.optString("id").takeIf { ID.matches(it) } ?: return null
                val at = (json.opt("at") as? Number)?.toLong()?.takeIf { it > 0 } ?: return null
                val from = json.optString("from").takeIf { isE164(it) } ?: return null
                val to = json.optString("to").takeIf { isE164(it) } ?: return null
                val name = json.optString("name", "").trim().takeIf { it.isNotEmpty() }
                if (name != null && name.length > MAX_NAME_LENGTH) return null
                val location = if (kind == Kind.LOCATION) {
                    val loc = json.optJSONObject("loc") ?: return null
                    val lat = (loc.opt("lat") as? Number)?.toDouble()?.takeIf { it in -90.0..90.0 } ?: return null
                    val lng = (loc.opt("lng") as? Number)?.toDouble()?.takeIf { it in -180.0..180.0 } ?: return null
                    val acc = (loc.opt("acc") as? Number)?.toFloat()?.takeIf { it >= 0f && it.isFinite() && it < 1_000_000f }
                    val fix = (loc.opt("fix") as? Number)?.toLong()?.takeIf { it > 0 } ?: at
                    LocationFix(lat, lng, acc, fix)
                } else {
                    null
                }
                val call = json.optString("call", "").takeIf { it == CALL_SIM || it == CALL_WHATSAPP }
                val req = json.optString("req", "").takeIf { it.isNotEmpty() }
                if (req != null && !ID.matches(req)) return null
                if ((kind == Kind.ADD_REQUEST || kind == Kind.ADD_RESPONSE) && req == null) return null
                val message = json.optString("msg", "").takeIf { it.isNotEmpty() }
                if (message != null && message.length > MAX_MESSAGE_LENGTH) return null
                val decision = json.optString("decision", "").takeIf { it.isNotEmpty() }
                if (kind == Kind.ADD_RESPONSE && decision != DECISION_ACCEPT) return null
                FamilyPayload(
                    kind = kind,
                    id = id,
                    atMillis = at,
                    from = from,
                    to = to,
                    name = name,
                    location = location,
                    call = call,
                    req = req,
                    message = message?.let { sanitizeMessage(it) },
                    decision = decision
                )
            } catch (e: JSONException) {
                null
            }
        }
    }
}
