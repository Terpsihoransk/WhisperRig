package ru.whisperrig.data

import kotlinx.coroutines.test.runTest
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

internal class RepoFakeAuth(
    var token: String? = "tok-1",
    var url: String = "https://example.test",
) : AuthRepository {
    override val defaultServerUrl: String = "https://example.test"
    var clearCalls = 0
    var logoutCalls = 0
    override fun currentServerUrl(): String = url
    override fun currentToken(): String? = token
    override suspend fun restore(): UserDto? = null
    override suspend fun login(
        serverUrl: String,
        username: String,
        password: String,
        deviceName: String,
        remember: Boolean,
    ): UserDto = error("not used")

    override suspend fun logout() {
        logoutCalls += 1
        token = null
    }

    override suspend fun clearSession() {
        clearCalls += 1
        token = null
    }
}

internal class FakeWhisperRigApi : WhisperRigApi {
    var catalogError: Exception? = null
    var requestError: Exception? = null
    var containersError: Exception? = null
    var lastUrl: String? = null
    var lastToken: String? = null
    var lastAction: Triple<String, String?, String?>? = null
    var lastConfirm: Pair<String, String?>? = null
    var lastLogs: Triple<String, Int, Int>? = null
    var lastAuditLimit: Int? = null
    var lastDockerLogs: Pair<String, Int>? = null
    var lastDispatcherLog: Triple<String, Int, String?>? = null
    var lastDispatcherLogsLimit: Int? = null
    var agentsError: Exception? = null
    var lastAgentDetail: Pair<String, String>? = null
    var lastSkillDetail: Pair<String, String>? = null
    var lastSkillFile: Triple<String, String, String>? = null
    var lastRevokeId: Long? = null
    var lastSettingsBody: NotificationSettingsUpdateBody? = null
    var lastDevicesUrl: String? = null
    var lastYtUpdate: Pair<String, JsonObject>? = null
    var lastYtComment: Pair<String, YtCommentBody>? = null
    var lastYtCreate: YtIssueCreateBody? = null
    var lastYtSearchQuery: String? = null
    var lastYtBoardId: String? = null
    var lastYtIssueId: String? = null
    var ocError: Exception? = null
    var lastOcProjectId: String? = null
    var lastOcSessionId: String? = null
    var lastOcCreateBody: OcSessionCreateBody? = null
    var lastOcPrompt: Pair<String, OcPromptBody>? = null
    var lastOcSettings: Pair<String, OcSessionSettingsBody>? = null
    var lastOcPermissionReply: Triple<String, String, OcPermissionReplyBody>? = null
    var lastOcSubscribe: String? = null
    var lastOcUnsubscribe: String? = null
    var jarvisError: Exception? = null
    var lastJarvisUrl: String? = null
    var lastJarvisToken: String? = null
    var lastJarvisAudit: Pair<Int, String>? = null
    var lastJarvisCreate: JarvisReminderCreateBody? = null
    var lastJarvisUpdate: Pair<String, JarvisReminderUpdateBody>? = null
    var lastJarvisDelete: String? = null
    var lastJarvisAlarm: JarvisToggleBody? = null
    var lastJarvisOpenCode: JarvisToggleBody? = null
    var lastJarvisCommand: JarvisCommandBody? = null
    var lastJarvisVoiceUrl: String? = null
    var lastJarvisVoiceToken: String? = null
    var lastJarvisVoiceAudio: ByteArray? = null
    var lastJarvisVoiceSynthesize: Boolean? = null
    var leadsError: Exception? = null
    var lastLeadsQuery: LeadQuery? = null
    var lastLeadsBoardQuery: LeadBoardQuery? = null
    var lastLeadId: String? = null
    var lastLeadUpdate: Pair<String, JsonObject>? = null
    var lastLeadNoteCreate: Pair<String, LeadNoteCreateBody>? = null
    var lastLeadNoteUpdate: Triple<String, String, LeadNoteUpdateBody>? = null
    var lastLeadNoteDelete: Triple<String, String, Long>? = null
    var lastLeadDeleteId: String? = null
    var lastLeadSyncId: String? = null

    override suspend fun fetchServerCatalog(serverUrl: String, token: String): ServerCatalogDto {
        catalogError?.let { throw it }
        lastUrl = serverUrl
        lastToken = token
        return ServerCatalogDto(units = listOf(ServerUnitDto("youtrack-dispatcher", "Диспетчер YouTrack")))
    }

    override suspend fun requestAction(
        serverUrl: String,
        token: String,
        action: String,
        unit: String?,
        container: String?,
    ): ConfirmationDto {
        requestError?.let { throw it }
        lastAction = Triple(action, unit, container)
        return ConfirmationDto(
            confirmationId = "conf-1",
            action = action,
            label = "Перезапуск",
            unit = unit,
            container = container,
            expiresAt = "2026-12-27T01:09:00+00:00",
            ttlSeconds = 120.0,
            requiresWord = action == "server.reboot",
        )
    }

    override suspend fun confirmAction(
        serverUrl: String,
        token: String,
        confirmationId: String,
        word: String?,
    ): ActionResultDto {
        lastConfirm = confirmationId to word
        return ActionResultDto(
            action = "service.restart",
            unit = "youtrack-dispatcher",
            status = "ok",
            message = "Перезапущено",
        )
    }

