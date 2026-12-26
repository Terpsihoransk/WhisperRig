package ru.whisperrig.data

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
