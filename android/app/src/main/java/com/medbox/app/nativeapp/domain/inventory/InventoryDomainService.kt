package com.medbox.app.nativeapp.domain.inventory

import com.medbox.app.nativeapp.data.entity.IntakeLogEntity
import com.medbox.app.nativeapp.data.entity.MedicationEntity
import com.medbox.app.nativeapp.data.entity.MedicationInventoryData
import com.medbox.app.nativeapp.data.entity.ReminderRuleEntity
import com.medbox.app.nativeapp.data.entity.ScheduleRevisionEntity
import com.medbox.app.nativeapp.data.repository.IntakeAndInventoryRepository
import com.medbox.app.nativeapp.data.repository.InventoryUnitRules
import com.medbox.app.nativeapp.data.repository.MedboxJson
import com.medbox.app.nativeapp.data.repository.SortingLedger
import com.medbox.app.nativeapp.domain.schedule.MedicationScheduleEngine
import java.math.RoundingMode
import java.time.ZoneId
import kotlin.math.ceil
import kotlin.math.floor
import kotlin.math.max
import kotlin.math.min

data class StructuredDoseSuggestion(
    val quantity: Double,
    val unit: String
)

enum class StockHealthStatus(val urgencyOrder: Int) {
    Expired(0),
    Empty(1),
    Low(2),
    DaysLow(3),
    Shortfall(4),
    Expiring(5),
    Ok(6),
    Unset(7)
}

data class RestockBuyItem(
    val medId: String,
    val medName: String,
    val status: StockHealthStatus,
    val remaining: Double,
    val unit: String,
    val dailyConsumption: Double,
    val daysLeft: Int?,
    val recommendedQuantity: Double,
    val recommendedPackages: Int?,
    val packageUnit: String,
    val doseEstimated: Boolean,
    val expiryLocalDate: String?,
    val dosageText: String = "",
    val packageQuantity: Double? = null
)

data class RestockUncalculatedItem(
    val medId: String,
    val medName: String,
    val reason: String
)

data class RestockPlan(
    val today: String,
    val targetDays: Int,
    val needToBuy: List<RestockBuyItem>,
    val sufficientMedIds: List<String>,
    val uncalculated: List<RestockUncalculatedItem>
)

/**
 * Pure Kotlin parity port of `src/features/inventory.ts` (`suggestStructuredDose`,
 * `estimateDailyConsumption`, `getLowStockThreshold`, `calculateRestockPlan`).
 */
object InventoryDomainService {

    private val HALF_AFTER_UNIT = Regex("^(\\d+(?:\\.\\d+)?)\\s*([片粒颗丸袋支ml毫升mg毫克g克滴喷])半$")
    private val STANDARD_DOSE = Regex("^(\\d+(?:\\.\\d+)?)\\s*(片|粒|颗|丸|袋|支|mL|ml|毫升|mg|毫克|g|克|mcg|微克|μg|ug|滴|喷)", RegexOption.IGNORE_CASE)
    private val HALF_UNIT = Regex("^半\\s*(片|粒|颗|丸|袋|支)$")

    fun suggestStructuredDose(rawText: String?, fallbackUnit: String? = null): StructuredDoseSuggestion? {
        val text = rawText?.trim().orEmpty()
        if (text.isEmpty()) return null

        HALF_AFTER_UNIT.find(text)?.let { m ->
            val base = m.groupValues[1].toDoubleOrNull() ?: return null
            val unit = m.groupValues[2]
            return StructuredDoseSuggestion(InventoryUnitRules.roundStock(base + 0.5), unit)
        }
        HALF_UNIT.find(text)?.let { m ->
            return StructuredDoseSuggestion(0.5, m.groupValues[1])
        }
        STANDARD_DOSE.find(text)?.let { m ->
            val qty = m.groupValues[1].toDoubleOrNull() ?: return null
            if (qty <= 0.0) return null
            return StructuredDoseSuggestion(InventoryUnitRules.roundStock(qty), m.groupValues[2])
        }
        val bareNumber = text.toDoubleOrNull()
        if (bareNumber != null && bareNumber > 0.0 && !fallbackUnit.isNullOrBlank()) {
            return StructuredDoseSuggestion(InventoryUnitRules.roundStock(bareNumber), fallbackUnit.trim())
        }
        return null
    }

