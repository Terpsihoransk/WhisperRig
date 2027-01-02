package ru.whisperrig.ui

import java.time.Instant
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import ru.whisperrig.MainDispatcherRule
import ru.whisperrig.data.ApiException
import ru.whisperrig.data.LeadBoardColumnDto
import ru.whisperrig.data.LeadBoardDto
import ru.whisperrig.data.LeadDeleteDto
import ru.whisperrig.data.LeadDetailDto
import ru.whisperrig.data.LeadListDto
import ru.whisperrig.data.LeadListRequest
import ru.whisperrig.data.LeadsRepository
import ru.whisperrig.data.NetworkException
import ru.whisperrig.data.UnauthorizedException
import ru.whisperrig.data.leadDetailJson
import ru.whisperrig.data.sampleLead
import ru.whisperrig.data.sampleLeadBoard
import ru.whisperrig.data.sampleLeadDetail
import ru.whisperrig.data.sampleLeadList

internal class FakeLeadsRepository : LeadsRepository {
    val listCalls = mutableListOf<LeadListRequest>()
    val boardCalls = mutableListOf<Triple<String?, String?, String?>>()
    val detailCalls = mutableListOf<String>()
    val updateCalls = mutableListOf<Triple<String, Long, Map<String, String>>>()
    val addNoteCalls = mutableListOf<Pair<String, String>>()
    val updateNoteCalls = mutableListOf<List<Any>>()
    val deleteNoteCalls = mutableListOf<Triple<String, String, Long>>()
    val deleteLeadCalls = mutableListOf<String>()
    val syncCalls = mutableListOf<String>()

    var listHandler: suspend (LeadListRequest) -> LeadListDto = { sampleLeadList() }
    var boardHandler: suspend () -> LeadBoardDto = { sampleLeadBoard() }
    var detailHandler: suspend (String) -> LeadDetailDto = { sampleLeadDetail() }
    var updateHandler: suspend (String, Long, Map<String, String>) -> LeadDetailDto =
        { _, _, _ -> sampleLeadDetail() }
    var addNoteHandler: suspend (String, String) -> LeadDetailDto = { _, _ -> sampleLeadDetail() }
    var updateNoteHandler: suspend (String, String, Long, String) -> LeadDetailDto =
        { _, _, _, _ -> sampleLeadDetail() }
    var deleteNoteHandler: suspend (String, String, Long) -> LeadDetailDto =
        { _, _, _ -> sampleLeadDetail() }
    var deleteLeadHandler: suspend (String) -> LeadDeleteDto =
        { id -> LeadDeleteDto(deleted = true, id = id) }
    var syncHandler: suspend (String) -> LeadDetailDto = { sampleLeadDetail() }

    override suspend fun fetchList(request: LeadListRequest): LeadListDto {
        listCalls += request
        return listHandler(request)
    }

    override suspend fun fetchBoard(
        from: String?,
        to: String?,
        q: String?,
        match: String,
    ): LeadBoardDto {
        boardCalls += Triple(from, q, match)
        return boardHandler()
    }

    override suspend fun fetchDetail(leadId: String): LeadDetailDto {
        detailCalls += leadId
        return detailHandler(leadId)
    }

    override suspend fun updateLead(
        leadId: String,
        revision: Long,
        changes: Map<String, String>,
    ): LeadDetailDto {
        updateCalls += Triple(leadId, revision, changes)
        return updateHandler(leadId, revision, changes)
    }

    override suspend fun addNote(leadId: String, text: String): LeadDetailDto {
        addNoteCalls += leadId to text
        return addNoteHandler(leadId, text)
    }

    override suspend fun updateNote(
        leadId: String,
        noteId: String,
        revision: Long,
        text: String,
    ): LeadDetailDto {
        updateNoteCalls += listOf(leadId, noteId, revision, text)
        return updateNoteHandler(leadId, noteId, revision, text)
    }

    override suspend fun deleteNote(leadId: String, noteId: String, revision: Long): LeadDetailDto {
        deleteNoteCalls += Triple(leadId, noteId, revision)
        return deleteNoteHandler(leadId, noteId, revision)
    }

    override suspend fun deleteLead(leadId: String): LeadDeleteDto {
        deleteLeadCalls += leadId
        return deleteLeadHandler(leadId)
    }

