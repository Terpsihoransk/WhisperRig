package ru.whisperrig.data

import io.ktor.client.HttpClient
import io.ktor.client.engine.callContext
import io.ktor.client.engine.mock.MockEngine
import io.ktor.client.engine.mock.MockEngineConfig
import io.ktor.client.engine.mock.MockRequestHandleScope
import io.ktor.client.plugins.websocket.WebSockets
import io.ktor.client.request.HttpResponseData
import io.ktor.http.Headers
import io.ktor.http.HttpHeaders
import io.ktor.http.HttpProtocolVersion
import io.ktor.http.HttpStatusCode
import io.ktor.util.date.GMTDate
import io.ktor.utils.io.InternalAPI
import io.ktor.websocket.CloseReason
import io.ktor.websocket.Frame
import io.ktor.websocket.WebSocketExtension
import io.ktor.websocket.WebSocketSession
import io.ktor.websocket.readText
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.cancel
import kotlinx.coroutines.cancelAndJoin
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.channels.ReceiveChannel
import kotlinx.coroutines.channels.SendChannel
import kotlinx.coroutines.flow.filterIsInstance
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.put
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import ru.whisperrig.sampleDashboard
import java.util.concurrent.atomic.AtomicInteger
import kotlin.coroutines.CoroutineContext

private class MockWebSocketSession : WebSocketSession {
    val incomingFrames = Channel<Frame>(Channel.UNLIMITED)
    val outgoingFrames = Channel<Frame>(Channel.UNLIMITED)
    override var masking: Boolean = true
    override var maxFrameSize: Long = Long.MAX_VALUE
    override val incoming: ReceiveChannel<Frame> get() = incomingFrames
    override val outgoing: SendChannel<Frame> get() = outgoingFrames
    override val extensions: List<WebSocketExtension<*>> = emptyList()
    override val coroutineContext: CoroutineContext = Dispatchers.Unconfined + Job()

    fun push(frame: Frame) {
        incomingFrames.trySend(frame).getOrThrow()
    }

    override suspend fun flush() = Unit

    @Suppress("OVERRIDE_DEPRECATION")
    override fun terminate() {
        coroutineContext.cancel()
    }
}

private class StaticAuthRepository(
    private val serverUrl: String,
    private val token: String?,
) : AuthRepository {
    override val defaultServerUrl: String = serverUrl
    override fun currentServerUrl(): String = serverUrl
    override fun currentToken(): String? = token
    override suspend fun restore(): UserDto? = null
    override suspend fun login(
        serverUrl: String,
        username: String,
        password: String,
        deviceName: String,
        remember: Boolean,
    ): UserDto = error("not used in this test")

    override suspend fun logout() = Unit
    override suspend fun clearSession() = Unit
}

@OptIn(InternalAPI::class)
private suspend fun MockRequestHandleScope.upgrade(session: WebSocketSession): HttpResponseData =
    HttpResponseData(
        statusCode = HttpStatusCode.SwitchingProtocols,
        requestTime = GMTDate(),
        headers = Headers.build {
            append(HttpHeaders.Upgrade, "websocket")
            append(HttpHeaders.Connection, "Upgrade")
        },
        version = HttpProtocolVersion.HTTP_1_1,
        body = session,
        callContext = callContext(),
    )

private fun mockClient(config: MockEngineConfig): HttpClient =
    HttpClient(MockEngine(config)) {
        install(WebSockets)
    }

private fun snapshotFrame(data: DashboardData): String {
    val element = WhisperRigJson.encodeToJsonElement(DashboardData.serializer(), data)
    return buildJsonObject {
        put("type", "dashboard")
        put("data", element)
    }.toString()
}

