package com.medbox.app.nativeapp.ui.medications

import android.graphics.Bitmap
import android.graphics.BitmapFactory
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.animation.AnimatedContent
import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.expandHorizontally
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.shrinkHorizontally
import androidx.compose.animation.slideInHorizontally
import androidx.compose.animation.slideOutHorizontally
import androidx.compose.animation.togetherWith
import androidx.compose.foundation.background
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.Image
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.defaultMinSize
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.rounded.ArrowBack
import androidx.compose.material.icons.rounded.AccessTime
import androidx.compose.material.icons.rounded.CalendarMonth
import androidx.compose.material.icons.rounded.Check
import androidx.compose.material.icons.rounded.DeleteOutline
import androidx.compose.material.icons.rounded.PhotoLibrary
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.OutlinedTextFieldDefaults
import androidx.compose.material3.Surface
import androidx.compose.material3.Switch
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.produceState
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.ImageBitmap
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.unit.IntOffset
import androidx.compose.ui.unit.IntSize
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.medbox.app.nativeapp.ui.components.MedboxButton
import com.medbox.app.nativeapp.ui.components.MedboxButtonVariant
import com.medbox.app.nativeapp.ui.components.MedboxConfirmDialog
import com.medbox.app.nativeapp.ui.components.MedboxDatePickerSheet
import com.medbox.app.nativeapp.ui.components.MedboxErrorState
import com.medbox.app.nativeapp.ui.components.MedboxIconButton
import com.medbox.app.nativeapp.ui.components.MedboxPickerField
import com.medbox.app.nativeapp.ui.components.MedboxSegmentOption
import com.medbox.app.nativeapp.ui.components.MedboxSegmentedControl
import com.medbox.app.nativeapp.ui.components.MedboxSelectOption
import com.medbox.app.nativeapp.ui.components.MedboxSelectSheet
import com.medbox.app.nativeapp.ui.components.MedboxSlotChip
import com.medbox.app.nativeapp.ui.components.MedboxSlotKind
import com.medbox.app.nativeapp.ui.components.MedboxStatusBadge
import com.medbox.app.nativeapp.ui.components.MedboxStatusTone
import com.medbox.app.nativeapp.ui.components.MedboxStepProgressBar
import com.medbox.app.nativeapp.ui.components.MedboxStepper
import com.medbox.app.nativeapp.ui.components.MedboxTimePickerSheet
import com.medbox.app.nativeapp.ui.navigation.medboxShared
import com.medbox.app.nativeapp.ui.theme.MedboxElevation
import com.medbox.app.nativeapp.ui.theme.MedboxShapes
import com.medbox.app.nativeapp.ui.theme.MedboxSpacing
import com.medbox.app.nativeapp.ui.theme.MedboxThemeTokens
import com.medbox.app.nativeapp.ui.theme.medboxEffects
import com.medbox.app.nativeapp.ui.theme.medboxRiseTransitions
import com.medbox.app.nativeapp.ui.theme.medboxSpatial
import com.medbox.app.nativeapp.ui.theme.medboxSpatialSlow
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.collectLatest
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.io.ByteArrayOutputStream
import java.io.File

