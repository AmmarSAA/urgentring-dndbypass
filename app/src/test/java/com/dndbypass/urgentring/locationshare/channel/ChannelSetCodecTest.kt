package com.dndbypass.urgentring.locationshare.channel

import com.dndbypass.urgentring.locationshare.channel.LocationChannelType.AUTO_SMS
import com.dndbypass.urgentring.locationshare.channel.LocationChannelType.FAMILY_PUSH
import com.dndbypass.urgentring.locationshare.channel.LocationChannelType.TAP_TO_SEND
import com.dndbypass.urgentring.locationshare.channel.LocationChannelType.TELEGRAM_SERVER
import com.dndbypass.urgentring.locationshare.channel.LocationChannelType.WHATSAPP_SERVER
import org.junit.Assert.assertEquals
import org.junit.Test

class ChannelSetCodecTest {

    @Test
    fun encode_usesEnumOrderRegardlessOfInsertionOrder() {
        assertEquals("family,sms,tap", ChannelSetCodec.encode(linkedSetOf(TAP_TO_SEND, AUTO_SMS, FAMILY_PUSH)))
    }

    @Test
    fun encode_emptyFallsBackToTapToSend() {
        assertEquals("tap", ChannelSetCodec.encode(emptySet()))
        assertEquals(ChannelSetCodec.DEFAULT_ENCODED, ChannelSetCodec.encode(emptySet()))
    }

    @Test
    fun decode_roundTripsEverySubset() {
        val all = LocationChannelType.entries
        for (mask in 1 until (1 shl all.size)) {
            val subset = all.filterIndexed { i, _ -> mask and (1 shl i) != 0 }.toSet()
            assertEquals(subset, ChannelSetCodec.decode(ChannelSetCodec.encode(subset)))
        }
    }

    @Test
    fun decode_ignoresUnknownKeysAndWhitespace() {
        assertEquals(setOf(AUTO_SMS, TAP_TO_SEND), ChannelSetCodec.decode(" sms , carrier_pigeon,tap"))
    }

    @Test
    fun decode_nullBlankOrAllUnknown_isTapToSend() {
        assertEquals(setOf(TAP_TO_SEND), ChannelSetCodec.decode(null))
        assertEquals(setOf(TAP_TO_SEND), ChannelSetCodec.decode(""))
        assertEquals(setOf(TAP_TO_SEND), ChannelSetCodec.decode("nope,,"))
    }

    @Test
    fun storageKeys_areStableAndUnique() {
        assertEquals(
            listOf("family", "sms", "wa_server", "tg_server", "tap"),
            listOf(FAMILY_PUSH, AUTO_SMS, WHATSAPP_SERVER, TELEGRAM_SERVER, TAP_TO_SEND).map { it.storageKey }
        )
        assertEquals(LocationChannelType.entries.size, LocationChannelType.entries.map { it.storageKey }.toSet().size)
    }

    @Test
    fun onlyTapToSendIsManual() {
        assertEquals(listOf(TAP_TO_SEND), LocationChannelType.entries.filterNot { it.automatic })
    }
}
