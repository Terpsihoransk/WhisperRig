package ru.whisperrig.ui

import kotlinx.coroutines.awaitCancellation
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableSharedFlow
import kotlinx.coroutines.flow.flow
import kotlinx.serialization.json.JsonNull
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.put
import kotlinx.serialization.json.putJsonArray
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
import ru.whisperrig.data.OC_MAX_ATTACHMENT_BYTES
import ru.whisperrig.data.OcAgentDto
import ru.whisperrig.data.OcAttachmentDraft
import ru.whisperrig.data.OcAttachmentError
import ru.whisperrig.data.OcMessageDto
import ru.whisperrig.data.OcModelDto
import ru.whisperrig.data.OcModelRefDto
import ru.whisperrig.data.OcPermissionDto
import ru.whisperrig.data.OcProjectDto
import ru.whisperrig.data.OcProjectsResponseDto
import ru.whisperrig.data.OcPromptAttachmentBody
import ru.whisperrig.data.OcSessionDto
import ru.whisperrig.data.OpenCodeEvent
import ru.whisperrig.data.OpenCodeRepository
import ru.whisperrig.data.UnauthorizedException

private class FakeOpenCodeRepository : OpenCodeRepository {
    var projects = OcProjectsResponseDto(
        username = "kate",
        port = 49374,
        projects = listOf(
            OcProjectDto(id = "prj-1", name = "WhisperRig", canonical = "/home/user/WhisperRig"),
            OcProjectDto(id = "prj-2", name = "Jarvis", canonical = "/home/user/Jarvis"),
        ),
    )
    var sessionsByProject: MutableMap<String, List<OcSessionDto>> = mutableMapOf(
        "prj-1" to listOf(
            OcSessionDto(
                id = "ses_1",
                projectId = "prj-1",
                title = "Первая",
                agent = "kate-developer",
                busy = false,
                subscribed = true,
                updated = 0,
            ),
            OcSessionDto(id = "ses_1b", projectId = "prj-1", title = ""),
        ),
        "prj-2" to listOf(
            OcSessionDto(id = "ses_2", projectId = "prj-2", title = "Другая"),
            OcSessionDto(id = "ses_2b", projectId = "prj-2", title = "Вторая"),
        ),
    )
    var messagesBySession: MutableMap<String, List<OcMessageDto>> = mutableMapOf(
        "ses_1" to listOf(
            OcMessageDto(id = "msg_1", role = "user", text = "Привет", created = 100),
            OcMessageDto(id = "msg_2", role = "assistant", text = "Готово", created = 200),
        ),
        "ses_2" to listOf(
            OcMessageDto(id = "msg_2", role = "assistant", text = "Ответ другой сессии"),
        ),
        "ses_2b" to listOf(
            OcMessageDto(id = "msg_3", role = "user", text = "Вторая сессия"),
        ),
    )
    var permissionsBySession: MutableMap<String, List<OcPermissionDto>> = mutableMapOf(
        "ses_1" to listOf(
            OcPermissionDto(
                id = "per_1",
                sessionId = "ses_1",
                action = "shell",
                resources = listOf("systemctl --user status jarvis-voice.service"),
            ),
        ),
    )
    var agents = listOf(
        OcAgentDto(id = "kate-developer", name = "Developer", mode = "primary"),
        OcAgentDto(id = "agent-2", name = "Reviewer", mode = "primary"),
    )
    var models = listOf(
        OcModelDto(id = "model-1", providerId = "provider-1", name = "Model One"),
        OcModelDto(id = "model-2", providerId = "provider-2", name = "Model Two"),
    )
    var createdSession: OcSessionDto? = null
    var interruptResult = true
    var onInterrupt: (String) -> Unit = {}

