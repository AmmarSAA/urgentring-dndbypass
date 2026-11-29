package com.dndbypass.urgentring.billing

import com.dndbypass.urgentring.backend.ServerFeatures
import com.dndbypass.urgentring.backend.Tier
import com.dndbypass.urgentring.backend.WhatsAppLinkState
import com.dndbypass.urgentring.locationshare.channel.ChannelGate
import com.dndbypass.urgentring.locationshare.channel.LocationChannelType

/**
 * The membership plans (Free / Basic / Pro) and what each one includes. Pure, so the
 * tier-to-channel gating is unit tested. Prices are never hard-coded: they come from Google
 * Play's ProductDetails (see [PlanOffer]).
 */
object PlanCatalog {
    const val PRODUCT_BASIC = "urgentring_basic_monthly"
    const val PRODUCT_PRO = "urgentring_pro_monthly"

    val PRODUCTS = listOf(PRODUCT_BASIC, PRODUCT_PRO)

    fun productFor(tier: Tier): String? = when (tier) {
        Tier.FREE -> null
        Tier.BASIC -> PRODUCT_BASIC
        Tier.PRO -> PRODUCT_PRO
    }

    fun tierForProduct(productId: String?): Tier = when (productId) {
        PRODUCT_BASIC -> Tier.BASIC
        PRODUCT_PRO -> Tier.PRO
        else -> Tier.FREE
    }

    /** The lowest plan that includes [channel]. */
    fun requiredTier(channel: LocationChannelType): Tier = when (channel) {
        LocationChannelType.FAMILY_PUSH, LocationChannelType.TAP_TO_SEND -> Tier.FREE
        // Automatic texts are a Basic feature (and only exist in builds allowed SEND_SMS).
        LocationChannelType.AUTO_SMS -> Tier.BASIC
        LocationChannelType.WHATSAPP_SERVER, LocationChannelType.TELEGRAM_SERVER -> Tier.BASIC
    }

    fun allows(tier: Tier, channel: LocationChannelType): Boolean = tier.includes(requiredTier(channel))

    fun includes(tier: Tier, feature: PlanFeature): Boolean = tier.includes(feature.minimumTier)

    /** Google Play's subscription management page for this app (and plan, if given): where users cancel. */
    fun manageSubscriptionsUrl(packageName: String, productId: String?): String =
        if (productId == null) {
            "https://play.google.com/store/account/subscriptions"
        } else {
            "https://play.google.com/store/account/subscriptions?sku=$productId&package=$packageName"
        }

    /** Features shown on a plan's card: everything it includes, in display order. */
    fun featuresOf(tier: Tier): List<PlanFeature> = PlanFeature.entries.filter { includes(tier, it) }
}

/** Everything a plan can include; [minimumTier] is the lowest plan that has it. */
enum class PlanFeature(val minimumTier: Tier) {
    RING_THROUGH(Tier.FREE),
    WHATSAPP_CALLS(Tier.FREE),
    QUICK_TILE(Tier.FREE),
    FAMILY_PUSH(Tier.FREE),
    TAP_TO_SEND(Tier.FREE),
    WHATSAPP_SHARED(Tier.BASIC),
    TELEGRAM(Tier.BASIC),

    /** Only listed where the build has automatic texts (see SmsLocationChannel.availableInBuild). */
    AUTO_SMS(Tier.BASIC),
    WHATSAPP_OFFICIAL(Tier.PRO),
    WHATSAPP_OWN_NUMBER(Tier.PRO),

    /** Own number / official route first, so Pro messages don't wait in the shared-number queue. */
    PRIORITY(Tier.PRO)
}

/**
 * What the server's remote switches ([ServerFeatures]) allow. The owner can turn the
 * WhatsApp-Web features off at any time; the app then stops offering them. Pure, unit tested.
 */
object FeatureGate {

    /** Whether a plan card may list [feature]: never advertise what the server has switched off. */
    fun offered(feature: PlanFeature, features: ServerFeatures): Boolean = when (feature) {
        PlanFeature.WHATSAPP_SHARED -> features.waPool
        PlanFeature.WHATSAPP_OWN_NUMBER -> features.waOwnLink
        PlanFeature.WHATSAPP_OFFICIAL -> features.waCloud
        PlanFeature.PRIORITY -> features.waOwnLink || features.waCloud
        PlanFeature.TELEGRAM -> features.telegram
        else -> true
    }

