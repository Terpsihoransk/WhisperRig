package ru.whisperrig.data

import io.ktor.client.HttpClient
import io.ktor.client.plugins.timeout
import io.ktor.client.request.delete
import io.ktor.client.request.forms.MultiPartFormDataContent
import io.ktor.client.request.forms.formData
import io.ktor.client.request.get
import io.ktor.client.request.header
import io.ktor.client.request.parameter
import io.ktor.client.request.patch
import io.ktor.client.request.post
import io.ktor.client.request.put
import io.ktor.client.request.setBody
import io.ktor.client.statement.HttpResponse
import io.ktor.client.statement.bodyAsText
import io.ktor.client.statement.readRawBytes
import io.ktor.http.ContentType
import io.ktor.http.Headers
import io.ktor.http.HttpHeaders
import io.ktor.http.isSuccess
import io.ktor.http.contentType
import kotlinx.coroutines.CancellationException
import kotlinx.serialization.DeserializationStrategy
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonObject

interface WhisperRigApi {
    suspend fun fetchServerCatalog(serverUrl: String, token: String): ServerCatalogDto
    suspend fun requestAction(
        serverUrl: String,
        token: String,
        action: String,
        unit: String?,
        container: String?,
    ): ConfirmationDto

    suspend fun confirmAction(
        serverUrl: String,
        token: String,
        confirmationId: String,
        word: String?,
    ): ActionResultDto

    suspend fun fetchServerLogs(serverUrl: String, token: String, unit: String, lines: Int): ServerLogsDto
    suspend fun fetchAudit(serverUrl: String, token: String, limit: Int): AuditResponseDto
    suspend fun fetchDockerContainers(serverUrl: String, token: String): DockerContainersResponseDto
    suspend fun fetchDockerLogs(serverUrl: String, token: String, container: String, lines: Int): DockerLogsDto
    suspend fun fetchDispatcherStatus(serverUrl: String, token: String): DispatcherStatusDto
    suspend fun fetchAgentsOverview(serverUrl: String, token: String): AgentsOverviewDto
    suspend fun fetchAgentDetail(
        serverUrl: String,
        token: String,
        environment: String,
        name: String,
    ): AgentDetailResponseDto

    suspend fun fetchSkillDetail(
        serverUrl: String,
        token: String,
        environment: String,
        name: String,
    ): AgentSkillDetailResponseDto

    suspend fun fetchSkillFile(
        serverUrl: String,
        token: String,
        environment: String,
        name: String,
        path: String,
    ): AgentSkillFileResponseDto
    suspend fun fetchDispatcherLogs(serverUrl: String, token: String, limit: Int): DispatcherLogsResponseDto
    suspend fun fetchDispatcherLog(
        serverUrl: String,
        token: String,
        name: String,
        lines: Int,
    ): DispatcherLogResponseDto

    suspend fun fetchDevices(serverUrl: String, token: String): DevicesResponseDto
    suspend fun revokeDevice(serverUrl: String, token: String, deviceId: Long)
    suspend fun fetchNotificationSettings(serverUrl: String, token: String): NotificationSettingsDto
    suspend fun updateNotificationSettings(
        serverUrl: String,
        token: String,
        body: NotificationSettingsUpdateBody,
    ): NotificationSettingsDto

    suspend fun ackCall(
        serverUrl: String,
        token: String,
        callId: Long,
        action: String,
    ): CallAckResponseDto

    suspend fun fetchCallAudio(serverUrl: String, token: String, callId: Long): ByteArray

    suspend fun fetchYouTrackBoards(serverUrl: String, token: String): YtBoardsResponseDto
    suspend fun fetchYouTrackBoardIssues(
        serverUrl: String,
        token: String,
        boardId: String,
    ): YtBoardIssuesResponseDto

    suspend fun fetchYouTrackIssue(serverUrl: String, token: String, issueId: String): YtIssueResponseDto
    suspend fun updateYouTrackIssue(
        serverUrl: String,
        token: String,
        issueId: String,
        body: JsonObject,
    ): YtIssueResponseDto

    suspend fun addYouTrackComment(
        serverUrl: String,
        token: String,
        issueId: String,
        body: YtCommentBody,
    ): YtCommentResponseDto

