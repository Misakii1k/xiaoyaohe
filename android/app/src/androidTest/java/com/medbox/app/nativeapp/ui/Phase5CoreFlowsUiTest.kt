package com.medbox.app.nativeapp.ui

import android.content.Context
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.requiredSize
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.wrapContentSize
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.test.assertHeightIsAtLeast
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.assertWidthIsAtLeast
import androidx.compose.ui.test.hasTestTag
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onAllNodesWithTag
import androidx.compose.ui.test.onAllNodesWithText
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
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
import com.medbox.app.nativeapp.data.preferences.InventoryDeductionMode
import com.medbox.app.nativeapp.data.preferences.NativePreferencesStore
import com.medbox.app.nativeapp.domain.schedule.ScheduledReminderAlarm
import com.medbox.app.nativeapp.platform.reminders.AlarmPlatformAdapter
import com.medbox.app.nativeapp.platform.reminders.AlarmScheduler
import com.medbox.app.nativeapp.platform.reminders.ReminderPermissionStatus
import com.medbox.app.nativeapp.ui.theme.MedboxTheme
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.runBlocking
import org.junit.After
import org.junit.Assert.assertEquals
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
class Phase5CoreFlowsUiTest {

    private val composeRule = createComposeRule()

    private val dbCleanupRule = object : TestWatcher() {
        override fun finished(description: Description) {
            if (::db.isInitialized) db.close()
            if (::prefFile.isInitialized) prefFile.delete()
        }
    }

    @get:Rule
    val ruleChain: RuleChain = RuleChain.outerRule(dbCleanupRule).around(composeRule)

    private lateinit var context: Context
    private lateinit var db: MedboxDatabase
    private lateinit var prefFile: File
    private lateinit var container: NativeAppContainer
    private val canceledTags = mutableListOf<String>()

    @Before
    fun setUp() {
        context = ApplicationProvider.getApplicationContext()
        db = Room.inMemoryDatabaseBuilder(context, MedboxDatabase::class.java)
            .allowMainThreadQueries()
            .build()
        prefFile = File(context.cacheDir, "phase5_test_${UUID.randomUUID()}.preferences_pb")
        val dataStore = PreferenceDataStoreFactory.create(
            scope = CoroutineScope(SupervisorJob() + Dispatchers.IO),
            produceFile = { prefFile }
        )
        val prefs = NativePreferencesStore(dataStore)
        runBlocking {
            prefs.setInventoryDeductionMode(InventoryDeductionMode.Intake)
        }
        val fakePlatform = object : AlarmPlatformAdapter {
            override fun ensureChannels() {}
            override fun reconcileAlarms(alarms: List<ScheduledReminderAlarm>) {}
            override fun cancelTag(tag: String) {
                canceledTags.add(tag)
            }
            override fun cancelAll() {}
            override fun cancelActiveAlarmNotifications() {}
            override fun checkPermissions() = ReminderPermissionStatus(true, true, true, true)
        }
        val scheduler = AlarmScheduler(db, prefs, fakePlatform)
        container = NativeAppContainer(
            context = context,
            database = db,
            preferencesStore = prefs,
            alarmScheduler = scheduler
        )
    }

    @After
    fun tearDown() {
        // Closed safely by dbCleanupRule after composeRule disposes all ViewModel scopes.
    }

    @Test
    fun emptyDatabaseShowsAuthenticEmptyStatesWithoutSampleMedications() {
        composeRule.setContent {
            MedboxTheme {
                MedboxApp(container = container)
            }
        }

        composeRule.waitUntil(timeoutMillis = 5_000) {
            composeRule.onAllNodesWithText("药箱里还没有药品").fetchSemanticsNodes().isNotEmpty()
        }
        composeRule.onNodeWithTag("today_empty_state").assertIsDisplayed()
        composeRule.onNodeWithTag("nav_tab_meds").performClick()
        composeRule.waitUntil(timeoutMillis = 5_000) {
            composeRule.onAllNodesWithText("药箱还是空的").fetchSemanticsNodes().isNotEmpty()
        }
        composeRule.onNodeWithTag("meds_empty_state").assertIsDisplayed()
        assertEquals(0, runBlocking { db.medicationDao().listActive().size })
    }