@OptIn(ExperimentalLayoutApi::class)
@Composable
fun MedEditScreen(
    viewModel: MedEditViewModel,
    onBack: () -> Unit,
    onSaved: (medId: String, isNew: Boolean, medName: String) -> Unit,
    onDeleted: (medId: String, medName: String) -> Unit,
    modifier: Modifier = Modifier,
    sharedMedId: String? = null
) {
    val state by viewModel.state.collectAsStateWithLifecycle()
    val context = LocalContext.current
    val scope = rememberCoroutineScope()

    var showDoseUnitSheet by remember { mutableStateOf(false) }
    var showStockUnitSheet by remember { mutableStateOf(false) }
    var showPackageUnitSheet by remember { mutableStateOf(false) }
    var timePickerSlot by remember { mutableStateOf<String?>(null) }
    var showCycleStartPicker by remember { mutableStateOf(false) }
    var showExpiryPicker by remember { mutableStateOf(false) }
    var showDeleteConfirm by remember { mutableStateOf(false) }
    var showIdentityFields by remember { mutableStateOf(false) }

    val imagePicker = rememberLauncherForActivityResult(ActivityResultContracts.GetContent()) { uri ->
        if (uri == null) return@rememberLauncherForActivityResult
        scope.launch {
            val compressed = withContext(Dispatchers.IO) {
                runCatching {
                    context.contentResolver.openInputStream(uri)?.use { stream ->
                        val decoded = BitmapFactory.decodeStream(stream) ?: return@use null
                        val maxSide = 1024
                        val scaled = if (decoded.width > maxSide || decoded.height > maxSide) {
                            val ratio = maxSide.toFloat() / maxOf(decoded.width, decoded.height)
                            Bitmap.createScaledBitmap(
                                decoded,
                                (decoded.width * ratio).toInt().coerceAtLeast(1),
                                (decoded.height * ratio).toInt().coerceAtLeast(1),
                                true
                            )
                        } else {
                            decoded
                        }
                        val out = ByteArrayOutputStream()
                        scaled.compress(Bitmap.CompressFormat.JPEG, 85, out)
                        if (scaled !== decoded) scaled.recycle()
                        decoded.recycle()
                        out.toByteArray()
                    }
                }.getOrNull()
            }
            if (compressed != null && compressed.isNotEmpty()) {
                viewModel.setPendingPhoto(compressed, "image/jpeg")
            }
        }
    }

    LaunchedEffect(viewModel) {
        viewModel.events.collectLatest { event ->
            when (event) {
                is MedEditEvent.Saved -> onSaved(event.medId, event.isNew, event.medName)
                is MedEditEvent.Deleted -> onDeleted(event.medId, event.medName)
            }
        }
    }

    val stepTitle = when (state.step) {
        1 -> "基本档案"
        2 -> "用法与提醒"
        else -> "库存与有效期"
    }

    val formScrollState = rememberScrollState()
    val reducedMotion = MedboxThemeTokens.reducedMotion
    val fadeSpec = medboxEffects<Float>()
    val sizeSpec = medboxSpatial<IntSize>()
    val pageSpec = medboxSpatialSlow<IntOffset>()
    val (riseEnter, riseExit) = medboxRiseTransitions()

    // Every step starts at the top; otherwise the next step would open at the previous step's scroll offset.
    LaunchedEffect(state.step) {
        if (reducedMotion) formScrollState.scrollTo(0) else formScrollState.animateScrollTo(0)
    }

    Column(
        modifier = modifier
            .fillMaxSize()
            .medboxShared(sharedMedId?.let { "med_$it" })
            .background(MaterialTheme.colorScheme.background)
            .testTag("med_edit_screen")
    ) {
        // Top header bar
        Surface(
            color = MaterialTheme.colorScheme.surface,
            border = BorderStroke(MedboxElevation.BorderWidth, MaterialTheme.colorScheme.outlineVariant),
            modifier = Modifier.fillMaxWidth()
        ) {
            Column(
                verticalArrangement = Arrangement.spacedBy(MedboxSpacing.Space2),
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(horizontal = MedboxSpacing.Space3, vertical = MedboxSpacing.Space3)
            ) {
                Row(
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.SpaceBetween,
                    modifier = Modifier.fillMaxWidth()
                ) {
                    MedboxIconButton(
                        icon = Icons.AutoMirrored.Rounded.ArrowBack,
                        contentDescriptionText = "返回",
                        onClick = onBack,
                        modifier = Modifier.testTag("med_edit_back_btn")
                    )
                    Text(
                        text = if (state.isEditing) "编辑药品" else "添加药品",
                        style = MaterialTheme.typography.titleLarge,
                        modifier = Modifier
                            .weight(1f)
                            .semantics { heading() }
                    )
                    if (state.isEditing) {
                        MedboxIconButton(
                            icon = Icons.Rounded.DeleteOutline,
                            contentDescriptionText = "删除药品",
                            onClick = { showDeleteConfirm = true },
                            tint = MaterialTheme.colorScheme.error,
                            modifier = Modifier.testTag("med_edit_delete_btn")
                        )
                    }
                }
                MedboxStepProgressBar(
                    currentStep = state.step,
                    totalSteps = 3,
                    stepTitle = stepTitle,
                    modifier = Modifier.padding(horizontal = MedboxSpacing.Space2)
                )
            }
        }

        // Scrollable form body
        Column(
            verticalArrangement = Arrangement.spacedBy(MedboxSpacing.Space4),
            modifier = Modifier
                .weight(1f)
                .fillMaxWidth()
                .verticalScroll(formScrollState)
                .padding(MedboxSpacing.Space4)
        ) {
            if (state.errorMessage != null) {
                MedboxErrorState(
                    title = "无法保存",
                    description = state.errorMessage.orEmpty()
                )
            }

            AnimatedContent(
                targetState = state.step,
                transitionSpec = {
                    val forward = targetState > initialState
                    val enter = slideInHorizontally(animationSpec = pageSpec) { full ->
                        if (forward) full else -full
                    } + fadeIn(animationSpec = fadeSpec)
                    val exit = slideOutHorizontally(animationSpec = pageSpec) { full ->
                        if (forward) -full else full
                    } + fadeOut(animationSpec = fadeSpec)
                    enter togetherWith exit
                },
                label = "med_edit_step"
            ) { step ->
                // Each step emits several section cards; without this column they all stack on top of each other.
                Column(
                    verticalArrangement = Arrangement.spacedBy(MedboxSpacing.Space4),
                    modifier = Modifier.fillMaxWidth()
                ) {
                    when (step) {
                        1 -> Step1BasicProfile(
                            state = state,
                            showIdentityFields = showIdentityFields,
                            onToggleIdentity = { showIdentityFields = !showIdentityFields },
                            onPickPhoto = { imagePicker.launch("image/*") },
                            viewModel = viewModel
                        )
                        2 -> Step2DosageAndSchedule(
                            state = state,
                            onOpenDoseUnit = { showDoseUnitSheet = true },
                            onOpenTimePicker = { slot -> timePickerSlot = slot },
                            onOpenCycleStartPicker = { showCycleStartPicker = true },
                            viewModel = viewModel
                        )
                        else -> Step3InventoryAndExpiry(
                            state = state,
                            onOpenStockUnit = { showStockUnitSheet = true },
                            onOpenPackageUnit = { showPackageUnitSheet = true },
                            onOpenExpiryPicker = { showExpiryPicker = true },
                            viewModel = viewModel
                        )
                    }
                }
            }

            Spacer(modifier = Modifier.height(MedboxSpacing.Space4))
        }

        // Bottom wizard action bar (all >= 48dp buttons)
        Surface(
            color = MaterialTheme.colorScheme.surface,
            border = BorderStroke(MedboxElevation.BorderWidth, MaterialTheme.colorScheme.outlineVariant),
            shadowElevation = MedboxElevation.Raised,
            modifier = Modifier.fillMaxWidth()
        ) {
            Row(
                horizontalArrangement = Arrangement.spacedBy(MedboxSpacing.Space3),
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(horizontal = MedboxSpacing.Space4, vertical = MedboxSpacing.Space3)
            ) {
                AnimatedVisibility(
                    visible = state.step > 1,
                    enter = fadeIn(fadeSpec) + expandHorizontally(animationSpec = sizeSpec),
                    exit = fadeOut(fadeSpec) + shrinkHorizontally(animationSpec = sizeSpec),
                    modifier = Modifier.weight(1f)
                ) {
                    MedboxButton(
                        text = "上一步",
                        onClick = viewModel::prevStep,
                        variant = MedboxButtonVariant.Tonal,
                        enabled = !state.saving,
                        modifier = Modifier
                            .fillMaxWidth()
                            .testTag("med_edit_prev_btn")
                    )
                }
                AnimatedContent(
                    targetState = state.step < 3,
                    transitionSpec = { riseEnter togetherWith riseExit },
                    modifier = Modifier.weight(1f),
                    label = "med_edit_primary_action"
                ) { isNextStep ->
                    if (isNextStep) {
                        MedboxButton(
                            text = "下一步",
                            onClick = viewModel::nextStep,
                            variant = MedboxButtonVariant.Filled,
                            enabled = !state.saving,
                            modifier = Modifier
                                .fillMaxWidth()
                                .testTag("med_edit_next_btn")
                        )
                    } else {
                        MedboxButton(
                            text = if (state.isEditing) "保存修改" else "完成添加",
                            onClick = viewModel::save,
                            variant = MedboxButtonVariant.Filled,
                            leadingIcon = Icons.Rounded.Check,
                            loading = state.saving,
                            modifier = Modifier
                                .fillMaxWidth()
                                .testTag("med_edit_save_btn")
                        )
                    }
                }
            }
        }
    }

    if (showDoseUnitSheet) {
        MedboxSelectSheet(
            title = "选择每次用量单位",
            options = MedEditViewModel.DOSE_UNITS.map { MedboxSelectOption(it, it) },
            selectedValue = state.doseUnit,
            onSelect = { unit -> viewModel.updateStructuredDose(state.doseQuantity, unit) },
            onDismiss = { showDoseUnitSheet = false }
        )
    }

    if (showStockUnitSheet) {
        MedboxSelectSheet(
            title = "选择库存计数单位",
            options = MedEditViewModel.DOSE_UNITS.map { MedboxSelectOption(it, it) },
            selectedValue = state.stockUnit,
            onSelect = viewModel::updateStockUnit,
            onDismiss = { showStockUnitSheet = false }
        )
    }

    if (showPackageUnitSheet) {
        MedboxSelectSheet(
            title = "选择包装单位",
            options = MedEditViewModel.PACKAGE_UNITS.map { MedboxSelectOption(it, it) },
            selectedValue = state.packageUnit,
            onSelect = viewModel::updatePackageUnit,
            onDismiss = { showPackageUnitSheet = false }
        )
    }

    val editingSlot = timePickerSlot
    if (editingSlot != null) {
        val currentTime = state.slotTimes[editingSlot] ?: "08:00"
        val parts = currentTime.split(":")
        val h = parts.getOrNull(0)?.toIntOrNull() ?: 8
        val m = parts.getOrNull(1)?.toIntOrNull() ?: 0
        MedboxTimePickerSheet(
            title = "设置提醒时间",
            initialHour = h,
            initialMinute = m,
            onConfirm = { hour, minute ->
                viewModel.updateSlotTime(editingSlot, hour, minute)
                timePickerSlot = null
            },
            onDismiss = { timePickerSlot = null }
        )
    }

    if (showCycleStartPicker) {
        MedboxDatePickerSheet(
            title = "选择周期起始日",
            initialLocalDate = state.cycleStartDate,
            onConfirm = { date ->
                viewModel.updateCycleStartDate(date)
                showCycleStartPicker = false
            },
            onDismiss = { showCycleStartPicker = false }
        )
    }

    if (showExpiryPicker) {
        MedboxDatePickerSheet(
            title = "选择药品有效期",
            initialLocalDate = state.expiryLocalDate.ifBlank { null },
            onConfirm = { date ->
                viewModel.updateExpiryLocalDate(date)
                showExpiryPicker = false
            },
            onDismiss = { showExpiryPicker = false }
        )
    }

    if (showDeleteConfirm) {
        MedboxConfirmDialog(
            title = "移出「${state.name.ifBlank { "该药品" }}」？",
            message = "移出后停止提醒，历史记录保留，5 秒内可撤销。",
            confirmText = "确认移出",
            isDanger = true,
            onConfirm = {
                showDeleteConfirm = false
                viewModel.softDeleteCurrent()
            },
            onDismiss = { showDeleteConfirm = false }
        )
    }
}

