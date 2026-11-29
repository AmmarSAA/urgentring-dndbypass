package com.dndbypass.urgentring.backend

import org.json.JSONObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class FamilyApiJsonTest {
    @Test
    fun me_verified() {
        val me = FamilyApiJson.parseMe(
            """{ "verified": true, "numberMasked": "+44•••••••321", "keyId": "q3U9cX8bT0e1mK2vYp4h7w",
                 "inbox": { "server": "https://ntfy.example", "topic": "fam_abc" },
                 "verifiedAt": "2026-12-01T10:00:00.000Z", "moved": false, "pendingIncomingRequests": 1,
                 "inboxAlerts": false }"""
        )
        assertTrue(me.verified)
        assertEquals("+44•••••••321", me.numberMasked)
        assertEquals("q3U9cX8bT0e1mK2vYp4h7w", me.keyId)
        assertEquals(FamilyInbox("https://ntfy.example", "fam_abc"), me.inbox)
        assertEquals(1, me.pendingIncomingRequests)
        assertFalse(me.inboxAlerts)
        assertEquals(1_796_119_200_000L, me.verifiedAtMillis)
        // The topic is a capability: never in toString (logs).
        assertFalse(me.inbox.toString().contains("fam_abc"))
    }

    @Test
    fun me_notVerified_andMoved() {
        val me = FamilyApiJson.parseMe("""{ "verified": false, "moved": true }""")
        assertFalse(me.verified)
        assertTrue(me.moved)
        assertNull(me.inbox)
    }

    @Test
    fun verifyStart() {
        val start = FamilyApiJson.parseVerifyStart(
            """{ "verificationId": "vrf_x", "expiresInSec": 600, "resendAfterSec": 60, "deliveredVia": "whatsapp_cloud" }"""
        )
        assertEquals(FamilyVerifyStart("vrf_x", 600, 60, "whatsapp_cloud"), start)
        val body = JSONObject(FamilyApiJson.verifyStartRequest("+447700900321", "en"))
        assertEquals("whatsapp", body.getString("channel"))
        assertEquals("en", body.getString("locale"))
        assertFalse(JSONObject(FamilyApiJson.verifyStartRequest("+447700900321", "bad locale!")).has("locale"))
    }

    @Test
    fun lookup_foundNeedsAKey() {
        val results = FamilyApiJson.parseLookup(
            """{ "results": [
                { "number": "+447700900123", "found": true, "keyId": "k", "publicKey": "p", "caps": ["inbox_v2"] },
                { "number": "+15551234567", "found": false },
                { "number": "+15550000000", "found": true } ] }"""
        )
        assertEquals(3, results.size)
        assertTrue(results[0].found)
        assertEquals(listOf("inbox_v2"), results[0].caps)
        assertFalse(results[1].found)
        // "found" without a key can't be used.
        assertFalse(results[2].found)
    }

    @Test
    fun relayRequestsAndResponses() {
        assertEquals("rly_1", FamilyApiJson.parseRelay("""{ "id": "rly_1" }"""))
        val created = FamilyApiJson.parseRequestCreated("""{ "requestId": "req_1", "expiresAt": "2026-12-08T10:00:00.000Z" }""")
        assertEquals("req_1", created.requestId)
        assertEquals(1_796_724_000_000L, created.expiresAtMillis)
        val list = FamilyApiJson.parseRequests(
            """{ "requests": [
                { "requestId": "req_a", "dir": "in", "state": "pending", "peerKeyId": "k", "createdAt": "2026-12-01T10:00:00.000Z",
                  "expiresAt": "2026-12-08T10:00:00.000Z", "envelope": "AgE", "senderPublicKey": "spk" },
                { "requestId": "req_b", "dir": "out", "state": "accepted", "peerKeyId": "k2",
                  "createdAt": "2026-12-01T10:00:00.000Z", "expiresAt": "2026-12-08T10:00:00.000Z" } ] }"""
        )
        assertEquals("AgE", list[0].envelope)
        assertEquals("spk", list[0].senderPublicKey)
        assertNull(list[1].envelope)
        assertEquals("accepted", list[1].state)
        assertEquals("declined", FamilyApiJson.parseRespond("""{ "requestId": "req_a", "state": "declined" }"""))
        assertEquals("k9", FamilyApiJson.parseKey("""{ "keyId": "k9" }"""))
        assertEquals(FamilyInbox("https://n", "fam_new"), FamilyApiJson.parseInbox("""{ "inbox": { "server": "https://n", "topic": "fam_new" } }"""))
        val respond = JSONObject(FamilyApiJson.respondRequest("decline", null))
        assertFalse(respond.has("envelope"))
    }

    @Test
    fun errors_carryAttemptsLeftAndWhich() {
        fun error(status: Int, code: String, extra: String = "") =
            ApiError.fromResponse(status, """{ "error": { "code": "$code", "message": "m"$extra } }""", null)
        val invalid = error(422, FamilyErrorCode.OTP_INVALID, """, "attemptsLeft": 3""")
        assertEquals(FamilyErrorCode.OTP_INVALID, invalid.code)
        assertEquals(3, invalid.attemptsLeft)
        val mismatch = error(409, FamilyErrorCode.KEY_MISMATCH, """, "which": "recipient"""")
        assertEquals("recipient", mismatch.which)
        assertFalse(mismatch.retryable)
        for (code in listOf(
            FamilyErrorCode.NOT_VERIFIED, FamilyErrorCode.REQUEST_EXISTS, FamilyErrorCode.OTP_EXPIRED,
            FamilyErrorCode.OTP_LOCKED, FamilyErrorCode.DELIVERY_BLOCKED, FamilyErrorCode.NOT_ON_WHATSAPP,
            FamilyErrorCode.DELIVERY_UNAVAILABLE, FamilyErrorCode.ENVELOPE_INVALID
        )) {
            assertEquals(code, error(400, code).code)
        }
        // The relay's 502 is retried with the same idempotency key.
        assertTrue(error(502, "upstream_error").retryable)
    }

    @Test
    fun inboxWrapper() {
        val env = FamilyInboxMessage.parse("""{"v":2,"type":"env","id":"rly_1","ts":1,"spk":"abc","env":"AgE","rq":"req_abcdefghijklmnop"}""")
        assertTrue(env is FamilyInboxMessage.Envelope)
        env as FamilyInboxMessage.Envelope
        assertEquals("abc", env.senderPublicKey)
        assertEquals("req_abcdefghijklmnop", env.requestIdHint)
        // A malformed request hint is ignored, not trusted.
        val bad = FamilyInboxMessage.parse("""{"v":2,"type":"env","spk":"abc","env":"AgE","rq":"../x"}""") as FamilyInboxMessage.Envelope
        assertNull(bad.requestIdHint)
        assertEquals(FamilyInboxMessage.Sys("requests_changed"), FamilyInboxMessage.parse("""{"v":2,"type":"sys","event":"requests_changed"}"""))
        assertNull(FamilyInboxMessage.parse("""{"v":1,"type":"env","spk":"a","env":"b"}"""))
        assertNull(FamilyInboxMessage.parse("""{"v":2,"type":"env","env":"b"}"""))
        assertNull(FamilyInboxMessage.parse("1.not-json"))
    }

    @Test
    fun features_familyV2_defaultsOn() {
        assertTrue(ServerFeatures().familyV2)
    }
}
