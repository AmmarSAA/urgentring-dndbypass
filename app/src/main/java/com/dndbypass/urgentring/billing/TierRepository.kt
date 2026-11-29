package com.dndbypass.urgentring.billing

import android.content.Context
import android.content.SharedPreferences
import com.dndbypass.urgentring.BuildConfig
import com.dndbypass.urgentring.backend.ApiResult
import com.dndbypass.urgentring.backend.BackendClient
import com.dndbypass.urgentring.backend.FeaturesResponse
import com.dndbypass.urgentring.backend.MeResponse
import com.dndbypass.urgentring.backend.OwnNumber
import com.dndbypass.urgentring.backend.Promo
import com.dndbypass.urgentring.backend.ServerFeatures
import com.dndbypass.urgentring.backend.Tier
import com.dndbypass.urgentring.backend.TierSource
import com.dndbypass.urgentring.backend.VerifyResponse
import com.dndbypass.urgentring.backend.WhatsAppLinkState
import com.dndbypass.urgentring.data.DebugLogger
import com.dndbypass.urgentring.locationshare.channel.ChannelGates
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update

/** What the app knows about this install's membership, as last reported by the server. */
data class MembershipState(
    /** The tier the server last reported (before the local expiry check). */
    val serverTier: Tier = Tier.FREE,
    val expiresAtMillis: Long? = null,
    val productId: String? = null,
    val subscriptionState: String? = null,
    val telegramAvailable: Boolean = false,
    val telegramLinked: Boolean = false,
    val telegramChatCount: Int = 0,
    val whatsAppRoutes: List<String> = emptyList(),
    val whatsAppOwnStatus: WhatsAppLinkState = WhatsAppLinkState.NONE,
    val whatsAppOwnMasked: String? = null,
    val lastRefreshMillis: Long = 0L,
    /** The server's remote feature switches, as last reported (all on until it says otherwise). */
    val serverFeatures: ServerFeatures = ServerFeatures.ALL_ON,
    /**
     * The server's launch promotion as last reported (GET /v1/me or /v1/features): every install
     * gets [promoTier] for free until [promoUntilMillis] (null = open-ended). Cached so the gate
     * stays right while the server can't be reached; free when never heard of.
     */
    val promoTier: Tier = Tier.FREE,
    val promoUntilMillis: Long? = null,
    /** When GET /v1/features last answered (installs that never registered ask only that). */
    val featuresRefreshMillis: Long = 0L,
    /** Debug builds only: a plan forced from the developer settings, for testing local gating. */
    val debugOverride: Tier? = null
)

/** Pure rules for the membership state, unit tested. */
object MembershipLogic {
    /** Refresh from the server when the cached state is older than this. */
    const val STALE_AFTER_MILLIS = 6 * 60 * 60_000L

    /**
     * The tier the app acts on. A paid tier past its expiry counts as free until the server
     * confirms a renewal (the server makes the same check, so this never unlocks anything the
     * server wouldn't). A running launch promotion raises it to the promotion's tier.
     */
    fun effectiveTier(state: MembershipState, now: Long): Tier {
        state.debugOverride?.let { return it }
        val paid = paidTier(state, now)
        val promo = promoTier(state, now)
        return if (promo.rank > paid.rank) promo else paid
    }

    /** The paid plan alone (no promotion): a paid tier past its expiry counts as free. */
    fun paidTier(state: MembershipState, now: Long): Tier {
        if (state.serverTier == Tier.FREE) return Tier.FREE
        val expires = state.expiresAtMillis ?: return state.serverTier
        return if (expires > now) state.serverTier else Tier.FREE
    }

    /** The tier the launch promotion grants at [now] (free when there is none or it has ended). */
    fun promoTier(state: MembershipState, now: Long): Tier =
        Promo(state.promoTier, state.promoUntilMillis).tierAt(now)

    /**
     * Whether the "free during testing" promotion is on: Basic or more for everyone. The Plans
     * screen then shows no prices or buy buttons, and no purchase is ever started.
     */
    fun promoActive(state: MembershipState, now: Long): Boolean = promoTier(state, now).includes(Tier.BASIC)

    /**
     * The Plans card for [planTier]: included free by the promotion, not sold yet ("coming later"),
     * or sold normally through Google Play. Free itself is always [PlanCardMode.SOLD] (nothing to buy).
     */
    fun planCardMode(state: MembershipState, now: Long, planTier: Tier): PlanCardMode = when {
        planTier == Tier.FREE || !promoActive(state, now) -> PlanCardMode.SOLD
        promoTier(state, now).includes(planTier) -> PlanCardMode.FREE_DURING_TESTING
        else -> PlanCardMode.COMING_LATER
    }

