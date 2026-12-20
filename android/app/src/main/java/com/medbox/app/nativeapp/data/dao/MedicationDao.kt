package com.medbox.app.nativeapp.data.dao

import androidx.room.Dao
import androidx.room.Insert
import androidx.room.OnConflictStrategy
import androidx.room.Query
import com.medbox.app.nativeapp.data.entity.MedicationEntity
import kotlinx.coroutines.flow.Flow

@Dao
interface MedicationDao {
    @Query("SELECT * FROM medications WHERE deleted = 0 ORDER BY updated_at DESC, name ASC")
    fun observeActive(): Flow<List<MedicationEntity>>

    @Query("SELECT * FROM medications WHERE deleted = 1 ORDER BY updated_at DESC")
    fun observeDeleted(): Flow<List<MedicationEntity>>

    @Query("SELECT * FROM medications ORDER BY updated_at DESC")
    fun observeAll(): Flow<List<MedicationEntity>>

    @Query("SELECT * FROM medications WHERE deleted = 0 ORDER BY updated_at DESC, name ASC")
    suspend fun listActive(): List<MedicationEntity>

    @Query("SELECT * FROM medications ORDER BY updated_at DESC")
    suspend fun listAll(): List<MedicationEntity>

    @Query("SELECT * FROM medications WHERE id = :id LIMIT 1")
    suspend fun getById(id: String): MedicationEntity?

    @Query("SELECT * FROM medications WHERE id = :id LIMIT 1")
    fun observeById(id: String): Flow<MedicationEntity?>

    @Insert(onConflict = OnConflictStrategy.REPLACE)
    suspend fun upsert(entity: MedicationEntity)

    @Insert(onConflict = OnConflictStrategy.REPLACE)
    suspend fun upsertAll(entities: List<MedicationEntity>)

    @Query("SELECT COUNT(*) FROM medications WHERE deleted = 0")
    suspend fun countActive(): Int

    @Query("SELECT COUNT(*) FROM medications")
    suspend fun countAll(): Int
}
