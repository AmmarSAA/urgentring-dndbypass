package com.dndbypass.urgentring.backend

import android.content.Context
import com.dndbypass.urgentring.BuildConfig
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import org.json.JSONException
import java.io.IOException
import java.net.URLEncoder

/**
 * Client for the Urgent Ring backend API (backend/API.md, v1).
 *
 * - Registers this install (POST /v1/devices) the first time an authenticated call is made and
 *   keeps the token in [tokens]. A 401 means the token was revoked or the server lost it: the
 *   client registers again once and repeats the call. (A purchase made under the old device id is
 *   then moved back with Restore purchases.)
 * - Never throws for HTTP or network problems; every call returns an [ApiResult]. Retrying is
 *   the caller's choice ([retryWithBackoff]) because only some calls are safe to repeat.
 * - Does nothing at all, not even DNS, while [baseUrl] is the release placeholder.
 */
class BackendClient(
    private val baseUrl: () -> String,
    private val tokens: TokenStore,
    private val transport: HttpTransport = UrlConnectionTransport(),
    private val appVersion: String? = null,
    private val isConfigured: (String) -> Boolean = { BackendConfig.isUsableBaseUrl(it) }
) {
    private val registerLock = Mutex()

    /**
     * Called (with the old device id) after a 401 made this client register a new device. A paid
     * plan stays with the old id on the server, so the app must forget its cached tier and move
     * the purchase over ([com.dndbypass.urgentring.billing.BillingManager.onDeviceReRegistered]).
     */
    @Volatile
    var onReRegistered: ((oldDeviceId: String) -> Unit)? = null

    /** The registration, registering first if needed. */
    suspend fun ensureRegistered(): ApiResult<DeviceRegistration> {
        tokens.load()?.let { return ApiResult.Success(it) }
        return registerLock.withLock {
            tokens.load()?.let { return@withLock ApiResult.Success(it) }
            register()
        }
    }

    /** The stored device id without any network call (null before the first registration). */
    fun deviceIdOrNull(): String? = tokens.load()?.deviceId

    fun hasRegistration(): Boolean = tokens.load() != null

    private suspend fun register(): ApiResult<DeviceRegistration> {
        val result = raw("POST", "/v1/devices", ApiJson.deviceRequest(appVersion), token = null) { ApiJson.parseDevice(it) }
        if (result is ApiResult.Success) tokens.save(result.value)
        return result
    }

    // ---- Devices --------------------------------------------------------------------------

    suspend fun me(): ApiResult<MeResponse> = authed("GET", "/v1/me") { ApiJson.parseMe(it) }

    /** GET /v1/features without a token: never registers the install, sends nothing about it. */
    suspend fun features(): ApiResult<FeaturesResponse> =
        raw("GET", "/v1/features", null, token = null) { ApiJson.parseFeaturesResponse(it) }

    /** Deletes everything the server holds for this install; the local token is forgotten too. */
    suspend fun deleteDevice(): ApiResult<Unit> {
        if (!hasRegistration()) return ApiResult.Success(Unit)
        val result = authed("DELETE", "/v1/devices/me", reRegisterOn401 = false) { }
        val error = result.errorOrNull()
        // 401: the server no longer knows this token, so there's nothing left to delete there.
        if (error == null || error.kind == ApiErrorKind.UNAUTHORIZED) {
            tokens.clear()
            return ApiResult.Success(Unit)
        }
        return result
    }

    // ---- Billing --------------------------------------------------------------------------

    suspend fun verifyPurchase(productId: String, purchaseToken: String, restore: Boolean): ApiResult<VerifyResponse> =
        authed("POST", "/v1/billing/verify", ApiJson.verifyRequest(productId, purchaseToken, restore)) { ApiJson.parseVerify(it) }

    // ---- Sending --------------------------------------------------------------------------

    suspend fun send(request: SendRequest): ApiResult<SendResponse> =
        authed("POST", "/v1/send", ApiJson.sendRequest(request)) { ApiJson.parseSend(it) }

    suspend fun sendStatus(sendId: String): ApiResult<SendResult> =
        authed("GET", "/v1/sends/" + encodePath(sendId)) { ApiJson.parseSendStatus(it) }

    // ---- WhatsApp own number (Pro) --------------------------------------------------------

    suspend fun startWhatsAppLink(phoneNumber: String): ApiResult<WhatsAppLinkStart> =
        authed("POST", "/v1/whatsapp/link", ApiJson.whatsAppLinkRequest(phoneNumber)) { ApiJson.parseWhatsAppLinkStart(it) }

    suspend fun whatsAppLinkStatus(): ApiResult<WhatsAppLinkStatus> =
        authed("GET", "/v1/whatsapp/link") { ApiJson.parseWhatsAppLinkStatus(it) }

    suspend fun deleteWhatsAppLink(): ApiResult<Unit> = authed("DELETE", "/v1/whatsapp/link") { }

    // ---- Telegram -------------------------------------------------------------------------

    suspend fun startTelegramLink(): ApiResult<TelegramLinkCode> =
        authed("POST", "/v1/telegram/link", "{}") { ApiJson.parseTelegramLinkCode(it) }

    suspend fun telegramLinkStatus(): ApiResult<TelegramLinkStatus> =
        authed("GET", "/v1/telegram/link") { ApiJson.parseTelegramLinkStatus(it) }

    /** [chatId] null removes every linked chat. */
    suspend fun deleteTelegramLink(chatId: String? = null): ApiResult<Unit> =
        authed("DELETE", "/v1/telegram/link", ApiJson.telegramUnlinkRequest(chatId)) { }

    // ---- Family v2 (verified numbers, FAMILY_V2.md section 1) --------------------------------

    suspend fun familyMe(): ApiResult<FamilyMe> = authed("GET", "/v1/family/me") { FamilyApiJson.parseMe(it) }

    suspend fun familyVerifyStart(phoneNumber: String, locale: String?): ApiResult<FamilyVerifyStart> =
        authed("POST", "/v1/family/verify/start", FamilyApiJson.verifyStartRequest(phoneNumber, locale)) { FamilyApiJson.parseVerifyStart(it) }

    suspend fun familyVerifyConfirm(verificationId: String, code: String, publicKey: String, inboxAlerts: Boolean): ApiResult<FamilyMe> =
        authed("POST", "/v1/family/verify/confirm", FamilyApiJson.verifyConfirmRequest(verificationId, code, publicKey, inboxAlerts)) {
            FamilyApiJson.parseMe(it)
        }

    suspend fun familyRotateKey(publicKey: String): ApiResult<String> =
        authed("POST", "/v1/family/key", FamilyApiJson.keyRequest(publicKey)) { FamilyApiJson.parseKey(it) }

    suspend fun familyRotateInbox(): ApiResult<FamilyInbox> =
        authed("POST", "/v1/family/inbox/rotate", "{}") { FamilyApiJson.parseInbox(it) }

    /** Deletes the number, key and inbox on the server (not the device registration). */
    suspend fun familyDelete(): ApiResult<Unit> {
        if (!hasRegistration()) return ApiResult.Success(Unit)
        return authed("DELETE", "/v1/family/me", reRegisterOn401 = false) { }
    }

    suspend fun familyLookup(numbers: List<String>, senderKeyId: String? = null): ApiResult<List<FamilyLookupResult>> =
        authed("POST", "/v1/family/lookup", FamilyApiJson.lookupRequest(numbers, senderKeyId)) { FamilyApiJson.parseLookup(it) }

    suspend fun familyRelay(toKeyId: String, envelope: String, idempotencyKey: String): ApiResult<String> =
        authed("POST", "/v1/family/relay", FamilyApiJson.relayRequest(toKeyId, envelope, idempotencyKey)) { FamilyApiJson.parseRelay(it) }

    suspend fun familyCreateRequest(toKeyId: String, envelope: String, idempotencyKey: String): ApiResult<FamilyRequestCreated> =
        authed("POST", "/v1/family/requests", FamilyApiJson.relayRequest(toKeyId, envelope, idempotencyKey)) {
            FamilyApiJson.parseRequestCreated(it)
        }

    suspend fun familyListRequests(dir: String): ApiResult<List<FamilyRequestView>> =
        authed("GET", "/v1/family/requests?dir=" + encodePath(dir)) { FamilyApiJson.parseRequests(it) }

    suspend fun familyRespondRequest(requestId: String, decision: String, envelope: String?): ApiResult<String> =
        authed("POST", "/v1/family/requests/" + encodePath(requestId) + "/respond", FamilyApiJson.respondRequest(decision, envelope)) {
            FamilyApiJson.parseRespond(it)
        }

    suspend fun familyCancelRequest(requestId: String): ApiResult<Unit> =
        authed("DELETE", "/v1/family/requests/" + encodePath(requestId)) { }

    suspend fun familyBlock(number: String): ApiResult<Unit> =
        authed("POST", "/v1/family/blocks", FamilyApiJson.numberRequest(number)) { }

    suspend fun familyUnblock(number: String): ApiResult<Unit> =
        authed("DELETE", "/v1/family/blocks", FamilyApiJson.numberRequest(number)) { }

    // ---- Plumbing -------------------------------------------------------------------------

    private suspend fun <T> authed(
        method: String,
        path: String,
        body: String? = null,
        reRegisterOn401: Boolean = true,
        parse: (String) -> T
    ): ApiResult<T> {
        val registration = when (val r = ensureRegistered()) {
            is ApiResult.Success -> r.value
            is ApiResult.Failure -> return r
        }
        val first = raw(method, path, body, registration.token, parse)
        if (!reRegisterOn401 || first.errorOrNull()?.kind != ApiErrorKind.UNAUTHORIZED) return first
        var reRegistered = false
        val fresh = registerLock.withLock {
            // Another call may already have registered again meanwhile.
            val current = tokens.load()
            if (current != null && current.token != registration.token) {
                ApiResult.Success(current)
            } else {
                tokens.clear()
                register().also { reRegistered = it is ApiResult.Success }
            }
        }
        if (reRegistered) {
            runCatching { onReRegistered?.invoke(registration.deviceId) }
        }
        return when (fresh) {
            is ApiResult.Success -> raw(method, path, body, fresh.value.token, parse)
            is ApiResult.Failure -> fresh
        }
    }

    private suspend fun <T> raw(
        method: String,
        path: String,
        body: String?,
        token: String?,
        parse: (String) -> T
    ): ApiResult<T> {
        val base = BackendConfig.normalizeBaseUrl(baseUrl())
        if (!isConfigured(base)) return ApiResult.Failure(ApiError(ApiErrorKind.NOT_CONFIGURED))
        val headers = buildMap {
            if (token != null) put("Authorization", "Bearer $token")
        }
        val response = try {
            transport.execute(HttpRequest(method, base + path, headers, body))
        } catch (e: CancellationException) {
            throw e
        } catch (e: IOException) {
            // A cancelled call is torn down by disconnecting, which surfaces here as an
            // IOException; report it as the cancellation it really is.
            currentCoroutineContext().ensureActive()
            return ApiResult.Failure(ApiError.network(e))
        } catch (e: SecurityException) {
            // INTERNET permission missing / blocked by a work profile policy.
            return ApiResult.Failure(ApiError.network(e))
        } catch (e: IllegalArgumentException) {
            // Malformed developer URL.
            return ApiResult.Failure(ApiError(ApiErrorKind.NOT_CONFIGURED, message = e.javaClass.simpleName))
        }
        if (response.status !in 200..299) {
            return ApiResult.Failure(ApiError.fromResponse(response.status, response.body, response.headers["retry-after"]))
        }
        return try {
            ApiResult.Success(parse(response.body.orEmpty()))
        } catch (e: JSONException) {
            ApiResult.Failure(ApiError(ApiErrorKind.BAD_RESPONSE, httpStatus = response.status))
        }
    }

    private fun encodePath(segment: String): String = URLEncoder.encode(segment, "UTF-8").replace("+", "%20")

    companion object {
        @Volatile
        private var instance: BackendClient? = null

        fun get(context: Context): BackendClient = instance ?: synchronized(this) {
            instance ?: run {
                val config = BackendConfig.get(context)
                BackendClient(
                    baseUrl = { config.baseUrl },
                    tokens = config,
                    appVersion = BuildConfig.VERSION_NAME
                )
            }.also { instance = it }
        }
    }
}
