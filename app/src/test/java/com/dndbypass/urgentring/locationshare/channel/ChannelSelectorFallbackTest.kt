package com.dndbypass.urgentring.locationshare.channel

import com.dndbypass.urgentring.data.FamilyPeer
import com.dndbypass.urgentring.locationshare.channel.LocationChannelType.FAMILY_PUSH
import com.dndbypass.urgentring.locationshare.channel.LocationChannelType.TAP_TO_SEND
import com.dndbypass.urgentring.locationshare.channel.LocationChannelType.WHATSAPP_SERVER
import com.dndbypass.urgentring.locationshare.family.v2.FamilyMembers
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/** "If they don't have Urgent Ring, WhatsApp them from my number" (owner rule, app plan 4.4). */
class ChannelSelectorFallbackTest {
    private val notAppUser: (LocationChannelType) -> ChannelAvailability = {
        if (it == FAMILY_PUSH) ChannelAvailability.NeedsSetup(SetupReason.NOT_PAIRED) else ChannelAvailability.Available
    }
    private val keyChanged: (LocationChannelType) -> ChannelAvailability = {
        if (it == FAMILY_PUSH) ChannelAvailability.NeedsSetup(SetupReason.KEY_CHANGED) else ChannelAvailability.Available
    }
    private val appUser: (LocationChannelType) -> ChannelAvailability = { ChannelAvailability.Available }
    private val freeGate = ChannelGate { it == FAMILY_PUSH || it == TAP_TO_SEND }

    private fun plan(
        selected: Set<LocationChannelType>,
        availability: (LocationChannelType) -> ChannelAvailability = notAppUser,
        uncertain: Boolean = false,
        consent: Boolean = true,
        ring: Long = 30_000L,
        notice: Boolean = true,
        delay: Long = 0L,
        background: Boolean = true
    ) = ChannelSelector.plan(selected, AllowAllChannelGate, availability, background, uncertain, consent, ring, notice, delay)

    private fun fallback(
        selected: Set<LocationChannelType>,
        accepted: List<LocationChannelType> = emptyList(),
        setting: Boolean = true,
        knownNotUser: Boolean = true,
        gate: ChannelGate = AllowAllChannelGate,
        availability: (LocationChannelType) -> ChannelAvailability = notAppUser,
        uncertain: Boolean = false,
        consent: Boolean = true,
        ring: Long = 30_000L,
        notice: Boolean = true,
        delay: Long = 0L,
        background: Boolean = true
    ): DispatchPlan? {
        val p = ChannelSelector.plan(selected, gate, availability, background, uncertain, consent, ring, notice, delay)
        return ChannelSelector.fallbackPlan(
            p, selected, accepted, setting, knownNotUser, gate, availability, background, uncertain, consent, ring, notice, delay
        )
    }

    @Test
    fun knownNotAnAppUser_fallsBackToWhatsApp() {
        val result = fallback(setOf(FAMILY_PUSH))
        assertEquals(listOf(WHATSAPP_SERVER), result?.automatic)
        assertEquals(false, result?.tapToSendSelected)
        assertEquals(emptyMap<LocationChannelType, SkipReason>(), result?.skipped)
    }

    @Test
    fun notKnownToBeANonUser_noFallback() {
        // Not looked up, this phone isn't verified, a former app user (maybe a block), ...
        assertNull(fallback(setOf(FAMILY_PUSH), knownNotUser = false))
    }

    @Test
    fun appUserWhoseInAppSendFailed_noFallback_transientOrRateLimited() {
        // Tried (relay 429, ntfy down, network, QR push failed) and not accepted: tap-to-send, never WhatsApp.
        assertNull(fallback(setOf(FAMILY_PUSH), availability = appUser))
        assertNull(fallback(setOf(FAMILY_PUSH), availability = appUser, knownNotUser = false))
        val p = plan(setOf(FAMILY_PUSH), availability = appUser)
        assertTrue(ChannelSelector.shouldPostPrompt(p, anyAutomaticAccepted = false))
    }

    @Test
    fun unconfirmedKeyChange_skippedAsKeyChanged_andNeverFallsBack() {
        val p = plan(setOf(FAMILY_PUSH), availability = keyChanged)
        assertEquals(SkipReason.KEY_CHANGED, p.skipped[FAMILY_PUSH])
        assertNull(fallback(setOf(FAMILY_PUSH), availability = keyChanged))
    }

    @Test
    fun appChannelAccepted_noFallback() {
        assertNull(fallback(setOf(FAMILY_PUSH), accepted = listOf(FAMILY_PUSH), availability = appUser))
    }

