package com.medbox.app.nativeapp.data

import androidx.room.Room
import androidx.test.core.app.ApplicationProvider
import androidx.test.ext.junit.runners.AndroidJUnit4
import com.medbox.app.nativeapp.data.entity.AssistantMessageEntity
import com.medbox.app.nativeapp.data.entity.MedicationEntity
import com.medbox.app.nativeapp.data.entity.MedicationInventoryData
import com.medbox.app.nativeapp.data.entity.ReminderRuleEntity
import com.medbox.app.nativeapp.data.preferences.InventoryDeductionMode
import com.medbox.app.nativeapp.data.repository.AssistantRepository
import com.medbox.app.nativeapp.data.repository.IntakeAndInventoryRepository
import com.medbox.app.nativeapp.data.repository.IntakeError
import com.medbox.app.nativeapp.data.repository.MedboxJson
import com.medbox.app.nativeapp.data.repository.MedicationRepository
import com.medbox.app.nativeapp.data.repository.OccurrenceTarget
import com.medbox.app.nativeapp.data.repository.PhotoStorageRepository
import com.medbox.app.nativeapp.data.repository.PreDeductionOccurrenceItem
import com.medbox.app.nativeapp.data.security.NativeSecretStore
import com.medbox.app.nativeapp.domain.schedule.MedicationScheduleEngine
import kotlinx.coroutines.test.runTest
import kotlinx.serialization.encodeToString
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import java.io.File

@RunWith(AndroidJUnit4::class)
class MedboxRepositoriesInstrumentedTest {

    private lateinit var db: MedboxDatabase
    private lateinit var medRepo: MedicationRepository
    private lateinit var intakeRepo: IntakeAndInventoryRepository
    private lateinit var assistantRepo: AssistantRepository
    private lateinit var photoDir: File
    private lateinit var photoRepo: PhotoStorageRepository

    @Before
    fun setUp() {
        val context = ApplicationProvider.getApplicationContext<android.content.Context>()
        db = Room.inMemoryDatabaseBuilder(context, MedboxDatabase::class.java)
            .allowMainThreadQueries()
            .build()
        medRepo = MedicationRepository(db)
        intakeRepo = IntakeAndInventoryRepository(db)
        assistantRepo = AssistantRepository(db)
        photoDir = File(context.cacheDir, "medbox_photo_test_${System.nanoTime()}")
        photoRepo = PhotoStorageRepository(db, photoDir)
    }

    @After
    fun tearDown() {
        db.close()
        photoDir.deleteRecursively()
    }

    @Test
    fun confirmIntakeIsIdempotentAndUndoPreventsDoubleStockRestore() = runTest {
        seedMed(id = "med-1", remaining = 10.0, dose = 1.0, unit = "片")
        val target = OccurrenceTarget(
            occurrenceId = "occurrence:rule-1:2026-12-20",
            legacyLogId = "rule-1_20261220",
            medId = "med-1",
            sourceRuleId = "rule-1",
            scheduleRevisionId = "rev-1",
            slot = "morning",
            localDate = "2026-12-20",
            dueAt = 1_797_724_800_000L
        )

        val first = intakeRepo.confirmIntake(target, 1_797_724_900_000L)
        assertFalse(first.alreadyTaken)
        assertNotNull(first.inventoryOperation)
        assertEquals(9.0, currentRemaining("med-1"), 1e-6)

        // Repeated tap must NOT double-deduct or create duplicate records
        val repeat = intakeRepo.confirmIntake(target, 1_797_724_901_000L)
        assertTrue(repeat.alreadyTaken)
        assertEquals(9.0, currentRemaining("med-1"), 1e-6)
        assertEquals(1, db.inventoryOperationDao().countAll())
        assertEquals(1, db.intakeLogDao().countAll())

        // Undo from inventory side detaches intake link so subsequent intake undo never double-restores
        intakeRepo.undoInventoryOperation(first.inventoryOperation!!.id, 1_797_724_902_000L)
        assertEquals(10.0, currentRemaining("med-1"), 1e-6)

        val undoAfterInventoryUndo = intakeRepo.undoIntake(target.occurrenceId, target.legacyLogId, 1_797_724_903_000L)
        assertFalse(undoAfterInventoryUndo.restoredStock)
        assertEquals(10.0, currentRemaining("med-1"), 1e-6)
        val logs = db.intakeLogDao()
        assertEquals(0, logs.countAll())
        assertNull(logs.findForOccurrence(target.occurrenceId, target.legacyLogId))
        assertTrue(logs.listByMedId(target.medId).isEmpty())
        assertTrue(logs.listByDueRange(0L, Long.MAX_VALUE).isEmpty())
        val tombstone = logs.listAll().single()
        assertTrue(tombstone.deleted)
        assertEquals(1_797_724_903_000L, tombstone.updatedAt)
        assertNull(tombstone.inventoryOperationLogId)
        assertFalse(intakeRepo.confirmIntake(target, tombstone.updatedAt + 1).alreadyTaken)
        assertFalse(logs.listAll().single().deleted)
        assertEquals(9.0, currentRemaining("med-1"), 1e-6)
    }

