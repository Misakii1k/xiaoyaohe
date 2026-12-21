package com.medbox.app.nativeapp.domain

import com.medbox.app.nativeapp.data.entity.IntakeLogEntity
import com.medbox.app.nativeapp.data.entity.MedicationEntity
import com.medbox.app.nativeapp.data.entity.MedicationInventoryData
import com.medbox.app.nativeapp.data.entity.ReminderPeriodEntity
import com.medbox.app.nativeapp.data.entity.ReminderRuleEntity
import com.medbox.app.nativeapp.data.entity.ScheduleRevisionEntity
import com.medbox.app.nativeapp.data.preferences.InventoryDeductionMode
import com.medbox.app.nativeapp.data.repository.InventoryUnitRules
import com.medbox.app.nativeapp.data.repository.MedboxJson
import com.medbox.app.nativeapp.data.repository.PreDeductionOccurrenceItem
import com.medbox.app.nativeapp.data.repository.SortingLedger
import com.medbox.app.nativeapp.domain.inventory.InventoryDomainService
import com.medbox.app.nativeapp.domain.inventory.StockHealthStatus
import com.medbox.app.nativeapp.domain.schedule.MedicationScheduleEngine
import com.medbox.app.nativeapp.domain.schedule.ReminderPlanBuilder
import com.medbox.app.nativeapp.platform.reminders.PendingAlarmActionReplayer
import kotlinx.serialization.encodeToString
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.time.LocalDateTime
import java.time.ZoneId

/**
 * 1:1 parity reference tests locking Kotlin schedule & inventory calculations against
 * `tests/medicationSchedule.test.ts` + DST/timezone + historical revision + reminder plan rules.
 */
class ScheduleAndInventoryParityTest {

    private val shanghai = ZoneId.of("Asia/Shanghai")
    private val newYork = ZoneId.of("America/New_York")

    private fun med(
        id: String = "med-1",
        name: String = "测试药",
        amountPerDose: String = "1片",
        doseQuantity: Double? = null,
        doseUnit: String? = null,
        daysOfWeekJson: String = "[]",
        inventory: MedicationInventoryData? = null,
        expiryLocalDate: String? = null,
        createdAt: Long = 1L
    ) = MedicationEntity(
        id = id,
        name = name,
        amountPerDose = amountPerDose,
        doseQuantity = doseQuantity,
        doseUnit = doseUnit,
        slotsJson = """["morning"]""",
        daysOfWeekJson = daysOfWeekJson,
        inventoryJson = inventory?.let { MedboxJson.encodeToString(it) },
        expiryLocalDate = expiryLocalDate,
        createdAt = createdAt,
        updatedAt = 1L
    )

    private fun rule(
        id: String = "rule-1",
        medId: String = "med-1",
        slot: String = "morning",
        time: String = "08:00",
        daysOfWeekJson: String = "[]",
        cycleActiveDays: Int? = null,
        cycleRestDays: Int? = null,
        cycleStartDate: String? = null,
        enabled: Boolean = true
    ) = ReminderRuleEntity(
        id = id,
        medId = medId,
        slot = slot,
        time = time,
        daysOfWeekJson = daysOfWeekJson,
        cycleActiveDays = cycleActiveDays,
        cycleRestDays = cycleRestDays,
        cycleStartDate = cycleStartDate,
        enabled = enabled,
        createdAt = 100L,
        updatedAt = 100L
    )

