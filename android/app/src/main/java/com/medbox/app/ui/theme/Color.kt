package com.medbox.app.ui.theme

import androidx.compose.material3.darkColorScheme
import androidx.compose.material3.lightColorScheme
import androidx.compose.runtime.Immutable
import androidx.compose.runtime.staticCompositionLocalOf
import androidx.compose.ui.graphics.Color

// ── Brand Seed: #236A55 (小药盒青绿) ─────────────────────────────────────────
val MedboxLightColorScheme = lightColorScheme(
    primary = Color(0xFF236A55),
    onPrimary = Color(0xFFFFFFFF),
    primaryContainer = Color(0xFFB7F1D8),
    onPrimaryContainer = Color(0xFF002117),
    secondary = Color(0xFF4C6359),
    onSecondary = Color(0xFFFFFFFF),
    secondaryContainer = Color(0xFFCEE9DC),
    onSecondaryContainer = Color(0xFF082018),
    tertiary = Color(0xFF3E6374),
    onTertiary = Color(0xFFFFFFFF),
    tertiaryContainer = Color(0xFFC2E8FC),
    onTertiaryContainer = Color(0xFF001F2A),
    error = Color(0xFFBA1A1A),
    onError = Color(0xFFFFFFFF),
    errorContainer = Color(0xFFFFDAD6),
    onErrorContainer = Color(0xFF410002),
    background = Color(0xFFF5FBF6),
    onBackground = Color(0xFF171D1A),
    surface = Color(0xFFF5FBF6),
    onSurface = Color(0xFF171D1A),
    surfaceVariant = Color(0xFFDBE5DF),
    onSurfaceVariant = Color(0xFF404944),
    outline = Color(0xFF707974),
    outlineVariant = Color(0xFFBFC9C3),
    scrim = Color(0xFF000000),
    inverseSurface = Color(0xFF2C322F),
    inverseOnSurface = Color(0xFFECF2ED),
    inversePrimary = Color(0xFF8BD5B8),
    surfaceDim = Color(0xFFD5DCD7),
    surfaceBright = Color(0xFFF5FBF6),
    surfaceContainerLowest = Color(0xFFFFFFFF),
    surfaceContainerLow = Color(0xFFEFF5F0),
    surfaceContainer = Color(0xFFE9EFEA),
    surfaceContainerHigh = Color(0xFFE4EAE5),
    surfaceContainerHighest = Color(0xFFDEE4DF),
)

val MedboxDarkColorScheme = darkColorScheme(
    primary = Color(0xFF8BD5B8),
    onPrimary = Color(0xFF00382A),
    primaryContainer = Color(0xFF00513E),
    onPrimaryContainer = Color(0xFFB7F1D8),
    secondary = Color(0xFFB3CCC0),
    onSecondary = Color(0xFF1E352C),
    secondaryContainer = Color(0xFF354B42),
    onSecondaryContainer = Color(0xFFCEE9DC),
    tertiary = Color(0xFFA6CCE0),
    onTertiary = Color(0xFF0A3544),
    tertiaryContainer = Color(0xFF264B5B),
    onTertiaryContainer = Color(0xFFC2E8FC),
    error = Color(0xFFFFB4AB),
    onError = Color(0xFF690005),
    errorContainer = Color(0xFF93000A),
    onErrorContainer = Color(0xFFFFDAD6),
    background = Color(0xFF0F1512),
    onBackground = Color(0xFFDFE4DF),
    surface = Color(0xFF0F1512),
    onSurface = Color(0xFFDFE4DF),
    surfaceVariant = Color(0xFF404944),
    onSurfaceVariant = Color(0xFFBFC9C3),
    outline = Color(0xFF89938D),
    outlineVariant = Color(0xFF404944),
    scrim = Color(0xFF000000),
    inverseSurface = Color(0xFFDFE4DF),
    inverseOnSurface = Color(0xFF2C322F),
    inversePrimary = Color(0xFF236A55),
    surfaceDim = Color(0xFF0F1512),
    surfaceBright = Color(0xFF343B38),
    surfaceContainerLowest = Color(0xFF0A0F0D),
    surfaceContainerLow = Color(0xFF171D1A),
    surfaceContainer = Color(0xFF1B211E),
    surfaceContainerHigh = Color(0xFF252B28),
    surfaceContainerHighest = Color(0xFF303633),
)

