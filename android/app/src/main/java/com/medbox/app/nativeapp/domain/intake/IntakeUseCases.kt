package com.medbox.app.nativeapp.domain.intake

import com.medbox.app.nativeapp.data.repository.ConfirmIntakeResult
import com.medbox.app.nativeapp.data.repository.IntakeAndInventoryRepository
import com.medbox.app.nativeapp.data.repository.OccurrenceTarget
import com.medbox.app.nativeapp.data.repository.UndoIntakeResult
import com.medbox.app.nativeapp.domain.schedule.MedicationOccurrence
import com.medbox.app.nativeapp.platform.reminders.AlarmScheduler

data class IntakeUndoToken(
    val occurrenceId: String,
    val legacyLogId: String,
    val medId: String,
    val localDate: String,
    val slot: String,
    val createdAt: Long,
    val expiresAt: Long
)

data class ConfirmOccurrenceOutcome(
    val result: ConfirmIntakeResult,
    val undoToken: IntakeUndoToken,
    val notificationCancelled: Boolean
)

/**
 * Coordinates atomic Room intake transactions with exact system alarm / notification cancellation
 * and 5-second undo window restoration (shared by Today UI, AI inline cards, and alarm actions).
 */
class IntakeUseCases(
    private val intakeRepo: IntakeAndInventoryRepository,
    private val alarmScheduler: AlarmScheduler
) {
    suspend fun confirmOccurrence(
        occurrence: MedicationOccurrence,
        nowMillis: Long = System.currentTimeMillis(),
        rescheduleRemaining: Boolean = true
    ): ConfirmOccurrenceOutcome {
        val result = intakeRepo.confirmIntake(occurrence.toTarget(), nowMillis)
        alarmScheduler.cancelGroupReminder(occurrence.localDate, occurrence.slot)
        if (rescheduleRemaining) {
            alarmScheduler.reconcileFromDatabase(nowMillis)
        }
        val token = IntakeUndoToken(
            occurrenceId = occurrence.id,
            legacyLogId = occurrence.legacyLogId,
            medId = occurrence.medId,
            localDate = occurrence.localDate,
            slot = occurrence.slot,
            createdAt = nowMillis,
            expiresAt = nowMillis + UNDO_WINDOW_MS
        )
        return ConfirmOccurrenceOutcome(
            result = result,
            undoToken = token,
            notificationCancelled = true
        )
    }

    suspend fun confirmSlotGroup(
        occurrences: List<MedicationOccurrence>,
        nowMillis: Long = System.currentTimeMillis()
    ): List<ConfirmOccurrenceOutcome> {
        if (occurrences.isEmpty()) return emptyList()
        val outcomes = mutableListOf<ConfirmOccurrenceOutcome>()
        for (occ in occurrences) {
            val result = intakeRepo.confirmIntake(occ.toTarget(), nowMillis)
            val token = IntakeUndoToken(
                occurrenceId = occ.id,
                legacyLogId = occ.legacyLogId,
                medId = occ.medId,
                localDate = occ.localDate,
                slot = occ.slot,
                createdAt = nowMillis,
                expiresAt = nowMillis + UNDO_WINDOW_MS
            )
            outcomes.add(ConfirmOccurrenceOutcome(result, token, notificationCancelled = true))
        }
        occurrences.map { it.localDate to it.slot }.distinct().forEach { (date, slot) ->
            alarmScheduler.cancelGroupReminder(date, slot)
        }
        alarmScheduler.reconcileFromDatabase(nowMillis)
        return outcomes
    }

    suspend fun skipOccurrence(
        occurrence: MedicationOccurrence,
        nowMillis: Long = System.currentTimeMillis()
    ) {
        intakeRepo.skipIntake(occurrence.toTarget(), nowMillis)
        alarmScheduler.cancelGroupReminder(occurrence.localDate, occurrence.slot)
        alarmScheduler.reconcileFromDatabase(nowMillis)
    }

    /**
     * Restores original intake log & stock state within the undo flow while strictly respecting
     * the non-rollback contract for sorting pre-deducted records, then re-reconciles future alarms.
     */
    suspend fun undoOccurrence(
        token: IntakeUndoToken,
        nowMillis: Long = System.currentTimeMillis(),
        enforceWindow: Boolean = false
    ): UndoIntakeResult {
        if (enforceWindow && nowMillis > token.expiresAt) {
            return UndoIntakeResult(
                restoredStock = false,
                undoOperation = null,
                revertedFromPreDeducted = false
            )
        }
        val undoResult = intakeRepo.undoIntake(token.occurrenceId, token.legacyLogId, nowMillis)
        alarmScheduler.reconcileFromDatabase(nowMillis)
        return undoResult
    }

    private fun MedicationOccurrence.toTarget() = OccurrenceTarget(
        occurrenceId = id,
        legacyLogId = legacyLogId,
        medId = medId,
        sourceRuleId = sourceRuleId,
        scheduleRevisionId = scheduleRevisionId,
        slot = slot,
        localDate = localDate,
        dueAt = dueAt
    )

    companion object {
        const val UNDO_WINDOW_MS = 5_000L
    }
}
