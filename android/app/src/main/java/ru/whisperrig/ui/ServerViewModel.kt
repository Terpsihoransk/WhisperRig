package ru.whisperrig.ui

import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import ru.whisperrig.data.AuditItemDto
import ru.whisperrig.data.AuthRepository
import ru.whisperrig.data.ConfirmationDto
import ru.whisperrig.data.DashboardData
import ru.whisperrig.data.DashboardRepository
import ru.whisperrig.data.ServerCatalogDto
import ru.whisperrig.data.ServerLogsDto
import ru.whisperrig.data.ServerRepository
import ru.whisperrig.data.UnauthorizedException

data class ServerUiState(
    val snapshotLoading: Boolean = true,
    val snapshotRefreshing: Boolean = false,
    val snapshot: DashboardData? = null,
    val snapshotError: DashboardError? = null,
    val catalogLoading: Boolean = true,
    val catalog: ServerCatalogDto? = null,
    val catalogError: DashboardError? = null,
    val auditLoading: Boolean = false,
    val audit: List<AuditItemDto> = emptyList(),
    val auditError: DashboardError? = null,
    val logUnit: String = "youtrack-dispatcher",
    val logLines: Int = 200,
    val logsLoading: Boolean = true,
    val logs: ServerLogsDto? = null,
    val logsError: DashboardError? = null,
    val dialog: ActionDialogState? = null,
    val pending: ConfirmationDto? = null,
    val word: String = "",
    val actionBusy: Boolean = false,
    val actionError: DashboardError? = null,
    val actionResult: ActionResultNotice? = null,
    val sessionEnded: Boolean = false,
)

