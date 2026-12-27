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
    data class LoggedIn(val user: UserDto) : AppSessionState
}

class AppViewModel(private val auth: AuthRepository) : ViewModel() {
    private val _state = MutableStateFlow<AppSessionState>(AppSessionState.Loading)
    val state: StateFlow<AppSessionState> = _state

    init {
        viewModelScope.launch {
            val user = runCatching { auth.restore() }.getOrNull()
            _state.value = if (user != null) AppSessionState.LoggedIn(user) else AppSessionState.LoggedOut
        }
    }

    fun onLoggedIn(user: UserDto) {
        _state.value = AppSessionState.LoggedIn(user)
    }

    fun onSessionEnded() {
        _state.value = AppSessionState.LoggedOut
    }
}