    override suspend fun syncTelegram(leadId: String): LeadDetailDto {
        syncCalls += leadId
        return syncHandler(leadId)
    }
}

class LeadsViewModelTest {
    @get:Rule
    val mainDispatcherRule = MainDispatcherRule()

    private val fixedNow: () -> Instant = { Instant.parse("2027-01-10T12:00:00Z") }

    @Test
    fun `phone starts with list and second start does not refetch`() = runTest {
        val repo = FakeLeadsRepository()
        val auth = SectionFakeAuth()
        val vm = LeadsViewModel(repo, auth, fixedNow)

        vm.start(wide = false)

        assertEquals(LeadsViewMode.List, vm.state.value.viewMode)
        assertEquals(1, repo.listCalls.size)
        assertEquals(0, repo.boardCalls.size)
        assertFalse(vm.state.value.loading)
        assertEquals(listOf("lead-1"), vm.state.value.items.map { it.id })

        vm.start(wide = true)
        assertEquals(1, repo.listCalls.size)
        assertEquals(0, repo.boardCalls.size)
        assertEquals(LeadsViewMode.List, vm.state.value.viewMode)
    }

    @Test
    fun `wide screen starts with board and loads columns`() = runTest {
        val repo = FakeLeadsRepository()
        repo.boardHandler = {
            sampleLeadBoard(
                columns = mapOf(
                    "new" to LeadBoardColumnDto(items = listOf(sampleLead(id = "lead-1")), nextCursor = "n1"),
                    "done" to LeadBoardColumnDto(items = emptyList(), nextCursor = null),
                ),
                counts = mapOf("new" to 1, "done" to 2),
            )
        }
        val vm = LeadsViewModel(repo, SectionFakeAuth(), fixedNow)

        vm.start(wide = true)

        assertEquals(LeadsViewMode.Board, vm.state.value.viewMode)
        assertEquals(1, repo.boardCalls.size)
        assertEquals(0, repo.listCalls.size)
        assertEquals("n1", vm.state.value.columns["new"]?.nextCursor)
        assertEquals(2, vm.state.value.counts["done"])

        vm.start(wide = true)
        assertEquals(1, repo.boardCalls.size)

        vm.setViewMode(LeadsViewMode.List)
        assertEquals(LeadsViewMode.List, vm.state.value.viewMode)
        assertEquals(1, repo.listCalls.size)
        vm.setViewMode(LeadsViewMode.Board)
        // Канбан уже загружен и не перезагружается при переключении вида.
        assertEquals(1, repo.boardCalls.size)
    }

    @Test
    fun `status period search filters and match trigger expected requests`() = runTest {
        val repo = FakeLeadsRepository()
        val vm = LeadsViewModel(repo, SectionFakeAuth(), fixedNow)
        vm.start(wide = false)
        assertEquals(1, repo.listCalls.size)
        assertNull(repo.listCalls.last().from)
        assertEquals("contains", repo.listCalls.last().match)

        vm.selectStatusFilter("new")
        assertEquals("new", repo.listCalls.last().status)

        vm.selectPeriod(LeadsPeriod.Week)
        assertEquals("2027-01-03T12:00:00Z", repo.listCalls.last().from)

        vm.selectPeriod(LeadsPeriod.Month)
        assertEquals("2026-12-11T12:00:00Z", repo.listCalls.last().from)

        val beforeShortSearch = repo.listCalls.size
        vm.onSearchInputChange(" ab ")
        vm.submitSearch()
        assertEquals("Введите минимум 3 символа", vm.state.value.searchHint)
        assertEquals(beforeShortSearch, repo.listCalls.size)
        assertEquals("", vm.state.value.searchQuery)

        vm.onSearchInputChange("  Анна  ")
        vm.submitSearch()
        assertNull(vm.state.value.searchHint)
        assertEquals("Анна", vm.state.value.searchQuery)
        assertEquals("Анна", repo.listCalls.last().q)
        assertEquals("contains", repo.listCalls.last().match)

        val beforeMatch = repo.listCalls.size
        vm.selectMatch(LeadSearchMatch.Prefix)
        assertEquals(beforeMatch + 1, repo.listCalls.size)
        assertEquals("prefix", repo.listCalls.last().match)
        assertEquals("Анна", repo.listCalls.last().q)

        vm.onSearchInputChange("   ")
        vm.submitSearch()
        assertEquals("", vm.state.value.searchQuery)
        assertNull(repo.listCalls.last().q)
    }

