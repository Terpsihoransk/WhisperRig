package ru.whisperrig.ui

import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.contentOrNull
import ru.whisperrig.data.AuthRepository
import ru.whisperrig.data.OcAgentDto
import ru.whisperrig.data.OcAttachmentDraft
import ru.whisperrig.data.OcAttachmentError
import ru.whisperrig.data.OcMessageDto
import ru.whisperrig.data.OcModelDto
import ru.whisperrig.data.OcModelRefDto
import ru.whisperrig.data.OcPermissionDto
import ru.whisperrig.data.OcProjectDto
import ru.whisperrig.data.OcPromptAttachmentBody
import ru.whisperrig.data.OcSessionDto
import ru.whisperrig.data.OpenCodeEvent
import ru.whisperrig.data.OpenCodeRepository
import ru.whisperrig.data.UnauthorizedException
import ru.whisperrig.data.normalizeOcAttachment
import ru.whisperrig.data.stringOrNull
import ru.whisperrig.data.validateOcAttachment

data class OcPendingAttachment(
    val localId: String,
    val name: String,
    val mime: String,
    val size: Long,
    val data: String,
)

data class OpenCodeUiState(
    val username: String = "",
    val port: Int? = null,
    val loading: Boolean = true,
    val refreshing: Boolean = false,
    val error: DashboardError? = null,
    val projects: List<OcProjectDto> = emptyList(),
    val projectId: String = "",
    val agents: List<OcAgentDto> = emptyList(),
    val models: List<OcModelDto> = emptyList(),
    val createAgent: String = "",
    val createModel: OcModelRefDto? = null,
    val creating: Boolean = false,
    val sessionsLoading: Boolean = false,
    val sessions: List<OcSessionDto> = emptyList(),
    val sessionsError: DashboardError? = null,
    val selectedSessionId: String? = null,
    val messagesLoading: Boolean = false,
    val messages: List<OcMessageDto> = emptyList(),
    val messagesError: DashboardError? = null,
    val permissions: List<OcPermissionDto> = emptyList(),
    val input: String = "",
    val attachments: List<OcPendingAttachment> = emptyList(),
    val attachmentError: OcAttachmentError? = null,
    val sending: Boolean = false,
    val interrupting: Boolean = false,
    val subscribing: Boolean = false,
    val replyingPermissionId: String? = null,
    val actionError: DashboardError? = null,
    val streamError: String? = null,
    val connection: ConnectionState = ConnectionState.Connecting,
    val sessionEnded: Boolean = false,
    val replyReady: Boolean = false,
)

fun OpenCodeUiState.currentSession(): OcSessionDto? =
    sessions.firstOrNull { it.id == selectedSessionId }

