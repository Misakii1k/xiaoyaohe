package com.medbox.app.nativeapp.ui.settings

import com.medbox.app.nativeapp.data.entity.ReminderPeriodEntity
import org.junit.Assert.assertEquals
import org.junit.Test

class PeriodTimesTest {
    private val period = ReminderPeriodEntity(
        slot = "morning", time = "07:00", updatedAt = 1L, mode = "light",
        extraTimesJson = """["07:30","07:00","07:30","24:00","03:60"]"""
    )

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
}
