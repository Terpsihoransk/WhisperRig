package ru.whisperrig.data

import android.content.Context

/** Состояние доставки уведомлений и ручной переключатель фонового отслеживания. */
interface NotificationStore {
    fun lastEventId(): Long?
    fun isDuplicate(id: Long): Boolean
    fun markDelivered(id: Long)
    fun clearCursor()
    fun isServiceEnabled(): Boolean
    fun setServiceEnabled(enabled: Boolean)

    /** Атомарно проверяет дубль и отмечает событие доставленным: показ не повторится из двух соединений. */
    fun claimDelivery(id: Long): Boolean = synchronized(this) {
        if (isDuplicate(id)) return false
        markDelivered(id)
        true
    }
}

class SharedPrefsNotificationStore(context: Context) : NotificationStore {
    private val prefs = context.applicationContext.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)

    override fun lastEventId(): Long? =
        if (prefs.contains(KEY_LAST_EVENT_ID)) prefs.getLong(KEY_LAST_EVENT_ID, 0L) else null

    override fun isDuplicate(id: Long): Boolean {
        val last = lastEventId()
        if (last != null && id <= last) return true
        return recentIds().contains(id)
    }

    override fun markDelivered(id: Long) {
        val last = lastEventId()
        val recent = (recentIds().filter { it != id } + id).takeLast(MAX_RECENT_IDS)
        val editor = prefs.edit()
        if (last == null || id > last) editor.putLong(KEY_LAST_EVENT_ID, id)
        editor.putString(KEY_RECENT_IDS, recent.joinToString(","))
        editor.apply()
    }

    override fun clearCursor() {
        prefs.edit().remove(KEY_LAST_EVENT_ID).remove(KEY_RECENT_IDS).apply()
    }

    override fun isServiceEnabled(): Boolean = prefs.getBoolean(KEY_SERVICE_ENABLED, true)

    override fun setServiceEnabled(enabled: Boolean) {
        prefs.edit().putBoolean(KEY_SERVICE_ENABLED, enabled).apply()
    }

    private fun recentIds(): List<Long> = prefs.getString(KEY_RECENT_IDS, null)
        .orEmpty()
        .split(',')
        .mapNotNull { it.toLongOrNull() }

    private companion object {
        const val PREFS_NAME = "whisperrig_notifications"
        const val KEY_LAST_EVENT_ID = "last_event_id"
        const val KEY_RECENT_IDS = "recent_event_ids"
        const val KEY_SERVICE_ENABLED = "service_enabled"
        const val MAX_RECENT_IDS = 100
    }
}
