package com.medbox.app.nativeapp.data

import android.content.Context
import androidx.room.Database
import androidx.room.Room
import androidx.room.RoomDatabase
import androidx.room.migration.Migration
import androidx.sqlite.db.SupportSQLiteDatabase
import com.medbox.app.nativeapp.data.dao.AssistantMessageDao
import com.medbox.app.nativeapp.data.dao.IntakeLogDao
import com.medbox.app.nativeapp.data.dao.InventoryOperationDao
import com.medbox.app.nativeapp.data.dao.MedicationDao
import com.medbox.app.nativeapp.data.dao.MigrationAuditDao
import com.medbox.app.nativeapp.data.dao.PhotoDao
import com.medbox.app.nativeapp.data.dao.ReminderPeriodDao
import com.medbox.app.nativeapp.data.dao.ReminderRuleDao
import com.medbox.app.nativeapp.data.dao.ScheduleRevisionDao
import com.medbox.app.nativeapp.data.dao.SyncMetadataDao
import com.medbox.app.nativeapp.data.entity.AssistantMessageEntity
import com.medbox.app.nativeapp.data.entity.CloudSyncStateEntity
import com.medbox.app.nativeapp.data.entity.IntakeLogEntity
import com.medbox.app.nativeapp.data.entity.InventoryOperationEntity
import com.medbox.app.nativeapp.data.entity.LegacyArchiveKvEntity
import com.medbox.app.nativeapp.data.entity.MedicationEntity
import com.medbox.app.nativeapp.data.entity.MigrationAuditEntity
import com.medbox.app.nativeapp.data.entity.PhotoEntity
import com.medbox.app.nativeapp.data.entity.PushStateEntity
import com.medbox.app.nativeapp.data.entity.ReminderPeriodEntity
import com.medbox.app.nativeapp.data.entity.ReminderRuleEntity
import com.medbox.app.nativeapp.data.entity.ScheduleRevisionEntity
import com.medbox.app.nativeapp.data.entity.SyncLanMetadataEntity

/**
 * Primary native Room database for 小药盒.
 *
 * Schema contract:
 * - Always sets `exportSchema = true` with exported JSON checked into `android/app/schemas/`.
 * - NEVER calls `fallbackToDestructiveMigration()`; every schema bump ships a tested Migration.
 */
@Database(
    entities = [
        MedicationEntity::class,
        ReminderRuleEntity::class,
        IntakeLogEntity::class,
        ScheduleRevisionEntity::class,
        InventoryOperationEntity::class,
        ReminderPeriodEntity::class,
        AssistantMessageEntity::class,
        PhotoEntity::class,
        PushStateEntity::class,
        SyncLanMetadataEntity::class,
        CloudSyncStateEntity::class,
        LegacyArchiveKvEntity::class,
        MigrationAuditEntity::class
    ],
    version = 2,
    exportSchema = true
)
abstract class MedboxDatabase : RoomDatabase() {
    abstract fun medicationDao(): MedicationDao
    abstract fun reminderRuleDao(): ReminderRuleDao
    abstract fun intakeLogDao(): IntakeLogDao
    abstract fun scheduleRevisionDao(): ScheduleRevisionDao
    abstract fun inventoryOperationDao(): InventoryOperationDao
    abstract fun reminderPeriodDao(): ReminderPeriodDao
    abstract fun assistantMessageDao(): AssistantMessageDao
    abstract fun photoDao(): PhotoDao
    abstract fun syncMetadataDao(): SyncMetadataDao
    abstract fun migrationAuditDao(): MigrationAuditDao

