package ru.whisperrig.data

import kotlinx.serialization.SerialName
import kotlinx.serialization.Serializable

@Serializable
data class DashboardData(
    @SerialName("generated_at") val generatedAt: String = "",
    val metrics: MetricsDto = MetricsDto(),
    val services: ServicesDto = ServicesDto(),
    val checks: ChecksDto = ChecksDto(),
    val docker: DockerDto = DockerDto(),
    val backup: BackupDto? = null,
    val backups: BackupsDto? = null,
    @SerialName("opencode_go") val opencodeGo: OpenCodeGoDto? = null,
    val sections: SectionsDto = SectionsDto(),
    val problems: ProblemsDto = ProblemsDto(),
)

@Serializable
data class MetricsDto(
    val errors: List<String> = emptyList(),
    @SerialName("uptime_seconds") val uptimeSeconds: Long? = null,
    @SerialName("cpu_percent") val cpuPercent: Double? = null,
    @SerialName("load_average") val loadAverage: List<Double>? = null,
    @SerialName("cpu_freq_ghz") val cpuFreqGhz: Double? = null,
    @SerialName("gpu_busy_percent") val gpuBusyPercent: Double? = null,
    val memory: CapacityDto? = null,
    val swap: CapacityDto? = null,
    val disk: DiskDto? = null,
    val temperatures: TemperaturesDto? = null,
    val network: List<NetworkDto> = emptyList(),
)

@Serializable
data class CapacityDto(
    @SerialName("used_bytes") val usedBytes: Double? = null,
    @SerialName("total_bytes") val totalBytes: Double? = null,
    @SerialName("free_bytes") val freeBytes: Double? = null,
    val percent: Double? = null,
)

@Serializable
data class DiskDto(
    val mount: String? = null,
    @SerialName("used_bytes") val usedBytes: Double? = null,
    @SerialName("free_bytes") val freeBytes: Double? = null,
    @SerialName("total_bytes") val totalBytes: Double? = null,
    val percent: Double? = null,
)

@Serializable
data class TemperatureDto(
    val label: String? = null,
    val celsius: Double? = null,
)

@Serializable
data class TemperaturesDto(
    val cpu: TemperatureDto? = null,
    val gpu: TemperatureDto? = null,
    val nvme: TemperatureDto? = null,
)

@Serializable
data class NetworkDto(
    @SerialName("interface") val interfaceName: String = "",
    @SerialName("rx_kib_per_s") val rxKibPerSec: Double? = null,
    @SerialName("tx_kib_per_s") val txKibPerSec: Double? = null,
)

@Serializable
data class ServicesDto(
    val error: String? = null,
    val items: List<ServiceDto> = emptyList(),
)

@Serializable
data class ServiceDto(
    val unit: String = "",
    val label: String = "",
    val state: String? = null,
    val active: Boolean? = null,
    val error: String? = null,
)

@Serializable
data class ChecksDto(
    val error: String? = null,
    val items: List<CheckDto> = emptyList(),
)

@Serializable
data class CheckDto(
    val key: String = "",
    val label: String = "",
    val ok: Boolean = false,
    val detail: String = "",
    val error: String? = null,
)

@Serializable
data class DockerDto(
    val error: String? = null,
    val containers: List<ContainerDto> = emptyList(),
    val summary: DockerSummaryDto? = null,
)

@Serializable
data class ContainerDto(
    val name: String = "",
    val state: String = "",
    val status: String = "",
    val health: String? = null,
)

@Serializable
data class DockerSummaryDto(
    val total: Int = 0,
    val running: Int = 0,
    val healthy: Int = 0,
    val unhealthy: Int = 0,
    val stopped: Int = 0,
)

@Serializable
data class BackupDto(
    val error: String? = null,
    val status: String? = null,
    @SerialName("latest_file") val latestFile: String? = null,
    @SerialName("age_seconds") val ageSeconds: Long? = null,
    @SerialName("checked_path") val checkedPath: String? = null,
    val detail: String? = null,
)

