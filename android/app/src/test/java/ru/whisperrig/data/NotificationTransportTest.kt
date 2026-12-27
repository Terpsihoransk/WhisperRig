package ru.whisperrig.data

import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.cancelAndJoin
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.BufferedInputStream
import java.io.Closeable
import java.io.InputStream
import java.net.InetAddress
import java.net.ServerSocket
import java.security.MessageDigest
import java.util.Base64

/** Минимальный WebSocket-сервер для проверки клиентского ping-цикла без внешних зависимостей. */
private class MiniWebSocketServer : Closeable {
    private val server = ServerSocket(0, 1, InetAddress.getByName("127.0.0.1"))
    @Volatile
    var textFrames: Int = 0
        private set
    private val thread = Thread({ serveOnce() }, "mini-ws-server").apply {
        isDaemon = true
        start()
    }

    val port: Int get() = server.localPort

    private fun serveOnce() {
        try {
            server.accept().use { socket ->
                socket.soTimeout = 5_000
                val input = BufferedInputStream(socket.getInputStream())
                val output = socket.getOutputStream()
                val headers = readHeaders(input)
                val key = headers["sec-websocket-key"] ?: return
                val accept = Base64.getEncoder().encodeToString(
                    MessageDigest.getInstance("SHA-1")
                        .digest((key + "258EAFA5-E914-47DA-95CA-C5AB0DC85B11").toByteArray()),
                )
                val handshake = "HTTP/1.1 101 Switching Protocols\r\n" +
                    "Upgrade: websocket\r\n" +
                    "Connection: Upgrade\r\n" +
                    "Sec-WebSocket-Accept: $accept\r\n\r\n"
                output.write(handshake.toByteArray())
                output.flush()
                while (!server.isClosed) {
                    val first = input.read()
                    if (first < 0) break
                    val second = input.read()
                    if (second < 0) break
                    val opcode = first and 0x0F
                    var length = (second and 0x7F).toLong()
                    if (length == 126L) {
                        length = ((input.read() shl 8) or input.read()).toLong()
                    } else if (length == 127L) {
                        var value = 0L
                        repeat(8) { value = (value shl 8) or input.read().toLong() }
                        length = value
                    }
                    val masked = (second and 0x80) != 0
                    val mask = if (masked) ByteArray(4) { input.read().toByte() } else null
                    val payload = ByteArray(length.toInt())
                    readFully(input, payload)
                    if (mask != null) {
                        for (i in payload.indices) {
                            payload[i] = (payload[i].toInt() xor mask[i % 4].toInt()).toByte()
                        }
                    }
                    when (opcode) {
                        0x1 -> textFrames += 1
                        0x8 -> break
                    }
                }
            }
        } catch (_: Exception) {
            // Соединение закрывается тестом.
        }
    }

    private fun readHeaders(input: InputStream): Map<String, String> {
        val text = StringBuilder()
        var last = Int.MIN_VALUE
        while (true) {
            val byte = input.read()
            if (byte < 0) break
            text.append(byte.toChar())
            if (last == '\r'.code && byte == '\n'.code && text.endsWith("\r\n\r\n")) break
            last = byte
        }
        val lines = text.toString().split("\r\n").drop(1)
        return lines.mapNotNull { line ->
            val index = line.indexOf(':')
            if (index <= 0) null
            else line.substring(0, index).trim().lowercase() to line.substring(index + 1).trim()
        }.toMap()
    }

    private fun readFully(input: InputStream, buffer: ByteArray) {
        var offset = 0
        while (offset < buffer.size) {
            val read = input.read(buffer, offset, buffer.size - offset)
            if (read < 0) break
            offset += read
        }
    }

    override fun close() {
        runCatching { server.close() }
        thread.join(1_000)
    }
}

class NotificationTransportTest {
    @Test
    fun `notification transport does not flood websocket with ping frames`() = runBlocking {
        val server = MiniWebSocketServer()
        val client = createHttpClient()
        try {
            val transport = KtorNotificationTransport(
                client = client,
                pingIntervalMillis = 5_000L,
                readTimeoutMillis = 5_000L,
            )
            val connected = CompletableDeferred<Unit>()
            val job = launch(Dispatchers.IO) {
                transport.stream("http://127.0.0.1:${server.port}", "token-1", null).collect { message ->
                    if (message == NotificationStreamMessage.Connected) connected.complete(Unit)
                }
            }
            withTimeout(5_000L) { connected.await() }
            delay(300L)
            val frames = server.textFrames
            assertTrue("Ожидался простой, но отправлено кадров: $frames", frames < 10)
            job.cancelAndJoin()
        } finally {
            client.close()
            server.close()
        }
    }
}
