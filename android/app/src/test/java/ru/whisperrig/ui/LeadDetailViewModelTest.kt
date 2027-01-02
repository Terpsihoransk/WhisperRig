package ru.whisperrig.ui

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
import ru.whisperrig.data.LeadDeleteDto
import ru.whisperrig.data.NetworkException
import ru.whisperrig.data.UnauthorizedException
import ru.whisperrig.data.leadDetailJson
import ru.whisperrig.data.sampleLead
import ru.whisperrig.data.sampleLeadDetail
import ru.whisperrig.data.sampleLeadNote

class LeadDetailViewModelTest {
    @get:Rule
    val mainDispatcherRule = MainDispatcherRule()

    private fun started(
        repo: FakeLeadsRepository,
        auth: SectionFakeAuth = SectionFakeAuth(),
        leadId: String = "lead-1",
    ): LeadDetailViewModel {
        val vm = LeadDetailViewModel(repo, auth)
        vm.start(leadId)
        return vm
    }

    @Test
    fun `start loads detail and fills drafts`() = runTest {
        val repo = FakeLeadsRepository()
        val detail = sampleLeadDetail(
            lead = sampleLead(id = "lead-1", name = "Анна", status = "new", messenger = "telegram", contact = "@anna"),
        )
        repo.detailHandler = { detail }
        val vm = started(repo)

        val state = vm.state.value
        assertEquals(listOf("lead-1"), repo.detailCalls)
        assertFalse(state.loading)
        assertNull(state.error)
        assertEquals("Анна", state.detail?.lead?.name)
        assertEquals("Анна", state.draftName)
        assertEquals("telegram", state.draftMessenger)
        assertEquals("@anna", state.draftContact)
        assertEquals("Сайт", state.draftBusinessArea)
        assertEquals("Нужен сайт", state.draftRequestText)
        assertEquals("new", state.draftStatus)
        assertTrue(state.contactEditable)

        // Повторный start того же экземпляра не перезапускает загрузку.
        vm.start("lead-1")
        assertEquals(1, repo.detailCalls.size)
    }

    @Test
    fun `save sends only changed fields with revision and resets drafts`() = runTest {
        val repo = FakeLeadsRepository()
        val lead = sampleLead(id = "lead-1", name = "Анна", status = "new", revision = 4)
        repo.detailHandler = { sampleLeadDetail(lead = lead) }
        val vm = started(repo)
        val updated = lead.copy(name = "Анна Н.", status = "contacted", revision = 5)
        repo.updateHandler = { _, _, _ -> sampleLeadDetail(lead = updated) }

        vm.onNameChange("  Анна Н.  ")
        vm.onStatusChange("contacted")
        vm.save()

        assertEquals(1, repo.updateCalls.size)
        val call = repo.updateCalls.single()
        assertEquals("lead-1", call.first)
        assertEquals(4L, call.second)
        assertEquals(mapOf("name" to "Анна Н.", "status" to "contacted"), call.third)
        val state = vm.state.value
        assertEquals("Анна Н.", state.draftName)
        assertEquals("contacted", state.draftStatus)
        assertEquals(5L, state.detail?.lead?.revision)
        assertFalse(state.saving)
        assertNull(state.notice)
    }

    @Test
    fun `save with no changes does not call repository`() = runTest {
        val repo = FakeLeadsRepository()
        repo.detailHandler = { sampleLeadDetail(lead = sampleLead(id = "lead-1")) }
        val vm = started(repo)

        vm.save()

        assertTrue(repo.updateCalls.isEmpty())
        assertEquals("Изменений нет", vm.state.value.notice)
        assertTrue(vm.state.value.noticeOk)
    }

    @Test
    fun `save validates empty fields`() = runTest {
        val repo = FakeLeadsRepository()
        repo.detailHandler = { sampleLeadDetail(lead = sampleLead(id = "lead-1")) }
        val vm = started(repo)

        vm.onNameChange("   ")
        vm.save()

        assertTrue(repo.updateCalls.isEmpty())
        assertEquals("Поле «Имя» не может быть пустым", vm.state.value.notice)
        assertFalse(vm.state.value.noticeOk)
    }

    @Test
    fun `anonymized lead contact is locked and excluded from changes`() = runTest {
        val repo = FakeLeadsRepository()
        val lead = sampleLead(
            id = "lead-1",
            anonymized = true,
            anonymizedAt = "2027-01-03T00:00:00Z",
            contact = "скрыт",
        )
        repo.detailHandler = { sampleLeadDetail(lead = lead) }
        val vm = started(repo)
        assertFalse(vm.state.value.contactEditable)

        vm.onContactChange("другой контакт")
        assertEquals("скрыт", vm.state.value.draftContact)

        vm.save()
        assertTrue(repo.updateCalls.isEmpty())
        assertEquals("Изменений нет", vm.state.value.notice)
    }

