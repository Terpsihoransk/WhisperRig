package ru.whisperrig.notifications

import android.content.Context
import ru.whisperrig.data.IncomingCall
import ru.whisperrig.data.NotificationItem
import ru.whisperrig.data.NotificationStore
import ru.whisperrig.data.asIncomingCall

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
    private val onCall: ((IncomingCall) -> Boolean)? = null,
) : NotificationDelivery {
    private val notifier = WhisperNotifier(context.applicationContext)

    override fun deliver(item: NotificationItem): Boolean {
        if (!store.claimDelivery(item.id)) return false
        val call = item.asIncomingCall()
        if (call != null && onCall != null) {
            return onCall.invoke(call)
        }
        notifier.showEvent(item)
        return true
    }
}
