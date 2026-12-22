package com.medbox.app.nativeapp.domain.schedule

import com.medbox.app.nativeapp.data.entity.IntakeLogEntity
import com.medbox.app.nativeapp.data.entity.MedicationEntity
import com.medbox.app.nativeapp.data.entity.MedicationIdentityData
import com.medbox.app.nativeapp.data.entity.ReminderPeriodEntity
import com.medbox.app.nativeapp.data.repository.InventoryUnitRules
import com.medbox.app.nativeapp.data.repository.MedboxJson
import com.medbox.app.nativeapp.data.reminderClock
import kotlinx.serialization.Serializable
import org.json.JSONArray
import org.json.JSONObject
import java.time.ZoneId
import kotlin.math.abs

@Serializable
data class EscalatePolicy(
    val repeatMinutes: Int = 10,
    val maxRepeats: Int = 3
)

data class ReminderGroupMember(
    val occurrenceId: String,
    val legacyLogId: String,
    val medId: String,
    val medName: String,
    val dose: String,
    val barcodes: List<String>,
    val occurrence: MedicationOccurrence? = null
)

data class ScheduledReminderAlarm(
    val notificationId: Int,
    val tag: String,
    val key: String,
    val atMillis: Long,
    val slot: String,
    val localDate: String,
    val mode: String,
    val reminderCount: Int,
    val title: String,
    val body: String,
    val members: List<ReminderGroupMember>,
    val scanVerify: Boolean,
    val scanToken: String,
    val slideUnlock: Boolean
) {
    fun toAlarmPayloadJson(): JSONObject {
        val occArray = JSONArray()
        for (member in members) {
            val barcodeArray = JSONArray()
            member.barcodes.forEach { barcodeArray.put(it) }
            occArray.put(
                JSONObject()
                    .put("occurrenceId", member.occurrenceId)
                    .put("legacyLogId", member.legacyLogId)
                    .put("medId", member.medId)
                    .put("medName", member.medName)
                    .put("dose", member.dose)
                    .put("barcodes", barcodeArray)
                    .apply {
                        member.occurrence?.let { occ ->
                            put("sourceRuleId", occ.sourceRuleId)
                            put("scheduleRevisionId", occ.scheduleRevisionId)
                            put("dueAt", occ.dueAt)
                            put("time", occ.timeLocal)
                            put("doseQuantity", occ.doseQuantity)
                            put("doseUnit", occ.doseUnit)
                        }
                    }
            )
        }
        val data = JSONObject()
            .put("kind", "reminder-group")
            .put("dueAt", members.firstOrNull()?.occurrence?.dueAt ?: atMillis)
            .put("slot", slot)
            .put("localDate", localDate)
            .put("mode", mode)
            .put("reminderCount", reminderCount)
            .put("occurrences", occArray)
            .put("scanVerify", scanVerify)
            .put("scanToken", scanToken)
            .put("slideUnlock", slideUnlock)

        return JSONObject()
            .put("id", notificationId)
            .put("at", atMillis)
            .put("tag", tag)
            .put("key", key)
            .put("mode", mode)
            .put("title", title)
            .put("body", body)
            .put("scanVerify", scanVerify)
            .put("scanToken", scanToken)
            .put("slideUnlock", slideUnlock)
            .put("data", data)
    }
}

/**
 * Pure Kotlin parity port of `src/features/medicationReminderPlan.ts`.
 * Aggregates pending, unexpired occurrences by `(localDate, slot)` with support for custom periods,
 * `extraTimes`, repeat escalation capped at 4 repeats per group, and barcode scan-verify tokens.
 */
object ReminderPlanBuilder {
    const val DEFAULT_HORIZON_DAYS = 7
    const val MAX_HORIZON_DAYS = 60
    const val MAX_REPEATS_PER_GROUP = 4
    const val MAX_TOTAL_ALARMS = 500

