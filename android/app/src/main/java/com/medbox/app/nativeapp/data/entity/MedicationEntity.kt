package com.medbox.app.nativeapp.data.entity

import androidx.room.ColumnInfo
import androidx.room.Entity
import androidx.room.Index
import androidx.room.PrimaryKey
import kotlinx.serialization.Serializable

/**
 * Room entity corresponding to IndexedDB `meds` store (src/db/schema.ts Medication).
 * High-frequency query fields are flattened into indexed columns; structured sub-objects
 * and unknown legacy fields live in controlled JSON columns to ensure lossless round-trip.
 */
@Serializable
@Entity(
    tableName = "medications",
    indices = [
        Index(value = ["deleted", "updated_at"], name = "idx_medications_deleted_updated"),
        Index(value = ["expiry_local_date"], name = "idx_medications_expiry")
    ]
)
data class MedicationEntity(
    @PrimaryKey
    @ColumnInfo(name = "id")
    val id: String,
    @ColumnInfo(name = "name")
    val name: String,
    @ColumnInfo(name = "dosage_text")
    val dosageText: String = "",
    @ColumnInfo(name = "amount_per_dose")
    val amountPerDose: String = "",
    @ColumnInfo(name = "dose_quantity")
    val doseQuantity: Double? = null,
    @ColumnInfo(name = "dose_unit")
    val doseUnit: String? = null,
    @ColumnInfo(name = "dose_source_text")
    val doseSourceText: String? = null,
    @ColumnInfo(name = "dose_review_required")
    val doseReviewRequired: Boolean = false,
    @ColumnInfo(name = "dose_migration_suggestion_json")
    val doseMigrationSuggestionJson: String? = null,
    @ColumnInfo(name = "slots_json")
    val slotsJson: String = "[]",
    @ColumnInfo(name = "meal_rels_json")
    val mealRelsJson: String = "[]",
    @ColumnInfo(name = "meal_rels_by_slot_json")
    val mealRelsBySlotJson: String? = null,
    @ColumnInfo(name = "days_of_week_json")
    val daysOfWeekJson: String = "[]",
    @ColumnInfo(name = "reminder_mode")
    val reminderMode: String = "strong",
    @ColumnInfo(name = "inventory_json")
    val inventoryJson: String? = null,
    @ColumnInfo(name = "expiry_local_date")
    val expiryLocalDate: String? = null,
    @ColumnInfo(name = "expiry_source_timestamp")
    val expirySourceTimestamp: Long? = null,
    @ColumnInfo(name = "identity_json")
    val identityJson: String? = null,
    @ColumnInfo(name = "pre_deduction_json")
    val preDeductionJson: String? = null,
    @ColumnInfo(name = "last_pre_deducted_at")
    val lastPreDeductedAt: Long? = null,
    @ColumnInfo(name = "notes")
    val notes: String = "",
    @ColumnInfo(name = "deleted")
    val deleted: Boolean = false,
    @ColumnInfo(name = "created_at")
    val createdAt: Long,
    @ColumnInfo(name = "updated_at")
    val updatedAt: Long,
    @ColumnInfo(name = "extra_json")
    val extraJson: String? = null
)

@Serializable
data class MedicationInventoryData(
    val remaining: Double,
    val unit: String,
    val packageQuantity: Double? = null,
    val packageUnit: String? = null,
    val lowThreshold: Double? = null,
    val expiryLocalDate: String? = null,
    val expirySourceTimestamp: Long? = null,
    val lastReminderAt: Long? = null,
    val updatedAt: Long = 0L
)

@Serializable
data class PreDeductionSnapshotData(
    val date: String,
    val occurrenceIds: List<String> = emptyList(),
    val dosesByOccurrenceId: Map<String, Double> = emptyMap(),
    val totalDose: Double = 0.0,
    val deductedAt: Long = 0L,
    val doseUnit: String? = null,
    // Keep one ordinary daily snapshot at the root for older clients.
    val otherDays: Map<String, PreDeductionSnapshotData> = emptyMap(),
    // Sorted using "deduct on intake". Never expose these IDs as prepaid.
    val pendingByOccurrenceId: Map<String, Double> = emptyMap()
)

@Serializable
data class MedicationIdentityData(
    val approvalNumber: String? = null,
    val gtins: List<String> = emptyList(),
    val rawCodes: List<String> = emptyList(),
    val aliases: List<String> = emptyList(),
    val brand: String? = null,
    val genericName: String? = null
)
