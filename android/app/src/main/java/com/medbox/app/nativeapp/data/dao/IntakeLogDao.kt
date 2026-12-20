package com.medbox.app.nativeapp.data.dao

import androidx.room.Dao
import androidx.room.Insert
import androidx.room.OnConflictStrategy
import androidx.room.Query
import com.medbox.app.nativeapp.data.entity.IntakeLogEntity
import kotlinx.coroutines.flow.Flow

@Dao
interface IntakeLogDao {
    @Query("SELECT * FROM intake_logs WHERE deleted = 0 AND due_at BETWEEN :startMillis AND :endMillis ORDER BY due_at ASC")
    fun observeByDueRange(startMillis: Long, endMillis: Long): Flow<List<IntakeLogEntity>>

    @Query("SELECT * FROM intake_logs WHERE deleted = 0 AND due_at BETWEEN :startMillis AND :endMillis ORDER BY due_at ASC")
    suspend fun listByDueRange(startMillis: Long, endMillis: Long): List<IntakeLogEntity>

    @Query("SELECT * FROM intake_logs WHERE id = :id LIMIT 1")
    suspend fun getById(id: String): IntakeLogEntity?

    @Query(
        """
        SELECT * FROM intake_logs
        WHERE deleted = 0
          AND (occurrence_id = :occurrenceId OR id = :occurrenceId OR (occurrence_id IS NULL AND id = :legacyLogId))
        ORDER BY updated_at DESC
        LIMIT 1
        """
    )
    suspend fun findForOccurrence(occurrenceId: String, legacyLogId: String): IntakeLogEntity?

    @Query("SELECT * FROM intake_logs WHERE med_id = :medId AND deleted = 0 ORDER BY due_at DESC")
    suspend fun listByMedId(medId: String): List<IntakeLogEntity>

    @Query("SELECT * FROM intake_logs ORDER BY updated_at DESC")
    suspend fun listAll(): List<IntakeLogEntity>

    @Insert(onConflict = OnConflictStrategy.REPLACE)
    suspend fun upsert(entity: IntakeLogEntity)

    @Insert(onConflict = OnConflictStrategy.REPLACE)
    suspend fun upsertAll(entities: List<IntakeLogEntity>)

    @Query("DELETE FROM intake_logs WHERE id = :id")
    suspend fun deleteById(id: String)

    @Query("SELECT COUNT(*) FROM intake_logs")
    suspend fun countAll(): Int
}
