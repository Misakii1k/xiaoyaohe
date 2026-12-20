package com.medbox.app.nativeapp.data.repository

import androidx.room.withTransaction
import com.medbox.app.nativeapp.data.MedboxDatabase
import com.medbox.app.nativeapp.data.entity.IntakeLogEntity
import com.medbox.app.nativeapp.data.entity.InventoryOperationEntity
import com.medbox.app.nativeapp.data.entity.MedicationEntity
import com.medbox.app.nativeapp.data.entity.MedicationInventoryData
import com.medbox.app.nativeapp.data.entity.PreDeductionSnapshotData
import com.medbox.app.nativeapp.data.preferences.InventoryDeductionMode
import kotlinx.coroutines.flow.Flow
import kotlinx.serialization.encodeToString
import java.util.UUID

sealed class IntakeError(val code: String, message: String) : IllegalStateException(message) {
    class MedicationNotFound(medId: String) : IntakeError("med-not-found", "未找到药品：$medId")
    class MedicationExpired(medName: String) : IntakeError("expired", "$medName 已过有效期，请勿服用")
    class DoseUnitIncompatible(medName: String, doseUnit: String, invUnit: String) :
        IntakeError("dose-review-required", "$medName 的剂量单位（$doseUnit）与库存单位（$invUnit）不匹配")
    class InsufficientStock(medName: String, remaining: Double, required: Double, unit: String) :
        IntakeError("insufficient-stock", "$medName 库存不足（剩余 $remaining$unit，需要 $required$unit）")
    class UndoRejected(reason: String) : IntakeError("undo-rejected", reason)
}

data class OccurrenceTarget(
    val occurrenceId: String,
    val legacyLogId: String,
    val medId: String,
    val sourceRuleId: String,
    val scheduleRevisionId: String?,
    val slot: String,
    val localDate: String,
    val dueAt: Long
)

data class ConfirmIntakeResult(
    val log: IntakeLogEntity,
    val inventoryOperation: InventoryOperationEntity?,
    val alreadyTaken: Boolean,
    val preDeducted: Boolean
)

data class UndoIntakeResult(
    val restoredStock: Boolean,
    val undoOperation: InventoryOperationEntity?,
    val revertedFromPreDeducted: Boolean
)

data class PreDeductionOccurrenceItem(
    val occurrenceId: String,
    val legacyLogId: String,
    val doseQuantity: Double
)

data class PreDeductionResult(
    val deductedDelta: Double,
    val skippedAlreadyTakenCount: Int,
    val operation: InventoryOperationEntity?,
    val adviceMessage: String? = null
)

/**
 * Transactional repository enforcing atomic parity across intake logs, stock balances,
 * pre-deduction snapshots, and undo audit chains (`src/db/repositories/logsRepo.ts` + `inventoryRepo.ts`).
 */
