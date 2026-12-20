package com.medbox.app.nativeapp.ui.today

import androidx.compose.animation.AnimatedContent
import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.animateColorAsState
import androidx.compose.animation.core.animateDpAsState
import androidx.compose.animation.core.animateIntAsState
import androidx.compose.animation.expandHorizontally
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.shrinkHorizontally
import androidx.compose.animation.togetherWith
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.defaultMinSize
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.rememberScrollState
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.Add
import androidx.compose.material.icons.rounded.AutoAwesome
import androidx.compose.material.icons.rounded.CalendarMonth
import androidx.compose.material.icons.rounded.Check
import androidx.compose.material.icons.rounded.CheckCircle
import androidx.compose.material.icons.rounded.ChevronLeft
import androidx.compose.material.icons.rounded.ChevronRight
import androidx.compose.material.icons.rounded.Medication
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.SnackbarHostState
import androidx.compose.material3.SnackbarResult
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.key
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.role
import androidx.compose.ui.semantics.selected
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.style.TextDecoration
import androidx.compose.ui.unit.IntSize
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.medbox.app.nativeapp.ui.components.MedboxBottomSheet
import com.medbox.app.nativeapp.ui.components.MedboxButton
import com.medbox.app.nativeapp.ui.components.MedboxButtonVariant
import com.medbox.app.nativeapp.ui.components.MedboxEmptyState
import com.medbox.app.nativeapp.ui.components.MedboxErrorState
import com.medbox.app.nativeapp.ui.components.MedboxIconButton
import com.medbox.app.nativeapp.ui.components.MedboxSlotChip
import com.medbox.app.nativeapp.ui.components.MedboxSlotKind
import com.medbox.app.nativeapp.ui.components.MedboxSnackbarVisuals
import com.medbox.app.nativeapp.ui.components.MedboxStatusBadge
import com.medbox.app.nativeapp.ui.components.MedboxStatusTone
import com.medbox.app.nativeapp.ui.components.MedboxTopbarPill
import com.medbox.app.nativeapp.ui.theme.MedboxElevation
import com.medbox.app.nativeapp.ui.theme.MedboxMotion
import com.medbox.app.nativeapp.ui.theme.MedboxShapes
import com.medbox.app.nativeapp.ui.theme.MedboxSpacing
import com.medbox.app.nativeapp.ui.theme.MedboxThemeTokens
import com.medbox.app.nativeapp.ui.theme.medboxAnimateItem
import com.medbox.app.nativeapp.ui.theme.medboxPressScale
import com.medbox.app.nativeapp.ui.theme.medboxRiseTransitions
import com.medbox.app.nativeapp.ui.theme.medboxStateTransitions
import com.medbox.app.nativeapp.ui.theme.medboxTween
import kotlinx.coroutines.flow.collectLatest
import java.time.Instant
import java.time.ZoneId
import java.time.format.DateTimeFormatter