    var projectsError: Exception? = null
    var sessionsError: Exception? = null
    var createError: Exception? = null
    var messagesError: Exception? = null
    var promptError: Exception? = null
    var interruptError: Exception? = null
    var settingsError: Exception? = null
    var agentsError: Exception? = null
    var modelsError: Exception? = null
    var permissionsError: Exception? = null
    var permissionReplyError: Exception? = null
    var subscribeError: Exception? = null
    var unsubscribeError: Exception? = null

    var projectsCalls = 0
    var sessionsCalls = 0
    var messagesCalls = 0
    var permissionsCalls = 0
    var agentsCalls = 0
    var modelsCalls = 0
    var createCalls = 0
    var promptCalls = 0
    var interruptCalls = 0
    var settingsCalls = 0
    var replyCalls = 0
    var subscribeCalls = 0
    var unsubscribeCalls = 0
    var lastSessionsProject: String? = null
    var lastMessagesSession: String? = null
    var lastPermissionsSession: String? = null
    var lastCreate: Triple<String, String?, OcModelRefDto?>? = null
    var lastPrompt: Triple<String, String, List<OcPromptAttachmentBody>>? = null
    var lastInterrupt: String? = null
    var lastSettings: Triple<String, String?, OcModelRefDto?>? = null
    var lastReply: Triple<String, String, String>? = null
    var lastSubscribe: String? = null
    var lastUnsubscribe: String? = null

    val stream = MutableSharedFlow<OpenCodeEvent>(extraBufferCapacity = 32)
    var streamFlow: Flow<OpenCodeEvent>? = null

    override suspend fun fetchProjects(): OcProjectsResponseDto {
        projectsCalls += 1
        projectsError?.let { throw it }
        return projects
    }

    override suspend fun fetchSessions(projectId: String): List<OcSessionDto> {
        sessionsCalls += 1
        lastSessionsProject = projectId
        sessionsError?.let { throw it }
        return sessionsByProject[projectId].orEmpty()
    }

    override suspend fun createSession(
        projectId: String,
        agent: String?,
        model: OcModelRefDto?,
    ): OcSessionDto {
        createCalls += 1
        lastCreate = Triple(projectId, agent, model)
        createError?.let { throw it }
        val created = createdSession ?: OcSessionDto(
            id = "ses_new",
            projectId = projectId,
            title = "",
            agent = agent,
            model = model,
        )
        sessionsByProject[projectId] = listOf(created) +
            sessionsByProject[projectId].orEmpty().filter { it.id != created.id }
        return created
    }

    override suspend fun fetchMessages(sessionId: String): List<OcMessageDto> {
        messagesCalls += 1
        lastMessagesSession = sessionId
        messagesError?.let { throw it }
        return messagesBySession[sessionId].orEmpty()
    }

    override suspend fun sendPrompt(
        sessionId: String,
        text: String,
        attachments: List<OcPromptAttachmentBody>,
    ) {
        promptCalls += 1
        lastPrompt = Triple(sessionId, text, attachments)
        promptError?.let { throw it }
    }

    override suspend fun interrupt(sessionId: String): Boolean {
        interruptCalls += 1
        lastInterrupt = sessionId
        interruptError?.let { throw it }
        onInterrupt(sessionId)
        return interruptResult
    }

    override suspend fun updateSettings(
        sessionId: String,
        agent: String?,
        model: OcModelRefDto?,
    ) {
        settingsCalls += 1
        lastSettings = Triple(sessionId, agent, model)
        settingsError?.let { throw it }
    }

    override suspend fun fetchAgents(): List<OcAgentDto> {
        agentsCalls += 1
        agentsError?.let { throw it }
        return agents
    }

    override suspend fun fetchModels(): List<OcModelDto> {
        modelsCalls += 1
        modelsError?.let { throw it }
        return models
    }

    override suspend fun fetchPermissions(sessionId: String): List<OcPermissionDto> {
        permissionsCalls += 1
        lastPermissionsSession = sessionId
        permissionsError?.let { throw it }
        return permissionsBySession[sessionId].orEmpty()
    }

