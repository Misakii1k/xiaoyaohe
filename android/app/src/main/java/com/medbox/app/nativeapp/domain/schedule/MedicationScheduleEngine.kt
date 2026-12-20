package com.medbox.app.nativeapp.domain.schedule

import com.medbox.app.nativeapp.data.entity.IntakeLogEntity
import com.medbox.app.nativeapp.data.entity.MedicationEntity
import com.medbox.app.nativeapp.data.entity.ReminderRuleEntity
import com.medbox.app.nativeapp.data.entity.ScheduleRevisionEntity
import com.medbox.app.nativeapp.data.repository.MedboxJson
import com.medbox.app.nativeapp.data.repository.MedicationRepository
import kotlinx.serialization.Serializable
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.doubleOrNull
import kotlinx.serialization.json.intOrNull
import java.time.DayOfWeek
import java.time.Instant
import java.time.LocalDate
import java.time.LocalTime
import java.time.ZoneId
import java.time.format.DateTimeFormatter
import java.time.temporal.ChronoUnit

@Serializable
data class ScheduleCycle(
    val activeDays: Int,
    val restDays: Int
)

data class ScheduleRevisionModel(
    val id: String,
    val medId: String,
    val sourceRuleId: String,
    val effectiveDate: String,
    val createdAt: Long,
    val enabled: Boolean,
    val slot: String,
    val timeLocal: String,
    val daysOfWeek: List<Int>,
    val cycle: ScheduleCycle?,
    val cycleStartDate: String?,
    val mealRels: List<String>,
    val doseQuantity: Double?,
    val doseUnit: String?,
    val reviewFlags: List<String>
)

data class MedicationOccurrence(
    val id: String,
    val medId: String,
    val sourceRuleId: String,
    val scheduleRevisionId: String,
    val localDate: String,
    val slot: String,
    val dueAt: Long,
    val timeLocal: String,
    val mealRels: List<String>,
    val doseQuantity: Double?,
    val doseUnit: String?,
    val legacyLogId: String
)

data class ScheduleDayProjection(
    val revision: ScheduleRevisionModel,
    val dueAt: Long,
    val isRest: Boolean,
    val occurrence: MedicationOccurrence?
)

data class AdherenceSummary(
    val due: Int,
    val taken: Int,
    val skipped: Int,
    val missed: Int,
    val handled: Int,
    val adherenceRate: Double,
    val handledRate: Double
)

/**
 * Pure Kotlin 1:1 parity port of `src/domain/medicationSchedule.ts`.
 * Respects four built-in + custom slots, daysOfWeek (0=Sunday..6=Saturday), active/rest cycles,
 * local calendar arithmetic (DST-safe), immutable historical revisions, and legacy log ID keys.
 */
object MedicationScheduleEngine {
    private val LOCAL_DATE_REGEX = Regex("^(\\d{4})-(\\d{2})-(\\d{2})$")
    private val TIME_REGEX = Regex("^(\\d{1,2}):(\\d{2})$")
    private val DATE_FORMATTER = DateTimeFormatter.ISO_LOCAL_DATE
    const val DEFAULT_EARLY_WINDOW_MS = 20 * 60 * 1000L
    private const val MAX_GENERATION_DAYS = 36_600

    fun toLocalDate(epochMillis: Long, zoneId: ZoneId = ZoneId.systemDefault()): String =
        Instant.ofEpochMilli(epochMillis).atZone(zoneId).toLocalDate().format(DATE_FORMATTER)

    fun isLocalDate(value: String?): Boolean {
        if (value == null) return false
        val match = LOCAL_DATE_REGEX.matchEntire(value) ?: return false
        val year = match.groupValues[1].toIntOrNull() ?: return false
        val month = match.groupValues[2].toIntOrNull() ?: return false
        val day = match.groupValues[3].toIntOrNull() ?: return false
        return runCatching {
            val parsed = LocalDate.of(year, month, day)
            parsed.format(DATE_FORMATTER) == value
        }.getOrDefault(false)
    }

    fun addLocalDays(date: String, days: Long): String =
        parseLocalDate(date).plusDays(days).format(DATE_FORMATTER)

