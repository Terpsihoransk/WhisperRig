package ru.whisperrig.ui

import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableSharedFlow
import kotlinx.coroutines.flow.onStart
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import ru.whisperrig.MainDispatcherRule
import ru.whisperrig.data.ApiException
import ru.whisperrig.data.AuthRepository
import ru.whisperrig.data.DashboardData
import ru.whisperrig.data.DashboardEvent
import ru.whisperrig.data.DashboardRepository
import ru.whisperrig.data.NetworkException
import ru.whisperrig.data.NotificationItem
import ru.whisperrig.data.NotificationStore
import ru.whisperrig.data.UnauthorizedException
import ru.whisperrig.data.UserDto
import ru.whisperrig.notifications.NotificationDelivery
import ru.whisperrig.sampleDashboard

private class FakeAuth : AuthRepository {
    override val defaultServerUrl: String = "https://example.com"
    var token: String? = "token-1"
    var clearCalls = 0
    var logoutCalls = 0

    override fun currentServerUrl(): String = "https://example.com"
    override fun currentToken(): String? = token
    override suspend fun restore(): UserDto? = null
    override suspend fun login(
        serverUrl: String,
        username: String,
        password: String,
        deviceName: String,
        remember: Boolean,
    ): UserDto = error("not used")

    override suspend fun logout() {
        logoutCalls += 1
        token = null
    }

    override suspend fun clearSession() {
        clearCalls += 1
        token = null
    }
}

private class FakeDashboardRepository : DashboardRepository {
    var fetchCalls = 0
    var streamCollections = 0
    var fetchHandler: suspend () -> DashboardData = { sampleDashboard() }
    val events = MutableSharedFlow<DashboardEvent>(extraBufferCapacity = 16)

    override suspend fun fetchSnapshot(): DashboardData {
        fetchCalls += 1
        return fetchHandler()
    }

    override fun stream(): Flow<DashboardEvent> = events.onStart { streamCollections += 1 }
}

private class InMemoryNotificationStore : NotificationStore {
    var last: Long? = null
    val recent = mutableSetOf<Long>()

    override fun lastEventId(): Long? = last
    override fun isDuplicate(id: Long): Boolean = (last != null && id <= last!!) || id in recent
    override fun markDelivered(id: Long) {
        recent += id
        if (last == null || id > last!!) last = id
    }
    override fun clearCursor() {
        last = null
        recent.clear()
    }
    override fun isServiceEnabled(): Boolean = true
    override fun setServiceEnabled(enabled: Boolean) = Unit
}

private class ClaimingDelivery(private val store: NotificationStore) : NotificationDelivery {
    val shown = mutableListOf<NotificationItem>()

    override fun deliver(item: NotificationItem): Boolean {
        if (!store.claimDelivery(item.id)) return false
        shown += item
        return true
    }
}

class DashboardViewModelTest {
    @get:Rule
    val mainDispatcherRule = MainDispatcherRule()

    private val repository = FakeDashboardRepository()
    private val auth = FakeAuth()

    private fun viewModel() = DashboardViewModel(repository, auth)

    @Test
    fun `start loads snapshot and applies live updates`() {
        val first = sampleDashboard(generatedAt = "2026-12-27T01:07:00+07:00")
        val second = sampleDashboard(generatedAt = "2026-12-27T01:07:02+07:00")
        val third = sampleDashboard(generatedAt = "2026-12-27T01:07:05+07:00")
        repository.fetchHandler = { first }
        val vm = viewModel()

        vm.start()

        assertEquals(1, repository.fetchCalls)
        assertEquals(1, repository.streamCollections)
        assertEquals(first, vm.state.value.data)
        assertEquals(ConnectionState.Online, vm.state.value.connection)
        assertFalse(vm.state.value.loading)
        assertNull(vm.state.value.error)

        repository.events.tryEmit(DashboardEvent.Snapshot(second))
        assertEquals(second, vm.state.value.data)
        assertEquals(ConnectionState.Online, vm.state.value.connection)

        repository.events.tryEmit(DashboardEvent.Disconnected("Соединение потеряно"))
        assertEquals(ConnectionState.Reconnecting, vm.state.value.connection)
        assertEquals(second, vm.state.value.data)

        repository.events.tryEmit(DashboardEvent.Snapshot(third))
        assertEquals(third, vm.state.value.data)
        assertEquals(ConnectionState.Online, vm.state.value.connection)
    }

