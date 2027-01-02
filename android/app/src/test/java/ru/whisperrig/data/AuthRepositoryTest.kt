package ru.whisperrig.data

import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertThrows
import org.junit.Assert.assertTrue
import org.junit.Test

private class FakeTokenStore : TokenStore {
    var stored: String? = null
    var saves = 0
    var clears = 0

    override suspend fun load(): String? = stored

    override suspend fun save(token: String) {
        stored = token
        saves += 1
    }

    override suspend fun clear() {
        stored = null
        clears += 1
    }
}

private class FakeSessionPrefs : SessionPrefs {
    var serverUrl: String? = null
    var username: String? = null

    override fun loadServerUrl(): String? = serverUrl

    override fun saveServerUrl(url: String) {
        serverUrl = url
    }

    override fun loadUsername(): String? = username

    override fun saveUsername(username: String) {
        this.username = username
    }

    override fun clearUsername() {
        username = null
    }
}

private class FakeAuthApi : AuthApi {
    data class LoginCall(
        val serverUrl: String,
        val username: String,
        val password: String,
        val deviceName: String,
    )

    val loginCalls = mutableListOf<LoginCall>()
    val logoutCalls = mutableListOf<Pair<String, String>>()
    val meCalls = mutableListOf<Pair<String, String>>()
    var loginError: Exception? = null
    var logoutError: Exception? = null
    var meResponse = MeResponse(user = UserDto(id = 7, username = "kate"))
    var loginResponse = LoginResponse(
        user = UserDto(id = 7, username = "kate"),
        device = DeviceDto(id = 3, name = "Test Phone"),
        token = "device-token",
    )

    override suspend fun login(
        serverUrl: String,
        username: String,
        password: String,
        deviceName: String,
    ): LoginResponse {
        loginCalls += LoginCall(serverUrl, username, password, deviceName)
        loginError?.let { throw it }
        return loginResponse
    }

    override suspend fun logout(serverUrl: String, token: String) {
        logoutCalls += serverUrl to token
        logoutError?.let { throw it }
    }

    override suspend fun me(serverUrl: String, token: String): MeResponse {
        meCalls += serverUrl to token
        return meResponse
    }
}

class AuthRepositoryTest {
    private val api = FakeAuthApi()
    private val tokenStore = FakeTokenStore()
    private val prefs = FakeSessionPrefs()
    private val repository = DefaultAuthRepository(api, tokenStore, prefs, "https://default.example")

    @Test
    fun `login with remember stores token in keystore store and remembers server and username`() = runTest {
        val user = repository.login(
            serverUrl = "example.com/",
            username = "  kate ",
            password = "secret",
            deviceName = "Test Phone",
            remember = true,
        )

        assertEquals("kate", user.username)
        assertEquals(1, api.loginCalls.size)
        val call = api.loginCalls.single()
        assertEquals("https://example.com", call.serverUrl)
        assertEquals("kate", call.username)
        assertEquals("secret", call.password)
        assertEquals("Test Phone", call.deviceName)
        assertEquals("device-token", tokenStore.stored)
        assertEquals("https://example.com", prefs.serverUrl)
        assertEquals("kate", prefs.username)
        assertEquals("device-token", repository.currentToken())
        assertEquals("https://example.com", repository.currentServerUrl())
    }

    @Test
    fun `login without remember keeps token only in memory`() = runTest {
        repository.login("https://example.com", "kate", "secret", "Test Phone", remember = false)

        assertNull(tokenStore.stored)
        assertEquals(0, tokenStore.saves)
        assertEquals("device-token", repository.currentToken())
    }

    @Test
    fun `login without remember clears previously stored token`() = runTest {
        repository.login("https://example.com", "kate", "secret", "Test Phone", remember = true)
        assertEquals("device-token", tokenStore.stored)

        repository.login("https://example.com", "kate", "secret2", "Test Phone", remember = false)

        assertNull(tokenStore.stored)
        assertEquals(1, tokenStore.saves)
        assertEquals(1, tokenStore.clears)
    }

