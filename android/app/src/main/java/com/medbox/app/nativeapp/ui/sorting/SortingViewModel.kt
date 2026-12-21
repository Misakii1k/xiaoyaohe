package com.medbox.app.nativeapp.ui.sorting

import android.graphics.Bitmap
import androidx.lifecycle.ViewModel
import androidx.lifecycle.ViewModelProvider
import androidx.lifecycle.viewModelScope
import com.medbox.app.nativeapp.NativeAppContainer
import com.medbox.app.nativeapp.data.entity.InventoryOperationEntity
import com.medbox.app.nativeapp.data.entity.MedicationEntity
import com.medbox.app.nativeapp.data.entity.MedicationIdentityData
import com.medbox.app.nativeapp.data.entity.ReminderPeriodEntity
import com.medbox.app.nativeapp.data.entity.ReminderRuleEntity
import com.medbox.app.nativeapp.data.entity.ScheduleRevisionEntity
import com.medbox.app.nativeapp.data.preferences.InventoryDeductionMode
import com.medbox.app.nativeapp.data.preferences.NativeUserPreferences
import com.medbox.app.nativeapp.data.preferences.SortTtsRate
import com.medbox.app.nativeapp.data.repository.IntakeAndInventoryRepository
import com.medbox.app.nativeapp.data.repository.InventoryUnitRules
import com.medbox.app.nativeapp.data.repository.MedboxJson
import com.medbox.app.nativeapp.data.repository.PreDeductionOccurrenceItem
import com.medbox.app.nativeapp.domain.pills.PillAppearanceCluster
import com.medbox.app.nativeapp.domain.pills.PillCountEngineUsed
import com.medbox.app.nativeapp.domain.pills.PillCountMode
import com.medbox.app.nativeapp.domain.pills.PillCounterOrchestrator
import com.medbox.app.nativeapp.domain.pills.PillDetectionEngine
import com.medbox.app.nativeapp.domain.pills.PillPoint
import com.medbox.app.nativeapp.domain.pills.RgbaImage
import com.medbox.app.nativeapp.domain.schedule.MedicationScheduleEngine
import com.medbox.app.nativeapp.domain.sorting.SortWizardDraft
import com.medbox.app.nativeapp.platform.tts.SortSpeechSlotEntry
import com.medbox.app.nativeapp.platform.tts.NativeTtsController
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.MutableSharedFlow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asSharedFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.stateIn
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.time.ZoneId
import kotlin.math.hypot
import kotlin.math.roundToInt

data class SortSlotCellUi(
    val occurrenceId: String,
    val legacyLogId: String,
    val slot: String,
    val slotLabel: String,
    val timeLabel: String,
    val doseLabel: String,
    val doseQuantity: Double?,
    val mealSummary: String,
    val checked: Boolean,
    val preDeducted: Boolean
)

data class SortMedCardUi(
    val medId: String,
    val medName: String,
    val dosageText: String,
    val isExpired: Boolean,
    val isRestDay: Boolean,
    val entries: List<SortSlotCellUi>,
    val stockRemainingText: String?,
    val alreadyPreDeductedToday: Boolean,
    val completedInDraft: Boolean,
    val totalPlannedDose: Double,
    val stockUnit: String?
)

data class SortingUiState(
    val loading: Boolean = true,
    val todayDate: String = "",
    val hasAnyMedication: Boolean = false,
    val deductionMode: InventoryDeductionMode = InventoryDeductionMode.Sort,
    val ttsEnabled: Boolean = true,
    val ttsRate: SortTtsRate = SortTtsRate.Normal,
    val cards: List<SortMedCardUi> = emptyList(),
    val wizardActive: Boolean = false,
    val currentMedIndex: Int = 0,
    val hasRecoverableDraft: Boolean = false,
    val recentSortOps: List<InventoryOperationEntity> = emptyList(),
    val allMedsForSelection: List<MedicationEntity> = emptyList(),
    val busy: Boolean = false
)