@Composable
private fun Step1BasicProfile(
    state: MedEditFormState,
    showIdentityFields: Boolean,
    onToggleIdentity: () -> Unit,
    onPickPhoto: () -> Unit,
    viewModel: MedEditViewModel
) {
    val previewBitmap by produceState<ImageBitmap?>(
        initialValue = null,
        state.pendingPhotoBytes,
        state.existingPhotoPath
    ) {
        value = withContext(Dispatchers.IO) {
            when {
                state.pendingPhotoBytes != null ->
                    BitmapFactory.decodeByteArray(state.pendingPhotoBytes, 0, state.pendingPhotoBytes.size)?.asImageBitmap()
                state.existingPhotoPath != null && File(state.existingPhotoPath).isFile ->
                    BitmapFactory.decodeFile(state.existingPhotoPath)?.asImageBitmap()
                else -> null
            }
        }
    }

    FormSectionCard(title = "基础信息") {
        OutlinedTextField(
            value = state.name,
            onValueChange = viewModel::updateName,
            label = { Text("药品名称 *") },
            placeholder = { Text("例如：氨氯地平片、布洛芬缓释胶囊") },
            isError = state.nameError != null,
            supportingText = state.nameError?.let { err -> { Text(err) } },
            singleLine = true,
            shape = MedboxShapes.medium,
            colors = fieldColors(),
            modifier = Modifier
                .fillMaxWidth()
                .testTag("med_edit_name_input")
        )

        OutlinedTextField(
            value = state.dosageText,
            onValueChange = viewModel::updateDosageText,
            label = { Text("规格 / 包装说明") },
            placeholder = { Text("例如：5mg × 28片") },
            singleLine = true,
            shape = MedboxShapes.medium,
            colors = fieldColors(),
            modifier = Modifier
                .fillMaxWidth()
                .testTag("med_edit_dosage_input")
        )

        Text(
            text = "服用类型",
            style = MaterialTheme.typography.labelLarge,
            color = MaterialTheme.colorScheme.onSurface
        )
        MedboxSegmentedControl(
            options = MedUsageMode.entries.map { MedboxSegmentOption(it, it.label) },
            selectedValue = state.usageMode,
            onSelect = viewModel::updateUsageMode,
            itemTagPrefix = "med_edit_usage_mode"
        )

        OutlinedTextField(
            value = state.notes,
            onValueChange = viewModel::updateNotes,
            label = { Text("医嘱备注（选填）") },
            placeholder = { Text("如：需整片吞服、避免与西柚同服") },
            minLines = 2,
            maxLines = 4,
            shape = MedboxShapes.medium,
            colors = fieldColors(),
            modifier = Modifier.fillMaxWidth()
        )
    }

    FormSectionCard(title = "药盒照片（选填）") {
        Row(
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(MedboxSpacing.Space3),
            modifier = Modifier.fillMaxWidth()
        ) {
            if (previewBitmap != null) {
                Image(
                    bitmap = previewBitmap!!,
                    contentDescription = "药品照片预览",
                    contentScale = ContentScale.Crop,
                    modifier = Modifier
                        .size(72.dp)
                        .clip(MedboxShapes.medium)
                )
            } else {
                Surface(
                    shape = MedboxShapes.medium,
                    color = MaterialTheme.colorScheme.surfaceContainer,
                    border = BorderStroke(MedboxElevation.BorderWidth, MaterialTheme.colorScheme.outlineVariant),
                    modifier = Modifier.size(72.dp)
                ) {
                    Box(contentAlignment = Alignment.Center) {
                        Icon(
                            imageVector = Icons.Rounded.PhotoLibrary,
                            contentDescription = null,
                            tint = MaterialTheme.colorScheme.onSurfaceVariant
                        )
                    }
                }
            }
            Column(
                verticalArrangement = Arrangement.spacedBy(MedboxSpacing.Space2),
                modifier = Modifier.weight(1f)
            ) {
                MedboxButton(
                    text = if (previewBitmap != null) "更换照片" else "从相册选择照片",
                    onClick = onPickPhoto,
                    variant = MedboxButtonVariant.Tonal,
                    leadingIcon = Icons.Rounded.PhotoLibrary,
                    modifier = Modifier.fillMaxWidth()
                )
                if (previewBitmap != null) {
                    MedboxButton(
                        text = "移除照片",
                        onClick = viewModel::clearPhoto,
                        variant = MedboxButtonVariant.Text,
                        modifier = Modifier.fillMaxWidth()
                    )
                }
            }
        }
    }

    FormSectionCard(title = "药品身份与检索信息（选填）") {
        MedboxButton(
            text = if (showIdentityFields) "收起批准文号与条码" else "展开批准文号、别名与条码",
            onClick = onToggleIdentity,
            variant = MedboxButtonVariant.Outlined,
            modifier = Modifier
                .fillMaxWidth()
                .testTag("med_edit_identity_toggle")
        )
        if (showIdentityFields) {
            OutlinedTextField(
                value = state.approvalNumber,
                onValueChange = viewModel::updateApprovalNumber,
                label = { Text("国药准字 / 批准文号") },
                singleLine = true,
                shape = MedboxShapes.medium,
                colors = fieldColors(),
                modifier = Modifier.fillMaxWidth()
            )
            OutlinedTextField(
                value = state.brand,
                onValueChange = viewModel::updateBrand,
                label = { Text("商品名 / 品牌") },
                singleLine = true,
                shape = MedboxShapes.medium,
                colors = fieldColors(),
                modifier = Modifier.fillMaxWidth()
            )
            OutlinedTextField(
                value = state.genericName,
                onValueChange = viewModel::updateGenericName,
                label = { Text("通用名") },
                singleLine = true,
                shape = MedboxShapes.medium,
                colors = fieldColors(),
                modifier = Modifier.fillMaxWidth()
            )
            OutlinedTextField(
                value = state.aliasesText,
                onValueChange = viewModel::updateAliasesText,
                label = { Text("常用别名（用顿号或逗号分隔）") },
                singleLine = true,
                shape = MedboxShapes.medium,
                colors = fieldColors(),
                modifier = Modifier.fillMaxWidth()
            )
            OutlinedTextField(
                value = state.barcodeText,
                onValueChange = viewModel::updateBarcodeText,
                label = { Text("69 码 / 追溯条码") },
                singleLine = true,
                shape = MedboxShapes.medium,
                colors = fieldColors(),
                modifier = Modifier.fillMaxWidth()
            )
        }
    }
}