    @Test
    fun addEditCheckInUndoAndBatchDeleteRestorePersistInRealRoom() {
        composeRule.setContent {
            MedboxTheme {
                MedboxApp(container = container)
            }
        }

        composeRule.waitUntil(timeoutMillis = 5_000) {
            composeRule.onAllNodesWithText("添加药品").fetchSemanticsNodes().isNotEmpty()
        }
        // Step 1 -> Create medication from Today empty CTA
        composeRule.onNodeWithText("添加药品").performClick()
        composeRule.onNodeWithTag("med_edit_name_input").performTextInput("氨氯地平片")
        composeRule.onNodeWithTag("med_edit_dosage_input").performTextInput("5mg × 28片")
        composeRule.onNodeWithTag("med_edit_next_btn").performClick()

        // Step 2 -> Keep default Morning slot + 1片 structured dose
        composeRule.onNodeWithTag("med_edit_slot_morning").assertIsDisplayed()
        composeRule.onNodeWithTag("med_edit_next_btn").performClick()

        // Step 3 -> Save medication
        composeRule.onNodeWithTag("med_edit_save_btn").performClick()

        // Back on Today: real scheduled dose should appear
        composeRule.waitUntil(timeoutMillis = 5_000) {
            composeRule.onAllNodesWithText("氨氯地平片").fetchSemanticsNodes().isNotEmpty()
        }
        val activeMeds = runBlocking { db.medicationDao().listActive() }
        assertEquals(1, activeMeds.size)
        val medId = activeMeds.first().id

        // Pause auto-advance so the 5s undo window doesn't fast-forward while Room IO completes
        composeRule.mainClock.autoAdvance = false
        composeRule.onNodeWithText("已服").performClick()
        composeRule.waitUntil(timeoutMillis = 5_000) {
            composeRule.mainClock.advanceTimeByFrame()
            composeRule.onAllNodesWithText("撤销").fetchSemanticsNodes().isNotEmpty()
        }
        composeRule.onNodeWithText("撤销").assertIsDisplayed()
        composeRule.onNodeWithText("撤销").assertHeightIsAtLeast(48.dp)
        assertTrue(canceledTags.isNotEmpty())

        // Undo intake and verify log reverted
        composeRule.onNodeWithText("撤销").performClick()
        composeRule.mainClock.autoAdvance = true
        composeRule.waitUntil(timeoutMillis = 5_000) {
            runBlocking { db.intakeLogDao().listAll().none { !it.deleted && it.status == "taken" } }
        }

        // Navigate to Medications tab, verify card, edit, and batch soft-delete + undo restore
        composeRule.onNodeWithTag("nav_tab_meds").performClick()
        composeRule.waitUntil(timeoutMillis = 5_000) {
            composeRule.onAllNodesWithText("氨氯地平片").fetchSemanticsNodes().isNotEmpty()
        }
        composeRule.onNodeWithTag("med_card_$medId").performClick()
        composeRule.waitUntil(timeoutMillis = 5_000) {
            composeRule.onAllNodesWithText("编辑药品").fetchSemanticsNodes().isNotEmpty()
        }
        composeRule.onNodeWithTag("med_edit_name_input").performTextReplacement("苯磺酸氨氯地平片")
        composeRule.waitForIdle()
        composeRule.onNodeWithTag("med_edit_next_btn").performClick()
        composeRule.waitForIdle()
        composeRule.onNodeWithTag("med_edit_next_btn").performClick()
        composeRule.waitUntil(timeoutMillis = 5_000) {
            composeRule.onAllNodesWithTag("med_edit_save_btn").fetchSemanticsNodes().isNotEmpty()
        }
        composeRule.onNodeWithTag("med_edit_save_btn").performClick()

        composeRule.waitUntil(timeoutMillis = 5_000) {
            composeRule.onAllNodesWithText("苯磺酸氨氯地平片").fetchSemanticsNodes().isNotEmpty()
        }
        assertEquals("苯磺酸氨氯地平片", runBlocking { db.medicationDao().getById(medId)?.name })

        // Batch select and soft-delete with confirmation dialog, then restore via Undo
        composeRule.onNodeWithTag("meds_batch_toggle_btn").performClick()
        composeRule.waitUntil(timeoutMillis = 5_000) {
            composeRule.onAllNodesWithText("已选择 0 款药品").fetchSemanticsNodes().isNotEmpty()
        }
        composeRule.onNodeWithTag("med_card_$medId").performClick()
        composeRule.waitUntil(timeoutMillis = 5_000) {
            composeRule.onAllNodesWithText("已选择 1 款药品").fetchSemanticsNodes().isNotEmpty()
        }
        composeRule.onNodeWithTag("meds_batch_delete_btn").performClick()
        composeRule.waitUntil(timeoutMillis = 5_000) {
            composeRule.onAllNodesWithText("确认移出").fetchSemanticsNodes().isNotEmpty()
        }
        composeRule.mainClock.autoAdvance = false
        composeRule.onNodeWithTag("dialog_confirm_btn").performClick()
        composeRule.waitUntil(timeoutMillis = 5_000) {
            composeRule.mainClock.advanceTimeByFrame()
            composeRule.onAllNodesWithText("撤销").fetchSemanticsNodes().isNotEmpty()
        }
        composeRule.onNodeWithText("撤销").assertIsDisplayed()
        composeRule.onNodeWithText("撤销").performClick()
        composeRule.mainClock.autoAdvance = true

        composeRule.waitUntil(timeoutMillis = 5_000) {
            runBlocking { db.medicationDao().listActive().size == 1 }
        }
        assertEquals("苯磺酸氨氯地平片", runBlocking { db.medicationDao().listActive().first().name })
    }

