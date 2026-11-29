package com.dndbypass.urgentring.billing

/** Pure helpers for the WhatsApp / Telegram link screens, unit tested. */
object LinkFormat {
    /** "2:05" for 125 seconds; never negative. */
    fun countdown(remainingSec: Long): String {
        val s = remainingSec.coerceAtLeast(0)
        return "${s / 60}:${(s % 60).toString().padStart(2, '0')}"
    }

    /** Seconds left on a code that had [expiresInSec] when received at [receivedAtMillis] (elapsed-realtime clock). */
    fun remainingSec(receivedAtMillis: Long, expiresInSec: Int, nowMillis: Long): Long {
        val left = receivedAtMillis + expiresInSec * 1000L - nowMillis
        return if (left <= 0) 0 else (left + 999) / 1000
    }

    /**
     * The pairing code as groups of characters for an OTP-style display ("ABCD-EFGH" ->
     * ["ABCD", "EFGH"]). Characters are kept exactly as the server sent them, minus separators.
     */
    fun codeGroups(code: String): List<String> {
        val parts = code.trim().split('-', ' ').filter { it.isNotEmpty() }
        if (parts.size > 1) return parts
        val plain = parts.firstOrNull().orEmpty()
        return if (plain.length == 8) listOf(plain.substring(0, 4), plain.substring(4)) else listOfNotNull(plain.ifEmpty { null })
    }

    /**
     * Cleans what the user typed into an E.164 number: keeps a leading "+" and digits, turns a
     * leading "00" into "+". Returns null unless the result is valid E.164.
     */
    fun toE164(input: String): String? {
        val trimmed = input.trim()
        val digits = trimmed.filter { it.isDigit() }
        val candidate = when {
            trimmed.startsWith("+") -> "+$digits"
            digits.startsWith("00") -> "+" + digits.removePrefix("00")
            else -> return null
        }
        return candidate.takeIf { E164.matches(it) }
    }

    private val E164 = Regex("""^\+[1-9]\d{6,14}$""")
}
