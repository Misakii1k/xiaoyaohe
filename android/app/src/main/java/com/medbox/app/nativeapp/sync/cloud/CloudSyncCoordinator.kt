package com.medbox.app.nativeapp.sync.cloud

import android.content.Context
import androidx.room.withTransaction
import com.medbox.app.nativeapp.platform.reminders.AlarmScheduler
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import com.medbox.app.nativeapp.data.MedboxDatabase
import com.medbox.app.nativeapp.data.readReminderTime
import com.medbox.app.nativeapp.data.entity.CloudSyncStateEntity
import com.medbox.app.nativeapp.data.entity.IntakeLogEntity
import com.medbox.app.nativeapp.data.entity.InventoryOperationEntity
import com.medbox.app.nativeapp.data.entity.MedicationEntity
import com.medbox.app.nativeapp.data.entity.ReminderPeriodEntity
import com.medbox.app.nativeapp.data.entity.ReminderRuleEntity
import com.medbox.app.nativeapp.data.entity.ScheduleRevisionEntity
import com.medbox.app.nativeapp.data.preferences.NativePreferencesStore
import com.medbox.app.nativeapp.data.preferences.ThemePreference
import com.medbox.app.nativeapp.data.repository.MedboxJson
import com.medbox.app.nativeapp.data.repository.PhotoStorageRepository
import java.io.File
import java.util.Base64
import kotlinx.serialization.Serializable
import kotlinx.serialization.encodeToString
import org.json.JSONArray
import org.json.JSONObject

data class CloudSyncSummary(
    val pulledCount: Int,
    val mergedMedCount: Int,
    val mergedPeriodCount: Int,
    val pushedCount: Int,
    val cursor: Long
)

@Serializable
private data class SyncStateRevs(
    val revs: Map<String, Long> = emptyMap(),
    val pushedRevs: List<Long> = emptyList(),
    val photoBackfillComplete: Boolean = false
)

/**
 * Full bidirectional E2EE cloud sync orchestrator matching `src/cloud/syncEngine.ts` + `cloud/sync.ts`:
 * 1. Paginated `/sync/pull` with `skipRevs`
 * 2. E2EE decrypt (`CloudCrypto.openSyncRecord`, auto-gunzip, AAD verified)
 * 3. Wire-compatible Web/Native JSON decoding & `CloudThreeWayMerger` 3-way merge
 * 4. Atomic Room transaction commit (meds, rules, logs, inventoryLogs, scheduleRevisions, reminderPeriods)
 *    + profile/appearance preferences sync
 * 5. Optimistic concurrency `/sync/push` per changed record with automatic conflict retry (up to 3 rounds)
 */
