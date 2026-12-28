package ru.whisperrig.ui

import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import ru.whisperrig.data.AuthRepository
import ru.whisperrig.data.UnauthorizedException
import ru.whisperrig.data.YtBoardDto
import ru.whisperrig.data.YtIssueDto
import ru.whisperrig.data.YtIssueUpdate
import ru.whisperrig.data.YtUserDto
import ru.whisperrig.data.YouTrackRepository
import ru.whisperrig.data.apiId
import ru.whisperrig.data.columnNames

const val YOUTRACK_POLL_INTERVAL_MS = 12_000L

enum class YouTrackMode { Board, My, Search }

enum class YouTrackCreateValidation { ProjectRequired, SummaryRequired }

sealed interface YouTrackNotice {
    data object IssueSaved : YouTrackNotice
    data object CommentAdded : YouTrackNotice
    data class IssueCreated(val idReadable: String) : YouTrackNotice
}

data class YouTrackUiState(
    val boardsLoading: Boolean = true,
    val boards: List<YtBoardDto>? = null,
    val boardsError: DashboardError? = null,
    val selectedBoardId: String? = null,
    val board: YtBoardDto? = null,
    val issuesLoading: Boolean = false,
    val issues: List<YtIssueDto>? = null,
    val issuesError: DashboardError? = null,
    val mode: YouTrackMode = YouTrackMode.Board,
    val boardsOpen: Boolean = false,
    val compact: Boolean = false,
    val selectedColumn: String? = null,
    val myLoading: Boolean = false,
    val myIssues: List<YtIssueDto>? = null,
    val myError: DashboardError? = null,
    val searchInput: String = "",
    val searchQuery: String = "",
    val searchLoading: Boolean = false,
    val searchResults: List<YtIssueDto>? = null,
    val searchError: DashboardError? = null,
    val users: List<YtUserDto> = emptyList(),
    val me: YtUserDto? = null,
    val usersError: DashboardError? = null,
    val refreshing: Boolean = false,
    val openIssueId: String? = null,
    val issue: YtIssueDto? = null,
    val issueLoading: Boolean = false,
    val issueError: DashboardError? = null,
    val detailState: String = "",
    val detailAssigneeId: String = "",
    val commentDraft: String = "",
    val commentSaving: Boolean = false,
    val commentError: DashboardError? = null,
    val saving: Boolean = false,
    val saveError: DashboardError? = null,
    val createOpen: Boolean = false,
    val createProjectId: String = "",
    val createSummary: String = "",
    val createDescription: String = "",
    val createState: String = "",
    val createAssigneeId: String = "",
    val createSaving: Boolean = false,
    val createError: DashboardError? = null,
    val createValidation: YouTrackCreateValidation? = null,
    val notice: YouTrackNotice? = null,
    val sessionEnded: Boolean = false,
)

