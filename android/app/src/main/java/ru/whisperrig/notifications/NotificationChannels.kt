package ru.whisperrig.notifications

import android.app.NotificationChannel
import android.app.NotificationManager
import android.content.Context
import android.media.AudioAttributes
import android.media.RingtoneManager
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
        NotificationCategory.CALL -> ChannelSpec(
            category.channelId,
            R.string.notification_channel_call_name,
            R.string.notification_channel_call_description,
            NotificationManager.IMPORTANCE_HIGH,
        )
    }

    fun ensureCreated(context: Context) {
        val manager = context.getSystemService(NotificationManager::class.java) ?: return
        val specs = listOf(foregroundChannel) + NotificationCategory.entries.map(::categorySpec)
        for (spec in specs) {
            val existing = manager.getNotificationChannel(spec.id)
            if (existing != null) {
                // Канал вызова могли создать до выдачи доступа к «Не беспокоить»:
                // при каждом входе обновляем обход DND, если владелец разрешил.
                if (spec.id == NotificationCategory.CALL.channelId) {
                    updateCallBypassDnd(context, manager, existing)
                }
                continue
            }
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
                if (spec.id == NotificationCategory.CALL.channelId) {
                    configureCallChannel(context, this)
                }
            }
            manager.createNotificationChannel(channel)
        }
    }

    private fun configureCallChannel(context: Context, channel: NotificationChannel) {
        val alarmUri = RingtoneManager.getDefaultUri(RingtoneManager.TYPE_ALARM)
            ?: RingtoneManager.getDefaultUri(RingtoneManager.TYPE_RINGTONE)
        val attributes = AudioAttributes.Builder()
            .setUsage(AudioAttributes.USAGE_ALARM)
            .setContentType(AudioAttributes.CONTENT_TYPE_SONIFICATION)
            .build()
        channel.setSound(alarmUri, attributes)
        channel.enableVibration(true)
        channel.vibrationPattern = longArrayOf(0, 800, 600)
        // Обход DND разрешён владельцем: без ACCESS_NOTIFICATION_POLICY оставляем как есть.
        if (hasDndAccess(context)) channel.setBypassDnd(true)
    }

    private fun updateCallBypassDnd(
        context: Context,
        manager: NotificationManager,
        channel: NotificationChannel,
    ) {
        if (!hasDndAccess(context) || channel.canBypassDnd()) return
        runCatching {
            channel.setBypassDnd(true)
            manager.createNotificationChannel(channel)
        }
        if (manager.getNotificationChannel(channel.id)?.canBypassDnd() == true) return
        // Существующий канал не обновился — пересоздаём его с уже выданным доступом.
        runCatching {
            manager.deleteNotificationChannel(channel.id)
            val recreated = NotificationChannel(
                channel.id,
                context.getString(R.string.notification_channel_call_name),
                NotificationManager.IMPORTANCE_HIGH,
            ).apply {
                description = context.getString(R.string.notification_channel_call_description)
                configureCallChannel(context, this)
            }
            manager.createNotificationChannel(recreated)
        }
    }
}

fun hasDndAccess(context: Context): Boolean =
    context.getSystemService(NotificationManager::class.java)?.isNotificationPolicyAccessGranted == true