@OptIn(ExperimentalLayoutApi::class)
@Composable
fun TodayScreen(
    viewModel: TodayViewModel,
    snackbarHostState: SnackbarHostState,
    onAddMedication: () -> Unit,
    onOpenHistory: () -> Unit,
    onOpenAssistant: () -> Unit,
    modifier: Modifier = Modifier
) {
    val state by viewModel.uiState.collectAsStateWithLifecycle()
    var detailItem by remember { mutableStateOf<TodayDoseItemUi?>(null) }

    LaunchedEffect(viewModel) {
        viewModel.events.collectLatest { event ->
            when (event) {
                is TodayEvent.ShowUndoSnackbar -> {
                    val result = snackbarHostState.showSnackbar(
                        MedboxSnackbarVisuals(
                            message = event.message,
                            actionLabel = "撤销"
                        )
                    )
                    if (result == SnackbarResult.ActionPerformed) {
                        viewModel.undoTokens(event.tokens)
                    }
                }
                is TodayEvent.ShowMessage -> {
                    snackbarHostState.showSnackbar(
                        MedboxSnackbarVisuals(message = event.message, actionLabel = null)
                    )
                }
            }
        }
    }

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
            .testTag("today_screen")
    ) {
        // Topbar with unified right-aligned AI assistant pill
        item(key = "today_header") {
            Row(
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.SpaceBetween,
                modifier = Modifier.fillMaxWidth()
            ) {
                Column(modifier = Modifier.weight(1f)) {
                    Text(
                        text = if (state.isSelectedToday) "今天" else state.selectedDate,
                        style = MaterialTheme.typography.headlineLarge,
                        modifier = Modifier
                            .testTag("today_heading")
                            .semantics { heading() }
                    )
                    Text(
                        text = if (state.isSelectedToday) state.todayDate else "历史/计划预览（只读）",
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant
                    )
                }
                MedboxTopbarPill(
                    label = "AI 助手",
                    icon = Icons.Rounded.AutoAwesome,
                    onClick = onOpenAssistant,
                    contentDescriptionText = "打开 AI 助手",
                    modifier = Modifier.testTag("topbar_ai_pill")
                )
            }
        }

        // Week calendar rail
        item(key = "today_week_rail") {
            WeekCalendarCard(
                days = state.weekDays,
                showJumpToday = !state.isSelectedToday,
                onSelectDate = viewModel::selectDate,
                onPrevWeek = { viewModel.shiftWeek(-1) },
                onNextWeek = { viewModel.shiftWeek(1) },
                onJumpToday = viewModel::jumpToToday
            )
        }

        if (state.errorMessage != null) {
            item(key = "today_error") {
                MedboxErrorState(
                    title = "排程加载失败",
                    description = state.errorMessage.orEmpty(),
                    modifier = medboxAnimateItem()
                )
            }
        }

        if (!state.loading && !state.hasAnyMedication) {
            item(key = "today_empty_db") {
                MedboxEmptyState(
                    title = "药箱里还没有药品",
                    description = "添加药品后，这里会按早中晚安排提醒和打卡。",
                    icon = Icons.Rounded.Medication,
                    primaryActionLabel = "添加药品",
                    onPrimaryAction = onAddMedication,
                    secondaryActionLabel = "查看用药日历",
                    onSecondaryAction = onOpenHistory,
                    modifier = medboxAnimateItem()
                        .testTag("today_empty_state")
                )
            }
        } else if (!state.loading && state.totalCount == 0) {
            item(key = "today_no_schedule") {
                MedboxEmptyState(
                    title = if (state.isSelectedToday) "今日暂无用药安排" else "该日暂无用药安排",
                    description = "可以检查提醒时段，或添加新药。",
                    icon = Icons.Rounded.CalendarMonth,
                    primaryActionLabel = "添加药品",
                    onPrimaryAction = onAddMedication,
                    secondaryActionLabel = "查看用药日历",
                    onSecondaryAction = onOpenHistory,
                    modifier = medboxAnimateItem()
                        .testTag("today_no_schedule_state")
                )
            }
        } else if (!state.loading) {
            // Progress hero card
            item(key = "today_progress") {
                TodayProgressHeroCard(state = state, modifier = medboxAnimateItem())
            }

            // Slot filter chips
            if (state.availableSlots.size > 1) {
                item(key = "today_slot_filters") {
                    Row(
                        horizontalArrangement = Arrangement.spacedBy(MedboxSpacing.Space2),
                        modifier = medboxAnimateItem()
                            .fillMaxWidth()
                            .horizontalScroll(rememberScrollState())
                    ) {
                        MedboxSlotChip(
                            label = "全部",
                            slotKind = MedboxSlotKind.Custom,
                            selected = state.selectedSlotFilter == null,
                            onClick = { viewModel.selectSlotFilter(null) },
                            modifier = Modifier.testTag("today_filter_all")
                        )
                        state.availableSlots.forEach { (slot, label) ->
                            MedboxSlotChip(
                                label = label,
                                slotKind = slot.toSlotKind(),
                                selected = state.selectedSlotFilter == slot,
                                onClick = { viewModel.selectSlotFilter(slot) },
                                modifier = Modifier.testTag("today_filter_$slot")
                            )
                        }
                    }
                }
            }

            // Slot groups
            items(state.slotGroups, key = { "${state.selectedDate}_${it.slot}" }) { group ->
                TodaySlotGroupCard(
                    group = group,
                    isToday = state.isSelectedToday,
                    busyIds = state.busyOccurrenceIds,
                    onConfirmAll = { viewModel.confirmSlotGroup(group) },
                    onConfirmSingle = viewModel::confirmSingle,
                    onOpenDetail = { detailItem = it },
                    modifier = medboxAnimateItem()
                )
            }
        }
    }

    val activeDetail = detailItem
    if (activeDetail != null) {
        MedboxBottomSheet(
            title = activeDetail.medName,
            onDismissRequest = { detailItem = null }
        ) {
            Column(verticalArrangement = Arrangement.spacedBy(MedboxSpacing.Space3)) {
                FlowRow(
                    horizontalArrangement = Arrangement.spacedBy(MedboxSpacing.Space2),
                    verticalArrangement = Arrangement.spacedBy(MedboxSpacing.Space2)
                ) {
                    MedboxStatusBadge(label = "每次 ${activeDetail.doseLabel}", tone = MedboxStatusTone.Info)
                    if (activeDetail.mealSummary.isNotBlank()) {
                        MedboxStatusBadge(label = activeDetail.mealSummary, tone = MedboxStatusTone.Muted)
                    }
                    if (!activeDetail.stockSummary.isNullOrBlank()) {
                        MedboxStatusBadge(
                            label = activeDetail.stockSummary,
                            tone = if (activeDetail.isLowStock) MedboxStatusTone.Warn else MedboxStatusTone.Ok
                        )
                    }
                }
                if (activeDetail.dosageText.isNotBlank()) {
                    Text(
                        text = "规格：${activeDetail.dosageText}",
                        style = MaterialTheme.typography.bodyMedium,
                        color = MaterialTheme.colorScheme.onSurfaceVariant
                    )
                }
                if (activeDetail.preDeducted) {
                    Text(
                        text = "分药时已预扣库存，不会重复扣减。",
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.primary
                    )
                }
                Spacer(modifier = Modifier.height(MedboxSpacing.Space1))
                if (state.isSelectedToday && activeDetail.status != TodayDoseStatus.Expired) {
                    MedboxButton(
                        text = if (activeDetail.status == TodayDoseStatus.Taken) "已服用" else "确认已服用",
                        onClick = {
                            viewModel.confirmSingle(activeDetail)
                            detailItem = null
                        },
                        enabled = activeDetail.status != TodayDoseStatus.Taken,
                        leadingIcon = Icons.Rounded.CheckCircle,
                        modifier = Modifier
                            .fillMaxWidth()
                            .testTag("today_sheet_confirm_btn")
                    )
                    if (activeDetail.status != TodayDoseStatus.Skipped) {
                        MedboxButton(
                            text = "本次跳过",
                            onClick = {
                                viewModel.skipSingle(activeDetail)
                                detailItem = null
                            },
                            variant = MedboxButtonVariant.Tonal,
                            modifier = Modifier
                                .fillMaxWidth()
                                .testTag("today_sheet_skip_btn")
                        )
                    }
                }
            }
        }
    }
}