    override suspend fun fetchServerLogs(
        serverUrl: String,
        token: String,
        unit: String,
        lines: Int,
    ): ServerLogsDto {
        lastLogs = Triple(unit, lines, 0)
        return ServerLogsDto(unit = unit, label = "Диспетчер YouTrack", lines = listOf("line-1"))
    }

    override suspend fun fetchAudit(serverUrl: String, token: String, limit: Int): AuditResponseDto {
        lastAuditLimit = limit
        return AuditResponseDto(
            items = listOf(
                AuditItemDto(
                    id = 1,
                    at = "2026-12-27T01:07:00+00:00",
                    username = "kate",
                    event = "action_requested",
                    action = "service.start",
                    unit = "jarvis-voice",
                    result = null,
                ),
            ),
        )
    }

    override suspend fun fetchDockerContainers(serverUrl: String, token: String): DockerContainersResponseDto =
        DockerContainersResponseDto(
            containers = listOf(
                DockerContainerDto(
                    name = "youtrack",
                    image = "jetbrains/youtrack",
                    state = "running",
                    status = "Up",
                    health = "healthy",
                    ports = "8080->8080",
                ),
            ),
        )

    override suspend fun fetchDockerLogs(
        serverUrl: String,
        token: String,
        container: String,
        lines: Int,
    ): DockerLogsDto {
        containersError?.let { throw it }
        lastDockerLogs = container to lines
        return DockerLogsDto(container = container, lines = listOf("docker-line"))
    }

    override suspend fun fetchDispatcherStatus(serverUrl: String, token: String): DispatcherStatusDto =
        DispatcherStatusDto(
            generatedAt = "2026-12-27T01:07:00+07:00",
            service = DispatcherServiceDto(unit = "youtrack-dispatcher", label = "Диспетчер", active = true),
            activeJobs = listOf(DispatcherJobDto(issue = "WR-3", role = "developer")),
        )

    override suspend fun fetchAgentsOverview(serverUrl: String, token: String): AgentsOverviewDto {
        agentsError?.let { throw it }
        lastUrl = serverUrl
        lastToken = token
        return sampleAgentsOverview()
    }

    override suspend fun fetchAgentDetail(
        serverUrl: String,
        token: String,
        environment: String,
        name: String,
    ): AgentDetailResponseDto {
        agentsError?.let { throw it }
        lastAgentDetail = environment to name
        return AgentDetailResponseDto(
            environment = environment,
            agent = AgentDetailDto(
                environment = environment,
                name = name,
                description = "Агент-разработчик",
                model = "opencode-go/deepseek-v4.1-flash",
                mode = "all",
                role = "developer",
                skills = listOf("developer-flow"),
                permissions = listOf(AgentPermissionDto("edit", "*", "deny")),
                prompt = "Промпт разработчика",
            ),
        )
    }

    override suspend fun fetchSkillDetail(
        serverUrl: String,
        token: String,
        environment: String,
        name: String,
    ): AgentSkillDetailResponseDto {
        agentsError?.let { throw it }
        lastSkillDetail = environment to name
        return AgentSkillDetailResponseDto(
            environment = environment,
            skill = AgentSkillDetailDto(
                environment = environment,
                name = name,
                description = "Порядок разработки",
                category = "flow",
                agents = listOf("kate-developer"),
                files = listOf(AgentSkillFileDto("SKILL.md", 128), AgentSkillFileDto("tdd.md", 64)),
                content = "# Разработка\n\nШаг 1.",
                usageCount = 2,
            ),
        )
    }

    override suspend fun fetchSkillFile(
        serverUrl: String,
        token: String,
        environment: String,
        name: String,
        path: String,
    ): AgentSkillFileResponseDto {
        agentsError?.let { throw it }
        lastSkillFile = Triple(environment, name, path)
        return AgentSkillFileResponseDto(
            environment = environment,
            skill = name,
            file = AgentSkillFileContentDto(path = path, sizeBytes = 64, content = "# TDD"),
        )
    }

    override suspend fun fetchDispatcherLogs(
        serverUrl: String,
        token: String,
        limit: Int,
    ): DispatcherLogsResponseDto {
        lastDispatcherLogsLimit = limit
        return DispatcherLogsResponseDto(
            items = listOf(DispatcherLogDto(name = "run-WR-3-developer.log", sizeKb = 12.0)),
        )
    }

    override suspend fun fetchDispatcherLog(
        serverUrl: String,
        token: String,
        name: String,
        lines: Int,
    ): DispatcherLogResponseDto {
        lastDispatcherLog = Triple(name, lines, token)
        return DispatcherLogResponseDto(name = name, lines = listOf("job-line"), sizeBytes = 1024)
    }

    override suspend fun fetchDevices(serverUrl: String, token: String): DevicesResponseDto {
        lastDevicesUrl = serverUrl
        return DevicesResponseDto(
            devices = listOf(
                DeviceDto(id = 2, name = "Телефон", kind = "android", current = true),
                DeviceDto(id = 1, name = "Браузер", kind = "web"),
            ),
        )
    }

