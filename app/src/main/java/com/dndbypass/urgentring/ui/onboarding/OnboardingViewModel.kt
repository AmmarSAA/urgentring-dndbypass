package com.dndbypass.urgentring.ui.onboarding

import android.app.Application
import androidx.lifecycle.AndroidViewModel
import com.dndbypass.urgentring.data.AppCoroutineScope
import com.dndbypass.urgentring.data.SettingsRepository
import kotlinx.coroutines.launch

class OnboardingViewModel(app: Application) : AndroidViewModel(app) {
    private val settingsRepository = SettingsRepository(app)

    // Runs in the process scope: finishing onboarding immediately pops this screen, which
    // clears the ViewModel and would cancel a viewModelScope write before it lands.
    fun markCompleted() {
        AppCoroutineScope.io.launch { settingsRepository.setOnboardingCompleted(true) }
    }
}
