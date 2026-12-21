package com.medbox.app.nativeapp.sync.cloud

import com.medbox.app.nativeapp.data.entity.ReminderPeriodEntity
import com.medbox.app.nativeapp.data.entity.MedicationEntity
import com.medbox.app.nativeapp.domain.schedule.ReminderPlanBuilder
import org.json.JSONArray
import org.json.JSONObject
import org.junit.Assert.*
import org.junit.Test
import com.medbox.app.nativeapp.data.entity.IntakeLogEntity
import com.medbox.app.nativeapp.data.entity.PhotoEntity
import java.io.File

class CloudAutoSyncTest {
    @Test fun profileUsesBothFieldsAndHonorsExplicitClears() {
        with(CloudSyncCoordinator) {
            val base = profileValue("小明", "one")
            val local = profileValue("小明", "two")
            val remote = profileValue("小李", "one")
            val result = mergeProfile(base, local, remote)
            assertEquals("小李", result.getString("name"))
            assertEquals("two", result.getString("avatar"))
            assertTrue(mergeProfile(base, base, profileValue("", "three")).isNull("name"))
            assertEquals("three", mergeProfile(null, profileValue("", ""), profileValue("", "three")).getString("avatar"))
        }
    }

    @Test fun photoReplacementPrefersLatestAndIncludesOriginal() {
        with(CloudSyncCoordinator) {
            fun photo(id: String, at: Int) = JSONObject().put("id", id).put("at", at)
            assertFalse(isNewerPhoto(photo("z", 1), photo("a", 2)))
            assertTrue(isNewerPhoto(photo("b", 2), photo("a", 2)))
            val file = File.createTempFile("medbox-test", ".jpg")
            try {
                file.writeBytes(byteArrayOf(1, 2, 3))
                val row = PhotoEntity(id = "p", medId = "m", filePath = file.path, byteSize = 3,
                    sha256 = "main", originalFilePath = file.path, originalSha256 = "original", at = 5)
                assertEquals("image/jpeg,AQID", photoValue(row).getString("originalBlob"))
                assertNotEquals(photoFingerprint(row), photoFingerprint(row.copy(originalSha256 = "replacement")))
            } finally { file.delete() }
        }
    }

    @Test fun unresolvedPlansRemainPullableWithoutBlockingOthers() {
        val changed = mapOf("a" to 7L, "b" to 9L, "c" to 11L)
        assertEquals(11L, CloudSyncCoordinator.safeCursor(11, emptySet(), changed))
        assertEquals(6L, CloudSyncCoordinator.safeCursor(11, setOf("b", "a"), changed))
    }

    @Test fun undoSurvivesWireAndIsNotMistakenForDuplicateIntake() {
        val log = IntakeLogEntity("a", medId = "m", slot = "morning", dueAt = 1, status = "taken",
            updatedAt = 2, inventoryOperationLogId = "first")
        fun bundle(vararg logs: IntakeLogEntity) = CloudMedicineBundle(emptyList(), emptyList(),
            logs.toList(), emptyList(), emptyList())
        val undo = log.copy(deleted = true, updatedAt = 3, inventoryOperationLogId = "second")
        val remote = CloudSyncCoordinator.decodeWebMedicineBundle(CloudSyncCoordinator.encodeWebMedicineBundle(bundle(undo)))
        assertEquals(undo, CloudThreeWayMerger.mergeBundle(null, bundle(log), remote).logs.single())
        assertEquals(undo, CloudThreeWayMerger.mergeBundle(null, remote, bundle(log)).logs.single())
        val second = log.copy(id = "b")
        assertEquals(CloudSyncCoordinator.medicineFingerprint(bundle(log, second)),
            CloudSyncCoordinator.medicineFingerprint(bundle(second, log)))
        assertNotEquals(CloudSyncCoordinator.medicineFingerprint(bundle(log)), CloudSyncCoordinator.medicineFingerprint(remote))
    }

