package com.medbox.app.nativeapp.domain

import com.medbox.app.nativeapp.domain.pills.CloudPillCounterClient
import com.medbox.app.nativeapp.domain.pills.CloudPillResponse
import com.medbox.app.nativeapp.domain.pills.PillCountMode
import com.medbox.app.nativeapp.domain.pills.PillCounterOrchestrator
import com.medbox.app.nativeapp.domain.pills.PillPoint
import com.medbox.app.nativeapp.domain.sorting.SortDraftStore
import com.medbox.app.nativeapp.domain.sorting.SortWizardDraft
import com.medbox.app.nativeapp.platform.tts.NativeTtsController
import com.medbox.app.nativeapp.platform.tts.SortSpeechSlotEntry
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.File

class Phase6PillAndSortingParityTest {

    private class FakeCounter(val result: CloudPillResponse) : CloudPillCounterClient {
        var requests = mutableListOf<PillCountMode>()
        override suspend fun countPills(jpegDataUrl: String, mode: PillCountMode, width: Int, height: Int): CloudPillResponse {
            requests.add(mode)
            return result
        }
    }

    @Test
    fun noUploadWithoutConsent() = runTest {
        val client = FakeCounter(CloudPillResponse.Success(listOf(PillPoint(1, 25, 25))))
        val result = PillCounterOrchestrator(client).detect(120, 120, "photo", PillCountMode.Loose, false)
        assertTrue(client.requests.isEmpty())
        assertNull(result.count)
    }

    @Test
    fun cloudEmpty200IsNotAnInventoryCount() = runTest {
        val client = FakeCounter(CloudPillResponse.Success(emptyList()))
        val result = PillCounterOrchestrator(client).detect(120, 120, "photo", PillCountMode.Loose, true)
        assertEquals(listOf(PillCountMode.Loose), client.requests)
        assertNull(result.count)
        assertNotNull(result.degradedReason)
    }

    @Test
    fun networkAndServiceFailuresAreInconclusive() = runTest {
        for (response in listOf(CloudPillResponse.HttpError(503), CloudPillResponse.NetworkFailure("offline"))) {
            val client = FakeCounter(response)
            val result = PillCounterOrchestrator(client).detect(120, 120, "photo", PillCountMode.Blister, true)
            assertEquals(listOf(PillCountMode.Blister), client.requests)
            assertNull(result.count)
            assertNotNull(result.degradedReason)
        }
    }

    @Test
    fun loosePillsUseOnlyReturnedMarkers() = runTest {
        val points = listOf(PillPoint(1, 25, 25), PillPoint(2, 60, 60))
        val client = FakeCounter(CloudPillResponse.Success(points))
        val result = PillCounterOrchestrator(client).detect(120, 120, "photo", PillCountMode.Loose, true)
        assertEquals(listOf(PillCountMode.Loose), client.requests)
        assertEquals(points, result.points)
        assertEquals(2, result.count)
        assertNull(result.degradedReason)
    }

    @Test
    fun blisterUsesCloudAndPreservesSparsePositions() = runTest {
        val points = listOf(PillPoint(1, 25, 25), PillPoint(2, 100, 25), PillPoint(3, 100, 100))
        val client = FakeCounter(CloudPillResponse.Success(points))
        val result = PillCounterOrchestrator(client).detect(120, 120, "photo", PillCountMode.Blister, true)
        assertEquals(listOf(PillCountMode.Blister), client.requests)
        assertEquals(points, result.points)
        assertEquals(3, result.count)
    }

    @Test
    fun ttsSpeechBuildersAndSortDraftStoreMaintainParityAndDateIsolation() {
        val normalSpeech = NativeTtsController.buildSortCardSpeechText(
            medName = "二甲双胍",
            entries = listOf(
                SortSpeechSlotEntry("evening", "1片"),
                SortSpeechSlotEntry("morning", "1片")
            )
        )
        assertEquals("二甲双胍，早上 1片，晚上 1片", normalSpeech)
        assertEquals("布洛芬，已过期，请勿分装", NativeTtsController.buildSortCardSpeechText("布洛芬", emptyList(), expired = true))
        assertEquals("优思明，今天停药，不用分", NativeTtsController.buildSortCardSpeechText("优思明", emptyList(), isRestDay = true))
        assertEquals("3 盒药都分好了", NativeTtsController.buildSortSummarySpeechText(3))

        val tmpFile = File.createTempFile("sort_draft_test", ".json")
        try {
            val store = SortDraftStore(tmpFile)
            store.save(SortWizardDraft(localDate = "2026-12-20", currentMedIndex = 1, checkedOccurrenceIds = setOf("occ1")))
            val loaded = store.loadForDate("2026-12-20")
            assertNotNull(loaded)
            assertEquals(1, loaded?.currentMedIndex)
            assertTrue("occ1" in loaded!!.checkedOccurrenceIds)
            assertNull(store.loadForDate("2026-12-21"))
            store.clear()
            assertNull(store.loadForDate("2026-12-20"))
        } finally {
            tmpFile.delete()
        }
    }
}
