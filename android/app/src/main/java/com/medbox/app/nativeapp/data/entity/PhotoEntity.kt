package com.medbox.app.nativeapp.data.entity

import androidx.room.ColumnInfo
import androidx.room.Entity
import androidx.room.Index
import androidx.room.PrimaryKey

/**
 * Room metadata index corresponding to IndexedDB `photos` store.
 * Image binaries live in private app files (`files/med_photos/`) so SQLite CursorWindow never overflows
 * and photo bytes are excluded from plaintext sync JSON payloads.
 */
@Entity(
    tableName = "photos",
    indices = [
        Index(value = ["med_id"], name = "idx_photos_med_id")
    ]
)
data class PhotoEntity(
    @PrimaryKey
    @ColumnInfo(name = "id")
    val id: String,
    @ColumnInfo(name = "med_id")
    val medId: String,
    @ColumnInfo(name = "kind")
    val kind: String = "original",
    @ColumnInfo(name = "mime_type")
    val mimeType: String = "image/jpeg",
    @ColumnInfo(name = "file_path")
    val filePath: String,
    @ColumnInfo(name = "byte_size")
    val byteSize: Long,
    @ColumnInfo(name = "sha256")
    val sha256: String,
    @ColumnInfo(name = "original_file_path")
    val originalFilePath: String? = null,
    @ColumnInfo(name = "original_sha256")
    val originalSha256: String? = null,
    @ColumnInfo(name = "at")
    val at: Long,
    @ColumnInfo(name = "extra_json")
    val extraJson: String? = null
)
