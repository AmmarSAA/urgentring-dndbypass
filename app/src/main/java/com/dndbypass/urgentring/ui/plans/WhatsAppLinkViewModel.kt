package com.dndbypass.urgentring.ui.plans

import android.app.Application
import android.os.SystemClock
import androidx.lifecycle.AndroidViewModel
import androidx.lifecycle.viewModelScope
import com.dndbypass.urgentring.backend.ApiErrorKind
import com.dndbypass.urgentring.backend.ApiResult
import com.dndbypass.urgentring.backend.BackendClient
import com.dndbypass.urgentring.backend.OwnNumber
import com.dndbypass.urgentring.backend.Tier
import com.dndbypass.urgentring.backend.WhatsAppLinkState
import com.dndbypass.urgentring.billing.LinkFormat
import com.dndbypass.urgentring.billing.MembershipNotice
import com.dndbypass.urgentring.billing.TierRepository
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.flow.stateIn
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch

data class WhatsAppLinkUiState(
    val loading: Boolean = true,
    val busy: Boolean = false,
    val status: WhatsAppLinkState = WhatsAppLinkState.NONE,
    val phoneMasked: String? = null,
    val pairingCode: String? = null,
    /** SystemClock.elapsedRealtime() when the code arrived, and its lifetime then. */
    val codeReceivedAtElapsed: Long = 0L,
    val codeExpiresInSec: Int = 0,
    val notice: MembershipNotice? = null,
    /** The last POST failed with 409: a link exists or is half done; offer "Start over". */
    val conflict: Boolean = false
)

/** Link my WhatsApp (Pro): phone number -> pairing code (shown like an OTP) -> poll until open. */
class WhatsAppLinkViewModel(app: Application) : AndroidViewModel(app) {
    private val client = BackendClient.get(app)
    private val tiers = TierRepository.get(app)
    private val _state = MutableStateFlow(WhatsAppLinkUiState())
    val state: StateFlow<WhatsAppLinkUiState> = _state.asStateFlow()
    private var pollJob: Job? = null

    val tierAllows: Boolean get() = tiers.effectiveTier().includes(Tier.PRO)

    /** False when the server owner switched own-number linking off (GET /v1/me `features.waOwnLink`). */
    val featureOn: Boolean get() = tiers.state.value.serverFeatures.waOwnLink

    /** [featureOn] as observed state, so a /v1/me refresh from anywhere updates the open screen. */
    val featureOnState: StateFlow<Boolean> = tiers.state
        .map { it.serverFeatures.waOwnLink }
        .distinctUntilChanged()
        .stateIn(viewModelScope, SharingStarted.Eagerly, featureOn)

    init {
        if (tierAllows) {
            viewModelScope.launch {
                loadStatus()
                _state.update { it.copy(loading = false) }
                if (_state.value.status in ACTIVE_PAIRING) startPolling()
            }
        } else {
            _state.update { it.copy(loading = false) }
        }
    }

    /** POST /v1/whatsapp/link with an E.164 number; false (nothing sent) if it isn't one. */
    fun requestCode(input: String): Boolean {
        val number = LinkFormat.toE164(input) ?: return false
        viewModelScope.launch {
            _state.update { it.copy(busy = true, notice = null, conflict = false) }
            when (val result = client.startWhatsAppLink(number)) {
                is ApiResult.Success -> {
                    _state.update {
                        it.copy(
                            busy = false,
                            status = WhatsAppLinkState.PAIRING,
                            pairingCode = result.value.pairingCode,
                            codeReceivedAtElapsed = SystemClock.elapsedRealtime(),
                            codeExpiresInSec = result.value.expiresInSec
                        )
                    }
                    startPolling()
                }
                is ApiResult.Failure -> {
                    // Switched off since the last refresh: learn it, so the screen stops offering it.
                    if (result.error.kind == ApiErrorKind.FEATURE_DISABLED) runCatching { tiers.refresh(client) }
                    _state.update {
                        it.copy(
                            busy = false,
                            notice = MembershipNotice.forApiError(result.error),
                            conflict = result.error.kind == ApiErrorKind.CONFLICT
                        )
                    }
                }
            }
        }
        return true
    }

    /** DELETE /v1/whatsapp/link: logs the server out of WhatsApp and wipes the session. */
    fun unlink() {
        pollJob?.cancel()
        viewModelScope.launch {
            _state.update { it.copy(busy = true, notice = null) }
            when (val result = client.deleteWhatsAppLink()) {
                is ApiResult.Success -> {
                    _state.update {
                        it.copy(status = WhatsAppLinkState.NONE, phoneMasked = null, pairingCode = null, conflict = false)
                    }
                    tiers.applyWhatsAppOwn(null)
                }
                is ApiResult.Failure -> _state.update { it.copy(notice = MembershipNotice.forApiError(result.error)) }
            }
            _state.update { it.copy(busy = false) }
        }
    }

    /** After the code expired, or to replace a half-finished link. */
    fun startOver() {
        pollJob?.cancel()
        _state.update { it.copy(pairingCode = null, status = WhatsAppLinkState.NONE, notice = null) }
        if (_state.value.conflict) unlink()
    }

    /** GET every 3 s while pairing; stops at a final state, or a while after the code ran out. */
    private fun startPolling() {
        pollJob?.cancel()
        pollJob = viewModelScope.launch {
            for (poll in 1..MAX_POLLS) {
                delay(POLL_INTERVAL_MS)
                val status = loadStatus() ?: continue
                if (status !in ACTIVE_PAIRING) break
                val s = _state.value
                val left = LinkFormat.remainingSec(s.codeReceivedAtElapsed, s.codeExpiresInSec, SystemClock.elapsedRealtime())
                // The server reports "expired" itself; stop asking if it somehow never does.
                if (s.pairingCode != null && left == 0L &&
                    SystemClock.elapsedRealtime() - s.codeReceivedAtElapsed > s.codeExpiresInSec * 1000L + GRACE_MS
                ) {
                    _state.update { it.copy(status = WhatsAppLinkState.EXPIRED) }
                    break
                }
            }
        }
    }

    private suspend fun loadStatus(): WhatsAppLinkState? = when (val result = client.whatsAppLinkStatus()) {
        is ApiResult.Success -> {
            val status = result.value.status
            _state.update {
                it.copy(
                    status = status,
                    phoneMasked = result.value.phoneMasked,
                    pairingCode = if (status in ACTIVE_PAIRING || status == WhatsAppLinkState.EXPIRED) it.pairingCode else null
                )
            }
            tiers.applyWhatsAppOwn(
                if (status == WhatsAppLinkState.NONE) null else OwnNumber(status, result.value.phoneMasked)
            )
            status
        }
        is ApiResult.Failure -> {
            _state.update { it.copy(notice = MembershipNotice.forApiError(result.error)) }
            null
        }
    }

    private companion object {
        const val POLL_INTERVAL_MS = 3_000L
        const val GRACE_MS = 30_000L

        /** About 10 minutes of polling at most. */
        const val MAX_POLLS = 200
        val ACTIVE_PAIRING = setOf(WhatsAppLinkState.PAIRING, WhatsAppLinkState.CONNECTING)
    }
}