    fun getLowStockThreshold(inventory: MedicationInventoryData): Double {
        val explicit = inventory.lowThreshold
        if (explicit != null && explicit.isFinite() && explicit > 0.0) return explicit
        val pkg = inventory.packageQuantity?.takeIf { it.isFinite() && it > 0.0 } ?: 14.0
        return max(1.0, ceil(pkg * 0.2))
    }

    fun estimateDailyConsumption(
        med: MedicationEntity,
        rules: List<ReminderRuleEntity>,
        allowEstimatedDose: Boolean = false
    ): Pair<Double, Boolean> {
        val inventory = IntakeAndInventoryRepository.decodeInventory(med.inventoryJson)
        val activeRules = rules.filter { it.medId == med.id && !it.deleted && it.enabled }
        if (activeRules.isEmpty()) return 0.0 to false

        var doseQty = med.doseQuantity?.takeIf { it.isFinite() && it > 0.0 && !med.doseReviewRequired }
        var doseUnit = med.doseUnit?.trim()?.takeIf { it.isNotEmpty() && !med.doseReviewRequired }
        var estimated = false

        if (doseQty == null || doseUnit == null) {
            if (!allowEstimatedDose) return 0.0 to false
            val suggestion = suggestStructuredDose(med.amountPerDose, inventory?.unit) ?: return 0.0 to false
            doseQty = suggestion.quantity
            doseUnit = suggestion.unit
            estimated = true
        }

        if (inventory != null && !InventoryUnitRules.areDoseUnitsCompatible(doseUnit, inventory.unit)) {
            return 0.0 to false
        }

        val medDays = runCatching { MedboxJson.decodeFromString<List<Int>>(med.daysOfWeekJson) }.getOrDefault(emptyList())
        var dailyTotal = 0.0
        for (rule in activeRules) {
            val ruleDays = runCatching { MedboxJson.decodeFromString<List<Int>>(rule.daysOfWeekJson) }
                .getOrDefault(emptyList())
                .ifEmpty { medDays }
                .filter { it in 0..6 }
                .distinct()
            val weekFactor = if (ruleDays.isEmpty()) 1.0 else ruleDays.size.toDouble() / 7.0
            val cycleFactor = if (rule.cycleActiveDays != null && rule.cycleActiveDays > 0) {
                val active = rule.cycleActiveDays.toDouble()
                val rest = (rule.cycleRestDays ?: 0).coerceAtLeast(0).toDouble()
                active / (active + rest)
            } else {
                1.0
            }
            dailyTotal += doseQty * weekFactor * cycleFactor
        }
        return InventoryUnitRules.roundStock(dailyTotal) to estimated
    }

    private fun packageCount(quantity: Double, inventory: MedicationInventoryData): Int? =
        inventory.packageQuantity?.takeIf { it.isFinite() && it > 0.0 }?.let {
            quantity.toBigDecimal().divide(it.toBigDecimal(), 0, RoundingMode.CEILING)
                .min(Int.MAX_VALUE.toBigDecimal()).toInt()
        }

