package ru.whisperrig.data

import io.ktor.utils.io.ByteReadChannel
import java.io.IOException
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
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

    @Test(expected = IOException::class)
    fun `reader rejects a line over the limit without a newline`() = runTest {
        val reader = SseLineReader(ByteReadChannel(ByteArray(70) { 'a'.code.toByte() }), 64)
        reader.nextLine()
    }
}
