package ru.whisperrig.ui.theme

import androidx.compose.runtime.Immutable
import androidx.compose.runtime.staticCompositionLocalOf
import androidx.compose.ui.graphics.Color

// Токены WhisperRig из docs/design/android/android-tokens.md, переведённые в sRGB.
// Тёмная тема — «Тихий лес»: приглушённый серо-зелёный текст и спокойный лайм.
private val DarkSurface = Color(0xFF121714)
private val DarkSurfaceContainer = Color(0xFF181F1B)
private val DarkSurfaceContainerHigh = Color(0xFF1F2722)
private val DarkSurfaceContainerHighest = Color(0xFF26332C)
private val DarkOnSurface = Color(0xFFC9D1C9)
private val DarkOnSurfaceVariant = Color(0xFFA5B3AA)
private val DarkPrimary = Color(0xFFA9C67D)
private val DarkOnPrimary = Color(0xFF141B10)
private val DarkPrimaryContainer = Color(0xFF243020)
private val DarkSecondaryContainer = Color(0xFF26332C)
private val DarkOutline = Color(0xFF44544B)
private val DarkOutlineVariant = Color(0xFF2C3832)
private val DarkError = Color(0xFFD18F80)
private val DarkOnError = Color(0xFF1C100C)
private val DarkErrorContainer = Color(0xFF33231E)
private val DarkTertiary = Color(0xFF9DC2BD)
private val DarkTertiaryContainer = Color(0xFF203331)

// Третья тема — «Тёплый уголь»: тёплый графит, олива и мягкий бежевый текст.
private val WarmSurface = Color(0xFF191714)
private val WarmSurfaceContainer = Color(0xFF211F1B)
private val WarmSurfaceContainerHigh = Color(0xFF292620)
private val WarmSurfaceContainerHighest = Color(0xFF312D25)
private val WarmOnSurface = Color(0xFFCEC8BA)
private val WarmOnSurfaceVariant = Color(0xFFABA393)
private val WarmPrimary = Color(0xFFB9B16D)
private val WarmOnPrimary = Color(0xFF1B1811)
private val WarmPrimaryContainer = Color(0xFF2D2A1B)
private val WarmSecondary = Color(0xFFA2B8AD)
private val WarmOnSecondary = Color(0xFF14201C)
private val WarmSecondaryContainer = Color(0xFF2B332C)
private val WarmOutline = Color(0xFF595145)
private val WarmOutlineVariant = Color(0xFF39342C)
private val WarmError = Color(0xFFD18A76)
private val WarmOnError = Color(0xFF1D100C)
private val WarmErrorContainer = Color(0xFF35231D)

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
    onSecondary = Color(0xFF0F1C1B),
    secondaryContainer = DarkSecondaryContainer,
    onSecondaryContainer = DarkOnSurface,
    tertiary = DarkTertiary,
    onTertiary = Color(0xFF0F1C1B),
    tertiaryContainer = DarkTertiaryContainer,
    onTertiaryContainer = DarkTertiary,
    background = DarkSurface,
    onBackground = DarkOnSurface,
    surface = DarkSurface,
    onSurface = DarkOnSurface,
    surfaceVariant = DarkSurfaceContainerHigh,
    onSurfaceVariant = DarkOnSurfaceVariant,
    surfaceContainer = DarkSurfaceContainer,
    surfaceContainerLow = Color(0xFF141A17),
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

val WhisperWarmColorScheme = androidx.compose.material3.darkColorScheme(
    primary = WarmPrimary,
    onPrimary = WarmOnPrimary,
    primaryContainer = WarmPrimaryContainer,
    onPrimaryContainer = WarmPrimary,
    secondary = WarmSecondary,
    onSecondary = WarmOnSecondary,
    secondaryContainer = WarmSecondaryContainer,
    onSecondaryContainer = WarmOnSurface,
    tertiary = WarmSecondary,
    onTertiary = WarmOnSecondary,
    tertiaryContainer = WarmSecondaryContainer,
    onTertiaryContainer = WarmSecondary,
    background = WarmSurface,
    onBackground = WarmOnSurface,
    surface = WarmSurface,
    onSurface = WarmOnSurface,
    surfaceVariant = WarmSurfaceContainerHigh,
    onSurfaceVariant = WarmOnSurfaceVariant,
    surfaceContainer = WarmSurfaceContainer,
    surfaceContainerLow = Color(0xFF1D1B17),
    surfaceContainerLowest = WarmSurface,
    surfaceContainerHigh = WarmSurfaceContainerHigh,
    surfaceContainerHighest = WarmSurfaceContainerHighest,
    outline = WarmOutline,
    outlineVariant = WarmOutlineVariant,
    error = WarmError,
    onError = WarmOnError,
    errorContainer = WarmErrorContainer,
    onErrorContainer = WarmError,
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
    ok = Color(0xFF9FC39C),
    okContainer = Color(0xFF203024),
    warn = Color(0xFFC8B17C),
    warnContainer = Color(0xFF2E2A1F),
    error = Color(0xFFD18F80),
    errorContainer = Color(0xFF33231E),
    off = Color(0xFF8E9A92),
    offContainer = Color(0xFF202A25),
)

val WarmStatusColors = WhisperStatusColors(
    ok = Color(0xFFAAB88A),
    okContainer = Color(0xFF2A3020),
    warn = Color(0xFFC9A978),
    warnContainer = Color(0xFF332A1D),
    error = Color(0xFFD18A76),
    errorContainer = Color(0xFF35231D),
    off = Color(0xFF9A9386),
    offContainer = Color(0xFF292722),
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
