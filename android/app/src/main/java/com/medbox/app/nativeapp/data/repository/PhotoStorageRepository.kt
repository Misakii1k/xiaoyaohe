package com.medbox.app.nativeapp.data.repository

import android.content.Context
import androidx.room.withTransaction
import com.medbox.app.nativeapp.data.MedboxDatabase
import com.medbox.app.nativeapp.data.entity.PhotoEntity
import kotlinx.coroutines.flow.Flow
import java.io.File
import java.security.MessageDigest

/**
 * Stores medication photo binaries in private app files (`files/med_photos/`) and indexes metadata in Room.
 * Guarantees photo bytes never enter plaintext sync JSON payloads or bloat SQLite CursorWindow.
 */
class PhotoStorageRepository(
    private val db: MedboxDatabase,
    private val photoDir: File
) {
    constructor(context: Context, db: MedboxDatabase) : this(
        db = db,
        photoDir = File(context.applicationContext.filesDir, PHOTO_DIR_NAME)
    )

    private val photoDao = db.photoDao()

    fun observeLatestPhoto(medId: String): Flow<PhotoEntity?> = photoDao.observeLatestByMedId(medId)
    fun observeAllPhotos(): Flow<List<PhotoEntity>> = photoDao.observeAll()

    suspend fun saveReplacementPhoto(
        photoId: String,
        medId: String,
        bytes: ByteArray,
        mimeType: String = "image/jpeg",
        kind: String = "original",
        originalBytes: ByteArray? = null,
        atMillis: Long
    ): PhotoEntity {
        if (!photoDir.exists()) photoDir.mkdirs()
        val ext = extensionForMime(mimeType)
        val sha = sha256Hex(bytes)
        val targetFile = File(photoDir, "${photoId}_$sha.$ext")
        writeAtomically(targetFile, bytes)

        var originalPath: String? = null
        var originalSha: String? = null
        if (originalBytes != null && originalBytes.isNotEmpty()) {
            originalSha = sha256Hex(originalBytes)
            val origFile = File(photoDir, "${photoId}_orig_$originalSha.$ext")
            writeAtomically(origFile, originalBytes)
            originalPath = origFile.absolutePath
        }

        val entity = PhotoEntity(
            id = photoId,
            medId = medId,
            kind = kind,
            mimeType = mimeType,
            filePath = targetFile.absolutePath,
            byteSize = bytes.size.toLong(),
            sha256 = sha,
            originalFilePath = originalPath,
            originalSha256 = originalSha,
            at = atMillis
        )

        val previousFiles = mutableListOf<String>()
        db.withTransaction {
            val existing = photoDao.listByMedId(medId)
            existing.forEach { old ->
                if (old.filePath != entity.filePath) previousFiles.add(old.filePath)
                if (old.originalFilePath != null && old.originalFilePath != entity.originalFilePath) {
                    previousFiles.add(old.originalFilePath)
                }
            }
            photoDao.deleteByMedId(medId)
            photoDao.upsert(entity)
        }
        previousFiles.forEach { path -> runCatching { File(path).delete() } }
        return entity
    }

    suspend fun readPhotoBytes(entity: PhotoEntity): ByteArray? {
        val file = File(entity.filePath)
        return if (file.isFile) file.readBytes() else null
    }

    private fun writeAtomically(target: File, bytes: ByteArray) {
        val temp = File(photoDir, "${target.name}.tmp")
        temp.writeBytes(bytes)
        if (target.exists()) target.delete()
        if (!temp.renameTo(target)) {
            target.writeBytes(bytes)
            temp.delete()
        }
    }

    companion object {
        const val PHOTO_DIR_NAME = "med_photos"

        fun sha256Hex(bytes: ByteArray): String =
            MessageDigest.getInstance("SHA-256")
                .digest(bytes)
                .joinToString("") { "%02x".format(it) }

        private fun extensionForMime(mimeType: String): String = when (mimeType.lowercase()) {
            "image/png" -> "png"
            "image/webp" -> "webp"
            else -> "jpg"
        }
    }
}
