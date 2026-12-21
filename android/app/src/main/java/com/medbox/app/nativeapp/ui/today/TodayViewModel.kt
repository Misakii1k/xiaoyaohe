package com.medbox.app.nativeapp.ui.today

import androidx.lifecycle.ViewModel
import androidx.lifecycle.ViewModelProvider
import androidx.lifecycle.viewModelScope
import androidx.room.withTransaction
import com.medbox.app.nativeapp.ui.settings.needsTimeReview
import com.medbox.app.nativeapp.NativeAppContainer
import com.medbox.app.nativeapp.data.entity.IntakeLogEntity
import com.medbox.app.nativeapp.data.entity.MedicationEntity
import com.medbox.app.nativeapp.data.entity.ReminderPeriodEntity
import com.medbox.app.nativeapp.data.entity.ReminderRuleEntity
import com.medbox.app.nativeapp.data.entity.ScheduleRevisionEntity
import com.medbox.app.nativeapp.data.repository.IntakeAndInventoryRepository
import com.medbox.app.nativeapp.data.repository.InventoryUnitRules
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

enum class TodayDoseStatus {
    Pending,
    Taken,
    Skipped,
    Missed,
    Expired
}

data class TodayDoseItemUi(
    val occurrence: MedicationOccurrence,
    val medName: String,
    val dosageText: String,
    val doseLabel: String,
    val mealSummary: String,
    val stockSummary: String?,
    val isLowStock: Boolean,
    val status: TodayDoseStatus,
    val actedAtMillis: Long?,
    val preDeducted: Boolean,
    val photoPath: String? = null,
    val recordedAt: Long? = null
)

data class TodaySlotGroupUi(
    val slot: String,
    val label: String,
    val timeLabel: String,
    val items: List<TodayDoseItemUi>,
    val pendingCount: Int,
    val isNextFocus: Boolean,
    val allCompleted: Boolean,
    val reviewTime: Boolean = false
)

data class TodayDayPillUi(
    val localDate: String,
    val weekdayLabel: String,
    val dayOfMonth: String,
    val isToday: Boolean,
    val isSelected: Boolean
)

data class TodayUiState(
    val loading: Boolean = true,
    val hasAnyMedication: Boolean = false,
    val todayDate: String = "",
    val selectedDate: String = "",
    val isSelectedToday: Boolean = true,
    val weekDays: List<TodayDayPillUi> = emptyList(),
    val selectedSlotFilter: String? = null,
    val availableSlots: List<Pair<String, String>> = emptyList(),
    val slotCounts: Map<String, Int> = emptyMap(),
    val slotGroups: List<TodaySlotGroupUi> = emptyList(),
    val totalCount: Int = 0,
    val takenCount: Int = 0,
    val skippedCount: Int = 0,
    val pendingCount: Int = 0,
    val missedCount: Int = 0,
    val expiredCount: Int = 0,
    val busyOccurrenceIds: Set<String> = emptySet(),
    val errorMessage: String? = null
) {
    val allTaken: Boolean get() = totalCount > 0 && takenCount == totalCount
    val progressFraction: Float get() = if (totalCount > 0) takenCount.toFloat() / totalCount else 0f
}

internal fun progressSummary(state: TodayUiState): String = when {
    state.totalCount == 0 -> "暂无安排"
    state.allTaken -> "全部已服"
    else -> buildList {
        if (state.expiredCount > 0) add("${state.expiredCount} 次涉及过期药")
        if (state.missedCount > 0) add("漏服 ${state.missedCount} 次")
        if (state.pendingCount > 0) add("待服 ${state.pendingCount} 次")
        if (state.skippedCount > 0) add("跳过 ${state.skippedCount} 次")
    }.joinToString(" · ")
}

sealed interface TodayEvent {
    data class ShowUndoSnackbar(val message: String, val tokens: List<IntakeUndoToken>) : TodayEvent
    data class ShowMessage(val message: String) : TodayEvent
}