@Serializable
data class BackupsDto(
    val postgresql: BackupDto? = null,
    val youtrack: BackupDto? = null,
    val whisperrig: BackupDto? = null,
    @SerialName("magic_context") val magicContext: BackupDto? = null,
)

@Serializable
data class OpenCodeGoDto(
    val error: String? = null,
    val plan: String? = null,
    val meters: List<UsageMeterDto> = emptyList(),
    val note: String? = null,
    @SerialName("checked_at") val checkedAt: String? = null,
    val accounts: List<OpenCodeGoAccountDto> = emptyList(),
)

@Serializable
data class OpenCodeGoAccountDto(
    val id: String? = null,
    val label: String? = null,
    val error: String? = null,
    val plan: String? = null,
    val meters: List<UsageMeterDto> = emptyList(),
    val note: String? = null,
    @SerialName("checked_at") val checkedAt: String? = null,
)

@Serializable
data class UsageMeterDto(
    val key: String = "",
    val label: String = "",
    @SerialName("used_percent") val usedPercent: Double? = null,
    @SerialName("remaining_percent") val remainingPercent: Double? = null,
    val exhausted: Boolean = false,
    @SerialName("used_usd") val usedUsd: Double? = null,
    @SerialName("limit_usd") val limitUsd: Double? = null,
    @SerialName("resets_at") val resetsAt: String? = null,
    @SerialName("starts_at") val startsAt: String? = null,
)

@Serializable
data class SectionsDto(
    val docker: SectionDto = SectionDto(),
    val dispatcher: DispatcherSectionDto = DispatcherSectionDto(),
    val jarvis: JarvisSectionDto = JarvisSectionDto(),
    val opencode: OpenCodeSectionDto = OpenCodeSectionDto(),
    val youtrack: SectionDto = SectionDto(),
)

@Serializable
data class SectionDto(
    val status: String? = null,
    val summary: String? = null,
    val error: String? = null,
)

@Serializable
data class DispatcherSectionDto(
    val status: String? = null,
    val summary: String? = null,
    val error: String? = null,
    @SerialName("service_state") val serviceState: String? = null,
    @SerialName("active_jobs") val activeJobs: List<JobDto> = emptyList(),
    @SerialName("last_job") val lastJob: JobDto? = null,
    @SerialName("error_count") val errorCount: Int = 0,
    @SerialName("last_poll_at") val lastPollAt: Long? = null,
    @SerialName("last_project") val lastProject: String? = null,
)

@Serializable
data class JobDto(
    val issue: String? = null,
    val role: String? = null,
    val project: String? = null,
    val agent: String? = null,
    val user: String? = null,
    val outcome: String? = null,
    @SerialName("started_at") val startedAt: Long? = null,
    @SerialName("finished_at") val finishedAt: Long? = null,
)

@Serializable
data class JarvisSectionDto(
    val status: String? = null,
    val summary: String? = null,
    val error: String? = null,
    @SerialName("reminders_count") val remindersCount: Int? = null,
    @SerialName("alarm_enabled") val alarmEnabled: Boolean? = null,
    @SerialName("opencode_enabled") val opencodeEnabled: Boolean? = null,
)

@Serializable
data class OpenCodeSectionDto(
    val status: String? = null,
    val summary: String? = null,
    val error: String? = null,
    val instances: List<OpenCodeInstanceDto> = emptyList(),
)

@Serializable
data class OpenCodeInstanceDto(
    val user: String = "",
    val unit: String = "",
    val state: String? = null,
    val active: Boolean? = null,
    val error: String? = null,
)

@Serializable
data class ProblemsDto(
    val count: Int = 0,
    val items: List<ProblemDto> = emptyList(),
)

@Serializable
data class ProblemDto(
    val source: String = "",
    val severity: String = "warning",
    val text: String = "",
)
