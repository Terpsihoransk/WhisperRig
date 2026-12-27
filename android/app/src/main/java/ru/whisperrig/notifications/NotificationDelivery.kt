package ru.whisperrig.notifications

import android.content.Context
import ru.whisperrig.data.NotificationItem
import ru.whisperrig.data.NotificationStore

/**
 * Показ события пришёл из любого соединения с /api/v1/ws: foreground-сервиса или дашборда.
 * Общий NotificationStore отсекает повтор, поэтому событие не теряется и не дублируется.
 */
fun interface NotificationDelivery {
    fun deliver(item: NotificationItem): Boolean
}

class SystemNotificationDelivery(
    context: Context,
    private val store: NotificationStore,
) : NotificationDelivery {
    private val notifier = WhisperNotifier(context.applicationContext)

    override fun deliver(item: NotificationItem): Boolean {
        if (!store.claimDelivery(item.id)) return false
        notifier.showEvent(item)
        return true
    }
}
