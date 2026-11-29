package com.dndbypass.urgentring.billing

import com.dndbypass.urgentring.backend.ApiJson
import com.dndbypass.urgentring.backend.FeaturesResponse
import com.dndbypass.urgentring.backend.MeResponse
import com.dndbypass.urgentring.backend.Promo
import com.dndbypass.urgentring.backend.ServerFeatures
import com.dndbypass.urgentring.backend.TelegramInfo
import com.dndbypass.urgentring.backend.Tier
import com.dndbypass.urgentring.backend.WhatsAppInfo
import com.dndbypass.urgentring.locationshare.channel.LocationChannelType
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/** The server's launch promotion ("free during testing"): parsing, effective tier, caching, Plans card modes. */
class PromoTest {

    private val meBase = """"deviceId":"d","tier":"free","channels":{"whatsapp":{"available":false,"routes":[]}}"""
    private val until = "2027-01-31T00:00:00.000Z"
    private val untilMillis = ApiJson.parseInstant(until)!!

    // ---- Parsing ------------------------------------------------------------------------------

    @Test
    fun me_withPromo_parsesTierAndUntil() {
        val me = ApiJson.parseMe("""{$meBase,"promo":{"tier":"basic","until":"$until"}}""")
        assertEquals(Promo(Tier.BASIC, untilMillis), me.promo)
    }

    @Test
    fun me_withOpenEndedPromo() {
        assertEquals(Promo(Tier.BASIC, null), ApiJson.parseMe("""{$meBase,"promo":{"tier":"basic","until":null}}""").promo)
        assertEquals(Promo(Tier.BASIC, null), ApiJson.parseMe("""{$meBase,"promo":{"tier":"basic"}}""").promo)
    }

    @Test
    fun me_withoutPromo_orOddPromo_isNoPromo() {
        assertNull(ApiJson.parseMe("{$meBase}").promo)
        assertNull(ApiJson.parseMe("""{$meBase,"promo":null}""").promo)
        assertNull(ApiJson.parseMe("""{$meBase,"promo":"basic"}""").promo)
        assertNull(ApiJson.parseMe("""{$meBase,"promo":{}}""").promo)
        assertNull(ApiJson.parseMe("""{$meBase,"promo":{"tier":"free"}}""").promo)
        assertNull(ApiJson.parseMe("""{$meBase,"promo":{"tier":"platinum"}}""").promo)
        // An end date that is there but can't be read never unlocks anything.
        assertNull(ApiJson.parseMe("""{$meBase,"promo":{"tier":"basic","until":"next month"}}""").promo)
        assertNull(ApiJson.parseMe("""{$meBase,"promo":{"tier":"basic","until":true}}""").promo)
    }

    @Test
    fun promo_untilAsEpochMillis() {
        assertEquals(Promo(Tier.PRO, 1_800_000_000_000L), ApiJson.parsePromo(org.json.JSONObject("""{"tier":"pro","until":1800000000000}""")))
    }

    @Test
    fun featuresEndpoint_withAndWithoutPromo() {
        val with = ApiJson.parseFeaturesResponse(
            """{"features":{"waPool":true,"waOwnLink":false,"waCloud":false,"telegram":true},"promo":{"tier":"basic","until":"$until"}}"""
        )
        assertEquals(ServerFeatures(waPool = true, waOwnLink = false, waCloud = false, telegram = true), with.features)
        assertEquals(Promo(Tier.BASIC, untilMillis), with.promo)

        val without = ApiJson.parseFeaturesResponse("""{"features":{"waPool":true}}""")
        assertNull(without.promo)
        assertEquals(FeaturesResponse(ServerFeatures.ALL_ON, null), ApiJson.parseFeaturesResponse("{}"))
    }

    // ---- Effective tier -----------------------------------------------------------------------

    @Test
    fun promo_raisesFreeToBasic_untilItEnds() {
        val state = MembershipState(promoTier = Tier.BASIC, promoUntilMillis = 1_000L)
        assertEquals(Tier.BASIC, MembershipLogic.effectiveTier(state, 999L))
        assertTrue(MembershipLogic.promoActive(state, 999L))
        assertEquals(Tier.FREE, MembershipLogic.effectiveTier(state, 1_000L))
        assertFalse(MembershipLogic.promoActive(state, 1_000L))
        // Open-ended.
        assertEquals(Tier.BASIC, MembershipLogic.effectiveTier(state.copy(promoUntilMillis = null), Long.MAX_VALUE))
    }

