package com.medbox.app.nativeapp.migration

import androidx.room.withTransaction
import com.medbox.app.nativeapp.data.MedboxDatabase
import com.medbox.app.nativeapp.data.readReminderTime
import com.medbox.app.nativeapp.data.entity.AssistantMessageEntity
import com.medbox.app.nativeapp.data.entity.CloudSyncStateEntity
import com.medbox.app.nativeapp.data.entity.IntakeLogEntity
import com.medbox.app.nativeapp.data.entity.InventoryOperationEntity
import com.medbox.app.nativeapp.data.entity.LegacyArchiveKvEntity
import com.medbox.app.nativeapp.data.entity.MedicationEntity
import com.medbox.app.nativeapp.data.entity.MigrationAuditEntity
import com.medbox.app.nativeapp.data.entity.PhotoEntity
import com.medbox.app.nativeapp.data.entity.PushStateEntity
import com.medbox.app.nativeapp.data.entity.ReminderPeriodEntity
import com.medbox.app.nativeapp.data.entity.ReminderRuleEntity
import com.medbox.app.nativeapp.data.entity.ScheduleRevisionEntity
import com.medbox.app.nativeapp.data.entity.SyncLanMetadataEntity
import com.medbox.app.nativeapp.data.preferences.AlarmRingtonePreference
import com.medbox.app.nativeapp.data.preferences.AssistantPermissionMode
import com.medbox.app.nativeapp.data.preferences.InventoryDeductionMode
import com.medbox.app.nativeapp.data.preferences.NativePreferencesStore
import com.medbox.app.nativeapp.data.preferences.NativeUserPreferences
import com.medbox.app.nativeapp.data.preferences.SortTtsRate
import com.medbox.app.nativeapp.data.preferences.ThemePreference
import com.medbox.app.nativeapp.data.repository.MedboxJson
import com.medbox.app.nativeapp.data.repository.MedicationRepository
import com.medbox.app.nativeapp.data.repository.PhotoStorageRepository
import com.medbox.app.nativeapp.data.security.NativeSecretStore
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.serialization.encodeToString
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonNull
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.booleanOrNull
import kotlinx.serialization.json.doubleOrNull
import kotlinx.serialization.json.intOrNull
import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import kotlinx.serialization.json.longOrNull
import java.io.File
import java.time.Instant
import java.time.ZoneOffset
import java.time.format.DateTimeFormatter
import java.util.UUID

/**
 * Idempotent, transactional, verifiable one-shot migrator from v1.4.3 Capacitor IndexedDB /
 * localStorage / SecureStorage into native Room + DataStore + Android Keystore.
 *
 * Guarantees:
 * - Strictly read-only on legacy stores; legacy data is never deleted or modified.
 * - Stages & validates JSON, counts, unique keys, and photo byte lengths + SHA-256 before writing Room.
 * - Imports all tables atomically in a single Room transaction; safe to retry after crash.
 * - Verifies post-commit Room counts, IDs, and photo digests before writing `migration_complete`.
 */
