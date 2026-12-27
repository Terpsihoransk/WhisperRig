package ru.whisperrig.ui

import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import ru.whisperrig.data.AuthRepository
import ru.whisperrig.data.ConfirmationDto
import ru.whisperrig.data.DISPATCHER_UNIT
import ru.whisperrig.data.DispatcherLogResponseDto
import ru.whisperrig.data.DispatcherRepository
import ru.whisperrig.data.DispatcherStatusDto
import ru.whisperrig.data.UnauthorizedException

data class DispatcherUiState(
    val loading: Boolean = true,
    val refreshing: Boolean = false,
    val status: DispatcherStatusDto? = null,
    val error: DashboardError? = null,
    val dialog: ActionDialogState? = null,
    val pending: ConfirmationDto? = null,
    val actionBusy: Boolean = false,
    val actionError: DashboardError? = null,
    val actionResult: ActionResultNotice? = null,
    val logLines: Int = 200,
    val selectedLog: String? = null,
    val logLoading: Boolean = false,
    val logData: DispatcherLogResponseDto? = null,
    val logError: DashboardError? = null,
    val sessionEnded: Boolean = false,
)

class DispatcherViewModel(
    private val dispatcher: DispatcherRepository,
    private val auth: AuthRepository,
) : ViewModel() {
    private val _state = MutableStateFlow(DispatcherUiState())
    val state: StateFlow<DispatcherUiState> = _state
    private var started = false

    fun start() {
        if (started) return
        started = true
        viewModelScope.launch { loadStatus(initial = true) }
    }

    fun refresh() {
        val current = _state.value
        if (current.refreshing || current.loading || current.sessionEnded) return
        viewModelScope.launch { loadStatus(initial = false) }
    }

    fun selectLogLines(lines: Int) {
        _state.update { it.copy(logLines = lines) }
    }

    fun openLog(name: String) {
        val current = _state.value
        if (current.logLoading) return
        _state.update {
            it.copy(selectedLog = name, logLoading = true, logData = null, logError = null)
        }
        viewModelScope.launch { loadLogInternal(name, current.logLines) }
    }

    fun reloadLog() {
        val current = _state.value
        val name = current.selectedLog ?: return
        if (current.logLoading) return
        _state.update { it.copy(logLoading = true, logError = null) }
        viewModelScope.launch { loadLogInternal(name, current.logLines) }
    }

    fun openAction(action: String, label: String, description: String) {
        _state.update {
            it.copy(
                dialog = ActionDialogState(
                    action = action,
                    label = label,
                    unit = DISPATCHER_UNIT,
                    description = description,
                ),
                actionError = null,
                actionResult = null,
            )
        }
    }

    fun dismissDialog() {
        if (_state.value.actionBusy) return
        _state.update { it.copy(dialog = null) }
    }

    fun dismissPending() {
        if (_state.value.actionBusy) return
        _state.update { it.copy(pending = null) }
    }

    fun requestConfirmation() {
        val current = _state.value
        val dialog = current.dialog ?: return
        if (current.actionBusy) return
        _state.update { it.copy(actionBusy = true, actionError = null, actionResult = null) }
        viewModelScope.launch {
            try {
                val confirmation = dispatcher.requestAction(dialog.action, unit = DISPATCHER_UNIT)
                _state.update { it.copy(actionBusy = false, dialog = null, pending = confirmation) }
            } catch (e: CancellationException) {
                throw e
            } catch (e: UnauthorizedException) {
                endSession()
            } catch (e: Exception) {
                _state.update { it.copy(actionBusy = false, dialog = null, actionError = exceptionToError(e)) }
            }
        }
    }

    fun confirmAction() {
        val current = _state.value
        val pending = current.pending ?: return
        if (current.actionBusy) return
        _state.update { it.copy(actionBusy = true, actionError = null) }
        viewModelScope.launch {
            try {
                val result = dispatcher.confirmAction(pending.confirmationId)
                _state.update {
                    it.copy(
                        actionBusy = false,
                        pending = null,
                        actionResult = ActionResultNotice(result.status == "ok", result.message),
                    )
                }
                loadStatus(initial = false)
            } catch (e: CancellationException) {
                throw e
            } catch (e: UnauthorizedException) {
                endSession()
            } catch (e: Exception) {
                _state.update {
                    it.copy(actionBusy = false, pending = null, actionError = exceptionToError(e))
                }
            }
        }
    }

    fun dismissActionResult() {
        _state.update { it.copy(actionResult = null) }
    }

    fun consumeSessionEnded() {
        _state.update { it.copy(sessionEnded = false) }
    }

    private suspend fun loadStatus(initial: Boolean) {
        _state.update {
            if (initial) it.copy(loading = true, error = null)
            else it.copy(refreshing = true, error = null)
        }
        try {
            val status = dispatcher.fetchStatus()
            _state.update {
                it.copy(
                    loading = false,
                    refreshing = false,
                    status = status,
                    error = null,
                )
            }
        } catch (e: CancellationException) {
            throw e
        } catch (e: UnauthorizedException) {
            endSession()
        } catch (e: Exception) {
            _state.update {
                it.copy(loading = false, refreshing = false, error = exceptionToError(e))
            }
        }
    }

    private suspend fun loadLogInternal(name: String, lines: Int) {
        try {
            val data = dispatcher.fetchLog(name, lines)
            _state.update {
                it.copy(
                    logLoading = false,
                    logData = data,
                    logError = data.error?.let { message -> DashboardError.Server(message) },
                )
            }
        } catch (e: CancellationException) {
            throw e
        } catch (e: UnauthorizedException) {
            endSession()
        } catch (e: Exception) {
            _state.update {
                it.copy(logLoading = false, logData = null, logError = exceptionToError(e))
            }
        }
    }

    private suspend fun endSession() {
        runCatching { auth.clearSession() }
        _state.update {
            it.copy(
                sessionEnded = true,
                loading = false,
                refreshing = false,
                logLoading = false,
                actionBusy = false,
            )
        }
    }
}
