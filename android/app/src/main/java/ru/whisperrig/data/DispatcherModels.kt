package ru.whisperrig.data

import kotlinx.serialization.SerialName
import kotlinx.serialization.Serializable

const val DISPATCHER_UNIT = "youtrack-dispatcher"

@Serializable
data class DispatcherJobDto(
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
data class DispatcherErrorEntryDto(
    val text: String? = null,
    val at: Long? = null,
)

@Serializable
data class DispatcherActionEntryDto(
    val at: Long? = null,
    val text: String? = null,
    val project: String? = null,
)

@Serializable
data class DispatcherErrorsDto(
    @SerialName("error_count") val errorCount: Int = 0,
    @SerialName("last_error") val lastError: DispatcherErrorEntryDto? = null,
    @SerialName("recent_errors") val recentErrors: List<DispatcherErrorEntryDto> = emptyList(),
    @SerialName("network_error_count") val networkErrorCount: Int = 0,
    @SerialName("last_network_error") val lastNetworkError: DispatcherErrorEntryDto? = null,
    @SerialName("recent_network_errors") val recentNetworkErrors: List<DispatcherErrorEntryDto> = emptyList(),
    @SerialName("consecutive_poll_failures") val consecutivePollFailures: Int = 0,
)

@Serializable
data class DispatcherLogDto(
    val name: String = "",
    @SerialName("size_bytes") val sizeBytes: Long? = null,
    @SerialName("size_kb") val sizeKb: Double? = null,
    @SerialName("modified_at") val modifiedAt: String? = null,
    val issue: String? = null,
    val role: String? = null,
)

@Serializable
data class DispatcherServiceDto(
    val unit: String = DISPATCHER_UNIT,
    val label: String = "",
    val state: String? = null,
    val active: Boolean = false,
    @SerialName("main_pid") val mainPid: String? = null,
)

@Serializable
data class DispatcherStatusDto(
    @SerialName("generated_at") val generatedAt: String = "",
    val service: DispatcherServiceDto = DispatcherServiceDto(),
    @SerialName("started_at") val startedAt: Long? = null,
    @SerialName("last_poll_at") val lastPollAt: Long? = null,
    @SerialName("last_poll_ok_at") val lastPollOkAt: Long? = null,
    @SerialName("last_poll_duration_ms") val lastPollDurationMs: Double? = null,
    @SerialName("poll_interval_seconds") val pollIntervalSeconds: Double? = null,
    @SerialName("active_jobs") val activeJobs: List<DispatcherJobDto> = emptyList(),
    @SerialName("last_job") val lastJob: DispatcherJobDto? = null,
    @SerialName("recent_jobs") val recentJobs: List<DispatcherJobDto> = emptyList(),
    @SerialName("dispatcher_errors") val dispatcherErrors: DispatcherErrorsDto = DispatcherErrorsDto(),
    @SerialName("last_action") val lastAction: DispatcherActionEntryDto? = null,
    @SerialName("recent_actions") val recentActions: List<DispatcherActionEntryDto> = emptyList(),
    @SerialName("last_project") val lastProject: String? = null,
    val logs: List<DispatcherLogDto> = emptyList(),
    val warnings: List<String> = emptyList(),
)

@Serializable
data class DispatcherLogsResponseDto(
    val items: List<DispatcherLogDto> = emptyList(),
    val error: String? = null,
)

@Serializable
data class DispatcherLogResponseDto(
    val name: String = "",
    val lines: List<String> = emptyList(),
    val error: String? = null,
    @SerialName("size_bytes") val sizeBytes: Long? = null,
)

fun formatKilobytes(value: Double?): String {
    if (value == null) return "—"
    val rounded = kotlin.math.round(value * 10) / 10
    val whole = rounded.toLong()
    return if (rounded == whole.toDouble()) {
        whole.toString()
    } else {
        String.format(java.util.Locale.forLanguageTag("ru-RU"), "%.1f", rounded)
    }
}

fun formatElapsed(seconds: Long?): String {
    if (seconds == null) return "—"
    val value = seconds.coerceAtLeast(0)
    return when {
        value < 60 -> "$value с"
        value < 3600 -> "${value / 60} мин ${value % 60} с"
        else -> "${value / 3600} ч ${(value % 3600) / 60} мин"
    }
}

fun outcomeStatus(outcome: String?): TileStatus {
    if (outcome.isNullOrBlank()) return TileStatus.UNKNOWN
    return when (outcome.lowercase()) {
        "success", "ok", "succeeded" -> TileStatus.OK
        "error", "failure", "failed", "timeout" -> TileStatus.ERROR
        else -> TileStatus.WARNING
    }
}
