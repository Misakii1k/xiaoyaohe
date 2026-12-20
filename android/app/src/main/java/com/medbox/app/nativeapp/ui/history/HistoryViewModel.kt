package com.medbox.app.nativeapp.ui.history

import androidx.lifecycle.ViewModel
import androidx.lifecycle.ViewModelProvider
import androidx.lifecycle.viewModelScope
import com.medbox.app.nativeapp.NativeAppContainer
import com.medbox.app.nativeapp.data.entity.IntakeLogEntity
import com.medbox.app.nativeapp.data.entity.InventoryOperationEntity
import com.medbox.app.nativeapp.data.entity.MedicationEntity
import com.medbox.app.nativeapp.data.entity.ReminderPeriodEntity
import com.medbox.app.nativeapp.data.entity.ReminderRuleEntity
import com.medbox.app.nativeapp.data.entity.ScheduleRevisionEntity
import com.medbox.app.nativeapp.domain.intake.IntakeUndoToken
import com.medbox.app.nativeapp.domain.intake.IntakeUseCases
import com.medbox.app.nativeapp.domain.schedule.MedicationOccurrence
import com.medbox.app.nativeapp.domain.schedule.MedicationScheduleEngine
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.flow.MutableSharedFlow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asSharedFlow
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.flatMapLatest
import kotlinx.coroutines.flow.stateIn
import kotlinx.coroutines.launch
import java.time.ZoneId

enum class HistoryRangePreset(val days: Int, val label: String) {
    Days7(7, "近 7 天"),
    Days30(30, "近 30 天"),
    Days90(90, "近 90 天")
}

enum class HistoryStatusFilter(val label: String) {
    All("全部"),
    Taken("已服"),
    Skipped("跳过"),
    Missed("漏服")
}

enum class HistoryItemStatus {
    Taken,
    Skipped,
    Missed,
    Pending
}

data class HistoryDaySummaryUi(
    val localDate: String,
    val monthDayLabel: String,
    val weekdayLabel: String,
    val totalCount: Int,
    val takenCount: Int,
    val skippedCount: Int,
    val missedCount: Int,
    val hasSortingRecord: Boolean,
    val isSelected: Boolean,
    val isEditable: Boolean
)

data class HistoryOccurrenceRowUi(
    val occurrence: MedicationOccurrence,
    val medName: String,
    val slotLabel: String,
    val doseLabel: String,
    val status: HistoryItemStatus,
    val actedAtMillis: Long?,
    val editable: Boolean
)

data class HistorySortRecordRowUi(
    val operationId: String,
    val medName: String,
    val deltaText: String,
    val note: String,
    val timestamp: Long
)

data class HistoryUiState(
    val loading: Boolean = true,
    val todayDate: String = "",
    val rangePreset: HistoryRangePreset = HistoryRangePreset.Days30,
    val statusFilter: HistoryStatusFilter = HistoryStatusFilter.All,
    val filterMedId: String? = null,
    val availableMeds: List<Pair<String, String>> = emptyList(),
    val selectedDate: String = "",
    val calendarDays: List<HistoryDaySummaryUi> = emptyList(),
    val selectedDayItems: List<HistoryOccurrenceRowUi> = emptyList(),
    val selectedDaySortOps: List<HistorySortRecordRowUi> = emptyList(),
    val rangeTotal: Int = 0,
    val rangeTaken: Int = 0,
    val rangeSkipped: Int = 0,
    val rangeMissed: Int = 0,
    val adherencePercent: Int = 0,
    val busy: Boolean = false
)

sealed interface HistoryEvent {
    data class ShowMessage(val message: String) : HistoryEvent
}