    override suspend fun revokeDevice(serverUrl: String, token: String, deviceId: Long) {
        lastRevokeId = deviceId
    }

    override suspend fun fetchNotificationSettings(
        serverUrl: String,
        token: String,
    ): NotificationSettingsDto = NotificationSettingsDto(
        deviceId = 2,
        categories = mapOf("backup" to true),
        items = listOf(NotificationCategorySettingDto("backup", "Бэкап", true, "default")),
        quietHours = QuietHoursSettingDto(enabled = false, start = "23:00", end = "08:00"),
    )

    override suspend fun updateNotificationSettings(
        serverUrl: String,
        token: String,
        body: NotificationSettingsUpdateBody,
    ): NotificationSettingsDto {
        lastSettingsBody = body
        return NotificationSettingsDto(
            deviceId = 2,
            categories = mapOf("backup" to (body.categories?.get("backup") ?: true)),
            items = listOf(
                NotificationCategorySettingDto(
                    "backup",
                    "Бэкап",
                    body.categories?.get("backup") ?: true,
                    "device",
                ),
            ),
            quietHours = body.quietHours?.let {
                QuietHoursSettingDto(enabled = it.enabled, start = it.start, end = it.end, source = "device")
            } ?: QuietHoursSettingDto(enabled = false, start = "23:00", end = "08:00"),
        )
    }

    override suspend fun fetchYouTrackBoards(serverUrl: String, token: String): YtBoardsResponseDto =
        YtBoardsResponseDto(boards = listOf(sampleYtBoard()))

    override suspend fun fetchYouTrackBoardIssues(
        serverUrl: String,
        token: String,
        boardId: String,
    ): YtBoardIssuesResponseDto {
        lastYtBoardId = boardId
        return YtBoardIssuesResponseDto(board = sampleYtBoard(), issues = listOf(sampleYtIssue()))
    }

    override suspend fun fetchYouTrackIssue(
        serverUrl: String,
        token: String,
        issueId: String,
    ): YtIssueResponseDto {
        lastYtIssueId = issueId
        return YtIssueResponseDto(issue = sampleYtIssue())
    }

    override suspend fun updateYouTrackIssue(
        serverUrl: String,
        token: String,
        issueId: String,
        body: JsonObject,
    ): YtIssueResponseDto {
        lastYtUpdate = issueId to body
        return YtIssueResponseDto(issue = sampleYtIssue())
    }

    override suspend fun addYouTrackComment(
        serverUrl: String,
        token: String,
        issueId: String,
        body: YtCommentBody,
    ): YtCommentResponseDto {
        lastYtComment = issueId to body
        return YtCommentResponseDto(
            comment = YtCommentDto(id = "4-9", text = body.text, created = 300),
        )
    }

    override suspend fun createYouTrackIssue(
        serverUrl: String,
        token: String,
        body: YtIssueCreateBody,
    ): YtIssueResponseDto {
        lastYtCreate = body
        return YtIssueResponseDto(issue = sampleYtIssue(idReadable = "WR-99", summary = body.summary))
    }

    override suspend fun fetchYouTrackMyIssues(serverUrl: String, token: String): YtIssuesResponseDto =
        YtIssuesResponseDto(issues = listOf(sampleYtIssue()))

    override suspend fun searchYouTrackIssues(
        serverUrl: String,
        token: String,
        query: String,
    ): YtIssuesResponseDto {
        lastYtSearchQuery = query
        return YtIssuesResponseDto(issues = listOf(sampleYtIssue()))
    }

    override suspend fun fetchYouTrackUsers(serverUrl: String, token: String): YtUsersResponseDto =
        YtUsersResponseDto(
            users = listOf(YtUserDto(id = "2-1", login = "Kate", fullName = "Kate")),
        )

    override suspend fun fetchYouTrackMe(serverUrl: String, token: String): YtMeResponseDto =
        YtMeResponseDto(user = YtUserDto(id = "2-1", login = "Kate", fullName = "Kate"))

    override suspend fun fetchOpenCodeProjects(serverUrl: String, token: String): OcProjectsResponseDto {
        ocError?.let { throw it }
        lastUrl = serverUrl
        lastToken = token
        return OcProjectsResponseDto(
            username = "kate",
            port = 49374,
            projects = listOf(
                OcProjectDto(id = "prj-1", name = "WhisperRig", canonical = "/home/user/WhisperRig"),
            ),
        )
    }

    override suspend fun fetchOpenCodeSessions(
        serverUrl: String,
        token: String,
        projectId: String,
    ): OcSessionsResponseDto {
        ocError?.let { throw it }
        lastOcProjectId = projectId
        return OcSessionsResponseDto(
            sessions = listOf(
                OcSessionDto(
                    id = "ses_abc",
                    projectId = projectId,
                    title = "Тестовая сессия",
                    agent = "kate-developer",
                    busy = false,
                    subscribed = true,
                ),
            ),
        )
    }

    override suspend fun createOpenCodeSession(
        serverUrl: String,
        token: String,
        body: OcSessionCreateBody,
    ): OcSessionResponseDto {
        ocError?.let { throw it }
        lastOcCreateBody = body
        return OcSessionResponseDto(
            session = OcSessionDto(
                id = "ses_created",
                projectId = body.projectId,
                agent = body.agent,
                model = body.model,
            ),
        )
    }

