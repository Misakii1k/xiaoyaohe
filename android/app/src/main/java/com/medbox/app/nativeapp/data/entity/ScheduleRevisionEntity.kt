package com.medbox.app.nativeapp.data.entity

import androidx.room.ColumnInfo
import androidx.room.Entity
import androidx.room.Index
import androidx.room.PrimaryKey
import kotlinx.serialization.Serializable

/**
 * Append-only immutable schedule revision snapshot corresponding to IndexedDB `scheduleRevisions`.
 * Revisions are NEVER overwritten so historical adherence and calendar projections remain accurate.
 */
@Serializable
@Entity(
    tableName = "schedule_revisions",
    indices = [
        Index(value = ["med_id"], name = "idx_schedule_revisions_med_id"),
        Index(value = ["source_rule_id", "effective_date"], name = "idx_schedule_revisions_rule_effective")
    ]
)
data class ScheduleRevisionEntity(
    @PrimaryKey
    @ColumnInfo(name = "id")
    val id: String,
    @ColumnInfo(name = "med_id")
    val medId: String,
    @ColumnInfo(name = "source_rule_id")
    val sourceRuleId: String,
    @ColumnInfo(name = "effective_date")
    val effectiveDate: String,
    @ColumnInfo(name = "created_at")
    val createdAt: Long,
    @ColumnInfo(name = "enabled")
    val enabled: Boolean,
    @ColumnInfo(name = "slot")
    val slot: String,
    @ColumnInfo(name = "time")
    val time: String,
    @ColumnInfo(name = "days_of_week_json")
    val daysOfWeekJson: String = "[]",
    @ColumnInfo(name = "cycle_json")
    val cycleJson: String? = null,
    @ColumnInfo(name = "cycle_start_date")
    val cycleStartDate: String? = null,
    @ColumnInfo(name = "dose_json")
    val doseJson: String? = null,
    @ColumnInfo(name = "review_flags_json")
    val reviewFlagsJson: String = "[]",
    @ColumnInfo(name = "snapshot_json")
    val snapshotJson: String
)
