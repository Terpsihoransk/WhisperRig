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
import ru.whisperrig.data.LeadBoardColumnDto
import ru.whisperrig.data.LeadDto
import ru.whisperrig.data.LeadListRequest
import ru.whisperrig.data.LeadsRepository
import ru.whisperrig.data.NetworkException
import ru.whisperrig.data.UnauthorizedException
import ru.whisperrig.data.leadSearchHint
import ru.whisperrig.data.normalizeLeadSearch
import ru.whisperrig.data.parseLeadDetailPayload
import java.time.Instant
import java.time.temporal.ChronoUnit

enum class LeadsViewMode { List, Board }

enum class LeadsPeriod(val days: Int) {
    All(0),
    Week(7),
    Month(30),
}

enum class LeadSearchMatch(val value: String) {
    Contains("contains"),
    Prefix("prefix"),
}

data class LeadBoardColumnState(
    val items: List<LeadDto> = emptyList(),
    val nextCursor: String? = null,
)

data class LeadsUiState(
    val initialized: Boolean = false,
    val viewMode: LeadsViewMode = LeadsViewMode.List,
    val loading: Boolean = false,
    val refreshing: Boolean = false,
    val items: List<LeadDto> = emptyList(),
    val nextCursor: String? = null,
    val columns: Map<String, LeadBoardColumnState> = emptyMap(),
    val counts: Map<String, Int> = emptyMap(),
    val statusFilter: String? = null,
    val period: LeadsPeriod = LeadsPeriod.All,
    val searchInput: String = "",
    val searchQuery: String = "",
    val match: LeadSearchMatch = LeadSearchMatch.Contains,
    val searchHint: String? = null,
    val loadingMore: Boolean = false,
    val loadingColumns: Set<String> = emptySet(),
    val error: DashboardError? = null,
    val notice: String? = null,
    val noticeOk: Boolean = true,
    val sessionEnded: Boolean = false,
) {
    val hasData: Boolean
        get() = items.isNotEmpty() || columns.values.any { it.items.isNotEmpty() }
}

/**
 * Экран «Лиды»: данные живут только в памяти ViewModel.
 * Никаких сохранений ПДн на диск, фоновых опросов и автообновления при возврате.
 */
