package com.medbox.app.nativeapp.data.dao

import androidx.room.Dao
import androidx.room.Insert
import androidx.room.OnConflictStrategy
import androidx.room.Query
import com.medbox.app.nativeapp.data.entity.MigrationAuditEntity
import kotlinx.coroutines.flow.Flow

@Dao
interface MigrationAuditDao {
    @Query("SELECT * FROM migration_audits ORDER BY started_at DESC")
    fun observeAll(): Flow<List<MigrationAuditEntity>>

    @Query("SELECT * FROM migration_audits WHERE migration_id = :migrationId LIMIT 1")
    suspend fun getById(migrationId: String): MigrationAuditEntity?

    @Query("SELECT * FROM migration_audits WHERE status = 'migration_complete' ORDER BY completed_at DESC LIMIT 1")
    suspend fun getLatestCompleted(): MigrationAuditEntity?

    @Insert(onConflict = OnConflictStrategy.REPLACE)
    suspend fun upsert(entity: MigrationAuditEntity)
}
