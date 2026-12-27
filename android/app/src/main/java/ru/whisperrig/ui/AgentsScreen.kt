@file:OptIn(ExperimentalLayoutApi::class)

package ru.whisperrig.ui

import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.selection.SelectionContainer
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.ArrowBack
import androidx.compose.material.icons.filled.Refresh
import androidx.compose.material3.Button
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import ru.whisperrig.R
import ru.whisperrig.data.AgentActivity
import ru.whisperrig.data.AgentDetailDto
import ru.whisperrig.data.AgentEnvironmentDto
import ru.whisperrig.data.AgentJobDto
import ru.whisperrig.data.AgentRecentRunDto
import ru.whisperrig.data.AgentRoleDto
import ru.whisperrig.data.AgentSkillDetailDto
import ru.whisperrig.data.AgentSkillFileContentDto
import ru.whisperrig.data.AgentSkillSummaryDto
import ru.whisperrig.data.AgentSummaryDto
import ru.whisperrig.data.AgentsOverviewDto
import ru.whisperrig.data.agentActivity
import ru.whisperrig.data.agentRoleLabel
import ru.whisperrig.data.formatBytes
import ru.whisperrig.data.formatMillisDateTime
import ru.whisperrig.data.formatServerDateTime
import ru.whisperrig.data.shortAgentName
import ru.whisperrig.ui.theme.MonoTextStyle
import ru.whisperrig.ui.theme.WhisperTheme

private val SKILL_CATEGORY_ORDER = listOf("flow", "design", "project", "service", "other")

@Composable
fun AgentsScreen(
    state: AgentsUiState,
    username: String,
    onStart: () -> Unit,
    onRefresh: () -> Unit,
    onOpenAgent: (String, String) -> Unit,
    onOpenSkill: (String, String, AgentRef?) -> Unit,
    onOpenFile: (String) -> Unit,
    onBack: () -> Unit,
    onRetryDetail: () -> Unit,
) {
    LaunchedEffect(Unit) { onStart() }
    Column(
        modifier = Modifier
            .fillMaxSize()
            .background(MaterialTheme.colorScheme.background),
    ) {
        val route = state.route
        if (route is AgentsRoute.Overview) {
            SectionTopBar(
                title = stringResource(R.string.agents_title),
                badge = state.overview?.let { overview ->
                    { CountBadge(stringResource(R.string.agents_jobs_badge, overview.activeJobs.size)) }
                },
            ) {
                if (state.refreshing) {
                    CircularProgressIndicator(
                        modifier = Modifier.width(20.dp).height(20.dp),
                        strokeWidth = 2.dp,
                    )
                    Spacer(Modifier.width(8.dp))
                }
                IconButton(
                    onClick = onRefresh,
                    enabled = !state.refreshing && !state.loading,
                    modifier = Modifier.heightIn(min = 48.dp),
                ) {
                    Icon(
                        imageVector = Icons.Filled.Refresh,
                        contentDescription = stringResource(R.string.common_refresh),
                    )
                }
            }
            AgentsOverviewContent(
                state = state,
                username = username,
                onRefresh = onRefresh,
                onOpenAgent = onOpenAgent,
                onOpenSkill = onOpenSkill,
            )
        } else {
            val title = when (route) {
                is AgentsRoute.Agent -> route.name
                is AgentsRoute.Skill -> route.name
                is AgentsRoute.File -> route.path
                AgentsRoute.Overview -> ""
            }
            val kind = when (route) {
                is AgentsRoute.Agent -> stringResource(R.string.agents_kind_agent)
                is AgentsRoute.Skill -> stringResource(R.string.agents_kind_skill)
                is AgentsRoute.File -> stringResource(R.string.agents_kind_file)
                AgentsRoute.Overview -> ""
            }
            AgentsDetailTopBar(title = title, subtitle = kind, onBack = onBack)
            AgentsDetailContent(
                state = state,
                username = username,
                onOpenAgent = onOpenAgent,
                onOpenSkill = onOpenSkill,
                onOpenFile = onOpenFile,
                onRetry = onRetryDetail,
            )
        }
    }
}

