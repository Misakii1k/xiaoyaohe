package com.medbox.app.nativeapp.ui.sorting

import android.graphics.BitmapFactory
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.animation.AnimatedContent
import androidx.compose.animation.animateColorAsState
import androidx.compose.animation.core.animateDpAsState
import androidx.compose.animation.togetherWith
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.Image
import androidx.compose.foundation.gestures.detectTapGestures
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.aspectRatio
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.AutoAwesome
import androidx.compose.material.icons.rounded.CameraAlt
import androidx.compose.material.icons.rounded.Check
import androidx.compose.material.icons.rounded.CheckCircle
import androidx.compose.material.icons.rounded.Close
import androidx.compose.material.icons.rounded.PhotoLibrary
import androidx.compose.material.icons.rounded.PlayArrow
import androidx.compose.material.icons.rounded.QrCodeScanner
import androidx.compose.material.icons.rounded.ViewModule
import androidx.compose.material.icons.rounded.VolumeOff
import androidx.compose.material.icons.rounded.VolumeUp
import androidx.compose.material3.Checkbox
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Slider
import androidx.compose.material3.SnackbarHostState
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.medbox.app.nativeapp.data.preferences.InventoryDeductionMode
import com.medbox.app.nativeapp.data.preferences.SortTtsRate
import com.medbox.app.nativeapp.domain.pills.PillCountMode
import com.medbox.app.nativeapp.platform.scanner.NativeBarcodeScannerSheet
import com.medbox.app.nativeapp.ui.components.MedboxBottomSheet
import com.medbox.app.nativeapp.ui.components.MedboxButton
import com.medbox.app.nativeapp.ui.components.MedboxButtonVariant
import com.medbox.app.nativeapp.ui.components.MedboxEmptyState
import com.medbox.app.nativeapp.ui.components.MedboxIconButton
import com.medbox.app.nativeapp.ui.components.MedboxSegmentOption
import com.medbox.app.nativeapp.ui.components.MedboxSegmentedControl
import com.medbox.app.nativeapp.ui.components.MedboxSelectOption
import com.medbox.app.nativeapp.ui.components.MedboxSelectSheet
import com.medbox.app.nativeapp.ui.components.MedboxSlotChip
import com.medbox.app.nativeapp.ui.components.MedboxSlotKind
import com.medbox.app.nativeapp.ui.components.MedboxSnackbarVisuals
import com.medbox.app.nativeapp.ui.components.MedboxStatusBadge
import com.medbox.app.nativeapp.ui.components.MedboxStatusTone
import com.medbox.app.nativeapp.ui.components.MedboxStepProgressBar
import com.medbox.app.nativeapp.ui.components.MedboxStepper
import com.medbox.app.nativeapp.ui.components.MedboxTopbarPill
import com.medbox.app.nativeapp.ui.theme.MedboxElevation
import com.medbox.app.nativeapp.ui.theme.MedboxShapes
import com.medbox.app.nativeapp.ui.theme.MedboxSpacing
import com.medbox.app.nativeapp.ui.theme.medboxAnimateItem
import com.medbox.app.nativeapp.ui.theme.medboxPressScale
import com.medbox.app.nativeapp.ui.theme.medboxRiseTransitions
import com.medbox.app.nativeapp.ui.theme.medboxTween
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.collectLatest
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

