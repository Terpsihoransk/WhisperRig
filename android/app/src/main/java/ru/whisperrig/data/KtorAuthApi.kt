package ru.whisperrig.data

import io.ktor.client.HttpClient
import io.ktor.client.call.body
import io.ktor.client.plugins.HttpTimeout
import io.ktor.client.plugins.contentnegotiation.ContentNegotiation
import io.ktor.client.plugins.websocket.WebSockets
import io.ktor.client.request.header
import io.ktor.client.request.post
import io.ktor.client.request.setBody
import io.ktor.client.statement.HttpResponse
import io.ktor.client.statement.bodyAsText
import io.ktor.http.ContentType
import io.ktor.http.HttpHeaders
import io.ktor.http.isSuccess
import io.ktor.http.contentType
import io.ktor.serialization.kotlinx.json.json
import kotlinx.coroutines.CancellationException
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.contentOrNull

val WhisperRigJson: Json = Json {
    ignoreUnknownKeys = true
    explicitNulls = false
    coerceInputValues = true
}

fun createHttpClient(): HttpClient = HttpClient {
    install(ContentNegotiation) {
        json(WhisperRigJson)
    }
    install(WebSockets)
    install(HttpTimeout) {
        connectTimeoutMillis = 5_000
        requestTimeoutMillis = 15_000
        socketTimeoutMillis = 15_000
    }
}

open class ApiException(
    val status: Int,
    val code: String?,
    override val message: String,
) : Exception(message)

class UnauthorizedException(
    message: String = "Сессия недействительна или отозвана",
) : ApiException(401, "unauthorized", message)

class NetworkException(
    override val message: String,
    cause: Throwable? = null,
) : Exception(message, cause)

interface AuthApi {
    suspend fun login(
        serverUrl: String,
        username: String,
        password: String,
        deviceName: String,
    ): LoginResponse

    suspend fun logout(serverUrl: String, token: String)
}

class KtorAuthApi(
    private val client: HttpClient,
    private val json: Json = WhisperRigJson,
) : AuthApi {
    override suspend fun login(
        serverUrl: String,
        username: String,
        password: String,
        deviceName: String,
    ): LoginResponse {
        val response = networkCall {
            client.post("$serverUrl/api/v1/auth/login") {
                contentType(ContentType.Application.Json)
                setBody(
                    LoginRequest(
                        username = username,
                        password = password,
                        client = "android",
                        deviceName = deviceName,
                    ),
                )
            }
        }
        if (!response.status.isSuccess()) throw apiError(response)
        return try {
            response.body<LoginResponse>()
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            throw ApiException(response.status.value, "invalid_response", "Сервер вернул неожиданный ответ")
        }
    }

    override suspend fun logout(serverUrl: String, token: String) {
        val response = networkCall {
            client.post("$serverUrl/api/v1/auth/logout") {
                header(HttpHeaders.Authorization, "Bearer $token")
            }
        }
        if (response.status.value == 401) return
        if (!response.status.isSuccess()) throw apiError(response)
    }

    private suspend fun apiError(response: HttpResponse): ApiException = response.toApiException(json)
}

suspend fun HttpResponse.toApiException(json: Json = WhisperRigJson): ApiException {
    val raw = runCatching { bodyAsText() }.getOrNull().orEmpty()
    val envelope = runCatching { json.decodeFromString<ErrorEnvelope>(raw) }.getOrNull()
    val message = envelope?.error?.message?.takeIf { it.isNotBlank() }
        ?: defaultErrorMessage(status.value)
    return ApiException(status.value, envelope?.error?.code, message)
}

private fun defaultErrorMessage(status: Int): String = when (status) {
    401 -> "Неверный логин или пароль"
    404 -> "Сервер не найден по этому адресу"
    429 -> "Слишком много попыток входа. Повторите позже."
    in 500..599 -> "Ошибка сервера ($status)"
    else -> "Ошибка запроса ($status)"
}

suspend fun <T> networkCall(block: suspend () -> T): T = try {
    block()
} catch (e: CancellationException) {
    throw e
} catch (e: ApiException) {
    throw e
} catch (e: NetworkException) {
    throw e
} catch (e: Exception) {
    throw NetworkException("Не удалось подключиться к серверу. Проверьте адрес и соединение.", e)
}

fun parseJsonObject(text: String): JsonObject? =
    runCatching { WhisperRigJson.parseToJsonElement(text) as? JsonObject }.getOrNull()

fun JsonObject.stringOrNull(key: String): String? =
    (this[key] as? JsonPrimitive)?.contentOrNull
