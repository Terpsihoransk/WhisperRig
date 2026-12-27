package ru.whisperrig.data

import kotlinx.serialization.json.JsonObject

internal suspend fun <T> AuthRepository.authorized(block: suspend (serverUrl: String, token: String) -> T): T {
    val token = currentToken() ?: throw UnauthorizedException()
    return try {
        block(currentServerUrl(), token)
    } catch (e: UnauthorizedException) {
        throw e
    } catch (e: ApiException) {
        if (e.status == 401) throw UnauthorizedException(e.message)
        throw e
    }
}

interface ServerRepository {
    suspend fun fetchCatalog(): ServerCatalogDto
    suspend fun fetchAudit(limit: Int = 50): List<AuditItemDto>
    suspend fun fetchLogs(unit: String, lines: Int): ServerLogsDto
    suspend fun requestAction(action: String, unit: String? = null, container: String? = null): ConfirmationDto
    suspend fun confirmAction(confirmationId: String, word: String? = null): ActionResultDto
}

class DefaultServerRepository(
    private val api: WhisperRigApi,
    private val auth: AuthRepository,
) : ServerRepository {
    override suspend fun fetchCatalog(): ServerCatalogDto = auth.authorized { url, token ->
        api.fetchServerCatalog(url, token)
    }

    override suspend fun fetchAudit(limit: Int): List<AuditItemDto> = auth.authorized { url, token ->
        api.fetchAudit(url, token, limit).items
    }

    override suspend fun fetchLogs(unit: String, lines: Int): ServerLogsDto = auth.authorized { url, token ->
        api.fetchServerLogs(url, token, unit, lines)
    }

    override suspend fun requestAction(
        action: String,
        unit: String?,
        container: String?,
    ): ConfirmationDto = auth.authorized { url, token ->
        api.requestAction(url, token, action, unit, container)
    }

    override suspend fun confirmAction(confirmationId: String, word: String?): ActionResultDto =
        auth.authorized { url, token ->
            api.confirmAction(url, token, confirmationId, word)
        }
}

interface DockerRepository {
    suspend fun fetchContainers(): DockerContainersResponseDto
    suspend fun fetchLogs(container: String, lines: Int): DockerLogsDto
    suspend fun requestAction(
        action: String,
        unit: String? = null,
        container: String? = null,
    ): ConfirmationDto

    suspend fun confirmAction(confirmationId: String, word: String? = null): ActionResultDto
}

class DefaultDockerRepository(
    private val api: WhisperRigApi,
    private val auth: AuthRepository,
) : DockerRepository {
    override suspend fun fetchContainers(): DockerContainersResponseDto = auth.authorized { url, token ->
        api.fetchDockerContainers(url, token)
    }

    override suspend fun fetchLogs(container: String, lines: Int): DockerLogsDto = auth.authorized { url, token ->
        api.fetchDockerLogs(url, token, container, lines)
    }

    override suspend fun requestAction(
        action: String,
        unit: String?,
        container: String?,
    ): ConfirmationDto = auth.authorized { url, token ->
        api.requestAction(url, token, action, unit, container)
    }

    override suspend fun confirmAction(confirmationId: String, word: String?): ActionResultDto =
        auth.authorized { url, token ->
            api.confirmAction(url, token, confirmationId, word)
        }
}

interface DispatcherRepository {
    suspend fun fetchStatus(): DispatcherStatusDto
    suspend fun fetchLogs(limit: Int = 100): List<DispatcherLogDto>
    suspend fun fetchLog(name: String, lines: Int): DispatcherLogResponseDto
    suspend fun requestAction(
        action: String,
        unit: String? = null,
        container: String? = null,
    ): ConfirmationDto

    suspend fun confirmAction(confirmationId: String, word: String? = null): ActionResultDto
}

class DefaultDispatcherRepository(
    private val api: WhisperRigApi,
    private val auth: AuthRepository,
) : DispatcherRepository {
    override suspend fun fetchStatus(): DispatcherStatusDto = auth.authorized { url, token ->
        api.fetchDispatcherStatus(url, token)
    }

    override suspend fun fetchLogs(limit: Int): List<DispatcherLogDto> = auth.authorized { url, token ->
        api.fetchDispatcherLogs(url, token, limit).items
    }

    override suspend fun fetchLog(name: String, lines: Int): DispatcherLogResponseDto =
        auth.authorized { url, token ->
            api.fetchDispatcherLog(url, token, name, lines)
        }

    override suspend fun requestAction(
        action: String,
        unit: String?,
        container: String?,
    ): ConfirmationDto = auth.authorized { url, token ->
        api.requestAction(url, token, action, unit, container)
    }

    override suspend fun confirmAction(confirmationId: String, word: String?): ActionResultDto =
        auth.authorized { url, token ->
            api.confirmAction(url, token, confirmationId, word)
        }
}

