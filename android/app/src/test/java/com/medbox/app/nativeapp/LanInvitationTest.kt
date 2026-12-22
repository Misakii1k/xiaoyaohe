package com.medbox.app.nativeapp

import com.medbox.app.nativeapp.data.entity.MedicationEntity
import com.medbox.app.nativeapp.sync.cloud.CloudMedicineBundle
import com.medbox.app.nativeapp.sync.lan.*
import org.junit.Assert.*
import org.junit.Test

class LanInvitationTest {
    private val now = 1_800_000_000_000L

    @Test fun invitationRoundTripAndRejections() {
        val ticket = LanInvitation.create("192.168.0.22", 42000, false, now)
        val qr = ticket.wire
        val parsed = LanInvitation.parse(qr, now + 119_999)
        assertArrayEquals(ticket.secret, parsed.secret)
        assertEquals(ticket.session, parsed.session)
        assertFalse(parsed.inventory)
        assertTrue(runCatching { LanInvitation.parse(qr, now + 120_000) }.isFailure)
        listOf(qr.replace("v=2", "v=1"), qr.replace(ticket.host, "8.8.8.8"), qr.dropLast(1),
            qr.replace("42000", "65536"), qr + "&extra=1", "xyh-login:0").forEach { raw ->
            assertTrue(runCatching { LanInvitation.parse(raw, now) }.isFailure)
        }
    }

    @Test fun privateInventorySurvivesRemoteMedicationEdit() {
        val med = MedicationEntity(id = "m", name = "local", createdAt = 1, updatedAt = 1,
            inventoryJson = """{"remaining":10,"unit":"片"}""", lastPreDeductedAt = 5)
        val payload = LanSyncSnapshotPayload("a", "a", 1, listOf(med), emptyList(), emptyList(), emptyList())
        val hidden = payload.forTransfer(false).meds.single()
        assertNull(hidden.inventoryJson)
        assertNull(hidden.lastPreDeductedAt)
        val local = CloudMedicineBundle(listOf(med), emptyList(), emptyList(), emptyList(), emptyList())
        val remote = local.copy(meds = listOf(hidden.copy(name = "updated", updatedAt = 2)))
        val merged = mergeLanData(local, remote, false).meds.single()
        assertEquals("updated", merged.name)
        assertEquals(med.inventoryJson, merged.inventoryJson)
        assertEquals(med.lastPreDeductedAt, merged.lastPreDeductedAt)
    }
}