class YouTrackViewModel(
    private val repository: YouTrackRepository,
    private val auth: AuthRepository,
    private val pollIntervalMillis: Long = YOUTRACK_POLL_INTERVAL_MS,
) : ViewModel() {
    private val _state = MutableStateFlow(YouTrackUiState())
    val state: StateFlow<YouTrackUiState> = _state
    private var started = false
    private var boardRequest = 0
    private var myRequest = 0
    private var searchRequest = 0
    private var issueRequest = 0
    private var pollingJob: Job? = null

    fun start() {
        if (started) {
            startPolling()
            return
        }
        started = true
        viewModelScope.launch {
            loadBoardsInternal(initial = true)
            if (_state.value.sessionEnded) return@launch
            val boardId = _state.value.selectedBoardId
            if (boardId != null && _state.value.issues == null) {
                loadBoardIssuesInternal(boardId, showLoading = true)
            }
        }
        viewModelScope.launch { loadUsersInternal() }
        startPolling()
    }

    /** Останавливает фоновый опрос; вызывается экраном на ON_STOP, чтобы не было трафика в фоне. */
    fun stopPolling() {
        pollingJob?.cancel()
        pollingJob = null
    }

    private fun startPolling() {
        if (pollingJob?.isActive == true) return
        pollingJob = viewModelScope.launch {
            while (isActive) {
                delay(pollIntervalMillis)
                if (_state.value.sessionEnded) break
                pollOnce()
            }
        }
    }

    fun refresh() {
        val current = _state.value
        if (current.refreshing || current.sessionEnded) return
        _state.update { it.copy(refreshing = true, notice = null) }
        viewModelScope.launch {
            try {
                loadBoardsInternal(initial = current.boards == null)
                if (_state.value.sessionEnded) return@launch
                val openId = _state.value.openIssueId
                if (openId != null) {
                    loadIssueInternal(openId, showLoading = _state.value.issue == null)
                } else {
                    reloadCurrentInternal()
                }
                if (_state.value.sessionEnded) return@launch
                loadUsersInternal()
            } finally {
                _state.update { it.copy(refreshing = false) }
            }
        }
    }

    fun openBoards() {
        _state.update { it.copy(boardsOpen = true, notice = null) }
    }

    fun closeBoards() {
        _state.update { it.copy(boardsOpen = false) }
    }

    fun selectBoard(boardId: String) {
        val current = _state.value
        if (current.selectedBoardId == boardId) {
            _state.update { it.copy(boardsOpen = false) }
            return
        }
        val boards = current.boards ?: return
        val board = boards.firstOrNull { it.id == boardId } ?: return
        val columns = board.columnNames()
        _state.update {
            it.copy(
                selectedBoardId = boardId,
                boardsOpen = false,
                board = board,
                issues = null,
                issuesLoading = true,
                issuesError = null,
                selectedColumn = columns.firstOrNull(),
                notice = null,
            )
        }
        viewModelScope.launch { loadBoardIssuesInternal(boardId, showLoading = true) }
    }

    fun selectMode(mode: YouTrackMode) {
        val current = _state.value
        if (current.mode == mode) return
        _state.update { it.copy(mode = mode, notice = null) }
        when (mode) {
            YouTrackMode.Board -> {
                val boardId = _state.value.selectedBoardId
                if (boardId != null && (_state.value.issues == null || _state.value.issuesError != null)) {
                    viewModelScope.launch {
                        loadBoardIssuesInternal(boardId, showLoading = _state.value.issues == null)
                    }
                }
            }
            YouTrackMode.My -> {
                if (_state.value.myIssues == null || _state.value.myError != null) {
                    viewModelScope.launch {
                        loadMyIssuesInternal(showLoading = _state.value.myIssues == null)
                    }
                }
            }
            YouTrackMode.Search -> Unit
        }
    }

    fun toggleCompact() {
        _state.update { it.copy(compact = !it.compact) }
    }

    fun selectColumn(column: String) {
        _state.update { it.copy(selectedColumn = column) }
    }

    fun updateSearchInput(value: String) {
        _state.update { it.copy(searchInput = value) }
    }

    fun submitSearch() {
        val query = _state.value.searchInput.trim()
        if (query.isEmpty()) {
            searchRequest += 1
            _state.update {
                it.copy(
                    searchQuery = "",
                    searchResults = null,
                    searchLoading = false,
                    searchError = null,
                )
            }
            return
        }
        if (_state.value.searchLoading) return
        _state.update {
            it.copy(
                searchQuery = query,
                searchResults = null,
                searchLoading = true,
                searchError = null,
                notice = null,
            )
        }
        viewModelScope.launch { loadSearchInternal(query, showLoading = true) }
    }

    fun openIssue(issueId: String) {
        if (issueId.isBlank()) return
        _state.update {
            it.copy(
                openIssueId = issueId,
                issue = null,
                issueLoading = true,
                issueError = null,
                detailState = "",
                detailAssigneeId = "",
                commentDraft = "",
                commentSaving = false,
                commentError = null,
                saving = false,
                saveError = null,
            )
        }
        viewModelScope.launch { loadIssueInternal(issueId, showLoading = true) }
    }

    fun closeIssue() {
        issueRequest += 1
        _state.update {
            it.copy(
                openIssueId = null,
                issue = null,
                issueLoading = false,
                issueError = null,
                detailState = "",
                detailAssigneeId = "",
                commentDraft = "",
                commentSaving = false,
                commentError = null,
                saving = false,
                saveError = null,
            )
        }
    }

    fun retryIssue() {
        val issueId = _state.value.openIssueId ?: return
        if (_state.value.issueLoading) return
        viewModelScope.launch { loadIssueInternal(issueId, showLoading = true) }
    }

    fun updateDetailState(value: String) {
        if (_state.value.saving) return
        _state.update { it.copy(detailState = value, saveError = null) }
    }

    fun updateDetailAssignee(assigneeId: String) {
        if (_state.value.saving) return
        _state.update { it.copy(detailAssigneeId = assigneeId, saveError = null) }
    }

    fun saveIssue() {
        val current = _state.value
        val issue = current.issue ?: return
        if (current.saving) return
        val stateChanged = current.detailState != issue.state
        val assigneeChanged = current.detailAssigneeId != issue.assignee?.id.orEmpty()
        val update = YtIssueUpdate(
            state = if (stateChanged) current.detailState.trim().takeIf { it.isNotBlank() } else null,
            assigneeId = if (assigneeChanged) current.detailAssigneeId.trim().ifBlank { null } else null,
            assigneeSpecified = assigneeChanged,
        )
        if (stateChanged && update.state == null) {
            _state.update {
                it.copy(saveError = DashboardError.Server("Статус задачи не может быть пустым"))
            }
            return
        }
        if (update.isEmpty()) return
        val issueId = issue.apiId()
        _state.update { it.copy(saving = true, saveError = null, notice = null) }
        viewModelScope.launch {
            try {
                val updated = repository.updateIssue(issueId, update)
                _state.update { currentState ->
                    val lists = currentState.copy(
                        issues = replaceIssue(currentState.issues, updated),
                        myIssues = replaceIssue(currentState.myIssues, updated),
                        searchResults = replaceIssue(currentState.searchResults, updated),
                    )
                    // Ответ по уже закрытой задаче (или открытой другой) не должен менять состояние чужой карточки.
                    if (currentState.openIssueId != issueId) {
                        lists
                    } else {
                        lists.copy(
                            saving = false,
                            saveError = null,
                            issue = updated,
                            detailState = updated.state,
                            detailAssigneeId = updated.assignee?.id.orEmpty(),
                            notice = YouTrackNotice.IssueSaved,
                        )
                    }
                }
                reloadCurrentInternal()
            } catch (e: CancellationException) {
                throw e
            } catch (e: UnauthorizedException) {
                endSession()
            } catch (e: Exception) {
                _state.update { current ->
                    if (current.openIssueId == issueId) {
                        current.copy(saving = false, saveError = exceptionToError(e))
                    } else {
                        current
                    }
                }
            }
        }
    }

    fun updateCommentDraft(value: String) {
        if (_state.value.commentSaving) return
        _state.update { it.copy(commentDraft = value, commentError = null) }
    }

    fun submitComment() {
        val current = _state.value
        val issue = current.issue ?: return
        if (current.commentSaving) return
        val text = current.commentDraft.trim()
        if (text.isEmpty()) return
        val issueId = issue.apiId()
        _state.update { it.copy(commentSaving = true, commentError = null, notice = null) }
        viewModelScope.launch {
            try {
                val comment = repository.addComment(issueId, text)
                _state.update { currentState ->
                    val opened = currentState.issue
                    // Ответ по уже закрытой задаче (или открытой другой) не должен менять состояние чужой карточки.
                    if (currentState.openIssueId != issueId || opened == null) {
                        currentState
                    } else {
                        currentState.copy(
                            commentSaving = false,
                            commentError = null,
                            commentDraft = "",
                            issue = if (opened.apiId() == issueId) {
                                opened.copy(comments = opened.comments + comment)
                            } else {
                                opened
                            },
                            notice = YouTrackNotice.CommentAdded,
                        )
                    }
                }
                if (_state.value.openIssueId == issueId) {
                    loadIssueInternal(issueId, showLoading = false)
                }
            } catch (e: CancellationException) {
                throw e
            } catch (e: UnauthorizedException) {
                endSession()
            } catch (e: Exception) {
                _state.update { current ->
                    if (current.openIssueId == issueId) {
                        current.copy(commentSaving = false, commentError = exceptionToError(e))
                    } else {
                        current
                    }
                }
            }
        }
    }

    fun openCreate() {
        val current = _state.value
        if (current.createOpen || current.createSaving) return
        val board = current.board
            ?: current.boards?.firstOrNull { it.id == current.selectedBoardId }
            ?: current.boards?.firstOrNull()
        _state.update {
            it.copy(
                createOpen = true,
                createProjectId = board?.projects?.firstOrNull()?.id.orEmpty(),
                createSummary = "",
                createDescription = "",
                createState = board?.columnNames()?.firstOrNull().orEmpty(),
                createAssigneeId = current.me?.id.orEmpty(),
                createSaving = false,
                createError = null,
                createValidation = null,
                notice = null,
            )
        }
    }

    fun closeCreate() {
        if (_state.value.createSaving) return
        _state.update { it.copy(createOpen = false, createError = null, createValidation = null) }
    }

    fun updateCreateProject(projectId: String) {
        if (_state.value.createSaving) return
        _state.update {
            it.copy(
                createProjectId = projectId,
                createValidation = if (projectId.isNotBlank()) null else it.createValidation,
                createError = null,
            )
        }
    }

    fun updateCreateSummary(summary: String) {
        if (_state.value.createSaving) return
        _state.update {
            it.copy(
                createSummary = summary,
                createValidation = if (summary.trim().isNotEmpty()) null else it.createValidation,
                createError = null,
            )
        }
    }

    fun updateCreateDescription(description: String) {
        if (_state.value.createSaving) return
        _state.update { it.copy(createDescription = description, createError = null) }
    }

    fun updateCreateState(state: String) {
        if (_state.value.createSaving) return
        _state.update { it.copy(createState = state, createError = null) }
    }

    fun updateCreateAssignee(assigneeId: String) {
        if (_state.value.createSaving) return
        _state.update { it.copy(createAssigneeId = assigneeId, createError = null) }
    }

    fun submitCreate() {
        val current = _state.value
        if (current.createSaving) return
        val projectId = current.createProjectId.trim()
        val summary = current.createSummary.trim()
        val validation = when {
            projectId.isEmpty() -> YouTrackCreateValidation.ProjectRequired
            summary.isEmpty() -> YouTrackCreateValidation.SummaryRequired
            else -> null
        }
        if (validation != null) {
            _state.update { it.copy(createValidation = validation, createError = null) }
            return
        }
        val description = current.createDescription
        val stateName = current.createState.trim().ifBlank { null }
        val assigneeId = current.createAssigneeId.trim().ifBlank { null }
        _state.update {
            it.copy(
                createSaving = true,
                createError = null,
                createValidation = null,
                notice = null,
            )
        }
        viewModelScope.launch {
            try {
                val created = repository.createIssue(
                    projectId = projectId,
                    summary = summary,
                    description = description,
                    state = stateName,
                    assigneeId = assigneeId,
                )
                _state.update { currentState ->
                    val targetBoard = currentState.boards?.firstOrNull { board ->
                        board.projects.any { it.id == projectId }
                    }
                    val targetBoardId = targetBoard?.id ?: currentState.selectedBoardId
                    val boardChanged = targetBoard != null && targetBoard.id != currentState.selectedBoardId
                    currentState.copy(
                        createSaving = false,
                        createOpen = false,
                        createError = null,
                        createValidation = null,
                        createSummary = "",
                        createDescription = "",
                        mode = YouTrackMode.Board,
                        selectedBoardId = targetBoardId,
                        board = targetBoard ?: currentState.board,
                        issues = if (boardChanged) null else currentState.issues,
                        issuesError = if (boardChanged) null else currentState.issuesError,
                        selectedColumn = if (boardChanged) {
                            targetBoard.columnNames().firstOrNull()
                        } else {
                            currentState.selectedColumn
                        },
                        notice = YouTrackNotice.IssueCreated(created.idReadable),
                    )
                }
                reloadCurrentInternal()
                if (!_state.value.sessionEnded) openIssue(created.apiId())
            } catch (e: CancellationException) {
                throw e
            } catch (e: UnauthorizedException) {
                endSession()
            } catch (e: Exception) {
                _state.update { it.copy(createSaving = false, createError = exceptionToError(e)) }
            }
        }
    }

    fun consumeSessionEnded() {
        _state.update { it.copy(sessionEnded = false) }
    }

    private suspend fun loadBoardsInternal(initial: Boolean) {
        if (initial) _state.update { it.copy(boardsLoading = true, boardsError = null) }
        try {
            val boards = repository.fetchBoards()
            _state.update { current ->
                val selectedId = current.selectedBoardId?.takeIf { id -> boards.any { it.id == id } }
                    ?: boards.firstOrNull()?.id
                val board = boards.firstOrNull { it.id == selectedId }
                val columns = board?.columnNames().orEmpty()
                current.copy(
                    boardsLoading = false,
                    boards = boards,
                    boardsError = null,
                    selectedBoardId = selectedId,
                    board = board,
                    selectedColumn = current.selectedColumn?.takeIf { it in columns }
                        ?: columns.firstOrNull(),
                )
            }
        } catch (e: CancellationException) {
            throw e
        } catch (e: UnauthorizedException) {
            endSession()
        } catch (e: Exception) {
            _state.update { it.copy(boardsLoading = false, boardsError = exceptionToError(e)) }
        }
    }

    private suspend fun loadUsersInternal() {
        try {
            val users = repository.fetchUsers()
            _state.update { it.copy(users = users, usersError = null) }
        } catch (e: CancellationException) {
            throw e
        } catch (e: UnauthorizedException) {
            endSession()
            return
        } catch (e: Exception) {
            _state.update { it.copy(usersError = exceptionToError(e)) }
        }
        if (_state.value.sessionEnded) return
        try {
            val me = repository.fetchMe()
            _state.update { it.copy(me = me) }
        } catch (e: CancellationException) {
            throw e
        } catch (e: UnauthorizedException) {
            endSession()
        } catch (e: Exception) {
            _state.update { it.copy(usersError = exceptionToError(e)) }
        }
    }

    private suspend fun loadBoardIssuesInternal(boardId: String, showLoading: Boolean) {
        val seq = ++boardRequest
        if (showLoading) _state.update { it.copy(issuesLoading = true, issuesError = null) }
        try {
            val response = repository.fetchBoardIssues(boardId)
            if (seq != boardRequest) return
            _state.update { current ->
                if (current.selectedBoardId != boardId) return@update current
                val board = response.board ?: current.board
                val updatedBoards = if (response.board != null) {
                    current.boards?.map { if (it.id == boardId) response.board else it }
                } else {
                    current.boards
                }
                val columns = board?.columnNames().orEmpty()
                current.copy(
                    issuesLoading = false,
                    issues = response.issues,
                    issuesError = null,
                    board = board,
                    boards = updatedBoards,
                    selectedColumn = current.selectedColumn?.takeIf { it in columns }
                        ?: columns.firstOrNull(),
                )
            }
        } catch (e: CancellationException) {
            throw e
        } catch (e: UnauthorizedException) {
            endSession()
        } catch (e: Exception) {
            if (seq == boardRequest) {
                _state.update {
                    it.copy(issuesLoading = false, issuesError = exceptionToError(e))
                }
            }
        }
    }

    private suspend fun loadMyIssuesInternal(showLoading: Boolean) {
        val seq = ++myRequest
        if (showLoading) _state.update { it.copy(myLoading = true, myError = null) }
        try {
            val issues = repository.fetchMyIssues()
            if (seq != myRequest) return
            _state.update {
                it.copy(myLoading = false, myIssues = issues, myError = null)
            }
        } catch (e: CancellationException) {
            throw e
        } catch (e: UnauthorizedException) {
            endSession()
        } catch (e: Exception) {
            if (seq == myRequest) {
                _state.update { it.copy(myLoading = false, myError = exceptionToError(e)) }
            }
        }
    }

    private suspend fun loadSearchInternal(query: String, showLoading: Boolean) {
        val seq = ++searchRequest
        if (showLoading) _state.update { it.copy(searchLoading = true, searchError = null) }
        try {
            val issues = repository.searchIssues(query)
            if (seq != searchRequest) return
            _state.update { current ->
                if (current.searchQuery != query) return@update current
                current.copy(
                    searchLoading = false,
                    searchResults = issues,
                    searchError = null,
                )
            }
        } catch (e: CancellationException) {
            throw e
        } catch (e: UnauthorizedException) {
            endSession()
        } catch (e: Exception) {
            if (seq == searchRequest) {
                _state.update { it.copy(searchLoading = false, searchError = exceptionToError(e)) }
            }
        }
    }

    private suspend fun loadIssueInternal(issueId: String, showLoading: Boolean) {
        // Не грузим задачу, которая уже закрыта или заменена другой: иначе такой ответ перебьёт загрузку открытой карточки.
        if (_state.value.openIssueId != issueId) return
        val seq = ++issueRequest
        if (showLoading) _state.update { it.copy(issueLoading = true, issueError = null) }
        try {
            val issue = repository.fetchIssue(issueId)
            if (seq != issueRequest) return
            _state.update { current ->
                if (current.openIssueId != issueId) return@update current
                val previous = current.issue
                val dirty = previous != null &&
                    (current.detailState != previous.state ||
                        current.detailAssigneeId != previous.assignee?.id.orEmpty())
                current.copy(
                    issue = issue,
                    issueLoading = false,
                    issueError = null,
                    detailState = if (dirty) current.detailState else issue.state,
                    detailAssigneeId = if (dirty) {
                        current.detailAssigneeId
                    } else {
                        issue.assignee?.id.orEmpty()
                    },
                )
            }
        } catch (e: CancellationException) {
            throw e
        } catch (e: UnauthorizedException) {
            endSession()
        } catch (e: Exception) {
            if (seq == issueRequest) {
                _state.update { current ->
                    if (current.openIssueId == issueId) {
                        current.copy(issueLoading = false, issueError = exceptionToError(e))
                    } else {
                        current
                    }
                }
            }
        }
    }

    private suspend fun reloadCurrentInternal() {
        if (_state.value.sessionEnded) return
        when (_state.value.mode) {
            YouTrackMode.Board -> {
                val boardId = _state.value.selectedBoardId ?: return
                loadBoardIssuesInternal(boardId, showLoading = _state.value.issues == null)
            }
            YouTrackMode.My -> loadMyIssuesInternal(showLoading = _state.value.myIssues == null)
            YouTrackMode.Search -> {
                val query = _state.value.searchQuery
                if (query.isNotBlank()) {
                    loadSearchInternal(query, showLoading = _state.value.searchResults == null)
                }
            }
        }
    }

    private suspend fun pollOnce() {
        val current = _state.value
        if (current.sessionEnded || current.refreshing) return
        val openId = current.openIssueId
        if (openId != null) {
            if (!current.issueLoading && !current.saving) {
                loadIssueInternal(openId, showLoading = false)
            }
            return
        }
        when (current.mode) {
            YouTrackMode.Board -> {
                val boardId = current.selectedBoardId ?: return
                if (!current.issuesLoading) loadBoardIssuesInternal(boardId, showLoading = false)
            }
            YouTrackMode.My -> {
                if (!current.myLoading) loadMyIssuesInternal(showLoading = false)
            }
            YouTrackMode.Search -> {
                val query = current.searchQuery
                if (query.isNotBlank() && !current.searchLoading) {
                    loadSearchInternal(query, showLoading = false)
                }
            }
        }
    }

    private fun replaceIssue(
        issues: List<YtIssueDto>?,
        updated: YtIssueDto,
    ): List<YtIssueDto>? = issues?.map { item ->
        if (item.id == updated.id || item.idReadable == updated.idReadable) updated else item
    }

    private suspend fun endSession() {
        runCatching { auth.clearSession() }
        _state.update {
            it.copy(
                sessionEnded = true,
                boardsLoading = false,
                refreshing = false,
                issuesLoading = false,
                myLoading = false,
                searchLoading = false,
                issueLoading = false,
                saving = false,
                commentSaving = false,
                createSaving = false,
            )
        }
    }
}
