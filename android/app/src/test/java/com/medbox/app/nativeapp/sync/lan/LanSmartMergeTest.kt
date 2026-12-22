package com.medbox.app.nativeapp.sync.lan

import com.medbox.app.nativeapp.data.entity.*
import com.medbox.app.nativeapp.sync.cloud.CloudMedicineBundle
import org.junit.Assert.*
import org.junit.Test

class LanSmartMergeTest {
    private val empty = CloudMedicineBundle(emptyList(), emptyList(), emptyList(), emptyList(), emptyList())
    private val med = MedicationEntity("m", "原名", createdAt = 1, updatedAt = 10)
    private val dose = IntakeLogEntity("occurrence:r:2026-12-21", medId = "m", slot = "morning",
        dueAt = 1, status = "taken", actedAt = 5, updatedAt = 5)

    @Test fun independentRowsConvergeWithoutResurrectingDeletedMedicine() {
        val rule = ReminderRuleEntity("r", med.id, "morning", "08:00", createdAt = 1, updatedAt = 5)
        val local = empty.copy(meds = listOf(med, med.copy(id = "other", updatedAt = 999)),
            rules = listOf(rule.copy(time = "09:00", updatedAt = 30)), logs = listOf(dose))
        val remote = empty.copy(meds = listOf(med.copy(deleted = true, updatedAt = 11)),
            rules = listOf(rule), logs = listOf(dose.copy(deleted = true, updatedAt = 9)))
        val result = smartLanMerge(local, remote, true)
        assertEquals(0, result.conflicts)
        assertEquals(result, smartLanMerge(remote, local, true))
        assertEquals(result, smartLanMerge(result.data, local, true))
        assertEquals(2, result.data.meds.size)
        assertTrue(result.data.meds.first { it.id == "m" }.deleted)
        assertEquals("09:00", result.data.rules.single().time)
        assertTrue(result.data.logs.single().deleted)
    }

    @Test fun unknownOrTiedTimesRetainBothLocalVersionsAndReportConflict() {
        val local = empty.copy(meds = listOf(med))
        for (time in listOf(0L, med.updatedAt)) {
            val remote = empty.copy(meds = listOf(med.copy(name = "另一个", updatedAt = time)))
            assertEquals(LanMergeResult(local, 1), smartLanMerge(local, remote, false))
            assertEquals(LanMergeResult(remote, 1), smartLanMerge(remote, local, false))
        }
        val tombstone = empty.copy(meds = listOf(med.copy(deleted = true)))
        assertEquals(tombstone, smartLanMerge(local, tombstone, false).data)
    }

    @Test fun legacyAliasDoesNotDoubleCountOrResurrectAnUndoneDose() {
        val older = empty.copy(logs = listOf(dose.copy(id = "r_20261221")))
        val newer = empty.copy(logs = listOf(dose.copy(updatedAt = 12)))
        val merged = smartLanMerge(older, newer, true)
        assertEquals(listOf(newer.logs.single()), merged.data.logs.filterNot { it.deleted })
        assertEquals(merged, smartLanMerge(merged.data, older, true))
        val undo = newer.copy(logs = listOf(dose.copy(updatedAt = 15, deleted = true)))
        assertTrue(smartLanMerge(older, undo, true).data.logs.all { it.deleted })
    }

    @Test fun missingDatesAndInventoryGrantNeverBecomeCurrentTimeOrOptIn() {
        val snap = decodeLanSnapshot("""{"deviceId":"old","deviceName":"old","hlcCounter":5,
            "meds":[{"id":"m","name":"old"}],"rules":[],"logs":[],"revisions":[]}""")
        assertEquals(0L, snap.meds.single().updatedAt)
        assertFalse(snap.shareInventory)
    }

    @Test fun newerNameAndNewerStockOnOppositeDevicesBothSurvive() {
        val renamed = med.copy(name = "新药名", updatedAt = 30,
            inventoryJson = """{"unit":"片","remaining":3,"updatedAt":10}""")
        val refilled = med.copy(updatedAt = 20,
            inventoryJson = """{"unit":"片","remaining":15,"updatedAt":20}""")
        val a = empty.copy(meds = listOf(renamed))
        val b = empty.copy(meds = listOf(refilled))
        val merged = smartLanMerge(a, b, true)
        assertEquals(merged, smartLanMerge(b, a, true))
        assertEquals(renamed.copy(inventoryJson = refilled.inventoryJson), merged.data.meds.single())
        assertEquals(renamed, smartLanMerge(a, b, false).data.meds.single())
    }
}