@Composable
private fun AgentsDetailTopBar(title: String, subtitle: String, onBack: () -> Unit) {
    Row(
        modifier = Modifier
            .fillMaxWidth()
            .heightIn(min = 56.dp)
            .padding(start = 4.dp, end = 16.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        IconButton(
            onClick = onBack,
            modifier = Modifier.size(48.dp),
        ) {
            Icon(
                imageVector = Icons.AutoMirrored.Filled.ArrowBack,
                contentDescription = stringResource(R.string.common_back),
            )
        }
        Spacer(Modifier.width(4.dp))
        Column(modifier = Modifier.weight(1f)) {
            Text(
                text = title,
                style = MaterialTheme.typography.titleLarge,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
            )
            Text(
                text = subtitle,
                style = MaterialTheme.typography.labelMedium,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
            )
        }
    }
}

@Composable
private fun AgentsOverviewContent(
    state: AgentsUiState,
    username: String,
    onRefresh: () -> Unit,
    onOpenAgent: (String, String) -> Unit,
    onOpenSkill: (String, String, AgentRef?) -> Unit,
) {
    val overview = state.overview
    Column(
        modifier = Modifier
            .fillMaxSize()
            .verticalScroll(rememberScrollState())
            .padding(start = 16.dp, end = 16.dp, top = 8.dp, bottom = 24.dp),
        verticalArrangement = Arrangement.spacedBy(12.dp),
    ) {
        when {
            overview != null -> {
                state.error?.let { ErrorBanner(it) }
                OverviewHero(overview)
                if (overview.warnings.isNotEmpty()) {
                    WarningsCard(overview.warnings)
                }
                ActiveJobsCard(overview.activeJobs) { environment, name ->
                    onOpenAgent(environment, name)
                }
                val primaryEnv = overview.environments.firstOrNull { it.id == username }
                    ?: overview.environments.firstOrNull()
                overview.environments.forEach { env ->
                    EnvironmentCard(
                        env = env,
                        overview = overview,
                        isOwn = env.id == username,
                        onOpenAgent = onOpenAgent,
                    )
                }
                AgentsCatalogCard(
                    overview = overview,
                    initialEnv = (overview.environments.firstOrNull { it.id == username }
                        ?: overview.environments.firstOrNull())?.id ?: "kate",
                    onOpenAgent = onOpenAgent,
                    onOpenSkill = { env, name -> onOpenSkill(env, name, null) },
                )
                PipelineCard(overview, onOpenAgent)
                SkillsCard(
                    overview = overview,
                    primaryEnv = primaryEnv?.id ?: "kate",
                    onOpenSkill = { env, name -> onOpenSkill(env, name, null) },
                )
                RunsCard(overview, onOpenAgent)
                Text(
                    text = stringResource(R.string.agents_footnote),
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
            }
            state.error != null -> SectionCard {
                Column {
                    ErrorBanner(state.error)
                    Spacer(Modifier.height(12.dp))
                    Button(
                        onClick = onRefresh,
                        enabled = !state.loading && !state.refreshing,
                        shape = MaterialTheme.shapes.large,
                        modifier = Modifier.heightIn(min = 48.dp),
                    ) { Text(stringResource(R.string.common_retry)) }
                }
            }
            else -> SectionCard {
                Row(verticalAlignment = Alignment.CenterVertically) {
                    CircularProgressIndicator(
                        modifier = Modifier.width(18.dp).height(18.dp),
                        strokeWidth = 2.dp,
                    )
                    Spacer(Modifier.width(8.dp))
                    Text(
                        text = stringResource(R.string.agents_loading),
                        style = MaterialTheme.typography.bodyMedium,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                }
            }
        }
    }
}

@Composable
private fun OverviewHero(overview: AgentsOverviewDto) {
    val active = overview.activeJobs.size
    SectionCard {
        Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
            Text(
                text = stringResource(R.string.agents_hero_title),
                style = MaterialTheme.typography.headlineSmall,
                fontWeight = FontWeight.SemiBold,
                color = MaterialTheme.colorScheme.primary,
            )
            Text(
                text = if (active > 0) {
                    stringResource(R.string.agents_active_jobs_lede, active)
                } else {
                    stringResource(R.string.agents_no_active_jobs_lede)
                },
                style = MaterialTheme.typography.bodyMedium,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
            )
            Text(
                text = stringResource(R.string.agents_read_only_hint),
                style = MaterialTheme.typography.labelMedium,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
            )
            Text(
                text = stringResource(
                    R.string.agents_snapshot,
                    formatServerDateTime(overview.generatedAt),
                ),
                style = MonoTextStyle,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
            )
            Text(
                text = stringResource(R.string.agents_meta_snapshot_hint),
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
            )
        }
    }
}

@Composable
private fun WarningsCard(warnings: List<String>) {
    SectionCard {
        Column {
            Text(
                text = stringResource(R.string.agents_warnings_title),
                style = MaterialTheme.typography.titleMedium,
            )
            Spacer(Modifier.height(6.dp))
            warnings.forEach { warning ->
                Text(
                    text = warning,
                    style = MaterialTheme.typography.bodySmall,
                    color = WhisperTheme.statusColors.warn,
                    modifier = Modifier.padding(vertical = 2.dp),
                )
            }
        }
    }
}

@Composable
private fun ActiveJobsCard(jobs: List<AgentJobDto>, onOpenAgent: (String, String) -> Unit) {
    if (jobs.isEmpty()) return
    SectionCard {
        Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
            Text(
                text = stringResource(R.string.agents_active_jobs_title),
                style = MaterialTheme.typography.titleMedium,
            )
            jobs.forEach { job ->
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(8.dp),
                ) {
                    Box(
                        modifier = Modifier
                            .size(8.dp)
                            .clip(CircleShape)
                            .background(MaterialTheme.colorScheme.primary),
                    )
                    Column(modifier = Modifier.weight(1f)) {
                        Text(
                            text = listOfNotNull(job.issue, job.role).joinToString(" · ").ifBlank { "—" },
                            style = MaterialTheme.typography.bodyMedium,
                        )
                        if (!job.agent.isNullOrBlank()) {
                            Text(
                                text = job.agent.orEmpty(),
                                style = MonoTextStyle,
                                color = MaterialTheme.colorScheme.onSurfaceVariant,
                            )
                        }
                    }
                    if (!job.agent.isNullOrBlank()) {
                        Tag(stringResource(R.string.agents_run_now), MaterialTheme.colorScheme.primary)
                    }
                }
            }
        }
    }
}