class IntakeAndInventoryRepository(
    private val db: MedboxDatabase
) {
    private val medDao = db.medicationDao()
    private val logDao = db.intakeLogDao()
    private val opDao = db.inventoryOperationDao()

    fun observeIntakeLogs(startMillis: Long, endMillis: Long): Flow<List<IntakeLogEntity>> =
        logDao.observeByDueRange(startMillis, endMillis)

    fun observeInventoryOperations(): Flow<List<InventoryOperationEntity>> = opDao.observeAll()
    fun observeInventoryOperationsForMed(medId: String): Flow<List<InventoryOperationEntity>> =
        opDao.observeByMedId(medId)

    /**
     * Atomically confirms medication intake:
     * - Blocks expired medications.
     * - Idempotent when already `taken` (never double-deducts).
     * - Skips deduction if occurrence was already pre-deducted during sorting.
     * - Enforces unit compatibility; unstructured legacy doses do not block intake or guess stock.
     * - Links `IntakeLog.inventoryOperationLogId` <-> `InventoryOperationEntity.intakeLogId`.
     */
    suspend fun confirmIntake(
        target: OccurrenceTarget,
        nowMillis: Long
    ): ConfirmIntakeResult {
        return db.withTransaction {
            val med = medDao.getById(target.medId)
                ?: throw IntakeError.MedicationNotFound(target.medId)
            val inventory = decodeInventory(med.inventoryJson)
            val effectiveExpiry = inventory?.expiryLocalDate ?: med.expiryLocalDate
            if (InventoryUnitRules.isExpiredOn(effectiveExpiry, target.localDate)) {
                throw IntakeError.MedicationExpired(med.name)
            }

            val existing = logDao.findForOccurrence(target.occurrenceId, target.legacyLogId)
            if (existing != null && existing.status == "taken") {
                return@withTransaction ConfirmIntakeResult(
                    log = existing,
                    inventoryOperation = existing.inventoryOperationLogId?.let { opDao.getById(it) },
                    alreadyTaken = true,
                    preDeducted = existing.preDeducted
                )
            }

            val logId = existing?.id ?: target.occurrenceId
            val preDeducted = isOccurrencePreDeducted(med, target.occurrenceId, target.localDate)
            var createdOp: InventoryOperationEntity? = null
            var appliedDelta: Double? = null

            if (!preDeducted && inventory != null && med.doseQuantity != null && med.doseQuantity > 0.0 && !med.doseUnit.isNullOrBlank() && !med.doseReviewRequired) {
                if (!InventoryUnitRules.areDoseUnitsCompatible(med.doseUnit, inventory.unit)) {
                    throw IntakeError.DoseUnitIncompatible(med.name, med.doseUnit, inventory.unit)
                }
                val prev = InventoryUnitRules.roundStock(inventory.remaining)
                val requested = InventoryUnitRules.roundStock(med.doseQuantity)
                val deducted = InventoryUnitRules.roundStock(minOf(prev, requested))
                if (deducted > 0.0) {
                    val nextRemaining = InventoryUnitRules.roundStock((prev - deducted).coerceAtLeast(0.0))
                    val opId = "invop_${UUID.randomUUID()}"
                    val op = InventoryOperationEntity(
                        id = opId,
                        medId = med.id,
                        action = "deduct",
                        previousRemaining = prev,
                        newRemaining = nextRemaining,
                        delta = -deducted,
                        unit = inventory.unit,
                        source = "intake",
                        canUndo = true,
                        intakeLogId = logId,
                        undoneLogId = null,
                        note = "确认服药扣减",
                        timestamp = nowMillis
                    )
                    opDao.upsert(op)
                    val updatedInventory = inventory.copy(remaining = nextRemaining, updatedAt = nowMillis)
                    medDao.upsert(
                        med.copy(
                            inventoryJson = MedboxJson.encodeToString(updatedInventory),
                            updatedAt = nowMillis
                        )
                    )
                    createdOp = op
                    appliedDelta = deducted
                }
            }

            val newLog = IntakeLogEntity(
                id = logId,
                occurrenceId = target.occurrenceId,
                scheduleRevisionId = target.scheduleRevisionId,
                sourceRuleId = target.sourceRuleId,
                medId = target.medId,
                slot = target.slot,
                dueAt = target.dueAt,
                status = "taken",
                actedAt = nowMillis,
                preDeducted = preDeducted,
                inventoryDelta = appliedDelta,
                inventoryOperationLogId = createdOp?.id,
                deleted = false,
                updatedAt = nowMillis,
                extraJson = existing?.extraJson
            )
            logDao.upsert(newLog)

            ConfirmIntakeResult(
                log = newLog,
                inventoryOperation = createdOp,
                alreadyTaken = false,
                preDeducted = preDeducted
            )
        }
    }

    /**
     * Marks an occurrence skipped. If it was previously `taken` (non-pre-deducted),
     * safely reverts the linked inventory deduction first.
     */
    suspend fun skipIntake(
        target: OccurrenceTarget,
        nowMillis: Long
    ): IntakeLogEntity {
        return db.withTransaction {
            val existing = logDao.findForOccurrence(target.occurrenceId, target.legacyLogId)
            if (existing != null && existing.status == "taken") {
                revertLinkedIntakeInventoryEffectInternal(existing, nowMillis)
            }
            val skipped = IntakeLogEntity(
                id = existing?.id ?: target.occurrenceId,
                occurrenceId = target.occurrenceId,
                scheduleRevisionId = target.scheduleRevisionId,
                sourceRuleId = target.sourceRuleId,
                medId = target.medId,
                slot = target.slot,
                dueAt = target.dueAt,
                status = "skipped",
                actedAt = nowMillis,
                preDeducted = false,
                inventoryDelta = null,
                inventoryOperationLogId = null,
                deleted = false,
                updatedAt = nowMillis,
                extraJson = existing?.extraJson
            )
            logDao.upsert(skipped)
            skipped
        }
    }

    /**
     * Undoes a `taken` or `skipped` intake record within the undo flow.
     * Enforces all 8 anti-double-rollback invariants and NEVER rolls back pre-deducted sorting stock.
     */
    suspend fun undoIntake(
        occurrenceId: String,
        legacyLogId: String,
        nowMillis: Long
    ): UndoIntakeResult {
        return db.withTransaction {
            val existing = logDao.findForOccurrence(occurrenceId, legacyLogId)
                ?: return@withTransaction UndoIntakeResult(
                    restoredStock = false,
                    undoOperation = null,
                    revertedFromPreDeducted = false
                )

            val wasPreDeducted = existing.preDeducted
            val undoOp = if (existing.status == "taken") {
                revertLinkedIntakeInventoryEffectInternal(existing, nowMillis)
            } else {
                null
            }
            logDao.deleteById(existing.id)
            UndoIntakeResult(
                restoredStock = undoOp != null,
                undoOperation = undoOp,
                revertedFromPreDeducted = wasPreDeducted
            )
        }
    }

    /**
     * Records sorting-wizard pre-deduction with dual-mode guard, anti-double-deduction against
     * already confirmed intakes, differential top-up when dose increases on the same day,
     * and non-refunding physical advice when dose decreases (`logsRepo.ts:recordPreDeduction`).
     */
    suspend fun recordPreDeduction(
        medId: String,
        localDate: String,
        occurrences: List<PreDeductionOccurrenceItem>,
        deductionMode: InventoryDeductionMode,
        nowMillis: Long
    ): PreDeductionResult {
        if (deductionMode == InventoryDeductionMode.Intake) {
            return PreDeductionResult(
                deductedDelta = 0.0,
                skippedAlreadyTakenCount = 0,
                operation = null,
                adviceMessage = null
            )
        }

        return db.withTransaction {
            val med = medDao.getById(medId) ?: throw IntakeError.MedicationNotFound(medId)
            val inventory = decodeInventory(med.inventoryJson)
            val prevSnapshot = decodePreDeduction(med.preDeductionJson)?.takeIf { it.date == localDate }
            val prevDoses = prevSnapshot?.dosesByOccurrenceId ?: buildFallbackDoseMap(prevSnapshot)

            var skippedTaken = 0
            var totalDiff = 0.0
            var decreaseDetected = false
            val updatedDoses = prevDoses.toMutableMap()
            val updatedOccIds = (prevSnapshot?.occurrenceIds ?: emptyList()).toMutableSet()

            for (item in occurrences) {
                val existingLog = logDao.findForOccurrence(item.occurrenceId, item.legacyLogId)
                if (existingLog != null && existingLog.status == "taken" && !existingLog.preDeducted && (existingLog.inventoryDelta ?: 0.0) > 0.0) {
                    skippedTaken += 1
                    continue
                }
                val prevDose = prevDoses[item.occurrenceId] ?: 0.0
                val currentDose = InventoryUnitRules.roundStock(item.doseQuantity.coerceAtLeast(0.0))
                val diff = InventoryUnitRules.roundStock(currentDose - prevDose)
                if (diff > 0.0) {
                    totalDiff = InventoryUnitRules.roundStock(totalDiff + diff)
                } else if (diff < 0.0) {
                    decreaseDetected = true
                }
                updatedDoses[item.occurrenceId] = currentDose
                updatedOccIds.add(item.occurrenceId)
            }

            var createdOp: InventoryOperationEntity? = null
            var updatedInventory = inventory

            if (totalDiff > 0.0 && inventory != null) {
                if (!med.doseUnit.isNullOrBlank() && !InventoryUnitRules.areDoseUnitsCompatible(med.doseUnit, inventory.unit)) {
                    throw IntakeError.DoseUnitIncompatible(med.name, med.doseUnit, inventory.unit)
                }
                val prevRem = InventoryUnitRules.roundStock(inventory.remaining)
                if (prevRem + 1e-6 < totalDiff) {
                    throw IntakeError.InsufficientStock(med.name, prevRem, totalDiff, inventory.unit)
                }
                val nextRem = InventoryUnitRules.roundStock((prevRem - totalDiff).coerceAtLeast(0.0))
                val op = InventoryOperationEntity(
                    id = "invop_${UUID.randomUUID()}",
                    medId = med.id,
                    action = "deduct",
                    previousRemaining = prevRem,
                    newRemaining = nextRem,
                    delta = -totalDiff,
                    unit = inventory.unit,
                    source = "wizard",
                    canUndo = false,
                    intakeLogId = null,
                    undoneLogId = null,
                    note = if (prevSnapshot == null) "分药预扣库存" else "分药调大剂量补扣差额",
                    timestamp = nowMillis
                )
                opDao.upsert(op)
                createdOp = op
                updatedInventory = inventory.copy(remaining = nextRem, updatedAt = nowMillis)
            }

            val nextSnapshot = PreDeductionSnapshotData(
                date = localDate,
                occurrenceIds = updatedOccIds.toList(),
                dosesByOccurrenceId = updatedDoses,
                totalDose = InventoryUnitRules.roundStock(updatedDoses.values.sum()),
                deductedAt = nowMillis
            )

            medDao.upsert(
                med.copy(
                    inventoryJson = updatedInventory?.let { MedboxJson.encodeToString(it) },
                    preDeductionJson = MedboxJson.encodeToString(nextSnapshot),
                    lastPreDeductedAt = nowMillis,
                    updatedAt = nowMillis
                )
            )

            PreDeductionResult(
                deductedDelta = if (createdOp != null) totalDiff else 0.0,
                skippedAlreadyTakenCount = skippedTaken,
                operation = createdOp,
                adviceMessage = if (decreaseDetected) "今日剂量已调小，建议从药盒取出多余药片放回药瓶" else null
            )
        }
    }

    /**
     * Adjusts stock (set / add / deduct / mark_empty) in a single atomic transaction with full audit log.
     */
    suspend fun adjustInventory(
        medId: String,
        action: String,
        amount: Double,
        unit: String,
        source: String,
        note: String? = null,
        canUndo: Boolean = true,
        nowMillis: Long
    ): InventoryOperationEntity {
        return db.withTransaction {
            val med = medDao.getById(medId) ?: throw IntakeError.MedicationNotFound(medId)
            val existing = decodeInventory(med.inventoryJson)
            if (existing != null && !InventoryUnitRules.areDoseUnitsCompatible(unit, existing.unit)) {
                throw IntakeError.DoseUnitIncompatible(med.name, unit, existing.unit)
            }
            val effectiveUnit = existing?.unit ?: unit
            val prev = InventoryUnitRules.roundStock(existing?.remaining ?: 0.0)
            val sanitizedAmount = InventoryUnitRules.roundStock(amount.coerceAtLeast(0.0))
            val next = when (action) {
                "set" -> sanitizedAmount
                "add" -> InventoryUnitRules.roundStock(prev + sanitizedAmount)
                "deduct" -> InventoryUnitRules.roundStock((prev - sanitizedAmount).coerceAtLeast(0.0))
                "mark_empty" -> 0.0
                else -> throw IllegalArgumentException("Unsupported inventory action: $action")
            }
            val delta = InventoryUnitRules.roundStock(next - prev)
            val op = InventoryOperationEntity(
                id = "invop_${UUID.randomUUID()}",
                medId = med.id,
                action = action,
                previousRemaining = prev,
                newRemaining = next,
                delta = delta,
                unit = effectiveUnit,
                source = source,
                canUndo = canUndo,
                intakeLogId = null,
                undoneLogId = null,
                note = note,
                timestamp = nowMillis
            )
            opDao.upsert(op)
            val updatedInventory = (existing ?: MedicationInventoryData(remaining = next, unit = effectiveUnit))
                .copy(remaining = next, updatedAt = nowMillis)
            medDao.upsert(
                med.copy(
                    inventoryJson = MedboxJson.encodeToString(updatedInventory),
                    updatedAt = nowMillis
                )
            )
            op
        }
    }

    /**
     * Undoes the latest undoable inventory operation for a medication.
     * If the operation came from `intake`, atomically unlinks the corresponding `IntakeLogEntity`
     * so a subsequent intake undo cannot double-restore stock.
     */
    suspend fun undoInventoryOperation(
        operationId: String,
        nowMillis: Long
    ): InventoryOperationEntity {
        return db.withTransaction {
            val target = opDao.getById(operationId)
                ?: throw IntakeError.UndoRejected("未找到可撤销的库存记录")
            if (!target.canUndo || target.action == "undo") {
                throw IntakeError.UndoRejected("该库存记录不可撤销")
            }
            val allForMed = opDao.listByMedId(target.medId)
            val latestEffective = findLatestEffectiveOperation(allForMed)
            if (latestEffective == null || latestEffective.id != target.id) {
                throw IntakeError.UndoRejected("仅支持撤销最近一次有效库存操作")
            }
            val med = medDao.getById(target.medId)
                ?: throw IntakeError.MedicationNotFound(target.medId)
            val inventory = decodeInventory(med.inventoryJson)
                ?: throw IntakeError.UndoRejected("药品当前无库存信息")
            if (!InventoryUnitRules.areDoseUnitsCompatible(target.unit, inventory.unit)) {
                throw IntakeError.UndoRejected("库存单位已变更，无法撤销")
            }
            if (!InventoryUnitRules.isSameStock(inventory.remaining, target.newRemaining)) {
                throw IntakeError.UndoRejected("库存已在后续操作中变化，无法撤销")
            }

            // If linked to an intake log, detach the intake log's inventory reference first.
            if (target.source == "intake" && !target.intakeLogId.isNullOrBlank()) {
                val linkedIntake = logDao.getById(target.intakeLogId)
                if (linkedIntake != null && linkedIntake.inventoryOperationLogId == target.id) {
                    logDao.upsert(
                        linkedIntake.copy(
                            inventoryDelta = null,
                            inventoryOperationLogId = null,
                            updatedAt = nowMillis
                        )
                    )
                }
            }

            val restored = InventoryUnitRules.roundStock(target.previousRemaining)
            val undoDelta = InventoryUnitRules.roundStock(restored - inventory.remaining)
            opDao.upsert(target.copy(canUndo = false))
            val undoOp = InventoryOperationEntity(
                id = "invop_${UUID.randomUUID()}",
                medId = target.medId,
                action = "undo",
                previousRemaining = inventory.remaining,
                newRemaining = restored,
                delta = undoDelta,
                unit = inventory.unit,
                source = "undo",
                canUndo = false,
                intakeLogId = target.intakeLogId,
                undoneLogId = target.id,
                note = "撤销库存变动",
                timestamp = nowMillis
            )
            opDao.upsert(undoOp)
            medDao.upsert(
                med.copy(
                    inventoryJson = MedboxJson.encodeToString(
                        inventory.copy(remaining = restored, updatedAt = nowMillis)
                    ),
                    updatedAt = nowMillis
                )
            )
            undoOp
        }
    }

    /**
     * 8-invariant guard matching `src/db/repositories/logsRepo.ts:revertLinkedIntakeInventoryEffect`.
     */
    private suspend fun revertLinkedIntakeInventoryEffectInternal(
        intake: IntakeLogEntity,
        nowMillis: Long
    ): InventoryOperationEntity? {
        if (intake.status != "taken" || intake.preDeducted) return null
        val linkedDelta = intake.inventoryDelta ?: return null
        val linkedOpId = intake.inventoryOperationLogId ?: return null
        if (linkedDelta <= 0.0 || linkedOpId.isBlank()) return null

        val linkedOp = opDao.getById(linkedOpId) ?: return null
        if (!linkedOp.canUndo) return null
        if (linkedOp.medId != intake.medId || linkedOp.action != "deduct" || linkedOp.intakeLogId != intake.id) return null
        if (!InventoryUnitRules.isSameStock(-linkedOp.delta, linkedDelta)) return null

        val allForMed = opDao.listByMedId(intake.medId)
        val latestEffective = findLatestEffectiveOperation(allForMed) ?: return null
        if (latestEffective.id != linkedOp.id) return null

        val med = medDao.getById(intake.medId) ?: return null
        val inventory = decodeInventory(med.inventoryJson) ?: return null
        if (!InventoryUnitRules.areDoseUnitsCompatible(linkedOp.unit, inventory.unit)) return null
        if (!InventoryUnitRules.isSameStock(inventory.remaining, linkedOp.newRemaining)) return null

        val restored = InventoryUnitRules.roundStock(linkedOp.previousRemaining)
        opDao.upsert(linkedOp.copy(canUndo = false))
        val undoOp = InventoryOperationEntity(
            id = "invop_${UUID.randomUUID()}",
            medId = intake.medId,
            action = "undo",
            previousRemaining = inventory.remaining,
            newRemaining = restored,
            delta = InventoryUnitRules.roundStock(restored - inventory.remaining),
            unit = inventory.unit,
            source = "undo",
            canUndo = false,
            intakeLogId = intake.id,
            undoneLogId = linkedOp.id,
            note = "撤销服药恢复库存",
            timestamp = nowMillis
        )
        opDao.upsert(undoOp)
        medDao.upsert(
            med.copy(
                inventoryJson = MedboxJson.encodeToString(
                    inventory.copy(remaining = restored, updatedAt = nowMillis)
                ),
                updatedAt = nowMillis
            )
        )
        return undoOp
    }

    companion object {
        fun findLatestEffectiveOperation(ops: List<InventoryOperationEntity>): InventoryOperationEntity? {
            val undoneIds = ops.mapNotNull { it.undoneLogId }.toSet()
            return ops
                .asSequence()
                .filter { it.action != "undo" && it.id !in undoneIds }
                .sortedWith(compareByDescending<InventoryOperationEntity> { it.timestamp }.thenByDescending { it.id })
                .firstOrNull()
        }

        fun isOccurrencePreDeducted(
            med: MedicationEntity,
            occurrenceId: String,
            localDate: String
        ): Boolean {
            val snapshot = decodePreDeduction(med.preDeductionJson)
            if (snapshot != null && snapshot.date == localDate) {
                if (occurrenceId in snapshot.occurrenceIds || occurrenceId in snapshot.dosesByOccurrenceId) {
                    return true
                }
            }
            return false
        }

        fun decodeInventory(json: String?): MedicationInventoryData? {
            if (json.isNullOrBlank()) return null
            return runCatching { MedboxJson.decodeFromString<MedicationInventoryData>(json) }.getOrNull()
        }

        fun decodePreDeduction(json: String?): PreDeductionSnapshotData? {
            if (json.isNullOrBlank()) return null
            return runCatching { MedboxJson.decodeFromString<PreDeductionSnapshotData>(json) }.getOrNull()
        }

        private fun buildFallbackDoseMap(snapshot: PreDeductionSnapshotData?): Map<String, Double> {
            if (snapshot == null || snapshot.occurrenceIds.isEmpty()) return emptyMap()
            val perOcc = InventoryUnitRules.roundStock(snapshot.totalDose / snapshot.occurrenceIds.size)
            return snapshot.occurrenceIds.associateWith { perOcc }
        }
    }
}
