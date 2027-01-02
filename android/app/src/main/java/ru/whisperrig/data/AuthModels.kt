package ru.whisperrig.data

import kotlinx.serialization.SerialName
import kotlinx.serialization.Serializable

@Serializable
data class LoginRequest(
    val username: String,
    val password: String,
    val client: String,
    @SerialName("device_name") val deviceName: String? = null,
)

@Serializable
data class UserDto(
    val id: Long = 0,
    val username: String = "",
)

@Serializable
data class DeviceDto(
    val id: Long = 0,
    val name: String = "",
    val kind: String = "",
    @SerialName("created_at") val createdAt: String? = null,
    @SerialName("last_seen_at") val lastSeenAt: String? = null,
    val current: Boolean = false,
)

@Serializable
data class LoginResponse(
    val user: UserDto,
    val device: DeviceDto = DeviceDto(),
    val token: String,
)

@Serializable
data class FeaturesDto(
    val leads: Boolean = false,
)

@Serializable
data class MeResponse(
    val user: UserDto,
    val device: DeviceDto = DeviceDto(),
    @SerialName("auth_method") val authMethod: String? = null,
    val features: FeaturesDto = FeaturesDto(),
)

@Serializable
data class ErrorEnvelope(val error: ErrorBody = ErrorBody())

@Serializable
data class ErrorBody(val code: String = "", val message: String = "")
