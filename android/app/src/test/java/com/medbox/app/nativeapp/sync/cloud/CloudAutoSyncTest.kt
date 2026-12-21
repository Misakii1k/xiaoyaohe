package com.medbox.app.nativeapp.sync.cloud

import com.medbox.app.nativeapp.data.entity.ReminderPeriodEntity
import com.medbox.app.nativeapp.data.entity.MedicationEntity
import com.medbox.app.nativeapp.domain.schedule.ReminderPlanBuilder
import org.json.JSONArray
import org.json.JSONObject
import org.junit.Assert.*
import org.junit.Test

class CloudAutoSyncTest {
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
