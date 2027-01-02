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
    @Volatile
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
            ACTION_CALL_ACCEPT, ACTION_CALL_DECLINE -> {
                val callId = intent.getLongExtra(EXTRA_CALL_ID, 0L)
                val action = if (intent.action == ACTION_CALL_ACCEPT) "accept" else "decline"
                container.callController.ackAndStop(callId, action)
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
                    NotificationEvent.Connected -> updateConnectionState(ServiceConnectionState.Online)
                    is NotificationEvent.Disconnected -> updateConnectionState(ServiceConnectionState.Reconnecting)
                    is NotificationEvent.Delivered -> container.notificationDelivery.deliver(event.item)
                    is NotificationEvent.CallState -> container.callController.onCallState(event.frame)
                    NotificationEvent.Unauthorized -> {
                        runCatching { container.authRepository.clearSession() }
                        stopForegroundAndSelf()
                    }
                }
            }
        }
    }

    private fun updateConnectionState(state: ServiceConnectionState) {
        connectionState = state
        mainHandler.post { notifier.updateForeground(connectionState) }
    }

    private fun stopForegroundAndSelf() {
        mainHandler.post {
            stopForeground(STOP_FOREGROUND_REMOVE)
            stopSelf()
        }
    }

    override fun onDestroy() {
        container.callController.stopAndDismiss()
        streamJob?.cancel()
        serviceScope.cancel()
        super.onDestroy()
    }

    override fun onBind(intent: Intent?): IBinder? = null

    companion object {
        const val ACTION_START = "ru.whisperrig.action.START_NOTIFICATIONS"
        const val ACTION_DISABLE = "ru.whisperrig.action.DISABLE_NOTIFICATIONS"
        const val ACTION_STOP = "ru.whisperrig.action.STOP_NOTIFICATIONS"
        const val ACTION_CALL_ACCEPT = "ru.whisperrig.action.CALL_ACCEPT"
        const val ACTION_CALL_DECLINE = "ru.whisperrig.action.CALL_DECLINE"
        const val EXTRA_CALL_ID = "ru.whisperrig.extra.CALL_ID"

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
