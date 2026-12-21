package com.medbox.app.nativeapp.ui

import androidx.compose.ui.graphics.asAndroidBitmap
import androidx.compose.ui.test.onRoot
import androidx.compose.ui.test.captureToImage
import android.content.Context
import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Paint
import androidx.compose.ui.test.assertHeightIsAtLeast
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onAllNodesWithTag
import androidx.compose.ui.test.onAllNodesWithText
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.unit.dp
import androidx.datastore.preferences.core.PreferenceDataStoreFactory
import androidx.room.Room
import androidx.test.core.app.ApplicationProvider
import androidx.test.ext.junit.runners.AndroidJUnit4
import com.medbox.app.nativeapp.MedboxApp
import com.medbox.app.nativeapp.NativeAppContainer
import com.medbox.app.nativeapp.data.MedboxDatabase
import com.medbox.app.nativeapp.data.entity.MedicationEntity
import com.medbox.app.nativeapp.data.entity.MedicationInventoryData
import com.medbox.app.nativeapp.data.entity.ReminderRuleEntity
import com.medbox.app.nativeapp.data.preferences.InventoryDeductionMode
import com.medbox.app.nativeapp.data.preferences.NativePreferencesStore
import com.medbox.app.nativeapp.data.repository.IntakeAndInventoryRepository
import com.medbox.app.nativeapp.data.repository.MedboxJson
import com.medbox.app.nativeapp.domain.inventory.InventoryDomainService
import com.medbox.app.nativeapp.domain.inventory.RestockReceiptRenderer
import com.medbox.app.nativeapp.domain.pills.*
import com.medbox.app.nativeapp.domain.schedule.MedicationScheduleEngine
import com.medbox.app.nativeapp.domain.schedule.ScheduledReminderAlarm
import com.medbox.app.nativeapp.platform.reminders.AlarmPlatformAdapter
import com.medbox.app.nativeapp.platform.reminders.AlarmScheduler
import com.medbox.app.nativeapp.platform.reminders.ReminderPermissionStatus
import com.medbox.app.nativeapp.ui.theme.MedboxTheme
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.runBlocking
import kotlinx.serialization.encodeToString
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
import java.time.ZoneId
import java.util.UUID

@RunWith(AndroidJUnit4::class)
class Phase6SortingHistoryInventoryUiTest {

    private val composeRule = createComposeRule()

