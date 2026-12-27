package ru.whisperrig.ui.theme

import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Shapes
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.ReadOnlyComposable
import androidx.compose.ui.unit.dp

private val WhisperShapes = Shapes(
    extraSmall = RoundedCornerShape(4.dp),
    small = RoundedCornerShape(4.dp),
    medium = RoundedCornerShape(12.dp),
    large = RoundedCornerShape(24.dp),
    extraLarge = RoundedCornerShape(24.dp),
)

enum class WhisperThemeMode(val key: String) {
    FOREST("forest"),
    LIGHT("light"),
    WARM("warm");

    companion object {
        fun fromKey(value: String?): WhisperThemeMode =
            entries.firstOrNull { it.key == value } ?: FOREST
    }
}

object WhisperTheme {
    val statusColors: WhisperStatusColors
        @Composable
        @ReadOnlyComposable
        get() = LocalWhisperStatusColors.current
}

@Composable
fun WhisperRigTheme(
    theme: WhisperThemeMode = WhisperThemeMode.FOREST,
    content: @Composable () -> Unit,
) {
    val colorScheme = when (theme) {
        WhisperThemeMode.FOREST -> WhisperDarkColorScheme
        WhisperThemeMode.LIGHT -> WhisperLightColorScheme
        WhisperThemeMode.WARM -> WhisperWarmColorScheme
    }
    val statusColors = when (theme) {
        WhisperThemeMode.FOREST -> DarkStatusColors
        WhisperThemeMode.LIGHT -> LightStatusColors
        WhisperThemeMode.WARM -> WarmStatusColors
    }
    CompositionLocalProvider(LocalWhisperStatusColors provides statusColors) {
        MaterialTheme(
            colorScheme = colorScheme,
            typography = WhisperTypography,
            shapes = WhisperShapes,
            content = content,
        )
    }
}