    @Test
    fun promo_neverLowersAPaidPlan() {
        val pro = MembershipState(serverTier = Tier.PRO, expiresAtMillis = 10_000L, promoTier = Tier.BASIC)
        assertEquals(Tier.PRO, MembershipLogic.effectiveTier(pro, 5L))
        // The paid plan ran out: the promotion still gives Basic.
        assertEquals(Tier.BASIC, MembershipLogic.effectiveTier(pro, 10_000L))
        assertEquals(Tier.FREE, MembershipLogic.paidTier(pro, 10_000L))
    }

    @Test
    fun debugOverride_stillWins() {
        val state = MembershipState(promoTier = Tier.BASIC, debugOverride = Tier.FREE)
        assertEquals(Tier.FREE, MembershipLogic.effectiveTier(state, 1L))
    }

    @Test
    fun promo_unlocksBasicChannels_butNotPro() {
        val tier = MembershipLogic.effectiveTier(MembershipState(promoTier = Tier.BASIC), 1L)
        assertTrue(PlanCatalog.allows(tier, LocationChannelType.WHATSAPP_SERVER))
        assertTrue(PlanCatalog.allows(tier, LocationChannelType.TELEGRAM_SERVER))
        assertFalse(tier.includes(Tier.PRO))
        assertFalse(PlanCatalog.allows(MembershipLogic.effectiveTier(MembershipState(), 1L), LocationChannelType.WHATSAPP_SERVER))
    }

    // ---- Caching ------------------------------------------------------------------------------

    @Test
    fun fromMe_replacesThePromo_absentClearsIt() {
        val me = me(promo = Promo(Tier.BASIC, untilMillis))
        val withPromo = MembershipLogic.fromMe(MembershipState(), me, now = 7L)
        assertEquals(Tier.BASIC, withPromo.promoTier)
        assertEquals(untilMillis, withPromo.promoUntilMillis)
        assertEquals(7L, withPromo.featuresRefreshMillis)

        val ended = MembershipLogic.fromMe(withPromo, me(promo = null), now = 8L)
        assertEquals(Tier.FREE, ended.promoTier)
        assertNull(ended.promoUntilMillis)
    }

    @Test
    fun meTierRaisedByPromo_isNotCachedAsAPaidPlan() {
        val me = ApiJson.parseMe(
            """{"deviceId":"d","tier":"basic","tierSource":"promo","promo":{"tier":"basic","until":null},"tierExpiresAt":null}"""
        )
        assertEquals("promo", me.tierSource)
        val state = MembershipLogic.fromMe(MembershipState(), me, now = 1L)
        assertEquals(Tier.FREE, state.serverTier)
        assertEquals(Tier.BASIC, MembershipLogic.effectiveTier(state, 2L))
        // The promotion goes away (server answers without it): back to Free, nothing left over.
        assertEquals(Tier.FREE, MembershipLogic.effectiveTier(MembershipLogic.fromMe(state, me(promo = null), now = 3L), 4L))
    }

    @Test
    fun meTierFromSubscription_isCachedAsBefore() {
        val me = ApiJson.parseMe("""{"deviceId":"d","tier":"pro","tierSource":"subscription","promo":{"tier":"basic"}}""")
        assertEquals(Tier.PRO, MembershipLogic.fromMe(MembershipState(), me, now = 1L).serverTier)
        // Servers from before tierSource.
        val old = ApiJson.parseMe("""{"deviceId":"d","tier":"basic"}""")
        assertEquals(Tier.BASIC, MembershipLogic.fromMe(MembershipState(), old, now = 1L).serverTier)
    }

