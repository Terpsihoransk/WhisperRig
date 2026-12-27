package ru.whisperrig.data

import io.ktor.client.HttpClient
import io.ktor.client.plugins.HttpTimeoutConfig
import io.ktor.client.plugins.timeout
import io.ktor.client.request.accept
import io.ktor.client.request.header
import io.ktor.client.request.prepareGet
import io.ktor.client.statement.bodyAsChannel
import io.ktor.http.ContentType
import io.ktor.http.HttpHeaders
import io.ktor.http.isSuccess
import io.ktor.utils.io.readLine
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.channelFlow
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonObject

sealed interface OpenCodeStreamMessage {
    data object Connected : OpenCodeStreamMessage
    data class Event(val type: String, val data: JsonObject) : OpenCodeStreamMessage
    data class StreamError(val message: String) : OpenCodeStreamMessage
}

interface OpenCodeStreamTransport {
    fun stream(serverUrl: String, token: String): Flow<OpenCodeStreamMessage>
}

/** SSE-поток `/api/v1/opencode/events` с Bearer-токеном устройства. */
class KtorOpenCodeStreamTransport(
    private val client: HttpClient,
    private val json: Json = WhisperRigJson,
) : OpenCodeStreamTransport {
    override fun stream(serverUrl: String, token: String): Flow<OpenCodeStreamMessage> = channelFlow {
        try {
            val response = client.prepareGet("${serverUrl.trimEnd('/')}/api/v1/opencode/events") {
                header(HttpHeaders.Authorization, "Bearer $token")
                accept(ContentType.Text.EventStream)
                // Поток событий живёт долго: снимаем общий 15-секундный таймаут запроса.
                timeout {
                    requestTimeoutMillis = HttpTimeoutConfig.INFINITE_TIMEOUT_MS
                    socketTimeoutMillis = HttpTimeoutConfig.INFINITE_TIMEOUT_MS
                }
            }.execute { response ->
                if (!response.status.isSuccess()) {
                    val error = response.toApiException(json)
                    if (response.status.value == 401) throw UnauthorizedException(error.message)
                    throw error
                }
                send(OpenCodeStreamMessage.Connected)
                val channel = response.bodyAsChannel()
                var eventType = ""
                val dataLines = mutableListOf<String>()
                while (true) {
                    val line = channel.readLine() ?: break
                    if (line.isEmpty()) {
                        val raw = dataLines.joinToString("\n")
                        val name = eventType
                        eventType = ""
                        dataLines.clear()
                        if (raw.isBlank()) continue
                        parseFrame(name, raw)?.let { send(it) }
                        continue
                    }
                    when {
                        line.startsWith(":") -> Unit
                        line.startsWith("event:") -> eventType = line.removePrefix("event:").trim()
                        line.startsWith("data:") -> dataLines.add(line.removePrefix("data:").trimStart())
                    }
                }
            }
        } catch (e: CancellationException) {
            throw e
        } catch (e: UnauthorizedException) {
            throw e
        } catch (e: ApiException) {
            throw e
        } catch (e: Exception) {
            throw NetworkException("Соединение с потоком OpenCode потеряно", e)
        }
    }

    private fun parseFrame(eventName: String, raw: String): OpenCodeStreamMessage? {
        if (eventName == "stream_error") {
            val root = parseJsonObject(raw)
            val error = root?.get("error") as? JsonObject
            val message = error?.stringOrNull("message") ?: "Поток событий OpenCode сообщил об ошибке"
            return OpenCodeStreamMessage.StreamError(message)
        }
        val parsed = parseJsonObject(raw) ?: return null
        val type = parsed.stringOrNull("type")?.takeIf { it.isNotBlank() }
            ?: eventName.takeIf { it.isNotBlank() }
            ?: return null
        val data = parsed["data"] as? JsonObject ?: JsonObject(emptyMap())
        return OpenCodeStreamMessage.Event(type, data)
    }
}
