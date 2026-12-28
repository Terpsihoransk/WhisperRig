package ru.whisperrig.data

import com.sun.net.httpserver.HttpServer
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import java.net.InetSocketAddress

class JarvisVoiceWireTest {
    @Test
    fun `voice upload sends multipart with wav and synthesize field`() = runBlocking {
        val server = HttpServer.create(InetSocketAddress("127.0.0.1", 0), 0)
        var body = ""
        var contentType = ""
        var authorization = ""
        server.createContext("/api/v1/jarvis/voice") { exchange ->
            contentType = exchange.requestHeaders.getFirst("Content-Type").orEmpty()
            authorization = exchange.requestHeaders.getFirst("Authorization").orEmpty()
            body = exchange.requestBody.readBytes().toString(Charsets.ISO_8859_1)
            val response = """{"ok":true,"user":"kate","person":"Катя","text":"который час","handled":true,"answer":"Сейчас 01:07","audio":null}"""
                .toByteArray()
            exchange.responseHeaders.add("Content-Type", "application/json")
            exchange.sendResponseHeaders(200, response.size.toLong())
            exchange.responseBody.write(response)
            exchange.close()
        }
        server.start()
        try {
            val api = KtorWhisperRigApi(createHttpClient())
            val result = api.sendJarvisVoice(
                serverUrl = "http://127.0.0.1:${server.address.port}",
                token = "tok-1",
                audio = "RIFF-data".toByteArray(),
                synthesize = true,
            )
            assertEquals("который час", result.text)
            assertEquals("Bearer tok-1", authorization)
            assertTrue(contentType.startsWith("multipart/form-data; boundary="))
            assertTrue(body.contains("Content-Disposition: form-data; name=\"audio\"; filename=\"command.wav\""))
            assertTrue(body.contains("Content-Type: audio/wav"))
            assertTrue(body.contains("RIFF-data"))
            assertTrue(body.contains("Content-Disposition: form-data; name=\"synthesize\""))
            assertTrue(body.contains("\r\n\r\ntrue"))
        } finally {
            server.stop(0)
        }
    }
}
