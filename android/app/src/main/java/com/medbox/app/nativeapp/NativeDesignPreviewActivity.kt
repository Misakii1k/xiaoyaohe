package com.medbox.app.nativeapp

import android.os.Bundle
import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
import androidx.activity.enableEdgeToEdge
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import com.medbox.app.nativeapp.ui.components.MedboxDesignSystemShowcase

/**
 * Non-launcher native preview/test host used during Phase 1–4 before production cutover.
 * Does not replace Capacitor MainActivity until all business and migration gates pass.
 */
class NativeDesignPreviewActivity : ComponentActivity() {
    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        enableEdgeToEdge()
        setContent {
            var darkTheme by rememberSaveable { mutableStateOf(false) }
            var dynamicColor by rememberSaveable { mutableStateOf(false) }
            var careMode by rememberSaveable { mutableStateOf(false) }

            MedboxDesignSystemShowcase(
                darkTheme = darkTheme,
                dynamicColor = dynamicColor,
                careMode = careMode,
                onToggleDarkTheme = { darkTheme = !darkTheme },
                onToggleDynamicColor = { dynamicColor = !dynamicColor },
                onToggleCareMode = { careMode = !careMode }
            )
        }
    }
}
