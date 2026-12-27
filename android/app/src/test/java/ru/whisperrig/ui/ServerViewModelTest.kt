package ru.whisperrig.ui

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
import ru.whisperrig.data.NetworkException
import ru.whisperrig.data.ServerLogsDto
import ru.whisperrig.data.UnauthorizedException
import ru.whisperrig.sampleDashboard

class ServerViewModelTest {
    @get:Rule
    val mainDispatcherRule = MainDispatcherRule()

    private val server = FakeServerRepository()
    private val dashboard = StubDashboardRepository()
    private val auth = SectionFakeAuth()

    private fun viewModel() = ServerViewModel(server, dashboard, auth)

    @Test
    fun `start loads snapshot catalog audit and logs once`() {
        val vm = viewModel()

        vm.start()
        vm.start()

        assertNotNull(vm.state.value.snapshot)
        assertEquals("Диспетчер YouTrack", vm.state.value.catalog?.units?.first()?.label)
        assertEquals(1, vm.state.value.audit.size)
        assertEquals(listOf("line-1", "line-2"), vm.state.value.logs?.lines)
        assertEquals("youtrack-dispatcher", vm.state.value.logUnit)
        assertEquals(200, vm.state.value.logLines)
        assertEquals("youtrack-dispatcher" to 200, server.lastLogsCall)
        assertFalse(vm.state.value.snapshotLoading)
        assertFalse(vm.state.value.catalogLoading)
        assertFalse(vm.state.value.logsLoading)
        assertEquals(1, dashboard.fetchCalls)
        assertEquals(1, server.catalogCalls)
        assertEquals(1, server.auditCalls)
    }

    @Test
    fun `snapshot network error shows network error and retry recovers`() {
        dashboard.fetchHandler = { throw NetworkException("timeout") }
        val vm = viewModel()

        vm.start()

        assertNull(vm.state.value.snapshot)
        assertEquals(DashboardError.Network, vm.state.value.snapshotError)
        assertFalse(vm.state.value.snapshotLoading)

        dashboard.fetchHandler = { sampleDashboard() }
        vm.refresh()

        assertNotNull(vm.state.value.snapshot)
        assertNull(vm.state.value.snapshotError)
        assertEquals(2, dashboard.fetchCalls)
    }

    @Test
    fun `catalog and audit errors are reported separately`() {
        server.catalogHandler = { throw ApiException(500, "server_error", "Сбой сервера") }
        server.auditHandler = { throw NetworkException("offline") }
        val vm = viewModel()

        vm.start()

        assertEquals(DashboardError.Server("Сбой сервера"), vm.state.value.catalogError)
        assertNull(vm.state.value.catalog)
        assertEquals(DashboardError.Network, vm.state.value.auditError)
        assertNotNull(vm.state.value.snapshot)
        assertFalse(vm.state.value.catalogLoading)
        assertFalse(vm.state.value.auditLoading)
    }

    @Test
    fun `action request confirm reloads snapshot and audit`() {
        val vm = viewModel()
        vm.start()

        vm.openAction("service.restart", "Перезапуск сервиса", "youtrack-dispatcher", "Перезапустить?")
        assertEquals("service.restart", vm.state.value.dialog?.action)

        vm.requestConfirmation()
        assertEquals(1, server.requestCalls)
        assertEquals(Triple("service.restart", "youtrack-dispatcher", null), server.lastRequest)
        assertNull(vm.state.value.dialog)
        assertEquals("conf-1", vm.state.value.pending?.confirmationId)
        assertEquals(2, server.auditCalls)

        vm.confirmAction()
        assertEquals(1, server.confirmCalls)
        assertEquals("conf-1" to null, server.lastConfirm)
        assertNull(vm.state.value.pending)
        assertTrue(vm.state.value.actionResult?.ok == true)
        assertEquals("Готово", vm.state.value.actionResult?.message)
        assertEquals(2, dashboard.fetchCalls)
        assertEquals(3, server.auditCalls)
        assertFalse(vm.state.value.actionBusy)
    }

