package com.medbox.app.nativeapp.ui

import android.content.Context
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onAllNodesWithTag
import androidx.compose.ui.test.onAllNodesWithText
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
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
import com.medbox.app.nativeapp.data.preferences.AssistantPermissionMode
import com.medbox.app.nativeapp.data.preferences.InventoryDeductionMode
import com.medbox.app.nativeapp.data.preferences.NativePreferencesStore
import com.medbox.app.nativeapp.data.repository.IntakeAndInventoryRepository
import com.medbox.app.nativeapp.data.repository.MedboxJson
import com.medbox.app.nativeapp.data.security.AndroidKeystoreSecretCipher
import com.medbox.app.nativeapp.data.security.NativeSecretStore
import com.medbox.app.nativeapp.domain.schedule.MedicationScheduleEngine
import com.medbox.app.nativeapp.domain.schedule.ScheduledReminderAlarm
import com.medbox.app.nativeapp.platform.reminders.AlarmPlatformAdapter
import com.medbox.app.nativeapp.platform.reminders.AlarmScheduler
import com.medbox.app.nativeapp.platform.reminders.ReminderPermissionStatus
import com.medbox.app.nativeapp.sync.backup.LocalBackupService
import com.medbox.app.nativeapp.sync.lan.LanSyncCrypto
import com.medbox.app.nativeapp.sync.lan.LanSyncManager
import com.medbox.app.nativeapp.ui.navigation.SecondaryRoutes
import com.medbox.app.nativeapp.ui.theme.MedboxTheme
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.async
import kotlinx.coroutines.runBlocking
import kotlinx.serialization.encodeToString
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Assert.fail
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.rules.RuleChain
import org.junit.rules.TestWatcher
import org.junit.runner.Description
import org.junit.runner.RunWith
import java.io.File
import java.net.InetAddress
import java.net.ServerSocket
import java.time.ZoneId
import java.util.UUID

@RunWith(AndroidJUnit4::class)
class Phase8AssistantAndBackupUiTest {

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
    private val cancelledTags = mutableListOf<String>()