    @Test
    fun preDeductionRespectsDualModesDifferentialTopUpAndNonRollbackContract() = runTest {
        seedMed(id = "med-sort", remaining = 20.0, dose = 1.0, unit = "片")
        val occ1 = PreDeductionOccurrenceItem("occurrence:r1:2026-12-20", "r1_20261220", 1.0)
        val occ2 = PreDeductionOccurrenceItem("occurrence:r2:2026-12-20", "r2_20261220", 1.0)

        // Intake mode: sorting does NOT deduct stock
        val noDeduct = intakeRepo.recordPreDeduction("med-sort", "2026-12-20", listOf(occ1, occ2), InventoryDeductionMode.Intake, 1000L)
        assertEquals(0.0, noDeduct.deductedDelta, 1e-6)
        assertEquals(20.0, currentRemaining("med-sort"), 1e-6)

        // Sort mode: deducts 2 once; repeat call is idempotent
        val firstSort = intakeRepo.recordPreDeduction("med-sort", "2026-12-20", listOf(occ1, occ2), InventoryDeductionMode.Sort, 2000L)
        assertEquals(2.0, firstSort.deductedDelta, 1e-6)
        assertEquals(18.0, currentRemaining("med-sort"), 1e-6)
        assertFalse(firstSort.operation!!.canUndo)

        val repeatSort = intakeRepo.recordPreDeduction("med-sort", "2026-12-20", listOf(occ1, occ2), InventoryDeductionMode.Sort, 2500L)
        assertEquals(0.0, repeatSort.deductedDelta, 1e-6)
        assertEquals(18.0, currentRemaining("med-sort"), 1e-6)

        // Same-day dose increase tops up only the +1 differential
        val increased = intakeRepo.recordPreDeduction(
            "med-sort",
            "2026-12-20",
            listOf(occ1.copy(doseQuantity = 2.0), occ2),
            InventoryDeductionMode.Sort,
            3000L
        )
        assertEquals(1.0, increased.deductedDelta, 1e-6)
        assertEquals(17.0, currentRemaining("med-sort"), 1e-6)

        // Confirming intake for pre-deducted occurrence does NOT deduct again, and undoing does NOT roll back pre-deduction
        val target = OccurrenceTarget(
            occurrenceId = occ1.occurrenceId,
            legacyLogId = occ1.legacyLogId,
            medId = "med-sort",
            sourceRuleId = "r1",
            scheduleRevisionId = null,
            slot = "morning",
            localDate = "2026-12-20",
            dueAt = 4000L
        )
        val confirm = intakeRepo.confirmIntake(target, 4100L)
        assertTrue(confirm.preDeducted)
        assertNull(confirm.inventoryOperation)
        assertEquals(17.0, currentRemaining("med-sort"), 1e-6)

        val undo = intakeRepo.undoIntake(target.occurrenceId, target.legacyLogId, 4200L)
        assertTrue(undo.revertedFromPreDeducted)
        assertFalse(undo.restoredStock)
        assertEquals(17.0, currentRemaining("med-sort"), 1e-6)
    }

    @Test
    fun weeklyBatchRollsBackAllMedicinesAndKeepsEveryPrepaidDayAfterUndo() = runTest {
        seedMed("a", 7.0, 1.0, "片")
        seedMed("b", 1.0, 1.0, "片")
        val start = "2026-12-21"
        val now = MedicationScheduleEngine.localDateAtTime(start, "07:00")
        val revisions = MedicationScheduleEngine.resolveEffectiveRevisions(
            medRepo.listActiveMedications(), medRepo.listActiveRules(), medRepo.listScheduleRevisions(), start
        )
        val week = MedicationScheduleEngine.generateOccurrences(revisions, start, "2026-12-27")
            .sortedBy { it.medId }
        assertEquals(14, week.size)
        val failure = runCatching {
            intakeRepo.recordPreDeductionBatch(week, InventoryDeductionMode.Sort, now)
        }.exceptionOrNull()
        assertTrue(failure is IntakeError.InsufficientStock)
        assertEquals(7.0, currentRemaining("a"), 0.0)
        assertNull(medRepo.getMedication("a")!!.preDeductionJson)
        assertEquals(0, db.inventoryOperationDao().countAll())

        val actual = week.filter { it.medId == "a" || it.localDate == start }
        repeat(2) { intakeRepo.recordPreDeductionBatch(actual, InventoryDeductionMode.Sort, now + it) }
        assertEquals(2, db.inventoryOperationDao().countAll())
        assertEquals(0.0, currentRemaining("a"), 0.0)
        assertEquals(0.0, currentRemaining("b"), 0.0)
        val last = actual.last { it.medId == "a" }
        val target = OccurrenceTarget(
            last.id, last.legacyLogId, last.medId, last.sourceRuleId,
            last.scheduleRevisionId, last.slot, last.localDate, last.dueAt
        )
        assertTrue(intakeRepo.confirmIntake(target, last.dueAt).preDeducted)
        assertFalse(intakeRepo.undoIntake(last.id, last.legacyLogId, last.dueAt + 1).restoredStock)
        assertEquals(0.0, currentRemaining("a"), 0.0)
        assertEquals(2, db.inventoryOperationDao().countAll())
    }

