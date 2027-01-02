package ru.whisperrig.data

import kotlinx.serialization.SerialName
import kotlinx.serialization.Serializable
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.put
import java.time.Instant
import java.time.OffsetDateTime
import java.time.ZoneId

/** Статусы заявки в порядке колонок канбана. */
val LEAD_STATUSES: List<String> = listOf("new", "contacted", "in_progress", "support", "done", "closed")

val LEAD_MESSENGERS: List<String> = listOf("telegram", "max", "vk", "whatsapp")

const val LEAD_SEARCH_MIN_LENGTH = 3

const val LEAD_STATUS_NEW = "new"
const val LEAD_STATUS_DONE = "done"

private val LEAD_ZONE: ZoneId = ZoneId.of("Asia/Novosibirsk")

private val LEAD_SHORT_MONTHS = listOf(
    "янв", "фев", "мар", "апр", "мая", "июн", "июл", "авг", "сен", "окт", "ноя", "дек",
)

@Serializable
data class LeadTelegramDto(
    val linked: Boolean = false,
    @SerialName("sync_failed") val syncFailed: Boolean = false,
)

@Serializable
data class LeadDto(
    val id: String = "",
    @SerialName("short_id") val shortId: String = "",
    @SerialName("created_at") val createdAt: String = "",
    @SerialName("updated_at") val updatedAt: String = "",
    val status: String = "",
    val revision: Long = 0,
    val name: String = "",
    val messenger: String = "",
    val contact: String = "",
    @SerialName("business_area") val businessArea: String = "",
    @SerialName("request_text") val requestText: String = "",
    @SerialName("source_url") val sourceUrl: String = "",
    @SerialName("utm_source") val utmSource: String = "",
    @SerialName("utm_medium") val utmMedium: String = "",
    @SerialName("utm_campaign") val utmCampaign: String = "",
    @SerialName("utm_content") val utmContent: String = "",
    @SerialName("utm_term") val utmTerm: String = "",
    @SerialName("consent_at") val consentAt: String? = null,
    @SerialName("consent_version") val consentVersion: String? = null,
    @SerialName("anonymized_at") val anonymizedAt: String? = null,
    val anonymized: Boolean = false,
    @SerialName("notes_count") val notesCount: Int = 0,
    val telegram: LeadTelegramDto = LeadTelegramDto(),
)

@Serializable
data class LeadNoteDto(
    val id: String = "",
    @SerialName("lead_id") val leadId: String = "",
    @SerialName("created_at") val createdAt: String = "",
    @SerialName("updated_at") val updatedAt: String = "",
    val author: String = "",
    val source: String = "",
    val text: String = "",
    @SerialName("edited_at") val editedAt: String? = null,
    val revision: Long = 0,
    @SerialName("timestamp_label") val timestampLabel: String = "",
)

@Serializable
data class LeadEventDto(
    val id: Long = 0,
    val at: String = "",
    val actor: String = "",
    val source: String = "",
    val kind: String = "",
    @SerialName("note_id") val noteId: String? = null,
    @SerialName("changed_fields") val changedFields: List<String> = emptyList(),
    @SerialName("old_status") val oldStatus: String? = null,
    @SerialName("new_status") val newStatus: String? = null,
)

@Serializable
data class LeadDetailDto(
    val lead: LeadDto = LeadDto(),
    val notes: List<LeadNoteDto> = emptyList(),
    val history: List<LeadEventDto> = emptyList(),
    @SerialName("telegram_synced") val telegramSynced: Boolean = true,
    @SerialName("telegram_error") val telegramError: String? = null,
    val note: LeadNoteDto? = null,
    @SerialName("deleted_note_id") val deletedNoteId: String? = null,
    @SerialName("changed_fields") val changedFields: List<String> = emptyList(),
)

@Serializable
data class LeadListDto(
    val items: List<LeadDto> = emptyList(),
    @SerialName("next_cursor") val nextCursor: String? = null,
    val counts: Map<String, Int> = emptyMap(),
)

@Serializable
data class LeadBoardColumnDto(
    val items: List<LeadDto> = emptyList(),
    @SerialName("next_cursor") val nextCursor: String? = null,
)

@Serializable
data class LeadBoardDto(
    val columns: Map<String, LeadBoardColumnDto> = emptyMap(),
    val counts: Map<String, Int> = emptyMap(),
)