    override suspend fun fetchOpenCodeMessages(
        serverUrl: String,
        token: String,
        sessionId: String,
    ): OcMessagesResponseDto {
        ocError?.let { throw it }
        lastOcSessionId = sessionId
        return OcMessagesResponseDto(
            messages = listOf(
                OcMessageDto(id = "msg_1", role = "user", text = "Привет", created = 100),
                OcMessageDto(id = "msg_2", role = "assistant", text = "Готово", created = 200),
            ),
        )
    }

    override suspend fun sendOpenCodePrompt(
        serverUrl: String,
        token: String,
        sessionId: String,
        body: OcPromptBody,
    ): OcPromptResponseDto {
        ocError?.let { throw it }
        lastOcPrompt = sessionId to body
        return OcPromptResponseDto(sent = true)
    }

    override suspend fun ackCall(
        serverUrl: String,
        token: String,
        callId: Long,
        action: String,
    ): CallAckResponseDto = CallAckResponseDto(id = callId, state = action)

    override suspend fun fetchCallAudio(
        serverUrl: String,
        token: String,
        callId: Long,
    ): ByteArray = ByteArray(0)

    override suspend fun interruptOpenCodeSession(
        serverUrl: String,
        token: String,
        sessionId: String,
    ): OcInterruptResponseDto {
        ocError?.let { throw it }
        lastOcSessionId = sessionId
        return OcInterruptResponseDto(interrupted = true)
    }

    override suspend fun updateOpenCodeSession(
        serverUrl: String,
        token: String,
        sessionId: String,
        body: OcSessionSettingsBody,
    ): OcSettingsResponseDto {
        ocError?.let { throw it }
        lastOcSettings = sessionId to body
        return OcSettingsResponseDto(ok = true, agent = body.agent, model = body.model)
    }

    override suspend fun fetchOpenCodeAgents(serverUrl: String, token: String): OcAgentsResponseDto =
        OcAgentsResponseDto(
            agents = listOf(OcAgentDto(id = "kate-developer", name = "Developer", mode = "primary")),
        )

    override suspend fun fetchOpenCodeModels(serverUrl: String, token: String): OcModelsResponseDto =
        OcModelsResponseDto(
            models = listOf(OcModelDto(id = "model-1", providerId = "provider-1", name = "Model One")),
        )

    override suspend fun fetchOpenCodePermissions(
        serverUrl: String,
        token: String,
        sessionId: String,
    ): OcPermissionsResponseDto {
        ocError?.let { throw it }
        lastOcSessionId = sessionId
        return OcPermissionsResponseDto(
            permissions = listOf(
                OcPermissionDto(
                    id = "per_1",
                    sessionId = sessionId,
                    action = "shell",
                    resources = listOf("systemctl --user status jarvis-voice.service"),
                ),
            ),
        )
    }

    override suspend fun replyOpenCodePermission(
        serverUrl: String,
        token: String,
        sessionId: String,
        requestId: String,
        body: OcPermissionReplyBody,
    ): OcPermissionReplyResponseDto {
        ocError?.let { throw it }
        lastOcPermissionReply = Triple(sessionId, requestId, body)
        return OcPermissionReplyResponseDto(ok = true, decision = body.decision)
    }

    override suspend fun subscribeOpenCodeSession(
        serverUrl: String,
        token: String,
        sessionId: String,
    ): OcSubscriptionResponseDto {
        ocError?.let { throw it }
        lastOcSubscribe = sessionId
        return OcSubscriptionResponseDto(sessionId = sessionId, subscribed = true)
    }

    override suspend fun unsubscribeOpenCodeSession(
        serverUrl: String,
        token: String,
        sessionId: String,
    ): OcSubscriptionResponseDto {
        ocError?.let { throw it }
        lastOcUnsubscribe = sessionId
        return OcSubscriptionResponseDto(sessionId = sessionId, subscribed = false)
    }

    override suspend fun fetchJarvisStatus(
        serverUrl: String,
        token: String,
    ): JarvisStatusResponseDto {
        jarvisError?.let { throw it }
        lastJarvisUrl = serverUrl
        lastJarvisToken = token
        return JarvisStatusResponseDto(
            service = JarvisServiceInfoDto(unit = "jarvis-voice", state = "active", active = true),
            available = true,
            jarvis = JarvisStatusPayloadDto(
                alarm = JarvisAlarmDto(enabled = true, time = "05:50", lastFiredDate = "2026-12-25"),
                reminders = JarvisRemindersDto(
                    count = 1,
                    items = listOf(
                        JarvisReminderDto(id = "r1", kind = "reminder", due = 1_800_000_000.0, text = "Бэкап"),
                    ),
                ),
                settings = JarvisSettingsDto(opencodeEnabled = true),
            ),
        )
    }

    override suspend fun fetchJarvisAudit(
        serverUrl: String,
        token: String,
        limit: Int,
        kind: String,
    ): JarvisAuditResponseDto {
        jarvisError?.let { throw it }
        lastJarvisAudit = limit to kind
        return JarvisAuditResponseDto(
            items = listOf(JsonObject(mapOf("action" to JsonPrimitive("будильник выключен")))),
        )
    }

