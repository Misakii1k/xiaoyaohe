package com.medbox.app.nativeapp.ui.theme

import androidx.compose.material3.darkColorScheme
import androidx.compose.material3.lightColorScheme
import androidx.compose.material3.ColorScheme
import androidx.compose.ui.graphics.lerp
import com.medbox.app.nativeapp.data.preferences.ThemeAccent
import androidx.compose.runtime.Immutable
import androidx.compose.ui.graphics.Color
import kotlin.math.max
import kotlin.math.min
import kotlin.math.pow

@Immutable
data class ToneColors(
    val fg: Color,
    val bg: Color,
    val border: Color
)

@Immutable
data class SlotAccentColors(
    val fg: Color,
    val bg: Color
)

@Immutable
data class MedboxExtendedColors(
    val ok: ToneColors,
    val warn: ToneColors,
    val danger: ToneColors,
    val info: ToneColors,
    val muted: ToneColors,
    val morning: SlotAccentColors,
    val noon: SlotAccentColors,
    val evening: SlotAccentColors,
    val bedtime: SlotAccentColors,
    val primaryPressed: Color,
    val scrimSolid: Color
)

// Brand teal-green seed aligned with design/design.md 2.0.0 (solid surfaces only, zero liquid glass)
val BrandPrimaryLight = Color(0xFF236A55)
// Decorative accents aligned with Google AI Era Visual Identity:
// - Unified "energy" gradient for active intelligence, progress & focus highlights
// - Single-hue refined gradients per core module for instant scannability
object MedboxAccents {
    val jade = Color(0xFF18A77B)
    val mint = Color(0xFF55DFB3)
    val cyan = Color(0xFF3CCFD4)
    val blue = Color(0xFF4F9CF5)
    val intelligence = listOf(jade, cyan, blue)

    // Module-specific refined single-hue gradients
    val todayGradient = listOf(Color(0xFF189970), Color(0xFF2DC5A8))
    val medsGradient = listOf(Color(0xFF1B7E96), Color(0xFF3FB3CC))
    val sortingGradient = listOf(Color(0xFFD97724), Color(0xFFF3A742))
    val inventoryGradient = listOf(Color(0xFF3B66C2), Color(0xFF6397F2))
    val settingsGradient = listOf(Color(0xFF5D57C2), Color(0xFF8780EA))
}
val BrandPrimaryPressedLight = Color(0xFF175940)
val BrandOnPrimaryLight = Color(0xFFFFFFFF)
val BrandPrimaryContainerLight = Color(0xFFE3EDE6)
val BrandOnPrimaryContainerLight = Color(0xFF123B2E)

val BrandPrimaryDark = Color(0xFF48A88C)
val BrandPrimaryPressedDark = Color(0xFF368F74)
val BrandOnPrimaryDark = Color(0xFF0D1A16)
val BrandPrimaryContainerDark = Color(0xFF183329)
val BrandOnPrimaryContainerDark = Color(0xFFBEE9DA)

val MedboxLightColorScheme = lightColorScheme(
    primary = BrandPrimaryLight,
    onPrimary = BrandOnPrimaryLight,
    primaryContainer = BrandPrimaryContainerLight,
    onPrimaryContainer = BrandOnPrimaryContainerLight,
    secondary = Color(0xFF4A635B),
    onSecondary = Color(0xFFFFFFFF),
    secondaryContainer = Color(0xFFDCE8E2),
    onSecondaryContainer = Color(0xFF1A312A),
    tertiary = Color(0xFF3F6175),
    onTertiary = Color(0xFFFFFFFF),
    tertiaryContainer = Color(0xFFDCECF6),
    onTertiaryContainer = Color(0xFF163344),
    error = Color(0xFFA32F38),
    onError = Color(0xFFFFFFFF),
    errorContainer = Color(0xFFFDEBEC),
    onErrorContainer = Color(0xFF6B1720),
    background = Color(0xFFF6F9F7),
    onBackground = Color(0xFF202E2B),
    surface = Color(0xFFFFFFFF),
    onSurface = Color(0xFF202E2B),
    surfaceVariant = Color(0xFFEDF1EF),
    onSurfaceVariant = Color(0xFF53615C),
    surfaceContainerLowest = Color(0xFFFFFFFF),
    surfaceContainerLow = Color(0xFFF3F6F4),
    surfaceContainer = Color(0xFFEDF1EF),
    surfaceContainerHigh = Color(0xFFE4EBE7),
    surfaceContainerHighest = Color(0xFFDCE4E0),
    outline = Color(0xFF7B8984),
    outlineVariant = Color(0xFFE1E8E4),
    inverseSurface = Color(0xFF202E2B),
    inverseOnSurface = Color(0xFFF3F6F4),
    inversePrimary = BrandPrimaryDark,
    scrim = Color(0xFF1C1E26)
)

