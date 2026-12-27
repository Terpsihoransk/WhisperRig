package ru.whisperrig.data

import kotlinx.serialization.SerialName
import kotlinx.serialization.Serializable
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.contentOrNull

@Serializable
data class NotificationItem(
    val id: Long = 0,
    val category: String = "",
    val kind: String = "alert",
    val title: String = "",
    val body: String = "",
    val data: Map<String, JsonElement> = emptyMap(),
    @SerialName("created_at") val createdAt: String = "",
)

enum class NotificationCategory(val key: String, val channelId: String) {
    OPENCODE_REPLY("opencode_reply", "whisperrig_opencode_reply"),
    SERVICE("service", "whisperrig_service"),
    DISPATCHER("dispatcher", "whisperrig_dispatcher"),
    AGENT_JOB("agent_job", "whisperrig_agent_job"),
    BACKUP("backup", "whisperrig_backup"),
    SUBSCRIPTION("subscription", "whisperrig_subscription"),
    JARVIS("jarvis", "whisperrig_jarvis"),
    ;

    companion object {
        // Неизвестную категорию показываем как проблему сервиса, а не теряем событие.
        fun fromKey(key: String?): NotificationCategory = entries.firstOrNull { it.key == key } ?: SERVICE
    }
}

enum class NotificationSection(val key: String) {
    SERVER("server"),
    DOCKER("docker"),
    DISPATCHER("dispatcher"),
    OPENCODE("opencode"),
    YOUTRACK("youtrack"),
    JARVIS("jarvis"),
    DASHBOARD("dashboard"),
    ;

    companion object {
        fun fromKey(key: String?): NotificationSection? = entries.firstOrNull { it.key == key }
    }
}

/** Раздел, который открывает нажатие на уведомление: из data.section или по категории. */
fun NotificationItem.targetSection(): NotificationSection {
    val explicit = (data["section"] as? JsonPrimitive)?.contentOrNull
    NotificationSection.fromKey(explicit)?.let { return it }
    return when (NotificationCategory.fromKey(category)) {
        NotificationCategory.OPENCODE_REPLY -> NotificationSection.OPENCODE
        NotificationCategory.DISPATCHER, NotificationCategory.AGENT_JOB -> NotificationSection.DISPATCHER
        NotificationCategory.JARVIS -> NotificationSection.JARVIS
        NotificationCategory.SERVICE -> NotificationSection.SERVER
        NotificationCategory.BACKUP, NotificationCategory.SUBSCRIPTION -> NotificationSection.SERVER
    }
}