    suspend fun createYouTrackIssue(
        serverUrl: String,
        token: String,
        body: YtIssueCreateBody,
    ): YtIssueResponseDto

    suspend fun fetchYouTrackMyIssues(serverUrl: String, token: String): YtIssuesResponseDto
    suspend fun searchYouTrackIssues(
        serverUrl: String,
        token: String,
        query: String,
    ): YtIssuesResponseDto

    suspend fun fetchYouTrackUsers(serverUrl: String, token: String): YtUsersResponseDto
    suspend fun fetchYouTrackMe(serverUrl: String, token: String): YtMeResponseDto

    suspend fun fetchOpenCodeProjects(serverUrl: String, token: String): OcProjectsResponseDto
    suspend fun fetchOpenCodeSessions(
        serverUrl: String,
        token: String,
        projectId: String,
    ): OcSessionsResponseDto

    suspend fun createOpenCodeSession(
        serverUrl: String,
        token: String,
        body: OcSessionCreateBody,
    ): OcSessionResponseDto

    suspend fun fetchOpenCodeMessages(
        serverUrl: String,
        token: String,
        sessionId: String,
    ): OcMessagesResponseDto

    suspend fun sendOpenCodePrompt(
        serverUrl: String,
        token: String,
        sessionId: String,
        body: OcPromptBody,
    ): OcPromptResponseDto

    suspend fun interruptOpenCodeSession(
        serverUrl: String,
        token: String,
        sessionId: String,
    ): OcInterruptResponseDto

    suspend fun updateOpenCodeSession(
        serverUrl: String,
        token: String,
        sessionId: String,
        body: OcSessionSettingsBody,
    ): OcSettingsResponseDto

    suspend fun fetchOpenCodeAgents(serverUrl: String, token: String): OcAgentsResponseDto
    suspend fun fetchOpenCodeModels(serverUrl: String, token: String): OcModelsResponseDto
    suspend fun fetchOpenCodePermissions(
        serverUrl: String,
        token: String,
        sessionId: String,
    ): OcPermissionsResponseDto

    suspend fun replyOpenCodePermission(
        serverUrl: String,
        token: String,
        sessionId: String,
        requestId: String,
        body: OcPermissionReplyBody,
    ): OcPermissionReplyResponseDto

    suspend fun subscribeOpenCodeSession(
        serverUrl: String,
        token: String,
        sessionId: String,
    ): OcSubscriptionResponseDto

    suspend fun unsubscribeOpenCodeSession(
        serverUrl: String,
        token: String,
        sessionId: String,
    ): OcSubscriptionResponseDto

    suspend fun fetchJarvisStatus(serverUrl: String, token: String): JarvisStatusResponseDto
    suspend fun fetchJarvisAudit(serverUrl: String, token: String, limit: Int, kind: String): JarvisAuditResponseDto
    suspend fun createJarvisReminder(
        serverUrl: String,
        token: String,
        body: JarvisReminderCreateBody,
    ): JarvisReminderCreateResponseDto

    suspend fun updateJarvisReminder(
        serverUrl: String,
        token: String,
        reminderId: String,
        body: JarvisReminderUpdateBody,
    ): JarvisReminderResponseDto

    suspend fun deleteJarvisReminder(
        serverUrl: String,
        token: String,
        reminderId: String,
    ): JarvisReminderDeleteResponseDto

    suspend fun setJarvisAlarm(
        serverUrl: String,
        token: String,
        body: JarvisToggleBody,
    ): JarvisAlarmResponseDto

    suspend fun testJarvisAlarm(serverUrl: String, token: String): JarvisAlarmTestResponseDto
    suspend fun setJarvisOpenCode(
        serverUrl: String,
        token: String,
        body: JarvisToggleBody,
    ): JarvisSettingsResponseDto

    suspend fun runJarvisCommand(
        serverUrl: String,
        token: String,
        body: JarvisCommandBody,
    ): JarvisCommandResponseDto

    suspend fun sendJarvisVoice(
        serverUrl: String,
        token: String,
        audio: ByteArray,
        synthesize: Boolean,
    ): JarvisVoiceResponseDto

