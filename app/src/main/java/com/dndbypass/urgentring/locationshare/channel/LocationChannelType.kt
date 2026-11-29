package com.dndbypass.urgentring.locationshare.channel

/**
 * Every way a missed caller can receive the user's location. The order here is the order
 * automatic channels are tried in, and the order they are listed in the UI.
 *
 * [storageKey] is persisted per contact (see [ChannelSetCodec]); never change an existing key.
 */
enum class LocationChannelType(val storageKey: String, val automatic: Boolean) {
    /** Encrypted push to a paired Urgent Ring phone (via an ntfy relay). Free tier. */
    FAMILY_PUSH("family", automatic = true),

    /** Text message sent by the app itself with SEND_SMS. Basic tier (debug builds only for now). */
    AUTO_SMS("sms", automatic = true),

    /** WhatsApp message sent by the Urgent Ring server (WhatsAppServerChannel). Basic tier. */
    WHATSAPP_SERVER("wa_server", automatic = true),

    /** Telegram message sent by the Urgent Ring bot to the user's linked chats (TelegramServerChannel). Basic tier. */
    TELEGRAM_SERVER("tg_server", automatic = true),

    /** Notification the user taps to open their own SMS / WhatsApp composer. Always the fallback. */
    TAP_TO_SEND("tap", automatic = false);

    companion object {
        fun fromStorageKey(key: String): LocationChannelType? = entries.firstOrNull { it.storageKey == key }
    }
}

/**
 * Stores a contact's selected channels as a short comma-separated string ("sms,tap") so the
 * Room column stays a plain TEXT. Unknown keys (e.g. from a newer version after a downgrade)
 * are ignored; an empty selection always falls back to tap-to-send so a selected caller is
 * never silently dropped.
 */
object ChannelSetCodec {
    val DEFAULT: Set<LocationChannelType> = setOf(LocationChannelType.TAP_TO_SEND)
    const val DEFAULT_ENCODED = "tap"

    fun encode(channels: Set<LocationChannelType>): String {
        val effective = channels.ifEmpty { DEFAULT }
        return LocationChannelType.entries.filter { it in effective }.joinToString(",") { it.storageKey }
    }

    fun decode(encoded: String?): Set<LocationChannelType> {
        val parsed = encoded.orEmpty()
            .split(',')
            .mapNotNull { LocationChannelType.fromStorageKey(it.trim()) }
            .toSet()
        return parsed.ifEmpty { DEFAULT }
    }
}
