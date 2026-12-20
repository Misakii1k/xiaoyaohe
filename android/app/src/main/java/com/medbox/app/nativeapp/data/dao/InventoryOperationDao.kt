package com.medbox.app.nativeapp.data.dao

import androidx.room.Dao
import androidx.room.Insert
import androidx.room.OnConflictStrategy
import androidx.room.Query
import com.medbox.app.nativeapp.data.entity.InventoryOperationEntity
import kotlinx.coroutines.flow.Flow

@Dao
interface InventoryOperationDao {
    @Query("SELECT * FROM inventory_operations ORDER BY timestamp DESC, id DESC")
    fun observeAll(): Flow<List<InventoryOperationEntity>>

    @Query("SELECT * FROM inventory_operations WHERE med_id = :medId ORDER BY timestamp DESC, id DESC")
    fun observeByMedId(medId: String): Flow<List<InventoryOperationEntity>>

    @Query("SELECT * FROM inventory_operations WHERE med_id = :medId ORDER BY timestamp DESC, id DESC")
    suspend fun listByMedId(medId: String): List<InventoryOperationEntity>

    @Query("SELECT * FROM inventory_operations WHERE timestamp >= :sinceMillis ORDER BY timestamp DESC, id DESC")
    suspend fun listSince(sinceMillis: Long): List<InventoryOperationEntity>

    @Query("SELECT * FROM inventory_operations WHERE id = :id LIMIT 1")
    suspend fun getById(id: String): InventoryOperationEntity?

    @Query("SELECT * FROM inventory_operations ORDER BY timestamp DESC, id DESC")
    suspend fun listAll(): List<InventoryOperationEntity>

    @Insert(onConflict = OnConflictStrategy.REPLACE)
    suspend fun upsert(entity: InventoryOperationEntity)

    @Insert(onConflict = OnConflictStrategy.REPLACE)
    suspend fun upsertAll(entities: List<InventoryOperationEntity>)

    @Query("SELECT COUNT(*) FROM inventory_operations")
    suspend fun countAll(): Int
}
