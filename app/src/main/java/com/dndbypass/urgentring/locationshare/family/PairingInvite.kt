package com.dndbypass.urgentring.locationshare.family

import java.net.URI
import java.net.URLDecoder
import java.net.URLEncoder

/**
 * What the QR code shown during pairing carries: the relay server, the random topic both
 * phones use, the shared AES-256 key, and the name of the person showing it (only a
 * suggestion for the other phone; each phone names its family member itself).
 *
 * Text form: `urgentring:pair?v=1&s=<server>&t=<topic>&k=<key>&n=<name>`. The same text is
 * shown as a code that can be pasted when a camera can't be used.
 */
data class PairingInvite(
    val server: String,
    val topic: String,
    val key: ByteArray,
    val name: String
) {
    fun encode(): String = buildString {
        append(PREFIX)
        append("v=").append(VERSION)
        append("&s=").append(enc(server))
        append("&t=").append(enc(topic))
        append("&k=").append(FamilyCrypto.encodeKey(key))
        if (name.isNotBlank()) append("&n=").append(enc(name))
    }

    override fun equals(other: Any?): Boolean =
        other is PairingInvite && server == other.server && topic == other.topic &&
            key.contentEquals(other.key) && name == other.name

    override fun hashCode(): Int = ((server.hashCode() * 31 + topic.hashCode()) * 31 + key.contentHashCode()) * 31 + name.hashCode()

    // Never print the key (debug logs, crash reports).
    override fun toString(): String = "PairingInvite(server=$server, topic=…, name=$name)"

    companion object {
        const val PREFIX = "urgentring:pair?"
        const val VERSION = 1
        const val MAX_NAME_LENGTH = 40
        private val TOPIC_PATTERN = Regex("^[A-Za-z0-9_-]{16,64}$")

        /** Returns null for anything that isn't a valid, supported invite (wrong QR code, typo, newer version). */
        fun decode(text: String?): PairingInvite? {
            val trimmed = text?.trim() ?: return null
            if (!trimmed.startsWith(PREFIX)) return null
            val params = trimmed.substring(PREFIX.length)
                .split('&')
                .mapNotNull { part ->
                    val eq = part.indexOf('=')
                    if (eq <= 0) null else part.substring(0, eq) to dec(part.substring(eq + 1))
                }
                .toMap()
            if (params["v"] != VERSION.toString()) return null
            val server = normalizeServer(params["s"]) ?: return null
            val topic = params["t"]?.takeIf { isValidTopic(it) } ?: return null
            val key = params["k"]?.let { FamilyCrypto.decodeKey(it) } ?: return null
            val name = params["n"].orEmpty().trim().take(MAX_NAME_LENGTH)
            return PairingInvite(server, topic, key, name)
        }

        fun isValidTopic(topic: String): Boolean = TOPIC_PATTERN.matches(topic)

        /**
         * Accepts only an https URL with a host and nothing after the path (a self-hosted ntfy may
         * live under a path). Returns it without a trailing slash, or null if unusable.
         */
        fun normalizeServer(raw: String?): String? {
            val text = raw?.trim()?.trimEnd('/') ?: return null
            if (text.isEmpty()) return null
            val uri = runCatching { URI(text) }.getOrNull() ?: return null
            if (!"https".equals(uri.scheme, ignoreCase = true)) return null
            if (uri.host.isNullOrBlank()) return null
            if (uri.rawQuery != null || uri.rawFragment != null || uri.rawUserInfo != null) return null
            return text
        }

        private fun enc(value: String): String = URLEncoder.encode(value, "UTF-8")

        private fun dec(value: String): String? = runCatching { URLDecoder.decode(value, "UTF-8") }.getOrNull()
    }
}
