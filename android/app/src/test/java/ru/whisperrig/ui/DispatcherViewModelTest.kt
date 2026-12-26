package ru.whisperrig.ui

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import ru.whisperrig.MainDispatcherRule
import ru.whisperrig.data.ApiException
import ru.whisperrig.data.DispatcherLogResponseDto
import ru.whisperrig.data.DISPATCHER_UNIT
import ru.whisperrig.data.NetworkException
import ru.whisperrig.data.UnauthorizedException

class DispatcherViewModelTest {
    @get:Rule
    val mainDispatcherRule = MainDispatcherRule()

    private val dispatcher = FakeDispatcherRepository()
    private val auth = SectionFakeAuth()

    private fun viewModel() = DispatcherViewModel(dispatcher, auth)

    @Test
    fun `start loads status once and refresh shows error then recovers`() {
        val vm = viewModel()
        vm.start()
        vm.start()

        assertEquals(1, dispatcher.statusCalls)
        assertEquals("WR-3", vm.state.value.status?.activeJobs?.single()?.issue)
        assertEquals("WR-2", vm.state.value.status?.lastJob?.issue)
        assertFalse(vm.state.value.loading)
        assertNull(vm.state.value.error)

        dispatcher.statusHandler = { throw NetworkException("timeout") }
        vm.refresh()
        assertEquals(DashboardError.Network, vm.state.value.error)
        assertNotNull(vm.state.value.status)

        dispatcher.statusHandler = { sampleDispatcherStatus() }
        vm.refresh()
        assertNull(vm.state.value.error)
        assertEquals(3, dispatcher.statusCalls)
    }

    @Test
    fun `action request uses dispatcher unit and confirm reloads status`() {
        val vm = viewModel()
        vm.start()

        vm.openAction("service.restart", "Перезапустить", "Перезапустить службу?")
        vm.requestConfirmation()
        assertEquals(Triple("service.restart", DISPATCHER_UNIT, null), dispatcher.lastRequest)
        assertEquals("conf-1", vm.state.value.pending?.confirmationId)

        vm.confirmAction()
        assertEquals("conf-1" to null, dispatcher.lastConfirm)
        assertTrue(vm.state.value.actionResult?.ok == true)
        assertEquals(2, dispatcher.statusCalls)
    }

    @Test
    fun `action error is shown and pending can be dismissed`() {
        dispatcher.requestHandler = { _, _, _ ->
            throw ApiException(403, "action_not_allowed", "Действие вне белого списка")
        }
        val vm = viewModel()
        vm.start()

        vm.openAction("service.stop", "Остановить", "desc")
        vm.requestConfirmation()
        assertEquals(
            DashboardError.Server("Действие вне белого списка"),
            vm.state.value.actionError,
        )
        assertNull(vm.state.value.dialog)

        dispatcher.requestHandler = { action, unit, container ->
            sampleConfirmation(action = action, unit = unit, container = container)
        }
        vm.openAction("service.stop", "Остановить", "desc")
        vm.requestConfirmation()
        vm.dismissPending()
        assertNull(vm.state.value.pending)
        assertEquals(0, dispatcher.confirmCalls)
    }

    @Test
    fun `open log passes name and lines and reload uses selected lines`() {
        val vm = viewModel()
        vm.start()

        vm.openLog("run-WR-3-developer.log")
        assertEquals("run-WR-3-developer.log" to 200, dispatcher.lastLogCall)
        assertEquals("run-WR-3-developer.log", vm.state.value.selectedLog)
        assertEquals(listOf("job-line"), vm.state.value.logData?.lines)
        assertFalse(vm.state.value.logLoading)

        vm.selectLogLines(500)
        vm.reloadLog()
        assertEquals("run-WR-3-developer.log" to 500, dispatcher.lastLogCall)

        dispatcher.logHandler = { name, _ ->
            DispatcherLogResponseDto(name = name, lines = emptyList(), error = "Лог не найден")
        }
        vm.reloadLog()
        assertEquals(DashboardError.Server("Лог не найден"), vm.state.value.logError)
    }

    @Test
    fun `unauthorized status and log responses end session`() {
        dispatcher.statusHandler = { throw UnauthorizedException() }
        val vm = viewModel()

        vm.start()

        assertTrue(vm.state.value.sessionEnded)
        assertEquals(1, auth.clearCalls)
        assertNull(auth.token)
    }
}
