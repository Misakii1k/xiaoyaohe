package com.medbox.app.migration

import com.medbox.app.data.LegacyJsonParsers
import org.json.JSONObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.util.Calendar

class LegacyJsonParsersTest {

    @Test
    fun parseMedication_handlesModernAndLegacyFields() {
        val raw = JSONObject(
            """
            {
              "id": "med-1",
              "name": "氨氯地平片",
              "dosageText": "5mg/片",
              "amountPerDose": "1片",
              "slots": ["morning", "with_meal"],
              "mealRel": "after",
              "daysOfWeek": [],
              "reminderMode": "fullscreen-persistent",
              "inventory": {
                "remaining": 28,
                "unit": "片",
                "lowThreshold": 7
              },
              "expiryLocalDate": "2027-06-30",
              "notes": "早饭后服用",
              "updatedAt": 1730000000000,
              "deleted": false
            }
            """.trimIndent(),
        )

        val med = LegacyJsonParsers.parseMedication(raw)
        assertNotNull(med)
        med!!
        assertEquals("med-1", med.id)
        assertEquals("氨氯地平片", med.name)
        assertEquals(listOf("morning", "noon"), med.slots)
        assertEquals(listOf("with", "after"), med.mealRels)
        assertEquals("fullscreen-persistent", med.reminderMode)
        assertEquals(28.0, med.remaining!!, 0.001)
        assertEquals("片", med.inventoryUnit)
        assertEquals(7.0, med.lowThreshold!!, 0.001)
        assertEquals("2027-06-30", med.expiryLocalDate)
        assertFalse(med.deleted)
    }

    @Test
    fun buildTodayDoses_reflectsTakenLogAndSortsBySlot() {
        val medMorning = LegacyJsonParsers.parseMedication(
            JSONObject(
                """
                {
                  "id": "m1",
                  "name": "维生素D3",
                  "dosageText": "400IU",
                  "amountPerDose": "1粒",
                  "slots": ["morning"],
                  "mealRels": ["after"],
                  "daysOfWeek": [],
                  "updatedAt": 100
                }
                """.trimIndent(),
            ),
        )!!
        val medNight = LegacyJsonParsers.parseMedication(
            JSONObject(
                """
                {
                  "id": "m2",
                  "name": "阿托伐他汀",
                  "dosageText": "10mg",
                  "amountPerDose": "1片",
                  "slots": ["bedtime"],
                  "mealRels": [],
                  "daysOfWeek": [],
                  "updatedAt": 200
                }
                """.trimIndent(),
            ),
        )!!

        val ruleNight = LegacyJsonParsers.parseReminderRule(
            JSONObject("""{"id":"r2","medId":"m2","slot":"bedtime","timeLocal":"21:30","enabled":true}"""),
        )!!
        val ruleMorning = LegacyJsonParsers.parseReminderRule(
            JSONObject("""{"id":"r1","medId":"m1","slot":"morning","timeLocal":"08:00","enabled":true}"""),
        )!!

        val cal = Calendar.getInstance().apply {
            set(2026, Calendar.DECEMBER, 20, 9, 0, 0)
            set(Calendar.MILLISECOND, 0)
        }
        val dayStart = (cal.clone() as Calendar).apply {
            set(Calendar.HOUR_OF_DAY, 0)
            set(Calendar.MINUTE, 0)
            set(Calendar.SECOND, 0)
            set(Calendar.MILLISECOND, 0)
        }.timeInMillis

        val logMorning = LegacyJsonParsers.parseIntakeLog(
            JSONObject(
                """
                {
                  "id": "r1_20261220",
                  "medId": "m1",
                  "slot": "morning",
                  "dueAt": ${dayStart + 8 * 3600_000L},
                  "status": "taken",
                  "ackAt": ${dayStart + 8 * 3600_000L + 60_000L},
                  "updatedAt": ${dayStart + 8 * 3600_000L + 60_000L}
                }
                """.trimIndent(),
            ),
        )!!

        val doses = LegacyJsonParsers.buildTodayDoses(
            meds = listOf(medNight, medMorning),
            rules = listOf(ruleNight, ruleMorning),
            logs = listOf(logMorning),
            nowMs = cal.timeInMillis,
        )

        assertEquals(2, doses.size)
        assertEquals("morning", doses[0].slotKey)
        assertTrue(doses[0].taken)
        assertEquals("bedtime", doses[1].slotKey)
        assertFalse(doses[1].taken)
    }
}
