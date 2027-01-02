package ru.whisperrig

import android.os.Build
import ru.whisperrig.data.AgentsRepository
import ru.whisperrig.data.AuthRepository
import ru.whisperrig.data.CallRepository
import ru.whisperrig.data.DefaultAgentsRepository
import ru.whisperrig.data.DefaultCallRepository
import ru.whisperrig.data.DashboardRepository
import ru.whisperrig.data.DefaultAuthRepository
import ru.whisperrig.data.DefaultDashboardRepository
import ru.whisperrig.data.DefaultDispatcherRepository
import ru.whisperrig.data.DefaultDockerRepository
import ru.whisperrig.data.DefaultJarvisRepository
import ru.whisperrig.data.DefaultLeadsRepository
import ru.whisperrig.data.DefaultNotificationRepository
import ru.whisperrig.data.DefaultOpenCodeRepository
import ru.whisperrig.data.DefaultServerRepository
import ru.whisperrig.data.DefaultSettingsRepository
import ru.whisperrig.data.DefaultYouTrackRepository
import ru.whisperrig.data.DispatcherRepository
import ru.whisperrig.data.DockerRepository
import ru.whisperrig.data.JarvisRepository
import ru.whisperrig.data.KeystoreTokenStore
import ru.whisperrig.data.KtorAuthApi
import ru.whisperrig.data.KtorDashboardTransport
import ru.whisperrig.data.KtorNotificationTransport
import ru.whisperrig.data.KtorOpenCodeStreamTransport
import ru.whisperrig.data.KtorWhisperRigApi
import ru.whisperrig.data.LeadsRepository
import ru.whisperrig.data.NotificationRepository
import ru.whisperrig.data.NotificationStore
import ru.whisperrig.data.OpenCodeRepository
import ru.whisperrig.data.ServerRepository
import ru.whisperrig.data.SessionPrefs
import ru.whisperrig.data.SettingsRepository
import ru.whisperrig.data.SharedPrefsNotificationStore
import ru.whisperrig.data.SharedPrefsSessionStore
import ru.whisperrig.data.ThemeController
import ru.whisperrig.data.TokenStore
import ru.whisperrig.data.WhisperRigApi
import ru.whisperrig.data.YouTrackRepository
import ru.whisperrig.data.createHttpClient
import ru.whisperrig.notifications.CallController
import ru.whisperrig.notifications.DeepLinkController
import ru.whisperrig.notifications.NotificationController
import ru.whisperrig.notifications.NotificationDelivery
import ru.whisperrig.notifications.SystemNotificationDelivery

class AppContainer(context: android.content.Context) {
    private val httpClient = createHttpClient()

    val themeController: ThemeController = ThemeController(context)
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
    private val api: WhisperRigApi = KtorWhisperRigApi(httpClient)
    val callRepository: CallRepository = DefaultCallRepository(api, authRepository)
    val notificationStore: NotificationStore = SharedPrefsNotificationStore(context)
    val callController: CallController = CallController(context, callRepository)
    val notificationDelivery: NotificationDelivery = SystemNotificationDelivery(
        context,
        notificationStore,
        callController::onCall,
    )
    val notificationRepository: NotificationRepository = DefaultNotificationRepository(
        transport = KtorNotificationTransport(httpClient),
        auth = authRepository,
        store = notificationStore,
    )
    val notificationController: NotificationController = NotificationController(context, notificationStore)
    val deepLinks: DeepLinkController = DeepLinkController()
    val deviceName: String = buildDeviceName()
    val serverRepository: ServerRepository = DefaultServerRepository(api, authRepository)
    val dockerRepository: DockerRepository = DefaultDockerRepository(api, authRepository)
    val dispatcherRepository: DispatcherRepository = DefaultDispatcherRepository(api, authRepository)
    val agentsRepository: AgentsRepository = DefaultAgentsRepository(api, authRepository)
    val settingsRepository: SettingsRepository = DefaultSettingsRepository(api, authRepository)
    val youTrackRepository: YouTrackRepository = DefaultYouTrackRepository(api, authRepository)
    val leadsRepository: LeadsRepository = DefaultLeadsRepository(api, authRepository)
    val jarvisRepository: JarvisRepository = DefaultJarvisRepository(api, authRepository)
    val openCodeRepository: OpenCodeRepository = DefaultOpenCodeRepository(
        api = api,
        streamTransport = KtorOpenCodeStreamTransport(httpClient),
        auth = authRepository,
    )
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
