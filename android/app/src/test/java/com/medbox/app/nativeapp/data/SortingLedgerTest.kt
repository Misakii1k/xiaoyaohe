package com.medbox.app.nativeapp.data

import com.medbox.app.nativeapp.data.entity.IntakeLogEntity
import com.medbox.app.nativeapp.data.entity.MedicationEntity
import com.medbox.app.nativeapp.data.entity.MedicationInventoryData
import com.medbox.app.nativeapp.data.preferences.InventoryDeductionMode
import com.medbox.app.nativeapp.data.repository.IntakeAndInventoryRepository as Stock
import com.medbox.app.nativeapp.data.repository.IntakeError
import com.medbox.app.nativeapp.data.repository.PreDeductionOccurrenceItem
import com.medbox.app.nativeapp.data.repository.SortingLedger
import com.medbox.app.nativeapp.sync.cloud.CloudMedicineBundle
import com.medbox.app.nativeapp.sync.cloud.CloudSyncCoordinator
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class SortingLedgerTest {
    private val med = MedicationEntity("m", "药品", doseQuantity = 1.0, doseUnit = "片", createdAt = 1, updatedAt = 1)
    private val inventory = MedicationInventoryData(7.0, "片")
    private val date = "2026-12-21"
    private val tomorrow = "2026-12-22"
    private fun item(day: String, qty: Double = 1.0) =
        PreDeductionOccurrenceItem("occurrence:r:$day", "r_${day.replace("-", "")}", qty)

    private fun plan(
        medicine: MedicationEntity = med, days: List<String> = listOf(date, tomorrow),
        qty: Double = 1.0, mode: InventoryDeductionMode = InventoryDeductionMode.Sort
    ) = SortingLedger.plan(
        medicine, inventory, days.associateWith { listOf(item(it, qty)) }, mode, 123L, date, emptyList()
    )

    @Test fun oldWebSnapshotAndNativeWeekSurviveCloudRoundTrip() {
        val existing = med.copy(preDeductionJson =
            """{"localDate":"$date","updatedAt":1,"totalDose":1,"occurrenceIds":["occurrence:r:$date"]}""")
        val week = (21..27).map { "2026-12-$it" }
        val change = plan(existing, week)
        assertEquals(6.0, change.deduction, 0.0)
        val bundle = CloudMedicineBundle(
            listOf(existing.copy(preDeductionJson = change.json)), emptyList(), emptyList(), emptyList(), emptyList()
        )
        val encoded = CloudSyncCoordinator.encodeWebMedicineBundle(bundle)
        val loaded = CloudSyncCoordinator.decodeWebMedicineBundle(encoded).meds.single()
        week.forEach { day ->
            assertTrue(Stock.isOccurrencePreDeducted(loaded, item(day).occurrenceId, day))
            assertEquals(1.0, Stock.sortedDose(loaded, item(day).occurrenceId, day), 0.0)
        }
        assertNull(plan(loaded, week).json)
        assertEquals(0.5, plan(loaded, listOf(tomorrow), 1.5).deduction, 0.0)
        val decrease = plan(loaded, qty = 0.5)
        assertTrue(decrease.decreased)
        assertNull(decrease.json)
    }

    @Test fun intakeModeReservesButDoesNotPrepayAndTakenLogsReleaseReservations() {
        val change = plan(mode = InventoryDeductionMode.Intake)
        val loaded = med.copy(preDeductionJson = change.json)
        assertEquals(0.0, change.deduction, 0.0)
        assertFalse(Stock.isOccurrencePreDeducted(loaded, item(date).occurrenceId, date))
        assertEquals(1.0, Stock.sortedDose(loaded, item(date).occurrenceId, date), 0.0)
        assertEquals(2.0, Stock.reservedDose(loaded, date), 0.0)
        assertEquals(1.0, Stock.reservedDose(loaded, tomorrow), 0.0)
        val taken = IntakeLogEntity(
            id = item(date).legacyLogId, medId = "m", slot = "morning", status = "taken",
            dueAt = 1L, updatedAt = 1L
        )
        assertEquals(1.0, Stock.reservedDose(loaded, date, listOf(taken)), 0.0)
        assertNull(plan(loaded).json)
    }

    @Test(expected = IntakeError.InsufficientStock::class)
    fun pendingCompartmentsCannotBeAllocatedTwice() {
        val reserved = plan(mode = InventoryDeductionMode.Intake)
        plan(med.copy(preDeductionJson = reserved.json), listOf("2026-12-23"), qty = 6.0)
    }

    @Test fun rejectsInvalidDosesDuplicatesAndUnreadableSnapshots() {
        listOf(0.0, -1.0, Double.NaN, Double.POSITIVE_INFINITY).forEach {
            assertTrue(runCatching { plan(qty = it) }.isFailure)
        }
        assertTrue(runCatching { plan(med.copy(preDeductionJson = "{")) }.isFailure)
        assertTrue(runCatching {
            SortingLedger.plan(
                med, inventory, mapOf(date to listOf(item(date), item(date))),
                InventoryDeductionMode.Sort, 123L, date, emptyList()
            )
        }.isFailure)
    }
}
