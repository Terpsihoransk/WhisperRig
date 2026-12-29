package ru.whisperrig

import android.content.Intent
import android.graphics.Color
import android.os.Bundle
import androidx.activity.ComponentActivity
import androidx.activity.SystemBarStyle
import androidx.activity.compose.setContent
import androidx.activity.enableEdgeToEdge
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import ru.whisperrig.data.NotificationSection
import ru.whisperrig.notifications.NotificationDeepLink
import ru.whisperrig.ui.WhisperRigRoot
import ru.whisperrig.ui.theme.WhisperRigTheme
import ru.whisperrig.ui.theme.WhisperThemeMode

class MainActivity : ComponentActivity() {
    private lateinit var container: AppContainer

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        enableEdgeToEdge()
        container = (application as WhisperRigApplication).container
        setContent {
            val themeMode by container.themeController.mode.collectAsStateWithLifecycle()
            val darkBars = themeMode != WhisperThemeMode.LIGHT
            // Приложение умеет светлую тему, поэтому цвет иконок системных баров следует за темой,
            // а не за системной темой устройства.
            LaunchedEffect(darkBars) {
                val style = if (darkBars) {
                    SystemBarStyle.dark(Color.TRANSPARENT)
                } else {
                    SystemBarStyle.light(Color.TRANSPARENT, Color.TRANSPARENT)
                }
                enableEdgeToEdge(statusBarStyle = style, navigationBarStyle = style)
            }
            WhisperRigTheme(theme = themeMode) {
                WhisperRigRoot(container)
            }
        }
    }

    override fun onNewIntent(intent: Intent) {
        super.onNewIntent(intent)
        setIntent(intent)
    }

    override fun onResume() {
        super.onResume()
        // После возврата в приложение поднимаем сервис, если его остановила система.
        // При холодном старте сессию восстанавливает AppViewModel и сам запускает сервис.
        if (!container.authRepository.currentToken().isNullOrBlank()) {
            container.notificationController.ensureStarted()
        }
    }
}

// Only immutable PendingIntents may select a section through this private activity.
class NotificationActivity : android.app.Activity() {
    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        val container = (application as WhisperRigApplication).container
        intent.getStringExtra(NotificationDeepLink.EXTRA_TARGET_SECTION)?.let { key ->
            NotificationSection.fromKey(key)?.let(container.deepLinks::open)
        }
        startActivity(Intent(this, MainActivity::class.java).apply {
            flags = Intent.FLAG_ACTIVITY_SINGLE_TOP or Intent.FLAG_ACTIVITY_CLEAR_TOP
        })
        finish()
    }
}
