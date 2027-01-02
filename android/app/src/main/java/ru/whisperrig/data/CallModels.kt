package ru.whisperrig.data

import kotlinx.serialization.Serializable

@Serializable
data class CallAckBody(
    val action: String,
)

@Serializable
data class CallAckResponseDto(
    val id: Long = 0,
    val state: String = "",
)