    @Test fun legacyNativeRecordsAreRepairedForWebWithoutRepeatedUploads() {
        val old = JSONObject("""
            {
              "meds":[{"id":"m","name":"药","dose":{"quantity":1.5,"unit":"片"}}],
              "rules":[{"id":"r","medId":"m","cycleActiveDays":5,"cycleRestDays":2}],
              "logs":[{"id":"l","medId":"m","actedAt":123}],
              "scheduleRevisions":[{"id":"s","medId":"m","dose":{"quantity":1.5,"unit":"片"}}]
            }
        """)
        with(CloudSyncCoordinator) {
            assertTrue(needsWireRepair(old))
            val result = encodeWebMedicineBundle(decodeWebMedicineBundle(old))
            assertFalse(needsWireRepair(result))
            assertEquals(1.5, result.getJSONArray("meds").getJSONObject(0).getDouble("doseQuantity"), 0.0)
            assertEquals("片", result.getJSONArray("scheduleRevisions").getJSONObject(0).getString("doseUnit"))
            assertEquals(2, result.getJSONArray("rules").getJSONObject(0).getJSONObject("cycle").getInt("restDays"))
            assertEquals(123L, result.getJSONArray("logs").getJSONObject(0).getLong("ackAt"))
        }
        assertEquals("云端空间不足", CloudAutoSync.failureLabel(CloudApiException(409, "云端空间不足，请清理旧备份")))
    }

    @Test fun largeClinicalBaselineRoundTripsAndOlderStateStillLoads() {
        with(CloudSyncCoordinator) {
            val large = JSONObject().put("m", "历史服药记录".repeat(40000)).toString()
            val packed = packBase(large)
            assertTrue(packed.length < large.length)
            assertEquals(large, unpackBase(packed))
            assertEquals(large, unpackBase(large))
            assertEquals("{}", unpackBase(packBase("{}")))
        }
    }

    @Test fun simultaneousDoseChangesRequireReviewButSingleEditsPass() {
        fun plan(qty: Double) = CloudMedicineBundle(
            listOf(MedicationEntity("m", "例", doseQuantity = qty, createdAt = 1, updatedAt = 1)),
            emptyList(), emptyList(), emptyList(), emptyList()
        )
        assertTrue(CloudSyncCoordinator.hasPlanConflict(plan(1.0), plan(1.5), plan(2.0)))
        assertFalse(CloudSyncCoordinator.hasPlanConflict(plan(1.0), plan(1.0), plan(2.0)))
        assertFalse(CloudSyncCoordinator.hasPlanConflict(plan(1.0), plan(2.0), plan(2.0)))
    }

    @Test fun sharedTimeKeepsDeviceAlertModeAndSwitch() {
        val local = ReminderPeriodEntity(slot = "evening", time = "18:00", enabled = false,
            mode = "light", escalateJson = "{}", updatedAt = 1)
        val remote = local.copy(time = "19:10", mode = "strong", enabled = true, escalateJson = null, updatedAt = 2)
        assertEquals(local.copy(time = "19:10", updatedAt = 2), CloudSyncCoordinator.mergePeriod(local, remote))
        assertEquals(local, CloudSyncCoordinator.mergePeriod(local, remote.copy(updatedAt = 0)))
    }

    @Test fun notificationsIncludeExtraRemindersAndExcludeAdjacentGroups() {
        val day = "2026-12-21"
        val ids = notificationIds(day, "evening", listOf("20:15"))
        assertTrue(ids.contains(ReminderPlanBuilder.stableNotificationId("reminder-group:$day:evening@2015:repeat-2")))
        assertTrue(ids.intersect(notificationIds(day, "morning", emptyList())).isEmpty())
        assertTrue(ids.intersect(notificationIds("2026-12-22", "evening", listOf("20:15"))).isEmpty())
    }

    @Test fun peerPermissionsAreBoundToOneFamilyAndAccount() {
        fun row(family: String, uid: String, rights: Int) = JSONObject()
            .put("family", family).put("uid", uid).put("name", family).put("username", uid)
            .put("scope", "$family-$uid").put("publicKey", "public").put("owner", "owner").put("rights", rights)
        val members = JSONArray().put(row("a", "me", 2)).put(row("a", "other", 0))
            .put(row("b", "me", 0)).put(row("b", "other", 2)).put(row("c", "other", 7))
        val peers = parseMembers("me", members).filter { it.uid != "me" }
        assertEquals(listOf("a", "b"), peers.map { it.family })
        assertTrue(peers.first().canRequest)
        assertFalse(peers.first().mayAssist)
        assertFalse(peers.last().canRequest)
        assertTrue(peers.last().mayAssist)
        assertTrue(parseMembers("unrelated", members).isEmpty())
    }
}
