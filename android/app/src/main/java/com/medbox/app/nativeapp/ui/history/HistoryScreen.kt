package com.medbox.app.nativeapp.ui.history

import androidx.compose.animation.AnimatedContent
import androidx.compose.animation.animateColorAsState
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.core.animateIntAsState
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.togetherWith
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.background
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.defaultMinSize
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.rememberScrollState
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.rounded.ArrowBack
import androidx.compose.material.icons.rounded.CalendarMonth
import androidx.compose.material.icons.rounded.Check
import androidx.compose.material.icons.rounded.CheckCircle
import androidx.compose.material.icons.rounded.DeleteSweep
import androidx.compose.material.icons.rounded.FilterList
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.SnackbarHostState
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.role
import androidx.compose.ui.semantics.selected
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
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
import com.medbox.app.nativeapp.ui.theme.MedboxElevation
import com.medbox.app.nativeapp.ui.theme.MedboxMotion
import com.medbox.app.nativeapp.ui.theme.MedboxPillShape
import com.medbox.app.nativeapp.ui.theme.MedboxShapes
import com.medbox.app.nativeapp.ui.theme.MedboxSpacing
import com.medbox.app.nativeapp.ui.theme.MedboxThemeTokens
import com.medbox.app.nativeapp.ui.theme.medboxAnimateItem
import com.medbox.app.nativeapp.ui.theme.medboxPressScale
import com.medbox.app.nativeapp.ui.theme.medboxRiseTransitions
import com.medbox.app.nativeapp.ui.theme.medboxStateTransitions
import com.medbox.app.nativeapp.ui.theme.medboxTween
import kotlinx.coroutines.flow.collectLatest

