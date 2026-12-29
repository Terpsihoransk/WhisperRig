package ru.whisperrig.data

import kotlinx.serialization.SerialName
import kotlinx.serialization.Serializable
import java.time.Instant
import java.time.ZoneOffset
import java.time.format.DateTimeFormatter
import java.util.Locale
import kotlin.math.roundToInt

const val OC_MAX_ATTACHMENTS = 5
const val OC_MAX_ATTACHMENT_BYTES = 10L * 1024L * 1024L
const val OC_MAX_TOTAL_ATTACHMENT_BYTES = 20L * 1024L * 1024L

val OC_ALLOWED_MIME_TYPES: Set<String> = setOf(
    "image/png",
    "image/jpeg",
    "image/webp",
    "image/gif",
    "application/pdf",
    "text/plain",
    "text/markdown",
    "text/csv",
    "application/json",
)

private val OC_MIME_BY_EXTENSION: Map<String, String> = mapOf(
    "png" to "image/png",
    "jpg" to "image/jpeg",
    "jpeg" to "image/jpeg",
    "webp" to "image/webp",
    "gif" to "image/gif",
    "pdf" to "application/pdf",
    "txt" to "text/plain",
    "md" to "text/markdown",
    "csv" to "text/csv",
    "json" to "application/json",
)

@Serializable
data class OcProjectDto(
    val id: String = "",
    val name: String = "",
    val canonical: String = "",
)

@Serializable
data class OcProjectsResponseDto(
    val username: String = "",
    val port: Int? = null,
    val projects: List<OcProjectDto> = emptyList(),
)

@Serializable
data class OcModelRefDto(
    @SerialName("provider_id") val providerId: String = "",
    val id: String = "",
)

@Serializable
data class OcSessionDto(
    val id: String = "",
    @SerialName("project_id") val projectId: String = "",
    val title: String = "",
    val agent: String? = null,
    val model: OcModelRefDto? = null,
    val created: Long? = null,
    val updated: Long? = null,
    val busy: Boolean = false,
    val outcome: String? = null,
    val subscribed: Boolean = false,
)

@Serializable
data class OcSessionsResponseDto(
    val sessions: List<OcSessionDto> = emptyList(),
)

@Serializable
data class OcSessionResponseDto(
    val session: OcSessionDto = OcSessionDto(),
)

@Serializable
data class OcSessionCreateBody(
    @SerialName("project_id") val projectId: String,
    val agent: String? = null,
    val model: OcModelRefDto? = null,
)

@Serializable
data class OcSessionSettingsBody(
    val agent: String? = null,
    val model: OcModelRefDto? = null,
)

@Serializable
data class OcSettingsResponseDto(
    val ok: Boolean = false,
    val agent: String? = null,
    val model: OcModelRefDto? = null,
)

@Serializable
data class OcAttachmentDto(
    val name: String = "",
    val mime: String = "",
    val size: Long = 0,
)

@Serializable
data class OcMessageDto(
    val id: String = "",
    val role: String = "",
    val text: String = "",
    val created: Long? = null,
    val agent: String? = null,
    val model: String? = null,
    val finish: String? = null,
    val tools: List<String> = emptyList(),
    val attachments: List<OcAttachmentDto> = emptyList(),
    val outcome: String? = null,
    val error: String? = null,
)

@Serializable
data class OcMessagesResponseDto(
    val messages: List<OcMessageDto> = emptyList(),
)

@Serializable
data class OcPromptAttachmentBody(
    val name: String,
    val mime: String,
    val data: String,
)

@Serializable
data class OcPromptBody(
    val text: String,
    val attachments: List<OcPromptAttachmentBody>? = null,
)

@Serializable
data class OcPromptResponseDto(
    val sent: Boolean = false,
)

@Serializable
data class OcInterruptResponseDto(
    val interrupted: Boolean = false,
)

@Serializable
data class OcAgentDto(
    val id: String = "",
    val name: String = "",
    val mode: String = "",
    val description: String = "",
)

@Serializable
data class OcAgentsResponseDto(
    val agents: List<OcAgentDto> = emptyList(),
)

@Serializable
data class OcModelDto(
    val id: String = "",
    @SerialName("provider_id") val providerId: String = "",
    val name: String = "",
)

@Serializable
data class OcModelsResponseDto(
    val models: List<OcModelDto> = emptyList(),
)

@Serializable
data class OcPermissionDto(
    val id: String = "",
    @SerialName("session_id") val sessionId: String = "",
    val action: String = "",
    val resources: List<String> = emptyList(),
    val message: String? = null,
)

@Serializable
data class OcPermissionsResponseDto(
    val permissions: List<OcPermissionDto> = emptyList(),
)

@Serializable
data class OcPermissionReplyBody(
    val decision: String,
)

@Serializable
data class OcPermissionReplyResponseDto(
    val ok: Boolean = false,
    val decision: String = "",
)

@Serializable
data class OcSubscriptionResponseDto(
    @SerialName("session_id") val sessionId: String? = null,
    @SerialName("created_at") val createdAt: String? = null,
    val subscribed: Boolean = false,
)