    @Test
    fun generatesStableRevisionAndOccurrenceIdsAndLegacyLogKey() {
        val m = med(doseQuantity = 1.5, doseUnit = "片")
        val r = rule()
        val first = MedicationScheduleEngine.createScheduleRevision(m, r, effectiveDate = "2026-07-01", createdAt = 123L, zoneId = shanghai)
        val second = MedicationScheduleEngine.createScheduleRevision(m, r, effectiveDate = "2026-07-01", createdAt = 123L, zoneId = shanghai)
        val occ1 = MedicationScheduleEngine.generateOccurrences(listOf(first), "2026-07-01", "2026-07-01", shanghai)[0]
        val occ2 = MedicationScheduleEngine.generateOccurrences(listOf(second), "2026-07-01", "2026-07-01", shanghai)[0]

        assertEquals(first.id, second.id)
        assertEquals("occurrence:rule-1:2026-07-01", occ1.id)
        assertEquals(occ1.id, occ2.id)
        assertEquals("rule-1_20260701", occ1.legacyLogId)

        // Legacy log lookup without occurrenceId must still match via legacyLogId
        val legacyLog = IntakeLogEntity(
            id = "rule-1_20260701",
            occurrenceId = null,
            medId = "med-1",
            slot = "morning",
            dueAt = occ1.dueAt,
            status = "taken",
            updatedAt = 500L
        )
        assertEquals(legacyLog.id, MedicationScheduleEngine.findLogForOccurrence(occ1, listOf(legacyLog))?.id)
    }

    @Test
    fun cycleUsesLocalCalendarDaysAcrossDstAndFlagsMissingCycleStart() {
        val createdAt = LocalDateTime.of(2026, 7, 13, 15, 45).atZone(shanghai).toInstant().toEpochMilli()
        val rev = MedicationScheduleEngine.createScheduleRevision(
            med = med(createdAt = createdAt),
            rule = rule(cycleActiveDays = 1, cycleRestDays = 1),
            effectiveDate = "2026-07-13",
            createdAt = 123L,
            zoneId = shanghai
        )
        assertEquals("2026-07-13", rev.cycleStartDate)
        assertFalse(MedicationScheduleEngine.projectScheduleDate(listOf(rev), "2026-07-13", shanghai)[0].isRest)
        val rest = MedicationScheduleEngine.projectScheduleDate(listOf(rev), "2026-07-14", shanghai)[0]
        assertTrue(rest.isRest)
        assertNull(rest.occurrence)

        // Missing cycle start on legacy record -> flagged & NOT treated as rest day
        val missingStartRev = MedicationScheduleEngine.createScheduleRevision(
            med = med(createdAt = 0L),
            rule = rule(cycleActiveDays = 1, cycleRestDays = 1),
            effectiveDate = "2026-07-13",
            createdAt = 123L,
            zoneId = shanghai
        )
        assertTrue("cycle-start-missing" in missingStartRev.reviewFlags)
        assertFalse(MedicationScheduleEngine.projectScheduleDate(listOf(missingStartRev), "2026-07-14", shanghai)[0].isRest)

        // DST transition (2026-03-08 spring forward in America/New_York is a 23-hour day):
        // calendarDaysBetween must still equal 1 day and 08:00 wall-clock must stay 08:00 local.
        val dstRev = MedicationScheduleEngine.createScheduleRevision(
            med = med(),
            rule = rule(time = "08:00", cycleActiveDays = 1, cycleRestDays = 1, cycleStartDate = "2026-03-07"),
            effectiveDate = "2026-03-07",
            createdAt = 1L,
            zoneId = newYork
        )
        assertEquals(1L, MedicationScheduleEngine.calendarDaysBetween("2026-03-07", "2026-03-08"))
        assertTrue(MedicationScheduleEngine.projectScheduleDate(listOf(dstRev), "2026-03-08", newYork)[0].isRest)
        val march9 = MedicationScheduleEngine.projectScheduleDate(listOf(dstRev), "2026-03-09", newYork)[0]
        assertFalse(march9.isRest)
        val march9Local = java.time.Instant.ofEpochMilli(march9.dueAt).atZone(newYork).toLocalTime()
        assertEquals(8, march9Local.hour)
        assertEquals(0, march9Local.minute)
    }