interface AgentsRepository {
    suspend fun fetchOverview(): AgentsOverviewDto
    suspend fun fetchAgent(environment: String, name: String): AgentDetailResponseDto
    suspend fun fetchSkill(environment: String, name: String): AgentSkillDetailResponseDto
    suspend fun fetchSkillFile(environment: String, name: String, path: String): AgentSkillFileResponseDto
}

class DefaultAgentsRepository(
    private val api: WhisperRigApi,
    private val auth: AuthRepository,
) : AgentsRepository {
    override suspend fun fetchOverview(): AgentsOverviewDto = auth.authorized { url, token ->
        api.fetchAgentsOverview(url, token)
    }

    override suspend fun fetchAgent(environment: String, name: String): AgentDetailResponseDto =
        auth.authorized { url, token ->
            api.fetchAgentDetail(url, token, environment, name)
        }

    override suspend fun fetchSkill(environment: String, name: String): AgentSkillDetailResponseDto =
        auth.authorized { url, token ->
            api.fetchSkillDetail(url, token, environment, name)
        }

    override suspend fun fetchSkillFile(
        environment: String,
        name: String,
        path: String,
    ): AgentSkillFileResponseDto = auth.authorized { url, token ->
        api.fetchSkillFile(url, token, environment, name, path)
    }
}

interface SettingsRepository {
    suspend fun fetchDevices(): List<DeviceDto>
    suspend fun revokeDevice(deviceId: Long)
    suspend fun fetchNotificationSettings(): NotificationSettingsDto
    suspend fun updateNotificationSettings(body: NotificationSettingsUpdateBody): NotificationSettingsDto
}

class DefaultSettingsRepository(
    private val api: WhisperRigApi,
    private val auth: AuthRepository,
) : SettingsRepository {
    override suspend fun fetchDevices(): List<DeviceDto> = auth.authorized { url, token ->
        api.fetchDevices(url, token).devices
    }

    override suspend fun revokeDevice(deviceId: Long) {
        auth.authorized { url, token ->
            api.revokeDevice(url, token, deviceId)
        }
    }

    override suspend fun fetchNotificationSettings(): NotificationSettingsDto = auth.authorized { url, token ->
        api.fetchNotificationSettings(url, token)
    }

    override suspend fun updateNotificationSettings(
        body: NotificationSettingsUpdateBody,
    ): NotificationSettingsDto = auth.authorized { url, token ->
        api.updateNotificationSettings(url, token, body)
    }
}

interface YouTrackRepository {
    suspend fun fetchBoards(): List<YtBoardDto>
    suspend fun fetchBoardIssues(boardId: String): YtBoardIssuesResponseDto
    suspend fun fetchIssue(issueId: String): YtIssueDto
    suspend fun updateIssue(issueId: String, update: YtIssueUpdate): YtIssueDto
    suspend fun addComment(issueId: String, text: String): YtCommentDto
    suspend fun createIssue(
        projectId: String,
        summary: String,
        description: String,
        state: String?,
        assigneeId: String?,
    ): YtIssueDto

    suspend fun fetchMyIssues(): List<YtIssueDto>
    suspend fun searchIssues(query: String): List<YtIssueDto>
    suspend fun fetchUsers(): List<YtUserDto>
    suspend fun fetchMe(): YtUserDto
}

