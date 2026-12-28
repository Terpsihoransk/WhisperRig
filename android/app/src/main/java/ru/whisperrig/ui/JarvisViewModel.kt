package ru.whisperrig.ui

import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import kotlinx.serialization.json.JsonObject
import ru.whisperrig.audio.JarvisAudioPlayer
import ru.whisperrig.audio.JarvisRecorder
import ru.whisperrig.audio.JarvisRecorderError
import ru.whisperrig.audio.JarvisRecorderException
import ru.whisperrig.audio.JarvisRecording
import ru.whisperrig.data.AuthRepository
import ru.whisperrig.data.ConfirmationDto
import ru.whisperrig.data.JARVIS_MAX_VOICE_SECONDS
import ru.whisperrig.data.JARVIS_SERVICE_UNIT
import ru.whisperrig.data.JARVIS_WAV_HEADER_SIZE
import ru.whisperrig.data.JarvisCommandResponseDto
import ru.whisperrig.data.JarvisReminderDto
import ru.whisperrig.data.JarvisRepository
import ru.whisperrig.data.JarvisStatusResponseDto
import ru.whisperrig.data.JarvisVoiceResponseDto
import ru.whisperrig.data.ServerRepository
import ru.whisperrig.data.UnauthorizedException
import ru.whisperrig.data.decodeJarvisAudio
import ru.whisperrig.data.defaultJarvisDueInput
import ru.whisperrig.data.formatJarvisDue
import ru.whisperrig.data.parseJarvisDueInput

const val JARVIS_POLL_INTERVAL_MS = 5_000L

enum class JarvisVoiceState { Idle, Recording, Processing }

enum class JarvisVoiceError {
    PermissionDenied,
    MicrophoneUnavailable,
    EmptyRecording,
    RecordingFailed,
    PlaybackFailed,
}

enum class JarvisReminderFormError { TextRequired, DueInvalid }

enum class JarvisReminderMode { Create, Edit }

enum class JarvisNoticeKind {
    AlarmEnabled,
    AlarmDisabled,
    OpenCodeEnabled,
    OpenCodeDisabled,
    AlarmTestStarted,
    AlarmTestAlreadyScheduled,
    ReminderCreated,
    ReminderUpdated,
    ReminderDeleted,
    ReminderAlreadyDeleted,
}

sealed interface JarvisNotice {
    data class Local(val kind: JarvisNoticeKind) : JarvisNotice
    data class Server(val ok: Boolean, val message: String) : JarvisNotice
}

data class JarvisReminderForm(
    val mode: JarvisReminderMode,
    val id: String = "",
    val kind: String = "reminder",
    val text: String = "",
    val dueInput: String = "",
)

data class JarvisUiState(
    val loading: Boolean = true,
    val refreshing: Boolean = false,
    val status: JarvisStatusResponseDto? = null,
    val error: DashboardError? = null,
    val audit: List<JsonObject> = emptyList(),
    val auditError: DashboardError? = null,
    val busy: Boolean = false,
    val actionError: DashboardError? = null,
    val notice: JarvisNotice? = null,
    val dialog: ActionDialogState? = null,
    val pending: ConfirmationDto? = null,
    val reminderForm: JarvisReminderForm? = null,
    val reminderFormLocalError: JarvisReminderFormError? = null,
    val reminderFormError: DashboardError? = null,
    val deleteTarget: JarvisReminderDto? = null,
    val commandInput: String = "",
    val commandSending: Boolean = false,
    val commandResult: JarvisCommandResponseDto? = null,
    val commandError: DashboardError? = null,
    val synthesize: Boolean = true,
    val voiceState: JarvisVoiceState = JarvisVoiceState.Idle,
    val voiceResult: JarvisVoiceResponseDto? = null,
    val voiceError: JarvisVoiceError? = null,
    val voiceNetworkError: DashboardError? = null,
    val sessionEnded: Boolean = false,
)

