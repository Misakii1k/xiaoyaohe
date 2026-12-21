package com.medbox.app.nativeapp.ui.medications

import androidx.lifecycle.ViewModel
import androidx.lifecycle.ViewModelProvider
import androidx.lifecycle.viewModelScope
import com.medbox.app.nativeapp.NativeAppContainer
import com.medbox.app.nativeapp.data.entity.MedicationEntity
import com.medbox.app.nativeapp.data.entity.MedicationIdentityData
import com.medbox.app.nativeapp.data.entity.PhotoEntity
import com.medbox.app.nativeapp.data.entity.ReminderPeriodEntity
import com.medbox.app.nativeapp.data.entity.ReminderRuleEntity
import com.medbox.app.nativeapp.data.repository.IntakeAndInventoryRepository
import com.medbox.app.nativeapp.data.repository.InventoryUnitRules
import com.medbox.app.nativeapp.data.repository.MedboxJson
import com.medbox.app.nativeapp.domain.inventory.InventoryDomainService
import com.medbox.app.nativeapp.domain.schedule.MedicationScheduleEngine
import kotlinx.coroutines.flow.MutableSharedFlow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asSharedFlow
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.stateIn
import kotlinx.coroutines.launch
import kotlinx.serialization.encodeToString
import java.time.ZoneId
import java.util.UUID

enum class MedCategoryFilter(val label: String) {
    All("全部"),
    Daily("日常服用"),
    Standby("家庭常备"),
    LowStock("库存预警")
}

enum class MedSortOption(val label: String) {
    UpdatedDesc("最近更新"),
    NameAsc("名称排序"),
    StockAsc("库存紧张优先"),
    SlotOrder("按时段排序")
}

enum class MedStockBadgeState {
    None,
    Ok,
    Low,
    Empty,
    Expiring,
    Expired
}

data class MedicationCardUi(
    val id: String,
    val name: String,
    val dosageText: String,
    val doseLabel: String,
    val slots: List<String>,
    val slotLabels: List<String>,
    val isDailyActive: Boolean,
    val reminderEnabled: Boolean,
    val stockSummary: String?,
    val stockBadgeState: MedStockBadgeState,
    val expiryLocalDate: String?,
    val photoPath: String?,
    val updatedAt: Long,
    val remainingValue: Double?,
    val selected: Boolean,
    val daysLeft: Int? = null,
    val stockUnit: String = "",
    val packageSize: Double? = null,
    val instructions: String = ""
)

data class MedicationsUiState(
    val loading: Boolean = true,
    val totalMedCount: Int = 0,
    val dailyCount: Int = 0,
    val standbyCount: Int = 0,
    val lowStockCount: Int = 0,
    val searchQuery: String = "",
    val categoryFilter: MedCategoryFilter = MedCategoryFilter.All,
    val sortOption: MedSortOption = MedSortOption.UpdatedDesc,
    val batchMode: Boolean = false,
    val selectedIds: Set<String> = emptySet(),
    val items: List<MedicationCardUi> = emptyList(),
    val availablePeriods: List<ReminderPeriodEntity> = emptyList(),
    val busy: Boolean = false
)

sealed interface MedicationsEvent {
    data class ShowUndoDelete(val message: String, val deletedMedIds: List<String>) : MedicationsEvent
    data class ShowMessage(val message: String) : MedicationsEvent
}

