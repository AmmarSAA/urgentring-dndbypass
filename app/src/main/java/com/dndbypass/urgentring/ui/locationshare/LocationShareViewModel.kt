package com.dndbypass.urgentring.ui.locationshare

import android.app.Application
import androidx.lifecycle.AndroidViewModel
import androidx.lifecycle.viewModelScope
import com.dndbypass.urgentring.data.AppDatabase
import com.dndbypass.urgentring.data.LocationShareContact
import com.dndbypass.urgentring.data.PhoneNumberNormalizer
import com.dndbypass.urgentring.data.SettingsRepository
import com.dndbypass.urgentring.locationshare.LocationShareManager
import com.dndbypass.urgentring.locationshare.channel.ChannelSetCodec
import com.dndbypass.urgentring.locationshare.channel.LocationChannelType
import com.dndbypass.urgentring.locationshare.family.FamilyPairingRepository
import com.dndbypass.urgentring.locationshare.family.v2.FamilyDirectory
import com.dndbypass.urgentring.locationshare.family.v2.FamilyIdentity
import com.dndbypass.urgentring.locationshare.family.v2.IdentityState
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.flow.stateIn
import kotlinx.coroutines.launch

class LocationShareViewModel(app: Application) : AndroidViewModel(app) {
    private val settings = SettingsRepository(app)
    private val dao = AppDatabase.get(app).locationShareContactDao()

    val enabled = settings.locationShareEnabled
        .stateIn(viewModelScope, SharingStarted.WhileSubscribed(5000), false)
    val smsEnabled = settings.locationShareSms
        .stateIn(viewModelScope, SharingStarted.WhileSubscribed(5000), true)
    val whatsAppEnabled = settings.locationShareWhatsApp
        .stateIn(viewModelScope, SharingStarted.WhileSubscribed(5000), false)
    /** "Also after missed WhatsApp calls". */
    val whatsAppCallsShare = settings.locationShareWhatsAppCalls
        .stateIn(viewModelScope, SharingStarted.WhileSubscribed(5000), true)
    /** WhatsApp ring-through (Home): the listener that notices missed WhatsApp calls only runs while it is on. */
    val whatsAppRingThrough = settings.whatsAppCallsEnabled
        .stateIn(viewModelScope, SharingStarted.WhileSubscribed(5000), false)
    /** The current disclosure (covers automatic sending). */
    val disclosureAccepted = settings.locationDisclosureAccepted
        .stateIn(viewModelScope, SharingStarted.WhileSubscribed(5000), false)

    /** Any version, including v0.2.0's (tap-to-send only): enough to keep tap-to-send and to withdraw. */
    val consentAnyVersion = settings.locationConsentAnyVersion
        .stateIn(viewModelScope, SharingStarted.WhileSubscribed(5000), false)
    val consentOutdated = settings.locationConsentOutdated
        .stateIn(viewModelScope, SharingStarted.WhileSubscribed(5000), false)
    val senderName = settings.locationSenderName
        .stateIn(viewModelScope, SharingStarted.WhileSubscribed(5000), "")
    val contacts = dao.observeAll()
        .stateIn(viewModelScope, SharingStarted.WhileSubscribed(5000), emptyList())
    val familyPairings = FamilyPairingRepository.get(app).pairings
        .map { it.orEmpty() }
        .stateIn(viewModelScope, SharingStarted.WhileSubscribed(5000), emptyList())

    /** Family v2: this install's number is verified (the "Urgent Ring app" channel can reach other verified users). */
    val familyVerified = FamilyIdentity.get(app).state
        .map { it is IdentityState.Verified }
        .stateIn(viewModelScope, SharingStarted.WhileSubscribed(5000), FamilyIdentity.get(app).isVerified)

    /** The directory cache: which listed numbers are verified Urgent Ring users. */
    val familyPeers = FamilyDirectory.get(app).peers
        .stateIn(viewModelScope, SharingStarted.WhileSubscribed(5000), null)

    val familyWhatsAppFallback = settings.familyWhatsAppFallback
        .stateIn(viewModelScope, SharingStarted.WhileSubscribed(5000), true)

    init {
        // Once verified, check (24 h cache) which people in the list use Urgent Ring. Only these
        // numbers are looked up, never the address book.
        viewModelScope.launch {
            dao.observeAll().map { list -> list.map { it.normalizedNumber }.toSet() }.distinctUntilChanged().collect { numbers ->
                if (FamilyIdentity.get(app).isVerified && numbers.isNotEmpty()) {
                    runCatching { FamilyDirectory.get(app).lookup(numbers) }
                }
            }
        }
    }

    fun setFamilyWhatsAppFallback(value: Boolean) {
        viewModelScope.launch { settings.setFamilyWhatsAppFallback(value) }
    }

    /** The screen only calls this with true once the disclosure is accepted and prerequisites are met. */
    fun setEnabled(value: Boolean) {
        viewModelScope.launch {
            settings.setLocationShareEnabled(value)
            // Prompts already showing must not lead to a share once the feature is off.
            if (!value) LocationShareManager.cancelAllPrompts(getApplication<Application>())
        }
    }

    /** Records acceptance of the prominent location disclosure. Optionally switches sharing on right after. */
    fun acceptDisclosure(thenEnable: Boolean = false) {
        viewModelScope.launch {
            settings.setLocationDisclosureAccepted(true)
            if (thenEnable) settings.setLocationShareEnabled(true)
        }
    }

    /** Withdraws consent; this also switches sharing off. */
    fun withdrawDisclosure() {
        viewModelScope.launch {
            settings.setLocationDisclosureAccepted(false)
            LocationShareManager.cancelAllPrompts(getApplication<Application>())
        }
    }

    fun setSmsEnabled(value: Boolean) {
        viewModelScope.launch { settings.setLocationShareSms(value) }
    }

    fun setWhatsAppEnabled(value: Boolean) {
        viewModelScope.launch { settings.setLocationShareWhatsApp(value) }
    }

    fun setWhatsAppCallsShare(value: Boolean) {
        viewModelScope.launch { settings.setLocationShareWhatsAppCalls(value) }
    }

    fun setSenderName(value: String) {
        viewModelScope.launch { settings.setLocationSenderName(value) }
    }

    /**
     * Turns one channel on or off for [contact]. Returns false (and changes nothing) if that
     * would leave the caller with no channel at all.
     */
    fun setChannel(contact: LocationShareContact, type: LocationChannelType, on: Boolean): Boolean {
        val current = ChannelSetCodec.decode(contact.channels)
        val updated = if (on) current + type else current - type
        if (updated.isEmpty()) return false
        viewModelScope.launch { dao.setChannels(contact.normalizedNumber, ChannelSetCodec.encode(updated)) }
        return true
    }

    /** Returns false if [rawNumber] isn't a usable phone number. Re-adding keeps the existing cooldown and channels. */
    fun addContact(displayName: String?, rawNumber: String): Boolean {
        val normalized = PhoneNumberNormalizer.normalize(rawNumber) ?: return false
        viewModelScope.launch {
            dao.insertOrKeep(normalized, displayName?.takeIf { it.isNotBlank() })
        }
        return true
    }

    fun remove(contact: LocationShareContact) {
        viewModelScope.launch {
            dao.delete(contact)
            LocationShareManager.cancelPrompt(getApplication<Application>(), contact.normalizedNumber)
        }
    }
}
