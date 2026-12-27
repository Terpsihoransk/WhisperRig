package ru.whisperrig.data

import android.content.Context
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import ru.whisperrig.ui.theme.WhisperThemeMode

/** Выбранная тема оформления: «Тихий лес» по умолчанию, светлая и «Тёплый уголь». */
class ThemeController(context: Context) {
    private val prefs = context.applicationContext.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)
    private val _mode = MutableStateFlow(WhisperThemeMode.fromKey(prefs.getString(KEY_THEME, null)))
    val mode: StateFlow<WhisperThemeMode> = _mode.asStateFlow()

    fun setMode(mode: WhisperThemeMode) {
        _mode.value = mode
        prefs.edit().putString(KEY_THEME, mode.key).apply()
    }

    private companion object {
        const val PREFS_NAME = "whisperrig_theme"
        const val KEY_THEME = "theme_mode"
    }
}
