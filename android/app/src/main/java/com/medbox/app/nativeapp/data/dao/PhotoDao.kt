package com.medbox.app.nativeapp.data.dao

import androidx.room.Dao
import androidx.room.Insert
import androidx.room.OnConflictStrategy
import androidx.room.Query
import com.medbox.app.nativeapp.data.entity.PhotoEntity
import kotlinx.coroutines.flow.Flow

@Dao
interface PhotoDao {
    @Query("SELECT * FROM photos ORDER BY at DESC")
    fun observeAll(): Flow<List<PhotoEntity>>

    @Query("SELECT * FROM photos WHERE med_id = :medId ORDER BY at DESC LIMIT 1")
    fun observeLatestByMedId(medId: String): Flow<PhotoEntity?>

    @Query("SELECT * FROM photos WHERE med_id = :medId ORDER BY at DESC")
    suspend fun listByMedId(medId: String): List<PhotoEntity>

    @Query("SELECT * FROM photos WHERE id = :id LIMIT 1")
    suspend fun getById(id: String): PhotoEntity?

    @Query("SELECT * FROM photos ORDER BY at DESC")
    suspend fun listAll(): List<PhotoEntity>

    @Insert(onConflict = OnConflictStrategy.REPLACE)
    suspend fun upsert(entity: PhotoEntity)

    @Insert(onConflict = OnConflictStrategy.REPLACE)
    suspend fun upsertAll(entities: List<PhotoEntity>)

    @Query("DELETE FROM photos WHERE med_id = :medId")
    suspend fun deleteByMedId(medId: String): Int

    @Query("SELECT COUNT(*) FROM photos")
    suspend fun countAll(): Int
}