    fun isStale(state: MembershipState, now: Long): Boolean {
        if (now - state.lastRefreshMillis !in 0..STALE_AFTER_MILLIS) return true
        // A paid tier that has just run out may well have renewed: ask.
        val expires = state.expiresAtMillis
        return (state.serverTier != Tier.FREE && expires != null && expires <= now) || promoJustEnded(state, now)
    }

    /** For an install that never registered: when to ask GET /v1/features again. */
    fun featuresStale(state: MembershipState, now: Long): Boolean =
        now - state.featuresRefreshMillis !in 0..STALE_AFTER_MILLIS || promoJustEnded(state, now)

    /** A promotion with an end date that has passed may well have been extended: ask. */
    private fun promoJustEnded(state: MembershipState, now: Long): Boolean {
        val until = state.promoUntilMillis
        return state.promoTier != Tier.FREE && until != null && until <= now
    }

    fun fromFeatures(previous: MembershipState, response: FeaturesResponse, now: Long): MembershipState = previous.copy(
        serverFeatures = response.features,
        promoTier = response.promo?.tier ?: Tier.FREE,
        promoUntilMillis = response.promo?.untilMillis,
        featuresRefreshMillis = now
    )

    /**
     * The paid tier to cache from a server answer. A tier raised by the launch promotion is not a
     * paid plan: cache free (the promotion itself is cached separately and ends on its own), so the
     * app never keeps a promo tier as a "plan" once the promotion is over. The server only reports
     * "promo" when the promotion is higher than the real plan, so free is safe for Basic promos;
     * after a verify the real plan is the verified product's.
     */
    fun paidTierOf(tier: Tier, tierSource: String?, productId: String?, afterVerify: Boolean): Tier = when {
        tierSource != TierSource.PROMO -> tier
        afterVerify -> PlanCatalog.tierForProduct(productId).takeIf { it.rank < tier.rank } ?: Tier.FREE
        else -> Tier.FREE
    }

    fun fromMe(previous: MembershipState, me: MeResponse, now: Long): MembershipState = previous.copy(
        serverTier = paidTierOf(me.tier, me.tierSource, me.productId, afterVerify = false),
        expiresAtMillis = me.tierExpiresAtMillis,
        productId = me.productId,
        subscriptionState = me.subscriptionState,
        telegramAvailable = me.telegram.available,
        telegramLinked = me.telegram.linked,
        telegramChatCount = me.telegram.chats.size,
        whatsAppRoutes = me.whatsApp.routes,
        whatsAppOwnStatus = me.whatsApp.ownNumber?.status ?: WhatsAppLinkState.NONE,
        whatsAppOwnMasked = me.whatsApp.ownNumber?.phoneMasked,
        lastRefreshMillis = now,
        serverFeatures = me.features,
        promoTier = me.promo?.tier ?: Tier.FREE,
        promoUntilMillis = me.promo?.untilMillis,
        featuresRefreshMillis = now
    )

    /**
     * Forgetting the device (deleted / re-registered) forgets the plan, not the server's switches
     * or its launch promotion (both are the same for every install).
     */
    fun cleared(previous: MembershipState): MembershipState = MembershipState(
        debugOverride = previous.debugOverride,
        serverFeatures = previous.serverFeatures,
        promoTier = previous.promoTier,
        promoUntilMillis = previous.promoUntilMillis,
        featuresRefreshMillis = previous.featuresRefreshMillis
    )

    fun fromVerify(previous: MembershipState, verify: VerifyResponse, now: Long): MembershipState = previous.copy(
        serverTier = paidTierOf(verify.tier, verify.tierSource, verify.productId, afterVerify = true),
        expiresAtMillis = verify.tierExpiresAtMillis,
        productId = verify.productId,
        subscriptionState = verify.subscriptionState,
        lastRefreshMillis = now
    )
}

/** How the Plans screen shows a paid plan's card. */
enum class PlanCardMode {
    /** Price from Google Play and a Subscribe / Switch button. */
    SOLD,

    /** Launch promotion: included for everyone, no price, no button. */
    FREE_DURING_TESTING,

    /** Not sold yet while the promotion runs: "Coming later", no button. */
    COMING_LATER
}

/**
 * Holds the membership tier and installs the tier-backed [ChannelGates.current]. The last
 * known state is kept in app-private SharedPreferences so the gate is right straight after a
 * reboot, while a missed call is being handled with no network yet.
 */