    override suspend fun replyPermission(sessionId: String, requestId: String, decision: String) {
        replyCalls += 1
        lastReply = Triple(sessionId, requestId, decision)
        permissionReplyError?.let { throw it }
    }

    override suspend fun subscribe(sessionId: String) {
        subscribeCalls += 1
        lastSubscribe = sessionId
        subscribeError?.let { throw it }
    }

    override suspend fun unsubscribe(sessionId: String) {
        unsubscribeCalls += 1
        lastUnsubscribe = sessionId
        unsubscribeError?.let { throw it }
    }

    override fun streamEvents(): Flow<OpenCodeEvent> = streamFlow ?: stream
}

private fun eventData(vararg fields: Pair<String, Any?>): JsonObject = buildJsonObject {
    fields.forEach { (key, value) ->
        when (value) {
            null -> put(key, JsonNull)
            is String -> put(key, value)
            is Boolean -> put(key, value)
            is Int -> put(key, value)
            is List<*> -> putJsonArray(key) { value.filterIsInstance<String>().forEach { add(JsonPrimitive(it)) } }
            else -> put(key, value.toString())
        }
    }
}

class OpenCodeViewModelTest {
    @get:Rule
    val mainDispatcherRule = MainDispatcherRule()

    private val repository = FakeOpenCodeRepository()
    private val auth = SectionFakeAuth()

    private fun viewModel() = OpenCodeViewModel(repository, auth)

    @Test
    fun `start loads workspace sessions messages and permissions`() {
        val vm = viewModel()

        vm.start()
        vm.start()

        val state = vm.state.value
        assertEquals("kate", state.username)
        assertEquals(49374, state.port)
        assertEquals(2, state.projects.size)
        assertEquals("prj-1", state.projectId)
        assertEquals("ses_1", state.selectedSessionId)
        assertEquals(listOf("Привет", "Готово"), state.messages.map { it.text })
        assertEquals(listOf("per_1"), state.permissions.map { it.id })
        assertFalse(state.loading)
        assertNull(state.error)
        assertEquals(1, repository.projectsCalls)
        assertEquals(1, repository.agentsCalls)
        assertEquals(1, repository.modelsCalls)
        assertEquals(1, repository.sessionsCalls)
        assertEquals(1, repository.messagesCalls)
        assertEquals(1, repository.permissionsCalls)
    }

    @Test
    fun `empty project list loads without error`() {
        repository.projects = OcProjectsResponseDto(username = "kate", port = 49374)
        val vm = viewModel()

        vm.start()

        val state = vm.state.value
        assertFalse(state.loading)
        assertTrue(state.projects.isEmpty())
        assertEquals("", state.projectId)
        assertNull(state.selectedSessionId)
        assertNull(state.error)
        assertEquals(0, repository.sessionsCalls)
    }

    @Test
    fun `project and session switches reset selection and load content`() {
        val vm = viewModel()
        vm.start()

        vm.selectProject("prj-2")

        assertEquals("prj-2", vm.state.value.projectId)
        assertEquals("ses_2", vm.state.value.selectedSessionId)
        assertEquals(listOf("Ответ другой сессии"), vm.state.value.messages.map { it.text })
        assertEquals("ses_2", repository.lastMessagesSession)

        vm.selectSession("ses_2b")

        assertEquals("ses_2b", vm.state.value.selectedSessionId)
        assertEquals(listOf("Вторая сессия"), vm.state.value.messages.map { it.text })
        assertEquals("ses_2b", repository.lastMessagesSession)
        assertEquals("ses_2b", repository.lastPermissionsSession)
    }