@OptIn(ExperimentalLayoutApi::class)
@Composable
private fun Step2DosageAndSchedule(
    state: MedEditFormState,
    onOpenDoseUnit: () -> Unit,
    onOpenTimePicker: (String) -> Unit,
    onOpenCycleStartPicker: () -> Unit,
    viewModel: MedEditViewModel
) {
    FormSectionCard(title = "每次用量（用于精准扣减库存）") {
        OutlinedTextField(
            value = state.amountPerDose,
            onValueChange = viewModel::updateAmountPerDose,
            label = { Text("用量文字") },
            placeholder = { Text("例如：1片、半片、10ml") },
            singleLine = true,
            shape = MedboxShapes.medium,
            colors = fieldColors(),
            modifier = Modifier
                .fillMaxWidth()
                .testTag("med_edit_amount_input")
        )

        Row(
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(MedboxSpacing.Space2)
        ) {
            MedboxStatusBadge(
                label = if (state.doseConfirmed) "已结构化确认" else "待确认剂量",
                tone = if (state.doseConfirmed) MedboxStatusTone.Ok else MedboxStatusTone.Warn
            )
            Text(
                text = "每次 ${formatUiNum(state.doseQuantity)}${state.doseUnit}",
                style = MaterialTheme.typography.bodyMedium,
                color = MaterialTheme.colorScheme.onSurfaceVariant
            )
        }

        MedboxStepper(
            value = state.doseQuantity,
            onValueChange = { qty -> viewModel.updateStructuredDose(qty, state.doseUnit) },
            label = "每次剂量数值",
            minValue = 0.25,
            maxValue = 500.0,
            step = 0.5,
            unit = state.doseUnit,
            allowDecimal = true,
            minusTag = "med_edit_dose_minus",
            plusTag = "med_edit_dose_plus",
            valueTag = "med_edit_dose_value"
        )

        MedboxPickerField(
            label = "剂量单位",
            valueText = state.doseUnit,
            onClick = onOpenDoseUnit,
            modifier = Modifier.testTag("med_edit_dose_unit_picker")
        )

        Text(
            text = "餐食关系",
            style = MaterialTheme.typography.labelLarge,
            color = MaterialTheme.colorScheme.onSurface
        )
        val mealOptions = listOf(
            "before" to "饭前",
            "with" to "随餐",
            "after" to "饭后",
            "empty" to "空腹"
        )
        FlowRow(
            horizontalArrangement = Arrangement.spacedBy(MedboxSpacing.Space2),
            verticalArrangement = Arrangement.spacedBy(MedboxSpacing.Space2)
        ) {
            mealOptions.forEach { (key, label) ->
                MedboxSlotChip(
                    label = label,
                    slotKind = MedboxSlotKind.Custom,
                    selected = key in state.mealRels,
                    onClick = { viewModel.toggleMealRel(key) },
                    modifier = Modifier.testTag("med_edit_meal_$key")
                )
            }
        }
    }

    if (state.usageMode == MedUsageMode.Daily) {
        FormSectionCard(title = "服药时段与提醒时间") {
            if (state.scheduleError != null) {
                Text(
                    text = state.scheduleError,
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.error
                )
            }
            val periods = state.availablePeriods.ifEmpty {
                listOf(
                    com.medbox.app.nativeapp.data.entity.ReminderPeriodEntity("morning", "早上", false, true, "08:00", updatedAt = 0L),
                    com.medbox.app.nativeapp.data.entity.ReminderPeriodEntity("noon", "中午", false, true, "12:00", updatedAt = 0L),
                    com.medbox.app.nativeapp.data.entity.ReminderPeriodEntity("evening", "晚上", false, true, "18:00", updatedAt = 0L),
                    com.medbox.app.nativeapp.data.entity.ReminderPeriodEntity("bedtime", "睡前", false, true, "21:30", updatedAt = 0L)
                )
            }
            FlowRow(
                horizontalArrangement = Arrangement.spacedBy(MedboxSpacing.Space2),
                verticalArrangement = Arrangement.spacedBy(MedboxSpacing.Space2)
            ) {
                periods.forEach { p ->
                    val label = p.name?.takeIf { it.isNotBlank() } ?: p.slot
                    MedboxSlotChip(
                        label = label,
                        slotKind = when (p.slot) {
                            "morning" -> MedboxSlotKind.Morning
                            "noon" -> MedboxSlotKind.Noon
                            "evening" -> MedboxSlotKind.Evening
                            "bedtime" -> MedboxSlotKind.Bedtime
                            else -> MedboxSlotKind.Custom
                        },
                        selected = p.slot in state.selectedSlots,
                        onClick = { viewModel.toggleSlot(p.slot) },
                        modifier = Modifier.testTag("med_edit_slot_${p.slot}")
                    )
                }
            }

            // Selected slot times
            state.selectedSlots.sortedBy {
                when (it) {
                    "morning" -> 0
                    "noon" -> 1
                    "evening" -> 2
                    "bedtime" -> 3
                    else -> 10
                }
            }.forEach { slot ->
                val label = periods.firstOrNull { it.slot == slot }?.name?.ifBlank { slot } ?: slot
                val time = state.slotTimes[slot] ?: "08:00"
                MedboxPickerField(
                    label = "$label 提醒时间",
                    valueText = time,
                    leadingIcon = Icons.Rounded.AccessTime,
                    onClick = { onOpenTimePicker(slot) },
                    modifier = Modifier.testTag("med_edit_time_$slot")
                )
            }

            Text(
                text = "提醒强度",
                style = MaterialTheme.typography.labelLarge,
                color = MaterialTheme.colorScheme.onSurface
            )
            MedboxSegmentedControl(
                options = listOf(
                    MedboxSegmentOption("strong", "强提醒闹钟"),
                    MedboxSegmentOption("light", "轻提醒通知")
                ),
                selectedValue = state.reminderMode,
                onSelect = viewModel::updateReminderMode,
                itemTagPrefix = "med_edit_reminder_mode"
            )
        }

        FormSectionCard(title = "服药频率与周期") {
            Row(
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.SpaceBetween,
                modifier = Modifier.fillMaxWidth()
            ) {
                Text(
                    text = if (state.daysOfWeek.isEmpty()) "每周频率：每天服用" else "每周频率：指定星期",
                    style = MaterialTheme.typography.labelLarge
                )
                if (state.daysOfWeek.isNotEmpty()) {
                    MedboxButton(
                        text = "改为每天",
                        onClick = viewModel::setEveryDay,
                        variant = MedboxButtonVariant.Text
                    )
                }
            }
            val dayPairs = listOf(
                1 to "周一", 2 to "周二", 3 to "周三", 4 to "周四", 5 to "周五", 6 to "周六", 0 to "周日"
            )
            FlowRow(
                horizontalArrangement = Arrangement.spacedBy(MedboxSpacing.Space2),
                verticalArrangement = Arrangement.spacedBy(MedboxSpacing.Space2)
            ) {
                dayPairs.forEach { (dow, label) ->
                    MedboxSlotChip(
                        label = label,
                        slotKind = MedboxSlotKind.Custom,
                        selected = state.daysOfWeek.isEmpty() || dow in state.daysOfWeek,
                        onClick = { viewModel.toggleDayOfWeek(dow) },
                        modifier = Modifier.testTag("med_edit_dow_$dow")
                    )
                }
            }

            Row(
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.SpaceBetween,
                modifier = Modifier
                    .fillMaxWidth()
                    .defaultMinSize(minHeight = MedboxThemeTokens.minTouchTarget)
            ) {
                Column(modifier = Modifier.weight(1f)) {
                    Text(text = "周期用药（服 X 天停 Y 天）", style = MaterialTheme.typography.bodyLarge)
                    Text(
                        text = "适用于短效避孕药、化疗或间歇疗程",
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant
                    )
                }
                Switch(
                    checked = state.cycleEnabled,
                    onCheckedChange = viewModel::updateCycleEnabled,
                    modifier = Modifier.testTag("med_edit_cycle_switch")
                )
            }

            if (state.cycleEnabled) {
                MedboxStepper(
                    value = state.cycleActiveDays.toDouble(),
                    onValueChange = { viewModel.updateCycleActiveDays(it.toInt()) },
                    label = "连续服药天数",
                    minValue = 1.0,
                    maxValue = 365.0,
                    unit = "天"
                )
                MedboxStepper(
                    value = state.cycleRestDays.toDouble(),
                    onValueChange = { viewModel.updateCycleRestDays(it.toInt()) },
                    label = "休药间隔天数",
                    minValue = 0.0,
                    maxValue = 365.0,
                    unit = "天"
                )
                MedboxPickerField(
                    label = "周期起始日期",
                    valueText = state.cycleStartDate,
                    leadingIcon = Icons.Rounded.CalendarMonth,
                    onClick = onOpenCycleStartPicker,
                    modifier = Modifier.testTag("med_edit_cycle_start_picker")
                )
            }
        }
    } else {
        FormSectionCard(title = "家庭常备说明") {
            Text(
                text = "常备药不设每日提醒，只记录余量和有效期，随时可以改回定时服用。",
                style = MaterialTheme.typography.bodyMedium,
                color = MaterialTheme.colorScheme.onSurfaceVariant
            )
        }
    }
}