class ServerViewModel(
    private val server: ServerRepository,
    private val dashboard: DashboardRepository,
    private val auth: AuthRepository,
) : ViewModel() {
    private val _state = MutableStateFlow(ServerUiState())
    val state: StateFlow<ServerUiState> = _state
    private var started = false

    fun start() {
        if (started) return
        started = true
        viewModelScope.launch { loadSnapshot(initial = true) }
        viewModelScope.launch {
            loadCatalog()
            if (!_state.value.sessionEnded) {
                val current = _state.value
                loadLogsInternal(current.logUnit, current.logLines)
            }
        }
        viewModelScope.launch { loadAudit() }
    }

    fun refresh() {
        if (_state.value.snapshotRefreshing || _state.value.sessionEnded) return
        viewModelScope.launch { loadSnapshot(initial = _state.value.snapshot == null) }
        viewModelScope.launch { loadCatalog() }
        viewModelScope.launch { loadAudit() }
    }

    fun selectLogUnit(unit: String) {
        _state.update {
            if (it.logUnit == unit) it
            else it.copy(logUnit = unit, logs = null, logsError = null)
        }
    }

    fun selectLogLines(lines: Int) {
        _state.update { it.copy(logLines = lines) }
    }

    fun loadLogs() {
        val current = _state.value
        val unit = current.logUnit.takeIf { it.isNotBlank() } ?: return
        if (current.logsLoading) return
        viewModelScope.launch { loadLogsInternal(unit, current.logLines) }
    }

    fun openAction(action: String, label: String, unit: String?, description: String) {
        _state.update {
            it.copy(
                dialog = ActionDialogState(action = action, label = label, unit = unit, description = description),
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
        _state.update { it.copy(pending = null, word = "") }
    }

    fun updateWord(value: String) {
        _state.update { it.copy(word = value) }
    }

    fun requestConfirmation() {
        val current = _state.value
        val dialog = current.dialog ?: return
        if (current.actionBusy) return
        _state.update { it.copy(actionBusy = true, actionError = null, actionResult = null) }
        viewModelScope.launch {
            try {
                val confirmation = server.requestAction(dialog.action, dialog.unit, dialog.container)
                _state.update {
                    it.copy(
                        actionBusy = false,
                        dialog = null,
                        pending = confirmation,
                        word = "",
                    )
                }
                loadAuditInternal()
            } catch (e: CancellationException) {
                throw e
            } catch (e: UnauthorizedException) {
                endSession()
            } catch (e: Exception) {
                _state.update {
                    it.copy(actionBusy = false, dialog = null, actionError = exceptionToError(e))
                }
                loadAuditInternal()
            }
        }
    }

    fun confirmAction() {
        val current = _state.value
        val pending = current.pending ?: return
        if (current.actionBusy) return
        val word = if (pending.requiresWord) current.word.trim() else null
        _state.update { it.copy(actionBusy = true, actionError = null) }
        viewModelScope.launch {
            try {
                val result = server.confirmAction(pending.confirmationId, word)
                _state.update {
                    it.copy(
                        actionBusy = false,
                        pending = null,
                        word = "",
                        actionResult = ActionResultNotice(result.status == "ok", result.message),
                    )
                }
                loadSnapshotInternal(initial = false)
                loadAuditInternal()
            } catch (e: CancellationException) {
                throw e
            } catch (e: UnauthorizedException) {
                endSession()
            } catch (e: Exception) {
                _state.update {
                    it.copy(
                        actionBusy = false,
                        pending = null,
                        word = "",
                        actionError = exceptionToError(e),
                    )
                }
                loadAuditInternal()
            }
        }
    }

    fun dismissActionResult() {
        _state.update { it.copy(actionResult = null) }
    }

    fun consumeSessionEnded() {
        _state.update { it.copy(sessionEnded = false) }
    }

    private suspend fun loadSnapshot(initial: Boolean) {
        loadSnapshotInternal(initial)
    }

    private suspend fun loadSnapshotInternal(initial: Boolean) {
        _state.update {
            if (initial) it.copy(snapshotLoading = true, snapshotError = null)
            else it.copy(snapshotRefreshing = true, snapshotError = null)
        }
        try {
            val data = dashboard.fetchSnapshot()
            _state.update {
                it.copy(
                    snapshotLoading = false,
                    snapshotRefreshing = false,
                    snapshot = data,
                    snapshotError = null,
                )
            }
        } catch (e: CancellationException) {
            throw e
        } catch (e: UnauthorizedException) {
            endSession()
        } catch (e: Exception) {
            _state.update {
                it.copy(
                    snapshotLoading = false,
                    snapshotRefreshing = false,
                    snapshotError = exceptionToError(e),
                )
            }
        }
    }

    private suspend fun loadCatalog() {
        _state.update { it.copy(catalogLoading = true, catalogError = null) }
        try {
            val catalog = server.fetchCatalog()
            _state.update { current ->
                val logUnits = catalog.logUnits.map { it.unit }
                val unit = current.logUnit.takeIf { logUnits.isEmpty() || it in logUnits }
                    ?: logUnits.firstOrNull()
                    ?: current.logUnit
                current.copy(
                    catalogLoading = false,
                    catalog = catalog,
                    catalogError = null,
                    logUnit = unit,
                )
            }
        } catch (e: CancellationException) {
            throw e
        } catch (e: UnauthorizedException) {
            endSession()
        } catch (e: Exception) {
            _state.update { it.copy(catalogLoading = false, catalogError = exceptionToError(e)) }
        }
    }

    private suspend fun loadAudit() {
        loadAuditInternal()
    }

    private suspend fun loadAuditInternal() {
        _state.update { it.copy(auditLoading = true) }
        try {
            val items = server.fetchAudit()
            _state.update { it.copy(auditLoading = false, audit = items, auditError = null) }
        } catch (e: CancellationException) {
            throw e
        } catch (e: UnauthorizedException) {
            endSession()
        } catch (e: Exception) {
            _state.update { it.copy(auditLoading = false, auditError = exceptionToError(e)) }
        }
    }

    private suspend fun loadLogsInternal(unit: String, lines: Int) {
        _state.update { it.copy(logsLoading = true, logsError = null) }
        try {
            val data = server.fetchLogs(unit, lines)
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

    private suspend fun endSession() {
        runCatching { auth.clearSession() }
        _state.update {
            it.copy(
                sessionEnded = true,
                snapshotLoading = false,
                snapshotRefreshing = false,
                catalogLoading = false,
                auditLoading = false,
                logsLoading = false,
                actionBusy = false,
            )
        }
    }
}