    @Test
    fun `save conflict parses payload and resets drafts to fresh data`() = runTest {
        val repo = FakeLeadsRepository()
        val lead = sampleLead(id = "lead-1", name = "Старое", revision = 4)
        repo.detailHandler = { sampleLeadDetail(lead = lead) }
        val vm = started(repo)
        val fresh = lead.copy(
            name = "Свежее имя",
            contact = "@fresh",
            status = "in_progress",
            revision = 7,
        )
        repo.updateHandler = { _, _, _ ->
            throw ApiException(
                409,
                "conflict",
                "Заявка изменилась",
                leadDetailJson(sampleLeadDetail(lead = fresh)),
            )
        }

        vm.onNameChange("Моё имя")
        vm.save()

        val state = vm.state.value
        assertFalse(state.saving)
        assertEquals("Свежее имя", state.detail?.lead?.name)
        assertEquals(7L, state.detail?.lead?.revision)
        assertEquals("Свежее имя", state.draftName)
        assertEquals("@fresh", state.draftContact)
        assertEquals("in_progress", state.draftStatus)
        assertTrue(state.notice!!.contains("Заявка изменилась"))
        assertFalse(state.noticeOk)
    }

    @Test
    fun `save with unsynced telegram shows warning`() = runTest {
        val repo = FakeLeadsRepository()
        val lead = sampleLead(id = "lead-1", name = "Анна", revision = 2)
        repo.detailHandler = { sampleLeadDetail(lead = lead) }
        val vm = started(repo)
        repo.updateHandler = { _, _, _ ->
            sampleLeadDetail(
                lead = lead.copy(name = "Анна 2", revision = 3),
                telegramSynced = false,
                telegramError = "Telegram недоступен",
            )
        }

        vm.onNameChange("Анна 2")
        vm.save()

        val state = vm.state.value
        assertFalse(state.detail!!.telegramSynced)
        assertFalse(state.noticeOk)
        assertTrue(state.notice!!.contains("Telegram недоступен"))
    }

    @Test
    fun `add note posts text and updates detail`() = runTest {
        val repo = FakeLeadsRepository()
        val lead = sampleLead(id = "lead-1")
        repo.detailHandler = { sampleLeadDetail(lead = lead) }
        val vm = started(repo)
        val note = sampleLeadNote(id = "note-new", leadId = "lead-1", text = "Перезвонить")
        repo.addNoteHandler = { _, text ->
            sampleLeadDetail(lead = lead.copy(notesCount = 2), notes = listOf(note.copy(text = text)), note = note)
        }
        vm.onNoteDraftChange("  Перезвонить  ")
        vm.addNote()

        assertEquals(listOf("lead-1" to "Перезвонить"), repo.addNoteCalls)
        val state = vm.state.value
        assertEquals("", state.noteDraft)
        assertEquals("note-new", state.detail?.notes?.single()?.id)
        assertFalse(state.noteBusy)
    }

    @Test
    fun `add note validates empty text and warns on telegram failure`() = runTest {
        val repo = FakeLeadsRepository()
        repo.detailHandler = { sampleLeadDetail(lead = sampleLead(id = "lead-1")) }
        val vm = started(repo)

        vm.addNote()
        assertTrue(repo.addNoteCalls.isEmpty())
        assertEquals("Напишите текст заметки", vm.state.value.noteNotice)
        assertFalse(vm.state.value.noteNoticeOk)

        repo.addNoteHandler = { _, _ ->
            sampleLeadDetail(lead = sampleLead(id = "lead-1"), telegramSynced = false)
        }
        vm.onNoteDraftChange("Текст")
        vm.addNote()
        assertFalse(vm.state.value.noticeOk)
        assertTrue(vm.state.value.notice!!.contains("Telegram"))
    }