@Serializable
data class LeadDeleteDto(
    val deleted: Boolean = false,
    val id: String = "",
    @SerialName("telegram_synced") val telegramSynced: Boolean = true,
    @SerialName("telegram_error") val telegramError: String? = null,
)

@Serializable
data class LeadNoteCreateBody(val text: String)

@Serializable
data class LeadNoteUpdateBody(val revision: Long, val text: String)

/** Параметры списка заявок. Пустые значения не отправляются на сервер. */
data class LeadQuery(
    val status: String? = null,
    val from: String? = null,
    val to: String? = null,
    val q: String? = null,
    val match: String? = null,
    val limit: Int? = null,
    val cursor: String? = null,
) {
    fun toParams(): Map<String, Any> = buildMap {
        status?.takeIf { it.isNotBlank() }?.let { put("status", it) }
        from?.takeIf { it.isNotBlank() }?.let { put("from", it) }
        to?.takeIf { it.isNotBlank() }?.let { put("to", it) }
        val query = q?.trim()?.takeIf { it.isNotEmpty() }
        if (query != null) {
            put("q", query)
            match?.takeIf { it.isNotBlank() }?.let { put("match", it) }
        }
        limit?.let { put("limit", it) }
        cursor?.takeIf { it.isNotBlank() }?.let { put("cursor", it) }
    }
}

data class LeadBoardQuery(
    val from: String? = null,
    val to: String? = null,
    val q: String? = null,
    val match: String? = null,
) {
    fun toParams(): Map<String, Any> = buildMap {
        from?.takeIf { it.isNotBlank() }?.let { put("from", it) }
        to?.takeIf { it.isNotBlank() }?.let { put("to", it) }
        val query = q?.trim()?.takeIf { it.isNotEmpty() }
        if (query != null) {
            put("q", query)
            match?.takeIf { it.isNotBlank() }?.let { put("match", it) }
        }
    }
}

/** Тело PATCH заявки: ревизия и только изменённые поля. */
fun leadUpdateBody(revision: Long, changes: Map<String, String>): JsonObject = buildJsonObject {
    put("revision", revision)
    changes.forEach { (key, value) ->
        if (key.isNotBlank()) put(key, value)
    }
}

fun parseLeadDetailPayload(payload: String?): LeadDetailDto? {
    if (payload.isNullOrBlank()) return null
    return runCatching {
        WhisperRigJson.decodeFromString(LeadDetailDto.serializer(), payload)
    }.getOrNull()
}

fun leadStatusLabel(status: String): String = when (status) {
    "new" -> "Новые"
    "contacted" -> "Обратная связь"
    "in_progress" -> "В работе"
    "support" -> "В поддержке"
    "done" -> "Выполнено"
    "closed" -> "Закрыта"
    else -> status
}

fun leadMessengerLabel(messenger: String): String = when (messenger) {
    "telegram" -> "Telegram"
    "max" -> "Max"
    "vk" -> "ВКонтакте"
    "whatsapp" -> "WhatsApp"
    else -> messenger
}

fun leadFieldLabel(field: String): String = when (field) {
    "name" -> "Имя"
    "messenger" -> "Мессенджер"
    "contact" -> "Контакт"
    "business_area" -> "Сфера"
    "request_text" -> "Что требуется"
    "status" -> "Статус"
    "text" -> "Текст заметки"
    else -> field
}

fun leadSourceLabel(source: String): String = when (source) {
    "web" -> "веб"
    "telegram" -> "Telegram"
    "import" -> "импорт"
    else -> source
}

fun leadAuthorLabel(author: String): String = when (author) {
    "kate" -> "веб"
    "telegram" -> "Telegram"
    "legacy" -> "импорт"
    else -> author
}

fun leadHistoryActor(event: LeadEventDto): String = when (event.actor) {
    "kate" -> "kate"
    "telegram" -> "Telegram"
    else -> event.actor
}

fun normalizeLeadSearch(raw: String): String = raw.replace(Regex("\\s+"), " ").trim()

/** Пусто — поиска нет; короче трёх символов — ошибка без запроса к серверу. */
fun leadSearchHint(raw: String): String? {
    val query = normalizeLeadSearch(raw)
    if (query.isEmpty()) return null
    if (query.length < LEAD_SEARCH_MIN_LENGTH) return "Введите минимум 3 символа"
    return null
}

