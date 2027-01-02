package ru.whisperrig.data

import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.flow
import kotlinx.coroutines.isActive

sealed interface DashboardEvent {
    data class Snapshot(val data: DashboardData) : DashboardEvent
    data class Disconnected(val message: String?) : DashboardEvent
    data class UpdateError(val message: String) : DashboardEvent
    data class Notification(val item: NotificationItem) : DashboardEvent
    data class CallState(val frame: CallStateFrame) : DashboardEvent
    data object Unauthorized : DashboardEvent
}

interface DashboardRepository {
    suspend fun fetchSnapshot(): DashboardData
    fun stream(): Flow<DashboardEvent>
}

class DefaultDashboardRepository(
    private val transport: DashboardTransport,
    private val auth: AuthRepository,
    private val reconnectDelayMillis: Long = 3_000L,
) : DashboardRepository {
    override suspend fun fetchSnapshot(): DashboardData {
        val token = auth.currentToken() ?: throw UnauthorizedException()
        return try {
            transport.fetchDashboard(auth.currentServerUrl(), token)
        } catch (e: UnauthorizedException) {
            throw e
        } catch (e: ApiException) {
            if (e.status == 401) throw UnauthorizedException(e.message)
            throw e
        }
    }

    override fun stream(): Flow<DashboardEvent> = flow {
        while (currentCoroutineContext().isActive) {
            val token = auth.currentToken()
            if (token.isNullOrBlank()) {
                emit(DashboardEvent.Unauthorized)
                return@flow
            }
            try {
                transport.stream(auth.currentServerUrl(), token).collect { message ->
                    when (message) {
                        is DashboardMessage.Snapshot -> emit(DashboardEvent.Snapshot(message.data))
                        is DashboardMessage.ServerError -> emit(DashboardEvent.UpdateError(message.message))
                        is DashboardMessage.Notification -> emit(DashboardEvent.Notification(message.item))
                        is DashboardMessage.CallState -> emit(DashboardEvent.CallState(message.frame))
                        DashboardMessage.Heartbeat -> Unit
                    }
                }
                emit(DashboardEvent.Disconnected("Соединение закрыто"))
            } catch (e: CancellationException) {
                throw e
            } catch (e: UnauthorizedException) {
                emit(DashboardEvent.Unauthorized)
                return@flow
            } catch (e: ApiException) {
                if (e.status == 401) {
                    emit(DashboardEvent.Unauthorized)
                    return@flow
                }
                emit(DashboardEvent.Disconnected(e.message))
            } catch (e: Exception) {
                emit(DashboardEvent.Disconnected(e.message))
            }
            delay(reconnectDelayMillis)
        }
    }
}
