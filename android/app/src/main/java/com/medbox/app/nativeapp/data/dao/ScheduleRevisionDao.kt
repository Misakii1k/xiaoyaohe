package com.medbox.app.nativeapp.data.dao

import androidx.room.Dao
import androidx.room.Insert
import androidx.room.OnConflictStrategy
import androidx.room.Query
import com.medbox.app.nativeapp.data.entity.ScheduleRevisionEntity
import kotlinx.coroutines.flow.Flow

/**
 * Append-only DAO: revisions use OnConflictStrategy.IGNORE so historical boundaries
 * are never silently overwritten.
 */
@Dao
interface ScheduleRevisionDao {
    @Query("SELECT * FROM schedule_revisions ORDER BY effective_date DESC, created_at DESC, id DESC")
    fun observeAll(): Flow<List<ScheduleRevisionEntity>>

    @Query("SELECT * FROM schedule_revisions ORDER BY effective_date DESC, created_at DESC, id DESC")
    suspend fun listAll(): List<ScheduleRevisionEntity>

    @Query("SELECT * FROM schedule_revisions WHERE med_id = :medId ORDER BY effective_date DESC, created_at DESC, id DESC")
    suspend fun listByMedId(medId: String): List<ScheduleRevisionEntity>

    @Query("SELECT * FROM schedule_revisions WHERE source_rule_id = :sourceRuleId ORDER BY effective_date DESC, created_at DESC, id DESC")
    suspend fun listBySourceRuleId(sourceRuleId: String): List<ScheduleRevisionEntity>

    @Insert(onConflict = OnConflictStrategy.IGNORE)
    suspend fun insertIfAbsent(entity: ScheduleRevisionEntity): Long

    @Insert(onConflict = OnConflictStrategy.IGNORE)
    suspend fun insertAllIfAbsent(entities: List<ScheduleRevisionEntity>): List<Long>

    @Query("SELECT COUNT(*) FROM schedule_revisions")
    suspend fun countAll(): Int
}
