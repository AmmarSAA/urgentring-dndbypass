package com.dndbypass.urgentring.billing

import android.app.Activity
import android.content.Context
import com.android.billingclient.api.BillingClient
import com.android.billingclient.api.BillingClientStateListener
import com.android.billingclient.api.BillingFlowParams
import com.android.billingclient.api.BillingResult
import com.android.billingclient.api.PendingPurchasesParams
import com.android.billingclient.api.ProductDetails
import com.android.billingclient.api.Purchase
import com.android.billingclient.api.QueryProductDetailsParams
import com.android.billingclient.api.QueryPurchasesParams
import com.dndbypass.urgentring.backend.ApiErrorKind
import com.dndbypass.urgentring.backend.ApiResult
import com.dndbypass.urgentring.backend.BackendClient
import com.dndbypass.urgentring.backend.BackendConfig
import com.dndbypass.urgentring.backend.RetryPolicy
import com.dndbypass.urgentring.backend.Tier
import com.dndbypass.urgentring.backend.retryWithBackoff
import com.dndbypass.urgentring.data.AppCoroutineScope
import com.dndbypass.urgentring.data.DebugLogger
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import kotlinx.coroutines.suspendCancellableCoroutine
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeoutOrNull
import kotlin.coroutines.resume

data class BillingUiState(
    val connecting: Boolean = false,
    /** Google Play billing can't be used on this device (no Play Store, or an unsupported account). */
    val billingUnavailable: Boolean = false,
    val offers: Map<String, PlanOffer> = emptyMap(),
    val loadingOffers: Boolean = false,
    /** A purchase / verify / restore is running. */
    val busy: Boolean = false,
    val notice: MembershipNotice? = null,
    /** Subscriptions Google Play says this Google account owns (any install). */
    val ownedProducts: Set<String> = emptySet(),
    /** After 409 purchase_in_use: Restore is pointless before this time (epoch millis). */
    val restoreBlockedUntilMillis: Long = 0L,
    /** A Play purchase exists but belongs to another install: offer Restore purchases. */
    val restoreSuggested: Boolean = false
)

/**
 * Google Play Billing for the Basic / Pro subscriptions. Subscriptions only, nothing else is sold,
 * and there are no external payment links.
 *
 * Every purchase is started with setObfuscatedAccountId(deviceId) and then verified by the
 * Urgent Ring server (POST /v1/billing/verify), which also acknowledges it with Google; the app
 * itself never acknowledges (backend/API.md). The tier shown in the app always comes from the
 * server's answer ([TierRepository]), never from the Play purchase alone.
 */
class BillingManager private constructor(context: Context) {
    private val appContext = context.applicationContext
    private val backend = BackendClient.get(appContext)
    private val config = BackendConfig.get(appContext)
    private val tiers = TierRepository.get(appContext)
    private val connectLock = Mutex()
    private val productDetails = mutableMapOf<String, ProductDetails>()
    @Volatile private var lastStartCheckMillis = 0L

    /** Purchase tokens the server said belong to another install (this process only). */
    private val mismatchedTokens: MutableSet<String> = java.util.concurrent.ConcurrentHashMap.newKeySet()

    private val _state = MutableStateFlow(BillingUiState())
    val state: StateFlow<BillingUiState> = _state.asStateFlow()

    private val client: BillingClient = BillingClient.newBuilder(appContext)
        .setListener { result, purchases -> onPurchasesUpdated(result, purchases) }
        .enablePendingPurchases(PendingPurchasesParams.newBuilder().enableOneTimeProducts().build())
        .enableAutoServiceReconnection()
        .build()

    fun clearNotice() = _state.update { it.copy(notice = null) }

    fun showNotice(notice: MembershipNotice) = _state.update { it.copy(notice = notice) }

