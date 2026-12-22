package com.medbox.app.nativeapp.sync.cloud

import com.medbox.app.nativeapp.data.entity.IntakeLogEntity
import com.medbox.app.nativeapp.data.entity.InventoryOperationEntity
import com.medbox.app.nativeapp.data.entity.MedicationEntity
import com.medbox.app.nativeapp.data.entity.MedicationInventoryData
import com.medbox.app.nativeapp.data.entity.ReminderRuleEntity
import com.medbox.app.nativeapp.data.entity.ScheduleRevisionEntity
import com.medbox.app.nativeapp.data.repository.IntakeAndInventoryRepository
import com.medbox.app.nativeapp.data.repository.InventoryUnitRules
import com.medbox.app.nativeapp.data.repository.MedboxJson
import kotlinx.serialization.encodeToString
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlin.math.abs
import kotlin.math.max

data class CloudMedicineBundle(
    val meds: List<MedicationEntity>,
    val rules: List<ReminderRuleEntity>,
    val logs: List<IntakeLogEntity>,
    val inventoryLogs: List<InventoryOperationEntity>,
    val scheduleRevisions: List<ScheduleRevisionEntity>
)

/**
 * Commutative, idempotent 3-way merge engine ported from `src/cloud/syncMerge.ts`:
 * - Single-side edit wins cleanly against common base.
 * - Dual-side concurrent edits pick newer timestamp, breaking ties by canonical sorted-key JSON order.
 * - Duplicate same-occurrence check-ins across offline devices deduplicate both the IntakeLog and its linked InventoryOperation.
 * - Commutative additive/intake inventory operations on top of common base replay cleanly without losing restocks!
 */
object CloudThreeWayMerger {

    fun canonicalJson(element: JsonElement): String = when (element) {
        is JsonObject -> element.entries
            .sortedBy { it.key }
            .joinToString(prefix = "{", postfix = "}", separator = ",") { (k, v) ->
                "${MedboxJson.encodeToString(k)}:${canonicalJson(v)}"
            }
        is JsonArray -> element.joinToString(prefix = "[", postfix = "]", separator = ",") { canonicalJson(it) }
        is JsonPrimitive -> element.toString()
    }

    fun <T> pickNewer(
        left: T,
        right: T,
        leftTime: Long,
        rightTime: Long,
        canonicalizer: (T) -> String
    ): T {
        val leftCanon = canonicalizer(left)
        val rightCanon = canonicalizer(right)
        if (leftCanon == rightCanon) return left
        if (leftTime != rightTime) return if (leftTime > rightTime) left else right
        return if (leftCanon >= rightCanon) left else right
    }

    fun <T> choose(
        base: T?,
        local: T?,
        remote: T?,
        localTime: Long,
        remoteTime: Long,
        canonicalizer: (T?) -> String
    ): T? {
        val lCanon = canonicalizer(local)
        val rCanon = canonicalizer(remote)
        val bCanon = canonicalizer(base)
        if (lCanon == rCanon || rCanon == bCanon) return local
        if (lCanon == bCanon) return remote
        if (local == null) return remote
        if (remote == null) return local
        return pickNewer(local, remote, localTime, remoteTime) { canonicalizer(it) }
    }