    @Test
    fun `edit note uses note revision and clears editing on success`() = runTest {
        val repo = FakeLeadsRepository()
        val lead = sampleLead(id = "lead-1")
        val note = sampleLeadNote(id = "note-1", leadId = "lead-1", text = "Старый текст", revision = 3)
        repo.detailHandler = { sampleLeadDetail(lead = lead, notes = listOf(note)) }
        val vm = started(repo)
        repo.updateNoteHandler = { _, noteId, revision, text ->
            sampleLeadDetail(
                lead = lead,
                notes = listOf(note.copy(id = noteId, text = text, revision = revision + 1)),
                note = note.copy(id = noteId, text = text, revision = revision + 1),
            )
        }

        vm.startEditNote("note-1")
        assertEquals("note-1", vm.state.value.noteEditingId)
        assertEquals("Старый текст", vm.state.value.noteEditText)
        vm.onNoteEditTextChange("Новый текст")
        vm.saveNote("note-1")

        assertEquals(listOf("lead-1", "note-1", 3L, "Новый текст"), repo.updateNoteCalls.single())
        val state = vm.state.value
        assertNull(state.noteEditingId)
        assertEquals("", state.noteEditText)
        assertEquals("Новый текст", state.detail?.notes?.single()?.text)
        assertEquals(4L, state.detail?.notes?.single()?.revision)
    }

    @Test
    fun `note edit conflict updates detail keeps user text and allows retry with fresh revision`() = runTest {
        val repo = FakeLeadsRepository()
        val lead = sampleLead(id = "lead-1")
        val note = sampleLeadNote(id = "note-1", leadId = "lead-1", text = "Старый текст", revision = 3)
        repo.detailHandler = { sampleLeadDetail(lead = lead, notes = listOf(note)) }
        val vm = started(repo)
        val freshNote = note.copy(text = "Свежий текст", revision = 5)
        repo.updateNoteHandler = { _, _, _, _ ->
            throw ApiException(
                409,
                "conflict",
                "Заметка изменилась",
                leadDetailJson(
                    sampleLeadDetail(lead = lead, notes = listOf(freshNote), note = freshNote),
                ),
            )
        }

        vm.startEditNote("note-1")
        vm.onNoteEditTextChange("Мой текст")
        vm.saveNote("note-1")

        var state = vm.state.value
        assertEquals("Свежий текст", state.detail?.notes?.single()?.text)
        assertEquals(5L, state.detail?.notes?.single()?.revision)
        assertEquals("note-1", state.noteEditingId)
        assertEquals("Мой текст", state.noteEditText)
        assertFalse(state.noteNoticeOk)
        assertTrue(state.noteNotice!!.contains("Свежий текст"))
        assertTrue(state.noteNotice!!.contains("сохранён"))

        // Повторная отправка использует уже свежую ревизию из detail.
        repo.updateNoteHandler = { _, noteId, revision, text ->
            sampleLeadDetail(
                lead = lead,
                notes = listOf(freshNote.copy(id = noteId, text = text, revision = revision + 1)),
                note = freshNote.copy(id = noteId, text = text, revision = revision + 1),
            )
        }
        vm.saveNote("note-1")
        assertEquals(listOf("lead-1", "note-1", 5L, "Мой текст"), repo.updateNoteCalls.last())
        state = vm.state.value
        assertNull(state.noteEditingId)
        assertEquals("Мой текст", state.detail?.notes?.single()?.text)
    }

    @Test
    fun `delete note uses revision and removes from detail`() = runTest {
        val repo = FakeLeadsRepository()
        val lead = sampleLead(id = "lead-1", notesCount = 1)
        val note = sampleLeadNote(id = "note-1", leadId = "lead-1", revision = 6)
        repo.detailHandler = { sampleLeadDetail(lead = lead, notes = listOf(note)) }
        repo.deleteNoteHandler = { _, noteId, _ ->
            sampleLeadDetail(lead = lead.copy(notesCount = 0), notes = emptyList(), deletedNoteId = noteId)
        }
        val vm = started(repo)

        vm.deleteNote("note-1")

        assertEquals(Triple("lead-1", "note-1", 6L), repo.deleteNoteCalls.single())
        assertEquals(emptyList<Any>(), vm.state.value.detail?.notes)
        assertEquals("note-1", vm.state.value.detail?.deletedNoteId)
    }

    @Test
    fun `delete note conflict updates detail with fresh text`() = runTest {
        val repo = FakeLeadsRepository()
        val lead = sampleLead(id = "lead-1")
        val note = sampleLeadNote(id = "note-1", leadId = "lead-1", text = "Старый", revision = 3)
        repo.detailHandler = { sampleLeadDetail(lead = lead, notes = listOf(note)) }
        val vm = started(repo)
        val freshNote = note.copy(text = "Свежий текст", revision = 4)

        repo.deleteNoteHandler = { _, _, _ ->
            throw ApiException(
                409,
                "conflict",
                "Заметка изменилась",
                leadDetailJson(
                    sampleLeadDetail(lead = lead, notes = listOf(freshNote), note = freshNote),
                ),
            )
        }
        vm.deleteNote("note-1")

        val state = vm.state.value
        assertEquals("Свежий текст", state.detail?.notes?.single()?.text)
        assertFalse(state.noteNoticeOk)
        assertTrue(state.noteNotice!!.contains("Свежий текст"))
        assertTrue(state.noteNotice!!.contains("Повторите удаление"))
    }

