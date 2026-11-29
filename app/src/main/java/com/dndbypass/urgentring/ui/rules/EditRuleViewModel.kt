package com.dndbypass.urgentring.ui.rules

import android.app.Application
import androidx.lifecycle.AndroidViewModel
import androidx.lifecycle.SavedStateHandle
import androidx.lifecycle.viewModelScope
import com.dndbypass.urgentring.data.AppDatabase
import com.dndbypass.urgentring.data.CallerRule
import com.dndbypass.urgentring.data.DEFAULT_RULE_KEY
import com.dndbypass.urgentring.data.PhoneNumberNormalizer
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.launch

/** Route argument value meaning "create a new rule". */
const val NEW_RULE_KEY = "new"

data class EditRuleUiState(
    val isDefaultRule: Boolean = false,
    val phoneNumber: String = "",
    val displayName: String = "",
    val thresholdCalls: Int = 3,
    val windowMinutes: Int = 10,
    val enabled: Boolean = true,
    val neverOverride: Boolean = false,
    val isNewRule: Boolean = true,
    /** True while an existing rule is being read from the database. */
    val isLoading: Boolean = false,
    /** True from the moment Save/Delete is accepted until the screen closes; blocks double taps. */
    val isSaving: Boolean = false,
    /** Validation error shown under the phone number field, or null. */
    val numberError: String? = null,
    /** Set when saving a new rule found an existing rule for the same number (its key). */
    val duplicateKey: String? = null
)