    @Test
    fun `create session sends agent and model and selects created`() {
        val vm = viewModel()
        vm.start()
        val model = OcModelRefDto("provider-2", "model-2")
        repository.createdSession = OcSessionDto(
            id = "ses_new",
            projectId = "prj-1",
            title = "Новая",
            agent = "agent-2",
            model = model,
        )
        repository.messagesBySession["ses_new"] = emptyList()
        repository.permissionsBySession["ses_new"] = emptyList()

        vm.selectCreateAgent("agent-2")
        vm.selectCreateModel(model)
        vm.createSession()

        assertEquals(Triple("prj-1", "agent-2", model), repository.lastCreate)
        val state = vm.state.value
        assertEquals("ses_new", state.selectedSessionId)
        assertEquals("ses_new", state.sessions.first().id)
        assertFalse(state.creating)
        assertNull(state.actionError)
        assertEquals("ses_new", repository.lastMessagesSession)
        assertEquals("ses_new", repository.lastPermissionsSession)

        repository.createError = ApiException(422, "validation_error", "Выберите проект")
        repository.createdSession = null
        vm.createSession()

        assertFalse(vm.state.value.creating)
        assertEquals("ses_new", vm.state.value.selectedSessionId)
        assertEquals(
            DashboardError.Server("Выберите проект"),
            vm.state.value.actionError,
        )
    }

    @Test
    fun `send message sends attachments clears composer and marks session busy`() {
        val vm = viewModel()
        vm.start()
        vm.updateInput("  Привет  ")
        vm.addAttachment(OcAttachmentDraft("probe.txt", "text/plain", 27, "YWJj"))

        vm.sendMessage()

        val prompt = repository.lastPrompt
        assertNotNull(prompt)
        assertEquals("ses_1", prompt?.first)
        assertEquals("Привет", prompt?.second)
        assertEquals("probe.txt", prompt?.third?.single()?.name)
        assertEquals("YWJj", prompt?.third?.single()?.data)
        val state = vm.state.value
        assertEquals("", state.input)
        assertTrue(state.attachments.isEmpty())
        assertFalse(state.sending)
        val last = state.messages.last()
        assertEquals("user", last.role)
        assertEquals("Привет", last.text)
        assertEquals("probe.txt", last.attachments.single().name)
        assertEquals(27L, last.attachments.single().size)
        assertTrue(state.sessions.first { it.id == "ses_1" }.busy)
    }

    @Test
    fun `prompt error keeps input attachments and shows action error`() {
        val vm = viewModel()
        vm.start()
        vm.updateInput("Не уйдёт")
        vm.addAttachment(OcAttachmentDraft("probe.txt", "text/plain", 10, "YWJj"))
        repository.promptError = ApiException(422, "validation_error", "Этот тип файла не поддерживается")

        vm.sendMessage()

        val state = vm.state.value
        assertFalse(state.sending)
        assertEquals("Не уйдёт", state.input)
        assertEquals(1, state.attachments.size)
        assertEquals(
            DashboardError.Server("Этот тип файла не поддерживается"),
            state.actionError,
        )
        assertTrue(state.messages.none { it.role == "user" && it.text == "Не уйдёт" })
    }

    @Test
    fun `attachment validation enforces type size count total and removal`() {
        val vm = viewModel()
        vm.start()

        vm.addAttachment(OcAttachmentDraft("run.exe", "application/x-msdownload", 10, "YWJj"))
        assertEquals(
            OcAttachmentError.UnsupportedType("run.exe"),
            vm.state.value.attachmentError,
        )
        assertTrue(vm.state.value.attachments.isEmpty())

        vm.addAttachment(OcAttachmentDraft("probe.txt", "text/plain", 10, "YWJj"))
        assertNull(vm.state.value.attachmentError)
        assertEquals(1, vm.state.value.attachments.size)
        val firstId = vm.state.value.attachments.single().localId
        vm.removeAttachment(firstId)
        assertTrue(vm.state.value.attachments.isEmpty())

        repeat(5) { index ->
            vm.addAttachment(OcAttachmentDraft("f$index.txt", "text/plain", 1, "YQ=="))
        }
        assertEquals(5, vm.state.value.attachments.size)
        vm.addAttachment(OcAttachmentDraft("six.txt", "text/plain", 1, "YQ=="))
        assertEquals(OcAttachmentError.TooMany, vm.state.value.attachmentError)

        val totalVm = viewModel()
        totalVm.start()
        totalVm.addAttachment(
            OcAttachmentDraft("big1.bin", "application/pdf", OC_MAX_ATTACHMENT_BYTES, "YQ=="),
        )
        totalVm.addAttachment(
            OcAttachmentDraft("big2.bin", "application/pdf", OC_MAX_ATTACHMENT_BYTES, "YQ=="),
        )
        assertEquals(2, totalVm.state.value.attachments.size)
        totalVm.addAttachment(OcAttachmentDraft("tiny.txt", "text/plain", 1, "YQ=="))
        assertEquals(OcAttachmentError.TotalTooLarge, totalVm.state.value.attachmentError)
        assertEquals(2, totalVm.state.value.attachments.size)
    }