@Composable
private fun EnvironmentCard(
    env: AgentEnvironmentDto,
    overview: AgentsOverviewDto,
    isOwn: Boolean,
    onOpenAgent: (String, String) -> Unit,
) {
    val agents = remember(overview.agents, env.id) {
        val roleOrder = overview.roles.map { it.key }
        val roleAgentOrder = overview.roles.flatMap { role -> role.envAgents[env.id]?.let { listOf(it) } ?: emptyList() }
        overview.agents
            .filter { it.environment == env.id }
            .sortedWith(
                compareBy<AgentSummaryDto> {
                    val index = roleAgentOrder.indexOf(it.name)
                    if (index >= 0) index else roleOrder.size
                }.thenBy { it.name.lowercase() },
            )
    }
    SectionCard {
        Column(verticalArrangement = Arrangement.spacedBy(10.dp)) {
            Row(
                modifier = Modifier.fillMaxWidth(),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(8.dp),
            ) {
                Text(
                    text = env.title,
                    style = MaterialTheme.typography.titleLarge,
                    modifier = Modifier.weight(1f),
                )
                if (isOwn) Tag(stringResource(R.string.agents_own_env), MaterialTheme.colorScheme.primary)
            }
            Text(
                text = stringResource(R.string.agents_env_counts, env.agentCount, env.skillCount),
                style = MaterialTheme.typography.labelMedium,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
            )
            FlowRow(
                horizontalArrangement = Arrangement.spacedBy(8.dp),
                verticalArrangement = Arrangement.spacedBy(8.dp),
            ) {
                agents.forEach { agent ->
                    val activity = agentActivity(agent.name, overview.activeJobs, overview.lastJob)
                    AgentPill(
                        text = shortAgentName(agent.name, env.id),
                        activity = activity,
                        selected = false,
                        onClick = { onOpenAgent(env.id, agent.name) },
                    )
                }
            }
        }
    }
}

private data class AgentCatalogGroup(
    val title: String,
    val agents: List<AgentSummaryDto>,
)

@Composable
private fun AgentsCatalogCard(
    overview: AgentsOverviewDto,
    initialEnv: String,
    onOpenAgent: (String, String) -> Unit,
    onOpenSkill: (String, String) -> Unit,
) {
    val envIds = overview.environments.map { it.id }
    val fallbackEnv = overview.environments.firstOrNull()?.id ?: initialEnv
    var selectedEnv by rememberSaveable { mutableStateOf(initialEnv) }
    val env = overview.environments.firstOrNull { it.id == selectedEnv }
        ?: overview.environments.firstOrNull()
    val activeEnv = env?.id ?: fallbackEnv
    val envTitle = env?.title ?: activeEnv
    val envById = overview.environments.associateBy { it.id }
    val roleOrder = overview.roles.withIndex().associate { (index, role) -> role.key to index }
    val envAgents = overview.agents.filter { it.environment == activeEnv }
    val sorter = Comparator<AgentSummaryDto> { a, b ->
        val orderA = a.role?.let { roleOrder[it] } ?: 999
        val orderB = b.role?.let { roleOrder[it] } ?: 999
        if (orderA != orderB) orderA - orderB else a.name.lowercase().compareTo(b.name.lowercase())
    }
    val groups = buildList {
        val primary = envAgents.filter { it.name.startsWith("$activeEnv-") }.sortedWith(sorter)
        if (primary.isNotEmpty()) {
            add(AgentCatalogGroup(primaryTitle(envTitle), primary))
        }
        envIds.filter { it != activeEnv }.forEach { otherId ->
            val other = envAgents.filter { it.name.startsWith("$otherId-") }.sortedWith(sorter)
            if (other.isNotEmpty()) {
                add(AgentCatalogGroup(primaryTitle(envById[otherId]?.title ?: otherId), other))
            }
        }
        val service = envAgents.filter { agent ->
            envIds.none { envId -> agent.name.startsWith("$envId-") }
        }.sortedWith(sorter)
        if (service.isNotEmpty()) {
            add(AgentCatalogGroup(stringResource(R.string.agents_group_service), service))
        }
    }
    SectionCard {
        Column(verticalArrangement = Arrangement.spacedBy(10.dp)) {
            Text(
                text = stringResource(R.string.agents_catalog_title),
                style = MaterialTheme.typography.titleLarge,
            )
            Text(
                text = stringResource(R.string.agents_catalog_lede),
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
            )
            FlowRow(
                horizontalArrangement = Arrangement.spacedBy(8.dp),
                verticalArrangement = Arrangement.spacedBy(8.dp),
            ) {
                overview.environments.forEach { item ->
                    val selected = item.id == activeEnv
                    Surface(
                        onClick = { selectedEnv = item.id },
                        shape = RoundedCornerShape(6.dp),
                        color = if (selected) {
                            MaterialTheme.colorScheme.primaryContainer
                        } else {
                            MaterialTheme.colorScheme.surfaceContainerHigh
                        },
                        contentColor = if (selected) {
                            MaterialTheme.colorScheme.onPrimaryContainer
                        } else {
                            MaterialTheme.colorScheme.onSurface
                        },
                        modifier = Modifier.heightIn(min = 44.dp),
                    ) {
                        Text(
                            text = stringResource(R.string.agents_catalog_env_tab, item.title, item.agentCount),
                            style = MaterialTheme.typography.labelMedium,
                            modifier = Modifier.padding(horizontal = 12.dp, vertical = 8.dp),
                        )
                    }
                }
            }
            groups.forEach { group ->
                Text(
                    text = "${group.title} · ${group.agents.size}",
                    style = MaterialTheme.typography.labelMedium,
                    color = MaterialTheme.colorScheme.primary,
                )
                group.agents.forEachIndexed { index, agent ->
                    Column(verticalArrangement = Arrangement.spacedBy(6.dp)) {
                        Row(
                            modifier = Modifier
                                .fillMaxWidth()
                                .heightIn(min = 44.dp)
                                .clickable { onOpenAgent(activeEnv, agent.name) },
                            verticalAlignment = Alignment.CenterVertically,
                            horizontalArrangement = Arrangement.spacedBy(8.dp),
                        ) {
                            Text(
                                text = agent.name,
                                style = MonoTextStyle.copy(fontWeight = FontWeight.Medium),
                                color = MaterialTheme.colorScheme.primary,
                                modifier = Modifier.weight(1f),
                            )
                        }
                        FlowRow(
                            horizontalArrangement = Arrangement.spacedBy(6.dp),
                            verticalArrangement = Arrangement.spacedBy(6.dp),
                        ) {
                            agent.skills.forEach { skillName ->
                                LinkPill(skillName) { onOpenSkill(activeEnv, skillName) }
                            }
                            if (agent.role != null) {
                                Tag(stringResource(R.string.agents_project_note))
                            }
                            if (agent.skills.isEmpty() && agent.role == null) {
                                Text(
                                    text = "—",
                                    style = MaterialTheme.typography.bodySmall,
                                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                                )
                            }
                        }
                        Text(
                            text = agent.access,
                            style = MaterialTheme.typography.bodySmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                        )
                    }
                    if (index < group.agents.lastIndex) {
                        HorizontalDivider(color = MaterialTheme.colorScheme.outlineVariant)
                    }
                }
            }
        }
    }
}

