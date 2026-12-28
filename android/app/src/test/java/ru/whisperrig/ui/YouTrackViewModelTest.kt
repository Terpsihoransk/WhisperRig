package ru.whisperrig.ui

import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.ExperimentalCoroutinesApi
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import ru.whisperrig.MainDispatcherRule
import ru.whisperrig.data.ApiException
import ru.whisperrig.data.NetworkException
import ru.whisperrig.data.UnauthorizedException
import ru.whisperrig.data.YtBoardDto
import ru.whisperrig.data.YtBoardIssuesResponseDto
import ru.whisperrig.data.YtBoardsResponseDto
import ru.whisperrig.data.YtCommentBody
import ru.whisperrig.data.YtCommentDto
import ru.whisperrig.data.YtCommentResponseDto
import ru.whisperrig.data.YtIssueCreateBody
import ru.whisperrig.data.YtIssueDto
import ru.whisperrig.data.YtIssueResponseDto
import ru.whisperrig.data.YtIssueUpdate
import ru.whisperrig.data.YtIssuesResponseDto
import ru.whisperrig.data.YtMeResponseDto
import ru.whisperrig.data.YtUserDto
import ru.whisperrig.data.YtUsersResponseDto
import ru.whisperrig.data.YouTrackRepository
import ru.whisperrig.data.sampleYtBoard
import ru.whisperrig.data.sampleYtIssue

private val USER_1 = YtUserDto(id = "2-1", login = "Kate", fullName = "Kate")
private val USER_2 = YtUserDto(id = "2-2", login = "stepan", fullName = "Стёпа")

private class FakeYouTrackRepository : YouTrackRepository {
    var currentIssue: YtIssueDto = sampleYtIssue()
    var boards: List<YtBoardDto> = listOf(sampleYtBoard())
    var boardsCalls = 0
    var boardsHandler: suspend () -> List<YtBoardDto> = { boards }
    var boardIssuesCalls = 0
    var lastBoardId: String? = null
    var boardIssuesHandler: suspend (String) -> YtBoardIssuesResponseDto = { id ->
        YtBoardIssuesResponseDto(
            board = boards.firstOrNull { it.id == id } ?: sampleYtBoard(id = id),
            issues = listOf(currentIssue),
        )
    }
    var issueCalls = 0
    var lastIssueId: String? = null
    var issueHandler: suspend (String) -> YtIssueDto = { currentIssue }
    var updateCalls = 0
    var lastUpdate: Pair<String, YtIssueUpdate>? = null
    var updateHandler: suspend (String, YtIssueUpdate) -> YtIssueDto = { _, update ->
        var updated = currentIssue
        if (update.state != null) updated = updated.copy(state = update.state)
        if (update.assigneeSpecified) {
            updated = updated.copy(
                assignee = update.assigneeId?.let { id ->
                    if (id == USER_2.id) USER_2 else USER_1.copy(id = id)
                },
            )
        }
        currentIssue = updated
        updated
    }
    var commentCalls = 0
    var lastComment: Pair<String, String>? = null
    var commentHandler: suspend (String, String) -> YtCommentDto = { _, text ->
        val comment = YtCommentDto(id = "4-9", text = text, created = 300, author = USER_1)
        currentIssue = currentIssue.copy(comments = currentIssue.comments + comment)
        comment
    }
    var createCalls = 0
    var lastCreate: YtIssueCreateBody? = null
    var createHandler: suspend (YtIssueCreateBody) -> YtIssueDto = { body ->
        YtIssueDto(
            id = "3-99",
            idReadable = "WR-99",
            summary = body.summary,
            state = body.state ?: "Бэклог",
            assignee = body.assigneeId?.let { id -> if (id == USER_2.id) USER_2 else USER_1.copy(id = id) },
            project = sampleYtIssue().project,
            description = body.description,
            comments = emptyList(),
        ).also { currentIssue = it }
    }
    var myCalls = 0
    var myIssues: List<YtIssueDto> = listOf(currentIssue)
    var myHandler: suspend () -> List<YtIssueDto> = { myIssues }
    var searchCalls = 0
    var lastSearchQuery: String? = null
    var searchResults: List<YtIssueDto> = listOf(currentIssue)
    var searchHandler: suspend (String) -> List<YtIssueDto> = { searchResults }
    var usersCalls = 0
    var usersHandler: suspend () -> List<YtUserDto> = { listOf(USER_1, USER_2) }
    var meHandler: suspend () -> YtUserDto = { USER_1 }