    @Test
    fun `stream deltas append assistant text and execution events toggle busy`() {
        val vm = viewModel()
        vm.start()
        val selected = eventData("sessionID" to "ses_1")

        repository.stream.tryEmit(OpenCodeEvent.Event("session.execution.started", selected))
        assertTrue(vm.state.value.sessions.first { it.id == "ses_1" }.busy)

        repository.stream.tryEmit(
            OpenCodeEvent.Event(
                "session.text.delta",
                eventData(
                    "sessionID" to "ses_1",
                    "assistantMessageID" to "msg_a",
                    "delta" to "При",
                ),
            ),
        )
        repository.stream.tryEmit(
            OpenCodeEvent.Event(
                "session.text.delta",
                eventData(
                    "sessionID" to "ses_1",
                    "assistantMessageID" to "msg_a",
                    "delta" to "вет",
                ),
            ),
        )
        repository.stream.tryEmit(
            OpenCodeEvent.Event(
                "session.text.delta",
                eventData(
                    "sessionID" to "ses_2",
                    "assistantMessageID" to "msg_other",
                    "delta" to "чужое",
                ),
            ),
        )
        var assistant = vm.state.value.messages.last()
        assertEquals("msg_a", assistant.id)
        assertEquals("assistant", assistant.role)
        assertEquals("Привет", assistant.text)

        repository.messagesBySession["ses_1"] = listOf(
            OcMessageDto(id = "u1", role = "user", text = "Привет"),
            OcMessageDto(id = "msg_a", role = "assistant", text = "Привет"),
            OcMessageDto(id = "idle_1", role = "idle", outcome = "succeeded"),
        )
        val messagesBefore = repository.messagesCalls
        val permissionsBefore = repository.permissionsCalls
        repository.stream.tryEmit(OpenCodeEvent.Event("session.execution.succeeded", selected))
        mainDispatcherRule.dispatcher.scheduler.advanceUntilIdle()

        val state = vm.state.value
        assertFalse(state.sessions.first { it.id == "ses_1" }.busy)
        assertEquals(messagesBefore + 1, repository.messagesCalls)
        assertEquals(permissionsBefore + 1, repository.permissionsCalls)
        assertEquals(listOf("u1", "msg_a", "idle_1"), state.messages.map { it.id })
        assistant = state.messages.last { it.role == "assistant" }
        assertEquals("Привет", assistant.text)
    }

