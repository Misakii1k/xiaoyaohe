package com.medbox.app.nativeapp.ui

import android.app.NotificationManager
import android.content.Context
import android.os.Build
import androidx.compose.ui.test.assertHeightIsAtLeast
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onAllNodesWithTag
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performScrollTo
import androidx.compose.ui.test.performTextInput
import androidx.compose.ui.test.performTextReplacement
import androidx.compose.ui.unit.dp
import androidx.datastore.preferences.core.PreferenceDataStoreFactory
import androidx.room.Room
import androidx.test.core.app.ApplicationProvider
import androidx.test.ext.junit.runners.AndroidJUnit4
import com.medbox.app.nativeapp.MedboxApp
import com.medbox.app.nativeapp.NativeAppContainer
import com.medbox.app.nativeapp.data.MedboxDatabase
import com.medbox.app.nativeapp.data.preferences.NativePreferencesStore
import com.medbox.app.nativeapp.data.preferences.ThemePreference
import com.medbox.app.nativeapp.data.security.AndroidKeystoreSecretCipher
import com.medbox.app.nativeapp.data.security.NativeSecretStore
import com.medbox.app.nativeapp.domain.schedule.ScheduledReminderAlarm
import com.medbox.app.nativeapp.platform.reminders.AlarmPlatformAdapter
import com.medbox.app.nativeapp.platform.reminders.AlarmScheduler
import com.medbox.app.nativeapp.platform.reminders.NativeNotificationChannels
import com.medbox.app.nativeapp.platform.reminders.ReminderPermissionStatus
import com.medbox.app.nativeapp.ui.settings.SettingsViewModel
import com.medbox.app.nativeapp.ui.theme.MedboxTheme
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.runBlocking
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.rules.RuleChain
import org.junit.rules.TestWatcher
import org.junit.runner.Description
import org.junit.runner.RunWith
import java.io.File
import java.util.UUID

@RunWith(AndroidJUnit4::class)
class Phase7SettingsAndPermissionsUiTest {

    private val composeRule = createComposeRule()

    private val dbCleanupRule = object : TestWatcher() {
        override fun finished(description: Description) {
            if (::db.isInitialized) db.close()
            if (::prefFile.isInitialized) prefFile.delete()
            if (::secretDir.isInitialized) secretDir.deleteRecursively()
        }
    }

    @get:Rule
    val ruleChain: RuleChain = RuleChain.outerRule(dbCleanupRule).around(composeRule)

    private lateinit var context: Context
    private lateinit var db: MedboxDatabase
    private lateinit var prefFile: File
    private lateinit var secretDir: File
    private lateinit var container: NativeAppContainer

    @Before
    fun setUp() {
        context = ApplicationProvider.getApplicationContext()
        db = Room.inMemoryDatabaseBuilder(context, MedboxDatabase::class.java)
            .allowMainThreadQueries()
            .build()
        prefFile = File(context.cacheDir, "phase7_prefs_${UUID.randomUUID()}.preferences_pb")
        secretDir = File(context.cacheDir, "phase7_secrets_${UUID.randomUUID()}").apply { mkdirs() }
        val dataStore = PreferenceDataStoreFactory.create(
            scope = CoroutineScope(SupervisorJob() + Dispatchers.IO),
            produceFile = { prefFile }
        )
        val prefs = NativePreferencesStore(dataStore)
        val secretStore = NativeSecretStore(secretDir, AndroidKeystoreSecretCipher())
        val fakePlatform = object : AlarmPlatformAdapter {
            override fun ensureChannels() {
                NativeNotificationChannels.ensureAllChannels(context)
            }
            override fun reconcileAlarms(alarms: List<ScheduledReminderAlarm>) {}
            override fun cancelTag(tag: String) {}
            override fun cancelAll() {}
            override fun cancelActiveAlarmNotifications() {}
            override fun checkPermissions() = ReminderPermissionStatus(true, true, true, false)
        }
        val scheduler = AlarmScheduler(db, prefs, fakePlatform)
        container = NativeAppContainer(
            context = context,
            database = db,
            preferencesStore = prefs,
            secretStore = secretStore,
            alarmScheduler = scheduler
        )
    }

    @After
    fun tearDown() {
        // Closed safely by dbCleanupRule after composeRule disposes all ViewModel scopes.
    }

    @Test
    fun checkReminderAndPairingEntrances() {
        composeRule.setContent { MedboxTheme { MedboxApp(container = container) } }
        composeRule.onNodeWithTag("nav_tab_settings").performClick()
        fun awaitTag(tag: String) {
            composeRule.waitUntil(6000) { composeRule.onAllNodesWithTag(tag).fetchSemanticsNodes().isNotEmpty() }
            composeRule.onNodeWithTag(tag).performScrollTo().assertIsDisplayed()
        }
        for ((row, action) in listOf("reminders" to "reminders_test_strong",
            "cloud" to "cloud_qr_btn", "sync" to "lan_qr_scan")) {
            val tag = "settings_row_" + row
            awaitTag(tag)
            composeRule.onNodeWithTag(tag).performClick()
            awaitTag(action)
            if (row == "sync") awaitTag("lan_qr_host")
            composeRule.onNodeWithTag("settings_subpage_back_btn").performClick()
        }
    }

