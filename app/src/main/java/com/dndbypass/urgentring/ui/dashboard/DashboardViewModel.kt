package com.dndbypass.urgentring.ui.dashboard

import android.app.Application
import android.os.Build
import android.os.SystemClock
import androidx.lifecycle.AndroidViewModel
import androidx.lifecycle.viewModelScope
import com.dndbypass.urgentring.data.AppDatabase
import com.dndbypass.urgentring.data.SettingsRepository
import com.dndbypass.urgentring.billing.BillingManager
import com.dndbypass.urgentring.billing.MembershipLogic
import com.dndbypass.urgentring.billing.PlanCatalog
import com.dndbypass.urgentring.billing.TierRepository
import com.dndbypass.urgentring.locationshare.channel.AutoSharingSummary
import com.dndbypass.urgentring.locationshare.channel.ChannelAvailability
import com.dndbypass.urgentring.locationshare.channel.LocationChannelRegistry
import com.dndbypass.urgentring.locationshare.channel.LocationChannelType
import com.dndbypass.urgentring.locationshare.channel.SmsLocationChannel
import com.dndbypass.urgentring.locationshare.family.FamilyPairingRepository
import com.dndbypass.urgentring.permissions.PermissionsHelper
import com.dndbypass.urgentring.screening.ListenerHealth
import com.dndbypass.urgentring.screening.VoipCallTracker
import com.dndbypass.urgentring.screening.WhatsAppCallListener
import com.dndbypass.urgentring.tile.TileLogic
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.flow.stateIn
import kotlinx.coroutines.launch

class DashboardViewModel(app: Application) : AndroidViewModel(app) {
    private val settingsRepository = SettingsRepository(app)

    val featureEnabled = settingsRepository.featureEnabled
        .stateIn(viewModelScope, SharingStarted.WhileSubscribed(5000), false)

    val countWithheldCallers = settingsRepository.countWithheldCallers
        .stateIn(viewModelScope, SharingStarted.WhileSubscribed(5000), false)

    val whatsAppCallsEnabled = settingsRepository.whatsAppCallsEnabled
        .stateIn(viewModelScope, SharingStarted.WhileSubscribed(5000), false)

    val fullScreenAlertEnabled = settingsRepository.fullScreenAlertEnabled
        .stateIn(viewModelScope, SharingStarted.WhileSubscribed(5000), true)

    // Re-evaluates the listener warning once a second for a while after each resume, so it
    // appears when the grace period runs out even if nothing else changes.
    private val healthTick = MutableStateFlow(0L)
    private var healthTickJob: Job? = null

    /**
     * WhatsApp ring-through is on and Notification access granted, but the listener still isn't
     * connected after the grace period: the phone (often MIUI Autostart) stopped it.
     */
    val whatsAppListenerStopped = combine(
        settingsRepository.whatsAppCallsEnabled,
        VoipCallTracker.listenerState,
        healthTick
    ) { enabled, state, _ ->
        ListenerHealth.shouldWarn(
            enabled = enabled,
            accessGranted = PermissionsHelper.isNotificationListenerEnabled(app),
            connected = state.connected,
            nowElapsed = SystemClock.elapsedRealtime(),
            lastRebindElapsed = state.lastRebindRequestElapsed,
            processStartElapsed = VoipCallTracker.processStartElapsed
        )
    }.stateIn(viewModelScope, SharingStarted.WhileSubscribed(5000), false)

    // Starts hidden so the prompt never flashes in before the stored state is read.
    val showAddTilePrompt = combine(settingsRepository.qsTileAdded, settingsRepository.qsTilePromptDismissed) { added, dismissed ->
        TileLogic.shouldShowAddTilePrompt(Build.VERSION.SDK_INT, added, dismissed)
    }.stateIn(viewModelScope, SharingStarted.WhileSubscribed(5000), false)