@Composable
fun HistoryScreen(
    viewModel: HistoryViewModel,
    snackbarHostState: SnackbarHostState,
    onBack: () -> Unit,
    modifier: Modifier = Modifier
) {
    val state by viewModel.uiState.collectAsStateWithLifecycle()
    var editingRow by remember { mutableStateOf<HistoryOccurrenceRowUi?>(null) }
    var showMedFilterSheet by remember { mutableStateOf(false) }
    val (stateEnter, stateExit) = medboxStateTransitions()

    LaunchedEffect(viewModel) {
        viewModel.events.collectLatest { event ->
            when (event) {
                is HistoryEvent.ShowMessage -> {
                    snackbarHostState.showSnackbar(MedboxSnackbarVisuals(message = event.message))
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
            .testTag("history_screen")
    ) {
        item(key = "history_header") {
            Row(
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.SpaceBetween,
                modifier = Modifier.fillMaxWidth()
            ) {
                Row(verticalAlignment = Alignment.CenterVertically, modifier = Modifier.weight(1f)) {
                    MedboxIconButton(
                        icon = Icons.AutoMirrored.Rounded.ArrowBack,
                        contentDescriptionText = "返回",
                        onClick = onBack,
                        modifier = Modifier.testTag("history_back_btn")
                    )
                    Text(
                        text = "用药历史",
                        style = MaterialTheme.typography.headlineLarge,
                        modifier = Modifier.semantics { heading() }
                    )
                }
                if (state.availableMeds.isNotEmpty()) {
                    MedboxIconButton(
                        icon = Icons.Rounded.FilterList,
                        contentDescriptionText = "按药品筛选",
                        onClick = { showMedFilterSheet = true },
                        modifier = Modifier.testTag("history_med_filter_btn")
                    )
                }
            }
        }

        // Range preset selector
        item(key = "history_range") {
            MedboxSegmentedControl(
                options = HistoryRangePreset.entries.map { MedboxSegmentOption(it, it.label) },
                selectedValue = state.rangePreset,
                onSelect = viewModel::selectRange,
                itemTagPrefix = "history_range"
            )
        }

        // Adherence hero card (big number + single compact horizontal multi-segment bar)
        item(key = "history_adherence") {
            AdherenceStatsCard(state = state)
        }

        // Horizontally scrollable >= 48dp day calendar card (safe on narrow & landscape screens)
        item(key = "history_calendar_strip") {
            Surface(
                shape = MedboxShapes.large,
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
                        Text(
                            text = "按日查看：${state.selectedDate}",
                            style = MaterialTheme.typography.titleSmall
                        )
                        Text(
                            text = "横向滑动切换日期",
                            style = MaterialTheme.typography.bodySmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant
                        )
                    }
                    Row(
                        horizontalArrangement = Arrangement.spacedBy(MedboxSpacing.Space2),
                        modifier = Modifier
                            .fillMaxWidth()
                            .horizontalScroll(rememberScrollState())
                            .testTag("history_calendar_row")
                    ) {
                        val minTouch = MedboxThemeTokens.minTouchTarget
                        val okColor = MedboxThemeTokens.extendedColors.ok.fg
                        val warnColor = MedboxThemeTokens.extendedColors.warn.fg
                        val dangerColor = MedboxThemeTokens.extendedColors.danger.fg

                        state.calendarDays.forEach { day ->
                            val bg by animateColorAsState(
                                targetValue = if (day.isSelected) {
                                    MaterialTheme.colorScheme.primary
                                } else {
                                    MaterialTheme.colorScheme.surfaceContainerLow
                                },
                                animationSpec = medboxTween(),
                                label = "history_day_bg"
                            )
                            val fg by animateColorAsState(
                                targetValue = if (day.isSelected) {
                                    MaterialTheme.colorScheme.onPrimary
                                } else {
                                    MaterialTheme.colorScheme.onSurface
                                },
                                animationSpec = medboxTween(),
                                label = "history_day_fg"
                            )
                            Surface(
                                onClick = { viewModel.selectDate(day.localDate) },
                                shape = MedboxShapes.medium,
                                color = bg,
                                contentColor = fg,
                                border = BorderStroke(
                                    MedboxElevation.BorderWidth,
                                    if (day.isSelected) MaterialTheme.colorScheme.primary else MaterialTheme.colorScheme.outlineVariant
                                ),
                                modifier = Modifier
                                    .defaultMinSize(minWidth = minTouch, minHeight = minTouch)
                                    .testTag("history_day_${day.localDate}")
                                    .semantics {
                                        role = Role.Tab
                                        selected = day.isSelected
                                        contentDescription = "${day.localDate} 星期${day.weekdayLabel}，已服 ${day.takenCount} 共 ${day.totalCount}"
                                    }
                            ) {
                                Column(
                                    horizontalAlignment = Alignment.CenterHorizontally,
                                    verticalArrangement = Arrangement.spacedBy(2.dp),
                                    modifier = Modifier.padding(horizontal = 10.dp, vertical = 8.dp)
                                ) {
                                    Text(text = "周${day.weekdayLabel}", style = MaterialTheme.typography.labelSmall, maxLines = 1)
                                    Text(text = day.monthDayLabel, style = MaterialTheme.typography.labelLarge, maxLines = 1)
                                    val dotColor = when {
                                        day.totalCount == 0 -> ColorTransparent
                                        day.missedCount > 0 -> dangerColor
                                        day.takenCount == day.totalCount -> okColor
                                        else -> warnColor
                                    }
                                    Box(
                                        modifier = Modifier
                                            .size(6.dp)
                                            .clip(MedboxPillShape)
                                            .background(if (day.isSelected && day.totalCount > 0) MaterialTheme.colorScheme.onPrimary else dotColor)
                                    )
                                }
                            }
                        }
                    }
                }
            }
        }

        // Status filter chips
        item(key = "history_status_filters") {
            Row(
                horizontalArrangement = Arrangement.spacedBy(MedboxSpacing.Space2),
                modifier = Modifier
                    .fillMaxWidth()
                    .horizontalScroll(rememberScrollState())
            ) {
                HistoryStatusFilter.entries.forEach { f ->
                    MedboxSlotChip(
                        label = f.label,
                        slotKind = MedboxSlotKind.Custom,
                        selected = state.statusFilter == f,
                        onClick = { viewModel.selectStatusFilter(f) },
                        modifier = Modifier.testTag("history_status_${f.name}")
                    )
                }
            }
        }

        // Selected day's intake occurrences
        if (!state.loading && state.selectedDayItems.isEmpty() && state.selectedDaySortOps.isEmpty()) {
            item(key = "history_empty_day") {
                MedboxEmptyState(
                    title = "${state.selectedDate} 暂无符合条件的记录",
                    description = "换个日期，或重置筛选。",
                    icon = Icons.Rounded.CalendarMonth,
                    modifier = medboxAnimateItem()
                        .testTag("history_empty_state")
                )
            }
        } else {
            items(state.selectedDayItems, key = { it.occurrence.id }) { row ->
                val interactionSource = remember { MutableInteractionSource() }
                Surface(
                    onClick = { if (row.editable) editingRow = row },
                    shape = MedboxShapes.large,
                    color = MaterialTheme.colorScheme.surface,
                    border = BorderStroke(MedboxElevation.BorderWidth, MaterialTheme.colorScheme.outlineVariant),
                    interactionSource = interactionSource,
                    modifier = medboxAnimateItem()
                        .fillMaxWidth()
                        .medboxPressScale(interactionSource, pressedScale = 0.98f)
                        .testTag("history_item_${row.occurrence.id}")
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
                            Text(text = row.medName, style = MaterialTheme.typography.titleMedium)
                            Text(
                                text = "${row.slotLabel} ${row.occurrence.timeLocal} · ${row.doseLabel}",
                                style = MaterialTheme.typography.bodySmall,
                                color = MaterialTheme.colorScheme.onSurfaceVariant
                            )
                        }
                        AnimatedContent(
                            targetState = row.status,
                            transitionSpec = { stateEnter togetherWith stateExit },
                            label = "history_item_status"
                        ) { status ->
                            when (status) {
                                HistoryItemStatus.Taken -> MedboxStatusBadge("已服", MedboxStatusTone.Ok, icon = Icons.Rounded.Check)
                                HistoryItemStatus.Skipped -> MedboxStatusBadge("跳过", MedboxStatusTone.Muted)
                                HistoryItemStatus.Missed -> MedboxStatusBadge("漏服", MedboxStatusTone.Danger)
                                HistoryItemStatus.Pending -> MedboxStatusBadge("待服", MedboxStatusTone.Warn)
                            }
                        }
                    }
                }
            }

            if (state.selectedDaySortOps.isNotEmpty()) {
                item(key = "history_sort_section_title") {
                    Text(
                        text = "当日分药记录",
                        style = MaterialTheme.typography.titleMedium,
                        modifier = medboxAnimateItem()
                            .semantics { heading() }
                    )
                }
                items(state.selectedDaySortOps, key = { it.operationId }) { sortOp ->
                    Surface(
                        shape = MedboxShapes.medium,
                        color = MaterialTheme.colorScheme.surfaceContainerLow,
                        border = BorderStroke(MedboxElevation.BorderWidth, MaterialTheme.colorScheme.outlineVariant),
                        modifier = medboxAnimateItem()
                            .fillMaxWidth()
                    ) {
                        Row(
                            verticalAlignment = Alignment.CenterVertically,
                            horizontalArrangement = Arrangement.SpaceBetween,
                            modifier = Modifier
                                .fillMaxWidth()
                                .padding(MedboxSpacing.Space3)
                        ) {
                            Column(modifier = Modifier.weight(1f)) {
                                Text(text = sortOp.medName, style = MaterialTheme.typography.titleSmall)
                                Text(
                                    text = sortOp.note,
                                    style = MaterialTheme.typography.bodySmall,
                                    color = MaterialTheme.colorScheme.onSurfaceVariant
                                )
                            }
                            MedboxStatusBadge(label = sortOp.deltaText, tone = MedboxStatusTone.Info)
                        }
                    }
                }
            }
        }
    }

    val targetRow = editingRow
    if (targetRow != null) {
        MedboxBottomSheet(
            title = "修正记录 · ${targetRow.medName}",
            onDismissRequest = { editingRow = null }
        ) {
            Column(verticalArrangement = Arrangement.spacedBy(MedboxSpacing.Space3)) {
                Text(
                    text = "${targetRow.occurrence.localDate} ${targetRow.slotLabel} ${targetRow.occurrence.timeLocal}（${targetRow.doseLabel}）",
                    style = MaterialTheme.typography.bodyMedium,
                    color = MaterialTheme.colorScheme.onSurfaceVariant
                )
                MedboxButton(
                    text = "补记为已服用",
                    onClick = {
                        viewModel.correctOccurrence(targetRow, "taken")
                        editingRow = null
                    },
                    leadingIcon = Icons.Rounded.CheckCircle,
                    modifier = Modifier
                        .fillMaxWidth()
                        .testTag("history_correct_taken_btn")
                )
                MedboxButton(
                    text = "标记为跳过",
                    onClick = {
                        viewModel.correctOccurrence(targetRow, "skipped")
                        editingRow = null
                    },
                    variant = MedboxButtonVariant.Tonal,
                    modifier = Modifier
                        .fillMaxWidth()
                        .testTag("history_correct_skip_btn")
                )
                if (targetRow.status == HistoryItemStatus.Taken || targetRow.status == HistoryItemStatus.Skipped) {
                    MedboxButton(
                        text = "清除此条状态",
                        onClick = {
                            viewModel.correctOccurrence(targetRow, "clear")
                            editingRow = null
                        },
                        variant = MedboxButtonVariant.Outlined,
                        leadingIcon = Icons.Rounded.DeleteSweep,
                        modifier = Modifier
                            .fillMaxWidth()
                            .testTag("history_correct_clear_btn")
                    )
                }
            }
        }
    }

    if (showMedFilterSheet) {
        val options = listOf(MedboxSelectOption<String?>(null, "全部药品")) +
            state.availableMeds.map { (id, name) -> MedboxSelectOption<String?>(id, name) }
        MedboxSelectSheet(
            title = "按药品筛选历史",
            options = options,
            selectedValue = state.filterMedId,
            onSelect = viewModel::selectMedFilter,
            onDismiss = { showMedFilterSheet = false }
        )
    }
}

