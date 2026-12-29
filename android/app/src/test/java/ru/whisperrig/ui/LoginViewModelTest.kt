package ru.whisperrig.ui

import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import ru.whisperrig.MainDispatcherRule
import ru.whisperrig.data.ApiException
import ru.whisperrig.data.AuthRepository
import ru.whisperrig.data.NetworkException
import ru.whisperrig.data.UserDto

private class FakeAuthRepository(
    var serverUrl: String = "https://default.example",
) : AuthRepository {
    data class LoginCall(
        val serverUrl: String,
        val username: String,
        val password: String,
        val deviceName: String,
        val remember: Boolean,
    )

    override val defaultServerUrl: String = "https://default.example"
    val loginCalls = mutableListOf<LoginCall>()
    var token: String? = null
    var loginHandler: suspend (LoginCall) -> UserDto = { UserDto(id = 1, username = it.username) }

    override fun currentServerUrl(): String = serverUrl
    override fun currentToken(): String? = token
    override suspend fun restore(): UserDto? = null
    override suspend fun login(
        serverUrl: String,
        username: String,
        password: String,
        deviceName: String,
        remember: Boolean,
    ): UserDto {
        val call = LoginCall(serverUrl, username, password, deviceName, remember)
        loginCalls += call
        return loginHandler(call)
    }

    override suspend fun logout() = Unit
    override suspend fun clearSession() = Unit
}

class LoginViewModelTest {
    @get:Rule
    val mainDispatcherRule = MainDispatcherRule()

    private fun viewModel(auth: FakeAuthRepository = FakeAuthRepository()) =
        LoginViewModel(auth, deviceName = "Test Phone")

    @Test
    fun `initial state has saved server url`() {
        val auth = FakeAuthRepository(serverUrl = "https://panel.example")
        val vm = viewModel(auth)

        assertEquals("https://panel.example", vm.state.value.serverUrl)
        assertTrue(vm.state.value.rememberDevice)
        assertFalse(vm.state.value.busy)
        assertNull(vm.state.value.error)
    }

    @Test
    fun `validates required fields before network call`() {
        val auth = FakeAuthRepository()
        val vm = viewModel(auth)
        vm.onUsernameChange("kate")
        vm.onPasswordChange("secret")

        vm.onServerUrlChange("")
        vm.submit()
        assertEquals(LoginError.ServerUrlRequired, vm.state.value.error)

        vm.onServerUrlChange("ftp://example.com")
        vm.submit()
        assertEquals(LoginError.ServerUrlInvalid, vm.state.value.error)

        vm.onServerUrlChange("https://example.com")
        vm.onPasswordChange("")
        vm.submit()
        assertEquals(LoginError.CredentialsRequired, vm.state.value.error)

        assertTrue(auth.loginCalls.isEmpty())
    }

    @Test
    fun `release build rejects http server url before network call`() {
        val auth = FakeAuthRepository()
        val vm = LoginViewModel(auth, deviceName = "Test Phone", allowCleartextHttp = false)
        vm.onServerUrlChange("http://192.0.2.10:8799")
        vm.onUsernameChange("kate")
        vm.onPasswordChange("secret")

        vm.submit()

        assertEquals(LoginError.ServerUrlInsecure, vm.state.value.error)
        assertTrue(auth.loginCalls.isEmpty())
    }

    @Test
    fun `debug build accepts http server url`() = runTest {
        val auth = FakeAuthRepository()
        val vm = viewModel(auth)
        vm.onServerUrlChange("http://192.0.2.10:8799/")
        vm.onUsernameChange("kate")
        vm.onPasswordChange("secret")

        vm.submit()

        assertEquals("http://192.0.2.10:8799", auth.loginCalls.single().serverUrl)
    }

    @Test
    fun `successful login normalizes input and clears password`() = runTest {
        val auth = FakeAuthRepository()
        auth.loginHandler = { UserDto(id = 7, username = "kate") }
        val vm = viewModel(auth)
        vm.onServerUrlChange("example.com/")
        vm.onUsernameChange("  kate ")
        vm.onPasswordChange("secret")
        vm.onRememberDeviceChange(false)

        vm.submit()

        val call = auth.loginCalls.single()
        assertEquals("https://example.com", call.serverUrl)
        assertEquals("kate", call.username)
        assertEquals("secret", call.password)
        assertEquals("Test Phone", call.deviceName)
        assertFalse(call.remember)
        val state = vm.state.value
        assertEquals(UserDto(id = 7, username = "kate"), state.loggedInUser)
        assertEquals("", state.password)
        assertFalse(state.busy)
        assertNull(state.error)
    }

    @Test
    fun `server error is shown and form keeps password`() = runTest {
        val auth = FakeAuthRepository()
        auth.loginHandler = { throw ApiException(401, "invalid_credentials", "Неверный логин или пароль") }
        val vm = viewModel(auth)
        vm.onUsernameChange("kate")
        vm.onPasswordChange("wrong")

        vm.submit()

        val state = vm.state.value
        assertEquals(LoginError.Server("Неверный логин или пароль"), state.error)
        assertEquals("wrong", state.password)
        assertFalse(state.busy)
        assertNull(state.loggedInUser)
    }

    @Test
    fun `rate limit message from server is shown`() = runTest {
        val auth = FakeAuthRepository()
        auth.loginHandler = {
            throw ApiException(429, "rate_limited", "Слишком много попыток входа. Повторите через 600 с.")
        }
        val vm = viewModel(auth)
        vm.onUsernameChange("kate")
        vm.onPasswordChange("wrong")

        vm.submit()

        assertEquals(
            LoginError.Server("Слишком много попыток входа. Повторите через 600 с."),
            vm.state.value.error,
        )
    }

    @Test
    fun `network error is shown`() = runTest {
        val auth = FakeAuthRepository()
        auth.loginHandler = { throw NetworkException("connection refused") }
        val vm = viewModel(auth)
        vm.onUsernameChange("kate")
        vm.onPasswordChange("secret")

        vm.submit()

        assertEquals(LoginError.Network, vm.state.value.error)
        assertFalse(vm.state.value.busy)
    }

    @Test
    fun `editing field clears previous error`() = runTest {
        val auth = FakeAuthRepository()
        auth.loginHandler = { throw NetworkException("connection refused") }
        val vm = viewModel(auth)
        vm.onUsernameChange("kate")
        vm.onPasswordChange("secret")
        vm.submit()
        assertEquals(LoginError.Network, vm.state.value.error)

        vm.onUsernameChange("kate2")

        assertNull(vm.state.value.error)
    }
}