@Composable
private fun WeekCalendarCard(
    days: List<TodayDayPillUi>,
    showJumpToday: Boolean,
    onSelectDate: (String) -> Unit,
    onPrevWeek: () -> Unit,
    onNextWeek: () -> Unit,
    onJumpToday: () -> Unit
) {
    val minTouch = MedboxThemeTokens.minTouchTarget
    Surface(
        shape = MedboxShapes.large,
        color = MaterialTheme.colorScheme.surface,
        border = BorderStroke(MedboxElevation.BorderWidth, MaterialTheme.colorScheme.outlineVariant),
        modifier = Modifier.fillMaxWidth()
    ) {
        Column(modifier = Modifier.padding(MedboxSpacing.Space3)) {
            Row(
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.SpaceBetween,
                modifier = Modifier.fillMaxWidth()
            ) {
                MedboxIconButton(
                    icon = Icons.Rounded.ChevronLeft,
                    contentDescriptionText = "上一周",
                    onClick = onPrevWeek
                )
                if (showJumpToday) {
                    MedboxButton(
                        text = "回到今天",
                        onClick = onJumpToday,
                        variant = MedboxButtonVariant.Text
                    )
                } else {
                    Text(
                        text = "本周服药节奏",
                        style = MaterialTheme.typography.labelLarge,
                        color = MaterialTheme.colorScheme.onSurfaceVariant
                    )
                }
                MedboxIconButton(
                    icon = Icons.Rounded.ChevronRight,
                    contentDescriptionText = "下一周",
                    onClick = onNextWeek
                )
            }
            Row(
                horizontalArrangement = Arrangement.spacedBy(MedboxSpacing.Space1),
                modifier = Modifier
                    .fillMaxWidth()
                    .horizontalScroll(rememberScrollState())
            ) {
                days.forEach { day ->
                    val bg by animateColorAsState(
                        targetValue = when {
                            day.isSelected -> MaterialTheme.colorScheme.primary
                            day.isToday -> MaterialTheme.colorScheme.primaryContainer
                            else -> MaterialTheme.colorScheme.surfaceContainerLow
                        },
                        animationSpec = medboxTween(),
                        label = "day_pill_bg"
                    )
                    val fg by animateColorAsState(
                        targetValue = when {
                            day.isSelected -> MaterialTheme.colorScheme.onPrimary
                            day.isToday -> MaterialTheme.colorScheme.onPrimaryContainer
                            else -> MaterialTheme.colorScheme.onSurface
                        },
                        animationSpec = medboxTween(),
                        label = "day_pill_fg"
                    )
                    Surface(
                        onClick = { onSelectDate(day.localDate) },
                        shape = MedboxShapes.medium,
                        color = bg,
                        contentColor = fg,
                        modifier = Modifier
                            .defaultMinSize(minWidth = minTouch, minHeight = minTouch)
                            .semantics {
                                role = Role.Tab
                                selected = day.isSelected
                                contentDescription = "${day.localDate} 星期${day.weekdayLabel}"
                            }
                    ) {
                        Column(
                            horizontalAlignment = Alignment.CenterHorizontally,
                            verticalArrangement = Arrangement.Center,
                            modifier = Modifier.padding(horizontal = 6.dp, vertical = 6.dp)
                        ) {
                            Text(text = day.weekdayLabel, style = MaterialTheme.typography.labelSmall, maxLines = 1)
                            Text(text = day.dayOfMonth, style = MaterialTheme.typography.labelLarge, maxLines = 1)
                        }
                    }
                }
            }
        }
    }
}

