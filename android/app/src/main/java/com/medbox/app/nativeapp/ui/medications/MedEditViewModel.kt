package com.medbox.app.nativeapp.ui.medications

import androidx.lifecycle.ViewModel
import androidx.lifecycle.ViewModelProvider
import androidx.lifecycle.viewModelScope
import com.medbox.app.nativeapp.NativeAppContainer
import com.medbox.app.nativeapp.data.entity.MedicationEntity
import com.medbox.app.nativeapp.data.entity.MedicationIdentityData
import com.medbox.app.nativeapp.data.entity.MedicationInventoryData
import com.medbox.app.nativeapp.data.entity.ReminderPeriodEntity
import com.medbox.app.nativeapp.data.entity.ReminderRuleEntity
import com.medbox.app.nativeapp.data.repository.IntakeAndInventoryRepository
import com.medbox.app.nativeapp.data.repository.MedboxJson
import com.medbox.app.nativeapp.domain.inventory.InventoryDomainService
import com.medbox.app.nativeapp.domain.inventory.StructuredDoseSuggestion
import com.medbox.app.nativeapp.domain.schedule.MedicationScheduleEngine
import kotlinx.coroutines.flow.MutableSharedFlow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asSharedFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import kotlinx.serialization.encodeToString
import java.time.ZoneId
import java.util.UUID

enum class MedUsageMode(val label: String) {
    Daily("日常定时"),
    Standby("家庭常备")
}

data class MedEditFormState(
    val loading: Boolean = true,
    val isEditing: Boolean = false,
    val medId: String? = null,
    val step: Int = 1,
    // Step 1: Basic Profile & Identity & Photo
    val name: String = "",
    val dosageText: String = "",
    val usageMode: MedUsageMode = MedUsageMode.Daily,
    val notes: String = "",
    val approvalNumber: String = "",
    val brand: String = "",
    val genericName: String = "",
    val aliasesText: String = "",
    val barcodeText: String = "",
    val existingPhotoPath: String? = null,
    val pendingPhotoBytes: ByteArray? = null,
    val pendingPhotoMime: String = "image/jpeg",
    val removeExistingPhoto: Boolean = false,
    // Step 2: Dosage & Schedule
    val amountPerDose: String = "1片",
    val doseQuantity: Double = 1.0,
    val doseUnit: String = "片",
    val doseConfirmed: Boolean = true,
    val doseSuggestion: StructuredDoseSuggestion? = null,
    val mealRels: Set<String> = emptySet(),
    val availablePeriods: List<ReminderPeriodEntity> = emptyList(),
    val selectedSlots: Set<String> = setOf("morning"),
    val slotTimes: Map<String, String> = mapOf(
        "morning" to "08:00",
        "noon" to "12:00",
        "evening" to "18:00",
        "bedtime" to "21:30"
    ),
    val reminderMode: String = "strong",
    val daysOfWeek: Set<Int> = emptySet(), // empty = every day
    val cycleEnabled: Boolean = false,
    val cycleActiveDays: Int = 21,
    val cycleRestDays: Int = 7,
    val cycleStartDate: String = "",
    // Step 3: Inventory & Expiry
    val inventoryEnabled: Boolean = true,
    val stockRemaining: Double = 30.0,
    val stockUnit: String = "片",
    val packageQuantityText: String = "30",
    val packageUnit: String = "盒",
    val lowThresholdText: String = "",
    val expiryLocalDate: String = "",
    // Validation & persistence state
    val nameError: String? = null,
    val scheduleError: String? = null,
    val saving: Boolean = false,
    val errorMessage: String? = null
) {
    override fun equals(other: Any?): Boolean {
        if (this === other) return true
        if (other !is MedEditFormState) return false
        return loading == other.loading &&
            isEditing == other.isEditing &&
            medId == other.medId &&
            step == other.step &&
            name == other.name &&
            dosageText == other.dosageText &&
            usageMode == other.usageMode &&
            notes == other.notes &&
            approvalNumber == other.approvalNumber &&
            brand == other.brand &&
            genericName == other.genericName &&
            aliasesText == other.aliasesText &&
            barcodeText == other.barcodeText &&
            existingPhotoPath == other.existingPhotoPath &&
            pendingPhotoBytes.contentEquals(other.pendingPhotoBytes) &&
            pendingPhotoMime == other.pendingPhotoMime &&
            removeExistingPhoto == other.removeExistingPhoto &&
            amountPerDose == other.amountPerDose &&
            doseQuantity == other.doseQuantity &&
            doseUnit == other.doseUnit &&
            doseConfirmed == other.doseConfirmed &&
            doseSuggestion == other.doseSuggestion &&
            mealRels == other.mealRels &&
            availablePeriods == other.availablePeriods &&
            selectedSlots == other.selectedSlots &&
            slotTimes == other.slotTimes &&
            reminderMode == other.reminderMode &&
            daysOfWeek == other.daysOfWeek &&
            cycleEnabled == other.cycleEnabled &&
            cycleActiveDays == other.cycleActiveDays &&
            cycleRestDays == other.cycleRestDays &&
            cycleStartDate == other.cycleStartDate &&
            inventoryEnabled == other.inventoryEnabled &&
            stockRemaining == other.stockRemaining &&
            stockUnit == other.stockUnit &&
            packageQuantityText == other.packageQuantityText &&
            packageUnit == other.packageUnit &&
            lowThresholdText == other.lowThresholdText &&
            expiryLocalDate == other.expiryLocalDate &&
            nameError == other.nameError &&
            scheduleError == other.scheduleError &&
            saving == other.saving &&
            errorMessage == other.errorMessage
    }

    override fun hashCode(): Int {
        var result = name.hashCode()
        result = 31 * result + step
        result = 31 * result + (medId?.hashCode() ?: 0)
        result = 31 * result + (pendingPhotoBytes?.contentHashCode() ?: 0)
        return result
    }
}

