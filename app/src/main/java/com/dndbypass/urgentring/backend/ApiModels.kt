package com.dndbypass.urgentring.backend

import org.json.JSONArray
import org.json.JSONException
import org.json.JSONObject

/**
 * Wire models for the Urgent Ring backend (backend/API.md, v1) and their JSON (de)serialisation.
 * Plain data + org.json only, so the whole mapping is unit tested on the JVM.
 *
 * Parsing is lenient about unknown / missing optional fields (a newer server may add some) but
 * throws [JSONException] when a required field is missing, which the client reports as
 * [ApiErrorKind.BAD_RESPONSE].
 */

/** Membership tier. [rank] orders them (free < basic < pro). */
enum class Tier(val wire: String, val rank: Int) {
    FREE("free", 0),
    BASIC("basic", 1),
    PRO("pro", 2);

    fun includes(other: Tier): Boolean = rank >= other.rank

    companion object {
        /** Unknown values (a tier a newer server invented) count as free: never unlock by accident. */
        fun fromWire(value: String?): Tier = entries.firstOrNull { it.wire == value } ?: FREE
    }
}

data class DeviceRegistration(val deviceId: String, val token: String)

data class OwnNumber(val status: WhatsAppLinkState, val phoneMasked: String?)

data class WhatsAppInfo(val available: Boolean, val routes: List<String>, val ownNumber: OwnNumber?)

data class TelegramChat(val chatId: String, val type: String)

data class TelegramInfo(val available: Boolean, val linked: Boolean, val chats: List<TelegramChat>)

/**
 * Server-wide feature switches (GET /v1/me and GET /v1/features `features`). The server owner can
 * turn the WhatsApp-Web features ([waPool], [waOwnLink]) off without an app update. A server that
 * predates the field sends none, and a missing flag means on, so older servers keep working.
 */
data class ServerFeatures(
    /** Basic: WhatsApp from Urgent Ring's shared numbers. */
    val waPool: Boolean = true,
    /** Pro: link my own WhatsApp. */
    val waOwnLink: Boolean = true,
    /** Pro: the official WhatsApp Business (Cloud API) route. */
    val waCloud: Boolean = true,
    val telegram: Boolean = true,
    /** Family v2: verified numbers and in-app encrypted delivery (free). */
    val familyV2: Boolean = true
) {
    companion object {
        val ALL_ON = ServerFeatures()
    }
}

/**
 * A launch promotion (GET /v1/me and GET /v1/features `promo`): while it runs, every install gets
 * [tier]'s features for free. Same for every device. [untilMillis] null = open-ended.
 */
data class Promo(val tier: Tier, val untilMillis: Long?) {
    /** The tier the promotion grants at [now]: [tier] while it runs, else free. */
    fun tierAt(now: Long): Tier = if (untilMillis == null || untilMillis > now) tier else Tier.FREE
}

/** GET /v1/features: the remote switches plus the launch promotion, if any. */
data class FeaturesResponse(val features: ServerFeatures, val promo: Promo?)

data class SendLimits(val perHour: Int?, val perDay: Int?, val perRecipientPerHour: Int?, val distinctRecipientsPerDay: Int?)

data class MeResponse(
    val deviceId: String,
    val tier: Tier,
    /** Epoch millis, or null when there is no paid tier. */
    val tierExpiresAtMillis: Long?,
    val productId: String?,
    val subscriptionState: String?,
    val whatsApp: WhatsAppInfo,
    val telegram: TelegramInfo,
    val limits: SendLimits?,
    val features: ServerFeatures = ServerFeatures.ALL_ON,
    /** Null = no promotion running (or a server from before promotions existed). */
    val promo: Promo? = null,
    /**
     * Where [tier] comes from: "subscription", "promo" (raised by the launch promotion; the
     * expiry / product fields then still describe the real subscription, if any) or "none".
     * Null from servers that predate it.
     */
    val tierSource: String? = null
)

data class VerifyResponse(
    val tier: Tier,
    val tierExpiresAtMillis: Long?,
    val productId: String?,
    val subscriptionState: String?,
    val acknowledged: Boolean,
    /** As in [MeResponse.tierSource]. */
    val tierSource: String? = null
)

/** [MeResponse.tierSource] values. */
object TierSource {
    const val PROMO = "promo"
}

/** WhatsApp own-number link state (GET /v1/whatsapp/link). */
enum class WhatsAppLinkState(val wire: String) {
    NONE("none"),
    PAIRING("pairing"),
    CONNECTING("connecting"),
    OPEN("open"),
    CLOSED("closed"),
    LOGGED_OUT("logged_out"),
    BANNED("banned"),
    EXPIRED("expired"),
    UNKNOWN("");