class TierRepository private constructor(context: Context) {
    private val appContext = context.applicationContext
    private val prefs: SharedPreferences = appContext.getSharedPreferences(PREFS, Context.MODE_PRIVATE)
    private val _state = MutableStateFlow(load())
    val state: StateFlow<MembershipState> = _state.asStateFlow()

    fun effectiveTier(now: Long = System.currentTimeMillis()): Tier = MembershipLogic.effectiveTier(_state.value, now)

    /** Sets the app-wide channel gate to follow this repository's tier. Called once at start. */
    fun installGate() {
        ChannelGates.current = TierChannelGate { effectiveTier() }
    }

    /**
     * GET /v1/me. Without a registration there's nothing on the server to ask about this install
     * (no purchase was ever verified, nothing linked), so this returns null without a call; use
     * [refreshFeatures] for the server-wide switches and promotion instead.
     */
    suspend fun refresh(client: BackendClient = BackendClient.get(appContext)): ApiResult<MeResponse>? {
        if (!client.hasRegistration()) return null
        val result = client.me()
        if (result is ApiResult.Success) applyMe(result.value)
        return result
    }

    /**
     * GET /v1/features, unauthenticated, for an install that never registered: which features are
     * switched on and whether a launch promotion runs. It never registers the install and sends
     * nothing about it. When the server can't be reached the cached switches and promotion stay.
     */
    suspend fun refreshFeatures(client: BackendClient = BackendClient.get(appContext)) {
        val result = client.features()
        if (result is ApiResult.Success) {
            updateAndSave { MembershipLogic.fromFeatures(it, result.value, System.currentTimeMillis()) }
        }
    }

    /**
     * Refreshes when the cache is old: GET /v1/me for a registered install, otherwise only
     * GET /v1/features (so an unregistered install still learns about a launch promotion).
     * Returns the /v1/me result, or null when it wasn't asked.
     */
    suspend fun refreshIfStale(client: BackendClient = BackendClient.get(appContext)): ApiResult<MeResponse>? {
        val now = System.currentTimeMillis()
        if (client.hasRegistration()) {
            return if (MembershipLogic.isStale(_state.value, now)) refresh(client) else null
        }
        if (MembershipLogic.featuresStale(_state.value, now)) refreshFeatures(client)
        return null
    }

    fun promoActive(now: Long = System.currentTimeMillis()): Boolean = MembershipLogic.promoActive(_state.value, now)

    fun applyMe(me: MeResponse) = updateAndSave { MembershipLogic.fromMe(it, me, System.currentTimeMillis()) }

    fun applyVerify(verify: VerifyResponse) = updateAndSave { MembershipLogic.fromVerify(it, verify, System.currentTimeMillis()) }

    /** Telegram / WhatsApp link screens report changes here so the channel list updates at once. */
    fun applyTelegramLinked(linked: Boolean, chatCount: Int) =
        updateAndSave { it.copy(telegramLinked = linked, telegramChatCount = chatCount) }

    fun applyWhatsAppOwn(own: OwnNumber?) = updateAndSave {
        it.copy(whatsAppOwnStatus = own?.status ?: WhatsAppLinkState.NONE, whatsAppOwnMasked = own?.phoneMasked)
    }

    /** The server no longer has this device (it was deleted, or registration was reset). */
    fun clear() = updateAndSave { MembershipLogic.cleared(it) }

    fun setDebugOverride(tier: Tier?) {
        if (!BuildConfig.DEBUG) return
        updateAndSave { it.copy(debugOverride = tier) }
        DebugLogger.log(appContext, "Membership: developer plan override = ${tier?.wire ?: "none"}")
    }

    private fun updateAndSave(transform: (MembershipState) -> MembershipState) {
        _state.update(transform)
        save(_state.value)
    }