@Composable
private fun TodayProgressHeroCard(state: TodayUiState, modifier: Modifier = Modifier) {
    val allDone = state.totalCount > 0 && state.pendingCount == 0
    val percent by animateIntAsState(
        targetValue = (state.progressFraction * 100f).toInt(),
        animationSpec = medboxTween(MedboxMotion.MediumMillis, MedboxMotion.MediumEasing),
        label = "today_percent"
    )
    val containerColor by animateColorAsState(
        targetValue = if (allDone) {
            MaterialTheme.colorScheme.primaryContainer
        } else {
            MaterialTheme.colorScheme.surface
        },
        animationSpec = medboxTween(MedboxMotion.MediumMillis, MedboxMotion.MediumEasing),
        label = "today_progress_container"
    )
    val (riseEnter, riseExit) = medboxRiseTransitions()
    Surface(
        shape = MedboxShapes.extraLarge,
        color = containerColor,
        border = BorderStroke(MedboxElevation.BorderWidth, MaterialTheme.colorScheme.outlineVariant),
        modifier = modifier
            .fillMaxWidth()
            .testTag("today_progress_card")
    ) {
        Row(
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(MedboxSpacing.Space4),
            modifier = Modifier
                .fillMaxWidth()
                .padding(MedboxSpacing.Space5)
        ) {
            Box(contentAlignment = Alignment.Center, modifier = Modifier.size(84.dp)) {
                CircularProgressIndicator(
                    progress = { state.progressFraction.coerceIn(0f, 1f) },
                    modifier = Modifier.size(84.dp),
                    strokeWidth = 8.dp,
                    color = MaterialTheme.colorScheme.primary,
                    trackColor = MaterialTheme.colorScheme.surfaceContainerHigh
                )
                Text(
                    text = "$percent%",
                    style = MaterialTheme.typography.titleMedium,
                    color = MaterialTheme.colorScheme.onSurface
                )
            }
            Column(
                verticalArrangement = Arrangement.spacedBy(MedboxSpacing.Space1),
                modifier = Modifier.weight(1f)
            ) {
                AnimatedContent(
                    targetState = allDone,
                    transitionSpec = { riseEnter togetherWith riseExit },
                    label = "today_progress_title"
                ) { done ->
                    Row(
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(MedboxSpacing.Space2)
                    ) {
                        Text(
                            text = if (done) "今日已全部完成" else "已服 ${state.takenCount} / ${state.totalCount}",
                            style = MaterialTheme.typography.titleLarge,
                            color = MaterialTheme.colorScheme.onSurface
                        )
                        if (done) {
                            MedboxStatusBadge(label = "已完成", tone = MedboxStatusTone.Ok)
                        }
                    }
                }
                Text(
                    text = "待服 ${state.pendingCount} · 跳过 ${state.skippedCount}",
                    style = MaterialTheme.typography.bodyMedium,
                    color = MaterialTheme.colorScheme.onSurfaceVariant
                )
            }
        }
    }
}

