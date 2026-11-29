package com.dndbypass.urgentring.ui.family

import android.app.Application
import androidx.annotation.PluralsRes
import androidx.annotation.StringRes
import androidx.lifecycle.AndroidViewModel
import androidx.lifecycle.viewModelScope
import com.dndbypass.urgentring.R
import com.dndbypass.urgentring.backend.ApiErrorKind
import com.dndbypass.urgentring.backend.BackendConfig
import com.dndbypass.urgentring.backend.FamilyErrorCode
import com.dndbypass.urgentring.data.AppDatabase
import com.dndbypass.urgentring.data.FamilyPeer
import com.dndbypass.urgentring.data.FamilyRequest
import com.dndbypass.urgentring.data.LocationShareContact
import com.dndbypass.urgentring.data.PhoneNumberNormalizer
import com.dndbypass.urgentring.data.SettingsRepository
import com.dndbypass.urgentring.locationshare.channel.ChannelAvailability
import com.dndbypass.urgentring.locationshare.channel.ChannelGates
import com.dndbypass.urgentring.locationshare.channel.LocationChannelRegistry
import com.dndbypass.urgentring.locationshare.channel.LocationChannelType
import com.dndbypass.urgentring.locationshare.family.FamilyListener
import com.dndbypass.urgentring.locationshare.family.v2.FamilyDirectory
import com.dndbypass.urgentring.locationshare.family.v2.FamilyIdentity
import com.dndbypass.urgentring.locationshare.family.v2.FamilyMembers
import com.dndbypass.urgentring.locationshare.family.v2.FamilyOutcome
import com.dndbypass.urgentring.locationshare.family.v2.FamilyRequests
import com.dndbypass.urgentring.locationshare.family.v2.FamilyVerification
import com.dndbypass.urgentring.locationshare.family.v2.IdentityState
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.stateIn
import kotlinx.coroutines.launch

/** A message for the UI: a string (or plural) resource and its arguments. */
data class UiText(
    @StringRes val res: Int = 0,
    val args: List<Any> = emptyList(),
    @PluralsRes val plural: Int = 0,
    val quantity: Int = 0
)

/** "Add family member": who it is and what checking their number found. */
data class AddCandidate(
    val name: String?,
    val number: String,
    /** This phone's number is verified, so the directory could be asked. */
    val checked: Boolean,
    val isAppUser: Boolean,
    val whatsAppUsable: Boolean,
    val alreadyListed: Boolean
)

/**
 * Family v2 on the Family screen: this install's verified number, the family list (Location
 * sharing contacts with an automatic way of sending), add-requests in both directions, and
 * "Receive family alerts". QR pairing stays in [FamilyViewModel].
 */
class FamilyV2ViewModel(app: Application) : AndroidViewModel(app) {
    private val identity = FamilyIdentity.get(app)
    private val directory = FamilyDirectory.get(app)
    private val settings = SettingsRepository(app)
    private val db = AppDatabase.get(app)

    /** The backend is set up in this build (otherwise number verification can't work). */
    val available: Boolean = BackendConfig.get(app).isConfigured

    val identityState: StateFlow<IdentityState> = identity.state
    val pending: StateFlow<IdentityState.Pending?> = identity.pending
    val inboxAlerts: StateFlow<Boolean> = identity.inboxAlerts
    val peers: StateFlow<Map<String, FamilyPeer>?> = directory.peers
    val requests: StateFlow<List<FamilyRequest>> = db.familyRequestDao().observeAll()
        .stateIn(viewModelScope, SharingStarted.WhileSubscribed(5000), emptyList())
    val contacts: StateFlow<List<LocationShareContact>> = db.locationShareContactDao().observeAll()
        .stateIn(viewModelScope, SharingStarted.WhileSubscribed(5000), emptyList())
    val disclosureAccepted = settings.locationDisclosureAccepted
        .stateIn(viewModelScope, SharingStarted.WhileSubscribed(5000), false)

    private val _busy = MutableStateFlow(false)
    val busy: StateFlow<Boolean> = _busy

    /** An error (or result) for the dialog that is open; null = none. */
    private val _message = MutableStateFlow<UiText?>(null)
    val message: StateFlow<UiText?> = _message

    /** A one-off notice for the screen (snackbar-like text under the cards). */
    private val _notice = MutableStateFlow<UiText?>(null)
    val notice: StateFlow<UiText?> = _notice

    private val _candidate = MutableStateFlow<AddCandidate?>(null)
    val candidate: StateFlow<AddCandidate?> = _candidate

    /** After accepting a request: offer to ask them back ("share both ways"). */
    private val _askBack = MutableStateFlow<FamilyRequest?>(null)
    val askBack: StateFlow<FamilyRequest?> = _askBack

    /** Set when "Ask to be added" succeeded, so the dialog can close. */
    private val _askSent = MutableStateFlow(0)
    val askSent: StateFlow<Int> = _askSent

    init {
        refresh()
    }

