package ru.whisperrig.audio

import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Test

class JarvisWavTest {
    @Test
    fun `wraps pcm 16 bit mono in a wav header`() {
        val pcm = byteArrayOf(0x01, 0x00, 0xFF.toByte(), 0x7F, 0x00, 0x80.toByte())

        val wav = JarvisWav.encodePcm16(pcm)

        assertEquals(44 + pcm.size, wav.size)
        assertEquals("RIFF", String(wav, 0, 4, Charsets.US_ASCII))
        assertEquals("WAVE", String(wav, 8, 4, Charsets.US_ASCII))
        assertEquals("fmt ", String(wav, 12, 4, Charsets.US_ASCII))
        assertEquals("data", String(wav, 36, 4, Charsets.US_ASCII))
        assertEquals(36 + pcm.size, leInt(wav, 4))
        assertEquals(16, leInt(wav, 16))
        assertEquals(1, leShort(wav, 20))
        assertEquals(1, leShort(wav, 22))
        assertEquals(16_000, leInt(wav, 24))
        assertEquals(32_000, leInt(wav, 28))
        assertEquals(2, leShort(wav, 32))
        assertEquals(16, leShort(wav, 34))
        assertEquals(pcm.size, leInt(wav, 40))
        assertArrayEquals(pcm, wav.copyOfRange(44, wav.size))
    }

    @Test
    fun `uses requested sample rate and channel count`() {
        val wav = JarvisWav.encodePcm16(ByteArray(8), sampleRate = 48_000, channels = 2)

        assertEquals(48_000, leInt(wav, 24))
        assertEquals(192_000, leInt(wav, 28))
        assertEquals(4, leShort(wav, 32))
        assertEquals(2, leShort(wav, 22))
    }

    private fun leInt(data: ByteArray, offset: Int): Int =
        (data[offset].toInt() and 0xFF) or
            ((data[offset + 1].toInt() and 0xFF) shl 8) or
            ((data[offset + 2].toInt() and 0xFF) shl 16) or
            ((data[offset + 3].toInt() and 0xFF) shl 24)

    private fun leShort(data: ByteArray, offset: Int): Int =
        (data[offset].toInt() and 0xFF) or ((data[offset + 1].toInt() and 0xFF) shl 8)
}
