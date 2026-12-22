package com.medbox.app.nativeapp.data.entity

import androidx.room.ColumnInfo
import androidx.room.Entity
import androidx.room.Index
import androidx.room.PrimaryKey
import kotlinx.serialization.Serializable

/**
 * Room entity corresponding to IndexedDB `inventoryLogs` store (InventoryOperationLog).
 * Records every stock adjustment, source, undo chain, and linked intake record.
 */
@Serializable
@Entity(
    tableName = "inventory_operations",
    indices = [
        Index(value = ["med_id", "timestamp"], name = "idx_inventory_ops_med_time"),
        Index(value = ["intake_log_id"], name = "idx_inventory_ops_intake_id"),
        Index(value = ["undone_log_id"], name = "idx_inventory_ops_undone_id")
    ]
)
data class InventoryOperationEntity(
    @PrimaryKey
    @ColumnInfo(name = "id")
    val id: String,
    @ColumnInfo(name = "med_id")
    val medId: String,
    @ColumnInfo(name = "action")
    val action: String,
    @ColumnInfo(name = "previous_remaining")
    val previousRemaining: Double,
    @ColumnInfo(name = "new_remaining")
    val newRemaining: Double,
    @ColumnInfo(name = "delta")
    val delta: Double,
    @ColumnInfo(name = "unit")
    val unit: String,
    @ColumnInfo(name = "source")
    val source: String,
    @ColumnInfo(name = "can_undo")
    val canUndo: Boolean,
    @ColumnInfo(name = "intake_log_id")
    val intakeLogId: String? = null,
    @ColumnInfo(name = "undone_log_id")
    val undoneLogId: String? = null,
    @ColumnInfo(name = "note")
    val note: String? = null,
    @ColumnInfo(name = "timestamp")
    val timestamp: Long,
    @ColumnInfo(name = "extra_json")
    val extraJson: String? = null
)