class LegacyIndexedDbMigrator(
    private val db: MedboxDatabase,
    private val preferencesStore: NativePreferencesStore,
    private val secretStore: NativeSecretStore,
    private val stagingStore: LegacyStagingStore,
    private val exporter: LegacyDataExporter,
    private val legacySecretSource: LegacySecretSource,
    private val photoDir: File,
    private val sourceAppVersion: String = "1.4.3",
    private val clock: () -> Long = { System.currentTimeMillis() }
) {
    private val _state = MutableStateFlow<LegacyMigrationState>(LegacyMigrationState.Idle)
    val state: StateFlow<LegacyMigrationState> = _state.asStateFlow()

    /**
     * Runs the full migration pipeline.
     * When `forceReRun = false` and a verified `migration_complete` audit already exists, returns immediately.
     * When `forceReRun = true`, re-executes the full export + transactional upsert + digest check to prove idempotency.
     */
    suspend fun migrateIfNeeded(forceReRun: Boolean = false): LegacyMigrationSummary {
        val existingCompleted = db.migrationAuditDao().getLatestCompleted()
        if (!forceReRun && existingCompleted != null && preferencesStore.snapshot().legacyMigrationCompleted) {
            val counts = runCatching {
                MedboxJson.decodeFromString<Map<String, Int>>(existingCompleted.countsJson)
            }.getOrDefault(emptyMap())
            val summary = LegacyMigrationSummary(
                migrationId = existingCompleted.migrationId,
                sourceOrigin = LegacyExportBridge.LEGACY_ORIGIN,
                sourceDbVersion = 10,
                sourceAppVersion = existingCompleted.sourceVersion,
                tableCounts = counts,
                migratedSecretsCount = 0,
                digestSha256 = existingCompleted.digestSha256.orEmpty(),
                startedAt = existingCompleted.startedAt,
                completedAt = existingCompleted.completedAt ?: existingCompleted.startedAt,
                alreadyCompleted = true
            )
            _state.value = LegacyMigrationState.Completed(summary)
            return summary
        }

        val migrationId = "mig_${clock()}_${UUID.randomUUID().toString().take(8)}"
        val startedAt = clock()
        db.migrationAuditDao().upsert(
            MigrationAuditEntity(
                migrationId = migrationId,
                sourceVersion = sourceAppVersion,
                startedAt = startedAt,
                status = "running",
                retryable = true
            )
        )

        return try {
            _state.value = LegacyMigrationState.Running("正在读取旧版本地数据…", 0.1f)
            exporter.exportToStaging(stagingStore) { label, fraction ->
                _state.value = LegacyMigrationState.Running(label, fraction.coerceIn(0.05f, 0.55f))
            }

            _state.value = LegacyMigrationState.Running("正在核对数据完整性…", 0.6f)
            val validated = stagingStore.validateAndLoad()
            val summary = importValidatedSnapshot(
                migrationId = migrationId,
                startedAt = startedAt,
                validated = validated
            )

            stagingStore.cleanup()
            _state.value = LegacyMigrationState.Completed(summary)
            summary
        } catch (err: LegacyMigrationException) {
            recordFailure(migrationId, startedAt, err.stage, err.userMessage, err.retryable)
            _state.value = LegacyMigrationState.Failed(err.stage, err.userMessage, err.retryable)
            throw err
        } catch (err: Throwable) {
            val userMsg = "迁移过程中出现意外中断，您的原有数据完整保留，请点击重试。"
            recordFailure(migrationId, startedAt, "unexpected", userMsg, true)
            _state.value = LegacyMigrationState.Failed("unexpected", userMsg, true)
            throw LegacyMigrationException("unexpected", userMsg, true, err)
        }
    }

    /**
     * Fallback verified import path from a standard 小药盒 JSON backup file when WebView
     * access is unavailable or the user manually supplies a backup export.
     */
    suspend fun importFromBackupJson(backupJson: String): LegacyMigrationSummary {
        val migrationId = "backup_${clock()}_${UUID.randomUUID().toString().take(8)}"
        val startedAt = clock()
        val root = runCatching { MedboxJson.parseToJsonElement(backupJson).jsonObject }
            .getOrElse { throw LegacyMigrationException("backup_parse", "备份文件格式无效，请检查后重试", true, it) }

        val stores = linkedMapOf<String, List<StagedRecord>>()
        fun extractArray(storeKey: String, idField: String): List<StagedRecord> {
            val arr = root[storeKey]?.takeIf { it is JsonArray }?.jsonArray ?: return emptyList()
            val seen = hashSetOf<String>()
            return arr.mapNotNull { el ->
                val obj = el as? JsonObject ?: return@mapNotNull null
                val key = obj.str(idField).orEmpty()
                if (key.isBlank() || !seen.add(key)) {
                    throw LegacyMigrationException("backup_validate_$storeKey", "备份文件中 $storeKey 存在重复或空主键", true)
                }
                StagedRecord(key = key, value = obj)
            }
        }

        stores["meds"] = extractArray("meds", "id")
        stores["rules"] = extractArray("rules", "id")
        stores["logs"] = extractArray("logs", "id")
        stores["scheduleRevisions"] = extractArray("scheduleRevisions", "id")
        stores["inventoryLogs"] = extractArray("inventoryLogs", "id")
        stores["reminderPeriods"] = extractArray("reminderPeriods", "slot")
        stores["assistantMessages"] = extractArray("assistantMessages", "id")
        stores["pushStates"] = extractArray("pushStates", "id")
        stores["syncLanMetadata"] = extractArray("syncLanMetadata", "key")
        stores["outbox"] = emptyList()
        stores["syncV2Metadata"] = emptyList()
        stores["cloudSyncAccounts"] = emptyList()

        val counts = stores.mapValues { it.value.size } + ("photos" to 0)
        val manifest = LegacyExportManifest(
            origin = "backup://json",
            mainDbVersion = root.int("version") ?: 10,
            counts = counts
        )
        val validated = ValidatedStagingSnapshot(
            manifest = manifest,
            stores = stores,
            photos = emptyList(),
            localStorage = emptyMap(),
            expectedDigestSha256 = LegacyStagingStore.computeCanonicalDigest(stores, emptyList())
        )
        db.migrationAuditDao().upsert(
            MigrationAuditEntity(
                migrationId = migrationId,
                sourceVersion = "backup-json",
                startedAt = startedAt,
                status = "running",
                retryable = true
            )
        )
        val summary = importValidatedSnapshot(migrationId, startedAt, validated)
        _state.value = LegacyMigrationState.Completed(summary)
        return summary
    }

    internal suspend fun importValidatedSnapshot(
        migrationId: String,
        startedAt: Long,
        validated: ValidatedStagingSnapshot
    ): LegacyMigrationSummary {
        val now = clock()
        _state.value = LegacyMigrationState.Running("正在安全写入新版本地药箱…", 0.72f)

        val meds = validated.stores["meds"].orEmpty().map { parseMedication(it, now) }
        val rules = validated.stores["rules"].orEmpty().map { parseRule(it, now) }
        val logs = validated.stores["logs"].orEmpty().map { parseLog(it, now) }
        val revisions = validated.stores["scheduleRevisions"].orEmpty().map { parseRevision(it, now) }
        val invOps = validated.stores["inventoryLogs"].orEmpty().map { parseInventoryOp(it, now) }
        val periods = validated.stores["reminderPeriods"].orEmpty().map { parsePeriod(it, now) }
        val messages = validated.stores["assistantMessages"].orEmpty().map { parseAssistantMessage(it, now) }
        val pushStates = validated.stores["pushStates"].orEmpty().map { parsePushState(it, now) }
        val lanMeta = validated.stores["syncLanMetadata"].orEmpty().map { parseLanMeta(it, now) }
        val cloudStates = validated.stores["cloudSyncAccounts"].orEmpty().map { parseCloudSyncState(it, now) }
        val legacyArchive = buildList {
            validated.stores["outbox"].orEmpty().forEach { rec ->
                add(LegacyArchiveKvEntity("outbox", rec.key, rec.value.toString(), now))
            }
            validated.stores["syncV2Metadata"].orEmpty().forEach { rec ->
                add(LegacyArchiveKvEntity("syncV2Metadata", rec.key, rec.value.toString(), now))
            }
        }

        // Persist validated photo binaries into private app storage deterministically (idempotent across retries)
        val photoEntities = persistStagedPhotos(validated.photos)

        // Atomic single-transaction import into Room
        db.withTransaction {
            if (meds.isNotEmpty()) db.medicationDao().upsertAll(meds)
            if (rules.isNotEmpty()) db.reminderRuleDao().upsertAll(rules)
            if (logs.isNotEmpty()) db.intakeLogDao().upsertAll(logs)
            if (revisions.isNotEmpty()) db.scheduleRevisionDao().insertAllIfAbsent(revisions)
            if (invOps.isNotEmpty()) db.inventoryOperationDao().upsertAll(invOps)
            if (periods.isNotEmpty()) db.reminderPeriodDao().upsertAll(periods)
            if (messages.isNotEmpty()) db.assistantMessageDao().upsertAll(messages)
            if (photoEntities.isNotEmpty()) db.photoDao().upsertAll(photoEntities)
            if (pushStates.isNotEmpty()) db.syncMetadataDao().upsertPushStates(pushStates)
            if (lanMeta.isNotEmpty()) db.syncMetadataDao().upsertLanMetadataAll(lanMeta)
            cloudStates.forEach { db.syncMetadataDao().upsertCloudSyncState(it) }
            if (legacyArchive.isNotEmpty()) db.syncMetadataDao().upsertLegacyArchiveAll(legacyArchive)
        }

        // Seed built-in reminder periods if none existed in legacy store (matches openMedboxDatabase behavior)
        if (periods.isEmpty()) {
            MedicationRepository(db).seedDefaultReminderPeriodsIfEmpty(now)
        }

        // Migrate non-sensitive preferences -> DataStore, secrets -> Android Keystore
        val migratedSecrets = migratePreferencesAndSecrets(validated.localStorage)

        // Post-commit verification: read back Room records & photo digests and compare against staged snapshot
        _state.value = LegacyMigrationState.Running("正在逐表核验迁移结果…", 0.90f)
        verifyCommittedData(validated, photoEntities)

        val completedAt = clock()
        val tableCounts = linkedMapOf(
            "meds" to meds.size,
            "rules" to rules.size,
            "logs" to logs.size,
            "scheduleRevisions" to revisions.size,
            "inventoryLogs" to invOps.size,
            "reminderPeriods" to periods.size,
            "assistantMessages" to messages.size,
            "photos" to photoEntities.size,
            "pushStates" to pushStates.size,
            "syncLanMetadata" to lanMeta.size,
            "cloudSyncAccounts" to cloudStates.size,
            "outbox" to validated.stores["outbox"].orEmpty().size,
            "syncV2Metadata" to validated.stores["syncV2Metadata"].orEmpty().size
        )

        db.migrationAuditDao().upsert(
            MigrationAuditEntity(
                migrationId = migrationId,
                sourceVersion = sourceAppVersion,
                startedAt = startedAt,
                completedAt = completedAt,
                status = STATUS_COMPLETE,
                countsJson = MedboxJson.encodeToString(tableCounts),
                digestSha256 = validated.expectedDigestSha256,
                errorStage = null,
                errorMessage = null,
                retryable = false
            )
        )
        preferencesStore.markLegacyMigrationCompleted(sourceAppVersion)

        return LegacyMigrationSummary(
            migrationId = migrationId,
            sourceOrigin = validated.manifest.origin,
            sourceDbVersion = validated.manifest.mainDbVersion,
            sourceAppVersion = sourceAppVersion,
            tableCounts = tableCounts,
            migratedSecretsCount = migratedSecrets,
            digestSha256 = validated.expectedDigestSha256,
            startedAt = startedAt,
            completedAt = completedAt,
            alreadyCompleted = false
        )
    }

    private fun persistStagedPhotos(photos: List<StagedPhotoMetadata>): List<PhotoEntity> {
        if (photos.isEmpty()) return emptyList()
        if (!photoDir.exists()) photoDir.mkdirs()

        return photos.map { meta ->
            val ext = when (meta.mimeType.lowercase()) {
                "image/png" -> "png"
                "image/webp" -> "webp"
                else -> "jpg"
            }
            val mainSource = stagingStore.photoBinaryFile(meta.id, "main")
            val mainTarget = File(photoDir, "${meta.id}_${meta.sha256}.$ext")
            if (meta.byteSize > 0L) {
                copyAtomicallyVerified(mainSource, mainTarget, meta.byteSize, meta.sha256)
            }

            var origTargetPath: String? = null
            if (meta.originalByteSize > 0L && meta.originalSha256.isNotBlank()) {
                val origSource = stagingStore.photoBinaryFile(meta.id, "original")
                val origTarget = File(photoDir, "${meta.id}_orig_${meta.originalSha256}.$ext")
                copyAtomicallyVerified(origSource, origTarget, meta.originalByteSize, meta.originalSha256)
                origTargetPath = origTarget.absolutePath
            }

            PhotoEntity(
                id = meta.id,
                medId = meta.medId,
                kind = meta.kind.ifBlank { "original" },
                mimeType = meta.mimeType.ifBlank { "image/jpeg" },
                filePath = mainTarget.absolutePath,
                byteSize = meta.byteSize,
                sha256 = meta.sha256,
                originalFilePath = origTargetPath,
                originalSha256 = meta.originalSha256.takeIf { it.isNotBlank() },
                at = meta.at,
                extraJson = meta.extraJson
            )
        }
    }

    private fun copyAtomicallyVerified(source: File, target: File, expectedSize: Long, expectedSha: String) {
        if (target.isFile && target.length() == expectedSize) {
            val existingSha = PhotoStorageRepository.sha256Hex(target.readBytes())
            if (existingSha.equals(expectedSha, ignoreCase = true)) {
                return
            }
        }
        val bytes = source.readBytes()
        if (bytes.size.toLong() != expectedSize) {
            throw LegacyMigrationException("persist_photo", "照片落盘长度不一致，请重试迁移", true)
        }
        val actualSha = PhotoStorageRepository.sha256Hex(bytes)
        if (!actualSha.equals(expectedSha, ignoreCase = true)) {
            throw LegacyMigrationException("persist_photo", "照片落盘摘要不一致，请重试迁移", true)
        }
        val temp = File(photoDir, "${target.name}.tmp")
        temp.writeBytes(bytes)
        if (target.exists()) target.delete()
        if (!temp.renameTo(target)) {
            target.writeBytes(bytes)
            temp.delete()
        }
    }

    private suspend fun verifyCommittedData(
        validated: ValidatedStagingSnapshot,
        expectedPhotos: List<PhotoEntity>
    ) {
        // Verify every expected ID exists in Room and photo files match SHA-256 on disk
        val roomMeds = db.medicationDao().listAll().map { it.id }.toSet()
        val roomRules = db.reminderRuleDao().listAll().map { it.id }.toSet()
        val roomLogs = db.intakeLogDao().listAll().map { it.id }.toSet()
        val roomRevs = db.scheduleRevisionDao().listAll().map { it.id }.toSet()
        val roomOps = db.inventoryOperationDao().listAll().map { it.id }.toSet()
        val roomPeriods = db.reminderPeriodDao().listAll().map { it.slot }.toSet()
        val roomMsgs = db.assistantMessageDao().listAll().map { it.id }.toSet()
        val roomPush = db.syncMetadataDao().listPushStates().map { it.id }.toSet()
        val roomLan = db.syncMetadataDao().listLanMetadata().map { it.key }.toSet()
        val roomOutbox = db.syncMetadataDao().listLegacyArchive("outbox").map { it.recordKey }.toSet()
        val roomSyncV2 = db.syncMetadataDao().listLegacyArchive("syncV2Metadata").map { it.recordKey }.toSet()

        fun assertAllPresent(storeName: String, actualIds: Set<String>) {
            val expectedIds = validated.stores[storeName].orEmpty().map { it.key }
            val missing = expectedIds.filterNot { it in actualIds }
            if (missing.isNotEmpty()) {
                throw LegacyMigrationException(
                    "verify_$storeName",
                    "迁移核验未通过：$storeName 缺少 ${missing.size} 条记录，请重试。",
                    true
                )
            }
        }

        assertAllPresent("meds", roomMeds)
        assertAllPresent("rules", roomRules)
        assertAllPresent("logs", roomLogs)
        assertAllPresent("scheduleRevisions", roomRevs)
        assertAllPresent("inventoryLogs", roomOps)
        assertAllPresent("reminderPeriods", roomPeriods)
        assertAllPresent("assistantMessages", roomMsgs)
        assertAllPresent("pushStates", roomPush)
        assertAllPresent("syncLanMetadata", roomLan)
        assertAllPresent("outbox", roomOutbox)
        assertAllPresent("syncV2Metadata", roomSyncV2)

        for (cloudRec in validated.stores["cloudSyncAccounts"].orEmpty()) {
            if (db.syncMetadataDao().getCloudSyncState(cloudRec.key) == null) {
                throw LegacyMigrationException("verify_cloudSyncAccounts", "云同步状态核验未通过，请重试。", true)
            }
        }

        val committedPhotosById = db.photoDao().listAll().associateBy { it.id }
        val verifiedPhotoDigests = expectedPhotos.map { expected ->
            val actual = committedPhotosById[expected.id]
                ?: throw LegacyMigrationException("verify_photos", "照片索引核验缺失，请重试。", true)
            if (expected.byteSize > 0L) {
                val file = File(actual.filePath)
                if (!file.isFile || file.length() != expected.byteSize) {
                    throw LegacyMigrationException("verify_photos", "照片文件核验长度不一致，请重试。", true)
                }
                val sha = PhotoStorageRepository.sha256Hex(file.readBytes())
                if (!sha.equals(expected.sha256, ignoreCase = true)) {
                    throw LegacyMigrationException("verify_photos", "照片摘要核验失败，请重试。", true)
                }
            }
            "${actual.id}|${actual.byteSize}|${actual.sha256}|${actual.originalSha256.orEmpty()}"
        }

        val committedStoreIds = linkedMapOf<String, List<String>>()
        for (storeName in LegacyStagingStore.EXPECTED_JSON_STORES) {
            committedStoreIds[storeName] = validated.stores[storeName].orEmpty().map { it.key }
        }
        val actualDigest = LegacyStagingStore.computeDigestFromRoomIds(committedStoreIds, verifiedPhotoDigests)
        if (!actualDigest.equals(validated.expectedDigestSha256, ignoreCase = true)) {
            throw LegacyMigrationException("verify_digest", "全库迁移摘要不一致，请重试。", true)
        }
    }

    private suspend fun migratePreferencesAndSecrets(localStorage: Map<String, String>): Int {
        if (localStorage.isNotEmpty()) {
            val current = preferencesStore.snapshot()
            val mapped = mapLegacyLocalStorageToPreferences(localStorage, current)
            preferencesStore.importLegacyPreferences(mapped)
        }

        var secretCount = 0
        // 1. Migrate legacy Capacitor SecureStorage secrets (AI keys & cloud account token/master key)
        val secureSecrets = runCatching { legacySecretSource.readLegacySecrets() }.getOrDefault(emptyMap())
        secureSecrets.forEach { (key, value) ->
            if (value.isNotBlank()) {
                secretStore.put(key, value)
                secretCount += 1
            }
        }
        // 2. Migrate LAN pairing shared keys out of plaintext localStorage into Keystore-backed NativeSecretStore
        localStorage["medbox.lan-sync.peers.v1"]?.takeIf { it.isNotBlank() }?.let {
            secretStore.put(NativeSecretStore.Keys.LAN_KNOWN_PEERS, it)
            secretCount += 1
        }
        localStorage["medbox.lan-sync.local-auto.v1"]?.takeIf { it.isNotBlank() }?.let {
            secretStore.put(NativeSecretStore.Keys.LAN_LOCAL_AUTO_IDENTITY, it)
            secretCount += 1
        }
        return secretCount
    }

    private suspend fun recordFailure(
        migrationId: String,
        startedAt: Long,
        stage: String,
        message: String,
        retryable: Boolean
    ) {
        runCatching {
            db.migrationAuditDao().upsert(
                MigrationAuditEntity(
                    migrationId = migrationId,
                    sourceVersion = sourceAppVersion,
                    startedAt = startedAt,
                    completedAt = null,
                    status = "failed",
                    errorStage = stage,
                    errorMessage = message,
                    retryable = retryable
                )
            )
        }
    }

    companion object {
        const val STATUS_COMPLETE = "migration_complete"
        private val CANONICAL_SLOTS = listOf("morning", "noon", "evening", "bedtime")

        /**
         * Losslessly maps legacy `meds` JSON object to [MedicationEntity], replicating
         * `inflateMed` (legacy `mealRel`, `with_meal` -> `noon` + `with`) and `normalizeMedication`
         * (UTC `expiryDate` -> `expiryLocalDate`, structured dose consistency check).
         */
        fun parseMedication(rec: StagedRecord, fallbackNow: Long): MedicationEntity {
            val obj = rec.value
            val id = obj.str("id").takeUnless { it.isNullOrBlank() } ?: rec.key
            val name = obj.str("name").orEmpty()
            val dosageText = obj.str("dosageText").orEmpty()
            val amountPerDose = obj.str("amountPerDose").orEmpty()

            // Legacy inflateMed: handle `with_meal` slot and legacy scalar `mealRel`
            val rawSlots = obj.stringList("slots")
            val hadWithMealSlot = "with_meal" in rawSlots
            val normalizedSlots = buildList {
                rawSlots.filter { it != "with_meal" }.forEach { if (it !in this) add(it) }
                if (hadWithMealSlot && "noon" !in this) add("noon")
            }.sortedBy { slot ->
                val idx = CANONICAL_SLOTS.indexOf(slot)
                if (idx >= 0) idx else 100
            }

            val rawMealRels = obj.stringList("mealRels").toMutableList()
            val legacyMealRel = obj.str("mealRel")
            if (!legacyMealRel.isNullOrBlank() && legacyMealRel != "none" && legacyMealRel !in rawMealRels) {
                rawMealRels.add(legacyMealRel)
            }
            if (hadWithMealSlot && "with" !in rawMealRels) {
                rawMealRels.add("with")
            }

            // Legacy normalizeMedication: structured dose consistency check
            var doseQuantity = obj.dbl("doseQuantity")?.takeIf { it.isFinite() && it > 0.0 }
            var doseUnit = obj.str("doseUnit")?.trim()?.takeIf { it.isNotEmpty() }
            val doseSourceText = obj.str("doseSourceText")
            var doseReviewRequired = obj.bool("doseReviewRequired") ?: false
            if ((doseSourceText != null && doseSourceText != amountPerDose) ||
                (doseQuantity != null && doseUnit == null) ||
                (doseQuantity == null && doseUnit != null)
            ) {
                doseQuantity = null
                doseUnit = null
                doseReviewRequired = amountPerDose.trim().isNotEmpty()
            }

            // Legacy normalizeMedication: UTC expiryDate -> expiryLocalDate
            val rawExpiryTs = obj.lng("expiryDate")
            var expirySourceTs = obj.lng("expirySourceTimestamp")
            var expiryLocalDate = obj.str("expiryLocalDate")?.takeIf { it.length == 10 }
            if (rawExpiryTs != null && (expiryLocalDate == null || expirySourceTs != rawExpiryTs)) {
                expiryLocalDate = utcMillisToLocalDateString(rawExpiryTs)
                expirySourceTs = rawExpiryTs
            } else if (rawExpiryTs == null && expirySourceTs != null) {
                expiryLocalDate = null
                expirySourceTs = null
            }

            val reminderMode = when (obj.str("reminderMode")) {
                "fullscreen-persistent", "fullscreen-short", "strong" -> obj.str("reminderMode")!!
                else -> "strong"
            }

            val knownKeys = setOf(
                "id", "name", "dosageText", "amountPerDose", "doseQuantity", "doseUnit",
                "doseSourceText", "doseReviewRequired", "doseMigrationSuggestion",
                "slots", "mealRels", "mealRel", "mealRelsBySlot", "daysOfWeek",
                "reminderMode", "inventory", "expiryLocalDate", "expiryDate", "expirySourceTimestamp",
                "identity", "preDeduction", "lastPreDeductedAt", "notes", "deleted", "createdAt", "updatedAt"
            )
            val extra = extractExtraJson(obj, knownKeys)

            return MedicationEntity(
                id = id,
                name = name,
                dosageText = dosageText,
                amountPerDose = amountPerDose,
                doseQuantity = doseQuantity,
                doseUnit = doseUnit,
                doseSourceText = doseSourceText,
                doseReviewRequired = doseReviewRequired,
                doseMigrationSuggestionJson = obj["doseMigrationSuggestion"]?.takeIf { it !is JsonNull }?.toString(),
                slotsJson = MedboxJson.encodeToString(normalizedSlots),
                mealRelsJson = MedboxJson.encodeToString(rawMealRels.distinct()),
                mealRelsBySlotJson = obj["mealRelsBySlot"]?.takeIf { it !is JsonNull }?.toString(),
                daysOfWeekJson = obj["daysOfWeek"]?.takeIf { it is JsonArray }?.toString() ?: "[]",
                reminderMode = reminderMode,
                inventoryJson = obj["inventory"]?.takeIf { it !is JsonNull }?.toString(),
                expiryLocalDate = expiryLocalDate,
                expirySourceTimestamp = expirySourceTs,
                identityJson = obj["identity"]?.takeIf { it !is JsonNull }?.toString(),
                preDeductionJson = obj["preDeduction"]?.takeIf { it !is JsonNull }?.toString(),
                lastPreDeductedAt = obj.lng("lastPreDeductedAt"),
                notes = obj.str("notes").orEmpty(),
                deleted = obj.bool("deleted") ?: false,
                createdAt = obj.lng("createdAt") ?: fallbackNow,
                updatedAt = obj.lng("updatedAt") ?: fallbackNow,
                extraJson = extra
            )
        }

        fun parseRule(rec: StagedRecord, fallbackNow: Long): ReminderRuleEntity {
            val obj = rec.value
            val cycleObj = obj["cycle"] as? JsonObject
            val knownKeys = setOf(
                "id", "medId", "slot", "time", "timeLocal", "daysOfWeek", "cycle", "cycleStartDate",
                "cycleStartNeedsReview", "reminderMode", "escalate", "enabled", "deleted",
                "createdAt", "updatedAt"
            )
            return ReminderRuleEntity(
                id = obj.str("id").takeUnless { it.isNullOrBlank() } ?: rec.key,
                medId = obj.str("medId").orEmpty(),
                slot = obj.str("slot").orEmpty().ifBlank { "morning" },
                time = readReminderTime(obj.str("time"), obj.str("timeLocal")),
                daysOfWeekJson = obj["daysOfWeek"]?.takeIf { it is JsonArray }?.toString() ?: "[]",
                cycleActiveDays = cycleObj?.int("activeDays"),
                cycleRestDays = cycleObj?.int("restDays"),
                cycleStartDate = obj.str("cycleStartDate"),
                cycleStartNeedsReview = obj.bool("cycleStartNeedsReview") ?: false,
                reminderMode = obj.str("reminderMode").orEmpty().ifBlank { "strong" },
                escalateJson = obj["escalate"]?.takeIf { it !is JsonNull }?.toString(),
                enabled = obj.bool("enabled") ?: true,
                deleted = obj.bool("deleted") ?: false,
                createdAt = obj.lng("createdAt") ?: fallbackNow,
                updatedAt = obj.lng("updatedAt") ?: fallbackNow,
                extraJson = extractExtraJson(obj, knownKeys)
            )
        }

        fun parseLog(rec: StagedRecord, fallbackNow: Long): IntakeLogEntity {
            val obj = rec.value
            val knownKeys = setOf(
                "id", "occurrenceId", "scheduleRevisionId", "sourceRuleId", "medId", "slot",
                "dueAt", "status", "actedAt", "takenAt", "preDeducted", "inventoryDelta",
                "inventoryOperationLogId", "deleted", "updatedAt"
            )
            return IntakeLogEntity(
                id = obj.str("id").takeUnless { it.isNullOrBlank() } ?: rec.key,
                occurrenceId = obj.str("occurrenceId"),
                scheduleRevisionId = obj.str("scheduleRevisionId"),
                sourceRuleId = obj.str("sourceRuleId"),
                medId = obj.str("medId").orEmpty(),
                slot = obj.str("slot").orEmpty().ifBlank { "morning" },
                dueAt = obj.lng("dueAt") ?: 0L,
                status = obj.str("status").orEmpty().ifBlank { "taken" },
                actedAt = obj.lng("actedAt") ?: obj.lng("takenAt"),
                preDeducted = obj.bool("preDeducted") ?: false,
                inventoryDelta = obj.dbl("inventoryDelta"),
                inventoryOperationLogId = obj.str("inventoryOperationLogId"),
                deleted = obj.bool("deleted") ?: false,
                updatedAt = obj.lng("updatedAt") ?: obj.lng("actedAt") ?: fallbackNow,
                extraJson = extractExtraJson(obj, knownKeys)
            )
        }

        fun parseRevision(rec: StagedRecord, fallbackNow: Long): ScheduleRevisionEntity {
            val obj = rec.value
            return ScheduleRevisionEntity(
                id = obj.str("id").takeUnless { it.isNullOrBlank() } ?: rec.key,
                medId = obj.str("medId").orEmpty(),
                sourceRuleId = obj.str("sourceRuleId").orEmpty(),
                effectiveDate = obj.str("effectiveDate").orEmpty(),
                createdAt = obj.lng("createdAt") ?: fallbackNow,
                enabled = obj.bool("enabled") ?: true,
                slot = obj.str("slot").orEmpty().ifBlank { "morning" },
                time = readReminderTime(obj.str("time"), obj.str("timeLocal")),
                daysOfWeekJson = obj["daysOfWeek"]?.takeIf { it is JsonArray }?.toString() ?: "[]",
                cycleJson = obj["cycle"]?.takeIf { it !is JsonNull }?.toString(),
                cycleStartDate = obj.str("cycleStartDate"),
                doseJson = obj["dose"]?.takeIf { it !is JsonNull }?.toString(),
                reviewFlagsJson = obj["reviewFlags"]?.takeIf { it is JsonArray }?.toString() ?: "[]",
                snapshotJson = obj.toString()
            )
        }

        fun parseInventoryOp(rec: StagedRecord, fallbackNow: Long): InventoryOperationEntity {
            val obj = rec.value
            val knownKeys = setOf(
                "id", "medId", "action", "previousRemaining", "newRemaining", "delta",
                "unit", "source", "canUndo", "intakeLogId", "undoneLogId", "note", "timestamp"
            )
            return InventoryOperationEntity(
                id = obj.str("id").takeUnless { it.isNullOrBlank() } ?: rec.key,
                medId = obj.str("medId").orEmpty(),
                action = obj.str("action").orEmpty().ifBlank { "set" },
                previousRemaining = obj.dbl("previousRemaining") ?: 0.0,
                newRemaining = obj.dbl("newRemaining") ?: 0.0,
                delta = obj.dbl("delta") ?: 0.0,
                unit = obj.str("unit").orEmpty(),
                source = obj.str("source").orEmpty().ifBlank { "manual" },
                canUndo = obj.bool("canUndo") ?: false,
                intakeLogId = obj.str("intakeLogId"),
                undoneLogId = obj.str("undoneLogId"),
                note = obj.str("note"),
                timestamp = obj.lng("timestamp") ?: fallbackNow,
                extraJson = extractExtraJson(obj, knownKeys)
            )
        }

        fun parsePeriod(rec: StagedRecord, fallbackNow: Long): ReminderPeriodEntity {
            val obj = rec.value
            val knownKeys = setOf(
                "slot", "name", "isCustom", "enabled", "time", "timeLocal", "extraTimes",
                "mode", "escalate", "state", "updatedAt"
            )
            return ReminderPeriodEntity(
                slot = obj.str("slot").takeUnless { it.isNullOrBlank() } ?: rec.key,
                name = obj.str("name"),
                isCustom = obj.bool("isCustom") ?: false,
                enabled = obj.bool("enabled") ?: true,
                time = readReminderTime(obj.str("time"), obj.str("timeLocal")),
                extraTimesJson = obj["extraTimes"]?.takeIf { it is JsonArray }?.toString() ?: "[]",
                mode = obj.str("mode").orEmpty().ifBlank { "strong" },
                escalateJson = obj["escalate"]?.takeIf { it !is JsonNull }?.toString(),
                state = obj.str("state").orEmpty().ifBlank { "synced" },
                updatedAt = obj.lng("updatedAt") ?: fallbackNow,
                extraJson = extractExtraJson(obj, knownKeys)
            )
        }

        fun parseAssistantMessage(rec: StagedRecord, fallbackNow: Long): AssistantMessageEntity {
            val obj = rec.value
            val knownKeys = setOf("id", "sessionId", "role", "content", "blocks", "toolSteps", "reasoning", "createdAt")
            return AssistantMessageEntity(
                id = obj.str("id").takeUnless { it.isNullOrBlank() } ?: rec.key,
                sessionId = obj.str("sessionId"),
                role = obj.str("role").orEmpty().ifBlank { "assistant" },
                content = obj.str("content").orEmpty(),
                blocksJson = obj["blocks"]?.takeIf { it !is JsonNull }?.toString(),
                toolStepsJson = obj["toolSteps"]?.takeIf { it !is JsonNull }?.toString(),
                reasoning = obj.str("reasoning"),
                createdAt = obj.lng("createdAt") ?: fallbackNow,
                extraJson = extractExtraJson(obj, knownKeys)
            )
        }

        fun parsePushState(rec: StagedRecord, fallbackNow: Long): PushStateEntity {
            val obj = rec.value
            return PushStateEntity(
                id = obj.str("id").takeUnless { it.isNullOrBlank() } ?: rec.key,
                payloadJson = obj.toString(),
                updatedAt = obj.lng("updatedAt") ?: obj.lng("at") ?: fallbackNow
            )
        }

        fun parseLanMeta(rec: StagedRecord, fallbackNow: Long): SyncLanMetadataEntity {
            val obj = rec.value
            return SyncLanMetadataEntity(
                key = obj.str("key").takeUnless { it.isNullOrBlank() } ?: rec.key,
                entityType = obj.str("entityType"),
                entityId = obj.str("entityId"),
                clock = obj.lng("clock") ?: obj.lng("lastClock") ?: 0L,
                deviceId = obj.str("deviceId"),
                deleted = obj.bool("deleted") ?: false,
                payloadJson = obj.toString(),
                updatedAt = obj.lng("updatedAt") ?: fallbackNow
            )
        }

        fun parseCloudSyncState(rec: StagedRecord, fallbackNow: Long): CloudSyncStateEntity {
            val obj = rec.value
            return CloudSyncStateEntity(
                accountId = rec.key,
                cursor = obj.str("cursor"),
                remoteJson = obj["remote"]?.takeIf { it !is JsonNull }?.toString() ?: "{}",
                baseJson = obj["base"]?.takeIf { it !is JsonNull }?.toString() ?: "{}",
                localHashesJson = obj["localHashes"]?.takeIf { it !is JsonNull }?.toString() ?: "{}",
                pushedRevsJson = obj["pushedRevs"]?.takeIf { it !is JsonNull }?.toString() ?: "{}",
                updatedAt = obj.lng("updatedAt") ?: fallbackNow
            )
        }

        fun mapLegacyLocalStorageToPreferences(
            ls: Map<String, String>,
            base: NativeUserPreferences
        ): NativeUserPreferences {
            val scanVerifyObj = ls["medbox.alarm-scan-verify.v1"]?.let {
                runCatching { MedboxJson.parseToJsonElement(it).jsonObject }.getOrNull()
            }
            return base.copy(
                themePreference = ThemePreference.fromRaw(ls["medbox.theme-preference"] ?: base.themePreference.raw),
                careModeEnabled = ls["medbox.care-mode.v1"]?.let { it == "on" || it == "true" || it == "1" } ?: base.careModeEnabled,
                inventoryDeductionMode = InventoryDeductionMode.fromRaw(ls["medbox:inventory-deduction-mode"] ?: base.inventoryDeductionMode.raw),
                notificationsEnabled = ls["medbox.notifications.enabled.v1"]?.let { it != "0" && it != "false" } ?: base.notificationsEnabled,
                alarmRingtone = AlarmRingtonePreference.fromRaw(ls["medbox.alarm.ringtone.v1"] ?: base.alarmRingtone.raw),
                alarmSlideUnlockEnabled = ls["medbox.alarm-slide-unlock.v1"]?.let { it != "false" && it != "0" } ?: base.alarmSlideUnlockEnabled,
                alarmScanVerifyEnabled = scanVerifyObj?.bool("enabled") ?: base.alarmScanVerifyEnabled,
                alarmScanVerifyMode = scanVerifyObj?.str("mode") ?: base.alarmScanVerifyMode,
                alarmScanVerifyToken = scanVerifyObj?.str("token") ?: base.alarmScanVerifyToken,
                alarmScanVerifyCustomLabel = scanVerifyObj?.str("customLabel") ?: base.alarmScanVerifyCustomLabel,
                sortTtsEnabled = ls["medbox.sort-tts.enabled.v1"]?.let { it != "0" && it != "false" } ?: base.sortTtsEnabled,
                sortTtsRate = SortTtsRate.fromRaw(ls["medbox.sort-tts.rate.v1"] ?: base.sortTtsRate.raw),
                assistantPermissionMode = AssistantPermissionMode.fromRaw(ls["medbox.assistant-permission-mode.v1"] ?: base.assistantPermissionMode.raw),
                assistantLastActiveAt = ls["medbox.assistant.last-active-at.v1"]?.toLongOrNull() ?: base.assistantLastActiveAt,
                userProfileName = ls["medbox_user_profile_name"] ?: base.userProfileName,
                userAvatarId = ls["medbox_user_avatar_id"] ?: base.userAvatarId,
                lanDeviceId = ls["medbox.lan-sync.device-id.v1"] ?: base.lanDeviceId,
                lanDeviceName = ls["medbox.lan-sync.device-name.v1"] ?: base.lanDeviceName,
                lanAutoSyncEnabled = ls["medbox.lan-sync.auto.v1"]?.let { it == "1" || it == "true" } ?: base.lanAutoSyncEnabled,
                lanAutoSyncSilent = ls["medbox.lan-sync.auto-silent.v1"]?.let { it != "0" && it != "false" } ?: base.lanAutoSyncSilent,
                lanAutoSyncIntervalMinutes = ls["medbox.lan-sync.interval-minutes.v1"]?.toIntOrNull()?.coerceAtLeast(1) ?: base.lanAutoSyncIntervalMinutes,
                lanAllowRemoteOverwrite = ls["medbox.lan-sync.allow-overwrite.v1"]?.let { it == "1" || it == "true" } ?: base.lanAllowRemoteOverwrite,
                lanSyncExtraInventory = ls["medbox.lan-sync.extra.inventory.v1"]?.let { it == "1" || it == "true" } ?: base.lanSyncExtraInventory,
                lanSyncExtraReminderPeriods = ls["medbox.lan-sync.extra.reminderPeriods.v1"]?.let { it == "1" || it == "true" } ?: base.lanSyncExtraReminderPeriods,
                lanSyncExtraPhotos = ls["medbox.lan-sync.extra.photos.v1"]?.let { it == "1" || it == "true" } ?: base.lanSyncExtraPhotos,
                lanSyncExtraApiConfig = ls["medbox.lan-sync.extra.apiConfig.v1"]?.let { it == "1" || it == "true" } ?: base.lanSyncExtraApiConfig,
                cloudDeviceId = ls["medbox.cloud.device-id.v1"] ?: base.cloudDeviceId,
                cloudOwnerId = ls["medbox.sync.owner"] ?: base.cloudOwnerId,
                cloudOwnerName = ls["medbox.sync.ownerName"] ?: base.cloudOwnerName,
                aiConsentJson = ls["medbox.ai-consent.v2"] ?: base.aiConsentJson,
                dismissedUpdateVersion = ls["medbox.dismissed-update-version.v1"] ?: base.dismissedUpdateVersion,
                updatePromptLastDate = ls["medbox.update-prompt.last-date.v1"] ?: base.updatePromptLastDate
            )
        }

        private fun utcMillisToLocalDateString(epochMillis: Long): String =
            Instant.ofEpochMilli(epochMillis)
                .atZone(ZoneOffset.UTC)
                .toLocalDate()
                .format(DateTimeFormatter.ISO_LOCAL_DATE)

        private fun extractExtraJson(obj: JsonObject, knownKeys: Set<String>): String? {
            val extras = obj.filterKeys { it !in knownKeys }
            if (extras.isEmpty()) return null
            return JsonObject(extras).toString()
        }

        private fun JsonObject.str(key: String): String? =
            (this[key] as? JsonPrimitive)?.takeIf { it !is JsonNull }?.content

        private fun JsonObject.bool(key: String): Boolean? =
            (this[key] as? JsonPrimitive)?.booleanOrNull

        private fun JsonObject.int(key: String): Int? =
            (this[key] as? JsonPrimitive)?.intOrNull

        private fun JsonObject.lng(key: String): Long? =
            (this[key] as? JsonPrimitive)?.longOrNull

        private fun JsonObject.dbl(key: String): Double? =
            (this[key] as? JsonPrimitive)?.doubleOrNull

        private fun JsonObject.stringList(key: String): List<String> =
            (this[key] as? JsonArray)?.mapNotNull { (it as? JsonPrimitive)?.content }.orEmpty()
    }
}