    /**
     * Calendar day difference using `LocalDate` (completely immune to 23h/25h DST transitions).
     */
    fun calendarDaysBetween(start: String, end: String): Long =
        ChronoUnit.DAYS.between(parseLocalDate(start), parseLocalDate(end))

    fun localDayBounds(date: String, zoneId: ZoneId = ZoneId.systemDefault()): Pair<Long, Long> {
        val ld = parseLocalDate(date)
        val start = ld.atStartOfDay(zoneId).toInstant().toEpochMilli()
        val end = ld.plusDays(1).atStartOfDay(zoneId).toInstant().toEpochMilli() - 1L
        return start to end
    }

    fun localDateAtTime(date: String, timeLocal: String, zoneId: ZoneId = ZoneId.systemDefault()): Long {
        val ld = parseLocalDate(date)
        val (hour, minute) = parseTime(timeLocal)
        return ld.atTime(LocalTime.of(hour, minute)).atZone(zoneId).toInstant().toEpochMilli()
    }

    /**
     * Matches JS `Date.getDay()`: Sunday = 0, Monday = 1, ..., Saturday = 6.
     */
    fun localDateDayOfWeek(date: String): Int = when (parseLocalDate(date).dayOfWeek) {
        DayOfWeek.SUNDAY -> 0
        DayOfWeek.MONDAY -> 1
        DayOfWeek.TUESDAY -> 2
        DayOfWeek.WEDNESDAY -> 3
        DayOfWeek.THURSDAY -> 4
        DayOfWeek.FRIDAY -> 5
        DayOfWeek.SATURDAY -> 6
    }

    fun normalizeTime(value: String): String {
        val (h, m) = parseTime(value)
        return "%02d:%02d".format(h, m)
    }

    fun createScheduleRevision(
        med: MedicationEntity,
        rule: ReminderRuleEntity,
        effectiveDate: String? = null,
        createdAt: Long? = null,
        enabled: Boolean? = null,
        zoneId: ZoneId = ZoneId.systemDefault()
    ): ScheduleRevisionModel {
        val ts = (createdAt ?: rule.updatedAt).takeIf { it > 0L } ?: System.currentTimeMillis()
        val effDate = effectiveDate
            ?: if (med.createdAt > 0L) toLocalDate(med.createdAt, zoneId) else toLocalDate(ts, zoneId)
        val cycle = normalizeCycle(rule.cycleActiveDays, rule.cycleRestDays)
        val cycleStartDate = if (cycle != null) {
            when {
                isLocalDate(rule.cycleStartDate) -> rule.cycleStartDate
                med.createdAt > 0L -> toLocalDate(med.createdAt, zoneId)
                else -> null
            }
        } else {
            null
        }
        val reviewFlags = buildList {
            if (cycle != null && (cycleStartDate == null || rule.cycleStartNeedsReview)) {
                add("cycle-start-missing")
            }
            if (med.doseQuantity == null || med.doseQuantity <= 0.0 || !med.doseQuantity.isFinite() || med.doseUnit.isNullOrBlank()) {
                add("dose-unstructured")
            }
        }
        val daysOfWeek = parseIntList(rule.daysOfWeekJson.takeIf { it != "[]" } ?: med.daysOfWeekJson)
            .filter { it in 0..6 }
            .distinct()
            .sorted()
        val mealRels = extractMealRelsForSlot(med, rule.slot)
        val validDose = med.doseQuantity != null && med.doseQuantity.isFinite() && med.doseQuantity > 0.0
        val doseQty = if (validDose) med.doseQuantity else null
        val doseUnit = if (validDose && !med.doseUnit.isNullOrBlank()) med.doseUnit.trim() else null
        val finalEnabled = enabled ?: (rule.enabled && !rule.deleted && !med.deleted)
        val normTime = normalizeTime(rule.time)

        val canonical = buildString {
            append(med.id).append('|').append(rule.id).append('|').append(effDate).append('|')
            append(ts).append('|').append(finalEnabled).append('|').append(rule.slot).append('|')
            append(normTime).append('|').append(daysOfWeek.joinToString(",")).append('|')
            append(cycle?.activeDays ?: "").append(':').append(cycle?.restDays ?: "").append('|')
            append(cycleStartDate ?: "").append('|').append(mealRels.joinToString(",")).append('|')
            append(doseQty ?: "").append('|').append(doseUnit ?: "").append('|')
            append(reviewFlags.joinToString(","))
        }
        val id = "schedule:${rule.id}:$ts:${MedicationRepository.fnv1a32Base36(canonical)}"

        return ScheduleRevisionModel(
            id = id,
            medId = med.id,
            sourceRuleId = rule.id,
            effectiveDate = effDate,
            createdAt = ts,
            enabled = finalEnabled,
            slot = rule.slot,
            timeLocal = normTime,
            daysOfWeek = daysOfWeek,
            cycle = cycle,
            cycleStartDate = cycleStartDate,
            mealRels = mealRels,
            doseQuantity = doseQty,
            doseUnit = doseUnit,
            reviewFlags = reviewFlags
        )
    }

