package ru.whisperrig.ui.theme

import androidx.compose.runtime.Immutable
import androidx.compose.runtime.staticCompositionLocalOf
import androidx.compose.ui.graphics.Color

// Токены WhisperRig из docs/design/android/android-tokens.md, переведённые в sRGB.
private val DarkSurface = Color(0xFF010704)
private val DarkSurfaceContainer = Color(0xFF03120D)
private val DarkSurfaceContainerHigh = Color(0xFF081A14)
private val DarkSurfaceContainerHighest = Color(0xFF10241C)
private val DarkOnSurface = Color(0xFFF2F3E8)
private val DarkOnSurfaceVariant = Color(0xFFC5D2C7)
private val DarkPrimary = Color(0xFFA8ED4D)
private val DarkOnPrimary = Color(0xFF071601)
private val DarkPrimaryContainer = Color(0xFF112600)
private val DarkSecondaryContainer = Color(0xFF10241C)
private val DarkOutline = Color(0xFF6F8779)
private val DarkOutlineVariant = Color(0xFF1F332A)
private val DarkError = Color(0xFFFF7062)
private val DarkOnError = Color(0xFF1B0604)
private val DarkErrorContainer = Color(0xFF37120E)
private val DarkTertiary = Color(0xFF5EDADA)
private val DarkTertiaryContainer = Color(0xFF002527)

private val LightSurface = Color(0xFFEAF3EC)
private val LightSurfaceContainer = Color(0xFFF6FCF7)
private val LightSurfaceContainerHigh = Color(0xFFD9E7DD)
private val LightSurfaceContainerHighest = Color(0xFFC9D9CE)
private val LightOnSurface = Color(0xFF051811)
private val LightOnSurfaceVariant = Color(0xFF21352D)
private val LightPrimary = Color(0xFF155D0E)
private val LightOnPrimary = Color(0xFFF7FCF5)
private val LightPrimaryContainer = Color(0xFFCBE8C5)
private val LightSecondaryContainer = Color(0xFFC9D9CE)
private val LightOutline = Color(0xFF5A6F64)
private val LightOutlineVariant = Color(0xFFB1C3B8)
private val LightError = Color(0xFF940308)
private val LightOnError = Color(0xFFFCF7F6)
private val LightErrorContainer = Color(0xFFFCE1DD)
private val LightTertiary = Color(0xFF004F59)
private val LightTertiaryContainer = Color(0xFFCBE8EB)

val WhisperDarkColorScheme = androidx.compose.material3.darkColorScheme(
    primary = DarkPrimary,
    onPrimary = DarkOnPrimary,
    primaryContainer = DarkPrimaryContainer,
    onPrimaryContainer = DarkPrimary,
    secondary = DarkTertiary,
    onSecondary = Color(0xFF001112),
    secondaryContainer = DarkSecondaryContainer,
    onSecondaryContainer = DarkOnSurface,
    tertiary = DarkTertiary,
    onTertiary = Color(0xFF001112),
    tertiaryContainer = DarkTertiaryContainer,
    onTertiaryContainer = DarkTertiary,
    background = DarkSurface,
    onBackground = DarkOnSurface,
    surface = DarkSurface,
    onSurface = DarkOnSurface,
    surfaceVariant = DarkSurfaceContainerHigh,
    onSurfaceVariant = DarkOnSurfaceVariant,
    surfaceContainer = DarkSurfaceContainer,
    surfaceContainerLow = Color(0xFF020F0A),
    surfaceContainerLowest = DarkSurface,
    surfaceContainerHigh = DarkSurfaceContainerHigh,
    surfaceContainerHighest = DarkSurfaceContainerHighest,
    outline = DarkOutline,
    outlineVariant = DarkOutlineVariant,
    error = DarkError,
    onError = DarkOnError,
    errorContainer = DarkErrorContainer,
    onErrorContainer = DarkError,
)

val WhisperLightColorScheme = androidx.compose.material3.lightColorScheme(
    primary = LightPrimary,
    onPrimary = LightOnPrimary,
    primaryContainer = LightPrimaryContainer,
    onPrimaryContainer = LightPrimary,
    secondary = LightTertiary,
    onSecondary = Color(0xFFF4FAFA),
    secondaryContainer = LightSecondaryContainer,
    onSecondaryContainer = LightOnSurface,
    tertiary = LightTertiary,
    onTertiary = Color(0xFFF4FAFA),
    tertiaryContainer = LightTertiaryContainer,
    onTertiaryContainer = LightTertiary,
    background = LightSurface,
    onBackground = LightOnSurface,
    surface = LightSurface,
    onSurface = LightOnSurface,
    surfaceVariant = LightSurfaceContainerHigh,
    onSurfaceVariant = LightOnSurfaceVariant,
    surfaceContainer = LightSurfaceContainer,
    surfaceContainerLow = LightSurface,
    surfaceContainerLowest = Color(0xFFF6FCF7),
    surfaceContainerHigh = LightSurfaceContainerHigh,
    surfaceContainerHighest = LightSurfaceContainerHighest,
    outline = LightOutline,
    outlineVariant = LightOutlineVariant,
    error = LightError,
    onError = LightOnError,
    errorContainer = LightErrorContainer,
    onErrorContainer = LightError,
)

@Immutable
data class WhisperStatusColors(
    val ok: Color,
    val okContainer: Color,
    val warn: Color,
    val warnContainer: Color,
    val error: Color,
    val errorContainer: Color,
    val off: Color,
    val offContainer: Color,
)

val DarkStatusColors = WhisperStatusColors(
    ok = Color(0xFF83EB79),
    okContainer = Color(0xFF0C2609),
    warn = Color(0xFFF8C655),
    warnContainer = Color(0xFF2E1E01),
    error = Color(0xFFFF7062),
    errorContainer = Color(0xFF37120E),
    off = Color(0xFF8D9C95),
    offContainer = Color(0xFF121E18),
)

val LightStatusColors = WhisperStatusColors(
    ok = Color(0xFF0D5117),
    okContainer = Color(0xFFD2E9D1),
    warn = Color(0xFF603800),
    warnContainer = Color(0xFFF4E6CA),
    error = Color(0xFF940308),
    errorContainer = Color(0xFFFCE1DD),
    off = Color(0xFF3A4640),
    offContainer = Color(0xFFD7E1DC),
)

val LocalWhisperStatusColors = staticCompositionLocalOf { DarkStatusColors }