sealed interface MedEditEvent {
    data class Saved(val medId: String, val isNew: Boolean, val medName: String) : MedEditEvent
    data class Deleted(val medId: String, val medName: String) : MedEditEvent
}

class MedEditViewModel(
    private val container: NativeAppContainer,
    private val editingMedId: String?,
    private val clock: () -> Long = { System.currentTimeMillis() },
    private val zoneProvider: () -> ZoneId = { ZoneId.systemDefault() }
) : ViewModel() {

    private val _state = MutableStateFlow(MedEditFormState(loading = true, isEditing = editingMedId != null, medId = editingMedId))
    val state: StateFlow<MedEditFormState> = _state.asStateFlow()

    private val _events = MutableSharedFlow<MedEditEvent>(extraBufferCapacity = 4)
    val events = _events.asSharedFlow()

    private var loadedEntity: MedicationEntity? = null
    private var loadedRulesBySlot: Map<String, ReminderRuleEntity> = emptyMap()
    private val _queue = MutableStateFlow<List<ScannedMedicine>>(emptyList())
    internal val queue = _queue.asStateFlow()
    internal val existingMeds = container.medicationRepository.observeActiveMedications()

    internal fun importScans(items: List<ScannedMedicine>) {
        if (items.isEmpty() || _state.value.saving) return
        if (items.size > 1 && !_state.value.isEditing) _queue.value = items.drop(1)
        _state.update { it.applyLabel(items.first()) }
    }

    private fun MedEditFormState.applyLabel(item: ScannedMedicine): MedEditFormState {
        val fresh = !isEditing && name.isBlank() && dosageText.isBlank() &&
            amountPerDose == "1片" && stockRemaining == 30.0 && packageQuantityText == "30"
        return copy(
            name = item.name, nameError = null,
            dosageText = item.dosageText.ifBlank { dosageText },
            approvalNumber = item.approvalNumber.ifBlank { approvalNumber },
            amountPerDose = if (fresh) "" else amountPerDose,
            doseConfirmed = !fresh && doseConfirmed,
            selectedSlots = if (fresh) emptySet() else selectedSlots,
            usageMode = if (fresh) MedUsageMode.Standby else usageMode,
            inventoryEnabled = !fresh && inventoryEnabled,
            stockRemaining = if (fresh) 0.0 else stockRemaining,
            packageQuantityText = if (fresh) item.packageQuantity?.toString().orEmpty() else packageQuantityText,
            stockUnit = if (fresh) item.unit.ifBlank { stockUnit } else stockUnit
        )
    }

    internal fun advanceScan() {
        val next = _queue.value.firstOrNull() ?: return
        _queue.value = _queue.value.drop(1)
        val cur = _state.value
        _state.value = MedEditFormState(
            loading = false, availablePeriods = cur.availablePeriods,
            slotTimes = cur.availablePeriods.associate { it.slot to it.time },
            cycleStartDate = MedicationScheduleEngine.toLocalDate(clock(), zoneProvider())
        ).applyLabel(next)
    }

    init {
        loadInitialData()
    }

    private fun loadInitialData() {
        viewModelScope.launch {
            val now = clock()
            val today = MedicationScheduleEngine.toLocalDate(now, zoneProvider())
            runCatching { container.medicationRepository.seedDefaultReminderPeriodsIfEmpty(now) }
            val periods = container.medicationRepository.listReminderPeriods().sortedBy { slotOrder(it.slot) }
            val defaultTimes = mutableMapOf(
                "morning" to "08:00",
                "noon" to "12:00",
                "evening" to "18:00",
                "bedtime" to "21:30"
            )
            periods.forEach { p -> if (p.time.isNotBlank()) defaultTimes[p.slot] = p.time }

            if (editingMedId == null) {
                _state.update {
                    it.copy(
                        loading = false,
                        availablePeriods = periods,
                        slotTimes = defaultTimes,
                        cycleStartDate = today
                    )
                }
                return@launch
            }

            val med = container.medicationRepository.getMedication(editingMedId)
            if (med == null) {
                _state.update {
                    it.copy(
                        loading = false,
                        availablePeriods = periods,
                        slotTimes = defaultTimes,
                        errorMessage = "未找到该药品记录"
                    )
                }
                return@launch
            }
            loadedEntity = med
            val allRules = container.medicationRepository.listActiveRules().filter { it.medId == med.id }
            loadedRulesBySlot = allRules.associateBy { it.slot }

            val enabledRules = allRules.filter { it.enabled && !it.deleted }
            val slotsFromMed = runCatching { MedboxJson.decodeFromString<List<String>>(med.slotsJson) }.getOrDefault(emptyList())
            val selectedSlots = enabledRules.map { it.slot }.ifEmpty { slotsFromMed }.toSet()
            val times = defaultTimes.toMutableMap()
            allRules.forEach { r -> if (r.time.isNotBlank()) times[r.slot] = r.time }

            val mealRels = runCatching { MedboxJson.decodeFromString<List<String>>(med.mealRelsJson) }.getOrDefault(emptyList()).toSet()
            val days = runCatching { MedboxJson.decodeFromString<List<Int>>(med.daysOfWeekJson) }.getOrDefault(emptyList()).filter { it in 0..6 }.toSet()
            val firstCycleRule = enabledRules.firstOrNull { it.cycleActiveDays != null && it.cycleActiveDays > 0 }

            val inventory = IntakeAndInventoryRepository.decodeInventory(med.inventoryJson)
            val identity = med.identityJson?.let {
                runCatching { MedboxJson.decodeFromString<MedicationIdentityData>(it) }.getOrNull()
            }
            val latestPhoto = container.photoStorageRepository.observeAllPhotos()
            // Read current photo directly via DB snapshot through list (or find in photoDao via repository)
            val photoPath = container.database.photoDao().listByMedId(med.id).maxByOrNull { it.at }?.filePath

            val suggestion = InventoryDomainService.suggestStructuredDose(med.amountPerDose, inventory?.unit)
            val resolvedQty = med.doseQuantity ?: suggestion?.quantity ?: 1.0
            val resolvedUnit = med.doseUnit?.takeIf { it.isNotBlank() } ?: suggestion?.unit ?: inventory?.unit ?: "片"

            _state.update {
                it.copy(
                    loading = false,
                    isEditing = true,
                    medId = med.id,
                    name = med.name,
                    dosageText = med.dosageText,
                    usageMode = if (enabledRules.isNotEmpty()) MedUsageMode.Daily else MedUsageMode.Standby,
                    notes = med.notes,
                    approvalNumber = identity?.approvalNumber.orEmpty(),
                    brand = identity?.brand.orEmpty(),
                    genericName = identity?.genericName.orEmpty(),
                    aliasesText = identity?.aliases.orEmpty().joinToString("、"),
                    barcodeText = identity?.gtins.orEmpty().firstOrNull() ?: identity?.rawCodes.orEmpty().firstOrNull().orEmpty(),
                    existingPhotoPath = photoPath,
                    amountPerDose = med.amountPerDose.ifBlank {
                        if (med.doseQuantity != null && !med.doseReviewRequired) "${formatNum(resolvedQty)}$resolvedUnit" else ""
                    },
                    doseQuantity = resolvedQty,
                    doseUnit = resolvedUnit,
                    doseConfirmed = med.doseQuantity != null && !med.doseUnit.isNullOrBlank() && !med.doseReviewRequired,
                    doseSuggestion = suggestion,
                    mealRels = mealRels,
                    availablePeriods = periods,
                    selectedSlots = selectedSlots.ifEmpty { setOf("morning") },
                    slotTimes = times,
                    reminderMode = med.reminderMode.ifBlank { "strong" },
                    daysOfWeek = days,
                    cycleEnabled = firstCycleRule != null,
                    cycleActiveDays = firstCycleRule?.cycleActiveDays ?: 21,
                    cycleRestDays = firstCycleRule?.cycleRestDays ?: 7,
                    cycleStartDate = firstCycleRule?.cycleStartDate?.takeIf { s -> s.isNotBlank() } ?: today,
                    inventoryEnabled = inventory != null,
                    stockRemaining = inventory?.remaining ?: 30.0,
                    stockUnit = inventory?.unit ?: resolvedUnit,
                    packageQuantityText = inventory?.packageQuantity?.let(::formatNum).orEmpty(),
                    packageUnit = inventory?.packageUnit?.takeIf { u -> u.isNotBlank() } ?: "盒",
                    lowThresholdText = inventory?.lowThreshold?.let(::formatNum).orEmpty(),
                    expiryLocalDate = inventory?.expiryLocalDate ?: med.expiryLocalDate.orEmpty()
                )
            }
            // keep latestPhoto reference unused check clean
            latestPhoto.hashCode()
        }
    }

    fun setStep(step: Int) {
        val current = _state.value
        val target = step.coerceIn(1, 3)
        if (target > current.step) {
            if (current.step == 1 && !validateStep1()) return
            if (current.step == 2 && !validateStep2()) return
        }
        _state.update { it.copy(step = target, errorMessage = null) }
    }

    fun nextStep() = setStep(_state.value.step + 1)
    fun prevStep() = setStep(_state.value.step - 1)

    fun updateName(value: String) {
        _state.update { it.copy(name = value, nameError = if (value.isNotBlank()) null else it.nameError) }
    }

    fun updateDosageText(value: String) = _state.update { it.copy(dosageText = value) }
    fun updateUsageMode(mode: MedUsageMode) = _state.update { it.copy(usageMode = mode, scheduleError = null) }
    fun updateNotes(value: String) = _state.update { it.copy(notes = value) }
    fun updateApprovalNumber(value: String) = _state.update { it.copy(approvalNumber = value) }
    fun updateBrand(value: String) = _state.update { it.copy(brand = value) }
    fun updateGenericName(value: String) = _state.update { it.copy(genericName = value) }
    fun updateAliasesText(value: String) = _state.update { it.copy(aliasesText = value) }
    fun updateBarcodeText(value: String) = _state.update { it.copy(barcodeText = value) }

    fun setPendingPhoto(bytes: ByteArray, mimeType: String = "image/jpeg") {
        _state.update {
            it.copy(
                pendingPhotoBytes = bytes,
                pendingPhotoMime = mimeType,
                removeExistingPhoto = false
            )
        }
    }

    fun clearPhoto() {
        _state.update {
            it.copy(
                pendingPhotoBytes = null,
                existingPhotoPath = null,
                removeExistingPhoto = true
            )
        }
    }

    fun updateAmountPerDose(raw: String) {
        _state.update { cur ->
            val suggestion = InventoryDomainService.suggestStructuredDose(raw, cur.stockUnit)
            if (suggestion != null) {
                cur.copy(
                    amountPerDose = raw,
                    doseQuantity = suggestion.quantity,
                    doseUnit = suggestion.unit,
                    doseConfirmed = true,
                    doseSuggestion = suggestion,
                    stockUnit = if (!cur.isEditing) suggestion.unit else cur.stockUnit
                )
            } else {
                cur.copy(
                    amountPerDose = raw,
                    doseSuggestion = null,
                    doseConfirmed = false
                )
            }
        }
    }

    fun updateStructuredDose(quantity: Double, unit: String) {
        _state.update { cur ->
            val cleanQty = quantity.coerceAtLeast(0.25)
            val cleanUnit = unit.trim().ifEmpty { "片" }
            cur.copy(
                doseQuantity = cleanQty,
                doseUnit = cleanUnit,
                doseConfirmed = true,
                amountPerDose = "${formatNum(cleanQty)}$cleanUnit",
                stockUnit = if (!cur.isEditing) cleanUnit else cur.stockUnit
            )
        }
    }

    fun toggleMealRel(rel: String) {
        _state.update { cur ->
            val next = if (rel in cur.mealRels) cur.mealRels - rel else cur.mealRels + rel
            cur.copy(mealRels = next)
        }
    }

    fun toggleSlot(slot: String) {
        _state.update { cur ->
            val next = if (slot in cur.selectedSlots) cur.selectedSlots - slot else cur.selectedSlots + slot
            cur.copy(selectedSlots = next, scheduleError = null)
        }
    }

    fun updateSlotTime(slot: String, hour: Int, minute: Int) {
        val formatted = "%02d:%02d".format(hour.coerceIn(0, 23), minute.coerceIn(0, 59))
        _state.update { cur ->
            cur.copy(slotTimes = cur.slotTimes + (slot to formatted))
        }
    }

    fun updateReminderMode(mode: String) = _state.update { it.copy(reminderMode = mode) }

    fun toggleDayOfWeek(day: Int) {
        if (day !in 0..6) return
        _state.update { cur ->
            val next = if (day in cur.daysOfWeek) cur.daysOfWeek - day else cur.daysOfWeek + day
            cur.copy(daysOfWeek = if (next.size == 7) emptySet() else next)
        }
    }

    fun setEveryDay() = _state.update { it.copy(daysOfWeek = emptySet()) }

    fun updateCycleEnabled(enabled: Boolean) = _state.update { it.copy(cycleEnabled = enabled) }
    fun updateCycleActiveDays(days: Int) = _state.update { it.copy(cycleActiveDays = days.coerceIn(1, 365)) }
    fun updateCycleRestDays(days: Int) = _state.update { it.copy(cycleRestDays = days.coerceIn(0, 365)) }
    fun updateCycleStartDate(date: String) = _state.update { it.copy(cycleStartDate = date) }

    fun updateInventoryEnabled(enabled: Boolean) = _state.update { it.copy(inventoryEnabled = enabled) }
    fun updateStockRemaining(qty: Double) = _state.update { it.copy(stockRemaining = qty.coerceAtLeast(0.0)) }
    fun updateStockUnit(unit: String) = _state.update { it.copy(stockUnit = unit.trim().ifEmpty { "片" }) }
    fun updatePackageQuantityText(value: String) = _state.update { it.copy(packageQuantityText = value) }
    fun updatePackageUnit(unit: String) = _state.update { it.copy(packageUnit = unit) }
    fun updateLowThresholdText(value: String) = _state.update { it.copy(lowThresholdText = value) }
    fun updateExpiryLocalDate(date: String) = _state.update { it.copy(expiryLocalDate = date) }

    fun save() {
        if (!validateStep1()) {
            _state.update { it.copy(step = 1) }
            return
        }
        if (!validateStep2()) {
            _state.update { it.copy(step = 2) }
            return
        }

        viewModelScope.launch {
            _state.update { it.copy(saving = true, errorMessage = null) }
            try {
                val cur = _state.value
                val now = clock()
                val today = MedicationScheduleEngine.toLocalDate(now, zoneProvider())
                val medId = cur.medId ?: "med_${UUID.randomUUID()}"
                val prev = loadedEntity

                val sortedSlots = if (cur.usageMode == MedUsageMode.Daily) {
                    cur.selectedSlots.sortedBy { slotOrder(it) }
                } else {
                    emptyList()
                }
                val sortedDays = cur.daysOfWeek.sorted()
                val daysJson = MedboxJson.encodeToString(sortedDays)

                val expiryNormalized = cur.expiryLocalDate.trim().takeIf { MedicationScheduleEngine.isLocalDate(it) }
                val pkgQty = cur.packageQuantityText.trim().toDoubleOrNull()?.takeIf { it > 0.0 }
                val lowThreshold = cur.lowThresholdText.trim().toDoubleOrNull()?.takeIf { it > 0.0 }
                val inventoryJson = if (cur.inventoryEnabled) {
                    MedboxJson.encodeToString(
                        MedicationInventoryData(
                            remaining = cur.stockRemaining.coerceAtLeast(0.0),
                            unit = cur.stockUnit.trim().ifEmpty { cur.doseUnit },
                            packageQuantity = pkgQty,
                            packageUnit = cur.packageUnit.ifBlank { "盒" },
                            lowThreshold = lowThreshold,
                            expiryLocalDate = expiryNormalized,
                            updatedAt = now
                        )
                    )
                } else {
                    null
                }

                val aliases = cur.aliasesText
                    .split("、", ",", "，", ";", "；")
                    .map { it.trim() }
                    .filter { it.isNotEmpty() }
                    .distinct()
                val barcode = cur.barcodeText.trim()
                val hasIdentity = cur.approvalNumber.isNotBlank() ||
                    cur.brand.isNotBlank() ||
                    cur.genericName.isNotBlank() ||
                    aliases.isNotEmpty() ||
                    barcode.isNotEmpty()
                val identityJson = if (hasIdentity) {
                    val prevIdentity = prev?.identityJson?.let {
                        runCatching { MedboxJson.decodeFromString<MedicationIdentityData>(it) }.getOrNull()
                    }
                    val gtins = if (barcode.length in 8..14 && barcode.all(Char::isDigit)) {
                        (prevIdentity?.gtins.orEmpty() + barcode).distinct()
                    } else {
                        prevIdentity?.gtins.orEmpty()
                    }
                    val rawCodes = if (barcode.isNotEmpty()) {
                        (prevIdentity?.rawCodes.orEmpty() + barcode).distinct()
                    } else {
                        prevIdentity?.rawCodes.orEmpty()
                    }
                    MedboxJson.encodeToString(
                        MedicationIdentityData(
                            approvalNumber = cur.approvalNumber.trim().ifEmpty { null },
                            gtins = gtins,
                            rawCodes = rawCodes,
                            aliases = aliases,
                            brand = cur.brand.trim().ifEmpty { null },
                            genericName = cur.genericName.trim().ifEmpty { null }
                        )
                    )
                } else {
                    null
                }

                val entity = MedicationEntity(
                    id = medId,
                    name = cur.name.trim(),
                    dosageText = cur.dosageText.trim(),
                    amountPerDose = cur.amountPerDose.trim().ifEmpty {
                        if (cur.doseConfirmed) "${formatNum(cur.doseQuantity)}${cur.doseUnit}" else ""
                    },
                    doseQuantity = if (cur.doseConfirmed) cur.doseQuantity else null,
                    doseUnit = if (cur.doseConfirmed) cur.doseUnit.trim() else null,
                    doseSourceText = cur.amountPerDose.trim().ifEmpty { null },
                    doseReviewRequired = !cur.doseConfirmed,
                    doseMigrationSuggestionJson = prev?.doseMigrationSuggestionJson,
                    slotsJson = MedboxJson.encodeToString(sortedSlots),
                    mealRelsJson = MedboxJson.encodeToString(cur.mealRels.toList()),
                    mealRelsBySlotJson = prev?.mealRelsBySlotJson,
                    daysOfWeekJson = daysJson,
                    reminderMode = cur.reminderMode,
                    inventoryJson = inventoryJson,
                    expiryLocalDate = expiryNormalized,
                    expirySourceTimestamp = prev?.expirySourceTimestamp,
                    identityJson = identityJson,
                    preDeductionJson = prev?.preDeductionJson,
                    lastPreDeductedAt = prev?.lastPreDeductedAt,
                    notes = cur.notes.trim(),
                    deleted = false,
                    createdAt = prev?.createdAt ?: now,
                    updatedAt = now,
                    extraJson = prev?.extraJson
                )

                val rules = sortedSlots.map { slot ->
                    val existingRule = loadedRulesBySlot[slot]
                    ReminderRuleEntity(
                        id = existingRule?.id ?: "rule_${UUID.randomUUID()}",
                        medId = medId,
                        slot = slot,
                        time = cur.slotTimes[slot] ?: defaultSlotTime(slot),
                        daysOfWeekJson = daysJson,
                        cycleActiveDays = if (cur.cycleEnabled) cur.cycleActiveDays else null,
                        cycleRestDays = if (cur.cycleEnabled) cur.cycleRestDays else null,
                        cycleStartDate = if (cur.cycleEnabled) cur.cycleStartDate.takeIf { MedicationScheduleEngine.isLocalDate(it) } ?: today else null,
                        cycleStartNeedsReview = false,
                        reminderMode = cur.reminderMode,
                        escalateJson = existingRule?.escalateJson,
                        enabled = true,
                        deleted = false,
                        createdAt = existingRule?.createdAt ?: now,
                        updatedAt = now,
                        extraJson = existingRule?.extraJson
                    )
                }

                container.medicationRepository.saveMedicationWithRules(
                    medication = entity,
                    rules = rules,
                    effectiveDate = today,
                    nowMillis = now
                )

                val pendingBytes = cur.pendingPhotoBytes
                if (pendingBytes != null && pendingBytes.isNotEmpty()) {
                    container.photoStorageRepository.saveReplacementPhoto(
                        photoId = "photo_${UUID.randomUUID()}",
                        medId = medId,
                        bytes = pendingBytes,
                        mimeType = cur.pendingPhotoMime,
                        kind = "original",
                        atMillis = now
                    )
                } else if (cur.removeExistingPhoto && cur.isEditing) {
                    val existingPhotos = container.database.photoDao().listByMedId(medId)
                    container.database.photoDao().deleteByMedId(medId)
                    existingPhotos.forEach { p ->
                        runCatching { java.io.File(p.filePath).delete() }
                        p.originalFilePath?.let { orig -> runCatching { java.io.File(orig).delete() } }
                    }
                }

                runCatching { container.alarmScheduler.reconcileFromDatabase(now) }
                if (_queue.value.isNotEmpty()) advanceScan()
                else _events.emit(MedEditEvent.Saved(medId = medId, isNew = !cur.isEditing, medName = entity.name))
            } catch (err: Throwable) {
                _state.update { it.copy(errorMessage = err.message ?: "保存失败，请检查输入后重试") }
            } finally {
                _state.update { it.copy(saving = false) }
            }
        }
    }

    fun softDeleteCurrent() {
        val id = _state.value.medId ?: return
        val name = _state.value.name.ifBlank { "该药品" }
        viewModelScope.launch {
            _state.update { it.copy(saving = true) }
            try {
                val now = clock()
                val today = MedicationScheduleEngine.toLocalDate(now, zoneProvider())
                container.medicationRepository.softDeleteMedication(id, today, now)
                runCatching { container.alarmScheduler.reconcileFromDatabase(now) }
                _events.emit(MedEditEvent.Deleted(medId = id, medName = name))
            } catch (err: Throwable) {
                _state.update { it.copy(errorMessage = err.message ?: "删除失败，请重试") }
            } finally {
                _state.update { it.copy(saving = false) }
            }
        }
    }

    private fun validateStep1(): Boolean {
        val cur = _state.value
        if (cur.name.trim().isEmpty()) {
            _state.update { it.copy(nameError = "请输入药品名称") }
            return false
        }
        return true
    }

    private fun validateStep2(): Boolean {
        val cur = _state.value
        if (cur.usageMode == MedUsageMode.Daily && !cur.doseConfirmed) {
            _state.update { it.copy(scheduleError = "请先核对每次用量") }
            return false
        }
        if (cur.usageMode == MedUsageMode.Daily && cur.selectedSlots.isEmpty()) {
            _state.update { it.copy(scheduleError = "日常定时服用请至少选择一个服药时段") }
            return false
        }
        return true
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

    private fun formatNum(value: Double): String =
        if (value % 1.0 == 0.0) value.toInt().toString()
        else value.toBigDecimal().stripTrailingZeros().toPlainString()

    companion object {
        val DOSE_UNITS = listOf("片", "粒", "颗", "丸", "袋", "支", "ml", "mg", "g", "滴", "喷")
        val PACKAGE_UNITS = listOf("盒", "瓶", "板", "袋", "支")

        fun factory(container: NativeAppContainer, editingMedId: String?): ViewModelProvider.Factory =
            object : ViewModelProvider.Factory {
                @Suppress("UNCHECKED_CAST")
                override fun <T : ViewModel> create(modelClass: Class<T>): T {
                    return MedEditViewModel(container, editingMedId) as T
                }
            }
    }
}