    override suspend fun fetchBoards(): List<YtBoardDto> {
        boardsCalls += 1
        return boardsHandler()
    }

    override suspend fun fetchBoardIssues(boardId: String): YtBoardIssuesResponseDto {
        boardIssuesCalls += 1
        lastBoardId = boardId
        return boardIssuesHandler(boardId)
    }

    override suspend fun fetchIssue(issueId: String): YtIssueDto {
        issueCalls += 1
        lastIssueId = issueId
        return issueHandler(issueId)
    }

    override suspend fun updateIssue(issueId: String, update: YtIssueUpdate): YtIssueDto {
        updateCalls += 1
        lastUpdate = issueId to update
        return updateHandler(issueId, update)
    }

    override suspend fun addComment(issueId: String, text: String): YtCommentDto {
        commentCalls += 1
        lastComment = issueId to text
        return commentHandler(issueId, text)
    }

    override suspend fun createIssue(
        projectId: String,
        summary: String,
        description: String,
        state: String?,
        assigneeId: String?,
    ): YtIssueDto {
        createCalls += 1
        val body = YtIssueCreateBody(
            projectId = projectId,
            summary = summary,
            description = description,
            state = state,
            assigneeId = assigneeId,
        )
        lastCreate = body
        return createHandler(body)
    }

    override suspend fun fetchMyIssues(): List<YtIssueDto> {
        myCalls += 1
        return myHandler()
    }

    override suspend fun searchIssues(query: String): List<YtIssueDto> {
        searchCalls += 1
        lastSearchQuery = query
        return searchHandler(query)
    }

    override suspend fun fetchUsers(): List<YtUserDto> {
        usersCalls += 1
        return usersHandler()
    }

    override suspend fun fetchMe(): YtUserDto = meHandler()
}

@OptIn(ExperimentalCoroutinesApi::class)
class YouTrackViewModelTest {
    @get:Rule
    val mainDispatcherRule = MainDispatcherRule()

    private val repo = FakeYouTrackRepository()
    private val auth = SectionFakeAuth()

    private fun viewModel() = YouTrackViewModel(repo, auth)

    @Test
    fun `start loads boards issues users and selects first board`() {
        val vm = viewModel()

        vm.start()
        vm.start()

        assertEquals(1, repo.boardsCalls)
        assertEquals(1, repo.boardIssuesCalls)
        assertEquals("216-14", repo.lastBoardId)
        assertEquals("216-14", vm.state.value.selectedBoardId)
        assertEquals("WhisperRig", vm.state.value.board?.name)
        assertEquals("WR-1", vm.state.value.issues?.single()?.idReadable)
        assertEquals("Бэклог", vm.state.value.selectedColumn)
        assertEquals(USER_1, vm.state.value.me)
        assertEquals(2, vm.state.value.users.size)
        assertFalse(vm.state.value.boardsLoading)
        assertFalse(vm.state.value.issuesLoading)
        assertNull(vm.state.value.boardsError)
    }

