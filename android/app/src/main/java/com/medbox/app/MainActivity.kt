package com.medbox.app

import android.content.Intent
import android.os.Build
import android.os.Bundle
import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
import androidx.activity.enableEdgeToEdge
import androidx.core.splashscreen.SplashScreen.Companion.installSplashScreen
import com.medbox.app.ui.MedboxApp

/**
 * 小药盒 1.5.0 纯原生 Android 入口（彻底告别 Capacitor WebView，直启 Jetpack Compose + M3 Expressive）。
 */
class MainActivity : ComponentActivity() {

    override fun onCreate(savedInstanceState: Bundle?) {
        installSplashScreen()
        enableEdgeToEdge()
        super.onCreate(savedInstanceState)

        setContent {
            MedboxApp()
        }

        startKeepAlive()
    }

    private fun startKeepAlive() {
        try {
            val service = Intent(this, KeepAliveService::class.java)
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
                startForegroundService(service)
            } else {
                startService(service)
            }
        } catch (_: Throwable) {
            // 部分机型受限启动失败不影响主流程
        }
    }
}
