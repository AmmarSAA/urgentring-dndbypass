package com.dndbypass.urgentring.screening

import com.dndbypass.urgentring.data.VoipCallerHints
import com.dndbypass.urgentring.locationshare.channel.AllowAllChannelGate
import com.dndbypass.urgentring.locationshare.channel.ChannelAvailability
import com.dndbypass.urgentring.locationshare.channel.ChannelGate
import com.dndbypass.urgentring.locationshare.channel.ChannelSelector
import com.dndbypass.urgentring.locationshare.channel.LocationChannelType
import com.dndbypass.urgentring.locationshare.channel.SkipReason
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class WhatsAppMissedCallLogicTest {

    private val hints = VoipCallerHints(title = "Mom", personUris = emptyList(), personKeys = emptyList(), shortcutId = null)

    private fun call(
        startedElapsed: Long = 10_000L,
        userInCallAtStart: Boolean = false,
        interacted: Boolean = false,
        inProgressSeen: Boolean = false
    ) = TrackedCall(startedElapsed, 1_700_000_000_000L, hints, userInCallAtStart, interacted, inProgressSeen)

    private fun verdict(
        call: TrackedCall = call(),
        cause: EndCause = EndCause.REMOVED,
        endedElapsed: Long = 30_000L,
        inProgressInGrace: Boolean = false,
        inCommunication: Boolean = false,
        missedNotice: Boolean = true
    ) = WhatsAppMissedCallLogic.verdict(call, cause, endedElapsed, inProgressInGrace, inCommunication, missedNotice)

    // --- Missed-call state machine ---

    @Test
    fun removedWithoutAMissedCallNotice_isUncertain_answeredOnALinkedDeviceLooksLikeThis() {
        val v = verdict(missedNotice = false) as MissVerdict.Missed
        assertEquals(MissKind.UNCERTAIN_NO_MISS_NOTICE, v.kind)
        assertTrue(v.kind.uncertain)
        val plan = ChannelSelector.plan(
            selected = setOf(LocationChannelType.FAMILY_PUSH),
            gate = allowAll,
            availability = { ChannelAvailability.Available },
            hasBackgroundLocation = true,
            uncertainMiss = v.kind.uncertain,
            ringMillis = v.ringMillis
        )
        assertTrue(plan.automatic.isEmpty())
        assertEquals(SkipReason.UNCERTAIN_MISS, plan.skipped[LocationChannelType.FAMILY_PUSH])
    }

    @Test
    fun missedCallNotice_structuralCheck() {
        assertTrue(WhatsAppMissedCallLogic.isMissedCallNotice("missed_call", "anything"))
        assertTrue(WhatsAppMissedCallLogic.isMissedCallNotice(null, "Missed_Calls"))
        assertFalse(WhatsAppMissedCallLogic.isMissedCallNotice("msg", "individual_chat_defaults_3"))
        assertFalse(WhatsAppMissedCallLogic.isMissedCallNotice(null, null))
    }

    @Test
    fun missedNoticeFor_sameCallerAndTimeWindowOnly() {
        val c = call().copy(hints = hints.copy(shortcutId = "923001234567@s.whatsapp.net"))
        val ended = 30_000L
        val until = ended + WhatsAppMissedCallLogic.MISS_NOTICE_WAIT_MS
        fun n(at: Long, shortcut: String? = "923001234567@s.whatsapp.net", title: String? = "Mom") = MissedCallNotice(at, shortcut, title)
        assertTrue(WhatsAppMissedCallLogic.missedNoticeFor(c, listOf(n(ended + 500)), ended, until))
        assertTrue(WhatsAppMissedCallLogic.missedNoticeFor(c, listOf(n(ended - 1_000)), ended, until))
        // Another caller's notice, or one far outside the window, doesn't count.
        assertFalse(WhatsAppMissedCallLogic.missedNoticeFor(c, listOf(n(ended + 500, shortcut = "447700900123@s.whatsapp.net")), ended, until))
        assertFalse(WhatsAppMissedCallLogic.missedNoticeFor(c, listOf(n(ended - 10_000)), ended, until))
        assertFalse(WhatsAppMissedCallLogic.missedNoticeFor(c, listOf(n(until + 1)), ended, until))
        // No shortcut on either side: matched by the cleaned title; a summary with no title doesn't count.
        val noShortcut = call()
        assertTrue(WhatsAppMissedCallLogic.missedNoticeFor(noShortcut, listOf(n(ended, shortcut = null, title = " Mom ")), ended, until))
        assertFalse(WhatsAppMissedCallLogic.missedNoticeFor(noShortcut, listOf(n(ended, shortcut = null, title = null)), ended, until))
        assertFalse(WhatsAppMissedCallLogic.missedNoticeFor(noShortcut, emptyList(), ended, until))
    }

    @Test
    fun rangOut_removedWithNoCallInProgress_isMissedWithRingTime() {
        assertEquals(MissVerdict.Missed(MissKind.MISSED, 20_000L), verdict())
    }

    @Test
    fun replacedByNonCall_sameAsRemoved() {
        assertEquals(MissVerdict.Missed(MissKind.MISSED, 20_000L), verdict(cause = EndCause.REPLACED_BY_NON_CALL))
    }

    @Test
    fun shortRing_isStillReportedAsMissed_soTheSelectorCanLogShortRing() {
        val v = verdict(endedElapsed = 14_000L) as MissVerdict.Missed
        assertEquals(4_000L, v.ringMillis)
        val plan = ChannelSelector.plan(
            selected = setOf(LocationChannelType.FAMILY_PUSH),
            gate = allowAll,
            availability = { ChannelAvailability.Available },
            hasBackgroundLocation = true,
            uncertainMiss = false,
            ringMillis = v.ringMillis
        )
        assertTrue(plan.automatic.isEmpty())
        assertEquals(SkipReason.SHORT_RING, plan.skipped[LocationChannelType.FAMILY_PUSH])
    }

    @Test
    fun ringOfExactlyTheMinimum_isAllowedBySelector() {
        val v = verdict(endedElapsed = 10_000L + ChannelSelector.MIN_RING_MILLIS) as MissVerdict.Missed
        val plan = ChannelSelector.plan(
            selected = setOf(LocationChannelType.FAMILY_PUSH),
            gate = allowAll,
            availability = { ChannelAvailability.Available },
            hasBackgroundLocation = true,
            uncertainMiss = v.kind == MissKind.UNCERTAIN_WAITING_CALL,
            ringMillis = v.ringMillis
        )
        assertEquals(listOf(LocationChannelType.FAMILY_PUSH), plan.automatic)
    }

    @Test
    fun answered_inProgressCause_isNotMissed() {
        assertTrue(verdict(cause = EndCause.IN_PROGRESS) is MissVerdict.NotMissed)
    }

    @Test
    fun answered_inProgressSeenOnAnotherKeyWhileRinging_isNotMissed() {
        // markAllInProgress flags every tracked call, whatever its key.
        assertTrue(verdict(call = call(inProgressSeen = true)) is MissVerdict.NotMissed)
    }

    @Test
    fun answered_inProgressPostedDuringGrace_isNotMissed() {
        assertTrue(verdict(inProgressInGrace = true) is MissVerdict.NotMissed)
    }

    @Test
    fun answered_voipAudioActiveAtGraceEnd_isNotMissed() {
        assertTrue(verdict(inCommunication = true) is MissVerdict.NotMissed)
    }

    @Test
    fun declinedOrAnsweredOnUrgentRingScreen_isNotMissed() {
        assertTrue(verdict(call = call(interacted = true)) is MissVerdict.NotMissed)
        assertTrue(verdict(cause = EndCause.INTERACTED) is MissVerdict.NotMissed)
    }

    @Test
    fun listenerGap_isNotMissed() {
        assertTrue(verdict(cause = EndCause.LISTENER_GAP) is MissVerdict.NotMissed)
    }

    @Test
    fun alreadyInACallAtStart_isUncertain_andNeverSendsAutomatically() {
        val v = verdict(call = call(userInCallAtStart = true)) as MissVerdict.Missed
        assertEquals(MissKind.UNCERTAIN_WAITING_CALL, v.kind)
        val plan = ChannelSelector.plan(
            selected = setOf(LocationChannelType.FAMILY_PUSH),
            gate = allowAll,
            availability = { ChannelAvailability.Available },
            hasBackgroundLocation = true,
            uncertainMiss = true,
            ringMillis = v.ringMillis
        )
        assertEquals(SkipReason.UNCERTAIN_MISS, plan.skipped[LocationChannelType.FAMILY_PUSH])
    }

    @Test
    fun clockGoingBackwards_givesZeroRingTime() {
        assertEquals(MissVerdict.Missed(MissKind.MISSED, 0L), verdict(endedElapsed = 5_000L))
    }

    @Test
    fun inProgressSeenAround_window() {
        val ended = 50_000L
        val graceEnd = ended + WhatsAppMissedCallLogic.GRACE_MS
        assertFalse(WhatsAppMissedCallLogic.inProgressSeenAround(null, ended, graceEnd))
        assertTrue(WhatsAppMissedCallLogic.inProgressSeenAround(ended + 1_000L, ended, graceEnd))
        assertTrue(WhatsAppMissedCallLogic.inProgressSeenAround(ended - WhatsAppMissedCallLogic.IN_PROGRESS_LOOKBACK_MS, ended, graceEnd))
        assertFalse(WhatsAppMissedCallLogic.inProgressSeenAround(ended - 5_000L, ended, graceEnd)) // an earlier, unrelated call
        assertFalse(WhatsAppMissedCallLogic.inProgressSeenAround(graceEnd + 1, ended, graceEnd))
    }

    // --- Matching the caller to a family number ---

    private val family = setOf("+923001234567", "+923007654321")

    private fun candidates(
        exact: List<String> = emptyList(),
        byName: List<String> = emptyList(),
        unambiguous: Boolean = true,
        pushName: Boolean = false
    ) = VoipCandidates(exact, byName, unambiguous, pushName)

    @Test
    fun exactNumberFromJid_inFamily_isPicked() {
        assertEquals("+923001234567", WhatsAppMissedCallLogic.pickFamilyNumber(candidates(exact = listOf("+923001234567")), family).number)
    }

    @Test
    fun pushNameWithoutNumber_isIgnored_evenIfNameNumbersWereGiven() {
        val pick = WhatsAppMissedCallLogic.pickFamilyNumber(
            candidates(byName = listOf("+923001234567"), pushName = true),
            family
        )
        assertNull(pick.number)
    }

    @Test
    fun pushNameWithJidInFamily_usesTheJidNumber() {
        val pick = WhatsAppMissedCallLogic.pickFamilyNumber(
            candidates(exact = listOf("+923007654321"), pushName = true),
            family
        )
        assertEquals("+923007654321", pick.number)
    }

    @Test
    fun unambiguousContactName_isPicked() {
        assertEquals(
            "+923001234567",
            WhatsAppMissedCallLogic.pickFamilyNumber(candidates(byName = listOf("+923001234567", "+924211111111")), family).number
        )
    }

    @Test
    fun ambiguousContactName_isIgnored() {
        assertNull(WhatsAppMissedCallLogic.pickFamilyNumber(candidates(byName = listOf("+923001234567"), unambiguous = false), family).number)
    }

    @Test
    fun twoDifferentFamilyNumbers_isIgnored() {
        assertNull(
            WhatsAppMissedCallLogic.pickFamilyNumber(candidates(exact = listOf("+923001234567", "+923007654321")), family).number
        )
    }

    @Test
    fun sameFamilyNumberTwice_isPicked() {
        assertEquals(
            "+923001234567",
            WhatsAppMissedCallLogic.pickFamilyNumber(candidates(exact = listOf("+923001234567", "+923001234567")), family).number
        )
    }

    @Test
    fun nonFamilyNumber_isIgnored() {
        assertNull(WhatsAppMissedCallLogic.pickFamilyNumber(candidates(exact = listOf("+924299999999")), family).number)
    }

    @Test
    fun noFamilyAtAll_isIgnored() {
        assertNull(WhatsAppMissedCallLogic.pickFamilyNumber(candidates(exact = listOf("+923001234567")), emptySet()).number)
    }

    @Test
    fun noNumberAtAll_isIgnored_andReasonHasNoDigits() {
        val pick = WhatsAppMissedCallLogic.pickFamilyNumber(candidates(), family)
        assertNull(pick.number)
        assertFalse(pick.reason.any { it.isDigit() })
    }

    @Test
    fun callKeys_areTaggedAsWhatsApp() {
        val key = WhatsAppMissedCallLogic.callKey("+923001234567", 1234L)
        assertEquals("wa:+923001234567@1234", key)
        assertTrue(WhatsAppMissedCallLogic.isWhatsAppCallKey(key))
        assertFalse(WhatsAppMissedCallLogic.isWhatsAppCallKey("+923001234567@1234"))
    }

    private val allowAll: ChannelGate = AllowAllChannelGate
}