    @Test
    fun `load more appends unique list items`() = runTest {
        val repo = FakeLeadsRepository()
        val lead1 = sampleLead(id = "lead-1", notesCount = 1)
        val lead2 = sampleLead(id = "lead-2", name = "Борис")
        repo.listHandler = { request ->
            if (request.cursor == null) {
                sampleLeadList(items = listOf(lead1), nextCursor = "c1")
            } else {
                sampleLeadList(items = listOf(lead2, lead1), nextCursor = null)
            }
        }
        val vm = LeadsViewModel(repo, SectionFakeAuth(), fixedNow)
        vm.start(wide = false)
        assertEquals("c1", vm.state.value.nextCursor)

        vm.loadMore()

        assertEquals(2, repo.listCalls.size)
        assertEquals("c1", repo.listCalls.last().cursor)
        assertEquals(listOf("lead-1", "lead-2"), vm.state.value.items.map { it.id })
        assertNull(vm.state.value.nextCursor)
        assertFalse(vm.state.value.loadingMore)
    }

    @Test
    fun `load more column loads next page with status and cursor`() = runTest {
        val repo = FakeLeadsRepository()
        val lead1 = sampleLead(id = "lead-1")
        val lead2 = sampleLead(id = "lead-2", name = "Борис")
        repo.boardHandler = {
            sampleLeadBoard(
                columns = mapOf(
                    "new" to LeadBoardColumnDto(items = listOf(lead1), nextCursor = "n1"),
                ),
                counts = mapOf("new" to 2),
            )
        }
        repo.listHandler = {
            sampleLeadList(items = listOf(lead2), nextCursor = null, counts = mapOf("new" to 3))
        }
        val vm = LeadsViewModel(repo, SectionFakeAuth(), fixedNow)
        vm.start(wide = true)

        vm.loadMoreColumn("new")

        val request = repo.listCalls.single()
        assertEquals("new", request.status)
        assertEquals("n1", request.cursor)
        assertEquals(20, request.limit)
        assertEquals(listOf("lead-1", "lead-2"), vm.state.value.columns["new"]?.items?.map { it.id })
        assertNull(vm.state.value.columns["new"]?.nextCursor)
        assertEquals(3, vm.state.value.counts["new"])
    }

    @Test
    fun `update status patches revision and silently reloads`() = runTest {
        val repo = FakeLeadsRepository()
        val lead = sampleLead(id = "lead-1", status = "new", revision = 2)
        repo.listHandler = { sampleLeadList(items = listOf(lead)) }
        val vm = LeadsViewModel(repo, SectionFakeAuth(), fixedNow)
        vm.start(wide = false)
        assertEquals(1, repo.listCalls.size)
        val fresh = lead.copy(status = "done", revision = 3)
        repo.updateHandler = { _, _, _ -> sampleLeadDetail(lead = fresh) }
        repo.listHandler = { sampleLeadList(items = listOf(fresh)) }

        vm.updateStatus("lead-1", "done")

        assertEquals(1, repo.updateCalls.size)
        assertEquals("lead-1", repo.updateCalls.single().first)
        assertEquals(2L, repo.updateCalls.single().second)
        assertEquals(mapOf("status" to "done"), repo.updateCalls.single().third)
        assertEquals(2, repo.listCalls.size)
        assertEquals("done", vm.state.value.items.single().status)
        assertNull(vm.state.value.notice)
    }

    @Test
    fun `update status warns when telegram not synced`() = runTest {
        val repo = FakeLeadsRepository()
        val lead = sampleLead(id = "lead-1", status = "new", revision = 2)
        repo.listHandler = { sampleLeadList(items = listOf(lead)) }
        val vm = LeadsViewModel(repo, SectionFakeAuth(), fixedNow)
        vm.start(wide = false)
        val updated = lead.copy(status = "contacted", revision = 3)
        repo.updateHandler = { _, _, _ ->
            sampleLeadDetail(
                lead = updated,
                telegramSynced = false,
                telegramError = null,
            )
        }
        repo.listHandler = { sampleLeadList(items = listOf(updated)) }

        vm.updateStatus("lead-1", "contacted")

        val state = vm.state.value
        assertFalse(state.noticeOk)
        assertNotNull(state.notice)
        assertTrue(state.notice!!.contains("Telegram"))
        assertEquals("contacted", state.items.single().status)
    }