class CloudSyncCoordinator(
    private val db: MedboxDatabase,
    private val preferencesStore: NativePreferencesStore,
    private val client: CloudSyncClient,
    private val photoStorageRepository: PhotoStorageRepository? = null,
    private val clock: () -> Long = { System.currentTimeMillis() },
    private val alarmScheduler: AlarmScheduler? = null,
    private val appContext: Context? = null
) {
    private val syncLock = Mutex()

    suspend fun synchronize(): CloudSyncSummary = withContext(Dispatchers.IO) {
        syncLock.withLock { syncLocked() }
    }

    private suspend fun syncLocked(): CloudSyncSummary {
        val session = client.getStoredSession() ?: throw CloudApiException(401, "请先登录云端账号")
        suspend fun checkOwner() {
            if (session.id.isBlank() || session.id != preferencesStore.snapshot().cloudOwnerId ||
                session != client.getStoredSession()) throw CloudApiException(401, "请重新登录原账号")
        }
        checkOwner()
        var totalPulled = 0
        var totalMergedMeds = 0
        var totalMergedPeriods = 0
        var totalPushed = 0
        var finalCursor = 0L

        for (round in 1..MAX_SYNC_ROUNDS) {
            val savedState = db.syncMetadataDao().getCloudSyncState(session.id)
            var cursor = savedState?.cursor?.toLongOrNull() ?: 0L
            val stateMeta = savedState?.pushedRevsJson?.let {
                runCatching { MedboxJson.decodeFromString<SyncStateRevs>(it) }.getOrNull()
            } ?: SyncStateRevs()
            val remoteRevs = stateMeta.revs.toMutableMap()
            val skipRevs = stateMeta.pushedRevs.toMutableList()
            val baseMap = parseStringMap(savedState?.baseJson)
            val localHashes = parseStringMap(savedState?.localHashesJson)

            // Backfill cloud photos once from cursor 0 if upgrading from a build without photo sync
            if (round == 1 && !stateMeta.photoBackfillComplete && photoStorageRepository != null &&
                cursor > 0L && db.photoDao().listAll().isEmpty()) {
                cursor = 0L
                skipRevs.clear()
            }

            // 1. Paginated pull
            val pulledItems = mutableListOf<CloudSyncPullEntry>()
            var hasMore = true
            while (hasMore) {
                val page = client.pull(cursor = cursor, skipRevs = skipRevs, expected = session)
                pulledItems.addAll(page.entries)
                check(!page.hasMore || page.cursor > cursor) { "同步进度异常" }
                if (page.cursor > cursor) cursor = page.cursor
                hasMore = page.hasMore
            }
            totalPulled += pulledItems.size
            finalCursor = cursor

            // 2. Decrypt remote entries
            val remoteMedsById = LinkedHashMap<String, CloudMedicineBundle>()
            val remotePeriodsBySlot = LinkedHashMap<String, ReminderPeriodEntity>()
            val remotePhotosById = LinkedHashMap<String, JSONObject>()
            var remoteProfileName: String? = null
            var remoteAppearance: Pair<ThemePreference?, Boolean?>? = null

            for (entry in pulledItems) {
                remoteRevs[entry.key] = entry.rev
                val plain = CloudCrypto.openSyncRecord(session.key, session.id, entry.key, entry.ciphertext)
                val payload = JSONObject(plain)
                val kind = payload.optString("kind")
                val doc = payload.optJSONObject("doc") ?: continue
                val value = doc.optJSONObject("value") ?: continue
                val docId = doc.optString("id")

                when (kind) {
                    "medicine" -> {
                        val bundle = decodeWebMedicineBundle(value)
                        val medKey = docId.ifBlank { bundle.meds.firstOrNull()?.id.orEmpty() }
                        if (medKey.isNotBlank()) {
                            remoteMedsById[medKey] = bundle
                        }
                    }
                    "periods" -> {
                        val period = decodeWebReminderPeriod(value)
                        if (period != null) {
                            remotePeriodsBySlot[period.slot] = period
                        }
                    }
                    "photos" -> {
                        val photoId = docId.ifBlank { value.optString("id") }
                        if (photoId.isNotBlank() && value.optString("medId").isNotBlank() && value.optString("blob").isNotBlank()) {
                            remotePhotosById[photoId] = value
                        }
                    }
                    "profile" -> {
                        val name = value.optString("name", "").trim()
                        if (name.isNotEmpty() && name != "null") {
                            remoteProfileName = name
                        }
                    }
                    "appearance" -> {
                        val themeStr = value.optString("theme", "").lowercase()
                        val theme = when (themeStr) {
                            "light" -> ThemePreference.Light
                            "dark" -> ThemePreference.Dark
                            "system" -> ThemePreference.System
                            else -> null
                        }
                        val care = if (value.has("care")) value.optBoolean("care") else null
                        remoteAppearance = theme to care
                    }
                }
            }

            // 3. Merge remote changes into Room atomically
            checkOwner()
            val appliedMeds = mutableSetOf<String>()
            val finished = mutableListOf<IntakeLogEntity>()
            val appliedPeriods = mutableSetOf<String>()
            if (remoteMedsById.isNotEmpty() || remotePeriodsBySlot.isNotEmpty()) {
                db.withTransaction {
                    val localMeds = db.medicationDao().listAll()
                    val localRules = db.reminderRuleDao().listAll()
                    val localLogs = db.intakeLogDao().listAll()
                    val localInvOps = db.inventoryOperationDao().listAll()
                    val localRevs = db.scheduleRevisionDao().listAll()

                    for ((medId, remoteBundle) in remoteMedsById) {
                        val recordId = CloudCrypto.computeCloudRecordId("medicine", medId)
                        val baseBundle = baseMap[recordId]?.let { raw ->
                            runCatching { decodeWebMedicineBundle(JSONObject(raw)) }.getOrNull()
                        }
                        val localBundle = CloudMedicineBundle(
                            meds = localMeds.filter { it.id == medId },
                            rules = localRules.filter { it.medId == medId },
                            logs = localLogs.filter { it.medId == medId },
                            inventoryLogs = localInvOps.filter { it.medId == medId },
                            scheduleRevisions = localRevs.filter { it.medId == medId }
                        )
                        if (hasPlanConflict(baseBundle, localBundle, remoteBundle)) {
                            throw CloudApiException(409, "两台设备修改了同一份计划，请核对")
                        }
                        val merged = CloudThreeWayMerger.mergeBundle(baseBundle, localBundle, remoteBundle)
                        merged.meds.forEach { db.medicationDao().upsert(it) }
                        merged.rules.forEach { db.reminderRuleDao().upsert(it) }
                        val prior = localBundle.logs.associateBy { it.id }
                        merged.logs.forEach {
                            if (prior[it.id] != it) {
                                db.intakeLogDao().upsert(it)
                                if (!it.deleted && it.status in setOf("taken", "skipped")) finished += it
                            }
                        }
                        // A losing duplicate check-in must not reappear in the next outgoing snapshot.
                        val kept = merged.inventoryLogs.mapTo(hashSetOf()) { it.id }
                        val replaced = merged.logs.mapNotNull { log ->
                            val original = prior[log.id] ?: return@mapNotNull null
                            original.inventoryOperationLogId?.takeIf {
                                log.inventoryOperationLogId != null && it != log.inventoryOperationLogId &&
                                    original.medId == log.medId && original.dueAt == log.dueAt &&
                                    original.status == "taken" && log.status == "taken"
                            }
                        }.toSet()
                        localBundle.inventoryLogs.filter { it.id in replaced && it.id !in kept && it.source == "intake" }
                            .forEach { op ->
                                db.openHelper.writableDatabase.execSQL(
                                    "DELETE FROM inventory_operations WHERE id = ? AND med_id = ? AND source = 'intake'",
                                    arrayOf(op.id, medId)
                                )
                            }
                        if (merged.inventoryLogs.isNotEmpty()) {
                            db.inventoryOperationDao().upsertAll(merged.inventoryLogs)
                        }
                        merged.scheduleRevisions.forEach { db.scheduleRevisionDao().insertIfAbsent(it) }
                        baseMap[recordId] = encodeWebMedicineBundle(remoteBundle).toString()
                        appliedMeds.add(medId)
                    }

                    val existingPeriods = db.reminderPeriodDao().listAll().associateBy { it.slot }
                    for ((slot, remotePeriod) in remotePeriodsBySlot) {
                        val localPeriod = existingPeriods[slot]
                        baseMap[CloudCrypto.computeCloudRecordId("periods", slot)] =
                            encodeWebReminderPeriod(remotePeriod).toString()
                        val winner = mergePeriod(localPeriod, remotePeriod)
                        if (winner != localPeriod) {
                            db.reminderPeriodDao().upsert(winner)
                            appliedPeriods.add(slot)
                        }
                    }
                }
                // Rebuild alarms immediately even if a subsequent photo upload fails.
                withContext(NonCancellable) {
                    try {
                        if (appContext != null && finished.isNotEmpty()) {
                            cancelCompletedNotifications(appContext, db, finished, clock())
                        }
                    } finally {
                        alarmScheduler?.reconcileFromDatabase(clock())
                    }
                }
            }
            totalMergedMeds += appliedMeds.size
            totalMergedPeriods += appliedPeriods.size

            // Persist synced medication photos (decoded from Web `<mime>,<base64>` wire format)
            val photoRepo = photoStorageRepository
            if (photoRepo != null && remotePhotosById.isNotEmpty()) {
                val existingPhotosByMed = db.photoDao().listAll().groupBy { it.medId }
                for ((photoId, photoVal) in remotePhotosById) {
                    val medId = photoVal.optString("medId").trim()
                    if (medId.isEmpty()) continue
                    val remoteAt = photoVal.optLong("at", clock())
                    val existing = existingPhotosByMed[medId]?.maxByOrNull { it.at }
                    val fileExists = existing != null && File(existing.filePath).isFile
                    if (existing != null && fileExists &&
                        (existing.at > remoteAt || existing.at == remoteAt && existing.id == photoId)) {
                        continue
                    }
                    val mainDecoded = decodeCloudPhotoBlob(photoVal.optString("blob")) ?: continue
                    val origDecoded = photoVal.optString("originalBlob").takeIf { it.isNotBlank() }?.let { decodeCloudPhotoBlob(it) }
                    val photoKind = photoVal.optString("kind").ifBlank { "original" }
                    checkOwner()
                    photoRepo.saveReplacementPhoto(
                        photoId = photoId,
                        medId = medId,
                        bytes = mainDecoded.second,
                        mimeType = mainDecoded.first,
                        kind = photoKind,
                        originalBytes = origDecoded?.second,
                        atMillis = remoteAt
                    )
                }
            }

            // Apply synced profile / appearance preferences if present
            if (!remoteProfileName.isNullOrBlank()) {
                val curPrefs = preferencesStore.snapshot()
                if (curPrefs.userProfileName.isBlank()) {
                    preferencesStore.setUserProfile(remoteProfileName, curPrefs.userAvatarId)
                }
            }
            remoteAppearance?.let { (theme, care) ->
                if (theme != null) preferencesStore.setThemePreference(theme)
                if (care != null) preferencesStore.setCareModeEnabled(care)
            }

            // 4. Collect local documents & push changed records
            val pushCandidates = collectLocalDocuments(baseMap, localHashes)
            val pushedThisRound = mutableListOf<Long>()
            var hadConflict = false

            for ((recordId, docSpec) in pushCandidates) {
                val canonicalHash = docSpec.fingerprint ?: CloudCrypto.sha256Base64Url(docSpec.payloadJson)
                if (localHashes[recordId] == canonicalHash && remoteRevs.containsKey(recordId)) {
                    continue
                }
                val baseRev = remoteRevs[recordId] ?: 0L
                val sealed = CloudCrypto.sealSyncRecord(session.key, session.id, recordId, docSpec.payloadJson)
                checkOwner()
                val pushRes = client.pushRecord(recordId, baseRev, sealed, session)
                if (pushRes.conflict) {
                    hadConflict = true
                } else {
                    remoteRevs[recordId] = pushRes.rev
                    localHashes[recordId] = canonicalHash
                    if (docSpec.baseValueJson != null) {
                        baseMap[recordId] = docSpec.baseValueJson
                    }
                    pushedThisRound.add(pushRes.rev)
                    totalPushed++
                }
            }

            // 5. Persist sync state
            val updatedSkip = (skipRevs + pushedThisRound).distinct().filter { it > cursor }.takeLast(200)
            db.syncMetadataDao().upsertCloudSyncState(
                CloudSyncStateEntity(
                    accountId = session.id,
                    cursor = cursor.toString(),
                    remoteJson = "{}",
                    baseJson = JSONObject(baseMap as Map<*, *>).toString(),
                    localHashesJson = JSONObject(localHashes as Map<*, *>).toString(),
                    pushedRevsJson = MedboxJson.encodeToString(SyncStateRevs(
                        revs = remoteRevs, pushedRevs = updatedSkip,
                        photoBackfillComplete = photoStorageRepository != null || stateMeta.photoBackfillComplete
                    )),
                    updatedAt = clock()
                )
            )

            if (!hadConflict) break
            if (round == MAX_SYNC_ROUNDS) {
                throw CloudApiException(409, "多设备同时修改发生冲突，请稍后重试同步")
            }
        }

        return CloudSyncSummary(
            pulledCount = totalPulled,
            mergedMedCount = totalMergedMeds,
            mergedPeriodCount = totalMergedPeriods,
            pushedCount = totalPushed,
            cursor = finalCursor
        )
    }

    private data class LocalSyncDocSpec(
        val payloadJson: String,
        val baseValueJson: String?,
        val fingerprint: String? = null
    )

    private suspend fun collectLocalDocuments(
        bases: Map<String, String>, hashes: Map<String, String>
    ): Map<String, LocalSyncDocSpec> {
        val out = LinkedHashMap<String, LocalSyncDocSpec>()
        val (meds, rules, logs, invOps, revisions, periods) = db.withTransaction {
            LocalSnapshotTuple(
                meds = db.medicationDao().listAll(),
                rules = db.reminderRuleDao().listAll(),
                logs = db.intakeLogDao().listAll(),
                invOps = db.inventoryOperationDao().listAll(),
                revisions = db.scheduleRevisionDao().listAll(),
                periods = db.reminderPeriodDao().listAll()
            )
        }

        val medIds = (meds.map { it.id } + rules.map { it.medId } + logs.map { it.medId }).toSet()
        for (medId in medIds) {
            val bundle = CloudMedicineBundle(
                meds = meds.filter { it.id == medId },
                rules = rules.filter { it.medId == medId },
                logs = logs.filter { it.medId == medId },
                inventoryLogs = invOps.filter { it.medId == medId },
                scheduleRevisions = revisions.filter { it.medId == medId }
            )
            val valueObj = encodeWebMedicineBundle(bundle)
            val docObj = JSONObject().apply {
                put("kind", "medicine")
                put("id", medId)
                put("value", valueObj)
            }
            val updatedAt = maxOf(
                bundle.meds.maxOfOrNull { it.updatedAt } ?: 0L,
                bundle.rules.maxOfOrNull { it.updatedAt } ?: 0L,
                bundle.logs.maxOfOrNull { it.updatedAt } ?: 0L,
                bundle.inventoryLogs.maxOfOrNull { it.timestamp } ?: 0L
            )
            val payload = JSONObject().apply {
                put("kind", "medicine")
                put("doc", docObj)
                put("updatedAt", updatedAt)
            }
            val recordId = CloudCrypto.computeCloudRecordId("medicine", medId)
            out[recordId] = LocalSyncDocSpec(payload.toString(), valueObj.toString())
        }

        for (period in periods) {
            val recordId = CloudCrypto.computeCloudRecordId("periods", period.slot)
            val remote = bases[recordId]?.let { decodeWebReminderPeriod(JSONObject(it)) }
            val valueObj = encodeWebReminderPeriod(period.copy(
                enabled = remote?.enabled ?: true, mode = remote?.mode ?: "strong",
                escalateJson = remote?.escalateJson
            ))
            val docObj = JSONObject().apply {
                put("kind", "periods")
                put("id", period.slot)
                put("value", valueObj)
            }
            val payload = JSONObject().apply {
                put("kind", "periods")
                put("doc", docObj)
                put("updatedAt", period.updatedAt)
            }
            out[recordId] = LocalSyncDocSpec(payload.toString(), valueObj.toString())
        }

        val prefs = preferencesStore.snapshot()
        if (prefs.userProfileName.isNotBlank()) {
            val valueObj = JSONObject().apply {
                put("name", prefs.userProfileName)
                put("avatar", prefs.userAvatarId.ifBlank { JSONObject.NULL })
            }
            val docObj = JSONObject().apply {
                put("kind", "profile")
                put("id", "self")
                put("value", valueObj)
            }
            val payload = JSONObject().apply {
                put("kind", "profile")
                put("doc", docObj)
                put("updatedAt", clock())
            }
            val recordId = CloudCrypto.computeCloudRecordId("profile", "self")
            out[recordId] = LocalSyncDocSpec(payload.toString(), null, CloudCrypto.sha256Base64Url(valueObj.toString()))
        }

        val pushPhotoRepo = photoStorageRepository
        if (pushPhotoRepo != null) {
            val localPhotos = db.photoDao().listAll()
            for (photo in localPhotos) {
                val recordId = CloudCrypto.computeCloudRecordId("photos", photo.id)
                val fingerprint = CloudCrypto.sha256Base64Url("${photo.medId}|${photo.kind}|${photo.at}|${photo.sha256}")
                if (hashes[recordId] == fingerprint) continue
                val bytes = runCatching { pushPhotoRepo.readPhotoBytes(photo) }.getOrNull() ?: continue
                if (bytes.isEmpty()) continue
                val mime = photo.mimeType.ifBlank { "image/jpeg" }
                val encodedBlob = "$mime,${Base64.getEncoder().encodeToString(bytes)}"
                val valueObj = JSONObject().apply {
                    put("id", photo.id)
                    put("medId", photo.medId)
                    put("kind", photo.kind.ifBlank { "original" })
                    put("at", photo.at)
                    put("blob", encodedBlob)
                }
                val docObj = JSONObject().apply {
                    put("kind", "photos")
                    put("id", photo.id)
                    put("value", valueObj)
                }
                val payload = JSONObject().apply {
                    put("kind", "photos")
                    put("doc", docObj)
                    put("updatedAt", photo.at)
                }
                out[recordId] = LocalSyncDocSpec(payload.toString(), null, fingerprint)
            }
        }

        return out
    }

    private fun decodeCloudPhotoBlob(raw: String): Pair<String, ByteArray>? {
        val comma = raw.indexOf(',')
        if (comma <= 0 || comma >= raw.lastIndex) return null
        val header = raw.substring(0, comma).trim()
        val mime = header.removePrefix("data:").substringBefore(';').trim().lowercase()
        if (!mime.startsWith("image/")) return null
        val b64 = raw.substring(comma + 1).trim().replace('-', '+').replace('_', '/')
        val bytes = runCatching { Base64.getDecoder().decode(b64) }.getOrNull() ?: return null
        if (bytes.isEmpty()) return null
        return mime to bytes
    }

    private data class LocalSnapshotTuple(
        val meds: List<MedicationEntity>,
        val rules: List<ReminderRuleEntity>,
        val logs: List<IntakeLogEntity>,
        val invOps: List<InventoryOperationEntity>,
        val revisions: List<ScheduleRevisionEntity>,
        val periods: List<ReminderPeriodEntity>
    )

    private fun parseStringMap(raw: String?): MutableMap<String, String> {
        val map = LinkedHashMap<String, String>()
        if (raw.isNullOrBlank()) return map
        val obj = runCatching { JSONObject(raw) }.getOrNull() ?: return map
        val keys = obj.keys()
        while (keys.hasNext()) {
            val k = keys.next()
            map[k] = obj.optString(k, "")
        }
        return map
    }

    companion object {
        // A background refresh must not silently pick a dosage or a multi-day stock ledger by timestamp.
        internal fun hasPlanConflict(
            base: CloudMedicineBundle?, local: CloudMedicineBundle, remote: CloudMedicineBundle
        ): Boolean {
            if (base == null) return false
            val left = local.meds.singleOrNull() ?: return false
            val right = remote.meds.singleOrNull() ?: return false
            val original = base.meds.singleOrNull() ?: return false
            fun dosage(med: MedicationEntity) = listOf(
                med.doseQuantity, med.doseUnit, med.amountPerDose, med.doseReviewRequired, med.deleted
            )
            fun <T> conflicts(before: T, a: T, b: T) = before != a && before != b && a != b
            if (conflicts(dosage(original), dosage(left), dosage(right))) return true
            if (conflicts(original.preDeductionJson, left.preDeductionJson, right.preDeductionJson)) return true
            val l = local.rules.associateBy { it.id }
            val r = remote.rules.associateBy { it.id }
            return base.rules.any { rule ->
                val localRule = l[rule.id] ?: return@any false
                val remoteRule = r[rule.id] ?: return@any false
                fun schedule(row: ReminderRuleEntity) = listOf(
                    row.slot, row.time, row.daysOfWeekJson, row.cycleActiveDays, row.cycleRestDays,
                    row.cycleStartDate, row.enabled, row.deleted
                )
                conflicts(schedule(rule), schedule(localRule), schedule(remoteRule))
            }
        }

        internal fun mergePeriod(local: ReminderPeriodEntity?, remote: ReminderPeriodEntity): ReminderPeriodEntity {
            if (local != null && local.updatedAt > remote.updatedAt) return local
            return remote.copy(
                enabled = local?.enabled ?: true,
                mode = local?.mode ?: "strong",
                escalateJson = local?.escalateJson
            )
        }
        private const val MAX_SYNC_ROUNDS = 3

        internal fun encodeWebMedicineBundle(bundle: CloudMedicineBundle): JSONObject {
            return JSONObject().apply {
                put("meds", JSONArray(bundle.meds.map { encodeWebMedication(it) }))
                put("rules", JSONArray(bundle.rules.map { encodeWebRule(it) }))
                put("logs", JSONArray(bundle.logs.map { encodeWebLog(it) }))
                put("inventoryLogs", JSONArray(bundle.inventoryLogs.map { encodeWebInventoryOp(it) }))
                put("scheduleRevisions", JSONArray(bundle.scheduleRevisions.map { encodeWebRevision(it) }))
            }
        }

        internal fun decodeWebMedicineBundle(obj: JSONObject): CloudMedicineBundle {
            val meds = decodeArray(obj.optJSONArray("meds")) { decodeWebMedication(it) }
            val rules = decodeArray(obj.optJSONArray("rules")) { decodeWebRule(it) }
            val logs = decodeArray(obj.optJSONArray("logs")) { decodeWebLog(it) }
            val invOps = decodeArray(obj.optJSONArray("inventoryLogs")) { decodeWebInventoryOp(it) }
            val revisions = decodeArray(obj.optJSONArray("scheduleRevisions")) { decodeWebRevision(it) }
            return CloudMedicineBundle(meds, rules, logs, invOps, revisions)
        }

        private fun <T> decodeArray(arr: JSONArray?, mapper: (JSONObject) -> T?): List<T> {
            if (arr == null) return emptyList()
            return buildList {
                for (i in 0 until arr.length()) {
                    val item = arr.optJSONObject(i) ?: continue
                    mapper(item)?.let { add(it) }
                }
            }
        }

        private fun encodeWebMedication(m: MedicationEntity): JSONObject = JSONObject().apply {
            put("id", m.id)
            put("name", m.name)
            put("dosageText", m.dosageText)
            put("amountPerDose", m.amountPerDose)
            if (m.doseQuantity != null && !m.doseUnit.isNullOrBlank()) {
                put("dose", JSONObject().put("quantity", m.doseQuantity).put("unit", m.doseUnit))
            }
            if (!m.doseSourceText.isNullOrBlank()) put("doseSourceText", m.doseSourceText)
            if (m.doseReviewRequired) put("doseReviewRequired", true)
            put("slots", runCatching { JSONArray(m.slotsJson) }.getOrElse { JSONArray() })
            put("mealRels", runCatching { JSONArray(m.mealRelsJson) }.getOrElse { JSONArray() })
            m.mealRelsBySlotJson?.let { raw -> runCatching { JSONObject(raw) }.getOrNull()?.let { put("mealRelsBySlot", it) } }
            put("daysOfWeek", runCatching { JSONArray(m.daysOfWeekJson) }.getOrElse { JSONArray() })
            put("reminderMode", m.reminderMode)
            m.inventoryJson?.let { raw -> runCatching { JSONObject(raw) }.getOrNull()?.let { put("inventory", it) } }
            if (!m.expiryLocalDate.isNullOrBlank()) put("expiryLocalDate", m.expiryLocalDate)
            if (m.expirySourceTimestamp != null) put("expirySourceTimestamp", m.expirySourceTimestamp)
            m.identityJson?.let { raw -> runCatching { JSONObject(raw) }.getOrNull()?.let { put("identity", it) } }
            m.preDeductionJson?.let { raw -> runCatching { JSONObject(raw) }.getOrNull()?.let { put("preDeduction", it) } }
            if (m.lastPreDeductedAt != null) put("lastPreDeductedAt", m.lastPreDeductedAt)
            put("notes", m.notes)
            put("deleted", m.deleted)
            put("createdAt", m.createdAt)
            put("updatedAt", m.updatedAt)
        }

        private fun decodeWebMedication(o: JSONObject): MedicationEntity? {
            val id = o.optString("id").trim()
            val name = o.optString("name").trim()
            if (id.isEmpty() || name.isEmpty()) return null
            val doseObj = o.optJSONObject("dose")
            val doseQty = doseObj?.takeIf { it.has("quantity") && !it.isNull("quantity") }?.optDouble("quantity")
                ?: o.takeIf { it.has("doseQuantity") && !it.isNull("doseQuantity") }?.optDouble("doseQuantity")
            val doseUnit = doseObj?.optString("unit")?.takeIf { it.isNotBlank() }
                ?: o.optString("doseUnit").takeIf { it.isNotBlank() }
            val invObj = o.optJSONObject("inventory")
            val invJson = invObj?.toString() ?: o.optString("inventoryJson").takeIf { it.isNotBlank() }
            val slotsJson = o.optJSONArray("slots")?.toString() ?: o.optString("slotsJson", "[]")
            val mealRelsJson = o.optJSONArray("mealRels")?.toString() ?: o.optString("mealRelsJson", "[]")
            val mealRelsBySlotJson = o.optJSONObject("mealRelsBySlot")?.toString()
                ?: o.optString("mealRelsBySlotJson").takeIf { it.isNotBlank() }
            val daysJson = o.optJSONArray("daysOfWeek")?.toString() ?: o.optString("daysOfWeekJson", "[]")
            val identityJson = o.optJSONObject("identity")?.toString()
                ?: o.optString("identityJson").takeIf { it.isNotBlank() }
            val preDeductionJson = o.optJSONObject("preDeduction")?.toString()
                ?: o.optString("preDeductionJson").takeIf { it.isNotBlank() }
            val updatedAt = o.optLong("updatedAt", o.optLong("createdAt", 0L))
            val createdAt = o.optLong("createdAt", updatedAt)
            return MedicationEntity(
                id = id,
                name = name,
                dosageText = o.optString("dosageText", ""),
                amountPerDose = o.optString("amountPerDose", ""),
                doseQuantity = doseQty?.takeIf { !it.isNaN() },
                doseUnit = doseUnit,
                doseSourceText = o.optString("doseSourceText").takeIf { it.isNotBlank() },
                doseReviewRequired = o.optBoolean("doseReviewRequired", false),
                slotsJson = slotsJson,
                mealRelsJson = mealRelsJson,
                mealRelsBySlotJson = mealRelsBySlotJson,
                daysOfWeekJson = daysJson,
                reminderMode = o.optString("reminderMode", "strong"),
                inventoryJson = invJson,
                expiryLocalDate = o.optString("expiryLocalDate").takeIf { it.isNotBlank() }
                    ?: invObj?.optString("expiryLocalDate")?.takeIf { it.isNotBlank() },
                expirySourceTimestamp = o.takeIf { it.has("expirySourceTimestamp") && !it.isNull("expirySourceTimestamp") }
                    ?.optLong("expirySourceTimestamp"),
                identityJson = identityJson,
                preDeductionJson = preDeductionJson,
                lastPreDeductedAt = o.takeIf { it.has("lastPreDeductedAt") && !it.isNull("lastPreDeductedAt") }
                    ?.optLong("lastPreDeductedAt"),
                notes = o.optString("notes", ""),
                deleted = o.optBoolean("deleted", false),
                createdAt = createdAt,
                updatedAt = updatedAt
            )
        }

        private fun encodeWebRule(r: ReminderRuleEntity): JSONObject = JSONObject().apply {
            put("id", r.id)
            put("medId", r.medId)
            put("slot", r.slot)
            put("time", r.time)
            put("timeLocal", r.time)
            put("daysOfWeek", runCatching { JSONArray(r.daysOfWeekJson) }.getOrElse { JSONArray() })
            if (r.cycleActiveDays != null) put("cycleActiveDays", r.cycleActiveDays)
            if (r.cycleRestDays != null) put("cycleRestDays", r.cycleRestDays)
            if (!r.cycleStartDate.isNullOrBlank()) put("cycleStartDate", r.cycleStartDate)
            if (r.cycleStartNeedsReview) put("cycleStartNeedsReview", true)
            put("reminderMode", r.reminderMode)
            r.escalateJson?.let { raw -> runCatching { JSONObject(raw) }.getOrNull()?.let { put("escalate", it) } }
            put("enabled", r.enabled)
            put("deleted", r.deleted)
            put("createdAt", r.createdAt)
            put("updatedAt", r.updatedAt)
        }

        private fun decodeWebRule(o: JSONObject): ReminderRuleEntity? {
            val id = o.optString("id").trim()
            val medId = o.optString("medId").trim()
            if (id.isEmpty() || medId.isEmpty()) return null
            val cycleObj = o.optJSONObject("cycle")
            val activeDays = cycleObj?.takeIf { it.has("activeDays") }?.optInt("activeDays")
                ?: o.takeIf { it.has("cycleActiveDays") && !it.isNull("cycleActiveDays") }?.optInt("cycleActiveDays")
            val restDays = cycleObj?.takeIf { it.has("restDays") }?.optInt("restDays")
                ?: o.takeIf { it.has("cycleRestDays") && !it.isNull("cycleRestDays") }?.optInt("cycleRestDays")
            val updatedAt = o.optLong("updatedAt", o.optLong("createdAt", 0L))
            return ReminderRuleEntity(
                id = id,
                medId = medId,
                slot = o.optString("slot", "morning"),
                time = readReminderTime(o.optString("time"), o.optString("timeLocal")),
                daysOfWeekJson = o.optJSONArray("daysOfWeek")?.toString() ?: o.optString("daysOfWeekJson", "[]"),
                cycleActiveDays = activeDays,
                cycleRestDays = restDays,
                cycleStartDate = o.optString("cycleStartDate").takeIf { it.isNotBlank() },
                cycleStartNeedsReview = o.optBoolean("cycleStartNeedsReview", false),
                reminderMode = o.optString("reminderMode", "strong"),
                escalateJson = o.optJSONObject("escalate")?.toString() ?: o.optString("escalateJson").takeIf { it.isNotBlank() },
                enabled = o.optBoolean("enabled", true),
                deleted = o.optBoolean("deleted", false),
                createdAt = o.optLong("createdAt", updatedAt),
                updatedAt = updatedAt
            )
        }

        private fun encodeWebLog(l: IntakeLogEntity): JSONObject = JSONObject().apply {
            put("id", l.id)
            if (!l.occurrenceId.isNullOrBlank()) put("occurrenceId", l.occurrenceId)
            if (!l.scheduleRevisionId.isNullOrBlank()) put("scheduleRevisionId", l.scheduleRevisionId)
            if (!l.sourceRuleId.isNullOrBlank()) put("sourceRuleId", l.sourceRuleId)
            put("medId", l.medId)
            put("slot", l.slot)
            put("dueAt", l.dueAt)
            put("status", l.status)
            if (l.actedAt != null) put("actedAt", l.actedAt)
            if (l.preDeducted) put("preDeducted", true)
            if (l.inventoryDelta != null) put("inventoryDelta", l.inventoryDelta)
            if (!l.inventoryOperationLogId.isNullOrBlank()) put("inventoryOperationLogId", l.inventoryOperationLogId)
            put("deleted", l.deleted)
            put("updatedAt", l.updatedAt)
        }

        private fun decodeWebLog(o: JSONObject): IntakeLogEntity? {
            val id = o.optString("id").trim()
            val medId = o.optString("medId").trim()
            if (id.isEmpty() || medId.isEmpty()) return null
            val acted = o.takeIf { it.has("actedAt") && !it.isNull("actedAt") }?.optLong("actedAt")
                ?: o.takeIf { it.has("ackAt") && !it.isNull("ackAt") }?.optLong("ackAt")
            return IntakeLogEntity(
                id = id,
                occurrenceId = o.optString("occurrenceId").takeIf { it.isNotBlank() },
                scheduleRevisionId = o.optString("scheduleRevisionId").takeIf { it.isNotBlank() },
                sourceRuleId = o.optString("sourceRuleId").takeIf { it.isNotBlank() },
                medId = medId,
                slot = o.optString("slot", "morning"),
                dueAt = o.optLong("dueAt", 0L),
                status = o.optString("status", "taken"),
                actedAt = acted,
                preDeducted = o.optBoolean("preDeducted", false),
                inventoryDelta = o.takeIf { it.has("inventoryDelta") && !it.isNull("inventoryDelta") }?.optDouble("inventoryDelta"),
                inventoryOperationLogId = o.optString("inventoryOperationLogId").takeIf { it.isNotBlank() },
                deleted = o.optBoolean("deleted", false),
                updatedAt = o.optLong("updatedAt", acted ?: o.optLong("dueAt", 0L))
            )
        }

        private fun encodeWebInventoryOp(op: InventoryOperationEntity): JSONObject = JSONObject().apply {
            put("id", op.id)
            put("medId", op.medId)
            put("action", op.action)
            put("previousRemaining", op.previousRemaining)
            put("newRemaining", op.newRemaining)
            put("delta", op.delta)
            put("unit", op.unit)
            put("source", op.source)
            put("canUndo", op.canUndo)
            if (!op.intakeLogId.isNullOrBlank()) put("intakeLogId", op.intakeLogId)
            if (!op.undoneLogId.isNullOrBlank()) put("undoneLogId", op.undoneLogId)
            if (!op.note.isNullOrBlank()) put("note", op.note)
            put("timestamp", op.timestamp)
        }

        private fun decodeWebInventoryOp(o: JSONObject): InventoryOperationEntity? {
            val id = o.optString("id").trim()
            val medId = o.optString("medId").trim()
            if (id.isEmpty() || medId.isEmpty()) return null
            return InventoryOperationEntity(
                id = id,
                medId = medId,
                action = o.optString("action", "set"),
                previousRemaining = o.optDouble("previousRemaining", 0.0),
                newRemaining = o.optDouble("newRemaining", 0.0),
                delta = o.optDouble("delta", 0.0),
                unit = o.optString("unit", "片"),
                source = o.optString("source", "manual"),
                canUndo = o.optBoolean("canUndo", true),
                intakeLogId = o.optString("intakeLogId").takeIf { it.isNotBlank() },
                undoneLogId = o.optString("undoneLogId").takeIf { it.isNotBlank() },
                note = o.optString("note").takeIf { it.isNotBlank() },
                timestamp = o.optLong("timestamp", 0L)
            )
        }

        private fun encodeWebRevision(rev: ScheduleRevisionEntity): JSONObject =
            runCatching { JSONObject(rev.snapshotJson) }.getOrElse {
                JSONObject().apply {
                    put("medId", rev.medId)
                    put("sourceRuleId", rev.sourceRuleId)
                    put("effectiveDate", rev.effectiveDate)
                    put("enabled", rev.enabled)
                    put("slot", rev.slot)
                    put("daysOfWeek", runCatching { JSONArray(rev.daysOfWeekJson) }.getOrElse { JSONArray() })
                }
            }.apply {
                // Native snapshots omit the identity fields, which are assigned after hashing.
                put("id", rev.id)
                put("createdAt", rev.createdAt)
                val time = readReminderTime(optString("time"), optString("timeLocal"), rev.time)
                put("time", time)
                put("timeLocal", time)
            }

        private fun decodeWebRevision(o: JSONObject): ScheduleRevisionEntity? {
            val id = o.optString("id").trim()
            val medId = o.optString("medId").trim()
            if (id.isEmpty() || medId.isEmpty()) return null
            return ScheduleRevisionEntity(
                id = id,
                medId = medId,
                sourceRuleId = o.optString("sourceRuleId", ""),
                effectiveDate = o.optString("effectiveDate", ""),
                createdAt = o.optLong("createdAt", 0L),
                enabled = o.optBoolean("enabled", true),
                slot = o.optString("slot", "morning"),
                time = readReminderTime(o.optString("time"), o.optString("timeLocal")),
                daysOfWeekJson = o.optJSONArray("daysOfWeek")?.toString() ?: o.optString("daysOfWeekJson", "[]"),
                cycleJson = o.optJSONObject("cycle")?.toString() ?: o.optString("cycleJson").takeIf { it.isNotBlank() },
                cycleStartDate = o.optString("cycleStartDate").takeIf { it.isNotBlank() },
                doseJson = o.optJSONObject("dose")?.toString() ?: o.optString("doseJson").takeIf { it.isNotBlank() },
                reviewFlagsJson = o.optJSONArray("reviewFlags")?.toString() ?: o.optString("reviewFlagsJson", "[]"),
                snapshotJson = o.toString()
            )
        }

        internal fun encodeWebReminderPeriod(p: ReminderPeriodEntity): JSONObject = JSONObject().apply {
            put("slot", p.slot)
            if (!p.name.isNullOrBlank()) put("name", p.name)
            put("isCustom", p.isCustom)
            put("enabled", p.enabled)
            put("time", p.time)
            put("timeLocal", p.time)
            put("extraTimes", runCatching { JSONArray(p.extraTimesJson) }.getOrElse { JSONArray() })
            put("mode", p.mode)
            p.escalateJson?.let { raw -> runCatching { JSONObject(raw) }.getOrNull()?.let { put("escalate", it) } }
            put("state", p.state)
            put("updatedAt", p.updatedAt)
        }

        internal fun decodeWebReminderPeriod(o: JSONObject): ReminderPeriodEntity? {
            val slot = o.optString("slot").trim()
            if (slot.isEmpty()) return null
            return ReminderPeriodEntity(
                slot = slot,
                name = o.optString("name").takeIf { it.isNotBlank() },
                isCustom = o.optBoolean("isCustom", false),
                enabled = o.optBoolean("enabled", true),
                time = readReminderTime(o.optString("time"), o.optString("timeLocal")),
                extraTimesJson = o.optJSONArray("extraTimes")?.toString() ?: o.optString("extraTimesJson", "[]"),
                mode = o.optString("mode", "strong"),
                escalateJson = o.optJSONObject("escalate")?.toString() ?: o.optString("escalateJson").takeIf { it.isNotBlank() },
                state = o.optString("state", "synced"),
                updatedAt = o.optLong("updatedAt", 0L)
            )
        }
    }
}
