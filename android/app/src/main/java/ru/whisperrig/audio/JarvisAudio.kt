package ru.whisperrig.audio

import android.Manifest
import android.content.Context
import android.content.pm.PackageManager
import android.media.AudioAttributes
import android.media.AudioFormat
import android.media.AudioRecord
import android.media.MediaDataSource
import android.media.MediaPlayer
import android.media.MediaRecorder
import ru.whisperrig.data.JARVIS_MAX_VOICE_SECONDS
import java.io.ByteArrayOutputStream

private const val SPEECH_BYTES_PER_FRAME = JARVIS_CHANNELS * JARVIS_BYTES_PER_SAMPLE
private const val MAX_PCM_BYTES = JARVIS_SAMPLE_RATE * SPEECH_BYTES_PER_FRAME * JARVIS_MAX_VOICE_SECONDS

enum class JarvisRecorderError {
    PermissionDenied,
    Unavailable,
    Empty,
    Failed,
}

class JarvisRecorderException(
    val reason: JarvisRecorderError,
    cause: Throwable? = null,
) : Exception(reason.name, cause)

interface JarvisRecording {
    /** Останавливает запись и возвращает WAV PCM 16 бит. */
    fun stop(): ByteArray

    fun cancel()
}

interface JarvisRecorder {
    fun start(): JarvisRecording
}

interface JarvisAudioPlayer {
    fun play(audio: ByteArray, onError: () -> Unit)
    fun stop()
    fun release()
}

class AndroidJarvisRecorder(private val context: Context) : JarvisRecorder {
    override fun start(): JarvisRecording {
        if (context.checkSelfPermission(Manifest.permission.RECORD_AUDIO) != PackageManager.PERMISSION_GRANTED) {
            throw JarvisRecorderException(JarvisRecorderError.PermissionDenied)
        }
        val minBuffer = AudioRecord.getMinBufferSize(
            JARVIS_SAMPLE_RATE,
            AudioFormat.CHANNEL_IN_MONO,
            AudioFormat.ENCODING_PCM_16BIT,
        )
        if (minBuffer <= 0) throw JarvisRecorderException(JarvisRecorderError.Unavailable)
        val bufferSize = maxOf(minBuffer, JARVIS_SAMPLE_RATE / 5 * SPEECH_BYTES_PER_FRAME)
        val record = try {
            AudioRecord(
                MediaRecorder.AudioSource.MIC,
                JARVIS_SAMPLE_RATE,
                AudioFormat.CHANNEL_IN_MONO,
                AudioFormat.ENCODING_PCM_16BIT,
                bufferSize,
            )
        } catch (e: SecurityException) {
            throw JarvisRecorderException(JarvisRecorderError.PermissionDenied, e)
        } catch (e: Exception) {
            throw JarvisRecorderException(JarvisRecorderError.Unavailable, e)
        }
        if (record.state != AudioRecord.STATE_INITIALIZED) {
            record.release()
            throw JarvisRecorderException(JarvisRecorderError.Unavailable)
        }
        try {
            record.startRecording()
            if (record.recordingState != AudioRecord.RECORDSTATE_RECORDING) {
                record.release()
                throw JarvisRecorderException(JarvisRecorderError.Unavailable)
            }
        } catch (e: SecurityException) {
            record.release()
            throw JarvisRecorderException(JarvisRecorderError.PermissionDenied, e)
        } catch (e: JarvisRecorderException) {
            throw e
        } catch (e: Exception) {
            record.release()
            throw JarvisRecorderException(JarvisRecorderError.Unavailable, e)
        }
        return AndroidJarvisRecording(record, bufferSize)
    }
}

private class AndroidJarvisRecording(
    private val record: AudioRecord,
    bufferSize: Int,
) : JarvisRecording {
    private val pcm = ByteArrayOutputStream()
    @Volatile
    private var stopRequested = false
    @Volatile
    private var failure: Throwable? = null
    private var finished = false
    private val thread = Thread({ capture(bufferSize) }, "jarvis-recorder").apply {
        isDaemon = true
        start()
    }

    private fun capture(bufferSize: Int) {
        val buffer = ByteArray(bufferSize)
        try {
            while (!stopRequested && pcm.size() < MAX_PCM_BYTES) {
                val limit = minOf(buffer.size, MAX_PCM_BYTES - pcm.size())
                val read = record.read(buffer, 0, limit)
                if (read > 0) {
                    pcm.write(buffer, 0, read)
                } else if (read < 0) {
                    failure = IllegalStateException("AudioRecord read failed: $read")
                    break
                }
            }
        } catch (e: Throwable) {
            failure = e
        }
    }

    @Synchronized
    override fun stop(): ByteArray {
        finish()
        failure?.let { error ->
            if (error is SecurityException) {
                throw JarvisRecorderException(JarvisRecorderError.PermissionDenied, error)
            }
            throw JarvisRecorderException(JarvisRecorderError.Failed, error)
        }
        val bytes = pcm.toByteArray()
        if (bytes.size < SPEECH_BYTES_PER_FRAME) {
            throw JarvisRecorderException(JarvisRecorderError.Empty)
        }
        return JarvisWav.encodePcm16(bytes.copyOf(bytes.size - bytes.size % SPEECH_BYTES_PER_FRAME))
    }

    @Synchronized
    override fun cancel() {
        finish()
        pcm.reset()
    }

    private fun finish() {
        if (finished) return
        finished = true
        stopRequested = true
        runCatching { record.stop() }
        runCatching { thread.join(2_000) }
        runCatching { record.release() }
    }
}

class AndroidJarvisAudioPlayer : JarvisAudioPlayer {
    private var player: MediaPlayer? = null

    override fun play(audio: ByteArray, onError: () -> Unit) {
        stop()
        val mediaPlayer = MediaPlayer()
        val source = ByteArrayMediaDataSource(audio)
        try {
            mediaPlayer.setAudioAttributes(
                AudioAttributes.Builder()
                    .setUsage(AudioAttributes.USAGE_MEDIA)
                    .setContentType(AudioAttributes.CONTENT_TYPE_SPEECH)
                    .build(),
            )
            mediaPlayer.setDataSource(source)
            mediaPlayer.setOnPreparedListener { if (player === it) it.start() }
            mediaPlayer.setOnCompletionListener { release(it) }
            mediaPlayer.setOnErrorListener { mp, _, _ ->
                release(mp)
                onError()
                true
            }
            player = mediaPlayer
            mediaPlayer.prepareAsync()
        } catch (e: Exception) {
            runCatching { mediaPlayer.release() }
            if (player === mediaPlayer) player = null
            onError()
        }
    }

    override fun stop() {
        player?.let { release(it) }
        player = null
    }

    override fun release() {
        stop()
    }

    private fun release(mediaPlayer: MediaPlayer) {
        if (player === mediaPlayer) player = null
        runCatching { if (mediaPlayer.isPlaying) mediaPlayer.stop() }
        runCatching { mediaPlayer.release() }
    }
}

private class ByteArrayMediaDataSource(private val data: ByteArray) : MediaDataSource() {
    override fun readAt(position: Long, buffer: ByteArray, offset: Int, size: Int): Int {
        if (position >= data.size) return -1
        val count = minOf(size.toLong(), data.size - position).toInt()
        System.arraycopy(data, position.toInt(), buffer, offset, count)
        return count
    }

    override fun getSize(): Long = data.size.toLong()

    override fun close() = Unit
}