    companion object {
        fun fromWire(value: String?): WhatsAppLinkState = entries.firstOrNull { it.wire == value && it != UNKNOWN } ?: UNKNOWN
    }
}

data class WhatsAppLinkStart(val status: WhatsAppLinkState, val pairingCode: String, val expiresInSec: Int)

data class WhatsAppLinkStatus(val status: WhatsAppLinkState, val phoneMasked: String?)

data class TelegramLinkCode(val code: String, val deepLink: String, val expiresAtMillis: Long?)

data class TelegramLinkStatus(val linked: Boolean, val chats: List<TelegramChat>)

/** Server channel names used by POST /v1/send. */
object ServerChannel {
    const val WHATSAPP = "whatsapp"
    const val TELEGRAM = "telegram"
}

data class SendRequest(
    val channels: List<String>,
    /** E.164; required when [channels] contains whatsapp. */
    val to: String?,
    val senderName: String,
    val lat: Double,
    val lng: Double,
    val accuracyM: Double?,
    /** Epoch millis of the location fix. */
    val fixTimeMillis: Long,
    val timeZone: String?,
    val idempotencyKey: String?
)

enum class SendStatus(val wire: String) {
    SENT("sent"),
    QUEUED("queued"),
    SKIPPED("skipped"),
    FAILED("failed"),
    UNKNOWN("");

    companion object {
        fun fromWire(value: String?): SendStatus = entries.firstOrNull { it.wire == value && it != UNKNOWN } ?: UNKNOWN
    }
}

data class SendResult(
    val channel: String,
    val status: SendStatus,
    val route: String? = null,
    val sendId: String? = null,
    /** Per-channel error code (`tier_required`, `recipient_opted_out`, ...), when skipped / failed. */
    val error: String? = null,
    val requiredTier: Tier? = null,
    val chats: Int? = null,
    val partial: Boolean = false
)

data class SendResponse(val results: List<SendResult>)

/** The body of every error response: `{ "error": { "code", "message", ... } }`. */
data class ErrorBody(
    val code: String?,
    val message: String?,
    val requiredTier: Tier?,
    val retryAfterSec: Int?,
    /** Family v2 `otp_invalid`: wrong codes still allowed. */
    val attemptsLeft: Int? = null,
    /** Family v2 `key_mismatch`: "sender" or "recipient". */
    val which: String? = null
)

object ApiJson {

    fun deviceRequest(appVersion: String?): String = JSONObject().apply {
        put("platform", "android")
        if (!appVersion.isNullOrBlank()) put("appVersion", appVersion)
    }.toString()

    fun parseDevice(body: String): DeviceRegistration {
        val json = JSONObject(body)
        return DeviceRegistration(json.getString("deviceId"), json.getString("token"))
    }

    fun parseMe(body: String): MeResponse {
        val json = JSONObject(body)
        val channels = json.optJSONObject("channels")
        val wa = channels?.optJSONObject("whatsapp")
        val tg = channels?.optJSONObject("telegram")
        val own = wa?.optObject("ownNumber")
        val limits = json.optObject("limits")
        return MeResponse(
            deviceId = json.getString("deviceId"),
            tier = Tier.fromWire(json.optStringOrNull("tier")),
            tierExpiresAtMillis = parseInstant(json.optStringOrNull("tierExpiresAt")),
            productId = json.optStringOrNull("productId"),
            subscriptionState = json.optStringOrNull("subscriptionState"),
            whatsApp = WhatsAppInfo(
                available = wa?.optBoolean("available", false) ?: false,
                routes = wa?.optJSONArray("routes").strings(),
                ownNumber = own?.let {
                    OwnNumber(WhatsAppLinkState.fromWire(it.optStringOrNull("status")), it.optStringOrNull("phoneMasked"))
                }
            ),
            telegram = TelegramInfo(
                available = tg?.optBoolean("available", false) ?: false,
                linked = tg?.optBoolean("linked", false) ?: false,
                chats = parseChats(tg?.optJSONArray("chats"))
            ),
            limits = limits?.let {
                SendLimits(it.optIntOrNull("perHour"), it.optIntOrNull("perDay"), it.optIntOrNull("perRecipientPerHour"), it.optIntOrNull("distinctRecipientsPerDay"))
            },
            features = parseFeatureFlags(json.optObject("features")),
            promo = parsePromo(json.opt("promo")),
            tierSource = json.optStringOrNull("tierSource")
        )
    }

    /** GET /v1/features: `{ "features": { ... } }`. */
    fun parseFeatures(body: String): ServerFeatures = parseFeatureFlags(JSONObject(body).optObject("features"))

