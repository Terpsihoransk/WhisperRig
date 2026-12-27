package ru.whisperrig.data

import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.awaitCancellation
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.flow
import kotlinx.coroutines.flow.toList
import kotlinx.coroutines.launch
import kotlinx.coroutines.test.advanceTimeBy
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

private class FakeNotificationAuth : AuthRepository {
    override val defaultServerUrl: String = "https://example.com"
    var serverUrl: String = "https://example.com"
    var token: String? = "token-1"

    override fun currentServerUrl(): String = serverUrl
    override fun currentToken(): String? = token
    override suspend fun restore(): UserDto? = null
    override suspend fun login(
        serverUrl: String,
        username: String,
        password: String,
        deviceName: String,
        remember: Boolean,
    ): UserDto = error("not used")

    override suspend fun logout() = Unit
    override suspend fun clearSession() {
        token = null
    }
}

private class FakeNotificationStore : NotificationStore {
    var last: Long? = null
    val recent = mutableSetOf<Long>()
    var clearCalls = 0
    var enabledFlag = true

    override fun lastEventId(): Long? = last
    override fun isDuplicate(id: Long): Boolean = (last != null && id <= last!!) || id in recent
    override fun markDelivered(id: Long) {
        recent += id
        if (last == null || id > last!!) last = id
    }
    override fun clearCursor() {
        clearCalls += 1
        last = null
        recent.clear()
    }
    override fun isServiceEnabled(): Boolean = enabledFlag
    override fun setServiceEnabled(enabled: Boolean) {
        enabledFlag = enabled
    }
}

private class FakeNotificationTransport : NotificationTransport {
    data class Call(val serverUrl: String, val token: String, val lastEventId: Long?)

    val calls = mutableListOf<Call>()
    val streams = ArrayDeque<() -> Flow<NotificationStreamMessage>>()

    override fun stream(serverUrl: String, token: String, lastEventId: Long?): Flow<NotificationStreamMessage> {
        calls += Call(serverUrl, token, lastEventId)
        val next = streams.removeFirstOrNull()
        return if (next != null) next() else flow { awaitCancellation() }
    }
}

@OptIn(ExperimentalCoroutinesApi::class)
class NotificationRepositoryTest {
    private val auth = FakeNotificationAuth()
    private val store = FakeNotificationStore()
    private val transport = FakeNotificationTransport()

    private fun sampleItem(id: Long = 7) = NotificationItem(
        id = id,
        category = "service",
        kind = "alert",
        title = "Сервис недоступен",
        body = "Джарвис (jarvis-voice.service)",
    )

    @Test
    fun `stream reconnects with last event id and deduplicates redelivery`() = runTest {
        val item = sampleItem()
        transport.streams += {
            flow {
                emit(NotificationStreamMessage.Connected)
                emit(NotificationStreamMessage.Heartbeat)
                emit(NotificationStreamMessage.Event(item))
                emit(NotificationStreamMessage.Event(item))
            }
        }
        transport.streams += {
            flow {
                emit(NotificationStreamMessage.Connected)
                awaitCancellation()
            }
        }
        val repository = DefaultNotificationRepository(transport, auth, store, backoffMillis = listOf(1_000L))
        val events = mutableListOf<NotificationEvent>()
        val job = backgroundScope.launch { repository.stream().collect { events += it } }

        runCurrent()

        assertEquals(
            listOf(
                NotificationEvent.Connected,
                NotificationEvent.Delivered(item),
                NotificationEvent.Disconnected("Соединение закрыто"),
            ),
            events,
        )
        assertEquals(7L, store.lastEventId())
        assertEquals(listOf(FakeNotificationTransport.Call("https://example.com", "token-1", null)), transport.calls)

        advanceTimeBy(1_000)
        runCurrent()

        assertEquals(2, transport.calls.size)
        assertEquals(7L, transport.calls[1].lastEventId)
        assertEquals(NotificationEvent.Connected, events.last())

        job.cancel()
    }

    @Test
    fun `stream skips events at or below stored last event id`() = runTest {
        store.last = 10L
        transport.streams += {
            flow {
                emit(NotificationStreamMessage.Connected)
                emit(NotificationStreamMessage.Event(sampleItem(id = 9)))
                emit(NotificationStreamMessage.Event(sampleItem(id = 10)))
                awaitCancellation()
            }
        }
        val repository = DefaultNotificationRepository(transport, auth, store)

        val events = mutableListOf<NotificationEvent>()
        val job = backgroundScope.launch { repository.stream().collect { events += it } }
        runCurrent()

        assertEquals(listOf(NotificationEvent.Connected), events)
        assertEquals(10L, store.lastEventId())

        job.cancel()
    }

