package com.dndbypass.urgentring.ui.family

import android.app.Application
import androidx.annotation.StringRes
import androidx.lifecycle.AndroidViewModel
import androidx.lifecycle.viewModelScope
import com.dndbypass.urgentring.R
import com.dndbypass.urgentring.data.AppDatabase
import com.dndbypass.urgentring.data.DebugLogger
import com.dndbypass.urgentring.data.FamilyPairing
import com.dndbypass.urgentring.data.PhoneNumberNormalizer
import com.dndbypass.urgentring.data.SettingsRepository
import com.dndbypass.urgentring.locationshare.family.FamilyCrypto
import com.dndbypass.urgentring.locationshare.family.FamilyListener
import com.dndbypass.urgentring.locationshare.family.FamilyMessage
import com.dndbypass.urgentring.locationshare.family.FamilyPairingRepository
import com.dndbypass.urgentring.locationshare.family.FamilyPublisher
import com.dndbypass.urgentring.locationshare.family.NtfyClient
import com.dndbypass.urgentring.locationshare.family.PairingInvite
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.flow.stateIn
import kotlinx.coroutines.launch

enum class PairingRole { SHOW, SCAN }

/** Where the user is in the pairing flow. */
sealed interface PairingStep {
    data object Idle : PairingStep

    /** The consent screen: pairing is the consent to automatic sending. */
    data class Consent(val role: PairingRole) : PairingStep

    /** Showing phone: who is this pairing with? */
    data object EnterPeer : PairingStep

    data class Showing(val invite: PairingInvite, val peerName: String, val peerNumber: String) : PairingStep

    data object Scan : PairingStep

    data class ConfirmScanned(val invite: PairingInvite) : PairingStep

    data class Done(val peerName: String, val confirmed: Boolean, val relayUnreachable: Boolean) : PairingStep
}

class FamilyViewModel(app: Application) : AndroidViewModel(app) {
    private val repository = FamilyPairingRepository.get(app)
    private val settings = SettingsRepository(app)

    val pairings: StateFlow<List<FamilyPairing>> = repository.pairings
        .map { it.orEmpty() }
        .stateIn(viewModelScope, SharingStarted.WhileSubscribed(5000), emptyList())
    val contacts = AppDatabase.get(app).locationShareContactDao().observeAll()
        .stateIn(viewModelScope, SharingStarted.WhileSubscribed(5000), emptyList())
    val senderName = settings.locationSenderName
        .stateIn(viewModelScope, SharingStarted.WhileSubscribed(5000), "")
    val server = settings.familyServer
        .stateIn(viewModelScope, SharingStarted.WhileSubscribed(5000), SettingsRepository.DEFAULT_FAMILY_SERVER)
    val disclosureAccepted = settings.locationDisclosureAccepted
        .stateIn(viewModelScope, SharingStarted.WhileSubscribed(5000), false)
    val locationShareEnabled = settings.locationShareEnabled
        .stateIn(viewModelScope, SharingStarted.WhileSubscribed(5000), false)
    val listenerRunning: StateFlow<Boolean> = FamilyListener.serviceRunning

    private val _step = MutableStateFlow<PairingStep>(PairingStep.Idle)
    val step: StateFlow<PairingStep> = _step

    private val _error = MutableStateFlow<Int?>(null)

    /** A string resource to show under the current step, or null. */
    val error: StateFlow<Int?> = _error

    private var waitJob: Job? = null

    init {
        // Opening the screen is a good moment to (re)start the listener: the app is in front.
        viewModelScope.launch { FamilyListener.sync(app) }
    }

    fun begin(role: PairingRole) {
        _error.value = null
        _step.value = PairingStep.Consent(role)
    }

    /** The user agreed on the consent screen (and the location disclosure is accepted). */
    fun consentGiven(role: PairingRole) {
        _error.value = null
        _step.value = if (role == PairingRole.SHOW) PairingStep.EnterPeer else PairingStep.Scan
    }

    fun acceptDisclosure() {
        viewModelScope.launch { settings.setLocationDisclosureAccepted(true) }
    }

    fun cancel() {
        waitJob?.cancel()
        waitJob = null
        _error.value = null
        _step.value = PairingStep.Idle
    }

    fun setSenderName(value: String) {
        viewModelScope.launch { settings.setLocationSenderName(value) }
    }

    /** Showing phone: validates who it is for, then creates the invite and waits for their hello. */
    fun showCode(peerName: String, rawNumber: String) {
        val name = peerName.trim().take(PairingInvite.MAX_NAME_LENGTH)
        val number = validate(name, rawNumber) ?: return
        viewModelScope.launch {
            val invite = PairingInvite(
                server = settings.familyServerNow(),
                topic = FamilyCrypto.newTopic(),
                key = FamilyCrypto.newKey(),
                name = settings.locationSenderNameNow().take(PairingInvite.MAX_NAME_LENGTH)
            )
            val showing = PairingStep.Showing(invite, name, number)
            _step.value = showing
            waitJob?.cancel()
            waitJob = launch { waitForHello(showing) }
        }
    }

