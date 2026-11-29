package com.dndbypass.urgentring.backend

/** What went wrong with a backend call, mapped from the HTTP status and the error `code` (API.md "Errors"). */
enum class ApiErrorKind {
    /** The base URL is still the release placeholder (backend not deployed yet). Nothing was sent. */
    NOT_CONFIGURED,

    /** No connection, timeout, TLS failure... The request may or may not have reached the server. */
    NETWORK,

    /** 2xx with a body we couldn't read. */
    BAD_RESPONSE,
    INVALID_REQUEST,
    UNAUTHORIZED,
    TIER_REQUIRED,

    /** 403 feature_disabled: the server owner switched this feature off for now (see [ServerFeatures]). */
    FEATURE_DISABLED,
    NOT_FOUND,
    CONFLICT,

    /** 409 purchase_in_use: restore while the other install was active recently (`retryAfterSec`). */
    PURCHASE_IN_USE,
    PURCHASE_INVALID,
    PURCHASE_MISMATCH,
    SENDER_NAME_LOCKED,
    TELEGRAM_NOT_LINKED,
    NO_ROUTE,

    /** 429 restore_limited: the purchase moved between installs too often. */
    RESTORE_LIMITED,
    RATE_LIMITED,
    UPSTREAM,
    UNAVAILABLE,

    /** Any other 5xx. */
    SERVER,
    UNKNOWN
}

data class ApiError(
    val kind: ApiErrorKind,
    /** 0 when no HTTP response was received. */
    val httpStatus: Int = 0,
    val code: String? = null,
    val message: String? = null,
    val requiredTier: Tier? = null,
    /** From the body's `retryAfterSec` or the `Retry-After` header, when known. */
    val retryAfterSec: Int? = null,
    /** Family v2 `otp_invalid`. */
    val attemptsLeft: Int? = null,
    /** Family v2 `key_mismatch`: "sender" or "recipient". */
    val which: String? = null
) {
    /**
     * Worth retrying the same request soon (API.md: network errors and 5xx, with backoff). 503
     * `unavailable` means the feature is switched off on the server, so it is not retried.
     */
    val retryable: Boolean
        get() = kind == ApiErrorKind.NETWORK || kind == ApiErrorKind.UPSTREAM || kind == ApiErrorKind.SERVER

    /** Short, non-identifying text for the Activity log / debug log. */
    fun detail(): String = code ?: if (httpStatus > 0) "HTTP $httpStatus" else kind.name.lowercase()

    companion object {
        fun network(e: Exception? = null) = ApiError(ApiErrorKind.NETWORK, message = e?.javaClass?.simpleName)

        /**
         * Maps an HTTP error response. The `code` wins where the API defines one (one status can
         * carry several codes, e.g. 422 and 429); the status decides otherwise.
         */
        fun fromResponse(status: Int, body: String?, retryAfterHeader: String?): ApiError {
            val parsed = ApiJson.parseError(body)
            val code = parsed?.code
            val kind = when (code) {
                "invalid_request" -> ApiErrorKind.INVALID_REQUEST
                "unauthorized" -> ApiErrorKind.UNAUTHORIZED
                "tier_required" -> ApiErrorKind.TIER_REQUIRED
                "feature_disabled" -> ApiErrorKind.FEATURE_DISABLED
                "not_found" -> ApiErrorKind.NOT_FOUND
                "conflict" -> ApiErrorKind.CONFLICT
                "purchase_in_use" -> ApiErrorKind.PURCHASE_IN_USE
                "purchase_invalid" -> ApiErrorKind.PURCHASE_INVALID
                "purchase_mismatch" -> ApiErrorKind.PURCHASE_MISMATCH
                "sender_name_locked" -> ApiErrorKind.SENDER_NAME_LOCKED
                "telegram_not_linked" -> ApiErrorKind.TELEGRAM_NOT_LINKED
                "no_route" -> ApiErrorKind.NO_ROUTE
                "restore_limited" -> ApiErrorKind.RESTORE_LIMITED
                "rate_limited" -> ApiErrorKind.RATE_LIMITED
                "upstream_error" -> ApiErrorKind.UPSTREAM
                "unavailable" -> ApiErrorKind.UNAVAILABLE
                else -> when (status) {
                    400 -> ApiErrorKind.INVALID_REQUEST
                    401 -> ApiErrorKind.UNAUTHORIZED
                    403 -> ApiErrorKind.TIER_REQUIRED
                    404 -> ApiErrorKind.NOT_FOUND
                    409 -> ApiErrorKind.CONFLICT
                    429 -> ApiErrorKind.RATE_LIMITED
                    502 -> ApiErrorKind.UPSTREAM
                    503 -> ApiErrorKind.UNAVAILABLE
                    in 500..599 -> ApiErrorKind.SERVER
                    else -> ApiErrorKind.UNKNOWN
                }
            }
            return ApiError(
                kind = kind,
                httpStatus = status,
                code = code,
                message = parsed?.message,
                requiredTier = parsed?.requiredTier,
                retryAfterSec = parsed?.retryAfterSec ?: parseRetryAfter(retryAfterHeader),
                attemptsLeft = parsed?.attemptsLeft,
                which = parsed?.which
            )
        }

        /** `Retry-After` in seconds (the HTTP-date form isn't used by this server). */
        fun parseRetryAfter(header: String?): Int? = header?.trim()?.toIntOrNull()?.takeIf { it >= 0 }
    }
}

sealed interface ApiResult<out T> {
    data class Success<T>(val value: T) : ApiResult<T>
    data class Failure(val error: ApiError) : ApiResult<Nothing>
}

inline fun <T, R> ApiResult<T>.map(transform: (T) -> R): ApiResult<R> = when (this) {
    is ApiResult.Success -> ApiResult.Success(transform(value))
    is ApiResult.Failure -> this
}

fun <T> ApiResult<T>.valueOrNull(): T? = (this as? ApiResult.Success)?.value

fun ApiResult<*>.errorOrNull(): ApiError? = (this as? ApiResult.Failure)?.error
