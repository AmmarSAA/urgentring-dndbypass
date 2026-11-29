package com.dndbypass.urgentring.data

import android.content.Context
import androidx.datastore.preferences.core.booleanPreferencesKey
import androidx.datastore.preferences.core.edit
import androidx.datastore.preferences.core.emptyPreferences
import androidx.datastore.preferences.core.intPreferencesKey
import androidx.datastore.preferences.core.stringPreferencesKey
import androidx.datastore.preferences.preferencesDataStore
import com.dndbypass.urgentring.tile.UrgentRingTileService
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
    private val locationShareWhatsAppCallsKey = booleanPreferencesKey("location_share_whatsapp_calls")
    private val countWithheldCallersKey = booleanPreferencesKey("count_withheld_callers")
    private val locationDisclosureAcceptedKey = booleanPreferencesKey("location_disclosure_accepted")
    private val locationDisclosureVersionKey = intPreferencesKey("location_disclosure_version")
    private val qsTileAddedKey = booleanPreferencesKey("qs_tile_added")
    private val qsTilePromptDismissedKey = booleanPreferencesKey("qs_tile_prompt_dismissed")
    private val whatsAppCallsEnabledKey = booleanPreferencesKey("whatsapp_calls_enabled")
    private val fullScreenAlertKey = booleanPreferencesKey("full_screen_alert")
    private val miuiAutostartConfirmedKey = booleanPreferencesKey("miui_autostart_confirmed")
    private val miuiPopupConfirmedKey = booleanPreferencesKey("miui_popup_confirmed")
    private val locationSenderNameKey = stringPreferencesKey("location_sender_name")
    private val familyServerKey = stringPreferencesKey("family_server_url")
    private val familyDeviceIdKey = stringPreferencesKey("family_device_id")
    private val familyWhatsAppFallbackKey = booleanPreferencesKey("family_whatsapp_fallback")

    // A corrupt/unreadable preferences file falls back to defaults instead of crashing.
    private val prefs = context.dataStore.data.catch { e ->
        if (e is IOException) emit(emptyPreferences()) else throw e
    }

    val featureEnabled: Flow<Boolean> = prefs.map { it[featureEnabledKey] ?: false }

    // Every writer goes through here (Dashboard switch, role-grant auto-enable, the Quick
    // Settings tile), so this is the one place that keeps the tile in sync.
    suspend fun setFeatureEnabled(enabled: Boolean) {
        context.dataStore.edit { it[featureEnabledKey] = enabled }
        UrgentRingTileService.requestUpdate(context)
    }

    // Whether the Quick Settings tile is in the user's panel (written by the tile service and by
    // the Dashboard's add-tile request result), and whether the user hid the add-tile prompt.
    val qsTileAdded: Flow<Boolean> = prefs.map { it[qsTileAddedKey] ?: false }

    suspend fun setQsTileAdded(added: Boolean) {
        context.dataStore.edit { it[qsTileAddedKey] = added }
    }

    val qsTilePromptDismissed: Flow<Boolean> = prefs.map { it[qsTilePromptDismissedKey] ?: false }

    suspend fun setQsTilePromptDismissed(dismissed: Boolean) {
        context.dataStore.edit { it[qsTilePromptDismissedKey] = dismissed }
    }

    // WhatsApp calls ringing through is opt-in (off by default): it needs Notification access,
    // which is only requested after the in-app disclosure. Also gated by [featureEnabled].
    val whatsAppCallsEnabled: Flow<Boolean> = prefs.map { it[whatsAppCallsEnabledKey] ?: false }

    suspend fun setWhatsAppCallsEnabled(enabled: Boolean) {
        context.dataStore.edit { it[whatsAppCallsEnabledKey] = enabled }
        // The tile's "WhatsApp calls only" / "Needs setup" depends on this switch too.
        UrgentRingTileService.requestUpdate(context)
    }

    // "Full-screen urgent alert" (Setup check): on by default, so an urgent call opens the call
    // screen over whatever the user is doing. Off: only the notification (heads-up while unlocked).
    val fullScreenAlertEnabled: Flow<Boolean> = prefs.map { it[fullScreenAlertKey] ?: true }

    suspend fun setFullScreenAlertEnabled(enabled: Boolean) {
        context.dataStore.edit { it[fullScreenAlertKey] = enabled }
    }

    // Xiaomi switches Android can't always read (see OemCompat): the user's own "It's on".
    val miuiAutostartConfirmed: Flow<Boolean> = prefs.map { it[miuiAutostartConfirmedKey] ?: false }

    suspend fun setMiuiAutostartConfirmed(confirmed: Boolean) {
        context.dataStore.edit { it[miuiAutostartConfirmedKey] = confirmed }
    }

    val miuiPopupConfirmed: Flow<Boolean> = prefs.map { it[miuiPopupConfirmedKey] ?: false }

    suspend fun setMiuiPopupConfirmed(confirmed: Boolean) {
        context.dataStore.edit { it[miuiPopupConfirmedKey] = confirmed }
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

    // "Also after missed WhatsApp calls": a missed WhatsApp call from a Location sharing contact
    // with an automatic channel counts like a missed phone call. On by default, but it only does
    // anything once location sharing (its own opt-in and disclosure) and WhatsApp ring-through
    // (Notification access) are both on.
    val locationShareWhatsAppCalls: Flow<Boolean> = prefs.map { it[locationShareWhatsAppCallsKey] ?: true }

    suspend fun setLocationShareWhatsAppCalls(enabled: Boolean) {
        context.dataStore.edit { it[locationShareWhatsAppCallsKey] = enabled }
    }

    // Withheld / private / unknown callers are never counted toward any rule unless the
    // user explicitly opts in (off by default).
    val countWithheldCallers: Flow<Boolean> = prefs.map { it[countWithheldCallersKey] ?: false }

    suspend fun setCountWithheldCallers(enabled: Boolean) {
        context.dataStore.edit { it[countWithheldCallersKey] = enabled }
    }

    suspend fun countWithheldCallersNow(): Boolean = countWithheldCallers.first()

    // Whether the user accepted the CURRENT prominent location disclosure. Location permissions
    // must not be requested, and location sharing must not be enabled, until this is true. An
    // acceptance of an older version (v0.2.0 said nothing is sent automatically) counts as not
    // accepted here, so the screens show the new disclosure again; see [locationConsentAnyVersion].
    val locationDisclosureAccepted: Flow<Boolean> = prefs.map {
        (it[locationDisclosureAcceptedKey] ?: false) &&
            (it[locationDisclosureVersionKey] ?: LEGACY_DISCLOSURE_VERSION) >= LOCATION_DISCLOSURE_VERSION
    }

    /**
     * Accepted any version of the disclosure. Enough for tap-to-send (the user sends each message
     * themselves, as the old disclosure described) and for showing "Withdraw consent"; automatic
     * sending needs [locationDisclosureAccepted].
     */
    val locationConsentAnyVersion: Flow<Boolean> = prefs.map { it[locationDisclosureAcceptedKey] ?: false }

    /** Accepted only an older disclosure: the screens ask again before any automatic sending. */
    val locationConsentOutdated: Flow<Boolean> = prefs.map {
        (it[locationDisclosureAcceptedKey] ?: false) &&
            (it[locationDisclosureVersionKey] ?: LEGACY_DISCLOSURE_VERSION) < LOCATION_DISCLOSURE_VERSION
    }

    // Accepting records the current version. Withdrawing also switches location sharing off.
    suspend fun setLocationDisclosureAccepted(accepted: Boolean) {
        context.dataStore.edit {
            it[locationDisclosureAcceptedKey] = accepted
            if (accepted) {
                it[locationDisclosureVersionKey] = LOCATION_DISCLOSURE_VERSION
            } else {
                it.remove(locationDisclosureVersionKey)
                it[locationShareEnabledKey] = false
            }
        }
    }

    /** The current disclosure (which covers automatic sending) was accepted. */
    suspend fun locationDisclosureAcceptedNow(): Boolean = locationDisclosureAccepted.first()

    suspend fun locationShareEnabledNow(): Boolean = locationShareEnabled.first()

    // The name automatic location messages start with ("Sam missed your call. ..."). Optional;
    // the message falls back to a neutral wording when blank.
    val locationSenderName: Flow<String> = prefs.map { it[locationSenderNameKey].orEmpty() }

    suspend fun setLocationSenderName(name: String) {
        context.dataStore.edit { it[locationSenderNameKey] = name.trim().take(MAX_SENDER_NAME_LENGTH) }
    }

    suspend fun locationSenderNameNow(): String = locationSenderName.first()

    // Relay used for NEW family pairings (each pairing remembers the server it was made with).
    val familyServer: Flow<String> = prefs.map { it[familyServerKey]?.takeIf { s -> s.isNotBlank() } ?: DEFAULT_FAMILY_SERVER }

    /** Stores an already-validated https URL (see PairingInvite.normalizeServer); blank resets to ntfy.sh. */
    suspend fun setFamilyServer(url: String) {
        context.dataStore.edit {
            if (url.isBlank()) it.remove(familyServerKey) else it[familyServerKey] = url
        }
    }

    suspend fun familyServerNow(): String = familyServer.first()

    // "If they don't have Urgent Ring, send by WhatsApp instead": when "Urgent Ring app" is the
    // only automatic way chosen for someone and they aren't a verified Urgent Ring user (or the
    // in-app send failed), the automatic WhatsApp message is sent instead. Needs the plan that
    // includes automatic WhatsApp (ChannelGate decides); on Free the tap-to-send prompt is used.
    val familyWhatsAppFallback: Flow<Boolean> = prefs.map { it[familyWhatsAppFallbackKey] ?: true }

    suspend fun setFamilyWhatsAppFallback(enabled: Boolean) {
        context.dataStore.edit { it[familyWhatsAppFallbackKey] = enabled }
    }

    /**
     * Random id this phone puts in its family-push messages, so it can skip its own messages on
     * a topic shared with the paired phone. Created on first use; not linked to any account.
     */
    suspend fun familyDeviceId(): String {
        prefs.first()[familyDeviceIdKey]?.let { return it }
        var id = ""
        context.dataStore.edit {
            id = it[familyDeviceIdKey] ?: com.dndbypass.urgentring.locationshare.family.FamilyCrypto.newId()
            it[familyDeviceIdKey] = id
        }
        return id
    }

    companion object {
        /**
         * Bump when the location disclosure changes materially (a new use of location), so
         * everyone is asked again. 1 = v0.2.0 (tap-to-send only), 2 = automatic sending,
         * 3 = missed WhatsApp calls can trigger it too.
         */
        const val LOCATION_DISCLOSURE_VERSION = 3
        private const val LEGACY_DISCLOSURE_VERSION = 1

        const val MAX_SENDER_NAME_LENGTH = 40
        const val DEFAULT_FAMILY_SERVER = "https://ntfy.sh"
    }
}