@OptIn(ExperimentalCoroutinesApi::class)
class TodayViewModel(
    private val container: NativeAppContainer,
    private val clock: () -> Long = { System.currentTimeMillis() },
    private val zoneProvider: () -> ZoneId = { ZoneId.systemDefault() }
) : ViewModel() {

    private val selectedDateFlow = MutableStateFlow(
        MedicationScheduleEngine.toLocalDate(clock(), zoneProvider())
    )
    private val selectedSlotFilterFlow = MutableStateFlow<String?>(null)
    private val busyIdsFlow = MutableStateFlow<Set<String>>(emptySet())
    private val errorFlow = MutableStateFlow<String?>(null)

    private val _events = MutableSharedFlow<TodayEvent>(extraBufferCapacity = 8)
    val events = _events.asSharedFlow()

    init {
        viewModelScope.launch {
            runCatching {
                container.medicationRepository.seedDefaultReminderPeriodsIfEmpty(clock())
            }
        }
    }

    private val dayLogsFlow = selectedDateFlow.flatMapLatest { date ->
        val (start, end) = MedicationScheduleEngine.localDayBounds(date, zoneProvider())
        container.intakeAndInventoryRepository.observeIntakeLogs(start, end)
    }

    private val baseDataFlow = combine(
        container.medicationRepository.observeActiveMedications(),
        container.medicationRepository.observeActiveRules(),
        container.medicationRepository.observeScheduleRevisions(),
        container.medicationRepository.observeReminderPeriods(),
        dayLogsFlow
    ) { meds, rules, revisions, periods, logs ->
        TodayDataBundle(meds, rules, revisions, periods, logs, emptyList())
    }

    private val dataSourcesFlow = combine(
        baseDataFlow,
        container.photoStorageRepository.observeAllPhotos(),
        container.preferencesStore.preferencesFlow
    ) { base, photos, prefs ->
        base.copy(photos = photos, reviewed = prefs.reviewedReminderTimes)
    }

    val uiState: StateFlow<TodayUiState> = combine(
        dataSourcesFlow,
        selectedDateFlow,
        selectedSlotFilterFlow,
        busyIdsFlow,
        errorFlow
    ) { bundle, selectedDate, slotFilter, busyIds, error ->
        buildUiState(
            bundle = bundle,
            selectedDate = selectedDate,
            slotFilter = slotFilter,
            busyIds = busyIds,
            error = error
        )
    }.stateIn(
        scope = viewModelScope,
        started = SharingStarted.WhileSubscribed(5_000),
        initialValue = TodayUiState(loading = true)
    )

    fun selectDate(localDate: String) {
        if (MedicationScheduleEngine.isLocalDate(localDate)) {
            selectedDateFlow.value = localDate
            selectedSlotFilterFlow.value = null
        }
    }

    fun shiftWeek(deltaWeeks: Long) {
        selectedDateFlow.value = MedicationScheduleEngine.addLocalDays(selectedDateFlow.value, deltaWeeks * 7L)
        selectedSlotFilterFlow.value = null
    }

    fun jumpToToday() {
        selectedDateFlow.value = MedicationScheduleEngine.toLocalDate(clock(), zoneProvider())
        selectedSlotFilterFlow.value = null
    }

    fun selectSlotFilter(slot: String?) {
        selectedSlotFilterFlow.value = slot
    }

    fun confirmSingle(item: TodayDoseItemUi) {
        if (!uiState.value.isSelectedToday) {
            _events.tryEmit(TodayEvent.ShowMessage("只能查看，如需修改请到用药历史"))
            return
        }
        viewModelScope.launch {
            busyIdsFlow.value = busyIdsFlow.value + item.occurrence.id
            try {
                val outcome = container.intakeUseCases.confirmOccurrence(item.occurrence, clock())
                val msg = if (outcome.result.alreadyTaken) {
                    "${item.medName}已记录服药"
                } else {
                    "已确认服用 ${item.medName}"
                }
                _events.emit(TodayEvent.ShowUndoSnackbar(msg, listOf(outcome.undoToken)))
            } catch (err: Throwable) {
                _events.emit(TodayEvent.ShowMessage(err.message ?: "打卡失败，请重试"))
            } finally {
                busyIdsFlow.value = busyIdsFlow.value - item.occurrence.id
            }
        }
    }

    fun confirmSlotGroup(group: TodaySlotGroupUi) {
        if (!uiState.value.isSelectedToday) return
        val pendingOccs = group.items
            .filter { it.status == TodayDoseStatus.Pending || it.status == TodayDoseStatus.Missed }
            .map { it.occurrence }
        if (pendingOccs.isEmpty()) return

        viewModelScope.launch {
            val ids = pendingOccs.map { it.id }.toSet()
            busyIdsFlow.value = busyIdsFlow.value + ids
            try {
                val outcomes = container.intakeUseCases.confirmSlotGroup(pendingOccs, clock())
                val tokens = outcomes.map { it.undoToken }
                _events.emit(TodayEvent.ShowUndoSnackbar("${group.label}已确认服用 ${outcomes.size} 次", tokens))
            } catch (err: Throwable) {
                _events.emit(TodayEvent.ShowMessage(err.message ?: "整组打卡失败，请重试"))
            } finally {
                busyIdsFlow.value = busyIdsFlow.value - ids
            }
        }
    }

    fun skipSingle(item: TodayDoseItemUi) {
        if (!uiState.value.isSelectedToday) return
        viewModelScope.launch {
            busyIdsFlow.value = busyIdsFlow.value + item.occurrence.id
            try {
                container.intakeUseCases.skipOccurrence(item.occurrence, clock())
                val token = IntakeUndoToken(
                    occurrenceId = item.occurrence.id,
                    legacyLogId = item.occurrence.legacyLogId,
                    medId = item.occurrence.medId,
                    localDate = item.occurrence.localDate,
                    slot = item.occurrence.slot,
                    createdAt = clock(),
                    expiresAt = clock() + IntakeUseCases.UNDO_WINDOW_MS
                )
                _events.emit(TodayEvent.ShowUndoSnackbar("已跳过 ${item.medName}", listOf(token)))
            } catch (err: Throwable) {
                _events.emit(TodayEvent.ShowMessage(err.message ?: "操作失败，请重试"))
            } finally {
                busyIdsFlow.value = busyIdsFlow.value - item.occurrence.id
            }
        }
    }

    fun correct(item: TodayDoseItemUi) {
        val occ = item.occurrence
        val expected = when (item.status) {
            TodayDoseStatus.Taken -> "taken"
            TodayDoseStatus.Skipped -> "skipped"
            else -> return
        }
        if (occ.id in busyIdsFlow.value || occ.localDate != MedicationScheduleEngine.toLocalDate(clock(), zoneProvider())) return
        viewModelScope.launch {
            busyIdsFlow.value += occ.id
            try {
                val now = clock()
                container.database.withTransaction {
                    val log = container.database.intakeLogDao().findForOccurrence(occ.id, occ.legacyLogId)
                    check(log != null && log.status == expected && log.updatedAt == item.recordedAt) { "记录已变化，请重新核对" }
                    val result = container.intakeAndInventoryRepository.undoIntake(occ.id, occ.legacyLogId, now)
                    check(log.preDeducted || (log.inventoryDelta ?: 0.0) <= 0 || result.restoredStock) {
                        "库存已变动，未撤销。请先核对库存记录"
                    }
                }
                val ok = runCatching { container.alarmScheduler.reconcileFromDatabase(now) }.isSuccess
                _events.emit(TodayEvent.ShowMessage(if (ok) "已撤销" else "已撤销，请检查提醒权限"))
            } catch (e: IllegalStateException) {
                _events.emit(TodayEvent.ShowMessage(e.message ?: "未撤销"))
            } finally {
                busyIdsFlow.value -= occ.id
            }
        }
    }

    fun undoTokens(tokens: List<IntakeUndoToken>) {
        if (tokens.isEmpty()) return
        viewModelScope.launch {
            try {
                val now = clock()
                tokens.forEach { token ->
                    container.intakeUseCases.undoOccurrence(token, nowMillis = now, enforceWindow = false)
                }
                _events.emit(TodayEvent.ShowMessage("已撤销上次服药记录"))
            } catch (err: Throwable) {
                _events.emit(TodayEvent.ShowMessage(err.message ?: "撤销失败，请重试"))
            }
        }
    }

    private fun buildUiState(
        bundle: TodayDataBundle,
        selectedDate: String,
        slotFilter: String?,
        busyIds: Set<String>,
        error: String?
    ): TodayUiState {
        val now = clock()
        val zone = zoneProvider()
        val todayDate = MedicationScheduleEngine.toLocalDate(now, zone)
        val isToday = selectedDate == todayDate

        val medsById = bundle.meds.associateBy { it.id }
        val periodsBySlot = bundle.periods.associateBy { it.slot }
        val revisions = MedicationScheduleEngine.resolveEffectiveRevisions(
            meds = bundle.meds,
            rules = bundle.rules,
            storedRevisions = bundle.revisions,
            today = todayDate,
            zoneId = zone
        )
        val projections = MedicationScheduleEngine.projectScheduleDate(revisions, selectedDate, zone)

        val photoByMed = bundle.photos
            .groupBy { it.medId }
            .mapValues { (_, list) -> list.maxByOrNull { it.at }?.filePath }

        val doseItems = projections.mapNotNull { proj ->
            val occ = proj.occurrence ?: return@mapNotNull null
            val med = medsById[occ.medId] ?: return@mapNotNull null
            val period = periodsBySlot[occ.slot]
            if (period != null && !period.enabled) return@mapNotNull null

            val log = MedicationScheduleEngine.findLogForOccurrence(occ, bundle.logs)
            val inventory = IntakeAndInventoryRepository.decodeInventory(med.inventoryJson)
            val expiry = inventory?.expiryLocalDate ?: med.expiryLocalDate
            val expired = InventoryUnitRules.isExpiredOn(expiry, selectedDate)

            val review = period?.needsTimeReview(bundle.reviewed) == true
            val scheduled = period?.time?.takeUnless { review }?.let {
                MedicationScheduleEngine.localDateAtTime(selectedDate, it, zone)
            } ?: occ.dueAt
            val status = when {
                log?.status == "taken" -> TodayDoseStatus.Taken
                log?.status == "skipped" -> TodayDoseStatus.Skipped
                expired -> TodayDoseStatus.Expired
                !isToday && selectedDate < todayDate -> TodayDoseStatus.Missed
                isToday && !review && scheduled < now - 60 * 60_000L -> TodayDoseStatus.Missed
                else -> TodayDoseStatus.Pending
            }

            val doseLabel = when {
                occ.doseQuantity != null && !occ.doseUnit.isNullOrBlank() -> {
                    val qty = if (occ.doseQuantity % 1.0 == 0.0) {
                        occ.doseQuantity.toInt().toString()
                    } else {
                        occ.doseQuantity.toBigDecimal().stripTrailingZeros().toPlainString()
                    }
                    "$qty${occ.doseUnit}"
                }
                med.amountPerDose.isNotBlank() -> med.amountPerDose
                else -> "按医嘱"
            }

            val stockText = inventory?.let {
                val rem = if (it.remaining % 1.0 == 0.0) it.remaining.toInt().toString() else it.remaining.toString()
                "余 $rem${it.unit}"
            }
            val lowThreshold = inventory?.let { com.medbox.app.nativeapp.domain.inventory.InventoryDomainService.getLowStockThreshold(it) }
            val isLowStock = inventory != null && lowThreshold != null && inventory.remaining <= lowThreshold

            TodayDoseItemUi(
                occurrence = occ,
                medName = med.name,
                dosageText = med.dosageText,
                doseLabel = doseLabel,
                mealSummary = formatMealRels(occ.mealRels),
                stockSummary = stockText,
                isLowStock = isLowStock,
                status = status,
                actedAtMillis = log?.actedAt,
                preDeducted = log?.preDeducted ?: IntakeAndInventoryRepository.isOccurrencePreDeducted(med, occ.id, selectedDate),
                photoPath = photoByMed[med.id],
                recordedAt = log?.updatedAt
            )
        }

        val total = doseItems.size
        val taken = doseItems.count { it.status == TodayDoseStatus.Taken }
        val skipped = doseItems.count { it.status == TodayDoseStatus.Skipped }
        val pending = doseItems.count { it.status == TodayDoseStatus.Pending }
        val missed = doseItems.count { it.status == TodayDoseStatus.Missed }
        val expired = doseItems.count { it.status == TodayDoseStatus.Expired }

        val rawGroups = doseItems.groupBy { it.occurrence.slot }.map { (slot, items) ->
            val period = periodsBySlot[slot]
            val slotLabel = resolveSlotLabel(slot, period?.name)
            val timeLabel = period?.time?.takeIf { it.isNotBlank() } ?: items.minOf { it.occurrence.timeLocal }
            val slotPending = items.count { it.status == TodayDoseStatus.Pending || it.status == TodayDoseStatus.Missed }
            TodaySlotGroupUi(
                slot = slot,
                label = slotLabel,
                timeLabel = timeLabel,
                items = items.sortedBy { it.occurrence.dueAt },
                pendingCount = slotPending,
                isNextFocus = false,
                allCompleted = slotPending == 0 && items.isNotEmpty(),
                reviewTime = period?.needsTimeReview(bundle.reviewed) == true
            )
        }

        // Today view sorts pending slot groups first and highlights the earliest pending slot as 「下一顿」
        val sortedGroups = if (isToday) {
            val ordered = rawGroups.sortedWith(
                compareBy<TodaySlotGroupUi> { it.allCompleted }
                    .thenBy { slotOrder(it.slot) }
                    .thenBy { it.timeLabel }
            )
            val firstPendingIndex = ordered.indexOfFirst { it.pendingCount > 0 }
            ordered.mapIndexed { idx, group ->
                group.copy(isNextFocus = idx == firstPendingIndex)
            }
        } else {
            rawGroups.sortedWith(compareBy<TodaySlotGroupUi> { slotOrder(it.slot) }.thenBy { it.timeLabel })
        }

        val filteredGroups = if (slotFilter == null) {
            sortedGroups
        } else {
            sortedGroups.filter { it.slot == slotFilter }
        }

        val availableSlots = rawGroups
            .sortedWith(compareBy<TodaySlotGroupUi> { slotOrder(it.slot) }.thenBy { it.timeLabel })
            .map { it.slot to it.label }

        return TodayUiState(
            loading = false,
            hasAnyMedication = bundle.meds.isNotEmpty(),
            todayDate = todayDate,
            selectedDate = selectedDate,
            isSelectedToday = isToday,
            weekDays = buildWeekRail(selectedDate, todayDate),
            selectedSlotFilter = slotFilter,
            availableSlots = availableSlots,
            slotCounts = rawGroups.associate { it.slot to it.items.size },
            slotGroups = filteredGroups,
            totalCount = total,
            takenCount = taken,
            skippedCount = skipped,
            pendingCount = pending,
            missedCount = missed,
            expiredCount = expired,
            busyOccurrenceIds = busyIds,
            errorMessage = error
        )
    }

    private fun buildWeekRail(selectedDate: String, todayDate: String): List<TodayDayPillUi> {
        val dow = MedicationScheduleEngine.localDateDayOfWeek(selectedDate)
        // Monday-start week (dow: Sun=0 -> offset -6; Mon=1 -> 0; ... Sat=6 -> -5)
        val mondayOffset = if (dow == 0) -6L else (1 - dow).toLong()
        val monday = MedicationScheduleEngine.addLocalDays(selectedDate, mondayOffset)
        val labels = listOf("一", "二", "三", "四", "五", "六", "日")
        return (0..6).map { idx ->
            val date = MedicationScheduleEngine.addLocalDays(monday, idx.toLong())
            TodayDayPillUi(
                localDate = date,
                weekdayLabel = labels[idx],
                dayOfMonth = date.substring(8, 10).trimStart('0').ifEmpty { "0" },
                isToday = date == todayDate,
                isSelected = date == selectedDate
            )
        }
    }

    private fun slotOrder(slot: String): Int = when (slot) {
        "morning" -> 0
        "noon" -> 1
        "evening" -> 2
        "bedtime" -> 3
        else -> 10
    }

    private fun resolveSlotLabel(slot: String, customName: String?): String = when (slot) {
        "morning" -> customName?.takeIf { it.isNotBlank() } ?: "早上"
        "noon" -> customName?.takeIf { it.isNotBlank() } ?: "中午"
        "evening" -> customName?.takeIf { it.isNotBlank() } ?: "晚上"
        "bedtime" -> customName?.takeIf { it.isNotBlank() } ?: "睡前"
        else -> customName?.takeIf { it.isNotBlank() } ?: "自定义"
    }

    private fun formatMealRels(rels: List<String>): String = rels.mapNotNull {
        when (it) {
            "before" -> "饭前"
            "with" -> "随餐"
            "after" -> "饭后"
            "empty" -> "空腹"
            else -> null
        }
    }.joinToString("·")

    private data class TodayDataBundle(
        val meds: List<MedicationEntity>,
        val rules: List<ReminderRuleEntity>,
        val revisions: List<ScheduleRevisionEntity>,
        val periods: List<ReminderPeriodEntity>,
        val logs: List<IntakeLogEntity>,
        val photos: List<com.medbox.app.nativeapp.data.entity.PhotoEntity> = emptyList(),
        val reviewed: Set<String> = emptySet()
    )

    companion object {
        fun factory(container: NativeAppContainer): ViewModelProvider.Factory =
            object : ViewModelProvider.Factory {
                @Suppress("UNCHECKED_CAST")
                override fun <T : ViewModel> create(modelClass: Class<T>): T {
                    return TodayViewModel(container) as T
                }
            }
    }
}