    private fun load(): MembershipState = MembershipState(
        serverTier = Tier.fromWire(prefs.getString(KEY_TIER, null)),
        expiresAtMillis = prefs.getLong(KEY_EXPIRES, 0L).takeIf { it > 0L },
        productId = prefs.getString(KEY_PRODUCT, null),
        subscriptionState = prefs.getString(KEY_SUB_STATE, null),
        telegramAvailable = prefs.getBoolean(KEY_TG_AVAILABLE, false),
        telegramLinked = prefs.getBoolean(KEY_TG_LINKED, false),
        telegramChatCount = prefs.getInt(KEY_TG_CHATS, 0),
        whatsAppRoutes = prefs.getString(KEY_WA_ROUTES, null).orEmpty().split(',').filter { it.isNotBlank() },
        whatsAppOwnStatus = WhatsAppLinkState.fromWire(prefs.getString(KEY_WA_OWN, null)).let {
            if (it == WhatsAppLinkState.UNKNOWN) WhatsAppLinkState.NONE else it
        },
        whatsAppOwnMasked = prefs.getString(KEY_WA_MASKED, null),
        lastRefreshMillis = prefs.getLong(KEY_REFRESHED, 0L),
        serverFeatures = ServerFeatures(
            waPool = prefs.getBoolean(KEY_F_WA_POOL, true),
            waOwnLink = prefs.getBoolean(KEY_F_WA_OWN_LINK, true),
            waCloud = prefs.getBoolean(KEY_F_WA_CLOUD, true),
            telegram = prefs.getBoolean(KEY_F_TELEGRAM, true)
        ),
        promoTier = Tier.fromWire(prefs.getString(KEY_PROMO_TIER, null)),
        promoUntilMillis = prefs.getLong(KEY_PROMO_UNTIL, 0L).takeIf { it > 0L },
        featuresRefreshMillis = prefs.getLong(KEY_FEATURES_REFRESHED, 0L),
        debugOverride = if (BuildConfig.DEBUG) prefs.getString(KEY_DEBUG_OVERRIDE, null)?.let { Tier.fromWire(it) } else null
    )

    private fun save(state: MembershipState) {
        prefs.edit()
            .putString(KEY_TIER, state.serverTier.wire)
            .putLong(KEY_EXPIRES, state.expiresAtMillis ?: 0L)
            .putString(KEY_PRODUCT, state.productId)
            .putString(KEY_SUB_STATE, state.subscriptionState)
            .putBoolean(KEY_TG_AVAILABLE, state.telegramAvailable)
            .putBoolean(KEY_TG_LINKED, state.telegramLinked)
            .putInt(KEY_TG_CHATS, state.telegramChatCount)
            .putString(KEY_WA_ROUTES, state.whatsAppRoutes.joinToString(","))
            .putString(KEY_WA_OWN, state.whatsAppOwnStatus.wire)
            .putString(KEY_WA_MASKED, state.whatsAppOwnMasked)
            .putLong(KEY_REFRESHED, state.lastRefreshMillis)
            .putBoolean(KEY_F_WA_POOL, state.serverFeatures.waPool)
            .putBoolean(KEY_F_WA_OWN_LINK, state.serverFeatures.waOwnLink)
            .putBoolean(KEY_F_WA_CLOUD, state.serverFeatures.waCloud)
            .putBoolean(KEY_F_TELEGRAM, state.serverFeatures.telegram)
            .putString(KEY_PROMO_TIER, state.promoTier.wire)
            .putLong(KEY_PROMO_UNTIL, state.promoUntilMillis ?: 0L)
            .putLong(KEY_FEATURES_REFRESHED, state.featuresRefreshMillis)
            .putString(KEY_DEBUG_OVERRIDE, state.debugOverride?.wire)
            .apply()
    }

    companion object {
        private const val PREFS = "membership"
        private const val KEY_TIER = "tier"
        private const val KEY_EXPIRES = "expires_at"
        private const val KEY_PRODUCT = "product_id"
        private const val KEY_SUB_STATE = "subscription_state"
        private const val KEY_TG_AVAILABLE = "telegram_available"
        private const val KEY_TG_LINKED = "telegram_linked"
        private const val KEY_TG_CHATS = "telegram_chats"
        private const val KEY_WA_ROUTES = "whatsapp_routes"
        private const val KEY_WA_OWN = "whatsapp_own_status"
        private const val KEY_WA_MASKED = "whatsapp_own_masked"
        private const val KEY_REFRESHED = "refreshed_at"
        private const val KEY_DEBUG_OVERRIDE = "debug_override"
        private const val KEY_F_WA_POOL = "feature_wa_pool"
        private const val KEY_F_WA_OWN_LINK = "feature_wa_own_link"
        private const val KEY_F_WA_CLOUD = "feature_wa_cloud"
        private const val KEY_F_TELEGRAM = "feature_telegram"
        private const val KEY_PROMO_TIER = "promo_tier"
        private const val KEY_PROMO_UNTIL = "promo_until"
        private const val KEY_FEATURES_REFRESHED = "features_refreshed_at"

        @Volatile
        private var instance: TierRepository? = null

        fun get(context: Context): TierRepository = instance ?: synchronized(this) {
            instance ?: TierRepository(context).also { instance = it }
        }
    }
}
