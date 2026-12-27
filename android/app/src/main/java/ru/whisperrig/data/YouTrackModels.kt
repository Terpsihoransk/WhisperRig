package ru.whisperrig.data

import kotlinx.serialization.SerialName
import kotlinx.serialization.Serializable
import kotlinx.serialization.json.JsonNull
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.put

@Serializable
data class YtUserDto(
    val id: String = "",
    val login: String = "",
    @SerialName("full_name") val fullName: String = "",
)

@Serializable
data class YtProjectDto(
    val id: String = "",
    @SerialName("short_name") val shortName: String = "",
    val name: String = "",
)

@Serializable
data class YtColumnDto(
    val id: String = "",
    val name: String = "",
    val ordinal: Int? = null,
    @SerialName("is_resolved") val isResolved: Boolean = false,
)

@Serializable
data class YtBoardDto(
    val id: String = "",
    val name: String = "",
    val projects: List<YtProjectDto> = emptyList(),
    val columns: List<YtColumnDto> = emptyList(),
)

@Serializable
data class YtCommentDto(
    val id: String = "",
    val text: String = "",
    val created: Long? = null,
    val author: YtUserDto? = null,
)

@Serializable
data class YtIssueDto(
    val id: String = "",
    @SerialName("id_readable") val idReadable: String = "",
    val summary: String = "",
    val state: String = "",
    val assignee: YtUserDto? = null,
    val reporter: YtUserDto? = null,
    val project: YtProjectDto = YtProjectDto(),
    val resolved: Long? = null,
    val created: Long? = null,
    val updated: Long? = null,
    val description: String = "",
    val comments: List<YtCommentDto> = emptyList(),
)

@Serializable
data class YtBoardsResponseDto(
    val boards: List<YtBoardDto> = emptyList(),
)

@Serializable
data class YtBoardIssuesResponseDto(
    val board: YtBoardDto? = null,
    val issues: List<YtIssueDto> = emptyList(),
)

@Serializable
data class YtIssueResponseDto(
    val issue: YtIssueDto = YtIssueDto(),
)

@Serializable
data class YtCommentResponseDto(
    val comment: YtCommentDto = YtCommentDto(),
)

@Serializable
data class YtIssuesResponseDto(
    val issues: List<YtIssueDto> = emptyList(),
)

@Serializable
data class YtUsersResponseDto(
    val users: List<YtUserDto> = emptyList(),
)

@Serializable
data class YtMeResponseDto(
    val user: YtUserDto = YtUserDto(),
)

@Serializable
data class YtIssueCreateBody(
    @SerialName("project_id") val projectId: String,
    val summary: String,
    val description: String = "",
    val state: String? = null,
    @SerialName("assignee_id") val assigneeId: String? = null,
)

@Serializable
data class YtCommentBody(
    val text: String,
)

/** Изменение задачи: отправляются только выбранные поля, `assigneeSpecified` позволяет снять исполнителя. */
data class YtIssueUpdate(
    val summary: String? = null,
    val description: String? = null,
    val state: String? = null,
    val assigneeId: String? = null,
    val assigneeSpecified: Boolean = false,
) {
    fun isEmpty(): Boolean =
        summary == null && description == null && state == null && !assigneeSpecified

    fun toJsonObject(): JsonObject = buildJsonObject {
        summary?.let { put("summary", it) }
        description?.let { put("description", it) }
        state?.let { put("state", it) }
        if (assigneeSpecified) {
            if (assigneeId != null) put("assignee_id", assigneeId) else put("assignee_id", JsonNull)
        }
    }
}

fun YtUserDto.displayName(): String =
    fullName.ifBlank { login }.ifBlank { id }.ifBlank { "—" }

fun YtProjectDto.displayName(): String =
    name.ifBlank { shortName }.ifBlank { id }.ifBlank { "—" }

fun YtIssueDto.apiId(): String = idReadable.ifBlank { id }

fun YtBoardDto.columnNames(): List<String> =
    columns.map { it.name }.filter { it.isNotBlank() }

/** Статусы для селектора задачи: колонки доски проекта, плюс текущий статус, если его нет среди колонок. */
fun youtrackColumnsForIssue(boards: List<YtBoardDto>, issue: YtIssueDto): List<String> {
    val projectBoards = boards.filter { board ->
        issue.project.id.isNotBlank() && board.projects.any { it.id == issue.project.id }
    }
    val candidates = projectBoards.ifEmpty { boards }
    val names = candidates.flatMap { it.columnNames() }.distinct()
    return if (issue.state.isNotBlank() && issue.state !in names) names + issue.state else names
}

enum class YouTrackStateTone { Done, Active, Warn, Neutral }

fun youtrackStateTone(state: String, resolved: Boolean = false): YouTrackStateTone {
    val value = state.lowercase()
    return when {
        resolved || value.contains("выполн") || value.contains("готово") -> YouTrackStateTone.Done
        value.contains("очеред") || value.contains("бэклог") || value.contains("backlog") ->
            YouTrackStateTone.Warn
        value.contains("разработ") ||
            value.contains("в работе") ||
            value.contains("ревью") ||
            value.contains("проверк") ||
            value.contains("тестирован") ||
            value.contains("мерж") -> YouTrackStateTone.Active
        else -> YouTrackStateTone.Neutral
    }
}
