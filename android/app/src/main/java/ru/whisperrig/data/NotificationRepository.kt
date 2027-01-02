package ru.whisperrig.data

import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.flow
import kotlinx.coroutines.isActive

sealed interface NotificationEvent {
    data object Connected : NotificationEvent
    data class Disconnected(val message: String?) : NotificationEvent
    data class Delivered(val item: NotificationItem) : NotificationEvent
    data class CallState(val frame: CallStateFrame) : NotificationEvent
    data object Unauthorized : NotificationEvent
}

interface NotificationRepository {
    fun stream(): Flow<NotificationEvent>
}

/**
 * Постоянный поток уведомлений: переподключение с экспоненциальной задержкой,
 * повторная доставка по last_event_id и отбрасывание уже показанных id.
 */
class DefaultNotificationRepository(
    private val transport: NotificationTransport,
    private val auth: AuthRepository,
    private val store: NotificationStore,
    private val backoffMillis: List<Long> = DEFAULT_BACKOFF_MILLIS,
) : NotificationRepository {
    override fun stream(): Flow<NotificationEvent> = flow {
        var attempt = 0
        while (currentCoroutineContext().isActive) {
            val token = auth.currentToken()
            if (token.isNullOrBlank()) {
                emit(NotificationEvent.Unauthorized)
                return@flow
            }
            try {
                transport.stream(auth.currentServerUrl(), token, store.lastEventId()).collect { message ->
                    when (message) {
                        NotificationStreamMessage.Connected -> {
                            attempt = 0
                            emit(NotificationEvent.Connected)
                        }
                        NotificationStreamMessage.Heartbeat -> Unit
                        is NotificationStreamMessage.CallState -> {
                            emit(NotificationEvent.CallState(message.frame))
                        }
                        is NotificationStreamMessage.Event -> {
                            val item = message.item
                            if (!store.isDuplicate(item.id)) {
                                emit(NotificationEvent.Delivered(item))
                                store.markDelivered(item.id)
                            }
                        }
                    }
                }
                emit(NotificationEvent.Disconnected("Соединение закрыто"))
            } catch (e: CancellationException) {
                throw e
            } catch (e: UnauthorizedException) {
                emit(NotificationEvent.Unauthorized)
                return@flow
            } catch (e: InvalidCursorException) {
                // Испорченный курсор не должен навсегда блокировать доставку.
                store.clearCursor()
                attempt = 0
                emit(NotificationEvent.Disconnected(e.message))
            } catch (e: ApiException) {
                if (e.status == 401) {
                    emit(NotificationEvent.Unauthorized)
                    return@flow
                }
                emit(NotificationEvent.Disconnected(e.message))
            } catch (e: Exception) {
                emit(NotificationEvent.Disconnected(e.message))
            }
            val delayMillis = backoffMillis[attempt.coerceAtMost(backoffMillis.lastIndex)]
            attempt += 1
            delay(delayMillis)
        }
    }

    companion object {
        val DEFAULT_BACKOFF_MILLIS: List<Long> = listOf(1_000L, 2_000L, 4_000L, 8_000L, 16_000L, 32_000L, 60_000L)
    }
}
