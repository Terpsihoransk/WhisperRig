package ru.whisperrig.data

import kotlinx.serialization.SerialName
import kotlinx.serialization.Serializable

@Serializable
data class AgentPermissionDto(
    val action: String = "",
    val resource: String = "",
    val effect: String = "",
)

@Serializable
data class AgentSummaryDto(
    val environment: String = "",
    val name: String = "",
    val description: String = "",
    val mode: String? = null,
    val model: String? = null,
    val color: String? = null,
    val hidden: Boolean = false,
    val role: String? = null,
    val skills: List<String> = emptyList(),
    val permissions: List<AgentPermissionDto> = emptyList(),
    val access: String = "",
)

@Serializable
data class AgentDetailDto(
    val environment: String = "",
    val name: String = "",
    val description: String = "",
    val mode: String? = null,
    val model: String? = null,
    val color: String? = null,
    val hidden: Boolean = false,
    val role: String? = null,
    val skills: List<String> = emptyList(),
    val permissions: List<AgentPermissionDto> = emptyList(),
    val access: String = "",
    val prompt: String = "",
)

@Serializable
data class AgentDetailResponseDto(
    val environment: String = "",
    val agent: AgentDetailDto = AgentDetailDto(),
)

@Serializable
data class AgentEnvironmentDto(
    val id: String = "",
    val title: String = "",
    val port: Int? = null,
    @SerialName("config_dir") val configDir: String = "",
    @SerialName("agent_count") val agentCount: Int = 0,
    @SerialName("skill_count") val skillCount: Int = 0,
    @SerialName("role_agents") val roleAgents: Map<String, String> = emptyMap(),
)

@Serializable
data class AgentSkillSummaryDto(
    val environment: String = "",
    val name: String = "",
    val description: String = "",
    val category: String = "other",
    val agents: List<String> = emptyList(),
    val projects: List<String> = emptyList(),
    @SerialName("files_count") val filesCount: Int = 0,
    @SerialName("text_files_count") val textFilesCount: Int = 0,
    @SerialName("size_bytes") val sizeBytes: Long = 0,
    @SerialName("usage_count") val usageCount: Int = 0,
    @SerialName("last_used_at") val lastUsedAt: Long? = null,
)

@Serializable
data class AgentSkillFileDto(
    val path: String = "",
    @SerialName("size_bytes") val sizeBytes: Long = 0,
)

@Serializable
data class AgentSkillDetailDto(
    val environment: String = "",
    val name: String = "",
    val description: String = "",
    val category: String = "other",
    val agents: List<String> = emptyList(),
    val projects: List<String> = emptyList(),
    @SerialName("files_count") val filesCount: Int = 0,
    @SerialName("text_files_count") val textFilesCount: Int = 0,
    @SerialName("size_bytes") val sizeBytes: Long = 0,
    @SerialName("usage_count") val usageCount: Int = 0,
    @SerialName("last_used_at") val lastUsedAt: Long? = null,
    val content: String = "",
    val files: List<AgentSkillFileDto> = emptyList(),
)

@Serializable
data class AgentSkillDetailResponseDto(
    val environment: String = "",
    val skill: AgentSkillDetailDto = AgentSkillDetailDto(),
)

@Serializable
data class AgentSkillFileContentDto(
    val path: String = "",
    @SerialName("size_bytes") val sizeBytes: Long = 0,
    val content: String = "",
)

@Serializable
data class AgentSkillFileResponseDto(
    val environment: String = "",
    val skill: String = "",
    val file: AgentSkillFileContentDto = AgentSkillFileContentDto(),
)

@Serializable
data class AgentRoleDto(
    val key: String = "",
    val label: String = "",
    val agents: List<String> = emptyList(),
    @SerialName("env_agents") val envAgents: Map<String, String> = emptyMap(),
    @SerialName("trigger_status") val triggerStatus: String? = null,
    @SerialName("in_progress_status") val inProgressStatus: String? = null,
    @SerialName("success_status") val successStatus: String? = null,
    @SerialName("non_git_success_status") val nonGitSuccessStatus: String? = null,
    @SerialName("failure_status") val failureStatus: String? = null,
    @SerialName("ci_failed_status") val ciFailedStatus: String? = null,
    @SerialName("success_tag") val successTag: String? = null,
    @SerialName("any_status") val anyStatus: Boolean = false,
)