@Composable
private fun primaryTitle(title: String): String = stringResource(R.string.agents_group_pipeline, title)

@Composable
private fun PipelineCard(overview: AgentsOverviewDto, onOpenAgent: (String, String) -> Unit) {
    val activeRoles = overview.activeJobs.mapNotNull { it.role }.toSet()
    SectionCard {
        Column(verticalArrangement = Arrangement.spacedBy(10.dp)) {
            Row(
                modifier = Modifier.fillMaxWidth(),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                Text(
                    text = stringResource(R.string.agents_section_pipeline),
                    style = MaterialTheme.typography.titleMedium,
                    modifier = Modifier.weight(1f),
                )
                Text(
                    text = if (overview.activeJobs.isNotEmpty()) {
                        stringResource(R.string.agents_pipeline_active)
                    } else {
                        stringResource(R.string.agents_pipeline_no_active)
                    },
                    style = MaterialTheme.typography.labelMedium,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
            }
            if (overview.roles.isEmpty()) {
                Text(
                    text = stringResource(R.string.agents_pipeline_unavailable),
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
            }
            overview.roles.forEach { role ->
                PipelineRoleRow(
                    role = role,
                    active = role.key in activeRoles,
                    agents = overview.agents.filter { it.name in role.agents },
                    onOpenAgent = onOpenAgent,
                )
            }
        }
    }
}

@Composable
private fun PipelineRoleRow(
    role: AgentRoleDto,
    active: Boolean,
    agents: List<AgentSummaryDto>,
    onOpenAgent: (String, String) -> Unit,
) {
    val accent = MaterialTheme.colorScheme.primary
    val flow = if (!role.triggerStatus.isNullOrBlank()) {
        stringResource(
            R.string.agents_role_flow,
            role.triggerStatus.orEmpty(),
            role.successStatus?.takeIf { it.isNotBlank() } ?: stringResource(R.string.agents_role_no_target),
        )
    } else if (role.anyStatus) {
        stringResource(R.string.agents_pipeline_any_status)
    } else {
        stringResource(R.string.agents_pipeline_role)
    }
    Column(verticalArrangement = Arrangement.spacedBy(4.dp)) {
        Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            Box(
                modifier = Modifier
                    .size(8.dp)
                    .clip(CircleShape)
                    .background(if (active) accent else MaterialTheme.colorScheme.outlineVariant),
            )
            Text(
                text = role.label + if (active) " · ${stringResource(R.string.agents_pipeline_active)}" else "",
                style = MaterialTheme.typography.bodyMedium,
                color = if (active) accent else MaterialTheme.colorScheme.onSurface,
            )
        }
        Text(
            text = flow,
            style = MaterialTheme.typography.bodySmall,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
        )
        if (agents.isNotEmpty()) {
            FlowRow(
                horizontalArrangement = Arrangement.spacedBy(8.dp),
                verticalArrangement = Arrangement.spacedBy(6.dp),
            ) {
                agents.forEach { agent ->
                    LinkPill(agent.name) { onOpenAgent(agent.environment, agent.name) }
                }
            }
        }
    }
}

@Composable
private fun SkillsCard(
    overview: AgentsOverviewDto,
    primaryEnv: String,
    onOpenSkill: (String, String) -> Unit,
) {
    val uniqueSkills = remember(overview.skills, primaryEnv) {
        val byName = linkedMapOf<String, AgentSkillSummaryDto>()
        overview.skills.forEach { skill ->
            val existing = byName[skill.name]
            if (existing == null || (skill.environment == primaryEnv && existing.environment != primaryEnv)) {
                byName[skill.name] = skill
            }
        }
        byName.values.toList()
    }
    SectionCard {
        Column(verticalArrangement = Arrangement.spacedBy(10.dp)) {
            Row(
                modifier = Modifier.fillMaxWidth(),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                Text(
                    text = stringResource(R.string.agents_section_skills),
                    style = MaterialTheme.typography.titleMedium,
                    modifier = Modifier.weight(1f),
                )
                Text(
                    text = stringResource(
                        R.string.agents_skills_meta,
                        uniqueSkills.size,
                        overview.usage.runsScanned,
                    ),
                    style = MaterialTheme.typography.labelMedium,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
            }
            if (uniqueSkills.isEmpty()) {
                Text(
                    text = stringResource(R.string.agents_skills_empty),
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
            }
            SKILL_CATEGORY_ORDER.forEach { category ->
                val items = uniqueSkills.filter { it.category == category }.sortedBy { it.name }
                if (items.isNotEmpty()) {
                    Column(verticalArrangement = Arrangement.spacedBy(6.dp)) {
                        Text(
                            text = skillCategoryLabel(category),
                            style = MaterialTheme.typography.labelMedium,
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                        )
                        FlowRow(
                            horizontalArrangement = Arrangement.spacedBy(8.dp),
                            verticalArrangement = Arrangement.spacedBy(8.dp),
                        ) {
                            items.forEach { skill ->
                                val label = if (skill.usageCount > 0) {
                                    skill.name + " " + stringResource(
                                        R.string.agents_skill_used_badge,
                                        skill.usageCount,
                                    )
                                } else {
                                    skill.name
                                }
                                LinkPill(label) { onOpenSkill(skill.environment, skill.name) }
                            }
                        }
                    }
                }
            }
        }
    }
}

@Composable
private fun RunsCard(overview: AgentsOverviewDto, onOpenAgent: (String, String) -> Unit) {
    SectionCard {
        Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
            Text(
                text = stringResource(R.string.agents_section_runs),
                style = MaterialTheme.typography.titleMedium,
            )
            if (overview.recentRuns.isEmpty()) {
                Text(
                    text = stringResource(R.string.agents_runs_empty),
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
            } else {
                overview.recentRuns.forEach { run ->
                    RecentRunRow(run, overview, onOpenAgent)
                }
            }
        }
    }
}

@Composable
private fun RecentRunRow(
    run: AgentRecentRunDto,
    overview: AgentsOverviewDto,
    onOpenAgent: (String, String) -> Unit,
) {
    val owner = overview.agents.firstOrNull { it.name == run.agent }
    Row(
        modifier = Modifier
            .fillMaxWidth()
            .then(
                if (owner != null) {
                    Modifier.clickable { onOpenAgent(owner.environment, owner.name) }
                } else {
                    Modifier
                },
            )
            .padding(vertical = 4.dp),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(8.dp),
    ) {
        Column(modifier = Modifier.weight(1f)) {
            Text(
                text = listOfNotNull(run.issue, run.role).joinToString(" · ").ifBlank { "—" },
                style = MaterialTheme.typography.bodyMedium,
            )
            Text(
                text = listOfNotNull(run.agent, formatServerDateTime(run.modifiedAt)).joinToString(" · "),
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
            )
        }
        val outcome = run.outcome?.takeIf { it.isNotBlank() }
        Text(
            text = if (outcome == null) {
                stringResource(R.string.agents_run_no_outcome)
            } else {
                outcomeText(outcome)
            },
            style = MaterialTheme.typography.labelSmall,
            color = when {
                outcome == null -> MaterialTheme.colorScheme.onSurfaceVariant
                outcome.lowercase() in setOf("success", "ok", "succeeded") -> WhisperTheme.statusColors.ok
                outcome.lowercase() in setOf("error", "failure", "failed", "timeout") -> WhisperTheme.statusColors.error
                else -> WhisperTheme.statusColors.warn
            },
        )
    }
}

@Composable
private fun AgentsDetailContent(
    state: AgentsUiState,
    username: String,
    onOpenAgent: (String, String) -> Unit,
    onOpenSkill: (String, String, AgentRef?) -> Unit,
    onOpenFile: (String) -> Unit,
    onRetry: () -> Unit,
) {
    Column(
        modifier = Modifier
            .fillMaxSize()
            .verticalScroll(rememberScrollState())
            .padding(start = 16.dp, end = 16.dp, top = 8.dp, bottom = 24.dp),
        verticalArrangement = Arrangement.spacedBy(12.dp),
    ) {
        val error = state.detailError
        if (error != null && !state.detailLoading) {
            SectionCard {
                Column {
                    ErrorBanner(error)
                    Spacer(Modifier.height(12.dp))
                    Button(
                        onClick = onRetry,
                        shape = MaterialTheme.shapes.large,
                        modifier = Modifier.heightIn(min = 48.dp),
                    ) { Text(stringResource(R.string.common_retry)) }
                }
            }
            return@Column
        }
        if (state.detailLoading) {
            SectionCard {
                Row(verticalAlignment = Alignment.CenterVertically) {
                    CircularProgressIndicator(
                        modifier = Modifier.width(18.dp).height(18.dp),
                        strokeWidth = 2.dp,
                    )
                    Spacer(Modifier.width(8.dp))
                    Text(
                        text = stringResource(R.string.agents_detail_loading),
                        style = MaterialTheme.typography.bodyMedium,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                }
            }
            return@Column
        }
        when (val route = state.route) {
            is AgentsRoute.Agent -> {
                val agent = state.agentDetail
                if (agent == null) {
                    Text(
                        text = stringResource(R.string.agents_loading),
                        style = MaterialTheme.typography.bodyMedium,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                } else {
                    AgentDetailContent(
                        agent = agent,
                        overview = state.overview,
                        onOpenSkill = { env, name ->
                            onOpenSkill(
                                env,
                                name,
                                AgentRef(environment = route.environment, name = route.name),
                            )
                        },
                    )
                }
            }
            is AgentsRoute.Skill -> {
                val skill = state.skillDetail
                if (skill == null) {
                    Text(
                        text = stringResource(R.string.agents_loading),
                        style = MaterialTheme.typography.bodyMedium,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                } else {
                    SkillDetailContent(
                        skill = skill,
                        overview = state.overview,
                        onOpenAgent = onOpenAgent,
                        onOpenFile = onOpenFile,
                    )
                }
            }
            is AgentsRoute.File -> {
                val file = state.fileContent
                if (file == null) {
                    Text(
                        text = stringResource(R.string.agents_loading),
                        style = MaterialTheme.typography.bodyMedium,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                } else {
                    FileDetailContent(file)
                }
            }
            AgentsRoute.Overview -> Unit
        }
    }
}

@Composable
private fun AgentDetailContent(
    agent: AgentDetailDto,
    overview: AgentsOverviewDto?,
    onOpenSkill: (String, String) -> Unit,
) {
    val env = overview?.environments?.firstOrNull { it.id == agent.environment }
    val activity = overview?.let {
        agentActivity(agent.name, it.activeJobs, it.lastJob)
    } ?: AgentActivity.IDLE
    SectionCard {
        Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
            FlowRow(
                horizontalArrangement = Arrangement.spacedBy(6.dp),
                verticalArrangement = Arrangement.spacedBy(6.dp),
            ) {
                if (env != null) Tag(env.title, MaterialTheme.colorScheme.tertiary)
                agentRoleLabel(overview?.roles.orEmpty(), agent.role)?.let {
                    Tag(it, MaterialTheme.colorScheme.primary)
                }
                if (agent.hidden) Tag(stringResource(R.string.agents_badge_hidden))
                Tag(activityText(activity), activityColor(activity))
            }
            Text(
                text = agent.description.takeIf { it.isNotBlank() }
                    ?: stringResource(R.string.agents_description_empty),
                style = MaterialTheme.typography.bodyMedium,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
            )
            MetricValueRow(stringResource(R.string.agents_fact_model), agent.model ?: "—")
            MetricValueRow(stringResource(R.string.agents_fact_mode), agent.mode ?: "—")
            val environmentText = if (env?.port != null) {
                (env.title.ifBlank { agent.environment }) + " · " +
                    stringResource(R.string.agents_port, env.port)
            } else {
                env?.title?.ifBlank { agent.environment } ?: agent.environment
            }
            MetricValueRow(
                stringResource(R.string.agents_fact_environment),
                environmentText,
            )
            MetricValueRow(stringResource(R.string.agents_fact_source), "agents/${agent.name}.md")
            MetricValueRow(stringResource(R.string.agents_fact_access), agent.access)
            MetricValueRow(stringResource(R.string.agents_activity_label), activityText(activity))
        }
    }
    SectionCard {
        Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
            Text(
                text = stringResource(R.string.agents_permissions_title),
                style = MaterialTheme.typography.titleMedium,
            )
            if (agent.permissions.isEmpty()) {
                Text(
                    text = stringResource(R.string.agents_permissions_empty),
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
            } else {
                agent.permissions.forEach { permission ->
                    val effectText = permissionEffectText(permission.effect)
                    val effectColor = when (permission.effect.lowercase()) {
                        "deny" -> WhisperTheme.statusColors.error
                        "allow" -> WhisperTheme.statusColors.ok
                        "ask" -> WhisperTheme.statusColors.warn
                        else -> MaterialTheme.colorScheme.onSurfaceVariant
                    }
                    Column(verticalArrangement = Arrangement.spacedBy(2.dp)) {
                        Text(
                            text = "${permission.action} ${stringResource(R.string.agents_permission_for)} ${
                                permission.resource.ifBlank { "*" }
                            }",
                            style = MonoTextStyle,
                        )
                        Text(
                            text = effectText,
                            style = MaterialTheme.typography.labelMedium,
                            color = effectColor,
                        )
                    }
                }
            }
        }
    }
    SectionCard {
        Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
            Text(
                text = stringResource(R.string.agents_agent_skills_title),
                style = MaterialTheme.typography.titleMedium,
            )
            val skills = agent.skills.mapNotNull { name ->
                overview?.skills?.firstOrNull { it.environment == agent.environment && it.name == name }
            }
            if (agent.skills.isEmpty()) {
                Text(
                    text = stringResource(R.string.agents_agent_skills_empty),
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
            } else {
                agent.skills.forEach { skillName ->
                    val summary = skills.firstOrNull { it.name == skillName }
                    Column(
                        modifier = Modifier
                            .fillMaxWidth()
                            .clip(RoundedCornerShape(8.dp))
                            .clickable { onOpenSkill(agent.environment, skillName) }
                            .padding(vertical = 8.dp),
                    ) {
                        Row(verticalAlignment = Alignment.CenterVertically) {
                            Text(
                                text = skillName,
                                style = MonoTextStyle,
                                color = MaterialTheme.colorScheme.primary,
                                modifier = Modifier.weight(1f),
                            )
                            if (summary != null) {
                                Text(
                                    text = skillCategoryLabel(summary.category),
                                    style = MaterialTheme.typography.labelSmall,
                                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                                )
                            }
                        }
                        if (summary != null && summary.description.isNotBlank()) {
                            Text(
                                text = summary.description,
                                style = MaterialTheme.typography.bodySmall,
                                color = MaterialTheme.colorScheme.onSurfaceVariant,
                            )
                        }
                    }
                }
            }
        }
    }
    SectionCard {
        Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
            Text(
                text = stringResource(R.string.agents_prompt_title),
                style = MaterialTheme.typography.titleMedium,
            )
            AgentsMarkdown(
                text = agent.prompt.takeIf { it.isNotBlank() }
                    ?: stringResource(R.string.agents_prompt_empty),
            )
        }
    }
}

@Composable
private fun SkillDetailContent(
    skill: AgentSkillDetailDto,
    overview: AgentsOverviewDto?,
    onOpenAgent: (String, String) -> Unit,
    onOpenFile: (String) -> Unit,
) {
    val env = overview?.environments?.firstOrNull { it.id == skill.environment }
    SectionCard {
        Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
            FlowRow(
                horizontalArrangement = Arrangement.spacedBy(6.dp),
                verticalArrangement = Arrangement.spacedBy(6.dp),
            ) {
                Tag(env?.title ?: skill.environment, MaterialTheme.colorScheme.tertiary)
                Tag(skillCategoryLabel(skill.category), MaterialTheme.colorScheme.primary)
                if (skill.usageCount > 0) {
                    Tag(
                        stringResource(R.string.agents_skill_used_badge, skill.usageCount),
                        MaterialTheme.colorScheme.primary,
                    )
                }
            }
            Text(
                text = skill.description.takeIf { it.isNotBlank() }
                    ?: stringResource(R.string.agents_description_empty),
                style = MaterialTheme.typography.bodyMedium,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
            )
            MetricValueRow(
                stringResource(R.string.agents_fact_files),
                stringResource(
                    R.string.agents_skill_fact_files_value,
                    skill.filesCount,
                    formatBytes(skill.sizeBytes.toDouble()),
                ),
            )
            MetricValueRow(
                stringResource(R.string.agents_fact_usage),
                if (skill.usageCount > 0) {
                    stringResource(
                        R.string.agents_skill_usage_count,
                        skill.usageCount,
                        overview?.usage?.runsScanned ?: 0,
                    )
                } else {
                    stringResource(
                        R.string.agents_skill_usage_none,
                        overview?.usage?.runsScanned ?: 0,
                    )
                },
            )
            MetricValueRow(
                stringResource(R.string.agents_fact_last_used),
                formatMillisDateTime(skill.lastUsedAt),
            )
        }
    }
    SectionCard {
        Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
            Text(
                text = stringResource(R.string.agents_skill_agents_title),
                style = MaterialTheme.typography.titleMedium,
            )
            if (skill.agents.isEmpty()) {
                Text(
                    text = stringResource(R.string.agents_skill_agents_empty),
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
            } else {
                FlowRow(
                    horizontalArrangement = Arrangement.spacedBy(8.dp),
                    verticalArrangement = Arrangement.spacedBy(8.dp),
                ) {
                    skill.agents.forEach { name ->
                        val activity = overview?.let { data ->
                            agentActivity(name, data.activeJobs, data.lastJob)
                        } ?: AgentActivity.IDLE
                        AgentPill(
                            text = name,
                            activity = activity,
                            selected = false,
                            onClick = { onOpenAgent(skill.environment, name) },
                        )
                    }
                }
            }
            if (skill.projects.isNotEmpty()) {
                Spacer(Modifier.height(4.dp))
                Text(
                    text = stringResource(R.string.agents_skill_projects_title),
                    style = MaterialTheme.typography.titleMedium,
                )
                FlowRow(
                    horizontalArrangement = Arrangement.spacedBy(6.dp),
                    verticalArrangement = Arrangement.spacedBy(6.dp),
                ) {
                    skill.projects.forEach { project -> Tag(project) }
                }
            }
        }
    }
    SectionCard {
        Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
            Text(
                text = stringResource(R.string.agents_skill_files_title, skill.files.size),
                style = MaterialTheme.typography.titleMedium,
            )
            if (skill.files.isEmpty()) {
                Text(
                    text = stringResource(R.string.agents_skill_files_empty),
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
            } else {
                skill.files.forEach { file ->
                    Row(
                        modifier = Modifier
                            .fillMaxWidth()
                            .heightIn(min = 48.dp)
                            .clip(RoundedCornerShape(8.dp))
                            .clickable { onOpenFile(file.path) }
                            .padding(horizontal = 4.dp, vertical = 8.dp),
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(8.dp),
                    ) {
                        Text(
                            text = file.path,
                            style = MonoTextStyle,
                            modifier = Modifier.weight(1f),
                        )
                        Text(
                            text = formatBytes(file.sizeBytes.toDouble()),
                            style = MaterialTheme.typography.labelSmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                        )
                    }
                }
            }
        }
    }
    SectionCard {
        Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
            Text(
                text = stringResource(R.string.agents_skill_content_title),
                style = MaterialTheme.typography.titleMedium,
            )
            AgentsMarkdown(
                text = skill.content.takeIf { it.isNotBlank() }
                    ?: stringResource(R.string.agents_skill_content_empty),
            )
        }
    }
}

@Composable
private fun FileDetailContent(file: AgentSkillFileContentDto) {
    SectionCard {
        Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
            Text(
                text = stringResource(
                    R.string.agents_file_meta,
                    formatBytes(file.sizeBytes.toDouble()),
                ),
                style = MaterialTheme.typography.labelMedium,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
            )
            if (file.path.lowercase().endsWith(".md")) {
                AgentsMarkdown(text = file.content)
            } else {
                SelectionContainer {
                    Text(
                        text = file.content,
                        style = MonoTextStyle.copy(fontSize = 12.sp, lineHeight = 18.sp),
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                        modifier = Modifier
                            .fillMaxWidth()
                            .clip(RoundedCornerShape(8.dp))
                            .background(MaterialTheme.colorScheme.surfaceContainerHighest)
                            .padding(10.dp),
                    )
                }
            }
        }
    }
}

@Composable
private fun AgentPill(
    text: String,
    activity: AgentActivity,
    selected: Boolean,
    onClick: () -> Unit,
) {
    Surface(
        onClick = onClick,
        shape = RoundedCornerShape(6.dp),
        color = if (selected) MaterialTheme.colorScheme.primaryContainer else MaterialTheme.colorScheme.surfaceContainerHigh,
        contentColor = if (selected) {
            MaterialTheme.colorScheme.onPrimaryContainer
        } else {
            MaterialTheme.colorScheme.onSurface
        },
        modifier = Modifier.heightIn(min = 44.dp),
    ) {
        Row(
            modifier = Modifier.padding(horizontal = 12.dp, vertical = 8.dp),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(6.dp),
        ) {
            Box(
                modifier = Modifier
                    .size(7.dp)
                    .clip(CircleShape)
                    .background(activityColor(activity)),
            )
            Text(
                text = text,
                style = MaterialTheme.typography.labelMedium,
            )
        }
    }
}

@Composable
private fun LinkPill(text: String, onClick: () -> Unit) {
    Surface(
        onClick = onClick,
        shape = RoundedCornerShape(6.dp),
        color = MaterialTheme.colorScheme.surfaceContainerHigh,
        contentColor = MaterialTheme.colorScheme.onSurface,
        modifier = Modifier.heightIn(min = 44.dp),
    ) {
        Text(
            text = text,
            style = MonoTextStyle.copy(fontSize = 12.sp),
            modifier = Modifier.padding(horizontal = 10.dp, vertical = 8.dp),
        )
    }
}

@Composable
private fun Tag(
    text: String,
    color: Color = MaterialTheme.colorScheme.onSurfaceVariant,
) {
    Surface(
        color = MaterialTheme.colorScheme.surfaceContainerHigh,
        contentColor = color,
        shape = RoundedCornerShape(4.dp),
    ) {
        Text(
            text = text,
            style = MaterialTheme.typography.labelSmall,
            modifier = Modifier.padding(horizontal = 8.dp, vertical = 4.dp),
        )
    }
}

@Composable
private fun activityColor(activity: AgentActivity): Color = when (activity) {
    AgentActivity.ACTIVE -> MaterialTheme.colorScheme.primary
    AgentActivity.ERROR -> WhisperTheme.statusColors.error
    AgentActivity.OK -> WhisperTheme.statusColors.ok
    AgentActivity.IDLE -> MaterialTheme.colorScheme.outline
}

@Composable
private fun activityText(activity: AgentActivity): String = stringResource(
    when (activity) {
        AgentActivity.ACTIVE -> R.string.agents_activity_active
        AgentActivity.ERROR -> R.string.agents_activity_error
        AgentActivity.OK -> R.string.agents_activity_ok
        AgentActivity.IDLE -> R.string.agents_activity_idle
    },
)

@Composable
private fun skillCategoryLabel(category: String): String = stringResource(
    when (category) {
        "flow" -> R.string.agents_skill_category_flow
        "design" -> R.string.agents_skill_category_design
        "project" -> R.string.agents_skill_category_project
        "service" -> R.string.agents_skill_category_service
        else -> R.string.agents_skill_category_other
    },
)

@Composable
private fun permissionEffectText(effect: String): String = stringResource(
    when (effect.lowercase()) {
        "deny" -> R.string.agents_permission_deny
        "allow" -> R.string.agents_permission_allow
        "ask" -> R.string.agents_permission_ask
        else -> R.string.agents_skill_category_other
    },
)

@Composable
private fun outcomeText(outcome: String): String {
    val value = outcome.lowercase()
    return when (value) {
        "success", "ok", "succeeded" -> stringResource(R.string.agents_outcome_ok)
        "error", "failure", "failed", "timeout" -> stringResource(R.string.agents_outcome_error)
        else -> outcome
    }
}
