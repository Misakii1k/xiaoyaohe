package com.medbox.app.nativeapp.data.entity

import androidx.room.ColumnInfo
import androidx.room.Entity
import androidx.room.Index
import androidx.room.PrimaryKey
import kotlinx.serialization.Serializable

/**
 * Room entity corresponding to IndexedDB `rules` store (src/db/schema.ts ReminderRule).
 */
@Serializable
@Entity(
    tableName = "reminder_rules",
    indices = [
        Index(value = ["med_id"], name = "idx_reminder_rules_med_id"),
        Index(value = ["deleted", "enabled"], name = "idx_reminder_rules_deleted_enabled")
    ]
)
data class ReminderRuleEntity(
    @PrimaryKey
    @ColumnInfo(name = "id")
    val id: String,
    @ColumnInfo(name = "med_id")
    val medId: String,
    @ColumnInfo(name = "slot")
    val slot: String,
    @ColumnInfo(name = "time")
    val time: String,
    @ColumnInfo(name = "days_of_week_json")
    val daysOfWeekJson: String = "[]",
    @ColumnInfo(name = "cycle_active_days")
    val cycleActiveDays: Int? = null,
    @ColumnInfo(name = "cycle_rest_days")
    val cycleRestDays: Int? = null,
    @ColumnInfo(name = "cycle_start_date")
    val cycleStartDate: String? = null,
    @ColumnInfo(name = "cycle_start_needs_review")
    val cycleStartNeedsReview: Boolean = false,
    @ColumnInfo(name = "reminder_mode")
    val reminderMode: String = "strong",
    @ColumnInfo(name = "escalate_json")
    val escalateJson: String? = null,
    @ColumnInfo(name = "enabled")
    val enabled: Boolean = true,
    @ColumnInfo(name = "deleted")
    val deleted: Boolean = false,
    @ColumnInfo(name = "created_at")
    val createdAt: Long,
    @ColumnInfo(name = "updated_at")
    val updatedAt: Long,
    @ColumnInfo(name = "extra_json")
    val extraJson: String? = null
)
