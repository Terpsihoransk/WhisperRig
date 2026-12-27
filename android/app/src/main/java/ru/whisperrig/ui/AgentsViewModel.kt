package ru.whisperrig.ui

import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import ru.whisperrig.data.AgentDetailDto
import ru.whisperrig.data.AgentSkillDetailDto
import ru.whisperrig.data.AgentSkillFileContentDto
import ru.whisperrig.data.AgentsOverviewDto
import ru.whisperrig.data.AgentsRepository
import ru.whisperrig.data.UnauthorizedException

data class AgentRef(val environment: String, val name: String)

sealed interface AgentsRoute {
    data object Overview : AgentsRoute
    data class Agent(val environment: String, val name: String) : AgentsRoute
    data class Skill(
        val environment: String,
        val name: String,
        val backAgent: AgentRef? = null,
    ) : AgentsRoute

    data class File(
        val environment: String,
        val skill: String,
        val path: String,
        val back: Skill,
    ) : AgentsRoute
}

data class AgentsUiState(
    val loading: Boolean = true,
    val refreshing: Boolean = false,
    val overview: AgentsOverviewDto? = null,
    val error: DashboardError? = null,
    val route: AgentsRoute = AgentsRoute.Overview,
    val detailLoading: Boolean = false,
    val detailError: DashboardError? = null,
    val agentDetail: AgentDetailDto? = null,
    val skillDetail: AgentSkillDetailDto? = null,
    val fileContent: AgentSkillFileContentDto? = null,
    val sessionEnded: Boolean = false,
)

