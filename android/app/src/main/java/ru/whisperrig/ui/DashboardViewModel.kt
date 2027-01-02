package ru.whisperrig.ui

import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import ru.whisperrig.data.ApiException
import ru.whisperrig.data.AuthRepository
import ru.whisperrig.data.CallStateFrame
import ru.whisperrig.data.DashboardData
import ru.whisperrig.data.DashboardEvent
import ru.whisperrig.data.DashboardRepository
import ru.whisperrig.data.NetworkException
import ru.whisperrig.data.UnauthorizedException
import ru.whisperrig.notifications.NotificationDelivery

enum class ConnectionState { Connecting, Online, Reconnecting }

sealed interface DashboardError {
    data object Network : DashboardError
    data class Server(val message: String) : DashboardError
}

data class DashboardUiState(
    val loading: Boolean = true,
    val refreshing: Boolean = false,
    val data: DashboardData? = null,
    val error: DashboardError? = null,
    val connection: ConnectionState = ConnectionState.Connecting,
    val loggingOut: Boolean = false,
    val sessionEnded: Boolean = false,
)

class DashboardViewModel(
    private val repository: DashboardRepository,
    private val auth: AuthRepository,
    private val notificationDelivery: NotificationDelivery = NotificationDelivery { false },
    private val onCallState: (CallStateFrame) -> Unit = {},
) : ViewModel() {
    private val _state = MutableStateFlow(DashboardUiState())
    val state: StateFlow<DashboardUiState> = _state
    private var started = false

    fun start() {
        if (started) return
        started = true
        viewModelScope.launch { load(initial = true) }
        viewModelScope.launch { collectEvents() }
    }

    fun refresh() {
        val current = _state.value
        if (current.refreshing || current.loading || current.sessionEnded) return
        viewModelScope.launch { load(initial = current.data == null) }
    }

    fun logout() {
        if (_state.value.loggingOut) return
        _state.update { it.copy(loggingOut = true) }
        viewModelScope.launch {
            try {
                auth.logout()
            } catch (e: kotlinx.coroutines.CancellationException) {
                throw e
            } catch (e: Exception) {
                _state.update { it.copy(loggingOut = false, error = DashboardError.Network) }
                return@launch
            }
            _state.update { it.copy(loggingOut = false, sessionEnded = true) }
        }
    }

    fun consumeSessionEnded() {
        _state.update { it.copy(sessionEnded = false) }
    }

    private suspend fun load(initial: Boolean) {
        _state.update {
            if (initial) it.copy(loading = true, error = null) else it.copy(refreshing = true, error = null)
        }
        try {
            val snapshot = repository.fetchSnapshot()
            _state.update {
                it.copy(
                    loading = false,
                    refreshing = false,
                    data = snapshot,
                    error = null,
                    connection = ConnectionState.Online,
                )
            }
        } catch (e: CancellationException) {
            throw e
        } catch (e: UnauthorizedException) {
            endSession()
        } catch (e: ApiException) {
            if (e.status == 401) {
                endSession()
            } else {
                _state.update {
                    it.copy(loading = false, refreshing = false, error = DashboardError.Server(e.message))
                }
            }
        } catch (e: NetworkException) {
            _state.update {
                it.copy(loading = false, refreshing = false, error = DashboardError.Network)
            }
        } catch (e: Exception) {
            _state.update {
                it.copy(loading = false, refreshing = false, error = DashboardError.Network)
            }
        }
    }

    private suspend fun collectEvents() {
        try {
            repository.stream().collect { event ->
                when (event) {
                    is DashboardEvent.Snapshot -> _state.update {
                        it.copy(
                            loading = false,
                            refreshing = false,
                            data = event.data,
                            error = null,
                            connection = ConnectionState.Online,
                        )
                    }
                    is DashboardEvent.Disconnected -> _state.update {
                        it.copy(loading = false, refreshing = false, connection = ConnectionState.Reconnecting)
                    }
                    is DashboardEvent.UpdateError -> _state.update {
                        it.copy(error = DashboardError.Server(event.message))
                    }
                    is DashboardEvent.Notification -> notificationDelivery.deliver(event.item)
                    is DashboardEvent.CallState -> onCallState(event.frame)
                    DashboardEvent.Unauthorized -> endSession()
                }
            }
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            _state.update {
                it.copy(loading = false, refreshing = false, connection = ConnectionState.Reconnecting)
            }
        }
    }

    private suspend fun endSession() {
        runCatching { auth.clearSession() }
        _state.update {
            it.copy(loading = false, refreshing = false, loggingOut = false, sessionEnded = true)
        }
    }
}
