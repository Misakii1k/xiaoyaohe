package com.medbox.app.nativeapp.sync.lan

import com.medbox.app.nativeapp.data.entity.*
import com.medbox.app.nativeapp.data.repository.MedboxJson
import com.medbox.app.nativeapp.data.repository.IntakeAndInventoryRepository
import com.medbox.app.nativeapp.sync.cloud.CloudMedicineBundle
import kotlinx.serialization.json.*

/** Missing dates from older native clients are unknown, never the time of receipt. */
internal fun decodeLanSnapshot(raw: String): LanSyncSnapshotPayload {
    val parsed = MedboxJson.parseToJsonElement(raw).jsonObject.toMutableMap()
    fun dates(name: String, vararg fields: String) {
        val rows = parsed[name]?.jsonArray ?: return
        parsed[name] = JsonArray(rows.map { element ->
            val row = element.jsonObject
            if (fields.all { row[it] != null && row[it] != JsonNull }) row
            else JsonObject(row.toMutableMap().apply {
                fields.forEach { if (get(it) == null || get(it) == JsonNull) put(it, JsonPrimitive(0L)) }
            })
        })
    }
    dates("meds", "createdAt", "updatedAt")
    dates("rules", "createdAt", "updatedAt")
    dates("logs", "updatedAt")
    dates("inventoryLogs", "timestamp")
    dates("revisions", "createdAt")
    // Older snapshots without an explicit inventory grant must never replace private stock.
    if (!parsed.containsKey("shareInventory")) parsed["shareInventory"] = JsonPrimitive(false)
    return MedboxJson.decodeFromJsonElement<LanSyncSnapshotPayload>(JsonObject(parsed))
}

internal data class LanMergeResult(val data: CloudMedicineBundle, val conflicts: Int)

internal fun mergeLanData(local: CloudMedicineBundle, remote: CloudMedicineBundle, inventory: Boolean) =
    smartLanMerge(local, remote, inventory).data