    /** Screen opened or resumed: identity, requests and the listed numbers (24 h cache). */
    fun refresh() {
        viewModelScope.launch {
            if (!identity.isVerified) return@launch
            runCatching { FamilyVerification.refresh(getApplication()) }
            runCatching { FamilyRequests.sync(getApplication()) }
            runCatching { directory.lookup(FamilyVerification.locationShareNumbers(getApplication())) }
        }
    }

    fun clearMessage() {
        _message.value = null
    }

    fun clearNotice() {
        _notice.value = null
    }

    // ---- Verification ---------------------------------------------------------------------

    fun startVerification(rawNumber: String) = launchBusy {
        val outcome = FamilyVerification.start(getApplication(), rawNumber)
        _message.value = if (outcome is FamilyOutcome.Failed) textFor(outcome) else null
    }

    fun confirmCode(code: String, onDone: () -> Unit) = launchBusy {
        if (code.count { it.isDigit() } != CODE_LENGTH) {
            _message.value = UiText(R.string.family_error_code_length)
            return@launchBusy
        }
        val outcome = FamilyVerification.confirm(getApplication(), code, inboxAlerts = identity.inboxAlertsEnabled)
        if (outcome is FamilyOutcome.Failed) {
            _message.value = textFor(outcome)
        } else {
            _message.value = null
            _notice.value = UiText(R.string.family_verify_done)
            onDone()
        }
    }

    fun cancelVerification() {
        FamilyVerification.cancelPending(getApplication())
        _message.value = null
    }

    fun removeNumber() = launchBusy {
        val outcome = FamilyVerification.remove(getApplication())
        _notice.value = if (outcome is FamilyOutcome.Failed) textFor(outcome) else UiText(R.string.family_verify_removed)
    }

    fun setInboxAlerts(enabled: Boolean) {
        identity.inboxAlertsEnabled = enabled
        viewModelScope.launch { FamilyListener.sync(getApplication()) }
    }

    // ---- Family list ------------------------------------------------------------------------

    /** Checks a number before adding it: is it a verified Urgent Ring user? (Only this number is looked up.) */
    fun checkMember(name: String?, rawNumber: String) = launchBusy {
        val number = PhoneNumberNormalizer.normalize(rawNumber)
        if (number == null) {
            _message.value = UiText(R.string.family_error_number)
            return@launchBusy
        }
        _message.value = null
        val verified = identity.isVerified
        val peer = if (verified) directory.lookup(listOf(number), force = true)[number] else null
        val waAvailable = ChannelGates.current.isAllowed(LocationChannelType.WHATSAPP_SERVER) &&
            LocationChannelRegistry.availability(getApplication(), LocationChannelType.WHATSAPP_SERVER, number) == ChannelAvailability.Available
        _candidate.value = AddCandidate(
            name = name?.trim()?.takeIf { it.isNotEmpty() },
            number = number,
            checked = verified && peer != null && peer.lastLookupMillis > 0,
            isAppUser = peer?.isAppUser == true,
            whatsAppUsable = waAvailable,
            alreadyListed = db.locationShareContactDao().find(number) != null
        )
    }

    fun dismissCandidate() {
        _candidate.value = null
    }

    /** Adds the checked person to the Location sharing list with the default ways (FamilyMembers.defaultChannels). */
    fun addCandidate() = launchBusy {
        val c = _candidate.value ?: return@launchBusy
        val defaults = FamilyMembers.defaultChannels(c.isAppUser, c.whatsAppUsable)
        FamilyRequests.addToSharingList(getApplication(), c.number, c.name) { existing ->
            FamilyMembers.mergedChannels(existing, defaults)
        }
        // Their alerts to me are expected now too.
        if (c.isAppUser) directory.setTrust(c.number, FamilyPeer.TRUST_ALLOWED)
        _candidate.value = null
        _notice.value = UiText(R.string.family_added, listOf(c.name ?: c.number))
    }

    fun acknowledgeKeyChange(number: String) {
        viewModelScope.launch { directory.clearKeyChanged(number) }
    }

    fun acceptDisclosure() {
        viewModelScope.launch { settings.setLocationDisclosureAccepted(true) }
    }

    // ---- Requests -----------------------------------------------------------------------------

    fun ask(rawNumber: String, name: String?, note: String?) = launchBusy {
        val number = PhoneNumberNormalizer.normalize(rawNumber)
        if (number == null) {
            _message.value = UiText(R.string.family_error_number)
            return@launchBusy
        }
        val outcome = FamilyRequests.ask(getApplication(), number, name?.trim()?.takeIf { it.isNotEmpty() }, note)
        if (outcome is FamilyOutcome.Failed) {
            _message.value = textFor(outcome, forRequest = true)
        } else {
            _message.value = null
            _notice.value = UiText(R.string.family_ask_sent, listOf(name?.takeIf { it.isNotBlank() } ?: number))
            _askSent.value++
        }
    }

