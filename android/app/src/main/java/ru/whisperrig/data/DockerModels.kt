package ru.whisperrig.data

import kotlinx.serialization.Serializable

@Serializable
data class DockerContainerDto(
    val name: String = "",
    val image: String = "",
    val state: String = "",
    val status: String = "",
    val health: String? = null,
    val ports: String = "",
)

@Serializable
data class DockerContainersResponseDto(
    val error: String? = null,
    val containers: List<DockerContainerDto> = emptyList(),
)

@Serializable
data class DockerLogsDto(
    val container: String = "",
    val lines: List<String> = emptyList(),
    val error: String? = null,
)

fun DockerContainerDto.isRunning(): Boolean = state.equals("running", ignoreCase = true)

fun DockerContainerDto.status(): TileStatus = when {
    !isRunning() || health == "unhealthy" -> TileStatus.ERROR
    health == "starting" -> TileStatus.WARNING
    else -> TileStatus.OK
}
