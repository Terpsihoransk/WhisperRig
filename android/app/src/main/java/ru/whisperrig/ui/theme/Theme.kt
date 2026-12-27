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

object WhisperTheme {
    val statusColors: WhisperStatusColors
        @Composable
        @ReadOnlyComposable
        get() = LocalWhisperStatusColors.current
}

@Composable
fun WhisperRigTheme(
    darkTheme: Boolean = true,
    content: @Composable () -> Unit,
) {
    val statusColors = if (darkTheme) DarkStatusColors else LightStatusColors
    CompositionLocalProvider(LocalWhisperStatusColors provides statusColors) {
        MaterialTheme(
            colorScheme = if (darkTheme) WhisperDarkColorScheme else WhisperLightColorScheme,
            typography = WhisperTypography,
            shapes = WhisperShapes,
            content = content,
        )
    }
}
