package com.dndbypass.urgentring.locationshare.family

import com.dndbypass.urgentring.locationshare.channel.LocationFix
import java.net.URLDecoder
import java.net.URLEncoder

/**
 * The plaintext inside a sealed family-push message (see [FamilyCrypto]). Encoded as simple
 * `key=value` lines (values URL-encoded) so it needs no JSON library and is easy to test.
 */
data class FamilyMessage(
    val kind: Kind,
    /** Random id of the sending phone; a phone ignores its own messages on the shared topic. */
    val from: String,
    /** Sender's clock; messages from a peer are only accepted in increasing order (no replays). */
    val sentAtMillis: Long,
    /** Sender's own name for themselves (optional; the receiver shows its own name for them). */
    val senderName: String = "",
    /** Only for [Kind.LOCATION]. */
    val location: LocationFix? = null
) {
    enum class Kind(val wire: String) {
        /** "I missed your call, here is where I am." */
        LOCATION("loc"),

        /** Sent by the scanning phone right after pairing, so the showing phone can finish. */
        HELLO("hello"),

        /** "I unpaired": the other phone removes the pairing too. */
        BYE("bye");

        companion object {
            fun fromWire(value: String?): Kind? = entries.firstOrNull { it.wire == value }
        }
    }

    fun encode(): String = buildString {
        line("v", VERSION.toString())
        line("kind", kind.wire)
        line("from", from)
        line("at", sentAtMillis.toString())
        if (senderName.isNotBlank()) line("name", senderName)
        location?.let {
            line("lat", it.latitude.toString())
            line("lng", it.longitude.toString())
            it.accuracyMeters?.let { acc -> line("acc", acc.toString()) }
            line("fix", it.timeMillis.toString())
        }
    }

    private fun StringBuilder.line(key: String, value: String) {
        append(key).append('=').append(URLEncoder.encode(value, "UTF-8")).append('\n')
    }

    companion object {
        const val VERSION = 1
        private const val MAX_NAME_LENGTH = 40

        /** Returns null for malformed or unsupported content (never throws). */
        fun decode(text: String): FamilyMessage? {
            val fields = text.lineSequence()
                .mapNotNull { line ->
                    val eq = line.indexOf('=')
                    if (eq <= 0) {
                        null
                    } else {
                        val value = runCatching { URLDecoder.decode(line.substring(eq + 1), "UTF-8") }.getOrNull()
                        value?.let { line.substring(0, eq) to it }
                    }
                }
                .toMap()
            if (fields["v"] != VERSION.toString()) return null
            val kind = Kind.fromWire(fields["kind"]) ?: return null
            val from = fields["from"]?.takeIf { it.isNotBlank() && it.length <= 64 } ?: return null
            val sentAt = fields["at"]?.toLongOrNull() ?: return null
            val location = if (kind == Kind.LOCATION) {
                val lat = fields["lat"]?.toDoubleOrNull()?.takeIf { it in -90.0..90.0 } ?: return null
                val lng = fields["lng"]?.toDoubleOrNull()?.takeIf { it in -180.0..180.0 } ?: return null
                val acc = fields["acc"]?.toFloatOrNull()?.takeIf { it >= 0f && it.isFinite() }
                val fix = fields["fix"]?.toLongOrNull() ?: sentAt
                LocationFix(lat, lng, acc, fix)
            } else {
                null
            }
            return FamilyMessage(
                kind = kind,
                from = from,
                sentAtMillis = sentAt,
                senderName = fields["name"].orEmpty().trim().take(MAX_NAME_LENGTH),
                location = location
            )
        }
    }
}

/** Pure accept/ignore decision for a decrypted message from the shared topic. */
object FamilyMessagePolicy {
    /** ntfy.sh keeps messages 12 hours; anything older than this is stale news. */
    const val MAX_AGE_MILLIS = 12 * 60 * 60_000L

    // Peer clocks drift; allow a message "from the future" by up to this much.
    private const val MAX_CLOCK_SKEW_MILLIS = 10 * 60_000L

    enum class Decision { ACCEPT, OWN_MESSAGE, REPLAY, STALE }

    fun decide(message: FamilyMessage, myDeviceId: String, lastPeerSentAtMillis: Long, nowMillis: Long): Decision = when {
        message.from == myDeviceId -> Decision.OWN_MESSAGE
        message.sentAtMillis <= lastPeerSentAtMillis -> Decision.REPLAY
        message.sentAtMillis < nowMillis - MAX_AGE_MILLIS -> Decision.STALE
        message.sentAtMillis > nowMillis + MAX_CLOCK_SKEW_MILLIS -> Decision.STALE
        else -> Decision.ACCEPT
    }
}
