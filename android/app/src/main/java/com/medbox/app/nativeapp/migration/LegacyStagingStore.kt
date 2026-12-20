package com.medbox.app.nativeapp.migration

import com.medbox.app.nativeapp.data.repository.MedboxJson
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import java.io.File
import java.io.FileOutputStream
import java.security.MessageDigest
import java.util.Base64

data class StagedRecord(
    val key: String,
    val value: JsonObject
)

data class ValidatedStagingSnapshot(
    val manifest: LegacyExportManifest,
    val stores: Map<String, List<StagedRecord>>,
    val photos: List<StagedPhotoMetadata>,
    val localStorage: Map<String, String>,
    val expectedDigestSha256: String
)

/**
 * Disk-backed temporary staging area for legacy IndexedDB export batches & chunked photo blobs.
 * Validates JSON structure, per-store record counts, primary-key uniqueness, and photo byte lengths
 * + SHA-256 checksums BEFORE anything touches the production Room database.
 */
class LegacyStagingStore(
    private val stagingDir: File
) {
    private val storesDir = File(stagingDir, "stores")
    private val photosDir = File(stagingDir, "photos")
    private val photosMetaFile = File(stagingDir, "photos_meta.jsonl")
    private val localStorageFile = File(stagingDir, "local_storage.json")
    private val manifestFile = File(stagingDir, "manifest.json")

    fun reset() {
        if (stagingDir.exists()) {
            stagingDir.deleteRecursively()
        }
        storesDir.mkdirs()
        photosDir.mkdirs()
    }

    fun appendStoreBatch(storeName: String, batchJson: String) {
        val safeName = sanitizeStoreName(storeName)
        val parsed = runCatching { MedboxJson.parseToJsonElement(batchJson).jsonArray }
            .getOrElse { throw LegacyMigrationException("stage_$safeName", "旧数据批次格式损坏，无法解析", true, it) }
        val file = File(storesDir, "$safeName.jsonl")
        FileOutputStream(file, true).bufferedWriter(Charsets.UTF_8).use { writer ->
            for (item in parsed) {
                writer.write(item.toString())
                writer.newLine()
            }
        }
    }

    fun appendPhotoChunk(photoId: String, role: String, chunkIndex: Int, base64Chunk: String) {
        val decoded = runCatching { Base64.getDecoder().decode(base64Chunk) }
            .getOrElse { throw LegacyMigrationException("stage_photo_chunk", "旧照片数据块解码失败", true, it) }
        val file = photoBinaryFile(photoId, role)
        if (chunkIndex == 0 && file.exists()) {
            file.delete()
        }
        FileOutputStream(file, true).use { out ->
            out.write(decoded)
        }
    }

    fun recordPhotoMetadata(metaJson: String) {
        val parsed = runCatching { MedboxJson.decodeFromString<StagedPhotoMetadata>(metaJson) }
            .getOrElse { throw LegacyMigrationException("stage_photo_meta", "旧照片信息格式异常", true, it) }
        FileOutputStream(photosMetaFile, true).bufferedWriter(Charsets.UTF_8).use { writer ->
            writer.write(MedboxJson.encodeToString(StagedPhotoMetadata.serializer(), parsed))
            writer.newLine()
        }
    }

    fun writeLocalStorageDump(json: String) {
        runCatching { MedboxJson.parseToJsonElement(json).jsonObject }
            .getOrElse { throw LegacyMigrationException("stage_local_storage", "旧设置项格式损坏", true, it) }
        localStorageFile.writeText(json, Charsets.UTF_8)
    }

    fun writeManifest(manifestJson: String): LegacyExportManifest {
        val manifest = runCatching { MedboxJson.decodeFromString<LegacyExportManifest>(manifestJson) }
            .getOrElse { throw LegacyMigrationException("stage_manifest", "旧数据迁移清单损坏", true, it) }
        manifestFile.writeText(manifestJson, Charsets.UTF_8)
        return manifest
    }

    fun photoBinaryFile(photoId: String, role: String): File {
        val safeRole = if (role == "original") "original" else "main"
        val hash = sha256Hex("$photoId:$safeRole".toByteArray(Charsets.UTF_8))
        return File(photosDir, "${hash}_$safeRole.bin")
    }

    /**
     * Validates all staged files against the manifest:
     * 1. Valid JSON on every line
     * 2. Exact record count match per store
     * 3. Primary-key uniqueness per store
     * 4. Exact byte length & SHA-256 verification for every photo binary (main + originalBlob)
     */
    fun validateAndLoad(): ValidatedStagingSnapshot {
        if (!manifestFile.isFile) {
            throw LegacyMigrationException("validate_manifest", "迁移清单缺失，请重试迁移", true)
        }
        val manifest = runCatching {
            MedboxJson.decodeFromString<LegacyExportManifest>(manifestFile.readText(Charsets.UTF_8))
        }.getOrElse {
            throw LegacyMigrationException("validate_manifest", "迁移清单无法读取，请重试迁移", true, it)
        }

        val stores = linkedMapOf<String, List<StagedRecord>>()
        for (storeName in EXPECTED_JSON_STORES) {
            val expectedCount = manifest.counts[storeName] ?: 0
            val records = readAndValidateStore(storeName, expectedCount)
            stores[storeName] = records
        }

        // Validate photos metadata + binary lengths + SHA-256 checksums
        val expectedPhotos = manifest.counts["photos"] ?: 0
        val photos = readAndValidatePhotos(expectedPhotos)

        // Load localStorage map
        val localStorage = mutableMapOf<String, String>()
        if (localStorageFile.isFile) {
            val obj = runCatching { MedboxJson.parseToJsonElement(localStorageFile.readText(Charsets.UTF_8)).jsonObject }
                .getOrElse { throw LegacyMigrationException("validate_local_storage", "旧设置项校验失败", true, it) }
            obj.forEach { (k, v) ->
                if (v is JsonPrimitive && v.isString) {
                    localStorage[k] = v.content
                }
            }
        }

        val expectedDigest = computeCanonicalDigest(stores, photos)
        return ValidatedStagingSnapshot(
            manifest = manifest,
            stores = stores,
            photos = photos,
            localStorage = localStorage,
            expectedDigestSha256 = expectedDigest
        )
    }

    fun cleanup() {
        if (stagingDir.exists()) {
            stagingDir.deleteRecursively()
        }
    }

    private fun readAndValidateStore(storeName: String, expectedCount: Int): List<StagedRecord> {
        val file = File(storesDir, "$storeName.jsonl")
        if (!file.isFile) {
            if (expectedCount == 0) return emptyList()
            throw LegacyMigrationException("validate_$storeName", "旧数据表 $storeName 缺失（预期 $expectedCount 条）", true)
        }
        val seenKeys = hashSetOf<String>()
        val result = mutableListOf<StagedRecord>()
        file.forEachLine(Charsets.UTF_8) { rawLine ->
            val line = rawLine.trim()
            if (line.isEmpty()) return@forEachLine
            val obj = runCatching { MedboxJson.parseToJsonElement(line).jsonObject }
                .getOrElse { throw LegacyMigrationException("validate_$storeName", "旧数据表 $storeName 包含损坏记录", true, it) }
            val keyEl = obj["key"]
            val valEl = obj["value"]
            if (valEl !is JsonObject) {
                throw LegacyMigrationException("validate_$storeName", "旧数据表 $storeName 记录结构异常", true)
            }
            val key = extractKeyString(keyEl, valEl, storeName)
            if (key.isBlank()) {
                throw LegacyMigrationException("validate_$storeName", "旧数据表 $storeName 存在空主键记录", true)
            }
            if (!seenKeys.add(key)) {
                throw LegacyMigrationException("validate_$storeName", "旧数据表 $storeName 检测到重复主键：$key", true)
            }
            result.add(StagedRecord(key = key, value = valEl))
        }
        if (result.size != expectedCount) {
            throw LegacyMigrationException(
                "validate_$storeName",
                "旧数据表 $storeName 条目数不一致（预期 $expectedCount，实际 ${result.size}）",
                true
            )
        }
        return result
    }

    private fun readAndValidatePhotos(expectedCount: Int): List<StagedPhotoMetadata> {
        if (!photosMetaFile.isFile) {
            if (expectedCount == 0) return emptyList()
            throw LegacyMigrationException("validate_photos", "旧照片元数据缺失（预期 $expectedCount 张）", true)
        }
        val seenIds = hashSetOf<String>()
        val photos = mutableListOf<StagedPhotoMetadata>()
        photosMetaFile.forEachLine(Charsets.UTF_8) { rawLine ->
            val line = rawLine.trim()
            if (line.isEmpty()) return@forEachLine
            val meta = runCatching { MedboxJson.decodeFromString<StagedPhotoMetadata>(line) }
                .getOrElse { throw LegacyMigrationException("validate_photos", "旧照片元数据损坏", true, it) }
            if (meta.id.isBlank() || !seenIds.add(meta.id)) {
                throw LegacyMigrationException("validate_photos", "旧照片主键缺失或重复", true)
            }
            if (meta.byteSize > 0L) {
                val mainFile = photoBinaryFile(meta.id, "main")
                if (!mainFile.isFile || mainFile.length() != meta.byteSize) {
                    throw LegacyMigrationException("validate_photos", "旧照片文件长度校验失败，请重试", true)
                }
                val actualSha = sha256Hex(mainFile.readBytes())
                if (!actualSha.equals(meta.sha256, ignoreCase = true)) {
                    throw LegacyMigrationException("validate_photos", "旧照片完整性校验不通过，请重试", true)
                }
            }
            if (meta.originalByteSize > 0L) {
                val origFile = photoBinaryFile(meta.id, "original")
                if (!origFile.isFile || origFile.length() != meta.originalByteSize) {
                    throw LegacyMigrationException("validate_photos", "旧原图文件长度校验失败，请重试", true)
                }
                val actualOrigSha = sha256Hex(origFile.readBytes())
                if (!actualOrigSha.equals(meta.originalSha256, ignoreCase = true)) {
                    throw LegacyMigrationException("validate_photos", "旧原图完整性校验不通过，请重试", true)
                }
            }
            photos.add(meta)
        }
        if (photos.size != expectedCount) {
            throw LegacyMigrationException(
                "validate_photos",
                "旧照片数量不一致（预期 $expectedCount，实际 ${photos.size}）",
                true
            )
        }
        return photos
    }

    private fun extractKeyString(keyEl: JsonElement?, value: JsonObject, storeName: String): String {
        if (keyEl is JsonPrimitive) return keyEl.content
        val fallbackKeyField = when (storeName) {
            "reminderPeriods" -> "slot"
            "syncLanMetadata" -> "key"
            else -> "id"
        }
        return value[fallbackKeyField]?.jsonPrimitive?.content.orEmpty()
    }

    private fun sanitizeStoreName(raw: String): String {
        val cleaned = raw.trim()
        require(cleaned in EXPECTED_JSON_STORES) { "Unexpected legacy store: $raw" }
        return cleaned
    }

    companion object {
        val EXPECTED_JSON_STORES = listOf(
            "meds",
            "rules",
            "logs",
            "scheduleRevisions",
            "inventoryLogs",
            "reminderPeriods",
            "assistantMessages",
            "pushStates",
            "syncLanMetadata",
            "outbox",
            "syncV2Metadata",
            "cloudSyncAccounts"
        )

        fun computeCanonicalDigest(
            stores: Map<String, List<StagedRecord>>,
            photos: List<StagedPhotoMetadata>
        ): String {
            val sb = StringBuilder()
            for (storeName in EXPECTED_JSON_STORES) {
                val ids = stores[storeName].orEmpty().map { it.key }.sorted()
                sb.append(storeName).append('=').append(ids.size).append(':').append(ids.joinToString(",")).append('\n')
            }
            val photoEntries = photos
                .sortedBy { it.id }
                .joinToString(",") { "${it.id}|${it.byteSize}|${it.sha256}|${it.originalSha256}" }
            sb.append("photos=").append(photos.size).append(':').append(photoEntries).append('\n')
            return sha256Hex(sb.toString().toByteArray(Charsets.UTF_8))
        }

        fun computeDigestFromRoomIds(
            storeIdMap: Map<String, List<String>>,
            photoDigests: List<String>
        ): String {
            val sb = StringBuilder()
            for (storeName in EXPECTED_JSON_STORES) {
                val ids = storeIdMap[storeName].orEmpty().sorted()
                sb.append(storeName).append('=').append(ids.size).append(':').append(ids.joinToString(",")).append('\n')
            }
            val sortedPhotos = photoDigests.sorted().joinToString(",")
            sb.append("photos=").append(photoDigests.size).append(':').append(sortedPhotos).append('\n')
            return sha256Hex(sb.toString().toByteArray(Charsets.UTF_8))
        }

        fun sha256Hex(bytes: ByteArray): String =
            MessageDigest.getInstance("SHA-256")
                .digest(bytes)
                .joinToString("") { "%02x".format(it) }
    }
}