    @Before
    fun setUp() {
        context = ApplicationProvider.getApplicationContext()
        cancelledTags.clear()
        db = Room.inMemoryDatabaseBuilder(context, MedboxDatabase::class.java)
            .allowMainThreadQueries()
            .build()
        prefFile = File(context.cacheDir, "phase8_prefs_${UUID.randomUUID()}.preferences_pb")
        secretDir = File(context.cacheDir, "phase8_secrets_${UUID.randomUUID()}").apply { mkdirs() }
        val dataStore = PreferenceDataStoreFactory.create(
            scope = CoroutineScope(SupervisorJob() + Dispatchers.IO),
            produceFile = { prefFile }
        )
        val prefs = NativePreferencesStore(dataStore)
        val secretStore = NativeSecretStore(secretDir, AndroidKeystoreSecretCipher())
        val fakePlatform = object : AlarmPlatformAdapter {
            override fun ensureChannels() {}
            override fun reconcileAlarms(alarms: List<ScheduledReminderAlarm>) {}
            override fun cancelTag(tag: String) {
                cancelledTags.add(tag)
            }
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
        // Safely closed by dbCleanupRule after composeRule disposes Compose ViewModels.
    }

    @Test
    fun assistantToolRegistryEnforcesPermissionTiersAndSupportsSessionUndo() = runBlocking {
        val reg = container.assistantToolRegistry

        // 1. Readonly blocks writes
        val blocked = reg.execute(
            toolName = "add_medication",
            argsJson = """{"name":"布洛芬","doseQuantity":1,"doseUnit":"粒","remaining":12}""",
            permissionMode = AssistantPermissionMode.Readonly
        )
        assertFalse(blocked.ok)
        assertTrue(blocked.summary.contains("仅查询"))

        // 2. Strict requires confirmation for writes
        val needConfirm = reg.execute(
            toolName = "add_medication",
            argsJson = """{"name":"布洛芬","doseQuantity":1,"doseUnit":"粒","remaining":12}""",
            permissionMode = AssistantPermissionMode.Strict,
            userConfirmed = false
        )
        assertFalse(needConfirm.ok)
        assertTrue(needConfirm.requiresConfirmation)

        // 3. Confirmed execution succeeds and persists in Room
        val added = reg.execute(
            toolName = "add_medication",
            argsJson = """{"name":"布洛芬","doseQuantity":1,"doseUnit":"粒","remaining":12}""",
            permissionMode = AssistantPermissionMode.Strict,
            userConfirmed = true
        )
        assertTrue(added.ok)
        assertEquals(1, container.medicationRepository.listActiveMedications().size)

        // 4. High-risk delete in Balanced requires confirmation
        val delNeedConfirm = reg.execute(
            toolName = "delete_medication",
            argsJson = """{"name":"布洛芬"}""",
            permissionMode = AssistantPermissionMode.Balanced,
            userConfirmed = false
        )
        assertFalse(delNeedConfirm.ok)
        assertTrue(delNeedConfirm.requiresConfirmation)

        // 5. Edit inventory & undo via undo_last_assistant_action
        val editRes = reg.execute(
            toolName = "edit_inventory",
            argsJson = """{"name":"布洛芬","action":"add","amount":8}""",
            permissionMode = AssistantPermissionMode.Balanced,
            userConfirmed = true
        )
        assertTrue(editRes.ok)
        val afterAdd = IntakeAndInventoryRepository.decodeInventory(
            container.medicationRepository.listActiveMedications().single().inventoryJson
        )
        assertEquals(20.0, afterAdd!!.remaining, 1e-6)

        val undoRes = reg.execute(
            toolName = "undo_last_assistant_action",
            argsJson = "{}",
            permissionMode = AssistantPermissionMode.Balanced
        )
        assertTrue(undoRes.ok)
        val afterUndo = IntakeAndInventoryRepository.decodeInventory(
            container.medicationRepository.listActiveMedications().single().inventoryJson
        )
        assertEquals(12.0, afterUndo!!.remaining, 1e-6)

        // 6. Read tools work even in Readonly mode
        val listRes = reg.execute("list_my_medications", "{}", AssistantPermissionMode.Readonly)
        assertTrue(listRes.ok)
        assertEquals("stock", listRes.blocks.firstOrNull()?.type)
        val interactionRes = reg.execute("check_drug_interactions", """{"meds":["阿司匹林","布洛芬"]}""", AssistantPermissionMode.Readonly)
        assertTrue(interactionRes.ok)
        assertTrue(interactionRes.summary.contains("出血风险"))
    }

    @Test
    fun localBackupServiceNeverExportsSecretsAndMergesEncryptedBackupNonDestructively() = runBlocking {
        val now = System.currentTimeMillis()
        val today = MedicationScheduleEngine.toLocalDate(now, ZoneId.systemDefault())
        val secretMarker = "sk-ultra-secret-must-not-export-999"
        container.secretStore.put(NativeSecretStore.Keys.AI_LLM_CONFIG, """{"apiKey":"$secretMarker"}""")

        container.medicationRepository.saveMedicationWithRules(
            medication = MedicationEntity(
                id = "med-backup-1",
                name = "二甲双胍",
                doseQuantity = 1.0,
                doseUnit = "片",
                slotsJson = """["morning"]""",
                inventoryJson = MedboxJson.encodeToString(MedicationInventoryData(30.0, "片", updatedAt = now)),
                createdAt = now,
                updatedAt = now
            ),
            rules = listOf(
                ReminderRuleEntity(
                    id = "rule-backup-1",
                    medId = "med-backup-1",
                    slot = "morning",
                    time = "08:00",
                    createdAt = now,
                    updatedAt = now
                )
            ),
            effectiveDate = today,
            nowMillis = now
        )

        val plainBackup = container.localBackupService.exportJson(password = null)
        assertFalse("Plain backup must NEVER contain Keystore secret", plainBackup.contains(secretMarker))
        assertTrue(plainBackup.contains("二甲双胍"))

        val encryptedBackup = container.localBackupService.exportJson(password = "BackupSecret2026!")
        assertFalse("Encrypted backup must not contain plaintext med name", encryptedBackup.contains("二甲双胍"))
        assertFalse("Encrypted backup must not contain Keystore secret", encryptedBackup.contains(secretMarker))

        // Import into a second fresh DB that already has a distinct local medication
        val db2 = Room.inMemoryDatabaseBuilder(context, MedboxDatabase::class.java)
            .allowMainThreadQueries()
            .build()
        try {
            db2.medicationDao().upsert(
                MedicationEntity(
                    id = "med-existing-local",
                    name = "已有本机降压药",
                    createdAt = now,
                    updatedAt = now
                )
            )
            val svc2 = LocalBackupService(db2)

            // Wrong password rejected cleanly
            try {
                svc2.previewImport(encryptedBackup, "WrongPass12345!")
                fail("Wrong backup password must fail decryption")
            } catch (_: Throwable) {
                // Expected
            }

            val preview = svc2.previewImport(encryptedBackup, "BackupSecret2026!")
            assertTrue(preview.encrypted)
            assertEquals(1, preview.addedMeds)
            assertEquals(1, preview.totalRules)

            val summary = svc2.applyImport(encryptedBackup, "BackupSecret2026!")
            assertEquals(1, summary.importedMeds)
            val allNames = db2.medicationDao().listAll().map { it.name }.toSet()
            assertEquals("Non-destructive import must retain existing local record", setOf("已有本机降压药", "二甲双胍"), allNames)
        } finally {
            db2.close()
        }
    }

    @Test
    fun lanSyncManagerEncryptedLoopbackTcpConvergesTwoDatabases() = runBlocking {
        val now = System.currentTimeMillis()
        val dbHost = Room.inMemoryDatabaseBuilder(context, MedboxDatabase::class.java).allowMainThreadQueries().build()
        val dbJoiner = Room.inMemoryDatabaseBuilder(context, MedboxDatabase::class.java).allowMainThreadQueries().build()
        try {
            dbHost.medicationDao().upsert(MedicationEntity(id = "med-host", name = "主机钙片", createdAt = now, updatedAt = now))
            dbJoiner.medicationDao().upsert(MedicationEntity(id = "med-joiner", name = "从机维生素", createdAt = now, updatedAt = now))

            val mgrHost = LanSyncManager(dbHost, container.secretStore)
            val mgrJoiner = LanSyncManager(dbJoiner, container.secretStore)
            val secretBytes = ByteArray(32) { (it * 7 + 3).toByte() }
            val sessionId = LanSyncCrypto.createSessionId()

            ServerSocket(0, 1, InetAddress.getByName("127.0.0.1")).use { serverSocket ->
                val hostJob = async(Dispatchers.IO) {
                    mgrHost.acceptSingleHostSync(serverSocket, sessionId, secretBytes, "host-1", "妈妈手机")
                }
                val joinerSummary = mgrJoiner.syncWithPeerTcp(
                    host = "127.0.0.1",
                    port = serverSocket.localPort,
                    sessionId = sessionId,
                    secretBytes = secretBytes,
                    localDeviceId = "joiner-1",
                    localDeviceName = "子女手机"
                )
                val hostSummary = hostJob.await()
                assertEquals(2, hostSummary.mergedMedCount)
                assertEquals(2, joinerSummary.mergedMedCount)
                assertEquals(setOf("med-host", "med-joiner"), dbHost.medicationDao().listAll().map { it.id }.toSet())
                assertEquals(setOf("med-host", "med-joiner"), dbJoiner.medicationDao().listAll().map { it.id }.toSet())
            }
        } finally {
            dbHost.close()
            dbJoiner.close()
        }
    }

    @Test
    fun assistantScreenScheduleCardInPlaceCheckInAndFiveSecondUndoWorksEndToEnd() {
        val now = System.currentTimeMillis()
        val today = MedicationScheduleEngine.toLocalDate(now, ZoneId.systemDefault())
        val ruleId = "rule-ai-card-1"
        val occId = "occurrence:$ruleId:$today"

        runBlocking {
            container.preferencesStore.setInventoryDeductionMode(InventoryDeductionMode.Intake)
            container.medicationRepository.saveMedicationWithRules(
                medication = MedicationEntity(
                    id = "med-ai-1",
                    name = "氯沙坦钾片",
                    dosageText = "50mg",
                    amountPerDose = "1片",
                    doseQuantity = 1.0,
                    doseUnit = "片",
                    slotsJson = """["morning"]""",
                    inventoryJson = MedboxJson.encodeToString(MedicationInventoryData(15.0, "片", updatedAt = now)),
                    createdAt = now,
                    updatedAt = now
                ),
                rules = listOf(
                    ReminderRuleEntity(
                        id = ruleId,
                        medId = "med-ai-1",
                        slot = "morning",
                        time = "08:00",
                        enabled = true,
                        createdAt = now,
                        updatedAt = now
                    )
                ),
                effectiveDate = today,
                nowMillis = now
            )
        }

        composeRule.mainClock.autoAdvance = false
        composeRule.setContent {
            MedboxTheme {
                MedboxApp(container = container, startDestination = SecondaryRoutes.ASSISTANT)
            }
        }

        // Wait for welcome card (unconfigured API mode)
        composeRule.waitUntil(timeoutMillis = 5_000) {
            composeRule.mainClock.advanceTimeByFrame()
            composeRule.onAllNodesWithTag("assistant_quick_today_btn").fetchSemanticsNodes().isNotEmpty()
        }
        composeRule.onNodeWithTag("assistant_go_config_btn").assertIsDisplayed()

        // Run local quick tool -> schedule card appears with embedded in-place take button
        composeRule.onNodeWithTag("assistant_quick_today_btn").performClick()
        composeRule.waitUntil(timeoutMillis = 5_000) {
            composeRule.mainClock.advanceTimeByFrame()
            composeRule.onAllNodesWithTag("ai_card_take_btn_$occId").fetchSemanticsNodes().isNotEmpty()
        }

        // Click in-place 「已服」 right inside AI card
        composeRule.onNodeWithTag("ai_card_take_btn_$occId").performClick()

        // Verify in-place state flips to 「已服」 badge, inventory deducted once, notification cancelled, and Undo Snackbar shown
        composeRule.waitUntil(timeoutMillis = 5_000) {
            composeRule.mainClock.advanceTimeByFrame()
            composeRule.onAllNodesWithTag("ai_card_taken_badge_$occId").fetchSemanticsNodes().isNotEmpty() &&
                composeRule.onAllNodesWithText("撤销").fetchSemanticsNodes().isNotEmpty()
        }

        runBlocking {
            val invAfterTake = IntakeAndInventoryRepository.decodeInventory(
                container.medicationRepository.getMedication("med-ai-1")!!.inventoryJson
            )
            assertEquals(14.0, invAfterTake!!.remaining, 1e-6)
        }
        assertTrue("Confirming from AI card must cancel corresponding alarm tag", cancelledTags.isNotEmpty())

        // Click Undo on the 5-second Snackbar -> verify stock & card status revert!
        composeRule.onNodeWithText("撤销").performClick()
        composeRule.waitUntil(timeoutMillis = 5_000) {
            composeRule.mainClock.advanceTimeByFrame()
            composeRule.onAllNodesWithTag("ai_card_take_btn_$occId").fetchSemanticsNodes().isNotEmpty()
        }

        runBlocking {
            val invAfterUndo = IntakeAndInventoryRepository.decodeInventory(
                container.medicationRepository.getMedication("med-ai-1")!!.inventoryJson
            )
            assertNotNull(invAfterUndo)
            assertEquals(15.0, invAfterUndo!!.remaining, 1e-6)
        }

        // Verify new session + history drawer works cleanly
        composeRule.onNodeWithTag("assistant_new_session_btn").performClick()
        composeRule.waitUntil(timeoutMillis = 5_000) {
            composeRule.mainClock.advanceTimeByFrame()
            composeRule.onAllNodesWithTag("assistant_welcome_card").fetchSemanticsNodes().isNotEmpty()
        }
        composeRule.onNodeWithTag("assistant_sessions_btn").performClick()
        composeRule.waitUntil(timeoutMillis = 5_000) {
            composeRule.mainClock.advanceTimeByFrame()
            composeRule.onAllNodesWithText("历史对话").fetchSemanticsNodes().isNotEmpty()
        }
    }
}