    @Test
    fun `select board switches issues and modes load my tasks and search`() {
        val second = sampleYtBoard(id = "216-2", name = "causal-crisis-analysis")
        repo.boards = listOf(sampleYtBoard(), second)
        repo.boardIssuesHandler = { boardId ->
            val issue = sampleYtIssue(idReadable = if (boardId == "216-2") "CCA-1" else "WR-1")
            YtBoardIssuesResponseDto(
                board = repo.boards.firstOrNull { it.id == boardId },
                issues = listOf(issue),
            )
        }
        val vm = viewModel()
        vm.start()

        vm.openBoards()
        assertTrue(vm.state.value.boardsOpen)
        vm.closeBoards()
        assertFalse(vm.state.value.boardsOpen)
        vm.openBoards()
        vm.selectBoard("216-2")
        assertFalse(vm.state.value.boardsOpen)
        assertEquals("216-2", vm.state.value.selectedBoardId)
        assertEquals("CCA-1", vm.state.value.issues?.single()?.idReadable)
        assertEquals("Бэклог", vm.state.value.selectedColumn)
        vm.openBoards()
        vm.selectBoard("216-2")
        assertFalse(vm.state.value.boardsOpen)

        vm.selectMode(YouTrackMode.My)
        assertEquals(YouTrackMode.My, vm.state.value.mode)
        assertEquals(1, repo.myCalls)
        assertEquals("WR-1", vm.state.value.myIssues?.single()?.idReadable)

        vm.selectMode(YouTrackMode.Search)
        assertEquals(0, repo.searchCalls)
        vm.updateSearchInput("  WR-7  ")
        vm.submitSearch()
        assertEquals("WR-7", repo.lastSearchQuery)
        assertEquals(1, repo.searchCalls)
        assertEquals("WR-1", vm.state.value.searchResults?.single()?.idReadable)
        assertEquals("WR-7", vm.state.value.searchQuery)

        vm.submitSearch()
        assertEquals(2, repo.searchCalls)

        vm.updateSearchInput("")
        vm.submitSearch()
        assertEquals("", vm.state.value.searchQuery)
        assertNull(vm.state.value.searchResults)
        assertEquals(2, repo.searchCalls)

        vm.toggleCompact()
        assertTrue(vm.state.value.compact)
        vm.selectColumn("Разработка")
        assertEquals("Разработка", vm.state.value.selectedColumn)
    }

    @Test
    fun `open issue loads detail and retries after error`() {
        val vm = viewModel()
        vm.start()

        repo.issueHandler = { throw ApiException(502, "youtrack_unavailable", "YouTrack недоступен") }
        vm.openIssue("WR-1")
        assertEquals("WR-1", vm.state.value.openIssueId)
        assertEquals(DashboardError.Server("YouTrack недоступен"), vm.state.value.issueError)
        assertNull(vm.state.value.issue)
        assertFalse(vm.state.value.issueLoading)

        repo.issueHandler = { repo.currentIssue }
        vm.retryIssue()
        assertEquals("WR-1", vm.state.value.issue?.idReadable)
        assertEquals("Разработка", vm.state.value.detailState)
        assertEquals("2-1", vm.state.value.detailAssigneeId)
        assertNull(vm.state.value.issueError)

        vm.closeIssue()
        assertNull(vm.state.value.openIssueId)
        assertNull(vm.state.value.issue)
    }

    @Test
    fun `save issue sends changed state and assignee and updates detail`() {
        val vm = viewModel()
        vm.start()
        vm.openIssue("WR-1")

        vm.saveIssue()
        assertEquals(0, repo.updateCalls)

        vm.updateDetailState("Выполнено")
        vm.updateDetailAssignee("")
        vm.saveIssue()

        assertEquals(1, repo.updateCalls)
        val (issueId, update) = repo.lastUpdate!!
        assertEquals("WR-1", issueId)
        assertEquals("Выполнено", update.state)
        assertTrue(update.assigneeSpecified)
        assertNull(update.assigneeId)
        assertEquals("Выполнено", vm.state.value.issue?.state)
        assertNull(vm.state.value.issue?.assignee)
        assertEquals("Выполнено", vm.state.value.detailState)
        assertEquals("", vm.state.value.detailAssigneeId)
        assertEquals(YouTrackNotice.IssueSaved, vm.state.value.notice)
        assertFalse(vm.state.value.saving)
        assertEquals(2, repo.boardIssuesCalls)
    }

