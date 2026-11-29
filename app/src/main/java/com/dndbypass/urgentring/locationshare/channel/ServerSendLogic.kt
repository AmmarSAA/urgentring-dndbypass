package com.dndbypass.urgentring.locationshare.channel

import com.dndbypass.urgentring.backend.SendResult
import com.dndbypass.urgentring.backend.SendStatus
import java.security.MessageDigest
import java.text.Normalizer

/** Pure rules for the server channels (WhatsApp / Telegram via the Urgent Ring backend), unit tested. */
object ServerSendLogic {
    private val E164 = Regex("""^\+[1-9]\d{6,14}$""")

    // ---- Sender name: a port of backend/src/services/message.ts (senderNameProblem). Keep in sync.

    /** Letters (any script), digits, space and .'-() only; 1..40 characters (backend/API.md). */
    private val SENDER_NAME = Regex("""^[\p{L}\p{M}\p{N} .'()\-]{1,40}$""")

    /** "J.Lee", "evil.com": a letter or digit, a dot, then two or more letters. */
    private val DOMAIN_LIKE = Regex("""[\p{L}\p{N}]\.\p{L}{2,}""")
    private const val TLDS =
        "com|net|org|info|biz|io|co|me|ly|app|dev|link|site|online|top|xyz|club|shop|store|vip|live|click|" +
            "ru|cn|uk|us|de|in|pk|ng|tk|ml|ga|cf|gq|cc|tv|ws|to|gg|su|ir|bd|id|ph|vn|br|mx|ar|tr|eu|fr|es|it|nl|pl"

    /** "evil . com" once the spaces around dots are collapsed; "Dr. Smith" still passes. */
    private val SPACED_DOMAIN = Regex("""[\p{L}\p{N}]\.(?:$TLDS)(?![\p{L}\p{N}])""", RegexOption.IGNORE_CASE)
    private val SPACES_AROUND_DOT = Regex("""\s*\.\s*""")

    /** JavaScript's \b is ASCII-only; spelled out so it behaves the same on every regex engine. */
    private val URL_WORDS = Regex("""(?<![A-Za-z0-9_])(?:www|https?)(?![A-Za-z0-9_])""", RegexOption.IGNORE_CASE)
    private val ANY_DIGIT = Regex("""\p{N}""")
    private val WHITESPACE_RUN = Regex("""[\s\p{Z}﻿]+""")

    /** At most this many digits in total (server MAX_NAME_DIGITS): "Agent 007" yes, a phone number no. */
    const val MAX_NAME_DIGITS = 4

    /** Per-channel errors after which another try (with a new idempotency key) may work. */
    private val RETRYABLE_ERRORS = setOf("transient", "pool_unavailable")

    fun isE164(number: String): Boolean = E164.matches(number)

    /**
     * Whether the server will accept [name] as the sender name. Mirrors the server's checks so
     * the app can say "fix your name" instead of failing after a missed call.
     */
    fun isValidSenderName(name: String): Boolean {
        val normalized = normalizeSenderName(name)
        if (normalized.isEmpty()) return false
        if (!SENDER_NAME.matches(normalized)) return false
        val collapsed = SPACES_AROUND_DOT.replace(normalized, ".")
        if (DOMAIN_LIKE.containsMatchIn(normalized) ||
            SPACED_DOMAIN.containsMatchIn(collapsed) ||
            URL_WORDS.containsMatchIn(normalized)
        ) {
            return false
        }
        return ANY_DIGIT.findAll(normalized).count() <= MAX_NAME_DIGITS
    }

    /** NFC, whitespace runs collapsed to one space, trimmed: what the server checks and uses. */
    fun normalizeSenderName(raw: String): String =
        WHITESPACE_RUN.replace(Normalizer.normalize(raw, Normalizer.Form.NFC), " ").trim()

    /**
     * A stable idempotency key for one missed call on one channel (8–64 chars of [A-Za-z0-9_-]).
     * A retried request with the same key gets the server's first answer instead of a second
     * message; [attempt] > 1 makes a new key for a deliberate second try after a transient failure.
     */
    fun idempotencyKey(callKey: String, channel: String, attempt: Int = 1): String {
        val digest = MessageDigest.getInstance("SHA-256").digest("$callKey|$channel|$attempt".toByteArray(Charsets.UTF_8))
        return digest.take(16).joinToString("") { "%02x".format(it) }
    }

    sealed interface Outcome {
        data class Sent(val route: String?, val partial: Boolean) : Outcome
        data class Queued(val sendId: String) : Outcome

        /** Skipped or failed; [error] is the server's per-channel code. */
        data class Rejected(val error: String, val retryable: Boolean) : Outcome
    }

    /** What one channel's entry in the /v1/send response means for the app. */
    fun interpret(result: SendResult?): Outcome {
        if (result == null) return Outcome.Rejected("no_result", retryable = false)
        return when (result.status) {
            SendStatus.SENT -> Outcome.Sent(result.route, result.partial)
            SendStatus.QUEUED -> result.sendId?.let { Outcome.Queued(it) }
                // Queued without an id can't be followed up; the server will still send it.
                ?: Outcome.Sent(result.route, partial = false)
            SendStatus.SKIPPED, SendStatus.FAILED -> {
                val error = result.error ?: result.status.wire
                Outcome.Rejected(error, retryable = result.status == SendStatus.FAILED && error in RETRYABLE_ERRORS)
            }
            SendStatus.UNKNOWN -> Outcome.Rejected("unknown_status", retryable = false)
        }
    }
}