    @Test
    fun historicalScheduleRevisionsDoNotRewritePastDatesAndAdherenceMatchesTs() {
        val m = med()
        val oldRev = MedicationScheduleEngine.createScheduleRevision(
            med = m,
            rule = rule(time = "08:00"),
            effectiveDate = "2026-07-07",
            createdAt = 100L,
            zoneId = shanghai
        )
        val newRev = MedicationScheduleEngine.createScheduleRevision(
            med = m,
            rule = rule(time = "09:30"),
            effectiveDate = "2026-07-12",
            createdAt = 200L,
            zoneId = shanghai
        )
        val occs = MedicationScheduleEngine.generateOccurrences(listOf(oldRev, newRev), "2026-07-07", "2026-07-13", shanghai)
        assertEquals(7, occs.size)
        assertEquals("08:00", occs.first { it.localDate == "2026-07-11" }.timeLocal)
        assertEquals("09:30", occs.first { it.localDate == "2026-07-12" }.timeLocal)

        val logs = listOf(
            IntakeLogEntity(id = occs[5].id, occurrenceId = occs[5].id, medId = "med-1", slot = "morning", dueAt = occs[5].dueAt, status = "skipped", updatedAt = 1L),
            IntakeLogEntity(id = occs[6].id, occurrenceId = occs[6].id, medId = "med-1", slot = "morning", dueAt = occs[6].dueAt, status = "taken", updatedAt = 1L)
        )
        val now = LocalDateTime.of(2026, 7, 13, 12, 0).atZone(shanghai).toInstant().toEpochMilli()
        val summary = MedicationScheduleEngine.calculateAdherence(occs, logs, now)
        assertEquals(7, summary.due)
        assertEquals(1, summary.taken)
        assertEquals(1, summary.skipped)
        assertEquals(5, summary.missed)
        assertEquals(2, summary.handled)
        assertEquals(1.0 / 7.0, summary.adherenceRate, 1e-6)
        assertEquals(2.0 / 7.0, summary.handledRate, 1e-6)

        // Early eligibility window (20 minutes before due)
        val early = MedicationScheduleEngine.createScheduleRevision(m, rule(id = "r8", time = "08:00"), "2026-07-13", 1L, zoneId = shanghai)
        val late = MedicationScheduleEngine.createScheduleRevision(m, rule(id = "r11", time = "11:00"), "2026-07-13", 1L, zoneId = shanghai)
        val dayOccs = MedicationScheduleEngine.generateOccurrences(listOf(early, late), "2026-07-13", "2026-07-13", shanghai)
        val at740 = LocalDateTime.of(2026, 7, 13, 7, 40).atZone(shanghai).toInstant().toEpochMilli()
        assertTrue(MedicationScheduleEngine.isOccurrenceEligible(dayOccs[0], at740))
        assertFalse(MedicationScheduleEngine.isOccurrenceEligible(dayOccs[1], at740))
    }

    @Test
    fun lockScreenActionsPreserveTheSelectedDoseAndDoNotConfirmSiblingRows() {
        val meds = listOf(med("m1"), med("m2", doseQuantity = 1.5, doseUnit = "片"))
        val revisions = meds.map {
            MedicationScheduleEngine.createScheduleRevision(
                it, rule("rule:${it.id}", it.id), "2026-07-13", 1L, zoneId = shanghai
            )
        }
        val now = LocalDateTime.of(2026, 7, 13, 7, 0).atZone(shanghai).toInstant().toEpochMilli()
        val alarm = ReminderPlanBuilder.buildPlan(
            meds = meds, revisions = revisions, logs = emptyList(), periods = emptyList(),
            nowMillis = now, horizonDays = 1, zoneId = shanghai
        ).first()
        val data = alarm.toAlarmPayloadJson().getJSONObject("data")
        val replayer = PendingAlarmActionReplayer
        assertEquals("all_taken", replayer.normalizeAction("all-taken"))
        assertEquals("all_skipped", replayer.normalizeAction("all-skipped"))
        assertEquals(2, replayer.extractOccurrences(data, now, shanghai).size)
        val expected = alarm.members.single { it.medId == "m2" }.occurrence!!
        data.put("occurrenceId", expected.id)
        val actual = replayer.extractOccurrences(data, now, shanghai).single()
        assertEquals(expected, actual)
        data.put("occurrenceId", "unknown")
        assertTrue(replayer.extractOccurrences(data, now, shanghai).isEmpty())
    }

