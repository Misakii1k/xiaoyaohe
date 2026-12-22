package com.medbox.app.nativeapp.ui.sorting

import com.medbox.app.nativeapp.data.entity.IntakeLogEntity
import com.medbox.app.nativeapp.data.entity.MedicationEntity
import com.medbox.app.nativeapp.data.repository.IntakeAndInventoryRepository as Stock
import com.medbox.app.nativeapp.data.repository.InventoryUnitRules as Units
import com.medbox.app.nativeapp.domain.schedule.MedicationOccurrence
import com.medbox.app.nativeapp.domain.schedule.MedicationScheduleEngine as Schedule

internal val weekSlots = listOf("morning", "noon", "evening", "bedtime")
internal fun num(value: Double): String = Units.roundStock(value).toBigDecimal().stripTrailingZeros().toPlainString()

internal data class WeeklyCell(
    val amount: Double = 0.0,
    val note: String = "",
    val occurrence: MedicationOccurrence? = null
)

internal data class WeeklyCard(
    val id: String, val name: String, val spec: String, val photo: String?,
    val unit: String, val remaining: Double?, val cells: List<WeeklyCell>
) {
    val needed = Units.roundStock(cells.sumOf { it.amount })
    val limit: Int = run {
        var total = 0.0
        val firstMissing = cells.indexOfFirst {
            total = Units.roundStock(total + it.amount)
            total > (remaining ?: 0.0)
        }
        if (firstMissing < 0) cells.lastIndex else firstMissing - 1
    }
    fun quantity(end: Int): Double =
        Units.roundStock(cells.take(end.coerceIn(-1, limit) + 1).sumOf { it.amount })
}

internal data class WeeklyPlan(
    val dates: List<String>, val cards: List<WeeklyCard>, val deduct: Boolean, val warnings: List<String>
) {
    fun selected(ends: Map<String, Int>) = cards.flatMap { card ->
        val through = (ends[card.id] ?: card.limit).coerceIn(-1, card.limit)
        card.cells.take(through + 1).mapNotNull { it.occurrence }
    }
}

internal fun weeklyPlan(
    today: String, dates: List<String>, meds: List<MedicationEntity>,
    occurrences: List<MedicationOccurrence>, logs: List<IntakeLogEntity>,
    photos: Map<String, String>, deduct: Boolean
): WeeklyPlan {
    val warnings = linkedSetOf<String>()
    val byMed = occurrences.groupBy { it.medId }
    val cards = meds.filterNot { it.deleted }.sortedBy { it.id }.mapNotNull { med ->
        val scheduled = byMed[med.id] ?: return@mapNotNull null
        val inventory = Stock.decodeInventory(med.inventoryJson)
        val expiry = inventory?.expiryLocalDate ?: med.expiryLocalDate
        val available = inventory?.let {
            Units.roundStock(it.remaining - Stock.reservedDose(med, today, logs)).coerceAtLeast(0.0)
        }
        if (scheduled.any { it.slot !in weekSlots }) warnings.add("${med.name} · 自定义时段请单独核对")
        val grouped = scheduled.groupBy { it.localDate to it.slot }
        val unit = inventory?.unit.orEmpty()
        fun cell(date: String, slot: String): WeeklyCell {
            val entries = grouped[date to slot].orEmpty()
            if (entries.isEmpty()) return WeeklyCell()
            val occ = entries.singleOrNull()
            fun blocked(reason: String, note: String = "核对"): WeeklyCell {
                warnings.add("${med.name} · $reason")
                return WeeklyCell(note = note)
            }
            if (occ == null) return blocked("同一格有多条计划，请核对")
            val log = Schedule.findLogForOccurrence(occ, logs)
            if (log != null) return WeeklyCell(note = if (log.status == "taken") "已服" else "跳过")
            if (Units.isExpiredOn(expiry, date)) return blocked("过期后的格子已排除", "过期")
            if (inventory == null) return blocked("请先录入库存")
            val qty = occ.doseQuantity
            if (med.doseReviewRequired || qty == null || !qty.isFinite() || qty <= 0 ||
                !Units.areDoseUnitsCompatible(occ.doseUnit, unit) || Units.roundStock(qty) != qty
            ) return blocked("请先核对剂量和单位")
            val placed = Stock.sortedDose(med, occ.id, date)
            if (placed > qty) return blocked("已分量超过当前计划，请核对药盒")
            if (placed == qty) return WeeklyCell(note = "已分")
            if (placed > 0 && Stock.isOccurrencePreDeducted(med, occ.id, date) != deduct) {
                return blocked("补分请沿用原扣库存方式")
            }
            return WeeklyCell(Units.roundStock(qty - placed), if (placed > 0) "补" else "", occ)
        }
        val cells = dates.flatMap { date ->
            val row = weekSlots.map { cell(date, it) }
            if (row.all { it.amount == 0.0 && it.note.isBlank() } && scheduled.none { it.localDate == date }) {
                List(4) { WeeklyCell(note = "未排") }
            } else row
        }
        if (cells.none { it.amount > 0 }) return@mapNotNull null
        val card = WeeklyCard(med.id, med.name, med.dosageText, photos[med.id], unit, available, cells)
        if (card.needed > (available ?: 0.0)) warnings.add("${med.name} · 缺 ${num(card.needed - (available ?: 0.0))}$unit")
        card
    }
    return WeeklyPlan(dates, cards, deduct, warnings.toList())
}
