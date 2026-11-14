package com.dndbypass.urgentring.ui.locationshare

import android.app.Application
import androidx.lifecycle.AndroidViewModel
import androidx.lifecycle.viewModelScope
import com.dndbypass.urgentring.data.AppDatabase
import com.dndbypass.urgentring.data.LocationShareContact
import com.dndbypass.urgentring.data.PhoneNumberNormalizer
import com.dndbypass.urgentring.data.SettingsRepository
import com.dndbypass.urgentring.locationshare.LocationShareManager
import kotlinx.coroutines.flow.SharingStarted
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
    val disclosureAccepted = settings.locationDisclosureAccepted
        .stateIn(viewModelScope, SharingStarted.WhileSubscribed(5000), false)
    val contacts = dao.observeAll()
        .stateIn(viewModelScope, SharingStarted.WhileSubscribed(5000), emptyList())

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

    /** Returns false if [rawNumber] isn't a usable phone number. Re-adding keeps the existing cooldown. */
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
