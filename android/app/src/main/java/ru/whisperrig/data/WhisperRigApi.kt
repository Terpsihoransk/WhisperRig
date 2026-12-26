package ru.whisperrig.data

import io.ktor.client.HttpClient
import io.ktor.client.request.delete
import io.ktor.client.request.get
import io.ktor.client.request.header
import io.ktor.client.request.parameter
import io.ktor.client.request.post
import io.ktor.client.request.put
import io.ktor.client.request.setBody
import io.ktor.client.statement.HttpResponse
import io.ktor.client.statement.bodyAsText
import io.ktor.http.ContentType
import io.ktor.http.HttpHeaders
import io.ktor.http.isSuccess
import io.ktor.http.contentType
import kotlinx.coroutines.CancellationException
import kotlinx.serialization.DeserializationStrategy
import kotlinx.serialization.json.Json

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
