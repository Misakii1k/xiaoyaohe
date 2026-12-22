package com.medbox.app.nativeapp.data.entity

import androidx.room.ColumnInfo
import androidx.room.Entity
import androidx.room.Index
import androidx.room.PrimaryKey

/**
 * Corresponds to IndexedDB `pushStates` store (deduplicates reminder push states across upgrades).
 */
@Entity(
    tableName = "push_states",
    indices = [Index(value = ["updated_at"], name = "idx_push_states_updated_at")]
)
data class PushStateEntity(
    @PrimaryKey
    @ColumnInfo(name = "id")
    val id: String,
    @ColumnInfo(name = "payload_json")
    val payloadJson: String,
    @ColumnInfo(name = "updated_at")
    val updatedAt: Long
)

/**
 * Corresponds to IndexedDB `syncLanMetadata` store (HLC counter and per-entity tombstones/clocks).
 */
@Entity(tableName = "sync_lan_metadata")
data class SyncLanMetadataEntity(
    @PrimaryKey
    @ColumnInfo(name = "key")
    val key: String,
    @ColumnInfo(name = "entity_type")
    val entityType: String? = null,
    @ColumnInfo(name = "entity_id")
    val entityId: String? = null,
    @ColumnInfo(name = "clock")
    val clock: Long = 0L,
    @ColumnInfo(name = "device_id")
    val deviceId: String? = null,
    @ColumnInfo(name = "deleted")
    val deleted: Boolean = false,
    @ColumnInfo(name = "payload_json")
    val payloadJson: String,
    @ColumnInfo(name = "updated_at")
    val updatedAt: Long
)

/**
 * Corresponds to auxiliary IndexedDB `medbox-sync-v1` (`accounts` store) for incremental cloud sync state.
 */
@Entity(tableName = "cloud_sync_state")
data class CloudSyncStateEntity(
    @PrimaryKey
    @ColumnInfo(name = "account_id")
    val accountId: String,
    @ColumnInfo(name = "cursor")
    val cursor: String? = null,
    @ColumnInfo(name = "remote_json")
    val remoteJson: String = "{}",
    @ColumnInfo(name = "base_json")
    val baseJson: String = "{}",
    @ColumnInfo(name = "local_hashes_json")
    val localHashesJson: String = "{}",
    @ColumnInfo(name = "pushed_revs_json")
    val pushedRevsJson: String = "{}",
    @ColumnInfo(name = "updated_at")
    val updatedAt: Long
)

/**
 * Lossless archive for legacy stores (`outbox`, `syncV2Metadata`) when migrating pre-v6 IndexedDB installs.
 */
@Entity(
    tableName = "legacy_archive_kv",
    primaryKeys = ["store_name", "record_key"]
)
data class LegacyArchiveKvEntity(
    @ColumnInfo(name = "store_name")
    val storeName: String,
    @ColumnInfo(name = "record_key")
    val recordKey: String,
    @ColumnInfo(name = "payload_json")
    val payloadJson: String,
    @ColumnInfo(name = "imported_at")
    val importedAt: Long
)