    @Test
    fun `reboot confirmation requires word and trims it`() {
        server.requestHandler = { action, unit, container ->
            sampleConfirmation(action = action, unit = unit, container = container, requiresWord = true)
        }
        val vm = viewModel()
        vm.start()

        vm.openAction("server.reboot", "Перезагрузить сервер", null, "Перезагрузить?")
        vm.requestConfirmation()
        assertTrue(vm.state.value.pending?.requiresWord == true)

        vm.updateWord(" ПЕРЕЗАГРУЗИТЬ ")
        vm.confirmAction()

        assertEquals("conf-1" to "ПЕРЕЗАГРУЗИТЬ", server.lastConfirm)
    }

    @Test
    fun `action request error clears dialog and keeps audit refreshed`() {
        server.requestHandler = { _, _, _ ->
            throw ApiException(403, "action_not_allowed", "Действие не входит в белый список")
        }
        val vm = viewModel()
        vm.start()

        vm.openAction("bad.action", "Плохое", null, "desc")
        vm.requestConfirmation()

        assertNull(vm.state.value.dialog)
        assertNull(vm.state.value.pending)
        assertEquals(
            DashboardError.Server("Действие не входит в белый список"),
            vm.state.value.actionError,
        )
        assertFalse(vm.state.value.actionBusy)
        assertEquals(2, server.auditCalls)
    }

    @Test
    fun `confirm error shows error and closes pending`() {
        server.confirmHandler = { _, _ ->
            throw ApiException(400, "confirmation_expired", "Срок подтверждения истёк")
        }
        val vm = viewModel()
        vm.start()
        vm.openAction("service.restart", "Перезапустить", "youtrack-dispatcher", "desc")
        vm.requestConfirmation()

        vm.confirmAction()

        assertNull(vm.state.value.pending)
        assertEquals(DashboardError.Server("Срок подтверждения истёк"), vm.state.value.actionError)
        assertEquals(1, dashboard.fetchCalls)
        assertEquals(3, server.auditCalls)
    }

    @Test
    fun `dismiss dialog and pending cancel without requests`() {
        val vm = viewModel()
        vm.start()

        vm.openAction("service.restart", "Перезапустить", "youtrack-dispatcher", "desc")
        vm.dismissDialog()
        assertNull(vm.state.value.dialog)

        vm.openAction("service.restart", "Перезапустить", "youtrack-dispatcher", "desc")
        vm.requestConfirmation()
        vm.dismissPending()
        assertNull(vm.state.value.pending)
        assertEquals(0, server.confirmCalls)
    }

    @Test
    fun `logs select unit lines and error states`() = runTest {
        val vm = viewModel()
        vm.start()

        vm.selectLogUnit("jarvis-voice")
        assertNull(vm.state.value.logs)
        assertNull(vm.state.value.logsError)
        vm.selectLogLines(500)
        server.logsHandler = { unit, _ ->
            ServerLogsDto(unit = unit, label = "Джарвис", lines = listOf("jarvis-line"))
        }
        vm.loadLogs()

        assertEquals("jarvis-voice" to 500, server.lastLogsCall)
        assertEquals(listOf("jarvis-line"), vm.state.value.logs?.lines)
        assertNull(vm.state.value.logsError)

        server.logsHandler = { unit, _ ->
            ServerLogsDto(unit = unit, label = "Джарвис", lines = emptyList(), error = "Нет journalctl")
        }
        vm.loadLogs()
        assertEquals(DashboardError.Server("Нет journalctl"), vm.state.value.logsError)
    }

    @Test
    fun `unauthorized response ends session and clears token`() {
        server.catalogHandler = { throw UnauthorizedException() }
        val vm = viewModel()

        vm.start()

        assertTrue(vm.state.value.sessionEnded)
        assertEquals(1, auth.clearCalls)
        assertNull(auth.token)
    }

    @Test
    fun `unauthorized during confirm ends session`() {
        server.confirmHandler = { _, _ -> throw UnauthorizedException() }
        val vm = viewModel()
        vm.start()
        vm.openAction("service.restart", "Перезапустить", "youtrack-dispatcher", "desc")
        vm.requestConfirmation()

        vm.confirmAction()

        assertTrue(vm.state.value.sessionEnded)
        assertEquals(1, auth.clearCalls)
        assertFalse(vm.state.value.actionBusy)
    }
}