    @Test
    fun `login error keeps session untouched`() = runTest {
        api.loginError = ApiException(401, "invalid_credentials", "Неверный логин или пароль")

        val error = runCatching {
            repository.login("https://example.com", "kate", "bad", "Test Phone", remember = true)
        }.exceptionOrNull() as ApiException

        assertEquals(401, error.status)
        assertEquals("Неверный логин или пароль", error.message)
        assertNull(tokenStore.stored)
        assertNull(repository.currentToken())
    }

    @Test
    fun `restore returns stored user and token`() = runTest {
        tokenStore.stored = "saved-token"
        prefs.username = "stepan"

        val user = repository.restore()

        assertNotNull(user)
        assertEquals("stepan", user!!.username)
        assertEquals("saved-token", repository.currentToken())
    }

    @Test
    fun `restore clears token when username is missing`() = runTest {
        tokenStore.stored = "saved-token"
        prefs.username = null

        val user = repository.restore()

        assertNull(user)
        assertNull(tokenStore.stored)
        assertNull(repository.currentToken())
    }

    @Test
    fun `logout revokes on server and clears local session`() = runTest {
        repository.login("https://example.com", "kate", "secret", "Test Phone", remember = true)

        repository.logout()

        assertEquals(listOf("https://example.com" to "device-token"), api.logoutCalls)
        assertNull(tokenStore.stored)
        assertNull(prefs.username)
        assertNull(repository.currentToken())
    }

    @Test
    fun `logout can be retried when server is unavailable`() = runTest {
        repository.login("https://example.com", "kate", "secret", "Test Phone", remember = true)
        api.logoutError = NetworkException("нет связи")

        val failure = runCatching { repository.logout() }.exceptionOrNull()
        assertEquals(api.logoutError, failure)
        assertEquals("device-token", repository.currentToken())
        api.logoutError = null
        repository.logout()
        assertNull(tokenStore.stored)
        assertNull(repository.currentToken())
    }

    @Test
    fun `clearSession drops token without network call`() = runTest {
        repository.login("https://example.com", "kate", "secret", "Test Phone", remember = true)

        repository.clearSession()

        assertNull(tokenStore.stored)
        assertNull(repository.currentToken())
        assertEquals(0, api.logoutCalls.size)
    }

    @Test
    fun `fetchMe sends token to me endpoint and returns features`() = runTest {
        repository.login("https://example.com", "kate", "secret", "Test Phone", remember = true)
        api.meResponse = MeResponse(
            user = UserDto(id = 7, username = "kate"),
            features = FeaturesDto(leads = true),
        )

        val me = repository.fetchMe()

        assertEquals(listOf("https://example.com" to "device-token"), api.meCalls)
        assertTrue(me.features.leads)

        repository.clearSession()
        val error = runCatching { repository.fetchMe() }.exceptionOrNull()
        assertTrue(error is UnauthorizedException)
    }

    @Test
    fun `normalizes server urls`() {
        assertEquals("https://example.com", normalizeServerUrl(" example.com/ "))
        assertEquals("http://192.0.2.10:8799", normalizeServerUrl("http://192.0.2.10:8799/"))
        assertEquals("https://example.com/panel", normalizeServerUrl("https://example.com/panel/"))
        assertThrows(IllegalArgumentException::class.java) { normalizeServerUrl(" ") }
        assertThrows(IllegalArgumentException::class.java) { normalizeServerUrl("ftp://example.com") }
        assertThrows(IllegalArgumentException::class.java) { normalizeServerUrl("https://") }
    }

    @Test
    fun `normalizes cleartext http only when explicitly allowed`() {
        assertEquals("http://192.0.2.10:8799", normalizeServerUrl("http://192.0.2.10:8799/", allowCleartextHttp = true))
        assertEquals("https://192.0.2.10:8799", normalizeServerUrl("192.0.2.10:8799/", allowCleartextHttp = false))
        assertEquals("https://example.com/panel", normalizeServerUrl("https://example.com/panel/", allowCleartextHttp = false))
        val error = assertThrows(IllegalArgumentException::class.java) {
            normalizeServerUrl("http://192.0.2.10:8799/", allowCleartextHttp = false)
        }
        assertTrue(error is InsecureServerUrlException)
    }
}
