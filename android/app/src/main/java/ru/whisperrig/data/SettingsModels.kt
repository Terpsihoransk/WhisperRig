package ru.whisperrig.data

import kotlinx.serialization.SerialName
import kotlinx.serialization.Serializable

@Serializable
data class DevicesResponseDto(
    val devices: List<DeviceDto> = emptyList(),
)

@Serializable
data class NotificationCategorySettingDto(
    val key: String = "",
    val label: String = "",
    val enabled: Boolean = true,
    val source: String = "default",
)

@Serializable
data class QuietHoursSettingDto(
    val enabled: Boolean = false,
    val start: String = "23:00",
    val end: String = "08:00",
    val source: String = "default",
)

@Serializable
data class NotificationSettingsDto(
    @SerialName("device_id") val deviceId: Long = 0,
    val categories: Map<String, Boolean> = emptyMap(),
    val items: List<NotificationCategorySettingDto> = emptyList(),
    @SerialName("quiet_hours") val quietHours: QuietHoursSettingDto = QuietHoursSettingDto(),
)

@Serializable
data class QuietHoursUpdateBody(
    val enabled: Boolean,
    val start: String,
    val end: String,
)

@Serializable
data class NotificationSettingsUpdateBody(
    val scope: String,
    val categories: Map<String, Boolean>? = null,
    @SerialName("quiet_hours") val quietHours: QuietHoursUpdateBody? = null,
)

private val QUIET_TIME_RE = Regex("^([01]\\d|2[0-3]):[0-5]\\d$")

fun isValidQuietTime(value: String): Boolean = QUIET_TIME_RE.matches(value.trim())