    override suspend fun createJarvisReminder(
        serverUrl: String,
        token: String,
        body: JarvisReminderCreateBody,
    ): JarvisReminderCreateResponseDto {
        jarvisError?.let { throw it }
        lastJarvisCreate = body
        return JarvisReminderCreateResponseDto(
            item = JarvisReminderDto(id = "r-new", kind = body.kind, due = body.due, text = body.text.orEmpty()),
            created = true,
        )
    }

    override suspend fun updateJarvisReminder(
        serverUrl: String,
        token: String,
        reminderId: String,
        body: JarvisReminderUpdateBody,
    ): JarvisReminderResponseDto {
        jarvisError?.let { throw it }
        lastJarvisUpdate = reminderId to body
        return JarvisReminderResponseDto(
            item = JarvisReminderDto(
                id = reminderId,
                kind = body.kind ?: "reminder",
                due = body.due ?: 0.0,
                text = body.text.orEmpty(),
            ),
        )
    }

    override suspend fun deleteJarvisReminder(
        serverUrl: String,
        token: String,
        reminderId: String,
    ): JarvisReminderDeleteResponseDto {
        jarvisError?.let { throw it }
        lastJarvisDelete = reminderId
        return JarvisReminderDeleteResponseDto(id = reminderId, deleted = true)
    }

    override suspend fun setJarvisAlarm(
        serverUrl: String,
        token: String,
        body: JarvisToggleBody,
    ): JarvisAlarmResponseDto {
        jarvisError?.let { throw it }
        lastJarvisAlarm = body
        return JarvisAlarmResponseDto(alarm = JarvisAlarmDto(enabled = body.enabled, time = "05:50"))
    }

    override suspend fun testJarvisAlarm(
        serverUrl: String,
        token: String,
    ): JarvisAlarmTestResponseDto {
        jarvisError?.let { throw it }
        return JarvisAlarmTestResponseDto(scheduled = true)
    }

    override suspend fun setJarvisOpenCode(
        serverUrl: String,
        token: String,
        body: JarvisToggleBody,
    ): JarvisSettingsResponseDto {
        jarvisError?.let { throw it }
        lastJarvisOpenCode = body
        return JarvisSettingsResponseDto(JarvisSettingsDto(opencodeEnabled = body.enabled))
    }

    override suspend fun runJarvisCommand(
        serverUrl: String,
        token: String,
        body: JarvisCommandBody,
    ): JarvisCommandResponseDto {
        jarvisError?.let { throw it }
        lastJarvisCommand = body
        return JarvisCommandResponseDto(
            handled = true,
            answer = "Сейчас 01:07",
            person = "Катя",
            text = body.text,
        )
    }

    override suspend fun sendJarvisVoice(
        serverUrl: String,
        token: String,
        audio: ByteArray,
        synthesize: Boolean,
    ): JarvisVoiceResponseDto {
        jarvisError?.let { throw it }
        lastJarvisVoiceUrl = serverUrl
        lastJarvisVoiceToken = token
        lastJarvisVoiceAudio = audio
        lastJarvisVoiceSynthesize = synthesize
        return JarvisVoiceResponseDto(
            ok = true,
            user = "kate",
            person = "Катя",
            text = "который час",
            handled = true,
            answer = "Сейчас 01:07",
            audio = if (synthesize) JarvisVoiceAudioDto(base64 = "UklGRg==") else null,
        )
    }

    override suspend fun fetchLeads(serverUrl: String, token: String, query: LeadQuery): LeadListDto {
        leadsError?.let { throw it }
        lastUrl = serverUrl
        lastToken = token
        lastLeadsQuery = query
        return sampleLeadList()
    }

    override suspend fun fetchLeadsBoard(
        serverUrl: String,
        token: String,
        query: LeadBoardQuery,
    ): LeadBoardDto {
        leadsError?.let { throw it }
        lastUrl = serverUrl
        lastToken = token
        lastLeadsBoardQuery = query
        return sampleLeadBoard()
    }

    override suspend fun fetchLead(serverUrl: String, token: String, leadId: String): LeadDetailDto {
        leadsError?.let { throw it }
        lastLeadId = leadId
        return sampleLeadDetail(lead = sampleLead(id = leadId))
    }

    override suspend fun updateLead(
        serverUrl: String,
        token: String,
        leadId: String,
        body: JsonObject,
    ): LeadDetailDto {
        leadsError?.let { throw it }
        lastLeadUpdate = leadId to body
        return sampleLeadDetail(lead = sampleLead(id = leadId))
    }

    override suspend fun addLeadNote(
        serverUrl: String,
        token: String,
        leadId: String,
        body: LeadNoteCreateBody,
    ): LeadDetailDto {
        leadsError?.let { throw it }
        lastLeadNoteCreate = leadId to body
        return sampleLeadDetail(
            lead = sampleLead(id = leadId, notesCount = 1),
            note = sampleLeadNote(leadId = leadId, text = body.text),
        )
    }

