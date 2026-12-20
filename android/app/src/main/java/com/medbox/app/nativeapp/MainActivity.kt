package com.medbox.app.nativeapp

import android.os.Bundle
import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
import androidx.activity.enableEdgeToEdge
import androidx.compose.foundation.isSystemInDarkTheme
import androidx.compose.runtime.getValue
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.medbox.app.nativeapp.data.preferences.NativeUserPreferences
import com.medbox.app.nativeapp.data.preferences.ThemePreference
import com.medbox.app.nativeapp.ui.theme.MedboxTheme

/**
 * Pure native Jetpack Compose host Activity (Phase 5+).
 * Remains non-launcher (`android:exported="false"`) until Phase 9 cutover gates pass.
 */
class MainActivity : ComponentActivity() {
    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        enableEdgeToEdge()
        val container = NativeAppContainer.getInstance(applicationContext)

        setContent {
            val prefs by container.preferencesStore.preferencesFlow
                .collectAsStateWithLifecycle(initialValue = NativeUserPreferences())
            val darkTheme = when (prefs.themePreference) {
                ThemePreference.System -> isSystemInDarkTheme()
                ThemePreference.Light -> false
                ThemePreference.Dark -> true
            }
            MedboxTheme(
                darkTheme = darkTheme,
                dynamicColor = prefs.dynamicColorEnabled,
                careMode = prefs.careModeEnabled
            ) {
                MedboxApp(container = container)
            }
        }
    }
}
