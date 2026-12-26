package ru.whisperrig.notifications

import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.launch
import ru.whisperrig.WhisperRigApplication

/** После перезагрузки устройства поднимает foreground-сервис, если вход сохранён. */
class BootReceiver : BroadcastReceiver() {
    override fun onReceive(context: Context, intent: Intent) {
        if (intent.action != Intent.ACTION_BOOT_COMPLETED) return
        val app = context.applicationContext as? WhisperRigApplication ?: return
        val container = app.container
        if (!container.notificationStore.isServiceEnabled()) return
        if (container.sessionPrefs.loadUsername().isNullOrBlank()) return
        val pending = goAsync()
        CoroutineScope(SupervisorJob() + Dispatchers.IO).launch {
            try {
                if (container.authRepository.currentToken() == null) {
                    runCatching { container.authRepository.restore() }.getOrNull()
                }
                if (!container.authRepository.currentToken().isNullOrBlank()) {
                    NotificationService.start(context.applicationContext)
                }
            } finally {
                pending.finish()
            }
        }
    }
}