data class OcAttachmentDraft(
    val name: String,
    val mime: String,
    val size: Long,
    val data: String,
)

sealed interface OcAttachmentError {
    data class UnsupportedType(val name: String) : OcAttachmentError
    data class TooLarge(val name: String) : OcAttachmentError
    data class Empty(val name: String) : OcAttachmentError
    data class Unreadable(val name: String) : OcAttachmentError
    data object TooMany : OcAttachmentError
    data object TotalTooLarge : OcAttachmentError
}

enum class OcIdleStatus { Interrupted, Error, Failed }

enum class OcChatStatus { Idle, Busy, Done, Interrupted, Error }

private val OC_TIME_FORMAT: DateTimeFormatter =
    DateTimeFormatter.ofPattern("HH:mm").withZone(ZoneOffset.ofHours(7))
private val OC_TIMESTAMP_FORMAT: DateTimeFormatter =
    DateTimeFormatter.ofPattern("dd.MM HH:mm").withZone(ZoneOffset.ofHours(7))
private val RU_LOCALE: Locale = Locale.forLanguageTag("ru-RU")

fun normalizeOcMime(value: String?): String =
    value.orEmpty().substringBefore(';').trim().lowercase(Locale.ROOT)

fun ocMimeFor(name: String, declared: String?): String {
    val normalized = normalizeOcMime(declared)
    if (normalized.isNotEmpty() && normalized != "application/octet-stream") return normalized
    val extension = name.substringAfterLast('.', "").lowercase(Locale.ROOT)
    return OC_MIME_BY_EXTENSION[extension].orEmpty()
}

fun normalizeOcAttachment(draft: OcAttachmentDraft): OcAttachmentDraft {
    val name = draft.name.trim().ifBlank { "файл" }
    return draft.copy(name = name, mime = normalizeOcMime(draft.mime))
}

fun validateOcAttachment(
    draft: OcAttachmentDraft,
    existingCount: Int,
    existingTotalBytes: Long,
): OcAttachmentError? {
    val name = draft.name.trim().ifBlank { "файл" }
    val mime = normalizeOcMime(draft.mime)
    if (mime !in OC_ALLOWED_MIME_TYPES) return OcAttachmentError.UnsupportedType(name)
    if (draft.size <= 0) return OcAttachmentError.Empty(name)
    if (draft.size > OC_MAX_ATTACHMENT_BYTES) return OcAttachmentError.TooLarge(name)
    if (existingCount >= OC_MAX_ATTACHMENTS) return OcAttachmentError.TooMany
    if (existingTotalBytes + draft.size > OC_MAX_TOTAL_ATTACHMENT_BYTES) {
        return OcAttachmentError.TotalTooLarge
    }
    return null
}

fun formatOcAttachmentSize(bytes: Long): String {
    if (bytes < 1024) return "$bytes Б"
    if (bytes < 1024L * 1024L) return "${(bytes / 1024.0).roundToInt()} КБ"
    return String.format(RU_LOCALE, "%.1f МБ", bytes / (1024.0 * 1024.0))
}

fun formatOcClock(millis: Long?): String =
    if (millis == null) "" else OC_TIME_FORMAT.format(Instant.ofEpochMilli(millis))

fun formatOcTimestamp(millis: Long?): String =
    if (millis == null) "" else OC_TIMESTAMP_FORMAT.format(Instant.ofEpochMilli(millis))

/** Скрывает служебные сообщения об успешном завершении и пустые ответы ассистента. */
fun visibleOcMessages(messages: List<OcMessageDto>): List<OcMessageDto> =
    messages.filter { message ->
        when (message.role) {
            "idle" -> message.outcome != "succeeded"
            "assistant" -> message.text.isNotBlank() || message.tools.isNotEmpty()
            else -> true
        }
    }

fun ocIdleStatus(message: OcMessageDto): OcIdleStatus = when {
    message.outcome == "interrupted" -> OcIdleStatus.Interrupted
    !message.error.isNullOrBlank() -> OcIdleStatus.Error
    else -> OcIdleStatus.Failed
}

/**
 * Состояние чата для бейджа и объявления TalkBack: что сейчас происходит в сессии.
 * «Ответ готов» показывается только для завершённого в этой сессии ответа ([replyReady]),
 * а не для старой истории, загруженной при открытии.
 */
fun ocChatStatus(
    busy: Boolean,
    streamError: String?,
    messages: List<OcMessageDto>,
    replyReady: Boolean = false,
): OcChatStatus {
    if (busy) return OcChatStatus.Busy
    if (streamError != null) return OcChatStatus.Error
    val last = visibleOcMessages(messages).lastOrNull() ?: return OcChatStatus.Idle
    return when (last.role) {
        "idle" -> when (ocIdleStatus(last)) {
            OcIdleStatus.Interrupted -> OcChatStatus.Interrupted
            OcIdleStatus.Error, OcIdleStatus.Failed -> OcChatStatus.Error
        }
        "assistant" -> if (replyReady) OcChatStatus.Done else OcChatStatus.Idle
        else -> OcChatStatus.Idle
    }
}