    /** A dated plan for the inventory screen. Never infer a dose from a free-text instruction. */
    fun calculateScheduledRestockPlan(
        meds: List<MedicationEntity>,
        rules: List<ReminderRuleEntity>,
        storedRevisions: List<ScheduleRevisionEntity>,
        logs: List<IntakeLogEntity>,
        today: String,
        targetDays: Int = 30,
        zoneId: ZoneId = ZoneId.systemDefault()
    ): RestockPlan {
        require(targetDays in 1..180)
        val revisions = MedicationScheduleEngine.resolveEffectiveRevisions(meds, rules, storedRevisions, today, zoneId)
        val last = MedicationScheduleEngine.addLocalDays(today, targetDays - 1L)
        val scheduled = MedicationScheduleEngine.generateOccurrences(revisions, today, last, zoneId)
            .groupBy { it.medId }
        val uncertain = revisions.filter { "cycle-start-missing" in it.reviewFlags }.mapTo(hashSetOf()) { it.id }
        val logsByMed = logs.groupBy { it.medId }
        val purchases = mutableListOf<RestockBuyItem>()
        val sufficient = mutableListOf<String>()
        val unknown = mutableListOf<RestockUncalculatedItem>()
        for (med in meds.filterNot { it.deleted }) {
            fun review(reason: String) {
                unknown.add(RestockUncalculatedItem(med.id, med.name, reason))
            }
            val inventory = IntakeAndInventoryRepository.decodeInventory(med.inventoryJson)
            if (inventory == null || !inventory.remaining.isFinite() || inventory.remaining < 0) {
                review("请核对库存")
                continue
            }
            val medLogs = logsByMed[med.id].orEmpty()
            val due = scheduled[med.id].orEmpty().filter { MedicationScheduleEngine.findLogForOccurrence(it, medLogs) == null }
            if (due.isEmpty()) {
                if (scheduled[med.id] != null || revisions.any { it.medId == med.id }) sufficient.add(med.id)
                else review("未设置用药计划")
                continue
            }
            if (due.any { it.scheduleRevisionId in uncertain }) {
                review("请核对周期起始日")
                continue
            }
            val ledger = SortingLedger.read(med.preDeductionJson)
            val reserved = SortingLedger.reserved(ledger, today, medLogs)
            if ((!med.preDeductionJson.isNullOrBlank() && ledger == null) || reserved > inventory.remaining) {
                review("请核对已分数量")
                continue
            }
            // Pending doses are included in remaining. Reserve them once, then apply each
            // sorted dose to its own occurrence only, even after switching deduction modes.
            var loose = InventoryUnitRules.roundStock(inventory.remaining - reserved)
            val expiry = inventory.expiryLocalDate ?: med.expiryLocalDate
            var needed = 0.0
            var shortage = 0.0
            var firstMissing: String? = null
            var problem: String? = null
            for (occ in due) {
                val amount = occ.doseQuantity
                if (med.doseReviewRequired || amount == null || !amount.isFinite() || amount <= 0.0 ||
                    amount != InventoryUnitRules.roundStock(amount) ||
                    !InventoryUnitRules.areDoseUnitsCompatible(occ.doseUnit, inventory.unit)
                ) {
                    problem = "请核对剂量和单位"
                    break
                }
                val day = SortingLedger.day(ledger, occ.localDate)
                val paid = SortingLedger.paid(day, occ.id)
                val pending = day?.pendingByOccurrenceId?.get(occ.id) ?: 0.0
                if (paid < 0 || pending < 0 || paid + pending > amount || (paid > 0 && pending > 0) ||
                    (day?.doseUnit != null && !InventoryUnitRules.areDoseUnitsCompatible(day.doseUnit, inventory.unit))
                ) {
                    problem = "请核对已分数量"
                    break
                }
                needed += amount
                val missing = if (InventoryUnitRules.isExpiredOn(expiry, occ.localDate)) {
                    amount
                } else {
                    val unfilled = InventoryUnitRules.roundStock(amount - paid - pending)
                    val fromStock = min(loose, unfilled)
                    loose = InventoryUnitRules.roundStock(loose - fromStock)
                    InventoryUnitRules.roundStock(unfilled - fromStock)
                }
                if (missing > 0 && firstMissing == null) firstMissing = occ.localDate
                shortage += missing
            }
            if (problem != null) {
                review(problem)
                continue
            }
            if (firstMissing == null) {
                sufficient.add(med.id)
                continue
            }
            val daysLeft = MedicationScheduleEngine.calendarDaysBetween(today, firstMissing).toInt()
            val deficit = InventoryUnitRules.roundStock(shortage)
            val status = when {
                InventoryUnitRules.isExpiredOn(expiry, today) -> StockHealthStatus.Expired
                inventory.remaining == 0.0 && daysLeft == 0 -> StockHealthStatus.Empty
                inventory.remaining <= getLowStockThreshold(inventory) -> StockHealthStatus.Low
                daysLeft < 7 -> StockHealthStatus.DaysLow
                else -> StockHealthStatus.Shortfall
            }
            purchases.add(RestockBuyItem(
                medId = med.id, medName = med.name, status = status,
                remaining = inventory.remaining, unit = inventory.unit,
                dailyConsumption = InventoryUnitRules.roundStock(needed / targetDays),
                daysLeft = daysLeft, recommendedQuantity = deficit,
                recommendedPackages = packageCount(deficit, inventory),
                packageUnit = inventory.packageUnit?.takeIf { it.isNotBlank() } ?: "盒",
                doseEstimated = false, expiryLocalDate = expiry,
                dosageText = med.dosageText, packageQuantity = inventory.packageQuantity
            ))
        }
        return RestockPlan(today, targetDays, purchases.sortedWith(
            compareBy<RestockBuyItem> { it.daysLeft }.thenBy { it.status.urgencyOrder }.thenBy { it.medName }
        ), sufficient, unknown)
    }