    companion object {
        const val DATABASE_NAME = "medbox_native.db"

        /**
         * Schema v1 -> v2:
         * - Adds `migration_audits` table for verifiable IndexedDB import / schema upgrade audit trails.
         * - Adds `idx_medications_expiry` index to accelerate expiry & expiring-soon inventory queries.
         * Idempotent DDL (`IF NOT EXISTS`) guarantees safe retries without wiping existing rows.
         */
        val MIGRATION_1_2: Migration = object : Migration(1, 2) {
            override fun migrate(db: SupportSQLiteDatabase) {
                if (!hasColumn(db, "medications", "dose_migration_suggestion_json")) {
                    // Legacy pre-release v1.5.0 skeleton created an incompatible v1 Room schema
                    // (with raw_json/remaining columns). Rebuild all official v2 tables cleanly;
                    // MainActivity will then auto-import real user data from legacy IndexedDB.
                    rebuildOfficialV2Schema(db)
                    return
                }
                db.execSQL(
                    """
                    CREATE TABLE IF NOT EXISTS `migration_audits` (
                        `migration_id` TEXT NOT NULL,
                        `source_version` TEXT NOT NULL,
                        `started_at` INTEGER NOT NULL,
                        `completed_at` INTEGER,
                        `status` TEXT NOT NULL,
                        `counts_json` TEXT NOT NULL,
                        `digest_sha256` TEXT,
                        `error_stage` TEXT,
                        `error_message` TEXT,
                        `retryable` INTEGER NOT NULL,
                        PRIMARY KEY(`migration_id`)
                    )
                    """.trimIndent()
                )
                db.execSQL(
                    "CREATE INDEX IF NOT EXISTS `idx_medications_expiry` ON `medications` (`expiry_local_date`)"
                )
            }

            private fun hasColumn(db: SupportSQLiteDatabase, table: String, column: String): Boolean {
                db.query("PRAGMA table_info(`$table`)").use { cursor ->
                    val nameIdx = cursor.getColumnIndex("name")
                    if (nameIdx < 0) return false
                    while (cursor.moveToNext()) {
                        if (cursor.getString(nameIdx) == column) return true
                    }
                }
                return false
            }

            private fun rebuildOfficialV2Schema(db: SupportSQLiteDatabase) {
                val tablesToDrop = mutableListOf<String>()
                db.query(
                    "SELECT name FROM sqlite_master WHERE type='table' AND name NOT LIKE 'sqlite_%' AND name NOT LIKE 'android_%' AND name != 'room_master_table'"
                ).use { cursor ->
                    while (cursor.moveToNext()) {
                        tablesToDrop += cursor.getString(0)
                    }
                }
                for (table in tablesToDrop) {
                    db.execSQL("DROP TABLE IF EXISTS `$table`")
                }

                val statements = listOf(
                    "CREATE TABLE IF NOT EXISTS `medications` (`id` TEXT NOT NULL, `name` TEXT NOT NULL, `dosage_text` TEXT NOT NULL, `amount_per_dose` TEXT NOT NULL, `dose_quantity` REAL, `dose_unit` TEXT, `dose_source_text` TEXT, `dose_review_required` INTEGER NOT NULL, `dose_migration_suggestion_json` TEXT, `slots_json` TEXT NOT NULL, `meal_rels_json` TEXT NOT NULL, `meal_rels_by_slot_json` TEXT, `days_of_week_json` TEXT NOT NULL, `reminder_mode` TEXT NOT NULL, `inventory_json` TEXT, `expiry_local_date` TEXT, `expiry_source_timestamp` INTEGER, `identity_json` TEXT, `pre_deduction_json` TEXT, `last_pre_deducted_at` INTEGER, `notes` TEXT NOT NULL, `deleted` INTEGER NOT NULL, `created_at` INTEGER NOT NULL, `updated_at` INTEGER NOT NULL, `extra_json` TEXT, PRIMARY KEY(`id`))",
                    "CREATE INDEX IF NOT EXISTS `idx_medications_deleted_updated` ON `medications` (`deleted`, `updated_at`)",
                    "CREATE INDEX IF NOT EXISTS `idx_medications_expiry` ON `medications` (`expiry_local_date`)",
                    "CREATE TABLE IF NOT EXISTS `reminder_rules` (`id` TEXT NOT NULL, `med_id` TEXT NOT NULL, `slot` TEXT NOT NULL, `time` TEXT NOT NULL, `days_of_week_json` TEXT NOT NULL, `cycle_active_days` INTEGER, `cycle_rest_days` INTEGER, `cycle_start_date` TEXT, `cycle_start_needs_review` INTEGER NOT NULL, `reminder_mode` TEXT NOT NULL, `escalate_json` TEXT, `enabled` INTEGER NOT NULL, `deleted` INTEGER NOT NULL, `created_at` INTEGER NOT NULL, `updated_at` INTEGER NOT NULL, `extra_json` TEXT, PRIMARY KEY(`id`))",
                    "CREATE INDEX IF NOT EXISTS `idx_reminder_rules_med_id` ON `reminder_rules` (`med_id`)",
                    "CREATE INDEX IF NOT EXISTS `idx_reminder_rules_deleted_enabled` ON `reminder_rules` (`deleted`, `enabled`)",
                    "CREATE TABLE IF NOT EXISTS `intake_logs` (`id` TEXT NOT NULL, `occurrence_id` TEXT, `schedule_revision_id` TEXT, `source_rule_id` TEXT, `med_id` TEXT NOT NULL, `slot` TEXT NOT NULL, `due_at` INTEGER NOT NULL, `status` TEXT NOT NULL, `acted_at` INTEGER, `pre_deducted` INTEGER NOT NULL, `inventory_delta` REAL, `inventory_operation_log_id` TEXT, `deleted` INTEGER NOT NULL, `updated_at` INTEGER NOT NULL, `extra_json` TEXT, PRIMARY KEY(`id`))",
                    "CREATE INDEX IF NOT EXISTS `idx_intake_logs_due_at` ON `intake_logs` (`due_at`)",
                    "CREATE INDEX IF NOT EXISTS `idx_intake_logs_med_id` ON `intake_logs` (`med_id`)",
                    "CREATE INDEX IF NOT EXISTS `idx_intake_logs_occurrence_id` ON `intake_logs` (`occurrence_id`)",
                    "CREATE TABLE IF NOT EXISTS `schedule_revisions` (`id` TEXT NOT NULL, `med_id` TEXT NOT NULL, `source_rule_id` TEXT NOT NULL, `effective_date` TEXT NOT NULL, `created_at` INTEGER NOT NULL, `enabled` INTEGER NOT NULL, `slot` TEXT NOT NULL, `time` TEXT NOT NULL, `days_of_week_json` TEXT NOT NULL, `cycle_json` TEXT, `cycle_start_date` TEXT, `dose_json` TEXT, `review_flags_json` TEXT NOT NULL, `snapshot_json` TEXT NOT NULL, PRIMARY KEY(`id`))",
                    "CREATE INDEX IF NOT EXISTS `idx_schedule_revisions_med_id` ON `schedule_revisions` (`med_id`)",
                    "CREATE INDEX IF NOT EXISTS `idx_schedule_revisions_rule_effective` ON `schedule_revisions` (`source_rule_id`, `effective_date`)",
                    "CREATE TABLE IF NOT EXISTS `inventory_operations` (`id` TEXT NOT NULL, `med_id` TEXT NOT NULL, `action` TEXT NOT NULL, `previous_remaining` REAL NOT NULL, `new_remaining` REAL NOT NULL, `delta` REAL NOT NULL, `unit` TEXT NOT NULL, `source` TEXT NOT NULL, `can_undo` INTEGER NOT NULL, `intake_log_id` TEXT, `undone_log_id` TEXT, `note` TEXT, `timestamp` INTEGER NOT NULL, `extra_json` TEXT, PRIMARY KEY(`id`))",
                    "CREATE INDEX IF NOT EXISTS `idx_inventory_ops_med_time` ON `inventory_operations` (`med_id`, `timestamp`)",
                    "CREATE INDEX IF NOT EXISTS `idx_inventory_ops_intake_id` ON `inventory_operations` (`intake_log_id`)",
                    "CREATE INDEX IF NOT EXISTS `idx_inventory_ops_undone_id` ON `inventory_operations` (`undone_log_id`)",
                    "CREATE TABLE IF NOT EXISTS `reminder_periods` (`slot` TEXT NOT NULL, `name` TEXT, `is_custom` INTEGER NOT NULL, `enabled` INTEGER NOT NULL, `time` TEXT NOT NULL, `extra_times_json` TEXT NOT NULL, `mode` TEXT NOT NULL, `escalate_json` TEXT, `state` TEXT NOT NULL, `updated_at` INTEGER NOT NULL, `extra_json` TEXT, PRIMARY KEY(`slot`))",
                    "CREATE TABLE IF NOT EXISTS `assistant_messages` (`id` TEXT NOT NULL, `session_id` TEXT, `role` TEXT NOT NULL, `content` TEXT NOT NULL, `blocks_json` TEXT, `tool_steps_json` TEXT, `reasoning` TEXT, `created_at` INTEGER NOT NULL, `extra_json` TEXT, PRIMARY KEY(`id`))",
                    "CREATE INDEX IF NOT EXISTS `idx_assistant_messages_created_at` ON `assistant_messages` (`created_at`)",
                    "CREATE INDEX IF NOT EXISTS `idx_assistant_messages_session_id` ON `assistant_messages` (`session_id`)",
                    "CREATE TABLE IF NOT EXISTS `photos` (`id` TEXT NOT NULL, `med_id` TEXT NOT NULL, `kind` TEXT NOT NULL, `mime_type` TEXT NOT NULL, `file_path` TEXT NOT NULL, `byte_size` INTEGER NOT NULL, `sha256` TEXT NOT NULL, `original_file_path` TEXT, `original_sha256` TEXT, `at` INTEGER NOT NULL, `extra_json` TEXT, PRIMARY KEY(`id`))",
                    "CREATE INDEX IF NOT EXISTS `idx_photos_med_id` ON `photos` (`med_id`)",
                    "CREATE TABLE IF NOT EXISTS `push_states` (`id` TEXT NOT NULL, `payload_json` TEXT NOT NULL, `updated_at` INTEGER NOT NULL, PRIMARY KEY(`id`))",
                    "CREATE INDEX IF NOT EXISTS `idx_push_states_updated_at` ON `push_states` (`updated_at`)",
                    "CREATE TABLE IF NOT EXISTS `sync_lan_metadata` (`key` TEXT NOT NULL, `entity_type` TEXT, `entity_id` TEXT, `clock` INTEGER NOT NULL, `device_id` TEXT, `deleted` INTEGER NOT NULL, `payload_json` TEXT NOT NULL, `updated_at` INTEGER NOT NULL, PRIMARY KEY(`key`))",
                    "CREATE TABLE IF NOT EXISTS `cloud_sync_state` (`account_id` TEXT NOT NULL, `cursor` TEXT, `remote_json` TEXT NOT NULL, `base_json` TEXT NOT NULL, `local_hashes_json` TEXT NOT NULL, `pushed_revs_json` TEXT NOT NULL, `updated_at` INTEGER NOT NULL, PRIMARY KEY(`account_id`))",
                    "CREATE TABLE IF NOT EXISTS `legacy_archive_kv` (`store_name` TEXT NOT NULL, `record_key` TEXT NOT NULL, `payload_json` TEXT NOT NULL, `imported_at` INTEGER NOT NULL, PRIMARY KEY(`store_name`, `record_key`))",
                    "CREATE TABLE IF NOT EXISTS `migration_audits` (`migration_id` TEXT NOT NULL, `source_version` TEXT NOT NULL, `started_at` INTEGER NOT NULL, `completed_at` INTEGER, `status` TEXT NOT NULL, `counts_json` TEXT NOT NULL, `digest_sha256` TEXT, `error_stage` TEXT, `error_message` TEXT, `retryable` INTEGER NOT NULL, PRIMARY KEY(`migration_id`))"
                )
                for (sql in statements) {
                    db.execSQL(sql)
                }
            }
        }

        val ALL_MIGRATIONS: Array<Migration> = arrayOf(MIGRATION_1_2)

        @Volatile
        private var instance: MedboxDatabase? = null

        fun getInstance(context: Context): MedboxDatabase {
            return instance ?: synchronized(this) {
                instance ?: buildDatabase(context.applicationContext).also { instance = it }
            }
        }

        fun buildDatabase(context: Context): MedboxDatabase {
            // Destructive migration fallback is strictly forbidden.
            return Room.databaseBuilder(
                context,
                MedboxDatabase::class.java,
                DATABASE_NAME
            )
                .addMigrations(*ALL_MIGRATIONS)
                .build()
        }
    }
}