    fun mergeBundle(
        base: CloudMedicineBundle?,
        local: CloudMedicineBundle,
        remote: CloudMedicineBundle
    ): CloudMedicineBundle {
        val duplicateOpIds = HashSet<String>()

        // 1. Merge intake logs with duplicate same-occurrence check-in dedup
        val mergedLogs = mergeById(
            base = base?.logs.orEmpty(),
            local = local.logs,
            remote = remote.logs,
            idOf = { it.id }
        ) { before, left, right ->
            val lTime = max(left?.updatedAt ?: 0L, left?.actedAt ?: 0L)
            val rTime = max(right?.updatedAt ?: 0L, right?.actedAt ?: 0L)
            if (left == right) return@mergeById left
            if (before != null) {
                if (right == before) return@mergeById left
                if (left == before) return@mergeById right
            }
            if (left == null) return@mergeById right
            if (right == null) return@mergeById left

            if (left.deleted != right.deleted) {
                // A newer undo must beat the old check-in, regardless of inventory operation IDs.
                return@mergeById if (lTime != rTime) {
                    if (lTime > rTime) left else right
                } else if (left.deleted) left else right
            }
            if (before == null && !left.deleted &&
                left.status == right.status &&
                left.medId == right.medId &&
                left.dueAt == right.dueAt &&
                left.slot == right.slot &&
                left.preDeducted == right.preDeducted &&
                left.inventoryDelta == right.inventoryDelta
            ) {
                val lOp = left.inventoryOperationLogId.orEmpty()
                val rOp = right.inventoryOperationLogId.orEmpty()
                val keepLeft = if (lOp == rOp) {
                    pickNewer(left, right, lTime, rTime) { it.toString() } === left
                } else {
                    lOp < rOp
                }
                val winner = if (keepLeft) left else right
                val loser = if (keepLeft) right else left
                val loserOpId = loser.inventoryOperationLogId
                if (!loserOpId.isNullOrBlank() && loserOpId != winner.inventoryOperationLogId) {
                    duplicateOpIds.add(loserOpId)
                }
                return@mergeById winner
            }

            if (lTime != rTime) return@mergeById if (lTime > rTime) left else right
            val lRank = statusRank(left.status)
            val rRank = statusRank(right.status)
            if (lRank != rRank) return@mergeById if (lRank > rRank) left else right
            pickNewer(left, right, lTime, rTime) { it.toString() }
        }

        // 2. Merge inventory operations & drop deduplicated intake ops
        val baseOpIds = base?.inventoryLogs.orEmpty().map { it.id }.toSet()
        val localFreshOps = local.inventoryLogs.filter { it.id !in baseOpIds }
        val remoteFreshOps = remote.inventoryLogs.filter { it.id !in baseOpIds }

        val mergedOpsMutable = mergeById(
            base = base?.inventoryLogs.orEmpty(),
            local = local.inventoryLogs,
            remote = remote.inventoryLogs,
            idOf = { it.id }
        ) { before, left, right ->
            choose(before, left, right, left?.timestamp ?: 0L, right?.timestamp ?: 0L) { it.toString() }
        }.filterNot { it.id in duplicateOpIds }.toMutableList()

        // 3. Merge medications with commutative inventory replay & delete-vs-activity resolution
        val localActivity = bundleMaxTime(local)
        val remoteActivity = bundleMaxTime(remote)

        val mergedMeds = mergeById(
            base = base?.meds.orEmpty(),
            local = local.meds,
            remote = remote.meds,
            idOf = { it.id }
        ) { before, left, right ->
            if (left == null || right == null) {
                return@mergeById choose(before, left, right, left?.updatedAt ?: 0L, right?.updatedAt ?: 0L) { it.toString() }
            }
            val medLocalOps = localFreshOps.filter { it.medId == left.id }
            val medRemoteOps = remoteFreshOps.filter { it.medId == right.id }
            val medMergedFreshOps = mergedOpsMutable.filter { it.medId == left.id && it.id !in baseOpIds }
            mergeMedication(
                base = before,
                local = left,
                remote = right,
                localOps = medLocalOps,
                remoteOps = medRemoteOps,
                mergedFreshOps = medMergedFreshOps,
                allOpsOut = mergedOpsMutable,
                localActivity = localActivity,
                remoteActivity = remoteActivity
            )
        }

        // 4. Merge reminder rules
        val mergedRules = mergeById(
            base = base?.rules.orEmpty(),
            local = local.rules,
            remote = remote.rules,
            idOf = { it.id }
        ) { before, left, right ->
            choose(before, left, right, left?.updatedAt ?: 0L, right?.updatedAt ?: 0L) { it.toString() }
        }

        // 5. Merge append-only schedule revisions
        val mergedRevisions = mergeById(
            base = base?.scheduleRevisions.orEmpty(),
            local = local.scheduleRevisions,
            remote = remote.scheduleRevisions,
            idOf = { it.id }
        ) { before, left, right ->
            choose(before, left, right, left?.createdAt ?: 0L, right?.createdAt ?: 0L) { it.toString() }
        }

        return CloudMedicineBundle(
            meds = mergedMeds,
            rules = mergedRules,
            logs = mergedLogs,
            inventoryLogs = mergedOpsMutable.sortedBy { it.id },
            scheduleRevisions = mergedRevisions
        )
    }

