package com.dndbypass.urgentring.screening

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class WhatsAppCallLogicTest {

    // A WhatsApp incoming-call notification as posted with CallStyle (API 31+ or androidx compat).
    private val incomingCallStyle = CallNotificationFacts(
        packageName = "com.whatsapp",
        category = WhatsAppCallLogic.CATEGORY_CALL,
        template = "android.app.Notification\$CallStyle",
        callType = WhatsAppCallLogic.CALL_TYPE_INCOMING,
        hasFullScreenIntent = true,
        actionCount = 0,
        showsChronometer = false,
        isGroupSummary = false
    )

    // An older build's ringing notification: no call type, a full-screen intent and Decline + Answer.
    private val incomingLegacy = incomingCallStyle.copy(
        template = null,
        callType = null,
        actionCount = 2
    )

    // An outgoing ("Calling… / Ringing…") call: just "Hang up", no full-screen intent.
    private val outgoingLegacy = incomingLegacy.copy(hasFullScreenIntent = false, actionCount = 1)

    // --- classify: incoming vs. ongoing/outgoing vs. not a call ---

    @Test
    fun classify_callStyleIncoming_isIncoming() {
        assertEquals(WhatsAppCallKind.INCOMING, WhatsAppCallLogic.classify(incomingCallStyle))
    }

    @Test
    fun classify_whatsAppBusiness_isWatchedToo() {
        assertEquals(
            WhatsAppCallKind.INCOMING,
            WhatsAppCallLogic.classify(incomingCallStyle.copy(packageName = "com.whatsapp.w4b"))
        )
    }

    @Test
    fun classify_callStyleOngoing_isNeverIncoming() {
        val ongoing = incomingCallStyle.copy(callType = WhatsAppCallLogic.CALL_TYPE_ONGOING, hasFullScreenIntent = false)
        assertEquals(WhatsAppCallKind.ONGOING_OR_OUTGOING, WhatsAppCallLogic.classify(ongoing))
        // Even with a full-screen intent and buttons: the explicit call type wins.
        val ongoingWithFsi = incomingLegacy.copy(callType = WhatsAppCallLogic.CALL_TYPE_ONGOING)
        assertEquals(WhatsAppCallKind.ONGOING_OR_OUTGOING, WhatsAppCallLogic.classify(ongoingWithFsi))
    }

    @Test
    fun classify_callStyleScreening_isNotIncoming() {
        val screening = incomingCallStyle.copy(callType = WhatsAppCallLogic.CALL_TYPE_SCREENING)
        assertEquals(WhatsAppCallKind.ONGOING_OR_OUTGOING, WhatsAppCallLogic.classify(screening))
    }

    @Test
    fun classify_legacyRinging_isIncoming() {
        assertEquals(WhatsAppCallKind.INCOMING, WhatsAppCallLogic.classify(incomingLegacy))
        // An unknown (0) call type falls back to the same heuristic.
        assertEquals(
            WhatsAppCallKind.INCOMING,
            WhatsAppCallLogic.classify(incomingLegacy.copy(callType = WhatsAppCallLogic.CALL_TYPE_UNKNOWN))
        )
    }

    @Test
    fun classify_legacyOutgoing_isNeverIncoming() {
        assertEquals(WhatsAppCallKind.ONGOING_OR_OUTGOING, WhatsAppCallLogic.classify(outgoingLegacy))
        // Outgoing with two buttons (e.g. Speaker + Hang up) but no full-screen intent.
        assertEquals(
            WhatsAppCallKind.ONGOING_OR_OUTGOING,
            WhatsAppCallLogic.classify(outgoingLegacy.copy(actionCount = 2))
        )
    }

    @Test
    fun classify_legacyWithRunningTimer_isOngoing() {
        assertEquals(
            WhatsAppCallKind.ONGOING_OR_OUTGOING,
            WhatsAppCallLogic.classify(incomingLegacy.copy(showsChronometer = true))
        )
    }

    @Test
    fun classify_legacySingleButton_isNotIncoming() {
        assertEquals(
            WhatsAppCallKind.ONGOING_OR_OUTGOING,
            WhatsAppCallLogic.classify(incomingLegacy.copy(actionCount = 1))
        )
    }

    @Test
    fun classify_missedCallNotice_isNotACall() {
        val missed = incomingLegacy.copy(category = "missed_call", hasFullScreenIntent = false)
        assertEquals(WhatsAppCallKind.NOT_A_CALL, WhatsAppCallLogic.classify(missed))
        val message = incomingLegacy.copy(category = "msg")
        assertEquals(WhatsAppCallKind.NOT_A_CALL, WhatsAppCallLogic.classify(message))
    }

    @Test
    fun classify_groupSummaryWithoutCallType_isNotACall() {
        assertEquals(WhatsAppCallKind.NOT_A_CALL, WhatsAppCallLogic.classify(incomingLegacy.copy(isGroupSummary = true)))
    }

    @Test
    fun classify_ringingCallPostedAsItsOwnGroupSummary_isIncoming() {
        // Real WhatsApp (Redmi 9T, Android 12, Nov 2026): flags 0x2e2 include FLAG_GROUP_SUMMARY,
        // category=call, CallStyle callType=1, full-screen intent, Decline + Answer.
        val real = incomingCallStyle.copy(actionCount = 2, isGroupSummary = true)
        assertEquals(WhatsAppCallKind.INCOMING, WhatsAppCallLogic.classify(real))
        assertEquals(PostedAction.NEW_INCOMING_CALL, WhatsAppCallLogic.postedAction(real, wasRinging = false))
    }

    @Test
    fun classify_otherApps_areNeverCalls() {
        listOf("com.android.dialer", "org.telegram.messenger", "com.dndbypass.urgentring", "com.whatsappx").forEach {
            assertEquals(it, WhatsAppCallKind.NOT_A_CALL, WhatsAppCallLogic.classify(incomingCallStyle.copy(packageName = it)))
        }
    }

    @Test
    fun classify_callStyleTemplateWithoutCategory_isStillACall() {
        assertEquals(WhatsAppCallKind.INCOMING, WhatsAppCallLogic.classify(incomingCallStyle.copy(category = null)))
    }

    // --- postedAction: counting once, stopping on answer ---

    @Test
    fun postedAction_firstIncomingPost_isNewCall_updatesAreNot() {
        assertEquals(PostedAction.NEW_INCOMING_CALL, WhatsAppCallLogic.postedAction(incomingCallStyle, wasRinging = false))
        assertEquals(PostedAction.UPDATE_RINGING, WhatsAppCallLogic.postedAction(incomingCallStyle, wasRinging = true))
    }

    @Test
    fun postedAction_outgoingCall_neverCounts() {
        assertTrue(WhatsAppCallLogic.postedAction(outgoingLegacy, wasRinging = false) != PostedAction.NEW_INCOMING_CALL)
        val outgoingCallStyle = incomingCallStyle.copy(callType = WhatsAppCallLogic.CALL_TYPE_ONGOING, hasFullScreenIntent = false)
        assertEquals(PostedAction.STOP_ALL_WHATSAPP_ALERTS, WhatsAppCallLogic.postedAction(outgoingCallStyle, wasRinging = false))
    }

    @Test
    fun postedAction_answeredCall_stopsAlerts() {
        val answered = incomingCallStyle.copy(callType = WhatsAppCallLogic.CALL_TYPE_ONGOING, hasFullScreenIntent = false)
        assertEquals(PostedAction.STOP_ALL_WHATSAPP_ALERTS, WhatsAppCallLogic.postedAction(answered, wasRinging = true))
        val answeredLegacy = outgoingLegacy.copy(showsChronometer = true)
        assertEquals(PostedAction.STOP_ALL_WHATSAPP_ALERTS, WhatsAppCallLogic.postedAction(answeredLegacy, wasRinging = true))
    }

    @Test
    fun postedAction_ambiguousRepostOfRingingCall_keepsRinging() {
        // An older build re-posting the ringing call without its full-screen intent isn't proof
        // that it was answered: neither stop nor count.
        assertEquals(PostedAction.IGNORE, WhatsAppCallLogic.postedAction(outgoingLegacy, wasRinging = true))
    }

    @Test
    fun postedAction_ringingReplacedByMissedCall_stopsThatCall() {
        val missed = incomingLegacy.copy(category = "missed_call")
        assertEquals(PostedAction.STOP_THIS_CALL, WhatsAppCallLogic.postedAction(missed, wasRinging = true))
        assertEquals(PostedAction.IGNORE, WhatsAppCallLogic.postedAction(missed, wasRinging = false))
    }

    // --- caller identity ---

    @Test
    fun numberFromJid_personalIds() {
        assertEquals("+923001234567", WhatsAppCallLogic.numberFromJid("923001234567@s.whatsapp.net"))
        assertEquals("+14155550123", WhatsAppCallLogic.numberFromJid(" 14155550123@c.us "))
        assertEquals("+923001234567", WhatsAppCallLogic.numberFromJid("923001234567:12@s.whatsapp.net"))
    }

    @Test
    fun numberFromJid_rejectsGroupsAndJunk() {
        assertNull(WhatsAppCallLogic.numberFromJid("923001234567-1600000000@g.us"))
        assertNull(WhatsAppCallLogic.numberFromJid("Ali Khan"))
        assertNull(WhatsAppCallLogic.numberFromJid("12345@s.whatsapp.net"))
        assertNull(WhatsAppCallLogic.numberFromJid(null))
        assertNull(WhatsAppCallLogic.numberFromJid("content://com.android.contacts/contacts/lookup/abc/12"))
    }

    @Test
    fun looksLikePhoneNumber() {
        assertTrue(WhatsAppCallLogic.looksLikePhoneNumber("+92 300 1234567"))
        assertTrue(WhatsAppCallLogic.looksLikePhoneNumber("(415) 555-0123"))
        assertFalse(WhatsAppCallLogic.looksLikePhoneNumber("Ali Khan"))
        assertFalse(WhatsAppCallLogic.looksLikePhoneNumber("Mum 2"))
        assertFalse(WhatsAppCallLogic.looksLikePhoneNumber("12345"))
        assertFalse(WhatsAppCallLogic.looksLikePhoneNumber(null))
    }

    @Test
    fun cleanName_trimsCollapsesAndDropsPushNameMarker() {
        assertEquals("Ali Khan", WhatsAppCallLogic.cleanName("  Ali   Khan "))
        assertEquals("Ali", WhatsAppCallLogic.cleanName("~ Ali"))
        assertEquals("Ali", WhatsAppCallLogic.cleanName("~Ali"))
        assertNull(WhatsAppCallLogic.cleanName("  ~ "))
        assertNull(WhatsAppCallLogic.cleanName(null))
    }

    @Test
    fun pushName_neverResolvesThroughContactNameLookup() {
        assertTrue(WhatsAppCallLogic.isPushName("~Ali"))
        assertTrue(WhatsAppCallLogic.isPushName(" ∼ Ali"))
        assertFalse(WhatsAppCallLogic.isPushName("Ali"))
        assertFalse(WhatsAppCallLogic.isPushName(null))
        // "~Ali" is the caller's own profile name: no contact-name lookup, even with nothing else to go on.
        assertFalse(WhatsAppCallLogic.mayMatchContactByName("~Ali", foundExactCandidates = false))
        assertFalse(WhatsAppCallLogic.mayMatchContactByName("∼Mom", foundExactCandidates = false))
        // A phone-book name may be looked up, but only when nothing more exact resolved.
        assertTrue(WhatsAppCallLogic.mayMatchContactByName("Ali", foundExactCandidates = false))
        assertFalse(WhatsAppCallLogic.mayMatchContactByName("Ali", foundExactCandidates = true))
        assertFalse(WhatsAppCallLogic.mayMatchContactByName("  ~ ", foundExactCandidates = false))
    }

    @Test
    fun pushName_countKeyNeverSharesASavedContactsNameKey() {
        val push = WhatsAppCallLogic.countKey(null, "Mom", isPushName = true)
        val saved = WhatsAppCallLogic.countKey(null, "Mom")
        assertEquals("wa:p:Mom", push)
        assertEquals("wa:n:Mom", saved)
        assertEquals(LoggedCaller(true, "~Mom", false), WhatsAppCallLogic.describeLoggedKey(push!!, "__unknown__"))
        // A resolved number still wins over any name.
        assertEquals("wa:+923001234567", WhatsAppCallLogic.countKey("+923001234567", "Mom", isPushName = true))
    }

    @Test
    fun isUnambiguous_onlyOneContact() {
        assertTrue(WhatsAppCallLogic.isUnambiguous(listOf(7L, 7L, 7L)))
        assertFalse(WhatsAppCallLogic.isUnambiguous(listOf(7L, 9L)))
        assertFalse(WhatsAppCallLogic.isUnambiguous(emptyList()))
    }

    // --- rule matching ---

    @Test
    fun chooseRuleKey_exclusionWins() {
        val rules = mapOf(
            "+923001111111" to RuleFlags(enabled = true, neverOverride = false),
            "+923002222222" to RuleFlags(enabled = true, neverOverride = true)
        )
        assertEquals("+923002222222", WhatsAppCallLogic.chooseRuleKey(listOf("+923001111111", "+923002222222"), rules))
    }

    @Test
    fun chooseRuleKey_enabledRuleBeatsPreferredNumberWithoutRule() {
        val rules = mapOf("+923002222222" to RuleFlags(enabled = true, neverOverride = false))
        assertEquals("+923002222222", WhatsAppCallLogic.chooseRuleKey(listOf("+923001111111", "+923002222222"), rules))
    }

    @Test
    fun chooseRuleKey_disabledRulesAreIgnored() {
        val rules = mapOf(
            "+923002222222" to RuleFlags(enabled = false, neverOverride = true),
            "+923003333333" to RuleFlags(enabled = false, neverOverride = false)
        )
        // Falls back to the first (most exact) candidate, which only "All callers" can match.
        assertEquals(
            "+923001111111",
            WhatsAppCallLogic.chooseRuleKey(listOf("+923001111111", "+923002222222", "+923003333333"), rules)
        )
    }

    @Test
    fun chooseRuleKey_noCandidates_isNull() {
        assertNull(WhatsAppCallLogic.chooseRuleKey(emptyList(), emptyMap()))
    }

    @Test
    fun countKey_separateNamespaceFromSimNumbers() {
        assertEquals("wa:+923001234567", WhatsAppCallLogic.countKey("+923001234567", "Ali"))
        assertEquals("wa:n:Ali Khan", WhatsAppCallLogic.countKey(null, "Ali Khan"))
        assertNull(WhatsAppCallLogic.countKey(null, null))
        assertTrue(WhatsAppCallLogic.UNKNOWN_COUNT_KEY.startsWith(WhatsAppCallLogic.COUNT_KEY_PREFIX))
    }

    @Test
    fun describeLoggedKey_tagsWhatsAppAndKeepsSimAsIs() {
        val simUnknown = "__unknown__"
        assertEquals(LoggedCaller(false, "+923001234567", false), WhatsAppCallLogic.describeLoggedKey("+923001234567", simUnknown))
        assertEquals(LoggedCaller(false, null, true), WhatsAppCallLogic.describeLoggedKey(simUnknown, simUnknown))
        assertEquals(LoggedCaller(true, "+923001234567", false), WhatsAppCallLogic.describeLoggedKey("wa:+923001234567", simUnknown))
        assertEquals(LoggedCaller(true, "Ali Khan", false), WhatsAppCallLogic.describeLoggedKey("wa:n:Ali Khan", simUnknown))
        assertEquals(
            LoggedCaller(true, null, true),
            WhatsAppCallLogic.describeLoggedKey(WhatsAppCallLogic.UNKNOWN_COUNT_KEY, simUnknown)
        )
    }
}
