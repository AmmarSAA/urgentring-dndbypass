package com.dndbypass.urgentring.billing

import android.content.Context
import android.content.SharedPreferences
import com.dndbypass.urgentring.BuildConfig
import com.dndbypass.urgentring.backend.ApiResult
import com.dndbypass.urgentring.backend.BackendClient
import com.dndbypass.urgentring.backend.MeResponse
import com.dndbypass.urgentring.backend.OwnNumber
import com.dndbypass.urgentring.backend.ServerFeatures
import com.dndbypass.urgentring.backend.Tier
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
     * server wouldn't).
     */
    fun effectiveTier(state: MembershipState, now: Long): Tier {
        state.debugOverride?.let { return it }
        if (state.serverTier == Tier.FREE) return Tier.FREE
        val expires = state.expiresAtMillis ?: return state.serverTier
        return if (expires > now) state.serverTier else Tier.FREE
    }

    fun isStale(state: MembershipState, now: Long): Boolean {
        if (now - state.lastRefreshMillis !in 0..STALE_AFTER_MILLIS) return true
        // A paid tier that has just run out may well have renewed: ask.
        val expires = state.expiresAtMillis
        return state.serverTier != Tier.FREE && expires != null && expires <= now
    }

    fun fromMe(previous: MembershipState, me: MeResponse, now: Long): MembershipState = previous.copy(
        serverTier = me.tier,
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
        serverFeatures = me.features
    )

    /** Forgetting the device (deleted / re-registered) forgets the plan, not the server's switches. */
    fun cleared(previous: MembershipState): MembershipState =
        MembershipState(debugOverride = previous.debugOverride, serverFeatures = previous.serverFeatures)

    fun fromVerify(previous: MembershipState, verify: VerifyResponse, now: Long): MembershipState = previous.copy(
        serverTier = verify.tier,
        expiresAtMillis = verify.tierExpiresAtMillis,
        productId = verify.productId,
        subscriptionState = verify.subscriptionState,
        lastRefreshMillis = now
    )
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
     * GET /v1/me. Without a registration there's nothing on the server to ask about (no purchase
     * was ever verified here), so free users don't contact the server at all.
     */
    suspend fun refresh(client: BackendClient = BackendClient.get(appContext)): ApiResult<MeResponse>? {
        if (!client.hasRegistration()) return null
        val result = client.me()
        if (result is ApiResult.Success) applyMe(result.value)
        return result
    }

    /**
     * GET /v1/features, unauthenticated, for an install that never registered (so the paywall
     * doesn't advertise a switched-off feature). Only called from the Plans screen: free users
     * still don't contact the server in the background, and nothing is registered.
     */
    suspend fun refreshFeatures(client: BackendClient = BackendClient.get(appContext)) {
        val result = client.features()
        if (result is ApiResult.Success) updateAndSave { it.copy(serverFeatures = result.value) }
    }

    suspend fun refreshIfStale(): ApiResult<MeResponse>? =
        if (MembershipLogic.isStale(_state.value, System.currentTimeMillis())) refresh() else null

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

        @Volatile
        private var instance: TierRepository? = null

        fun get(context: Context): TierRepository = instance ?: synchronized(this) {
            instance ?: TierRepository(context).also { instance = it }
        }
    }
}
