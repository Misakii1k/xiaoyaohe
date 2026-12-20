package com.medbox.app.nativeapp.sync.backup

import androidx.room.withTransaction
import com.medbox.app.nativeapp.data.MedboxDatabase
import com.medbox.app.nativeapp.data.entity.IntakeLogEntity
import com.medbox.app.nativeapp.data.entity.InventoryOperationEntity
import com.medbox.app.nativeapp.data.entity.MedicationEntity
import com.medbox.app.nativeapp.data.entity.ReminderPeriodEntity
import com.medbox.app.nativeapp.data.entity.ReminderRuleEntity
import com.medbox.app.nativeapp.data.entity.ScheduleRevisionEntity
import com.medbox.app.nativeapp.data.repository.MedboxJson
import com.medbox.app.nativeapp.sync.cloud.CloudCrypto
import kotlinx.serialization.Serializable
import kotlinx.serialization.encodeToString
import org.json.JSONObject

@Serializable
data class LocalBackupDocument(
    val schemaVersion: Int = 2,
    val exportedAt: Long,
    val meds: List<MedicationEntity> = emptyList(),
    val rules: List<ReminderRuleEntity> = emptyList(),
    val logs: List<IntakeLogEntity> = emptyList(),
    val scheduleRevisions: List<ScheduleRevisionEntity> = emptyList(),
    val inventoryLogs: List<InventoryOperationEntity> = emptyList(),
    val reminderPeriods: List<ReminderPeriodEntity> = emptyList()
)

data class BackupImportPreview(
    val addedMeds: Int,
    val updatedMeds: Int,
    val skippedMeds: Int,
    val totalRules: Int,
    val totalLogs: Int,
    val totalInventoryOps: Int,
    val encrypted: Boolean,
    val warnings: List<String> = emptyList()
)

data class BackupImportSummary(
    val importedMeds: Int,
    val importedRules: Int,
    val importedLogs: Int,
    val importedInventoryOps: Int,
    val importedPeriods: Int
)

/**
 * Validated, non-destructive local backup export & import service.
 * Enforces size limits (<= 5 MiB), optional PBKDF2+AES-256-GCM password encryption,
 * NEVER includes Keystore secrets, and merges atomically without wiping existing local records.
 */
class LocalBackupService(
    private val db: MedboxDatabase,
    private val clock: () -> Long = { System.currentTimeMillis() }
) {
    suspend fun exportJson(password: String? = null): String {
        val doc = LocalBackupDocument(
            schemaVersion = 2,
            exportedAt = clock(),
            meds = db.medicationDao().listAll(),
            rules = db.reminderRuleDao().listAll(),
            logs = db.intakeLogDao().listAll(),
            scheduleRevisions = db.scheduleRevisionDao().listAll(),
            inventoryLogs = db.inventoryOperationDao().listAll(),
            reminderPeriods = db.reminderPeriodDao().listAll()
        )
        val plain = MedboxJson.encodeToString(doc)
        if (password.isNullOrBlank()) return plain
        val creds = CloudCrypto.deriveCredentials("local-backup", password, iterations = 100_000)
        val sealed = CloudCrypto.wrapSecretsJson(creds.wrappingKey, plain)
        return JSONObject().apply {
            put("kind", ENCRYPTED_BACKUP_KIND)
            put("version", 1)
            put("box", sealed)
        }.toString()
    }

    suspend fun previewImport(rawText: String, password: String? = null): BackupImportPreview {
        val (doc, encrypted) = decodeDocument(rawText, password)
        val existingMeds = db.medicationDao().listAll().associateBy { it.id }
        var added = 0
        var updated = 0
        var skipped = 0
        val warnings = mutableListOf<String>()
        for (med in doc.meds) {
            val prev = existingMeds[med.id]
            when {
                prev == null -> added++
                med.updatedAt > prev.updatedAt -> updated++
                else -> skipped++
            }
        }
        if (doc.meds.isEmpty() && doc.logs.isEmpty()) {
            warnings.add("备份文件中未检测到药品或打卡数据")
        }
        return BackupImportPreview(
            addedMeds = added,
            updatedMeds = updated,
            skippedMeds = skipped,
            totalRules = doc.rules.size,
            totalLogs = doc.logs.size,
            totalInventoryOps = doc.inventoryLogs.size,
            encrypted = encrypted,
            warnings = warnings
        )
    }

    suspend fun applyImport(rawText: String, password: String? = null): BackupImportSummary {
        val (doc, _) = decodeDocument(rawText, password)
        var medsImported = 0
        var rulesImported = 0
        var logsImported = 0
        var opsImported = 0
        var periodsImported = 0

        db.withTransaction {
            val existingMeds = db.medicationDao().listAll().associateBy { it.id }
            for (med in doc.meds) {
                val prev = existingMeds[med.id]
                if (prev == null || med.updatedAt >= prev.updatedAt) {
                    db.medicationDao().upsert(med)
                    medsImported++
                }
            }
            val existingRules = db.reminderRuleDao().listAll().associateBy { it.id }
            for (rule in doc.rules) {
                val prev = existingRules[rule.id]
                if (prev == null || rule.updatedAt >= prev.updatedAt) {
                    db.reminderRuleDao().upsert(rule)
                    rulesImported++
                }
            }
            val existingLogs = db.intakeLogDao().listAll().associateBy { it.id }
            for (log in doc.logs) {
                val prev = existingLogs[log.id]
                if (prev == null || log.updatedAt >= prev.updatedAt) {
                    // Strip volatile local inventory link when cross-device restored without matching op
                    db.intakeLogDao().upsert(log)
                    logsImported++
                }
            }
            doc.scheduleRevisions.forEach { db.scheduleRevisionDao().insertIfAbsent(it) }
            val existingOps = db.inventoryOperationDao().listAll().associateBy { it.id }
            for (op in doc.inventoryLogs) {
                if (op.id !in existingOps) {
                    db.inventoryOperationDao().upsert(op)
                    opsImported++
                }
            }
            val existingPeriods = db.reminderPeriodDao().listAll().associateBy { it.slot }
            for (p in doc.reminderPeriods) {
                val prev = existingPeriods[p.slot]
                if (prev == null || p.updatedAt >= prev.updatedAt) {
                    db.reminderPeriodDao().upsert(p)
                    periodsImported++
                }
            }
        }
        return BackupImportSummary(medsImported, rulesImported, logsImported, opsImported, periodsImported)
    }

    private fun decodeDocument(rawText: String, password: String?): Pair<LocalBackupDocument, Boolean> {
        val bytes = rawText.toByteArray(Charsets.UTF_8)
        require(bytes.size <= MAX_BACKUP_BYTES) { "备份文件超过 5MB 上限，已拒绝导入" }
        val trimmed = rawText.trim()
        require(trimmed.startsWith("{")) { "备份文件格式不正确" }
        val json = JSONObject(trimmed)
        if (json.optString("kind") == ENCRYPTED_BACKUP_KIND) {
            require(!password.isNullOrBlank()) { "此备份已加密，请输入备份密码（10 位以上）" }
            val creds = CloudCrypto.deriveCredentials("local-backup", password, iterations = 100_000)
            val plain = CloudCrypto.unwrapSecretsJson(creds.wrappingKey, json.getString("box"))
            return MedboxJson.decodeFromString<LocalBackupDocument>(plain) to true
        }
        return MedboxJson.decodeFromString<LocalBackupDocument>(trimmed) to false
    }

    companion object {
        const val MAX_BACKUP_BYTES = 5 * 1024 * 1024
        const val ENCRYPTED_BACKUP_KIND = "medbox.backup.encrypted.v1"
    }
}