    /** The other phone said it scanned the code, but no confirmation arrived (e.g. no internet). */
    fun finishWithoutConfirmation() {
        val showing = _step.value as? PairingStep.Showing ?: return
        waitJob?.cancel()
        viewModelScope.launch {
            repository.savePairing(showing.invite, showing.peerName, showing.peerNumber, confirmed = false)
            _step.value = PairingStep.Done(showing.peerName, confirmed = false, relayUnreachable = false)
        }
    }

    fun onScanned(text: String?) {
        val invite = PairingInvite.decode(text)
        if (invite == null) {
            _error.value = R.string.family_scan_invalid
            return
        }
        if (repositoryHasTopic(invite.topic)) {
            _error.value = R.string.family_scan_already_paired
            return
        }
        _error.value = null
        _step.value = PairingStep.ConfirmScanned(invite)
    }

    /** Scanning phone: saves the pairing and says hello so the showing phone can finish. */
    fun confirmScanned(peerName: String, rawNumber: String) {
        val scanned = _step.value as? PairingStep.ConfirmScanned ?: return
        val name = peerName.trim().take(PairingInvite.MAX_NAME_LENGTH)
        val number = validate(name, rawNumber) ?: return
        viewModelScope.launch {
            repository.savePairing(scanned.invite, name, number, confirmed = true)
            val reached = try {
                FamilyPublisher.publish(
                    getApplication(),
                    scanned.invite.server,
                    scanned.invite.topic,
                    scanned.invite.key,
                    FamilyMessage.Kind.HELLO
                )
                true
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                DebugLogger.log(getApplication(), "Family: hello not sent (${e.javaClass.simpleName})")
                false
            }
            _step.value = PairingStep.Done(name, confirmed = true, relayUnreachable = !reached)
        }
    }

    fun done() = cancel()

    fun setSendEnabled(pairing: FamilyPairing, enabled: Boolean) {
        viewModelScope.launch { repository.setSendEnabled(pairing.peerNormalizedNumber, pairing.peerName, enabled) }
    }

    fun setReceiveEnabled(pairing: FamilyPairing, enabled: Boolean) {
        viewModelScope.launch { repository.setReceiveEnabled(pairing.topic, enabled) }
    }

    fun unpair(pairing: FamilyPairing) {
        viewModelScope.launch { repository.unpair(pairing, tellPeer = true) }
    }

    /** Returns false if [raw] isn't a usable https server URL. Blank resets to ntfy.sh. */
    fun setServer(raw: String): Boolean {
        if (raw.isBlank()) {
            viewModelScope.launch { settings.setFamilyServer("") }
            return true
        }
        val normalized = PairingInvite.normalizeServer(raw) ?: return false
        viewModelScope.launch { settings.setFamilyServer(normalized) }
        return true
    }

    private fun repositoryHasTopic(topic: String) = pairings.value.any { it.topic == topic }

    private fun validate(name: String, rawNumber: String): String? {
        if (name.isBlank()) {
            _error.value = R.string.family_error_name
            return null
        }
        val number = PhoneNumberNormalizer.normalize(rawNumber)
        if (number == null) {
            _error.value = R.string.family_error_number
            return null
        }
        _error.value = null
        return number
    }

    private suspend fun waitForHello(showing: PairingStep.Showing) {
        val invite = showing.invite
        val myId = settings.familyDeviceId()
        val since = System.currentTimeMillis() / 1000 - 5
        var backoffMs = 3_000L
        while (_step.value == showing) {
            try {
                NtfyClient.stream(invite.server, listOf(invite.topic), since, onConnected = { setError(null) }) { event ->
                    val plaintext = FamilyCrypto.open(invite.key, event.message, invite.topic) ?: return@stream
                    val message = FamilyMessage.decode(plaintext.toString(Charsets.UTF_8)) ?: return@stream
                    if (message.kind == FamilyMessage.Kind.HELLO && message.from != myId && _step.value == showing) {
                        // Saved outside this job, which is cancelled right after.
                        viewModelScope.launch {
                            repository.savePairing(invite, showing.peerName, showing.peerNumber, confirmed = true)
                            _step.value = PairingStep.Done(showing.peerName, confirmed = true, relayUnreachable = false)
                        }
                        waitJob?.cancel()
                    }
                }
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                setError(R.string.family_waiting_offline)
            }
            delay(backoffMs)
            backoffMs = (backoffMs * 2).coerceAtMost(30_000L)
        }
    }

    private fun setError(@StringRes res: Int?) {
        _error.value = res
    }
}