val MedboxDarkColorScheme = darkColorScheme(
    primary = BrandPrimaryDark,
    onPrimary = BrandOnPrimaryDark,
    primaryContainer = BrandPrimaryContainerDark,
    onPrimaryContainer = BrandOnPrimaryContainerDark,
    secondary = Color(0xFF9EB9AF),
    onSecondary = Color(0xFF142721),
    secondaryContainer = Color(0xFF263832),
    onSecondaryContainer = Color(0xFFD2E4DD),
    tertiary = Color(0xFF9BC2D6),
    onTertiary = Color(0xFF132935),
    tertiaryContainer = Color(0xFF233946),
    onTertiaryContainer = Color(0xFFD0E7F4),
    error = Color(0xFFF87171),
    onError = Color(0xFF3F0C11),
    errorContainer = Color(0xFF381F22),
    onErrorContainer = Color(0xFFFFD9DB),
    background = Color(0xFF17181D),
    onBackground = Color(0xFFEDF2EF),
    surface = Color(0xFF1E2220),
    onSurface = Color(0xFFEDF2EF),
    surfaceVariant = Color(0xFF282E2C),
    onSurfaceVariant = Color(0xFFA5B3AE),
    surfaceContainerLowest = Color(0xFF141716),
    surfaceContainerLow = Color(0xFF1B1F1D),
    surfaceContainer = Color(0xFF242A27),
    surfaceContainerHigh = Color(0xFF2C3330),
    surfaceContainerHighest = Color(0xFF353D3A),
    outline = Color(0xFF6B7B75),
    outlineVariant = Color(0xFF3A4641),
    inverseSurface = Color(0xFFEDF2EF),
    inverseOnSurface = Color(0xFF1E2220),
    inversePrimary = BrandPrimaryLight,
    scrim = Color(0xFF000000)
)

internal fun accentScheme(accent: ThemeAccent, dark: Boolean): ColorScheme {
    val base = if (dark) MedboxDarkColorScheme else MedboxLightColorScheme
    val (deep, pale) = when (accent) {
        ThemeAccent.Forest -> return base
        ThemeAccent.Ocean -> Color(0xFF175F91) to Color(0xFF9BD2FF)
        ThemeAccent.Iris -> Color(0xFF6447A4) to Color(0xFFCDB8FF)
        ThemeAccent.Rose -> Color(0xFF913C65) to Color(0xFFFFB1D0)
    }
    val primary = if (dark) pale else deep
    val ink = lerp(deep, Color.Black, .62f)
    val paper = lerp(pale, Color.White, .7f)
    val surface = if (dark) Color(0xFF1D1E22) else Color.White
    fun tint(amount: Float) = lerp(surface, primary, amount)
    return base.copy(
        primary = primary, onPrimary = if (dark) ink else Color.White,
        primaryContainer = if (dark) ink else paper, onPrimaryContainer = if (dark) paper else ink,
        inversePrimary = if (dark) deep else pale, surfaceTint = primary,
        secondary = primary, onSecondary = if (dark) ink else Color.White,
        secondaryContainer = tint(.13f), onSecondaryContainer = if (dark) paper else ink,
        surface = surface, background = if (dark) Color(0xFF15161A) else tint(.038f),
        surfaceVariant = tint(.09f), surfaceContainerLow = tint(.045f),
        surfaceContainer = tint(.075f), surfaceContainerHigh = tint(.11f),
        surfaceContainerHighest = tint(.15f), outlineVariant = tint(.19f)
    )
}