    /** GET /v1/features: `{ "features": { ... }, "promo": { "tier", "until" } }`. */
    fun parseFeaturesResponse(body: String): FeaturesResponse {
        val json = JSONObject(body)
        return FeaturesResponse(parseFeatureFlags(json.optObject("features")), parsePromo(json.opt("promo")))
    }

    /**
     * `promo: { "tier": "basic", "until": "<ISO instant>" | epoch millis | null }`. Lenient, and
     * never unlocks by accident: absent, null, not an object, a free or unknown tier, or an `until`
     * that is present but unreadable all mean "no promotion".
     */
    fun parsePromo(value: Any?): Promo? {
        val json = value as? JSONObject ?: return null
        val tier = Tier.fromWire(json.optStringOrNull("tier"))
        if (tier == Tier.FREE) return null
        if (!json.has("until") || json.isNull("until")) return Promo(tier, null)
        val until = when (val raw = json.opt("until")) {
            is Number -> raw.toLong().takeIf { it > 0L }
            is String -> parseInstant(raw)
            else -> null
        } ?: return null
        return Promo(tier, until)
    }

    /** Absent object or absent / non-boolean flag = on (servers from before the switches existed). */
    private fun parseFeatureFlags(json: JSONObject?): ServerFeatures {
        if (json == null) return ServerFeatures.ALL_ON
        fun flag(name: String): Boolean = (json.opt(name) as? Boolean) ?: true
        return ServerFeatures(
            waPool = flag("waPool"),
            waOwnLink = flag("waOwnLink"),
            waCloud = flag("waCloud"),
            telegram = flag("telegram"),
            familyV2 = flag("familyV2")
        )
    }

    fun verifyRequest(productId: String, purchaseToken: String, restore: Boolean): String = JSONObject().apply {
        put("productId", productId)
        put("purchaseToken", purchaseToken)
        put("restore", restore)
    }.toString()

    fun parseVerify(body: String): VerifyResponse {
        val json = JSONObject(body)
        return VerifyResponse(
            tier = Tier.fromWire(json.optStringOrNull("tier")),
            tierExpiresAtMillis = parseInstant(json.optStringOrNull("tierExpiresAt")),
            productId = json.optStringOrNull("productId"),
            subscriptionState = json.optStringOrNull("subscriptionState"),
            acknowledged = json.optBoolean("acknowledged", false),
            tierSource = json.optStringOrNull("tierSource")
        )
    }

    fun sendRequest(request: SendRequest): String = JSONObject().apply {
        put("channels", JSONArray(request.channels))
        request.to?.let { put("to", it) }
        put("senderName", request.senderName)
        put("lat", request.lat)
        put("lng", request.lng)
        request.accuracyM?.let { put("accuracyM", it) }
        // Epoch milliseconds are accepted (API.md) and avoid any date formatting differences.
        put("fixTime", request.fixTimeMillis)
        request.timeZone?.let { put("timeZone", it) }
        request.idempotencyKey?.let { put("idempotencyKey", it) }
    }.toString()

    fun parseSend(body: String): SendResponse {
        val array = JSONObject(body).getJSONArray("results")
        return SendResponse((0 until array.length()).map { parseSendResult(array.getJSONObject(it)) })
    }

    /** GET /v1/sends/:sendId has the same shape as one entry of `results`. */
    fun parseSendStatus(body: String): SendResult = parseSendResult(JSONObject(body))

    private fun parseSendResult(json: JSONObject): SendResult = SendResult(
        channel = json.optStringOrNull("channel").orEmpty(),
        status = SendStatus.fromWire(json.optStringOrNull("status")),
        route = json.optStringOrNull("route"),
        sendId = json.optStringOrNull("sendId"),
        error = json.optStringOrNull("error"),
        requiredTier = json.optStringOrNull("requiredTier")?.let { Tier.fromWire(it) },
        chats = json.optIntOrNull("chats"),
        partial = json.optBoolean("partial", false)
    )

    fun whatsAppLinkRequest(phoneNumber: String): String = JSONObject().put("phoneNumber", phoneNumber).toString()

    fun parseWhatsAppLinkStart(body: String): WhatsAppLinkStart {
        val json = JSONObject(body)
        return WhatsAppLinkStart(
            status = WhatsAppLinkState.fromWire(json.optStringOrNull("status")),
            pairingCode = json.getString("pairingCode"),
            expiresInSec = json.optInt("expiresInSec", 0).coerceAtLeast(0)
        )
    }

    fun parseWhatsAppLinkStatus(body: String): WhatsAppLinkStatus {
        val json = JSONObject(body)
        return WhatsAppLinkStatus(WhatsAppLinkState.fromWire(json.optStringOrNull("status")), json.optStringOrNull("phoneMasked"))
    }