    @Test
    fun reminderPlanAggregatesGroupsRespectsDisabledPeriodsExtraTimesAndRepeatCap() {
        val m = med(id = "m1", name = "降压药", doseQuantity = 1.0, doseUnit = "片")
        val rMorning = rule(id = "r-m", medId = "m1", slot = "morning", time = "08:00")
        val rNoon = rule(id = "r-n", medId = "m1", slot = "noon", time = "12:00")
        val revs = listOf(
            MedicationScheduleEngine.createScheduleRevision(m, rMorning, "2026-07-13", 1L, zoneId = shanghai),
            MedicationScheduleEngine.createScheduleRevision(m, rNoon, "2026-07-13", 1L, zoneId = shanghai)
        )
        val periods = listOf(
            ReminderPeriodEntity(
                slot = "morning", name = "早上", isCustom = false, enabled = true, time = "08:00",
                extraTimesJson = """["08:30"]""", mode = "fullscreen-short",
                escalateJson = """{"repeatMinutes":10,"maxRepeats":99}""", updatedAt = 1L
            ),
            ReminderPeriodEntity(
                slot = "noon", name = "中午", isCustom = false, enabled = false, time = "12:00", updatedAt = 1L
            )
        )
        val now = LocalDateTime.of(2026, 7, 13, 7, 0).atZone(shanghai).toInstant().toEpochMilli()
        val alarms = ReminderPlanBuilder.buildPlan(
            meds = listOf(m),
            revisions = revs,
            logs = emptyList(),
            periods = periods,
            nowMillis = now,
            horizonDays = 1,
            scanVerifyEnabled = true,
            scanVerifyToken = "medbox-unlock:abc",
            zoneId = shanghai
        )
        // Disabled noon slot is skipped; morning has primary 08:00 + extra 08:30, each 1 initial + 4 capped repeats = 10 alarms
        assertEquals(10, alarms.size)
        assertTrue(alarms.none { it.slot == "noon" })
        assertTrue(alarms.any { it.tag == "reminder-group:2026-07-13:morning" })
        assertTrue(alarms.any { it.tag == "reminder-group:2026-07-13:morning@0830" })
        assertTrue(alarms.any { it.reminderCount == 3 && it.title.startsWith("第 3 次提醒") })
        assertTrue(alarms.all { it.scanVerify && it.scanToken == "medbox-unlock:abc" })
    }

    @Test
    fun scheduledMonthCountsPrepaidAndReservedCompartmentsExactlyOnce() {
        val today = "2026-12-21"
        val inventory = MedicationInventoryData(32.0, "片", packageQuantity = 20.0)
        val m = med(doseQuantity = 2.0, doseUnit = "片", inventory = inventory)
        val week = (21..27).map { "2026-12-$it" }.associateWith { date ->
            listOf(PreDeductionOccurrenceItem("occurrence:rule-1:$date", "rule-1_${date.replace("-", "")}", 2.0))
        }
        for (mode in listOf(InventoryDeductionMode.Sort, InventoryDeductionMode.Intake)) {
            val change = SortingLedger.plan(m, inventory, week, mode, 1L, today, emptyList())
            val taken = IntakeLogEntity(
                id = "rule-1_20261221", medId = m.id, slot = "morning", status = "taken",
                dueAt = 1L, updatedAt = 1L
            )
            for (logs in listOf(emptyList(), listOf(taken))) {
                val consumed = if (logs.isNotEmpty() && mode == InventoryDeductionMode.Intake) 2.0 else 0.0
                val balance = inventory.copy(remaining = 32.0 - change.deduction - consumed)
                val current = m.copy(inventoryJson = MedboxJson.encodeToString(balance), preDeductionJson = change.json)
                val buy = InventoryDomainService.calculateScheduledRestockPlan(
                    listOf(current), listOf(rule()), emptyList(), logs, today, zoneId = shanghai
                ).needToBuy.single()
                assertEquals(28.0, buy.recommendedQuantity, 0.0)
                assertEquals(2, buy.recommendedPackages)
                assertEquals(16, buy.daysLeft)
            }
        }
    }