/** No common ancestor is assumed. Missing rows say nothing about deletion. */
internal fun smartLanMerge(local: CloudMedicineBundle, remote: CloudMedicineBundle, inventory: Boolean): LanMergeResult {
    var conflicts = 0
    fun <T : Any> merge(
        ours: List<T>, theirs: List<T>, id: (T) -> String, time: (T) -> Long,
        deleted: (T) -> Boolean = { false },
        owner: (T) -> String = { "" },
        immutable: Boolean = false
    ): List<T> {
        val existing = ours.associateBy(id)
        val incoming = theirs.associateBy(id)
        require(incoming.size == theirs.size && incoming.keys.none { it.isBlank() }) { "收到的记录编号无效" }
        return (existing.keys + incoming.keys).sorted().map { key ->
            val a = existing[key]
            val b = incoming[key]
            if (a == null) return@map requireNotNull(b)
            if (b == null || a == b) return@map a
            val left = time(a)
            val right = time(b)
            when {
                immutable || owner(a) != owner(b) || left <= 0L || right <= 0L -> { conflicts++; a }
                left > right -> a
                right > left -> b
                deleted(a) != deleted(b) -> if (deleted(a)) a else b
                else -> { conflicts++; a }
            }
        }
    }

    val medsById = local.meds.associateBy { it.id }
    val logsById = local.logs.associateBy { it.id }
    val peerMeds = remote.meds.associateBy { it.id }
    val meds = merge(
        local.meds, if (inventory) remote.meds else remote.meds.map { med ->
            val old = medsById[med.id]
            med.copy(inventoryJson = old?.inventoryJson, lastPreDeductedAt = old?.lastPreDeductedAt,
                preDeductionJson = old?.preDeductionJson, extraJson = old?.extraJson)
        }, MedicationEntity::id, MedicationEntity::updatedAt, MedicationEntity::deleted
    ).map { med ->
        // Editing a name must not roll back a newer stock count from the other phone.
        if (!inventory || med.deleted) return@map med
        val a = medsById[med.id] ?: return@map med
        val b = peerMeds[med.id] ?: return@map med
        if (a.deleted || b.deleted || a.inventoryJson == b.inventoryJson) return@map med
        val left = IntakeAndInventoryRepository.decodeInventory(a.inventoryJson) ?: return@map med
        val right = IntakeAndInventoryRepository.decodeInventory(b.inventoryJson) ?: return@map med
        if (left.updatedAt <= 0 || right.updatedAt <= 0 || left.updatedAt == right.updatedAt) return@map med
        val source = if (left.updatedAt > right.updatedAt) a else b
        med.copy(inventoryJson = source.inventoryJson, preDeductionJson = source.preDeductionJson,
            lastPreDeductedAt = source.lastPreDeductedAt)
    }
    val rules = merge(local.rules, remote.rules, ReminderRuleEntity::id, ReminderRuleEntity::updatedAt,
        ReminderRuleEntity::deleted, ReminderRuleEntity::medId)

    val logs = merge(
        local.logs, if (inventory) remote.logs else remote.logs.map { log ->
            val old = logsById[log.id]
            val link = old?.takeIf { !it.deleted && !log.deleted && it.status == log.status }
            log.copy(inventoryOperationLogId = link?.inventoryOperationLogId, inventoryDelta = link?.inventoryDelta,
                preDeducted = link?.preDeducted ?: false, extraJson = old?.extraJson)
        }, IntakeLogEntity::id, ::logTime, IntakeLogEntity::deleted, IntakeLogEntity::medId
    ).groupBy { it.medId to occurrenceKey(it) }.values.flatMap { rows ->
        if (rows.size == 1 || rows.all { it.deleted }) return@flatMap rows
        // The same dose can be keyed as rule_YYYYMMDD on one device and occurrence:rule:date on another.
        val newestTime = rows.maxOf(::logTime)
        val newest = rows.filter { logTime(it) == newestTime }
        if (rows.any { logTime(it) <= 0L } || (newest.size > 1 && newest.none { it.deleted })) {
            conflicts++
            return@flatMap rows.mapNotNull { logsById[it.id] }
        }
        val winner = newest.firstOrNull { it.deleted } ?: newest.single()
        rows.map { row ->
            if (row === winner || row.deleted) row
            else row.copy(deleted = true, inventoryDelta = null, inventoryOperationLogId = null, preDeducted = false)
        }
    }.sortedBy { it.id }

    val operations = if (!inventory) local.inventoryLogs else {
        val undone = (local.inventoryLogs + remote.inventoryLogs).filterNot { it.canUndo }.mapTo(hashSetOf()) { it.id }
        fun normalized(items: List<InventoryOperationEntity>) =
            items.map { if (it.id in undone && it.canUndo) it.copy(canUndo = false) else it }
        val active = logs.associate { it.id to it.takeUnless { log -> log.deleted }?.inventoryOperationLogId }
        merge(normalized(local.inventoryLogs), normalized(remote.inventoryLogs),
            InventoryOperationEntity::id, InventoryOperationEntity::timestamp, owner = InventoryOperationEntity::medId
        ).map { op ->
            if (op.source == "intake" && op.canUndo && op.intakeLogId != null && active[op.intakeLogId] != op.id)
                op.copy(canUndo = false)
            else op
        }
    }
    val revisions = merge(local.scheduleRevisions, remote.scheduleRevisions, ScheduleRevisionEntity::id,
        ScheduleRevisionEntity::createdAt, immutable = true)
    return LanMergeResult(CloudMedicineBundle(meds, rules, logs, operations, revisions), conflicts)
}

private fun logTime(log: IntakeLogEntity): Long =
    log.updatedAt.takeIf { it > 0L } ?: if (log.deleted) 0L else log.actedAt ?: 0L

private val legacyOccurrence = Regex("""(.+)_(\d{4})(\d{2})(\d{2})""")

private fun occurrenceKey(log: IntakeLogEntity): String {
    log.occurrenceId?.takeIf { it.isNotBlank() }?.let { return it }
    val match = legacyOccurrence.matchEntire(log.id) ?: return log.id
    val (rule, year, month, day) = match.destructured
    return "occurrence:$rule:$year-$month-$day"
}
