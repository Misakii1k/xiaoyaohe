package com.medbox.app.nativeapp.ui.theme

import androidx.compose.material3.Typography
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.sp

private const val CARE_MODE_SCALE = 1.24f

/** Standard mode uses compact captions. Care mode keeps its original, larger scale. */
fun medboxTypography(careMode: Boolean = false): Typography {
    fun scaledSp(standard: Int, careBase: Int) =
        if (careMode) (careBase * CARE_MODE_SCALE).sp else standard.sp

    return Typography(
        displayLarge = TextStyle(
            fontFamily = FontFamily.SansSerif,
            fontWeight = FontWeight.Bold,
            fontSize = scaledSp(30, 32),
            lineHeight = scaledSp(36, 38),
            fontFeatureSettings = "tnum"
        ),
        displaySmall = TextStyle(
            fontWeight = FontWeight.Bold,
            fontSize = scaledSp(30, 36),
            lineHeight = scaledSp(36, 44),
            fontFeatureSettings = "tnum"
        ),
        headlineSmall = TextStyle(
            fontWeight = FontWeight.SemiBold,
            fontSize = scaledSp(20, 24),
            lineHeight = scaledSp(26, 32)
        ),
        headlineLarge = TextStyle(
            fontFamily = FontFamily.SansSerif,
            fontWeight = FontWeight.Bold,
            fontSize = scaledSp(24, 28),
            lineHeight = scaledSp(30, 35),
            fontFeatureSettings = "tnum"
        ),
        headlineMedium = TextStyle(
            fontFamily = FontFamily.SansSerif,
            fontWeight = FontWeight.SemiBold,
            fontSize = scaledSp(22, 24),
            lineHeight = scaledSp(28, 31),
            fontFeatureSettings = "tnum"
        ),
        titleLarge = TextStyle(
            fontFamily = FontFamily.SansSerif,
            fontWeight = FontWeight.SemiBold,
            fontSize = scaledSp(19, 22),
            lineHeight = scaledSp(25, 29)
        ),
        titleMedium = TextStyle(
            fontFamily = FontFamily.SansSerif,
            fontWeight = FontWeight.SemiBold,
            fontSize = scaledSp(16, 18),
            lineHeight = scaledSp(22, 24)
        ),
        titleSmall = TextStyle(
            fontFamily = FontFamily.SansSerif,
            fontWeight = FontWeight.SemiBold,
            fontSize = scaledSp(15, 16),
            lineHeight = scaledSp(20, 22)
        ),
        bodyLarge = TextStyle(
            fontFamily = FontFamily.SansSerif,
            fontWeight = FontWeight.Normal,
            fontSize = scaledSp(15, 16),
            lineHeight = scaledSp(22, 24)
        ),
        bodyMedium = TextStyle(
            fontFamily = FontFamily.SansSerif,
            fontWeight = FontWeight.Normal,
            fontSize = scaledSp(14, 15),
            lineHeight = scaledSp(20, 22)
        ),
        bodySmall = TextStyle(
            fontFamily = FontFamily.SansSerif,
            fontWeight = FontWeight.Normal,
            fontSize = scaledSp(13, 14),
            lineHeight = scaledSp(18, 20)
        ),
        labelLarge = TextStyle(
            fontFamily = FontFamily.SansSerif,
            fontWeight = FontWeight.SemiBold,
            fontSize = scaledSp(14, 15),
            lineHeight = scaledSp(19, 20),
            fontFeatureSettings = "tnum"
        ),
        labelMedium = TextStyle(
            fontFamily = FontFamily.SansSerif,
            fontWeight = FontWeight.Medium,
            fontSize = scaledSp(12, 14),
            lineHeight = scaledSp(17, 19),
            fontFeatureSettings = "tnum"
        ),
        labelSmall = TextStyle(
            fontFamily = FontFamily.SansSerif,
            fontWeight = FontWeight.Medium,
            fontSize = scaledSp(12, 14),
            lineHeight = scaledSp(16, 18),
            fontFeatureSettings = "tnum"
        )
    )
}
