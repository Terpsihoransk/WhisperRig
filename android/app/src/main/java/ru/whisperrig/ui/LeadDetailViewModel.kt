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
import ru.whisperrig.data.LeadDetailDto
import ru.whisperrig.data.LeadsRepository
import ru.whisperrig.data.NetworkException
import ru.whisperrig.data.UnauthorizedException
import ru.whisperrig.data.leadFieldLabel
import ru.whisperrig.data.parseLeadDetailPayload

data class LeadDetailUiState(
    val loading: Boolean = true,
    val detail: LeadDetailDto? = null,
    val error: DashboardError? = null,
    val draftName: String = "",
    val draftMessenger: String = "",
    val draftContact: String = "",
    val draftBusinessArea: String = "",
    val draftRequestText: String = "",
    val draftStatus: String = "",
    val saving: Boolean = false,
    val deletingLead: Boolean = false,
    val notice: String? = null,
    val noticeOk: Boolean = true,
    val noteDraft: String = "",
    val noteBusy: Boolean = false,
    val noteEditingId: String? = null,
    val noteEditText: String = "",
    val noteNotice: String? = null,
    val noteNoticeOk: Boolean = true,
    val retryingTelegram: Boolean = false,
    val deleted: Boolean = false,
    val telegramSyncedOnDelete: Boolean = true,
    val telegramDeleteError: String? = null,
    val sessionEnded: Boolean = false,
) {
    val contactEditable: Boolean
        get() = detail?.lead?.anonymized != true
}