    @Test
    fun `update status conflict shows fresh data and message`() = runTest {
        val repo = FakeLeadsRepository()
        val lead = sampleLead(id = "lead-1", status = "new", revision = 2, name = "Старое")
        repo.listHandler = { sampleLeadList(items = listOf(lead)) }
        val vm = LeadsViewModel(repo, SectionFakeAuth(), fixedNow)
        vm.start(wide = false)
        val callsAfterStart = repo.listCalls.size
        val fresh = sampleLead(id = "lead-1", status = "contacted", revision = 4, name = "Свежее")
        repo.updateHandler = { _, _, _ ->
            throw ApiException(
                409,
                "conflict",
                "Заявка изменилась",
                leadDetailJson(sampleLeadDetail(lead = fresh)),
            )
        }

        vm.updateStatus("lead-1", "contacted")

        val state = vm.state.value
        assertEquals("Свежее", state.items.single().name)
        assertEquals("contacted", state.items.single().status)
        assertEquals(4L, state.items.single().revision)
        assertTrue(state.notice!!.contains("Заявка изменилась"))
        assertFalse(state.noticeOk)
        assertEquals(callsAfterStart, repo.listCalls.size)
    }

    @Test
    fun `update status unauthorized clears data and ends session`() = runTest {
        val repo = FakeLeadsRepository()
        val auth = SectionFakeAuth()
        repo.updateHandler = { _, _, _ -> throw UnauthorizedException() }
        val vm = LeadsViewModel(repo, auth, fixedNow)
        vm.start(wide = false)
        assertTrue(vm.state.value.items.isNotEmpty())

        vm.updateStatus("lead-1", "done")

        val state = vm.state.value
        assertTrue(state.sessionEnded)
        assertTrue(state.items.isEmpty())
        assertTrue(state.columns.isEmpty())
        assertEquals("", state.searchInput)
        assertFalse(state.initialized)
        assertEquals(1, auth.clearCalls)
    }

    @Test
    fun `retry telegram updates lead notice and reloads`() = runTest {
        val repo = FakeLeadsRepository()
        val lead = sampleLead(id = "lead-1", syncFailed = true)
        repo.listHandler = { sampleLeadList(items = listOf(lead)) }
        val syncedLead = lead.copy(telegram = lead.telegram.copy(syncFailed = false))
        repo.syncHandler = { sampleLeadDetail(lead = syncedLead) }
        val vm = LeadsViewModel(repo, SectionFakeAuth(), fixedNow)
        vm.start(wide = false)
        val callsAfterStart = repo.listCalls.size
        repo.listHandler = { sampleLeadList(items = listOf(syncedLead)) }

        vm.retryTelegram("lead-1")

        assertEquals("lead-1", repo.syncCalls.single())
        assertTrue(vm.state.value.noticeOk)
        assertTrue(vm.state.value.notice!!.contains("Telegram"))
        assertFalse(vm.state.value.items.single().telegram.syncFailed)
        assertEquals(callsAfterStart + 1, repo.listCalls.size)
    }

    @Test
    fun `retry telegram failure maps to dashboard error`() = runTest {
        val repo = FakeLeadsRepository()
        val vm = LeadsViewModel(repo, SectionFakeAuth(), fixedNow)
        vm.start(wide = false)
        repo.syncHandler = { throw NetworkException("нет связи") }

        vm.retryTelegram("lead-1")

        assertEquals(DashboardError.Network, vm.state.value.error)
    }

    @Test
    fun `manual refresh reloads only current view`() = runTest {
        val repo = FakeLeadsRepository()
        val vm = LeadsViewModel(repo, SectionFakeAuth(), fixedNow)
        vm.start(wide = false)
        vm.start(wide = false)
        assertEquals(1, repo.listCalls.size)

        vm.refresh()

        assertEquals(2, repo.listCalls.size)
        assertEquals(0, repo.boardCalls.size)
        assertFalse(vm.state.value.refreshing)
    }
}