    /**
     * How many callers get this phone's location automatically after a missed call. Shown as a
     * Dashboard banner whenever it isn't zero, so automatic sharing is never out of sight.
     */
    val autoSharingCount = combine(
        settingsRepository.locationShareEnabled,
        settingsRepository.locationDisclosureAccepted,
        AppDatabase.get(app).locationShareContactDao().observeAll(),
        FamilyPairingRepository.get(app).pairings,
        TierRepository.get(app).state
    ) { enabled, consent, contacts, pairings, membership ->
        val tier = MembershipLogic.effectiveTier(membership, System.currentTimeMillis())
        AutoSharingSummary.count(
            callers = contacts.map { AutoSharingSummary.Caller(it.normalizedNumber, it.channels) },
            pairedNumbers = pairings.orEmpty().map { it.peerNormalizedNumber }.toSet(),
            autoSmsInBuild = SmsLocationChannel.availableInBuild && PlanCatalog.allows(tier, LocationChannelType.AUTO_SMS),
            sharingEnabled = enabled,
            consentCurrent = consent,
            usableServerChannels = setOf(LocationChannelType.WHATSAPP_SERVER, LocationChannelType.TELEGRAM_SERVER).filter {
                PlanCatalog.allows(tier, it) &&
                    LocationChannelRegistry.availability(app, it) == ChannelAvailability.Available
            }.toSet()
        )
    }.stateIn(viewModelScope, SharingStarted.WhileSubscribed(5000), 0)

    /** The plan shown on the Dashboard badge. */
    val tier = TierRepository.get(app).state
        .map { MembershipLogic.effectiveTier(it, System.currentTimeMillis()) }
        .stateIn(viewModelScope, SharingStarted.WhileSubscribed(5000), TierRepository.get(app).effectiveTier())

    /** A Play subscription exists that belongs to another install: point the user at Restore. */
    val restoreSuggested = BillingManager.get(app).state
        .map { it.restoreSuggested }
        .stateIn(viewModelScope, SharingStarted.WhileSubscribed(5000), false)

    fun setFeatureEnabled(enabled: Boolean) {
        viewModelScope.launch { settingsRepository.setFeatureEnabled(enabled) }
    }

    fun setCountWithheldCallers(enabled: Boolean) {
        viewModelScope.launch { settingsRepository.setCountWithheldCallers(enabled) }
    }

    // Turning it on asks the system to (re)bind the WhatsApp call listener, which unbinds itself
    // while the switch is off; turning it off makes the listener unbind.
    fun setWhatsAppCallsEnabled(enabled: Boolean) {
        viewModelScope.launch {
            settingsRepository.setWhatsAppCallsEnabled(enabled)
            if (enabled) WhatsAppCallListener.requestRebind(getApplication())
        }
    }

    /** Back from the listener's Fix page (MIUI Autostart, battery exemption): reconnect now. */
    fun rebindWhatsAppListenerAfterFix() {
        viewModelScope.launch {
            WhatsAppCallListener.rebindAfterUserFix(getApplication(), settingsRepository.whatsAppCallsEnabled.first())
            healthTickJob?.cancel()
            healthTickJob = viewModelScope.launch {
                repeat(HEALTH_TICKS) {
                    healthTick.value = SystemClock.elapsedRealtime()
                    delay(1_000)
                }
            }
        }
    }

    /** On every Dashboard resume: brings the WhatsApp listener back if an OEM skin dropped it. */
    fun rebindWhatsAppListenerIfNeeded() {
        viewModelScope.launch {
            WhatsAppCallListener.rebindIfNeeded(getApplication(), settingsRepository.whatsAppCallsEnabled.first())
            healthTickJob?.cancel()
            healthTickJob = viewModelScope.launch {
                repeat(HEALTH_TICKS) {
                    healthTick.value = SystemClock.elapsedRealtime()
                    delay(1_000)
                }
            }
        }
    }

    private companion object {
        const val HEALTH_TICKS = 15
    }

    fun setQsTileAdded() {
        viewModelScope.launch { settingsRepository.setQsTileAdded(true) }
    }

    fun dismissAddTilePrompt() {
        viewModelScope.launch { settingsRepository.setQsTilePromptDismissed(true) }
    }
}
