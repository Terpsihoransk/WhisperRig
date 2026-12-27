package ru.whisperrig.notifications

import android.Manifest
import android.app.Notification
import android.app.NotificationManager
import android.app.PendingIntent
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.os.Build
import androidx.core.app.NotificationCompat
import androidx.core.app.NotificationManagerCompat
import androidx.core.content.ContextCompat
import ru.whisperrig.MainActivity
import ru.whisperrig.R
import ru.whisperrig.data.NotificationCategory
import ru.whisperrig.data.NotificationItem
import ru.whisperrig.data.NotificationSection
import ru.whisperrig.data.targetSection

enum class ServiceConnectionState { Connecting, Online, Reconnecting }

fun areSystemNotificationsEnabled(context: Context): Boolean =
    NotificationManagerCompat.from(context).areNotificationsEnabled()

fun hasNotificationPermission(context: Context): Boolean {
    if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
        return ContextCompat.checkSelfPermission(context, Manifest.permission.POST_NOTIFICATIONS) ==
            PackageManager.PERMISSION_GRANTED
    }
    return true
}

class WhisperNotifier(private val context: Context) {
    private val manager = context.getSystemService(NotificationManager::class.java)
    private val notificationManagerCompat = NotificationManagerCompat.from(context)

    fun ensureChannels() = NotificationChannels.ensureCreated(context)

    fun buildForeground(state: ServiceConnectionState): Notification {
        val textRes = when (state) {
            ServiceConnectionState.Connecting -> R.string.notification_service_connecting
            ServiceConnectionState.Online -> R.string.notification_service_online
            ServiceConnectionState.Reconnecting -> R.string.notification_service_reconnecting
        }
        val openIntent = Intent(context, MainActivity::class.java).apply {
            flags = Intent.FLAG_ACTIVITY_SINGLE_TOP or Intent.FLAG_ACTIVITY_CLEAR_TOP
        }
        val openPending = PendingIntent.getActivity(
            context,
            REQUEST_OPEN_DASHBOARD,
            openIntent,
            PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE,
        )
        val disableIntent = Intent(context, NotificationService::class.java).setAction(NotificationService.ACTION_DISABLE)
        val disablePending = PendingIntent.getService(
            context,
            REQUEST_DISABLE_SERVICE,
            disableIntent,
            PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE,
        )
        return NotificationCompat.Builder(context, NotificationChannels.FOREGROUND_CHANNEL_ID)
            .setSmallIcon(R.drawable.ic_stat_whisperrig)
            .setContentTitle(context.getString(R.string.notification_service_title))
            .setContentText(context.getString(textRes))
            .setStyle(NotificationCompat.BigTextStyle().bigText(context.getString(textRes)))
            .setContentIntent(openPending)
            .setOngoing(true)
            .setOnlyAlertOnce(true)
            .setSilent(true)
            .setShowWhen(false)
            .setCategory(NotificationCompat.CATEGORY_SERVICE)
            .addAction(0, context.getString(R.string.notification_service_disable), disablePending)
            .build()
    }

    fun updateForeground(state: ServiceConnectionState) {
        if (!hasNotificationPermission(context)) return
        notifySafely(FOREGROUND_NOTIFICATION_ID, buildForeground(state), tag = null)
    }

    fun showEvent(item: NotificationItem) {
        if (!hasNotificationPermission(context)) return
        ensureChannels()
        val category = NotificationCategory.fromKey(item.category)
        val section = item.targetSection()
        val openPending = contentPending(section, requestCode = 10_000 + section.ordinal)
        val title = item.title.ifBlank { context.getString(R.string.notification_default_title) }
        val builder = NotificationCompat.Builder(context, category.channelId)
            .setSmallIcon(R.drawable.ic_stat_whisperrig)
            .setContentTitle(title)
            .setContentText(item.body)
            .setStyle(NotificationCompat.BigTextStyle().bigText(item.body))
            .setContentIntent(openPending)
            .setAutoCancel(true)
            .setShowWhen(true)
            .setCategory(
                if (item.kind == "recovery") NotificationCompat.CATEGORY_STATUS
                else NotificationCompat.CATEGORY_EVENT,
            )
            .addAction(0, context.getString(R.string.notification_action_open), openPending)
        notifySafely(EVENT_NOTIFICATION_ID, builder.build(), tag = "event-${item.id}")
    }

    fun showTestNotification(): Boolean {
        if (!hasNotificationPermission(context)) return false
        ensureChannels()
        val channel = manager?.getNotificationChannel(NotificationCategory.OPENCODE_REPLY.channelId)
        if (channel == null || channel.importance == NotificationManager.IMPORTANCE_NONE) return false
        val pending = contentPending(NotificationSection.OPENCODE, requestCode = REQUEST_TEST)
        val builder = NotificationCompat.Builder(context, NotificationCategory.OPENCODE_REPLY.channelId)
            .setSmallIcon(R.drawable.ic_stat_whisperrig)
            .setContentTitle(context.getString(R.string.notifications_test_title))
            .setContentText(context.getString(R.string.notifications_test_body))
            .setStyle(
                NotificationCompat.BigTextStyle()
                    .bigText(context.getString(R.string.notifications_test_body)),
            )
            .setContentIntent(pending)
            .setAutoCancel(true)
            .setShowWhen(true)
            .setCategory(NotificationCompat.CATEGORY_EVENT)
        return notifySafely(EVENT_NOTIFICATION_ID, builder.build(), tag = "test")
    }

    private fun contentPending(section: NotificationSection, requestCode: Int): PendingIntent {
        val intent = NotificationDeepLink.intent(context, section)
        return PendingIntent.getActivity(
            context,
            requestCode,
            intent,
            PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE,
        )
    }

    private fun notifySafely(id: Int, notification: Notification, tag: String?): Boolean {
        if (manager == null) return false
        if (!notificationManagerCompat.areNotificationsEnabled()) return false
        return runCatching {
            if (tag == null) manager.notify(id, notification) else manager.notify(tag, id, notification)
        }.isSuccess
    }

    companion object {
        const val FOREGROUND_NOTIFICATION_ID = 1001
        const val EVENT_NOTIFICATION_ID = 2001
        private const val REQUEST_OPEN_DASHBOARD = 9001
        private const val REQUEST_DISABLE_SERVICE = 9002
        private const val REQUEST_TEST = 9003
    }
}
