package ru.whisperrig.data

import kotlinx.serialization.SerialName
import kotlinx.serialization.Serializable
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.contentOrNull

@Serializable
data class ServerUnitDto(
    val unit: String = "",
    val label: String = "",
)

@Serializable
data class ServerActionOptionDto(
    val action: String = "",
    val label: String = "",
)

@Serializable
data class CleanupActionDto(
    val action: String = "",
    val label: String = "",
)

@Serializable
data class RebootActionDto(
    val action: String = "",
    val label: String = "",
    val word: String = "",
    @SerialName("delay_seconds") val delaySeconds: Int = 0,
)

@Serializable
data class ServerCatalogDto(
    val units: List<ServerUnitDto> = emptyList(),
    @SerialName("service_actions") val serviceActions: List<ServerActionOptionDto> = emptyList(),
    @SerialName("docker_actions") val dockerActions: List<ServerActionOptionDto> = emptyList(),
    val cleanup: CleanupActionDto = CleanupActionDto(),
    val reboot: RebootActionDto = RebootActionDto(),
    @SerialName("log_units") val logUnits: List<ServerUnitDto> = emptyList(),
    @SerialName("ttl_seconds") val ttlSeconds: Double = 0.0,
)

// Остановка диспетчера может ждать завершения job до 10 минут (TimeoutStopSec=3700).
const val ACTION_CONFIRM_TIMEOUT_MS = 620_000L

@Serializable
data class ConfirmationDto(
    @SerialName("confirmation_id") val confirmationId: String = "",
    val action: String = "",
    val label: String = "",
    val unit: String? = null,
    val container: String? = null,
    @SerialName("expires_at") val expiresAt: String = "",
    @SerialName("ttl_seconds") val ttlSeconds: Double = 0.0,
    @SerialName("requires_word") val requiresWord: Boolean = false,
)

@Serializable
data class ActionResultDto(
    val action: String = "",
    val label: String = "",
    val unit: String? = null,
    val container: String? = null,
    val status: String = "error",
    val message: String = "",
)

@Serializable
data class ServerLogsDto(
    val unit: String = "",
    val label: String = "",
    val lines: List<String> = emptyList(),
    val error: String? = null,
)

@Serializable
data class AuditItemDto(
    val id: Long = 0,
    val at: String = "",
    @SerialName("user_id") val userId: Long? = null,
    val username: String? = null,
    val event: String = "",
    val details: Map<String, JsonElement> = emptyMap(),
    val action: String? = null,
    val unit: String? = null,
    val container: String? = null,
    val result: String? = null,
    val message: String? = null,
)

@Serializable
data class AuditResponseDto(
    val items: List<AuditItemDto> = emptyList(),
)

@Serializable
data class ActionRequestBody(
    val action: String,
    val unit: String? = null,
    val container: String? = null,
)

@Serializable
data class ActionConfirmBody(
    @SerialName("confirmation_id") val confirmationId: String,
    val word: String? = null,
)

/** Подписи действий и сервисов из каталога; если элемента нет, возвращается его код. */
fun ServerCatalogDto.actionLabel(action: String?): String {
    if (action.isNullOrBlank()) return "—"
    return serviceActions.firstOrNull { it.action == action }?.label
        ?: dockerActions.firstOrNull { it.action == action }?.label
        ?: cleanup.label.takeIf { cleanup.action == action && it.isNotBlank() }
        ?: reboot.label.takeIf { reboot.action == action && it.isNotBlank() }
        ?: action
}

fun ServerCatalogDto.unitLabel(unit: String?): String {
    if (unit.isNullOrBlank()) return "—"
    return units.firstOrNull { it.unit == unit }?.label
        ?: logUnits.firstOrNull { it.unit == unit }?.label
        ?: unit
}

fun AuditItemDto.logName(): String? {
    val value = details["log"] as? JsonPrimitive ?: return null
    return value.contentOrNull?.takeIf { it.isNotBlank() }
}

fun AuditItemDto.isLogsEvent(): Boolean =
    action == "logs.read" || action == "dispatcher.logs" || event == "logs_refused"
