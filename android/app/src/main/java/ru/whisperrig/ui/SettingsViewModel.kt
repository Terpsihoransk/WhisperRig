package ru.whisperrig.ui

import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import ru.whisperrig.data.AuthRepository
import ru.whisperrig.data.DeviceDto
import ru.whisperrig.data.NotificationSettingsDto
import ru.whisperrig.data.NotificationSettingsUpdateBody
import ru.whisperrig.data.QuietHoursUpdateBody
import ru.whisperrig.data.SettingsRepository
import ru.whisperrig.data.UnauthorizedException
import ru.whisperrig.data.isValidQuietTime

enum class QuietHoursValidation { Format, Same }

enum class SettingsNotice { DeviceRevoked, QuietHoursSaved }

data class SettingsUiState(
    val devicesLoading: Boolean = true,
    val devices: List<DeviceDto> = emptyList(),
    val devicesError: DashboardError? = null,
    val settingsLoading: Boolean = true,
    val settings: NotificationSettingsDto? = null,
    val settingsError: DashboardError? = null,
    val updating: Boolean = false,
    val quietEnabled: Boolean = false,
    val quietStart: String = "23:00",
    val quietEnd: String = "08:00",
    val quietError: QuietHoursValidation? = null,
    val actionError: DashboardError? = null,
    val notice: SettingsNotice? = null,
    val deviceToRevoke: DeviceDto? = null,
    val revoking: Boolean = false,
    val loggingOut: Boolean = false,
    val sessionEnded: Boolean = false,
)

