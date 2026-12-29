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
import io.ktor.utils.io.ByteReadChannel
import io.ktor.utils.io.readAvailable
import java.io.ByteArrayOutputStream
import java.io.IOException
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

private const val MAX_SSE_LINE_BYTES = 64 * 1024
private const val MAX_SSE_EVENT_BYTES = 2 * 1024 * 1024
private const val MAX_SSE_DATA_LINES = 4096

/** Читает строки по байтам, не отдавая управление на бесконечной строке без перевода. */
internal class SseLineReader(private val channel: ByteReadChannel, private val maxLineBytes: Int) {
    private val buffer = ByteArray(4096)
    private var offset = 0
    private var available = 0
    private var eof = false

    suspend fun nextLine(): String? {
        // Копим байты: UTF-8-символ может разорваться между чтениями и декодируется только строка целиком.
        val line = ByteArrayOutputStream()
        while (true) {
            if (offset >= available) {
                if (eof) {
                    return if (line.size() == 0) null else line.toByteArray().toString(Charsets.UTF_8)
                }
                val read = channel.readAvailable(buffer, 0, buffer.size)
                if (read == -1) {
                    eof = true
                    continue
                }
                if (read == 0) continue
                offset = 0
                available = read
            }
            val byte = buffer[offset++].toInt() and 0xFF
            if (byte == '\n'.code) return line.toByteArray().toString(Charsets.UTF_8)
            if (byte != '\r'.code) {
                if (line.size() + 1 > maxLineBytes) throw IOException("SSE line too long")
                line.write(byte)
            }
        }
    }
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
                    socketTimeoutMillis = 60_000
                }
            }.execute { response ->
                if (!response.status.isSuccess()) {
                    val error = response.toApiException(json)
                    if (response.status.value == 401) throw UnauthorizedException(error.message)
                    throw error
                }
                send(OpenCodeStreamMessage.Connected)
                val reader = SseLineReader(response.bodyAsChannel(), MAX_SSE_LINE_BYTES)
                var eventType = ""
                val dataLines = mutableListOf<String>()
                var eventBytes = 0
                while (true) {
                    val line = reader.nextLine() ?: break
                    if (line.length > MAX_SSE_LINE_BYTES) throw IOException("SSE line too long")
                    if (line.isEmpty()) {
                        val raw = dataLines.joinToString("\n")
                        eventBytes = 0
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
                        line.startsWith("data:") -> {
                            val data = line.removePrefix("data:").trimStart()
                            eventBytes += data.length + 1
                            if (dataLines.size >= MAX_SSE_DATA_LINES || eventBytes > MAX_SSE_EVENT_BYTES) {
                                throw IOException("SSE event too large")
                            }
                            dataLines.add(data)
                        }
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