    @Test
    fun verifyRaisedByPromo_keepsTheVerifiedProductsTier() {
        val verify = ApiJson.parseVerify(
            """{"tier":"pro","tierSource":"promo","productId":"urgentring_basic_monthly","tierExpiresAt":"$until","acknowledged":true}"""
        )
        assertEquals(Tier.BASIC, MembershipLogic.fromVerify(MembershipState(), verify, now = 1L).serverTier)
        val plain = ApiJson.parseVerify("""{"tier":"basic","productId":"urgentring_basic_monthly","acknowledged":true}""")
        assertEquals(Tier.BASIC, MembershipLogic.fromVerify(MembershipState(), plain, now = 1L).serverTier)
    }

    @Test
    fun fromFeatures_setsPromoAndSwitches_keepsThePlan() {
        val previous = MembershipState(serverTier = Tier.PRO, expiresAtMillis = 99L, lastRefreshMillis = 3L)
        val state = MembershipLogic.fromFeatures(
            previous,
            FeaturesResponse(ServerFeatures(waOwnLink = false), Promo(Tier.BASIC, null)),
            now = 50L
        )
        assertEquals(Tier.BASIC, state.promoTier)
        assertNull(state.promoUntilMillis)
        assertFalse(state.serverFeatures.waOwnLink)
        assertEquals(50L, state.featuresRefreshMillis)
        assertEquals(Tier.PRO, state.serverTier)
        assertEquals(3L, state.lastRefreshMillis)
    }

    @Test
    fun cleared_keepsTheCachedPromo() {
        val state = MembershipState(serverTier = Tier.BASIC, promoTier = Tier.BASIC, promoUntilMillis = 5L, featuresRefreshMillis = 4L)
        val cleared = MembershipLogic.cleared(state)
        assertEquals(Tier.FREE, cleared.serverTier)
        assertEquals(Tier.BASIC, cleared.promoTier)
        assertEquals(5L, cleared.promoUntilMillis)
        assertEquals(4L, cleared.featuresRefreshMillis)
    }

    @Test
    fun staleness_featuresAndEndedPromo() {
        val now = 100 * 60 * 60_000L
        val fresh = MembershipState(lastRefreshMillis = now - 60_000, featuresRefreshMillis = now - 60_000)
        assertFalse(MembershipLogic.featuresStale(fresh, now))
        assertTrue(MembershipLogic.featuresStale(fresh.copy(featuresRefreshMillis = 0L), now))
        assertTrue(MembershipLogic.featuresStale(fresh.copy(featuresRefreshMillis = now + 60_000), now)) // clock went back
        // A promotion that just ended may have been extended: ask again.
        val ended = fresh.copy(promoTier = Tier.BASIC, promoUntilMillis = now - 1)
        assertTrue(MembershipLogic.featuresStale(ended, now))
        assertTrue(MembershipLogic.isStale(ended, now))
        assertFalse(MembershipLogic.isStale(fresh.copy(promoTier = Tier.BASIC, promoUntilMillis = now + 1), now))
    }

    // ---- Plans screen -------------------------------------------------------------------------

    @Test
    fun planCards_duringPromo_basicFreeProComingLater() {
        val promo = MembershipState(promoTier = Tier.BASIC)
        assertEquals(PlanCardMode.SOLD, MembershipLogic.planCardMode(promo, 1L, Tier.FREE))
        assertEquals(PlanCardMode.FREE_DURING_TESTING, MembershipLogic.planCardMode(promo, 1L, Tier.BASIC))
        assertEquals(PlanCardMode.COMING_LATER, MembershipLogic.planCardMode(promo, 1L, Tier.PRO))
    }

    @Test
    fun planCards_withoutPromo_areSoldNormally() {
        val none = MembershipState()
        Tier.entries.forEach { assertEquals(PlanCardMode.SOLD, MembershipLogic.planCardMode(none, 1L, it)) }
        val ended = MembershipState(promoTier = Tier.BASIC, promoUntilMillis = 1L)
        assertEquals(PlanCardMode.SOLD, MembershipLogic.planCardMode(ended, 1L, Tier.BASIC))
    }

    private fun me(promo: Promo?) = MeResponse(
        deviceId = "d",
        tier = Tier.FREE,
        tierExpiresAtMillis = null,
        productId = null,
        subscriptionState = null,
        whatsApp = WhatsAppInfo(false, emptyList(), null),
        telegram = TelegramInfo(false, false, emptyList()),
        limits = null,
        promo = promo
    )
}