    @Test
    fun `stream applies exponential backoff when connection fails`() = runTest {
        transport.streams += { flow { throw NetworkException("timeout") } }
        transport.streams += { flow { throw NetworkException("timeout") } }
        transport.streams += { flow { awaitCancellation() } }
        val repository = DefaultNotificationRepository(
            transport,
            auth,
            store,
            backoffMillis = listOf(1_000L, 2_000L, 4_000L),
        )
        val events = mutableListOf<NotificationEvent>()
        val job = backgroundScope.launch { repository.stream().collect { events += it } }

        runCurrent()
        assertEquals(1, transport.calls.size)

        advanceTimeBy(999)
        runCurrent()
        assertEquals(1, transport.calls.size)

        advanceTimeBy(1)
        runCurrent()
        assertEquals(2, transport.calls.size)

        advanceTimeBy(1_999)
        runCurrent()
        assertEquals(2, transport.calls.size)

        advanceTimeBy(1)
        runCurrent()
        assertEquals(3, transport.calls.size)
        assertEquals(
            listOf(
                NotificationEvent.Disconnected("timeout"),
                NotificationEvent.Disconnected("timeout"),
            ),
            events,
        )

        job.cancel()
    }

    @Test
    fun `stream clears invalid cursor and reconnects without it`() = runTest {
        store.last = 42L
        val item = sampleItem(id = 50)
        transport.streams += { flow { throw InvalidCursorException() } }
        transport.streams += {
            flow {
                emit(NotificationStreamMessage.Event(item))
                awaitCancellation()
            }
        }
        val repository = DefaultNotificationRepository(transport, auth, store, backoffMillis = listOf(1_000L))
        val events = mutableListOf<NotificationEvent>()
        val job = backgroundScope.launch { repository.stream().collect { events += it } }

        runCurrent()
        assertEquals(1, store.clearCalls)
        assertNull(store.lastEventId())

        advanceTimeBy(1_000)
        runCurrent()

        assertEquals(2, transport.calls.size)
        assertNull(transport.calls[1].lastEventId)
        assertTrue(events.contains(NotificationEvent.Delivered(item)))
        assertEquals(50L, store.lastEventId())

        job.cancel()
    }

    @Test
    fun `stream resets backoff after invalid cursor`() = runTest {
        store.last = 42L
        transport.streams += { flow { throw NetworkException("timeout") } }
        transport.streams += { flow { throw InvalidCursorException() } }
        transport.streams += { flow { awaitCancellation() } }
        val repository = DefaultNotificationRepository(
            transport,
            auth,
            store,
            backoffMillis = listOf(1_000L, 2_000L),
        )
        val job = backgroundScope.launch { repository.stream().collect {} }

        runCurrent()
        advanceTimeBy(1_000)
        runCurrent()
        assertEquals(2, transport.calls.size)
        assertNull(store.lastEventId())

        advanceTimeBy(999)
        runCurrent()
        assertEquals(2, transport.calls.size)

        advanceTimeBy(1)
        runCurrent()
        assertEquals(3, transport.calls.size)

        job.cancel()
    }

    @Test
    fun `stream stops on unauthorized and does not reconnect`() = runTest {
        transport.streams += { flow { throw UnauthorizedException() } }
        val repository = DefaultNotificationRepository(transport, auth, store, backoffMillis = listOf(1_000L))

        val events = repository.stream().toList()

        assertEquals(listOf(NotificationEvent.Unauthorized), events)
        assertEquals(1, transport.calls.size)
        advanceTimeBy(5_000)
        runCurrent()
        assertEquals(1, transport.calls.size)
    }

    @Test
    fun `stream stops on api 401`() = runTest {
        transport.streams += { flow { throw ApiException(401, "unauthorized", "Сессия недействительна") } }
        val repository = DefaultNotificationRepository(transport, auth, store)

        val events = repository.stream().toList()

        assertEquals(listOf(NotificationEvent.Unauthorized), events)
        assertEquals(1, transport.calls.size)
    }

    @Test
    fun `stream without token reports unauthorized`() = runTest {
        auth.token = null
        val repository = DefaultNotificationRepository(transport, auth, store)

        val events = repository.stream().toList()

        assertEquals(listOf(NotificationEvent.Unauthorized), events)
        assertTrue(transport.calls.isEmpty())
    }
}