val MedboxLightExtendedColors = MedboxExtendedColors(
    ok = ToneColors(
        fg = Color(0xFF17603F),
        bg = Color(0xFFE4F5EC),
        border = Color(0xFFB9E2CB)
    ),
    warn = ToneColors(
        fg = Color(0xFF8A4C0D),
        bg = Color(0xFFFDEFDF),
        border = Color(0xFFECC794)
    ),
    danger = ToneColors(
        fg = Color(0xFFA32F38),
        bg = Color(0xFFFDEBEC),
        border = Color(0xFFF0BCC0)
    ),
    info = ToneColors(
        fg = Color(0xFF4348A8),
        bg = Color(0xFFEAEAFB),
        border = Color(0xFFC9CAF1)
    ),
    muted = ToneColors(
        fg = Color(0xFF53615C),
        bg = Color(0xFFEDF1EF),
        border = Color(0xFFE1E8E4)
    ),
    morning = SlotAccentColors(fg = Color(0xFF8A4F0B), bg = Color(0xFFFDF1E2)),
    noon = SlotAccentColors(fg = Color(0xFF1C6F75), bg = Color(0xFFE3F4F5)),
    evening = SlotAccentColors(fg = Color(0xFF4950B8), bg = Color(0xFFECEEFE)),
    bedtime = SlotAccentColors(fg = Color(0xFFA63A48), bg = Color(0xFFFDECEF)),
    primaryPressed = BrandPrimaryPressedLight,
    scrimSolid = Color(0xFF1C1E26)
)

val MedboxDarkExtendedColors = MedboxExtendedColors(
    ok = ToneColors(
        fg = Color(0xFF74D6A2),
        bg = Color(0xFF1B3327),
        border = Color(0xFF2E5B44)
    ),
    warn = ToneColors(
        fg = Color(0xFFFBBF24),
        bg = Color(0xFF352915),
        border = Color(0xFF664C1E)
    ),
    danger = ToneColors(
        fg = Color(0xFFF87171),
        bg = Color(0xFF381F22),
        border = Color(0xFF6D343A)
    ),
    info = ToneColors(
        fg = Color(0xFFA5B4FC),
        bg = Color(0xFF242642),
        border = Color(0xFF43477A)
    ),
    muted = ToneColors(
        fg = Color(0xFFA5B3AE),
        bg = Color(0xFF282E2C),
        border = Color(0xFF3A4641)
    ),
    morning = SlotAccentColors(fg = Color(0xFFF0C082), bg = Color(0xFF332719)),
    noon = SlotAccentColors(fg = Color(0xFF7FD0D5), bg = Color(0xFF1B2F31)),
    evening = SlotAccentColors(fg = Color(0xFFB0B5F5), bg = Color(0xFF252740)),
    bedtime = SlotAccentColors(fg = Color(0xFFF2A7B0), bg = Color(0xFF352024)),
    primaryPressed = BrandPrimaryPressedDark,
    scrimSolid = Color(0xFF000000)
)

internal fun relativeLuminance(color: Color): Double {
    fun linearize(channel: Float): Double {
        val c = channel.toDouble()
        return if (c <= 0.03928) c / 12.92 else ((c + 0.055) / 1.055).pow(2.4)
    }
    return 0.2126 * linearize(color.red) +
        0.7152 * linearize(color.green) +
        0.0722 * linearize(color.blue)
}

internal fun contrastRatio(foreground: Color, background: Color): Double {
    val l1 = relativeLuminance(foreground)
    val l2 = relativeLuminance(background)
    val lighter = max(l1, l2)
    val darker = min(l1, l2)
    return (lighter + 0.05) / (darker + 0.05)
}
