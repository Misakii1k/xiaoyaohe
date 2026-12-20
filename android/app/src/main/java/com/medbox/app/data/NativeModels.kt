package com.medbox.app.data

import org.json.JSONArray
import org.json.JSONObject
import java.util.Calendar
import java.util.Locale

data class NativeMedication(
    val id: String,
    val name: String,
    val dosageText: String,
    val amountPerDose: String,
    val slots: List<String>,
    val mealRels: List<String>,
    val daysOfWeek: List<Int>,
    val reminderMode: String,
    val remaining: Double?,
    val inventoryUnit: String?,
    val lowThreshold: Double?,
    val expiryLocalDate: String?,
    val notes: String?,
    val updatedAt: Long,
    val deleted: Boolean,
    val rawJson: String,
)

data class NativeReminderRule(
    val id: String,
    val medId: String,
    val slot: String,
    val timeLocal: String,
    val enabled: Boolean,
    val updatedAt: Long,
    val deleted: Boolean,
    val rawJson: String,
)

data class NativeIntakeLog(
    val id: String,
    val occurrenceId: String?,
    val medId: String,
    val slot: String,
    val dueAt: Long,
    val status: String,
    val ackAt: Long?,
    val updatedAt: Long,
    val rawJson: String,
)

data class NativePhotoRecord(
    val id: String,
    val medId: String,
    val kind: String,
    val filePath: String,
    val originalFilePath: String?,
    val capturedAt: Long,
)

data class NativeTodayDose(
    val id: String,
    val medId: String,
    val ruleId: String?,
    val name: String,
    val doseLabel: String,
    val slotKey: String,
    val slotLabel: String,
    val timeLocal: String,
    val dueAt: Long,
    val taken: Boolean,
)

data class LegacyMigrationStats(
    val meds: Int = 0,
    val rules: Int = 0,
    val logs: Int = 0,
    val scheduleRevisions: Int = 0,
    val inventoryLogs: Int = 0,
    val reminderPeriods: Int = 0,
    val assistantMessages: Int = 0,
    val photos: Int = 0,
    val localStorageKeys: Int = 0,
) {
    val totalRecords: Int
        get() = meds + rules + logs + scheduleRevisions + inventoryLogs +
            reminderPeriods + assistantMessages + photos

    fun summaryText(): String {
        val parts = mutableListOf<String>()
        if (meds > 0) parts += "$meds 种药品"
        if (rules > 0) parts += "$rules 条提醒"
        if (logs > 0) parts += "$logs 条服药记录"
        if (photos > 0) parts += "$photos 张药盒照片"
        if (parts.isEmpty() && localStorageKeys > 0) {
            parts += "$localStorageKeys 项偏好设置"
        }
        return if (parts.isEmpty()) "未发现可导入的旧版记录" else parts.joinToString("、")
    }
}

/**
 * 旧版 Capacitor / IndexedDB JSON 记录解析与兼容归一化（纯函数，可直接跑 JVM 单测）。
 */
object LegacyJsonParsers {

    private val VALID_SLOTS = listOf("morning", "noon", "evening", "bedtime")
    private val VALID_MEAL_RELS = listOf("before", "with", "after")

    fun slotLabel(slot: String): String = when (slot) {
        "morning" -> "早上"
        "noon" -> "中午"
        "evening" -> "晚上"
        "bedtime" -> "睡前"
        else -> slot.ifBlank { "提醒" }
    }

    fun defaultTimeForSlot(slot: String): String = when (slot) {
        "morning" -> "08:00"
        "noon" -> "12:00"
        "evening" -> "18:00"
        "bedtime" -> "21:30"
        else -> "08:00"
    }

    fun mealLabel(mealRel: String): String = when (mealRel) {
        "before" -> "餐前"
        "with" -> "餐中"
        "after" -> "餐后"
        else -> ""
    }

