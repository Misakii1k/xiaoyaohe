package com.medbox.app.data

import android.content.ContentValues
import android.content.Context
import android.database.sqlite.SQLiteDatabase
import android.database.sqlite.SQLiteOpenHelper
import android.util.Base64
import org.json.JSONArray
import org.json.JSONObject
import java.io.File

/**
 * 小药盒 1.5.0 原生本地 SQLite 存储层（零额外第三方依赖，1:1 承接旧版 IndexedDB 与 localStorage 全量数据）。
 * 全部导入写入均采用事务 + INSERT OR REPLACE，天然幂等，支持重复导入而不产生重复记录。
 */
class MedboxLocalStore private constructor(private val appContext: Context) :
    SQLiteOpenHelper(appContext, DB_NAME, null, DB_VERSION) {

    companion object {
        private const val DB_NAME = "medbox_native.db"
        private const val DB_VERSION = 1

        @Volatile
        private var instance: MedboxLocalStore? = null

        fun getInstance(context: Context): MedboxLocalStore {
            return instance ?: synchronized(this) {
                instance ?: MedboxLocalStore(context.applicationContext).also { instance = it }
            }
        }
    }

    override fun onCreate(db: SQLiteDatabase) {
        db.execSQL(
            """
            CREATE TABLE IF NOT EXISTS medications (
                id TEXT PRIMARY KEY NOT NULL,
                name TEXT NOT NULL,
                dosage_text TEXT NOT NULL DEFAULT '',
                amount_per_dose TEXT NOT NULL DEFAULT '',
                slots_json TEXT NOT NULL DEFAULT '[]',
                meal_rels_json TEXT NOT NULL DEFAULT '[]',
                days_of_week_json TEXT NOT NULL DEFAULT '[]',
                reminder_mode TEXT NOT NULL DEFAULT 'strong',
                remaining REAL,
                inventory_unit TEXT,
                low_threshold REAL,
                expiry_local_date TEXT,
                notes TEXT,
                updated_at INTEGER NOT NULL DEFAULT 0,
                deleted INTEGER NOT NULL DEFAULT 0,
                raw_json TEXT NOT NULL
            )
            """.trimIndent(),
        )
        db.execSQL(
            """
            CREATE TABLE IF NOT EXISTS reminder_rules (
                id TEXT PRIMARY KEY NOT NULL,
                med_id TEXT NOT NULL,
                slot TEXT NOT NULL,
                time_local TEXT NOT NULL,
                enabled INTEGER NOT NULL DEFAULT 1,
                updated_at INTEGER NOT NULL DEFAULT 0,
                deleted INTEGER NOT NULL DEFAULT 0,
                raw_json TEXT NOT NULL
            )
            """.trimIndent(),
        )
        db.execSQL("CREATE INDEX IF NOT EXISTS idx_rules_med_id ON reminder_rules(med_id)")

        db.execSQL(
            """
            CREATE TABLE IF NOT EXISTS intake_logs (
                id TEXT PRIMARY KEY NOT NULL,
                occurrence_id TEXT,
                med_id TEXT NOT NULL,
                slot TEXT NOT NULL,
                due_at INTEGER NOT NULL DEFAULT 0,
                status TEXT NOT NULL,
                ack_at INTEGER,
                updated_at INTEGER NOT NULL DEFAULT 0,
                raw_json TEXT NOT NULL
            )
            """.trimIndent(),
        )
        db.execSQL("CREATE INDEX IF NOT EXISTS idx_logs_due_at ON intake_logs(due_at)")
        db.execSQL("CREATE INDEX IF NOT EXISTS idx_logs_med_id ON intake_logs(med_id)")

        db.execSQL(
            """
            CREATE TABLE IF NOT EXISTS schedule_revisions (
                id TEXT PRIMARY KEY NOT NULL,
                med_id TEXT NOT NULL,
                source_rule_id TEXT NOT NULL DEFAULT '',
                effective_date TEXT NOT NULL DEFAULT '',
                raw_json TEXT NOT NULL
            )
            """.trimIndent(),
        )
        db.execSQL(
            """
            CREATE TABLE IF NOT EXISTS inventory_logs (
                id TEXT PRIMARY KEY NOT NULL,
                med_id TEXT NOT NULL,
                timestamp INTEGER NOT NULL DEFAULT 0,
                raw_json TEXT NOT NULL
            )
            """.trimIndent(),
        )
        db.execSQL(
            """
            CREATE TABLE IF NOT EXISTS reminder_periods (
                slot TEXT PRIMARY KEY NOT NULL,
                time_local TEXT NOT NULL DEFAULT '',
                enabled INTEGER NOT NULL DEFAULT 1,
                raw_json TEXT NOT NULL
            )
            """.trimIndent(),
        )
        db.execSQL(
            """
            CREATE TABLE IF NOT EXISTS assistant_messages (
                id TEXT PRIMARY KEY NOT NULL,
                created_at INTEGER NOT NULL DEFAULT 0,
                raw_json TEXT NOT NULL
            )
            """.trimIndent(),
        )
        db.execSQL(
            """
            CREATE TABLE IF NOT EXISTS push_states (
                id TEXT PRIMARY KEY NOT NULL,
                raw_json TEXT NOT NULL
            )
            """.trimIndent(),
        )
        db.execSQL(
            """
            CREATE TABLE IF NOT EXISTS sync_lan_metadata (
                k TEXT PRIMARY KEY NOT NULL,
                raw_json TEXT NOT NULL
            )
            """.trimIndent(),
        )
        db.execSQL(
            """
            CREATE TABLE IF NOT EXISTS med_photos (
                id TEXT PRIMARY KEY NOT NULL,
                med_id TEXT NOT NULL,
                kind TEXT NOT NULL DEFAULT 'original',
                file_path TEXT NOT NULL,
                original_file_path TEXT,
                captured_at INTEGER NOT NULL DEFAULT 0
            )
            """.trimIndent(),
        )
        db.execSQL("CREATE INDEX IF NOT EXISTS idx_photos_med_id ON med_photos(med_id)")

        db.execSQL(
            """
            CREATE TABLE IF NOT EXISTS legacy_kv (
                k TEXT PRIMARY KEY NOT NULL,
                v TEXT NOT NULL
            )
            """.trimIndent(),
        )
    }

    override fun onUpgrade(db: SQLiteDatabase, oldVersion: Int, newVersion: Int) {
        onCreate(db)
    }

    fun upsertStoreBatch(storeName: String, items: JSONArray): Int {
        if (items.length() == 0) return 0
        val db = writableDatabase
        var count = 0
        db.beginTransaction()
        try {
            for (i in 0 until items.length()) {
                val obj = items.optJSONObject(i) ?: continue
                val ok = when (storeName) {
                    "meds" -> insertMedication(db, obj)
                    "rules" -> insertRule(db, obj)
                    "logs" -> insertLog(db, obj)
                    "scheduleRevisions" -> insertScheduleRevision(db, obj)
                    "inventoryLogs" -> insertInventoryLog(db, obj)
                    "reminderPeriods" -> insertReminderPeriod(db, obj)
                    "assistantMessages" -> insertAssistantMessage(db, obj)
                    "pushStates" -> insertPushState(db, obj)
                    "syncLanMetadata" -> insertSyncLanMetadata(db, obj)
                    else -> false
                }
                if (ok) count++
            }
            db.setTransactionSuccessful()
        } finally {
            db.endTransaction()
        }
        return count
    }

    fun upsertLocalStorage(kvJson: JSONObject): Int {
        val keys = kvJson.keys()
        val db = writableDatabase
        var count = 0
        db.beginTransaction()
        try {
            while (keys.hasNext()) {
                val k = keys.next()
                val v = kvJson.optString(k, "")
                val cv = ContentValues().apply {
                    put("k", k)
                    put("v", v)
                }
                db.insertWithOnConflict("legacy_kv", null, cv, SQLiteDatabase.CONFLICT_REPLACE)
                count++
            }
            db.setTransactionSuccessful()
        } finally {
            db.endTransaction()
        }
        return count
    }

    fun savePhotoFromDataUrl(
        id: String,
        medId: String,
        kind: String,
        capturedAt: Long,
        dataUrl: String?,
        originalDataUrl: String?,
    ): Boolean {
        if (id.isBlank() || medId.isBlank() || dataUrl.isNullOrBlank()) return false
        val photoDir = File(appContext.filesDir, "medbox_photos").apply { mkdirs() }
        val safeId = id.replace(Regex("[^A-Za-z0-9._-]"), "_")
        val safeMedId = medId.replace(Regex("[^A-Za-z0-9._-]"), "_")

        val mainFile = writeDataUrlToFile(dataUrl, File(photoDir, "${safeMedId}_${safeId}.img")) ?: return false
        val origFile = if (!originalDataUrl.isNullOrBlank()) {
            writeDataUrlToFile(originalDataUrl, File(photoDir, "${safeMedId}_${safeId}_orig.img"))
        } else {
            null
        }

        val cv = ContentValues().apply {
            put("id", id)
            put("med_id", medId)
            put("kind", kind.ifBlank { "original" })
            put("file_path", mainFile.absolutePath)
            if (origFile != null) put("original_file_path", origFile.absolutePath) else putNull("original_file_path")
            put("captured_at", capturedAt)
        }
        writableDatabase.insertWithOnConflict("med_photos", null, cv, SQLiteDatabase.CONFLICT_REPLACE)
        return true
    }

    fun listActiveMedications(): List<NativeMedication> {
        val list = mutableListOf<NativeMedication>()
        readableDatabase.rawQuery(
            "SELECT raw_json FROM medications WHERE deleted = 0 ORDER BY updated_at DESC, name ASC",
            null,
        ).use { cursor ->
            while (cursor.moveToNext()) {
                val raw = cursor.getString(0) ?: continue
                runCatching { JSONObject(raw) }
                    .getOrNull()
                    ?.let { LegacyJsonParsers.parseMedication(it) }
                    ?.let { list += it }
            }
        }
        return list
    }

    fun listActiveRules(): List<NativeReminderRule> {
        val list = mutableListOf<NativeReminderRule>()
        readableDatabase.rawQuery(
            "SELECT raw_json FROM reminder_rules WHERE deleted = 0",
            null,
        ).use { cursor ->
            while (cursor.moveToNext()) {
                val raw = cursor.getString(0) ?: continue
                runCatching { JSONObject(raw) }
                    .getOrNull()
                    ?.let { LegacyJsonParsers.parseReminderRule(it) }
                    ?.let { list += it }
            }
        }
        return list
    }

    fun listRecentLogs(sinceMs: Long): List<NativeIntakeLog> {
        val list = mutableListOf<NativeIntakeLog>()
        readableDatabase.rawQuery(
            "SELECT raw_json FROM intake_logs WHERE due_at >= ? ORDER BY due_at DESC",
            arrayOf(sinceMs.toString()),
        ).use { cursor ->
            while (cursor.moveToNext()) {
                val raw = cursor.getString(0) ?: continue
                runCatching { JSONObject(raw) }
                    .getOrNull()
                    ?.let { LegacyJsonParsers.parseIntakeLog(it) }
                    ?.let { list += it }
            }
        }
        return list
    }

    fun buildTodayDoses(nowMs: Long = System.currentTimeMillis()): List<NativeTodayDose> {
        val meds = listActiveMedications()
        if (meds.isEmpty()) return emptyList()
        val rules = listActiveRules()
        val logs = listRecentLogs(nowMs - 48L * 60L * 60L * 1000L)
        return LegacyJsonParsers.buildTodayDoses(meds, rules, logs, nowMs)
    }

    fun setTodayDoseTaken(dose: NativeTodayDose, taken: Boolean) {
        val now = System.currentTimeMillis()
        if (taken) {
            val obj = JSONObject().apply {
                put("id", dose.id)
                put("medId", dose.medId)
                if (dose.ruleId != null) put("sourceRuleId", dose.ruleId)
                put("slot", dose.slotKey)
                put("dueAt", dose.dueAt)
                put("status", "taken")
                put("ackAt", now)
                put("updatedAt", now)
            }
            insertLog(writableDatabase, obj)
        } else {
            writableDatabase.delete("intake_logs", "id = ?", arrayOf(dose.id))
        }
    }

    fun getLegacyKv(key: String): String? {
        readableDatabase.rawQuery("SELECT v FROM legacy_kv WHERE k = ?", arrayOf(key)).use { cursor ->
            return if (cursor.moveToFirst()) cursor.getString(0) else null
        }
    }

    fun readLegacyCareModePreference(): Boolean? {
        val raw = getLegacyKv("medbox.care-mode.v1")?.trim()?.lowercase() ?: return null
        return when (raw) {
            "on", "true", "1" -> true
            "off", "false", "0" -> false
            else -> null
        }
    }

    fun getStats(): LegacyMigrationStats {
        return LegacyMigrationStats(
            meds = countTable("medications", "deleted = 0"),
            rules = countTable("reminder_rules", "deleted = 0"),
            logs = countTable("intake_logs"),
            scheduleRevisions = countTable("schedule_revisions"),
            inventoryLogs = countTable("inventory_logs"),
            reminderPeriods = countTable("reminder_periods"),
            assistantMessages = countTable("assistant_messages"),
            photos = countTable("med_photos"),
            localStorageKeys = countTable("legacy_kv"),
        )
    }

    private fun countTable(table: String, where: String? = null): Int {
        val sql = if (where == null) "SELECT COUNT(*) FROM $table" else "SELECT COUNT(*) FROM $table WHERE $where"
        readableDatabase.rawQuery(sql, null).use { cursor ->
            return if (cursor.moveToFirst()) cursor.getInt(0) else 0
        }
    }

    private fun insertMedication(db: SQLiteDatabase, obj: JSONObject): Boolean {
        val parsed = LegacyJsonParsers.parseMedication(obj) ?: return false
        val cv = ContentValues().apply {
            put("id", parsed.id)
            put("name", parsed.name)
            put("dosage_text", parsed.dosageText)
            put("amount_per_dose", parsed.amountPerDose)
            put("slots_json", JSONArray(parsed.slots).toString())
            put("meal_rels_json", JSONArray(parsed.mealRels).toString())
            put("days_of_week_json", JSONArray(parsed.daysOfWeek).toString())
            put("reminder_mode", parsed.reminderMode)
            if (parsed.remaining != null) put("remaining", parsed.remaining) else putNull("remaining")
            if (parsed.inventoryUnit != null) put("inventory_unit", parsed.inventoryUnit) else putNull("inventory_unit")
            if (parsed.lowThreshold != null) put("low_threshold", parsed.lowThreshold) else putNull("low_threshold")
            if (parsed.expiryLocalDate != null) put("expiry_local_date", parsed.expiryLocalDate) else putNull("expiry_local_date")
            if (parsed.notes != null) put("notes", parsed.notes) else putNull("notes")
            put("updated_at", parsed.updatedAt)
            put("deleted", if (parsed.deleted) 1 else 0)
            put("raw_json", parsed.rawJson)
        }
        db.insertWithOnConflict("medications", null, cv, SQLiteDatabase.CONFLICT_REPLACE)
        return true
    }

    private fun insertRule(db: SQLiteDatabase, obj: JSONObject): Boolean {
        val parsed = LegacyJsonParsers.parseReminderRule(obj) ?: return false
        val cv = ContentValues().apply {
            put("id", parsed.id)
            put("med_id", parsed.medId)
            put("slot", parsed.slot)
            put("time_local", parsed.timeLocal)
            put("enabled", if (parsed.enabled) 1 else 0)
            put("updated_at", parsed.updatedAt)
            put("deleted", if (parsed.deleted) 1 else 0)
            put("raw_json", parsed.rawJson)
        }
        db.insertWithOnConflict("reminder_rules", null, cv, SQLiteDatabase.CONFLICT_REPLACE)
        return true
    }

    private fun insertLog(db: SQLiteDatabase, obj: JSONObject): Boolean {
        val parsed = LegacyJsonParsers.parseIntakeLog(obj) ?: return false
        val cv = ContentValues().apply {
            put("id", parsed.id)
            if (parsed.occurrenceId != null) put("occurrence_id", parsed.occurrenceId) else putNull("occurrence_id")
            put("med_id", parsed.medId)
            put("slot", parsed.slot)
            put("due_at", parsed.dueAt)
            put("status", parsed.status)
            if (parsed.ackAt != null) put("ack_at", parsed.ackAt) else putNull("ack_at")
            put("updated_at", parsed.updatedAt)
            put("raw_json", parsed.rawJson)
        }
        db.insertWithOnConflict("intake_logs", null, cv, SQLiteDatabase.CONFLICT_REPLACE)
        return true
    }

    private fun insertScheduleRevision(db: SQLiteDatabase, obj: JSONObject): Boolean {
        val id = obj.optString("id", "").trim()
        if (id.isEmpty()) return false
        val cv = ContentValues().apply {
            put("id", id)
            put("med_id", obj.optString("medId", ""))
            put("source_rule_id", obj.optString("sourceRuleId", ""))
            put("effective_date", obj.optString("effectiveDate", ""))
            put("raw_json", obj.toString())
        }
        db.insertWithOnConflict("schedule_revisions", null, cv, SQLiteDatabase.CONFLICT_REPLACE)
        return true
    }

    private fun insertInventoryLog(db: SQLiteDatabase, obj: JSONObject): Boolean {
        val id = obj.optString("id", "").trim()
        if (id.isEmpty()) return false
        val cv = ContentValues().apply {
            put("id", id)
            put("med_id", obj.optString("medId", ""))
            put("timestamp", obj.optLong("timestamp", 0L))
            put("raw_json", obj.toString())
        }
        db.insertWithOnConflict("inventory_logs", null, cv, SQLiteDatabase.CONFLICT_REPLACE)
        return true
    }

    private fun insertReminderPeriod(db: SQLiteDatabase, obj: JSONObject): Boolean {
        val slot = obj.optString("slot", "").trim()
        if (slot.isEmpty()) return false
        val cv = ContentValues().apply {
            put("slot", slot)
            put("time_local", obj.optString("timeLocal", ""))
            put("enabled", if (obj.optBoolean("enabled", true)) 1 else 0)
            put("raw_json", obj.toString())
        }
        db.insertWithOnConflict("reminder_periods", null, cv, SQLiteDatabase.CONFLICT_REPLACE)
        return true
    }

    private fun insertAssistantMessage(db: SQLiteDatabase, obj: JSONObject): Boolean {
        val id = obj.optString("id", "").trim()
        if (id.isEmpty()) return false
        val cv = ContentValues().apply {
            put("id", id)
            put("created_at", obj.optLong("createdAt", 0L))
            put("raw_json", obj.toString())
        }
        db.insertWithOnConflict("assistant_messages", null, cv, SQLiteDatabase.CONFLICT_REPLACE)
        return true
    }

    private fun insertPushState(db: SQLiteDatabase, obj: JSONObject): Boolean {
        val id = obj.optString("id", "").trim()
        if (id.isEmpty()) return false
        val cv = ContentValues().apply {
            put("id", id)
            put("raw_json", obj.toString())
        }
        db.insertWithOnConflict("push_states", null, cv, SQLiteDatabase.CONFLICT_REPLACE)
        return true
    }

    private fun insertSyncLanMetadata(db: SQLiteDatabase, obj: JSONObject): Boolean {
        val k = obj.optString("key", "").trim()
        if (k.isEmpty()) return false
        val cv = ContentValues().apply {
            put("k", k)
            put("raw_json", obj.toString())
        }
        db.insertWithOnConflict("sync_lan_metadata", null, cv, SQLiteDatabase.CONFLICT_REPLACE)
        return true
    }

    private fun writeDataUrlToFile(dataUrl: String, target: File): File? {
        val commaIndex = dataUrl.indexOf(',')
        val base64Part = if (commaIndex >= 0) dataUrl.substring(commaIndex + 1) else dataUrl
        if (base64Part.isBlank()) return null
        return try {
            val bytes = Base64.decode(base64Part, Base64.DEFAULT)
            if (bytes.isEmpty()) return null
            target.writeBytes(bytes)
            target
        } catch (_: Throwable) {
            null
        }
    }
}
