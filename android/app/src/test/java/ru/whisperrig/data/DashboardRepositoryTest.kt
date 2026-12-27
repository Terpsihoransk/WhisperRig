package ru.whisperrig.data

import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.awaitCancellation
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.flow
import kotlinx.coroutines.flow.toList
import kotlinx.coroutines.launch
import kotlinx.coroutines.test.advanceTimeBy
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import ru.whisperrig.sampleDashboard

private class FakeAuthRepository : AuthRepository {
    override val defaultServerUrl: String = "https://example.com"
    var serverUrl: String = "https://example.com"
    var token: String? = "token-1"
    var clearCalls = 0

    override fun currentServerUrl(): String = serverUrl
    override fun currentToken(): String? = token
    override suspend fun restore(): UserDto? = null
    override suspend fun login(
        serverUrl: String,
        username: String,
        password: String,
        deviceName: String,
        remember: Boolean,
    ): UserDto = error("not used in this test")

    override suspend fun logout() = Unit
    override suspend fun clearSession() {
        clearCalls += 1
        token = null
    }
}

private class FakeDashboardTransport : DashboardTransport {
    val fetchCalls = mutableListOf<Pair<String, String>>()
    val streamCalls = mutableListOf<Pair<String, String>>()
    var fetchHandler: suspend (String, String) -> DashboardData = { _, _ -> sampleDashboard() }
    val streams = ArrayDeque<() -> Flow<DashboardMessage>>()

    override suspend fun fetchDashboard(serverUrl: String, token: String): DashboardData {
        fetchCalls += serverUrl to token
        return fetchHandler(serverUrl, token)
    }

    override fun stream(serverUrl: String, token: String): Flow<DashboardMessage> {
        streamCalls += serverUrl to token
        val next = streams.removeFirstOrNull()
        return if (next != null) next() else flow { awaitCancellation() }
    }
}

@OptIn(ExperimentalCoroutinesApi::class)
class DashboardRepositoryTest {
    private val auth = FakeAuthRepository()
    private val transport = FakeDashboardTransport()

    @Test
    fun `fetchSnapshot uses bearer token and returns data`() = runTest {
        val expected = sampleDashboard(generatedAt = "2026-12-27T01:08:00+07:00")
        transport.fetchHandler = { _, _ -> expected }
        val repository = DefaultDashboardRepository(transport, auth)

        val result = repository.fetchSnapshot()

        assertEquals(expected, result)
        assertEquals(listOf("https://example.com" to "token-1"), transport.fetchCalls)
    }

    @Test
    fun `fetchSnapshot maps 401 to unauthorized`() = runTest {
        transport.fetchHandler = { _, _ ->
            throw ApiException(401, "unauthorized", "Сессия недействительна или отозвана")
        }
        val repository = DefaultDashboardRepository(transport, auth)

        val error = runCatching { repository.fetchSnapshot() }.exceptionOrNull()

        assertTrue(error is UnauthorizedException)
    }

    @Test
    fun `fetchSnapshot propagates other server errors`() = runTest {
        transport.fetchHandler = { _, _ -> throw ApiException(503, "unavailable", "Сервер занят") }
        val repository = DefaultDashboardRepository(transport, auth)

        val error = runCatching { repository.fetchSnapshot() }.exceptionOrNull()

        assertTrue(error is ApiException)
        assertEquals(503, (error as ApiException).status)
        assertEquals("Сервер занят", error.message)
    }

    @Test
    fun `fetchSnapshot without token is unauthorized`() = runTest {
        auth.token = null
        val repository = DefaultDashboardRepository(transport, auth)

        val error = runCatching { repository.fetchSnapshot() }.exceptionOrNull()

        assertTrue(error is UnauthorizedException)
        assertTrue(transport.fetchCalls.isEmpty())
    }

    @Test
    fun `stream reconnects after disconnect and delivers live snapshot`() = runTest {
        val first = sampleDashboard(generatedAt = "2026-12-27T01:07:00+07:00")
        val second = sampleDashboard(generatedAt = "2026-12-27T01:07:02+07:00")
        transport.streams += {
            flow {
                emit(DashboardMessage.Snapshot(first))
                throw NetworkException("Соединение потеряно")
            }
        }
        transport.streams += {
            flow {
                emit(DashboardMessage.Snapshot(second))
                awaitCancellation()
            }
        }
        val repository = DefaultDashboardRepository(transport, auth, reconnectDelayMillis = 3_000)
        val events = mutableListOf<DashboardEvent>()
        val job = backgroundScope.launch { repository.stream().collect { events += it } }

        runCurrent()

        assertEquals(1, transport.streamCalls.size)
        assertEquals(
            listOf(
                DashboardEvent.Snapshot(first),
                DashboardEvent.Disconnected("Соединение потеряно"),
            ),
            events,
        )

        advanceTimeBy(2_999)
        runCurrent()
        assertEquals(1, transport.streamCalls.size)

        advanceTimeBy(1)
        runCurrent()
        assertEquals(2, transport.streamCalls.size)
        assertTrue(events.last() == DashboardEvent.Snapshot(second))

        job.cancel()
    }

    @Test
    fun `stream retries after server closes connection normally`() = runTest {
        transport.streams += { flow { emit(DashboardMessage.Snapshot(sampleDashboard())) } }
        val repository = DefaultDashboardRepository(transport, auth, reconnectDelayMillis = 3_000)
        val events = mutableListOf<DashboardEvent>()
        val job = backgroundScope.launch { repository.stream().collect { events += it } }

        runCurrent()

        assertTrue(events[1] is DashboardEvent.Disconnected)
        advanceTimeBy(3_000)
        runCurrent()
        assertEquals(2, transport.streamCalls.size)

        job.cancel()
    }

    @Test
    fun `stream forwards server error message`() = runTest {
        transport.streams += {
            flow {
                emit(DashboardMessage.ServerError("Не удалось собрать данные дашборда"))
                awaitCancellation()
            }
        }
        val repository = DefaultDashboardRepository(transport, auth)

        val event = repository.stream().first()

        assertEquals(DashboardEvent.UpdateError("Не удалось собрать данные дашборда"), event)
    }

    @Test
    fun `stream forwards notification frame from dashboard connection`() = runTest {
        val item = NotificationItem(
            id = 42,
            category = "service",
            kind = "alert",
            title = "Сервис недоступен",
            body = "Джарвис (jarvis-voice.service)",
        )
        transport.streams += {
            flow {
                emit(DashboardMessage.Notification(item))
                awaitCancellation()
            }
        }
        val repository = DefaultDashboardRepository(transport, auth)

        val event = repository.stream().first()

        assertEquals(DashboardEvent.Notification(item), event)
    }

    @Test
    fun `stream stops on unauthorized and does not reconnect`() = runTest {
        transport.streams += { flow { throw UnauthorizedException() } }
        val repository = DefaultDashboardRepository(transport, auth, reconnectDelayMillis = 3_000)

        val events = repository.stream().toList()

        assertEquals(listOf(DashboardEvent.Unauthorized), events)
        assertEquals(1, transport.streamCalls.size)
    }

    @Test
    fun `stream without token ends with unauthorized`() = runTest {
        auth.token = null
        val repository = DefaultDashboardRepository(transport, auth)

        val events = repository.stream().toList()

        assertEquals(listOf(DashboardEvent.Unauthorized), events)
        assertTrue(transport.streamCalls.isEmpty())
    }
}
