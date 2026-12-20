package com.medbox.app.nativeapp.ui.theme

import android.content.Context
import android.os.Build
import android.provider.Settings
import androidx.compose.foundation.isSystemInDarkTheme
import androidx.compose.material3.ColorScheme
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.dynamicDarkColorScheme
import androidx.compose.material3.dynamicLightColorScheme
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.ReadOnlyComposable
import androidx.compose.runtime.remember
import androidx.compose.runtime.staticCompositionLocalOf
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.unit.Dp

val LocalMedboxColors = staticCompositionLocalOf { MedboxLightExtendedColors }
val LocalCareMode = staticCompositionLocalOf { false }
val LocalReducedMotion = staticCompositionLocalOf { false }
val LocalMinTouchTarget = staticCompositionLocalOf { MedboxTouchTargets.Standard }

object MedboxThemeTokens {
    val extendedColors: MedboxExtendedColors
        @Composable
        @ReadOnlyComposable
        get() = LocalMedboxColors.current

    val careMode: Boolean
        @Composable
        @ReadOnlyComposable
        get() = LocalCareMode.current

    val reducedMotion: Boolean
        @Composable
        @ReadOnlyComposable
        get() = LocalReducedMotion.current

    val minTouchTarget: Dp
        @Composable
        @ReadOnlyComposable
        get() = LocalMinTouchTarget.current
}

fun isSystemReducedMotion(context: Context): Boolean {
    return runCatching {
        Settings.Global.getFloat(
            context.contentResolver,
            Settings.Global.ANIMATOR_DURATION_SCALE,
            1f
        ) == 0f
    }.getOrDefault(false)
}

@Composable
fun MedboxTheme(
    darkTheme: Boolean = isSystemInDarkTheme(),
    dynamicColor: Boolean = false,
    careMode: Boolean = false,
    reducedMotion: Boolean? = null,
    content: @Composable () -> Unit
) {
    val context = LocalContext.current
    val resolvedReducedMotion = reducedMotion ?: remember(context) { isSystemReducedMotion(context) }

    val colorScheme: ColorScheme = when {
        dynamicColor && Build.VERSION.SDK_INT >= Build.VERSION_CODES.S -> {
            if (darkTheme) dynamicDarkColorScheme(context) else dynamicLightColorScheme(context)
        }
        darkTheme -> MedboxDarkColorScheme
        else -> MedboxLightColorScheme
    }

    val extendedColors = if (darkTheme) MedboxDarkExtendedColors else MedboxLightExtendedColors
    val typography = remember(careMode) { medboxTypography(careMode) }
    val minTouchTarget = if (careMode) MedboxTouchTargets.CareMode else MedboxTouchTargets.Standard

    CompositionLocalProvider(
        LocalMedboxColors provides extendedColors,
        LocalCareMode provides careMode,
        LocalReducedMotion provides resolvedReducedMotion,
        LocalMinTouchTarget provides minTouchTarget
    ) {
        MaterialTheme(
            colorScheme = colorScheme,
            shapes = MedboxShapes,
            typography = typography,
            content = content
        )
    }
}