    @Test
    fun `permission events add remove and reply calls repository`() {
        val vm = viewModel()
        vm.start()

        repository.stream.tryEmit(
            OpenCodeEvent.Event(
                "permission.asked",
                eventData(
                    "id" to "per_2",
                    "sessionID" to "ses_1",
                    "action" to "shell",
                    "resources" to listOf("git status"),
                    "message" to "Проверить ветку",
                ),
            ),
        )
        assertEquals(listOf("per_1", "per_2"), vm.state.value.permissions.map { it.id })
        val added = vm.state.value.permissions.last()
        assertEquals(listOf("git status"), added.resources)
        assertEquals("Проверить ветку", added.message)

        repository.stream.tryEmit(
            OpenCodeEvent.Event(
                "permission.replied",
                eventData("sessionID" to "ses_1", "requestID" to "per_2"),
            ),
        )
        assertEquals(listOf("per_1"), vm.state.value.permissions.map { it.id })

        vm.replyPermission("per_1", "allow")
        assertEquals(Triple("ses_1", "per_1", "allow"), repository.lastReply)
        assertTrue(vm.state.value.permissions.isEmpty())
        assertNull(vm.state.value.replyingPermissionId)

        repository.permissionReplyError = ApiException(
            404,
            "opencode_not_found",
            "Запрос разрешения не найден или уже обработан",
        )
        repository.stream.tryEmit(
            OpenCodeEvent.Event(
                "permission.asked",
                eventData("id" to "per_3", "sessionID" to "ses_1", "action" to "shell"),
            ),
        )
        vm.replyPermission("per_3", "reject")

        assertEquals(listOf("per_3"), vm.state.value.permissions.map { it.id })
        assertEquals(
            DashboardError.Server("Запрос разрешения не найден или уже обработан"),
            vm.state.value.actionError,
        )
        assertNull(vm.state.value.replyingPermissionId)
    }

    @Test
    fun `session watch subscription toggles and rolls back on error`() {
        val vm = viewModel()
        vm.start()
        assertTrue(vm.state.value.sessions.first { it.id == "ses_1" }.subscribed)

        vm.toggleSubscription()
        assertEquals("ses_1", repository.lastUnsubscribe)
        assertFalse(vm.state.value.sessions.first { it.id == "ses_1" }.subscribed)

        vm.toggleSubscription()
        assertEquals("ses_1", repository.lastSubscribe)
        assertTrue(vm.state.value.sessions.first { it.id == "ses_1" }.subscribed)

        repository.unsubscribeError = ApiException(502, "opencode_unavailable", "Экземпляр недоступен")
        vm.toggleSubscription()
        assertEquals(
            DashboardError.Server("Экземпляр недоступен"),
            vm.state.value.actionError,
        )
        assertTrue(vm.state.value.sessions.first { it.id == "ses_1" }.subscribed)
        assertFalse(vm.state.value.subscribing)
    }

    @Test
    fun `agent and model changes are optimistic and roll back on error`() {
        val vm = viewModel()
        vm.start()

        vm.selectAgent("agent-2")
        assertEquals(Triple("ses_1", "agent-2", null), repository.lastSettings)
        assertEquals("agent-2", vm.state.value.sessions.first { it.id == "ses_1" }.agent)

        repository.settingsError = ApiException(400, "opencode_bad_request", "OpenCode отклонил запрос")
        vm.selectAgent("kate-developer")
        assertEquals("agent-2", vm.state.value.sessions.first { it.id == "ses_1" }.agent)
        assertEquals(
            DashboardError.Server("OpenCode отклонил запрос"),
            vm.state.value.actionError,
        )

        repository.settingsError = null
        val model = OcModelRefDto("provider-1", "model-1")
        vm.selectModel(model)
        assertEquals(Triple("ses_1", null, model), repository.lastSettings)
        assertEquals(model, vm.state.value.sessions.first { it.id == "ses_1" }.model)

        val secondModel = OcModelRefDto("provider-2", "model-2")
        repository.settingsError = ApiException(502, "opencode_unavailable", "Экземпляр недоступен")
        vm.selectModel(secondModel)
        assertEquals(model, vm.state.value.sessions.first { it.id == "ses_1" }.model)
        assertEquals(
            DashboardError.Server("Экземпляр недоступен"),
            vm.state.value.actionError,
        )
    }