@Immutable
data class SemanticTone(
    val color: Color,
    val onColor: Color,
    val container: Color,
    val onContainer: Color,
)

@Immutable
data class MedboxExtendedColors(
    val ok: SemanticTone,
    val warn: SemanticTone,
    val danger: SemanticTone,
    val info: SemanticTone,
    val morning: SemanticTone,
    val noon: SemanticTone,
    val evening: SemanticTone,
    val bedtime: SemanticTone,
)

val LightExtendedColors = MedboxExtendedColors(
    ok = SemanticTone(
        color = Color(0xFF17603F),
        onColor = Color(0xFFFFFFFF),
        container = Color(0xFFE4F5EC),
        onContainer = Color(0xFF0B3B25),
    ),
    warn = SemanticTone(
        color = Color(0xFF8A4C0D),
        onColor = Color(0xFFFFFFFF),
        container = Color(0xFFFDEFDF),
        onContainer = Color(0xFF4E2904),
    ),
    danger = SemanticTone(
        color = Color(0xFFBA1A1A),
        onColor = Color(0xFFFFFFFF),
        container = Color(0xFFFFDAD6),
        onContainer = Color(0xFF410002),
    ),
    info = SemanticTone(
        color = Color(0xFF3E568A),
        onColor = Color(0xFFFFFFFF),
        container = Color(0xFFE4ECFF),
        onContainer = Color(0xFF10254D),
    ),
    morning = SemanticTone(
        color = Color(0xFFA3671F),
        onColor = Color(0xFFFFFFFF),
        container = Color(0xFFFDEFDF),
        onContainer = Color(0xFF5A3408),
    ),
    noon = SemanticTone(
        color = Color(0xFF1F7A82),
        onColor = Color(0xFFFFFFFF),
        container = Color(0xFFDCF3F5),
        onContainer = Color(0xFF0B3E42),
    ),
    evening = SemanticTone(
        color = Color(0xFF565DB8),
        onColor = Color(0xFFFFFFFF),
        container = Color(0xFFEAECFC),
        onContainer = Color(0xFF202566),
    ),
    bedtime = SemanticTone(
        color = Color(0xFFB54A58),
        onColor = Color(0xFFFFFFFF),
        container = Color(0xFFFCE9EC),
        onContainer = Color(0xFF591620),
    ),
)

val DarkExtendedColors = MedboxExtendedColors(
    ok = SemanticTone(
        color = Color(0xFF74D6A2),
        onColor = Color(0xFF003821),
        container = Color(0xFF163827),
        onContainer = Color(0xFFC2F5D8),
    ),
    warn = SemanticTone(
        color = Color(0xFFFBBF24),
        onColor = Color(0xFF3F2600),
        container = Color(0xFF422C0B),
        onContainer = Color(0xFFFFE5A8),
    ),
    danger = SemanticTone(
        color = Color(0xFFFFB4AB),
        onColor = Color(0xFF690005),
        container = Color(0xFF5C1518),
        onContainer = Color(0xFFFFDAD6),
    ),
    info = SemanticTone(
        color = Color(0xFFA9C3FF),
        onColor = Color(0xFF0E295E),
        container = Color(0xFF1E3259),
        onContainer = Color(0xFFDCE6FF),
    ),
    morning = SemanticTone(
        color = Color(0xFFEAB676),
        onColor = Color(0xFF442600),
        container = Color(0xFF3D2A13),
        onContainer = Color(0xFFFFE1BC),
    ),
    noon = SemanticTone(
        color = Color(0xFF7FD0D5),
        onColor = Color(0xFF00363A),
        container = Color(0xFF15383B),
        onContainer = Color(0xFFC4F2F5),
    ),
    evening = SemanticTone(
        color = Color(0xFFA9AEF5),
        onColor = Color(0xFF1B2066),
        container = Color(0xFF272B54),
        onContainer = Color(0xFFE0E2FF),
    ),
    bedtime = SemanticTone(
        color = Color(0xFFF0A3AC),
        onColor = Color(0xFF561520),
        container = Color(0xFF4A1F26),
        onContainer = Color(0xFFFFD9DE),
    ),
)

val LocalMedboxExtendedColors = staticCompositionLocalOf { LightExtendedColors }
