package ru.whisperrig.ui

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import ru.whisperrig.MainDispatcherRule
import ru.whisperrig.data.ApiException
import ru.whisperrig.data.DeviceDto
import ru.whisperrig.data.NetworkException
import ru.whisperrig.data.NotificationSettingsUpdateBody
import ru.whisperrig.data.QuietHoursUpdateBody
import ru.whisperrig.data.UnauthorizedException

class SettingsViewModelTest {
    @get:Rule
    val mainDispatcherRule = MainDispatcherRule()

    private val repository = FakeSettingsRepository()
    private val auth = SectionFakeAuth()

    private fun viewModel() = SettingsViewModel(repository, auth)

    @Test
    fun `start loads devices and settings once and fills quiet draft`() {
        repository.settingsHandler = {
            sampleSettings(quietEnabled = true, quietStart = "22:00", quietEnd = "07:00")
        }
        val vm = viewModel()

        vm.start()
        vm.start()

        assertEquals(2, vm.state.value.devices.size)
        assertEquals(1, repository.devicesCalls)
        assertEquals(1, repository.settingsCalls)
        assertFalse(vm.state.value.devicesLoading)
        assertFalse(vm.state.value.settingsLoading)
        assertEquals(2, vm.state.value.settings?.items?.size)
        assertTrue(vm.state.value.quietEnabled)
        assertEquals("22:00", vm.state.value.quietStart)
        assertEquals("07:00", vm.state.value.quietEnd)
    }

    @Test
    fun `revoke other device removes it and reloads devices`() {
        val vm = viewModel()
        vm.start()

        val other = DeviceDto(id = 1, name = "Браузер", kind = "web")
        vm.requestRevoke(other)
        assertEquals(1L, vm.state.value.deviceToRevoke?.id)

        vm.confirmRevoke()

        assertEquals(1L, repository.lastRevokedId)
        assertNull(vm.state.value.deviceToRevoke)
        assertEquals(SettingsNotice.DeviceRevoked, vm.state.value.notice)
        assertEquals(2, repository.devicesCalls)
        assertFalse(vm.state.value.sessionEnded)
        assertEquals(0, auth.clearCalls)
    }

    @Test
    fun `revoke current device clears session and ends`() {
        val vm = viewModel()
        vm.start()

        val current = DeviceDto(id = 2, name = "Телефон", kind = "android", current = true)
        vm.requestRevoke(current)
        vm.confirmRevoke()

        assertEquals(2L, repository.lastRevokedId)
        assertTrue(vm.state.value.sessionEnded)
        assertEquals(1, auth.clearCalls)
        assertNull(auth.token)
        assertFalse(vm.state.value.revoking)
    }

    @Test
    fun `category toggle sends device-scoped update and applies response`() {
        val vm = viewModel()
        vm.start()

        vm.setCategory("backup", false)

        assertEquals(1, repository.updateCalls)
        assertEquals(
            NotificationSettingsUpdateBody(scope = "device", categories = mapOf("backup" to false)),
            repository.lastUpdateBody,
        )
        assertEquals(false, vm.state.value.settings?.categories?.get("backup"))
        assertFalse(vm.state.value.updating)
    }

    @Test
    fun `quiet hours validation rejects bad format and equal times`() {
        val vm = viewModel()
        vm.start()

        vm.setQuietStart("9:00")
        vm.saveQuietHours()
        assertEquals(QuietHoursValidation.Format, vm.state.value.quietError)
        assertEquals(0, repository.updateCalls)

        vm.setQuietEnabled(true)
        assertEquals(QuietHoursValidation.Format, vm.state.value.quietError)
        assertFalse(vm.state.value.quietEnabled)
        assertEquals(0, repository.updateCalls)

        vm.setQuietStart("08:00")
        vm.setQuietEnd("08:00")
        vm.saveQuietHours()
        assertEquals(QuietHoursValidation.Same, vm.state.value.quietError)
        assertEquals(0, repository.updateCalls)
    }

    @Test
    fun `quiet hours toggle and save send device-scoped quiet hours`() {
        val vm = viewModel()
        vm.start()

        vm.setQuietStart("23:00")
        vm.setQuietEnd("08:00")
        vm.setQuietEnabled(true)

        assertEquals(1, repository.updateCalls)
        assertEquals(
            NotificationSettingsUpdateBody(
                scope = "device",
                quietHours = QuietHoursUpdateBody(enabled = true, start = "23:00", end = "08:00"),
            ),
            repository.lastUpdateBody,
        )
        assertEquals(SettingsNotice.QuietHoursSaved, vm.state.value.notice)
        assertTrue(vm.state.value.quietEnabled)
        assertNull(vm.state.value.quietError)
    }

    @Test
    fun `save quiet error from server keeps error and stops updating`() {
        repository.updateHandler = { throw ApiException(400, "invalid_quiet_hours", "Некорректные тихие часы") }
        val vm = viewModel()
        vm.start()

        vm.setQuietEnabled(true)

        assertEquals(DashboardError.Server("Некорректные тихие часы"), vm.state.value.actionError)
        assertFalse(vm.state.value.updating)
        assertFalse(vm.state.value.quietEnabled)
    }

    @Test
    fun `logout ends session even if server unavailable`() {
        val vm = viewModel()
        vm.start()

        vm.logout()

        assertEquals(1, auth.logoutCalls)
        assertTrue(vm.state.value.sessionEnded)
        assertFalse(vm.state.value.loggingOut)
    }

    @Test
    fun `load errors are stored and unauthorized ends session`() {
        repository.devicesHandler = { throw NetworkException("offline") }
        repository.settingsHandler = { throw ApiException(500, "server_error", "Сбой сервера") }
        val vm = viewModel()

        vm.start()

        assertEquals(DashboardError.Network, vm.state.value.devicesError)
        assertEquals(DashboardError.Server("Сбой сервера"), vm.state.value.settingsError)
        assertFalse(vm.state.value.devicesLoading)
        assertFalse(vm.state.value.settingsLoading)

        repository.devicesHandler = { throw UnauthorizedException() }
        vm.refresh()
        assertTrue(vm.state.value.sessionEnded)
        assertEquals(1, auth.clearCalls)
    }
}
