package ru.whisperrig.ui

import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.emptyFlow
import ru.whisperrig.sampleDashboard
import ru.whisperrig.data.sampleAgentsOverview
import ru.whisperrig.data.ActionResultDto
import ru.whisperrig.data.AgentDetailResponseDto
import ru.whisperrig.data.AgentDetailDto
import ru.whisperrig.data.AgentPermissionDto
import ru.whisperrig.data.AgentSkillDetailDto
import ru.whisperrig.data.AgentSkillDetailResponseDto
import ru.whisperrig.data.AgentSkillFileContentDto
import ru.whisperrig.data.AgentSkillFileDto
import ru.whisperrig.data.AgentSkillFileResponseDto
import ru.whisperrig.data.AgentsOverviewDto
import ru.whisperrig.data.AgentsRepository
import ru.whisperrig.data.AuditItemDto
import ru.whisperrig.data.AuthRepository
import ru.whisperrig.data.CleanupActionDto
import ru.whisperrig.data.ConfirmationDto
import ru.whisperrig.data.DashboardData
import ru.whisperrig.data.DashboardEvent
import ru.whisperrig.data.DashboardRepository
import ru.whisperrig.data.DeviceDto
import ru.whisperrig.data.DispatcherLogDto
import ru.whisperrig.data.DispatcherLogResponseDto
import ru.whisperrig.data.DispatcherRepository
import ru.whisperrig.data.DispatcherServiceDto
import ru.whisperrig.data.DispatcherStatusDto
import ru.whisperrig.data.DockerContainerDto
import ru.whisperrig.data.DockerContainersResponseDto
import ru.whisperrig.data.DockerLogsDto
import ru.whisperrig.data.DockerRepository
import ru.whisperrig.data.NotificationCategorySettingDto
import ru.whisperrig.data.NotificationSettingsDto
import ru.whisperrig.data.NotificationSettingsUpdateBody
import ru.whisperrig.data.QuietHoursSettingDto
import ru.whisperrig.data.RebootActionDto
import ru.whisperrig.data.ServerActionOptionDto
import ru.whisperrig.data.ServerCatalogDto
import ru.whisperrig.data.ServerLogsDto
import ru.whisperrig.data.ServerRepository
import ru.whisperrig.data.ServerUnitDto
import ru.whisperrig.data.SettingsRepository
import ru.whisperrig.data.UserDto

