package com.dndbypass.urgentring.backend

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class ApiErrorTest {
    private fun body(code: String, extra: String = "") = """{ "error": { "code": "$code", "message": "m"$extra } }"""

    @Test
    fun codeWinsOverStatus() {
        assertEquals(ApiErrorKind.PURCHASE_INVALID, ApiError.fromResponse(422, body("purchase_invalid"), null).kind)
        assertEquals(ApiErrorKind.PURCHASE_MISMATCH, ApiError.fromResponse(422, body("purchase_mismatch"), null).kind)
        assertEquals(ApiErrorKind.SENDER_NAME_LOCKED, ApiError.fromResponse(422, body("sender_name_locked"), null).kind)
        assertEquals(ApiErrorKind.RESTORE_LIMITED, ApiError.fromResponse(429, body("restore_limited"), null).kind)
        assertEquals(ApiErrorKind.RATE_LIMITED, ApiError.fromResponse(429, body("rate_limited"), null).kind)
        assertEquals(ApiErrorKind.CONFLICT, ApiError.fromResponse(409, body("conflict"), null).kind)
    }

    @Test
    fun purchaseInUse_carriesRetryAfterFromBody() {
        val error = ApiError.fromResponse(409, body("purchase_in_use", """, "retryAfterSec": 420"""), null)
        assertEquals(ApiErrorKind.PURCHASE_IN_USE, error.kind)
        assertEquals(420, error.retryAfterSec)
        assertFalse(error.retryable)
    }

    @Test
    fun retryAfterHeader_usedWhenBodyHasNone() {
        assertEquals(30, ApiError.fromResponse(429, body("rate_limited"), "30").retryAfterSec)
        assertNull(ApiError.fromResponse(429, body("rate_limited"), "Wed, 21 Oct 2015 07:28:00 GMT").retryAfterSec)
    }

    @Test
    fun tierRequired_carriesRequiredTier() {
        val error = ApiError.fromResponse(403, body("tier_required", """, "requiredTier": "pro""""), null)
        assertEquals(ApiErrorKind.TIER_REQUIRED, error.kind)
        assertEquals(Tier.PRO, error.requiredTier)
    }

    @Test
    fun statusFallback_whenBodyUnreadable() {
        assertEquals(ApiErrorKind.UNAUTHORIZED, ApiError.fromResponse(401, null, null).kind)
        assertEquals(ApiErrorKind.UPSTREAM, ApiError.fromResponse(502, "<html/>", null).kind)
        assertEquals(ApiErrorKind.UNAVAILABLE, ApiError.fromResponse(503, null, null).kind)
        assertEquals(ApiErrorKind.SERVER, ApiError.fromResponse(500, null, null).kind)
        assertEquals(ApiErrorKind.UNKNOWN, ApiError.fromResponse(418, null, null).kind)
    }

    @Test
    fun onlyNetworkAnd5xxAreRetryable() {
        assertTrue(ApiError.network().retryable)
        assertTrue(ApiError.fromResponse(500, null, null).retryable)
        assertTrue(ApiError.fromResponse(502, body("upstream_error"), null).retryable)
        assertFalse(ApiError.fromResponse(503, body("unavailable"), null).retryable)
        assertFalse(ApiError.fromResponse(400, body("invalid_request"), null).retryable)
        assertFalse(ApiError.fromResponse(429, body("rate_limited"), null).retryable)
        assertFalse(ApiError(ApiErrorKind.NOT_CONFIGURED).retryable)
    }

    @Test
    fun detail_isShortAndNonIdentifying() {
        assertEquals("tier_required", ApiError.fromResponse(403, body("tier_required"), null).detail())
        assertEquals("HTTP 500", ApiError.fromResponse(500, null, null).detail())
        assertEquals("network", ApiError.network().detail())
    }
}