    override suspend fun updateLeadNote(
        serverUrl: String,
        token: String,
        leadId: String,
        noteId: String,
        body: LeadNoteUpdateBody,
    ): LeadDetailDto {
        leadsError?.let { throw it }
        lastLeadNoteUpdate = Triple(leadId, noteId, body)
        return sampleLeadDetail(
            lead = sampleLead(id = leadId),
            note = sampleLeadNote(id = noteId, leadId = leadId, text = body.text, revision = body.revision + 1),
        )
    }

    override suspend fun deleteLeadNote(
        serverUrl: String,
        token: String,
        leadId: String,
        noteId: String,
        revision: Long,
    ): LeadDetailDto {
        leadsError?.let { throw it }
        lastLeadNoteDelete = Triple(leadId, noteId, revision)
        return sampleLeadDetail(lead = sampleLead(id = leadId), notes = emptyList(), deletedNoteId = noteId)
    }

    override suspend fun deleteLead(serverUrl: String, token: String, leadId: String): LeadDeleteDto {
        leadsError?.let { throw it }
        lastLeadDeleteId = leadId
        return LeadDeleteDto(deleted = true, id = leadId)
    }

    override suspend fun syncLeadTelegram(serverUrl: String, token: String, leadId: String): LeadDetailDto {
        leadsError?.let { throw it }
        lastLeadSyncId = leadId
        return sampleLeadDetail(lead = sampleLead(id = leadId))
    }
}

internal fun sampleYtBoard(
    id: String = "216-14",
    name: String = "WhisperRig",
): YtBoardDto = YtBoardDto(
    id = id,
    name = name,
    projects = listOf(YtProjectDto(id = "0-11", shortName = "WR", name = "WhisperRig")),
    columns = listOf(
        YtColumnDto(id = "217-1", name = "Бэклог", ordinal = 0),
        YtColumnDto(id = "217-3", name = "Разработка", ordinal = 2),
        YtColumnDto(id = "217-2", name = "Выполнено", ordinal = 8, isResolved = true),
    ),
)

internal fun sampleYtIssue(
    id: String = "3-1",
    idReadable: String = "WR-1",
    summary: String = "Каркас",
    state: String = "Разработка",
): YtIssueDto = YtIssueDto(
    id = id,
    idReadable = idReadable,
    summary = summary,
    state = state,
    assignee = YtUserDto(id = "2-1", login = "Kate", fullName = "Kate"),
    project = YtProjectDto(id = "0-11", shortName = "WR", name = "WhisperRig"),
    description = "Описание задачи",
    comments = listOf(
        YtCommentDto(
            id = "4-1",
            text = "Первый",
            created = 100,
            author = YtUserDto(id = "2-1", login = "Kate", fullName = "Kate"),
        ),
    ),
)

internal fun sampleAgentsOverview(): AgentsOverviewDto = AgentsOverviewDto(
    generatedAt = "2026-12-27T18:00:00+07:00",
    environments = listOf(
        AgentEnvironmentDto(
            id = "kate",
            title = "Kate",
            port = 49374,
            agentCount = 2,
            skillCount = 2,
            roleAgents = mapOf("developer" to "kate-developer"),
        ),
    ),
    agents = listOf(
        AgentSummaryDto(
            environment = "kate",
            name = "kate-developer",
            description = "Агент-разработчик",
            role = "developer",
            skills = listOf("developer-flow"),
            access = "read-only",
        ),
        AgentSummaryDto(environment = "kate", name = "designer", description = "Дизайнер", hidden = true),
    ),
    skills = listOf(
        AgentSkillSummaryDto(
            environment = "kate",
            name = "developer-flow",
            description = "Порядок разработки",
            category = "flow",
            agents = listOf("kate-developer"),
            usageCount = 2,
            lastUsedAt = 1_798_371_000_000,
        ),
        AgentSkillSummaryDto(
            environment = "kate",
            name = "design",
            description = "Дизайн",
            category = "design",
        ),
    ),
    roles = listOf(
        AgentRoleDto(
            key = "developer",
            label = "Агент-разработчик",
            agents = listOf("kate-developer"),
            envAgents = mapOf("kate" to "kate-developer"),
            triggerStatus = "В очередь на разработку",
            successStatus = "Код-ревью",
        ),
    ),
    activeJobs = listOf(AgentJobDto(issue = "WR-3", role = "developer", agent = "kate-developer")),
    lastJob = AgentJobDto(issue = "WR-2", role = "developer", agent = "kate-developer", outcome = "success"),
    recentRuns = listOf(
        AgentRecentRunDto(
            name = "20261227-180000-WR-2-developer.log",
            issue = "WR-2",
            role = "developer",
            modifiedAt = "2026-12-27T18:00:00+07:00",
            outcome = "success",
            agent = "kate-developer",
        ),
    ),
    usage = AgentUsageDto(runsScanned = 20),
)

class SectionsRepositoryTest {
    private val api = FakeWhisperRigApi()
    private val auth = RepoFakeAuth()

