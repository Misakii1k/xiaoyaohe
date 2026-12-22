package com.medbox.app.nativeapp

import android.content.Context
import android.os.Bundle
import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
import androidx.activity.enableEdgeToEdge
import androidx.compose.foundation.isSystemInDarkTheme
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.lifecycle.lifecycleScope
import androidx.lifecycle.repeatOnLifecycle
import com.medbox.app.nativeapp.data.preferences.NativeUserPreferences
import com.medbox.app.nativeapp.data.preferences.ThemePreference
import com.medbox.app.nativeapp.migration.LegacyMigrationState
import com.medbox.app.nativeapp.platform.reminders.NativeNotificationChannels
import com.medbox.app.nativeapp.platform.reminders.PendingAlarmActionReplayer
import com.medbox.app.nativeapp.ui.migration.MigrationStatusScreen
import com.medbox.app.nativeapp.ui.theme.MedboxTheme
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.io.File

/**
 * Official pure native Jetpack Compose launcher Activity for 小药盒 (Phase 9 cutover).
 *
 * Runtime guarantees:
 * - Zero WebView in core launch and daily product flows.
 * - Replays pending lock-screen alarm actions directly into Room and reconciles exact alarms on resume.
 * - Triggers the one-time read-only v1.4.3 IndexedDB importer ONLY when an unmigrated legacy
 *   WebView database is detected on disk after an overwrite upgrade.
 */
class MainActivity : ComponentActivity() {

    private lateinit var container: NativeAppContainer

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        enableEdgeToEdge()
        container = NativeAppContainer.getInstance(applicationContext)
        NativeNotificationChannels.ensureAllChannels(applicationContext)

        setContent {
            val prefs by container.preferencesStore.preferencesFlow
                .collectAsStateWithLifecycle(initialValue = NativeUserPreferences())
            val darkTheme = when (prefs.themePreference) {
                ThemePreference.System -> isSystemInDarkTheme()
                ThemePreference.Light -> false
                ThemePreference.Dark -> true
            }

            LaunchedEffect(darkTheme) {
                androidx.core.view.WindowCompat.getInsetsController(window, window.decorView).apply {
                    isAppearanceLightStatusBars = !darkTheme
                    isAppearanceLightNavigationBars = !darkTheme
                }
            }

            var showAutoMigration by remember { mutableStateOf(false) }
            var migrationGateChecked by remember { mutableStateOf(false) }

            LaunchedEffect(Unit) {
                val shouldMigrate = withContext(Dispatchers.IO) {
                    val snap = container.preferencesStore.snapshot()
                    val hasLegacy = hasLegacyCapacitorDataOnDisk(applicationContext)
                    val emptyNative = container.database.medicationDao().countAll() == 0
                    val hasCompletedAudit = container.database.migrationAuditDao().getLatestCompleted() != null
                    if (snap.legacyMigrationCompleted && (hasCompletedAudit || !emptyNative)) {
                        false
                    } else if (hasLegacy) {
                        emptyNative
                    } else {
                        false
                    }
                }
                showAutoMigration = shouldMigrate
                migrationGateChecked = true
            }

            MedboxTheme(
                darkTheme = darkTheme,
                dynamicColor = prefs.dynamicColorEnabled,
                careMode = prefs.careModeEnabled,
                appearance = prefs.appearance
            ) {
                if (migrationGateChecked && showAutoMigration) {
                    val scope = rememberCoroutineScope()
                    val migrator = remember(container) { container.createLegacyMigrator() }
                    val migrationState by migrator.state.collectAsStateWithLifecycle()

                    LaunchedEffect(migrator) {
                        runCatching { migrator.migrateIfNeeded(forceReRun = false) }
                    }
                    LaunchedEffect(migrationState) {
                        if (migrationState is LegacyMigrationState.Completed) {
                            runCatching { container.alarmScheduler.reconcileFromDatabase() }
                        }
                    }

                    MigrationStatusScreen(
                        state = migrationState,
                        onStartOrRetry = {
                            scope.launch {
                                runCatching { migrator.migrateIfNeeded(forceReRun = true) }
                            }
                        },
                        onContinue = { showAutoMigration = false }
                    )
                } else {
                    if (migrationGateChecked) {
                        LaunchedEffect(container) {
                            lifecycle.repeatOnLifecycle(androidx.lifecycle.Lifecycle.State.STARTED) {
                                com.medbox.app.nativeapp.sync.cloud.CloudAutoSync.run(applicationContext, container)
                            }
                        }
                    }
                    MedboxApp(container = container)
                }
            }
        }
    }

    override fun onResume() {
        super.onResume()
        lifecycleScope.launch {
            runCatching {
                PendingAlarmActionReplayer.replayAll(
                    context = applicationContext,
                    intakeUseCases = container.intakeUseCases,
                    preferencesStore = container.preferencesStore
                )
            }
            runCatching { container.alarmScheduler.reconcileFromDatabase() }
        }
    }

    companion object {
        /**
         * Pure filesystem check (never instantiates WebView) detecting whether an existing v1.4.3
         * Capacitor installation left IndexedDB or SecureStorage data to migrate.
         */
        fun hasLegacyCapacitorDataOnDisk(context: Context): Boolean {
            val baseDir = context.filesDir.parentFile ?: return false
            val candidates = listOf(
                File(baseDir, "app_webview/Default/IndexedDB/https_localhost_0.indexeddb.leveldb"),
                File(baseDir, "app_webview/IndexedDB/https_localhost_0.indexeddb.leveldb"),
                File(baseDir, "shared_prefs/WSSecureStorageSharedPreferences.xml")
            )
            return candidates.any { it.exists() }
        }
    }
}
