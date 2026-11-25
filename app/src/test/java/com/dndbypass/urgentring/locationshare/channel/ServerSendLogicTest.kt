package com.dndbypass.urgentring.locationshare.channel

import com.dndbypass.urgentring.backend.SendResult
import com.dndbypass.urgentring.backend.SendStatus
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class ServerSendLogicTest {

    @Test
    fun e164() {
        assertTrue(ServerSendLogic.isE164("+15551234567"))
        assertTrue(ServerSendLogic.isE164("+923001234567"))
        assertFalse(ServerSendLogic.isE164("15551234567"))
        assertFalse(ServerSendLogic.isE164("+0123456789"))
        assertFalse(ServerSendLogic.isE164("+12345"))
    }

    @Test
    fun senderNameRulesMatchTheServer() {
        assertTrue(ServerSendLogic.isValidSenderName("Alex"))
        assertTrue(ServerSendLogic.isValidSenderName("Mary-Jane O'Neil (Mum)"))
        assertTrue(ServerSendLogic.isValidSenderName("Zoë 2"))
        assertTrue(ServerSendLogic.isValidSenderName("عمار"))
        assertFalse(ServerSendLogic.isValidSenderName(""))
        assertFalse(ServerSendLogic.isValidSenderName("   "))
        assertFalse(ServerSendLogic.isValidSenderName("me@example.com"))
        assertFalse(ServerSendLogic.isValidSenderName("Call 12345"))
        assertFalse(ServerSendLogic.isValidSenderName("http://x"))
        assertFalse(ServerSendLogic.isValidSenderName("a".repeat(41)))
        // Domain-like names, spaced-out domains and URL words (backend/src/services/message.ts).
        assertFalse(ServerSendLogic.isValidSenderName("J.Lee"))
        assertFalse(ServerSendLogic.isValidSenderName("Dr.Smith"))
        assertFalse(ServerSendLogic.isValidSenderName("evil . com"))
        assertFalse(ServerSendLogic.isValidSenderName("evil. CO"))
        assertFalse(ServerSendLogic.isValidSenderName("www Bob"))
        assertFalse(ServerSendLogic.isValidSenderName("Bob HTTPS"))
        assertTrue(ServerSendLogic.isValidSenderName("Dr. Smith"))
        assertTrue(ServerSendLogic.isValidSenderName("J. R. Lee"))
        assertTrue(ServerSendLogic.isValidSenderName("Wwwilliam"))
        // At most 4 digits in total, any script, not just 5 in a row.
        assertTrue(ServerSendLogic.isValidSenderName("Agent 007"))
        assertTrue(ServerSendLogic.isValidSenderName("A1 2 3 4"))
        assertFalse(ServerSendLogic.isValidSenderName("A1 2 3 4 5"))
        assertFalse(ServerSendLogic.isValidSenderName("Agent 12 345"))
        assertFalse(ServerSendLogic.isValidSenderName("Ali ١٢٣٤٥"))
    }

    @Test
    fun senderNameIsNormalisedLikeTheServer() {
        assertEquals("Mary Jane", ServerSendLogic.normalizeSenderName("  Mary \t  Jane \n"))
        // "e" + combining diaeresis becomes the single precomposed "ë".
        assertEquals("Zoë", ServerSendLogic.normalizeSenderName("Zoë"))
        assertTrue(ServerSendLogic.isValidSenderName("  Mary    Jane  "))
    }

    @Test
    fun idempotencyKeys_stablePerCallAndChannel_validFormat() {
        val key = ServerSendLogic.idempotencyKey("+1555@123", "whatsapp")
        assertEquals(key, ServerSendLogic.idempotencyKey("+1555@123", "whatsapp"))
        assertNotEquals(key, ServerSendLogic.idempotencyKey("+1555@123", "telegram"))
        assertNotEquals(key, ServerSendLogic.idempotencyKey("+1555@124", "whatsapp"))
        assertNotEquals(key, ServerSendLogic.idempotencyKey("+1555@123", "whatsapp", attempt = 2))
        assertTrue(Regex("^[A-Za-z0-9_-]{8,64}$").matches(key))
    }

    @Test
    fun interpretsPerChannelResults() {
        assertEquals(
            ServerSendLogic.Outcome.Sent("own", false),
            ServerSendLogic.interpret(SendResult("whatsapp", SendStatus.SENT, route = "own"))
        )
        assertEquals(
            ServerSendLogic.Outcome.Queued("s1"),
            ServerSendLogic.interpret(SendResult("whatsapp", SendStatus.QUEUED, sendId = "s1"))
        )
        assertEquals(
            ServerSendLogic.Outcome.Rejected("transient", retryable = true),
            ServerSendLogic.interpret(SendResult("whatsapp", SendStatus.FAILED, error = "transient"))
        )
        assertEquals(
            ServerSendLogic.Outcome.Rejected("pool_unavailable", retryable = true),
            ServerSendLogic.interpret(SendResult("whatsapp", SendStatus.FAILED, error = "pool_unavailable"))
        )
        assertEquals(
            ServerSendLogic.Outcome.Rejected("recipient_opted_out", retryable = false),
            ServerSendLogic.interpret(SendResult("whatsapp", SendStatus.SKIPPED, error = "recipient_opted_out"))
        )
        assertEquals(
            ServerSendLogic.Outcome.Rejected("not_on_whatsapp", retryable = false),
            ServerSendLogic.interpret(SendResult("whatsapp", SendStatus.FAILED, error = "not_on_whatsapp"))
        )
        assertEquals(
            ServerSendLogic.Outcome.Rejected("no_result", retryable = false),
            ServerSendLogic.interpret(null)
        )
    }
}