    @Test
    fun receiptRetainsStrengthAndRoundsOnlyTheDeficitToPacks() {
        val med = med(doseQuantity = 1.0, doseUnit = "片",
            inventory = MedicationInventoryData(12.0, "片", packageQuantity = 14.0, packageUnit = "盒"))
            .copy(dosageText = "10 mg")
        val plan = InventoryDomainService.calculateScheduledRestockPlan(
            listOf(med), listOf(rule()), emptyList(), emptyList(), "2026-12-21", 30, shanghai
        )
        val row = plan.needToBuy.single()
        assertEquals("10 mg", row.dosageText)
        assertEquals(14.0, row.packageQuantity!!, 0.0)
        assertEquals(18.0, row.recommendedQuantity, 0.0)
        assertEquals(2, row.recommendedPackages)
        assertTrue(com.medbox.app.nativeapp.domain.inventory.RestockReceiptRenderer.buildRestockShareText(plan).contains("10 mg"))
    }

    @Test
    fun scheduledMonthUsesExactDatesLogsAndExpiryCutoff() {
        val today = "2026-12-21"
        val m = med(doseQuantity = 1.5, doseUnit = "片", inventory = MedicationInventoryData(30.0, "片"),
            expiryLocalDate = "2026-12-23")
        val cycle = rule(cycleActiveDays = 1, cycleRestDays = 1, cycleStartDate = today)
        val skipped = IntakeLogEntity(
            id = "rule-1_20261225", medId = m.id, slot = "morning", status = "skipped", dueAt = 1L, updatedAt = 1L
        )
        // 21, 23 covered by valid stock, 25 skipped, 27 requires fresh stock.
        val buy = InventoryDomainService.calculateScheduledRestockPlan(
            listOf(m), listOf(cycle), emptyList(), listOf(skipped), today, 7, shanghai
        ).needToBuy.single()
        assertEquals(1.5, buy.recommendedQuantity, 0.0)
        assertEquals(6, buy.daysLeft)
        assertNull(buy.recommendedPackages)
    }

    @Test
    fun scheduledMonthHonorsDoseChangesAndStopsWithoutGuessingMissingDoses() {
        val m = med(doseQuantity = 1.0, doseUnit = "片", inventory = MedicationInventoryData(0.0, "片"))
        fun revision(day: Int, dose: Int, enabled: Boolean) = ScheduleRevisionEntity(
            id = "rev-$day", medId = m.id, sourceRuleId = "rule-1", effectiveDate = "2026-12-$day",
            createdAt = day.toLong(), slot = "morning", time = "08:00", enabled = enabled,
            doseJson = """{"quantity":$dose,"unit":"片"}""", snapshotJson = "{}"
        )
        val revisions = listOf(revision(21, 1, true), revision(23, 2, true), revision(25, 2, false))
        val buy = InventoryDomainService.calculateScheduledRestockPlan(
            listOf(m), listOf(rule()), revisions, emptyList(), "2026-12-21", 30, shanghai
        ).needToBuy.single()
        assertEquals(6.0, buy.recommendedQuantity, 0.0)
        val missing = InventoryDomainService.calculateScheduledRestockPlan(
            listOf(m.copy(doseQuantity = null)), listOf(rule()), emptyList(), emptyList(), "2026-12-21", 30, shanghai
        )
        assertTrue(missing.needToBuy.isEmpty())
        assertEquals(m.id, missing.uncalculated.single().medId)
    }

    @Test
    fun monthlyRestockUsesOnlyTheDeficitEvenWhenTheAlertThresholdIsHigh() {
        fun plan(remaining: Double, packageQuantity: Double? = 20.0) =
            InventoryDomainService.calculateRestockPlan(
                meds = listOf(med(
                    doseQuantity = 2.0, doseUnit = "片",
                    inventory = MedicationInventoryData(
                        remaining = remaining, unit = "片", packageQuantity = packageQuantity, lowThreshold = 100.0
                    )
                )),
                rules = listOf(rule()), today = "2026-07-13", includeShortfallForTargetDays = true
            )

        for (remaining in listOf(60.0, 65.0)) {
            val sufficient = plan(remaining)
            assertEquals(listOf("med-1"), sufficient.sufficientMedIds)
            assertTrue(sufficient.needToBuy.isEmpty())
        }
        val short = plan(32.0).needToBuy.single()
        assertEquals(StockHealthStatus.Low, short.status)
        assertEquals(28.0, short.recommendedQuantity, 1e-6)
        assertEquals(2, short.recommendedPackages)
        assertEquals(3, plan(0.0).needToBuy.single().recommendedPackages)
        assertEquals(2, plan(39.5).needToBuy.single().recommendedPackages)
        assertEquals(3, plan(57.9, 0.7).needToBuy.single().recommendedPackages)
        assertNull(plan(32.0, null).needToBuy.single().recommendedPackages)
    }