/** Карточка заявки: черновики и заметки существуют только в памяти, без сохранения на диск. */
class LeadDetailViewModel(
    private val repository: LeadsRepository,
    private val auth: AuthRepository,
) : ViewModel() {
    private val _state = MutableStateFlow(LeadDetailUiState())
    val state: StateFlow<LeadDetailUiState> = _state
    private var leadId: String? = null
    private var started = false

    fun start(leadId: String) {
        if (started) return
        started = true
        this.leadId = leadId
        load()
    }

    fun retryLoad() {
        load()
    }

    fun onNameChange(value: String) = _state.update { it.copy(draftName = value) }

    fun onMessengerChange(value: String) = _state.update { it.copy(draftMessenger = value) }

    fun onContactChange(value: String) {
        if (!_state.value.contactEditable) return
        _state.update { it.copy(draftContact = value) }
    }

    fun onBusinessAreaChange(value: String) = _state.update { it.copy(draftBusinessArea = value) }

    fun onRequestTextChange(value: String) = _state.update { it.copy(draftRequestText = value) }

    fun onStatusChange(value: String) = _state.update { it.copy(draftStatus = value) }

    fun onNoteDraftChange(value: String) = _state.update { it.copy(noteDraft = value) }

    fun onNoteEditTextChange(value: String) = _state.update { it.copy(noteEditText = value) }

    fun clearNotice() = _state.update { it.copy(notice = null) }

    fun clearNoteNotice() = _state.update { it.copy(noteNotice = null) }

    fun consumeSessionEnded() = _state.update { it.copy(sessionEnded = false) }

    fun save() {
        val current = _state.value
        val detail = current.detail ?: return
        if (current.saving || current.deletingLead) return
        val id = leadId ?: return
        val lead = detail.lead
        val fields = listOf(
            "name" to current.draftName.trim(),
            "messenger" to current.draftMessenger.trim(),
            "contact" to current.draftContact.trim(),
            "business_area" to current.draftBusinessArea.trim(),
            "request_text" to current.draftRequestText.trim(),
            "status" to current.draftStatus.trim(),
        )
        val currentValues = mapOf(
            "name" to lead.name,
            "messenger" to lead.messenger,
            "contact" to lead.contact,
            "business_area" to lead.businessArea,
            "request_text" to lead.requestText,
            "status" to lead.status,
        )
        val changes = linkedMapOf<String, String>()
        for ((field, value) in fields) {
            if (field == "contact" && lead.anonymized) continue
            if (value.isEmpty()) {
                _state.update {
                    it.copy(
                        notice = "Поле «${leadFieldLabel(field)}» не может быть пустым",
                        noticeOk = false,
                    )
                }
                return
            }
            if (value != currentValues[field]) changes[field] = value
        }
        if (changes.isEmpty()) {
            _state.update { it.copy(notice = "Изменений нет", noticeOk = true, error = null) }
            return
        }
        _state.update { it.copy(saving = true, notice = null, error = null) }
        viewModelScope.launch {
            try {
                val updated = repository.updateLead(id, lead.revision, changes)
                applyDetail(updated, resetDraft = true)
                val warning = telegramWarning(updated)
                _state.update { it.copy(saving = false, notice = warning, noticeOk = warning == null) }
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                if (isUnauthorized(e)) {
                    endSession()
                    return@launch
                }
                if (e is ApiException && e.status == 409) {
                    val fresh = parseLeadDetailPayload(e.payload)
                    if (fresh != null) applyDetail(fresh, resetDraft = true)
                    _state.update {
                        it.copy(
                            saving = false,
                            notice = "Заявка изменилась. Показаны свежие данные.",
                            noticeOk = false,
                        )
                    }
                } else {
                    _state.update {
                        it.copy(
                            saving = false,
                            notice = actionErrorMessage(e, "Не удалось сохранить заявку"),
                            noticeOk = false,
                        )
                    }
                }
            }
        }
    }

    fun addNote() {
        val current = _state.value
        if (current.noteBusy) return
        val text = current.noteDraft.trim()
        if (text.isEmpty()) {
            _state.update { it.copy(noteNotice = "Напишите текст заметки", noteNoticeOk = false) }
            return
        }
        val id = leadId ?: return
        _state.update { it.copy(noteBusy = true, noteNotice = null) }
        viewModelScope.launch {
            try {
                val updated = repository.addNote(id, text)
                applyDetail(updated, resetDraft = false)
                val warning = telegramWarning(updated)
                _state.update {
                    it.copy(
                        noteBusy = false,
                        noteDraft = "",
                        notice = warning,
                        noticeOk = warning == null,
                    )
                }
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                if (isUnauthorized(e)) {
                    endSession()
                    return@launch
                }
                _state.update {
                    it.copy(
                        noteBusy = false,
                        noteNotice = actionErrorMessage(e, "Не удалось добавить заметку"),
                        noteNoticeOk = false,
                    )
                }
            }
        }
    }

    fun startEditNote(noteId: String) {
        val note = _state.value.detail?.notes?.firstOrNull { it.id == noteId }
        if (note == null) {
            _state.update {
                it.copy(noteNotice = "Заметка изменилась. Обновите карточку.", noteNoticeOk = false)
            }
            return
        }
        _state.update {
            it.copy(noteEditingId = noteId, noteEditText = note.text, noteNotice = null)
        }
    }

    fun cancelEditNote() {
        _state.update { it.copy(noteEditingId = null, noteEditText = "") }
    }

    fun saveNote(noteId: String) {
        val current = _state.value
        if (current.noteBusy) return
        val text = current.noteEditText.trim()
        if (text.isEmpty()) {
            _state.update {
                it.copy(noteNotice = "Текст заметки не может быть пустым", noteNoticeOk = false)
            }
            return
        }
        val id = leadId ?: return
        val note = current.detail?.notes?.firstOrNull { it.id == noteId }
        if (note == null) {
            _state.update {
                it.copy(noteNotice = "Заметка изменилась. Обновите карточку.", noteNoticeOk = false)
            }
            return
        }
        _state.update { it.copy(noteBusy = true, noteNotice = null) }
        viewModelScope.launch {
            try {
                val updated = repository.updateNote(id, noteId, note.revision, text)
                applyDetail(updated, resetDraft = false)
                val warning = telegramWarning(updated)
                _state.update {
                    it.copy(
                        noteBusy = false,
                        noteEditingId = null,
                        noteEditText = "",
                        notice = warning,
                        noticeOk = warning == null,
                    )
                }
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                if (isUnauthorized(e)) {
                    endSession()
                    return@launch
                }
                if (e is ApiException && e.status == 409) {
                    val fresh = parseLeadDetailPayload(e.payload)
                    if (fresh != null) applyDetail(fresh, resetDraft = false)
                    val freshNote = fresh?.note ?: fresh?.notes?.firstOrNull { it.id == noteId }
                    val freshText = freshNote?.text.orEmpty()
                    _state.update {
                        it.copy(
                            noteBusy = false,
                            noteEditingId = noteId,
                            noteNotice = "Заметка изменилась. Свежий текст: «$freshText». " +
                                "Ваш текст сохранён — нажмите «Сохранить» ещё раз.",
                            noteNoticeOk = false,
                        )
                    }
                } else {
                    _state.update {
                        it.copy(
                            noteBusy = false,
                            noteNotice = actionErrorMessage(e, "Не удалось сохранить заметку"),
                            noteNoticeOk = false,
                        )
                    }
                }
            }
        }
    }

    fun deleteNote(noteId: String) {
        val current = _state.value
        if (current.noteBusy) return
        val id = leadId ?: return
        val note = current.detail?.notes?.firstOrNull { it.id == noteId }
        if (note == null) {
            _state.update {
                it.copy(noteNotice = "Заметка изменилась. Обновите карточку.", noteNoticeOk = false)
            }
            return
        }
        _state.update { it.copy(noteBusy = true, noteNotice = null) }
        viewModelScope.launch {
            try {
                val updated = repository.deleteNote(id, noteId, note.revision)
                applyDetail(updated, resetDraft = false)
                val warning = telegramWarning(updated)
                _state.update {
                    it.copy(
                        noteBusy = false,
                        noteEditingId = if (it.noteEditingId == noteId) null else it.noteEditingId,
                        noteEditText = if (it.noteEditingId == noteId) "" else it.noteEditText,
                        notice = warning,
                        noticeOk = warning == null,
                    )
                }
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                if (isUnauthorized(e)) {
                    endSession()
                    return@launch
                }
                if (e is ApiException && e.status == 409) {
                    val fresh = parseLeadDetailPayload(e.payload)
                    if (fresh != null) applyDetail(fresh, resetDraft = false)
                    val freshNote = fresh?.note ?: fresh?.notes?.firstOrNull { it.id == noteId }
                    val freshText = freshNote?.text.orEmpty()
                    _state.update {
                        it.copy(
                            noteBusy = false,
                            noteEditingId = if (it.noteEditingId == noteId) null else it.noteEditingId,
                            noteNotice = "Заметка изменилась. Свежий текст: «$freshText». " +
                                "Повторите удаление при необходимости.",
                            noteNoticeOk = false,
                        )
                    }
                } else {
                    _state.update {
                        it.copy(
                            noteBusy = false,
                            noteNotice = actionErrorMessage(e, "Не удалось удалить заметку"),
                            noteNoticeOk = false,
                        )
                    }
                }
            }
        }
    }

    fun retryTelegram() {
        val current = _state.value
        if (current.retryingTelegram) return
        val id = leadId ?: return
        _state.update { it.copy(retryingTelegram = true, error = null, notice = null) }
        viewModelScope.launch {
            try {
                val updated = repository.syncTelegram(id)
                applyDetail(updated, resetDraft = false)
                val ok = updated.telegramSynced
                val text = if (ok) {
                    "Карточка в Telegram обновлена"
                } else {
                    updated.telegramError ?: "Карточка в Telegram не обновлена."
                }
                _state.update {
                    it.copy(retryingTelegram = false, notice = text, noticeOk = ok)
                }
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                if (isUnauthorized(e)) {
                    endSession()
                    return@launch
                }
                _state.update {
                    it.copy(
                        retryingTelegram = false,
                        notice = actionErrorMessage(e, "Не удалось повторить отправку карточки"),
                        noticeOk = false,
                    )
                }
            }
        }
    }

    fun deleteLead() {
        val current = _state.value
        if (current.deletingLead || current.deleted) return
        val id = leadId ?: return
        _state.update { it.copy(deletingLead = true, notice = null, error = null) }
        viewModelScope.launch {
            try {
                val result = repository.deleteLead(id)
                _state.value = LeadDetailUiState(
                    loading = false,
                    deleted = true,
                    telegramSyncedOnDelete = result.telegramSynced,
                    telegramDeleteError = result.telegramError,
                )
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                if (isUnauthorized(e)) {
                    endSession()
                    return@launch
                }
                _state.update {
                    it.copy(
                        deletingLead = false,
                        notice = actionErrorMessage(e, "Не удалось удалить заявку"),
                        noticeOk = false,
                    )
                }
            }
        }
    }

    private fun load() {
        val id = leadId ?: return
        _state.update { it.copy(loading = true, error = null) }
        viewModelScope.launch {
            try {
                val data = repository.fetchDetail(id)
                _state.update { it.copy(loading = false, error = null) }
                applyDetail(data, resetDraft = true)
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                if (isUnauthorized(e)) {
                    endSession()
                    return@launch
                }
                _state.update { it.copy(loading = false, error = mapError(e)) }
            }
        }
    }

    private fun applyDetail(data: LeadDetailDto, resetDraft: Boolean) {
        _state.update { state ->
            if (!resetDraft) {
                state.copy(detail = data)
            } else {
                val lead = data.lead
                state.copy(
                    detail = data,
                    draftName = lead.name,
                    draftMessenger = lead.messenger,
                    draftContact = lead.contact,
                    draftBusinessArea = lead.businessArea,
                    draftRequestText = lead.requestText,
                    draftStatus = lead.status,
                )
            }
        }
    }

    private fun telegramWarning(detail: LeadDetailDto): String? =
        if (detail.telegramSynced) {
            null
        } else {
            detail.telegramError
                ?: "Сохранено, но карточка в Telegram не обновлена. Попробуйте повторить отправку."
        }

    private fun actionErrorMessage(e: Exception, fallback: String): String = when (e) {
        is NetworkException -> "Нет связи с сервером. Проверьте соединение и повторите."
        is ApiException -> e.message
        else -> fallback
    }

    private fun isUnauthorized(e: Throwable): Boolean =
        e is UnauthorizedException || (e is ApiException && e.status == 401)

    private fun mapError(e: Throwable): DashboardError = when (e) {
        is NetworkException -> DashboardError.Network
        is ApiException -> DashboardError.Server(e.message)
        else -> DashboardError.Network
    }

    private suspend fun endSession() {
        runCatching { auth.clearSession() }
        _state.value = LeadDetailUiState(loading = false, sessionEnded = true)
    }
}
