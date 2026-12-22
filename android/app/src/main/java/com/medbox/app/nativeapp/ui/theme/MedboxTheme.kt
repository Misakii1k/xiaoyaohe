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
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.LocalViewConfiguration
import androidx.compose.ui.platform.ViewConfiguration
import androidx.compose.ui.unit.Density
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.DpSize
import androidx.lifecycle.compose.LifecycleResumeEffect
import androidx.compose.runtime.mutableStateOf
import com.medbox.app.nativeapp.data.preferences.AppearancePreference
import com.medbox.app.nativeapp.data.preferences.MotionLevel

val LocalMedboxColors = staticCompositionLocalOf { MedboxLightExtendedColors }
val LocalCareMode = staticCompositionLocalOf { false }
val LocalReducedMotion = staticCompositionLocalOf { false }
private val LocalGentleMotion = staticCompositionLocalOf { false }
private val LocalCompact = staticCompositionLocalOf { false }
val LocalMinTouchTarget = staticCompositionLocalOf { MedboxTouchTargets.Standard }

object MedboxThemeTokens {
    val compact: Boolean
        @Composable
        @ReadOnlyComposable
        get() = LocalCompact.current

    val gentleMotion: Boolean
        @Composable
        @ReadOnlyComposable
        get() = LocalGentleMotion.current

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
    appearance: AppearancePreference = AppearancePreference(),
    content: @Composable () -> Unit
) {
    val context = LocalContext.current
    val systemReduced = remember(context) { mutableStateOf(isSystemReducedMotion(context)) }
    LifecycleResumeEffect(context) {
        systemReduced.value = isSystemReducedMotion(context)
        onPauseOrDispose { }
    }
    val resolvedReducedMotion = systemReduced.value || reducedMotion == true || appearance.motion == MotionLevel.Off

    val colorScheme: ColorScheme = when {
        dynamicColor && Build.VERSION.SDK_INT >= Build.VERSION_CODES.S -> {
            if (darkTheme) dynamicDarkColorScheme(context) else dynamicLightColorScheme(context)
        }
        else -> remember(appearance.accent, darkTheme) { accentScheme(appearance.accent, darkTheme) }
    }

    val extendedColors = if (darkTheme) MedboxDarkExtendedColors else MedboxLightExtendedColors
    val typography = remember(careMode) { medboxTypography(careMode) }
    // Compact mode trims chrome and whitespace, preserving physical text and hit areas.
    val compact = appearance.compact && !careMode
    val scale = if (compact) .93f else 1f
    val original = LocalDensity.current
    val density = remember(original, scale, appearance.text) {
        Density(original.density * scale, original.fontScale * appearance.text.factor / scale)
    }
    val config = LocalViewConfiguration.current
    val adjusted = remember(config, scale) {
        if (!compact) config else object : ViewConfiguration by config {
            override val minimumTouchTargetSize = DpSize(
                config.minimumTouchTargetSize.width / scale,
                config.minimumTouchTargetSize.height / scale
            )
        }
    }
    val minTouchTarget = if (careMode) MedboxTouchTargets.CareMode else MedboxTouchTargets.Standard / scale

    CompositionLocalProvider(
        LocalDensity provides density,
        LocalViewConfiguration provides adjusted,
        LocalCompact provides compact,
        LocalGentleMotion provides (appearance.motion == MotionLevel.Gentle && !resolvedReducedMotion),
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