@OptIn(ExperimentalLayoutApi::class)
@Composable
fun SortingScreen(
    viewModel: SortingViewModel,
    snackbarHostState: SnackbarHostState,
    onAddMedication: () -> Unit,
    onEditMedication: (String) -> Unit,
    onOpenAssistant: () -> Unit,
    modifier: Modifier = Modifier
) {
    val state by viewModel.uiState.collectAsStateWithLifecycle()
    val pillState by viewModel.pillCounterState.collectAsStateWithLifecycle()
    var showModeSheet by remember { mutableStateOf(false) }
    var showScannerSheet by remember { mutableStateOf(false) }

    LaunchedEffect(viewModel) {
        viewModel.events.collectLatest { event ->
            when (event) {
                is SortingEvent.ShowMessage -> {
                    snackbarHostState.showSnackbar(MedboxSnackbarVisuals(message = event.message))
                }
                is SortingEvent.BarcodeMatchedMed -> {
                    showScannerSheet = false
                    snackbarHostState.showSnackbar(MedboxSnackbarVisuals(message = "已识别药品：${event.medName}"))
                    onEditMedication(event.medId)
                }
                is SortingEvent.BarcodeUnmatched -> {
                    showScannerSheet = false
                    snackbarHostState.showSnackbar(MedboxSnackbarVisuals(message = "药箱中暂未绑定条码 ${event.code}，可前往添加药品绑定"))
                }
            }
        }
    }

    val (riseEnter, riseExit) = medboxRiseTransitions()
    AnimatedContent(
        targetState = state.wizardActive,
        transitionSpec = { riseEnter togetherWith riseExit },
        label = "sorting_mode"
    ) { wizardActive ->
    if (wizardActive) {
        SortingWizardFlow(
            state = state,
            viewModel = viewModel,
            modifier = modifier
        )
    } else {
        LazyColumn(
            contentPadding = PaddingValues(
                start = MedboxSpacing.Space4,
                end = MedboxSpacing.Space4,
                top = MedboxSpacing.Space3,
                bottom = MedboxSpacing.Space8
            ),
            verticalArrangement = Arrangement.spacedBy(MedboxSpacing.Space4),
            modifier = modifier
                .fillMaxSize()
                .testTag("sorting_screen")
        ) {
            item(key = "sort_header") {
                Row(
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.SpaceBetween,
                    modifier = Modifier.fillMaxWidth()
                ) {
                    Column(modifier = Modifier.weight(1f)) {
                        Text(
                            text = "分药",
                            style = MaterialTheme.typography.headlineLarge,
                            modifier = Modifier
                                .testTag("sorting_heading")
                                .semantics { heading() }
                        )
                        Text(
                            text = "${state.todayDate} · 逐盒核对",
                            style = MaterialTheme.typography.bodySmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant
                        )
                    }
                    MedboxTopbarPill(
                        label = "AI 助手",
                        icon = Icons.Rounded.AutoAwesome,
                        onClick = onOpenAssistant,
                        contentDescriptionText = "打开 AI 助手"
                    )
                }
            }

            // Deduction mode clarity banner (mandatory contract)
            item(key = "sort_deduction_banner") {
                Surface(
                    onClick = { showModeSheet = true },
                    shape = MedboxShapes.large,
                    color = MaterialTheme.colorScheme.surface,
                    border = BorderStroke(MedboxElevation.BorderWidth, MaterialTheme.colorScheme.outlineVariant),
                    modifier = Modifier
                        .fillMaxWidth()
                        .testTag("sorting_mode_card")
                ) {
                    Row(
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.SpaceBetween,
                        modifier = Modifier
                            .fillMaxWidth()
                            .padding(MedboxSpacing.Space4)
                    ) {
                        Column(
                            verticalArrangement = Arrangement.spacedBy(MedboxSpacing.Space1),
                            modifier = Modifier.weight(1f)
                        ) {
                            Row(
                                verticalAlignment = Alignment.CenterVertically,
                                horizontalArrangement = Arrangement.spacedBy(MedboxSpacing.Space2)
                            ) {
                                Text(text = "库存扣减策略", style = MaterialTheme.typography.titleSmall)
                                MedboxStatusBadge(
                                    label = if (state.deductionMode == InventoryDeductionMode.Sort) "分药后扣" else "服药后扣",
                                    tone = if (state.deductionMode == InventoryDeductionMode.Sort) MedboxStatusTone.Info else MedboxStatusTone.Muted
                                )
                            }
                            Text(
                                text = if (state.deductionMode == InventoryDeductionMode.Sort) {
                                    "分药时预扣当日用量，服药不再重复扣减。"
                                } else {
                                    "分药只核对、不扣库存，确认服药时再扣。"
                                },
                                style = MaterialTheme.typography.bodySmall,
                                color = MaterialTheme.colorScheme.onSurfaceVariant
                            )
                        }
                    }
                }
            }

            // Quick utility tools row: Barcode scanner + Pill Counter
            item(key = "sort_tools_row") {
                Row(
                    horizontalArrangement = Arrangement.spacedBy(MedboxSpacing.Space3),
                    modifier = Modifier.fillMaxWidth()
                ) {
                    MedboxButton(
                        text = "扫码认药",
                        onClick = { showScannerSheet = true },
                        variant = MedboxButtonVariant.Tonal,
                        leadingIcon = Icons.Rounded.QrCodeScanner,
                        modifier = Modifier
                            .weight(1f)
                            .testTag("sorting_scan_barcode_btn")
                    )
                    MedboxButton(
                        text = "拍照数药片",
                        onClick = { viewModel.openPillCounter() },
                        variant = MedboxButtonVariant.Tonal,
                        leadingIcon = Icons.Rounded.CameraAlt,
                        modifier = Modifier
                            .weight(1f)
                            .testTag("sorting_pill_counter_btn")
                    )
                }
            }

            if (!state.loading && !state.hasAnyMedication) {
                item(key = "sort_empty_db") {
                    MedboxEmptyState(
                        title = "暂无可分装的药品",
                        description = "先在药箱添加日常定时服用的药品。",
                        icon = Icons.Rounded.ViewModule,
                        primaryActionLabel = "添加药品",
                        onPrimaryAction = onAddMedication,
                        modifier = medboxAnimateItem()
                            .testTag("sorting_empty_state")
                    )
                }
            } else if (!state.loading && state.cards.isEmpty()) {
                item(key = "sort_empty_today") {
                    MedboxEmptyState(
                        title = "今日暂无定时分药计划",
                        description = "今天没有需要分装的药品。",
                        icon = Icons.Rounded.ViewModule,
                        primaryActionLabel = "添加药品",
                        onPrimaryAction = onAddMedication,
                        modifier = medboxAnimateItem()
                    )
                }
            } else if (!state.loading) {
                item(key = "sort_start_card") {
                    Surface(
                        shape = MedboxShapes.extraLarge,
                        color = MaterialTheme.colorScheme.primaryContainer,
                        border = BorderStroke(MedboxElevation.BorderWidth, MaterialTheme.colorScheme.outlineVariant),
                        modifier = Modifier.fillMaxWidth()
                    ) {
                        Column(
                            verticalArrangement = Arrangement.spacedBy(MedboxSpacing.Space3),
                            modifier = Modifier.padding(MedboxSpacing.Space5)
                        ) {
                            Text(
                                text = "今日待分装 ${state.cards.count { !it.isRestDay && !it.isExpired }} 盒药品",
                                style = MaterialTheme.typography.titleLarge,
                                color = MaterialTheme.colorScheme.onPrimaryContainer
                            )
                            Text(
                                text = "逐盒核对每格药量，语音播报防拿错。",
                                style = MaterialTheme.typography.bodyMedium,
                                color = MaterialTheme.colorScheme.onPrimaryContainer
                            )
                            if (state.hasRecoverableDraft) {
                                MedboxButton(
                                    text = "继续上次分药草稿",
                                    onClick = { viewModel.startOrResumeWizard(resumeDraft = true) },
                                    leadingIcon = Icons.Rounded.PlayArrow,
                                    modifier = Modifier
                                        .fillMaxWidth()
                                        .testTag("sorting_resume_draft_btn")
                                )
                                MedboxButton(
                                    text = "重新开始分药",
                                    onClick = { viewModel.startOrResumeWizard(resumeDraft = false) },
                                    variant = MedboxButtonVariant.Outlined,
                                    modifier = Modifier
                                        .fillMaxWidth()
                                        .testTag("sorting_restart_btn")
                                )
                            } else {
                                MedboxButton(
                                    text = "开始按序分药",
                                    onClick = { viewModel.startOrResumeWizard(resumeDraft = false) },
                                    leadingIcon = Icons.Rounded.PlayArrow,
                                    modifier = Modifier
                                        .fillMaxWidth()
                                        .testTag("sorting_start_wizard_btn")
                                )
                            }
                        }
                    }
                }

                // Today's medication preview list
                items(state.cards, key = { it.medId }) { card ->
                    Surface(
                        shape = MedboxShapes.large,
                        color = MaterialTheme.colorScheme.surface,
                        border = BorderStroke(MedboxElevation.BorderWidth, MaterialTheme.colorScheme.outlineVariant),
                        modifier = medboxAnimateItem()
                            .fillMaxWidth()
                            .testTag("sorting_preview_card_${card.medId}")
                    ) {
                        Column(
                            verticalArrangement = Arrangement.spacedBy(MedboxSpacing.Space2),
                            modifier = Modifier.padding(MedboxSpacing.Space4)
                        ) {
                            Row(
                                verticalAlignment = Alignment.CenterVertically,
                                horizontalArrangement = Arrangement.SpaceBetween,
                                modifier = Modifier.fillMaxWidth()
                            ) {
                                Text(
                                    text = card.medName,
                                    style = MaterialTheme.typography.titleMedium,
                                    modifier = Modifier.weight(1f)
                                )
                                when {
                                    card.isExpired -> MedboxStatusBadge("已过期", MedboxStatusTone.Danger)
                                    card.isRestDay -> MedboxStatusBadge("今日休药", MedboxStatusTone.Muted)
                                    card.alreadyPreDeductedToday -> MedboxStatusBadge("已分药预扣", MedboxStatusTone.Ok, icon = Icons.Rounded.Check)
                                    card.completedInDraft -> MedboxStatusBadge("草稿已核对", MedboxStatusTone.Info)
                                    else -> MedboxStatusBadge("待分装", MedboxStatusTone.Warn)
                                }
                            }
                            FlowRow(
                                horizontalArrangement = Arrangement.spacedBy(MedboxSpacing.Space2),
                                verticalArrangement = Arrangement.spacedBy(MedboxSpacing.Space2)
                            ) {
                                card.entries.forEach { cell ->
                                    MedboxSlotChip(
                                        label = "${cell.slotLabel} ${cell.doseLabel}",
                                        slotKind = slotToKind(cell.slot)
                                    )
                                }
                                if (!card.stockRemainingText.isNullOrBlank()) {
                                    MedboxStatusBadge(card.stockRemainingText, MedboxStatusTone.Muted)
                                }
                            }
                        }
                    }
                }
            }
        }
    }

    if (showModeSheet) {
        MedboxSelectSheet(
            title = "选择扣库存时机",
            options = listOf(
                MedboxSelectOption(
                    InventoryDeductionMode.Sort,
                    "分药后扣库存（推荐）",
                    "放进药盒时就扣库存，服药不重复扣减"
                ),
                MedboxSelectOption(
                    InventoryDeductionMode.Intake,
                    "确认服药后扣库存",
                    "点「已服」时才扣库存"
                )
            ),
            selectedValue = state.deductionMode,
            onSelect = viewModel::setDeductionMode,
            onDismiss = { showModeSheet = false }
        )
    }

    if (showScannerSheet) {
        NativeBarcodeScannerSheet(
            title = "扫码认药",
            onCodeDetected = viewModel::onBarcodeScanned,
            onDismiss = { showScannerSheet = false }
        )
    }

    if (pillState.active) {
        PillCounterModalSheet(
            pillState = pillState,
            availableMeds = state.allMedsForSelection,
            viewModel = viewModel
        )
    }
    }
}

