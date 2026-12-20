package com.medbox.app.nativeapp.data.repository

import androidx.room.withTransaction
import com.medbox.app.nativeapp.data.MedboxDatabase
import com.medbox.app.nativeapp.data.entity.MedicationEntity
import com.medbox.app.nativeapp.data.entity.ReminderPeriodEntity
import com.medbox.app.nativeapp.data.entity.ReminderRuleEntity
import com.medbox.app.nativeapp.data.entity.ScheduleRevisionEntity
import kotlinx.coroutines.flow.Flow
import kotlinx.serialization.encodeToString
import kotlinx.serialization.json.Json
import java.nio.charset.StandardCharsets

val MedboxJson = Json {
    ignoreUnknownKeys = true
    encodeDefaults = true
    explicitNulls = false
}

class MedicationRepository(
    private val db: MedboxDatabase
) {
    private val medDao = db.medicationDao()
    private val ruleDao = db.reminderRuleDao()
    private val revisionDao = db.scheduleRevisionDao()
    private val periodDao = db.reminderPeriodDao()

    fun observeActiveMedications(): Flow<List<MedicationEntity>> = medDao.observeActive()
    fun observeDeletedMedications(): Flow<List<MedicationEntity>> = medDao.observeDeleted()
    fun observeMedication(id: String): Flow<MedicationEntity?> = medDao.observeById(id)
    fun observeActiveRules(): Flow<List<ReminderRuleEntity>> = ruleDao.observeActive()
    fun observeRulesForMed(medId: String): Flow<List<ReminderRuleEntity>> = ruleDao.observeByMedId(medId)
    fun observeReminderPeriods(): Flow<List<ReminderPeriodEntity>> = periodDao.observeAll()
    fun observeScheduleRevisions(): Flow<List<ScheduleRevisionEntity>> = revisionDao.observeAll()

    suspend fun getMedication(id: String): MedicationEntity? = medDao.getById(id)
    suspend fun listActiveMedications(): List<MedicationEntity> = medDao.listActive()
    suspend fun listActiveRules(): List<ReminderRuleEntity> = ruleDao.listActive()
    suspend fun listScheduleRevisions(): List<ScheduleRevisionEntity> = revisionDao.listAll()
    suspend fun listReminderPeriods(): List<ReminderPeriodEntity> = periodDao.listAll()

    /**
     * Atomically saves a medication, its reminder rules, and append-only schedule revisions.
     */
    suspend fun saveMedicationWithRules(
        medication: MedicationEntity,
        rules: List<ReminderRuleEntity>,
        effectiveDate: String,
        nowMillis: Long
    ) {
        db.withTransaction {
            medDao.upsert(medication)
            val existingRules = ruleDao.listByMedIdIncludingDeleted(medication.id)
            val incomingIds = rules.map { it.id }.toSet()

            // Soft-delete removed rules and append disabled revisions for historical preservation.
            existingRules.filter { !it.deleted && it.id !in incomingIds }.forEach { removed ->
                val deletedRule = removed.copy(deleted = true, enabled = false, updatedAt = nowMillis)
                ruleDao.upsert(deletedRule)
                revisionDao.insertIfAbsent(
                    buildScheduleRevision(
                        med = medication,
                        rule = deletedRule,
                        effectiveDate = effectiveDate,
                        createdAt = nowMillis,
                        enabled = false
                    )
                )
            }

            rules.forEach { rule ->
                ruleDao.upsert(rule)
                revisionDao.insertIfAbsent(
                    buildScheduleRevision(
                        med = medication,
                        rule = rule,
                        effectiveDate = effectiveDate,
                        createdAt = nowMillis,
                        enabled = rule.enabled && !rule.deleted && !medication.deleted
                    )
                )
            }
        }
    }

    /**
     * Soft-deletes a medication and its active rules in one transaction while preserving
     * historical intake logs and photos (parity with `src/db/repositories/medsRepo.ts:softDeleteMed`).
     */
    suspend fun softDeleteMedication(
        medId: String,
        effectiveDate: String,
        nowMillis: Long
    ): Boolean {
        return db.withTransaction {
            val med = medDao.getById(medId) ?: return@withTransaction false
            if (med.deleted) return@withTransaction true
            val deletedMed = med.copy(deleted = true, updatedAt = nowMillis)
            medDao.upsert(deletedMed)
            val rules = ruleDao.listByMedIdIncludingDeleted(medId)
            rules.filter { !it.deleted }.forEach { rule ->
                val deletedRule = rule.copy(deleted = true, updatedAt = nowMillis)
                ruleDao.upsert(deletedRule)
                revisionDao.insertIfAbsent(
                    buildScheduleRevision(
                        med = deletedMed,
                        rule = deletedRule,
                        effectiveDate = effectiveDate,
                        createdAt = nowMillis,
                        enabled = false
                    )
                )
            }
            true
        }
    }

    /**
     * Restores a soft-deleted medication and matching slot rules, appending today's active revisions.
     */
    suspend fun restoreMedication(
        medId: String,
        effectiveDate: String,
        nowMillis: Long
    ): Boolean {
        return db.withTransaction {
            val med = medDao.getById(medId) ?: return@withTransaction false
            if (!med.deleted) return@withTransaction true
            val restoredMed = med.copy(deleted = false, updatedAt = nowMillis)
            medDao.upsert(restoredMed)
            val slots = runCatching { MedboxJson.decodeFromString<List<String>>(med.slotsJson) }
                .getOrDefault(emptyList())
                .toSet()
            val rules = ruleDao.listByMedIdIncludingDeleted(medId)
            rules.filter { it.deleted && (slots.isEmpty() || it.slot in slots) }.forEach { rule ->
                val restoredRule = rule.copy(deleted = false, updatedAt = nowMillis)
                ruleDao.upsert(restoredRule)
                revisionDao.insertIfAbsent(
                    buildScheduleRevision(
                        med = restoredMed,
                        rule = restoredRule,
                        effectiveDate = effectiveDate,
                        createdAt = nowMillis,
                        enabled = restoredRule.enabled
                    )
                )
            }
            true
        }
    }

    /**
     * Idempotently seeds the four canonical built-in reminder periods if missing.
     */
    suspend fun seedDefaultReminderPeriodsIfEmpty(nowMillis: Long) {
        val defaults = listOf(
            ReminderPeriodEntity(slot = "morning", name = "早上", isCustom = false, enabled = true, time = "08:00", updatedAt = nowMillis),
            ReminderPeriodEntity(slot = "noon", name = "中午", isCustom = false, enabled = true, time = "12:00", updatedAt = nowMillis),
            ReminderPeriodEntity(slot = "evening", name = "晚上", isCustom = false, enabled = true, time = "18:00", updatedAt = nowMillis),
            ReminderPeriodEntity(slot = "bedtime", name = "睡前", isCustom = false, enabled = true, time = "21:30", updatedAt = nowMillis)
        )
        periodDao.insertIfAbsent(defaults)
    }

    suspend fun upsertReminderPeriod(entity: ReminderPeriodEntity) {
        periodDao.upsert(entity)
    }

    suspend fun deleteCustomReminderPeriod(slot: String): Boolean {
        return periodDao.deleteCustomSlot(slot) > 0
    }

    companion object {
        fun buildScheduleRevision(
            med: MedicationEntity,
            rule: ReminderRuleEntity,
            effectiveDate: String,
            createdAt: Long,
            enabled: Boolean
        ): ScheduleRevisionEntity {
            val cycleJson = if (rule.cycleActiveDays != null && rule.cycleActiveDays >= 1) {
                """{"activeDays":${rule.cycleActiveDays},"restDays":${(rule.cycleRestDays ?: 0).coerceAtLeast(0)}}"""
            } else {
                null
            }
            val doseJson = if (med.doseQuantity != null && !med.doseUnit.isNullOrBlank()) {
                """{"quantity":${med.doseQuantity},"unit":${MedboxJson.encodeToString(med.doseUnit)}}"""
            } else {
                null
            }
            val flags = buildList {
                if (rule.cycleActiveDays != null && (rule.cycleStartDate.isNullOrBlank() || rule.cycleStartNeedsReview)) {
                    add("cycle-start-missing")
                }
                if (med.doseReviewRequired || (med.amountPerDose.isNotBlank() && med.doseQuantity == null)) {
                    add("dose-unstructured")
                }
            }
            val reviewFlagsJson = MedboxJson.encodeToString(flags)
            val snapshotPayload = buildString {
                append('{')
                append("\"medId\":${MedboxJson.encodeToString(med.id)},")
                append("\"sourceRuleId\":${MedboxJson.encodeToString(rule.id)},")
                append("\"effectiveDate\":${MedboxJson.encodeToString(effectiveDate)},")
                append("\"enabled\":$enabled,")
                append("\"slot\":${MedboxJson.encodeToString(rule.slot)},")
                append("\"time\":${MedboxJson.encodeToString(rule.time)},")
                append("\"daysOfWeek\":${rule.daysOfWeekJson},")
                append("\"cycle\":${cycleJson ?: "null"},")
                append("\"cycleStartDate\":${rule.cycleStartDate?.let { MedboxJson.encodeToString(it) } ?: "null"},")
                append("\"dose\":${doseJson ?: "null"},")
                append("\"amountPerDose\":${MedboxJson.encodeToString(med.amountPerDose)},")
                append("\"reviewFlags\":$reviewFlagsJson")
                append('}')
            }
            val stableHash = fnv1a32Base36(snapshotPayload)
            return ScheduleRevisionEntity(
                id = "schedule:${rule.id}:$createdAt:$stableHash",
                medId = med.id,
                sourceRuleId = rule.id,
                effectiveDate = effectiveDate,
                createdAt = createdAt,
                enabled = enabled,
                slot = rule.slot,
                time = rule.time,
                daysOfWeekJson = rule.daysOfWeekJson,
                cycleJson = cycleJson,
                cycleStartDate = rule.cycleStartDate,
                doseJson = doseJson,
                reviewFlagsJson = reviewFlagsJson,
                snapshotJson = snapshotPayload
            )
        }

        internal fun fnv1a32Base36(input: String): String {
            var hash = 0x811c9dc5.toInt()
            val bytes = input.toByteArray(StandardCharsets.UTF_8)
            for (b in bytes) {
                hash = hash xor (b.toInt() and 0xff)
                hash *= 0x01000193
            }
            return java.lang.Long.toString(hash.toLong() and 0xffffffffL, 36)
        }
    }
}
