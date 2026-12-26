package ru.whisperrig.notifications

import android.content.Context
import ru.whisperrig.data.NotificationStore

class NotificationController(
    context: Context,
    private val store: NotificationStore,
) {
    private val appContext = context.applicationContext

    fun ensureStarted() {
        if (!store.isServiceEnabled()) return
        NotificationService.start(appContext)
    }

    fun startAndEnable() {
        store.setServiceEnabled(true)
        NotificationService.start(appContext)
    }

    fun disable() {
        store.setServiceEnabled(false)
        NotificationService.stop(appContext)
    }

    fun onLoggedIn() {
        store.clearCursor()
        store.setServiceEnabled(true)
        NotificationService.start(appContext)
    }

    fun onSessionEnded() {
        store.clearCursor()
        NotificationService.stop(appContext)
    }
}