    fun fromEntity(entity: ScheduleRevisionEntity): ScheduleRevisionModel {
        val snapshotObj = runCatching { MedboxJson.parseToJsonElement(entity.snapshotJson) as? JsonObject }.getOrNull()
        val cycleObj = entity.cycleJson?.let { runCatching { MedboxJson.parseToJsonElement(it) as? JsonObject }.getOrNull() }
        val cycle = normalizeCycle(
            (cycleObj?.get("activeDays") as? JsonPrimitive)?.intOrNull,
            (cycleObj?.get("restDays") as? JsonPrimitive)?.intOrNull
        )
        val doseObj = entity.doseJson?.let { runCatching { MedboxJson.parseToJsonElement(it) as? JsonObject }.getOrNull() }
        val doseQty = (doseObj?.get("quantity") as? JsonPrimitive)?.doubleOrNull
            ?: (snapshotObj?.get("doseQuantity") as? JsonPrimitive)?.doubleOrNull
        val doseUnit = (doseObj?.get("unit") as? JsonPrimitive)?.content
            ?: (snapshotObj?.get("doseUnit") as? JsonPrimitive)?.content
        val mealRels = (snapshotObj?.get("mealRels") as? JsonArray)
            ?.mapNotNull { (it as? JsonPrimitive)?.content }
            .orEmpty()
        val daysOfWeek = parseIntList(entity.daysOfWeekJson).filter { it in 0..6 }.distinct().sorted()
        val flags = parseStringList(entity.reviewFlagsJson)

        return ScheduleRevisionModel(
            id = entity.id,
            medId = entity.medId,
            sourceRuleId = entity.sourceRuleId,
            effectiveDate = entity.effectiveDate,
            createdAt = entity.createdAt,
            enabled = entity.enabled,
            slot = entity.slot,
            timeLocal = normalizeTime(entity.time),
            daysOfWeek = daysOfWeek,
            cycle = cycle,
            cycleStartDate = entity.cycleStartDate?.takeIf { isLocalDate(it) },
            mealRels = mealRels,
            doseQuantity = doseQty?.takeIf { it.isFinite() && it > 0.0 },
            doseUnit = doseUnit?.takeIf { it.isNotBlank() },
            reviewFlags = flags
        )
    }

    fun scheduleRevisionMatches(
        revision: ScheduleRevisionModel,
        med: MedicationEntity,
        rule: ReminderRuleEntity,
        zoneId: ZoneId = ZoneId.systemDefault()
    ): Boolean {
        if (revision.medId != med.id || revision.sourceRuleId != rule.id) return false
        val candidate = createScheduleRevision(
            med = med,
            rule = rule,
            effectiveDate = revision.effectiveDate,
            createdAt = revision.createdAt,
            enabled = rule.enabled && !rule.deleted && !med.deleted,
            zoneId = zoneId
        )
        if (candidate.id == revision.id) return true
        return candidate.slot == revision.slot &&
            candidate.timeLocal == revision.timeLocal &&
            candidate.enabled == revision.enabled &&
            candidate.doseQuantity == revision.doseQuantity &&
            candidate.doseUnit == revision.doseUnit &&
            candidate.cycleStartDate == revision.cycleStartDate &&
            candidate.cycle == revision.cycle &&
            candidate.daysOfWeek == revision.daysOfWeek &&
            candidate.mealRels == revision.mealRels &&
            candidate.reviewFlags == revision.reviewFlags
    }