    fun parseMedication(obj: JSONObject): NativeMedication? {
        val id = obj.optString("id", "").trim()
        if (id.isEmpty()) return null
        val name = obj.optString("name", "").trim().ifEmpty { "未命名药品" }
        val dosageText = obj.optString("dosageText", "").trim()
        val amountPerDose = obj.optString("amountPerDose", "").trim()

        val rawSlots = readStringList(obj.optJSONArray("slots")).toMutableList()
        val rawMeals = readStringList(obj.optJSONArray("mealRels")).toMutableSet()

        // 兼容旧版单值 mealRel 字段
        val legacyMealRel = obj.optString("mealRel", "").trim()
        if (rawMeals.isEmpty() && legacyMealRel in VALID_MEAL_RELS) {
            rawMeals += legacyMealRel
        }

        // 兼容旧版 with_meal slot
        if (rawSlots.remove("with_meal")) {
            if ("noon" !in rawSlots) rawSlots += "noon"
            rawMeals += "with"
        }

        // 同时兼容 mealRelsBySlot
        val bySlotObj = obj.optJSONObject("mealRelsBySlot")
        if (bySlotObj != null) {
            for (slot in VALID_SLOTS) {
                readStringList(bySlotObj.optJSONArray(slot)).forEach { rel ->
                    if (rel in VALID_MEAL_RELS) rawMeals += rel
                }
            }
        }

        val normalizedSlots = VALID_SLOTS.filter { it in rawSlots }
        val normalizedMeals = VALID_MEAL_RELS.filter { it in rawMeals }
        val daysOfWeek = readIntList(obj.optJSONArray("daysOfWeek")).filter { it in 0..6 }

        val reminderMode = when (val m = obj.optString("reminderMode", "strong")) {
            "fullscreen-short", "fullscreen-persistent" -> m
            else -> "strong"
        }

        val inv = obj.optJSONObject("inventory")
        val remaining = inv?.takeIf { it.has("remaining") && !it.isNull("remaining") }
            ?.optDouble("remaining")
            ?.takeIf { !it.isNaN() }
        val inventoryUnit = inv?.optString("unit", "")?.trim()?.takeIf { it.isNotEmpty() }
        val lowThreshold = inv?.takeIf { it.has("lowThreshold") && !it.isNull("lowThreshold") }
            ?.optDouble("lowThreshold")
            ?.takeIf { !it.isNaN() }

        val expiryLocalDate = obj.optString("expiryLocalDate", "").trim().takeIf { it.isNotEmpty() }
        val notes = obj.optString("notes", "").trim().takeIf { it.isNotEmpty() }
        val updatedAt = obj.optLong("updatedAt", 0L)
        val deleted = obj.optBoolean("deleted", false)

        return NativeMedication(
            id = id,
            name = name,
            dosageText = dosageText,
            amountPerDose = amountPerDose,
            slots = normalizedSlots,
            mealRels = normalizedMeals,
            daysOfWeek = daysOfWeek,
            reminderMode = reminderMode,
            remaining = remaining,
            inventoryUnit = inventoryUnit,
            lowThreshold = lowThreshold,
            expiryLocalDate = expiryLocalDate,
            notes = notes,
            updatedAt = updatedAt,
            deleted = deleted,
            rawJson = obj.toString(),
        )
    }

    fun parseReminderRule(obj: JSONObject): NativeReminderRule? {
        val id = obj.optString("id", "").trim()
        val medId = obj.optString("medId", "").trim()
        if (id.isEmpty() || medId.isEmpty()) return null
        val slot = obj.optString("slot", "morning").trim().let {
            if (it == "with_meal") "noon" else it
        }
        val timeLocal = obj.optString("timeLocal", "").trim().ifEmpty { defaultTimeForSlot(slot) }
        val enabled = if (obj.has("enabled")) obj.optBoolean("enabled", true) else true
        val updatedAt = obj.optLong("updatedAt", 0L)
        val deleted = obj.optBoolean("deleted", false)

        return NativeReminderRule(
            id = id,
            medId = medId,
            slot = slot,
            timeLocal = timeLocal,
            enabled = enabled,
            updatedAt = updatedAt,
            deleted = deleted,
            rawJson = obj.toString(),
        )
    }

    fun parseIntakeLog(obj: JSONObject): NativeIntakeLog? {
        val id = obj.optString("id", "").trim()
        val medId = obj.optString("medId", "").trim()
        if (id.isEmpty() || medId.isEmpty()) return null
        val occurrenceId = obj.optString("occurrenceId", "").trim().takeIf { it.isNotEmpty() }
        val slot = obj.optString("slot", "morning").trim().let {
            if (it == "with_meal") "noon" else it
        }
        val dueAt = obj.optLong("dueAt", 0L)
        val status = obj.optString("status", "taken").trim().ifEmpty { "taken" }
        val ackAt = if (obj.has("ackAt") && !obj.isNull("ackAt")) obj.optLong("ackAt") else null
        val updatedAt = obj.optLong("updatedAt", ackAt ?: dueAt)

        return NativeIntakeLog(
            id = id,
            occurrenceId = occurrenceId,
            medId = medId,
            slot = slot,
            dueAt = dueAt,
            status = status,
            ackAt = ackAt,
            updatedAt = updatedAt,
            rawJson = obj.toString(),
        )
    }