internal class SectionFakeAuth(
    var token: String? = "tok-1",
) : AuthRepository {
    override val defaultServerUrl: String = "https://example.test"
    var clearCalls = 0
    var logoutCalls = 0
    override fun currentServerUrl(): String = "https://example.test"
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

internal class StubDashboardRepository : DashboardRepository {
    var fetchCalls = 0
    var fetchHandler: suspend () -> DashboardData = { sampleDashboard() }
    override suspend fun fetchSnapshot(): DashboardData {
        fetchCalls += 1
        return fetchHandler()
    }

    override fun stream(): Flow<DashboardEvent> = emptyFlow()
}

internal fun sampleCatalog(): ServerCatalogDto = ServerCatalogDto(
    units = listOf(
        ServerUnitDto("youtrack-dispatcher", "Диспетчер YouTrack"),
        ServerUnitDto("jarvis-voice", "Джарвис"),
    ),
    serviceActions = listOf(
        ServerActionOptionDto("service.start", "Запуск сервиса"),
        ServerActionOptionDto("service.stop", "Остановка сервиса"),
        ServerActionOptionDto("service.restart", "Перезапуск сервиса"),
    ),
    dockerActions = listOf(
        ServerActionOptionDto("docker.start", "Запуск контейнера"),
        ServerActionOptionDto("docker.stop", "Остановка контейнера"),
        ServerActionOptionDto("docker.restart", "Перезапуск контейнера"),
    ),
    cleanup = CleanupActionDto("cleanup.run", "Убрать мусор"),
    reboot = RebootActionDto("server.reboot", "Перезагрузить сервер", "ПЕРЕЗАГРУЗИТЬ", 45),
    logUnits = listOf(
        ServerUnitDto("youtrack-dispatcher", "Диспетчер YouTrack"),
        ServerUnitDto("jarvis-voice", "Джарвис"),
    ),
    ttlSeconds = 120.0,
)

internal fun sampleConfirmation(
    id: String = "conf-1",
    action: String = "service.restart",
    unit: String? = "youtrack-dispatcher",
    container: String? = null,
    requiresWord: Boolean = false,
): ConfirmationDto = ConfirmationDto(
    confirmationId = id,
    action = action,
    label = "Перезапуск сервиса",
    unit = unit,
    container = container,
    expiresAt = "2026-12-27T01:09:00+00:00",
    ttlSeconds = 120.0,
    requiresWord = requiresWord,
)

internal fun sampleResult(status: String = "ok", message: String = "Готово"): ActionResultDto =
    ActionResultDto(
        action = "service.restart",
        label = "Перезапуск сервиса",
        unit = "youtrack-dispatcher",
        status = status,
        message = message,
    )

internal fun sampleAudit(id: Long = 1): AuditItemDto = AuditItemDto(
    id = id,
    at = "2026-12-27T01:07:00+00:00",
    username = "kate",
    event = "action_executed",
    action = "service.restart",
    unit = "youtrack-dispatcher",
    result = "success",
    message = "Перезапущено",
)

internal class FakeServerRepository : ServerRepository {
    var catalogCalls = 0
    var auditCalls = 0
    var catalogHandler: suspend () -> ServerCatalogDto = { sampleCatalog() }
    var auditHandler: suspend () -> List<AuditItemDto> = { listOf(sampleAudit()) }
    var logsHandler: suspend (String, Int) -> ServerLogsDto = { unit, _ ->
        ServerLogsDto(unit = unit, label = "Диспетчер YouTrack", lines = listOf("line-1", "line-2"))
    }
    var requestCalls = 0
    var requestHandler: suspend (String, String?, String?) -> ConfirmationDto = { action, unit, container ->
        sampleConfirmation(action = action, unit = unit, container = container)
    }
    var confirmCalls = 0
    var lastConfirm: Pair<String, String?>? = null
    var confirmHandler: suspend (String, String?) -> ActionResultDto = { _, _ -> sampleResult() }
    var lastLogsCall: Pair<String, Int>? = null
    var lastRequest: Triple<String, String?, String?>? = null

    override suspend fun fetchCatalog(): ServerCatalogDto {
        catalogCalls += 1
        return catalogHandler()
    }

    override suspend fun fetchAudit(limit: Int): List<AuditItemDto> {
        auditCalls += 1
        return auditHandler()
    }

    override suspend fun fetchLogs(unit: String, lines: Int): ServerLogsDto {
        lastLogsCall = unit to lines
        return logsHandler(unit, lines)
    }

    override suspend fun requestAction(
        action: String,
        unit: String?,
        container: String?,
    ): ConfirmationDto {
        requestCalls += 1
        lastRequest = Triple(action, unit, container)
        return requestHandler(action, unit, container)
    }

    override suspend fun confirmAction(confirmationId: String, word: String?): ActionResultDto {
        confirmCalls += 1
        lastConfirm = confirmationId to word
        return confirmHandler(confirmationId, word)
    }
}

internal fun sampleContainers(): List<DockerContainerDto> = listOf(
    DockerContainerDto(
        name = "youtrack",
        image = "jetbrains/youtrack",
        state = "running",
        status = "Up 2 hours",
        health = "healthy",
        ports = "8080->8080/tcp",
    ),
    DockerContainerDto(
        name = "redis",
        image = "redis:7",
        state = "exited",
        status = "Exited (0)",
        health = null,
        ports = "",
    ),
)

internal class FakeDockerRepository : DockerRepository {
    var containersCalls = 0
    var containersHandler: suspend () -> DockerContainersResponseDto = {
        DockerContainersResponseDto(containers = sampleContainers())
    }
    var logsHandler: suspend (String, Int) -> DockerLogsDto = { container, _ ->
        DockerLogsDto(container = container, lines = listOf("docker-line"))
    }
    var lastLogsCall: Pair<String, Int>? = null
    var requestCalls = 0
    var lastRequest: Triple<String, String?, String?>? = null
    var requestHandler: suspend (String, String?, String?) -> ConfirmationDto = { action, unit, container ->
        sampleConfirmation(action = action, unit = unit, container = container)
    }
    var confirmCalls = 0
    var lastConfirm: Pair<String, String?>? = null
    var confirmHandler: suspend (String, String?) -> ActionResultDto = { _, _ -> sampleResult() }

    override suspend fun fetchContainers(): DockerContainersResponseDto {
        containersCalls += 1
        return containersHandler()
    }

    override suspend fun fetchLogs(container: String, lines: Int): DockerLogsDto {
        lastLogsCall = container to lines
        return logsHandler(container, lines)
    }

    override suspend fun requestAction(
        action: String,
        unit: String?,
        container: String?,
    ): ConfirmationDto {
        requestCalls += 1
        lastRequest = Triple(action, unit, container)
        return requestHandler(action, unit, container)
    }

    override suspend fun confirmAction(confirmationId: String, word: String?): ActionResultDto {
        confirmCalls += 1
        lastConfirm = confirmationId to word
        return confirmHandler(confirmationId, word)
    }
}

internal fun sampleDispatcherStatus(): DispatcherStatusDto = DispatcherStatusDto(
    generatedAt = "2026-12-27T01:07:00+07:00",
    service = DispatcherServiceDto(
        unit = "youtrack-dispatcher",
        label = "Диспетчер YouTrack",
        state = "active",
        active = true,
        mainPid = "4242",
    ),
    activeJobs = listOf(
        ru.whisperrig.data.DispatcherJobDto(
            project = "WhisperRig",
            issue = "WR-3",
            role = "developer",
            user = "Kate",
            agent = "kate-developer",
            pid = 12345,
            elapsedSeconds = 280,
            logName = "run-WR-3-developer.log",
        ),
    ),
    lastJob = ru.whisperrig.data.DispatcherJobDto(
        project = "WhisperRig",
        issue = "WR-2",
        role = "reviewer",
        outcome = "success",
        logName = "run-WR-2-reviewer.log",
        logSizeKb = 8.0,
    ),
    recentJobs = listOf(
        ru.whisperrig.data.DispatcherJobDto(
            project = "WhisperRig",
            issue = "WR-2",
            role = "reviewer",
            agent = "kate-reviewer",
            outcome = "success",
            finishedAt = 1798304460000,
            logName = "run-WR-2-reviewer.log",
            logSizeKb = 8.0,
        ),
    ),
    logs = listOf(
        DispatcherLogDto(
            name = "run-WR-3-developer.log",
            sizeKb = 12.0,
            modifiedAt = "2026-12-27T01:02:00+07:00",
            issue = "WR-3",
            role = "developer",
        ),
    ),
    warnings = listOf("Файл состояния не найден"),
)

internal class FakeDispatcherRepository : DispatcherRepository {
    var statusCalls = 0
    var statusHandler: suspend () -> DispatcherStatusDto = { sampleDispatcherStatus() }
    var logsHandler: suspend (Int) -> List<DispatcherLogDto> = { sampleDispatcherStatus().logs }
    var logHandler: suspend (String, Int) -> DispatcherLogResponseDto = { name, _ ->
        DispatcherLogResponseDto(name = name, lines = listOf("job-line"), sizeBytes = 1024)
    }
    var lastLogCall: Pair<String, Int>? = null
    var requestCalls = 0
    var lastRequest: Triple<String, String?, String?>? = null
    var requestHandler: suspend (String, String?, String?) -> ConfirmationDto = { action, unit, container ->
        sampleConfirmation(action = action, unit = unit, container = container)
    }
    var confirmCalls = 0
    var lastConfirm: Pair<String, String?>? = null
    var confirmHandler: suspend (String, String?) -> ActionResultDto = { _, _ -> sampleResult() }

    override suspend fun fetchStatus(): DispatcherStatusDto {
        statusCalls += 1
        return statusHandler()
    }

    override suspend fun fetchLogs(limit: Int): List<DispatcherLogDto> {
        return logsHandler(limit)
    }

    override suspend fun fetchLog(name: String, lines: Int): DispatcherLogResponseDto {
        lastLogCall = name to lines
        return logHandler(name, lines)
    }

    override suspend fun requestAction(
        action: String,
        unit: String?,
        container: String?,
    ): ConfirmationDto {
        requestCalls += 1
        lastRequest = Triple(action, unit, container)
        return requestHandler(action, unit, container)
    }

    override suspend fun confirmAction(confirmationId: String, word: String?): ActionResultDto {
        confirmCalls += 1
        lastConfirm = confirmationId to word
        return confirmHandler(confirmationId, word)
    }
}

internal fun sampleSettings(
    categories: Map<String, Boolean> = mapOf("backup" to true, "service" to true),
    quietEnabled: Boolean = false,
    quietStart: String = "23:00",
    quietEnd: String = "08:00",
): NotificationSettingsDto = NotificationSettingsDto(
    deviceId = 2,
    categories = categories,
    items = categories.map { (key, enabled) ->
        NotificationCategorySettingDto(
            key = key,
            label = when (key) {
                "backup" -> "Пропущенный бэкап PostgreSQL"
                "service" -> "Падение или перезапуск сервиса и контейнера"
                else -> key
            },
            enabled = enabled,
            source = "default",
        )
    },
    quietHours = QuietHoursSettingDto(
        enabled = quietEnabled,
        start = quietStart,
        end = quietEnd,
        source = "default",
    ),
)

internal class FakeSettingsRepository : SettingsRepository {
    var devicesCalls = 0
    var devicesHandler: suspend () -> List<DeviceDto> = {
        listOf(
            DeviceDto(id = 2, name = "Телефон", kind = "android", current = true),
            DeviceDto(id = 1, name = "Браузер", kind = "web"),
        )
    }
    var settingsCalls = 0
    var settingsHandler: suspend () -> NotificationSettingsDto = { sampleSettings() }
    var lastRevokedId: Long? = null
    var revokeHandler: suspend (Long) -> Unit = {}
    var updateCalls = 0
    var lastUpdateBody: NotificationSettingsUpdateBody? = null
    var updateHandler: suspend (NotificationSettingsUpdateBody) -> NotificationSettingsDto = { body ->
        val current = sampleSettings()
        if (body.categories != null) {
            current.copy(categories = current.categories + body.categories)
        } else if (body.quietHours != null) {
            current.copy(
                quietHours = QuietHoursSettingDto(
                    enabled = body.quietHours.enabled,
                    start = body.quietHours.start,
                    end = body.quietHours.end,
                    source = "device",
                ),
            )
        } else {
            current
        }
    }

    override suspend fun fetchDevices(): List<DeviceDto> {
        devicesCalls += 1
        return devicesHandler()
    }

    override suspend fun revokeDevice(deviceId: Long) {
        lastRevokedId = deviceId
        revokeHandler(deviceId)
    }

    override suspend fun fetchNotificationSettings(): NotificationSettingsDto {
        settingsCalls += 1
        return settingsHandler()
    }

    override suspend fun updateNotificationSettings(
        body: NotificationSettingsUpdateBody,
    ): NotificationSettingsDto {
        updateCalls += 1
        lastUpdateBody = body
        return updateHandler(body)
    }
}

internal class FakeAgentsRepository : AgentsRepository {
    var overviewCalls = 0
    var overviewHandler: suspend () -> AgentsOverviewDto = { sampleAgentsOverview() }
    var agentCalls = 0
    var lastAgent: Pair<String, String>? = null
    var agentHandler: suspend (String, String) -> AgentDetailResponseDto = { environment, name ->
        AgentDetailResponseDto(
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
    var skillCalls = 0
    var lastSkill: Pair<String, String>? = null
    var skillHandler: suspend (String, String) -> AgentSkillDetailResponseDto = { environment, name ->
        AgentSkillDetailResponseDto(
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
    var fileCalls = 0
    var lastFile: Triple<String, String, String>? = null
    var fileHandler: suspend (String, String, String) -> AgentSkillFileResponseDto =
        { environment, skill, path ->
            AgentSkillFileResponseDto(
                environment = environment,
                skill = skill,
                file = AgentSkillFileContentDto(path = path, sizeBytes = 64, content = "# TDD"),
            )
        }

    override suspend fun fetchOverview(): AgentsOverviewDto {
        overviewCalls += 1
        return overviewHandler()
    }

    override suspend fun fetchAgent(environment: String, name: String): AgentDetailResponseDto {
        agentCalls += 1
        lastAgent = environment to name
        return agentHandler(environment, name)
    }

    override suspend fun fetchSkill(environment: String, name: String): AgentSkillDetailResponseDto {
        skillCalls += 1
        lastSkill = environment to name
        return skillHandler(environment, name)
    }

    override suspend fun fetchSkillFile(
        environment: String,
        name: String,
        path: String,
    ): AgentSkillFileResponseDto {
        fileCalls += 1
        lastFile = Triple(environment, name, path)
        return fileHandler(environment, name, path)
    }
}