class MedicationsViewModel(
    private val container: NativeAppContainer,
    private val clock: () -> Long = { System.currentTimeMillis() },
    private val zoneProvider: () -> ZoneId = { ZoneId.systemDefault() }
) : ViewModel() {

    private val searchQueryFlow = MutableStateFlow("")
    private val categoryFilterFlow = MutableStateFlow(MedCategoryFilter.All)
    private val sortOptionFlow = MutableStateFlow(MedSortOption.UpdatedDesc)
    private val batchModeFlow = MutableStateFlow(false)
    private val selectedIdsFlow = MutableStateFlow<Set<String>>(emptySet())
    private val busyFlow = MutableStateFlow(false)

    private val _events = MutableSharedFlow<MedicationsEvent>(extraBufferCapacity = 8)
    val events = _events.asSharedFlow()

    init {
        viewModelScope.launch {
            runCatching {
                container.medicationRepository.seedDefaultReminderPeriodsIfEmpty(clock())
            }
        }
    }

    private val rawDataFlow = combine(
        container.medicationRepository.observeActiveMedications(),
        container.medicationRepository.observeActiveRules(),
        container.medicationRepository.observeReminderPeriods(),
        container.photoStorageRepository.observeAllPhotos()
    ) { meds, rules, periods, photos ->
        RawMedicationsBundle(meds, rules, periods, photos)
    }

    private val filterControlsFlow = combine(
        searchQueryFlow,
        categoryFilterFlow,
        sortOptionFlow,
        batchModeFlow,
        selectedIdsFlow
    ) { query, filter, sort, batchMode, selectedIds ->
        FilterControlsState(query, filter, sort, batchMode, selectedIds)
    }

    val uiState: StateFlow<MedicationsUiState> = combine(
        rawDataFlow,
        filterControlsFlow,
        busyFlow
    ) { raw, controls, busy ->
        buildUiState(raw, controls, busy)
    }.stateIn(
        scope = viewModelScope,
        started = SharingStarted.WhileSubscribed(5_000),
        initialValue = MedicationsUiState(loading = true)
    )

    fun updateSearchQuery(query: String) {
        searchQueryFlow.value = query
    }

    fun selectCategory(filter: MedCategoryFilter) {
        categoryFilterFlow.value = filter
    }

    fun selectSort(sort: MedSortOption) {
        sortOptionFlow.value = sort
    }

    fun toggleBatchMode(enabled: Boolean? = null) {
        val next = enabled ?: !batchModeFlow.value
        batchModeFlow.value = next
        if (!next) {
            selectedIdsFlow.value = emptySet()
        }
    }

    fun toggleSelection(medId: String) {
        val current = selectedIdsFlow.value
        selectedIdsFlow.value = if (medId in current) current - medId else current + medId
    }

    fun toggleSelectAllVisible() {
        val visibleIds = uiState.value.items.map { it.id }.toSet()
        if (visibleIds.isEmpty()) return
        val current = selectedIdsFlow.value
        selectedIdsFlow.value = if (visibleIds.all { it in current }) {
            current - visibleIds
        } else {
            current + visibleIds
        }
    }

    fun batchSetReminderEnabled(enabled: Boolean, ids: List<String> = selectedIdsFlow.value.toList()) {
        if (ids.isEmpty()) return
        viewModelScope.launch {
            busyFlow.value = true
            try {
                val now = clock()
                val today = MedicationScheduleEngine.toLocalDate(now, zoneProvider())
                val periodsBySlot = container.medicationRepository.listReminderPeriods().associateBy { it.slot }
                val allRules = container.medicationRepository.listActiveRules().groupBy { it.medId }
                var affected = 0
                for (medId in ids) {
                    val med = container.medicationRepository.getMedication(medId) ?: continue
                    val existingRules = allRules[medId].orEmpty()
                    val slots = decodeSlots(med.slotsJson)
                    val updatedRules = if (existingRules.isNotEmpty()) {
                        existingRules.map { it.copy(enabled = enabled, updatedAt = now) }
                    } else if (enabled) {
                        val targetSlots = slots.ifEmpty { listOf("morning") }
                        targetSlots.map { slot ->
                            ReminderRuleEntity(
                                id = "rule_${UUID.randomUUID()}",
                                medId = med.id,
                                slot = slot,
                                time = periodsBySlot[slot]?.time ?: defaultSlotTime(slot),
                                daysOfWeekJson = med.daysOfWeekJson,
                                enabled = true,
                                deleted = false,
                                createdAt = now,
                                updatedAt = now
                            )
                        }
                    } else {
                        emptyList()
                    }
                    val updatedMed = med.copy(
                        slotsJson = if (enabled && slots.isEmpty()) MedboxJson.encodeToString(listOf("morning")) else med.slotsJson,
                        updatedAt = now
                    )
                    container.medicationRepository.saveMedicationWithRules(updatedMed, updatedRules, today, now)
                    affected++
                }
                runCatching { container.alarmScheduler.reconcileFromDatabase(now) }
                batchModeFlow.value = false
                selectedIdsFlow.value = emptySet()
                _events.emit(
                    MedicationsEvent.ShowMessage(
                        if (enabled) "已为 $affected 款药品开启定时提醒" else "已暂停 $affected 款药品的定时提醒"
                    )
                )
            } catch (err: Throwable) {
                _events.emit(MedicationsEvent.ShowMessage(err.message ?: "批量操作失败，请重试"))
            } finally {
                busyFlow.value = false
            }
        }
    }

    suspend fun recentDoses(id: String) = container.database.intakeLogDao().listByMedId(id).take(5)

    fun restock(card: MedicationCardUi, amount: Double) {
        if (busyFlow.value || amount <= 0.0 || !amount.isFinite()) return
        viewModelScope.launch {
            busyFlow.value = true
            try {
                val current = container.medicationRepository.getMedication(card.id)
                check(current != null && !current.deleted && current.updatedAt == card.updatedAt) { "药品已变化，请核对" }
                container.intakeAndInventoryRepository.adjustInventory(
                    medId = card.id, action = "add", amount = amount, unit = card.stockUnit,
                    source = "manual", canUndo = true, nowMillis = clock()
                )
                _events.emit(MedicationsEvent.ShowMessage("已补货"))
            } catch (e: Exception) {
                _events.emit(MedicationsEvent.ShowMessage(e.message ?: "补货失败"))
            } finally {
                busyFlow.value = false
            }
        }
    }

    fun batchUpdateSlots(newSlots: List<String>) {
        val ids = selectedIdsFlow.value.toList()
        if (ids.isEmpty() || newSlots.isEmpty()) return
        viewModelScope.launch {
            busyFlow.value = true
            try {
                val now = clock()
                val today = MedicationScheduleEngine.toLocalDate(now, zoneProvider())
                val periodsBySlot = container.medicationRepository.listReminderPeriods().associateBy { it.slot }
                val allRules = container.medicationRepository.listActiveRules().groupBy { it.medId }
                val cleanSlots = newSlots.distinct()
                var affected = 0
                for (medId in ids) {
                    val med = container.medicationRepository.getMedication(medId) ?: continue
                    val existingBySlot = allRules[medId].orEmpty().associateBy { it.slot }
                    val nextRules = cleanSlots.map { slot ->
                        val prev = existingBySlot[slot]
                        prev?.copy(enabled = true, deleted = false, updatedAt = now)
                            ?: ReminderRuleEntity(
                                id = "rule_${UUID.randomUUID()}",
                                medId = med.id,
                                slot = slot,
                                time = periodsBySlot[slot]?.time ?: defaultSlotTime(slot),
                                daysOfWeekJson = med.daysOfWeekJson,
                                enabled = true,
                                deleted = false,
                                createdAt = now,
                                updatedAt = now
                            )
                    }
                    val updatedMed = med.copy(
                        slotsJson = MedboxJson.encodeToString(cleanSlots),
                        updatedAt = now
                    )
                    container.medicationRepository.saveMedicationWithRules(updatedMed, nextRules, today, now)
                    affected++
                }
                runCatching { container.alarmScheduler.reconcileFromDatabase(now) }
                batchModeFlow.value = false
                selectedIdsFlow.value = emptySet()
                _events.emit(MedicationsEvent.ShowMessage("已调整 $affected 款药品的服药时段"))
            } catch (err: Throwable) {
                _events.emit(MedicationsEvent.ShowMessage(err.message ?: "批量改时段失败，请重试"))
            } finally {
                busyFlow.value = false
            }
        }
    }

    fun batchSoftDeleteSelected() {
        val ids = selectedIdsFlow.value.toList()
        if (ids.isEmpty()) return
        softDeleteMedications(ids)
    }

    fun softDeleteMedications(medIds: List<String>) {
        if (medIds.isEmpty()) return
        viewModelScope.launch {
            busyFlow.value = true
            try {
                val now = clock()
                val today = MedicationScheduleEngine.toLocalDate(now, zoneProvider())
                val deleted = mutableListOf<String>()
                for (id in medIds) {
                    if (container.medicationRepository.softDeleteMedication(id, today, now)) {
                        deleted.add(id)
                    }
                }
                runCatching { container.alarmScheduler.reconcileFromDatabase(now) }
                batchModeFlow.value = false
                selectedIdsFlow.value = emptySet()
                if (deleted.isNotEmpty()) {
                    val label = if (deleted.size == 1) "已移出药箱（1 款药品）" else "已移出药箱（${deleted.size} 款药品）"
                    _events.emit(MedicationsEvent.ShowUndoDelete(label, deleted))
                }
            } catch (err: Throwable) {
                _events.emit(MedicationsEvent.ShowMessage(err.message ?: "删除失败，请重试"))
            } finally {
                busyFlow.value = false
            }
        }
    }

    fun restoreDeletedMedications(medIds: List<String>) {
        if (medIds.isEmpty()) return
        viewModelScope.launch {
            busyFlow.value = true
            try {
                val now = clock()
                val today = MedicationScheduleEngine.toLocalDate(now, zoneProvider())
                var restored = 0
                for (id in medIds) {
                    if (container.medicationRepository.restoreMedication(id, today, now)) {
                        restored++
                    }
                }
                runCatching { container.alarmScheduler.reconcileFromDatabase(now) }
                if (restored > 0) {
                    _events.emit(MedicationsEvent.ShowMessage("已恢复 $restored 款药品"))
                }
            } catch (err: Throwable) {
                _events.emit(MedicationsEvent.ShowMessage(err.message ?: "恢复失败，请重试"))
            } finally {
                busyFlow.value = false
            }
        }
    }

    private fun buildUiState(
        raw: RawMedicationsBundle,
        controls: FilterControlsState,
        busy: Boolean
    ): MedicationsUiState {
        val today = MedicationScheduleEngine.toLocalDate(clock(), zoneProvider())
        val rulesByMed = raw.rules.groupBy { it.medId }
        val periodsBySlot = raw.periods.associateBy { it.slot }
        val photoByMed = raw.photos
            .groupBy { it.medId }
            .mapValues { (_, list) -> list.maxByOrNull { it.at } }

        val allCards = raw.meds.map { med ->
            val medRules = rulesByMed[med.id].orEmpty()
            val enabledRules = medRules.filter { it.enabled && !it.deleted }
            val slots = enabledRules.map { it.slot }.ifEmpty { decodeSlots(med.slotsJson) }.distinct()
            val isDailyActive = enabledRules.isNotEmpty()
            val inventory = IntakeAndInventoryRepository.decodeInventory(med.inventoryJson)
            val expiry = inventory?.expiryLocalDate ?: med.expiryLocalDate
            val isExpired = InventoryUnitRules.isExpiredOn(expiry, today)
            val daysUntilExpiry = expiry?.takeIf { MedicationScheduleEngine.isLocalDate(it) }?.let {
                MedicationScheduleEngine.calendarDaysBetween(today, it).toInt()
            }
            val isExpiringSoon = !isExpired && daysUntilExpiry != null && daysUntilExpiry in 0..30
            val lowThreshold = inventory?.let { InventoryDomainService.getLowStockThreshold(it) }

            val stockState = when {
                isExpired -> MedStockBadgeState.Expired
                inventory == null -> MedStockBadgeState.None
                inventory.remaining <= 0.0 -> MedStockBadgeState.Empty
                lowThreshold != null && inventory.remaining <= lowThreshold -> MedStockBadgeState.Low
                isExpiringSoon -> MedStockBadgeState.Expiring
                else -> MedStockBadgeState.Ok
            }

            val stockSummary = when {
                isExpired -> "已过期"
                inventory != null -> {
                    val qty = formatNumber(inventory.remaining)
                    if (inventory.remaining <= 0.0) "已耗尽" else "余 $qty${inventory.unit}"
                }
                else -> null
            }

            val doseLabel = when {
                med.doseQuantity != null && !med.doseUnit.isNullOrBlank() ->
                    "每次 ${formatNumber(med.doseQuantity)}${med.doseUnit}"
                med.amountPerDose.isNotBlank() -> "每次 ${med.amountPerDose}"
                else -> "按需/医嘱"
            }

            MedicationCardUi(
                id = med.id,
                name = med.name,
                dosageText = med.dosageText,
                doseLabel = doseLabel,
                slots = slots,
                slotLabels = slots.map { resolveSlotLabel(it, periodsBySlot[it]?.name) },
                isDailyActive = isDailyActive,
                reminderEnabled = enabledRules.isNotEmpty(),
                stockSummary = stockSummary,
                stockBadgeState = stockState,
                expiryLocalDate = expiry,
                photoPath = photoByMed[med.id]?.filePath,
                updatedAt = med.updatedAt,
                remainingValue = inventory?.remaining,
                stockUnit = inventory?.unit ?: med.doseUnit.orEmpty(),
                packageSize = inventory?.packageQuantity,
                instructions = med.notes.orEmpty(),
                daysLeft = if (inventory != null && inventory.remaining > 0 && !isExpired) {
                    val daily = InventoryDomainService.estimateDailyConsumption(med, enabledRules).first
                    if (daily > 0) {
                        val days = (inventory.remaining / daily).toInt()
                        daysUntilExpiry?.let { minOf(days, it + 1) } ?: days
                    } else null
                } else null,
                selected = med.id in controls.selectedIds
            )
        }

        val dailyCount = allCards.count { it.isDailyActive }
        val standbyCount = allCards.count { !it.isDailyActive }
        val lowStockCount = allCards.count {
            it.stockBadgeState == MedStockBadgeState.Low ||
                it.stockBadgeState == MedStockBadgeState.Empty ||
                it.stockBadgeState == MedStockBadgeState.Expiring ||
                it.stockBadgeState == MedStockBadgeState.Expired
        }

        val query = controls.searchQuery.trim().lowercase()
        val medLookup = raw.meds.associateBy { it.id }

        val filtered = allCards.filter { card ->
            val categoryMatch = when (controls.categoryFilter) {
                MedCategoryFilter.All -> true
                MedCategoryFilter.Daily -> card.isDailyActive
                MedCategoryFilter.Standby -> !card.isDailyActive
                MedCategoryFilter.LowStock -> card.stockBadgeState in setOf(
                    MedStockBadgeState.Low,
                    MedStockBadgeState.Empty,
                    MedStockBadgeState.Expiring,
                    MedStockBadgeState.Expired
                )
            }
            if (!categoryMatch) return@filter false
            if (query.isEmpty()) return@filter true

            val rawMed = medLookup[card.id]
            val identity = rawMed?.identityJson?.let {
                runCatching { MedboxJson.decodeFromString<MedicationIdentityData>(it) }.getOrNull()
            }
            card.name.lowercase().contains(query) ||
                card.dosageText.lowercase().contains(query) ||
                card.doseLabel.lowercase().contains(query) ||
                rawMed?.notes?.lowercase()?.contains(query) == true ||
                identity?.aliases?.any { it.lowercase().contains(query) } == true ||
                identity?.brand?.lowercase()?.contains(query) == true ||
                identity?.genericName?.lowercase()?.contains(query) == true ||
                identity?.approvalNumber?.lowercase()?.contains(query) == true
        }

        val sorted = when (controls.sortOption) {
            MedSortOption.UpdatedDesc -> filtered.sortedByDescending { it.updatedAt }
            MedSortOption.NameAsc -> filtered.sortedBy { it.name.lowercase() }
            MedSortOption.StockAsc -> filtered.sortedWith(
                compareBy<MedicationCardUi> { stockUrgencyRank(it.stockBadgeState) }
                    .thenBy { it.remainingValue ?: Double.MAX_VALUE }
                    .thenBy { it.name }
            )
            MedSortOption.SlotOrder -> filtered.sortedWith(
                compareBy<MedicationCardUi> { it.slots.minOfOrNull(::slotOrder) ?: 99 }
                    .thenBy { it.name }
            )
        }

        val validSelected = controls.selectedIds.filter { id -> raw.meds.any { it.id == id } }.toSet()

        return MedicationsUiState(
            loading = false,
            totalMedCount = allCards.size,
            dailyCount = dailyCount,
            standbyCount = standbyCount,
            lowStockCount = lowStockCount,
            searchQuery = controls.searchQuery,
            categoryFilter = controls.categoryFilter,
            sortOption = controls.sortOption,
            batchMode = controls.batchMode,
            selectedIds = validSelected,
            items = sorted,
            availablePeriods = raw.periods.sortedBy { slotOrder(it.slot) },
            busy = busy
        )
    }

    private fun decodeSlots(json: String): List<String> =
        runCatching { MedboxJson.decodeFromString<List<String>>(json) }.getOrDefault(emptyList())

    private fun stockUrgencyRank(state: MedStockBadgeState): Int = when (state) {
        MedStockBadgeState.Expired -> 0
        MedStockBadgeState.Empty -> 1
        MedStockBadgeState.Low -> 2
        MedStockBadgeState.Expiring -> 3
        MedStockBadgeState.Ok -> 4
        MedStockBadgeState.None -> 5
    }

    private fun slotOrder(slot: String): Int = when (slot) {
        "morning" -> 0
        "noon" -> 1
        "evening" -> 2
        "bedtime" -> 3
        else -> 10
    }

    private fun defaultSlotTime(slot: String): String = when (slot) {
        "morning" -> "08:00"
        "noon" -> "12:00"
        "evening" -> "18:00"
        "bedtime" -> "21:30"
        else -> "09:00"
    }

    private fun resolveSlotLabel(slot: String, customName: String?): String = when (slot) {
        "morning" -> customName?.takeIf { it.isNotBlank() } ?: "早上"
        "noon" -> customName?.takeIf { it.isNotBlank() } ?: "中午"
        "evening" -> customName?.takeIf { it.isNotBlank() } ?: "晚上"
        "bedtime" -> customName?.takeIf { it.isNotBlank() } ?: "睡前"
        else -> customName?.takeIf { it.isNotBlank() } ?: "自定义"
    }

    private fun formatNumber(value: Double): String =
        if (value % 1.0 == 0.0) value.toInt().toString()
        else value.toBigDecimal().stripTrailingZeros().toPlainString()

    private data class RawMedicationsBundle(
        val meds: List<MedicationEntity>,
        val rules: List<ReminderRuleEntity>,
        val periods: List<ReminderPeriodEntity>,
        val photos: List<PhotoEntity>
    )

    private data class FilterControlsState(
        val searchQuery: String,
        val categoryFilter: MedCategoryFilter,
        val sortOption: MedSortOption,
        val batchMode: Boolean,
        val selectedIds: Set<String>
    )

    companion object {
        fun factory(container: NativeAppContainer): ViewModelProvider.Factory =
            object : ViewModelProvider.Factory {
                @Suppress("UNCHECKED_CAST")
                override fun <T : ViewModel> create(modelClass: Class<T>): T {
                    return MedicationsViewModel(container) as T
                }
            }
    }
}