    @Test
    fun `save issue can change only assignee and keeps selection on error`() {
        val vm = viewModel()
        vm.start()
        vm.openIssue("WR-1")

        vm.updateDetailAssignee(USER_2.id)
        vm.saveIssue()

        assertEquals(1, repo.updateCalls)
        val update = repo.lastUpdate!!.second
        assertNull(update.state)
        assertTrue(update.assigneeSpecified)
        assertEquals(USER_2.id, update.assigneeId)
        assertEquals(USER_2.id, vm.state.value.issue?.assignee?.id)

        repo.updateHandler = { _, _ -> throw ApiException(400, "youtrack_bad_request", "YouTrack отклонил запрос") }
        vm.updateDetailState("На проверке")
        vm.updateDetailAssignee("")
        vm.saveIssue()

        assertEquals(DashboardError.Server("YouTrack отклонил запрос"), vm.state.value.saveError)
        assertFalse(vm.state.value.saving)
        assertEquals("На проверке", vm.state.value.detailState)
        assertEquals("", vm.state.value.detailAssigneeId)
        assertEquals(USER_2.id, vm.state.value.issue?.assignee?.id)
    }

    @Test
    fun `submit comment appends clears draft and keeps draft on error`() {
        val vm = viewModel()
        vm.start()
        vm.openIssue("WR-1")
        val initialComments = vm.state.value.issue!!.comments.size

        vm.updateCommentDraft("   ")
        vm.submitComment()
        assertEquals(0, repo.commentCalls)

        vm.updateCommentDraft("Новый комментарий")
        vm.submitComment()

        assertEquals("WR-1" to "Новый комментарий", repo.lastComment)
        assertEquals("", vm.state.value.commentDraft)
        assertEquals(initialComments + 1, vm.state.value.issue?.comments?.size)
        assertEquals("Новый комментарий", vm.state.value.issue?.comments?.last()?.text)
        assertEquals(YouTrackNotice.CommentAdded, vm.state.value.notice)
        assertFalse(vm.state.value.commentSaving)

        repo.commentHandler = { _, _ -> throw NetworkException("offline") }
        vm.updateCommentDraft("Черновик")
        vm.submitComment()
        assertEquals(DashboardError.Network, vm.state.value.commentError)
        assertEquals("Черновик", vm.state.value.commentDraft)
        assertFalse(vm.state.value.commentSaving)
    }

    @Test
    fun `create form validates defaults creates issue and opens it`() {
        val vm = viewModel()
        vm.start()

        vm.openCreate()
        assertTrue(vm.state.value.createOpen)
        assertEquals("0-11", vm.state.value.createProjectId)
        assertEquals("Бэклог", vm.state.value.createState)
        assertEquals(USER_1.id, vm.state.value.createAssigneeId)

        vm.submitCreate()
        assertEquals(YouTrackCreateValidation.SummaryRequired, vm.state.value.createValidation)
        assertEquals(0, repo.createCalls)
        assertTrue(vm.state.value.createOpen)

        vm.updateCreateProject("")
        vm.updateCreateSummary("Новая задача")
        vm.submitCreate()
        assertEquals(YouTrackCreateValidation.ProjectRequired, vm.state.value.createValidation)
        assertEquals(0, repo.createCalls)

        vm.updateCreateProject("0-11")
        vm.updateCreateDescription("Описание")
        vm.updateCreateState("Разработка")
        vm.updateCreateAssignee(USER_2.id)
        vm.submitCreate()

        assertEquals(1, repo.createCalls)
        assertEquals(YtIssueCreateBody("0-11", "Новая задача", "Описание", "Разработка", USER_2.id), repo.lastCreate)
        assertFalse(vm.state.value.createOpen)
        assertEquals(YouTrackNotice.IssueCreated("WR-99"), vm.state.value.notice)
        assertEquals(YouTrackMode.Board, vm.state.value.mode)
        assertEquals("WR-99", vm.state.value.openIssueId)
        assertEquals("WR-99", vm.state.value.issue?.idReadable)
        assertFalse(vm.state.value.createSaving)
    }

    @Test
    fun `create error preserves form`() {
        val vm = viewModel()
        vm.start()
        vm.openCreate()
        vm.updateCreateSummary("Задача")
        vm.updateCreateDescription("Описание")

        repo.createHandler = { throw ApiException(400, "youtrack_bad_request", "YouTrack отклонил запрос") }
        vm.submitCreate()

        assertEquals(DashboardError.Server("YouTrack отклонил запрос"), vm.state.value.createError)
        assertTrue(vm.state.value.createOpen)
        assertEquals("Задача", vm.state.value.createSummary)
        assertEquals("Описание", vm.state.value.createDescription)
        assertFalse(vm.state.value.createSaving)
    }