    /** Connects to Google Play (once; later calls return at once while connected). */
    suspend fun connect(): Boolean = connectLock.withLock {
        if (client.isReady) return@withLock true
        _state.update { it.copy(connecting = true) }
        val result = withTimeoutOrNull(CONNECT_TIMEOUT_MS) {
            suspendCancellableCoroutine<BillingResult> { continuation ->
                client.startConnection(object : BillingClientStateListener {
                    override fun onBillingSetupFinished(result: BillingResult) {
                        if (continuation.isActive) continuation.resume(result)
                    }

                    override fun onBillingServiceDisconnected() {
                        // enableAutoServiceReconnection() reconnects on the next call.
                    }
                })
            }
        }
        val ok = result?.responseCode == BillingClient.BillingResponseCode.OK
        val unavailable = result?.responseCode == BillingClient.BillingResponseCode.BILLING_UNAVAILABLE
        _state.update { it.copy(connecting = false, billingUnavailable = unavailable) }
        if (!ok) DebugLogger.log(appContext, "Billing: connect failed (${result?.responseCode ?: "timeout"})")
        ok
    }

    /** Loads the Basic / Pro prices from Google Play. */
    suspend fun loadOffers() {
        if (!connect()) return
        _state.update { it.copy(loadingOffers = true) }
        val params = QueryProductDetailsParams.newBuilder()
            .setProductList(PlanCatalog.PRODUCTS.map {
                QueryProductDetailsParams.Product.newBuilder()
                    .setProductId(it)
                    .setProductType(BillingClient.ProductType.SUBS)
                    .build()
            })
            .build()
        val (result, details) = suspendCancellableCoroutine<Pair<BillingResult, List<ProductDetails>>> { continuation ->
            client.queryProductDetailsAsync(params) { billingResult, queryResult ->
                if (continuation.isActive) continuation.resume(billingResult to queryResult.productDetailsList.orEmpty())
            }
        }
        if (result.responseCode != BillingClient.BillingResponseCode.OK) {
            DebugLogger.log(appContext, "Billing: product query failed (${result.responseCode})")
        }
        val offers = mutableMapOf<String, PlanOffer>()
        synchronized(productDetails) {
            details.forEach { product ->
                productDetails[product.productId] = product
                PlanOffers.pick(product.productId, candidatesOf(product))?.let { offers[product.productId] = it }
            }
        }
        _state.update { it.copy(loadingOffers = false, offers = offers.ifEmpty { it.offers }) }
    }