private fun leadInstant(iso: String?): Instant? {
    if (iso.isNullOrBlank()) return null
    val text = iso.trim()
    return runCatching { OffsetDateTime.parse(text).toInstant() }
        .recoverCatching { Instant.parse(text) }
        .getOrNull()
}

private fun two(value: Int): String = value.toString().padStart(2, '0')

/** «2 янв, 14:32» в часовом поясе Asia/Novosibirsk. */
fun formatLeadDate(iso: String?): String {
    val instant = leadInstant(iso) ?: return "—"
    val zdt = instant.atZone(LEAD_ZONE)
    val month = LEAD_SHORT_MONTHS.getOrElse(zdt.monthValue - 1) { zdt.monthValue.toString() }
    return "${zdt.dayOfMonth} $month, ${two(zdt.hour)}:${two(zdt.minute)}"
}

fun formatLeadFullDate(iso: String?): String {
    val instant = leadInstant(iso) ?: return "—"
    val zdt = instant.atZone(LEAD_ZONE)
    return "${two(zdt.dayOfMonth)}.${two(zdt.monthValue)}.${zdt.year} ${two(zdt.hour)}:${two(zdt.minute)}"
}

/** «15:02» в часовом поясе Asia/Novosibirsk. */
fun formatLeadTime(iso: String?): String {
    val instant = leadInstant(iso) ?: return "—"
    val zdt = instant.atZone(LEAD_ZONE)
    return "${two(zdt.hour)}:${two(zdt.minute)}"
}

fun pluralNotes(count: Int): String {
    val mod10 = count % 10
    val mod100 = count % 100
    val word = when {
        mod10 == 1 && mod100 != 11 -> "заметка"
        mod10 in 2..4 && (mod100 < 12 || mod100 > 14) -> "заметки"
        else -> "заметок"
    }
    return "$count $word"
}

fun pluralLeads(count: Int): String {
    val mod10 = count % 10
    val mod100 = count % 100
    val word = when {
        mod10 == 1 && mod100 != 11 -> "заявка"
        mod10 in 2..4 && (mod100 < 12 || mod100 > 14) -> "заявки"
        else -> "заявок"
    }
    return "$count $word"
}

fun leadTotalCount(counts: Map<String, Int>): Int =
    LEAD_STATUSES.sumOf { counts[it] ?: 0 }

fun leadActiveCount(counts: Map<String, Int>): Int =
    listOf("new", "contacted", "in_progress", "support").sumOf { counts[it] ?: 0 }

fun leadNoteMeta(note: LeadNoteDto): String {
    val base = "[${note.timestampLabel}] · ${leadAuthorLabel(note.author)}"
    return if (note.editedAt.isNullOrBlank()) base else "$base · изм. ${formatLeadTime(note.editedAt)}"
}

fun leadHistoryText(event: LeadEventDto): String = when (event.kind) {
    "lead_created" -> "Заявка создана"
    "note_added" -> "Заметка добавлена"
    "note_edited" -> "Заметка изменена"
    "note_deleted" -> "Заметка удалена"
    "lead_updated" -> {
        val parts = mutableListOf<String>()
        if (
            !event.oldStatus.isNullOrBlank() &&
            !event.newStatus.isNullOrBlank() &&
            event.oldStatus != event.newStatus
        ) {
            parts += "Статус: ${leadStatusLabel(event.oldStatus)} → ${leadStatusLabel(event.newStatus)}"
        }
        val otherFields = event.changedFields.filter { it != "status" }
        if (otherFields.isNotEmpty()) {
            parts += "Изменены поля: " + otherFields.joinToString(", ") { leadFieldLabel(it) }
        }
        parts.joinToString(" · ").ifBlank { "Заявка изменена" }
    }
    else -> event.kind
}

fun leadUtmLine(lead: LeadDto): String {
    val values = listOf(
        lead.utmSource,
        lead.utmMedium,
        lead.utmCampaign,
        lead.utmContent,
        lead.utmTerm,
    ).map { it.trim() }.filter { it.isNotEmpty() }
    return if (values.isEmpty()) "—" else values.joinToString(" / ")
}

fun clipLeadText(value: String, limit: Int): String {
    val text = value.trim()
    if (text.length <= limit) return text
    return text.take((limit - 1).coerceAtLeast(0)).trimEnd() + "…"
}
