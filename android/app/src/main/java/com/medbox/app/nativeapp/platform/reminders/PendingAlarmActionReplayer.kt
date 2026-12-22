package com.medbox.app.nativeapp.platform.reminders

import android.content.Context
import com.medbox.app.AlarmContractBridge
import com.medbox.app.nativeapp.data.preferences.NativePreferencesStore
import com.medbox.app.nativeapp.domain.intake.IntakeUseCases
import com.medbox.app.nativeapp.domain.schedule.MedicationOccurrence
import com.medbox.app.nativeapp.domain.schedule.MedicationScheduleEngine
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import org.json.JSONArray
import org.json.JSONObject
import java.time.ZoneId

/**
 * Replays lock-screen alarm / notification check-in & skip actions queued by
 * `MedicationAlarmActivity` / `MedicationAlarmReceiver` directly into native Room transactions.
 */
object PendingAlarmActionReplayer {
    internal fun normalizeAction(action: String) = action.lowercase().replace('-', '_')

    suspend fun replayAll(
        context: Context,
        intakeUseCases: IntakeUseCases,
        preferencesStore: NativePreferencesStore,
        nowMillis: Long = System.currentTimeMillis(),
        zoneId: ZoneId = ZoneId.systemDefault()
    ): Int = withContext(Dispatchers.IO) {
        val pending: JSONArray = runCatching { AlarmContractBridge.getPendingActions(context) }
            .getOrElse { return@withContext 0 }
        if (pending.length() == 0) return@withContext 0

        // Ensure preferences initialized
        preferencesStore.snapshot()
        val acknowledged = mutableListOf<String>()
        var applied = 0

        for (i in 0 until pending.length()) {
            val item = pending.optJSONObject(i) ?: continue
            val ackId = item.optString("id")
            val actionId = normalizeAction(item.optString("actionId"))
            val data = item.optJSONObject("data") ?: JSONObject()

            val occurrences = extractOccurrences(data, nowMillis, zoneId)
            val handled = runCatching {
                when (actionId) {
                    "taken", "all_taken", "com.medbox.app.alarm.taken", "com.medbox.app.alarm.all_taken" -> {
                        occurrences.forEach { occ ->
                            intakeUseCases.confirmOccurrence(occ, nowMillis, rescheduleRemaining = false)
                            applied++
                        }
                        true
                    }
                    "skip", "skipped", "all_skipped", "com.medbox.app.alarm.skip", "com.medbox.app.alarm.all_skipped" -> {
                        occurrences.forEach { occ ->
                            intakeUseCases.skipOccurrence(occ, nowMillis)
                            applied++
                        }
                        true
                    }
                    else -> true
                }
            }.getOrDefault(false)

            if (handled && ackId.isNotBlank()) {
                acknowledged.add(ackId)
            }
        }

        if (acknowledged.isNotEmpty()) {
            runCatching { AlarmContractBridge.acknowledgeActions(context, acknowledged) }
        }
        applied
    }

    internal fun extractOccurrences(data: JSONObject, nowMillis: Long, zoneId: ZoneId): List<MedicationOccurrence> {
        val list = mutableListOf<MedicationOccurrence>()
        val groupArr = data.optJSONArray("occurrences")
        if (groupArr != null && groupArr.length() > 0) {
            val target = data.optString("occurrenceId").trim()
            for (i in 0 until groupArr.length()) {
                val obj = groupArr.optJSONObject(i) ?: continue
                if (target.isNotEmpty() && obj.optString("occurrenceId") != target) continue
                parseOccurrence(obj, data, nowMillis, zoneId)?.let(list::add)
            }
            return list
        }
        parseOccurrence(data, data, nowMillis, zoneId)?.let(list::add)
        return list
    }

    private fun parseOccurrence(obj: JSONObject, fallback: JSONObject, nowMillis: Long, zoneId: ZoneId): MedicationOccurrence? {
        val occId = obj.optString("occurrenceId").trim()
        val medId = obj.optString("medId").ifBlank { fallback.optString("medId") }.trim()
        val slot = obj.optString("slot").ifBlank { fallback.optString("slot", "morning") }.trim()
        val dueAt = obj.optLong("dueAt", fallback.optLong("dueAt", nowMillis))
        if (occId.isEmpty() && medId.isEmpty()) return null
        val parts = occId.split(':')
        val sourceRuleId = obj.optString("sourceRuleId").ifBlank {
            if (parts.size >= 3) parts[1] else medId
        }
        val localDate = obj.optString("localDate").ifBlank { fallback.optString("localDate") }.ifBlank {
            if (parts.size >= 3) parts[2] else MedicationScheduleEngine.toLocalDate(dueAt, zoneId)
        }
        val finalOccId = occId.ifEmpty { "occurrence:$sourceRuleId:$localDate" }
        val legacyId = obj.optString("legacyLogId").ifBlank { "${sourceRuleId}_${localDate.replace("-", "")}" }
        return MedicationOccurrence(
            id = finalOccId,
            medId = medId.ifEmpty { sourceRuleId },
            sourceRuleId = sourceRuleId,
            scheduleRevisionId = obj.optString("scheduleRevisionId").ifBlank { "rev:$sourceRuleId:$localDate" },
            localDate = localDate,
            slot = slot,
            dueAt = dueAt,
            timeLocal = obj.optString("time", "08:00"),
            mealRels = emptyList(),
            doseQuantity = obj.optDouble("doseQuantity", Double.NaN).takeIf { it.isFinite() && it > 0.0 },
            doseUnit = obj.optString("doseUnit").takeIf { it.isNotBlank() },
            legacyLogId = legacyId
        )
    }
}