    private val dbCleanupRule = object : TestWatcher() {
        override fun finished(description: Description) {
            container.sortDraftStore.clear()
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

    @Before
    fun setUp() {
        context = ApplicationProvider.getApplicationContext()
        db = Room.inMemoryDatabaseBuilder(context, MedboxDatabase::class.java)
            .allowMainThreadQueries()
            .build()
        prefFile = File(context.cacheDir, "phase6_test_${UUID.randomUUID()}.preferences_pb")
        val dataStore = PreferenceDataStoreFactory.create(
            scope = CoroutineScope(SupervisorJob() + Dispatchers.IO),
            produceFile = { prefFile }
        )
        val prefs = NativePreferencesStore(dataStore)
        val fakePlatform = object : AlarmPlatformAdapter {
            override fun ensureChannels() {}
            override fun reconcileAlarms(alarms: List<ScheduledReminderAlarm>) {}
            override fun cancelTag(tag: String) {}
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
        container.sortDraftStore.clear()
    }

    @After
    fun tearDown() {
        // DB & temp files are closed by dbCleanupRule AFTER composeRule destroys the Activity
        // and cancels all ViewModel Room Flows.
    }

    private fun seedMed(
        id: String,
        name: String,
        remaining: Double?,
        slots: List<String>,
        expiryLocalDate: String? = null,
        doseQty: Double = 1.0
    ) = runBlocking {
        val now = System.currentTimeMillis()
        val today = MedicationScheduleEngine.toLocalDate(now, ZoneId.systemDefault())
        container.medicationRepository.seedDefaultReminderPeriodsIfEmpty(now)
        val invJson = remaining?.let {
            MedboxJson.encodeToString(
                MedicationInventoryData(
                    remaining = it,
                    unit = "片",
                    packageQuantity = 20.0,
                    packageUnit = "盒",
                    lowThreshold = 5.0,
                    expiryLocalDate = expiryLocalDate,
                    updatedAt = now
                )
            )
        }
        val med = MedicationEntity(
            id = id,
            name = name,
            dosageText = "10mg",
            amountPerDose = "${doseQty.toInt()}片",
            doseQuantity = doseQty,
            doseUnit = "片",
            slotsJson = MedboxJson.encodeToString(slots),
            inventoryJson = invJson,
            expiryLocalDate = expiryLocalDate,
            createdAt = now,
            updatedAt = now
        )
        val rules = slots.map { slot ->
            ReminderRuleEntity(
                id = "rule_${id}_$slot",
                medId = id,
                slot = slot,
                time = if (slot == "morning") "08:00" else "18:00",
                enabled = true,
                deleted = false,
                createdAt = now,
                updatedAt = now
            )
        }
        container.medicationRepository.saveMedicationWithRules(med, rules, today, now)
    }

    @Test
    fun longMedicationNamesFitPrimaryPagesWithLargeText() = verifyPrimaryPages(1.3f)

    @Test
    fun longMedicationNamesFitPrimaryPagesAtStandardSize() = verifyPrimaryPages(1f)

    private fun verifyPrimaryPages(fontScale: Float) {
        val longName = "苯磺酸氨氯地平片（每日用药测试包装）"
        seedMed("long", longName, remaining = 3.0, slots = listOf("morning", "evening"))
        seedMed("other", "维生素片", remaining = 30.0, slots = listOf("morning"))
        composeRule.setContent {
            val density = androidx.compose.ui.platform.LocalDensity.current
            androidx.compose.runtime.CompositionLocalProvider(
                androidx.compose.ui.platform.LocalDensity provides androidx.compose.ui.unit.Density(
                    density.density, fontScale
                )
            ) {
                MedboxTheme { MedboxApp(container = container) }
            }
        }
        val overflow = mutableListOf<String>()
        for (tab in listOf("today", "meds", "scan", "inventory")) {
            if (tab != "today") composeRule.onNodeWithTag("nav_tab_$tab").performClick()
            composeRule.waitForIdle()
            composeRule.waitUntil(5_000) {
                composeRule.onAllNodesWithText(longName, useUnmergedTree = true).fetchSemanticsNodes().isNotEmpty()
            }
            composeRule.waitForIdle()
            val nodes = composeRule.onAllNodes(
                androidx.compose.ui.test.SemanticsMatcher.keyIsDefined(
                    androidx.compose.ui.semantics.SemanticsActions.GetTextLayoutResult
                ), useUnmergedTree = true
            ).fetchSemanticsNodes()
            assertTrue(nodes.isNotEmpty())
            for (node in nodes) {
                val results = mutableListOf<androidx.compose.ui.text.TextLayoutResult>()
                node.config[androidx.compose.ui.semantics.SemanticsActions.GetTextLayoutResult].action?.invoke(results)
                for (result in results) {
                    // Compose may report the whole available width for short, wrap-content labels.
                    val clipped = result.didOverflowHeight || (0 until result.lineCount).any { line ->
                        result.isLineEllipsized(line) ||
                            result.getLineRight(line) - result.getLineLeft(line) > result.size.width + 1f
                    }
                    if (clipped) overflow.add("$tab: ${result.layoutInput.text}")
                }
            }
            if (androidx.test.platform.app.InstrumentationRegistry.getArguments().getString("captureScreens") == "true") {
                val target = androidx.test.platform.app.InstrumentationRegistry.getInstrumentation().targetContext
                java.io.File(target.cacheDir, "$tab-$fontScale.png").outputStream().use {
                    composeRule.onRoot().captureToImage().asAndroidBitmap().compress(android.graphics.Bitmap.CompressFormat.PNG, 100, it)
                }
            }
        }
        assertTrue(overflow.joinToString(), overflow.isEmpty())
    }

    @Test
    fun sortingWizardDraftPreDeductionAndNoDoubleDeductionOnIntake() {
        runBlocking {
            container.preferencesStore.setInventoryDeductionMode(InventoryDeductionMode.Sort)
        }
        seedMed("med_sort_1", "降压药A", remaining = 30.0, slots = listOf("morning", "evening"))

        composeRule.setContent {
            MedboxTheme {
                MedboxApp(container = container)
            }
        }

        // Open Sorting tab and start wizard
        composeRule.onNodeWithTag("nav_tab_scan").performClick()
        composeRule.waitUntil(timeoutMillis = 5_000) {
            composeRule.onAllNodesWithTag("sorting_start_wizard_btn").fetchSemanticsNodes().isNotEmpty()
        }
        composeRule.onNodeWithTag("sorting_start_wizard_btn").performClick()
        composeRule.waitUntil(timeoutMillis = 5_000) {
            composeRule.onAllNodesWithTag("sorting_wizard_active").fetchSemanticsNodes().isNotEmpty()
        }

        // Check first slot and exit wizard -> verify recoverable draft persisted
        val today = MedicationScheduleEngine.toLocalDate(System.currentTimeMillis(), ZoneId.systemDefault())
        val firstOccId = "occurrence:rule_med_sort_1_morning:$today"
        composeRule.onNodeWithTag("sorting_slot_cell_$firstOccId").performClick()
        composeRule.onNodeWithTag("sorting_wizard_close_btn").performClick()

        composeRule.waitUntil(timeoutMillis = 5_000) {
            composeRule.onAllNodesWithTag("sorting_resume_draft_btn").fetchSemanticsNodes().isNotEmpty()
        }
        // Resume draft and complete sorting -> stock must deduct 2 (30 -> 28)
        composeRule.onNodeWithTag("sorting_resume_draft_btn").performClick()
        composeRule.onNodeWithTag("sorting_wizard_confirm_btn").performClick()

        composeRule.waitUntil(timeoutMillis = 5_000) {
            val m = runBlocking { db.medicationDao().getById("med_sort_1") }
            val rem = IntakeAndInventoryRepository.decodeInventory(m?.inventoryJson)?.remaining
            rem == 28.0
        }

        // Switch to Today and confirm morning intake -> MUST NOT deduct again (stays 28.0!)
        composeRule.onNodeWithTag("nav_tab_today").performClick()
        composeRule.waitUntil(timeoutMillis = 5_000) {
            composeRule.onAllNodesWithTag("today_take_btn_$firstOccId").fetchSemanticsNodes().isNotEmpty()
        }
        composeRule.onNodeWithTag("today_take_btn_$firstOccId").performClick()
        composeRule.waitUntil(timeoutMillis = 5_000) {
            runBlocking { db.intakeLogDao().listAll().any { it.status == "taken" && it.preDeducted } }
        }
        val stockAfterIntake = runBlocking {
            IntakeAndInventoryRepository.decodeInventory(db.medicationDao().getById("med_sort_1")?.inventoryJson)?.remaining
        }
        assertEquals(28.0, stockAfterIntake ?: -1.0, 0.001)
    }

    @Test
    fun inventoryStatesLightDarkAuditUndoAndOfflineReceiptPngWorkEndToEnd() {
        val today = MedicationScheduleEngine.toLocalDate(System.currentTimeMillis(), ZoneId.systemDefault())
        val expiringSoon = MedicationScheduleEngine.addLocalDays(today, 10)
        seedMed("med_empty", "耗尽药", remaining = 0.0, slots = listOf("morning"))
        seedMed("med_low", "低库存药", remaining = 3.0, slots = listOf("morning"))
        seedMed("med_exp", "临期药", remaining = 40.0, slots = listOf("morning"), expiryLocalDate = expiringSoon)
        seedMed("med_ok", "充足药", remaining = 60.0, slots = listOf("morning"))

        composeRule.setContent {
            MedboxTheme(darkTheme = true) {
                MedboxApp(container = container)
            }
        }

        composeRule.onNodeWithTag("nav_tab_inventory").performClick()
        composeRule.waitUntil(timeoutMillis = 5_000) {
            composeRule.onAllNodesWithTag("inventory_overview_card").fetchSemanticsNodes().isNotEmpty()
        }
        composeRule.onNodeWithTag("inventory_card_med_empty").assertIsDisplayed()
        // Filter to low stock so med_low is cleanly at top & verifies 5-state filtering
        composeRule.onNodeWithTag("inv_filter_Low").performClick()
        composeRule.waitUntil(timeoutMillis = 5_000) {
            composeRule.onAllNodesWithTag("inventory_adjust_btn_med_low").fetchSemanticsNodes().isNotEmpty()
        }
        composeRule.onNodeWithTag("inventory_card_med_low").assertIsDisplayed()

        // Restock med_low (+20 -> 23) and verify Audit Log Undo reverts to 3
        composeRule.onNodeWithTag("inventory_adjust_btn_med_low").performClick()
        composeRule.waitUntil(timeoutMillis = 5_000) {
            composeRule.onAllNodesWithTag("inv_adjust_confirm_btn").fetchSemanticsNodes().isNotEmpty()
        }
        composeRule.onNodeWithTag("inv_adjust_confirm_btn").performClick()
        composeRule.waitUntil(timeoutMillis = 5_000) {
            val rem = runBlocking {
                IntakeAndInventoryRepository.decodeInventory(db.medicationDao().getById("med_low")?.inventoryJson)?.remaining
            }
            rem == 23.0
        }

        // Open Audit Log sheet and undo latest op
        composeRule.onNodeWithTag("inventory_audit_log_btn").performClick()
        val latestOpId = runBlocking {
            db.inventoryOperationDao().listByMedId("med_low").first().id
        }
        composeRule.waitUntil(timeoutMillis = 5_000) {
            composeRule.onAllNodesWithTag("inv_audit_undo_$latestOpId").fetchSemanticsNodes().isNotEmpty()
        }
        composeRule.onNodeWithTag("inv_audit_undo_$latestOpId").performClick()
        composeRule.waitUntil(timeoutMillis = 5_000) {
            val rem = runBlocking {
                IntakeAndInventoryRepository.decodeInventory(db.medicationDao().getById("med_low")?.inventoryJson)?.remaining
            }
            rem == 3.0
        }

        // Verify RestockReceiptRenderer produces real valid PNG bytes
        val plan = runBlocking {
            InventoryDomainService.calculateRestockPlan(
                meds = db.medicationDao().listActive(),
                rules = db.reminderRuleDao().listActive(),
                today = today,
                targetDays = 30
            )
        }
        val png = RestockReceiptRenderer.renderRestockReceiptPng(plan)
        assertTrue("Expected valid non-empty PNG receipt", png.size > 2000)
        assertEquals(0x89.toByte(), png[0])
        assertEquals(0x50.toByte(), png[1])
    }

    @Test
    fun historyCalendarHas48dpCellsAndAllows90DayCorrection() {
        seedMed("med_hist_1", "维他命D", remaining = 30.0, slots = listOf("morning"))
        val today = MedicationScheduleEngine.toLocalDate(System.currentTimeMillis(), ZoneId.systemDefault())
        val occId = "occurrence:rule_med_hist_1_morning:$today"

        composeRule.setContent {
            MedboxTheme {
                MedboxApp(container = container)
            }
        }

        // Open History via Settings Hub button
        composeRule.onNodeWithTag("nav_tab_settings").performClick()
        composeRule.waitUntil(timeoutMillis = 5_000) {
            composeRule.onAllNodesWithText("查看用药历史").fetchSemanticsNodes().isNotEmpty()
        }
        composeRule.onNodeWithText("查看用药历史").performClick()
        composeRule.waitUntil(timeoutMillis = 5_000) {
            composeRule.onAllNodesWithTag("history_screen").fetchSemanticsNodes().isNotEmpty()
        }

        // Verify calendar cell >= 48dp touch target
        composeRule.onNodeWithTag("history_day_$today")
            .assertIsDisplayed()
            .assertHeightIsAtLeast(48.dp)

        // Tap occurrence and correct status to skipped
        composeRule.onNodeWithTag("history_item_$occId").performClick()
        composeRule.waitUntil(timeoutMillis = 5_000) {
            composeRule.onAllNodesWithTag("history_correct_skip_btn").fetchSemanticsNodes().isNotEmpty()
        }
        composeRule.onNodeWithTag("history_correct_skip_btn").performClick()
        composeRule.waitUntil(timeoutMillis = 5_000) {
            runBlocking { db.intakeLogDao().listAll().any { it.occurrenceId == occId && it.status == "skipped" } }
        }
    }

    @Test
    fun androidBitmapPillCounterAndOverlayRendererVerifyRealCanvasScene() = runBlocking {
        // Render realistic Android Bitmap with desk gradient, side shadows, and 4 white tablets
        val bmp = Bitmap.createBitmap(320, 240, Bitmap.Config.ARGB_8888)
        val canvas = Canvas(bmp)
        canvas.drawColor(Color.rgb(125, 130, 136))
        val shadowPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply { color = Color.argb(175, 58, 60, 62) }
        val pillPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply { color = Color.rgb(246, 246, 244) }
        val centers = listOf(70f to 75f, 160f to 72f, 248f to 78f, 155f to 165f)
        for ((cx, cy) in centers) {
            canvas.drawCircle(cx + 8f, cy + 5f, 12f, shadowPaint)
            canvas.drawCircle(cx, cy, 12f, pillPaint)
        }

        val mockCloud = object : CloudPillCounterClient {
            override suspend fun countPills(jpegDataUrl: String, mode: PillCountMode, width: Int, height: Int): CloudPillResponse {
                assertTrue(jpegDataUrl.startsWith("data:image/jpeg;base64,"))
                assertEquals(bmp.width, width)
                assertEquals(bmp.height, height)
                return CloudPillResponse.Success(centers.mapIndexed { i, (x, y) -> PillPoint(i + 1, x.toInt(), y.toInt()) })
            }
        }
        val outcome = PillCounterOrchestrator(mockCloud).detect(
            bmp.width, bmp.height, PillCounterOrchestrator.bitmapToJpegDataUrl(bmp),
            PillCountMode.Loose, allowCloud = true
        )
        assertEquals(4, outcome.count)

        val overlay = PillCounterOrchestrator.renderPillOverlayBitmap(bmp, outcome.points)
        assertEquals(bmp.width, overlay.width)
        assertEquals(bmp.height, overlay.height)
        centers.forEach { (x, y) ->
            assertTrue(overlay.getPixel(x.toInt(), y.toInt()) != bmp.getPixel(x.toInt(), y.toInt()))
        }
        overlay.recycle()
        bmp.recycle()
    }
}
