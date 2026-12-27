package ru.whisperrig.notifications

import android.app.Service
import android.content.Context
import android.content.Intent
import android.content.pm.ServiceInfo
import android.os.Build
import android.os.Handler
import android.os.IBinder
import android.os.Looper
import androidx.core.content.ContextCompat
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.launch
import ru.whisperrig.AppContainer
import ru.whisperrig.WhisperRigApplication
import ru.whisperrig.data.NotificationEvent

/**
 * Foreground-сервис с постоянным WebSocket: получает события в фоне и показывает
 * системные уведомления. Состояние соединения видно в постоянном уведомлении.
 */
class NotificationService : Service() {
    private val serviceScope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
    private val mainHandler = Handler(Looper.getMainLooper())
    private var streamJob: Job? = null
    private var connectionState = ServiceConnectionState.Connecting
    private lateinit var container: AppContainer
    private lateinit var notifier: WhisperNotifier

    override fun onCreate() {
        super.onCreate()
        container = (application as WhisperRigApplication).container
        notifier = WhisperNotifier(this)
        notifier.ensureChannels()
    }

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        when (intent?.action) {
            ACTION_DISABLE -> {
                container.notificationStore.setServiceEnabled(false)
                stopForegroundAndSelf()
                return START_NOT_STICKY
            }
            ACTION_STOP -> {
                stopForegroundAndSelf()
                return START_NOT_STICKY
            }
        }
        notifier.ensureChannels()
        val notification = notifier.buildForeground(connectionState)
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.UPSIDE_DOWN_CAKE) {
            startForeground(
                WhisperNotifier.FOREGROUND_NOTIFICATION_ID,
                notification,
                ServiceInfo.FOREGROUND_SERVICE_TYPE_SPECIAL_USE,
            )
        } else {
            startForeground(WhisperNotifier.FOREGROUND_NOTIFICATION_ID, notification)
        }
        startStreamIfNeeded()
        return START_STICKY
    }

    private fun startStreamIfNeeded() {
        if (streamJob?.isActive == true) return
        streamJob = serviceScope.launch {
            if (container.authRepository.currentToken() == null) {
                runCatching { container.authRepository.restore() }.getOrNull()
            }
            if (container.authRepository.currentToken().isNullOrBlank()) {
                stopForegroundAndSelf()
                return@launch
            }
            container.notificationRepository.stream().collect { event ->
                when (event) {
                    NotificationEvent.Connected -> {
                        connectionState = ServiceConnectionState.Online
                        notifier.updateForeground(connectionState)
                    }
                    is NotificationEvent.Disconnected -> {
                        connectionState = ServiceConnectionState.Reconnecting
                        notifier.updateForeground(connectionState)
                    }
                    is NotificationEvent.Delivered -> notifier.showEvent(event.item)
                    NotificationEvent.Unauthorized -> {
                        runCatching { container.authRepository.clearSession() }
                        stopForegroundAndSelf()
                    }
                }
            }
        }
    }

    private fun stopForegroundAndSelf() {
        mainHandler.post {
            stopForeground(STOP_FOREGROUND_REMOVE)
            stopSelf()
        }
    }

    override fun onDestroy() {
        streamJob?.cancel()
        serviceScope.cancel()
        super.onDestroy()
    }

    override fun onBind(intent: Intent?): IBinder? = null

    companion object {
        const val ACTION_START = "ru.whisperrig.action.START_NOTIFICATIONS"
        const val ACTION_DISABLE = "ru.whisperrig.action.DISABLE_NOTIFICATIONS"
        const val ACTION_STOP = "ru.whisperrig.action.STOP_NOTIFICATIONS"

        fun start(context: Context) {
            val intent = Intent(context, NotificationService::class.java).setAction(ACTION_START)
            // С фона (после BOOT_COMPLETED) система может запретить запуск: не роняем приложение.
            runCatching { ContextCompat.startForegroundService(context, intent) }
        }

        fun stop(context: Context) {
            context.stopService(Intent(context, NotificationService::class.java))
        }
    }
}