    /**
     * Resolves effective revisions including lazy baseline/sync derivation when a rule lacks
     * historical snapshots or when medication dose was edited after the last revision.
     */
    fun resolveEffectiveRevisions(
        meds: List<MedicationEntity>,
        rules: List<ReminderRuleEntity>,
        storedRevisions: List<ScheduleRevisionEntity>,
        today: String,
        zoneId: ZoneId = ZoneId.systemDefault()
    ): List<ScheduleRevisionModel> {
        val medsById = meds.associateBy { it.id }
        val result = storedRevisions.map { fromEntity(it) }.toMutableList()
        val byRule = result.groupBy { it.sourceRuleId }

        for (rule in rules) {
            val med = medsById[rule.medId] ?: continue
            val existing = byRule[rule.id].orEmpty()
            if (existing.isEmpty()) {
                result.add(createScheduleRevision(med, rule, zoneId = zoneId))
            } else {
                val latest = existing.sortedWith(
                    compareByDescending<ScheduleRevisionModel> { it.effectiveDate }
                        .thenByDescending { it.createdAt }
                        .thenByDescending { it.id }
                ).first()
                if (!scheduleRevisionMatches(latest, med, rule, zoneId)) {
                    result.add(
                        createScheduleRevision(
                            med = med,
                            rule = rule,
                            effectiveDate = today,
                            createdAt = maxOf(med.updatedAt, rule.updatedAt, latest.createdAt + 1L),
                            zoneId = zoneId
                        )
                    )
                }
            }
        }
        return result
    }

    fun selectRevisionForDate(
        revisions: List<ScheduleRevisionModel>,
        date: String
    ): ScheduleRevisionModel? {
        return revisions
            .asSequence()
            .filter { it.effectiveDate <= date }
            .sortedWith(
                compareByDescending<ScheduleRevisionModel> { it.effectiveDate }
                    .thenByDescending { it.createdAt }
                    .thenByDescending { it.id }
            )
            .firstOrNull()
    }

    fun projectScheduleDate(
        revisions: List<ScheduleRevisionModel>,
        date: String,
        zoneId: ZoneId = ZoneId.systemDefault()
    ): List<ScheduleDayProjection> {
        val groups = revisions.groupBy { it.sourceRuleId }
        val result = mutableListOf<ScheduleDayProjection>()
        val dow = localDateDayOfWeek(date)
        for (group in groups.values) {
            val rev = selectRevisionForDate(group, date) ?: continue
            if (!rev.enabled) continue
            if (rev.daysOfWeek.isNotEmpty() && dow !in rev.daysOfWeek) continue
            val dueAt = localDateAtTime(date, rev.timeLocal, zoneId)
            val isRest = isScheduleRestDay(rev, date)
            result.add(
                ScheduleDayProjection(
                    revision = rev,
                    dueAt = dueAt,
                    isRest = isRest,
                    occurrence = if (isRest) null else createOccurrence(rev, date, dueAt)
                )
            )
        }
        return result.sortedWith(compareBy<ScheduleDayProjection> { it.dueAt }.thenBy { it.revision.id })
    }

    fun generateOccurrences(
        revisions: List<ScheduleRevisionModel>,
        startDate: String,
        endDate: String,
        zoneId: ZoneId = ZoneId.systemDefault()
    ): List<MedicationOccurrence> {
        if (startDate > endDate) return emptyList()
        val occurrences = mutableListOf<MedicationOccurrence>()
        var cursor = startDate
        var guard = 0
        while (cursor <= endDate && guard < MAX_GENERATION_DAYS) {
            for (entry in projectScheduleDate(revisions, cursor, zoneId)) {
                if (entry.occurrence != null) occurrences.add(entry.occurrence)
            }
            cursor = addLocalDays(cursor, 1)
            guard += 1
        }
        return occurrences
    }

    fun createOccurrence(
        revision: ScheduleRevisionModel,
        date: String,
        dueAt: Long
    ): MedicationOccurrence {
        return MedicationOccurrence(
            id = "occurrence:${revision.sourceRuleId}:$date",
            medId = revision.medId,
            sourceRuleId = revision.sourceRuleId,
            scheduleRevisionId = revision.id,
            localDate = date,
            slot = revision.slot,
            dueAt = dueAt,
            timeLocal = revision.timeLocal,
            mealRels = revision.mealRels,
            doseQuantity = revision.doseQuantity,
            doseUnit = revision.doseUnit,
            legacyLogId = "${revision.sourceRuleId}_${date.replace("-", "")}"
        )
    }