class AgentsViewModel(
    private val agents: AgentsRepository,
) : ViewModel() {
    private val _state = MutableStateFlow(AgentsUiState())
    val state: StateFlow<AgentsUiState> = _state
    private var started = false
    private var detailRequestId = 0

    fun start() {
        if (started) return
        started = true
        viewModelScope.launch { loadOverview(initial = true) }
    }

    fun refreshOverview() {
        val current = _state.value
        if (current.loading || current.refreshing || current.sessionEnded) return
        viewModelScope.launch { loadOverview(initial = false) }
    }

    fun openAgent(environment: String, name: String) {
        if (_state.value.sessionEnded) return
        _state.update {
            it.copy(
                route = AgentsRoute.Agent(environment, name),
                detailLoading = true,
                detailError = null,
                agentDetail = null,
                skillDetail = null,
                fileContent = null,
            )
        }
        loadAgent(environment, name)
    }

    fun openSkill(environment: String, name: String, backAgent: AgentRef? = null) {
        if (_state.value.sessionEnded) return
        _state.update {
            it.copy(
                route = AgentsRoute.Skill(environment, name, backAgent),
                detailLoading = true,
                detailError = null,
                skillDetail = null,
                fileContent = null,
            )
        }
        loadSkill(environment, name)
    }

    fun openFile(path: String) {
        val current = _state.value
        val route = current.route as? AgentsRoute.Skill ?: return
        if (current.sessionEnded) return
        _state.update {
            it.copy(
                route = AgentsRoute.File(route.environment, route.name, path, route),
                detailLoading = true,
                detailError = null,
                fileContent = null,
            )
        }
        loadFile(route.environment, route.name, path)
    }

    fun goBack() {
        val current = _state.value
        when (val route = current.route) {
            AgentsRoute.Overview -> Unit
            is AgentsRoute.Agent -> {
                detailRequestId += 1
                _state.update {
                    it.copy(
                        route = AgentsRoute.Overview,
                        detailLoading = false,
                        detailError = null,
                        agentDetail = null,
                    )
                }
            }
            is AgentsRoute.Skill -> {
                if (route.backAgent != null) {
                    openAgent(route.backAgent.environment, route.backAgent.name)
                } else {
                    detailRequestId += 1
                    _state.update {
                        it.copy(
                            route = AgentsRoute.Overview,
                            detailLoading = false,
                            detailError = null,
                            skillDetail = null,
                        )
                    }
                }
            }
            is AgentsRoute.File -> {
                detailRequestId += 1
                _state.update {
                    it.copy(
                        route = route.back,
                        detailLoading = false,
                        detailError = null,
                        fileContent = null,
                    )
                }
            }
        }
    }

    fun retryDetail() {
        val current = _state.value
        if (current.detailLoading || current.sessionEnded) return
        when (val route = current.route) {
            AgentsRoute.Overview -> Unit
            is AgentsRoute.Agent -> {
                _state.update { it.copy(detailLoading = true, detailError = null) }
                loadAgent(route.environment, route.name)
            }
            is AgentsRoute.Skill -> {
                _state.update { it.copy(detailLoading = true, detailError = null) }
                loadSkill(route.environment, route.name)
            }
            is AgentsRoute.File -> {
                _state.update { it.copy(detailLoading = true, detailError = null) }
                loadFile(route.environment, route.skill, route.path)
            }
        }
    }

    fun consumeSessionEnded() {
        _state.update { it.copy(sessionEnded = false) }
    }

    private suspend fun loadOverview(initial: Boolean) {
        _state.update {
            if (initial) {
                it.copy(loading = true, error = null)
            } else {
                it.copy(refreshing = true, error = null)
            }
        }
        try {
            val overview = agents.fetchOverview()
            _state.update {
                it.copy(
                    loading = false,
                    refreshing = false,
                    overview = overview,
                    error = null,
                )
            }
        } catch (e: CancellationException) {
            throw e
        } catch (e: UnauthorizedException) {
            endSession()
        } catch (e: Exception) {
            _state.update {
                it.copy(loading = false, refreshing = false, error = exceptionToError(e))
            }
        }
    }

    private fun loadAgent(environment: String, name: String) {
        val requestId = ++detailRequestId
        viewModelScope.launch {
            try {
                val response = agents.fetchAgent(environment, name)
                if (requestId != detailRequestId) return@launch
                _state.update {
                    it.copy(
                        detailLoading = false,
                        detailError = null,
                        agentDetail = response.agent,
                    )
                }
            } catch (e: CancellationException) {
                throw e
            } catch (e: UnauthorizedException) {
                endSession()
            } catch (e: Exception) {
                if (requestId != detailRequestId) return@launch
                _state.update {
                    it.copy(detailLoading = false, detailError = exceptionToError(e))
                }
            }
        }
    }

    private fun loadSkill(environment: String, name: String) {
        val requestId = ++detailRequestId
        viewModelScope.launch {
            try {
                val response = agents.fetchSkill(environment, name)
                if (requestId != detailRequestId) return@launch
                _state.update {
                    it.copy(
                        detailLoading = false,
                        detailError = null,
                        skillDetail = response.skill,
                    )
                }
            } catch (e: CancellationException) {
                throw e
            } catch (e: UnauthorizedException) {
                endSession()
            } catch (e: Exception) {
                if (requestId != detailRequestId) return@launch
                _state.update {
                    it.copy(detailLoading = false, detailError = exceptionToError(e))
                }
            }
        }
    }

    private fun loadFile(environment: String, skill: String, path: String) {
        val requestId = ++detailRequestId
        viewModelScope.launch {
            try {
                val response = agents.fetchSkillFile(environment, skill, path)
                if (requestId != detailRequestId) return@launch
                _state.update {
                    it.copy(
                        detailLoading = false,
                        detailError = null,
                        fileContent = response.file,
                    )
                }
            } catch (e: CancellationException) {
                throw e
            } catch (e: UnauthorizedException) {
                endSession()
            } catch (e: Exception) {
                if (requestId != detailRequestId) return@launch
                _state.update {
                    it.copy(detailLoading = false, detailError = exceptionToError(e))
                }
            }
        }
    }

    private fun endSession() {
        detailRequestId += 1
        _state.update {
            it.copy(
                loading = false,
                refreshing = false,
                detailLoading = false,
                sessionEnded = true,
            )
        }
    }
}
