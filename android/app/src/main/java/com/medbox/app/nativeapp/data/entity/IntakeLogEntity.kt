package com.medbox.app.nativeapp.data.entity

import androidx.room.ColumnInfo
import androidx.room.Entity
import androidx.room.Index
import androidx.room.PrimaryKey
import kotlinx.serialization.Serializable

/**
 * Room entity corresponding to IndexedDB `logs` store (src/db/schema.ts IntakeLog).
 * Supports both canonical occurrence IDs (`occurrence:<ruleId>:<date>`) and legacy IDs (`<ruleId>_<YYYYMMDD>`).
 */
@Serializable
@Entity(
    tableName = "intake_logs",
    indices = [
        Index(value = ["due_at"], name = "idx_intake_logs_due_at"),
        Index(value = ["med_id"], name = "idx_intake_logs_med_id"),
        Index(value = ["occurrence_id"], name = "idx_intake_logs_occurrence_id")
    ]
)
data class IntakeLogEntity(
    @PrimaryKey
    @ColumnInfo(name = "id")
    val id: String,
    @ColumnInfo(name = "occurrence_id")
    val occurrenceId: String? = null,
    @ColumnInfo(name = "schedule_revision_id")
    val scheduleRevisionId: String? = null,
    @ColumnInfo(name = "source_rule_id")
    val sourceRuleId: String? = null,
    @ColumnInfo(name = "med_id")
    val medId: String,
    @ColumnInfo(name = "slot")
    val slot: String,
    @ColumnInfo(name = "due_at")
    val dueAt: Long,
    @ColumnInfo(name = "status")
    val status: String,
    @ColumnInfo(name = "acted_at")
    val actedAt: Long? = null,
    @ColumnInfo(name = "pre_deducted")
    val preDeducted: Boolean = false,
    @ColumnInfo(name = "inventory_delta")
    val inventoryDelta: Double? = null,
    @ColumnInfo(name = "inventory_operation_log_id")
    val inventoryOperationLogId: String? = null,
    @ColumnInfo(name = "deleted")
    val deleted: Boolean = false,
    @ColumnInfo(name = "updated_at")
    val updatedAt: Long,
    @ColumnInfo(name = "extra_json")
    val extraJson: String? = null
)
