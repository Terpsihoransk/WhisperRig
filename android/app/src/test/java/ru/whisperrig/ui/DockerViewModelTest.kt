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
import ru.whisperrig.data.DockerContainersResponseDto
import ru.whisperrig.data.DockerLogsDto
import ru.whisperrig.data.NetworkException
import ru.whisperrig.data.UnauthorizedException

class DockerViewModelTest {
    @get:Rule
    val mainDispatcherRule = MainDispatcherRule()

    private val docker = FakeDockerRepository()
    private val auth = SectionFakeAuth()

    private fun viewModel() = DockerViewModel(docker, auth)

    @Test
    fun `start loads containers selects first and is idempotent`() {
        val vm = viewModel()

        vm.start()
        vm.start()

        assertEquals(2, vm.state.value.containers?.size)
        assertEquals("youtrack", vm.state.value.selectedName)
        assertEquals(1, docker.containersCalls)
        assertFalse(vm.state.value.containersLoading)
        assertNull(vm.state.value.error)
    }

    @Test
    fun `docker error response on initial load keeps list null and retry recovers`() {
        docker.containersHandler = {
            DockerContainersResponseDto(error = "Docker недоступен", containers = emptyList())
        }
        val vm = viewModel()

        vm.start()

        assertEquals(DashboardError.Server("Docker недоступен"), vm.state.value.error)
        assertNull(vm.state.value.containers)
        assertNull(vm.state.value.selectedName)

        docker.containersHandler = { DockerContainersResponseDto(containers = sampleContainers()) }
        vm.refresh()

        assertNull(vm.state.value.error)
        assertEquals(2, vm.state.value.containers?.size)
        assertEquals("youtrack", vm.state.value.selectedName)
    }

    @Test
    fun `network error on initial load is stored`() {
        docker.containersHandler = { throw NetworkException("offline") }
        val vm = viewModel()

        vm.start()

        assertEquals(DashboardError.Network, vm.state.value.error)
        assertNull(vm.state.value.containers)
        assertFalse(vm.state.value.containersLoading)
    }

    @Test
    fun `refresh error keeps previously loaded containers and selection`() {
        val vm = viewModel()
        vm.start()
        vm.selectContainer("redis")

        docker.containersHandler = {
            DockerContainersResponseDto(error = "Docker недоступен", containers = emptyList())
        }
        vm.refresh()

        assertEquals(DashboardError.Server("Docker недоступен"), vm.state.value.error)
        assertEquals(2, vm.state.value.containers?.size)
        assertEquals("redis", vm.state.value.selectedName)
        assertFalse(vm.state.value.refreshing)

        docker.containersHandler = { throw NetworkException("offline") }
        vm.refresh()

        assertEquals(DashboardError.Network, vm.state.value.error)
        assertEquals(2, vm.state.value.containers?.size)
        assertEquals("redis", vm.state.value.selectedName)
        assertFalse(vm.state.value.refreshing)
    }

    @Test
    fun `select container resets logs and loads logs with selected lines`() {
        val vm = viewModel()
        vm.start()
        vm.selectContainer("redis")
        assertEquals("redis", vm.state.value.selectedName)

        vm.selectLogLines(100)
        docker.logsHandler = { container, _ -> DockerLogsDto(container = container, lines = listOf("redis-line")) }
        vm.loadLogs()

        assertEquals("redis" to 100, docker.lastLogsCall)
        assertEquals(listOf("redis-line"), vm.state.value.logs?.lines)
        assertNull(vm.state.value.logsError)

        docker.logsHandler = { container, _ ->
            DockerLogsDto(container = container, lines = emptyList(), error = "Нет прав")
        }
        vm.loadLogs()
        assertEquals(DashboardError.Server("Нет прав"), vm.state.value.logsError)
    }

    @Test
    fun `action uses selected container and confirm reloads containers`() {
        val vm = viewModel()
        vm.start()
        vm.selectContainer("redis")

        vm.openAction("docker.start", "Запустить", "Запустить контейнер «redis»?")
        assertEquals("redis", vm.state.value.dialog?.container)

        vm.requestConfirmation()
        assertEquals(Triple("docker.start", null, "redis"), docker.lastRequest)
        assertEquals("conf-1", vm.state.value.pending?.confirmationId)
        assertNull(vm.state.value.dialog)

        vm.confirmAction()
        assertEquals("conf-1" to null, docker.lastConfirm)
        assertTrue(vm.state.value.actionResult?.ok == true)
        assertNull(vm.state.value.pending)
        assertEquals(2, docker.containersCalls)
        assertEquals("redis", vm.state.value.selectedName)
    }

    @Test
    fun `action request error and cancel pending work`() {
        docker.requestHandler = { _, _, _ ->
            throw ApiException(403, "container_not_allowed", "Контейнер вне белого списка")
        }
        val vm = viewModel()
        vm.start()

        vm.openAction("docker.stop", "Остановить", "desc")
        vm.requestConfirmation()
        assertEquals(
            DashboardError.Server("Контейнер вне белого списка"),
            vm.state.value.actionError,
        )
        assertNull(vm.state.value.dialog)

        docker.requestHandler = { action, unit, container ->
            sampleConfirmation(action = action, unit = unit, container = container)
        }
        vm.openAction("docker.stop", "Остановить", "desc")
        vm.requestConfirmation()
        assertNotNull(vm.state.value.pending)
        vm.dismissPending()
        assertNull(vm.state.value.pending)
        assertEquals(0, docker.confirmCalls)
    }

    @Test
    fun `unauthorized ends session`() {
        docker.containersHandler = { throw UnauthorizedException() }
        val vm = viewModel()

        vm.start()

        assertTrue(vm.state.value.sessionEnded)
        assertEquals(1, auth.clearCalls)
        assertNull(auth.token)
    }
}