@Composable
private fun SortingWizardFlow(
    state: SortingUiState,
    viewModel: SortingViewModel,
    modifier: Modifier = Modifier
) {
    val card = state.cards.getOrNull(state.currentMedIndex) ?: return
    val total = state.cards.size
    val currentStep = state.currentMedIndex + 1

    Column(
        modifier = modifier
            .fillMaxSize()
            .testTag("sorting_wizard_active")
    ) {
        Surface(
            color = MaterialTheme.colorScheme.surface,
            border = BorderStroke(MedboxElevation.BorderWidth, MaterialTheme.colorScheme.outlineVariant),
            modifier = Modifier.fillMaxWidth()
        ) {
            Column(
                verticalArrangement = Arrangement.spacedBy(MedboxSpacing.Space2),
                modifier = Modifier.padding(MedboxSpacing.Space3)
            ) {
                Row(
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.SpaceBetween,
                    modifier = Modifier.fillMaxWidth()
                ) {
                    MedboxIconButton(
                        icon = Icons.Rounded.Close,
                        contentDescriptionText = "暂存退出分药向导",
                        onClick = viewModel::exitWizardPreserveDraft,
                        modifier = Modifier.testTag("sorting_wizard_close_btn")
                    )
                    Text(
                        text = "分药核对",
                        style = MaterialTheme.typography.titleLarge,
                        modifier = Modifier.weight(1f)
                    )
                    MedboxButton(
                        text = if (state.ttsRate == SortTtsRate.Slow) "慢速" else "正常语速",
                        onClick = viewModel::toggleTtsRate,
                        variant = MedboxButtonVariant.Text
                    )
                    MedboxIconButton(
                        icon = if (state.ttsEnabled) Icons.Rounded.VolumeUp else Icons.Rounded.VolumeOff,
                        contentDescriptionText = if (state.ttsEnabled) "关闭语音播报" else "开启语音播报",
                        onClick = viewModel::toggleTtsEnabled,
                        modifier = Modifier.testTag("sorting_tts_toggle_btn")
                    )
                }
                MedboxStepProgressBar(
                    currentStep = currentStep,
                    totalSteps = total,
                    stepTitle = card.medName
                )
            }
        }

        LazyColumn(
            contentPadding = PaddingValues(MedboxSpacing.Space4),
            verticalArrangement = Arrangement.spacedBy(MedboxSpacing.Space3),
            modifier = Modifier
                .weight(1f)
                .fillMaxWidth()
        ) {
            item(key = "wizard_card_${card.medId}") {
                Surface(
                    shape = MedboxShapes.large,
                    color = MaterialTheme.colorScheme.surface,
                    border = BorderStroke(MedboxElevation.BorderWidth, MaterialTheme.colorScheme.outlineVariant),
                    modifier = medboxAnimateItem()
                        .fillMaxWidth()
                ) {
                    Column(
                        verticalArrangement = Arrangement.spacedBy(MedboxSpacing.Space2),
                        modifier = Modifier.padding(MedboxSpacing.Space4)
                    ) {
                        Row(
                            verticalAlignment = Alignment.CenterVertically,
                            horizontalArrangement = Arrangement.SpaceBetween,
                            modifier = Modifier.fillMaxWidth()
                        ) {
                            Text(text = card.medName, style = MaterialTheme.typography.headlineSmall, modifier = Modifier.weight(1f))
                            MedboxButton(
                                text = "重听",
                                onClick = viewModel::speakCurrentCard,
                                variant = MedboxButtonVariant.Tonal,
                                leadingIcon = Icons.Rounded.VolumeUp,
                                modifier = Modifier.testTag("sorting_tts_replay_btn")
                            )
                        }
                        if (card.dosageText.isNotBlank()) {
                            Text(
                                text = "规格：${card.dosageText}",
                                style = MaterialTheme.typography.bodyMedium,
                                color = MaterialTheme.colorScheme.onSurfaceVariant
                            )
                        }
                        val stockLine = when {
                            card.isExpired -> "该药已过有效期，请勿放入药盒。"
                            card.isRestDay -> "今日为周期休药日，不需要分装。"
                            state.deductionMode == InventoryDeductionMode.Sort ->
                                "确认后预扣当日用量（${card.stockRemainingText ?: "未设库存"}）。"
                            else -> "当前只核对，不扣库存。"
                        }
                        Text(
                            text = stockLine,
                            style = MaterialTheme.typography.bodySmall,
                            color = if (card.isExpired) MaterialTheme.colorScheme.error else MaterialTheme.colorScheme.primary
                        )
                    }
                }
            }

            items(card.entries, key = { it.occurrenceId }) { cell ->
                val interactionSource = remember { MutableInteractionSource() }
                val borderColor by animateColorAsState(
                    targetValue = if (cell.checked) {
                        MaterialTheme.colorScheme.primary
                    } else {
                        MaterialTheme.colorScheme.outlineVariant
                    },
                    animationSpec = medboxTween(),
                    label = "sorting_cell_border"
                )
                val borderWidth by animateDpAsState(
                    targetValue = if (cell.checked) {
                        MedboxElevation.SelectedBorderWidth
                    } else {
                        MedboxElevation.BorderWidth
                    },
                    animationSpec = medboxTween(),
                    label = "sorting_cell_border_width"
                )
                Surface(
                    onClick = { viewModel.toggleSlotChecked(cell.occurrenceId) },
                    shape = MedboxShapes.large,
                    color = MaterialTheme.colorScheme.surface,
                    border = BorderStroke(borderWidth, borderColor),
                    interactionSource = interactionSource,
                    modifier = medboxAnimateItem()
                        .fillMaxWidth()
                        .medboxPressScale(interactionSource, pressedScale = 0.98f)
                        .testTag("sorting_slot_cell_${cell.occurrenceId}")
                ) {
                    Row(
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(MedboxSpacing.Space3),
                        modifier = Modifier
                            .fillMaxWidth()
                            .padding(MedboxSpacing.Space4)
                    ) {
                        Checkbox(
                            checked = cell.checked,
                            onCheckedChange = { viewModel.toggleSlotChecked(cell.occurrenceId) }
                        )
                        Column(modifier = Modifier.weight(1f)) {
                            Row(
                                verticalAlignment = Alignment.CenterVertically,
                                horizontalArrangement = Arrangement.spacedBy(MedboxSpacing.Space2)
                            ) {
                                MedboxSlotChip(
                                    label = "${cell.slotLabel} ${cell.timeLabel}",
                                    slotKind = slotToKind(cell.slot)
                                )
                                if (cell.preDeducted) {
                                    MedboxStatusBadge("已预扣", MedboxStatusTone.Ok)
                                }
                            }
                            Spacer(modifier = Modifier.height(MedboxSpacing.Space1))
                            Text(
                                text = buildString {
                                    append("放入 ${cell.doseLabel}")
                                    if (cell.mealSummary.isNotBlank()) append(" · ").append(cell.mealSummary)
                                },
                                style = MaterialTheme.typography.titleMedium
                            )
                        }
                    }
                }
            }
        }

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
                    .padding(MedboxSpacing.Space4)
            ) {
                if (state.currentMedIndex > 0) {
                    MedboxButton(
                        text = "上一盒",
                        onClick = { viewModel.moveWizardStep(state.currentMedIndex - 1) },
                        variant = MedboxButtonVariant.Tonal,
                        enabled = !state.busy,
                        modifier = Modifier.weight(1f)
                    )
                }
                MedboxButton(
                    text = if (currentStep == total) "完成本轮分药" else "已分好，下一盒",
                    onClick = viewModel::confirmCurrentCardAndAdvance,
                    leadingIcon = Icons.Rounded.CheckCircle,
                    loading = state.busy,
                    modifier = Modifier
                        .weight(1f)
                        .testTag("sorting_wizard_confirm_btn")
                )
            }
        }
    }
}

