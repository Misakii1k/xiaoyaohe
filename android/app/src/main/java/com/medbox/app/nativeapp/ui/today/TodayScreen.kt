package com.medbox.app.nativeapp.ui.today

import androidx.compose.animation.AnimatedContent
import androidx.compose.animation.SizeTransform
import androidx.compose.animation.animateColorAsState
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.togetherWith
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.Add
import androidx.compose.material.icons.rounded.AutoAwesome
import androidx.compose.material.icons.rounded.Bedtime
import androidx.compose.material.icons.rounded.Check
import androidx.compose.material.icons.rounded.ChevronLeft
import androidx.compose.material.icons.rounded.ChevronRight
import androidx.compose.material.icons.rounded.LightMode
import androidx.compose.material.icons.rounded.Medication
import androidx.compose.material.icons.rounded.Schedule
import androidx.compose.material.icons.rounded.WbSunny
import androidx.compose.material.icons.rounded.WbTwilight
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.SnackbarHostState
import androidx.compose.material3.SnackbarResult
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.alpha
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.animation.core.Animatable
import androidx.compose.foundation.Canvas
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.drawscope.Stroke
import com.medbox.app.nativeapp.ui.theme.MedboxAccents
import com.medbox.app.nativeapp.ui.theme.medboxSpatialSlow
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.animation.core.animateDpAsState
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.selected
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.ui.unit.dp
import com.medbox.app.R
import com.medbox.app.nativeapp.ui.components.MedboxBottomSheet
import com.medbox.app.nativeapp.ui.components.MedboxButton
import com.medbox.app.nativeapp.ui.components.MedboxButtonVariant
import com.medbox.app.nativeapp.ui.components.MedboxSnackbarVisuals
import com.medbox.app.nativeapp.ui.components.MedboxStatusBadge
import com.medbox.app.nativeapp.ui.components.MedboxStatusTone
import com.medbox.app.nativeapp.ui.components.MedboxTopbarPill
import com.medbox.app.nativeapp.ui.theme.MedboxPillShape
import com.medbox.app.nativeapp.ui.theme.MedboxShapes
import com.medbox.app.nativeapp.ui.theme.MedboxSpacing
import com.medbox.app.nativeapp.ui.theme.MedboxThemeTokens
import com.medbox.app.nativeapp.ui.theme.medboxAnimateItem
import com.medbox.app.nativeapp.ui.theme.medboxEffects
import com.medbox.app.nativeapp.ui.theme.medboxRiseTransitions
import com.medbox.app.nativeapp.ui.theme.medboxSpatial
import com.medbox.app.nativeapp.ui.theme.medboxStateTransitions
import java.time.LocalDate
import java.time.LocalTime
import kotlinx.coroutines.flow.collectLatest

private sealed interface TodayRow {
    val key: String

    data class SlotHeader(val group: TodaySlotGroupUi) : TodayRow {
        override val key: String = "slot_${group.slot}"
    }

    data class Dose(val item: TodayDoseItemUi, val index: Int, val count: Int) : TodayRow {
        override val key: String = "dose_${item.occurrence.id}"
    }
}

