package ru.whisperrig.notifications

import android.content.Context
import android.content.Intent
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import ru.whisperrig.NotificationActivity
import ru.whisperrig.data.NotificationSection

data class DeepLinkRequest(
    val section: NotificationSection,
    val nonce: Long,
)

/** Очередь перехода из системного уведомления в нужный раздел приложения. */
class DeepLinkController {
    private var nextNonce = 0L
    private val _request = MutableStateFlow<DeepLinkRequest?>(null)
    val request: StateFlow<DeepLinkRequest?> = _request

    fun open(section: NotificationSection) {
        nextNonce += 1
        _request.value = DeepLinkRequest(section, nextNonce)
    }

    fun consume() {
        _request.value = null
    }
}

object NotificationDeepLink {
    const val EXTRA_TARGET_SECTION = "ru.whisperrig.extra.TARGET_SECTION"

    fun intent(context: Context, section: NotificationSection): Intent =
        Intent(context, NotificationActivity::class.java).apply {
            putExtra(EXTRA_TARGET_SECTION, section.key)
            flags = Intent.FLAG_ACTIVITY_SINGLE_TOP or Intent.FLAG_ACTIVITY_CLEAR_TOP
        }
}
