package com.dndbypass.urgentring.locationshare.channel

import com.dndbypass.urgentring.locationshare.channel.LocationChannelType.AUTO_SMS
import com.dndbypass.urgentring.locationshare.channel.LocationChannelType.FAMILY_PUSH
import com.dndbypass.urgentring.locationshare.channel.LocationChannelType.TAP_TO_SEND
import com.dndbypass.urgentring.locationshare.channel.LocationChannelType.TELEGRAM_SERVER
import com.dndbypass.urgentring.locationshare.channel.LocationChannelType.WHATSAPP_SERVER
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class ChannelSelectorTest {
    private val allAvailable: (LocationChannelType) -> ChannelAvailability = { ChannelAvailability.Available }

    private fun plan(
        selected: Set<LocationChannelType>,
        gate: ChannelGate = AllowAllChannelGate,
        availability: (LocationChannelType) -> ChannelAvailability = allAvailable,
        background: Boolean = true,
        uncertain: Boolean = false
    ) = ChannelSelector.plan(selected, gate, availability, background, uncertain)

    @Test
    fun tapOnly_hasNoAutomaticAndPromptsAlways() {
        val p = plan(setOf(TAP_TO_SEND))
        assertEquals(emptyList<LocationChannelType>(), p.automatic)
        assertTrue(p.skipped.isEmpty())
        assertTrue(ChannelSelector.shouldPostPrompt(p, anyAutomaticAccepted = false))
    }

    @Test
    fun automaticChannels_areOrderedByEnumAndExcludeTap() {
        val p = plan(setOf(TAP_TO_SEND, AUTO_SMS, FAMILY_PUSH))
        assertEquals(listOf(FAMILY_PUSH, AUTO_SMS), p.automatic)
        assertTrue(p.tapToSendSelected)
    }

    @Test
    fun smsOnly_successMeansNoPrompt_failureFallsBackToPrompt() {
        val p = plan(setOf(AUTO_SMS))
        assertEquals(listOf(AUTO_SMS), p.automatic)
        assertFalse(ChannelSelector.shouldPostPrompt(p, anyAutomaticAccepted = true))
        assertTrue(ChannelSelector.shouldPostPrompt(p, anyAutomaticAccepted = false))
    }

    @Test
    fun tapSelectedWithSms_promptsEvenWhenSmsWorked() {
        assertTrue(ChannelSelector.shouldPostPrompt(plan(setOf(AUTO_SMS, TAP_TO_SEND)), anyAutomaticAccepted = true))
    }

    @Test
    fun gate_blocksChannelBeforeAnythingElse() {
        val noSms = ChannelGate { it != AUTO_SMS }
        val p = plan(setOf(AUTO_SMS, FAMILY_PUSH), gate = noSms, background = false)
        assertEquals(SkipReason.NOT_IN_PLAN, p.skipped[AUTO_SMS])
        assertEquals(SkipReason.NO_BACKGROUND_LOCATION, p.skipped[FAMILY_PUSH])
        assertTrue(p.automatic.isEmpty())
    }

    @Test
    fun notReadyAndComingSoon_areSkippedWithReasons() {
        val availability: (LocationChannelType) -> ChannelAvailability = {
            when (it) {
                FAMILY_PUSH -> ChannelAvailability.NeedsSetup(SetupReason.NOT_PAIRED)
                WHATSAPP_SERVER, TELEGRAM_SERVER -> ChannelAvailability.ComingSoon
                else -> ChannelAvailability.Available
            }
        }
        val p = plan(setOf(FAMILY_PUSH, AUTO_SMS, WHATSAPP_SERVER, TELEGRAM_SERVER), availability = availability)
        assertEquals(listOf(AUTO_SMS), p.automatic)
        assertEquals(SkipReason.NOT_READY, p.skipped[FAMILY_PUSH])
        assertEquals(SkipReason.COMING_SOON, p.skipped[WHATSAPP_SERVER])
        assertEquals(SkipReason.COMING_SOON, p.skipped[TELEGRAM_SERVER])
    }

    @Test
    fun missingBackgroundLocation_skipsAutomaticAndFallsBackToPrompt() {
        val p = plan(setOf(AUTO_SMS), background = false)
        assertTrue(p.automatic.isEmpty())
        assertEquals(SkipReason.NO_BACKGROUND_LOCATION, p.skipped[AUTO_SMS])
        assertTrue(ChannelSelector.shouldPostPrompt(p, anyAutomaticAccepted = false))
    }

    @Test
    fun uncertainWaitingCall_neverSendsAutomatically() {
        val p = plan(setOf(AUTO_SMS, FAMILY_PUSH), uncertain = true)
        assertTrue(p.automatic.isEmpty())
        assertEquals(SkipReason.UNCERTAIN_MISS, p.skipped[AUTO_SMS])
        assertEquals(SkipReason.UNCERTAIN_MISS, p.skipped[FAMILY_PUSH])
        assertTrue(ChannelSelector.shouldPostPrompt(p, anyAutomaticAccepted = false))
    }

    @Test
    fun unselectedChannels_areNeitherPlannedNorSkipped() {
        val p = plan(setOf(TAP_TO_SEND), background = false, uncertain = true)
        assertTrue(p.automatic.isEmpty())
        assertTrue(p.skipped.isEmpty())
    }

    @Test
    fun hasAutomatic() {
        assertFalse(ChannelSelector.hasAutomatic(setOf(TAP_TO_SEND)))
        assertTrue(ChannelSelector.hasAutomatic(setOf(TAP_TO_SEND, AUTO_SMS)))
        assertTrue(ChannelSelector.hasAutomatic(setOf(TELEGRAM_SERVER)))
    }

    @Test
    fun defaultGate_allowsEverything() {
        LocationChannelType.entries.forEach { assertTrue(AllowAllChannelGate.isAllowed(it)) }
    }

    // Family push availability is per caller: only the paired family member's number can get it.
    private fun familyFor(pairedNumbers: Set<String>, caller: String): (LocationChannelType) -> ChannelAvailability = { type ->
        if (type == FAMILY_PUSH && caller !in pairedNumbers) {
            ChannelAvailability.NeedsSetup(SetupReason.NOT_PAIRED)
        } else {
            ChannelAvailability.Available
        }
    }

    @Test
    fun familyPush_onlyForThePairedNumber() {
        val paired = setOf("+923001234567")
        val forPaired = plan(setOf(FAMILY_PUSH), availability = familyFor(paired, "+923001234567"))
        assertEquals(listOf(FAMILY_PUSH), forPaired.automatic)
        assertFalse(ChannelSelector.shouldPostPrompt(forPaired, anyAutomaticAccepted = true))

        val forOther = plan(setOf(FAMILY_PUSH), availability = familyFor(paired, "+923339999999"))
        assertTrue(forOther.automatic.isEmpty())
        assertEquals(mapOf(FAMILY_PUSH to SkipReason.NOT_READY), forOther.skipped)
        assertTrue(ChannelSelector.shouldPostPrompt(forOther, anyAutomaticAccepted = false))
    }

    @Test
    fun familyPush_withoutBackgroundLocation_fallsBackToPrompt() {
        val p = plan(setOf(FAMILY_PUSH, AUTO_SMS), background = false)
        assertTrue(p.automatic.isEmpty())
        assertEquals(SkipReason.NO_BACKGROUND_LOCATION, p.skipped[FAMILY_PUSH])
        assertTrue(ChannelSelector.shouldPostPrompt(p, anyAutomaticAccepted = false))
    }

    @Test
    fun outdatedConsent_skipsAutomatic_keepsPrompt() {
        val p = ChannelSelector.plan(setOf(FAMILY_PUSH, TAP_TO_SEND), AllowAllChannelGate, allAvailable, true, false, consentCurrent = false)
        assertTrue(p.automatic.isEmpty())
        assertEquals(SkipReason.CONSENT_OUTDATED, p.skipped[FAMILY_PUSH])
        assertTrue(ChannelSelector.shouldPostPrompt(p, anyAutomaticAccepted = false))
    }

    @Test
    fun shortRing_skipsAutomatic_longEnoughRingSends() {
        val short = ChannelSelector.plan(setOf(AUTO_SMS), AllowAllChannelGate, allAvailable, true, false, ringMillis = 4_000L)
        assertEquals(SkipReason.SHORT_RING, short.skipped[AUTO_SMS])
        val atLimit = ChannelSelector.plan(
            setOf(AUTO_SMS), AllowAllChannelGate, allAvailable, true, false, ringMillis = ChannelSelector.MIN_RING_MILLIS
        )
        assertEquals(listOf(AUTO_SMS), atLimit.automatic)
    }

    @Test
    fun noticeOff_neverSendsSilently() {
        val p = ChannelSelector.plan(setOf(FAMILY_PUSH), AllowAllChannelGate, allAvailable, true, false, autoNoticeVisible = false)
        assertEquals(SkipReason.NOTICE_OFF, p.skipped[FAMILY_PUSH])
        assertTrue(ChannelSelector.shouldPostPrompt(p, anyAutomaticAccepted = false))
    }

    @Test
    fun runStartingLongAfterTheMiss_doesNotSendAutomatically() {
        val late = ChannelSelector.plan(
            setOf(FAMILY_PUSH), AllowAllChannelGate, allAvailable, true, false, delayMillis = ChannelSelector.MAX_DELAY_MILLIS + 1
        )
        assertEquals(SkipReason.TOO_LATE, late.skipped[FAMILY_PUSH])
        val prompt = ChannelSelector.plan(setOf(FAMILY_PUSH), AllowAllChannelGate, allAvailable, true, false, delayMillis = 30_000L)
        assertEquals(listOf(FAMILY_PUSH), prompt.automatic)
    }

    @Test
    fun uncertainMiss_winsOverOtherReasons() {
        val p = ChannelSelector.plan(setOf(AUTO_SMS), AllowAllChannelGate, allAvailable, false, true, consentCurrent = false, ringMillis = 0L)
        assertEquals(SkipReason.UNCERTAIN_MISS, p.skipped[AUTO_SMS])
    }
}