    @Test
    fun whatsAppAlreadySelected_noFallback_itRunsAnyway() {
        assertNull(fallback(setOf(FAMILY_PUSH, WHATSAPP_SERVER)))
    }

    @Test
    fun settingOff_noFallback() {
        assertNull(fallback(setOf(FAMILY_PUSH), setting = false))
    }

    @Test
    fun appChannelNotChosen_noFallback() {
        assertNull(fallback(setOf(TAP_TO_SEND)))
    }

    @Test
    fun freePlan_noWhatsApp_soTheTapPromptIsUsed() {
        assertNull(fallback(setOf(FAMILY_PUSH), gate = freeGate))
    }

    @Test
    fun whatsAppNotUsable_noFallback() {
        val noWhatsApp: (LocationChannelType) -> ChannelAvailability = {
            if (it == FAMILY_PUSH || it == WHATSAPP_SERVER) ChannelAvailability.NeedsSetup(SetupReason.NUMBER_FORMAT) else ChannelAvailability.Available
        }
        assertNull(fallback(setOf(FAMILY_PUSH), availability = noWhatsApp))
    }

    @Test
    fun neverOnUncertainShortRingNoticeOffOutdatedConsentTooLateOrNoBackgroundLocation() {
        assertNull(fallback(setOf(FAMILY_PUSH), uncertain = true))
        assertNull(fallback(setOf(FAMILY_PUSH), ring = ChannelSelector.MIN_RING_MILLIS - 1))
        assertNull(fallback(setOf(FAMILY_PUSH), notice = false))
        assertNull(fallback(setOf(FAMILY_PUSH), consent = false))
        assertNull(fallback(setOf(FAMILY_PUSH), delay = ChannelSelector.MAX_DELAY_MILLIS + 1))
        assertNull(fallback(setOf(FAMILY_PUSH), background = false))
        // Same with an app user whose channel was skipped for those reasons (not "not ready").
        assertNull(fallback(setOf(FAMILY_PUSH), availability = appUser, ring = 1_000L))
    }

    @Test
    fun wantsAppFallback_onlyForKnownNonUsersSkippedAsNotReady() {
        val skippedShort = plan(setOf(FAMILY_PUSH), availability = appUser, ring = 1_000L)
        assertFalse(ChannelSelector.wantsAppFallback(skippedShort, setOf(FAMILY_PUSH), emptyList(), true, true))
        val notReady = plan(setOf(FAMILY_PUSH))
        assertTrue(ChannelSelector.wantsAppFallback(notReady, setOf(FAMILY_PUSH), emptyList(), true, true))
        assertFalse(ChannelSelector.wantsAppFallback(notReady, setOf(FAMILY_PUSH), emptyList(), true, false))
        val tried = plan(setOf(FAMILY_PUSH), availability = appUser)
        assertFalse(ChannelSelector.wantsAppFallback(tried, setOf(FAMILY_PUSH), emptyList(), true, true))
    }

    // --- Who counts as "known not to use Urgent Ring" ---

    private val lookedUpNotFound = FamilyPeer.unknown("+447700900123").copy(lastLookupMillis = 1_000L)

    @Test
    fun knownNotAppUser_onlyAfterALookupThatFoundNothing_forANeverPinnedNumber() {
        assertTrue(FamilyMembers.knownNotAppUser(qrPaired = false, verified = true, peer = lookedUpNotFound))
        // Never looked up, or this phone can't look anyone up.
        assertFalse(FamilyMembers.knownNotAppUser(false, true, null))
        assertFalse(FamilyMembers.knownNotAppUser(false, true, FamilyPeer.unknown("+447700900123")))
        assertFalse(FamilyMembers.knownNotAppUser(false, false, lookedUpNotFound))
        // QR paired: they have the app.
        assertFalse(FamilyMembers.knownNotAppUser(true, true, lookedUpNotFound))
        // A former app user who is now "not found" (blocked you, removed their number, ...): never WhatsApp.
        assertFalse(FamilyMembers.knownNotAppUser(false, true, lookedUpNotFound.copy(pinnedMillis = 500L)))
        // A current app user.
        val appUserPeer = lookedUpNotFound.copy(status = FamilyPeer.STATUS_APP_USER, publicKeyB64 = "k", keyId = "id", pinnedMillis = 500L)
        assertFalse(FamilyMembers.knownNotAppUser(false, true, appUserPeer))
        assertTrue(FamilyMembers.keyChangeUnconfirmed(appUserPeer.copy(keyChangedMillis = 900L)))
        assertFalse(FamilyMembers.keyChangeUnconfirmed(appUserPeer))
    }
}