    @Test
    fun adaptiveNavigationSwitchesToRailOnWideTabletViewport() {
        composeRule.setContent {
            MedboxTheme(darkTheme = true, careMode = true) {
                // Anchor wide tablet viewport at TopStart so the left NavigationRail stays visible
                // even when executed on a narrow portrait phone display.
                Box(
                    modifier = Modifier
                        .fillMaxSize()
                        .wrapContentSize(align = Alignment.TopStart, unbounded = true)
                        .requiredSize(width = 840.dp, height = 600.dp)
                ) {
                    MedboxApp(container = container)
                }
            }
        }

        composeRule.onNodeWithTag("medbox_nav_rail").assertIsDisplayed()
    }

    @Test
    fun careModeAndDarkThemeHonor52dpTouchTargetsOnPhoneViewport() {
        composeRule.setContent {
            MedboxTheme(darkTheme = true, careMode = true) {
                MedboxApp(container = container)
            }
        }

        composeRule.onNodeWithTag("medbox_bottom_nav").assertIsDisplayed()
        composeRule.onNodeWithTag("topbar_ai_pill")
            .assertIsDisplayed()
            .assertHeightIsAtLeast(52.dp)
            .assertWidthIsAtLeast(52.dp)
    }

    @Test
    fun narrow320dpViewportRendersPrimaryShellWithoutCrashing() {
        composeRule.setContent {
            MedboxTheme(darkTheme = false, careMode = true) {
                Box(modifier = Modifier.size(width = 320.dp, height = 568.dp)) {
                    MedboxApp(container = container)
                }
            }
        }

        composeRule.onNodeWithTag("medbox_bottom_nav").assertIsDisplayed()
        composeRule.onNodeWithTag("today_heading").assertIsDisplayed()
    }
}
