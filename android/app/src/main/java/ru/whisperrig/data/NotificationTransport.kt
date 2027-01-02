package ru.whisperrig.data

import io.ktor.client.HttpClient
import io.ktor.client.plugins.websocket.webSocket
import io.ktor.client.request.header
import io.ktor.http.HttpHeaders
import io.ktor.websocket.Frame
import io.ktor.websocket.readText
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.channelFlow
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import kotlinx.coroutines.withTimeoutOrNull
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonObject

sealed interface NotificationStreamMessage {
    data object Connected : NotificationStreamMessage
    data class Event(val item: NotificationItem) : NotificationStreamMessage
    data class CallState(val frame: CallStateFrame) : NotificationStreamMessage
    data object Heartbeat : NotificationStreamMessage
}

interface NotificationTransport {
    fun stream(serverUrl: String, token: String, lastEventId: Long?): Flow<NotificationStreamMessage>
}

class InvalidCursorException(
    message: String = "Сервер отклонил last_event_id",
) : Exception(message)

sealed interface ParsedNotificationFrame {
    data class Event(val item: NotificationItem) : ParsedNotificationFrame
    data class CallState(val frame: CallStateFrame) : ParsedNotificationFrame
    data object Heartbeat : ParsedNotificationFrame
    data object Ignored : ParsedNotificationFrame
}

fun notificationWebSocketUrl(serverUrl: String, lastEventId: Long?): String {
    val base = webSocketUrl(serverUrl)
    return if (lastEventId != null) "$base?last_event_id=$lastEventId" else base
}

fun parseNotificationFrame(text: String, json: Json = WhisperRigJson): ParsedNotificationFrame {
    val payload = parseJsonObject(text) ?: return ParsedNotificationFrame.Ignored
    return when (payload.stringOrNull("type")) {
        "notification" -> parseNotificationPayload(payload, json)
            ?.let { ParsedNotificationFrame.Event(it) }
            ?: ParsedNotificationFrame.Ignored
        "call_state" -> parseCallStatePayload(payload, json)
            ?.let { ParsedNotificationFrame.CallState(it) }
            ?: ParsedNotificationFrame.Ignored
        "ping" -> ParsedNotificationFrame.Heartbeat
        else -> ParsedNotificationFrame.Ignored
    }
}

private fun parseNotificationPayload(payload: JsonObject, json: Json): NotificationItem? = runCatching {
    json.decodeFromJsonElement(NotificationItem.serializer(), payload)
}.getOrNull()

private fun parseCallStatePayload(payload: JsonObject, json: Json): CallStateFrame? = runCatching {
    val frame = json.decodeFromJsonElement(CallStateFrame.serializer(), payload)
    if (frame.callId > 0) frame else null
}.getOrNull()

/**
 * Долгоживущий WebSocket уведомлений. Сервер шлёт ping каждые ws_heartbeat_seconds и
 * закрывает соединение, если клиент не ответил pong; здесь же клиент периодически шлёт ping,
 * чтобы заметить молчащий или полуоткрытый сокет.
 */
class KtorNotificationTransport(
    private val client: HttpClient,
    private val json: Json = WhisperRigJson,
    private val pingIntervalMillis: Long = 25_000L,
    private val readTimeoutMillis: Long = 60_000L,
) : NotificationTransport {
    override fun stream(
        serverUrl: String,
        token: String,
        lastEventId: Long?,
    ): Flow<NotificationStreamMessage> = channelFlow {
        // У DefaultClientWebSocketSession есть своё свойство pingIntervalMillis (0), поэтому
        // интервалы берём в локальные значения до входа в сессию.
        val pingInterval = pingIntervalMillis
        val readTimeout = readTimeoutMillis
        val url = notificationWebSocketUrl(serverUrl, lastEventId)
        val emit: suspend (NotificationStreamMessage) -> Unit = { this@channelFlow.send(it) }
        try {
            client.webSocket(
                urlString = url,
                request = { header(HttpHeaders.Authorization, "Bearer $token") },
            ) {
                emit(NotificationStreamMessage.Connected)
                val pingJob = launch {
                    while (isActive) {
                        delay(pingInterval)
                        send(Frame.Text("""{"type":"ping"}"""))
                    }
                }
                try {
                    while (true) {
                        // Тишина дольше readTimeoutMillis означает мёртвое соединение.
                        val result = withTimeoutOrNull(readTimeout) { incoming.receiveCatching() }
                            ?: throw NetworkException("Сервер не отвечает")
                        val frame = result.getOrNull() ?: break
                        require(frame.data.size <= 4 * 1024 * 1024)
                        if (frame !is Frame.Text) continue
                        when (val parsed = parseNotificationFrame(frame.readText(), json)) {
                            is ParsedNotificationFrame.Event -> emit(NotificationStreamMessage.Event(parsed.item))
                            is ParsedNotificationFrame.CallState -> {
                                emit(NotificationStreamMessage.CallState(parsed.frame))
                            }
                            ParsedNotificationFrame.Heartbeat -> {
                                send(Frame.Text("""{"type":"pong"}"""))
                                emit(NotificationStreamMessage.Heartbeat)
                            }
                            ParsedNotificationFrame.Ignored -> Unit
                        }
                    }
                } finally {
                    pingJob.cancel()
                }
                val reason = closeReason.await()
                when (reason?.code) {
                    4401.toShort() -> throw UnauthorizedException()
                    4400.toShort() -> throw InvalidCursorException()
                }
            }
        } catch (e: CancellationException) {
            throw e
        } catch (e: UnauthorizedException) {
            throw e
        } catch (e: InvalidCursorException) {
            throw e
        } catch (e: ApiException) {
            throw e
        } catch (e: Exception) {
            throw NetworkException("Соединение потеряно", e)
        }
    }
}