/**
 * Today page. The layout follows the web version (greeting, bare week strip, progress card, slot
 * groups with medicine cards); motion follows the current expressive springs.
 */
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

    LaunchedEffect(viewModel) {
        viewModel.events.collectLatest { event ->
            when (event) {
                is TodayEvent.ShowUndoSnackbar -> {
                    val result = snackbarHostState.showSnackbar(
                        MedboxSnackbarVisuals(message = event.message, actionLabel = "撤销")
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

    TodayContent(
        state = state,
        onSelectDate = viewModel::selectDate,
        onShiftWeek = viewModel::shiftWeek,
        onJumpToToday = viewModel::jumpToToday,
        onSelectSlotFilter = viewModel::selectSlotFilter,
        onConfirmSingle = viewModel::confirmSingle,
        onSkipSingle = viewModel::skipSingle,
        onConfirmSlotGroup = viewModel::confirmSlotGroup,
        onOpenAssistant = onOpenAssistant,
        onAddMedication = onAddMedication,
        onOpenCalendar = onOpenHistory,
        modifier = modifier
    )
}

@Composable
private fun TodayContent(
    state: TodayUiState,
    onSelectDate: (String) -> Unit,
    onShiftWeek: (Long) -> Unit,
    onJumpToToday: () -> Unit,
    onSelectSlotFilter: (String?) -> Unit,
    onConfirmSingle: (TodayDoseItemUi) -> Unit,
    onSkipSingle: (TodayDoseItemUi) -> Unit,
    onConfirmSlotGroup: (TodaySlotGroupUi) -> Unit,
    onOpenAssistant: () -> Unit,
    onAddMedication: () -> Unit,
    onOpenCalendar: () -> Unit,
    modifier: Modifier = Modifier
) {
    val listState = rememberLazyListState()
    var activeItem by remember { mutableStateOf<TodayDoseItemUi?>(null) }

    val rows = remember(state.slotGroups) {
        state.slotGroups.flatMap { group ->
            listOf<TodayRow>(TodayRow.SlotHeader(group)) + group.items.mapIndexed { i, dose ->
                TodayRow.Dose(dose, i, group.items.size)
            }
        }
    }

    if (state.loading) {
        Box(modifier = modifier.fillMaxSize(), contentAlignment = Alignment.Center) {
            CircularProgressIndicator()
        }
    } else {
        LazyColumn(
            state = listState,
            modifier = modifier.fillMaxSize().testTag("today_screen"),
            contentPadding = PaddingValues(
                start = MedboxSpacing.Space4,
                end = MedboxSpacing.Space4,
                top = MedboxSpacing.Space2,
                bottom = 96.dp
            ),
            verticalArrangement = Arrangement.spacedBy(4.dp)
        ) {
            item(key = "header") {
                TodayHeader(
                    state = state,
                    onJumpToToday = onJumpToToday,
                    onShiftWeek = onShiftWeek,
                    onOpenAssistant = onOpenAssistant
                )
            }
            item(key = "week") {
                TodayWeekStrip(
                    state = state,
                    onSelectDate = onSelectDate
                )
            }
            if (state.totalCount > 0) {
                item(key = "progress") {
                    TodayProgressCard(onOpenCalendar, state, Modifier.testTag("today_progress_card"))
                }
            }
            if (state.availableSlots.size > 1) {
                item(key = "filters") {
                    TodayFilterRow(state = state, onSelectSlotFilter = onSelectSlotFilter)
                }
            }
            if (state.totalCount == 0) {
                item(key = "empty") {
                    TodayEmptyCard(
                        hasAnyMedication = state.hasAnyMedication,
                        isToday = state.isSelectedToday,
                        onAddMedication = onAddMedication,
                        onOpenCalendar = onOpenCalendar
                    )
                }
            } else {
                items(items = rows, key = { it.key }) { row ->
                    when (row) {
                        is TodayRow.SlotHeader -> TodaySlotHeader(
                            group = row.group,
                            isToday = state.isSelectedToday,
                            onConfirmSlotGroup = onConfirmSlotGroup,
                            modifier = medboxAnimateItem()
                                .testTag("today_slot_group_${row.group.slot}")
                        )

                        is TodayRow.Dose -> TodayDoseCard(
                            item = row.item,
                            index = row.index,
                            count = row.count,
                            isToday = state.isSelectedToday,
                            busy = row.item.occurrence.id in state.busyOccurrenceIds,
                            onOpen = { activeItem = row.item },
                            onConfirm = { onConfirmSingle(row.item) },
                            modifier = medboxAnimateItem()
                                .testTag("today_dose_item_${row.item.occurrence.id}")
                        )
                    }
                }
            }
        }
    }

    activeItem?.let { item ->
        val actionable = state.isSelectedToday &&
            (item.status == TodayDoseStatus.Pending || item.status == TodayDoseStatus.Missed)
        val busy = item.occurrence.id in state.busyOccurrenceIds
        MedboxBottomSheet(
            title = item.medName,
            onDismissRequest = { activeItem = null }
        ) {
            Text(
                text = doseMeta(item),
                style = MaterialTheme.typography.bodyMedium,
                color = MaterialTheme.colorScheme.onSurfaceVariant
            )
            item.stockSummary?.let { stock ->
                Spacer(modifier = Modifier.height(MedboxSpacing.Space2))
                Text(
                    text = "当前库存 $stock",
                    style = MaterialTheme.typography.bodyMedium,
                    color = MaterialTheme.colorScheme.onSurfaceVariant
                )
            }
            Spacer(modifier = Modifier.height(MedboxSpacing.Space4))
            MedboxButton(
                text = if (item.status == TodayDoseStatus.Taken) "已服用" else "确认服用",
                onClick = {
                    onConfirmSingle(item)
                    activeItem = null
                },
                modifier = Modifier.fillMaxWidth().testTag("today_sheet_confirm_btn"),
                enabled = actionable,
                loading = busy
            )
            Spacer(modifier = Modifier.height(MedboxSpacing.Space2))
            MedboxButton(
                text = if (item.status == TodayDoseStatus.Skipped) "已跳过" else "跳过本次",
                onClick = {
                    onSkipSingle(item)
                    activeItem = null
                },
                modifier = Modifier.fillMaxWidth().testTag("today_sheet_skip_btn"),
                variant = MedboxButtonVariant.Outlined,
                enabled = actionable
            )
            Spacer(modifier = Modifier.height(MedboxSpacing.Space3))
        }
    }
}

// ─── Header ────────────────────────────────────────────────────────────────────

@Composable
private fun TodayHeader(
    state: TodayUiState,
    onJumpToToday: () -> Unit,
    onShiftWeek: (Long) -> Unit,
    onOpenAssistant: () -> Unit
) {
    val greeting = remember { greetingFor(LocalTime.now().hour) }
    Row(
        verticalAlignment = Alignment.CenterVertically,
        modifier = Modifier.fillMaxWidth()
    ) {
        Column(modifier = Modifier.weight(1f)) {
            Text(
                text = if (state.isSelectedToday) greeting else formatFullDate(state.selectedDate),
                style = MaterialTheme.typography.titleLarge,
                fontWeight = FontWeight.Bold,
                color = MaterialTheme.colorScheme.onBackground,
                modifier = Modifier.testTag("today_heading").semantics { heading() }
            )
            Spacer(modifier = Modifier.height(MedboxSpacing.Space1))
            if (state.isSelectedToday) {
                Text(
                    text = formatFullDate(state.todayDate),
                    style = MaterialTheme.typography.bodyMedium,
                    color = MaterialTheme.colorScheme.onSurfaceVariant
                )
            } else {
                Row(verticalAlignment = Alignment.CenterVertically) {
                    Text(
                        text = formatMonthRange(state.weekDays),
                        style = MaterialTheme.typography.bodyMedium,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                        modifier = Modifier.weight(1f, fill = false)
                    )
                    Spacer(modifier = Modifier.width(MedboxSpacing.Space2))
                    Surface(
                        onClick = onJumpToToday,
                        shape = MedboxPillShape,
                        color = MaterialTheme.colorScheme.primaryContainer,
                        contentColor = MaterialTheme.colorScheme.onPrimaryContainer
                    ) {
                        Text(
                            text = "今天",
                            style = MaterialTheme.typography.labelMedium,
                            modifier = Modifier.padding(horizontal = 10.dp, vertical = 5.dp)
                        )
                    }
                }
            }
        }
        WeekNavButton(
            icon = Icons.Rounded.ChevronLeft,
            description = "上一周",
            onClick = { onShiftWeek(-1L) }
        )
        Spacer(modifier = Modifier.width(MedboxSpacing.Space1))
        WeekNavButton(
            icon = Icons.Rounded.ChevronRight,
            description = "下一周",
            onClick = { onShiftWeek(1L) }
        )

        MedboxTopbarPill(
            label = "AI 助手",
            onClick = onOpenAssistant,
            modifier = Modifier.testTag("topbar_ai_pill"),
            icon = Icons.Rounded.AutoAwesome,
            contentDescriptionText = "打开 AI 助手"
        )
    }
}

// ─── Week strip ────────────────────────────────────────────────────────────────

@Composable
private fun TodayWeekStrip(
    state: TodayUiState,
    onSelectDate: (String) -> Unit
) {
    Column(modifier = Modifier.fillMaxWidth().testTag("today_week_rail")) {
        Row(
            horizontalArrangement = Arrangement.spacedBy(3.dp),
            modifier = Modifier.fillMaxWidth()
        ) {
            state.weekDays.forEach { day ->
                TodayDayChip(
                    day = day,
                    onClick = { onSelectDate(day.localDate) },
                    modifier = Modifier.weight(1f)
                )
            }
        }
    }
}

@Composable
private fun WeekNavButton(
    icon: ImageVector,
    description: String,
    onClick: () -> Unit
) {
    Box(
        contentAlignment = Alignment.Center,
        modifier = Modifier
            .size(MedboxThemeTokens.minTouchTarget)
            .clip(CircleShape)
            .clickable(onClick = onClick)
    ) {
        Surface(
            shape = CircleShape,
            color = MaterialTheme.colorScheme.surface,
            modifier = Modifier.size(34.dp)
        ) {
            Box(contentAlignment = Alignment.Center) {
                Icon(
                    imageVector = icon,
                    contentDescription = description,
                    tint = MaterialTheme.colorScheme.onSurface,
                    modifier = Modifier.size(18.dp)
                )
            }
        }
    }
}

@Composable
private fun TodayDayChip(
    day: TodayDayPillUi,
    onClick: () -> Unit,
    modifier: Modifier = Modifier
) {
    val container by animateColorAsState(
        targetValue = if (day.isSelected) MaterialTheme.colorScheme.primary else MaterialTheme.colorScheme.surface,
        animationSpec = medboxEffects(),
        label = "dayContainer"
    )
    val content by animateColorAsState(
        targetValue = if (day.isSelected) MaterialTheme.colorScheme.onPrimary else MaterialTheme.colorScheme.onSurface,
        animationSpec = medboxEffects(),
        label = "dayContent"
    )
    val corner by animateDpAsState(
        if (day.isSelected) 24.dp else 9.dp, medboxSpatial(), label = "dateCorner"
    )
    Surface(
        onClick = onClick,
        shape = RoundedCornerShape(corner),
        color = container,
        contentColor = content,
        modifier = modifier.heightIn(min = 58.dp).semantics { selected = day.isSelected }
    ) {
        Column(
            horizontalAlignment = Alignment.CenterHorizontally,
            verticalArrangement = Arrangement.Center,
            modifier = Modifier.fillMaxWidth().padding(vertical = 6.dp)
        ) {
            Text(
                text = day.weekdayLabel,
                style = MaterialTheme.typography.labelSmall,
                color = content.copy(alpha = 0.72f)
            )
            Text(
                text = day.dayOfMonth,
                style = MaterialTheme.typography.titleMedium,
                fontWeight = FontWeight.SemiBold
            )
            Spacer(modifier = Modifier.height(4.dp))
            Box(
                modifier = Modifier
                    .size(4.dp)
                    .clip(CircleShape)
                    .background(
                        if (day.isToday && !day.isSelected) MaterialTheme.colorScheme.primary else Color.Transparent
                    )
            )
        }
    }
}

// ─── Progress card ─────────────────────────────────────────────────────────────

@Composable
private fun TodayProgressCard(
    onOpenHistory: () -> Unit,
    state: TodayUiState,
    modifier: Modifier = Modifier
) {
    val total = state.totalCount
    val percent = (state.progressFraction * 100).toInt()
    val (riseEnter, riseExit) = medboxRiseTransitions()
    val ink = Color.White
    val mint = Color(0xFFB9F6D1)

    Surface(
        shape = RoundedCornerShape(24.dp),
        color = Color(0xFF124C40),
        contentColor = ink,
        modifier = modifier.fillMaxWidth().padding(vertical = 5.dp)
    ) {
        Row(
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(12.dp),
            modifier = Modifier.fillMaxWidth().padding(horizontal = 14.dp, vertical = 10.dp)
        ) {
            val ringSize = with(LocalDensity.current) {
                maxOf(60.dp, MaterialTheme.typography.titleSmall.fontSize.toDp() * 4f)
            }
            Box(contentAlignment = Alignment.Center, modifier = Modifier.size(ringSize)) {
                val track = Color(0xFF387065)
                val allTaken = state.isSelectedToday && state.allTaken
                val pulse = remember(state.selectedDate) { Animatable(1f) }
                var previous by remember(state.selectedDate) { mutableStateOf(state.takenCount) }
                val motion = medboxSpatialSlow<Float>()
                val reduced = MedboxThemeTokens.reducedMotion
                LaunchedEffect(state.selectedDate, state.takenCount, reduced) {
                    val increased = state.isSelectedToday && state.takenCount > previous
                    previous = state.takenCount
                    if (increased && !reduced) {
                        pulse.snapTo(0f)
                        pulse.animateTo(1f, motion)
                    } else pulse.snapTo(1f)
                }
                com.medbox.app.nativeapp.ui.components.MedboxWavyCircularProgress(
                    progress = state.progressFraction,
                    colors = listOf(mint, Color(0xFF62E6BE)),
                    trackColor = track,
                    strokeWidth = 5.dp,
                    modifier = Modifier.size(ringSize)
                )
                Canvas(Modifier.size(ringSize)) {
                    val width = 7.dp.toPx()
                    val radius = (size.minDimension - width) / 2f
                    val p = pulse.value.coerceIn(0f, 1f)
                    if (p < 1f) {
                        val spread = if (allTaken) 14.dp else 8.dp
                        drawCircle(
                            MedboxAccents.jade, radius + p * spread.toPx(),
                            alpha = 1f - p, style = Stroke(3.dp.toPx())
                        )
                    }
                }
                Text(
                    text = "$percent%",
                    style = MaterialTheme.typography.titleSmall,
                    fontWeight = FontWeight.SemiBold,
                    color = ink
                )
            }
            Column(modifier = Modifier.weight(1f)) {
                FlowRow(itemVerticalAlignment = Alignment.CenterVertically) {
                    Text("已服  ", style = MaterialTheme.typography.labelLarge)
                    AnimatedContent(
                        targetState = state.takenCount,
                        transitionSpec = { riseEnter togetherWith riseExit },
                        contentAlignment = Alignment.BottomStart,
                        label = "takenCount"
                    ) { value ->
                        Text(
                            text = value.toString(),
                            style = MaterialTheme.typography.headlineSmall,
                            fontWeight = FontWeight.Bold,
                            color = ink
                        )
                    }
                    Text(
                        text = " / $total 次",
                        style = MaterialTheme.typography.titleMedium,
                        color = mint,
                        modifier = Modifier.padding(start = 2.dp)
                    )
                }
                Spacer(modifier = Modifier.height(MedboxSpacing.Space1))
                Text(
                    text = progressSummary(state),
                    style = MaterialTheme.typography.bodySmall,
                    color = ink
                )
            }
            Surface(
                onClick = onOpenHistory,
                shape = MedboxPillShape,
                color = mint,
                contentColor = Color(0xFF103D33),
                modifier = Modifier.testTag("today_history")
            ) {
                Row(verticalAlignment = Alignment.CenterVertically, modifier = Modifier.padding(12.dp)) {
                    Icon(Icons.Rounded.Schedule, contentDescription = null, modifier = Modifier.size(18.dp))
                    Spacer(Modifier.width(4.dp))
                    Text("记录", style = MaterialTheme.typography.labelLarge)
                }
            }
        }
    }
}

// ─── Slot filter ───────────────────────────────────────────────────────────────

@Composable
private fun TodayFilterRow(
    state: TodayUiState,
    onSelectSlotFilter: (String?) -> Unit
) {
    Row(
        horizontalArrangement = Arrangement.spacedBy(4.dp),
        modifier = Modifier.fillMaxWidth().horizontalScroll(rememberScrollState())
    ) {
        TodayFilterPill(
            label = "全部",
            count = state.totalCount,
            selected = state.selectedSlotFilter == null,
            onClick = { onSelectSlotFilter(null) },
            modifier = Modifier.testTag("today_filter_all")
        )
        state.availableSlots.forEach { (slot, label) ->
            TodayFilterPill(
                label = label,
                count = state.slotCounts[slot] ?: 0,
                selected = state.selectedSlotFilter == slot,
                onClick = { onSelectSlotFilter(slot) },
                modifier = Modifier.testTag("today_filter_$slot")
            )
        }
    }
}

@Composable
private fun TodayFilterPill(
    label: String,
    count: Int,
    selected: Boolean,
    onClick: () -> Unit,
    modifier: Modifier = Modifier
) {
    val container by animateColorAsState(
        targetValue = if (selected) MaterialTheme.colorScheme.primary else MaterialTheme.colorScheme.surface,
        animationSpec = medboxEffects(),
        label = "filterContainer"
    )
    val content by animateColorAsState(
        targetValue = if (selected) MaterialTheme.colorScheme.onPrimary else MaterialTheme.colorScheme.onSurface,
        animationSpec = medboxEffects(),
        label = "filterContent"
    )
    Surface(
        onClick = onClick,
        shape = MedboxPillShape,
        color = container,
        contentColor = content,
        modifier = modifier.heightIn(min = 38.dp)
    ) {
        Row(
            verticalAlignment = Alignment.CenterVertically,
            modifier = Modifier.padding(horizontal = 10.dp, vertical = 8.dp)
        ) {
            Text(text = label, style = MaterialTheme.typography.labelLarge, maxLines = 1)
            Spacer(modifier = Modifier.width(6.dp))
            Text(
                text = count.toString(),
                style = MaterialTheme.typography.labelLarge,
                color = content.copy(alpha = 0.7f),
                maxLines = 1
            )
        }
    }
}

// ─── Slot group ────────────────────────────────────────────────────────────────

@Composable
private fun TodaySlotHeader(
    group: TodaySlotGroupUi,
    isToday: Boolean,
    onConfirmSlotGroup: (TodaySlotGroupUi) -> Unit,
    modifier: Modifier = Modifier
) {
    val action = when {
        isToday && group.pendingCount > 0 -> "batch"
        group.items.isNotEmpty() && group.items.all { it.status == TodayDoseStatus.Taken } -> "taken"
        group.allCompleted && group.items.any { it.status == TodayDoseStatus.Expired } -> "expired"
        group.allCompleted -> "handled"
        !isToday && group.pendingCount > 0 -> "pending"
        else -> "none"
    }
    val (stateEnter, stateExit) = medboxStateTransitions()
    val spatial = medboxSpatial<androidx.compose.ui.unit.IntSize>()
    val sizeTransform = SizeTransform(clip = false) { _, _ -> spatial }

    Row(
        verticalAlignment = Alignment.CenterVertically,
        modifier = modifier.fillMaxWidth().padding(top = MedboxSpacing.Space1)
    ) {
        FlowRow(
            modifier = Modifier.weight(1f),
            itemVerticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(6.dp)
        ) {
            Surface(
                shape = RoundedCornerShape(8.dp),
                color = MaterialTheme.colorScheme.surface,
                modifier = Modifier.size(30.dp)
            ) {
                Box(contentAlignment = Alignment.Center) {
                    Icon(
                        imageVector = slotIcon(group.slot),
                        contentDescription = null,
                        tint = MaterialTheme.colorScheme.primary,
                        modifier = Modifier.size(18.dp)
                    )
                }
            }
            Text(
                text = "${group.timeLabel} ${group.label}",
                style = MaterialTheme.typography.titleSmall,
                fontWeight = FontWeight.Bold,
                color = MaterialTheme.colorScheme.onSurface,
            )
            if (group.isNextFocus && group.pendingCount > 0) {
                val missed = group.items.count { it.status == TodayDoseStatus.Missed }
                MedboxStatusBadge(label = if (missed > 0) "漏服 $missed 次" else "下一顿", tone = MedboxStatusTone.Warn)
            }
        }
        AnimatedContent(
            targetState = action,
            transitionSpec = { (stateEnter togetherWith stateExit).using(sizeTransform) },
            label = "slotAction"
        ) { value ->
            when (value) {
                "batch" -> Surface(
                    onClick = { onConfirmSlotGroup(group) },
                    shape = MedboxPillShape,
                    color = if (group.isNextFocus) MaterialTheme.colorScheme.primary else MaterialTheme.colorScheme.primaryContainer,
                    contentColor = if (group.isNextFocus) MaterialTheme.colorScheme.onPrimary else MaterialTheme.colorScheme.onPrimaryContainer,
                    modifier = Modifier.testTag("today_batch_take_${group.slot}")
                ) {
                    Row(
                        verticalAlignment = Alignment.CenterVertically,
                        modifier = Modifier.padding(horizontal = 12.dp, vertical = 7.dp)
                    ) {
                        Icon(
                            imageVector = Icons.Rounded.Check,
                            contentDescription = null,
                            modifier = Modifier.size(16.dp)
                        )
                        Spacer(modifier = Modifier.width(4.dp))
                        Text(
                            text = "确认已服 (${group.pendingCount})",
                            style = MaterialTheme.typography.labelLarge,
                        )
                    }
                }

                "taken" -> MedboxStatusBadge(
                    label = "全部已服",
                    tone = MedboxStatusTone.Ok,
                    icon = Icons.Rounded.Check
                )

                "expired" -> MedboxStatusBadge(label = "有药过期", tone = MedboxStatusTone.Warn)
                "handled" -> MedboxStatusBadge(
                    label = "跳过 ${group.items.count { it.status == TodayDoseStatus.Skipped }} 次",
                    tone = MedboxStatusTone.Muted
                )
                "pending" -> MedboxStatusBadge(label = "待服用", tone = MedboxStatusTone.Warn)
                else -> Spacer(modifier = Modifier.width(0.dp))
            }
        }
    }
}

@Composable
private fun TodayDoseCard(
    index: Int,
    count: Int,
    item: TodayDoseItemUi,
    isToday: Boolean,
    busy: Boolean,
    onOpen: () -> Unit,
    onConfirm: () -> Unit,
    modifier: Modifier = Modifier
) {
    val taken = item.status == TodayDoseStatus.Taken
    val contentAlpha by animateFloatAsState(
        targetValue = if (taken) 0.62f else 1f,
        animationSpec = medboxEffects(),
        label = "doseAlpha"
    )
    val meta = doseMeta(item)

    Surface(
        onClick = onOpen,
        shape = com.medbox.app.nativeapp.ui.components.medboxExpressiveItemShape(index, count, 20.dp, 5.dp),
        color = MaterialTheme.colorScheme.surface,
        modifier = modifier.fillMaxWidth()
    ) {
        Row(
            verticalAlignment = Alignment.CenterVertically,
            modifier = Modifier.padding(horizontal = 12.dp, vertical = 7.dp)
        ) {
            val thumbBitmap by androidx.compose.runtime.produceState<androidx.compose.ui.graphics.ImageBitmap?>(
                initialValue = null,
                item.photoPath
            ) {
                value = item.photoPath?.let { path ->
                    kotlinx.coroutines.withContext(kotlinx.coroutines.Dispatchers.IO) {
                        val f = java.io.File(path)
                        if (f.isFile) {
                            runCatching {
                                val opts = android.graphics.BitmapFactory.Options().apply { inSampleSize = 4 }
                                android.graphics.BitmapFactory.decodeFile(path, opts)?.asImageBitmap()
                            }.getOrNull()
                        } else null
                    }
                }
            }
            Box(
                contentAlignment = Alignment.Center,
                modifier = Modifier
                    .size(48.dp)
                    .clip(RoundedCornerShape(14.dp))
                    .background(MaterialTheme.colorScheme.surfaceContainerHigh)
                    .alpha(contentAlpha)
            ) {
                val bmp = thumbBitmap
                if (bmp != null) {
                    androidx.compose.foundation.Image(
                        bitmap = bmp,
                        contentDescription = null,
                        contentScale = androidx.compose.ui.layout.ContentScale.Crop,
                        modifier = Modifier.fillMaxSize()
                    )
                } else {
                    Icon(
                        imageVector = Icons.Rounded.Medication,
                        contentDescription = null,
                        tint = MaterialTheme.colorScheme.primary,
                        modifier = Modifier.size(24.dp)
                    )
                }
            }
            Spacer(modifier = Modifier.width(12.dp))
            Column(modifier = Modifier.weight(1f).alpha(contentAlpha)) {
                Text(
                    text = item.medName,
                    style = MaterialTheme.typography.titleSmall,
                    fontWeight = FontWeight.SemiBold,
                    color = MaterialTheme.colorScheme.onSurface,
                )
                if (meta.isNotBlank()) {
                    Spacer(modifier = Modifier.height(2.dp))
                    Text(
                        text = meta,
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                }
                item.stockSummary?.let { stock ->
                    Spacer(modifier = Modifier.height(6.dp))
                    MedboxStatusBadge(
                        label = stock,
                        tone = if (item.isLowStock) MedboxStatusTone.Warn else MedboxStatusTone.Ok
                    )
                }
            }
            Spacer(modifier = Modifier.width(12.dp))
            TodayDoseAction(item = item, isToday = isToday, busy = busy, onConfirm = onConfirm)
        }
    }
}

@Composable
private fun TodayDoseAction(
    item: TodayDoseItemUi,
    isToday: Boolean,
    busy: Boolean,
    onConfirm: () -> Unit
) {
    val occurrenceId = item.occurrence.id
    val status = item.status
    if (!isToday || status == TodayDoseStatus.Skipped || status == TodayDoseStatus.Expired) {
        val (label, tone) = when (status) {
            TodayDoseStatus.Pending -> "待服" to MedboxStatusTone.Muted
            TodayDoseStatus.Missed -> "漏服" to MedboxStatusTone.Warn
            TodayDoseStatus.Skipped -> "已跳过" to MedboxStatusTone.Muted
            TodayDoseStatus.Expired -> "已过期" to MedboxStatusTone.Muted
            TodayDoseStatus.Taken -> "已服用" to MedboxStatusTone.Ok
        }
        MedboxStatusBadge(label = label, tone = tone)
        return
    }

    val (stateEnter, stateExit) = medboxStateTransitions()
    AnimatedContent(
        targetState = status == TodayDoseStatus.Taken,
        transitionSpec = { stateEnter togetherWith stateExit },
        label = "takeAction"
    ) { taken ->
        if (taken) {
            Box(
                contentAlignment = Alignment.Center,
                modifier = Modifier
                    .size(MedboxThemeTokens.minTouchTarget)
                    .clip(CircleShape)
                    .background(MaterialTheme.colorScheme.primary)
                    .testTag("today_take_btn_$occurrenceId")
            ) {
                Icon(
                    imageVector = Icons.Rounded.Check,
                    contentDescription = "已服用",
                    tint = MaterialTheme.colorScheme.onPrimary,
                    modifier = Modifier.size(22.dp)
                )
            }
        } else {
            MedboxButton(
                text = "已服",
                variant = MedboxButtonVariant.Tonal,
                enabled = !busy,
                onClick = onConfirm,
                contentDescriptionOverride = "确认已服用${item.medName}",
                modifier = Modifier.testTag("today_take_btn_$occurrenceId")
            )
        }
    }
}

// ─── Empty state ───────────────────────────────────────────────────────────────

@Composable
private fun TodayEmptyCard(
    hasAnyMedication: Boolean,
    isToday: Boolean,
    onAddMedication: () -> Unit,
    onOpenCalendar: () -> Unit
) {
    val title = when {
        !hasAnyMedication -> "药箱里还没有药品"
        isToday -> "今天没有用药安排"
        else -> "当天没有用药安排"
    }

    Surface(
        shape = MedboxShapes.large,
        color = MaterialTheme.colorScheme.surface,
        modifier = Modifier
            .fillMaxWidth()
            .testTag(if (hasAnyMedication) "today_no_schedule_state" else "today_empty_state")
    ) {
        Column(
            horizontalAlignment = Alignment.CenterHorizontally,
            modifier = Modifier.fillMaxWidth().padding(horizontal = 20.dp, vertical = 24.dp)
        ) {
            Image(
                painter = painterResource(R.drawable.mascot_empty),
                contentDescription = null,
                contentScale = ContentScale.Fit,
                modifier = Modifier.height(114.dp)
            )
            Spacer(modifier = Modifier.height(MedboxSpacing.Space3))
            Text(
                text = title,
                style = MaterialTheme.typography.titleLarge,
                fontWeight = FontWeight.SemiBold,
                color = MaterialTheme.colorScheme.onSurface
            )
            Spacer(modifier = Modifier.height(MedboxSpacing.Space4))
            MedboxButton(
                text = "添加药品",
                onClick = onAddMedication,
                leadingIcon = Icons.Rounded.Add
            )
            Spacer(modifier = Modifier.height(MedboxSpacing.Space1))
            MedboxButton(
                text = "用药日历",
                onClick = onOpenCalendar,
                variant = MedboxButtonVariant.Text
            )
        }
    }
}

// ─── Formatting ────────────────────────────────────────────────────────────────

private val weekdayNames = listOf("一", "二", "三", "四", "五", "六", "日")

private fun parseDate(value: String): LocalDate? = runCatching { LocalDate.parse(value) }.getOrNull()

private fun greetingFor(hour: Int): String = when (hour) {
    in 5..10 -> "早上好"
    in 11..13 -> "中午好"
    in 14..17 -> "下午好"
    else -> "晚上好"
}

private fun formatFullDate(localDate: String): String {
    val date = parseDate(localDate) ?: return localDate
    return "${date.monthValue} 月 ${date.dayOfMonth} 日 · 星期${weekdayNames[date.dayOfWeek.value - 1]}"
}

private fun formatMonthRange(weekDays: List<TodayDayPillUi>): String {
    val first = weekDays.firstOrNull()?.let { parseDate(it.localDate) } ?: return ""
    val last = weekDays.lastOrNull()?.let { parseDate(it.localDate) } ?: return "${first.monthValue}月"
    return if (first.monthValue == last.monthValue) {
        "${first.monthValue}月"
    } else {
        "${first.monthValue}月 - ${last.monthValue}月"
    }
}

private fun doseMeta(item: TodayDoseItemUi): String =
    listOf(item.doseLabel.ifBlank { item.dosageText }, item.mealSummary)
        .filter { it.isNotBlank() }
        .joinToString(" · ")

private fun slotIcon(slot: String): ImageVector = when (slot) {
    "morning" -> Icons.Rounded.WbSunny
    "noon" -> Icons.Rounded.LightMode
    "evening" -> Icons.Rounded.WbTwilight
    "bedtime" -> Icons.Rounded.Bedtime
    else -> Icons.Rounded.Schedule
}