    fun parseTelegramLinkCode(body: String): TelegramLinkCode {
        val json = JSONObject(body)
        return TelegramLinkCode(
            code = json.getString("code"),
            deepLink = json.getString("deepLink"),
            expiresAtMillis = parseInstant(json.optStringOrNull("expiresAt"))
        )
    }

    fun parseTelegramLinkStatus(body: String): TelegramLinkStatus {
        val json = JSONObject(body)
        return TelegramLinkStatus(json.optBoolean("linked", false), parseChats(json.optJSONArray("chats")))
    }

    fun telegramUnlinkRequest(chatId: String?): String? = chatId?.let { JSONObject().put("chatId", it).toString() }

    /** Parses an error body; null when the body isn't the documented shape (e.g. a proxy's HTML page). */
    fun parseError(body: String?): ErrorBody? {
        if (body.isNullOrBlank()) return null
        return try {
            val error = JSONObject(body).optJSONObject("error") ?: return null
            ErrorBody(
                code = error.optStringOrNull("code"),
                message = error.optStringOrNull("message"),
                requiredTier = error.optStringOrNull("requiredTier")?.let { Tier.fromWire(it) },
                retryAfterSec = error.optIntOrNull("retryAfterSec"),
                attemptsLeft = error.optIntOrNull("attemptsLeft"),
                which = error.optStringOrNull("which")
            )
        } catch (e: JSONException) {
            null
        }
    }

    /**
     * ISO-8601 UTC instants as the server writes them ("2026-12-23T10:00:00.000Z", fraction
     * optional, or with a numeric offset). Hand-rolled because Instant.parse on older Android
     * versions rejects numeric offsets; this behaves the same everywhere. Null if absent or unreadable.
     */
    fun parseInstant(value: String?): Long? {
        if (value.isNullOrBlank()) return null
        val match = ISO_INSTANT.matchEntire(value.trim()) ?: return null
        val (y, mo, d, h, mi, s) = match.destructured
        val fraction = match.groupValues[7]
        val zone = match.groupValues[8]
        val year = y.toInt()
        val month = mo.toInt()
        val day = d.toInt()
        if (month !in 1..12 || day !in 1..31) return null
        val days = daysFromCivil(year, month, day)
        var millis = days * 86_400_000L + h.toLong() * 3_600_000L + mi.toLong() * 60_000L + s.toLong() * 1000L
        if (fraction.isNotEmpty()) millis += (fraction + "00").substring(0, 3).toLong()
        if (zone != "Z" && zone.isNotEmpty()) {
            val sign = if (zone[0] == '-') -1 else 1
            val parts = zone.substring(1).split(':')
            val offsetMinutes = parts[0].toInt() * 60 + (parts.getOrNull(1)?.toIntOrNull() ?: 0)
            millis -= sign * offsetMinutes * 60_000L
        }
        return millis
    }

    private val ISO_INSTANT =
        Regex("""(\d{4})-(\d{2})-(\d{2})T(\d{2}):(\d{2}):(\d{2})(?:\.(\d{1,9}))?(Z|[+-]\d{2}:?\d{2})""")

    /** Days since 1970-01-01 for a proleptic Gregorian date (Howard Hinnant's algorithm). */
    private fun daysFromCivil(year: Int, month: Int, day: Int): Long {
        val y = if (month <= 2) year - 1 else year
        val era = (if (y >= 0) y else y - 399) / 400
        val yoe = y - era * 400
        val mp = (month + 9) % 12
        val doy = (153 * mp + 2) / 5 + day - 1
        val doe = yoe * 365 + yoe / 4 - yoe / 100 + doy
        return era * 146_097L + doe - 719_468L
    }

    private fun parseChats(array: JSONArray?): List<TelegramChat> {
        if (array == null) return emptyList()
        return (0 until array.length()).mapNotNull { index ->
            val chat = array.optJSONObject(index) ?: return@mapNotNull null
            val id = chat.optStringOrNull("chatId") ?: return@mapNotNull null
            TelegramChat(id, chat.optStringOrNull("type").orEmpty())
        }
    }

    private fun JSONArray?.strings(): List<String> {
        if (this == null) return emptyList()
        return (0 until length()).mapNotNull { optString(it, "").takeIf { s -> s.isNotEmpty() } }
    }

    /** optString returns "null" for a JSON null; treat null and absent the same. */
    private fun JSONObject.optStringOrNull(name: String): String? =
        if (!has(name) || isNull(name)) null else optString(name, "").takeIf { it.isNotEmpty() }

    private fun JSONObject.optIntOrNull(name: String): Int? =
        if (!has(name) || isNull(name)) null else (opt(name) as? Number)?.toInt()

    private fun JSONObject.optObject(name: String): JSONObject? =
        if (!has(name) || isNull(name)) null else optJSONObject(name)
}
