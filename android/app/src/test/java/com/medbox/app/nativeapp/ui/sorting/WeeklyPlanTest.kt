package com.medbox.app.nativeapp.ui.sorting

import com.medbox.app.nativeapp.data.entity.IntakeLogEntity
import com.medbox.app.nativeapp.data.entity.MedicationEntity
import com.medbox.app.nativeapp.data.entity.MedicationInventoryData
import com.medbox.app.nativeapp.data.repository.MedboxJson
import com.medbox.app.nativeapp.domain.schedule.MedicationOccurrence
import kotlinx.serialization.encodeToString
import org.junit.Assert.*
import org.junit.Test
import java.time.LocalDate

class WeeklyPlanTest {
    private val dates = List(7) { LocalDate.parse("2026-12-28").plusDays(it.toLong()).toString() }
    private val drug = MedicationEntity(
        id = "m", name = "示例", doseQuantity = 1.0, doseUnit = "片", createdAt = 1, updatedAt = 1,
        inventoryJson = MedboxJson.encodeToString(MedicationInventoryData(10.0, "片"))
    )
    private fun dose(date: String, slot: String, amount: Double = 1.0) = MedicationOccurrence(
        "occurrence:$slot:$date", "m", slot, "rev", date, slot, 1, "08:00", emptyList(), amount, "片", "log-$slot-$date"
    )
    private val week = dates.flatMap { listOf(dose(it, "morning"), dose(it, "evening")) }

    private fun plan(
        entries: List<MedicationOccurrence> = week, med: MedicationEntity = drug, logs: List<IntakeLogEntity> = emptyList()
    ) = weeklyPlan(dates.first(), dates, listOf(med), entries, logs, emptyMap(), true)

    @Test fun weeklyShortageLimitsSelectionToCompleteSlotsAcrossYearBoundary() {
        val plan = plan()
        val card = plan.cards.single()
        assertEquals(28, card.cells.size)
        assertEquals(14.0, card.needed, 0.0)
        assertTrue(plan.warnings.single().contains("缺 4片"))
        assertEquals(10, plan.selected(emptyMap()).size)
        assertEquals(week.take(10), plan.selected(mapOf("m" to 99)))
        assertEquals(week.take(3), plan.selected(mapOf("m" to 4)))
        assertEquals(0.0, card.quantity(-1), 0.0)
        assertTrue(plan.selected(mapOf("m" to -1)).isEmpty())
    }

    @Test fun restDaysAndDoseChangesKeepTheirGridPositions() {
        val p = plan(week.filterNot { it.localDate == dates[2] }.map {
            if (it.localDate >= dates[5]) it.copy(doseQuantity = 0.5) else it
        })
        val card = p.cards.single()
        assertTrue(card.cells.subList(8, 12).all { it.note == "未排" })
        assertEquals(0.5, card.cells[26].amount, 0.0)
        assertEquals(10.0, card.needed, 0.0)
        assertTrue(p.warnings.isEmpty())
        assertNotEquals(plan().signature(), p.signature())
    }

    @Test fun excludeTakenSkippedExpiredAndAmbiguousEntries() {
        val logs = week.take(2).mapIndexed { i, occ ->
            IntakeLogEntity(id = occ.legacyLogId, medId = "m", slot = occ.slot, dueAt = 1L,
                status = if (i == 0) "taken" else "skipped", updatedAt = 1L)
        }
        val plan = plan(week + week[2], drug.copy(expiryLocalDate = dates[1]), logs)
        assertEquals(listOf(week[3]), plan.selected(emptyMap()))
        assertEquals("已服", plan.cards.single().cells[0].note)
        assertEquals("跳过", plan.cards.single().cells[2].note)
        assertEquals("核对", plan.cards.single().cells[4].note)
        assertEquals("过期", plan.cards.single().cells[8].note)
        assertTrue(plan(med = drug.copy(inventoryJson = null)).cards.isEmpty())
        assertTrue(plan(med = drug.copy(doseReviewRequired = true)).cards.isEmpty())
    }
}