    fun isOccurrenceEligible(
        occurrence: MedicationOccurrence,
        nowMillis: Long,
        earlyWindowMs: Long = DEFAULT_EARLY_WINDOW_MS
    ): Boolean = nowMillis >= occurrence.dueAt - earlyWindowMs.coerceAtLeast(0L)

    fun isScheduleRestDay(revision: ScheduleRevisionModel, date: String): Boolean {
        val cycle = revision.cycle ?: return false
        if (cycle.restDays <= 0) return false
        val start = revision.cycleStartDate ?: return false
        val daysSinceStart = calendarDaysBetween(start, date)
        if (daysSinceStart < 0L) return false
        val length = (cycle.activeDays + cycle.restDays).toLong()
        return length > 0L && (daysSinceStart % length) >= cycle.activeDays.toLong()
    }

    fun findLogForOccurrence(
        occurrence: MedicationOccurrence,
        logs: List<IntakeLogEntity>
    ): IntakeLogEntity? {
        return logs
            .asSequence()
            .filter { log ->
                !log.deleted && (
                    log.occurrenceId == occurrence.id ||
                        log.id == occurrence.id ||
                        (log.occurrenceId.isNullOrBlank() && log.id == occurrence.legacyLogId)
                    )
            }
            .sortedByDescending { it.updatedAt }
            .firstOrNull()
    }

    fun calculateAdherence(
        occurrences: List<MedicationOccurrence>,
        logs: List<IntakeLogEntity>,
        nowMillis: Long
    ): AdherenceSummary {
        var taken = 0
        var skipped = 0
        var missed = 0
        for (occ in occurrences) {
            if (occ.dueAt > nowMillis) continue
            val log = findLogForOccurrence(occ, logs)
            when (log?.status) {
                "taken" -> taken += 1
                "skipped" -> skipped += 1
                else -> missed += 1
            }
        }
        val due = taken + skipped + missed
        val handled = taken + skipped
        return AdherenceSummary(
            due = due,
            taken = taken,
            skipped = skipped,
            missed = missed,
            handled = handled,
            adherenceRate = if (due > 0) taken.toDouble() / due.toDouble() else 0.0,
            handledRate = if (due > 0) handled.toDouble() / due.toDouble() else 0.0
        )
    }

    private fun parseLocalDate(value: String): LocalDate {
        require(isLocalDate(value)) { "Invalid local date: $value" }
        return LocalDate.parse(value, DATE_FORMATTER)
    }

    private fun parseTime(value: String): Pair<Int, Int> {
        val match = TIME_REGEX.matchEntire(value.trim()) ?: return 8 to 0
        val h = match.groupValues[1].toIntOrNull() ?: return 8 to 0
        val m = match.groupValues[2].toIntOrNull() ?: return 8 to 0
        if (h !in 0..23 || m !in 0..59) return 8 to 0
        return h to m
    }

    private fun normalizeCycle(activeDays: Int?, restDays: Int?): ScheduleCycle? {
        if (activeDays == null || activeDays <= 0) return null
        val rest = (restDays ?: 0).coerceAtLeast(0)
        return ScheduleCycle(activeDays = activeDays, restDays = rest)
    }

    private fun parseIntList(json: String): List<Int> =
        runCatching { MedboxJson.decodeFromString<List<Int>>(json) }.getOrDefault(emptyList())

    private fun parseStringList(json: String): List<String> =
        runCatching { MedboxJson.decodeFromString<List<String>>(json) }.getOrDefault(emptyList())

    private fun extractMealRelsForSlot(med: MedicationEntity, slot: String): List<String> {
        if (!med.mealRelsBySlotJson.isNullOrBlank()) {
            val map = runCatching {
                MedboxJson.decodeFromString<Map<String, List<String>>>(med.mealRelsBySlotJson)
            }.getOrNull()
            val slotRels = map?.get(slot)
            if (slotRels != null) return slotRels.filter { it.isNotBlank() && it != "none" }.distinct()
        }
        return parseStringList(med.mealRelsJson).filter { it.isNotBlank() && it != "none" }.distinct()
    }
}
