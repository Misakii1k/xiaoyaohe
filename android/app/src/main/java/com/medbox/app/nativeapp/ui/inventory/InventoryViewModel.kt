package com.medbox.app.nativeapp.ui.inventory

import androidx.lifecycle.ViewModel
import androidx.room.withTransaction
import com.medbox.app.nativeapp.data.entity.MedicationIdentityData
import com.medbox.app.nativeapp.data.repository.MedboxJson
import androidx.lifecycle.ViewModelProvider
import androidx.lifecycle.viewModelScope
import com.medbox.app.nativeapp.NativeAppContainer
import com.medbox.app.nativeapp.data.entity.InventoryOperationEntity
import com.medbox.app.nativeapp.data.entity.MedicationEntity
import com.medbox.app.nativeapp.data.entity.ReminderRuleEntity
import com.medbox.app.nativeapp.data.preferences.InventoryDeductionMode
import com.medbox.app.nativeapp.data.preferences.NativeUserPreferences
import com.medbox.app.nativeapp.data.repository.IntakeAndInventoryRepository
import com.medbox.app.nativeapp.data.repository.InventoryUnitRules
import com.medbox.app.nativeapp.domain.inventory.InventoryDomainService
import com.medbox.app.nativeapp.domain.inventory.RestockPlan
import com.medbox.app.nativeapp.domain.inventory.StockHealthStatus
import com.medbox.app.nativeapp.domain.schedule.MedicationScheduleEngine
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableSharedFlow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asSharedFlow
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.flow
import kotlinx.coroutines.flow.flowOn
import kotlinx.coroutines.flow.stateIn
import kotlinx.coroutines.launch
import java.time.ZoneId
import kotlin.math.floor

enum class InventoryFilterTab(val label: String) {
    All("全部"),
    Low("低库存"),
    Empty("已耗尽"),
    Expiring("临期/过期"),
    Unset("未设库存")
}

data class InventoryMedCardUi(
    val medId: String,
    val medName: String,
    val dosageText: String,
    val remaining: Double?,
    val unit: String,
    val packageQuantity: Double?,
    val packageUnit: String,
    val dailyConsumption: Double,
    val daysLeft: Int?,
    val expiryLocalDate: String?,
    val status: StockHealthStatus,
    val statusLabel: String,
    val stockSummaryText: String,
    val photoPath: String?,
    val expiryAlert: Boolean
)

data class InventoryOperationRowUi(
    val id: String,
    val medId: String,
    val medName: String,
    val actionLabel: String,
    val sourceLabel: String,
    val deltaText: String,
    val balanceTransition: String,
    val note: String?,
    val timestamp: Long,
    val canUndo: Boolean
)

data class InventoryUiState(
    val allCards: List<InventoryMedCardUi> = emptyList(),
    val loading: Boolean = true,
    val todayDate: String = "",
    val totalMedCount: Int = 0,
    val scheduledCount: Int = 0,
    val trackedCount: Int = 0,
    val lowOrEmptyCount: Int = 0,
    val expiringOrExpiredCount: Int = 0,
    val filterCounts: Map<InventoryFilterTab, Int> = emptyMap(),
    val deductionMode: InventoryDeductionMode = InventoryDeductionMode.Sort,
    val searchQuery: String = "",
    val filterTab: InventoryFilterTab = InventoryFilterTab.All,
    val restockTargetDays: Int = 30,
    val items: List<InventoryMedCardUi> = emptyList(),
    val recentOperations: List<InventoryOperationRowUi> = emptyList(),
    val restockPlan: RestockPlan? = null,
    val busy: Boolean = false
)

sealed interface InventoryEvent {
    data class ShowMessage(val message: String) : InventoryEvent
}

