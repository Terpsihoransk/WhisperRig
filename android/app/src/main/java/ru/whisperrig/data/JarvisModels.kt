package ru.whisperrig.data

import kotlinx.serialization.SerialName
import kotlinx.serialization.Serializable
import kotlinx.serialization.json.JsonObject
import java.time.Instant
import java.time.LocalDateTime
import java.time.format.DateTimeFormatter
import java.time.format.ResolverStyle
import java.util.Base64
import kotlin.math.roundToInt

const val JARVIS_SERVICE_UNIT = "jarvis-voice"
const val JARVIS_MAX_VOICE_SECONDS = 15
const val JARVIS_VOICE_TIMEOUT_MS = 110_000L
const val JARVIS_WAV_HEADER_SIZE = 44

@Serializable
data class JarvisServiceInfoDto(
    val unit: String = JARVIS_SERVICE_UNIT,
    val label: String = "",
    val state: String? = null,
    val active: Boolean? = null,
    val error: String? = null,
)

@Serializable
data class JarvisRuntimeDto(
    val name: String = "",
    val host: String = "",
    val port: Int? = null,
    val pid: Int? = null,
    @SerialName("started_at") val startedAt: String? = null,
    @SerialName("uptime_sec") val uptimeSec: Double? = null,
)

@Serializable
data class JarvisAlarmDto(
    val enabled: Boolean = false,
    val time: String = "",
    @SerialName("last_fired_date") val lastFiredDate: String? = null,
)

@Serializable
data class JarvisReminderDto(
    val id: String = "",
    val kind: String = "reminder",
    val due: Double = 0.0,
    val text: String = "",
    val person: String? = null,
    val label: String? = null,
    @SerialName("repeat_sec") val repeatSec: Int? = null,
    @SerialName("repeat_label") val repeatLabel: String? = null,
)

@Serializable
data class JarvisRemindersDto(
    val count: Int = 0,
    val items: List<JarvisReminderDto> = emptyList(),
)

@Serializable
data class JarvisActivityDto(
    val state: String = "",
    @SerialName("pending_action") val pendingAction: String? = null,
    @SerialName("last_command_at") val lastCommandAt: String? = null,
    @SerialName("last_answer") val lastAnswer: String? = null,
)

@Serializable
data class JarvisSettingsDto(
    @SerialName("opencode_enabled") val opencodeEnabled: Boolean = false,
    @SerialName("weather_city") val weatherCity: String? = null,
    @SerialName("weather_city_in") val weatherCityIn: String? = null,
)

@Serializable
data class JarvisStatusPayloadDto(
    val service: JarvisRuntimeDto = JarvisRuntimeDto(),
    val activity: JarvisActivityDto = JarvisActivityDto(),
    val alarm: JarvisAlarmDto = JarvisAlarmDto(),
    val reminders: JarvisRemindersDto = JarvisRemindersDto(),
    val settings: JarvisSettingsDto = JarvisSettingsDto(),
)

@Serializable
data class JarvisStatusResponseDto(
    val service: JarvisServiceInfoDto = JarvisServiceInfoDto(),
    val available: Boolean = false,
    val jarvis: JarvisStatusPayloadDto? = null,
    val error: String? = null,
    @SerialName("error_code") val errorCode: String? = null,
)

@Serializable
data class JarvisReminderCreateBody(
    val kind: String,
    val due: Double,
    val text: String? = null,
    val person: String? = null,
    val label: String? = null,
    @SerialName("repeat_sec") val repeatSec: Int? = null,
    @SerialName("repeat_label") val repeatLabel: String? = null,
)

@Serializable
data class JarvisReminderUpdateBody(
    val kind: String? = null,
    val due: Double? = null,
    val text: String? = null,
    val person: String? = null,
    val label: String? = null,
    @SerialName("repeat_sec") val repeatSec: Int? = null,
    @SerialName("repeat_label") val repeatLabel: String? = null,
)