@Composable
private fun AdherenceStatsCard(state: HistoryUiState) {
    val extended = MedboxThemeTokens.extendedColors
    val tier = when {
        state.rangeTotal == 0 -> "暂无数据"
        state.adherencePercent >= 85 -> "优秀"
        state.adherencePercent >= 65 -> "良好"
        else -> "需关注"
    }
    val barSpec = medboxTween<Float>(MedboxMotion.MediumMillis, MedboxMotion.MediumEasing)
    val percent by animateIntAsState(
        targetValue = state.adherencePercent,
        animationSpec = medboxTween<Int>(MedboxMotion.MediumMillis, MedboxMotion.MediumEasing),
        label = "adherence_percent"
    )
    val (riseEnter, riseExit) = medboxRiseTransitions()
    Surface(
        shape = MedboxShapes.extraLarge,
        color = MaterialTheme.colorScheme.surface,
        border = BorderStroke(MedboxElevation.BorderWidth, MaterialTheme.colorScheme.outlineVariant),
        modifier = Modifier
            .fillMaxWidth()
            .testTag("history_adherence_card")
    ) {
        Column(
            verticalArrangement = Arrangement.spacedBy(MedboxSpacing.Space3),
            modifier = Modifier.padding(MedboxSpacing.Space5)
        ) {
            Row(
                verticalAlignment = Alignment.Bottom,
                horizontalArrangement = Arrangement.spacedBy(MedboxSpacing.Space2)
            ) {
                Text(
                    text = "$percent%",
                    style = MaterialTheme.typography.displaySmall,
                    color = MaterialTheme.colorScheme.primary
                )
                AnimatedContent(
                    targetState = tier,
                    transitionSpec = { riseEnter togetherWith riseExit },
                    label = "adherence_tier"
                ) { tierText ->
                    Text(
                        text = tierText,
                        style = MaterialTheme.typography.titleMedium,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                        modifier = Modifier.padding(bottom = 4.dp)
                    )
                }
            }
            // Compact horizontal multi-segment color bar (taken / missed / skipped)
            val total = state.rangeTotal.coerceAtLeast(1)
            val takenTarget = state.rangeTaken.toFloat() / total
            val skippedTarget = state.rangeSkipped.toFloat() / total
            val missedTarget = state.rangeMissed.toFloat() / total
            val takenFrac by animateFloatAsState(takenTarget, barSpec, label = "adherence_taken")
            val missedFrac by animateFloatAsState(missedTarget, barSpec, label = "adherence_missed")
            val skippedFrac by animateFloatAsState(skippedTarget, barSpec, label = "adherence_skipped")
            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .height(10.dp)
                    .clip(MedboxPillShape)
                    .background(MaterialTheme.colorScheme.surfaceContainerHigh)
            ) {
                if (takenTarget > 0f) {
                    Box(modifier = Modifier.weight(takenFrac.coerceAtLeast(0.0001f)).fillMaxSize().background(extended.ok.fg))
                }
                if (missedTarget > 0f) {
                    Box(modifier = Modifier.weight(missedFrac.coerceAtLeast(0.0001f)).fillMaxSize().background(extended.danger.fg))
                }
                if (skippedTarget > 0f) {
                    Box(modifier = Modifier.weight(skippedFrac.coerceAtLeast(0.0001f)).fillMaxSize().background(extended.muted.fg))
                }
            }
            Text(
                text = "已服 ${state.rangeTaken} · 漏服 ${state.rangeMissed} · 跳过 ${state.rangeSkipped}（共 ${state.rangeTotal} 次）",
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant
            )
        }
    }
}

private val ColorTransparent = androidx.compose.ui.graphics.Color.Transparent