    /**
     * Whether the server has any WhatsApp route switched on for [tier]: the shared numbers, or for
     * Pro the official route or an already linked own number. Tier rules are [PlanCatalog.allows].
     */
    fun whatsAppServerUsable(tier: Tier, features: ServerFeatures, ownStatus: WhatsAppLinkState): Boolean =
        features.waPool ||
            // The server only routes "own" through an OPEN session (send.whatsappRoutes → openSession),
            // so CLOSED/CONNECTING must not make the channel look ready.
            (tier.includes(Tier.PRO) && (features.waCloud || (features.waOwnLink && ownStatus == WhatsAppLinkState.OPEN)))

    /**
     * Whether to show the "Link my WhatsApp" entry. Hidden while switched off, unless a number is
     * still linked or half-linked: then it stays so the user can see that and unlink.
     */
    fun showOwnLinkEntry(features: ServerFeatures, ownStatus: WhatsAppLinkState): Boolean =
        features.waOwnLink || (ownStatus != WhatsAppLinkState.NONE && ownStatus != WhatsAppLinkState.UNKNOWN)
}

/** The channel gate backed by the membership tier ([ChannelGates.current] is set to one of these). */
class TierChannelGate(private val tier: () -> Tier) : ChannelGate {
    override fun isAllowed(channel: LocationChannelType): Boolean = PlanCatalog.allows(tier(), channel)
}

/**
 * A plan as Google Play sells it: the price string and billing period are taken from
 * ProductDetails as-is (localised by Play), never typed into the app.
 */
data class PlanOffer(
    val productId: String,
    val tier: Tier,
    val formattedPrice: String,
    /** ISO-8601 period of the recurring phase, e.g. "P1M". */
    val billingPeriod: String,
    val offerToken: String
)

/** One pricing phase of a Play offer, copied out of ProductDetails so offer picking is testable. */
data class PricingPhaseInfo(
    val formattedPrice: String,
    val billingPeriod: String,
    val priceAmountMicros: Long,
    /** ProductDetails.RecurrenceMode: 1 infinite, 2 finite, 3 non-recurring. */
    val recurrenceMode: Int
)

data class OfferCandidate(val offerId: String?, val offerToken: String, val phases: List<PricingPhaseInfo>)

object PlanOffers {
    private const val INFINITE_RECURRING = 1

    /**
     * Picks what the paywall sells: the base plan (no offer id), i.e. the plain monthly price, so
     * the price on screen is exactly what renews. Developer-defined offers (trials, intro prices)
     * would need their own wording and are not used.
     *
     * RELEASE CHECKLIST: do not create free-trial or introductory offers for these products in
     * Play Console. Play can apply an eligibility-based offer on its purchase sheet even though
     * this paywall sells only the base plan, and the paywall would then say nothing about the
     * trial. If one is ever added, the paywall must first show its length, the price after it
     * converts and when, and how to cancel before conversion (Play subscriptions policy).
     */
    fun pick(productId: String, candidates: List<OfferCandidate>): PlanOffer? {
        val base = candidates.firstOrNull { it.offerId == null } ?: return null
        val recurring = base.phases.lastOrNull { it.recurrenceMode == INFINITE_RECURRING } ?: return null
        if (base.offerToken.isBlank() || recurring.formattedPrice.isBlank()) return null
        return PlanOffer(
            productId = productId,
            tier = PlanCatalog.tierForProduct(productId),
            formattedPrice = recurring.formattedPrice,
            billingPeriod = recurring.billingPeriod,
            offerToken = base.offerToken
        )
    }
}

/** An ISO-8601 billing period ("P1M", "P1Y", "P3M", "P1W") as a count and unit. */
data class BillingPeriod(val count: Int, val unit: PeriodUnit) {
    enum class PeriodUnit { DAY, WEEK, MONTH, YEAR }

    companion object {
        private val PATTERN = Regex("""P(?:(\d+)Y)?(?:(\d+)M)?(?:(\d+)W)?(?:(\d+)D)?""")

        /** Only single-unit periods (all Play uses for subscriptions); null otherwise. */
        fun parse(iso: String?): BillingPeriod? {
            val match = PATTERN.matchEntire(iso?.trim()?.uppercase() ?: return null) ?: return null
            val parts = listOf(PeriodUnit.YEAR, PeriodUnit.MONTH, PeriodUnit.WEEK, PeriodUnit.DAY)
                .mapIndexedNotNull { index, unit -> match.groupValues[index + 1].toIntOrNull()?.let { unit to it } }
            val (unit, count) = parts.singleOrNull() ?: return null
            return if (count > 0) BillingPeriod(count, unit) else null
        }
    }
}