@Serializable
data class JarvisReminderCreateResponseDto(
    val item: JarvisReminderDto? = null,
    val created: Boolean = false,
)

@Serializable
data class JarvisReminderResponseDto(
    val item: JarvisReminderDto? = null,
)

@Serializable
data class JarvisReminderDeleteResponseDto(
    val id: String = "",
    val deleted: Boolean = false,
)

@Serializable
data class JarvisToggleBody(
    val enabled: Boolean,
)

@Serializable
data class JarvisAlarmResponseDto(
    val alarm: JarvisAlarmDto? = null,
)

@Serializable
data class JarvisAlarmTestResponseDto(
    val scheduled: Boolean = false,
    @SerialName("already_scheduled") val alreadyScheduled: Boolean = false,
)

@Serializable
data class JarvisSettingsResponseDto(
    val settings: JarvisSettingsDto = JarvisSettingsDto(),
)

@Serializable
data class JarvisCommandBody(
    val text: String,
    val person: String? = null,
)

@Serializable
data class JarvisCommandResponseDto(
    val handled: Boolean = false,
    val answer: String? = null,
    val person: String = "",
    val text: String = "",
    val message: String? = null,
)

@Serializable
data class JarvisVoiceAudioDto(
    val mime: String = "audio/wav",
    val format: String? = null,
    val base64: String = "",
)

@Serializable
data class JarvisVoiceResponseDto(
    val ok: Boolean = false,
    val user: String = "",
    val person: String = "",
    val text: String = "",
    val handled: Boolean = false,
    val answer: String? = null,
    val audio: JarvisVoiceAudioDto? = null,
    val message: String? = null,
)

@Serializable
data class JarvisAuditResponseDto(
    val items: List<JsonObject> = emptyList(),
)

private val JARVIS_DUE_FORMAT: DateTimeFormatter = DateTimeFormatter
    .ofPattern("dd.MM.uuuu HH:mm")
    .withResolverStyle(ResolverStyle.STRICT)
private val JARVIS_DUE_FORMATTER: DateTimeFormatter = JARVIS_DUE_FORMAT.withZone(SERVER_ZONE)

fun formatJarvisDue(seconds: Double): String {
    if (!seconds.isFinite() || seconds <= 0.0) return "—"
    return runCatching {
        JARVIS_DUE_FORMATTER.format(Instant.ofEpochSecond(seconds.toLong()))
    }.getOrElse { "—" }
}

fun formatJarvisDueInput(seconds: Double): String {
    if (!seconds.isFinite() || seconds <= 0.0) return ""
    return runCatching {
        JARVIS_DUE_FORMATTER.format(Instant.ofEpochSecond(seconds.toLong()))
    }.getOrElse { "" }
}

/** Время вводится и показывается в часовом поясе сервера (UTC+7). */
fun parseJarvisDueInput(value: String): Double? {
    val text = value.trim()
    if (text.isEmpty()) return null
    return runCatching {
        val local = LocalDateTime.parse(text, JARVIS_DUE_FORMAT)
        val seconds = local.atOffset(SERVER_ZONE).toEpochSecond()
        if (seconds > 0) seconds.toDouble() else null
    }.getOrNull()
}

fun defaultJarvisDueInput(nowMillis: Long = System.currentTimeMillis()): String {
    val seconds = (nowMillis / 1000.0) + 3600.0
    return formatJarvisDueInput(seconds)
}

fun jarvisRepeatMinutes(repeatSec: Int?): Int? =
    repeatSec?.takeIf { it > 0 }?.let { (it / 60.0).roundToInt() }

fun decodeJarvisAudio(audio: JarvisVoiceAudioDto?): ByteArray? {
    val raw = audio?.base64?.takeIf { it.isNotBlank() } ?: return null
    if (raw.length > 12 * 1024 * 1024) return null
    return runCatching { Base64.getDecoder().decode(raw) }
        .getOrNull()
        ?.takeIf { it.isNotEmpty() }
}