    suspend fun fetchLeads(serverUrl: String, token: String, query: LeadQuery): LeadListDto
    suspend fun fetchLeadsBoard(serverUrl: String, token: String, query: LeadBoardQuery): LeadBoardDto
    suspend fun fetchLead(serverUrl: String, token: String, leadId: String): LeadDetailDto
    suspend fun updateLead(serverUrl: String, token: String, leadId: String, body: JsonObject): LeadDetailDto
    suspend fun addLeadNote(serverUrl: String, token: String, leadId: String, body: LeadNoteCreateBody): LeadDetailDto
    suspend fun updateLeadNote(
        serverUrl: String,
        token: String,
        leadId: String,
        noteId: String,
        body: LeadNoteUpdateBody,
    ): LeadDetailDto

    suspend fun deleteLeadNote(
        serverUrl: String,
        token: String,
        leadId: String,
        noteId: String,
        revision: Long,
    ): LeadDetailDto

    suspend fun deleteLead(serverUrl: String, token: String, leadId: String): LeadDeleteDto
    suspend fun syncLeadTelegram(serverUrl: String, token: String, leadId: String): LeadDetailDto
}

class KtorWhisperRigApi(
    private val client: HttpClient,
    private val json: Json = WhisperRigJson,
) : WhisperRigApi {
    override suspend fun fetchServerCatalog(serverUrl: String, token: String): ServerCatalogDto =
        get(serverUrl, token, "/api/v1/server/actions", ServerCatalogDto.serializer())

    override suspend fun requestAction(
        serverUrl: String,
        token: String,
        action: String,
        unit: String?,
        container: String?,
    ): ConfirmationDto = postJson(
        serverUrl,
        token,
        "/api/v1/server/actions/request",
        ActionRequestBody(action = action, unit = unit, container = container),
        ActionRequestBody.serializer(),
        ConfirmationDto.serializer(),
    )

    override suspend fun confirmAction(
        serverUrl: String,
        token: String,
        confirmationId: String,
        word: String?,
    ): ActionResultDto = postJson(
        serverUrl,
        token,
        "/api/v1/server/actions/confirm",
        ActionConfirmBody(confirmationId = confirmationId, word = word),
        ActionConfirmBody.serializer(),
        ActionResultDto.serializer(),
    )

    override suspend fun fetchServerLogs(
        serverUrl: String,
        token: String,
        unit: String,
        lines: Int,
    ): ServerLogsDto = get(
        serverUrl,
        token,
        "/api/v1/server/logs",
        ServerLogsDto.serializer(),
        params = mapOf("unit" to unit, "lines" to lines),
    )

    override suspend fun fetchAudit(serverUrl: String, token: String, limit: Int): AuditResponseDto = get(
        serverUrl,
        token,
        "/api/v1/server/audit",
        AuditResponseDto.serializer(),
        params = mapOf("limit" to limit),
    )

    override suspend fun fetchDockerContainers(serverUrl: String, token: String): DockerContainersResponseDto =
        get(serverUrl, token, "/api/v1/docker/containers", DockerContainersResponseDto.serializer())

    override suspend fun fetchDockerLogs(
        serverUrl: String,
        token: String,
        container: String,
        lines: Int,
    ): DockerLogsDto = get(
        serverUrl,
        token,
        "/api/v1/docker/logs",
        DockerLogsDto.serializer(),
        params = mapOf("container" to container, "lines" to lines),
    )

    override suspend fun fetchDispatcherStatus(serverUrl: String, token: String): DispatcherStatusDto =
        get(serverUrl, token, "/api/v1/dispatcher/status", DispatcherStatusDto.serializer())

    override suspend fun fetchAgentsOverview(serverUrl: String, token: String): AgentsOverviewDto =
        get(serverUrl, token, "/api/v1/agents/overview", AgentsOverviewDto.serializer())

    override suspend fun fetchAgentDetail(
        serverUrl: String,
        token: String,
        environment: String,
        name: String,
    ): AgentDetailResponseDto = get(
        serverUrl,
        token,
        "/api/v1/agents/${encodeSegment(environment)}/agents/${encodeSegment(name)}",
        AgentDetailResponseDto.serializer(),
    )

    override suspend fun fetchSkillDetail(
        serverUrl: String,
        token: String,
        environment: String,
        name: String,
    ): AgentSkillDetailResponseDto = get(
        serverUrl,
        token,
        "/api/v1/agents/${encodeSegment(environment)}/skills/${encodeSegment(name)}",
        AgentSkillDetailResponseDto.serializer(),
    )

    override suspend fun fetchSkillFile(
        serverUrl: String,
        token: String,
        environment: String,
        name: String,
        path: String,
    ): AgentSkillFileResponseDto = get(
        serverUrl,
        token,
        "/api/v1/agents/${encodeSegment(environment)}/skills/${encodeSegment(name)}/file",
        AgentSkillFileResponseDto.serializer(),
        params = mapOf("path" to path),
    )

    override suspend fun fetchDispatcherLogs(
        serverUrl: String,
        token: String,
        limit: Int,
    ): DispatcherLogsResponseDto = get(
        serverUrl,
        token,
        "/api/v1/dispatcher/logs",
        DispatcherLogsResponseDto.serializer(),
        params = mapOf("limit" to limit),
    )

    override suspend fun fetchDispatcherLog(
        serverUrl: String,
        token: String,
        name: String,
        lines: Int,
    ): DispatcherLogResponseDto = get(
        serverUrl,
        token,
        "/api/v1/dispatcher/log",
        DispatcherLogResponseDto.serializer(),
        params = mapOf("name" to name, "lines" to lines),
    )

    override suspend fun fetchDevices(serverUrl: String, token: String): DevicesResponseDto =
        get(serverUrl, token, "/api/v1/devices", DevicesResponseDto.serializer())

    override suspend fun revokeDevice(serverUrl: String, token: String, deviceId: Long) {
        val response = networkCall {
            client.delete("${serverUrl.trimEnd('/')}/api/v1/devices/$deviceId") {
                header(HttpHeaders.Authorization, "Bearer $token")
            }
        }
        checkStatus(response)
    }

    override suspend fun fetchNotificationSettings(
        serverUrl: String,
        token: String,
    ): NotificationSettingsDto = get(
        serverUrl,
        token,
        "/api/v1/settings/notifications",
        NotificationSettingsDto.serializer(),
    )

    override suspend fun updateNotificationSettings(
        serverUrl: String,
        token: String,
        body: NotificationSettingsUpdateBody,
    ): NotificationSettingsDto = putJson(
        serverUrl,
        token,
        "/api/v1/settings/notifications",
        body,
        NotificationSettingsUpdateBody.serializer(),
        NotificationSettingsDto.serializer(),
    )

    override suspend fun fetchYouTrackBoards(serverUrl: String, token: String): YtBoardsResponseDto =
        get(serverUrl, token, "/api/v1/youtrack/boards", YtBoardsResponseDto.serializer())

    override suspend fun fetchYouTrackBoardIssues(
        serverUrl: String,
        token: String,
        boardId: String,
    ): YtBoardIssuesResponseDto = get(
        serverUrl,
        token,
        "/api/v1/youtrack/boards/${encodeSegment(boardId)}/issues",
        YtBoardIssuesResponseDto.serializer(),
    )

    override suspend fun fetchYouTrackIssue(
        serverUrl: String,
        token: String,
        issueId: String,
    ): YtIssueResponseDto = get(
        serverUrl,
        token,
        "/api/v1/youtrack/issues/${encodeSegment(issueId)}",
        YtIssueResponseDto.serializer(),
    )

    override suspend fun updateYouTrackIssue(
        serverUrl: String,
        token: String,
        issueId: String,
        body: JsonObject,
    ): YtIssueResponseDto = patchJson(
        serverUrl,
        token,
        "/api/v1/youtrack/issues/${encodeSegment(issueId)}",
        body,
        JsonObject.serializer(),
        YtIssueResponseDto.serializer(),
    )

    override suspend fun addYouTrackComment(
        serverUrl: String,
        token: String,
        issueId: String,
        body: YtCommentBody,
    ): YtCommentResponseDto = postJson(
        serverUrl,
        token,
        "/api/v1/youtrack/issues/${encodeSegment(issueId)}/comments",
        body,
        YtCommentBody.serializer(),
        YtCommentResponseDto.serializer(),
    )

    override suspend fun createYouTrackIssue(
        serverUrl: String,
        token: String,
        body: YtIssueCreateBody,
    ): YtIssueResponseDto = postJson(
        serverUrl,
        token,
        "/api/v1/youtrack/issues",
        body,
        YtIssueCreateBody.serializer(),
        YtIssueResponseDto.serializer(),
    )

    override suspend fun fetchYouTrackMyIssues(serverUrl: String, token: String): YtIssuesResponseDto =
        get(serverUrl, token, "/api/v1/youtrack/my", YtIssuesResponseDto.serializer())

    override suspend fun searchYouTrackIssues(
        serverUrl: String,
        token: String,
        query: String,
    ): YtIssuesResponseDto = get(
        serverUrl,
        token,
        "/api/v1/youtrack/search",
        YtIssuesResponseDto.serializer(),
        params = mapOf("q" to query),
    )

    override suspend fun fetchYouTrackUsers(serverUrl: String, token: String): YtUsersResponseDto =
        get(serverUrl, token, "/api/v1/youtrack/users", YtUsersResponseDto.serializer())

    override suspend fun fetchYouTrackMe(serverUrl: String, token: String): YtMeResponseDto =
        get(serverUrl, token, "/api/v1/youtrack/me", YtMeResponseDto.serializer())

    override suspend fun fetchOpenCodeProjects(serverUrl: String, token: String): OcProjectsResponseDto =
        get(serverUrl, token, "/api/v1/opencode/projects", OcProjectsResponseDto.serializer())

    override suspend fun fetchOpenCodeSessions(
        serverUrl: String,
        token: String,
        projectId: String,
    ): OcSessionsResponseDto = get(
        serverUrl,
        token,
        "/api/v1/opencode/sessions",
        OcSessionsResponseDto.serializer(),
        params = mapOf("project_id" to projectId),
    )

    override suspend fun createOpenCodeSession(
        serverUrl: String,
        token: String,
        body: OcSessionCreateBody,
    ): OcSessionResponseDto = postJson(
        serverUrl,
        token,
        "/api/v1/opencode/sessions",
        body,
        OcSessionCreateBody.serializer(),
        OcSessionResponseDto.serializer(),
    )

    override suspend fun fetchOpenCodeMessages(
        serverUrl: String,
        token: String,
        sessionId: String,
    ): OcMessagesResponseDto = get(
        serverUrl,
        token,
        "/api/v1/opencode/sessions/${encodeSegment(sessionId)}/messages",
        OcMessagesResponseDto.serializer(),
    )

    override suspend fun sendOpenCodePrompt(
        serverUrl: String,
        token: String,
        sessionId: String,
        body: OcPromptBody,
    ): OcPromptResponseDto = postJson(
        serverUrl,
        token,
        "/api/v1/opencode/sessions/${encodeSegment(sessionId)}/prompt",
        body,
        OcPromptBody.serializer(),
        OcPromptResponseDto.serializer(),
    )

    override suspend fun interruptOpenCodeSession(
        serverUrl: String,
        token: String,
        sessionId: String,
    ): OcInterruptResponseDto = postJson(
        serverUrl,
        token,
        "/api/v1/opencode/sessions/${encodeSegment(sessionId)}/interrupt",
        JsonObject(emptyMap()),
        JsonObject.serializer(),
        OcInterruptResponseDto.serializer(),
    )

    override suspend fun updateOpenCodeSession(
        serverUrl: String,
        token: String,
        sessionId: String,
        body: OcSessionSettingsBody,
    ): OcSettingsResponseDto = postJson(
        serverUrl,
        token,
        "/api/v1/opencode/sessions/${encodeSegment(sessionId)}/settings",
        body,
        OcSessionSettingsBody.serializer(),
        OcSettingsResponseDto.serializer(),
    )

    override suspend fun fetchOpenCodeAgents(serverUrl: String, token: String): OcAgentsResponseDto =
        get(serverUrl, token, "/api/v1/opencode/agents", OcAgentsResponseDto.serializer())

    override suspend fun fetchOpenCodeModels(serverUrl: String, token: String): OcModelsResponseDto =
        get(serverUrl, token, "/api/v1/opencode/models", OcModelsResponseDto.serializer())

    override suspend fun fetchOpenCodePermissions(
        serverUrl: String,
        token: String,
        sessionId: String,
    ): OcPermissionsResponseDto = get(
        serverUrl,
        token,
        "/api/v1/opencode/sessions/${encodeSegment(sessionId)}/permissions",
        OcPermissionsResponseDto.serializer(),
    )

    override suspend fun replyOpenCodePermission(
        serverUrl: String,
        token: String,
        sessionId: String,
        requestId: String,
        body: OcPermissionReplyBody,
    ): OcPermissionReplyResponseDto = postJson(
        serverUrl,
        token,
        "/api/v1/opencode/sessions/${encodeSegment(sessionId)}/permissions/${encodeSegment(requestId)}/reply",
        body,
        OcPermissionReplyBody.serializer(),
        OcPermissionReplyResponseDto.serializer(),
    )

    override suspend fun subscribeOpenCodeSession(
        serverUrl: String,
        token: String,
        sessionId: String,
    ): OcSubscriptionResponseDto = putJson(
        serverUrl,
        token,
        "/api/v1/opencode/sessions/${encodeSegment(sessionId)}/subscription",
        JsonObject(emptyMap()),
        JsonObject.serializer(),
        OcSubscriptionResponseDto.serializer(),
    )

    override suspend fun unsubscribeOpenCodeSession(
        serverUrl: String,
        token: String,
        sessionId: String,
    ): OcSubscriptionResponseDto = deleteJson(
        serverUrl,
        token,
        "/api/v1/opencode/sessions/${encodeSegment(sessionId)}/subscription",
        OcSubscriptionResponseDto.serializer(),
    )

    override suspend fun fetchJarvisStatus(serverUrl: String, token: String): JarvisStatusResponseDto =
        get(serverUrl, token, "/api/v1/jarvis/status", JarvisStatusResponseDto.serializer())

    override suspend fun fetchJarvisAudit(
        serverUrl: String,
        token: String,
        limit: Int,
        kind: String,
    ): JarvisAuditResponseDto = get(
        serverUrl,
        token,
        "/api/v1/jarvis/audit",
        JarvisAuditResponseDto.serializer(),
        params = mapOf("limit" to limit, "kind" to kind),
    )

    override suspend fun createJarvisReminder(
        serverUrl: String,
        token: String,
        body: JarvisReminderCreateBody,
    ): JarvisReminderCreateResponseDto = postJson(
        serverUrl,
        token,
        "/api/v1/jarvis/reminders",
        body,
        JarvisReminderCreateBody.serializer(),
        JarvisReminderCreateResponseDto.serializer(),
    )

    override suspend fun updateJarvisReminder(
        serverUrl: String,
        token: String,
        reminderId: String,
        body: JarvisReminderUpdateBody,
    ): JarvisReminderResponseDto = putJson(
        serverUrl,
        token,
        "/api/v1/jarvis/reminders/${encodeSegment(reminderId)}",
        body,
        JarvisReminderUpdateBody.serializer(),
        JarvisReminderResponseDto.serializer(),
    )

    override suspend fun deleteJarvisReminder(
        serverUrl: String,
        token: String,
        reminderId: String,
    ): JarvisReminderDeleteResponseDto = deleteJson(
        serverUrl,
        token,
        "/api/v1/jarvis/reminders/${encodeSegment(reminderId)}",
        JarvisReminderDeleteResponseDto.serializer(),
    )

    override suspend fun setJarvisAlarm(
        serverUrl: String,
        token: String,
        body: JarvisToggleBody,
    ): JarvisAlarmResponseDto = putJson(
        serverUrl,
        token,
        "/api/v1/jarvis/alarm",
        body,
        JarvisToggleBody.serializer(),
        JarvisAlarmResponseDto.serializer(),
    )

    override suspend fun testJarvisAlarm(serverUrl: String, token: String): JarvisAlarmTestResponseDto =
        postJson(
            serverUrl,
            token,
            "/api/v1/jarvis/alarm/test",
            JsonObject(emptyMap()),
            JsonObject.serializer(),
            JarvisAlarmTestResponseDto.serializer(),
        )

    override suspend fun setJarvisOpenCode(
        serverUrl: String,
        token: String,
        body: JarvisToggleBody,
    ): JarvisSettingsResponseDto = putJson(
        serverUrl,
        token,
        "/api/v1/jarvis/settings/opencode",
        body,
        JarvisToggleBody.serializer(),
        JarvisSettingsResponseDto.serializer(),
    )

    override suspend fun runJarvisCommand(
        serverUrl: String,
        token: String,
        body: JarvisCommandBody,
    ): JarvisCommandResponseDto = postJson(
        serverUrl,
        token,
        "/api/v1/jarvis/command",
        body,
        JarvisCommandBody.serializer(),
        JarvisCommandResponseDto.serializer(),
    )

    override suspend fun sendJarvisVoice(
        serverUrl: String,
        token: String,
        audio: ByteArray,
        synthesize: Boolean,
    ): JarvisVoiceResponseDto {
        val response = networkCall {
            client.post("${serverUrl.trimEnd('/')}/api/v1/jarvis/voice") {
                header(HttpHeaders.Authorization, "Bearer $token")
                // Распознавание и синтез в Джарвисе дольше общего 15-секундного таймаута.
                timeout {
                    requestTimeoutMillis = JARVIS_VOICE_TIMEOUT_MS
                    socketTimeoutMillis = JARVIS_VOICE_TIMEOUT_MS
                }
                setBody(
                    MultiPartFormDataContent(
                        formData {
                            append(
                                "audio",
                                audio,
                                Headers.build {
                                    append(HttpHeaders.ContentType, "audio/wav")
                                    append(HttpHeaders.ContentDisposition, "filename=\"command.wav\"")
                                },
                            )
                            append("synthesize", if (synthesize) "true" else "false")
                        },
                    ),
                )
            }
        }
        return decode(response, JarvisVoiceResponseDto.serializer())
    }

    override suspend fun fetchLeads(serverUrl: String, token: String, query: LeadQuery): LeadListDto = get(
        serverUrl,
        token,
        "/api/v1/leads",
        LeadListDto.serializer(),
        params = query.toParams(),
    )

    override suspend fun fetchLeadsBoard(
        serverUrl: String,
        token: String,
        query: LeadBoardQuery,
    ): LeadBoardDto = get(
        serverUrl,
        token,
        "/api/v1/leads/board",
        LeadBoardDto.serializer(),
        params = query.toParams(),
    )

    override suspend fun fetchLead(serverUrl: String, token: String, leadId: String): LeadDetailDto = get(
        serverUrl,
        token,
        "/api/v1/leads/${encodeSegment(leadId)}",
        LeadDetailDto.serializer(),
    )

    override suspend fun updateLead(
        serverUrl: String,
        token: String,
        leadId: String,
        body: JsonObject,
    ): LeadDetailDto = patchJson(
        serverUrl,
        token,
        "/api/v1/leads/${encodeSegment(leadId)}",
        body,
        JsonObject.serializer(),
        LeadDetailDto.serializer(),
    )

    override suspend fun addLeadNote(
        serverUrl: String,
        token: String,
        leadId: String,
        body: LeadNoteCreateBody,
    ): LeadDetailDto = postJson(
        serverUrl,
        token,
        "/api/v1/leads/${encodeSegment(leadId)}/notes",
        body,
        LeadNoteCreateBody.serializer(),
        LeadDetailDto.serializer(),
    )

    override suspend fun updateLeadNote(
        serverUrl: String,
        token: String,
        leadId: String,
        noteId: String,
        body: LeadNoteUpdateBody,
    ): LeadDetailDto = patchJson(
        serverUrl,
        token,
        "/api/v1/leads/${encodeSegment(leadId)}/notes/${encodeSegment(noteId)}",
        body,
        LeadNoteUpdateBody.serializer(),
        LeadDetailDto.serializer(),
    )

    override suspend fun deleteLeadNote(
        serverUrl: String,
        token: String,
        leadId: String,
        noteId: String,
        revision: Long,
    ): LeadDetailDto {
        val response = networkCall {
            client.delete(
                "${serverUrl.trimEnd('/')}/api/v1/leads/${encodeSegment(leadId)}/notes/${encodeSegment(noteId)}",
            ) {
                header(HttpHeaders.Authorization, "Bearer $token")
                parameter("revision", revision)
            }
        }
        return decode(response, LeadDetailDto.serializer())
    }

    override suspend fun deleteLead(
        serverUrl: String,
        token: String,
        leadId: String,
    ): LeadDeleteDto = deleteJson(
        serverUrl,
        token,
        "/api/v1/leads/${encodeSegment(leadId)}",
        LeadDeleteDto.serializer(),
    )

    override suspend fun syncLeadTelegram(
        serverUrl: String,
        token: String,
        leadId: String,
    ): LeadDetailDto = postJson(
        serverUrl,
        token,
        "/api/v1/leads/${encodeSegment(leadId)}/telegram-sync",
        JsonObject(emptyMap()),
        JsonObject.serializer(),
        LeadDetailDto.serializer(),
    )

    override suspend fun ackCall(
        serverUrl: String,
        token: String,
        callId: Long,
        action: String,
    ): CallAckResponseDto = postJson(
        serverUrl,
        token,
        "/api/v1/calls/$callId/ack",
        CallAckBody(action),
        CallAckBody.serializer(),
        CallAckResponseDto.serializer(),
    )

    override suspend fun fetchCallAudio(
        serverUrl: String,
        token: String,
        callId: Long,
    ): ByteArray {
        val response = networkCall {
            client.get("${serverUrl.trimEnd('/')}/api/v1/calls/$callId/audio.wav") {
                header(HttpHeaders.Authorization, "Bearer $token")
            }
        }
        checkStatus(response)
        return response.readRawBytes()
    }

    private suspend fun <T> deleteJson(
        serverUrl: String,
        token: String,
        path: String,
        deserializer: DeserializationStrategy<T>,
    ): T {
        val response = networkCall {
            client.delete("${serverUrl.trimEnd('/')}$path") {
                header(HttpHeaders.Authorization, "Bearer $token")
            }
        }
        return decode(response, deserializer)
    }

    private suspend fun <T> get(
        serverUrl: String,
        token: String,
        path: String,
        deserializer: DeserializationStrategy<T>,
        params: Map<String, Any> = emptyMap(),
    ): T {
        val response = networkCall {
            client.get("${serverUrl.trimEnd('/')}$path") {
                header(HttpHeaders.Authorization, "Bearer $token")
                params.forEach { (key, value) -> parameter(key, value) }
            }
        }
        return decode(response, deserializer)
    }

    private suspend fun <B, T> postJson(
        serverUrl: String,
        token: String,
        path: String,
        body: B,
        serializer: kotlinx.serialization.SerializationStrategy<B>,
        deserializer: DeserializationStrategy<T>,
    ): T {
        val payload = json.encodeToString(serializer, body)
        val response = networkCall {
            client.post("${serverUrl.trimEnd('/')}$path") {
                header(HttpHeaders.Authorization, "Bearer $token")
                contentType(ContentType.Application.Json)
                setBody(payload)
            }
        }
        return decode(response, deserializer)
    }

    private suspend fun <B, T> putJson(
        serverUrl: String,
        token: String,
        path: String,
        body: B,
        serializer: kotlinx.serialization.SerializationStrategy<B>,
        deserializer: DeserializationStrategy<T>,
    ): T {
        val payload = json.encodeToString(serializer, body)
        val response = networkCall {
            client.put("${serverUrl.trimEnd('/')}$path") {
                header(HttpHeaders.Authorization, "Bearer $token")
                contentType(ContentType.Application.Json)
                setBody(payload)
            }
        }
        return decode(response, deserializer)
    }

    private suspend fun <B, T> patchJson(
        serverUrl: String,
        token: String,
        path: String,
        body: B,
        serializer: kotlinx.serialization.SerializationStrategy<B>,
        deserializer: DeserializationStrategy<T>,
    ): T {
        val payload = json.encodeToString(serializer, body)
        val response = networkCall {
            client.patch("${serverUrl.trimEnd('/')}$path") {
                header(HttpHeaders.Authorization, "Bearer $token")
                contentType(ContentType.Application.Json)
                setBody(payload)
            }
        }
        return decode(response, deserializer)
    }

    private fun encodeSegment(value: String): String =
        java.net.URLEncoder.encode(value, Charsets.UTF_8.name()).replace("+", "%20")

    private suspend fun checkStatus(response: HttpResponse) {
        if (response.status.isSuccess()) return
        val error = response.toApiException(json)
        if (response.status.value == 401) throw UnauthorizedException(error.message)
        throw error
    }

    private suspend fun <T> decode(
        response: HttpResponse,
        deserializer: DeserializationStrategy<T>,
    ): T {
        checkStatus(response)
        return try {
            json.decodeFromString(deserializer, response.bodyAsText())
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            throw ApiException(response.status.value, "invalid_response", "Сервер вернул неожиданный ответ")
        }
    }
}