    /**
     * 基于当前本地药品、提醒规则与当日打卡记录，推导今日应服列表（纯函数）。
     */
    fun buildTodayDoses(
        meds: List<NativeMedication>,
        rules: List<NativeReminderRule>,
        logs: List<NativeIntakeLog>,
        nowMs: Long,
    ): List<NativeTodayDose> {
        val cal = Calendar.getInstance().apply { timeInMillis = nowMs }
        val dayOfWeek = cal.get(Calendar.DAY_OF_WEEK) - 1 // 0=周日..6=周六，与 JS Date.getDay() 对齐
        val dayStart = (cal.clone() as Calendar).apply {
            set(Calendar.HOUR_OF_DAY, 0)
            set(Calendar.MINUTE, 0)
            set(Calendar.SECOND, 0)
            set(Calendar.MILLISECOND, 0)
        }.timeInMillis
        val dayEnd = dayStart + 24L * 60L * 60L * 1000L
        val ymd = String.format(
            Locale.US,
            "%04d%02d%02d",
            cal.get(Calendar.YEAR),
            cal.get(Calendar.MONTH) + 1,
            cal.get(Calendar.DAY_OF_MONTH),
        )

        val todayLogs = logs.filter { it.dueAt in dayStart until dayEnd && it.status == "taken" }
        val activeMeds = meds.filter { !it.deleted }
        val medMap = activeMeds.associateBy { it.id }
        val rulesByMed = rules.filter { !it.deleted && it.enabled }.groupBy { it.medId }

        val result = mutableListOf<NativeTodayDose>()
        for (med in activeMeds) {
            if (med.daysOfWeek.isNotEmpty() && dayOfWeek !in med.daysOfWeek) continue
            val medRules = rulesByMed[med.id].orEmpty()
            val mealDesc = med.mealRels.mapNotNull { mealLabel(it).takeIf { s -> s.isNotEmpty() } }
                .joinToString("·")
            val baseDose = buildString {
                if (med.amountPerDose.isNotBlank()) append(med.amountPerDose)
                else if (med.dosageText.isNotBlank()) append(med.dosageText)
                else append("按医嘱服用")
                if (mealDesc.isNotBlank()) {
                    append(" · ")
                    append(mealDesc)
                }
            }

            if (medRules.isNotEmpty()) {
                for (rule in medRules) {
                    val dueAt = computeDueAt(dayStart, rule.timeLocal)
                    val legacyLogId = "${rule.id}_$ymd"
                    val taken = todayLogs.any { log ->
                        log.id == legacyLogId ||
                            (log.medId == med.id && log.slot == rule.slot && kotlin.math.abs(log.dueAt - dueAt) <= 30 * 60_000L)
                    }
                    result += NativeTodayDose(
                        id = legacyLogId,
                        medId = med.id,
                        ruleId = rule.id,
                        name = if (med.dosageText.isNotBlank() && !med.name.contains(med.dosageText)) {
                            "${med.name} ${med.dosageText}"
                        } else {
                            med.name
                        },
                        doseLabel = "$baseDose · ${rule.timeLocal}",
                        slotKey = rule.slot,
                        slotLabel = slotLabel(rule.slot),
                        timeLocal = rule.timeLocal,
                        dueAt = dueAt,
                        taken = taken,
                    )
                }
            } else {
                val fallbackSlots = med.slots.ifEmpty { listOf("morning") }
                for (slot in fallbackSlots) {
                    val timeLocal = defaultTimeForSlot(slot)
                    val dueAt = computeDueAt(dayStart, timeLocal)
                    val doseId = "${med.id}_${slot}_$ymd"
                    val taken = todayLogs.any { log ->
                        log.id == doseId || (log.medId == med.id && log.slot == slot)
                    }
                    result += NativeTodayDose(
                        id = doseId,
                        medId = med.id,
                        ruleId = null,
                        name = if (med.dosageText.isNotBlank() && !med.name.contains(med.dosageText)) {
                            "${med.name} ${med.dosageText}"
                        } else {
                            med.name
                        },
                        doseLabel = "$baseDose · $timeLocal",
                        slotKey = slot,
                        slotLabel = slotLabel(slot),
                        timeLocal = timeLocal,
                        dueAt = dueAt,
                        taken = taken,
                    )
                }
            }
        }

        val slotOrder = mapOf("morning" to 0, "noon" to 1, "evening" to 2, "bedtime" to 3)
        return result.sortedWith(
            compareBy<NativeTodayDose>({ slotOrder[it.slotKey] ?: 9 }, { it.timeLocal }, { medMap[it.medId]?.name ?: it.name }),
        )
    }

    private fun computeDueAt(dayStartMs: Long, timeLocal: String): Long {
        val parts = timeLocal.split(":")
        val hour = parts.getOrNull(0)?.toIntOrNull()?.coerceIn(0, 23) ?: 8
        val minute = parts.getOrNull(1)?.toIntOrNull()?.coerceIn(0, 59) ?: 0
        return dayStartMs + (hour * 60L + minute) * 60_000L
    }

    private fun readStringList(arr: JSONArray?): List<String> {
        if (arr == null) return emptyList()
        val list = ArrayList<String>(arr.length())
        for (i in 0 until arr.length()) {
            val s = arr.optString(i, "").trim()
            if (s.isNotEmpty()) list += s
        }
        return list
    }

    private fun readIntList(arr: JSONArray?): List<Int> {
        if (arr == null) return emptyList()
        val list = ArrayList<Int>(arr.length())
        for (i in 0 until arr.length()) {
            if (!arr.isNull(i)) list += arr.optInt(i)
        }
        return list
    }
}
