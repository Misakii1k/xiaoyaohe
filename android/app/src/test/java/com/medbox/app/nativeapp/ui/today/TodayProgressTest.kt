package com.medbox.app.nativeapp.ui.today

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class TodayProgressTest {
    @Test
    fun emptyDayIsNotComplete() {
        val state = TodayUiState()
        assertFalse(state.allTaken)
        assertEquals("暂无安排", progressSummary(state))
        assertEquals(0f, state.progressFraction, 0f)
    }

    @Test
    fun onlyExpiredDosesAreNeverReportedAsTaken() {
        val state = TodayUiState(totalCount = 2, expiredCount = 2)
        assertFalse(state.allTaken)
        assertEquals("2 次涉及过期药", progressSummary(state))
        assertEquals(0f, state.progressFraction, 0f)
    }

    @Test
    fun skippedDosesDoNotAdvanceTheTakenRatio() {
        val state = TodayUiState(totalCount = 2, takenCount = 1, skippedCount = 1)
        assertFalse(state.allTaken)
        assertEquals("跳过 1 次", progressSummary(state))
        assertEquals(0.5f, state.progressFraction, 0f)
    }

    @Test
    fun mixedDayKeepsTheWholeDaySummaryWithASlotFilter() {
        val state = TodayUiState(
            selectedSlotFilter = "morning",
            totalCount = 8,
            takenCount = 2,
            pendingCount = 3,
            skippedCount = 1,
            missedCount = 1,
            expiredCount = 1
        )
        assertFalse(state.allTaken)
        assertEquals("1 次涉及过期药 · 漏服 1 次 · 待服 3 次 · 跳过 1 次", progressSummary(state))
        assertEquals(0.25f, state.progressFraction, 0f)
    }

    @Test
    fun everyDoseTakenCompletesTheDay() {
        val state = TodayUiState(totalCount = 2, takenCount = 2)
        assertTrue(state.allTaken)
        assertEquals("全部已服", progressSummary(state))
        assertEquals(1f, state.progressFraction, 0f)
    }
}