class EditRuleViewModel(
    app: Application,
    private val savedState: SavedStateHandle
) : AndroidViewModel(app) {
    private val ruleDao = AppDatabase.get(app).callerRuleDao()

    // Form fields are mirrored into SavedStateHandle so unsaved edits survive rotation
    // (the ViewModel survives that anyway) and process death.
    private val _uiState: MutableStateFlow<EditRuleUiState>

    init {
        val restored = restoreFormState()
        _uiState = MutableStateFlow(restored ?: EditRuleUiState())
        // An existing rule whose read was interrupted by process death: read it again.
        if (restored == null) savedState.get<String>(KEY_EDITING)?.let { loadKey(it) }
    }

    val uiState = _uiState.asStateFlow()

    /**
     * Loads the screen's route argument [ruleKey] once. Calling it again for the same route key
     * (recomposition, rotation, a restored process) is a no-op, so it never overwrites what the
     * user has typed — even after the form switched to a different rule (an existing duplicate,
     * or a new rule because the original was deleted meanwhile).
     */
    fun load(ruleKey: String) {
        if (savedState.get<String>(KEY_ROUTE) == ruleKey) return
        savedState[KEY_ROUTE] = ruleKey
        loadKey(ruleKey)
    }

    /** Replaces the form with [ruleKey] (or a blank new rule) and records it as the rule being edited. */
    private fun loadKey(ruleKey: String) {
        savedState[KEY_EDITING] = ruleKey
        if (ruleKey == NEW_RULE_KEY) {
            setState(EditRuleUiState(isNewRule = true))
            return
        }
        setState(EditRuleUiState(isNewRule = false, isLoading = true))
        viewModelScope.launch {
            val rule = ruleDao.findByKey(ruleKey)
            if (rule == null) {
                // Deleted meanwhile: fall back to creating it again rather than a dead form.
                savedState[KEY_EDITING] = NEW_RULE_KEY
                setState(EditRuleUiState(isNewRule = true, phoneNumber = ruleKey.takeIf { it != DEFAULT_RULE_KEY }.orEmpty()))
                return@launch
            }
            setState(rule.toUiState())
        }
    }

    fun update(transform: (EditRuleUiState) -> EditRuleUiState) {
        setState(transform(_uiState.value))
    }

    fun save(onSaved: () -> Unit) {
        val state = _uiState.value
        if (state.isSaving || state.isLoading) return
        val key = if (state.isDefaultRule) {
            DEFAULT_RULE_KEY
        } else {
            val normalized = PhoneNumberNormalizer.normalize(state.phoneNumber)
            if (normalized == null) {
                setState(
                    state.copy(
                        numberError = if (state.phoneNumber.isBlank()) {
                            "Enter a phone number"
                        } else {
                            "Not a valid phone number — enter at least 7 digits, e.g. +1 555 123 4567"
                        }
                    )
                )
                return
            }
            normalized
        }
        setState(state.copy(isSaving = true, numberError = null, duplicateKey = null))
        viewModelScope.launch {
            val rule = CallerRule(
                numberOrDefault = key,
                displayName = state.displayName.trim().ifBlank { null },
                thresholdCalls = state.thresholdCalls.coerceAtLeast(1),
                windowMinutes = state.windowMinutes.coerceAtLeast(1),
                enabled = state.enabled,
                neverOverride = state.neverOverride
            )
            if (state.isNewRule && !state.isDefaultRule) {
                // Never silently replace an existing rule (e.g. a "never ring" exclusion).
                if (ruleDao.insertIfAbsent(rule) == -1L) {
                    setState(_uiState.value.copy(isSaving = false, duplicateKey = key))
                    return@launch
                }
            } else {
                ruleDao.upsert(rule)
            }
            onSaved()
        }
    }

    /** Replaces the form with the already-existing rule [duplicateKey] so the user edits that instead. */
    fun editExistingDuplicate() {
        val key = _uiState.value.duplicateKey ?: return
        loadKey(key)
    }

    fun dismissDuplicate() {
        setState(_uiState.value.copy(duplicateKey = null))
    }

    /** Deletes the rule being edited. The default "all callers" rule can't be deleted. */
    fun delete(onDeleted: () -> Unit) {
        val state = _uiState.value
        if (state.isSaving || state.isLoading || state.isNewRule || state.isDefaultRule) return
        val key = savedState.get<String>(KEY_EDITING) ?: return
        if (key == NEW_RULE_KEY || key == DEFAULT_RULE_KEY) return
        setState(state.copy(isSaving = true))
        viewModelScope.launch {
            ruleDao.deleteByKey(key)
            onDeleted()
        }
    }

    private fun setState(state: EditRuleUiState) {
        _uiState.value = state
        savedState[KEY_DEFAULT] = state.isDefaultRule
        savedState[KEY_PHONE] = state.phoneNumber
        savedState[KEY_NAME] = state.displayName
        savedState[KEY_THRESHOLD] = state.thresholdCalls
        savedState[KEY_WINDOW] = state.windowMinutes
        savedState[KEY_ENABLED] = state.enabled
        savedState[KEY_NEVER] = state.neverOverride
        savedState[KEY_NEW] = state.isNewRule
    }

    private fun restoreFormState(): EditRuleUiState? {
        val loadedKey = savedState.get<String>(KEY_EDITING) ?: return null
        val phone = savedState.get<String>(KEY_PHONE) ?: return null
        val restored = EditRuleUiState(
            isDefaultRule = savedState.get<Boolean>(KEY_DEFAULT) ?: false,
            phoneNumber = phone,
            displayName = savedState.get<String>(KEY_NAME).orEmpty(),
            thresholdCalls = savedState.get<Int>(KEY_THRESHOLD) ?: 3,
            windowMinutes = savedState.get<Int>(KEY_WINDOW) ?: 10,
            enabled = savedState.get<Boolean>(KEY_ENABLED) ?: true,
            neverOverride = savedState.get<Boolean>(KEY_NEVER) ?: false,
            isNewRule = savedState.get<Boolean>(KEY_NEW) ?: (loadedKey == NEW_RULE_KEY)
        )
        // An existing rule whose read was interrupted by process death: init reads it again.
        if (!restored.isNewRule && !restored.isDefaultRule && restored.phoneNumber.isEmpty()) return null
        return restored
    }

    private fun CallerRule.toUiState() = EditRuleUiState(
        isDefaultRule = numberOrDefault == DEFAULT_RULE_KEY,
        phoneNumber = if (numberOrDefault == DEFAULT_RULE_KEY) "" else numberOrDefault,
        displayName = displayName.orEmpty(),
        thresholdCalls = thresholdCalls,
        windowMinutes = windowMinutes,
        enabled = enabled,
        neverOverride = neverOverride,
        isNewRule = false
    )

    private companion object {
        // The route argument load() was last called with.
        const val KEY_ROUTE = "edit_rule_route_key"
        // The rule actually being edited (may differ from the route: a duplicate, or NEW_RULE_KEY).
        const val KEY_EDITING = "edit_rule_editing_key"
        const val KEY_DEFAULT = "edit_rule_is_default"
        const val KEY_PHONE = "edit_rule_phone"
        const val KEY_NAME = "edit_rule_name"
        const val KEY_THRESHOLD = "edit_rule_threshold"
        const val KEY_WINDOW = "edit_rule_window"
        const val KEY_ENABLED = "edit_rule_enabled"
        const val KEY_NEVER = "edit_rule_never"
        const val KEY_NEW = "edit_rule_is_new"
    }
}