    @Test
    fun expiredOrUnitIncompatibleIntakeRollsBackCleanly() = runTest {
        seedMed(id = "med-exp", remaining = 10.0, dose = 1.0, unit = "片", expiry = "2026-12-19")
        val target = OccurrenceTarget(
            occurrenceId = "occurrence:re:2026-12-20",
            legacyLogId = "re_20261220",
            medId = "med-exp",
            sourceRuleId = "re",
            scheduleRevisionId = null,
            slot = "morning",
            localDate = "2026-12-20",
            dueAt = 1000L
        )
        var failedWithExpired = false
        try {
            intakeRepo.confirmIntake(target, 2000L)
        } catch (_: IntakeError.MedicationExpired) {
            failedWithExpired = true
        }
        assertTrue(failedWithExpired)
        assertEquals(10.0, currentRemaining("med-exp"), 1e-6)
        assertEquals(0, db.intakeLogDao().countAll())
    }

    @Test
    fun softDeletePreservesLogsAndPhotosAndRestoreReEnablesRules() = runTest {
        seedMed(id = "med-del", remaining = 5.0, dose = 1.0, unit = "片")
        photoRepo.saveReplacementPhoto(
            photoId = "photo-1",
            medId = "med-del",
            bytes = byteArrayOf(1, 2, 3, 4),
            atMillis = 1000L
        )
        assertTrue(medRepo.softDeleteMedication("med-del", "2026-12-20", 2000L))
        assertEquals(0, medRepo.listActiveMedications().size)
        assertEquals(1, db.photoDao().countAll())

        assertTrue(medRepo.restoreMedication("med-del", "2026-12-20", 3000L))
        assertEquals(1, medRepo.listActiveMedications().size)
        assertEquals(1, medRepo.listActiveRules().size)
    }

    @Test
    fun assistantPruningAndRealAndroidKeystoreSecretStoreWork() = runTest {
        for (i in 1..205) {
            assistantRepo.appendMessage(
                AssistantMessageEntity(
                    id = "msg-$i",
                    sessionId = "s1",
                    role = "user",
                    content = "test $i",
                    createdAt = i.toLong()
                )
            )
        }
        assertEquals(200, db.assistantMessageDao().countAll())

        val context = ApplicationProvider.getApplicationContext<android.content.Context>()
        val secretStore = NativeSecretStore(context)
        val testKey = "test-keystore-roundtrip"
        try {
            secretStore.put(testKey, "secret-token-android-keystore")
            assertEquals("secret-token-android-keystore", secretStore.get(testKey))
        } finally {
            secretStore.remove(testKey)
        }
    }

    private suspend fun seedMed(
        id: String,
        remaining: Double,
        dose: Double,
        unit: String,
        expiry: String? = null
    ) {
        val inv = MedicationInventoryData(remaining = remaining, unit = unit, expiryLocalDate = expiry, updatedAt = 100L)
        val med = MedicationEntity(
            id = id,
            name = "测试药-$id",
            amountPerDose = "${dose.toInt()}$unit",
            doseQuantity = dose,
            doseUnit = unit,
            doseSourceText = "${dose.toInt()}$unit",
            slotsJson = """["morning"]""",
            inventoryJson = MedboxJson.encodeToString(inv),
            expiryLocalDate = expiry,
            createdAt = 100L,
            updatedAt = 100L
        )
        val rule = ReminderRuleEntity(
            id = "rule-$id",
            medId = id,
            slot = "morning",
            time = "08:00",
            createdAt = 100L,
            updatedAt = 100L
        )
        medRepo.saveMedicationWithRules(med, listOf(rule), "2026-12-20", 100L)
    }

    private suspend fun currentRemaining(medId: String): Double {
        val med = medRepo.getMedication(medId)!!
        return IntakeAndInventoryRepository.decodeInventory(med.inventoryJson)!!.remaining
    }
}