    @Test
    fun `retry telegram posts and reports success or failure`() = runTest {
        val repo = FakeLeadsRepository()
        val lead = sampleLead(id = "lead-1", syncFailed = true)
        repo.detailHandler = { sampleLeadDetail(lead = lead, telegramSynced = false) }
        val vm = started(repo)

        repo.syncHandler = {
            sampleLeadDetail(lead = lead.copy(telegram = lead.telegram.copy(syncFailed = false)), telegramSynced = true)
        }
        vm.retryTelegram()
        assertEquals(listOf("lead-1"), repo.syncCalls)
        val okState = vm.state.value
        assertTrue(okState.noticeOk)
        assertTrue(okState.notice!!.contains("Telegram"))
        assertTrue(okState.detail!!.telegramSynced)
        assertFalse(okState.retryingTelegram)

        repo.syncHandler = {
            sampleLeadDetail(lead = lead, telegramSynced = false, telegramError = "Нет связи с Telegram")
        }
        vm.retryTelegram()
        val warnState = vm.state.value
        assertFalse(warnState.noticeOk)
        assertEquals("Нет связи с Telegram", warnState.notice)

        repo.syncHandler = { throw NetworkException("нет связи") }
        vm.retryTelegram()
        assertFalse(vm.state.value.noticeOk)
        assertTrue(vm.state.value.notice!!.isNotBlank())
    }

    @Test
    fun `delete lead reports telegram sync state on delete`() = runTest {
        val repo = FakeLeadsRepository()
        repo.detailHandler = { sampleLeadDetail(lead = sampleLead(id = "lead-1")) }
        val vm = started(repo)
        repo.deleteLeadHandler = {
            LeadDeleteDto(deleted = true, id = it, telegramSynced = true)
        }

        vm.deleteLead()

        assertEquals(listOf("lead-1"), repo.deleteLeadCalls)
        val state = vm.state.value
        assertTrue(state.deleted)
        assertTrue(state.telegramSyncedOnDelete)
        assertNull(state.detail)
        assertFalse(state.deletingLead)
    }

    @Test
    fun `delete lead keeps telegram error when telegram not synced`() = runTest {
        val repo = FakeLeadsRepository()
        repo.detailHandler = { sampleLeadDetail(lead = sampleLead(id = "lead-1")) }
        val vm = started(repo)
        repo.deleteLeadHandler = {
            LeadDeleteDto(
                deleted = true,
                id = it,
                telegramSynced = false,
                telegramError = "Telegram недоступен",
            )
        }

        vm.deleteLead()

        val state = vm.state.value
        assertTrue(state.deleted)
        assertFalse(state.telegramSyncedOnDelete)
        assertEquals("Telegram недоступен", state.telegramDeleteError)
    }

    @Test
    fun `unauthorized on load or mutation clears personal data and ends session`() = runTest {
        val repo = FakeLeadsRepository()
        val auth = SectionFakeAuth()
        repo.detailHandler = { throw UnauthorizedException() }
        val vm = started(repo, auth, "lead-1")

        var state = vm.state.value
        assertTrue(state.sessionEnded)
        assertNull(state.detail)
        assertEquals("", state.noteDraft)
        assertEquals("", state.draftName)
        assertFalse(state.loading)
        assertEquals(1, auth.clearCalls)

        val repo2 = FakeLeadsRepository()
        val auth2 = SectionFakeAuth()
        repo2.detailHandler = { sampleLeadDetail(lead = sampleLead(id = "lead-1")) }
        val vm2 = started(repo2, auth2)
        vm2.onNoteDraftChange("секретный текст")
        repo2.updateHandler = { _, _, _ -> throw ApiException(401, "unauthorized", "Сессия истекла") }
        vm2.onNameChange("Новое имя")
        vm2.save()

        state = vm2.state.value
        assertTrue(state.sessionEnded)
        assertNull(state.detail)
        assertEquals("", state.noteDraft)
        assertEquals("", state.draftName)
        assertEquals(1, auth2.clearCalls)
    }

    @Test
    fun `load failure maps to dashboard error`() = runTest {
        val repo = FakeLeadsRepository()
        repo.detailHandler = { throw NetworkException("нет связи") }
        val vm = started(repo)

        assertEquals(DashboardError.Network, vm.state.value.error)
        assertFalse(vm.state.value.loading)
        assertNull(vm.state.value.detail)
    }
}