    @Test
    fun `notification event from dashboard connection is delivered and not duplicated`() {
        val store = InMemoryNotificationStore()
        val delivery = ClaimingDelivery(store)
        val vm = DashboardViewModel(repository, auth, delivery)
        vm.start()
        val item = NotificationItem(id = 42, category = "service", title = "Сервис недоступен")

        repository.events.tryEmit(DashboardEvent.Notification(item))
        repository.events.tryEmit(DashboardEvent.Notification(item))

        assertEquals(listOf(item), delivery.shown)
        assertTrue(store.isDuplicate(item.id))
        assertEquals(42L, store.lastEventId())
    }

    @Test
    fun `start is idempotent`() {
        val vm = viewModel()

        vm.start()
        vm.start()

        assertEquals(1, repository.fetchCalls)
        assertEquals(1, repository.streamCollections)
    }

    @Test
    fun `initial network error shows error and retry recovers`() {
        repository.fetchHandler = { throw NetworkException("timeout") }
        val vm = viewModel()

        vm.start()
        repository.events.tryEmit(DashboardEvent.Disconnected("timeout"))

        assertFalse(vm.state.value.loading)
        assertNull(vm.state.value.data)
        assertEquals(DashboardError.Network, vm.state.value.error)
        assertEquals(ConnectionState.Reconnecting, vm.state.value.connection)

        val recovered = sampleDashboard(generatedAt = "2026-12-27T01:07:10+07:00")
        repository.fetchHandler = { recovered }
        vm.refresh()

        assertEquals(recovered, vm.state.value.data)
        assertNull(vm.state.value.error)
        assertEquals(ConnectionState.Online, vm.state.value.connection)
    }

    @Test
    fun `server error while online is shown and next snapshot clears it`() {
        val first = sampleDashboard(generatedAt = "2026-12-27T01:07:00+07:00")
        val second = sampleDashboard(generatedAt = "2026-12-27T01:07:02+07:00")
        repository.fetchHandler = { first }
        val vm = viewModel()
        vm.start()

        repository.events.tryEmit(DashboardEvent.UpdateError("Не удалось собрать данные дашборда"))

        assertEquals(DashboardError.Server("Не удалось собрать данные дашборда"), vm.state.value.error)
        assertEquals(ConnectionState.Online, vm.state.value.connection)
        assertNotNull(vm.state.value.data)

        repository.events.tryEmit(DashboardEvent.Snapshot(second))
        assertNull(vm.state.value.error)
        assertEquals(second, vm.state.value.data)
    }

    @Test
    fun `server error on fetch keeps server message`() {
        repository.fetchHandler = { throw ApiException(503, "unavailable", "Сервер занят") }
        val vm = viewModel()

        vm.start()

        assertEquals(DashboardError.Server("Сервер занят"), vm.state.value.error)
        assertFalse(vm.state.value.loading)
    }

    @Test
    fun `unauthorized fetch clears session and ends dashboard`() {
        repository.fetchHandler = { throw UnauthorizedException() }
        val vm = viewModel()

        vm.start()

        assertTrue(vm.state.value.sessionEnded)
        assertEquals(1, auth.clearCalls)
        assertNull(auth.token)
    }

    @Test
    fun `unauthorized stream clears session and ends dashboard`() {
        val vm = viewModel()
        vm.start()

        repository.events.tryEmit(DashboardEvent.Unauthorized)

        assertTrue(vm.state.value.sessionEnded)
        assertEquals(1, auth.clearCalls)
        assertNull(auth.token)
    }

    @Test
    fun `logout calls repository auth and ends session`() {
        val vm = viewModel()
        vm.start()

        vm.logout()

        assertEquals(1, auth.logoutCalls)
        assertTrue(vm.state.value.sessionEnded)
        assertFalse(vm.state.value.loggingOut)
    }

    @Test
    fun `refresh with existing data sets refreshing flag`() = runTest {
        val first = sampleDashboard(generatedAt = "2026-12-27T01:07:00+07:00")
        val second = sampleDashboard(generatedAt = "2026-12-27T01:07:10+07:00")
        val deferred = CompletableDeferred<DashboardData>()
        var call = 0
        repository.fetchHandler = {
            call += 1
            if (call == 1) first else deferred.await()
        }
        val vm = viewModel()
        vm.start()
        assertEquals(first, vm.state.value.data)

        vm.refresh()

        assertTrue(vm.state.value.refreshing)
        assertFalse(vm.state.value.loading)

        deferred.complete(second)
        mainDispatcherRule.dispatcher.scheduler.advanceUntilIdle()

        assertFalse(vm.state.value.refreshing)
        assertEquals(second, vm.state.value.data)
        assertEquals(ConnectionState.Online, vm.state.value.connection)
    }
}