    fun accept(request: FamilyRequest) = launchBusy {
        when (val result = FamilyRequests.accept(getApplication(), request.requestId, fromApp = true)) {
            FamilyRequests.AcceptResult.Accepted -> {
                _notice.value = UiText(R.string.family_request_accepted_here, listOf(request.peerName ?: request.peerNormalizedNumber))
                // Share both ways? Only offered if I don't already have a request out to them.
                val alreadyAsked = requests.value.any {
                    it.direction == FamilyRequest.DIR_OUT && it.peerNormalizedNumber == request.peerNormalizedNumber &&
                        (it.state == "pending" || it.state == "accepted")
                }
                if (!alreadyAsked && identity.isVerified) _askBack.value = request
            }
            FamilyRequests.AcceptResult.NeedsApp -> Unit
            is FamilyRequests.AcceptResult.Failed -> _notice.value = textFor(result.outcome as FamilyOutcome.Failed)
        }
    }

    fun dismissAskBack() {
        _askBack.value = null
    }

    fun askBack() = launchBusy {
        val request = _askBack.value ?: return@launchBusy
        _askBack.value = null
        val outcome = FamilyRequests.ask(getApplication(), request.peerNormalizedNumber, request.peerName, null)
        _notice.value = if (outcome is FamilyOutcome.Failed) {
            textFor(outcome, forRequest = true)
        } else {
            UiText(R.string.family_ask_sent, listOf(request.peerName ?: request.peerNormalizedNumber))
        }
    }

    fun decline(request: FamilyRequest, block: Boolean) = launchBusy {
        val outcome = FamilyRequests.decline(getApplication(), request.requestId, block)
        if (outcome is FamilyOutcome.Failed) _notice.value = textFor(outcome)
    }

    fun cancelRequest(request: FamilyRequest) = launchBusy {
        val outcome = FamilyRequests.cancel(getApplication(), request.requestId)
        if (outcome is FamilyOutcome.Failed) _notice.value = textFor(outcome)
    }

    private fun launchBusy(block: suspend () -> Unit) {
        if (_busy.value) return
        _busy.value = true
        viewModelScope.launch {
            try {
                block()
            } finally {
                _busy.value = false
            }
        }
    }

    companion object {
        const val CODE_LENGTH = 6

        /** The message for a failed step (every error code of FAMILY_V2.md 1.11, plus local reasons). */
        fun textFor(failed: FamilyOutcome.Failed, forRequest: Boolean = false): UiText {
            val rateLimited = UiText(if (forRequest) R.string.family_request_rate_limited else R.string.family_error_rate_limited)
            failed.localReason?.let { reason ->
                return UiText(
                    when (reason) {
                        FamilyOutcome.LocalReason.BAD_NUMBER -> R.string.family_error_bad_number
                        FamilyOutcome.LocalReason.NO_CODE_PENDING -> R.string.family_error_otp_expired
                        FamilyOutcome.LocalReason.KEYSTORE -> R.string.family_error_keystore
                        FamilyOutcome.LocalReason.NOT_VERIFIED -> R.string.family_error_not_verified
                        FamilyOutcome.LocalReason.NOT_APP_USER -> R.string.family_request_not_user
                        FamilyOutcome.LocalReason.ALREADY_ASKED -> R.string.family_request_exists
                    }
                )
            }
            val error = failed.error ?: return UiText(R.string.family_error_generic)
            return when (error.code) {
                FamilyErrorCode.OTP_INVALID -> error.attemptsLeft?.let {
                    UiText(plural = R.plurals.family_error_otp_invalid, quantity = it, args = listOf(it))
                } ?: UiText(R.string.family_error_otp_wrong)
                FamilyErrorCode.OTP_EXPIRED, FamilyErrorCode.NOT_FOUND -> UiText(R.string.family_error_otp_expired)
                FamilyErrorCode.OTP_LOCKED -> UiText(R.string.family_error_otp_locked)
                FamilyErrorCode.DELIVERY_BLOCKED -> UiText(R.string.family_error_delivery_blocked)
                FamilyErrorCode.NOT_ON_WHATSAPP -> UiText(R.string.family_error_not_on_whatsapp)
                FamilyErrorCode.DELIVERY_UNAVAILABLE -> UiText(R.string.family_error_delivery_unavailable)
                FamilyErrorCode.REQUEST_EXISTS -> UiText(R.string.family_request_exists)
                FamilyErrorCode.NOT_VERIFIED -> UiText(R.string.family_error_not_verified)
                FamilyErrorCode.FEATURE_DISABLED -> UiText(R.string.family_error_feature_disabled)
                FamilyErrorCode.RATE_LIMITED -> rateLimited
                FamilyErrorCode.KEY_MISMATCH -> UiText(R.string.family_error_generic)
                else -> when (error.kind) {
                    ApiErrorKind.NETWORK -> UiText(R.string.family_error_network)
                    ApiErrorKind.NOT_CONFIGURED -> UiText(R.string.family_verify_unavailable)
                    ApiErrorKind.FEATURE_DISABLED, ApiErrorKind.UNAVAILABLE -> UiText(R.string.family_error_feature_disabled)
                    ApiErrorKind.RATE_LIMITED -> rateLimited
                    else -> UiText(R.string.family_error_generic)
                }
            }
        }
    }
}
