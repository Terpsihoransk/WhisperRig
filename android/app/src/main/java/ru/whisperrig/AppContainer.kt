package ru.whisperrig

import android.os.Build
import ru.whisperrig.data.AuthRepository
import ru.whisperrig.data.DashboardRepository
import ru.whisperrig.data.DefaultAuthRepository
import ru.whisperrig.data.DefaultDashboardRepository
import ru.whisperrig.data.DefaultNotificationRepository
import ru.whisperrig.data.KeystoreTokenStore
import ru.whisperrig.data.KtorAuthApi
import ru.whisperrig.data.KtorDashboardTransport
import ru.whisperrig.data.KtorNotificationTransport
import ru.whisperrig.data.NotificationRepository
import ru.whisperrig.data.NotificationStore
import ru.whisperrig.data.SessionPrefs
import ru.whisperrig.data.SharedPrefsNotificationStore
import ru.whisperrig.data.SharedPrefsSessionStore
import ru.whisperrig.data.TokenStore
import ru.whisperrig.data.createHttpClient
import ru.whisperrig.notifications.DeepLinkController
import ru.whisperrig.notifications.NotificationController

class AppContainer(context: android.content.Context) {
    private val httpClient = createHttpClient()

    val tokenStore: TokenStore = KeystoreTokenStore(context)
    val sessionPrefs: SessionPrefs = SharedPrefsSessionStore(context)
    val authRepository: AuthRepository = DefaultAuthRepository(
        api = KtorAuthApi(httpClient),
        tokenStore = tokenStore,
        prefs = sessionPrefs,
        defaultServerUrl = BuildConfig.SERVER_URL,
    )
    val dashboardRepository: DashboardRepository = DefaultDashboardRepository(
        transport = KtorDashboardTransport(httpClient),
        auth = authRepository,
    )
    val notificationStore: NotificationStore = SharedPrefsNotificationStore(context)
    val notificationRepository: NotificationRepository = DefaultNotificationRepository(
        transport = KtorNotificationTransport(httpClient),
        auth = authRepository,
        store = notificationStore,
    )
    val notificationController: NotificationController = NotificationController(context, notificationStore)
    val deepLinks: DeepLinkController = DeepLinkController()
    val deviceName: String = buildDeviceName()
}

private fun buildDeviceName(): String {
    val manufacturer = Build.MANUFACTURER.orEmpty().trim()
    val model = Build.MODEL.orEmpty().trim()
    val name = when {
        manufacturer.isBlank() -> model
        model.isBlank() -> manufacturer
        model.startsWith(manufacturer, ignoreCase = true) -> model
        else -> "$manufacturer $model"
    }
    return name.ifBlank { "Android-устройство" }.take(80)
}
