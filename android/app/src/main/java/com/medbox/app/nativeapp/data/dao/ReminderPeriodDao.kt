package com.medbox.app.nativeapp.data.dao

import androidx.room.Dao
import androidx.room.Insert
import androidx.room.OnConflictStrategy
import androidx.room.Query
import com.medbox.app.nativeapp.data.entity.ReminderPeriodEntity
import kotlinx.coroutines.flow.Flow

@Dao
interface ReminderPeriodDao {
    @Query("SELECT * FROM reminder_periods ORDER BY is_custom ASC, time ASC, slot ASC")
    fun observeAll(): Flow<List<ReminderPeriodEntity>>

    @Query("SELECT * FROM reminder_periods ORDER BY is_custom ASC, time ASC, slot ASC")
    suspend fun listAll(): List<ReminderPeriodEntity>

    @Query("SELECT * FROM reminder_periods WHERE slot = :slot LIMIT 1")
    suspend fun getBySlot(slot: String): ReminderPeriodEntity?

    @Insert(onConflict = OnConflictStrategy.REPLACE)
    suspend fun upsert(entity: ReminderPeriodEntity)

    @Insert(onConflict = OnConflictStrategy.IGNORE)
    suspend fun insertIfAbsent(entities: List<ReminderPeriodEntity>): List<Long>

    @Insert(onConflict = OnConflictStrategy.REPLACE)
    suspend fun upsertAll(entities: List<ReminderPeriodEntity>)

    @Query("DELETE FROM reminder_periods WHERE slot = :slot AND is_custom = 1")
    suspend fun deleteCustomSlot(slot: String): Int

    @Query("SELECT COUNT(*) FROM reminder_periods")
    suspend fun countAll(): Int
}