    /**
     * Starts the Google Play purchase sheet for [productId]. Returns a notice when it couldn't be
     * started. Refuses while the server isn't configured: a purchase nobody can verify must not happen.
     */
    suspend fun launchPurchase(activity: Activity, productId: String): MembershipNotice? {
        if (!config.isConfigured) return MembershipNotice(MembershipNotice.Kind.NOT_CONFIGURED)
        // Launch promotion ("free during testing"): nothing is sold, whatever the UI shows.
        if (tiers.promoActive()) return MembershipNotice(MembershipNotice.Kind.FREE_DURING_TESTING)
        val registration = when (val r = backend.ensureRegistered()) {
            is ApiResult.Success -> r.value
            is ApiResult.Failure -> return MembershipNotice.forApiError(r.error)
        }
        if (!connect()) return MembershipNotice(if (_state.value.billingUnavailable) MembershipNotice.Kind.BILLING_UNAVAILABLE else MembershipNotice.Kind.NETWORK)
        if (synchronized(productDetails) { productDetails[productId] } == null) loadOffers()
        val product = synchronized(productDetails) { productDetails[productId] }
            ?: return MembershipNotice(MembershipNotice.Kind.PRODUCT_UNAVAILABLE)
        val offer = _state.value.offers[productId] ?: return MembershipNotice(MembershipNotice.Kind.PRODUCT_UNAVAILABLE)

        // Switching between Basic and Pro replaces the current subscription instead of adding one.
        // If Play can't tell us what is owned right now, don't guess: a plain purchase while the
        // other plan is active would leave the user with two subscriptions, both billed.
        val owned = queryPurchases()
            ?: return MembershipNotice(if (_state.value.billingUnavailable) MembershipNotice.Kind.BILLING_UNAVAILABLE else MembershipNotice.Kind.NETWORK)
        val current = owned.firstOrNull { purchase ->
            purchase.purchaseState == Purchase.PurchaseState.PURCHASED &&
                purchase.products.any { it in PlanCatalog.PRODUCTS && it != productId }
        }
        // The other plan is still waiting for payment: it can't be replaced yet, and buying this
        // one beside it would bill twice once it goes through.
        if (current == null && owned.any { purchase ->
                purchase.purchaseState == Purchase.PurchaseState.PENDING &&
                    purchase.products.any { it in PlanCatalog.PRODUCTS && it != productId }
            }
        ) {
            return MembershipNotice(MembershipNotice.Kind.PENDING)
        }
        val productParams = BillingFlowParams.ProductDetailsParams.newBuilder()
            .setProductDetails(product)
            .setOfferToken(offer.offerToken)
        val builder = BillingFlowParams.newBuilder().setObfuscatedAccountId(registration.deviceId)
        if (current != null) {
            val oldProduct = current.products.first { it in PlanCatalog.PRODUCTS }
            val upgrade = PlanCatalog.tierForProduct(productId).rank > PlanCatalog.tierForProduct(oldProduct).rank
            productParams.setSubscriptionProductReplacementParams(
                BillingFlowParams.ProductDetailsParams.SubscriptionProductReplacementParams.newBuilder()
                    .setOldProductId(oldProduct)
                    // Upgrade now (pay the difference); a downgrade starts when the paid period ends.
                    .setReplacementMode(
                        if (upgrade) {
                            BillingFlowParams.ProductDetailsParams.SubscriptionProductReplacementParams.ReplacementMode.CHARGE_PRORATED_PRICE
                        } else {
                            BillingFlowParams.ProductDetailsParams.SubscriptionProductReplacementParams.ReplacementMode.DEFERRED
                        }
                    )
                    .build()
            )
            builder.setSubscriptionUpdateParams(
                BillingFlowParams.SubscriptionUpdateParams.newBuilder().setOldPurchaseToken(current.purchaseToken).build()
            )
        }
        builder.setProductDetailsParamsList(listOf(productParams.build()))
        val result = withContext(Dispatchers.Main) { client.launchBillingFlow(activity, builder.build()) }
        if (result.responseCode == BillingClient.BillingResponseCode.ITEM_ALREADY_OWNED) {
            restore(userInitiated = false)
            return null
        }
        if (result.responseCode == BillingClient.BillingResponseCode.OK) _state.update { it.copy(busy = true, notice = null) }
        return MembershipNotice.forBillingResponse(result.responseCode)
    }

    private fun onPurchasesUpdated(result: BillingResult, purchases: List<Purchase>?) {
        when (result.responseCode) {
            BillingClient.BillingResponseCode.OK -> AppCoroutineScope.io.launch {
                purchases.orEmpty().forEach { handlePurchase(it, restore = false, announce = true) }
                _state.update { it.copy(busy = false) }
            }
            BillingClient.BillingResponseCode.USER_CANCELED -> _state.update { it.copy(busy = false) }
            BillingClient.BillingResponseCode.ITEM_ALREADY_OWNED -> AppCoroutineScope.io.launch { restore(userInitiated = false) }
            else -> _state.update { it.copy(busy = false, notice = MembershipNotice.forBillingResponse(result.responseCode)) }
        }
    }

    /**
     * Restore purchases. [userInitiated] (the button) moves a purchase made on another install to
     * this one (`restore: true`); the automatic check at app start never moves it, so two phones on
     * one Google account don't take the plan from each other.
     */
    suspend fun restore(userInitiated: Boolean) {
        if (!config.isConfigured) {
            if (userInitiated) _state.update { it.copy(notice = MembershipNotice(MembershipNotice.Kind.NOT_CONFIGURED)) }
            return
        }
        _state.update { it.copy(busy = true, notice = null) }
        try {
            val purchases = queryPurchases()
            if (purchases == null) {
                if (userInitiated) {
                    val kind = if (_state.value.billingUnavailable) MembershipNotice.Kind.BILLING_UNAVAILABLE else MembershipNotice.Kind.NETWORK
                    _state.update { it.copy(notice = MembershipNotice(kind)) }
                }
                return
            }
            val ours = purchases.filter { purchase -> purchase.products.any { it in PlanCatalog.PRODUCTS } }
            if (ours.isEmpty()) {
                // Nothing on Google Play: let the server say the tier is free (if it knows us at all).
                tiers.refresh(backend)
                _state.update { it.copy(restoreSuggested = false) }
                if (userInitiated) _state.update { it.copy(notice = MembershipNotice(MembershipNotice.Kind.NOTHING_TO_RESTORE)) }
                return
            }
            ours.forEach { handlePurchase(it, restore = userInitiated, announce = userInitiated) }
            tiers.refresh(backend)
        } finally {
            _state.update { it.copy(busy = false) }
        }
    }

