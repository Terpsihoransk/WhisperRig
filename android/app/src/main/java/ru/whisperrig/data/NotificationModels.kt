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

@Serializable
data class CallStateFrame(
    @SerialName("call_id") val callId: Long = 0,
    val state: String = "",
    val from: String = "",
    val to: String = "",
    val phrase: String = "",
    @SerialName("expires_at") val expiresAt: String = "",
)

data class IncomingCall(
    val callId: Long,
    val from: String,
    val to: String,
    val phrase: String,
    val expiresAt: String,
    val expiresAtMillis: Long?,
    val hasAudio: Boolean,
) {
    val callerName: String get() = callUserName(from)
    val calleeName: String get() = callUserName(to)
}

fun callUserName(user: String): String = when (user) {
    "kate" -> "Катя"
    "stepan" -> "Стёпа"
    else -> user
}

fun callExpiresAtMillis(expiresAt: String): Long? =
    runCatching {
        // OffsetDateTime принимает и +00:00, и Z (Instant.parse на Android 12 не принимает +00:00).
        java.time.OffsetDateTime.parse(expiresAt).toInstant().toEpochMilli()
    }.getOrNull()

fun NotificationItem.asIncomingCall(): IncomingCall? {
    if (category != NotificationCategory.CALL.key) return null
    val callId = (data["call_id"] as? JsonPrimitive)?.contentOrNull?.toLongOrNull() ?: return null
    val from = (data["from"] as? JsonPrimitive)?.contentOrNull.orEmpty()
    val to = (data["to"] as? JsonPrimitive)?.contentOrNull.orEmpty()
    val phrase = (data["phrase"] as? JsonPrimitive)?.contentOrNull?.takeIf { it.isNotBlank() } ?: body
    val expiresAt = (data["expires_at"] as? JsonPrimitive)?.contentOrNull.orEmpty()
    val hasAudio = (data["has_audio"] as? JsonPrimitive)?.contentOrNull == "true"
    return IncomingCall(callId, from, to, phrase, expiresAt, callExpiresAtMillis(expiresAt), hasAudio)
}

object CallPlaybackPolicy {
    private val endStates = setOf("accepted", "declined", "canceled", "expired")

    fun shouldRing(call: IncomingCall, nowMillis: Long): Boolean =
        call.expiresAtMillis == null || call.expiresAtMillis > nowMillis

    fun endsCall(state: String): Boolean = state in endStates
}

enum class NotificationCategory(val key: String, val channelId: String) {
    OPENCODE_REPLY("opencode_reply", "whisperrig_opencode_reply"),
    SERVICE("service", "whisperrig_service"),
    DISPATCHER("dispatcher", "whisperrig_dispatcher"),
    AGENT_JOB("agent_job", "whisperrig_agent_job"),
    BACKUP("backup", "whisperrig_backup"),
    SUBSCRIPTION("subscription", "whisperrig_subscription"),
    JARVIS("jarvis", "whisperrig_jarvis"),
    CALL("call", "whisperrig_call"),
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
        NotificationCategory.CALL -> NotificationSection.DASHBOARD
    }
}
