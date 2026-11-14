package com.dndbypass.urgentring.data

import android.content.Context
import androidx.datastore.preferences.core.booleanPreferencesKey
import androidx.datastore.preferences.core.edit
import androidx.datastore.preferences.core.emptyPreferences
import androidx.datastore.preferences.preferencesDataStore
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.catch
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.map
import java.io.IOException

private val Context.dataStore by preferencesDataStore(name = "urgent_ring_settings")

class SettingsRepository(private val context: Context) {
    private val featureEnabledKey = booleanPreferencesKey("feature_enabled")
    private val onboardingCompletedKey = booleanPreferencesKey("onboarding_completed")
    private val locationShareEnabledKey = booleanPreferencesKey("location_share_enabled")
    private val locationShareSmsKey = booleanPreferencesKey("location_share_sms")
    private val locationShareWhatsAppKey = booleanPreferencesKey("location_share_whatsapp")
    private val countWithheldCallersKey = booleanPreferencesKey("count_withheld_callers")
    private val locationDisclosureAcceptedKey = booleanPreferencesKey("location_disclosure_accepted")

    // A corrupt/unreadable preferences file falls back to defaults instead of crashing.
    private val prefs = context.dataStore.data.catch { e ->
        if (e is IOException) emit(emptyPreferences()) else throw e
    }

    val featureEnabled: Flow<Boolean> = prefs.map { it[featureEnabledKey] ?: false }

    suspend fun setFeatureEnabled(enabled: Boolean) {
        context.dataStore.edit { it[featureEnabledKey] = enabled }
    }

    val onboardingCompleted: Flow<Boolean> = prefs.map { it[onboardingCompletedKey] ?: false }

    suspend fun setOnboardingCompleted(completed: Boolean) {
        context.dataStore.edit { it[onboardingCompletedKey] = completed }
    }

    // Missed-call location sharing is opt-in and off until the user turns it on in its own
    // settings screen; it is never switched on by onboarding or by the main feature toggle.
    // It can only be switched on after the prominent location disclosure was accepted.
    val locationShareEnabled: Flow<Boolean> = prefs.map {
        (it[locationShareEnabledKey] ?: false) && (it[locationDisclosureAcceptedKey] ?: false)
    }

    /** Ignored (stays off) when enabling before [setLocationDisclosureAccepted] was called with true. */
    suspend fun setLocationShareEnabled(enabled: Boolean) {
        context.dataStore.edit {
            if (enabled && it[locationDisclosureAcceptedKey] != true) return@edit
            it[locationShareEnabledKey] = enabled
        }
    }

    val locationShareSms: Flow<Boolean> = prefs.map { it[locationShareSmsKey] ?: true }

    suspend fun setLocationShareSms(enabled: Boolean) {
        context.dataStore.edit { it[locationShareSmsKey] = enabled }
    }

    val locationShareWhatsApp: Flow<Boolean> = prefs.map { it[locationShareWhatsAppKey] ?: false }

    suspend fun setLocationShareWhatsApp(enabled: Boolean) {
        context.dataStore.edit { it[locationShareWhatsAppKey] = enabled }
    }

    // Withheld / private / unknown callers are never counted toward any rule unless the
    // user explicitly opts in (off by default).
    val countWithheldCallers: Flow<Boolean> = prefs.map { it[countWithheldCallersKey] ?: false }

    suspend fun setCountWithheldCallers(enabled: Boolean) {
        context.dataStore.edit { it[countWithheldCallersKey] = enabled }
    }

    suspend fun countWithheldCallersNow(): Boolean = countWithheldCallers.first()

    // Whether the user accepted the prominent location disclosure. Location permissions must
    // not be requested, and location sharing must not be enabled, until this is true.
    val locationDisclosureAccepted: Flow<Boolean> = prefs.map { it[locationDisclosureAcceptedKey] ?: false }

    // Withdrawing acceptance also switches location sharing off.
    suspend fun setLocationDisclosureAccepted(accepted: Boolean) {
        context.dataStore.edit {
            it[locationDisclosureAcceptedKey] = accepted
            if (!accepted) it[locationShareEnabledKey] = false
        }
    }

    suspend fun locationDisclosureAcceptedNow(): Boolean = locationDisclosureAccepted.first()

    suspend fun locationShareEnabledNow(): Boolean = locationShareEnabled.first()
}