    private fun mergeMedication(
        base: MedicationEntity?,
        local: MedicationEntity,
        remote: MedicationEntity,
        localOps: List<InventoryOperationEntity>,
        remoteOps: List<InventoryOperationEntity>,
        mergedFreshOps: List<InventoryOperationEntity>,
        allOpsOut: MutableList<InventoryOperationEntity>,
        localActivity: Long,
        remoteActivity: Long
    ): MedicationEntity {
        val lTime = local.updatedAt
        val rTime = remote.updatedAt

        if (local.deleted != remote.deleted) {
            val lEff = if (local.deleted) lTime else max(lTime, localActivity)
            val rEff = if (remote.deleted) rTime else max(rTime, remoteActivity)
            val winner = pickNewer(local, remote, lEff, rEff) { it.toString() }
            if (winner.deleted) return winner.copy(updatedAt = max(lTime, rTime))
        }

        val baseInv = IntakeAndInventoryRepository.decodeInventory(base?.inventoryJson)
        val leftInv = IntakeAndInventoryRepository.decodeInventory(local.inventoryJson)
        val rightInv = IntakeAndInventoryRepository.decodeInventory(remote.inventoryJson)

        val winnerBase = pickNewer(local, remote, lTime, rTime) { it.toString() }
        val mergedReminderAt = maxNullable(leftInv?.lastReminderAt, rightInv?.lastReminderAt)
        val baseInvKey = inventoryMaterialKey(baseInv)
        val leftInvKey = inventoryMaterialKey(leftInv)
        val rightInvKey = inventoryMaterialKey(rightInv)

        var resolvedInvJson: String? = when {
            leftInvKey == rightInvKey -> {
                if (leftInv != null && rightInv != null) {
                    val maxInvUpdatedAt = max(leftInv.updatedAt, rightInv.updatedAt)
                    if (local.inventoryJson == remote.inventoryJson) {
                        local.inventoryJson
                    } else {
                        val chosen = if (winnerBase === local) leftInv else rightInv
                        MedboxJson.encodeToString(
                            chosen.copy(
                                lastReminderAt = mergedReminderAt,
                                updatedAt = maxInvUpdatedAt
                            )
                        )
                    }
                } else {
                    winnerBase.inventoryJson
                }
            }
            base != null && leftInvKey != baseInvKey && rightInvKey == baseInvKey ->
                withMergedReminderAt(local.inventoryJson, leftInv, mergedReminderAt)
            base != null && leftInvKey == baseInvKey && rightInvKey != baseInvKey ->
                withMergedReminderAt(remote.inventoryJson, rightInv, mergedReminderAt)
            leftInv != null && rightInv != null -> {
                val leftInvTime = leftInv.updatedAt.takeIf { it > 0L } ?: lTime
                val rightInvTime = rightInv.updatedAt.takeIf { it > 0L } ?: rTime
                val chosen = pickNewer(leftInv, rightInv, leftInvTime, rightInvTime) { MedboxJson.encodeToString(it) }
                val chosenJson = if (chosen === leftInv) local.inventoryJson else remote.inventoryJson
                withMergedReminderAt(chosenJson, chosen, mergedReminderAt)
            }
            else -> {
                val leftInvTime = leftInv?.updatedAt?.takeIf { it > 0L } ?: lTime
                val rightInvTime = rightInv?.updatedAt?.takeIf { it > 0L } ?: rTime
                if (leftInvTime != rightInvTime) {
                    if (leftInvTime > rightInvTime) local.inventoryJson else remote.inventoryJson
                } else {
                    winnerBase.inventoryJson
                }
            }
        }

        if (baseInv != null && leftInv != null && rightInv != null && localOps.isNotEmpty() && remoteOps.isNotEmpty()) {
            fun validCommutative(ops: List<InventoryOperationEntity>, targetRem: Double): Boolean {
                val allCompatible = ops.all {
                    InventoryUnitRules.areDoseUnitsCompatible(it.unit, baseInv.unit) &&
                        (it.action == "add" || it.source in COMMUTATIVE_INVENTORY_SOURCES)
                }
                if (!allCompatible) return false
                val replayed = ops
                    .sortedWith(compareBy<InventoryOperationEntity> { it.timestamp }.thenBy { it.id })
                    .fold(baseInv.remaining) { acc, op -> max(0.0, InventoryUnitRules.roundStock(acc + op.delta)) }
                return abs(replayed - targetRem) < 1e-6
            }
            if (InventoryUnitRules.areDoseUnitsCompatible(leftInv.unit, baseInv.unit) &&
                InventoryUnitRules.areDoseUnitsCompatible(rightInv.unit, baseInv.unit) &&
                validCommutative(localOps, leftInv.remaining) && validCommutative(remoteOps, rightInv.remaining)
            ) {
                var rem = baseInv.remaining
                val sortedFresh = mergedFreshOps.sortedWith(compareBy<InventoryOperationEntity> { it.timestamp }.thenBy { it.id })
                for (op in sortedFresh) {
                    val prev = rem
                    rem = max(0.0, InventoryUnitRules.roundStock(rem + op.delta))
                    val idx = allOpsOut.indexOfFirst { it.id == op.id }
                    if (idx >= 0) {
                        allOpsOut[idx] = op.copy(previousRemaining = prev, newRemaining = rem)
                    }
                }
                val leftMetaTime = leftInv.updatedAt.takeIf { it > 0L } ?: lTime
                val rightMetaTime = rightInv.updatedAt.takeIf { it > 0L } ?: rTime
                val metaWinner = pickNewer(leftInv, rightInv, leftMetaTime, rightMetaTime) { MedboxJson.encodeToString(it) }
                val mergedInv = metaWinner.copy(
                    remaining = rem,
                    lastReminderAt = mergedReminderAt,
                    updatedAt = max(leftInv.updatedAt, rightInv.updatedAt)
                )
                resolvedInvJson = MedboxJson.encodeToString(mergedInv)
            }
        }

        val localPreTime = local.lastPreDeductedAt
            ?: if (local.preDeductionJson != null) (leftInv?.updatedAt?.takeIf { it > 0L } ?: lTime) else 0L
        val remotePreTime = remote.lastPreDeductedAt
            ?: if (remote.preDeductionJson != null) (rightInv?.updatedAt?.takeIf { it > 0L } ?: rTime) else 0L
        val resolvedPreDeductionJson = choose(
            base?.preDeductionJson,
            local.preDeductionJson,
            remote.preDeductionJson,
            localPreTime,
            remotePreTime
        ) { it ?: "" }
        val resolvedLastPreDeductedAt = if (resolvedPreDeductionJson != null) {
            maxNullable(local.lastPreDeductedAt, remote.lastPreDeductedAt)
        } else {
            null
        }

        return winnerBase.copy(
            inventoryJson = resolvedInvJson,
            preDeductionJson = resolvedPreDeductionJson,
            lastPreDeductedAt = resolvedLastPreDeductedAt,
            deleted = local.deleted && remote.deleted,
            updatedAt = max(lTime, rTime)
        )
    }

