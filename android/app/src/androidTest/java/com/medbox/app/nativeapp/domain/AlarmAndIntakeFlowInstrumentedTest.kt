package com.medbox.app.nativeapp.domain

import android.app.NotificationManager
import android.content.Context
import android.os.Build
import androidx.datastore.preferences.core.PreferenceDataStoreFactory
import androidx.room.Room
import androidx.test.core.app.ApplicationProvider
import androidx.test.ext.junit.runners.AndroidJUnit4
import com.medbox.app.nativeapp.data.MedboxDatabase
import com.medbox.app.nativeapp.data.entity.MedicationEntity
import com.medbox.app.nativeapp.data.entity.MedicationInventoryData
import com.medbox.app.nativeapp.data.entity.ReminderRuleEntity
import com.medbox.app.nativeapp.data.preferences.InventoryDeductionMode
import com.medbox.app.nativeapp.data.preferences.NativePreferencesStore
import com.medbox.app.nativeapp.data.repository.IntakeAndInventoryRepository
import com.medbox.app.nativeapp.data.repository.MedboxJson
import com.medbox.app.nativeapp.data.repository.MedicationRepository
import com.medbox.app.nativeapp.data.repository.PreDeductionOccurrenceItem
import com.medbox.app.nativeapp.domain.intake.IntakeUseCases
import com.medbox.app.nativeapp.domain.schedule.MedicationScheduleEngine
import com.medbox.app.nativeapp.domain.schedule.ScheduledReminderAlarm
import com.medbox.app.nativeapp.platform.reminders.AlarmPlatformAdapter
import com.medbox.app.nativeapp.platform.reminders.AlarmScheduler
import com.medbox.app.nativeapp.platform.reminders.NativeNotificationChannels
import com.medbox.app.nativeapp.platform.reminders.ReminderPermissionStatus
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.runBlocking
import kotlinx.serialization.encodeToString
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import java.io.File
import java.time.LocalDateTime
import java.time.ZoneId

@RunWith(AndroidJUnit4::class)
class AlarmAndIntakeFlowInstrumentedTest {

    private lateinit var context: Context
    private lateinit var db: MedboxDatabase
    private lateinit var tempDir: File
    private lateinit var scope: CoroutineScope
    private lateinit var prefsStore: NativePreferencesStore

    @Before
    fun setUp() {
        context = ApplicationProvider.getApplicationContext()
        tempDir = File(context.cacheDir, "alarm_flow_test_${System.nanoTime()}").apply { mkdirs() }
        db = Room.inMemoryDatabaseBuilder(context, MedboxDatabase::class.java)
            .allowMainThreadQueries()
            .build()
        scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
        val ds = PreferenceDataStoreFactory.create(
            scope = scope,
            produceFile = { File(tempDir, "prefs.preferences_pb") }
        )
        prefsStore = NativePreferencesStore(ds)
    }

    @After
    fun tearDown() {
        db.close()
        scope.cancel()
        tempDir.deleteRecursively()
    }

    @Test
    fun updateChannelIsStrictlySilentLowPriorityAndRespectsForegroundDnd() {
        NativeNotificationChannels.ensureAllChannels(context)
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
            val nm = context.getSystemService(NotificationManager::class.java)!!
            val updateCh = nm.getNotificationChannel(NativeNotificationChannels.CHANNEL_APP_UPDATE)!!
            assertEquals(NotificationManager.IMPORTANCE_LOW, updateCh.importance)
            assertNull(updateCh.sound)
            assertFalse(updateCh.shouldVibrate())

            val alarmCh = nm.getNotificationChannel(NativeNotificationChannels.CHANNEL_ALARM)!!
            assertEquals(NotificationManager.IMPORTANCE_HIGH, alarmCh.importance)
        }

