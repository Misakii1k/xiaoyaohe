package com.medbox.app.nativeapp.ui.sorting

import android.graphics.BitmapFactory
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.material.icons.rounded.ExpandMore
import androidx.compose.material.icons.rounded.Replay
import androidx.compose.foundation.shape.RoundedCornerShape
import com.medbox.app.nativeapp.ui.theme.medboxSpatial
import androidx.compose.material3.Icon
import androidx.compose.ui.platform.LocalDensity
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
import androidx.compose.material.icons.rounded.PhotoCamera
import androidx.compose.material.icons.rounded.PhotoLibrary
import androidx.compose.material.icons.rounded.PlayArrow
import androidx.compose.material.icons.rounded.QrCodeScanner
import androidx.compose.material.icons.rounded.ViewModule
import androidx.compose.material.icons.rounded.VolumeOff
import androidx.compose.material.icons.rounded.VolumeUp
import androidx.compose.material3.Checkbox
import com.medbox.app.nativeapp.ui.components.PhotoScanLine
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
import com.medbox.app.nativeapp.platform.media.rememberCameraCaptureLauncher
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
import com.medbox.app.nativeapp.ui.theme.medboxEffects
import com.medbox.app.nativeapp.ui.theme.medboxRiseTransitions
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
    val weekly = viewModel.weekly
    val week by weekly.ui.collectAsStateWithLifecycle()
    androidx.lifecycle.compose.LifecycleResumeEffect(weekly) {
        weekly.refresh()
        onPauseOrDispose { weekly.stop() }
    }
    LaunchedEffect(state.deductionMode, state.wizardActive) {
        if (!state.wizardActive) weekly.refresh()
    }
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
                    snackbarHostState.showSnackbar(MedboxSnackbarVisuals(message = "未绑定条码 ${event.code}"))
                }
            }
        }
    }

    val draft = week.draft
    val plan = week.plan
    if (week.active && draft != null && plan != null) {
        androidx.activity.compose.BackHandler { weekly.exit() }
        WeeklyWizard(
            plan, draft.index, draft.ends, week.busy,
            onEnd = { weekly.move(draft.index, draft.index, it) },
            onMove = { weekly.move(draft.index, it) },
            onExit = weekly::exit,
            onSpeak = weekly::speak,
            onConfirm = weekly::confirm,
            modifier = modifier.padding(bottom = 86.dp)
        )
        return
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
                bottom = 96.dp
            ),
            verticalArrangement = Arrangement.spacedBy(10.dp),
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
                            style = MaterialTheme.typography.headlineSmall,
                            modifier = Modifier
                                .testTag("sorting_heading")
                                .semantics { heading() }
                        )
                        Text(
                            text = state.todayDate.toString(),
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

            if (state.hasAnyMedication) item(key = "weekly_start") {
                WeeklyStart(week, weekly)
            }
            if (state.hasAnyMedication) item(key = "sort_deduction_banner") {
                Surface(
                    onClick = { showModeSheet = true },
                    shape = MedboxShapes.large,
                    color = MaterialTheme.colorScheme.surfaceContainer,
                    modifier = Modifier.fillMaxWidth().testTag("sorting_mode_card")
                ) {
                    Row(
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(MedboxSpacing.Space2),
                        modifier = Modifier.padding(horizontal = MedboxSpacing.Space4, vertical = MedboxSpacing.Space3)
                    ) {
                        Text(
                            text = if (state.deductionMode == InventoryDeductionMode.Sort) "分药后扣库存" else "服药后扣库存",
                            style = MaterialTheme.typography.titleSmall,
                            modifier = Modifier.weight(1f)
                        )
                        Icon(Icons.Rounded.ExpandMore, contentDescription = "更改扣库存时机")
                    }
                }
            }

            if (!state.loading && !state.hasAnyMedication) {
                item(key = "sort_empty_db") {
                    MedboxEmptyState(
                        illustration = com.medbox.app.R.drawable.pillbox_banner,
                        title = "按时段分药",
                        description = "添加用药计划，按早、中、晚逐格核对。",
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
                        illustration = com.medbox.app.R.drawable.pillbox_banner,
                        title = "今天无需分药",
                        description = "有定时用药时会在这里显示。",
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
                        modifier = Modifier.fillMaxWidth()
                    ) {
                        Row(
                            verticalAlignment = Alignment.CenterVertically,
                            horizontalArrangement = Arrangement.spacedBy(12.dp),
                            modifier = Modifier.padding(16.dp)
                        ) {
                            Column(
                                verticalArrangement = Arrangement.spacedBy(MedboxSpacing.Space3),
                                modifier = Modifier.weight(1f)
                            ) {
                                Text(
                                    text = "今日 · ${state.cards.count { !it.isRestDay && !it.isExpired }} 种",
                                    style = MaterialTheme.typography.titleLarge,
                                    color = MaterialTheme.colorScheme.onPrimaryContainer
                                )
                                if (state.hasRecoverableDraft) {
                                    MedboxButton(
                                        text = "继续分药",
                                        onClick = { viewModel.startOrResumeWizard(resumeDraft = true) },
                                        leadingIcon = Icons.Rounded.PlayArrow,
                                        modifier = Modifier
                                            .fillMaxWidth()
                                            .testTag("sorting_resume_draft_btn")
                                    )
                                    MedboxButton(
                                        text = "重新开始",
                                        onClick = { viewModel.startOrResumeWizard(resumeDraft = false) },
                                        variant = MedboxButtonVariant.Outlined,
                                        modifier = Modifier
                                            .fillMaxWidth()
                                            .testTag("sorting_restart_btn")
                                    )
                                } else {
                                    MedboxButton(
                                        text = "仅分今天 · 逐盒确认",
                                        onClick = { viewModel.startOrResumeWizard(resumeDraft = false) },
                                        leadingIcon = Icons.Rounded.PlayArrow,
                                        modifier = Modifier
                                            .fillMaxWidth()
                                            .testTag("sorting_start_wizard_btn")
                                    )
                                }
                            }
                            Image(
                                painter = androidx.compose.ui.res.painterResource(com.medbox.app.R.drawable.pillbox_banner),
                                contentDescription = null,
                                modifier = Modifier.fillMaxWidth(0.4f)
                            )
                        }
                    }
                }

            }

            // Quick utility tools row: Barcode scanner + Pill Counter
            item(key = "sort_tools_row") {
                FlowRow(
                    horizontalArrangement = Arrangement.spacedBy(MedboxSpacing.Space2),
                    verticalArrangement = Arrangement.spacedBy(MedboxSpacing.Space2),
                    modifier = Modifier.fillMaxWidth()
                ) {
                    MedboxButton(
                        text = "扫码认药",
                        onClick = { showScannerSheet = true },
                        variant = MedboxButtonVariant.Tonal,
                        leadingIcon = Icons.Rounded.QrCodeScanner,
                        modifier = Modifier.weight(1f)
                            .testTag("sorting_scan_barcode_btn")
                    )
                    MedboxButton(
                        text = "拍照数药",
                        onClick = { viewModel.openPillCounter() },
                        variant = MedboxButtonVariant.Tonal,
                        leadingIcon = Icons.Rounded.CameraAlt,
                        modifier = Modifier.weight(1f)
                            .testTag("sorting_pill_counter_btn")
                    )
                }
            }

            if (!state.loading) {
                // Today's medication preview list
                items(state.cards, key = { it.medId }) { card ->
                    Surface(
                        shape = MedboxShapes.large,
                        color = MaterialTheme.colorScheme.surface,
                        modifier = medboxAnimateItem()
                            .fillMaxWidth()
                            .testTag("sorting_preview_card_${card.medId}")
                    ) {
                        Column(
                            verticalArrangement = Arrangement.spacedBy(MedboxSpacing.Space2),
                            modifier = Modifier.padding(MedboxSpacing.Space4)
                        ) {
                            FlowRow(
                                verticalArrangement = Arrangement.spacedBy(MedboxSpacing.Space1),
                                horizontalArrangement = Arrangement.spacedBy(MedboxSpacing.Space2),
                                modifier = Modifier.fillMaxWidth()
                            ) {
                                Text(
                                    text = card.medName,
                                    style = MaterialTheme.typography.titleMedium
                                )
                                when {
                                    card.isExpired -> MedboxStatusBadge("已过期", MedboxStatusTone.Danger)
                                    card.isRestDay -> MedboxStatusBadge("今日休药", MedboxStatusTone.Muted)
                                    card.alreadyPreDeductedToday -> MedboxStatusBadge("已分装", MedboxStatusTone.Ok, icon = Icons.Rounded.Check)
                                    card.completedInDraft -> MedboxStatusBadge("已核对", MedboxStatusTone.Info)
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

@OptIn(ExperimentalLayoutApi::class)
@Composable
private fun SortingWizardFlow(
    state: SortingUiState,
    viewModel: SortingViewModel,
    modifier: Modifier = Modifier
) {
    val card = state.cards.getOrNull(state.currentMedIndex) ?: return
    val total = state.cards.size
    val currentStep = state.currentMedIndex + 1
    val listState = rememberLazyListState()
    LaunchedEffect(card.medId) { listState.scrollToItem(0) }

    Column(
        modifier = modifier
            .fillMaxSize()
            .testTag("sorting_wizard_active")
    ) {
        Surface(
            color = MaterialTheme.colorScheme.surface,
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
                    Spacer(Modifier.weight(1f))
                    MedboxIconButton(
                        icon = Icons.Rounded.Replay,
                        contentDescriptionText = "重听",
                        onClick = viewModel::speakCurrentCard,
                        modifier = Modifier.testTag("sorting_tts_replay_btn")
                    )
                    MedboxButton(
                        text = if (state.ttsRate == SortTtsRate.Slow) "慢速" else "常速",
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
                    stepTitle = "分药核对"
                )
            }
        }

        LazyColumn(
            state = listState,
            contentPadding = PaddingValues(MedboxSpacing.Space4),
            verticalArrangement = Arrangement.spacedBy(MedboxSpacing.Space3),
            modifier = Modifier
                .weight(1f)
                .fillMaxWidth()
        ) {
            item(key = "wizard_card_${card.medId}") {
                Surface(
                    shape = MedboxShapes.large,
                    color = MaterialTheme.colorScheme.primaryContainer,
                    modifier = medboxAnimateItem()
                        .fillMaxWidth()
                ) {
                    Column(
                        verticalArrangement = Arrangement.spacedBy(MedboxSpacing.Space2),
                        modifier = Modifier.padding(MedboxSpacing.Space4)
                    ) {
                        Text(text = card.medName, style = MaterialTheme.typography.headlineSmall)
                        if (card.dosageText.isNotBlank()) {
                            Text(
                                text = "规格：${card.dosageText}",
                                style = MaterialTheme.typography.bodyMedium,
                                color = MaterialTheme.colorScheme.onSurfaceVariant
                            )
                        }
                        val stockLine = when {
                            card.isExpired -> "已过期，请勿分装。"
                            card.isRestDay -> "今日休药，无需分装。"
                            card.alreadyPreDeductedToday -> "今日已分装，请勿重复放药"
                            state.deductionMode == InventoryDeductionMode.Sort ->
                                "确认后扣今日用量 · ${card.stockRemainingText ?: "未设库存"}"
                            else -> "服药后扣库存"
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
                    animationSpec = medboxEffects(),
                    label = "sorting_cell_border"
                )
                val borderWidth by animateDpAsState(
                    targetValue = if (cell.checked) {
                        MedboxElevation.SelectedBorderWidth
                    } else {
                        MedboxElevation.BorderWidth
                    },
                    animationSpec = medboxEffects(),
                    label = "sorting_cell_border_width"
                )
                val radius by animateDpAsState(
                    targetValue = if (cell.checked) 26.dp else 16.dp,
                    animationSpec = medboxSpatial(),
                    label = "sorting_slot_radius"
                )
                Surface(
                    onClick = { viewModel.toggleSlotChecked(cell.occurrenceId) },
                    shape = RoundedCornerShape(radius),
                    color = MaterialTheme.colorScheme.surface,
                    border = BorderStroke(borderWidth, borderColor),
                    interactionSource = interactionSource,
                    modifier = medboxAnimateItem()
                        .fillMaxWidth()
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
                            FlowRow(
                                verticalArrangement = Arrangement.spacedBy(MedboxSpacing.Space1),
                                horizontalArrangement = Arrangement.spacedBy(MedboxSpacing.Space2)
                            ) {
                                MedboxSlotChip(
                                    label = "${cell.slotLabel} ${cell.timeLabel}",
                                    slotKind = slotToKind(cell.slot)
                                )
                                if (cell.preDeducted) {
                                    MedboxStatusBadge("已分装", MedboxStatusTone.Ok)
                                }
                            }
                            Spacer(modifier = Modifier.height(MedboxSpacing.Space1))
                            Text(
                                text = buildString {
                                    append(if (cell.preDeducted) "已分装，请勿重复放药" else "放入 ${cell.doseLabel}")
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
                        text = "上一步",
                        onClick = { viewModel.moveWizardStep(state.currentMedIndex - 1) },
                        variant = MedboxButtonVariant.Tonal,
                        enabled = !state.busy,
                        modifier = Modifier.weight(1f)
                    )
                }
                MedboxButton(
                    text = when {
                        currentStep == total -> "完成"
                        card.isExpired || card.isRestDay -> "跳过"
                        else -> "确认"
                    },
                    onClick = viewModel::confirmCurrentCardAndAdvance,
                    leadingIcon = if (LocalDensity.current.fontScale <= 1.1f) Icons.Rounded.CheckCircle else null,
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

    val handlePillPhotoUri: (android.net.Uri) -> Unit = { uri ->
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
    val photoPicker = rememberLauncherForActivityResult(ActivityResultContracts.GetContent()) { uri ->
        if (uri != null) handlePillPhotoUri(uri)
    }
    val cameraCaptureLauncher = rememberCameraCaptureLauncher(onPhotoCaptured = handlePillPhotoUri)

    MedboxBottomSheet(
        title = "拍照数药",
        onDismissRequest = viewModel::closePillCounter
    ) {
        Column(
            verticalArrangement = Arrangement.spacedBy(MedboxSpacing.Space3),
            modifier = Modifier.fillMaxWidth().verticalScroll(rememberScrollState())
        ) {
            MedboxSegmentedControl(
                options = PillCountMode.entries.map { MedboxSegmentOption(it, it.label) },
                selectedValue = pillState.mode,
                onSelect = viewModel::setPillCounterMode,
                itemTagPrefix = "pill_mode"
            )

            if (pillState.mode == PillCountMode.Blister) {
                Column(
                    verticalArrangement = Arrangement.spacedBy(MedboxSpacing.Space2),
                    modifier = Modifier.fillMaxWidth()
                ) {
                    MedboxStepper(
                        value = pillState.blisterRows.toDouble(),
                        onValueChange = { viewModel.setBlisterDimensions(it.toInt(), pillState.blisterCols) },
                        label = "行数",
                        minValue = 1.0,
                        maxValue = 12.0,
                        modifier = Modifier.fillMaxWidth()
                    )
                    MedboxStepper(
                        value = pillState.blisterCols.toDouble(),
                        onValueChange = { viewModel.setBlisterDimensions(pillState.blisterRows, it.toInt()) },
                        label = "列数",
                        minValue = 1.0,
                        maxValue = 12.0,
                        modifier = Modifier.fillMaxWidth()
                    )
                }
            }

            Row(
                horizontalArrangement = Arrangement.spacedBy(MedboxSpacing.Space2),
                modifier = Modifier.fillMaxWidth()
            ) {
                MedboxButton(
                    text = if (pillState.sourceBitmap == null) "直接拍照" else "重新拍照",
                    onClick = cameraCaptureLauncher,
                    variant = MedboxButtonVariant.Filled,
                    leadingIcon = Icons.Rounded.PhotoCamera,
                    modifier = Modifier
                        .weight(1f)
                        .testTag("pill_camera_btn")
                )
                MedboxButton(
                    text = if (pillState.sourceBitmap == null) "选相册" else "换照片",
                    onClick = { photoPicker.launch("image/*") },
                    variant = MedboxButtonVariant.Tonal,
                    leadingIcon = Icons.Rounded.PhotoLibrary,
                    modifier = Modifier
                        .weight(1f)
                        .testTag("pill_pick_photo_btn")
                )
            }

            val bmp = pillState.sourceBitmap
            if (bmp != null) {
                val aspect = (bmp.width.toFloat() / bmp.height.toFloat()).coerceIn(0.6f, 2.0f)
                Box(
                    modifier = Modifier
                        .fillMaxWidth()
                        .aspectRatio(aspect)
                        .clip(MedboxShapes.medium)
                        .pointerInput(bmp, pillState.points, pillState.analyzing) {
                            if (pillState.analyzing) return@pointerInput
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
                        PhotoScanLine(Modifier.fillMaxSize())
                        Surface(
                            color = MaterialTheme.colorScheme.surface,
                            shape = MedboxShapes.medium,
                            modifier = Modifier.align(Alignment.BottomCenter).padding(8.dp)
                        ) {
                            Text(
                                text = "正在识别…",
                                style = MaterialTheme.typography.labelLarge,
                                modifier = Modifier.padding(horizontal = 12.dp, vertical = 6.dp)
                            )
                        }
                    }
                }

                FlowRow(
                    horizontalArrangement = Arrangement.spacedBy(MedboxSpacing.Space2),
                    modifier = Modifier.fillMaxWidth()
                ) {
                    Text(
                        text = "共 ${pillState.points.size} 粒",
                        style = MaterialTheme.typography.titleLarge,
                        modifier = Modifier.testTag("pill_counter_result_count")
                    )
                    Text(
                        text = "点照片增删标记",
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
                        text = "灵敏度（${pillState.sensitivityOffset.toInt()}）",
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
                    if (selectedMed != null) {
                        Text(selectedMed.name, style = MaterialTheme.typography.titleMedium)
                    }
                    MedboxButton(
                        text = if (selectedMed != null) "更新库存" else "选择药品并更新库存",
                        enabled = !pillState.analyzing,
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
            title = "选择药品",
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
