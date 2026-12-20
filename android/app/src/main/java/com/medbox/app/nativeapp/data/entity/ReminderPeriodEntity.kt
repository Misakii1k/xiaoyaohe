package com.medbox.app.nativeapp.data.entity

import androidx.room.ColumnInfo
import androidx.room.Entity
import androidx.room.PrimaryKey
import kotlinx.serialization.Serializable

/**
 * Room entity corresponding to IndexedDB `reminderPeriods` store.
 */
@Serializable
@Entity(tableName = "reminder_periods")
data class ReminderPeriodEntity(
    @PrimaryKey
    @ColumnInfo(name = "slot")
    val slot: String,
    @ColumnInfo(name = "name")
    val name: String? = null,
    @ColumnInfo(name = "is_custom")
    val isCustom: Boolean = false,
    @ColumnInfo(name = "enabled")
    val enabled: Boolean = true,
    @ColumnInfo(name = "time")
    val time: String,
    @ColumnInfo(name = "extra_times_json")
    val extraTimesJson: String = "[]",
    @ColumnInfo(name = "mode")
    val mode: String = "strong",
    @ColumnInfo(name = "escalate_json")
    val escalateJson: String? = null,
    @ColumnInfo(name = "state")
    val state: String = "synced",
    @ColumnInfo(name = "updated_at")
    val updatedAt: Long,
    @ColumnInfo(name = "extra_json")
    val extraJson: String? = null
)
