package ru.whisperrig.data

import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.flow
import kotlinx.coroutines.flow.take
import kotlinx.coroutines.flow.toList
import kotlinx.coroutines.test.runTest
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

private class FakeOpenCodeStreamTransport : OpenCodeStreamTransport {
    val calls = mutableListOf<Pair<String, String>>()
    val streams = ArrayDeque<() -> Flow<OpenCodeStreamMessage>>()

    override fun stream(serverUrl: String, token: String): Flow<OpenCodeStreamMessage> {
        calls += serverUrl to token
        val next = streams.removeFirstOrNull()
        return next?.invoke() ?: flow { }
    }
}

class OpenCodeRepositoryTest {
    private val api = FakeWhisperRigApi()
    private val auth = RepoFakeAuth()
    private val transport = FakeOpenCodeStreamTransport()

    private fun repository(reconnectDelayMillis: Long = 3_000L) =
        DefaultOpenCodeRepository(api, transport, auth, reconnectDelayMillis)

    @Test
    fun `repository passes url token ids and bodies`() = runTest {
        val repo = repository()

        val projects = repo.fetchProjects()
        assertEquals("alice", projects.username)
        assertEquals("https://example.test", api.lastUrl)
        assertEquals("tok-1", api.lastToken)

        val sessions = repo.fetchSessions("prj-1")
        assertEquals("prj-1", api.lastOcProjectId)
        assertEquals("ses_abc", sessions.single().id)

        val created = repo.createSession("prj-1", "alice-developer", OcModelRefDto("p", "m"))
        assertEquals("ses_created", created.id)
        assertEquals(
            OcSessionCreateBody(
                projectId = "prj-1",
                agent = "alice-developer",
                model = OcModelRefDto("p", "m"),
            ),
            api.lastOcCreateBody,
        )

        val messages = repo.fetchMessages("ses_abc")
        assertEquals("ses_abc", api.lastOcSessionId)
        assertEquals(listOf("msg_1", "msg_2"), messages.map { it.id })

        repo.sendPrompt(
            "ses_abc",
            "Привет",
            listOf(OcPromptAttachmentBody("probe.txt", "text/plain", "YWJj")),
        )
        assertEquals("ses_abc", api.lastOcPrompt?.first)
        assertEquals("Привет", api.lastOcPrompt?.second?.text)
        assertEquals("probe.txt", api.lastOcPrompt?.second?.attachments?.single()?.name)

        assertTrue(repo.interrupt("ses_abc"))

        repo.replyPermission("ses_abc", "per_1", "allow")
        assertEquals("ses_abc", api.lastOcPermissionReply?.first)
        assertEquals("per_1", api.lastOcPermissionReply?.second)
        assertEquals("allow", api.lastOcPermissionReply?.third?.decision)

        repo.updateSettings("ses_abc", agent = "alice-developer")
        assertEquals("alice-developer", api.lastOcSettings?.second?.agent)

        assertEquals("Developer", repo.fetchAgents().single().name)
        assertEquals("Model One", repo.fetchModels().single().name)
        assertEquals(listOf("per_1"), repo.fetchPermissions("ses_abc").map { it.id })

        repo.subscribe("ses_abc")
        assertEquals("ses_abc", api.lastOcSubscribe)
        repo.unsubscribe("ses_abc")
        assertEquals("ses_abc", api.lastOcUnsubscribe)
    }

    @Test
    fun `repository maps 401 and missing token to unauthorized`() = runTest {
        api.ocError = ApiException(401, "unauthorized", "Токен отозван")
        val repo = repository()
        val error = runCatching { repo.fetchProjects() }.exceptionOrNull()
        assertTrue(error is UnauthorizedException)
        assertEquals("Токен отозван", error?.message)

        auth.token = null
        api.ocError = null
        val missing = runCatching { repo.fetchProjects() }.exceptionOrNull()
        assertTrue(missing is UnauthorizedException)

        auth.token = "tok-2"
        api.ocError = ApiException(502, "opencode_unavailable", "Экземпляр недоступен")
        val serverError = runCatching { repo.fetchProjects() }.exceptionOrNull()
        assertTrue(serverError is ApiException)
        assertEquals(502, (serverError as ApiException).status)
    }

    @Test
    fun `stream reconnects after normal close and forwards events`() = runTest {
        val data = JsonObject(mapOf("sessionID" to JsonPrimitive("ses_abc"), "delta" to JsonPrimitive("x")))
        transport.streams += {
            flow {
                emit(OpenCodeStreamMessage.Connected)
                emit(OpenCodeStreamMessage.Event("session.text.delta", data))
                emit(OpenCodeStreamMessage.StreamError("Поток оборван"))
            }
        }
        transport.streams += {
            flow { emit(OpenCodeStreamMessage.Connected) }
        }
        val repo = repository(reconnectDelayMillis = 1_000L)

        val events = repo.streamEvents().take(5).toList()

        assertEquals(
            listOf(
                OpenCodeEvent.Connected,
                OpenCodeEvent.Event("session.text.delta", data),
                OpenCodeEvent.StreamError("Поток оборван"),
                OpenCodeEvent.Disconnected("Соединение закрыто"),
                OpenCodeEvent.Connected,
            ),
            events,
        )
        assertEquals(2, transport.calls.size)
    }

    @Test
    fun `stream stops on unauthorized without reconnect`() = runTest {
        transport.streams += {
            flow {
                emit(OpenCodeStreamMessage.Connected)
                throw UnauthorizedException("Токен отозван")
            }
        }
        val repo = repository()

        val events = repo.streamEvents().toList()

        assertEquals(
            listOf(OpenCodeEvent.Connected, OpenCodeEvent.Unauthorized),
            events,
        )
        assertEquals(1, transport.calls.size)
    }

    @Test
    fun `stream without token ends with unauthorized`() = runTest {
        auth.token = null
        val events = repository().streamEvents().toList()

        assertEquals(listOf(OpenCodeEvent.Unauthorized), events)
        assertTrue(transport.calls.isEmpty())
    }

    @Test
    fun `stream retries after network error`() = runTest {
        transport.streams += { flow { throw NetworkException("offline") } }
        transport.streams += { flow { emit(OpenCodeStreamMessage.Connected) } }
        val repo = repository(reconnectDelayMillis = 1_000L)

        val events = repo.streamEvents().take(2).toList()

        assertEquals(
            listOf(
                OpenCodeEvent.Disconnected("offline"),
                OpenCodeEvent.Connected,
            ),
            events,
        )
        assertEquals(2, transport.calls.size)
    }
}
