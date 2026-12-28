package ru.whisperrig

import android.content.Intent
import android.os.Bundle
import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
import androidx.activity.enableEdgeToEdge
import androidx.compose.runtime.getValue
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import ru.whisperrig.data.NotificationSection
import ru.whisperrig.notifications.NotificationDeepLink
import ru.whisperrig.ui.WhisperRigRoot
import ru.whisperrig.ui.theme.WhisperRigTheme

class MainActivity : ComponentActivity() {
    private lateinit var container: AppContainer

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        enableEdgeToEdge()
        container = (application as WhisperRigApplication).container
        handleDeepLink(intent)
        setContent {
            val themeMode by container.themeController.mode.collectAsStateWithLifecycle()
            WhisperRigTheme(theme = themeMode) {
                WhisperRigRoot(container)
            }
        }
    }

    override fun onNewIntent(intent: Intent) {
        super.onNewIntent(intent)
        setIntent(intent)
        handleDeepLink(intent)
    }

    override fun onResume() {
        super.onResume()
        // После возврата в приложение поднимаем сервис, если его остановила система.
        // При холодном старте сессию восстанавливает AppViewModel и сам запускает сервис.
        if (!container.authRepository.currentToken().isNullOrBlank()) {
            container.notificationController.ensureStarted()
        }
    }

    private fun handleDeepLink(intent: Intent?) {
        val raw = intent?.getStringExtra(NotificationDeepLink.EXTRA_TARGET_SECTION) ?: return
        intent.removeExtra(NotificationDeepLink.EXTRA_TARGET_SECTION)
        val section = NotificationSection.fromKey(raw) ?: NotificationSection.DASHBOARD
        container.deepLinks.open(section)
    }
}
