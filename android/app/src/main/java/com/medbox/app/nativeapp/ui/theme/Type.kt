package com.medbox.app.nativeapp.ui.theme

import androidx.compose.material3.Typography
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.sp

private const val CARE_MODE_SCALE = 1.24f

/**
 * Typography scale aligned with design/design.md 2.0.0:
 * - Minimum text floor: 14sp across all roles (no 11sp/12sp labels)
 * - Numeric / KPI / timer roles use tabular figures (`tnum`)
 * - Care mode scales body & UI labels proportionally for senior readability
 */
fun medboxTypography(careMode: Boolean = false): Typography {
    val scale = if (careMode) CARE_MODE_SCALE else 1f
    fun scaledSp(base: Float) = (base * scale).sp

    return Typography(
        displayLarge = TextStyle(
            fontFamily = FontFamily.SansSerif,
            fontWeight = FontWeight.Bold,
            fontSize = scaledSp(32f),
            lineHeight = scaledSp(38f),
            fontFeatureSettings = "tnum"
        ),
        headlineLarge = TextStyle(
            fontFamily = FontFamily.SansSerif,
            fontWeight = FontWeight.Bold,
            fontSize = scaledSp(28f),
            lineHeight = scaledSp(35f),
            fontFeatureSettings = "tnum"
        ),
        headlineMedium = TextStyle(
            fontFamily = FontFamily.SansSerif,
            fontWeight = FontWeight.SemiBold,
            fontSize = scaledSp(24f),
            lineHeight = scaledSp(31f),
            fontFeatureSettings = "tnum"
        ),
        titleLarge = TextStyle(
            fontFamily = FontFamily.SansSerif,
            fontWeight = FontWeight.SemiBold,
            fontSize = scaledSp(22f),
            lineHeight = scaledSp(29f)
        ),
        titleMedium = TextStyle(
            fontFamily = FontFamily.SansSerif,
            fontWeight = FontWeight.SemiBold,
            fontSize = scaledSp(18f),
            lineHeight = scaledSp(24f)
        ),
        titleSmall = TextStyle(
            fontFamily = FontFamily.SansSerif,
            fontWeight = FontWeight.SemiBold,
            fontSize = scaledSp(16f),
            lineHeight = scaledSp(22f)
        ),
        bodyLarge = TextStyle(
            fontFamily = FontFamily.SansSerif,
            fontWeight = FontWeight.Normal,
            fontSize = scaledSp(16f),
            lineHeight = scaledSp(24f)
        ),
        bodyMedium = TextStyle(
            fontFamily = FontFamily.SansSerif,
            fontWeight = FontWeight.Normal,
            fontSize = scaledSp(15f),
            lineHeight = scaledSp(22f)
        ),
        bodySmall = TextStyle(
            fontFamily = FontFamily.SansSerif,
            fontWeight = FontWeight.Normal,
            fontSize = scaledSp(14f),
            lineHeight = scaledSp(20f)
        ),
        labelLarge = TextStyle(
            fontFamily = FontFamily.SansSerif,
            fontWeight = FontWeight.SemiBold,
            fontSize = scaledSp(15f),
            lineHeight = scaledSp(20f),
            fontFeatureSettings = "tnum"
        ),
        labelMedium = TextStyle(
            fontFamily = FontFamily.SansSerif,
            fontWeight = FontWeight.Medium,
            fontSize = scaledSp(14f),
            lineHeight = scaledSp(19f),
            fontFeatureSettings = "tnum"
        ),
        labelSmall = TextStyle(
            fontFamily = FontFamily.SansSerif,
            fontWeight = FontWeight.Medium,
            fontSize = scaledSp(14f),
            lineHeight = scaledSp(18f),
            fontFeatureSettings = "tnum"
        )
    )
}
