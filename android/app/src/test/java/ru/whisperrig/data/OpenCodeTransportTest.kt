package ru.whisperrig.data

import io.ktor.client.HttpClient
import io.ktor.client.engine.mock.MockEngine
import io.ktor.client.engine.mock.MockEngineConfig
import io.ktor.client.engine.mock.respond
import io.ktor.http.ContentType
import io.ktor.http.HttpHeaders
import io.ktor.http.HttpStatusCode
import io.ktor.http.headersOf
import io.ktor.utils.io.ByteReadChannel
import java.io.IOException
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class OpenCodeTransportTest {
    @Test
    fun `reader splits crlf and lf lines`() = runTest {
        val reader = SseLineReader(ByteReadChannel("data: ok\r\n\nnext"), 64)
        assertEquals("data: ok", reader.nextLine())
        assertEquals("", reader.nextLine())
        assertEquals("next", reader.nextLine())
        assertNull(reader.nextLine())
    }

    @Test
    fun `reader decodes utf-8 cyrillic bytes including split multibyte sequences`() = runTest {
        val chunk = "а".repeat(2100) + "Привет"
        val line = "data: x$chunk"
        val payload = ("$line\r\n\n" + "data: Готово").toByteArray(Charsets.UTF_8)
        val reader = SseLineReader(ByteReadChannel(payload), 16 * 1024)

        assertEquals(line, reader.nextLine())
        assertEquals("", reader.nextLine())
        assertEquals("data: Готово", reader.nextLine())
        assertNull(reader.nextLine())
    }

    @Test(expected = IOException::class)
    fun `reader rejects a line over the limit without a newline`() = runTest {
        val reader = SseLineReader(ByteReadChannel(ByteArray(70) { 'a'.code.toByte() }), 64)
        reader.nextLine()
    }

    @Test
    fun `stream rejects cyrillic event over byte limit`() = runTest {
        val line = "data: " + "а".repeat(30_000)
        val payload = (List(35) { line }.joinToString("\n") + "\n\n").toByteArray(Charsets.UTF_8)
        val config = MockEngineConfig().apply {
            addHandler {
                respond(
                    content = ByteReadChannel(payload),
                    status = HttpStatusCode.OK,
                    headers = headersOf(HttpHeaders.ContentType, ContentType.Text.EventStream.toString()),
                )
            }
        }
        val client = HttpClient(MockEngine(config))
        try {
            val transport = KtorOpenCodeStreamTransport(client)
            val error = runCatching {
                transport.stream("http://127.0.0.1:8787", "token").collect { }
            }.exceptionOrNull()
            assertTrue(error is NetworkException)
            assertEquals("SSE event too large", error?.cause?.message)
        } finally {
            client.close()
        }
    }
}
