package ru.whisperrig.ui

import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import ru.whisperrig.BuildConfig
import ru.whisperrig.data.ApiException
import ru.whisperrig.data.AuthRepository
import ru.whisperrig.data.InsecureServerUrlException
import ru.whisperrig.data.NetworkException
import ru.whisperrig.data.UserDto
import ru.whisperrig.data.normalizeServerUrl

sealed interface LoginError {
    data object ServerUrlRequired : LoginError
    data object ServerUrlInvalid : LoginError
    data object ServerUrlInsecure : LoginError
    data object CredentialsRequired : LoginError
    data object Network : LoginError
    data class Server(val message: String) : LoginError
}

data class LoginUiState(
    val serverUrl: String = "",
    val username: String = "",
    val password: String = "",
    val rememberDevice: Boolean = true,
    val busy: Boolean = false,
    val error: LoginError? = null,
    val loggedInUser: UserDto? = null,
)

class LoginViewModel(
    private val auth: AuthRepository,
    private val deviceName: String,
    private val allowCleartextHttp: Boolean = BuildConfig.DEBUG,
) : ViewModel() {
    private val _state = MutableStateFlow(LoginUiState(serverUrl = auth.currentServerUrl()))
    val state: StateFlow<LoginUiState> = _state

    fun onServerUrlChange(value: String) {
        _state.update { it.copy(serverUrl = value, error = null) }
    }

    fun onUsernameChange(value: String) {
        _state.update { it.copy(username = value, error = null) }
    }

    fun onPasswordChange(value: String) {
        _state.update { it.copy(password = value, error = null) }
    }

    fun onRememberDeviceChange(value: Boolean) {
        _state.update { it.copy(rememberDevice = value) }
    }

    fun submit() {
        val current = _state.value
        if (current.busy) return
        if (current.serverUrl.isBlank()) {
            _state.update { it.copy(error = LoginError.ServerUrlRequired) }
            return
        }
        if (current.username.isBlank() || current.password.isEmpty()) {
            _state.update { it.copy(error = LoginError.CredentialsRequired) }
            return
        }
        val normalized = try {
            normalizeServerUrl(current.serverUrl, allowCleartextHttp)
        } catch (e: InsecureServerUrlException) {
            _state.update { it.copy(error = LoginError.ServerUrlInsecure) }
            return
        } catch (e: IllegalArgumentException) {
            _state.update { it.copy(error = LoginError.ServerUrlInvalid) }
            return
        }

        _state.update { it.copy(busy = true, error = null) }
        viewModelScope.launch {
            try {
                val user = auth.login(
                    serverUrl = normalized,
                    username = current.username.trim(),
                    password = current.password,
                    deviceName = deviceName.take(80),
                    remember = current.rememberDevice,
                )
                _state.update { it.copy(busy = false, password = "", loggedInUser = user) }
            } catch (e: CancellationException) {
                throw e
            } catch (e: InsecureServerUrlException) {
                _state.update { it.copy(busy = false, error = LoginError.ServerUrlInsecure) }
            } catch (e: IllegalArgumentException) {
                _state.update { it.copy(busy = false, error = LoginError.ServerUrlInvalid) }
            } catch (e: ApiException) {
                _state.update { it.copy(busy = false, error = LoginError.Server(e.message)) }
            } catch (e: NetworkException) {
                _state.update { it.copy(busy = false, error = LoginError.Network) }
            } catch (e: Exception) {
                _state.update { it.copy(busy = false, error = LoginError.Network) }
            }
        }
    }
}