class OpenCodeViewModel(
    private val repository: OpenCodeRepository,
    private val auth: AuthRepository,
) : ViewModel() {
    private val _state = MutableStateFlow(OpenCodeUiState())
    val state: StateFlow<OpenCodeUiState> = _state
    private var started = false
    private var everConnected = false
    private var sessionsRequest = 0
    private var messagesRequest = 0
    private var permissionsRequest = 0
    private var serviceSeq = 0

    fun start() {
        if (started) return
        started = true
        viewModelScope.launch { loadWorkspace(initial = true) }
        viewModelScope.launch { collectStream() }
    }

    fun refresh() {
        val current = _state.value
        if (current.refreshing || current.loading || current.sessionEnded) return
        _state.update { it.copy(refreshing = true, attachmentError = null) }
        viewModelScope.launch {
            try {
                loadWorkspace(initial = false)
            } finally {
                _state.update { it.copy(refreshing = false) }
            }
        }
    }

    fun consumeSessionEnded() {
        _state.update { it.copy(sessionEnded = false) }
    }

    fun selectProject(projectId: String) {
        if (projectId == _state.value.projectId) return
        sessionsRequest += 1
        messagesRequest += 1
        permissionsRequest += 1
        _state.update {
            it.copy(
                projectId = projectId,
                sessions = emptyList(),
                sessionsLoading = true,
                sessionsError = null,
                selectedSessionId = null,
                messagesLoading = false,
                messages = emptyList(),
                messagesError = null,
                permissions = emptyList(),
                actionError = null,
                attachmentError = null,
                replyReady = false,
            )
        }
        viewModelScope.launch {
            loadSessionsInternal(projectId, keepSelected = false, showLoading = false)
        }
    }

    fun selectSession(sessionId: String) {
        if (sessionId == _state.value.selectedSessionId) return
        messagesRequest += 1
        permissionsRequest += 1
        _state.update {
            it.copy(
                selectedSessionId = sessionId,
                messagesLoading = true,
                messages = emptyList(),
                messagesError = null,
                permissions = emptyList(),
                actionError = null,
                attachmentError = null,
                replyReady = false,
            )
        }
        viewModelScope.launch {
            loadMessagesInternal(sessionId, showLoading = false)
            if (!_state.value.sessionEnded) loadPermissionsInternal(sessionId)
        }
    }

    fun retrySessions() {
        val projectId = _state.value.projectId
        if (projectId.isBlank() || _state.value.sessionsLoading) return
        viewModelScope.launch {
            loadSessionsInternal(projectId, keepSelected = true, showLoading = true)
        }
    }

    fun retryMessages() {
        val current = _state.value
        val sessionId = current.selectedSessionId ?: return
        if (current.messagesLoading) return
        viewModelScope.launch {
            loadMessagesInternal(sessionId, showLoading = true)
            if (!_state.value.sessionEnded) loadPermissionsInternal(sessionId)
        }
    }

    fun selectCreateAgent(agentId: String) {
        if (_state.value.creating) return
        _state.update { it.copy(createAgent = agentId) }
    }

    fun selectCreateModel(model: OcModelRefDto?) {
        if (_state.value.creating) return
        _state.update { it.copy(createModel = model) }
    }

    fun createSession() {
        val current = _state.value
        val projectId = current.projectId
        if (current.creating || projectId.isBlank()) return
        _state.update { it.copy(creating = true, actionError = null, attachmentError = null) }
        val agent = current.createAgent.trim().ifBlank { null }
        val model = current.createModel
        viewModelScope.launch {
            try {
                val created = repository.createSession(projectId, agent, model)
                if (_state.value.projectId != projectId) return@launch
                _state.update {
                    it.copy(
                        creating = false,
                        selectedSessionId = created.id,
                        messagesLoading = true,
                        messages = emptyList(),
                        messagesError = null,
                        permissions = emptyList(),
                        actionError = null,
                        replyReady = false,
                    )
                }
                loadSessionsInternal(projectId, keepSelected = true, showLoading = false)
                if (_state.value.sessionEnded) return@launch
                if (_state.value.selectedSessionId == created.id) {
                    loadMessagesInternal(created.id, showLoading = false)
                    if (!_state.value.sessionEnded) loadPermissionsInternal(created.id)
                }
            } catch (e: CancellationException) {
                throw e
            } catch (e: UnauthorizedException) {
                endSession()
            } catch (e: Exception) {
                _state.update {
                    it.copy(creating = false, actionError = exceptionToError(e))
                }
            }
        }
    }

    fun updateInput(value: String) {
        if (_state.value.sending) return
        _state.update { it.copy(input = value) }
    }

    fun addAttachment(draft: OcAttachmentDraft) {
        val current = _state.value
        val error = validateOcAttachment(
            draft,
            existingCount = current.attachments.size,
            existingTotalBytes = current.attachments.sumOf { it.size },
        )
        if (error != null) {
            _state.update { it.copy(attachmentError = error) }
            return
        }
        val normalized = normalizeOcAttachment(draft)
        serviceSeq += 1
        val pending = OcPendingAttachment(
            localId = "att-${serviceSeq}",
            name = normalized.name,
            mime = normalized.mime,
            size = normalized.size,
            data = normalized.data,
        )
        _state.update {
            it.copy(attachments = it.attachments + pending, attachmentError = null)
        }
    }

    fun reportAttachmentError(error: OcAttachmentError) {
        _state.update { it.copy(attachmentError = error) }
    }

    fun removeAttachment(localId: String) {
        if (_state.value.sending) return
        _state.update { state ->
            state.copy(attachments = state.attachments.filter { it.localId != localId })
        }
    }

    fun sendMessage() {
        val current = _state.value
        val sessionId = current.selectedSessionId
        if (current.sending || sessionId == null) return
        val text = current.input.trim()
        val pending = current.attachments
        if (text.isEmpty() && pending.isEmpty()) return
        _state.update {
            it.copy(sending = true, actionError = null, attachmentError = null, replyReady = false)
        }
        viewModelScope.launch {
            try {
                repository.sendPrompt(
                    sessionId = sessionId,
                    text = text,
                    attachments = pending.map {
                        OcPromptAttachmentBody(name = it.name, mime = it.mime, data = it.data)
                    },
                )
                serviceSeq += 1
                _state.update { state ->
                    val localMessage = OcMessageDto(
                        id = "local-${System.currentTimeMillis()}-$serviceSeq",
                        role = "user",
                        text = text,
                        created = System.currentTimeMillis(),
                        attachments = pending.map {
                            ru.whisperrig.data.OcAttachmentDto(name = it.name, mime = it.mime, size = it.size)
                        },
                    )
                    state.copy(
                        sending = false,
                        input = "",
                        attachments = emptyList(),
                        messages = if (state.selectedSessionId == sessionId) {
                            state.messages + localMessage
                        } else {
                            state.messages
                        },
                        sessions = state.sessions.map {
                            if (it.id == sessionId) it.copy(busy = true) else it
                        },
                    )
                }
            } catch (e: CancellationException) {
                throw e
            } catch (e: UnauthorizedException) {
                endSession()
            } catch (e: Exception) {
                _state.update { it.copy(sending = false, actionError = exceptionToError(e)) }
            }
        }
    }

    fun interrupt() {
        val current = _state.value
        val sessionId = current.selectedSessionId ?: return
        val session = current.currentSession() ?: return
        if (current.interrupting || !session.busy) return
        _state.update { it.copy(interrupting = true, actionError = null) }
        viewModelScope.launch {
            try {
                val stopped = repository.interrupt(sessionId)
                if (stopped) {
                    _state.update { state ->
                        state.copy(
                            sessions = state.sessions.map {
                                if (it.id == sessionId) it.copy(busy = false) else it
                            },
                        )
                    }
                    loadMessagesInternal(sessionId, showLoading = false)
                    if (!_state.value.sessionEnded) {
                        val projectId = _state.value.projectId
                        if (projectId.isNotBlank()) {
                            loadSessionsInternal(projectId, keepSelected = true, showLoading = false)
                        }
                    }
                }
            } catch (e: CancellationException) {
                throw e
            } catch (e: UnauthorizedException) {
                endSession()
            } catch (e: Exception) {
                _state.update { it.copy(actionError = exceptionToError(e)) }
            } finally {
                _state.update { it.copy(interrupting = false) }
            }
        }
    }

    fun replyPermission(requestId: String, decision: String) {
        if (decision != "allow" && decision != "reject") return
        val current = _state.value
        val sessionId = current.selectedSessionId ?: return
        if (current.replyingPermissionId != null) return
        _state.update {
            it.copy(replyingPermissionId = requestId, actionError = null)
        }
        viewModelScope.launch {
            try {
                repository.replyPermission(sessionId, requestId, decision)
                _state.update { state ->
                    if (state.selectedSessionId != sessionId) {
                        state
                    } else {
                        state.copy(permissions = state.permissions.filter { it.id != requestId })
                    }
                }
            } catch (e: CancellationException) {
                throw e
            } catch (e: UnauthorizedException) {
                endSession()
            } catch (e: Exception) {
                _state.update { it.copy(actionError = exceptionToError(e)) }
            } finally {
                _state.update { it.copy(replyingPermissionId = null) }
            }
        }
    }

    fun toggleSubscription() {
        val current = _state.value
        val sessionId = current.selectedSessionId ?: return
        val session = current.currentSession() ?: return
        if (current.subscribing) return
        val next = !session.subscribed
        _state.update { it.copy(subscribing = true, actionError = null) }
        viewModelScope.launch {
            try {
                if (next) repository.subscribe(sessionId) else repository.unsubscribe(sessionId)
                _state.update { state ->
                    state.copy(
                        sessions = state.sessions.map {
                            if (it.id == sessionId) it.copy(subscribed = next) else it
                        },
                    )
                }
            } catch (e: CancellationException) {
                throw e
            } catch (e: UnauthorizedException) {
                endSession()
            } catch (e: Exception) {
                _state.update { it.copy(actionError = exceptionToError(e)) }
            } finally {
                _state.update { it.copy(subscribing = false) }
            }
        }
    }

    fun selectAgent(agentId: String) {
        val current = _state.value
        val sessionId = current.selectedSessionId ?: return
        val session = current.currentSession() ?: return
        if (agentId.isBlank() || agentId == session.agent) return
        val previous = session.agent
        _state.update { state ->
            state.copy(
                actionError = null,
                sessions = state.sessions.map {
                    if (it.id == sessionId) it.copy(agent = agentId) else it
                },
            )
        }
        viewModelScope.launch {
            try {
                repository.updateSettings(sessionId, agent = agentId, model = null)
            } catch (e: CancellationException) {
                throw e
            } catch (e: UnauthorizedException) {
                endSession()
            } catch (e: Exception) {
                _state.update { state ->
                    state.copy(
                        actionError = exceptionToError(e),
                        sessions = state.sessions.map {
                            if (it.id == sessionId && it.agent == agentId) {
                                it.copy(agent = previous)
                            } else {
                                it
                            }
                        },
                    )
                }
            }
        }
    }

    fun selectModel(model: OcModelRefDto) {
        if (model.providerId.isBlank() || model.id.isBlank()) return
        val current = _state.value
        val sessionId = current.selectedSessionId ?: return
        val session = current.currentSession() ?: return
        val previous = session.model
        if (previous == model) return
        _state.update { state ->
            state.copy(
                actionError = null,
                sessions = state.sessions.map {
                    if (it.id == sessionId) it.copy(model = model) else it
                },
            )
        }
        viewModelScope.launch {
            try {
                repository.updateSettings(sessionId, agent = null, model = model)
            } catch (e: CancellationException) {
                throw e
            } catch (e: UnauthorizedException) {
                endSession()
            } catch (e: Exception) {
                _state.update { state ->
                    state.copy(
                        actionError = exceptionToError(e),
                        sessions = state.sessions.map {
                            if (it.id == sessionId && it.model == model) {
                                it.copy(model = previous)
                            } else {
                                it
                            }
                        },
                    )
                }
            }
        }
    }

    private suspend fun loadWorkspace(initial: Boolean) {
        if (initial) _state.update { it.copy(loading = true, error = null) }
        try {
            val projectsData = repository.fetchProjects()
            val agents = repository.fetchAgents()
            val models = repository.fetchModels()
            val current = _state.value
            val projects = projectsData.projects
            val keptProject = current.projectId.takeIf { id -> projects.any { it.id == id } }
            val projectId = keptProject ?: projects.firstOrNull()?.id.orEmpty()
            val projectChanged = projectId != current.projectId
            _state.update {
                it.copy(
                    username = projectsData.username,
                    port = projectsData.port,
                    projects = projects,
                    agents = agents,
                    models = models,
                    projectId = projectId,
                    loading = false,
                    error = null,
                    sessions = if (projectChanged) emptyList() else it.sessions,
                    sessionsError = if (projectChanged) null else it.sessionsError,
                    selectedSessionId = if (projectChanged) null else it.selectedSessionId,
                    messages = if (projectChanged) emptyList() else it.messages,
                    messagesError = if (projectChanged) null else it.messagesError,
                    permissions = if (projectChanged) emptyList() else it.permissions,
                    replyReady = if (projectChanged) false else it.replyReady,
                )
            }
            if (projectId.isNotBlank()) {
                loadSessionsInternal(
                    projectId,
                    keepSelected = !projectChanged,
                    showLoading = _state.value.sessions.isEmpty(),
                )
            }
            if (_state.value.sessionEnded) return
            val selected = _state.value.selectedSessionId
            if (!projectChanged && selected != null) {
                loadMessagesInternal(selected, showLoading = false)
                if (!_state.value.sessionEnded) loadPermissionsInternal(selected)
            }
        } catch (e: CancellationException) {
            throw e
        } catch (e: UnauthorizedException) {
            endSession()
        } catch (e: Exception) {
            _state.update {
                it.copy(loading = false, error = exceptionToError(e))
            }
        }
    }

    private suspend fun loadSessionsInternal(
        projectId: String,
        keepSelected: Boolean,
        showLoading: Boolean,
    ) {
        if (projectId.isBlank()) return
        val requestId = ++sessionsRequest
        if (showLoading) {
            _state.update {
                if (it.projectId == projectId) {
                    it.copy(sessionsLoading = true, sessionsError = null)
                } else {
                    it
                }
            }
        }
        try {
            val sessions = repository.fetchSessions(projectId)
            if (requestId != sessionsRequest || _state.value.projectId != projectId) return
            val current = _state.value
            val selected = current.selectedSessionId
            val nextSelected = when {
                keepSelected && selected != null && sessions.any { it.id == selected } -> selected
                else -> sessions.firstOrNull()?.id
            }
            val selectionChanged = nextSelected != selected
            _state.update {
                it.copy(
                    sessions = sessions,
                    sessionsLoading = false,
                    sessionsError = null,
                    selectedSessionId = nextSelected,
                    messages = if (selectionChanged) emptyList() else it.messages,
                    messagesError = if (selectionChanged) null else it.messagesError,
                    permissions = if (selectionChanged) emptyList() else it.permissions,
                    replyReady = if (selectionChanged) false else it.replyReady,
                )
            }
            if (selectionChanged && nextSelected != null) {
                loadMessagesInternal(nextSelected, showLoading = true)
                if (!_state.value.sessionEnded) loadPermissionsInternal(nextSelected)
            }
        } catch (e: CancellationException) {
            throw e
        } catch (e: UnauthorizedException) {
            endSession()
        } catch (e: Exception) {
            if (requestId == sessionsRequest && _state.value.projectId == projectId) {
                _state.update {
                    it.copy(sessionsLoading = false, sessionsError = exceptionToError(e))
                }
            }
        }
    }

    private suspend fun loadMessagesInternal(sessionId: String, showLoading: Boolean) {
        val requestId = ++messagesRequest
        if (showLoading) {
            _state.update {
                if (it.selectedSessionId == sessionId) {
                    it.copy(messagesLoading = true, messagesError = null)
                } else {
                    it
                }
            }
        }
        try {
            val messages = repository.fetchMessages(sessionId)
            if (requestId != messagesRequest || _state.value.selectedSessionId != sessionId) return
            _state.update {
                it.copy(messages = messages, messagesLoading = false, messagesError = null)
            }
        } catch (e: CancellationException) {
            throw e
        } catch (e: UnauthorizedException) {
            endSession()
        } catch (e: Exception) {
            if (requestId == messagesRequest && _state.value.selectedSessionId == sessionId) {
                _state.update {
                    it.copy(messagesLoading = false, messagesError = exceptionToError(e))
                }
            }
        }
    }

    private suspend fun loadPermissionsInternal(sessionId: String) {
        val requestId = ++permissionsRequest
        try {
            val permissions = repository.fetchPermissions(sessionId)
            if (requestId != permissionsRequest || _state.value.selectedSessionId != sessionId) return
            _state.update { it.copy(permissions = permissions) }
        } catch (e: CancellationException) {
            throw e
        } catch (e: UnauthorizedException) {
            endSession()
        } catch (e: Exception) {
            if (requestId == permissionsRequest && _state.value.selectedSessionId == sessionId) {
                _state.update { it.copy(actionError = exceptionToError(e)) }
            }
        }
    }

    private suspend fun collectStream() {
        try {
            repository.streamEvents().collect { event ->
                when (event) {
                    OpenCodeEvent.Connected -> {
                        val previous = _state.value.connection
                        _state.update { it.copy(connection = ConnectionState.Online, streamError = null) }
                        if (everConnected && previous != ConnectionState.Online) {
                            viewModelScope.launch { refreshAfterReconnect() }
                        }
                        everConnected = true
                    }
                    is OpenCodeEvent.Disconnected -> _state.update {
                        it.copy(connection = ConnectionState.Reconnecting)
                    }
                    is OpenCodeEvent.StreamError -> _state.update {
                        it.copy(streamError = event.message)
                    }
                    is OpenCodeEvent.Event -> handleEvent(event.type, event.data)
                    OpenCodeEvent.Unauthorized -> endSession()
                }
            }
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            _state.update { it.copy(connection = ConnectionState.Reconnecting) }
        }
    }

    private fun handleEvent(type: String, data: JsonObject) {
        val sessionId = data.stringOrNull("sessionID")
            ?: data.stringOrNull("session_id")
            ?: ""
        when (type) {
            "session.text.delta" -> {
                val selected = _state.value.selectedSessionId ?: return
                if (sessionId != selected) return
                val messageId = data.stringOrNull("assistantMessageID").orEmpty()
                val delta = data.stringOrNull("delta").orEmpty()
                if (messageId.isBlank() || delta.isEmpty()) return
                _state.update { state ->
                    if (state.selectedSessionId != selected) return@update state
                    val index = state.messages.indexOfFirst { it.id == messageId }
                    if (index == -1) {
                        val agent = state.sessions.firstOrNull { it.id == selected }?.agent
                        state.copy(
                            messages = state.messages + OcMessageDto(
                                id = messageId,
                                role = "assistant",
                                text = delta,
                                created = System.currentTimeMillis(),
                                agent = agent,
                            ),
                        )
                    } else {
                        val updated = state.messages.toMutableList()
                        updated[index] = updated[index].copy(text = updated[index].text + delta)
                        state.copy(messages = updated)
                    }
                }
            }
            "session.execution.started" -> {
                if (sessionId.isBlank()) return
                _state.update { state ->
                    state.copy(
                        sessions = state.sessions.map {
                            if (it.id == sessionId) it.copy(busy = true) else it
                        },
                        replyReady = if (sessionId == state.selectedSessionId) false else state.replyReady,
                    )
                }
            }
            "session.execution.succeeded",
            "session.execution.failed",
            "session.execution.interrupted",
            -> {
                if (sessionId.isBlank()) return
                val succeeded = type == "session.execution.succeeded"
                _state.update { state ->
                    state.copy(
                        sessions = state.sessions.map {
                            if (it.id == sessionId) it.copy(busy = false) else it
                        },
                        replyReady = when {
                            sessionId != state.selectedSessionId -> state.replyReady
                            else -> succeeded
                        },
                        streamError = if (succeeded) null else state.streamError,
                    )
                }
                if (sessionId == _state.value.selectedSessionId) {
                    viewModelScope.launch {
                        loadMessagesInternal(sessionId, showLoading = false)
                        if (!_state.value.sessionEnded) loadPermissionsInternal(sessionId)
                        val projectId = _state.value.projectId
                        if (!_state.value.sessionEnded && projectId.isNotBlank()) {
                            loadSessionsInternal(projectId, keepSelected = true, showLoading = false)
                        }
                    }
                }
            }
            "permission.asked" -> {
                val selected = _state.value.selectedSessionId ?: return
                if (sessionId != selected) return
                val permissionId = data.stringOrNull("id").orEmpty()
                if (permissionId.isBlank()) return
                val resources = (data["resources"] as? JsonArray)
                    ?.mapNotNull { (it as? JsonPrimitive)?.contentOrNull }
                    .orEmpty()
                val permission = OcPermissionDto(
                    id = permissionId,
                    sessionId = sessionId,
                    action = data.stringOrNull("action").orEmpty(),
                    resources = resources,
                    message = data.stringOrNull("message")?.takeIf { it.isNotBlank() },
                )
                _state.update { state ->
                    if (state.permissions.any { it.id == permissionId }) {
                        state
                    } else {
                        state.copy(permissions = state.permissions + permission)
                    }
                }
            }
            "permission.replied" -> {
                val selected = _state.value.selectedSessionId ?: return
                if (sessionId != selected) return
                val requestId = data.stringOrNull("requestID")
                    ?: data.stringOrNull("requestId")
                    ?: return
                if (requestId.isBlank()) return
                _state.update { state ->
                    state.copy(permissions = state.permissions.filter { it.id != requestId })
                }
            }
            "session.deleted" -> {
                if (sessionId == _state.value.selectedSessionId) {
                    messagesRequest += 1
                    permissionsRequest += 1
                    _state.update {
                        it.copy(
                            selectedSessionId = null,
                            messages = emptyList(),
                            messagesLoading = false,
                            messagesError = null,
                            permissions = emptyList(),
                            replyReady = false,
                        )
                    }
                }
                refreshSessionsQuiet()
            }
            "session.created", "session.renamed" -> refreshSessionsQuiet()
        }
    }

    private fun refreshSessionsQuiet() {
        val projectId = _state.value.projectId
        if (projectId.isBlank()) return
        viewModelScope.launch {
            loadSessionsInternal(projectId, keepSelected = true, showLoading = false)
        }
    }

    private suspend fun refreshAfterReconnect() {
        if (_state.value.sessionEnded) return
        val projectId = _state.value.projectId
        if (projectId.isNotBlank()) {
            loadSessionsInternal(projectId, keepSelected = true, showLoading = false)
        }
        if (_state.value.sessionEnded) return
        val sessionId = _state.value.selectedSessionId ?: return
        loadMessagesInternal(sessionId, showLoading = false)
        if (!_state.value.sessionEnded) loadPermissionsInternal(sessionId)
    }

    private suspend fun endSession() {
        runCatching { auth.clearSession() }
        _state.update {
            it.copy(
                sessionEnded = true,
                loading = false,
                refreshing = false,
                creating = false,
                sending = false,
                interrupting = false,
                subscribing = false,
                replyingPermissionId = null,
                sessionsLoading = false,
                messagesLoading = false,
            )
        }
    }
}