class LeadsViewModel(
    private val repository: LeadsRepository,
    private val auth: AuthRepository,
    private val now: () -> Instant = { Instant.now() },
) : ViewModel() {
    private val _state = MutableStateFlow(LeadsUiState())
    val state: StateFlow<LeadsUiState> = _state

    private var listLoaded = false
    private var boardLoaded = false
    private var requestGeneration = 0

    fun start(wide: Boolean) {
        if (_state.value.initialized) return
        val mode = if (wide) LeadsViewMode.Board else LeadsViewMode.List
        _state.update { it.copy(initialized = true, viewMode = mode) }
        launchLoad(mode, showLoading = true, silent = false)
    }

    fun setViewMode(mode: LeadsViewMode) {
        val current = _state.value
        if (!current.initialized || current.sessionEnded || current.viewMode == mode) return
        _state.update { it.copy(viewMode = mode, error = null, notice = null) }
        val loaded = if (mode == LeadsViewMode.List) listLoaded else boardLoaded
        if (!loaded) launchLoad(mode, showLoading = true, silent = false)
    }

    fun selectStatusFilter(status: String?) {
        val current = _state.value
        val next = status?.takeIf { it in ru.whisperrig.data.LEAD_STATUSES }
        if (current.statusFilter == next) return
        _state.update { it.copy(statusFilter = next) }
        reloadAfterFilterChange()
    }

    fun selectPeriod(period: LeadsPeriod) {
        if (_state.value.period == period) return
        _state.update { it.copy(period = period) }
        reloadAfterFilterChange()
    }

    fun onSearchInputChange(value: String) {
        _state.update { it.copy(searchInput = value) }
    }

    fun submitSearch() {
        val current = _state.value
        val hint = leadSearchHint(current.searchInput)
        if (hint != null) {
            _state.update { it.copy(searchHint = hint) }
            return
        }
        val query = normalizeLeadSearch(current.searchInput)
        _state.update { it.copy(searchHint = null) }
        if (query == current.searchQuery) {
            if (current.initialized && !current.sessionEnded) refresh()
            return
        }
        _state.update { it.copy(searchQuery = query) }
        listLoaded = false
        boardLoaded = false
        if (!current.initialized || current.sessionEnded) return
        if (current.viewMode == LeadsViewMode.List) {
            _state.update { it.copy(items = emptyList(), nextCursor = null) }
        } else {
            _state.update { it.copy(columns = emptyMap()) }
        }
        launchLoad(current.viewMode, showLoading = true, silent = false)
    }

    fun selectMatch(match: LeadSearchMatch) {
        val current = _state.value
        if (current.match == match) return
        _state.update { it.copy(match = match) }
        if (current.searchQuery.isNotBlank() && current.initialized && !current.sessionEnded) {
            listLoaded = false
            boardLoaded = false
            launchLoad(current.viewMode, showLoading = true, silent = false)
        }
    }

    fun refresh() {
        val current = _state.value
        if (!current.initialized || current.loading || current.refreshing || current.sessionEnded) return
        listLoaded = false
        boardLoaded = false
        launchLoad(current.viewMode, showLoading = false, silent = false)
    }

    fun loadMore() {
        val current = _state.value
        if (
            current.viewMode != LeadsViewMode.List ||
            current.loadingMore ||
            current.nextCursor.isNullOrBlank() ||
            current.sessionEnded
        ) {
            return
        }
        val gen = requestGeneration
        val cursor = current.nextCursor
        _state.update { it.copy(loadingMore = true, error = null) }
        viewModelScope.launch {
            try {
                val data = repository.fetchList(listRequest(current, cursor = cursor))
                if (gen != requestGeneration) return@launch
                _state.update {
                    it.copy(
                        loadingMore = false,
                        items = mergeLeads(it.items, data.items),
                        nextCursor = data.nextCursor,
                        counts = data.counts,
                    )
                }
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                if (gen != requestGeneration) return@launch
                handleFailure(e) { error ->
                    _state.update { it.copy(loadingMore = false, error = error) }
                }
            }
        }
    }

    fun loadMoreColumn(status: String) {
        val current = _state.value
        if (current.sessionEnded || current.loadingColumns.contains(status)) return
        val column = current.columns[status] ?: return
        if (column.nextCursor.isNullOrBlank()) return
        val gen = requestGeneration
        val cursor = column.nextCursor
        _state.update { it.copy(loadingColumns = it.loadingColumns + status, error = null) }
        viewModelScope.launch {
            try {
                val request = listRequest(current, cursor = cursor, statusOverride = status)
                val data = repository.fetchList(request)
                if (gen != requestGeneration) return@launch
                _state.update { state ->
                    val existing = state.columns[status] ?: LeadBoardColumnState()
                    state.copy(
                        loadingColumns = state.loadingColumns - status,
                        columns = state.columns + (
                            status to LeadBoardColumnState(
                                items = mergeLeads(existing.items, data.items),
                                nextCursor = data.nextCursor,
                            )
                            ),
                        counts = data.counts,
                    )
                }
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                if (gen != requestGeneration) return@launch
                handleFailure(e) { error ->
                    _state.update { it.copy(loadingColumns = it.loadingColumns - status, error = error) }
                }
            }
        }
    }

    fun updateStatus(leadId: String, newStatus: String) {
        val current = _state.value
        if (current.sessionEnded) return
        val lead = findLead(current, leadId) ?: return
        if (lead.status == newStatus) return
        viewModelScope.launch {
            try {
                val detail = repository.updateLead(leadId, lead.revision, mapOf("status" to newStatus))
                applyLeadUpdate(detail.lead)
                val warning = if (!detail.telegramSynced) {
                    detail.telegramError
                        ?: "Статус сохранён, но карточка в Telegram не обновлена. Повторите отправку из карточки заявки."
                } else {
                    null
                }
                _state.update {
                    it.copy(
                        notice = warning,
                        noticeOk = warning == null,
                        error = null,
                    )
                }
                reloadSilently()
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                if (isUnauthorized(e)) {
                    endSession()
                    return@launch
                }
                if (e is ApiException && e.status == 409) {
                    val fresh = parseLeadDetailPayload(e.payload)
                    if (fresh != null) applyLeadUpdate(fresh.lead)
                    _state.update {
                        it.copy(
                            notice = "Заявка изменилась. Показаны свежие данные.",
                            noticeOk = false,
                            error = null,
                        )
                    }
                    if (fresh == null) reloadSilently()
                } else {
                    _state.update { it.copy(error = mapError(e)) }
                }
            }
        }
    }

    fun retryTelegram(leadId: String) {
        if (_state.value.sessionEnded) return
        viewModelScope.launch {
            try {
                val detail = repository.syncTelegram(leadId)
                applyLeadUpdate(detail.lead)
                val ok = detail.telegramSynced
                val text = if (ok) {
                    "Карточка в Telegram обновлена"
                } else {
                    detail.telegramError ?: "Карточка в Telegram не обновлена."
                }
                _state.update { it.copy(notice = text, noticeOk = ok, error = null) }
                reloadSilently()
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                if (isUnauthorized(e)) {
                    endSession()
                    return@launch
                }
                _state.update { it.copy(error = mapError(e)) }
            }
        }
    }

    fun clearNotice() {
        _state.update { it.copy(notice = null) }
    }

    fun consumeSessionEnded() {
        _state.update { it.copy(sessionEnded = false) }
    }

    private fun reloadAfterFilterChange() {
        val current = _state.value
        if (!current.initialized || current.sessionEnded) return
        listLoaded = false
        boardLoaded = false
        if (current.viewMode == LeadsViewMode.List) {
            _state.update { it.copy(items = emptyList(), nextCursor = null, error = null) }
        } else {
            _state.update { it.copy(columns = emptyMap(), error = null) }
        }
        launchLoad(current.viewMode, showLoading = true, silent = false)
    }

    private fun reloadSilently() {
        val current = _state.value
        if (!current.initialized || current.sessionEnded) return
        listLoaded = false
        boardLoaded = false
        launchLoad(current.viewMode, showLoading = false, silent = true)
    }

    private fun launchLoad(viewMode: LeadsViewMode, showLoading: Boolean, silent: Boolean) {
        val gen = ++requestGeneration
        _state.update {
            it.copy(
                viewMode = viewMode,
                loading = showLoading,
                refreshing = !silent && !showLoading,
                loadingMore = false,
                loadingColumns = emptySet(),
                error = null,
            )
        }
        val current = _state.value
        val from = periodFrom(current.period)
        viewModelScope.launch {
            try {
                if (viewMode == LeadsViewMode.List) {
                    val data = repository.fetchList(listRequest(current, from = from, cursor = null))
                    if (gen != requestGeneration) return@launch
                    listLoaded = true
                    _state.update {
                        it.copy(
                            loading = false,
                            refreshing = false,
                            items = data.items,
                            nextCursor = data.nextCursor,
                            counts = data.counts,
                        )
                    }
                } else {
                    val data = repository.fetchBoard(
                        from = from,
                        to = null,
                        q = current.searchQuery.takeIf { it.isNotBlank() },
                        match = current.match.value,
                    )
                    if (gen != requestGeneration) return@launch
                    boardLoaded = true
                    _state.update {
                        it.copy(
                            loading = false,
                            refreshing = false,
                            columns = data.columns.mapValues { (_, column) ->
                                column.toState()
                            },
                            counts = data.counts,
                        )
                    }
                }
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                if (gen != requestGeneration) return@launch
                handleFailure(e) { error ->
                    _state.update { it.copy(loading = false, refreshing = false, error = error) }
                }
            }
        }
    }

    private fun LeadBoardColumnDto.toState(): LeadBoardColumnState =
        LeadBoardColumnState(items = items, nextCursor = nextCursor)

    private fun listRequest(
        state: LeadsUiState,
        from: String? = periodFrom(state.period),
        cursor: String? = state.nextCursor,
        statusOverride: String? = state.statusFilter,
    ): LeadListRequest = LeadListRequest(
        status = statusOverride,
        from = from,
        to = null,
        q = state.searchQuery.takeIf { it.isNotBlank() },
        match = state.match.value,
        limit = 20,
        cursor = cursor,
    )

    private fun periodFrom(period: LeadsPeriod): String? {
        if (period.days <= 0) return null
        return now().minus(period.days.toLong(), ChronoUnit.DAYS).toString()
    }

    private fun applyLeadUpdate(lead: LeadDto) {
        _state.update { state ->
            state.copy(
                items = state.items.map { if (it.id == lead.id) lead else it },
                columns = state.columns.mapValues { (_, column) ->
                    column.copy(items = column.items.map { if (it.id == lead.id) lead else it })
                },
            )
        }
    }

    private fun findLead(state: LeadsUiState, leadId: String): LeadDto? =
        state.items.firstOrNull { it.id == leadId }
            ?: state.columns.values.asSequence()
                .flatMap { it.items.asSequence() }
                .firstOrNull { it.id == leadId }

    private fun mergeLeads(existing: List<LeadDto>, incoming: List<LeadDto>): List<LeadDto> {
        val seen = existing.mapTo(mutableSetOf()) { it.id }
        val result = existing.toMutableList()
        incoming.forEach { lead ->
            if (seen.add(lead.id)) result += lead
        }
        return result
    }

    private fun isUnauthorized(e: Throwable): Boolean =
        e is UnauthorizedException || (e is ApiException && e.status == 401)

    private fun mapError(e: Throwable): DashboardError = when (e) {
        is NetworkException -> DashboardError.Network
        is ApiException -> DashboardError.Server(e.message)
        else -> DashboardError.Network
    }

    private suspend fun handleFailure(e: Exception, onOther: (DashboardError) -> Unit) {
        if (isUnauthorized(e)) {
            endSession()
        } else {
            onOther(mapError(e))
        }
    }

    private suspend fun endSession() {
        runCatching { auth.clearSession() }
        requestGeneration += 1
        listLoaded = false
        boardLoaded = false
        _state.value = LeadsUiState(sessionEnded = true)
    }
}