        // Foreground DND MUST suppress external update notification
        val postedInForeground = NativeNotificationChannels.postSilentUpdateNotification(
            context = context,
            title = "发现新版本",
            body = "可前往应用更新页下载",
            contentIntent = null,
            isAppInForeground = true
        )
        assertFalse(postedInForeground)
    }

    @Test
    fun confirmAndUndoCoordinateRoomTransactionsStockAndAlarmCancellationAcrossBothModes() = runBlocking {
        val zone = ZoneId.of("Asia/Shanghai")
        val medRepo = MedicationRepository(db)
        val intakeRepo = IntakeAndInventoryRepository(db)
        medRepo.seedDefaultReminderPeriodsIfEmpty(1000L)

        val fakeAdapter = RecordingAlarmPlatformAdapter()
        val scheduler = AlarmScheduler(db, prefsStore, fakeAdapter) { zone }
        val useCases = IntakeUseCases(intakeRepo, scheduler)

        val med = MedicationEntity(
            id = "med-a",
            name = "阿托伐他汀",
            amountPerDose = "1片",
            doseQuantity = 1.0,
            doseUnit = "片",
            doseSourceText = "1片",
            slotsJson = """["morning"]""",
            inventoryJson = MedboxJson.encodeToString(MedicationInventoryData(remaining = 15.0, unit = "片", updatedAt = 1000L)),
            createdAt = 1000L,
            updatedAt = 1000L
        )
        val rule = ReminderRuleEntity(
            id = "rule-a",
            medId = "med-a",
            slot = "morning",
            time = "08:00",
            createdAt = 1000L,
            updatedAt = 1000L
        )
        medRepo.saveMedicationWithRules(med, listOf(rule), "2026-12-20", 1000L)

        val morningBefore = LocalDateTime.of(2026, 12, 20, 7, 30).atZone(zone).toInstant().toEpochMilli()
        val initialAlarms = scheduler.reconcileFromDatabase(morningBefore, horizonDays = 1)
        assertTrue(initialAlarms.isNotEmpty())

        val rev = MedicationScheduleEngine.createScheduleRevision(med, rule, "2026-12-20", 1000L, zoneId = zone)
        val occ = MedicationScheduleEngine.generateOccurrences(listOf(rev), "2026-12-20", "2026-12-20", zone).single()

        // Mode 1: intake-time deduction -> confirm cancels tag, deducts 1, undo within 5s restores 1 & re-schedules
        val outcome = useCases.confirmOccurrence(occ, nowMillis = morningBefore + 1000L)
        assertTrue(outcome.notificationCancelled)
        assertTrue("reminder-group:2026-12-20:morning" in fakeAdapter.cancelledTags)
        assertEquals(14.0, IntakeAndInventoryRepository.decodeInventory(db.medicationDao().getById("med-a")!!.inventoryJson)!!.remaining, 1e-6)

        val undoRes = useCases.undoOccurrence(outcome.undoToken, nowMillis = morningBefore + 3000L, enforceWindow = true)
        assertTrue(undoRes.restoredStock)
        assertEquals(15.0, IntakeAndInventoryRepository.decodeInventory(db.medicationDao().getById("med-a")!!.inventoryJson)!!.remaining, 1e-6)
        assertTrue(fakeAdapter.lastReconciled.any { it.tag == "reminder-group:2026-12-20:morning" })

        // Mode 2: sort-time pre-deduction -> confirm does not double-deduct, undo does not rollback pre-deduction
        intakeRepo.recordPreDeduction(
            medId = "med-a",
            localDate = "2026-12-20",
            occurrences = listOf(PreDeductionOccurrenceItem(occ.id, occ.legacyLogId, 1.0)),
            deductionMode = InventoryDeductionMode.Sort,
            nowMillis = morningBefore + 4000L
        )
        assertEquals(14.0, IntakeAndInventoryRepository.decodeInventory(db.medicationDao().getById("med-a")!!.inventoryJson)!!.remaining, 1e-6)

        val outcomePre = useCases.confirmOccurrence(occ, nowMillis = morningBefore + 5000L)
        assertTrue(outcomePre.result.preDeducted)
        assertEquals(14.0, IntakeAndInventoryRepository.decodeInventory(db.medicationDao().getById("med-a")!!.inventoryJson)!!.remaining, 1e-6)

        val undoPre = useCases.undoOccurrence(outcomePre.undoToken, nowMillis = morningBefore + 6000L, enforceWindow = true)
        assertTrue(undoPre.revertedFromPreDeducted)
        assertFalse(undoPre.restoredStock)
        assertEquals(14.0, IntakeAndInventoryRepository.decodeInventory(db.medicationDao().getById("med-a")!!.inventoryJson)!!.remaining, 1e-6)
    }

    private class RecordingAlarmPlatformAdapter : AlarmPlatformAdapter {
        var lastReconciled: List<ScheduledReminderAlarm> = emptyList()
        val cancelledTags = mutableListOf<String>()

        override fun ensureChannels() {}
        override fun reconcileAlarms(alarms: List<ScheduledReminderAlarm>) { lastReconciled = alarms }
        override fun cancelTag(tag: String) { cancelledTags.add(tag) }
        override fun cancelAll() { lastReconciled = emptyList() }
        override fun cancelActiveAlarmNotifications() {}
        override fun checkPermissions() = ReminderPermissionStatus(true, true, true, true)
    }
}