    @Test
    fun monthlyRestockCountsTheExpiryDayIndependentlyOfTheAlertWindow() {
        fun plan(expiry: String) = InventoryDomainService.calculateRestockPlan(
            meds = listOf(med(
                doseQuantity = 1.0, doseUnit = "片", expiryLocalDate = expiry,
                inventory = MedicationInventoryData(remaining = 60.0, unit = "片")
            )),
            rules = listOf(rule()), today = "2026-07-01", expiringDays = 7,
            includeShortfallForTargetDays = true
        )

        assertEquals(30.0, plan("2026-06-30").needToBuy.single().recommendedQuantity, 1e-6)
        assertEquals(29.0, plan("2026-07-01").needToBuy.single().recommendedQuantity, 1e-6)
        assertEquals(10.0, plan("2026-07-20").needToBuy.single().recommendedQuantity, 1e-6)
        assertTrue(plan("2026-07-30").needToBuy.isEmpty())
    }

    @Test
    fun inventoryDoseParsingConsumptionAndRestockPlanMatchTsRules() {
        assertEquals(1.5, InventoryDomainService.suggestStructuredDose("1.5片")!!.quantity, 1e-6)
        assertEquals(0.25, InventoryDomainService.suggestStructuredDose("0.25片")!!.quantity, 1e-6)
        assertEquals(1.5, InventoryDomainService.suggestStructuredDose("1片半")!!.quantity, 1e-6)
        assertEquals(0.5, InventoryDomainService.suggestStructuredDose("半片")!!.quantity, 1e-6)

        val cycleMed = med(id = "c1", doseQuantity = 1.5, doseUnit = "片")
        val cycleRule = rule(medId = "c1", cycleActiveDays = 1, cycleRestDays = 1)
        assertEquals(0.75, InventoryDomainService.estimateDailyConsumption(cycleMed, listOf(cycleRule)).first, 1e-6)

        val expiredMed = med(
            id = "e1", name = "过期药", doseQuantity = 1.0, doseUnit = "片",
            inventory = MedicationInventoryData(remaining = 20.0, unit = "片", packageQuantity = 10.0),
            expiryLocalDate = "2026-07-12"
        )
        val lowMed = med(
            id = "l1", name = "快吃完药", doseQuantity = 1.0, doseUnit = "片",
            inventory = MedicationInventoryData(remaining = 3.0, unit = "片", packageQuantity = 14.0, packageUnit = "瓶")
        )
        val plan = InventoryDomainService.calculateRestockPlan(
            meds = listOf(lowMed, expiredMed),
            rules = listOf(rule(id = "re", medId = "e1"), rule(id = "rl", medId = "l1")),
            today = "2026-07-13",
            targetDays = 30
        )
        assertEquals(2, plan.needToBuy.size)
        // Expired sorts strictly before Low
        assertEquals(StockHealthStatus.Expired, plan.needToBuy[0].status)
        assertEquals(30.0, plan.needToBuy[0].recommendedQuantity, 1e-6)
        assertEquals(3, plan.needToBuy[0].recommendedPackages)
        assertEquals(StockHealthStatus.Low, plan.needToBuy[1].status)
        assertEquals(27.0, plan.needToBuy[1].recommendedQuantity, 1e-6)
        assertEquals(2, plan.needToBuy[1].recommendedPackages)
        assertEquals("瓶", plan.needToBuy[1].packageUnit)
        assertFalse(InventoryUnitRules.isExpiredOn("2026-07-13", "2026-07-13"))
        assertTrue(InventoryUnitRules.isExpiredOn("2026-07-12", "2026-07-13"))
    }
}