    /** At app start (from the foreground, at most every 10 minutes): verify what Play reports and refresh the tier. */
    suspend fun onAppStart() {
        val now = System.currentTimeMillis()
        if (now - lastStartCheckMillis in 0 until START_CHECK_INTERVAL_MS) return
        lastStartCheckMillis = now
        if (!config.isConfigured) return
        val purchases = queryPurchases()
        val ours = purchases.orEmpty().filter { purchase -> purchase.products.any { it in PlanCatalog.PRODUCTS } }
        if (ours.isEmpty()) {
            tiers.refreshIfStale()
            return
        }
        ours.forEach { handlePurchase(it, restore = false, announce = false) }
        tiers.refresh(backend)
    }

    /**
     * The backend client had to register a new device after a 401. The plan stays with
     * [oldDeviceId] on the server, so: forget the cached tier (it no longer applies), suggest
     * Restore, and move over any Play purchase that was bought from this very install (its
     * obfuscated account id is the old device id), which can't take a plan from another phone.
     */
    fun onDeviceReRegistered(oldDeviceId: String) {
        DebugLogger.log(appContext, "Membership: server registration was reset — plan cache cleared, restoring")
        tiers.clear()
        _state.update { it.copy(restoreSuggested = true) }
        mismatchedTokens.clear()
        AppCoroutineScope.io.launch {
            val purchases = queryPurchases() ?: return@launch
            purchases
                .filter { purchase ->
                    purchase.products.any { it in PlanCatalog.PRODUCTS } &&
                        purchase.accountIdentifiers?.obfuscatedAccountId == oldDeviceId
                }
                .forEach { handlePurchase(it, restore = true, announce = false) }
            runCatching { tiers.refresh(backend) }
        }
    }

    /**
     * Deletes everything Urgent Ring's server holds for this install (DELETE /v1/devices/me: the
     * plan link, Telegram chats, a linked WhatsApp session, the send history) and forgets the
     * local token and plan. The Google Play subscription itself is not cancelled by this.
     */
    suspend fun deleteServerData(): MembershipNotice? {
        if (!config.isConfigured || !backend.hasRegistration()) {
            tiers.clear()
            return null
        }
        _state.update { it.copy(busy = true, notice = null) }
        try {
            return when (val result = retryWithBackoff(RetryPolicy.INTERACTIVE) { backend.deleteDevice() }) {
                is ApiResult.Success -> {
                    tiers.clear()
                    mismatchedTokens.clear()
                    _state.update { it.copy(restoreSuggested = false, restoreBlockedUntilMillis = 0L) }
                    // The server wipe also removed the verified number, key and inbox (Family v2):
                    // forget them here too, with the directory cache and add-requests.
                    runCatching { com.dndbypass.urgentring.locationshare.family.v2.FamilyVerification.wipeLocal(appContext) }
                    DebugLogger.log(appContext, "Membership: server data deleted")
                    null
                }
                is ApiResult.Failure -> {
                    DebugLogger.log(appContext, "Membership: delete server data failed (${result.error.detail()})")
                    MembershipNotice.forApiError(result.error)
                }
            }
        } finally {
            _state.update { it.copy(busy = false) }
        }
    }

