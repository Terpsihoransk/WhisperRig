package ru.whisperrig.notifications

import android.app.NotificationChannel
import android.app.NotificationManager
import android.content.Context
import ru.whisperrig.R
import ru.whisperrig.data.NotificationCategory

/** Каналы Android: по одному на категорию сервера плюс канал постоянного уведомления сервиса. */
object NotificationChannels {
    const val FOREGROUND_CHANNEL_ID = "whisperrig_foreground"

    private data class ChannelSpec(
        val id: String,
        val nameRes: Int,
        val descriptionRes: Int,
        val importance: Int,
    )

    private val foregroundChannel = ChannelSpec(
        id = FOREGROUND_CHANNEL_ID,
        nameRes = R.string.notification_channel_foreground_name,
        descriptionRes = R.string.notification_channel_foreground_description,
        importance = NotificationManager.IMPORTANCE_LOW,
    )

    private fun categorySpec(category: NotificationCategory): ChannelSpec = when (category) {
        NotificationCategory.OPENCODE_REPLY -> ChannelSpec(
            category.channelId,
            R.string.notification_channel_opencode_reply_name,
            R.string.notification_channel_opencode_reply_description,
            NotificationManager.IMPORTANCE_HIGH,
        )
        NotificationCategory.SERVICE -> ChannelSpec(
            category.channelId,
            R.string.notification_channel_service_name,
            R.string.notification_channel_service_description,
            NotificationManager.IMPORTANCE_HIGH,
        )
        NotificationCategory.DISPATCHER -> ChannelSpec(
            category.channelId,
            R.string.notification_channel_dispatcher_name,
            R.string.notification_channel_dispatcher_description,
            NotificationManager.IMPORTANCE_HIGH,
        )
        NotificationCategory.AGENT_JOB -> ChannelSpec(
            category.channelId,
            R.string.notification_channel_agent_job_name,
            R.string.notification_channel_agent_job_description,
            NotificationManager.IMPORTANCE_HIGH,
        )
        NotificationCategory.BACKUP -> ChannelSpec(
            category.channelId,
            R.string.notification_channel_backup_name,
            R.string.notification_channel_backup_description,
            NotificationManager.IMPORTANCE_HIGH,
        )
        NotificationCategory.SUBSCRIPTION -> ChannelSpec(
            category.channelId,
            R.string.notification_channel_subscription_name,
            R.string.notification_channel_subscription_description,
            NotificationManager.IMPORTANCE_HIGH,
        )
        NotificationCategory.JARVIS -> ChannelSpec(
            category.channelId,
            R.string.notification_channel_jarvis_name,
            R.string.notification_channel_jarvis_description,
            NotificationManager.IMPORTANCE_HIGH,
        )
    }

    fun ensureCreated(context: Context) {
        val manager = context.getSystemService(NotificationManager::class.java) ?: return
        val specs = listOf(foregroundChannel) + NotificationCategory.entries.map(::categorySpec)
        for (spec in specs) {
            if (manager.getNotificationChannel(spec.id) != null) continue
            val channel = NotificationChannel(
                spec.id,
                context.getString(spec.nameRes),
                spec.importance,
            ).apply {
                description = context.getString(spec.descriptionRes)
                if (spec.id == FOREGROUND_CHANNEL_ID) {
                    setShowBadge(false)
                    setSound(null, null)
                    enableVibration(false)
                }
            }
            manager.createNotificationChannel(channel)
        }
    }
}