@OptIn(ExperimentalLayoutApi::class)
@Composable
private fun PillCounterModalSheet(
    pillState: PillCounterState,
    availableMeds: List<com.medbox.app.nativeapp.data.entity.MedicationEntity>,
    viewModel: SortingViewModel
) {
    val context = LocalContext.current
    val scope = rememberCoroutineScope()
    var showTargetMedSheet by remember { mutableStateOf(false) }

    val photoPicker = rememberLauncherForActivityResult(ActivityResultContracts.GetContent()) { uri ->
        if (uri == null) return@rememberLauncherForActivityResult
        scope.launch {
            val bmp = withContext(Dispatchers.IO) {
                runCatching {
                    context.contentResolver.openInputStream(uri)?.use { BitmapFactory.decodeStream(it) }
                }.getOrNull()
            }
            if (bmp != null) {
                viewModel.analyzePillPhoto(bmp, allowCloud = false)
            }
        }
    }

    MedboxBottomSheet(
        title = "拍照数药片",
        onDismissRequest = viewModel::closePillCounter
    ) {
        Column(
            verticalArrangement = Arrangement.spacedBy(MedboxSpacing.Space3),
            modifier = Modifier.fillMaxWidth()
        ) {
            MedboxSegmentedControl(
                options = PillCountMode.entries.map { MedboxSegmentOption(it, it.label) },
                selectedValue = pillState.mode,
                onSelect = viewModel::setPillCounterMode,
                itemTagPrefix = "pill_mode"
            )

            if (pillState.mode == PillCountMode.Blister) {
                Row(
                    horizontalArrangement = Arrangement.spacedBy(MedboxSpacing.Space2),
                    modifier = Modifier.fillMaxWidth()
                ) {
                    MedboxStepper(
                        value = pillState.blisterRows.toDouble(),
                        onValueChange = { viewModel.setBlisterDimensions(it.toInt(), pillState.blisterCols) },
                        label = "行数",
                        minValue = 1.0,
                        maxValue = 12.0,
                        modifier = Modifier.weight(1f)
                    )
                    MedboxStepper(
                        value = pillState.blisterCols.toDouble(),
                        onValueChange = { viewModel.setBlisterDimensions(pillState.blisterRows, it.toInt()) },
                        label = "列数",
                        minValue = 1.0,
                        maxValue = 12.0,
                        modifier = Modifier.weight(1f)
                    )
                }
            }

            MedboxButton(
                text = if (pillState.sourceBitmap == null) "选择药片照片开始清点" else "更换药片照片",
                onClick = { photoPicker.launch("image/*") },
                variant = MedboxButtonVariant.Tonal,
                leadingIcon = Icons.Rounded.PhotoLibrary,
                modifier = Modifier
                    .fillMaxWidth()
                    .testTag("pill_pick_photo_btn")
            )

            val bmp = pillState.sourceBitmap
            if (bmp != null) {
                val aspect = (bmp.width.toFloat() / bmp.height.toFloat()).coerceIn(0.6f, 2.0f)
                Box(
                    modifier = Modifier
                        .fillMaxWidth()
                        .aspectRatio(aspect)
                        .clip(MedboxShapes.medium)
                        .pointerInput(bmp, pillState.points) {
                            detectTapGestures { offset ->
                                val imgX = offset.x / size.width.coerceAtLeast(1) * bmp.width
                                val imgY = offset.y / size.height.coerceAtLeast(1) * bmp.height
                                viewModel.toggleManualMarkerAt(imgX, imgY)
                            }
                        }
                        .testTag("pill_counter_canvas")
                ) {
                    Image(
                        bitmap = bmp.asImageBitmap(),
                        contentDescription = "待数药片画面，点按可增减标记",
                        contentScale = ContentScale.FillBounds,
                        modifier = Modifier.fillMaxSize()
                    )
                    Canvas(modifier = Modifier.fillMaxSize()) {
                        val sx = size.width / bmp.width.coerceAtLeast(1)
                        val sy = size.height / bmp.height.coerceAtLeast(1)
                        for (pt in pillState.points) {
                            val center = Offset(pt.x * sx, pt.y * sy)
                            drawCircle(
                                color = if (pt.isManual) Color(0xFFB45309) else Color(0xFF0D9488),
                                radius = 14f,
                                center = center
                            )
                            drawCircle(
                                color = Color.White,
                                radius = 14f,
                                center = center,
                                style = androidx.compose.ui.graphics.drawscope.Stroke(width = 3f)
                            )
                        }
                    }
                    if (pillState.analyzing) {
                        CircularProgressIndicator(modifier = Modifier.align(Alignment.Center))
                    }
                }

                Row(
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.SpaceBetween,
                    modifier = Modifier.fillMaxWidth()
                ) {
                    Text(
                        text = "当前检出：${pillState.points.size} 粒",
                        style = MaterialTheme.typography.titleLarge,
                        modifier = Modifier.testTag("pill_counter_result_count")
                    )
                    Text(
                        text = "点按画面可人工补点或删除误点",
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant
                    )
                }

                if (pillState.clusters.isNotEmpty()) {
                    FlowRow(
                        horizontalArrangement = Arrangement.spacedBy(MedboxSpacing.Space2),
                        verticalArrangement = Arrangement.spacedBy(MedboxSpacing.Space1)
                    ) {
                        pillState.clusters.forEach { cl ->
                            MedboxStatusBadge("${cl.label} ${cl.count}", MedboxStatusTone.Info)
                        }
                    }
                }

                if (!pillState.degradedReason.isNullOrBlank()) {
                    Text(
                        text = pillState.degradedReason,
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant
                    )
                }

                Column {
                    Text(
                        text = "检测灵敏度微调（${pillState.sensitivityOffset.toInt()}）",
                        style = MaterialTheme.typography.labelMedium
                    )
                    Slider(
                        value = pillState.sensitivityOffset,
                        onValueChange = viewModel::setPillCounterSensitivity,
                        valueRange = -30f..30f
                    )
                }

                if (availableMeds.isNotEmpty()) {
                    val selectedMed = availableMeds.firstOrNull { it.id == pillState.targetMedId }
                    MedboxButton(
                        text = if (selectedMed != null) {
                            "同步 ${pillState.points.size} 粒到「${selectedMed.name}」库存"
                        } else {
                            "选择药品并写入库存（${pillState.points.size}）"
                        },
                        onClick = {
                            if (selectedMed != null) {
                                viewModel.applyPillCountToMedication(selectedMed.id)
                            } else {
                                showTargetMedSheet = true
                            }
                        },
                        leadingIcon = Icons.Rounded.Check,
                        modifier = Modifier
                            .fillMaxWidth()
                            .testTag("pill_apply_stock_btn")
                    )
                }
            }
        }
    }

    if (showTargetMedSheet) {
        MedboxSelectSheet(
            title = "选择要更新库存的药品",
            options = availableMeds.map { MedboxSelectOption(it.id, it.name, it.dosageText.ifBlank { null }) },
            selectedValue = pillState.targetMedId,
            onSelect = { medId ->
                viewModel.setPillCounterTargetMed(medId)
                viewModel.applyPillCountToMedication(medId)
            },
            onDismiss = { showTargetMedSheet = false }
        )
    }
}

private fun slotToKind(slot: String): MedboxSlotKind = when (slot) {
    "morning" -> MedboxSlotKind.Morning
    "noon" -> MedboxSlotKind.Noon
    "evening" -> MedboxSlotKind.Evening
    "bedtime" -> MedboxSlotKind.Bedtime
    else -> MedboxSlotKind.Custom
}
