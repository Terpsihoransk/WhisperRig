package ru.whisperrig.ui

import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.launch
import ru.whisperrig.data.AuthRepository
import ru.whisperrig.data.UserDto

sealed interface AppSessionState {
    data object Loading : AppSessionState
    data object LoggedOut : AppSessionState
    data class LoggedIn(val user: UserDto, val leadsAccess: Boolean = false) : AppSessionState
}

class AppViewModel(private val auth: AuthRepository) : ViewModel() {
    private val _state = MutableStateFlow<AppSessionState>(AppSessionState.Loading)
    val state: StateFlow<AppSessionState> = _state
    private var generation = 0L

    init {
        val gen = ++generation
        viewModelScope.launch {
            val user = runCatching { auth.restore() }.getOrNull()
            if (gen != generation) return@launch
            if (user == null) {
                _state.value = AppSessionState.LoggedOut
            } else {
                _state.value = AppSessionState.LoggedIn(user, leadsAccess = false)
                refreshFeatures(gen)
            }
        }
    }

    fun onLoggedIn(user: UserDto) {
        val gen = ++generation
        _state.value = AppSessionState.LoggedIn(user, leadsAccess = false)
        viewModelScope.launch { refreshFeatures(gen) }
    }

    /** /me только уточняет доступ; ошибка не ломает сессию и оставляет раздел закрытым. */
    private suspend fun refreshFeatures(gen: Long) {
        val leadsAccess = runCatching { auth.fetchMe().features.leads }.getOrDefault(false)
        if (gen != generation) return
        val current = _state.value as? AppSessionState.LoggedIn ?: return
        _state.value = current.copy(leadsAccess = leadsAccess)
    }

    fun onSessionEnded() {
        generation += 1
        _state.value = AppSessionState.LoggedOut
    }
}