/** null — состояние службы неизвестно: управляющий API не вернул данные о `jarvis-voice`. */
val JarvisUiState.serviceActive: Boolean?
    get() = status?.service?.active

val JarvisUiState.jarvisAvailable: Boolean
    get() = status?.available == true && status.jarvis != null

class JarvisViewModel(
    private val repository: JarvisRepository,
    private val server: ServerRepository,
    private val auth: AuthRepository,
    private val recorder: JarvisRecorder,
    private val player: JarvisAudioPlayer,
    private val pollIntervalMillis: Long = JARVIS_POLL_INTERVAL_MS,
    private val workerDispatcher: CoroutineDispatcher = Dispatchers.IO,
    private val nowMillis: () -> Long = { System.currentTimeMillis() },
) : ViewModel() {
    private val _state = MutableStateFlow(JarvisUiState())
    val state: StateFlow<JarvisUiState> = _state
    private var started = false
    private var statusRequest = 0
    private var recordingHandle: JarvisRecording? = null
    private var recordingTimer: Job? = null
    private var voiceJob: Job? = null

    fun start() {
        if (started) return
        started = true
        viewModelScope.launch { loadStatus(initial = true) }
        viewModelScope.launch {
            while (isActive) {
                delay(pollIntervalMillis)
                if (_state.value.sessionEnded) break
                if (_state.value.loading || _state.value.refreshing) continue
                loadStatus(initial = false)
            }
        }
    }

    fun refresh() {
        val current = _state.value
        if (current.refreshing || current.loading || current.sessionEnded) return
        _state.update { it.copy(refreshing = true, error = null) }
        viewModelScope.launch { loadStatus(initial = false) }
    }

    fun consumeSessionEnded() {
        _state.update { it.copy(sessionEnded = false) }
    }

    fun openServiceAction(action: String, label: String, description: String) {
        if (_state.value.busy) return
        _state.update {
            it.copy(
                dialog = ActionDialogState(
                    action = action,
                    label = label,
                    unit = JARVIS_SERVICE_UNIT,
                    description = description,
                ),
                actionError = null,
                notice = null,
            )
        }
    }

    fun dismissServiceDialog() {
        if (_state.value.busy) return
        _state.update { it.copy(dialog = null) }
    }

    fun requestServiceConfirmation() {
        val current = _state.value
        val dialog = current.dialog ?: return
        if (current.busy) return
        _state.update { it.copy(busy = true, actionError = null, notice = null) }
        viewModelScope.launch {
            try {
                val confirmation = server.requestAction(dialog.action, dialog.unit, dialog.container)
                _state.update { it.copy(busy = false, dialog = null, pending = confirmation) }
            } catch (e: CancellationException) {
                throw e
            } catch (e: UnauthorizedException) {
                endSession()
            } catch (e: Exception) {
                _state.update {
                    it.copy(busy = false, dialog = null, actionError = exceptionToError(e))
                }
            }
        }
    }

    fun dismissServicePending() {
        if (_state.value.busy) return
        _state.update { it.copy(pending = null) }
    }

    fun confirmServiceAction() {
        val current = _state.value
        val pending = current.pending ?: return
        if (current.busy) return
        _state.update { it.copy(busy = true, actionError = null, notice = null) }
        viewModelScope.launch {
            try {
                val result = server.confirmAction(pending.confirmationId, null)
                _state.update {
                    it.copy(
                        busy = false,
                        pending = null,
                        notice = JarvisNotice.Server(result.status == "ok", result.message),
                    )
                }
                loadStatus(initial = false)
            } catch (e: CancellationException) {
                throw e
            } catch (e: UnauthorizedException) {
                endSession()
            } catch (e: Exception) {
                _state.update {
                    it.copy(busy = false, pending = null, actionError = exceptionToError(e))
                }
            }
        }
    }

    fun toggleAlarm() {
        val current = _state.value
        val jarvis = current.status?.jarvis ?: return
        if (!current.jarvisAvailable || current.busy) return
        val next = !jarvis.alarm.enabled
        _state.update { it.copy(busy = true, actionError = null, notice = null) }
        viewModelScope.launch {
            try {
                repository.setAlarm(next)
                _state.update {
                    it.copy(
                        busy = false,
                        notice = JarvisNotice.Local(
                            if (next) JarvisNoticeKind.AlarmEnabled else JarvisNoticeKind.AlarmDisabled,
                        ),
                    )
                }
                loadStatus(initial = false)
            } catch (e: CancellationException) {
                throw e
            } catch (e: UnauthorizedException) {
                endSession()
            } catch (e: Exception) {
                _state.update { it.copy(busy = false, actionError = exceptionToError(e)) }
            }
        }
    }

    fun testAlarm() {
        val current = _state.value
        if (!current.jarvisAvailable || current.busy) return
        _state.update { it.copy(busy = true, actionError = null, notice = null) }
        viewModelScope.launch {
            try {
                val result = repository.testAlarm()
                _state.update {
                    it.copy(
                        busy = false,
                        notice = JarvisNotice.Local(
                            if (result.scheduled) JarvisNoticeKind.AlarmTestStarted
                            else JarvisNoticeKind.AlarmTestAlreadyScheduled,
                        ),
                    )
                }
                loadStatus(initial = false)
            } catch (e: CancellationException) {
                throw e
            } catch (e: UnauthorizedException) {
                endSession()
            } catch (e: Exception) {
                _state.update { it.copy(busy = false, actionError = exceptionToError(e)) }
            }
        }
    }

    fun toggleOpenCode() {
        val current = _state.value
        val jarvis = current.status?.jarvis ?: return
        if (!current.jarvisAvailable || current.busy) return
        val next = !jarvis.settings.opencodeEnabled
        _state.update { it.copy(busy = true, actionError = null, notice = null) }
        viewModelScope.launch {
            try {
                repository.setOpenCode(next)
                _state.update {
                    it.copy(
                        busy = false,
                        notice = JarvisNotice.Local(
                            if (next) JarvisNoticeKind.OpenCodeEnabled else JarvisNoticeKind.OpenCodeDisabled,
                        ),
                    )
                }
                loadStatus(initial = false)
            } catch (e: CancellationException) {
                throw e
            } catch (e: UnauthorizedException) {
                endSession()
            } catch (e: Exception) {
                _state.update { it.copy(busy = false, actionError = exceptionToError(e)) }
            }
        }
    }

    fun openCreateReminder() {
        val current = _state.value
        if (!current.jarvisAvailable || current.busy) return
        _state.update {
            it.copy(
                reminderForm = JarvisReminderForm(
                    mode = JarvisReminderMode.Create,
                    kind = "reminder",
                    text = "",
                    dueInput = defaultJarvisDueInput(nowMillis()),
                ),
                reminderFormLocalError = null,
                reminderFormError = null,
            )
        }
    }

    fun openEditReminder(item: JarvisReminderDto) {
        val current = _state.value
        if (!current.jarvisAvailable || current.busy) return
        _state.update {
            it.copy(
                reminderForm = JarvisReminderForm(
                    mode = JarvisReminderMode.Edit,
                    id = item.id,
                    kind = item.kind,
                    text = item.text,
                    dueInput = formatJarvisDue(item.due, fallback = ""),
                ),
                reminderFormLocalError = null,
                reminderFormError = null,
            )
        }
    }

    fun closeReminderForm() {
        if (_state.value.busy) return
        _state.update {
            it.copy(
                reminderForm = null,
                reminderFormLocalError = null,
                reminderFormError = null,
            )
        }
    }

    fun updateReminderKind(kind: String) {
        if (_state.value.busy) return
        _state.update { state ->
            state.copy(
                reminderForm = state.reminderForm?.copy(kind = if (kind == "timer") "timer" else "reminder"),
                reminderFormLocalError = null,
                reminderFormError = null,
            )
        }
    }

    fun updateReminderText(text: String) {
        if (_state.value.busy) return
        _state.update { state ->
            state.copy(
                reminderForm = state.reminderForm?.copy(text = text.take(500)),
                reminderFormLocalError = null,
                reminderFormError = null,
            )
        }
    }

    fun updateReminderDue(value: String) {
        if (_state.value.busy) return
        _state.update { state ->
            state.copy(
                reminderForm = state.reminderForm?.copy(dueInput = value.take(32)),
                reminderFormLocalError = null,
                reminderFormError = null,
            )
        }
    }

    fun submitReminder() {
        val current = _state.value
        val form = current.reminderForm ?: return
        if (current.busy) return
        val text = form.text.trim()
        val due = parseJarvisDueInput(form.dueInput)
        val localError = when {
            text.isEmpty() -> JarvisReminderFormError.TextRequired
            due == null -> JarvisReminderFormError.DueInvalid
            else -> null
        }
        if (localError != null || due == null) {
            _state.update {
                it.copy(
                    reminderFormLocalError = localError,
                    reminderFormError = null,
                )
            }
            return
        }
        _state.update {
            it.copy(
                busy = true,
                reminderFormLocalError = null,
                reminderFormError = null,
                actionError = null,
                notice = null,
            )
        }
        val mode = form.mode
        viewModelScope.launch {
            try {
                if (mode == JarvisReminderMode.Create) {
                    repository.createReminder(form.kind, due, text)
                } else {
                    repository.updateReminder(form.id, form.kind, due, text)
                }
                _state.update {
                    it.copy(
                        busy = false,
                        reminderForm = null,
                        notice = JarvisNotice.Local(
                            if (mode == JarvisReminderMode.Create) JarvisNoticeKind.ReminderCreated
                            else JarvisNoticeKind.ReminderUpdated,
                        ),
                    )
                }
                loadStatus(initial = false)
            } catch (e: CancellationException) {
                throw e
            } catch (e: UnauthorizedException) {
                endSession()
            } catch (e: Exception) {
                _state.update {
                    it.copy(busy = false, reminderFormError = exceptionToError(e))
                }
            }
        }
    }

    fun requestDeleteReminder(item: JarvisReminderDto) {
        val current = _state.value
        if (!current.jarvisAvailable || current.busy) return
        _state.update { it.copy(deleteTarget = item, actionError = null, notice = null) }
    }

    fun dismissDeleteReminder() {
        if (_state.value.busy) return
        _state.update { it.copy(deleteTarget = null) }
    }

    fun confirmDeleteReminder() {
        val current = _state.value
        val target = current.deleteTarget ?: return
        if (current.busy) return
        _state.update { it.copy(busy = true, actionError = null, notice = null) }
        viewModelScope.launch {
            try {
                val deleted = repository.deleteReminder(target.id)
                _state.update {
                    it.copy(
                        busy = false,
                        deleteTarget = null,
                        notice = JarvisNotice.Local(
                            if (deleted) JarvisNoticeKind.ReminderDeleted
                            else JarvisNoticeKind.ReminderAlreadyDeleted,
                        ),
                    )
                }
                loadStatus(initial = false)
            } catch (e: CancellationException) {
                throw e
            } catch (e: UnauthorizedException) {
                endSession()
            } catch (e: Exception) {
                _state.update {
                    it.copy(busy = false, deleteTarget = null, actionError = exceptionToError(e))
                }
            }
        }
    }

    fun updateCommandInput(value: String) {
        if (_state.value.commandSending) return
        _state.update { it.copy(commandInput = value.take(2000)) }
    }

    fun submitCommand() {
        val current = _state.value
        if (current.commandSending || !current.jarvisAvailable) return
        val text = current.commandInput.trim()
        if (text.isEmpty()) return
        _state.update { it.copy(commandSending = true, commandError = null, commandResult = null) }
        viewModelScope.launch {
            try {
                val result = repository.runCommand(text)
                _state.update {
                    it.copy(commandSending = false, commandResult = result, commandInput = "")
                }
            } catch (e: CancellationException) {
                throw e
            } catch (e: UnauthorizedException) {
                endSession()
            } catch (e: Exception) {
                _state.update {
                    it.copy(commandSending = false, commandError = exceptionToError(e))
                }
            }
        }
    }

    fun setSynthesize(enabled: Boolean) {
        if (_state.value.voiceState != JarvisVoiceState.Idle) return
        _state.update { it.copy(synthesize = enabled) }
    }

    fun startVoice() {
        val current = _state.value
        if (current.voiceState != JarvisVoiceState.Idle) return
        if (!current.jarvisAvailable) return
        runCatching { player.stop() }
        recordingTimer?.cancel()
        recordingTimer = null
        _state.update {
            it.copy(
                voiceError = null,
                voiceNetworkError = null,
                voiceResult = null,
            )
        }
        val recording = try {
            recorder.start()
        } catch (e: JarvisRecorderException) {
            _state.update { it.copy(voiceError = e.reason.toVoiceError()) }
            return
        } catch (e: SecurityException) {
            _state.update { it.copy(voiceError = JarvisVoiceError.PermissionDenied) }
            return
        } catch (e: Exception) {
            _state.update { it.copy(voiceError = JarvisVoiceError.RecordingFailed) }
            return
        }
        recordingHandle = recording
        _state.update { it.copy(voiceState = JarvisVoiceState.Recording) }
        recordingTimer = viewModelScope.launch {
            delay(JARVIS_MAX_VOICE_SECONDS * 1_000L)
            if (_state.value.voiceState == JarvisVoiceState.Recording) stopVoice()
        }
    }

    fun stopVoice() {
        val current = _state.value
        if (current.voiceState != JarvisVoiceState.Recording) return
        recordingTimer?.cancel()
        recordingTimer = null
        val handle = recordingHandle ?: return
        recordingHandle = null
        _state.update {
            it.copy(
                voiceState = JarvisVoiceState.Processing,
                voiceError = null,
                voiceNetworkError = null,
            )
        }
        val synthesize = current.synthesize
        voiceJob = viewModelScope.launch {
            val wav = try {
                withContext(workerDispatcher) { handle.stop() }
            } catch (e: CancellationException) {
                throw e
            } catch (e: JarvisRecorderException) {
                _state.update {
                    it.copy(voiceState = JarvisVoiceState.Idle, voiceError = e.reason.toVoiceError())
                }
                return@launch
            } catch (e: Exception) {
                _state.update {
                    it.copy(voiceState = JarvisVoiceState.Idle, voiceError = JarvisVoiceError.RecordingFailed)
                }
                return@launch
            }
            if (wav.size <= JARVIS_WAV_HEADER_SIZE) {
                _state.update {
                    it.copy(voiceState = JarvisVoiceState.Idle, voiceError = JarvisVoiceError.EmptyRecording)
                }
                return@launch
            }
            try {
                val result = repository.sendVoice(wav, synthesize)
                _state.update {
                    it.copy(voiceState = JarvisVoiceState.Idle, voiceResult = result)
                }
                if (synthesize && result.audio?.base64?.isNotBlank() == true) {
                    playVoiceResult(result)
                }
            } catch (e: CancellationException) {
                throw e
            } catch (e: UnauthorizedException) {
                endSession()
            } catch (e: Exception) {
                _state.update {
                    it.copy(
                        voiceState = JarvisVoiceState.Idle,
                        voiceNetworkError = exceptionToError(e),
                    )
                }
            }
        }
    }

    fun cancelVoice() {
        recordingTimer?.cancel()
        recordingTimer = null
        recordingHandle?.let { runCatching { it.cancel() } }
        recordingHandle = null
        // Уже отправленный на распознавание запрос отменяем: в фоне он не должен дойти
        // до озвучки ответа.
        voiceJob?.cancel()
        voiceJob = null
        if (_state.value.voiceState != JarvisVoiceState.Idle) {
            _state.update { it.copy(voiceState = JarvisVoiceState.Idle) }
        }
        runCatching { player.stop() }
    }

    fun reportVoicePermissionDenied() {
        _state.update {
            it.copy(
                voiceError = JarvisVoiceError.PermissionDenied,
                voiceNetworkError = null,
            )
        }
    }

    fun playVoiceAnswer() {
        val result = _state.value.voiceResult ?: return
        _state.update { it.copy(voiceError = null) }
        playVoiceResult(result)
    }

    private fun playVoiceResult(result: JarvisVoiceResponseDto) {
        val audio = decodeJarvisAudio(result.audio)
        if (audio == null) {
            _state.update { it.copy(voiceError = JarvisVoiceError.PlaybackFailed) }
            return
        }
        player.play(audio) {
            _state.update { it.copy(voiceError = JarvisVoiceError.PlaybackFailed) }
        }
    }

    override fun onCleared() {
        recordingTimer?.cancel()
        recordingHandle?.let { runCatching { it.cancel() } }
        recordingHandle = null
        voiceJob?.cancel()
        voiceJob = null
        runCatching { player.release() }
        super.onCleared()
    }

    private suspend fun loadStatus(initial: Boolean) {
        val request = ++statusRequest
        if (initial) {
            _state.update { it.copy(loading = true, error = null) }
        }
        try {
            val status = repository.fetchStatus()
            if (request != statusRequest) return
            if (!status.available) {
                _state.update {
                    it.copy(
                        loading = false,
                        refreshing = false,
                        status = status,
                        error = null,
                        audit = emptyList(),
                        auditError = null,
                    )
                }
                return
            }
            var audit = _state.value.audit
            var auditError: DashboardError? = null
            try {
                audit = repository.fetchAudit(limit = 50, kind = "all")
            } catch (e: CancellationException) {
                throw e
            } catch (e: UnauthorizedException) {
                endSession()
                return
            } catch (e: Exception) {
                audit = emptyList()
                auditError = exceptionToError(e)
            }
            if (request != statusRequest) return
            _state.update {
                it.copy(
                    loading = false,
                    refreshing = false,
                    status = status,
                    error = null,
                    audit = audit,
                    auditError = auditError,
                )
            }
        } catch (e: CancellationException) {
            throw e
        } catch (e: UnauthorizedException) {
            endSession()
        } catch (e: Exception) {
            if (request == statusRequest) {
                _state.update {
                    it.copy(
                        loading = false,
                        refreshing = false,
                        error = exceptionToError(e),
                    )
                }
            }
        }
    }

    private suspend fun endSession() {
        recordingTimer?.cancel()
        recordingTimer = null
        recordingHandle?.let { runCatching { it.cancel() } }
        recordingHandle = null
        voiceJob?.cancel()
        voiceJob = null
        runCatching { player.stop() }
        runCatching { auth.clearSession() }
        _state.update {
            it.copy(
                sessionEnded = true,
                loading = false,
                refreshing = false,
                busy = false,
                commandSending = false,
                voiceState = JarvisVoiceState.Idle,
                dialog = null,
                pending = null,
                reminderForm = null,
                deleteTarget = null,
            )
        }
    }
}

private fun JarvisRecorderError.toVoiceError(): JarvisVoiceError = when (this) {
    JarvisRecorderError.PermissionDenied -> JarvisVoiceError.PermissionDenied
    JarvisRecorderError.Unavailable -> JarvisVoiceError.MicrophoneUnavailable
    JarvisRecorderError.Empty -> JarvisVoiceError.EmptyRecording
    JarvisRecorderError.Failed -> JarvisVoiceError.RecordingFailed
}