    @Test
    fun `network and api errors keep old data and refresh recovers`() {
        val vm = viewModel()
        vm.start()
        val oldIssues = vm.state.value.issues

        repo.boardIssuesHandler = { throw NetworkException("offline") }
        vm.refresh()
        assertEquals(oldIssues, vm.state.value.issues)
        assertEquals(DashboardError.Network, vm.state.value.issuesError)
        assertFalse(vm.state.value.refreshing)

        repo.boardIssuesHandler = { throw ApiException(502, "youtrack_unavailable", "YouTrack недоступен") }
        vm.refresh()
        assertEquals(oldIssues, vm.state.value.issues)
        assertEquals(DashboardError.Server("YouTrack недоступен"), vm.state.value.issuesError)

        repo.boardIssuesHandler = { boardId ->
            YtBoardIssuesResponseDto(board = sampleYtBoard(id = boardId), issues = listOf(sampleYtIssue()))
        }
        vm.refresh()
        assertEquals(oldIssues, vm.state.value.issues)
        assertNull(vm.state.value.issuesError)
        assertNull(vm.state.value.boardsError)
        assertFalse(vm.state.value.refreshing)
    }

    @Test
    fun `initial boards error shows error and retry loads board issues`() {
        repo.boardsHandler = { throw NetworkException("offline") }
        val vm = viewModel()
        vm.start()

        assertNull(vm.state.value.boards)
        assertEquals(DashboardError.Network, vm.state.value.boardsError)
        assertFalse(vm.state.value.boardsLoading)

        repo.boardsHandler = { repo.boards }
        vm.refresh()
        assertEquals("216-14", vm.state.value.selectedBoardId)
        assertEquals("WR-1", vm.state.value.issues?.single()?.idReadable)
        assertNull(vm.state.value.boardsError)
    }

    @Test
    fun `polling refreshes board and open issue without overwriting edit`() {
        val vm = viewModel()
        vm.start()
        val initialBoardCalls = repo.boardIssuesCalls
        val initialIssueCalls = repo.issueCalls

        mainDispatcherRule.dispatcher.scheduler.advanceTimeBy(YOUTRACK_POLL_INTERVAL_MS + 1)
        mainDispatcherRule.dispatcher.scheduler.runCurrent()
        assertEquals(initialBoardCalls + 1, repo.boardIssuesCalls)
        assertEquals(initialIssueCalls, repo.issueCalls)

        vm.openIssue("WR-1")
        vm.updateDetailState("Выполнено")
        val callsBeforeDetailPoll = repo.issueCalls
        val current = repo.currentIssue
        repo.issueHandler = { current.copy(summary = "Обновлённый заголовок", state = "На проверке") }

        mainDispatcherRule.dispatcher.scheduler.advanceTimeBy(YOUTRACK_POLL_INTERVAL_MS + 1)
        mainDispatcherRule.dispatcher.scheduler.runCurrent()

        assertEquals(callsBeforeDetailPoll + 1, repo.issueCalls)
        assertEquals("Обновлённый заголовок", vm.state.value.issue?.summary)
        assertEquals("На проверке", vm.state.value.issue?.state)
        assertEquals("Выполнено", vm.state.value.detailState)
    }

    @Test
    fun `unauthorized ends session`() {
        repo.boardsHandler = { throw UnauthorizedException() }
        val vm = viewModel()

        vm.start()

        assertTrue(vm.state.value.sessionEnded)
        assertEquals(1, auth.clearCalls)
        assertNull(auth.token)
        assertFalse(vm.state.value.boardsLoading)
        assertFalse(vm.state.value.issuesLoading)
    }