class InventoryViewModel(
    private val container: NativeAppContainer,
    private val clock: () -> Long = { System.currentTimeMillis() },
    private val zoneProvider: () -> ZoneId = { ZoneId.systemDefault() }
) : ViewModel() {

    private val searchQueryFlow = MutableStateFlow("")
    private val filterTabFlow = MutableStateFlow(InventoryFilterTab.All)
    private val restockDaysFlow = MutableStateFlow(30)
    private val busyFlow = MutableStateFlow(false)

    private val _events = MutableSharedFlow<InventoryEvent>(extraBufferCapacity = 8)
    val events = _events.asSharedFlow()

    private val dataFlow = combine(
        container.medicationRepository.observeActiveMedications(),
        container.medicationRepository.observeActiveRules(),
        container.intakeAndInventoryRepository.observeInventoryOperations(),
        container.preferencesStore.preferencesFlow,
        container.photoStorageRepository.observeAllPhotos()
    ) { meds, rules, ops, prefs, photos ->
        InventoryDataBundle(meds, rules, ops, prefs, photos.groupBy { it.medId }
            .mapValues { (_, list) -> list.maxByOrNull { it.at }?.filePath })
    }

    private val calendarFlow = flow {
        while (true) {
            val zone = zoneProvider()
            emit(MedicationScheduleEngine.toLocalDate(clock(), zone) to zone)
            delay(60_000L)
        }
    }.distinctUntilChanged()

    // Project on data/date changes only. Typing in the search box must not re-generate 180 days.
    private val plannedData = combine(
        dataFlow,
        container.medicationRepository.observeScheduleRevisions(),
        container.intakeAndInventoryRepository.observeIntakeLogs(
            MedicationScheduleEngine.localDayBounds(MedicationScheduleEngine.toLocalDate(clock(), zoneProvider()), zoneProvider()).first,
            Long.MAX_VALUE
        ),
        restockDaysFlow,
        calendarFlow
    ) { bundle, revisions, logs, days, calendar ->
        bundle to InventoryDomainService.calculateScheduledRestockPlan(
            bundle.meds, bundle.rules, revisions, logs, calendar.first, days, calendar.second
        )
    }.flowOn(Dispatchers.Default)

    private val controlsFlow = combine(searchQueryFlow, filterTabFlow, busyFlow) { query, tab, busy ->
        InventoryControls(query, tab, busy)
    }

    val uiState: StateFlow<InventoryUiState> = combine(plannedData, controlsFlow) { (bundle, plan), controls ->
        buildUiState(bundle, controls, plan)
    }.stateIn(
        scope = viewModelScope,
        started = SharingStarted.WhileSubscribed(5_000),
        initialValue = InventoryUiState(loading = true)
    )

    fun updateSearch(query: String) {
        searchQueryFlow.value = query
    }

    fun selectFilter(tab: InventoryFilterTab) {
        filterTabFlow.value = tab
    }

    fun selectRestockTargetDays(days: Int) {
        restockDaysFlow.value = days.coerceIn(7, 180)
    }

    fun setDeductionMode(mode: InventoryDeductionMode) {
        viewModelScope.launch {
            container.preferencesStore.setInventoryDeductionMode(mode)
            _events.emit(
                InventoryEvent.ShowMessage(
                    if (mode == InventoryDeductionMode.Sort) "已切换为「分药后扣库存」" else "已切换为「确认服药后扣库存」"
                )
            )
        }
    }

    fun adjustStock(
        medId: String,
        action: String,
        amount: Double,
        unit: String,
        note: String?
    ) {
        viewModelScope.launch {
            busyFlow.value = true
            try {
                val op = container.intakeAndInventoryRepository.adjustInventory(
                    medId = medId,
                    action = action,
                    amount = amount,
                    unit = unit,
                    source = "manual",
                    note = note?.trim()?.ifEmpty { null },
                    canUndo = true,
                    nowMillis = clock()
                )
                val label = when (action) {
                    "add" -> "已补货 +${formatNum(amount)}${op.unit}，当前余 ${formatNum(op.newRemaining)}${op.unit}"
                    "deduct" -> "已扣减 ${formatNum(amount)}${op.unit}，当前余 ${formatNum(op.newRemaining)}${op.unit}"
                    "mark_empty" -> "已标记为用完（0${op.unit}）"
                    else -> "已盘点更新为 ${formatNum(op.newRemaining)}${op.unit}"
                }
                _events.emit(InventoryEvent.ShowMessage(label))
            } catch (err: Throwable) {
                _events.emit(InventoryEvent.ShowMessage(err.message ?: "库存更新失败"))
            } finally {
                busyFlow.value = false
            }
        }
    }

    suspend fun byBarcode(value: String): InventoryMedCardUi? {
        val code = value.trim().ifEmpty { return null }
        val med = container.medicationRepository.listActiveMedications().singleOrNull { med ->
            val raw = med.identityJson ?: return@singleOrNull false
            val id = runCatching { MedboxJson.decodeFromString<MedicationIdentityData>(raw) }.getOrNull()
            id != null && (code in id.gtins || code in id.rawCodes || id.approvalNumber == code)
        } ?: return null
        return uiState.value.allCards.find { it.medId == med.id }
    }

    fun batchRestock(entries: List<Pair<String, Double>>) {
        if (entries.isEmpty() || busyFlow.value) return
        val seen = uiState.value.allCards.associateBy { it.medId }
        viewModelScope.launch {
            busyFlow.value = true
            try {
                val now = clock()
                container.database.withTransaction {
                  require(entries.distinctBy { it.first }.size == entries.size) { "请合并重复药品" }
                  for ((medId, addQty) in entries) {
                    require(addQty.isFinite() && addQty > 0.0) { "请核对数量" }
                    val med = container.medicationRepository.getMedication(medId)?.takeUnless { it.deleted }
                        ?: error("药品已移除")
                    val inv = IntakeAndInventoryRepository.decodeInventory(med.inventoryJson)
                    val unit = inv?.unit ?: med.doseUnit ?: "片"
                    val preview = seen[medId]
                    check(preview != null && preview.unit == unit && preview.medName == med.name &&
                        preview.dosageText == med.dosageText && preview.packageQuantity == inv?.packageQuantity
                    ) { "药品已变化，请核对" }
                    container.intakeAndInventoryRepository.adjustInventory(
                        medId = medId,
                        action = "add",
                        amount = addQty,
                        unit = unit,
                        source = "manual",
                        note = "批量补货入库",
                        canUndo = true,
                        nowMillis = now
                    )
                  }
                }
                _events.emit(InventoryEvent.ShowMessage("已补货 ${entries.size} 种"))
            } catch (err: Throwable) {
                _events.emit(InventoryEvent.ShowMessage(err.message ?: "批量补货失败"))
            } finally {
                busyFlow.value = false
            }
        }
    }

    fun undoOperation(operationId: String) {
        viewModelScope.launch {
            busyFlow.value = true
            try {
                val undoOp = container.intakeAndInventoryRepository.undoInventoryOperation(operationId, clock())
                _events.emit(
                    InventoryEvent.ShowMessage("已撤销库存变动，恢复为 ${formatNum(undoOp.newRemaining)}${undoOp.unit}")
                )
            } catch (err: Throwable) {
                _events.emit(InventoryEvent.ShowMessage(err.message ?: "无法撤销该库存操作"))
            } finally {
                busyFlow.value = false
            }
        }
    }

    private fun buildUiState(
        bundle: InventoryDataBundle,
        controls: InventoryControls,
        restockPlan: RestockPlan
    ): InventoryUiState {
        val today = restockPlan.today
        val shortages = restockPlan.needToBuy.associateBy { it.medId }
        val covered = restockPlan.sufficientMedIds.toSet()
        val review = restockPlan.uncalculated.associate { it.medId to it.reason }
        val medsById = bundle.meds.associateBy { it.id }

        val cards = bundle.meds.map { med ->
            val inv = IntakeAndInventoryRepository.decodeInventory(med.inventoryJson)
            val expiry = inv?.expiryLocalDate ?: med.expiryLocalDate
            val isExpired = InventoryUnitRules.isExpiredOn(expiry, today)
            val daysToExpiry = expiry?.takeIf { MedicationScheduleEngine.isLocalDate(it) }?.let {
                MedicationScheduleEngine.calendarDaysBetween(today, it).toInt()
            }
            val isExpiring = !isExpired && daysToExpiry != null && daysToExpiry in 0..30
            val (daily, _) = InventoryDomainService.estimateDailyConsumption(med, bundle.rules)
            val shortage = shortages[med.id]
            val daysLeft = when {
                isExpired || med.id in review -> null
                shortage != null -> shortage.daysLeft
                inv != null && daily > 0.0 -> {
                    val stockDays = floor(inv.remaining.coerceAtLeast(0.0) / daily).toInt()
                    val estimate = daysToExpiry?.let { minOf(stockDays, it + 1) } ?: stockDays
                    estimate.takeIf { it > restockPlan.targetDays }
                }
                else -> null
            }
            val threshold = inv?.let { InventoryDomainService.getLowStockThreshold(it) }
            val status = when {
                isExpired -> StockHealthStatus.Expired
                inv == null -> StockHealthStatus.Unset
                inv.remaining <= 0.0 -> StockHealthStatus.Empty
                threshold != null && inv.remaining <= threshold -> StockHealthStatus.Low
                shortage != null && daysLeft != null && daysLeft < 7 -> StockHealthStatus.DaysLow
                isExpiring -> StockHealthStatus.Expiring
                else -> StockHealthStatus.Ok
            }
            val unit = inv?.unit ?: med.doseUnit ?: "片"
            val summary = when {
                isExpired -> "已过期" + (inv?.let { " · 余 ${formatNum(it.remaining)}$unit" } ?: "")
                inv == null -> "未录入余量"
                med.id in review -> "余 ${formatNum(inv.remaining)}$unit · ${review[med.id]}"
                shortage != null && daysLeft != null ->
                    "余 ${formatNum(inv.remaining)}$unit · " + if (daysLeft == 0) "今日不足" else "${daysLeft}天后不足"
                med.id in covered && daysLeft == null ->
                    "余 ${formatNum(inv.remaining)}$unit · ${restockPlan.targetDays} 天内无需补购"
                inv.remaining <= 0.0 -> "已耗尽（0$unit）"
                daysLeft != null -> "余 ${formatNum(inv.remaining)}$unit · 约可用 $daysLeft 天"
                else -> "余 ${formatNum(inv.remaining)}$unit"
            }

            InventoryMedCardUi(
                medId = med.id,
                medName = med.name,
                dosageText = med.dosageText,
                remaining = inv?.remaining,
                unit = unit,
                packageQuantity = inv?.packageQuantity,
                packageUnit = inv?.packageUnit?.takeIf { it.isNotBlank() } ?: "盒",
                dailyConsumption = daily,
                daysLeft = daysLeft,
                expiryLocalDate = expiry,
                status = status,
                statusLabel = if (status == StockHealthStatus.Ok && med.id in review) "待核对" else statusLabel(status),
                stockSummaryText = summary,
                photoPath = bundle.photos[med.id],
                expiryAlert = isExpired || isExpiring
            )
        }.sortedWith(compareBy<InventoryMedCardUi> { it.status.urgencyOrder }
            .thenBy { it.daysLeft ?: Int.MAX_VALUE }.thenBy { it.medName })

        val q = controls.query.trim().lowercase()
        val matches = cards.filter { card ->
            q.isEmpty() || card.medName.lowercase().contains(q) || card.dosageText.lowercase().contains(q)
        }
        val groups = InventoryFilterTab.entries.associateWith { tab ->
            matches.filter { card -> when (tab) {
                InventoryFilterTab.All -> true
                InventoryFilterTab.Low -> card.status == StockHealthStatus.Low || card.status == StockHealthStatus.DaysLow
                InventoryFilterTab.Empty -> card.status == StockHealthStatus.Empty
                InventoryFilterTab.Expiring -> card.expiryAlert
                InventoryFilterTab.Unset -> card.remaining == null
            } }
        }

        val latestByMed = bundle.ops.groupBy { it.medId }
            .mapValues { (_, list) -> IntakeAndInventoryRepository.findLatestEffectiveOperation(list)?.id }

        val opRows = bundle.ops.take(60).map { op ->
            val isLatestUndoable = op.canUndo && op.action != "undo" && latestByMed[op.medId] == op.id
            InventoryOperationRowUi(
                id = op.id,
                medId = op.medId,
                medName = medsById[op.medId]?.name ?: "已移出药品",
                actionLabel = actionLabel(op.action),
                sourceLabel = sourceLabel(op.source),
                deltaText = if (op.delta >= 0) "+${formatNum(op.delta)}${op.unit}" else "${formatNum(op.delta)}${op.unit}",
                balanceTransition = "${formatNum(op.previousRemaining)} → ${formatNum(op.newRemaining)}${op.unit}",
                note = op.note,
                timestamp = op.timestamp,
                canUndo = isLatestUndoable
            )
        }

        return InventoryUiState(
            allCards = cards,
            loading = false,
            todayDate = today,
            totalMedCount = cards.size,
            scheduledCount = bundle.rules.filter { it.enabled && !it.deleted && it.medId in medsById }.distinctBy { it.medId }.size,
            trackedCount = cards.count { it.remaining != null },
            lowOrEmptyCount = cards.count {
                it.status in setOf(StockHealthStatus.Empty, StockHealthStatus.Low, StockHealthStatus.DaysLow)
            },
            expiringOrExpiredCount = cards.count { it.expiryAlert },
            filterCounts = groups.mapValues { it.value.size },
            deductionMode = bundle.prefs.inventoryDeductionMode,
            searchQuery = controls.query,
            filterTab = controls.tab,
            restockTargetDays = restockPlan.targetDays,
            items = groups.getValue(controls.tab),
            recentOperations = opRows,
            restockPlan = restockPlan,
            busy = controls.busy
        )
    }

    private fun statusLabel(s: StockHealthStatus): String = when (s) {
        StockHealthStatus.Expired -> "已过期"
        StockHealthStatus.Empty -> "已耗尽"
        StockHealthStatus.Low -> "低库存"
        StockHealthStatus.DaysLow -> "余量偏低"
        StockHealthStatus.Shortfall -> "需补充"
        StockHealthStatus.Expiring -> "临期"
        StockHealthStatus.Ok -> "充足"
        StockHealthStatus.Unset -> "未设库存"
    }

    private fun actionLabel(a: String): String = when (a) {
        "add" -> "补货入库"
        "deduct" -> "扣减库存"
        "set" -> "盘点修正"
        "mark_empty" -> "标记用完"
        "undo" -> "撤销变动"
        else -> "库存变动"
    }

    private fun sourceLabel(s: String): String = when (s) {
        "intake" -> "服药扣减"
        "wizard" -> "分药预扣"
        "pill_counter" -> "拍照数药片"
        "undo" -> "撤销恢复"
        "ai" -> "AI 助手"
        else -> "手动操作"
    }

    private fun formatNum(v: Double): String =
        if (v % 1.0 == 0.0) v.toInt().toString()
        else v.toBigDecimal().stripTrailingZeros().toPlainString()

    private data class InventoryDataBundle(
        val meds: List<MedicationEntity>,
        val rules: List<ReminderRuleEntity>,
        val ops: List<InventoryOperationEntity>,
        val prefs: NativeUserPreferences,
        val photos: Map<String, String?>
    )

    private data class InventoryControls(
        val query: String,
        val tab: InventoryFilterTab,
        val busy: Boolean
    )

    companion object {
        fun factory(container: NativeAppContainer): ViewModelProvider.Factory =
            object : ViewModelProvider.Factory {
                @Suppress("UNCHECKED_CAST")
                override fun <T : ViewModel> create(modelClass: Class<T>): T {
                    return InventoryViewModel(container) as T
                }
            }
    }
}