    @Test
    fun `interrupt stops busy session reloads content and handles error`() {
        repository.sessionsByProject["prj-1"] = repository.sessionsByProject["prj-1"].orEmpty().map {
            if (it.id == "ses_1") it.copy(busy = true) else it
        }
        repository.onInterrupt = { sessionId ->
            repository.sessionsByProject["prj-1"] = repository.sessionsByProject["prj-1"].orEmpty().map {
                if (it.id == sessionId) it.copy(busy = false) else it
            }
        }
        val vm = viewModel()
        vm.start()
        assertTrue(vm.state.value.sessions.first { it.id == "ses_1" }.busy)
        val messagesBefore = repository.messagesCalls

        vm.interrupt()
        mainDispatcherRule.dispatcher.scheduler.advanceUntilIdle()

        assertEquals("ses_1", repository.lastInterrupt)
        assertFalse(vm.state.value.sessions.first { it.id == "ses_1" }.busy)
        assertTrue(repository.messagesCalls > messagesBefore)
        assertFalse(vm.state.value.interrupting)
        assertNull(vm.state.value.actionError)

        repository.sessionsByProject["prj-1"] = repository.sessionsByProject["prj-1"].orEmpty().map {
            if (it.id == "ses_1") it.copy(busy = true) else it
        }
        vm.retrySessions()
        repository.interruptError = ApiException(502, "opencode_unavailable", "Экземпляр недоступен")
        vm.interrupt()

        assertEquals(
            DashboardError.Server("Экземпляр недоступен"),
            vm.state.value.actionError,
        )
        assertTrue(vm.state.value.sessions.first { it.id == "ses_1" }.busy)
        assertFalse(vm.state.value.interrupting)
    }

    @Test
    fun `stream connection state and reconnect refresh content`() {
        repository.streamFlow = flow {
            emit(OpenCodeEvent.Connected)
            emit(OpenCodeEvent.Disconnected("Соединение потеряно"))
            emit(OpenCodeEvent.Connected)
            awaitCancellation()
        }
        val vm = viewModel()

        vm.start()

        val state = vm.state.value
        assertEquals(ConnectionState.Online, state.connection)
        assertEquals("ses_1", state.selectedSessionId)
        assertTrue(repository.sessionsCalls >= 2)
        assertTrue(repository.messagesCalls >= 2)
        assertTrue(repository.permissionsCalls >= 2)
    }

    @Test
    fun `stream connected clears stream error and disconnected marks reconnecting`() {
        val vm = viewModel()
        vm.start()

        repository.stream.tryEmit(OpenCodeEvent.Connected)
        assertEquals(ConnectionState.Online, vm.state.value.connection)

        repository.stream.tryEmit(OpenCodeEvent.StreamError("Поток событий OpenCode сообщил об ошибке"))
        assertEquals(
            "Поток событий OpenCode сообщил об ошибке",
            vm.state.value.streamError,
        )
        assertEquals(ConnectionState.Online, vm.state.value.connection)

        repository.stream.tryEmit(OpenCodeEvent.Connected)
        assertNull(vm.state.value.streamError)

        repository.stream.tryEmit(OpenCodeEvent.Disconnected("Соединение закрыто"))
        assertEquals(ConnectionState.Reconnecting, vm.state.value.connection)
    }

    @Test
    fun `reply ready set only after live succeeded execution and clears stream error`() {
        val vm = viewModel()
        vm.start()
        assertFalse(vm.state.value.replyReady)

        repository.stream.tryEmit(OpenCodeEvent.StreamError("Поток событий OpenCode сообщил об ошибке"))
        val selected = eventData("sessionID" to "ses_1")
        repository.stream.tryEmit(OpenCodeEvent.Event("session.execution.started", selected))
        assertFalse(vm.state.value.replyReady)

        repository.messagesBySession["ses_1"] = listOf(
            OcMessageDto(id = "u1", role = "user", text = "Привет"),
            OcMessageDto(id = "a1", role = "assistant", text = "Готово"),
            OcMessageDto(id = "i1", role = "idle", outcome = "succeeded"),
        )
        repository.stream.tryEmit(OpenCodeEvent.Event("session.execution.succeeded", selected))
        mainDispatcherRule.dispatcher.scheduler.advanceUntilIdle()
        assertTrue(vm.state.value.replyReady)
        assertNull(vm.state.value.streamError)

        vm.selectSession("ses_1b")
        mainDispatcherRule.dispatcher.scheduler.advanceUntilIdle()
        assertFalse(vm.state.value.replyReady)
    }

