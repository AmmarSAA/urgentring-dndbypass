package com.dndbypass.urgentring.ui.plans

import android.app.Activity
import android.app.Application
import androidx.lifecycle.AndroidViewModel
import androidx.lifecycle.viewModelScope
import com.dndbypass.urgentring.backend.BackendClient
import com.dndbypass.urgentring.backend.BackendConfig
import com.dndbypass.urgentring.backend.Tier
import com.dndbypass.urgentring.billing.BillingManager
import com.dndbypass.urgentring.billing.BillingUiState
import com.dndbypass.urgentring.billing.MembershipState
import com.dndbypass.urgentring.billing.TierRepository
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.launch

class PlansViewModel(app: Application) : AndroidViewModel(app) {
    private val billing = BillingManager.get(app)
    private val tiers = TierRepository.get(app)

    val billingState: StateFlow<BillingUiState> = billing.state
    val membership: StateFlow<MembershipState> = tiers.state
    val configured: Boolean get() = BackendConfig.get(getApplication()).isConfigured

    fun effectiveTier(): Tier = tiers.effectiveTier()

    /** Prices from Google Play and the plan from the server. Called when the screen opens. */
    fun load() {
        viewModelScope.launch {
            billing.loadOffers()
            // Not registered yet: only ask which features are switched on, so none is advertised in vain.
            if (configured) runCatching { if (tiers.refresh() == null) tiers.refreshFeatures() }
        }
    }

    fun purchase(activity: Activity, productId: String) {
        viewModelScope.launch {
            billing.clearNotice()
            val notice = billing.launchPurchase(activity, productId)
            if (notice != null) billing.showNotice(notice)
        }
    }

    fun restore() {
        viewModelScope.launch { billing.restore(userInitiated = true) }
    }

    fun clearNotice() = billing.clearNotice()

    /** DELETE /v1/devices/me; [onDeleted] runs only when the server data is gone. */
    fun deleteServerData(onDeleted: () -> Unit) {
        viewModelScope.launch {
            val notice = billing.deleteServerData()
            if (notice == null) onDeleted() else billing.showNotice(notice)
        }
    }

    /** Whether this install has anything on the server to delete. */
    val hasServerData: Boolean get() = BackendClient.get(getApplication()).hasRegistration()
}