    private val COMMUTATIVE_INVENTORY_SOURCES = setOf("intake", "wizard", "batch_deduct", "undo")

    private fun inventoryMaterialKey(inv: MedicationInventoryData?): String {
        if (inv == null) return "null"
        return MedboxJson.encodeToString(inv.copy(lastReminderAt = null, updatedAt = 0L))
    }

    private fun maxNullable(a: Long?, b: Long?): Long? = when {
        a == null -> b
        b == null -> a
        else -> max(a, b)
    }

    private fun withMergedReminderAt(
        rawJson: String?,
        inv: MedicationInventoryData?,
        mergedReminderAt: Long?
    ): String? {
        if (inv == null || mergedReminderAt == null || inv.lastReminderAt == mergedReminderAt) return rawJson
        return MedboxJson.encodeToString(inv.copy(lastReminderAt = mergedReminderAt))
    }

    private fun <T> mergeById(
        base: List<T>,
        local: List<T>,
        remote: List<T>,
        idOf: (T) -> String,
        resolve: (before: T?, left: T?, right: T?) -> T?
    ): List<T> {
        val bMap = base.associateBy(idOf)
        val lMap = local.associateBy(idOf)
        val rMap = remote.associateBy(idOf)
        val allIds = (lMap.keys + rMap.keys).sorted()
        return allIds.mapNotNull { id -> resolve(bMap[id], lMap[id], rMap[id]) }
    }

    private fun statusRank(status: String): Int = when (status) {
        "taken" -> 2
        "skipped" -> 1
        else -> 0
    }

    private fun bundleMaxTime(b: CloudMedicineBundle): Long {
        var maxT = 0L
        b.meds.forEach { if (it.updatedAt > maxT) maxT = it.updatedAt }
        b.rules.forEach { if (it.updatedAt > maxT) maxT = it.updatedAt }
        b.logs.forEach {
            val t = max(it.updatedAt, it.actedAt ?: 0L)
            if (t > maxT) maxT = t
        }
        b.inventoryLogs.forEach { if (it.timestamp > maxT) maxT = it.timestamp }
        b.scheduleRevisions.forEach { if (it.createdAt > maxT) maxT = it.createdAt }
        return maxT
    }
}
