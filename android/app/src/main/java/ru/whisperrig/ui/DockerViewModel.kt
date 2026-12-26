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
import ru.whisperrig.data.DockerContainerDto
import ru.whisperrig.data.DockerLogsDto
import ru.whisperrig.data.DockerRepository
import ru.whisperrig.data.UnauthorizedException

data class DockerUiState(
    val containersLoading: Boolean = true,
    val refreshing: Boolean = false,
    val containers: List<DockerContainerDto>? = null,
    val error: DashboardError? = null,
    val selectedName: String? = null,
    val logLines: Int = 200,
    val logsLoading: Boolean = false,
    val logs: DockerLogsDto? = null,
    val logsError: DashboardError? = null,
    val dialog: ActionDialogState? = null,
    val pending: ConfirmationDto? = null,
    val actionBusy: Boolean = false,
    val actionError: DashboardError? = null,
    val actionResult: ActionResultNotice? = null,
    val sessionEnded: Boolean = false,
)

class DockerViewModel(
    private val docker: DockerRepository,
    private val auth: AuthRepository,
) : ViewModel() {
    private val _state = MutableStateFlow(DockerUiState())
    val state: StateFlow<DockerUiState> = _state
    private var started = false

    fun start() {
        if (started) return
        started = true
        viewModelScope.launch { loadContainers(initial = true) }
    }

    fun refresh() {
        val current = _state.value
        if (current.refreshing || current.containersLoading || current.sessionEnded) return
        viewModelScope.launch { loadContainers(initial = false) }
    }

    fun selectContainer(name: String) {
        _state.update {
            if (it.selectedName == name) it
            else it.copy(selectedName = name, logs = null, logsError = null)
        }
    }

    fun selectLogLines(lines: Int) {
        _state.update { it.copy(logLines = lines) }
    }

    fun loadLogs() {
        val current = _state.value
        val container = current.selectedName ?: return
        if (current.logsLoading) return
        _state.update { it.copy(logsLoading = true, logsError = null) }
        viewModelScope.launch {
            try {
                val data = docker.fetchLogs(container, current.logLines)
                _state.update {
                    it.copy(
                        logsLoading = false,
                        logs = data,
                        logsError = data.error?.let { message -> DashboardError.Server(message) },
                    )
                }
            } catch (e: CancellationException) {
                throw e
            } catch (e: UnauthorizedException) {
                endSession()
            } catch (e: Exception) {
                _state.update {
                    it.copy(logsLoading = false, logs = null, logsError = exceptionToError(e))
                }
            }
        }
    }

    fun openAction(action: String, label: String, description: String) {
        val container = _state.value.selectedName ?: return
        _state.update {
            it.copy(
                dialog = ActionDialogState(
                    action = action,
                    label = label,
                    container = container,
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
                val confirmation = docker.requestAction(dialog.action, unit = null, container = dialog.container)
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
                val result = docker.confirmAction(pending.confirmationId)
                _state.update {
                    it.copy(
                        actionBusy = false,
                        pending = null,
                        actionResult = ActionResultNotice(result.status == "ok", result.message),
                    )
                }
                loadContainersInternal(initial = false)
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

    private suspend fun loadContainers(initial: Boolean) {
        loadContainersInternal(initial)
    }

    private suspend fun loadContainersInternal(initial: Boolean) {
        _state.update {
            if (initial) it.copy(containersLoading = true, error = null)
            else it.copy(refreshing = true, error = null)
        }
        try {
            val response = docker.fetchContainers()
            if (response.error != null) {
                _state.update {
                    it.copy(
                        containersLoading = false,
                        refreshing = false,
                        containers = emptyList(),
                        error = DashboardError.Server(response.error),
                        selectedName = null,
                        logs = null,
                        logsError = null,
                    )
                }
                return
            }
            _state.update { current ->
                val selected = current.selectedName?.takeIf { name ->
                    response.containers.any { it.name == name }
                } ?: response.containers.firstOrNull()?.name
                val selectionChanged = selected != current.selectedName
                current.copy(
                    containersLoading = false,
                    refreshing = false,
                    containers = response.containers,
                    error = null,
                    selectedName = selected,
                    logs = if (selectionChanged) null else current.logs,
                    logsError = if (selectionChanged) null else current.logsError,
                )
            }
        } catch (e: CancellationException) {
            throw e
        } catch (e: UnauthorizedException) {
            endSession()
        } catch (e: Exception) {
            _state.update {
                it.copy(
                    containersLoading = false,
                    refreshing = false,
                    containers = emptyList(),
                    error = exceptionToError(e),
                    selectedName = null,
                    logs = null,
                    logsError = null,
                )
            }
        }
    }

    private suspend fun endSession() {
        runCatching { auth.clearSession() }
        _state.update {
            it.copy(
                sessionEnded = true,
                containersLoading = false,
                refreshing = false,
                logsLoading = false,
                actionBusy = false,
            )
        }
    }
}