    fun buildPlan(
        meds: List<MedicationEntity>,
        revisions: List<ScheduleRevisionModel>,
        logs: List<IntakeLogEntity>,
        periods: List<ReminderPeriodEntity>,
        nowMillis: Long,
        horizonDays: Int = DEFAULT_HORIZON_DAYS,
        scanVerifyEnabled: Boolean = false,
        scanVerifyToken: String = "",
        slideUnlockEnabled: Boolean = true,
        zoneId: ZoneId = ZoneId.systemDefault()
    ): List<ScheduledReminderAlarm> {
        val clampedHorizon = horizonDays.coerceIn(1, MAX_HORIZON_DAYS)
        val startDate = MedicationScheduleEngine.toLocalDate(nowMillis, zoneId)
        val endDate = MedicationScheduleEngine.addLocalDays(startDate, (clampedHorizon - 1).toLong())
        val medsById = meds.filterNot { it.deleted }.associateBy { it.id }
        val periodsBySlot = periods.associateBy { it.slot }

        val occurrences = MedicationScheduleEngine.generateOccurrences(revisions, startDate, endDate, zoneId)
            .filter { occ ->
                val med = medsById[occ.medId] ?: return@filter false
                if (InventoryUnitRules.isExpiredOn(med.expiryLocalDate, occ.localDate)) return@filter false
                val period = periodsBySlot[occ.slot]
                if (period != null && !period.enabled) return@filter false
                val log = MedicationScheduleEngine.findLogForOccurrence(occ, logs)
                log == null
            }

        val grouped = occurrences.groupBy { it.localDate to it.slot }
        val alarms = mutableListOf<ScheduledReminderAlarm>()

        for ((dateSlot, groupOccs) in grouped) {
            val (localDate, slot) = dateSlot
            val period = periodsBySlot[slot]
            val slotLabel = resolveSlotLabel(slot, period?.name)
            val mode = period?.mode?.takeIf { it.isNotBlank() } ?: "strong"
            val escalate = parseEscalate(period?.escalateJson)
            val repeatCount = escalate.maxRepeats.coerceIn(0, MAX_REPEATS_PER_GROUP)
            val repeatGapMs = escalate.repeatMinutes.coerceAtLeast(1) * 60_000L

            val primaryTime = period?.time?.takeIf { it.isNotBlank() }
                ?: groupOccs.minBy { it.dueAt }.timeLocal
            val extraTimes = parseExtraTimes(period?.extraTimesJson)
            val scheduleTimes = buildList {
                add(primaryTime to false)
                extraTimes.filter { it != primaryTime }.forEach { add(it to true) }
            }

            val members = groupOccs.mapNotNull { occ ->
                val med = medsById[occ.medId] ?: return@mapNotNull null
                val doseLabel = buildDoseDisplay(med, occ)
                val barcodes = extractBarcodes(med.identityJson)
                ReminderGroupMember(
                    occurrenceId = occ.id,
                    legacyLogId = occ.legacyLogId,
                    medId = med.id,
                    medName = med.name,
                    dose = doseLabel,
                    barcodes = barcodes,
                    occurrence = occ
                )
            }
            if (members.isEmpty()) continue

            val body = members.joinToString("\n") { m ->
                if (m.dose.isNotBlank()) "${m.medName} ${m.dose}" else m.medName
            }

            for ((timeStr, isExtra) in scheduleTimes) {
                val baseAt = MedicationScheduleEngine.localDateAtTime(localDate, timeStr, zoneId)
                val tag = if (isExtra) {
                    "reminder-group:$localDate:$slot@${timeStr.replace(":", "")}"
                } else {
                    "reminder-group:$localDate:$slot"
                }

                for (attempt in 0..repeatCount) {
                    val triggerAt = baseAt + attempt * repeatGapMs
                    if (triggerAt <= nowMillis) continue
                    val key = if (attempt == 0) "dose" else "repeat-$attempt"
                    val reminderCount = attempt + 1
                    val title = if (reminderCount >= 3) {
                        "第 $reminderCount 次提醒 · ${slotLabel}服药时间到了"
                    } else {
                        "${slotLabel}服药时间到了"
                    }
                    alarms.add(
                        ScheduledReminderAlarm(
                            notificationId = stableNotificationId("$tag:$key"),
                            tag = tag,
                            key = key,
                            atMillis = triggerAt,
                            slot = slot,
                            localDate = localDate,
                            mode = mode,
                            reminderCount = reminderCount,
                            title = title,
                            body = body,
                            members = members,
                            scanVerify = scanVerifyEnabled && scanVerifyToken.isNotBlank(),
                            scanToken = if (scanVerifyEnabled) scanVerifyToken else "",
                            slideUnlock = slideUnlockEnabled
                        )
                    )
                }
            }
        }

        return alarms.sortedBy { it.atMillis }.take(MAX_TOTAL_ALARMS)
    }

    fun groupTag(localDate: String, slot: String): String = "reminder-group:$localDate:$slot"

    fun stableNotificationId(key: String): Int {
        var h = 0x811c9dc5.toInt()
        for (ch in key) {
            h = h xor ch.code
            h *= 0x01000193
        }
        val positive = abs(h and 0x7FFFFFFF)
        // Avoid reserved foreground-service notification IDs (0x4D42 / 0x414C) and zero
        return if (positive < 100_000) positive + 100_000 else positive
    }

    private fun resolveSlotLabel(slot: String, customName: String?): String = when (slot) {
        "morning" -> customName?.takeIf { it.isNotBlank() } ?: "早上"
        "noon" -> customName?.takeIf { it.isNotBlank() } ?: "中午"
        "evening" -> customName?.takeIf { it.isNotBlank() } ?: "晚上"
        "bedtime" -> customName?.takeIf { it.isNotBlank() } ?: "睡前"
        else -> customName?.takeIf { it.isNotBlank() } ?: "定时"
    }

    private fun parseEscalate(json: String?): EscalatePolicy {
        if (json.isNullOrBlank()) return EscalatePolicy()
        return runCatching { MedboxJson.decodeFromString<EscalatePolicy>(json) }.getOrDefault(EscalatePolicy())
    }

    internal fun parseExtraTimes(json: String?): List<String> {
        if (json.isNullOrBlank()) return emptyList()
        return runCatching { MedboxJson.decodeFromString<List<String>>(json) }
            .getOrDefault(emptyList())
            .filter(reminderClock::matches)
            .distinct()
            .sorted()
    }

    private fun buildDoseDisplay(med: MedicationEntity, occ: MedicationOccurrence): String {
        if (occ.doseQuantity != null && !occ.doseUnit.isNullOrBlank()) {
            val qtyStr = if (occ.doseQuantity % 1.0 == 0.0) {
                occ.doseQuantity.toInt().toString()
            } else {
                occ.doseQuantity.toBigDecimal().stripTrailingZeros().toPlainString()
            }
            return "$qtyStr${occ.doseUnit}"
        }
        return med.amountPerDose.trim()
    }

    private fun extractBarcodes(identityJson: String?): List<String> {
        if (identityJson.isNullOrBlank()) return emptyList()
        val id = runCatching { MedboxJson.decodeFromString<MedicationIdentityData>(identityJson) }.getOrNull()
            ?: return emptyList()
        return (id.gtins + id.rawCodes).map { it.trim() }.filter { it.isNotEmpty() }.distinct()
    }
}
