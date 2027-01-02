package ru.whisperrig.data

import io.ktor.client.HttpClient
import io.ktor.client.plugins.websocket.DefaultClientWebSocketSession
import io.ktor.client.plugins.websocket.webSocket
import io.ktor.client.request.get
import io.ktor.client.request.header
import io.ktor.client.statement.HttpResponse
import io.ktor.client.statement.bodyAsText
import io.ktor.http.HttpHeaders
import io.ktor.http.isSuccess
import io.ktor.websocket.Frame
import io.ktor.websocket.readText
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.channelFlow
import kotlinx.coroutines.flow.flowOn
import kotlinx.coroutines.withContext
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonObject

sealed interface DashboardMessage {
    data class Snapshot(val data: DashboardData) : DashboardMessage
    data class ServerError(val message: String) : DashboardMessage
    data class Notification(val item: NotificationItem) : DashboardMessage
    data class CallState(val frame: CallStateFrame) : DashboardMessage
    data object Heartbeat : DashboardMessage
}

interface DashboardTransport {
    suspend fun fetchDashboard(serverUrl: String, token: String): DashboardData
    fun stream(serverUrl: String, token: String): Flow<DashboardMessage>
}

fun webSocketUrl(serverUrl: String): String {
    val base = serverUrl.trim().trimEnd('/')
    val wsBase = when {
        base.startsWith("https://", ignoreCase = true) -> "wss://" + base.substring("https://".length)
        base.startsWith("http://", ignoreCase = true) -> "ws://" + base.substring("http://".length)
        else -> throw IllegalArgumentException("Некорректный адрес сервера")
    }
    return "$wsBase/api/v1/ws"
}

class KtorDashboardTransport(
    private val client: HttpClient,
    private val json: Json = WhisperRigJson,
) : DashboardTransport {
    override suspend fun fetchDashboard(serverUrl: String, token: String): DashboardData {
        val response: HttpResponse = networkCall {
            client.get("${serverUrl.trimEnd('/')}/api/v1/dashboard") {
                header(HttpHeaders.Authorization, "Bearer $token")
            }
        }
        if (!response.status.isSuccess()) {
            val error = response.toApiException(json)
            if (response.status.value == 401) throw UnauthorizedException(error.message)
            throw error
        }
        return try {
            // Первый снимок и ручное обновление тоже декодируются вне главного потока.
            withContext(Dispatchers.Default) {
                json.decodeFromString(DashboardData.serializer(), response.bodyAsText())
            }
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            throw ApiException(response.status.value, "invalid_response", "Сервер вернул неожиданный ответ")
        }
    }

    // Декодирование снимка тяжёлое: цикл WebSocket уходит с главного потока коллектора.
    override fun stream(serverUrl: String, token: String): Flow<DashboardMessage> = channelFlow {
        val url = webSocketUrl(serverUrl)
        try {
            client.webSocket(
                urlString = url,
                request = { header(HttpHeaders.Authorization, "Bearer $token") },
            ) {
                val emit: suspend (DashboardMessage) -> Unit = { this@channelFlow.send(it) }
                for (frame in incoming) {
                    require(frame.data.size <= 4 * 1024 * 1024)
                    if (frame !is Frame.Text) continue
                    handleTextFrame(frame.readText(), emit)
                }
                val reason = closeReason.await()
                if (reason?.code == 4401.toShort()) throw UnauthorizedException()
            }
        } catch (e: CancellationException) {
            throw e
        } catch (e: UnauthorizedException) {
            throw e
        } catch (e: ApiException) {
            throw e
        } catch (e: Exception) {
            throw NetworkException("Соединение потеряно", e)
        }
    }.flowOn(Dispatchers.IO)

    private suspend fun DefaultClientWebSocketSession.handleTextFrame(
        text: String,
        emit: suspend (DashboardMessage) -> Unit,
    ) {
        val payload = parseJsonObject(text) ?: return
        when (payload.stringOrNull("type")) {
            "dashboard" -> {
                val dataObject = payload["data"] as? JsonObject ?: return
                val data = runCatching {
                    json.decodeFromJsonElement(DashboardData.serializer(), dataObject)
                }.getOrNull() ?: return
                emit(DashboardMessage.Snapshot(data))
            }
            "ping" -> {
                send(Frame.Text("""{"type":"pong"}"""))
                emit(DashboardMessage.Heartbeat)
            }
            "error" -> {
                val message = payload.stringOrNull("message") ?: "Не удалось собрать данные дашборда"
                emit(DashboardMessage.ServerError(message))
            }
            "notification" -> {
                val parsed = parseNotificationFrame(text, json)
                if (parsed is ParsedNotificationFrame.Event) {
                    emit(DashboardMessage.Notification(parsed.item))
                }
            }
            "call_state" -> {
                val parsed = parseNotificationFrame(text, json)
                if (parsed is ParsedNotificationFrame.CallState) {
                    emit(DashboardMessage.CallState(parsed.frame))
                }
            }
            else -> Unit
        }
    }
}
