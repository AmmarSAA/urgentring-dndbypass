package com.dndbypass.urgentring.locationshare.channel

import com.dndbypass.urgentring.locationshare.channel.AutoSharingSummary.Caller
import org.junit.Assert.assertEquals
import org.junit.Test

class AutoSharingSummaryTest {
    private val callers = listOf(
        Caller("+1", "family,tap"),
        Caller("+2", "sms"),
        Caller("+3", "tap"),
        Caller("+4", "family")
    )

    private fun count(
        paired: Set<String> = setOf("+1"),
        sms: Boolean = true,
        enabled: Boolean = true,
        consent: Boolean = true
    ) = AutoSharingSummary.count(callers, paired, sms, enabled, consent)

    @Test
    fun countsPairedFamilyAndAutoSms_notTapOnlyOrUnpaired() {
        assertEquals(2, count())
    }

    @Test
    fun autoSmsNotInBuild_isNotCounted() {
        assertEquals(1, count(sms = false))
    }

    @Test
    fun sharingOffOrOutdatedConsent_countsNobody() {
        assertEquals(0, count(enabled = false))
        assertEquals(0, count(consent = false))
    }

    @Test
    fun familyCountsOncePairedNumberMatches() {
        assertEquals(3, count(paired = setOf("+1", "+4")))
    }

    @Test
    fun serverChannelsCountOnlyWhenUsable() {
        val withServer = callers + Caller("+5", "wa_server,tap") + Caller("+6", "tg_server")
        fun countWith(usable: Set<LocationChannelType>) =
            AutoSharingSummary.count(withServer, setOf("+1"), autoSmsInBuild = true, sharingEnabled = true, consentCurrent = true, usableServerChannels = usable)
        assertEquals(2, countWith(emptySet()))
        assertEquals(3, countWith(setOf(LocationChannelType.WHATSAPP_SERVER)))
        assertEquals(4, countWith(setOf(LocationChannelType.WHATSAPP_SERVER, LocationChannelType.TELEGRAM_SERVER)))
    }
}