@Composable
private fun Step3InventoryAndExpiry(
    state: MedEditFormState,
    onOpenStockUnit: () -> Unit,
    onOpenPackageUnit: () -> Unit,
    onOpenExpiryPicker: () -> Unit,
    viewModel: MedEditViewModel
) {
    FormSectionCard(title = "库存追踪") {
        Row(
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.SpaceBetween,
            modifier = Modifier
                .fillMaxWidth()
                .defaultMinSize(minHeight = MedboxThemeTokens.minTouchTarget)
        ) {
            Column(modifier = Modifier.weight(1f)) {
                Text(text = "记录药箱余量与缺药提醒", style = MaterialTheme.typography.bodyLarge)
                Text(
                    text = "按当前扣库存策略自动更新余量",
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant
                )
            }
            Switch(
                checked = state.inventoryEnabled,
                onCheckedChange = viewModel::updateInventoryEnabled,
                modifier = Modifier.testTag("med_edit_inventory_switch")
            )
        }

        if (state.inventoryEnabled) {
            MedboxStepper(
                value = state.stockRemaining,
                onValueChange = viewModel::updateStockRemaining,
                label = "当前药箱余量",
                minValue = 0.0,
                maxValue = 9999.0,
                step = 1.0,
                unit = state.stockUnit,
                allowDecimal = true,
                minusTag = "med_edit_stock_minus",
                plusTag = "med_edit_stock_plus",
                valueTag = "med_edit_stock_value"
            )

            MedboxPickerField(
                label = "库存单位",
                valueText = state.stockUnit,
                onClick = onOpenStockUnit
            )

            Row(
                horizontalArrangement = Arrangement.spacedBy(MedboxSpacing.Space3),
                modifier = Modifier.fillMaxWidth()
            ) {
                OutlinedTextField(
                    value = state.packageQuantityText,
                    onValueChange = { raw -> viewModel.updatePackageQuantityText(raw.filter { it.isDigit() || it == '.' }) },
                    label = { Text("每包装含量") },
                    placeholder = { Text("如 28") },
                    singleLine = true,
                    keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Decimal),
                    shape = MedboxShapes.medium,
                    colors = fieldColors(),
                    modifier = Modifier.weight(1f)
                )
                Box(modifier = Modifier.weight(1f)) {
                    MedboxPickerField(
                        label = "包装单位",
                        valueText = state.packageUnit,
                        onClick = onOpenPackageUnit
                    )
                }
            }

            OutlinedTextField(
                value = state.lowThresholdText,
                onValueChange = { raw -> viewModel.updateLowThresholdText(raw.filter { it.isDigit() || it == '.' }) },
                label = { Text("低库存预警线（选填）") },
                placeholder = { Text("留空自动按包装量 20% 估算") },
                singleLine = true,
                keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Decimal),
                shape = MedboxShapes.medium,
                colors = fieldColors(),
                modifier = Modifier.fillMaxWidth()
            )
        }
    }

    FormSectionCard(title = "有效期管理（选填）") {
        MedboxPickerField(
            label = "有效期至",
            valueText = state.expiryLocalDate,
            placeholder = "未设置有效期",
            leadingIcon = Icons.Rounded.CalendarMonth,
            onClick = onOpenExpiryPicker,
            modifier = Modifier.testTag("med_edit_expiry_picker")
        )
        if (state.expiryLocalDate.isNotBlank()) {
            MedboxButton(
                text = "清除有效期",
                onClick = { viewModel.updateExpiryLocalDate("") },
                variant = MedboxButtonVariant.Text
            )
        }
    }
}

@Composable
private fun FormSectionCard(
    title: String,
    content: @Composable () -> Unit
) {
    Surface(
        shape = MedboxShapes.large,
        color = MaterialTheme.colorScheme.surface,
        border = BorderStroke(MedboxElevation.BorderWidth, MaterialTheme.colorScheme.outlineVariant),
        modifier = Modifier.fillMaxWidth()
    ) {
        Column(
            verticalArrangement = Arrangement.spacedBy(MedboxSpacing.Space3),
            modifier = Modifier
                .fillMaxWidth()
                .padding(MedboxSpacing.Space4)
        ) {
            Text(
                text = title,
                style = MaterialTheme.typography.titleMedium,
                color = MaterialTheme.colorScheme.onSurface,
                modifier = Modifier.semantics { heading() }
            )
            content()
        }
    }
}

@Composable
private fun fieldColors() = OutlinedTextFieldDefaults.colors(
    focusedContainerColor = MaterialTheme.colorScheme.surface,
    unfocusedContainerColor = MaterialTheme.colorScheme.surface
)

private fun formatUiNum(value: Double): String =
    if (value % 1.0 == 0.0) value.toInt().toString()
    else value.toBigDecimal().stripTrailingZeros().toPlainString()
