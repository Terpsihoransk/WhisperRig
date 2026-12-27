package ru.whisperrig.ui

import ru.whisperrig.data.ApiException
import ru.whisperrig.data.NetworkException

data class ActionDialogState(
    val action: String,
    val label: String,
    val unit: String? = null,
    val container: String? = null,
    val description: String = "",
)

data class ActionResultNotice(
    val ok: Boolean,
    val message: String,
)

fun exceptionToError(error: Exception): DashboardError = when (error) {
    is NetworkException -> DashboardError.Network
    is ApiException -> DashboardError.Server(error.message)
    else -> DashboardError.Network
}
