package com.medbox.app.nativeapp.data.entity

import androidx.room.ColumnInfo
import androidx.room.Entity
import androidx.room.PrimaryKey

/**
 * Audit trail for legacy v1.4.3 IndexedDB import and future data migrations.
 * Added in Room schema v2 via MIGRATION_1_2.
 */
@Entity(tableName = "migration_audits")
data class MigrationAuditEntity(
    @PrimaryKey
    @ColumnInfo(name = "migration_id")
    val migrationId: String,
    @ColumnInfo(name = "source_version")
    val sourceVersion: String,
    @ColumnInfo(name = "started_at")
    val startedAt: Long,
    @ColumnInfo(name = "completed_at")
    val completedAt: Long? = null,
    @ColumnInfo(name = "status")
    val status: String,
    @ColumnInfo(name = "counts_json")
    val countsJson: String = "{}",
    @ColumnInfo(name = "digest_sha256")
    val digestSha256: String? = null,
    @ColumnInfo(name = "error_stage")
    val errorStage: String? = null,
    @ColumnInfo(name = "error_message")
    val errorMessage: String? = null,
    @ColumnInfo(name = "retryable")
    val retryable: Boolean = true
)