    fun calculateRestockPlan(
        meds: List<MedicationEntity>,
        rules: List<ReminderRuleEntity>,
        today: String,
        targetDays: Int = 30,
        alertDays: Int = 7,
        expiringDays: Int = 30,
        includeShortfallForTargetDays: Boolean = false
    ): RestockPlan {
        val needToBuy = mutableListOf<RestockBuyItem>()
        val sufficient = mutableListOf<String>()
        val uncalculated = mutableListOf<RestockUncalculatedItem>()

        for (med in meds.filterNot { it.deleted }) {
            val inventory = IntakeAndInventoryRepository.decodeInventory(med.inventoryJson)
            if (inventory == null) {
                uncalculated.add(RestockUncalculatedItem(med.id, med.name, "未录入库存"))
                continue
            }
            val (daily, estimated) = estimateDailyConsumption(med, rules, allowEstimatedDose = true)
            if (daily <= 0.0) {
                uncalculated.add(RestockUncalculatedItem(med.id, med.name, "缺少可用日耗或单位不匹配"))
                continue
            }

            val expiry = inventory.expiryLocalDate ?: med.expiryLocalDate
            val isExpired = InventoryUnitRules.isExpiredOn(expiry, today)
            val daysUntilExpiry = expiry?.takeIf { MedicationScheduleEngine.isLocalDate(it) }?.let {
                MedicationScheduleEngine.calendarDaysBetween(today, it).toInt()
            }
            val isExpiringSoon = !isExpired && daysUntilExpiry != null && daysUntilExpiry in 0..expiringDays
            val usableRemaining = when {
                isExpired -> 0.0
                // Count today and the expiry date, even when the alert window is shorter.
                includeShortfallForTargetDays && daysUntilExpiry != null ->
                    min(inventory.remaining, InventoryUnitRules.roundStock(daily * (daysUntilExpiry + 1)))
                isExpiringSoon ->
                    min(inventory.remaining, InventoryUnitRules.roundStock(daily * max(0, daysUntilExpiry)))
                else -> inventory.remaining
            }
            val daysLeft = floor(usableRemaining / daily).toInt()
            val threshold = getLowStockThreshold(inventory)
            val targetDeficit = InventoryUnitRules.roundStock(max(0.0, targetDays * daily - usableRemaining))

            val status = when {
                isExpired -> StockHealthStatus.Expired
                inventory.remaining <= 0.0 -> StockHealthStatus.Empty
                inventory.remaining <= threshold -> StockHealthStatus.Low
                daysLeft <= alertDays -> StockHealthStatus.DaysLow
                includeShortfallForTargetDays && targetDeficit > 0.0 -> StockHealthStatus.Shortfall
                isExpiringSoon -> StockHealthStatus.Expiring
                else -> StockHealthStatus.Ok
            }

            // The low-stock alert must not inflate a target-period shopping list.
            val recommendedQty = if (includeShortfallForTargetDays) targetDeficit else {
                max(targetDeficit, InventoryUnitRules.roundStock(threshold - usableRemaining))
            }
            if (status == StockHealthStatus.Ok || recommendedQty <= 0.0) {
                sufficient.add(med.id)
                continue
            }

            val recommendedPackages = packageCount(recommendedQty, inventory)

            needToBuy.add(
                RestockBuyItem(
                    medId = med.id,
                    medName = med.name,
                    status = status,
                    remaining = inventory.remaining,
                    unit = inventory.unit,
                    dailyConsumption = daily,
                    daysLeft = daysLeft,
                    recommendedQuantity = recommendedQty,
                    recommendedPackages = recommendedPackages,
                    packageUnit = inventory.packageUnit?.takeIf { it.isNotBlank() } ?: "盒",
                    doseEstimated = estimated,
                    dosageText = med.dosageText, packageQuantity = inventory.packageQuantity,
                    expiryLocalDate = expiry
                )
            )
        }

        val sortedBuy = needToBuy.sortedWith(
            compareBy<RestockBuyItem> { it.status.urgencyOrder }
                .thenBy { it.daysLeft ?: Int.MAX_VALUE }
                .thenBy { it.medName }
        )
        return RestockPlan(
            today = today,
            targetDays = targetDays,
            needToBuy = sortedBuy,
            sufficientMedIds = sufficient,
            uncalculated = uncalculated
        )
    }
}