class DashboardTransportTest {
    @Test
    fun `ping frame is answered with pong and heartbeat`() = runBlocking {
        val session = MockWebSocketSession()
        session.push(Frame.Text("""{"type":"ping"}"""))
        val config = MockEngineConfig().apply {
            addHandler { request ->
                assertEquals("Bearer token-1", request.headers[HttpHeaders.Authorization])
                upgrade(session)
            }
        }
        val client = mockClient(config)
        try {
            val transport = KtorDashboardTransport(client)
            val heartbeat = CompletableDeferred<DashboardMessage>()
            val job = launch(Dispatchers.Default) {
                transport.stream("http://127.0.0.1:8787", "token-1").collect { message ->
                    if (message == DashboardMessage.Heartbeat) heartbeat.complete(message)
                }
            }
            try {
                assertEquals(DashboardMessage.Heartbeat, withTimeout(5_000) { heartbeat.await() })
                val pong = withTimeout(5_000) { session.outgoingFrames.receive() }
                assertTrue(pong is Frame.Text)
                assertEquals("""{"type":"pong"}""", (pong as Frame.Text).readText())
            } finally {
                job.cancelAndJoin()
            }
        } finally {
            client.close()
        }
    }

    @Test
    fun `call_state frame is forwarded by dashboard transport`() = runBlocking {
        val session = MockWebSocketSession()
        session.push(
            Frame.Text(
                """{"type":"call_state","call_id":5,"from":"kate","to":"stepan","state":"accepted"}""",
            ),
        )
        val config = MockEngineConfig().apply {
            addHandler { upgrade(session) }
        }
        val client = mockClient(config)
        try {
            val transport = KtorDashboardTransport(client)
            val message = withTimeout(5_000) {
                transport.stream("http://127.0.0.1:8787", "token-1")
                    .filterIsInstance<DashboardMessage.CallState>()
                    .first()
            }
            assertEquals(5L, message.frame.callId)
            assertEquals("accepted", message.frame.state)
        } finally {
            client.close()
        }
    }

    @Test
    fun `close 4401 maps to unauthorized`() = runBlocking {
        val session = MockWebSocketSession()
        session.push(Frame.Close(CloseReason(4401.toShort(), "Unauthorized")))
        val config = MockEngineConfig().apply {
            addHandler { upgrade(session) }
        }
        val client = mockClient(config)
        try {
            val transport = KtorDashboardTransport(client)
            val error = withTimeout(5_000) {
                runCatching {
                    transport.stream("http://127.0.0.1:8787", "token-1").collect { }
                }.exceptionOrNull()
            }
            assertTrue(error is UnauthorizedException)
        } finally {
            client.close()
        }
    }

    @Test
    fun `repository reconnects and receives snapshot from second connection`() = runBlocking {
        val first = MockWebSocketSession()
        first.push(Frame.Text(snapshotFrame(sampleDashboard(generatedAt = "2026-12-27T01:07:00+07:00"))))
        first.push(Frame.Close(CloseReason(CloseReason.Codes.NORMAL, "bye")))
        val second = MockWebSocketSession()
        second.push(Frame.Text(snapshotFrame(sampleDashboard(generatedAt = "2026-12-27T01:07:02+07:00"))))
        val requests = AtomicInteger(0)
        val config = MockEngineConfig().apply {
            addHandler {
                if (requests.incrementAndGet() == 1) upgrade(first) else upgrade(second)
            }
        }
        val client = mockClient(config)
        val repository = DefaultDashboardRepository(
            KtorDashboardTransport(client),
            StaticAuthRepository(serverUrl = "http://127.0.0.1:8787", token = "token-1"),
            reconnectDelayMillis = 10,
        )
        val snapshots = Channel<DashboardData>(Channel.UNLIMITED)
        val job = launch(Dispatchers.Default) {
            repository.stream().collect { event ->
                if (event is DashboardEvent.Snapshot) snapshots.trySend(event.data)
            }
        }
        try {
            val firstSnapshot = withTimeout(5_000) { snapshots.receive() }
            val secondSnapshot = withTimeout(5_000) { snapshots.receive() }
            assertEquals("2026-12-27T01:07:00+07:00", firstSnapshot.generatedAt)
            assertEquals("2026-12-27T01:07:02+07:00", secondSnapshot.generatedAt)
            assertEquals(2, requests.get())
        } finally {
            job.cancelAndJoin()
            client.close()
        }
    }
}
