package com.dndbypass.urgentring.billing

import com.dndbypass.urgentring.backend.ApiError
import com.dndbypass.urgentring.backend.ApiErrorKind
import com.dndbypass.urgentring.backend.ApiJson
import com.dndbypass.urgentring.backend.ServerFeatures
import com.dndbypass.urgentring.backend.Tier
import com.dndbypass.urgentring.backend.WhatsAppLinkState
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/** The server's remote switches for the WhatsApp-Web features: parsing, caching rules, gating. */
class ServerFeaturesTest {

    private val meBase = """"deviceId":"d","tier":"basic","channels":{"whatsapp":{"available":true,"routes":["pool"]}}"""

    @Test
    fun meWithoutFeatures_treatsEverythingAsOn() {
        assertEquals(ServerFeatures.ALL_ON, ApiJson.parseMe("{$meBase}").features)
        assertEquals(ServerFeatures.ALL_ON, ApiJson.parseMe("""{$meBase,"features":null}""").features)
    }

    @Test
    fun meWithFeatures_parsesEachFlag_missingOrOddFlagsCountAsOn() {
        val me = ApiJson.parseMe("""{$meBase,"features":{"waPool":false,"waOwnLink":false,"waCloud":true,"telegram":false}}""")
        assertEquals(ServerFeatures(waPool = false, waOwnLink = false, waCloud = true, telegram = false), me.features)

        val partial = ApiJson.parseMe("""{$meBase,"features":{"waPool":false,"waOwnLink":"no"}}""").features
        assertEquals(ServerFeatures(waPool = false, waOwnLink = true, waCloud = true, telegram = true), partial)
    }

    @Test
    fun featuresEndpoint() {
        assertEquals(
            ServerFeatures(waPool = false, waOwnLink = true, waCloud = false, telegram = true),
            ApiJson.parseFeatures("""{"features":{"waPool":false,"waOwnLink":true,"waCloud":false,"telegram":true}}""")
        )
        assertEquals(ServerFeatures.ALL_ON, ApiJson.parseFeatures("{}"))
    }

    @Test
    fun featureDisabledError_isItsOwnKind_notTierRequired() {
        val body = """{"error":{"code":"feature_disabled","message":"x","feature":"waOwnLink"}}"""
        val error = ApiError.fromResponse(403, body, null)
        assertEquals(ApiErrorKind.FEATURE_DISABLED, error.kind)
        assertFalse(error.retryable)
        assertEquals(MembershipNotice.Kind.FEATURE_DISABLED, MembershipNotice.forApiError(error).kind)
        // A bare 403 still means the plan.
        assertEquals(ApiErrorKind.TIER_REQUIRED, ApiError.fromResponse(403, null, null).kind)
    }

    @Test
    fun cachedWithTheTier_andKeptWhenTheDeviceIsForgotten() {
        val off = ServerFeatures(waPool = false, waOwnLink = false)
        val me = ApiJson.parseMe("""{$meBase,"features":{"waPool":false,"waOwnLink":false}}""")
        val state = MembershipLogic.fromMe(MembershipState(), me, now = 1L)
        assertEquals(off, state.serverFeatures)
        assertEquals(Tier.BASIC, state.serverTier)

        val cleared = MembershipLogic.cleared(state.copy(debugOverride = Tier.PRO))
        assertEquals(Tier.FREE, cleared.serverTier)
        assertEquals(off, cleared.serverFeatures)
        assertEquals(Tier.PRO, cleared.debugOverride)
        assertEquals(ServerFeatures.ALL_ON, MembershipState().serverFeatures)
    }

    @Test
    fun planCards_dontAdvertiseSwitchedOffFeatures() {
        val on = ServerFeatures.ALL_ON
        PlanFeature.entries.forEach { assertTrue(it.name, FeatureGate.offered(it, on)) }

        val noBaileys = ServerFeatures(waPool = false, waOwnLink = false)
        assertFalse(FeatureGate.offered(PlanFeature.WHATSAPP_SHARED, noBaileys))
        assertFalse(FeatureGate.offered(PlanFeature.WHATSAPP_OWN_NUMBER, noBaileys))
        assertTrue(FeatureGate.offered(PlanFeature.WHATSAPP_OFFICIAL, noBaileys))
        assertTrue(FeatureGate.offered(PlanFeature.PRIORITY, noBaileys))
        assertTrue(FeatureGate.offered(PlanFeature.TELEGRAM, noBaileys))
        assertTrue(FeatureGate.offered(PlanFeature.RING_THROUGH, noBaileys))

        val nothing = ServerFeatures(waPool = false, waOwnLink = false, waCloud = false, telegram = false)
        assertFalse(FeatureGate.offered(PlanFeature.PRIORITY, nothing))
        assertFalse(FeatureGate.offered(PlanFeature.TELEGRAM, nothing))
        assertFalse(FeatureGate.offered(PlanFeature.WHATSAPP_OFFICIAL, nothing))
    }

    @Test
    fun whatsAppServerChannel_needsASwitchedOnRoute() {
        val none = WhatsAppLinkState.NONE
        val open = WhatsAppLinkState.OPEN
        val all = ServerFeatures.ALL_ON
        assertTrue(FeatureGate.whatsAppServerUsable(Tier.BASIC, all, none))

        val noPool = ServerFeatures(waPool = false)
        // Basic only has the shared numbers.
        assertFalse(FeatureGate.whatsAppServerUsable(Tier.BASIC, noPool, open))
        // Pro still has the official route.
        assertTrue(FeatureGate.whatsAppServerUsable(Tier.PRO, noPool, none))

        val proOwnOnly = ServerFeatures(waPool = false, waCloud = false)
        assertTrue(FeatureGate.whatsAppServerUsable(Tier.PRO, proOwnOnly, open))
        // Only an OPEN session is a server route; a dropped or still-connecting link is not.
        assertFalse(FeatureGate.whatsAppServerUsable(Tier.PRO, proOwnOnly, WhatsAppLinkState.CLOSED))
        assertFalse(FeatureGate.whatsAppServerUsable(Tier.PRO, proOwnOnly, WhatsAppLinkState.CONNECTING))
        assertFalse(FeatureGate.whatsAppServerUsable(Tier.PRO, proOwnOnly, none))
        assertFalse(FeatureGate.whatsAppServerUsable(Tier.PRO, proOwnOnly, WhatsAppLinkState.BANNED))
        // Own link switched off: a linked number no longer counts.
        assertFalse(FeatureGate.whatsAppServerUsable(Tier.PRO, proOwnOnly.copy(waOwnLink = false), open))
    }

    @Test
    fun linkMyWhatsAppEntry_hiddenWhenOff_unlessSomethingIsLinked() {
        val off = ServerFeatures(waOwnLink = false)
        assertTrue(FeatureGate.showOwnLinkEntry(ServerFeatures.ALL_ON, WhatsAppLinkState.NONE))
        assertFalse(FeatureGate.showOwnLinkEntry(off, WhatsAppLinkState.NONE))
        assertFalse(FeatureGate.showOwnLinkEntry(off, WhatsAppLinkState.UNKNOWN))
        assertTrue(FeatureGate.showOwnLinkEntry(off, WhatsAppLinkState.OPEN))
        assertTrue(FeatureGate.showOwnLinkEntry(off, WhatsAppLinkState.PAIRING))
    }
}