    @Test
    fun `server repository passes url token and action payload`() = runTest {
        val repository = DefaultServerRepository(api, auth)
        val catalog = repository.fetchCatalog()
        assertEquals("youtrack-dispatcher", catalog.units.single().unit)
        assertEquals("https://example.test", api.lastUrl)
        assertEquals("tok-1", api.lastToken)

        val logs = repository.fetchLogs("jarvis-voice", 300)
        assertEquals("jarvis-voice", api.lastLogs?.first)
        assertEquals(300, api.lastLogs?.second)
        assertEquals(listOf("line-1"), logs.lines)

        val audit = repository.fetchAudit(20)
        assertEquals(20, api.lastAuditLimit)
        assertEquals("service.start", audit.single().action)

        val confirmation = repository.requestAction("service.restart", unit = "jarvis-voice")
        assertEquals(Triple("service.restart", "jarvis-voice", null), api.lastAction)
        assertEquals("conf-1", confirmation.confirmationId)

        val confirmationReboot = repository.requestAction("server.reboot")
        assertTrue(confirmationReboot.requiresWord)

        val result = repository.confirmAction("conf-1")
        assertEquals("conf-1" to null, api.lastConfirm)
        assertEquals("ok", result.status)
    }

    @Test
    fun `server repository maps 401 and missing token to unauthorized`() = runTest {
        api.catalogError = ApiException(401, "unauthorized", "Токен отозван")
        val repository = DefaultServerRepository(api, auth)
        val error = runCatching { repository.fetchCatalog() }.exceptionOrNull()
        assertTrue(error is UnauthorizedException)
        assertEquals("Токен отозван", error?.message)

        auth.token = null
        val missing = runCatching { repository.fetchAudit() }.exceptionOrNull()
        assertTrue(missing is UnauthorizedException)

        api.catalogError = ApiException(500, "server_error", "Сбой сервера")
        auth.token = "tok-2"
        val serverError = runCatching { repository.fetchCatalog() }.exceptionOrNull()
        assertTrue(serverError is ApiException)
        assertEquals(500, (serverError as ApiException).status)
    }

    @Test
    fun `docker repository passes container and line params`() = runTest {
        val repository = DefaultDockerRepository(api, auth)
        val containers = repository.fetchContainers()
        assertEquals("youtrack", containers.containers.single().name)

        val logs = repository.fetchLogs("youtrack", 100)
        assertEquals("youtrack" to 100, api.lastDockerLogs)
        assertEquals(listOf("docker-line"), logs.lines)

        repository.requestAction("docker.stop", unit = null, container = "youtrack")
        assertEquals(Triple("docker.stop", null, "youtrack"), api.lastAction)

        repository.confirmAction("conf-1")
        assertEquals("conf-1" to null, api.lastConfirm)
    }

    @Test
    fun `dispatcher repository fetches status logs and log lines`() = runTest {
        val repository = DefaultDispatcherRepository(api, auth)
        val status = repository.fetchStatus()
        assertEquals("youtrack-dispatcher", status.service.unit)
        assertEquals("WR-3", status.activeJobs.single().issue)

        val logs = repository.fetchLogs(limit = 25)
        assertEquals("run-WR-3-developer.log", logs.single().name)
        assertEquals(25, api.lastDispatcherLogsLimit)

        val log = repository.fetchLog("run-WR-3-developer.log", 50)
        assertEquals(Triple("run-WR-3-developer.log", 50, "tok-1"), api.lastDispatcherLog)
        assertEquals(listOf("job-line"), log.lines)

        repository.requestAction("service.restart", unit = "youtrack-dispatcher")
        assertEquals(Triple("service.restart", "youtrack-dispatcher", null), api.lastAction)
        repository.confirmAction("conf-1")
        assertEquals("conf-1" to null, api.lastConfirm)
    }

    @Test
    fun `settings repository lists devices revokes and updates notification settings`() = runTest {
        val repository = DefaultSettingsRepository(api, auth)
        val devices = repository.fetchDevices()
        assertEquals("https://example.test", api.lastDevicesUrl)
        assertEquals(2, devices.size)
        assertTrue(devices.first().current)

        repository.revokeDevice(2)
        assertEquals(2L, api.lastRevokeId)

        val settings = repository.fetchNotificationSettings()
        assertEquals(true, settings.categories["backup"])

        val body = NotificationSettingsUpdateBody(
            scope = "device",
            categories = mapOf("backup" to false),
        )
        val updated = repository.updateNotificationSettings(body)
        assertEquals(body, api.lastSettingsBody)
        assertEquals(false, updated.categories["backup"])
        assertNull(api.lastSettingsBody?.quietHours)
    }