    @Test
    fun settingsSubpagesPersistPreferencesAndKeepAiKeysInKeystoreOnly() {
        val secretToken = "sk-phase7-keystore-only-987654321"

        composeRule.setContent {
            MedboxTheme {
                MedboxApp(container = container)
            }
        }

        // Open Settings tab and verify >= 48dp touch targets
        composeRule.onNodeWithTag("nav_tab_settings").performClick()
        composeRule.waitUntil(timeoutMillis = 5_000) {
            composeRule.onAllNodesWithTag("settings_home_screen").fetchSemanticsNodes().isNotEmpty()
        }
        composeRule.onNodeWithTag("settings_row_reminders").assertHeightIsAtLeast(48.dp)
        composeRule.onNodeWithTag("settings_row_appearance").assertHeightIsAtLeast(48.dp)

        // 1. Edit profile nickname -> verify persisted in DataStore
        composeRule.onNodeWithTag("settings_profile_card").performClick()
        composeRule.waitUntil(timeoutMillis = 5_000) {
            composeRule.onAllNodesWithTag("profile_name_input").fetchSemanticsNodes().isNotEmpty()
        }
        composeRule.onNodeWithTag("profile_name_input").performTextReplacement("张阿姨")
        composeRule.onNodeWithTag("profile_save_btn").performClick()
        composeRule.waitUntil(timeoutMillis = 5_000) {
            runBlocking { container.preferencesStore.snapshot().userProfileName == "张阿姨" }
        }

        // 2. Appearance subpage -> enable Dark theme & Care mode
        composeRule.onNodeWithTag("settings_row_appearance").performClick()
        composeRule.waitUntil(timeoutMillis = 5_000) {
            composeRule.onAllNodesWithTag("subpage_appearance").fetchSemanticsNodes().isNotEmpty()
        }
        composeRule.onNodeWithTag("appearance_theme_seg_2").performClick()
        composeRule.onNodeWithTag("appearance_care_switch").performClick()
        composeRule.waitUntil(timeoutMillis = 5_000) {
            val snap = runBlocking { container.preferencesStore.snapshot() }
            snap.themePreference == ThemePreference.Dark && snap.careModeEnabled
        }
        composeRule.onNodeWithTag("settings_subpage_back_btn").performClick()

        // 3. AI subpage -> save API key into hardware Android Keystore
        composeRule.onNodeWithTag("settings_row_ai").performScrollTo().performClick()
        composeRule.waitUntil(timeoutMillis = 5_000) {
            composeRule.onAllNodesWithTag("subpage_ai").fetchSemanticsNodes().isNotEmpty()
        }
        composeRule.onNodeWithTag("ai_base_url_input").performTextReplacement("https://api.example.com/v1")
        composeRule.onNodeWithTag("ai_model_input").performTextReplacement("gpt-4o-mini")
        composeRule.onNodeWithTag("ai_key_input").performTextInput(secretToken)
        composeRule.onNodeWithTag("ai_save_config_btn").performScrollTo().performClick()

        composeRule.waitUntil(timeoutMillis = 5_000) {
            val stored = container.secretStore.get(com.medbox.app.nativeapp.ui.settings.AiProviders.STORAGE_KEY)
            stored != null && secretToken in stored
        }
        // Assert secret NEVER enters DataStore plaintext file
        val rawPrefsText = prefFile.readText(Charsets.ISO_8859_1)
        assertFalse("Secret must never appear in DataStore file", rawPrefsText.contains(secretToken))
        composeRule.onNodeWithTag("settings_subpage_back_btn").performClick()

        // 4. Verify sanitized diagnostics report never leaks secret
        val report = runBlocking {
            container.securityAndStorageService.buildSanitizedDiagnosticsReport(
                permissions = ReminderPermissionStatus(true, true, true, false),
                batteryWhitelist = true
            )
        }
        assertFalse("Diagnostics report must never leak API secret", report.contains(secretToken))
        assertTrue(report.contains("不含密钥或令牌"))
    }

    @Test
    fun realAndroidNotificationChannelsEnforceSilentUpdateAndHighPriorityAlarm() {
        val snap = container.securityAndStorageService.inspectNotificationChannels()
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
            assertTrue("Update channel must be silent IMPORTANCE_LOW", snap.updateChannelSilentVerified)
            assertEquals(NotificationManager.IMPORTANCE_LOW, snap.updateChannelImportance)
            assertEquals(NotificationManager.IMPORTANCE_HIGH, snap.alarmChannelImportance)
        }
    }
}
