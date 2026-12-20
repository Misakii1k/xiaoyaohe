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
