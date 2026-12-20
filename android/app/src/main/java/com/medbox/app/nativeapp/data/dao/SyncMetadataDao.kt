package com.medbox.app.nativeapp.data.dao

import androidx.room.Dao
import androidx.room.Insert
import androidx.room.OnConflictStrategy
import androidx.room.Query
import com.medbox.app.nativeapp.data.entity.CloudSyncStateEntity
import com.medbox.app.nativeapp.data.entity.LegacyArchiveKvEntity
import com.medbox.app.nativeapp.data.entity.PushStateEntity
import com.medbox.app.nativeapp.data.entity.SyncLanMetadataEntity
import kotlinx.coroutines.flow.Flow

@Dao
interface SyncMetadataDao {
    // Push states
    @Query("SELECT * FROM push_states")
    suspend fun listPushStates(): List<PushStateEntity>

    @Query("SELECT * FROM push_states WHERE id = :id LIMIT 1")
    suspend fun getPushState(id: String): PushStateEntity?

    @Insert(onConflict = OnConflictStrategy.REPLACE)
    suspend fun upsertPushState(entity: PushStateEntity)

    @Insert(onConflict = OnConflictStrategy.REPLACE)
    suspend fun upsertPushStates(entities: List<PushStateEntity>)

    @Query("DELETE FROM push_states WHERE updated_at < :cutoffMillis")
    suspend fun prunePushStatesBefore(cutoffMillis: Long): Int

    // LAN sync metadata
    @Query("SELECT * FROM sync_lan_metadata")
    suspend fun listLanMetadata(): List<SyncLanMetadataEntity>

    @Query("SELECT * FROM sync_lan_metadata WHERE key = :key LIMIT 1")
    suspend fun getLanMetadata(key: String): SyncLanMetadataEntity?

    @Insert(onConflict = OnConflictStrategy.REPLACE)
    suspend fun upsertLanMetadata(entity: SyncLanMetadataEntity)

    @Insert(onConflict = OnConflictStrategy.REPLACE)
    suspend fun upsertLanMetadataAll(entities: List<SyncLanMetadataEntity>)

    // Cloud sync incremental state
    @Query("SELECT * FROM cloud_sync_state WHERE account_id = :accountId LIMIT 1")
    fun observeCloudSyncState(accountId: String): Flow<CloudSyncStateEntity?>

    @Query("SELECT * FROM cloud_sync_state WHERE account_id = :accountId LIMIT 1")
    suspend fun getCloudSyncState(accountId: String): CloudSyncStateEntity?

    @Insert(onConflict = OnConflictStrategy.REPLACE)
    suspend fun upsertCloudSyncState(entity: CloudSyncStateEntity)

    @Query("DELETE FROM cloud_sync_state WHERE account_id = :accountId")
    suspend fun deleteCloudSyncState(accountId: String): Int

    // Legacy pre-v6 archive (`outbox`, `syncV2Metadata`)
    @Query("SELECT * FROM legacy_archive_kv WHERE store_name = :storeName")
    suspend fun listLegacyArchive(storeName: String): List<LegacyArchiveKvEntity>

    @Insert(onConflict = OnConflictStrategy.REPLACE)
    suspend fun upsertLegacyArchiveAll(entities: List<LegacyArchiveKvEntity>)

    @Query("SELECT COUNT(*) FROM push_states")
    suspend fun countPushStates(): Int

    @Query("SELECT COUNT(*) FROM sync_lan_metadata")
    suspend fun countLanMetadata(): Int
}