    private suspend fun handlePurchase(purchase: Purchase, restore: Boolean, announce: Boolean) {
        val productId = purchase.products.firstOrNull { it in PlanCatalog.PRODUCTS } ?: return
        when (purchase.purchaseState) {
            Purchase.PurchaseState.PENDING -> {
                if (announce) _state.update { it.copy(notice = MembershipNotice(MembershipNotice.Kind.PENDING)) }
                return
            }
            Purchase.PurchaseState.PURCHASED -> Unit
            else -> return
        }
        // A silent check doesn't ask again about a purchase the server already said belongs to
        // another install (a second phone on the same Google account): each ask uses up the
        // verify limit and the answer won't change until the user taps Restore.
        if (!announce && !restore && purchase.purchaseToken in mismatchedTokens) {
            _state.update { it.copy(restoreSuggested = true) }
            return
        }
        val now = System.currentTimeMillis()
        if (restore && now < _state.value.restoreBlockedUntilMillis) {
            val left = ((_state.value.restoreBlockedUntilMillis - now) / 1000).toInt().coerceAtLeast(1)
            if (announce) _state.update { it.copy(notice = MembershipNotice(MembershipNotice.Kind.PURCHASE_IN_USE, retryAfterSec = left)) }
            return
        }
        val result = retryWithBackoff(RetryPolicy.INTERACTIVE) {
            backend.verifyPurchase(productId, purchase.purchaseToken, restore)
        }
        when (result) {
            is ApiResult.Success -> {
                mismatchedTokens.remove(purchase.purchaseToken)
                tiers.applyVerify(result.value)
                DebugLogger.log(appContext, "Billing: verified $productId -> ${result.value.tier.wire} (restore=$restore)")
                val kind = if (restore) MembershipNotice.Kind.RESTORED else MembershipNotice.Kind.PLAN_ACTIVE
                _state.update {
                    it.copy(
                        restoreSuggested = false,
                        restoreBlockedUntilMillis = 0L,
                        notice = if (announce && result.value.tier != Tier.FREE) MembershipNotice(kind) else it.notice
                    )
                }
            }
            is ApiResult.Failure -> {
                val error = result.error
                DebugLogger.log(appContext, "Billing: verify $productId failed (${error.detail()})")
                if (error.kind == ApiErrorKind.PURCHASE_MISMATCH) mismatchedTokens.add(purchase.purchaseToken)
                val notice = MembershipNotice.forApiError(error)
                _state.update { state ->
                    state.copy(
                        // Background checks (app start) never pop up a message the user didn't ask for.
                        notice = if (announce) notice else state.notice,
                        restoreSuggested = state.restoreSuggested || error.kind == ApiErrorKind.PURCHASE_MISMATCH,
                        restoreBlockedUntilMillis = if (error.kind == ApiErrorKind.PURCHASE_IN_USE) {
                            System.currentTimeMillis() + (error.retryAfterSec ?: DEFAULT_IN_USE_RETRY_SEC) * 1000L
                        } else {
                            state.restoreBlockedUntilMillis
                        }
                    )
                }
            }
        }
    }

    /** The account's subscriptions on Google Play, or null when Play couldn't be asked. */
    private suspend fun queryPurchases(): List<Purchase>? {
        if (!connect()) return null
        val params = QueryPurchasesParams.newBuilder().setProductType(BillingClient.ProductType.SUBS).build()
        val (result, purchases) = suspendCancellableCoroutine<Pair<BillingResult, List<Purchase>>> { continuation ->
            client.queryPurchasesAsync(params) { billingResult, list ->
                if (continuation.isActive) continuation.resume(billingResult to list)
            }
        }
        if (result.responseCode != BillingClient.BillingResponseCode.OK) return null
        _state.update { state ->
            state.copy(ownedProducts = purchases.filter { it.purchaseState == Purchase.PurchaseState.PURCHASED }
                .flatMap { it.products }.filter { it in PlanCatalog.PRODUCTS }.toSet())
        }
        return purchases
    }

    private fun candidatesOf(product: ProductDetails): List<OfferCandidate> =
        product.subscriptionOfferDetails.orEmpty().map { offer ->
            OfferCandidate(
                offerId = offer.offerId,
                offerToken = offer.offerToken,
                phases = offer.pricingPhases.pricingPhaseList.map {
                    PricingPhaseInfo(it.formattedPrice, it.billingPeriod, it.priceAmountMicros, it.recurrenceMode)
                }
            )
        }

    companion object {
        private const val CONNECT_TIMEOUT_MS = 15_000L
        private const val START_CHECK_INTERVAL_MS = 10 * 60_000L
        private const val DEFAULT_IN_USE_RETRY_SEC = 15 * 60

        @Volatile
        private var instance: BillingManager? = null

        fun get(context: Context): BillingManager = instance ?: synchronized(this) {
            instance ?: BillingManager(context).also { instance = it }
        }
    }
}
