package com.medbox.app.nativeapp.ui.settings

import com.medbox.app.nativeapp.data.entity.ReminderPeriodEntity
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Assert.assertFalse
import org.junit.Test

class PeriodTimesTest {
    private val period = ReminderPeriodEntity(
        slot = "morning", time = "07:00", updatedAt = 1L, mode = "light",
        extraTimesJson = """["07:30","07:00","07:30","24:00","03:60"]"""
    )

    @Test fun importedLabelsAndProfileIdsAreReadable() {
        listOf("morning" to "早上", "noon" to "中午", "evening" to "晚上", "bedtime" to "睡前").forEach { (key, label) ->
            assertEquals(label, period.copy(slot = key, name = null).displayLabel())
            assertEquals(label, period.copy(slot = key, name = key).displayLabel())
        }
        assertEquals("午休后", reminderSlotLabel("custom_1", "午休后"))
        assertEquals(17, profileAvatars.distinctBy { it.id }.size)
        assertEquals("盒宝", profileAvatar("hebao_mascot").name)
        assertEquals("grandma_glasses", profileAvatar("custom_local").id)
    }

    @Test fun extraTimesRoundTripWithoutChangingPrimaryOrMode() {
        assertEquals(listOf("07:00", "07:30"), period.times())
        val edited = period.withTimes(listOf("07:10", "07:45", "07:20"))
        assertEquals(listOf("07:10", "07:20", "07:45"), edited.times())
        assertEquals(period.copy(time = "07:10", extraTimesJson = "[]"), edited.withTimes(listOf("07:10")))
    }

    @Test(expected = IllegalArgumentException::class)
    fun duplicateTimesCannotBeSaved() {
        period.withTimes(listOf("07:00", "07:00"))
    }

    @Test fun reviewIsScopedToTheExactPrimaryTimeAndNeverChangesTheReminder() {
        val imported = period.copy(slot = "evening", time = "08:00")
        val reviewed = setOf("evening=08:00")
        assertTrue(imported.needsTimeReview(emptySet()))
        assertFalse(imported.needsTimeReview(reviewed))
        assertTrue(imported.copy(time = "08:15").needsTimeReview(reviewed))
        assertTrue(imported.copy(slot = "bedtime").needsTimeReview(reviewed))
        assertFalse(imported.copy(time = "18:30").needsTimeReview(reviewed))
        assertFalse(imported.copy(enabled = false).needsTimeReview(emptySet()))
        assertFalse(imported.copy(isCustom = true).needsTimeReview(emptySet()))
        assertFalse(period.needsTimeReview(emptySet()))
        assertEquals("08:00", imported.time)
    }
}