class SettingsViewModel(
    private val repository: SettingsRepository,
    private val auth: AuthRepository,
) : ViewModel() {
    private val _state = MutableStateFlow(SettingsUiState())
    val state: StateFlow<SettingsUiState> = _state
    private var started = false

    fun start() {
        if (started) return
        started = true
        viewModelScope.launch { loadDevices() }
        viewModelScope.launch { loadSettings() }
    }

    fun refresh() {
        if (_state.value.sessionEnded) return
        viewModelScope.launch { loadDevices() }
        viewModelScope.launch { loadSettings() }
    }

    fun setCategory(key: String, enabled: Boolean) {
        if (_state.value.updating) return
        _state.update { it.copy(updating = true, actionError = null, notice = null) }
        viewModelScope.launch {
            try {
                val updated = repository.updateNotificationSettings(
                    NotificationSettingsUpdateBody(scope = "device", categories = mapOf(key to enabled)),
                )
                _state.update { it.copy(updating = false, settings = updated, settingsError = null) }
            } catch (e: CancellationException) {
                throw e
            } catch (e: UnauthorizedException) {
                endSession()
            } catch (e: Exception) {
                _state.update { it.copy(updating = false, actionError = exceptionToError(e)) }
            }
        }
    }

    fun setQuietEnabled(enabled: Boolean) {
        saveQuietHours(enabled)
    }

    fun setQuietStart(value: String) {
        _state.update { it.copy(quietStart = value, quietError = null) }
    }

    fun setQuietEnd(value: String) {
        _state.update { it.copy(quietEnd = value, quietError = null) }
    }

    fun saveQuietHours() {
        saveQuietHours(_state.value.quietEnabled)
    }

    private fun saveQuietHours(enabled: Boolean) {
        val current = _state.value
        if (current.updating) return
        val start = current.quietStart.trim()
        val end = current.quietEnd.trim()
        val validation = when {
            !isValidQuietTime(start) || !isValidQuietTime(end) -> QuietHoursValidation.Format
            start == end -> QuietHoursValidation.Same
            else -> null
        }
        if (validation != null) {
            _state.update { it.copy(quietError = validation) }
            return
        }
        _state.update {
            it.copy(updating = true, quietError = null, actionError = null, notice = null)
        }
        viewModelScope.launch {
            try {
                val updated = repository.updateNotificationSettings(
                    NotificationSettingsUpdateBody(
                        scope = "device",
                        quietHours = QuietHoursUpdateBody(
                            enabled = enabled,
                            start = start,
                            end = end,
                        ),
                    ),
                )
                _state.update {
                    it.copy(
                        updating = false,
                        settings = updated,
                        settingsError = null,
                        quietEnabled = updated.quietHours.enabled,
                        quietStart = updated.quietHours.start,
                        quietEnd = updated.quietHours.end,
                        notice = SettingsNotice.QuietHoursSaved,
                    )
                }
            } catch (e: CancellationException) {
                throw e
            } catch (e: UnauthorizedException) {
                endSession()
            } catch (e: Exception) {
                _state.update { it.copy(updating = false, actionError = exceptionToError(e)) }
            }
        }
    }

    fun requestRevoke(device: DeviceDto) {
        _state.update { it.copy(deviceToRevoke = device, actionError = null, notice = null) }
    }

    fun cancelRevoke() {
        if (_state.value.revoking) return
        _state.update { it.copy(deviceToRevoke = null) }
    }

    fun confirmRevoke() {
        val current = _state.value
        val device = current.deviceToRevoke ?: return
        if (current.revoking) return
        _state.update { it.copy(revoking = true, actionError = null, notice = null) }
        viewModelScope.launch {
            try {
                repository.revokeDevice(device.id)
                if (device.current) {
                    runCatching { auth.clearSession() }
                    _state.update {
                        it.copy(revoking = false, deviceToRevoke = null, sessionEnded = true)
                    }
                } else {
                    _state.update {
                        it.copy(
                            revoking = false,
                            deviceToRevoke = null,
                            notice = SettingsNotice.DeviceRevoked,
                        )
                    }
                    loadDevicesInternal()
                }
            } catch (e: CancellationException) {
                throw e
            } catch (e: UnauthorizedException) {
                endSession()
            } catch (e: Exception) {
                _state.update {
                    it.copy(revoking = false, deviceToRevoke = null, actionError = exceptionToError(e))
                }
            }
        }
    }

    fun logout() {
        if (_state.value.loggingOut) return
        _state.update { it.copy(loggingOut = true, actionError = null) }
        viewModelScope.launch {
            try {
                auth.logout()
            } catch (e: kotlinx.coroutines.CancellationException) {
                throw e
            } catch (e: Exception) {
                _state.update { it.copy(loggingOut = false, actionError = DashboardError.Network) }
                return@launch
            }
            _state.update { it.copy(loggingOut = false, sessionEnded = true) }
        }
    }

    fun consumeSessionEnded() {
        _state.update { it.copy(sessionEnded = false) }
    }

    private suspend fun loadDevices() {
        loadDevicesInternal()
    }

    private suspend fun loadDevicesInternal() {
        _state.update { it.copy(devicesLoading = true, devicesError = null) }
        try {
            val devices = repository.fetchDevices()
            _state.update { it.copy(devicesLoading = false, devices = devices, devicesError = null) }
        } catch (e: CancellationException) {
            throw e
        } catch (e: UnauthorizedException) {
            endSession()
        } catch (e: Exception) {
            _state.update { it.copy(devicesLoading = false, devicesError = exceptionToError(e)) }
        }
    }

    private suspend fun loadSettings() {
        _state.update { it.copy(settingsLoading = true, settingsError = null) }
        try {
            val settings = repository.fetchNotificationSettings()
            _state.update {
                it.copy(
                    settingsLoading = false,
                    settings = settings,
                    settingsError = null,
                    quietEnabled = settings.quietHours.enabled,
                    quietStart = settings.quietHours.start,
                    quietEnd = settings.quietHours.end,
                    quietError = null,
                )
            }
        } catch (e: CancellationException) {
            throw e
        } catch (e: UnauthorizedException) {
            endSession()
        } catch (e: Exception) {
            _state.update { it.copy(settingsLoading = false, settingsError = exceptionToError(e)) }
        }
    }

    private suspend fun endSession() {
        runCatching { auth.clearSession() }
        _state.update {
            it.copy(
                sessionEnded = true,
                devicesLoading = false,
                settingsLoading = false,
                updating = false,
                revoking = false,
                loggingOut = false,
            )
        }
    }
}
