package ru.whisperrig.audio

import java.nio.ByteBuffer
import java.nio.ByteOrder

const val JARVIS_SAMPLE_RATE = 16_000
const val JARVIS_CHANNELS = 1
const val JARVIS_BYTES_PER_SAMPLE = 2

/** Оборачивает PCM 16 бит в WAV — формат, который принимает голосовой API Джарвиса. */
object JarvisWav {
    fun encodePcm16(
        pcm: ByteArray,
        sampleRate: Int = JARVIS_SAMPLE_RATE,
        channels: Int = JARVIS_CHANNELS,
    ): ByteArray {
        val byteRate = sampleRate * channels * JARVIS_BYTES_PER_SAMPLE
        val header = ByteBuffer.allocate(44).order(ByteOrder.LITTLE_ENDIAN)
        header.put("RIFF".toByteArray(Charsets.US_ASCII))
        header.putInt(36 + pcm.size)
        header.put("WAVE".toByteArray(Charsets.US_ASCII))
        header.put("fmt ".toByteArray(Charsets.US_ASCII))
        header.putInt(16)
        header.putShort(1)
        header.putShort(channels.toShort())
        header.putInt(sampleRate)
        header.putInt(byteRate)
        header.putShort((channels * JARVIS_BYTES_PER_SAMPLE).toShort())
        header.putShort(16)
        header.put("data".toByteArray(Charsets.US_ASCII))
        header.putInt(pcm.size)
        return header.array() + pcm
    }
}
