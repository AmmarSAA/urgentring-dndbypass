package com.dndbypass.urgentring.billing

import com.dndbypass.urgentring.backend.ApiError
import com.dndbypass.urgentring.backend.ApiErrorKind
import com.dndbypass.urgentring.backend.MeResponse
import com.dndbypass.urgentring.backend.OwnNumber
import com.dndbypass.urgentring.backend.TelegramChat
import com.dndbypass.urgentring.backend.TelegramInfo
import com.dndbypass.urgentring.backend.Tier
import com.dndbypass.urgentring.backend.WhatsAppInfo
import com.dndbypass.urgentring.backend.WhatsAppLinkState
import com.dndbypass.urgentring.locationshare.channel.ChannelAvailability
import com.dndbypass.urgentring.locationshare.channel.ChannelSelector
import com.dndbypass.urgentring.locationshare.channel.LocationChannelType
import com.dndbypass.urgentring.locationshare.channel.SkipReason
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class PlansTest {

    @Test
    fun freeTier_onlyFamilyPushAndTapToSend() {
        val gate = TierChannelGate { Tier.FREE }
        assertTrue(gate.isAllowed(LocationChannelType.FAMILY_PUSH))
        assertTrue(gate.isAllowed(LocationChannelType.TAP_TO_SEND))
        assertFalse(gate.isAllowed(LocationChannelType.AUTO_SMS))
        assertFalse(gate.isAllowed(LocationChannelType.WHATSAPP_SERVER))
        assertFalse(gate.isAllowed(LocationChannelType.TELEGRAM_SERVER))
    }

    @Test
    fun basicAndPro_allowEveryChannel() {
        for (tier in listOf(Tier.BASIC, Tier.PRO)) {
            val gate = TierChannelGate { tier }
            LocationChannelType.entries.forEach { assertTrue("$tier $it", gate.isAllowed(it)) }
        }
    }

    @Test
    fun gateFollowsTierChanges() {
        var tier = Tier.FREE
        val gate = TierChannelGate { tier }
        assertFalse(gate.isAllowed(LocationChannelType.WHATSAPP_SERVER))
        tier = Tier.BASIC
        assertTrue(gate.isAllowed(LocationChannelType.WHATSAPP_SERVER))
    }

    @Test
    fun selectorSkipsChannelsOutsideThePlan() {
        val plan = ChannelSelector.plan(
            selected = setOf(LocationChannelType.FAMILY_PUSH, LocationChannelType.WHATSAPP_SERVER, LocationChannelType.TAP_TO_SEND),
            gate = TierChannelGate { Tier.FREE },
            availability = { ChannelAvailability.Available },
            hasBackgroundLocation = true,
            uncertainMiss = false
        )
        assertEquals(listOf(LocationChannelType.FAMILY_PUSH), plan.automatic)
        assertEquals(SkipReason.NOT_IN_PLAN, plan.skipped[LocationChannelType.WHATSAPP_SERVER])
    }

    @Test
    fun proOnlyFeatures() {
        assertFalse(PlanCatalog.includes(Tier.BASIC, PlanFeature.WHATSAPP_OWN_NUMBER))
        assertFalse(PlanCatalog.includes(Tier.BASIC, PlanFeature.WHATSAPP_OFFICIAL))
        assertTrue(PlanCatalog.includes(Tier.PRO, PlanFeature.WHATSAPP_OWN_NUMBER))
        assertTrue(PlanCatalog.includes(Tier.PRO, PlanFeature.PRIORITY))
        assertTrue(PlanCatalog.includes(Tier.BASIC, PlanFeature.TELEGRAM))
        assertTrue(PlanCatalog.featuresOf(Tier.FREE).all { it.minimumTier == Tier.FREE })
        assertEquals(PlanFeature.entries.size, PlanCatalog.featuresOf(Tier.PRO).size)
    }

    @Test
    fun productIdsMapToTiers() {
        assertEquals(Tier.BASIC, PlanCatalog.tierForProduct("urgentring_basic_monthly"))
        assertEquals(Tier.PRO, PlanCatalog.tierForProduct("urgentring_pro_monthly"))
        assertEquals(Tier.FREE, PlanCatalog.tierForProduct("something_else"))
        assertNull(PlanCatalog.productFor(Tier.FREE))
        assertEquals("urgentring_pro_monthly", PlanCatalog.productFor(Tier.PRO))
    }

    @Test
    fun billingPeriods() {
        assertEquals(BillingPeriod(1, BillingPeriod.PeriodUnit.MONTH), BillingPeriod.parse("P1M"))
        assertEquals(BillingPeriod(3, BillingPeriod.PeriodUnit.MONTH), BillingPeriod.parse("P3M"))
        assertEquals(BillingPeriod(1, BillingPeriod.PeriodUnit.YEAR), BillingPeriod.parse("P1Y"))
        assertEquals(BillingPeriod(1, BillingPeriod.PeriodUnit.WEEK), BillingPeriod.parse("P1W"))
        assertNull(BillingPeriod.parse("P1Y2M"))
        assertNull(BillingPeriod.parse("monthly"))
        assertNull(BillingPeriod.parse(null))
    }

    @Test
    fun offerPicking_usesBasePlanRecurringPrice() {
        val trial = OfferCandidate(
            "trial", "trialToken",
            listOf(PricingPhaseInfo("Free", "P1W", 0, 2), PricingPhaseInfo("$0.99", "P1M", 990_000, 1))
        )
        val base = OfferCandidate(null, "baseToken", listOf(PricingPhaseInfo("$0.99", "P1M", 990_000, 1)))
        val offer = PlanOffers.pick("urgentring_basic_monthly", listOf(trial, base))!!
        assertEquals("baseToken", offer.offerToken)
        assertEquals("$0.99", offer.formattedPrice)
        assertEquals("P1M", offer.billingPeriod)
        assertEquals(Tier.BASIC, offer.tier)
        assertNull(PlanOffers.pick("urgentring_basic_monthly", listOf(trial)))
    }

    @Test
    fun effectiveTier_expiresLocally_andDebugOverrideWins() {
        val now = 1_000_000L
        val pro = MembershipState(serverTier = Tier.PRO, expiresAtMillis = now + 1)
        assertEquals(Tier.PRO, MembershipLogic.effectiveTier(pro, now))
        assertEquals(Tier.FREE, MembershipLogic.effectiveTier(pro.copy(expiresAtMillis = now), now))
        assertEquals(Tier.BASIC, MembershipLogic.effectiveTier(pro.copy(expiresAtMillis = null, serverTier = Tier.BASIC), now))
        assertEquals(Tier.FREE, MembershipLogic.effectiveTier(MembershipState(), now))
        assertEquals(Tier.PRO, MembershipLogic.effectiveTier(MembershipState(debugOverride = Tier.PRO), now))
    }

    @Test
    fun staleness() {
        val now = 100 * 60 * 60_000L
        val fresh = MembershipState(lastRefreshMillis = now - 60_000)
        assertFalse(MembershipLogic.isStale(fresh, now))
        assertTrue(MembershipLogic.isStale(fresh.copy(lastRefreshMillis = now - MembershipLogic.STALE_AFTER_MILLIS - 1), now))
        assertTrue(MembershipLogic.isStale(fresh.copy(serverTier = Tier.BASIC, expiresAtMillis = now - 1), now))
        assertTrue(MembershipLogic.isStale(MembershipState(lastRefreshMillis = now + 60_000), now)) // clock went back
    }

    @Test
    fun stateFromMe() {
        val me = MeResponse(
            deviceId = "d",
            tier = Tier.PRO,
            tierExpiresAtMillis = 5L,
            productId = "urgentring_pro_monthly",
            subscriptionState = "SUBSCRIPTION_STATE_ACTIVE",
            whatsApp = WhatsAppInfo(true, listOf("own", "pool"), OwnNumber(WhatsAppLinkState.OPEN, "+44•••321")),
            telegram = TelegramInfo(true, true, listOf(TelegramChat("1", "private"), TelegramChat("2", "group"))),
            limits = null
        )
        val state = MembershipLogic.fromMe(MembershipState(debugOverride = Tier.BASIC), me, now = 9L)
        assertEquals(Tier.PRO, state.serverTier)
        assertEquals(2, state.telegramChatCount)
        assertEquals(WhatsAppLinkState.OPEN, state.whatsAppOwnStatus)
        assertEquals(9L, state.lastRefreshMillis)
        assertEquals(Tier.BASIC, state.debugOverride)
    }

    @Test
    fun noticesForApiErrors() {
        val inUse = MembershipNotice.forApiError(ApiError(ApiErrorKind.PURCHASE_IN_USE, 409, retryAfterSec = 300))
        assertEquals(MembershipNotice.Kind.PURCHASE_IN_USE, inUse.kind)
        assertEquals(300, inUse.retryAfterSec)
        assertEquals(MembershipNotice.Kind.PURCHASE_ELSEWHERE, MembershipNotice.forApiError(ApiError(ApiErrorKind.PURCHASE_MISMATCH)).kind)
        assertEquals(MembershipNotice.Kind.NETWORK, MembershipNotice.forApiError(ApiError.network()).kind)
        assertEquals(MembershipNotice.Kind.NOT_CONFIGURED, MembershipNotice.forApiError(ApiError(ApiErrorKind.NOT_CONFIGURED)).kind)
        assertEquals(MembershipNotice.Kind.SERVER_ERROR, MembershipNotice.forApiError(ApiError(ApiErrorKind.UPSTREAM)).kind)
        val tier = MembershipNotice.forApiError(ApiError(ApiErrorKind.TIER_REQUIRED, requiredTier = Tier.PRO))
        assertEquals(Tier.PRO, tier.requiredTier)
    }

    @Test
    fun noticesForBillingCodes() {
        assertNull(MembershipNotice.forBillingResponse(0))
        assertNull(MembershipNotice.forBillingResponse(1))
        assertEquals(MembershipNotice.Kind.BILLING_UNAVAILABLE, MembershipNotice.forBillingResponse(3)?.kind)
        assertEquals(MembershipNotice.Kind.NETWORK, MembershipNotice.forBillingResponse(12)?.kind)
        assertEquals(MembershipNotice.Kind.ALREADY_OWNED, MembershipNotice.forBillingResponse(7)?.kind)
        assertEquals(MembershipNotice.Kind.GENERIC, MembershipNotice.forBillingResponse(5)?.kind)
    }

    @Test
    fun manageUrl() {
        assertEquals(
            "https://play.google.com/store/account/subscriptions?sku=urgentring_pro_monthly&package=com.x",
            PlanCatalog.manageSubscriptionsUrl("com.x", "urgentring_pro_monthly")
        )
        assertEquals("https://play.google.com/store/account/subscriptions", PlanCatalog.manageSubscriptionsUrl("com.x", null))
    }
}