    @Test
    fun `session events update list and clear deleted selected session`() {
        repository.messagesBySession["ses_1b"] = emptyList()
        val vm = viewModel()
        vm.start()

        repository.sessionsByProject["prj-1"] = repository.sessionsByProject["prj-1"].orEmpty().map {
            if (it.id == "ses_1") it.copy(title = "Переименована") else it
        }
        repository.stream.tryEmit(
            OpenCodeEvent.Event(
                "session.renamed",
                eventData("sessionID" to "ses_1", "title" to "Переименована"),
            ),
        )
        mainDispatcherRule.dispatcher.scheduler.advanceUntilIdle()
        assertEquals("Переименована", vm.state.value.sessions.first { it.id == "ses_1" }.title)

        repository.sessionsByProject["prj-1"] = repository.sessionsByProject["prj-1"].orEmpty()
            .filter { it.id != "ses_1" }
        repository.stream.tryEmit(
            OpenCodeEvent.Event("session.deleted", eventData("sessionID" to "ses_1")),
        )
        mainDispatcherRule.dispatcher.scheduler.advanceUntilIdle()
        assertEquals("ses_1b", vm.state.value.selectedSessionId)
        assertTrue(vm.state.value.messages.isEmpty())
        assertTrue(vm.state.value.permissions.isEmpty())
    }

    @Test
    fun `refresh updates workspace and keeps data on error`() {
        val vm = viewModel()
        vm.start()
        repository.projects = repository.projects.copy(
            projects = listOf(OcProjectDto("prj-1", "WhisperRig 2", "/home/user/WhisperRig")),
        )

        vm.refresh()

        assertEquals("WhisperRig 2", vm.state.value.projects.single().name)
        assertFalse(vm.state.value.refreshing)
        assertNull(vm.state.value.error)

        repository.projectsError = ApiException(502, "opencode_unavailable", "Экземпляр недоступен")
        vm.refresh()
        assertEquals(DashboardError.Server("Экземпляр недоступен"), vm.state.value.error)
        assertEquals(1, vm.state.value.projects.size)
        assertFalse(vm.state.value.refreshing)
    }

    @Test
    fun `retry messages reloads after error`() {
        val vm = viewModel()
        repository.messagesError = NetworkException("timeout")
        vm.start()
        assertNotNull(vm.state.value.messagesError)
        assertEquals(DashboardError.Network, vm.state.value.messagesError)

        repository.messagesError = null
        repository.messagesBySession["ses_1"] = listOf(
            OcMessageDto(id = "new", role = "assistant", text = "Загружено"),
        )
        vm.retryMessages()

        assertNull(vm.state.value.messagesError)
        assertEquals(listOf("Загружено"), vm.state.value.messages.map { it.text })
    }

    @Test
    fun `unauthorized on load action and stream ends session`() {
        repository.projectsError = UnauthorizedException("Токен отозван")
        val initialVm = viewModel()
        initialVm.start()
        assertTrue(initialVm.state.value.sessionEnded)
        assertEquals(1, auth.clearCalls)
        assertNull(auth.token)

        auth.token = "tok-2"
        repository.projectsError = null
        val actionVm = viewModel()
        repository.promptError = UnauthorizedException()
        actionVm.start()
        actionVm.updateInput("Привет")
        actionVm.sendMessage()
        assertTrue(actionVm.state.value.sessionEnded)
        assertNull(auth.token)

        auth.token = "tok-3"
        val streamVm = viewModel()
        repository.promptError = null
        streamVm.start()
        repository.stream.tryEmit(OpenCodeEvent.Unauthorized)
        assertTrue(streamVm.state.value.sessionEnded)
        assertNull(auth.token)
    }
}