    @Test
    fun `youtrack repository passes board issue ids and update body`() = runTest {
        val repository = DefaultYouTrackRepository(api, auth)
        assertEquals("WhisperRig", repository.fetchBoards().single().name)

        val board = repository.fetchBoardIssues("216-14")
        assertEquals("216-14", api.lastYtBoardId)
        assertEquals("WR-1", board.issues.single().idReadable)

        val issue = repository.fetchIssue("WR-1")
        assertEquals("WR-1", api.lastYtIssueId)
        assertEquals("WR-1", issue.idReadable)

        val update = YtIssueUpdate(state = "Выполнено", assigneeSpecified = true, assigneeId = null)
        repository.updateIssue("WR-1", update)
        assertEquals("WR-1", api.lastYtUpdate?.first)
        assertEquals("Выполнено", api.lastYtUpdate?.second?.get("state")?.toString()?.trim('"'))
        assertTrue(api.lastYtUpdate?.second?.containsKey("assignee_id") == true)
        assertFalse(api.lastYtUpdate?.second?.containsKey("summary") == true)

        val comment = repository.addComment("WR-1", "Текст")
        assertEquals("WR-1" to YtCommentBody("Текст"), api.lastYtComment)
        assertEquals("4-9", comment.id)

        val created = repository.createIssue(
            projectId = "0-11",
            summary = "Новая",
            description = "Описание",
            state = "Бэклог",
            assigneeId = "2-1",
        )
        assertEquals("WR-99", created.idReadable)
        assertEquals("0-11", api.lastYtCreate?.projectId)
        assertEquals("Новая", api.lastYtCreate?.summary)

        assertEquals("WR-1", repository.fetchMyIssues().single().idReadable)
        assertEquals("WR-1", repository.searchIssues("WR-1").single().idReadable)
        assertEquals("WR-1", api.lastYtSearchQuery)
        assertEquals("Kate", repository.fetchUsers().single().displayName())
        assertEquals("Kate", repository.fetchMe().displayName())
    }

    @Test
    fun `jarvis repository passes status audit reminders alarm command and voice`() = runTest {
        val repository = DefaultJarvisRepository(api, auth)
        val status = repository.fetchStatus()
        assertEquals("https://example.test", api.lastJarvisUrl)
        assertEquals("tok-1", api.lastJarvisToken)
        assertEquals("05:50", status.jarvis?.alarm?.time)
        assertEquals("r1", status.jarvis?.reminders?.items?.single()?.id)

        val audit = repository.fetchAudit(limit = 20, kind = "action")
        assertEquals(20 to "action", api.lastJarvisAudit)
        assertEquals("будильник выключен", audit.single()["action"]?.toString()?.trim('"'))

        val created = repository.createReminder(kind = "timer", due = 1_800_000_000.0, text = "Чай")
        assertEquals("r-new", created?.id)
        assertEquals("timer", api.lastJarvisCreate?.kind)
        assertEquals(1_800_000_000.0, api.lastJarvisCreate?.due)

        val updated = repository.updateReminder("r1", "reminder", 1_800_000_100.0, "Проверить")
        assertEquals("r1" to JarvisReminderUpdateBody("reminder", 1_800_000_100.0, "Проверить"), api.lastJarvisUpdate)
        assertEquals("Проверить", updated?.text)

        assertEquals(true, repository.deleteReminder("r1"))
        assertEquals("r1", api.lastJarvisDelete)

        assertEquals(false, repository.setAlarm(false)?.enabled)
        assertEquals(JarvisToggleBody(false), api.lastJarvisAlarm)
        assertEquals(true, repository.testAlarm().scheduled)
        assertEquals(true, repository.setOpenCode(true).opencodeEnabled)
        assertEquals(JarvisToggleBody(true), api.lastJarvisOpenCode)

        val command = repository.runCommand("который час")
        assertEquals(JarvisCommandBody("который час"), api.lastJarvisCommand)
        assertEquals("Сейчас 01:07", command.answer)

        val voice = repository.sendVoice(byteArrayOf(1, 2, 3), synthesize = true)
        assertEquals("https://example.test", api.lastJarvisVoiceUrl)
        assertEquals("tok-1", api.lastJarvisVoiceToken)
        assertArrayEquals(byteArrayOf(1, 2, 3), api.lastJarvisVoiceAudio)
        assertEquals(true, api.lastJarvisVoiceSynthesize)
        assertEquals("который час", voice.text)
    }

    @Test
    fun `jarvis repository maps 401 and missing token to unauthorized`() = runTest {
        api.jarvisError = ApiException(401, "unauthorized", "Токен отозван")
        val repository = DefaultJarvisRepository(api, auth)
        val error = runCatching { repository.fetchStatus() }.exceptionOrNull()
        assertTrue(error is UnauthorizedException)

        auth.token = null
        api.jarvisError = null
        val missing = runCatching { repository.fetchAudit() }.exceptionOrNull()
        assertTrue(missing is UnauthorizedException)
    }

    @Test
    fun `agents repository fetches overview details and files`() = runTest {
        val repository = DefaultAgentsRepository(api, auth)
        val overview = repository.fetchOverview()
        assertEquals("kate", overview.environments.single().id)
        assertEquals("https://example.test", api.lastUrl)
        assertEquals("tok-1", api.lastToken)

        val agent = repository.fetchAgent("kate", "kate-developer")
        assertEquals("kate" to "kate-developer", api.lastAgentDetail)
        assertEquals("Промпт разработчика", agent.agent.prompt)

        val skill = repository.fetchSkill("kate", "developer-flow")
        assertEquals("kate" to "developer-flow", api.lastSkillDetail)
        assertEquals("# Разработка", skill.skill.content.lines().first())

        val file = repository.fetchSkillFile("kate", "developer-flow", "tdd.md")
        assertEquals(Triple("kate", "developer-flow", "tdd.md"), api.lastSkillFile)
        assertEquals("# TDD", file.file.content)

        api.agentsError = ApiException(401, "unauthorized", "Сессия истекла")
        val error = runCatching { repository.fetchOverview() }.exceptionOrNull()
        assertTrue(error is UnauthorizedException)
    }
}
