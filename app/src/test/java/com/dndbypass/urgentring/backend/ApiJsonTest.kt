package com.dndbypass.urgentring.backend

import org.json.JSONException
import org.json.JSONObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class ApiJsonTest {

    @Test
    fun parsesProMe_fromApiDocExample() {
        val body = """
            {
              "deviceId": "6f1c",
              "tier": "pro",
              "tierExpiresAt": "2026-12-23T10:00:00.000Z",
              "productId": "urgentring_pro_monthly",
              "subscriptionState": "SUBSCRIPTION_STATE_ACTIVE",
              "channels": {
                "whatsapp": { "available": true, "routes": ["own", "cloud_api", "pool"],
                  "ownNumber": { "status": "open", "phoneMasked": "+44•••••••321" } },
                "telegram": { "available": true, "linked": true, "chats": [{ "chatId": "-100123", "type": "group" }] }
              },
              "limits": { "perHour": 20, "perDay": 100, "perRecipientPerHour": 3, "distinctRecipientsPerDay": 10 }
            }
        """.trimIndent()
        val me = ApiJson.parseMe(body)
        assertEquals("6f1c", me.deviceId)
        assertEquals(Tier.PRO, me.tier)
        assertEquals(ApiJson.parseInstant("2026-12-23T10:00:00Z"), me.tierExpiresAtMillis)
        assertEquals(listOf("own", "cloud_api", "pool"), me.whatsApp.routes)
        assertEquals(WhatsAppLinkState.OPEN, me.whatsApp.ownNumber?.status)
        assertEquals("+44•••••••321", me.whatsApp.ownNumber?.phoneMasked)
        assertTrue(me.telegram.linked)
        assertEquals(listOf(TelegramChat("-100123", "group")), me.telegram.chats)
        assertEquals(20, me.limits?.perHour)
        assertEquals(10, me.limits?.distinctRecipientsPerDay)
    }

    @Test
    fun parsesFreeMe_withNullsAndMissingFields() {
        val me = ApiJson.parseMe(
            """{"deviceId":"d","tier":"free","tierExpiresAt":null,"productId":null,
               "channels":{"whatsapp":{"available":false,"routes":[],"ownNumber":null},
               "telegram":{"available":false,"linked":false,"chats":[]}}}"""
        )
        assertEquals(Tier.FREE, me.tier)
        assertNull(me.tierExpiresAtMillis)
        assertNull(me.productId)
        assertNull(me.whatsApp.ownNumber)
        assertFalse(me.whatsApp.available)
        assertNull(me.limits)
    }

    @Test
    fun unknownTier_isFree() {
        assertEquals(Tier.FREE, Tier.fromWire("platinum"))
        assertEquals(Tier.FREE, Tier.fromWire(null))
        assertTrue(Tier.PRO.includes(Tier.BASIC))
        assertFalse(Tier.BASIC.includes(Tier.PRO))
    }

    @Test(expected = JSONException::class)
    fun missingRequiredField_throws() {
        ApiJson.parseMe("""{"tier":"pro"}""")
    }

    @Test
    fun parsesVerify() {
        val v = ApiJson.parseVerify(
            """{ "tier": "basic", "tierExpiresAt": "2026-12-23T10:00:00.000Z", "productId": "urgentring_basic_monthly",
               "subscriptionState": "SUBSCRIPTION_STATE_ACTIVE", "acknowledged": true }"""
        )
        assertEquals(Tier.BASIC, v.tier)
        assertEquals("urgentring_basic_monthly", v.productId)
        assertTrue(v.acknowledged)
    }

    @Test
    fun verifyRequest_hasAllFields() {
        val json = JSONObject(ApiJson.verifyRequest("urgentring_pro_monthly", "tok", restore = true))
        assertEquals("urgentring_pro_monthly", json.getString("productId"))
        assertEquals("tok", json.getString("purchaseToken"))
        assertTrue(json.getBoolean("restore"))
    }

    @Test
    fun sendRequest_serialisesFieldsAndOmitsNulls() {
        val json = JSONObject(
            ApiJson.sendRequest(
                SendRequest(
                    channels = listOf("telegram"),
                    to = null,
                    senderName = "Alex",
                    lat = 40.712776,
                    lng = -74.005974,
                    accuracyM = null,
                    fixTimeMillis = 1_700_000_000_000L,
                    timeZone = "America/New_York",
                    idempotencyKey = "abcdef0123456789"
                )
            )
        )
        assertEquals("telegram", json.getJSONArray("channels").getString(0))
        assertFalse(json.has("to"))
        assertFalse(json.has("accuracyM"))
        assertEquals("Alex", json.getString("senderName"))
        assertEquals(40.712776, json.getDouble("lat"), 1e-9)
        assertEquals(-74.005974, json.getDouble("lng"), 1e-9)
        assertEquals(1_700_000_000_000L, json.getLong("fixTime"))
        assertEquals("America/New_York", json.getString("timeZone"))
        assertEquals("abcdef0123456789", json.getString("idempotencyKey"))
    }

    @Test
    fun parsesSendResults() {
        val response = ApiJson.parseSend(
            """{ "results": [
                 { "channel": "whatsapp", "status": "queued", "sendId": "s1" },
                 { "channel": "telegram", "status": "sent", "chats": 1 },
                 { "channel": "whatsapp", "status": "skipped", "error": "tier_required", "requiredTier": "basic" },
                 { "channel": "whatsapp", "status": "sent", "route": "pool", "partial": true }
               ] }"""
        )
        val (queued, sent, skipped, partial) = response.results
        assertEquals(SendStatus.QUEUED, queued.status)
        assertEquals("s1", queued.sendId)
        assertEquals(1, sent.chats)
        assertEquals("tier_required", skipped.error)
        assertEquals(Tier.BASIC, skipped.requiredTier)
        assertEquals("pool", partial.route)
        assertTrue(partial.partial)
    }

    @Test
    fun parsesSendStatusAndLinks() {
        val status = ApiJson.parseSendStatus("""{ "sendId": "s1", "channel": "whatsapp", "status": "sent", "route": "pool" }""")
        assertEquals(SendStatus.SENT, status.status)

        val start = ApiJson.parseWhatsAppLinkStart("""{ "status": "pairing", "pairingCode": "ABCD-EFGH", "expiresInSec": 180 }""")
        assertEquals(WhatsAppLinkState.PAIRING, start.status)
        assertEquals("ABCD-EFGH", start.pairingCode)
        assertEquals(180, start.expiresInSec)

        assertEquals(WhatsAppLinkState.BANNED, ApiJson.parseWhatsAppLinkStatus("""{"status":"banned"}""").status)
        assertEquals(WhatsAppLinkState.UNKNOWN, ApiJson.parseWhatsAppLinkStatus("""{"status":"weird"}""").status)

        val code = ApiJson.parseTelegramLinkCode(
            """{ "code": "K7QW2MZP9X", "deepLink": "https://t.me/UrgentRingBot?start=K7QW2MZP9X", "expiresAt": "2026-11-23T14:20:00.000Z" }"""
        )
        assertEquals("https://t.me/UrgentRingBot?start=K7QW2MZP9X", code.deepLink)
        assertEquals(ApiJson.parseInstant("2026-11-23T14:20:00Z"), code.expiresAtMillis)

        val tg = ApiJson.parseTelegramLinkStatus("""{ "linked": true, "chats": [{ "chatId": "123456789", "type": "private" }] }""")
        assertTrue(tg.linked)
        assertEquals("123456789", tg.chats.single().chatId)
        assertEquals("""{"chatId":"123"}""", ApiJson.telegramUnlinkRequest("123"))
        assertNull(ApiJson.telegramUnlinkRequest(null))
    }

    @Test
    fun parsesInstants() {
        assertEquals(0L, ApiJson.parseInstant("1970-01-01T00:00:00Z"))
        assertEquals(1_000_000_000_000L, ApiJson.parseInstant("2001-09-09T01:46:40.000Z"))
        assertEquals(1_000_000_000_123L, ApiJson.parseInstant("2001-09-09T01:46:40.123Z"))
        assertEquals(1_000_000_000_000L, ApiJson.parseInstant("2001-09-09T02:46:40+01:00"))
        assertNull(ApiJson.parseInstant("tomorrow"))
        assertNull(ApiJson.parseInstant(""))
    }

    @Test
    fun parsesErrorBody() {
        val error = ApiJson.parseError("""{ "error": { "code": "purchase_in_use", "message": "x", "retryAfterSec": 600 } }""")
        assertEquals("purchase_in_use", error?.code)
        assertEquals(600, error?.retryAfterSec)
        assertNull(ApiJson.parseError("<html>bad gateway</html>"))
        assertNull(ApiJson.parseError(null))
    }
}