class DefaultYouTrackRepository(
    private val api: WhisperRigApi,
    private val auth: AuthRepository,
) : YouTrackRepository {
    override suspend fun fetchBoards(): List<YtBoardDto> = auth.authorized { url, token ->
        api.fetchYouTrackBoards(url, token).boards
    }

    override suspend fun fetchBoardIssues(boardId: String): YtBoardIssuesResponseDto =
        auth.authorized { url, token ->
            api.fetchYouTrackBoardIssues(url, token, boardId)
        }

    override suspend fun fetchIssue(issueId: String): YtIssueDto = auth.authorized { url, token ->
        api.fetchYouTrackIssue(url, token, issueId).issue
    }

    override suspend fun updateIssue(issueId: String, update: YtIssueUpdate): YtIssueDto =
        auth.authorized { url, token ->
            api.updateYouTrackIssue(url, token, issueId, update.toJsonObject()).issue
        }

    override suspend fun addComment(issueId: String, text: String): YtCommentDto =
        auth.authorized { url, token ->
            api.addYouTrackComment(url, token, issueId, YtCommentBody(text = text)).comment
        }

    override suspend fun createIssue(
        projectId: String,
        summary: String,
        description: String,
        state: String?,
        assigneeId: String?,
    ): YtIssueDto = auth.authorized { url, token ->
        api.createYouTrackIssue(
            url,
            token,
            YtIssueCreateBody(
                projectId = projectId,
                summary = summary,
                description = description,
                state = state,
                assigneeId = assigneeId,
            ),
        ).issue
    }

    override suspend fun fetchMyIssues(): List<YtIssueDto> = auth.authorized { url, token ->
        api.fetchYouTrackMyIssues(url, token).issues
    }

    override suspend fun searchIssues(query: String): List<YtIssueDto> = auth.authorized { url, token ->
        api.searchYouTrackIssues(url, token, query).issues
    }

    override suspend fun fetchUsers(): List<YtUserDto> = auth.authorized { url, token ->
        api.fetchYouTrackUsers(url, token).users
    }

    override suspend fun fetchMe(): YtUserDto = auth.authorized { url, token ->
        api.fetchYouTrackMe(url, token).user
    }
}

interface JarvisRepository {
    suspend fun fetchStatus(): JarvisStatusResponseDto
    suspend fun fetchAudit(limit: Int = 50, kind: String = "all"): List<JsonObject>
    suspend fun createReminder(kind: String, due: Double, text: String): JarvisReminderDto?
    suspend fun updateReminder(id: String, kind: String, due: Double, text: String): JarvisReminderDto?
    suspend fun deleteReminder(id: String): Boolean
    suspend fun setAlarm(enabled: Boolean): JarvisAlarmDto?
    suspend fun testAlarm(): JarvisAlarmTestResponseDto
    suspend fun setOpenCode(enabled: Boolean): JarvisSettingsDto
    suspend fun runCommand(text: String): JarvisCommandResponseDto
    suspend fun sendVoice(audio: ByteArray, synthesize: Boolean): JarvisVoiceResponseDto
}

class DefaultJarvisRepository(
    private val api: WhisperRigApi,
    private val auth: AuthRepository,
) : JarvisRepository {
    override suspend fun fetchStatus(): JarvisStatusResponseDto = auth.authorized { url, token ->
        api.fetchJarvisStatus(url, token)
    }

    override suspend fun fetchAudit(
        limit: Int,
        kind: String,
    ): List<JsonObject> = auth.authorized { url, token ->
        api.fetchJarvisAudit(url, token, limit, kind).items
    }

    override suspend fun createReminder(kind: String, due: Double, text: String): JarvisReminderDto? =
        auth.authorized { url, token ->
            api.createJarvisReminder(
                url,
                token,
                JarvisReminderCreateBody(kind = kind, due = due, text = text),
            ).item
        }

    override suspend fun updateReminder(id: String, kind: String, due: Double, text: String): JarvisReminderDto? =
        auth.authorized { url, token ->
            api.updateJarvisReminder(
                url,
                token,
                id,
                JarvisReminderUpdateBody(kind = kind, due = due, text = text),
            ).item
        }

    override suspend fun deleteReminder(id: String): Boolean = auth.authorized { url, token ->
        api.deleteJarvisReminder(url, token, id).deleted
    }

    override suspend fun setAlarm(enabled: Boolean): JarvisAlarmDto? = auth.authorized { url, token ->
        api.setJarvisAlarm(url, token, JarvisToggleBody(enabled)).alarm
    }

    override suspend fun testAlarm(): JarvisAlarmTestResponseDto = auth.authorized { url, token ->
        api.testJarvisAlarm(url, token)
    }

    override suspend fun setOpenCode(enabled: Boolean): JarvisSettingsDto = auth.authorized { url, token ->
        api.setJarvisOpenCode(url, token, JarvisToggleBody(enabled)).settings
    }

    override suspend fun runCommand(text: String): JarvisCommandResponseDto = auth.authorized { url, token ->
        api.runJarvisCommand(url, token, JarvisCommandBody(text = text))
    }

    override suspend fun sendVoice(audio: ByteArray, synthesize: Boolean): JarvisVoiceResponseDto =
        auth.authorized { url, token ->
            api.sendJarvisVoice(url, token, audio, synthesize)
        }
}
