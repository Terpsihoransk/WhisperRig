package ru.whisperrig.data

import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.flow
import kotlinx.coroutines.isActive
import kotlinx.serialization.json.JsonObject

sealed interface OpenCodeEvent {
    data object Connected : OpenCodeEvent
    data class Disconnected(val message: String?) : OpenCodeEvent
    data class Event(val type: String, val data: JsonObject) : OpenCodeEvent
    data class StreamError(val message: String) : OpenCodeEvent
    data object Unauthorized : OpenCodeEvent
}

interface OpenCodeRepository {
    suspend fun fetchProjects(): OcProjectsResponseDto
    suspend fun fetchSessions(projectId: String): List<OcSessionDto>
    suspend fun createSession(
        projectId: String,
        agent: String?,
        model: OcModelRefDto?,
    ): OcSessionDto

    suspend fun fetchMessages(sessionId: String): List<OcMessageDto>
    suspend fun sendPrompt(
        sessionId: String,
        text: String,
        attachments: List<OcPromptAttachmentBody>,
    )

    suspend fun interrupt(sessionId: String): Boolean
    suspend fun updateSettings(
        sessionId: String,
        agent: String? = null,
        model: OcModelRefDto? = null,
    )

    suspend fun fetchAgents(): List<OcAgentDto>
    suspend fun fetchModels(): List<OcModelDto>
    suspend fun fetchPermissions(sessionId: String): List<OcPermissionDto>
    suspend fun replyPermission(sessionId: String, requestId: String, decision: String)
    suspend fun subscribe(sessionId: String)
    suspend fun unsubscribe(sessionId: String)
    fun streamEvents(): Flow<OpenCodeEvent>
}

class DefaultOpenCodeRepository(
    private val api: WhisperRigApi,
    private val streamTransport: OpenCodeStreamTransport,
    private val auth: AuthRepository,
    private val reconnectDelayMillis: Long = 3_000L,
) : OpenCodeRepository {
    override suspend fun fetchProjects(): OcProjectsResponseDto = auth.authorized { url, token ->
        api.fetchOpenCodeProjects(url, token)
    }

    override suspend fun fetchSessions(projectId: String): List<OcSessionDto> =
        auth.authorized { url, token ->
            api.fetchOpenCodeSessions(url, token, projectId).sessions
        }

    override suspend fun createSession(
        projectId: String,
        agent: String?,
        model: OcModelRefDto?,
    ): OcSessionDto = auth.authorized { url, token ->
        api.createOpenCodeSession(
            url,
            token,
            OcSessionCreateBody(projectId = projectId, agent = agent, model = model),
        ).session
    }

    override suspend fun fetchMessages(sessionId: String): List<OcMessageDto> =
        auth.authorized { url, token ->
            api.fetchOpenCodeMessages(url, token, sessionId).messages
        }

    override suspend fun sendPrompt(
        sessionId: String,
        text: String,
        attachments: List<OcPromptAttachmentBody>,
    ) {
        auth.authorized { url, token ->
            api.sendOpenCodePrompt(
                url,
                token,
                sessionId,
                OcPromptBody(text = text, attachments = attachments.ifEmpty { null }),
            )
        }
    }

    override suspend fun interrupt(sessionId: String): Boolean = auth.authorized { url, token ->
        api.interruptOpenCodeSession(url, token, sessionId).interrupted
    }

    override suspend fun updateSettings(
        sessionId: String,
        agent: String?,
        model: OcModelRefDto?,
    ) {
        auth.authorized { url, token ->
            api.updateOpenCodeSession(
                url,
                token,
                sessionId,
                OcSessionSettingsBody(agent = agent, model = model),
            )
        }
    }

    override suspend fun fetchAgents(): List<OcAgentDto> = auth.authorized { url, token ->
        api.fetchOpenCodeAgents(url, token).agents
    }

    override suspend fun fetchModels(): List<OcModelDto> = auth.authorized { url, token ->
        api.fetchOpenCodeModels(url, token).models
    }

    override suspend fun fetchPermissions(sessionId: String): List<OcPermissionDto> =
        auth.authorized { url, token ->
            api.fetchOpenCodePermissions(url, token, sessionId).permissions
        }

    override suspend fun replyPermission(sessionId: String, requestId: String, decision: String) {
        auth.authorized { url, token ->
            api.replyOpenCodePermission(
                url,
                token,
                sessionId,
                requestId,
                OcPermissionReplyBody(decision = decision),
            )
        }
    }

    override suspend fun subscribe(sessionId: String) {
        auth.authorized { url, token ->
            api.subscribeOpenCodeSession(url, token, sessionId)
        }
    }

    override suspend fun unsubscribe(sessionId: String) {
        auth.authorized { url, token ->
            api.unsubscribeOpenCodeSession(url, token, sessionId)
        }
    }

    override fun streamEvents(): Flow<OpenCodeEvent> = flow {
        while (currentCoroutineContext().isActive) {
            val token = auth.currentToken()
            if (token.isNullOrBlank()) {
                emit(OpenCodeEvent.Unauthorized)
                return@flow
            }
            try {
                streamTransport.stream(auth.currentServerUrl(), token).collect { message ->
                    when (message) {
                        OpenCodeStreamMessage.Connected -> emit(OpenCodeEvent.Connected)
                        is OpenCodeStreamMessage.Event -> emit(
                            OpenCodeEvent.Event(message.type, message.data),
                        )
                        is OpenCodeStreamMessage.StreamError -> emit(
                            OpenCodeEvent.StreamError(message.message),
                        )
                    }
                }
                emit(OpenCodeEvent.Disconnected("Соединение закрыто"))
            } catch (e: CancellationException) {
                throw e
            } catch (e: UnauthorizedException) {
                emit(OpenCodeEvent.Unauthorized)
                return@flow
            } catch (e: ApiException) {
                if (e.status == 401) {
                    emit(OpenCodeEvent.Unauthorized)
                    return@flow
                }
                emit(OpenCodeEvent.Disconnected(e.message))
            } catch (e: Exception) {
                emit(OpenCodeEvent.Disconnected(e.message))
            }
            delay(reconnectDelayMillis)
        }
    }
}
