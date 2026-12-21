package com.medbox.app.nativeapp.ui.sorting

import com.medbox.app.nativeapp.domain.schedule.MedicationOccurrence
import org.junit.Assert.assertEquals
import org.junit.Test
import java.time.LocalDate

class WeeklySpeechTest {
    private val dates = List(7) { LocalDate.parse("2026-12-29").plusDays(it.toLong()).toString() }
    private val one = WeeklyCell(1.0)
    private val off = List(4) { WeeklyCell(note = "未排") }
    private fun day(morning: WeeklyCell = one, evening: WeeklyCell = WeeklyCell()) =
        listOf(morning, WeeklyCell(), evening, WeeklyCell())
    private fun card(vararg rows: List<WeeklyCell>) =
        WeeklyCard("id", "示例", "", null, "片", 30.0, rows.toList().flatten())

    @Test fun weekdayAndYearBoundary() {
        assertEquals(listOf("周二", "周三", "周四", "周五", "周六", "周日", "周一"), dates.map(::weekdayLabel))
        val card = card(day(), day(), day(), day(), day(), day(), day())
        assertEquals("示例，周二到周一，早上一片。", weeklySpeech(card, dates))
    }

    @Test fun pausesAndChangesBreakRuns() {
        val card = card(day(), day(), day(), off, day(WeeklyCell(0.5)), day(WeeklyCell(0.5, "补")), day(evening = one))
        assertEquals("示例，周二到周四，早上一片。周五，未排，不分。周六，早上半片。周日，早上补分半片。周一，早上一片，晚上一片。",
            weeklySpeech(card, dates))
    }

    @Test fun nonAdjacentDatesAndCompletedDaysAreNeverBridged() {
        assertEquals("示例，周二，早上一片。周四，早上一片。",
            weeklySpeech(card(day(), day()), listOf(dates[0], dates[2])))
        assertEquals("示例，周二，早上一片。周四，早上一片。",
            weeklySpeech(card(day(), day(WeeklyCell(note = "已分")), day()), dates.take(3)))
    }

    @Test fun distinctReminderTimesStaySeparate() {
        fun dose(index: Int, time: String) = WeeklyCell(1.0, occurrence = MedicationOccurrence(
            "id$index", "id", "r", "rev", dates[index], "morning", 1, time, emptyList(), 1.0, "片", "log$index"
        ))
        val card = card(day(dose(0, "08:00")), day(dose(1, "09:00")))
        assertEquals("示例，周二，早上一片。周三，早上一片。", weeklySpeech(card, dates.take(2)))
    }

    @Test fun cutoffDoesNotReadDeferredDosesAsInstructions() {
        val card = card(day(evening = one), day(evening = one))
        val text = "示例，周二，早上一片，晚上一片。周三，早上一片，晚上待补。"
        assertEquals(text, weeklySpeech(card, dates.take(2), 4))
        assertEquals(text, weeklySpeech(card.copy(remaining = 3.0), dates.take(2), 99))
        assertEquals("示例，本盒暂不分。", weeklySpeech(card, dates.take(2), -1))
        assertEquals("示例，本盒待补。", weeklySpeech(card.copy(remaining = 0.0), dates.take(2)))
    }
}
