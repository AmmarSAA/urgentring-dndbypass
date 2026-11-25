package com.dndbypass.urgentring.ui.plans

import android.app.Application
import androidx.lifecycle.AndroidViewModel
import androidx.lifecycle.viewModelScope
import com.dndbypass.urgentring.backend.ApiResult
import com.dndbypass.urgentring.backend.BackendClient
import com.dndbypass.urgentring.backend.TelegramChat
import com.dndbypass.urgentring.backend.TelegramLinkCode
import com.dndbypass.urgentring.backend.Tier
import com.dndbypass.urgentring.billing.MembershipNotice
import com.dndbypass.urgentring.billing.TierRepository
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch

data class TelegramLinkUiState(
    val loading: Boolean = true,
    val busy: Boolean = false,
    val chats: List<TelegramChat> = emptyList(),
    val code: TelegramLinkCode? = null,
    /** Polling for the chat to appear after the code was handed to Telegram. */
    val waiting: Boolean = false,
    val justLinked: Boolean = false,
    val notice: MembershipNotice? = null
)

/** Connect Telegram (Basic / Pro): one-time code + t.me deep link, then poll until a chat is linked. */
class TelegramLinkViewModel(app: Application) : AndroidViewModel(app) {
    private val client = BackendClient.get(app)
    private val tiers = TierRepository.get(app)
    private val _state = MutableStateFlow(TelegramLinkUiState())
    val state: StateFlow<TelegramLinkUiState> = _state.asStateFlow()
    private var pollJob: Job? = null

    val tierAllows: Boolean get() = tiers.effectiveTier().includes(Tier.BASIC)

    init {
        refresh()
    }

    fun refresh() {
        // Without the plan there is nothing on the server to show (and no reason to register).
        if (!tierAllows) {
            _state.update { it.copy(loading = false) }
            return
        }
        viewModelScope.launch {
            _state.update { it.copy(loading = true) }
            loadStatus()
            _state.update { it.copy(loading = false) }
        }
    }

    /** POST /v1/telegram/link: a new code (older codes stop working). */
    fun createCode(onDeepLink: (String) -> Unit) {
        viewModelScope.launch {
            _state.update { it.copy(busy = true, notice = null, justLinked = false) }
            when (val result = client.startTelegramLink()) {
                is ApiResult.Success -> {
                    _state.update { it.copy(busy = false, code = result.value) }
                    onDeepLink(result.value.deepLink)
                    startPolling()
                }
                is ApiResult.Failure -> _state.update {
                    it.copy(busy = false, notice = MembershipNotice.forApiError(result.error))
                }
            }
        }
    }

    fun remove(chatId: String?) {
        viewModelScope.launch {
            _state.update { it.copy(busy = true, notice = null) }
            when (val result = client.deleteTelegramLink(chatId)) {
                is ApiResult.Success -> loadStatus()
                is ApiResult.Failure -> _state.update { it.copy(notice = MembershipNotice.forApiError(result.error)) }
            }
            _state.update { it.copy(busy = false) }
        }
    }

    /** GET every 3 s for up to 5 minutes; the user can tap "Check again" after that. */
    private fun startPolling() {
        pollJob?.cancel()
        val before = _state.value.chats.map { it.chatId }.toSet()
        pollJob = viewModelScope.launch {
            _state.update { it.copy(waiting = true) }
            repeat(POLLS) {
                delay(POLL_INTERVAL_MS)
                val chats = loadStatus() ?: return@repeat
                if (chats.any { it.chatId !in before }) {
                    _state.update { it.copy(waiting = false, code = null, justLinked = true) }
                    return@launch
                }
            }
            _state.update { it.copy(waiting = false) }
        }
    }

    private suspend fun loadStatus(): List<TelegramChat>? = when (val result = client.telegramLinkStatus()) {
        is ApiResult.Success -> {
            val chats = result.value.chats
            _state.update { it.copy(chats = chats) }
            tiers.applyTelegramLinked(result.value.linked, chats.size)
            chats
        }
        is ApiResult.Failure -> {
            _state.update { it.copy(notice = MembershipNotice.forApiError(result.error)) }
            null
        }
    }

    private companion object {
        const val POLL_INTERVAL_MS = 3_000L
        const val POLLS = 100
    }
}
