package ru.whisperrig.data

import ru.whisperrig.BuildConfig

interface AuthRepository {
    val defaultServerUrl: String
    fun currentServerUrl(): String
    fun currentToken(): String?

    suspend fun restore(): UserDto?
    suspend fun login(
        serverUrl: String,
        username: String,
        password: String,
        deviceName: String,
        remember: Boolean,
    ): UserDto

    suspend fun logout()
    suspend fun clearSession()

    /** Безопасный дефолт для тестовых фейков: доступ к разделам закрыт. */
    suspend fun fetchMe(): MeResponse = MeResponse(user = UserDto())
}

/** Release-манифест запрещает cleartext, поэтому http:// отклоняется до сетевого запроса. */
class InsecureServerUrlException : IllegalArgumentException("В этой сборке адрес сервера должен начинаться с https://")

fun normalizeServerUrl(input: String, allowCleartextHttp: Boolean = BuildConfig.DEBUG): String {
    val trimmed = input.trim()
    require(trimmed.isNotEmpty()) { "Укажите адрес сервера" }
    val withScheme = when {
        trimmed.startsWith("https://", ignoreCase = true) -> trimmed
        trimmed.startsWith("http://", ignoreCase = true) -> {
            if (!allowCleartextHttp) throw InsecureServerUrlException()
            trimmed
        }
        trimmed.contains("://") -> throw IllegalArgumentException(
            if (allowCleartextHttp) {
                "Адрес сервера должен начинаться с http:// или https://"
            } else {
                "Адрес сервера должен начинаться с https://"
            },
        )
        else -> "https://$trimmed"
    }
    val schemeEnd = withScheme.indexOf("://") + 3
    val host = withScheme.substring(schemeEnd).substringBefore('/')
    if (host.isBlank() || host.any { it.isWhitespace() }) {
        throw IllegalArgumentException("Некорректный адрес сервера")
    }
    return withScheme.trimEnd('/')
}

class DefaultAuthRepository(
    private val api: AuthApi,
    private val tokenStore: TokenStore,
    private val prefs: SessionPrefs,
    override val defaultServerUrl: String = BuildConfig.SERVER_URL,
) : AuthRepository {
    private var token: String? = null
    private var serverUrl: String = prefs.loadServerUrl()?.takeIf { it.isNotBlank() } ?: defaultServerUrl

    override fun currentServerUrl(): String = serverUrl

    override fun currentToken(): String? = token

    override suspend fun restore(): UserDto? {
        val stored = tokenStore.load()
        val username = prefs.loadUsername()
        if (stored.isNullOrBlank() || username.isNullOrBlank()) {
            if (stored != null) tokenStore.clear()
            token = null
            return null
        }
        token = stored
        return UserDto(username = username)
    }

    override suspend fun login(
        serverUrl: String,
        username: String,
        password: String,
        deviceName: String,
        remember: Boolean,
    ): UserDto {
        val normalized = normalizeServerUrl(serverUrl)
        val response = api.login(normalized, username.trim(), password, deviceName)
        this.serverUrl = normalized
        token = response.token
        prefs.saveServerUrl(normalized)
        prefs.saveUsername(response.user.username)
        if (remember) {
            tokenStore.save(response.token)
        } else {
            tokenStore.clear()
        }
        return response.user
    }

    override suspend fun logout() {
        val activeToken = token
        val activeUrl = serverUrl
        if (activeToken != null) api.logout(activeUrl, activeToken)
        if (token == activeToken) clearSession()
    }

    override suspend fun clearSession() {
        token = null
        tokenStore.clear()
        prefs.clearUsername()
    }

    override suspend fun fetchMe(): MeResponse {
        val activeToken = token ?: throw UnauthorizedException()
        return api.me(serverUrl, activeToken)
    }
}