@OptIn(ExperimentalCoroutinesApi::class)
class HistoryViewModel(
    private val container: NativeAppContainer,
    private val clock: () -> Long = { System.currentTimeMillis() },
    private val zoneProvider: () -> ZoneId = { ZoneId.systemDefault() }
) : ViewModel() {

    private val rangePresetFlow = MutableStateFlow(HistoryRangePreset.Days30)
    private val statusFilterFlow = MutableStateFlow(HistoryStatusFilter.All)
    private val filterMedIdFlow = MutableStateFlow<String?>(null)
    private val selectedDateFlow = MutableStateFlow(MedicationScheduleEngine.toLocalDate(clock(), zoneProvider()))
    private val busyFlow = MutableStateFlow(false)

    private val _events = MutableSharedFlow<HistoryEvent>(extraBufferCapacity = 8)
    val events = _events.asSharedFlow()

    private val logsInRangeFlow = rangePresetFlow.flatMapLatest { preset ->
        val zone = zoneProvider()
        val today = MedicationScheduleEngine.toLocalDate(clock(), zone)
        val startDate = MedicationScheduleEngine.addLocalDays(today, -(preset.days - 1).toLong())
        val (startMillis, _) = MedicationScheduleEngine.localDayBounds(startDate, zone)
        val (_, endMillis) = MedicationScheduleEngine.localDayBounds(today, zone)
        container.intakeAndInventoryRepository.observeIntakeLogs(startMillis, endMillis)
    }

    private val dataFlow = combine(
        container.medicationRepository.observeActiveMedications(),
        container.medicationRepository.observeActiveRules(),
        container.medicationRepository.observeScheduleRevisions(),
        container.medicationRepository.observeReminderPeriods(),
        logsInRangeFlow
    ) { meds, rules, revisions, periods, logs ->
        HistoryRepoBundle(meds, rules, revisions, periods, logs)
    }

    private val controlsFlow = combine(
        rangePresetFlow,
        statusFilterFlow,
        filterMedIdFlow,
        selectedDateFlow,
        busyFlow
    ) { range, status, medId, selectedDate, busy ->
        HistoryControls(range, status, medId, selectedDate, busy)
    }

    val uiState: StateFlow<HistoryUiState> = combine(
        dataFlow,
        container.intakeAndInventoryRepository.observeInventoryOperations(),
        controlsFlow
    ) { bundle, invOps, controls ->
        buildUiState(bundle, invOps, controls)
    }.stateIn(
        scope = viewModelScope,
        started = SharingStarted.WhileSubscribed(5_000),
        initialValue = HistoryUiState(loading = true)
    )

    fun selectRange(preset: HistoryRangePreset) {
        rangePresetFlow.value = preset
    }

    fun selectStatusFilter(filter: HistoryStatusFilter) {
        statusFilterFlow.value = filter
    }

    fun selectMedFilter(medId: String?) {
        filterMedIdFlow.value = medId
    }

    fun selectDate(localDate: String) {
        if (MedicationScheduleEngine.isLocalDate(localDate)) {
            selectedDateFlow.value = localDate
        }
    }

    fun correctOccurrence(row: HistoryOccurrenceRowUi, action: String) {
        if (!row.editable) {
            _events.tryEmit(HistoryEvent.ShowMessage("超过 ${HISTORY_EDIT_WINDOW_DAYS} 天的历史记录为只读"))
            return
        }
        viewModelScope.launch {
            busyFlow.value = true
            try {
                val now = clock()
                when (action) {
                    "taken" -> {
                        container.intakeUseCases.confirmOccurrence(row.occurrence, now)
                        _events.emit(HistoryEvent.ShowMessage("已补记「${row.medName}」为已服"))
                    }
                    "skipped" -> {
                        container.intakeUseCases.skipOccurrence(row.occurrence, now)
                        _events.emit(HistoryEvent.ShowMessage("已将「${row.medName}」标记为跳过"))
                    }
                    "clear" -> {
                        val token = IntakeUndoToken(
                            occurrenceId = row.occurrence.id,
                            legacyLogId = row.occurrence.legacyLogId,
                            medId = row.occurrence.medId,
                            localDate = row.occurrence.localDate,
                            slot = row.occurrence.slot,
                            createdAt = now,
                            expiresAt = now + IntakeUseCases.UNDO_WINDOW_MS
                        )
                        container.intakeUseCases.undoOccurrence(token, nowMillis = now, enforceWindow = false)
                        _events.emit(HistoryEvent.ShowMessage("已清除「${row.medName}」的打卡状态"))
                    }
                }
            } catch (err: Throwable) {
                _events.emit(HistoryEvent.ShowMessage(err.message ?: "记录修正失败"))
            } finally {
                busyFlow.value = false
            }
        }
    }

    private fun buildUiState(
        bundle: HistoryRepoBundle,
        invOps: List<InventoryOperationEntity>,
        controls: HistoryControls
    ): HistoryUiState {
        val now = clock()
        val zone = zoneProvider()
        val today = MedicationScheduleEngine.toLocalDate(now, zone)
        val startDate = MedicationScheduleEngine.addLocalDays(today, -(controls.range.days - 1).toLong())
        val medsById = bundle.meds.associateBy { it.id }
        val periodsBySlot = bundle.periods.associateBy { it.slot }

        val revisions = MedicationScheduleEngine.resolveEffectiveRevisions(
            meds = bundle.meds,
            rules = bundle.rules,
            storedRevisions = bundle.revisions,
            today = today,
            zoneId = zone
        )
        val allOccurrences = MedicationScheduleEngine.generateOccurrences(revisions, startDate, today, zone)
            .filter { occ -> controls.medId == null || occ.medId == controls.medId }

        val sortOpsByDate = invOps
            .filter { it.source == "wizard" }
            .groupBy { MedicationScheduleEngine.toLocalDate(it.timestamp, zone) }

        val occurrencesByDate = allOccurrences.groupBy { it.localDate }

        var rangeTotal = 0
        var rangeTaken = 0
        var rangeSkipped = 0
        var rangeMissed = 0

        val weekdayNames = listOf("日", "一", "二", "三", "四", "五", "六")
        val calendarDays = mutableListOf<HistoryDaySummaryUi>()
        val selectedDate = if (controls.selectedDate in startDate..today) controls.selectedDate else today

        // Build newest-first or chronological calendar strip (chronological oldest -> today, scrolled cleanly)
        for (offset in (controls.range.days - 1) downTo 0) {
            val date = MedicationScheduleEngine.addLocalDays(today, -offset.toLong())
            val dayOccs = occurrencesByDate[date].orEmpty()
            var taken = 0
            var skipped = 0
            var missed = 0
            for (occ in dayOccs) {
                val log = MedicationScheduleEngine.findLogForOccurrence(occ, bundle.logs)
                when {
                    log?.status == "taken" -> taken++
                    log?.status == "skipped" -> skipped++
                    date < today || occ.dueAt < now - 60 * 60_000L -> missed++
                }
            }
            rangeTotal += dayOccs.size
            rangeTaken += taken
            rangeSkipped += skipped
            rangeMissed += missed

            val ageDays = MedicationScheduleEngine.calendarDaysBetween(date, today)
            val dow = MedicationScheduleEngine.localDateDayOfWeek(date)
            calendarDays.add(
                HistoryDaySummaryUi(
                    localDate = date,
                    monthDayLabel = "${date.substring(5, 7).trimStart('0')}/${date.substring(8, 10).trimStart('0')}",
                    weekdayLabel = weekdayNames[dow.coerceIn(0, 6)],
                    totalCount = dayOccs.size,
                    takenCount = taken,
                    skippedCount = skipped,
                    missedCount = missed,
                    hasSortingRecord = !sortOpsByDate[date].isNullOrEmpty(),
                    isSelected = date == selectedDate,
                    isEditable = ageDays in 0 until HISTORY_EDIT_WINDOW_DAYS
                )
            )
        }

        val selectedAge = MedicationScheduleEngine.calendarDaysBetween(selectedDate, today)
        val selectedEditable = selectedAge in 0 until HISTORY_EDIT_WINDOW_DAYS

        val selectedDayItems = occurrencesByDate[selectedDate].orEmpty()
            .sortedBy { it.dueAt }
            .mapNotNull { occ ->
                val med = medsById[occ.medId] ?: return@mapNotNull null
                val log = MedicationScheduleEngine.findLogForOccurrence(occ, bundle.logs)
                val status = when {
                    log?.status == "taken" -> HistoryItemStatus.Taken
                    log?.status == "skipped" -> HistoryItemStatus.Skipped
                    selectedDate < today || occ.dueAt < now - 60 * 60_000L -> HistoryItemStatus.Missed
                    else -> HistoryItemStatus.Pending
                }
                val filterMatch = when (controls.status) {
                    HistoryStatusFilter.All -> true
                    HistoryStatusFilter.Taken -> status == HistoryItemStatus.Taken
                    HistoryStatusFilter.Skipped -> status == HistoryItemStatus.Skipped
                    HistoryStatusFilter.Missed -> status == HistoryItemStatus.Missed
                }
                if (!filterMatch) return@mapNotNull null
                val doseLabel = when {
                    occ.doseQuantity != null && !occ.doseUnit.isNullOrBlank() -> "${formatNum(occ.doseQuantity)}${occ.doseUnit}"
                    med.amountPerDose.isNotBlank() -> med.amountPerDose
                    else -> "按医嘱"
                }
                HistoryOccurrenceRowUi(
                    occurrence = occ,
                    medName = med.name,
                    slotLabel = resolveSlotLabel(occ.slot, periodsBySlot[occ.slot]?.name),
                    doseLabel = doseLabel,
                    status = status,
                    actedAtMillis = log?.actedAt,
                    editable = selectedEditable
                )
            }

        val selectedSortOps = sortOpsByDate[selectedDate].orEmpty()
            .filter { op -> controls.medId == null || op.medId == controls.medId }
            .map { op ->
                HistorySortRecordRowUi(
                    operationId = op.id,
                    medName = medsById[op.medId]?.name ?: "已移出药品",
                    deltaText = "${formatNum(op.delta)}${op.unit}",
                    note = op.note?.ifBlank { null } ?: "分药预扣记录",
                    timestamp = op.timestamp
                )
            }

        val adherencePercent = if (rangeTotal > 0) ((rangeTaken * 100.0) / rangeTotal).toInt().coerceIn(0, 100) else 0

        return HistoryUiState(
            loading = false,
            todayDate = today,
            rangePreset = controls.range,
            statusFilter = controls.status,
            filterMedId = controls.medId,
            availableMeds = bundle.meds.map { it.id to it.name },
            selectedDate = selectedDate,
            calendarDays = calendarDays.reversed(), // newest date first for immediate reach on narrow screens
            selectedDayItems = selectedDayItems,
            selectedDaySortOps = selectedSortOps,
            rangeTotal = rangeTotal,
            rangeTaken = rangeTaken,
            rangeSkipped = rangeSkipped,
            rangeMissed = rangeMissed,
            adherencePercent = adherencePercent,
            busy = controls.busy
        )
    }

    private fun resolveSlotLabel(slot: String, custom: String?): String = when (slot) {
        "morning" -> custom?.takeIf { it.isNotBlank() } ?: "早上"
        "noon" -> custom?.takeIf { it.isNotBlank() } ?: "中午"
        "evening" -> custom?.takeIf { it.isNotBlank() } ?: "晚上"
        "bedtime" -> custom?.takeIf { it.isNotBlank() } ?: "睡前"
        else -> custom?.takeIf { it.isNotBlank() } ?: "自定义"
    }

    private fun formatNum(v: Double): String =
        if (v % 1.0 == 0.0) v.toInt().toString()
        else v.toBigDecimal().stripTrailingZeros().toPlainString()

    private data class HistoryRepoBundle(
        val meds: List<MedicationEntity>,
        val rules: List<ReminderRuleEntity>,
        val revisions: List<ScheduleRevisionEntity>,
        val periods: List<ReminderPeriodEntity>,
        val logs: List<IntakeLogEntity>
    )

    private data class HistoryControls(
        val range: HistoryRangePreset,
        val status: HistoryStatusFilter,
        val medId: String?,
        val selectedDate: String,
        val busy: Boolean
    )

    companion object {
        const val HISTORY_EDIT_WINDOW_DAYS = 90L

        fun factory(container: NativeAppContainer): ViewModelProvider.Factory =
            object : ViewModelProvider.Factory {
                @Suppress("UNCHECKED_CAST")
                override fun <T : ViewModel> create(modelClass: Class<T>): T {
                    return HistoryViewModel(container) as T
                }
            }
    }
}
