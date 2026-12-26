package ru.whisperrig.data

import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

private class RepoFakeAuth(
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

private class FakeWhisperRigApi : WhisperRigApi {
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
    var lastRevokeId: Long? = null
    var lastSettingsBody: NotificationSettingsUpdateBody? = null
    var lastDevicesUrl: String? = null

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
                    username = "alice",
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

    override suspend fun fetchDispatcherLogs(
        serverUrl: String,
        token: String,
        limit: Int,
    ): DispatcherLogsResponseDto {
        lastDispatcherLogsLimit = limit
        return DispatcherLogsResponseDto(
            items = listOf(DispatcherLogDto(name = "run-WR-3-developer.log", sizeKb = 12)),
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
}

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
}