data class PillCounterState(
    val active: Boolean = false,
    val sourceBitmap: Bitmap? = null,
    val rgbaImage: RgbaImage? = null,
    val jpegDataUrl: String? = null,
    val mode: PillCountMode = PillCountMode.Loose,
    val sensitivityOffset: Float = 0f,
    val blisterRows: Int = 2,
    val blisterCols: Int = 5,
    val points: List<PillPoint> = emptyList(),
    val clusters: List<PillAppearanceCluster> = emptyList(),
    val engineUsed: PillCountEngineUsed? = null,
    val degradedReason: String? = null,
    val analyzing: Boolean = false,
    val targetMedId: String? = null
)

sealed interface SortingEvent {
    data class ShowMessage(val message: String) : SortingEvent
    data class BarcodeMatchedMed(val medId: String, val medName: String) : SortingEvent
    data class BarcodeUnmatched(val code: String) : SortingEvent
}

class SortingViewModel(
    private val container: NativeAppContainer,
    private val clock: () -> Long = { System.currentTimeMillis() },
    private val zoneProvider: () -> ZoneId = { ZoneId.systemDefault() }
) : ViewModel() {

    private val wizardActiveFlow = MutableStateFlow(false)
    private val draftFlow = MutableStateFlow<SortWizardDraft?>(null)
    private val busyFlow = MutableStateFlow(false)

    private val _pillCounterState = MutableStateFlow(PillCounterState())
    val pillCounterState: StateFlow<PillCounterState> = _pillCounterState.asStateFlow()

    private val _events = MutableSharedFlow<SortingEvent>(extraBufferCapacity = 8)
    val events = _events.asSharedFlow()
    internal val weekly = WeeklySorting(container, viewModelScope, clock, zoneProvider) {
        _events.tryEmit(SortingEvent.ShowMessage(it))
    }

    init {
        val today = MedicationScheduleEngine.toLocalDate(clock(), zoneProvider())
        draftFlow.value = container.sortDraftStore.loadForDate(today)
        viewModelScope.launch {
            runCatching { container.medicationRepository.seedDefaultReminderPeriodsIfEmpty(clock()) }
        }
    }

    private val repoBundleFlow = combine(
        container.medicationRepository.observeActiveMedications(),
        container.medicationRepository.observeActiveRules(),
        container.medicationRepository.observeScheduleRevisions(),
        container.medicationRepository.observeReminderPeriods(),
        container.intakeAndInventoryRepository.observeInventoryOperations()
    ) { meds, rules, revisions, periods, ops ->
        RepoBundle(meds, rules, revisions, periods, ops)
    }

    val uiState: StateFlow<SortingUiState> = combine(
        repoBundleFlow,
        container.preferencesStore.preferencesFlow,
        wizardActiveFlow,
        draftFlow,
        busyFlow
    ) { bundle, prefs, wizardActive, draft, busy ->
        buildUiState(bundle, prefs, wizardActive, draft, busy)
    }.stateIn(
        scope = viewModelScope,
        started = SharingStarted.WhileSubscribed(5_000),
        initialValue = SortingUiState(loading = true)
    )

    fun startOrResumeWizard(resumeDraft: Boolean = true) {
        val cur = uiState.value
        if (cur.cards.isEmpty()) {
            _events.tryEmit(SortingEvent.ShowMessage("今日暂无需要分装的日常药品"))
            return
        }
        val today = cur.todayDate
        val nextDraft = if (resumeDraft && draftFlow.value?.localDate == today) {
            draftFlow.value!!
        } else {
            SortWizardDraft(localDate = today, currentMedIndex = 0, updatedAt = clock())
        }
        draftFlow.value = nextDraft
        container.sortDraftStore.save(nextDraft)
        wizardActiveFlow.value = true
        val activeCard = cur.cards.getOrNull(nextDraft.currentMedIndex.coerceIn(0, cur.cards.lastIndex))
        if (activeCard != null && cur.ttsEnabled) {
            speakCard(activeCard, cur.ttsRate)
        }
    }

    fun exitWizardPreserveDraft() {
        container.ttsController.stop()
        wizardActiveFlow.value = false
    }

    fun toggleSlotChecked(occurrenceId: String) {
        val today = uiState.value.todayDate
        val curDraft = draftFlow.value?.takeIf { it.localDate == today }
            ?: SortWizardDraft(localDate = today, updatedAt = clock())
        val nextChecked = if (occurrenceId in curDraft.checkedOccurrenceIds) {
            curDraft.checkedOccurrenceIds - occurrenceId
        } else {
            curDraft.checkedOccurrenceIds + occurrenceId
        }
        val updated = curDraft.copy(checkedOccurrenceIds = nextChecked, updatedAt = clock())
        draftFlow.value = updated
        container.sortDraftStore.save(updated)
    }

    fun moveWizardStep(targetIndex: Int) {
        val cur = uiState.value
        if (cur.cards.isEmpty()) return
        val clamped = targetIndex.coerceIn(0, cur.cards.lastIndex)
        val curDraft = draftFlow.value?.takeIf { it.localDate == cur.todayDate }
            ?: SortWizardDraft(localDate = cur.todayDate, updatedAt = clock())
        val updated = curDraft.copy(currentMedIndex = clamped, updatedAt = clock())
        draftFlow.value = updated
        container.sortDraftStore.save(updated)
        if (cur.ttsEnabled) {
            speakCard(cur.cards[clamped], cur.ttsRate)
        }
    }

    fun confirmCurrentCardAndAdvance() {
        val cur = uiState.value
        val card = cur.cards.getOrNull(cur.currentMedIndex) ?: return
        viewModelScope.launch {
            busyFlow.value = true
            try {
                val now = clock()
                if (!card.isExpired && !card.isRestDay) {
                    val items = card.entries.mapNotNull { cell ->
                        val qty = cell.doseQuantity?.takeIf { it > 0.0 } ?: return@mapNotNull null
                        PreDeductionOccurrenceItem(
                            occurrenceId = cell.occurrenceId,
                            legacyLogId = cell.legacyLogId,
                            doseQuantity = qty
                        )
                    }
                    if (items.isNotEmpty()) {
                        val result = container.intakeAndInventoryRepository.recordPreDeduction(
                            medId = card.medId,
                            localDate = cur.todayDate,
                            occurrences = items,
                            deductionMode = cur.deductionMode,
                            nowMillis = now
                        )
                        if (!result.adviceMessage.isNullOrBlank()) {
                            _events.emit(SortingEvent.ShowMessage(result.adviceMessage))
                        }
                    }
                }

                val curDraft = draftFlow.value?.takeIf { it.localDate == cur.todayDate }
                    ?: SortWizardDraft(localDate = cur.todayDate, updatedAt = now)
                val allEntryIds = card.entries.map { it.occurrenceId }.toSet()
                val nextCompleted = curDraft.completedMedIds + card.medId
                val nextChecked = curDraft.checkedOccurrenceIds + allEntryIds

                if (cur.currentMedIndex + 1 < cur.cards.size) {
                    val nextIdx = cur.currentMedIndex + 1
                    val updated = curDraft.copy(
                        currentMedIndex = nextIdx,
                        checkedOccurrenceIds = nextChecked,
                        completedMedIds = nextCompleted,
                        updatedAt = now
                    )
                    draftFlow.value = updated
                    container.sortDraftStore.save(updated)
                    if (cur.ttsEnabled) {
                        speakCard(cur.cards[nextIdx], cur.ttsRate)
                    }
                } else {
                    // Finished all medications for today
                    container.sortDraftStore.clear()
                    draftFlow.value = null
                    wizardActiveFlow.value = false
                    val sortedCount = cur.cards.count { !it.isExpired && !it.isRestDay }
                    if (cur.ttsEnabled) {
                        container.ttsController.speak(
                            NativeTtsController.buildSortSummarySpeechText(sortedCount),
                            rate = cur.ttsRate,
                            interrupt = true
                        )
                    }
                    val modeHint = if (cur.deductionMode == InventoryDeductionMode.Sort) {
                        "已按「分药后扣」更新今日库存"
                    } else {
                        "当前为服药后扣库存，确认服药时才扣减"
                    }
                    _events.emit(SortingEvent.ShowMessage("今日分药完成（$sortedCount 盒），$modeHint"))
                }
            } catch (err: Throwable) {
                _events.emit(SortingEvent.ShowMessage(err.message ?: "分药提交失败，请检查库存后重试"))
            } finally {
                busyFlow.value = false
            }
        }
    }

    fun speakCurrentCard() {
        val cur = uiState.value
        val card = cur.cards.getOrNull(cur.currentMedIndex) ?: return
        speakCard(card, cur.ttsRate)
    }

    fun toggleTtsEnabled() {
        val next = !uiState.value.ttsEnabled
        viewModelScope.launch {
            container.preferencesStore.setSortTts(next, uiState.value.ttsRate)
            if (!next) container.ttsController.stop()
        }
    }

    fun toggleTtsRate() {
        val nextRate = if (uiState.value.ttsRate == SortTtsRate.Normal) SortTtsRate.Slow else SortTtsRate.Normal
        viewModelScope.launch {
            container.preferencesStore.setSortTts(uiState.value.ttsEnabled, nextRate)
        }
    }

    fun setDeductionMode(mode: InventoryDeductionMode) {
        viewModelScope.launch {
            container.preferencesStore.setInventoryDeductionMode(mode)
            _events.emit(
                SortingEvent.ShowMessage(
                    if (mode == InventoryDeductionMode.Sort) "已切换为「分药后扣库存」" else "已切换为「确认服药后扣库存」"
                )
            )
        }
    }

    fun onBarcodeScanned(rawCode: String) {
        val code = rawCode.trim()
        if (code.isEmpty()) return
        viewModelScope.launch {
            val meds = container.medicationRepository.listActiveMedications()
            val matched = meds.firstOrNull { med ->
                val identity = med.identityJson?.let {
                    runCatching { MedboxJson.decodeFromString<MedicationIdentityData>(it) }.getOrNull()
                }
                identity != null && (code in identity.gtins || code in identity.rawCodes || identity.approvalNumber == code)
            }
            if (matched != null) {
                _events.emit(SortingEvent.BarcodeMatchedMed(matched.id, matched.name))
            } else {
                _events.emit(SortingEvent.BarcodeUnmatched(code))
            }
        }
    }

    // ─── Pill Counter (数药片) ────────────────────────────────────────────────────

    fun openPillCounter(targetMedId: String? = null) {
        _pillCounterState.value = PillCounterState(active = true, targetMedId = targetMedId)
    }

    fun closePillCounter() {
        _pillCounterState.value = PillCounterState(active = false)
    }

    fun setPillCounterTargetMed(medId: String?) {
        _pillCounterState.update { it.copy(targetMedId = medId) }
    }

    fun setPillCounterMode(mode: PillCountMode) {
        _pillCounterState.update { it.copy(mode = mode) }
        if (_pillCounterState.value.rgbaImage != null) {
            rerunPillDetection()
        }
    }

    fun setPillCounterSensitivity(offset: Float) {
        _pillCounterState.update { it.copy(sensitivityOffset = offset.coerceIn(-40f, 40f)) }
        if (_pillCounterState.value.rgbaImage != null) {
            rerunPillDetection()
        }
    }

    fun setBlisterDimensions(rows: Int, cols: Int) {
        _pillCounterState.update { it.copy(blisterRows = rows.coerceIn(1, 12), blisterCols = cols.coerceIn(1, 12)) }
        if (_pillCounterState.value.rgbaImage != null && _pillCounterState.value.mode == PillCountMode.Blister) {
            rerunPillDetection()
        }
    }

    fun analyzePillPhoto(bitmap: Bitmap, allowCloud: Boolean = false) {
        viewModelScope.launch {
            _pillCounterState.update { it.copy(analyzing = true, degradedReason = null) }
            try {
                val prepared = withContext(Dispatchers.Default) {
                    val scaled = PillCounterOrchestrator.scaleBitmapForDetection(bitmap)
                    val rgba = PillCounterOrchestrator.bitmapToRgbaImage(scaled)
                    val jpeg = if (allowCloud) PillCounterOrchestrator.bitmapToJpegDataUrl(scaled) else null
                    Triple(scaled, rgba, jpeg)
                }
                _pillCounterState.update {
                    it.copy(
                        sourceBitmap = prepared.first,
                        rgbaImage = prepared.second,
                        jpegDataUrl = prepared.third
                    )
                }
                rerunPillDetection(allowCloud = allowCloud)
            } catch (err: Throwable) {
                _pillCounterState.update { it.copy(analyzing = false, degradedReason = err.message ?: "图片分析失败") }
            }
        }
    }

    fun rerunPillDetection(allowCloud: Boolean = false) {
        val state = _pillCounterState.value
        val rgba = state.rgbaImage ?: return
        viewModelScope.launch {
            _pillCounterState.update { it.copy(analyzing = true) }
            try {
                if (state.mode == PillCountMode.Blister) {
                    val (_, pts) = withContext(Dispatchers.Default) {
                        PillDetectionEngine.evaluateBlisterGrid(
                            image = rgba,
                            rows = state.blisterRows,
                            cols = state.blisterCols,
                            sensitivityOffset = state.sensitivityOffset.toDouble()
                        )
                    }
                    val clusters = withContext(Dispatchers.Default) {
                        PillDetectionEngine.clusterPillAppearances(rgba, pts)
                    }
                    _pillCounterState.update {
                        it.copy(
                            points = pts,
                            clusters = clusters,
                            engineUsed = PillCountEngineUsed.HeuristicLocal,
                            degradedReason = null,
                            analyzing = false
                        )
                    }
                } else {
                    val outcome = container.pillCounterOrchestrator.detect(
                        image = rgba,
                        jpegDataUrl = state.jpegDataUrl,
                        mode = state.mode,
                        sensitivityOffset = state.sensitivityOffset.toDouble(),
                        allowCloud = allowCloud
                    )
                    _pillCounterState.update {
                        it.copy(
                            points = outcome.points,
                            clusters = outcome.clusters,
                            engineUsed = outcome.engine,
                            degradedReason = outcome.degradedReason,
                            analyzing = false
                        )
                    }
                }
            } catch (err: Throwable) {
                _pillCounterState.update { it.copy(analyzing = false, degradedReason = err.message ?: "数药片失败") }
            }
        }
    }

    /**
     * Manual tap correction: taps near an existing marker remove it; taps on open space add a manual marker.
     */
    fun toggleManualMarkerAt(imageX: Float, imageY: Float) {
        val cur = _pillCounterState.value
        val img = cur.rgbaImage ?: return
        val hitRadius = (minOf(img.width, img.height) * 0.045f).coerceAtLeast(18f)
        val existingIdx = cur.points.indexOfFirst { pt ->
            hypot((pt.x - imageX).toDouble(), (pt.y - imageY).toDouble()) <= hitRadius
        }
        val updatedPoints = if (existingIdx >= 0) {
            cur.points.filterIndexed { idx, _ -> idx != existingIdx }
        } else {
            cur.points + PillPoint(
                id = cur.points.size + 1,
                x = imageX.roundToInt().coerceIn(0, img.width - 1),
                y = imageY.roundToInt().coerceIn(0, img.height - 1),
                isManual = true
            )
        }.mapIndexed { idx, pt -> pt.copy(id = idx + 1) }

        _pillCounterState.update { it.copy(points = updatedPoints) }
    }

    fun applyPillCountToMedication(medId: String) {
        val count = _pillCounterState.value.points.size
        viewModelScope.launch {
            try {
                val med = container.medicationRepository.getMedication(medId)
                if (med == null) {
                    _events.emit(SortingEvent.ShowMessage("未找到目标药品"))
                    return@launch
                }
                val inv = IntakeAndInventoryRepository.decodeInventory(med.inventoryJson)
                val unit = inv?.unit ?: med.doseUnit ?: "片"
                container.intakeAndInventoryRepository.adjustInventory(
                    medId = medId,
                    action = "set",
                    amount = count.toDouble(),
                    unit = unit,
                    source = "pill_counter",
                    note = "拍照数药片盘点（共 $count$unit）",
                    canUndo = true,
                    nowMillis = clock()
                )
                closePillCounter()
                _events.emit(SortingEvent.ShowMessage("已将「${med.name}」库存更新为 $count$unit"))
            } catch (err: Throwable) {
                _events.emit(SortingEvent.ShowMessage(err.message ?: "更新库存失败"))
            }
        }
    }

    private fun speakCard(card: SortMedCardUi, rate: SortTtsRate) {
        val text = NativeTtsController.buildSortCardSpeechText(
            medName = card.medName,
            entries = card.entries.filterNot { it.preDeducted }.map { SortSpeechSlotEntry(it.slot, it.doseLabel) },
            expired = card.isExpired,
            isRestDay = card.isRestDay,
            slotLabels = card.entries.associate { it.slot to it.slotLabel }
        )
        container.ttsController.speak(text, rate = rate, interrupt = true)
    }

    private fun buildUiState(
        bundle: RepoBundle,
        prefs: NativeUserPreferences,
        wizardActive: Boolean,
        draft: SortWizardDraft?,
        busy: Boolean
    ): SortingUiState {
        val now = clock()
        val zone = zoneProvider()
        val today = MedicationScheduleEngine.toLocalDate(now, zone)
        val periodsBySlot = bundle.periods.associateBy { it.slot }
        val activeDraft = draft?.takeIf { it.localDate == today }

        val revisions = MedicationScheduleEngine.resolveEffectiveRevisions(
            meds = bundle.meds,
            rules = bundle.rules,
            storedRevisions = bundle.revisions,
            today = today,
            zoneId = zone
        )
        val projections = MedicationScheduleEngine.projectScheduleDate(revisions, today, zone)
        val projectionsByMed = projections.groupBy { it.revision.medId }

        val cards = bundle.meds.mapNotNull { med ->
            val medProjections = projectionsByMed[med.id].orEmpty()
            if (medProjections.isEmpty()) return@mapNotNull null

            val inv = IntakeAndInventoryRepository.decodeInventory(med.inventoryJson)
            val expiry = inv?.expiryLocalDate ?: med.expiryLocalDate
            val isExpired = InventoryUnitRules.isExpiredOn(expiry, today)
            val occurrences = medProjections.mapNotNull { it.occurrence }
            val isRestDay = occurrences.isEmpty() && medProjections.any { it.isRest }

            val cells = occurrences.sortedBy { slotOrder(it.slot) }.map { occ ->
                val slotLabel = resolveSlotLabel(occ.slot, periodsBySlot[occ.slot]?.name)
                val doseLabel = when {
                    occ.doseQuantity != null && !occ.doseUnit.isNullOrBlank() -> "${formatNum(occ.doseQuantity)}${occ.doseUnit}"
                    med.amountPerDose.isNotBlank() -> med.amountPerDose
                    else -> "按医嘱"
                }
                SortSlotCellUi(
                    occurrenceId = occ.id,
                    legacyLogId = occ.legacyLogId,
                    slot = occ.slot,
                    slotLabel = slotLabel,
                    timeLabel = occ.timeLocal,
                    doseLabel = doseLabel,
                    doseQuantity = occ.doseQuantity,
                    mealSummary = formatMealRels(occ.mealRels),
                    checked = activeDraft != null && occ.id in activeDraft.checkedOccurrenceIds,
                    preDeducted = IntakeAndInventoryRepository.sortedDose(med, occ.id, today)
                        .let { it > 0 && it >= (occ.doseQuantity ?: 0.0) }
                )
            }

            if (cells.isEmpty() && !isRestDay) return@mapNotNull null

            val totalPlannedDose = cells.sumOf { it.doseQuantity ?: 0.0 }
            val alreadyPreDeducted = cells.isNotEmpty() && cells.all { it.preDeducted }
            val stockText = inv?.let { "余 ${formatNum(it.remaining)}${it.unit}" }

            SortMedCardUi(
                medId = med.id,
                medName = med.name,
                dosageText = med.dosageText,
                isExpired = isExpired,
                isRestDay = isRestDay,
                entries = cells,
                stockRemainingText = stockText,
                alreadyPreDeductedToday = alreadyPreDeducted,
                completedInDraft = activeDraft != null && med.id in activeDraft.completedMedIds,
                totalPlannedDose = totalPlannedDose,
                stockUnit = inv?.unit ?: med.doseUnit
            )
        }

        val recentSortOps = bundle.ops.filter { it.source == "wizard" }.take(10)
        val safeIdx = if (cards.isEmpty()) 0 else (activeDraft?.currentMedIndex ?: 0).coerceIn(0, cards.lastIndex)

        return SortingUiState(
            loading = false,
            todayDate = today,
            hasAnyMedication = bundle.meds.isNotEmpty(),
            deductionMode = prefs.inventoryDeductionMode,
            ttsEnabled = prefs.sortTtsEnabled,
            ttsRate = prefs.sortTtsRate,
            cards = cards,
            wizardActive = wizardActive && cards.isNotEmpty(),
            currentMedIndex = safeIdx,
            hasRecoverableDraft = activeDraft != null && (activeDraft.checkedOccurrenceIds.isNotEmpty() || activeDraft.completedMedIds.isNotEmpty()),
            recentSortOps = recentSortOps,
            allMedsForSelection = bundle.meds,
            busy = busy
        )
    }

    override fun onCleared() {
        container.ttsController.stop()
        super.onCleared()
    }

    private fun slotOrder(slot: String): Int = when (slot) {
        "morning" -> 0
        "noon" -> 1
        "evening" -> 2
        "bedtime" -> 3
        else -> 10
    }

    private fun resolveSlotLabel(slot: String, custom: String?): String = when (slot) {
        "morning" -> custom?.takeIf { it.isNotBlank() } ?: "早上"
        "noon" -> custom?.takeIf { it.isNotBlank() } ?: "中午"
        "evening" -> custom?.takeIf { it.isNotBlank() } ?: "晚上"
        "bedtime" -> custom?.takeIf { it.isNotBlank() } ?: "睡前"
        else -> custom?.takeIf { it.isNotBlank() } ?: "自定义"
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

    private fun formatNum(v: Double): String =
        if (v % 1.0 == 0.0) v.toInt().toString()
        else v.toBigDecimal().stripTrailingZeros().toPlainString()

    private data class RepoBundle(
        val meds: List<MedicationEntity>,
        val rules: List<ReminderRuleEntity>,
        val revisions: List<ScheduleRevisionEntity>,
        val periods: List<ReminderPeriodEntity>,
        val ops: List<InventoryOperationEntity>
    )

    companion object {
        fun factory(container: NativeAppContainer): ViewModelProvider.Factory =
            object : ViewModelProvider.Factory {
                @Suppress("UNCHECKED_CAST")
                override fun <T : ViewModel> create(modelClass: Class<T>): T {
                    return SortingViewModel(container) as T
                }
            }
    }
}