@OptIn(ExperimentalLayoutApi::class)
@Composable
private fun TodaySlotGroupCard(
    group: TodaySlotGroupUi,
    isToday: Boolean,
    busyIds: Set<String>,
    onConfirmAll: () -> Unit,
    onConfirmSingle: (TodayDoseItemUi) -> Unit,
    onOpenDetail: (TodayDoseItemUi) -> Unit,
    modifier: Modifier = Modifier
) {
    val borderColor by animateColorAsState(
        targetValue = if (group.isNextFocus) {
            MaterialTheme.colorScheme.primary
        } else {
            MaterialTheme.colorScheme.outlineVariant
        },
        animationSpec = medboxTween(),
        label = "slot_group_border"
    )
    val borderWidth by animateDpAsState(
        targetValue = if (group.isNextFocus) {
            MedboxElevation.SelectedBorderWidth
        } else {
            MedboxElevation.BorderWidth
        },
        animationSpec = medboxTween(),
        label = "slot_group_border_width"
    )
    val border = BorderStroke(borderWidth, borderColor)
    val fadeSpec = medboxTween<Float>()
    val sizeSpec = medboxTween<IntSize>(MedboxMotion.MediumMillis, MedboxMotion.MediumEasing)
    val (stateEnter, stateExit) = medboxStateTransitions()
    val focusState = when {
        group.isNextFocus -> 1
        group.allCompleted -> 2
        else -> 0
    }

    Surface(
        shape = MedboxShapes.large,
        color = MaterialTheme.colorScheme.surface,
        border = border,
        modifier = modifier
            .fillMaxWidth()
            .testTag("today_slot_group_${group.slot}")
    ) {
        Column(
            verticalArrangement = Arrangement.spacedBy(MedboxSpacing.Space3),
            modifier = Modifier
                .fillMaxWidth()
                .padding(MedboxSpacing.Space4)
        ) {
            Row(
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.SpaceBetween,
                modifier = Modifier.fillMaxWidth()
            ) {
                Row(
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(MedboxSpacing.Space2),
                    modifier = Modifier.weight(1f)
                ) {
                    MedboxSlotChip(
                        label = "${group.label} ${group.timeLabel}",
                        slotKind = group.slot.toSlotKind()
                    )
                    AnimatedContent(
                        targetState = focusState,
                        transitionSpec = { stateEnter togetherWith stateExit },
                        label = "slot_group_focus"
                    ) { state ->
                        when (state) {
                            1 -> MedboxStatusBadge(label = "下一顿", tone = MedboxStatusTone.Info)
                            2 -> MedboxStatusBadge(label = "已完成", tone = MedboxStatusTone.Ok)
                            else -> Spacer(modifier = Modifier)
                        }
                    }
                }
                AnimatedVisibility(
                    visible = isToday && group.pendingCount > 0,
                    enter = fadeIn(fadeSpec) + expandHorizontally(animationSpec = sizeSpec),
                    exit = fadeOut(fadeSpec) + shrinkHorizontally(animationSpec = sizeSpec)
                ) {
                    MedboxButton(
                        text = "全部已服 (${group.pendingCount})",
                        onClick = onConfirmAll,
                        variant = if (group.isNextFocus) MedboxButtonVariant.Filled else MedboxButtonVariant.Tonal,
                        modifier = Modifier.testTag("today_batch_take_${group.slot}")
                    )
                }
            }

            group.items.forEach { item ->
                key(item.occurrence.id) {
                    val isBusy = item.occurrence.id in busyIds
                    val isDone = item.status == TodayDoseStatus.Taken
                    val interactionSource = remember { MutableInteractionSource() }
                    val nameColor by animateColorAsState(
                        targetValue = if (isDone) {
                            MaterialTheme.colorScheme.onSurfaceVariant
                        } else {
                            MaterialTheme.colorScheme.onSurface
                        },
                        animationSpec = medboxTween(),
                        label = "dose_name_color"
                    )
                    Surface(
                        onClick = { onOpenDetail(item) },
                        shape = MedboxShapes.medium,
                        color = MaterialTheme.colorScheme.surfaceContainerLow,
                        border = BorderStroke(MedboxElevation.BorderWidth, MaterialTheme.colorScheme.outlineVariant),
                        interactionSource = interactionSource,
                        modifier = Modifier
                            .fillMaxWidth()
                            .medboxPressScale(interactionSource, pressedScale = 0.98f)
                            .testTag("today_dose_item_${item.occurrence.id}")
                    ) {
                        Row(
                            verticalAlignment = Alignment.CenterVertically,
                            horizontalArrangement = Arrangement.spacedBy(MedboxSpacing.Space3),
                            modifier = Modifier
                                .fillMaxWidth()
                                .padding(MedboxSpacing.Space3)
                        ) {
                            Column(
                                verticalArrangement = Arrangement.spacedBy(MedboxSpacing.Space1),
                                modifier = Modifier.weight(1f)
                            ) {
                                Text(
                                    text = item.medName,
                                    style = MaterialTheme.typography.titleMedium,
                                    color = nameColor,
                                    textDecoration = if (isDone) TextDecoration.LineThrough else TextDecoration.None
                                )
                                FlowRow(
                                    horizontalArrangement = Arrangement.spacedBy(MedboxSpacing.Space2),
                                    verticalArrangement = Arrangement.spacedBy(MedboxSpacing.Space1)
                                ) {
                                    Text(
                                        text = buildString {
                                            append(item.doseLabel)
                                            if (item.mealSummary.isNotBlank()) append(" · ").append(item.mealSummary)
                                        },
                                        style = MaterialTheme.typography.bodyMedium,
                                        color = MaterialTheme.colorScheme.onSurfaceVariant
                                    )
                                    if (!item.stockSummary.isNullOrBlank()) {
                                        MedboxStatusBadge(
                                            label = item.stockSummary,
                                            tone = if (item.isLowStock) MedboxStatusTone.Warn else MedboxStatusTone.Muted
                                        )
                                    }
                                }
                            }

                            AnimatedContent(
                                targetState = item.status,
                                transitionSpec = { stateEnter togetherWith stateExit },
                                label = "dose_status"
                            ) { status ->
                                when (status) {
                                    TodayDoseStatus.Taken -> {
                                        val timeStr = item.actedAtMillis?.let { formatHourMinute(it) }
                                        MedboxStatusBadge(
                                            label = if (timeStr != null) "已服 $timeStr" else "已服",
                                            tone = MedboxStatusTone.Ok,
                                            icon = Icons.Rounded.Check
                                        )
                                    }
                                    TodayDoseStatus.Skipped -> {
                                        MedboxStatusBadge(label = "已跳过", tone = MedboxStatusTone.Muted)
                                    }
                                    TodayDoseStatus.Expired -> {
                                        MedboxStatusBadge(label = "已过期", tone = MedboxStatusTone.Danger)
                                    }
                                    TodayDoseStatus.Pending, TodayDoseStatus.Missed -> {
                                        if (isToday) {
                                            MedboxButton(
                                                text = "已服",
                                                onClick = { onConfirmSingle(item) },
                                                variant = MedboxButtonVariant.Tonal,
                                                loading = isBusy,
                                                modifier = Modifier.testTag("today_take_btn_${item.occurrence.id}")
                                            )
                                        } else {
                                            MedboxStatusBadge(
                                                label = if (status == TodayDoseStatus.Missed) "漏服" else "待服",
                                                tone = if (status == TodayDoseStatus.Missed) MedboxStatusTone.Danger else MedboxStatusTone.Warn
                                            )
                                        }
                                    }
                                }
                            }
                        }
                    }
                }
            }
        }
    }
}

private fun String.toSlotKind(): MedboxSlotKind = when (this) {
    "morning" -> MedboxSlotKind.Morning
    "noon" -> MedboxSlotKind.Noon
    "evening" -> MedboxSlotKind.Evening
    "bedtime" -> MedboxSlotKind.Bedtime
    else -> MedboxSlotKind.Custom
}

private fun formatHourMinute(epochMillis: Long): String =
    Instant.ofEpochMilli(epochMillis)
        .atZone(ZoneId.systemDefault())
        .format(DateTimeFormatter.ofPattern("HH:mm"))