@Serializable
data class AgentProjectDto(
    val name: String = "",
    @SerialName("github_repo") val githubRepo: String? = null,
    val skills: List<String> = emptyList(),
)

@Serializable
data class AgentJobDto(
    val project: String? = null,
    val issue: String? = null,
    val role: String? = null,
    val user: String? = null,
    val agent: String? = null,
    @SerialName("started_at") val startedAt: Long? = null,
    @SerialName("finished_at") val finishedAt: Long? = null,
    val outcome: String? = null,
    val pid: Long? = null,
    @SerialName("elapsed_seconds") val elapsedSeconds: Long? = null,
    @SerialName("log_name") val logName: String? = null,
    @SerialName("log_size_kb") val logSizeKb: Double? = null,
)

@Serializable
data class AgentRecentRunDto(
    val name: String = "",
    val issue: String? = null,
    val role: String? = null,
    @SerialName("modified_at") val modifiedAt: String? = null,
    @SerialName("size_bytes") val sizeBytes: Long? = null,
    val outcome: String? = null,
    val agent: String? = null,
)

@Serializable
data class AgentUsageEntryDto(
    val count: Int = 0,
    @SerialName("last_at") val lastAt: Long? = null,
)

@Serializable
data class AgentUsageDto(
    @SerialName("runs_scanned") val runsScanned: Int = 0,
    val skills: Map<String, AgentUsageEntryDto> = emptyMap(),
    @SerialName("skipped_logs") val skippedLogs: Int? = null,
)

@Serializable
data class AgentsOverviewDto(
    @SerialName("generated_at") val generatedAt: String = "",
    val environments: List<AgentEnvironmentDto> = emptyList(),
    val agents: List<AgentSummaryDto> = emptyList(),
    val skills: List<AgentSkillSummaryDto> = emptyList(),
    val roles: List<AgentRoleDto> = emptyList(),
    val projects: List<AgentProjectDto> = emptyList(),
    val commands: List<AgentCommandDto> = emptyList(),
    @SerialName("active_jobs") val activeJobs: List<AgentJobDto> = emptyList(),
    @SerialName("last_job") val lastJob: AgentJobDto? = null,
    @SerialName("recent_runs") val recentRuns: List<AgentRecentRunDto> = emptyList(),
    val usage: AgentUsageDto = AgentUsageDto(),
    val warnings: List<String> = emptyList(),
)

@Serializable
data class AgentCommandDto(
    val environment: String = "",
    val name: String = "",
    val description: String = "",
    val agent: String? = null,
)

enum class AgentActivity { ACTIVE, ERROR, OK, IDLE }

private fun isFailureOutcome(outcome: String?): Boolean {
    val value = outcome?.lowercase() ?: return false
    return value == "error" || value == "failure" || value == "failed" || value == "timeout"
}

private fun isSuccessOutcome(outcome: String?): Boolean {
    val value = outcome?.lowercase() ?: return false
    return value == "success" || value == "ok" || value == "succeeded"
}

fun agentActivity(
    name: String,
    activeJobs: List<AgentJobDto>,
    lastJob: AgentJobDto?,
): AgentActivity {
    if (activeJobs.any { it.agent == name }) return AgentActivity.ACTIVE
    if (lastJob?.agent == name) {
        return when {
            isFailureOutcome(lastJob.outcome) -> AgentActivity.ERROR
            isSuccessOutcome(lastJob.outcome) -> AgentActivity.OK
            else -> AgentActivity.IDLE
        }
    }
    return AgentActivity.IDLE
}

fun agentRoleLabel(roles: List<AgentRoleDto>, key: String?): String? {
    if (key.isNullOrBlank()) return null
    return roles.firstOrNull { it.key == key }?.label ?: key
}

fun shortAgentName(name: String, environment: String): String {
    val prefix = "$environment-"
    return if (name.startsWith(prefix) && name.length > prefix.length) name.drop(prefix.length) else name
}

fun formatMillisDateTime(millis: Long?): String {
    if (millis == null) return "—"
    return try {
        AGENT_DATE_TIME_FORMAT.format(java.time.Instant.ofEpochMilli(millis))
    } catch (_: Exception) {
        "—"
    }
}

private val AGENT_DATE_TIME_FORMAT: java.time.format.DateTimeFormatter =
    java.time.format.DateTimeFormatter.ofPattern("dd.MM HH:mm")
        .withZone(SERVER_ZONE)
        .withLocale(java.util.Locale.forLanguageTag("ru-RU"))
