package com.dndbypass.urgentring.billing

import com.dndbypass.urgentring.backend.ApiError
import com.dndbypass.urgentring.backend.ApiErrorKind
import com.dndbypass.urgentring.backend.Tier

/** A message for the Plans / link screens. The UI maps [kind] to a string resource. */
data class MembershipNotice(
    val kind: Kind,
    /** For [Kind.PURCHASE_IN_USE] / [Kind.RATE_LIMITED]: when to try again. */
    val retryAfterSec: Int? = null,
    val requiredTier: Tier? = null
) {
    enum class Kind {
        PLAN_ACTIVE,
        RESTORED,
        NOTHING_TO_RESTORE,
        PENDING,
        NOT_CONFIGURED,
        NETWORK,
        PURCHASE_IN_USE,
        RESTORE_LIMITED,
        PURCHASE_INVALID,

        /** Bought under another install: Restore purchases moves it here. */
        PURCHASE_ELSEWHERE,
        RATE_LIMITED,
        TIER_REQUIRED,

        /** The server owner switched the feature off for now: "Not available right now". */
        FEATURE_DISABLED,
        CONFLICT,
        UNAVAILABLE,
        BILLING_UNAVAILABLE,
        PRODUCT_UNAVAILABLE,
        ALREADY_OWNED,

        /** The launch promotion is on: plans are free during testing, nothing can be bought. */
        FREE_DURING_TESTING,
        SERVER_ERROR,
        GENERIC
    }

    companion object {
        /** Maps a backend error to what the user is told. Pure (unit tested). */
        fun forApiError(error: ApiError): MembershipNotice = when (error.kind) {
            ApiErrorKind.NOT_CONFIGURED -> MembershipNotice(Kind.NOT_CONFIGURED)
            ApiErrorKind.NETWORK -> MembershipNotice(Kind.NETWORK)
            ApiErrorKind.PURCHASE_IN_USE -> MembershipNotice(Kind.PURCHASE_IN_USE, retryAfterSec = error.retryAfterSec)
            ApiErrorKind.RESTORE_LIMITED -> MembershipNotice(Kind.RESTORE_LIMITED, retryAfterSec = error.retryAfterSec)
            ApiErrorKind.PURCHASE_INVALID -> MembershipNotice(Kind.PURCHASE_INVALID)
            ApiErrorKind.PURCHASE_MISMATCH -> MembershipNotice(Kind.PURCHASE_ELSEWHERE)
            ApiErrorKind.RATE_LIMITED -> MembershipNotice(Kind.RATE_LIMITED, retryAfterSec = error.retryAfterSec)
            ApiErrorKind.TIER_REQUIRED -> MembershipNotice(Kind.TIER_REQUIRED, requiredTier = error.requiredTier)
            ApiErrorKind.FEATURE_DISABLED -> MembershipNotice(Kind.FEATURE_DISABLED)
            ApiErrorKind.CONFLICT -> MembershipNotice(Kind.CONFLICT)
            ApiErrorKind.UNAVAILABLE -> MembershipNotice(Kind.UNAVAILABLE)
            ApiErrorKind.UPSTREAM, ApiErrorKind.SERVER, ApiErrorKind.BAD_RESPONSE -> MembershipNotice(Kind.SERVER_ERROR)
            ApiErrorKind.INVALID_REQUEST, ApiErrorKind.UNAUTHORIZED, ApiErrorKind.NOT_FOUND,
            ApiErrorKind.SENDER_NAME_LOCKED, ApiErrorKind.TELEGRAM_NOT_LINKED, ApiErrorKind.NO_ROUTE,
            ApiErrorKind.UNKNOWN -> MembershipNotice(Kind.GENERIC)
        }

        /** Play Billing response codes (BillingClient.BillingResponseCode) after a failed call; null = say nothing. */
        fun forBillingResponse(code: Int): MembershipNotice? = when (code) {
            0, 1 -> null // OK, USER_CANCELED
            2, 12, -1, -3 -> MembershipNotice(Kind.NETWORK) // SERVICE_UNAVAILABLE, NETWORK_ERROR, DISCONNECTED, TIMEOUT
            3, -2 -> MembershipNotice(Kind.BILLING_UNAVAILABLE) // BILLING_UNAVAILABLE, FEATURE_NOT_SUPPORTED
            4 -> MembershipNotice(Kind.PRODUCT_UNAVAILABLE) // ITEM_UNAVAILABLE
            7 -> MembershipNotice(Kind.ALREADY_OWNED) // ITEM_ALREADY_OWNED
            else -> MembershipNotice(Kind.GENERIC) // DEVELOPER_ERROR, ERROR, ITEM_NOT_OWNED
        }
    }
}
