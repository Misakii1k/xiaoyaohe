package com.medbox.app.nativeapp.data.dao

import androidx.room.Dao
import androidx.room.Insert
import androidx.room.OnConflictStrategy
import androidx.room.Query
import com.medbox.app.nativeapp.data.entity.ReminderRuleEntity
import kotlinx.coroutines.flow.Flow

@Dao
interface ReminderRuleDao {
    @Query("SELECT * FROM reminder_rules WHERE deleted = 0 ORDER BY time ASC, id ASC")
    fun observeActive(): Flow<List<ReminderRuleEntity>>

    @Query("SELECT * FROM reminder_rules WHERE med_id = :medId AND deleted = 0 ORDER BY time ASC")
    fun observeByMedId(medId: String): Flow<List<ReminderRuleEntity>>

    @Query("SELECT * FROM reminder_rules WHERE med_id = :medId ORDER BY time ASC")
    suspend fun listByMedIdIncludingDeleted(medId: String): List<ReminderRuleEntity>

    @Query("SELECT * FROM reminder_rules WHERE deleted = 0 ORDER BY time ASC, id ASC")
    suspend fun listActive(): List<ReminderRuleEntity>

    @Query("SELECT * FROM reminder_rules ORDER BY updated_at DESC")
    suspend fun listAll(): List<ReminderRuleEntity>

    @Query("SELECT * FROM reminder_rules WHERE id = :id LIMIT 1")
    suspend fun getById(id: String): ReminderRuleEntity?

    @Insert(onConflict = OnConflictStrategy.REPLACE)
    suspend fun upsert(entity: ReminderRuleEntity)

    @Insert(onConflict = OnConflictStrategy.REPLACE)
    suspend fun upsertAll(entities: List<ReminderRuleEntity>)

    @Query("SELECT COUNT(*) FROM reminder_rules")
    suspend fun countAll(): Int
}
