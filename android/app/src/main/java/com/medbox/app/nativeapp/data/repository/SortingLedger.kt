package com.medbox.app.nativeapp.data.repository

import com.medbox.app.nativeapp.data.entity.IntakeLogEntity
import com.medbox.app.nativeapp.data.entity.MedicationEntity
import com.medbox.app.nativeapp.data.entity.MedicationInventoryData
import com.medbox.app.nativeapp.data.entity.PreDeductionSnapshotData
import com.medbox.app.nativeapp.data.preferences.InventoryDeductionMode
import com.medbox.app.nativeapp.data.repository.InventoryUnitRules.roundStock
import com.medbox.app.nativeapp.domain.schedule.MedicationScheduleEngine
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.decodeFromJsonElement
import kotlinx.serialization.json.encodeToJsonElement
import kotlinx.serialization.json.jsonObject

/** Flat date index inside the existing medication JSON, also preserved by cloud and LAN sync. */
internal object SortingLedger {
    fun read(json: String?): PreDeductionSnapshotData? {
        if (json.isNullOrBlank()) return null
        return runCatching {
            val obj = MedboxJson.parseToJsonElement(json).jsonObject
            // Web exports localDate/updatedAt. Android <= 1.5.7 used date/deductedAt.
            val normalized = obj.toMutableMap()
            obj["localDate"]?.let { normalized.putIfAbsent("date", it) }
            obj["updatedAt"]?.let { normalized.putIfAbsent("deductedAt", it) }
            MedboxJson.decodeFromJsonElement<PreDeductionSnapshotData>(JsonObject(normalized))
        }.getOrNull()
    }

    fun day(root: PreDeductionSnapshotData?, date: String): PreDeductionSnapshotData? =
        if (root?.date == date) root else root?.otherDays?.get(date)

    fun paid(day: PreDeductionSnapshotData?, id: String): Double {
        if (day == null) return 0.0
        day.dosesByOccurrenceId[id]?.let { return it }
        if (id !in day.occurrenceIds || day.dosesByOccurrenceId.isNotEmpty()) return 0.0
        return roundStock(day.totalDose / day.occurrenceIds.size)
    }

    fun reserved(root: PreDeductionSnapshotData?, fromDate: String, logs: List<IntakeLogEntity>): Double {
        if (root == null) return 0.0
        val taken = logs.asSequence().filter { it.status == "taken" && !it.deleted }
            .flatMap { sequenceOf(it.id, it.occurrenceId) }.toSet()
        return roundStock((root.otherDays.values + root).filter { it.date >= fromDate }.sumOf { day ->
            day.pendingByOccurrenceId.entries.sumOf { (id, quantity) ->
                val legacy = id.removePrefix("occurrence:").removeSuffix(":${day.date}") +
                    "_" + day.date.replace("-", "")
                if (id in taken || legacy in taken) 0.0 else quantity
            }
        })
    }

    data class Change(val json: String?, val deduction: Double, val decreased: Boolean)

    fun plan(
        med: MedicationEntity,
        inventory: MedicationInventoryData,
        items: Map<String, List<PreDeductionOccurrenceItem>>,
        mode: InventoryDeductionMode,
        now: Long,
        today: String,
        logs: List<IntakeLogEntity>
    ): Change {
        val root = read(med.preDeductionJson)
        val invalid = "${med.name} 的分药记录需核对，未扣库存"
        require(med.preDeductionJson.isNullOrBlank() || root != null) { invalid }
        val days = root?.otherDays.orEmpty().toMutableMap()
        if (root != null) {
            require(root.date !in days && days.all { (key, day) -> day.date == key && day.otherDays.isEmpty() }) { invalid }
            days[root.date] = root.copy(otherDays = emptyMap())
            require(days.values.all { day ->
                MedicationScheduleEngine.isLocalDate(day.date) &&
                    day.occurrenceIds.distinct().size == day.occurrenceIds.size &&
                    (day.totalDose == 0.0 || day.occurrenceIds.isNotEmpty() || day.dosesByOccurrenceId.isNotEmpty()) &&
                    day.pendingByOccurrenceId.values.all { it.isFinite() && it > 0.0 }
            }) { invalid }
        }
        val seen = mutableSetOf<String>()
        var needed = 0.0
        var decreased = false
        for ((date, requests) in items) {
            require(MedicationScheduleEngine.isLocalDate(date)) { invalid }
            if (InventoryUnitRules.isExpiredOn(inventory.expiryLocalDate ?: med.expiryLocalDate, date)) {
                throw IntakeError.MedicationExpired(med.name)
            }
            val previous = days[date]
            val paid = previous?.dosesByOccurrenceId.orEmpty().toMutableMap()
            val pending = previous?.pendingByOccurrenceId.orEmpty().toMutableMap()
            if (previous != null) {
                require(previous.doseUnit == null || InventoryUnitRules.areDoseUnitsCompatible(previous.doseUnit, inventory.unit)) { invalid }
                for (id in previous.occurrenceIds) {
                    paid.putIfAbsent(id, SortingLedger.paid(previous, id))
                }
                require(paid.keys.none { it in pending } && (paid.values + pending.values).all { it.isFinite() && it > 0 }) { invalid }
            }
            var changed = false
            for (item in requests) {
                val id = item.occurrenceId
                require(id.isNotBlank() && seen.add(id)) { "同一次服药不能重复分装" }
                val qty = roundStock(item.doseQuantity)
                require(qty > 0 && qty == item.doseQuantity && !med.doseReviewRequired) { "请先核对${med.name}的剂量" }
                val old = paid[id] ?: pending[id] ?: 0.0
                val diff = roundStock(qty - old)
                if (diff < 0) decreased = true
                if (diff <= 0) continue
                val payNow = mode == InventoryDeductionMode.Sort
                require(if (payNow) id !in pending else id !in paid) { "补分${med.name}时请沿用原扣库存方式" }
                if (payNow) paid[id] = qty else pending[id] = qty
                needed = roundStock(needed + diff)
                changed = true
            }
            if (changed) {
                days[date] = PreDeductionSnapshotData(
                    date, paid.keys.toList(), paid, roundStock(paid.values.sum()),
                    if (mode == InventoryDeductionMode.Sort) now else previous?.deductedAt ?: 0L,
                    doseUnit = inventory.unit, pendingByOccurrenceId = pending
                )
            }
        }
        if (needed == 0.0) return Change(null, 0.0, decreased)
        val available = roundStock(inventory.remaining - reserved(root, today, logs)).coerceAtLeast(0.0)
        if (needed > available) throw IntakeError.InsufficientStock(med.name, available, needed, inventory.unit)
        val primary = days.keys.filter { it >= today }.minOrNull() ?: days.keys.max()
        val head = days.remove(primary)!!.copy(otherDays = days)
        val encoded = MedboxJson.encodeToJsonElement(head).jsonObject
        val json = JsonObject(encoded + mapOf("localDate" to JsonPrimitive(primary), "updatedAt" to JsonPrimitive(now)))
        return Change(json.toString(), if (mode == InventoryDeductionMode.Sort) needed else 0.0, decreased)
    }
}
