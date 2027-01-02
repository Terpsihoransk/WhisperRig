package ru.whisperrig.notifications

import android.content.Context
import android.media.AudioAttributes
import android.media.MediaPlayer
import android.media.RingtoneManager
import android.os.Build
import android.os.Handler
import android.os.Looper
import android.os.VibrationEffect
import android.os.Vibrator
import android.os.VibratorManager
import java.io.File
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.launch
import ru.whisperrig.data.IncomingCall

const val CALL_FALLBACK_TTL_MILLIS = 90_000L

fun callExpiryDelayMillis(
    expiresAtMillis: Long?,
    nowMillis: Long,
    fallbackMillis: Long = CALL_FALLBACK_TTL_MILLIS,
): Long {
    val expires = expiresAtMillis ?: (nowMillis + fallbackMillis)
    return (expires - nowMillis).coerceAtLeast(0L)
}

/**
 * Циклично проигрывает фразу вызова (WAV с сервера) на потоке будильника с вибрацией.
 * Если WAV не скачался, звучит системный рингтон будильника; текст фразы остаётся в уведомлении.
 */
class CallRinger(private val context: Context) {
    private val handler = Handler(Looper.getMainLooper())
    private val lock = Any()
    private var player: MediaPlayer? = null
    private var vibrator: Vibrator? = null
    private var tempFile: File? = null
    private var expiryRunnable: Runnable? = null
    private var generation = 0L

    @Volatile
    private var ringing = false

    fun isRinging(): Boolean = ringing

    fun start(
        call: IncomingCall,
        scope: CoroutineScope,
        loadAudio: suspend (Long) -> ByteArray?,
        onExpired: () -> Unit,
    ) {
        val gen = synchronized(lock) {
            generation += 1
            clearLocked()
            ringing = true
            generation
        }
        val delay = callExpiryDelayMillis(call.expiresAtMillis, System.currentTimeMillis())
        if (delay <= 0L) {
            stop()
            onExpired()
            return
        }
        val expiry = Runnable {
            val expired = synchronized(lock) {
                if (generation == gen && ringing) {
                    generation += 1
                    clearLocked()
                    ringing = false
                    true
                } else {
                    false
                }
            }
            if (expired) onExpired()
        }
        synchronized(lock) {
            expiryRunnable = expiry
        }
        handler.postDelayed(expiry, delay)
        scope.launch {
            val audio = runCatching { loadAudio(call.callId) }.getOrNull()
            val file = audio?.takeIf { it.isNotEmpty() }?.let { writeTempFile(call.callId, it) }
            handler.post {
                synchronized(lock) {
                    if (generation != gen || !ringing) {
                        file?.delete()
                        return@post
                    }
                    tempFile = file
                    val played = file != null && playFileLocked(file)
                    if (!played) playFallbackLocked()
                    startVibrationLocked()
                }
            }
        }
    }

    fun stop() {
        synchronized(lock) {
            generation += 1
            ringing = false
            clearLocked()
        }
    }

    private fun clearLocked() {
        expiryRunnable?.let { handler.removeCallbacks(it) }
        expiryRunnable = null
        runCatching { player?.stop() }
        runCatching { player?.release() }
        player = null
        runCatching { vibrator?.cancel() }
        vibrator = null
        tempFile?.delete()
        tempFile = null
    }

    private fun writeTempFile(callId: Long, bytes: ByteArray): File? = runCatching {
        val file = File(context.cacheDir, "call-$callId-${System.nanoTime()}.wav")
        file.writeBytes(bytes)
        file
    }.getOrNull()

    private fun alarmAttributes(): AudioAttributes = AudioAttributes.Builder()
        .setUsage(AudioAttributes.USAGE_ALARM)
        .setContentType(AudioAttributes.CONTENT_TYPE_SPEECH)
        .build()

    private fun playFileLocked(file: File): Boolean {
        val media = MediaPlayer()
        return try {
            media.setAudioAttributes(alarmAttributes())
            media.setDataSource(file.absolutePath)
            media.isLooping = true
            media.prepare()
            media.start()
            player = media
            true
        } catch (_: Exception) {
            runCatching { media.release() }
            file.delete()
            tempFile = null
            false
        }
    }

    private fun playFallbackLocked() {
        val uri = RingtoneManager.getDefaultUri(RingtoneManager.TYPE_ALARM)
            ?: RingtoneManager.getDefaultUri(RingtoneManager.TYPE_RINGTONE)
            ?: return
        val media = MediaPlayer()
        runCatching {
            media.setAudioAttributes(
                AudioAttributes.Builder()
                    .setUsage(AudioAttributes.USAGE_ALARM)
                    .setContentType(AudioAttributes.CONTENT_TYPE_SONIFICATION)
                    .build(),
            )
            media.setDataSource(context, uri)
            media.isLooping = true
            media.prepare()
            media.start()
            player = media
        }.onFailure { runCatching { media.release() } }
    }

    private fun startVibrationLocked() {
        val service = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) {
            context.getSystemService(VibratorManager::class.java)?.defaultVibrator
        } else {
            @Suppress("DEPRECATION")
            context.getSystemService(Vibrator::class.java)
        } ?: return
        if (!service.hasVibrator()) return
        val pattern = longArrayOf(0, 800, 600)
        runCatching {
            service.vibrate(VibrationEffect.createWaveform(pattern, 0))
            vibrator = service
        }
    }
}
