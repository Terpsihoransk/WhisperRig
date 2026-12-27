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
import ru.whisperrig.data.NetworkException
import ru.whisperrig.data.UnauthorizedException

class AgentsViewModelTest {
    @get:Rule
    val mainDispatcherRule = MainDispatcherRule()

    private val repository = FakeAgentsRepository()

    private fun viewModel() = AgentsViewModel(repository)

    @Test
    fun `start loads overview once and refresh recovers after error`() {
        val vm = viewModel()
        vm.start()
        vm.start()

        assertEquals(1, repository.overviewCalls)
        assertFalse(vm.state.value.loading)
        assertNull(vm.state.value.error)
        assertEquals("kate-developer", vm.state.value.overview?.agents?.first()?.name)

        repository.overviewHandler = { throw NetworkException("timeout") }
        vm.refreshOverview()
        assertEquals(DashboardError.Network, vm.state.value.error)
        assertNotNull(vm.state.value.overview)

        repository.overviewHandler = { ru.whisperrig.data.sampleAgentsOverview() }
        vm.refreshOverview()
        assertNull(vm.state.value.error)
        assertEquals(3, repository.overviewCalls)
    }

    @Test
    fun `agent skill file navigation and back stack`() {
        val vm = viewModel()
        vm.start()

        vm.openAgent("kate", "kate-developer")
        assertEquals("kate" to "kate-developer", repository.lastAgent)
        val agentRoute = vm.state.value.route as AgentsRoute.Agent
        assertEquals("kate-developer", agentRoute.name)
        assertEquals("Промпт разработчика", vm.state.value.agentDetail?.prompt)
        assertFalse(vm.state.value.detailLoading)

        vm.openSkill("kate", "developer-flow", AgentRef("kate", "kate-developer"))
        assertEquals("kate" to "developer-flow", repository.lastSkill)
        assertTrue(vm.state.value.route is AgentsRoute.Skill)
        assertEquals("# Разработка", vm.state.value.skillDetail?.content?.lines()?.first())

        vm.openFile("tdd.md")
        assertEquals(Triple("kate", "developer-flow", "tdd.md"), repository.lastFile)
        assertTrue(vm.state.value.route is AgentsRoute.File)
        assertEquals("# TDD", vm.state.value.fileContent?.content)
        assertNotNull(vm.state.value.skillDetail)

        vm.goBack()
        assertTrue(vm.state.value.route is AgentsRoute.Skill)
        assertNull(vm.state.value.fileContent)
        assertFalse(vm.state.value.detailLoading)

        vm.goBack()
        assertTrue(vm.state.value.route is AgentsRoute.Agent)
        assertEquals(2, repository.agentCalls)

        vm.goBack()
        assertEquals(AgentsRoute.Overview, vm.state.value.route)
        assertNull(vm.state.value.agentDetail)
    }

    @Test
    fun `detail error can be retried and unauthorized ends session`() {
        repository.agentHandler = { _, _ ->
            throw ApiException(404, "agent_not_found", "Агент не найден")
        }
        val vm = viewModel()
        vm.start()
        vm.openAgent("kate", "nobody")
        assertEquals(DashboardError.Server("Агент не найден"), vm.state.value.detailError)
        assertFalse(vm.state.value.detailLoading)

        repository.agentHandler = { environment, name ->
            AgentDetailResponseDtoFactory.build(environment, name)
        }
        vm.retryDetail()
        assertNull(vm.state.value.detailError)
        assertEquals("Промпт разработчика", vm.state.value.agentDetail?.prompt)

        repository.overviewHandler = { throw UnauthorizedException() }
        vm.refreshOverview()
        assertTrue(vm.state.value.sessionEnded)
    }
}

private object AgentDetailResponseDtoFactory {
    fun build(environment: String, name: String) =
        ru.whisperrig.data.AgentDetailResponseDto(
            environment = environment,
            agent = ru.whisperrig.data.AgentDetailDto(
                environment = environment,
                name = name,
                prompt = "Промпт разработчика",
            ),
        )
}