    @Test
    fun `comment response for a closed issue does not touch the newly opened card`() {
        val vm = viewModel()
        vm.start()
        val issueA = sampleYtIssue(id = "3-1", idReadable = "WR-1")
        val issueB = sampleYtIssue(id = "3-2", idReadable = "WR-2")
        repo.issueHandler = { id -> if (id == "WR-1") issueA else issueB }

        val gate = CompletableDeferred<Unit>()
        repo.commentHandler = { _, text ->
            gate.await()
            YtCommentDto(id = "4-9", text = text, created = 300, author = USER_1)
        }

        vm.openIssue("WR-1")
        vm.updateCommentDraft("черновик A")
        vm.submitComment()
        assertTrue(vm.state.value.commentSaving)

        // Закрываем A и открываем B, пока запрос комментария по A ещё в полёте.
        vm.closeIssue()
        vm.openIssue("WR-2")
        vm.updateCommentDraft("черновик B")

        gate.complete(Unit)
        mainDispatcherRule.dispatcher.scheduler.runCurrent()

        assertEquals("WR-2", vm.state.value.openIssueId)
        assertEquals("черновик B", vm.state.value.commentDraft)
        assertNull(vm.state.value.notice)
        assertNull(vm.state.value.commentError)
        assertFalse(vm.state.value.commentSaving)
        assertEquals("WR-2", vm.state.value.issue?.idReadable)
        assertFalse(vm.state.value.issueLoading)
        assertEquals("WR-2", repo.lastIssueId)
    }

    @Test
    fun `save response for a closed issue does not show notice on the newly opened card`() {
        val vm = viewModel()
        vm.start()
        val issueA = sampleYtIssue(id = "3-1", idReadable = "WR-1")
        val issueB = sampleYtIssue(id = "3-2", idReadable = "WR-2")
        repo.issueHandler = { id -> if (id == "WR-1") issueA else issueB }

        val gate = CompletableDeferred<Unit>()
        repo.updateHandler = { _, _ ->
            gate.await()
            issueA.copy(state = "Выполнено")
        }

        vm.openIssue("WR-1")
        vm.updateDetailState("Выполнено")
        vm.saveIssue()
        assertTrue(vm.state.value.saving)

        vm.closeIssue()
        vm.openIssue("WR-2")

        gate.complete(Unit)
        mainDispatcherRule.dispatcher.scheduler.runCurrent()

        assertEquals("WR-2", vm.state.value.openIssueId)
        assertEquals("WR-2", vm.state.value.issue?.idReadable)
        assertNull(vm.state.value.notice)
        assertNull(vm.state.value.saveError)
    }

    @Test
    fun `polling pauses on stop and resumes on start`() {
        val vm = viewModel()
        vm.start()
        val callsAfterStart = repo.boardIssuesCalls

        vm.stopPolling()
        mainDispatcherRule.dispatcher.scheduler.advanceTimeBy(YOUTRACK_POLL_INTERVAL_MS * 3)
        mainDispatcherRule.dispatcher.scheduler.runCurrent()
        assertEquals(callsAfterStart, repo.boardIssuesCalls)

        vm.start()
        mainDispatcherRule.dispatcher.scheduler.advanceTimeBy(YOUTRACK_POLL_INTERVAL_MS + 1)
        mainDispatcherRule.dispatcher.scheduler.runCurrent()
        assertEquals(callsAfterStart + 1, repo.boardIssuesCalls)
    }

    @Test
    fun `unauthorized from action ends session`() {
        val vm = viewModel()
        vm.start()
        vm.openIssue("WR-1")
        repo.updateHandler = { _, _ -> throw UnauthorizedException() }

        vm.updateDetailState("Выполнено")
        vm.saveIssue()

        assertTrue(vm.state.value.sessionEnded)
        assertEquals(1, auth.clearCalls)
        assertNotNull(vm.state.value.openIssueId)
    }

    @Test
    fun `unauthorized from comment ends session`() {
        val vm = viewModel()
        vm.start()
        vm.openIssue("WR-1")
        repo.commentHandler = { _, _ -> throw UnauthorizedException() }

        vm.updateCommentDraft("Комментарий")
        vm.submitComment()

        assertTrue(vm.state.value.sessionEnded)
        assertEquals(1, auth.clearCalls)
        assertNotNull(vm.state.value.openIssueId)
    }
}
