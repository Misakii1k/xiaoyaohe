package com.medbox.app.nativeapp.ui.today

import androidx.compose.animation.AnimatedContent
import androidx.compose.animation.AnimatedVisibility
import androidx.compose.material.icons.rounded.ExpandMore
import androidx.compose.material.icons.rounded.ExpandLess
import androidx.compose.material.icons.rounded.FilterList
import androidx.compose.material.icons.rounded.History
import androidx.compose.runtime.saveable.rememberSaveable
import com.medbox.app.nativeapp.ui.components.MedboxIconButton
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
import com.medbox.app.nativeapp.ui.components.MedboxAssistantButton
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

@Composable
fun TodayScreen(
    viewModel: TodayViewModel,
    snackbarHostState: SnackbarHostState,
    onAddMedication: () -> Unit,
    onOpenHistory: () -> Unit,
    onReviewTimes: () -> Unit,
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
        onCorrect = viewModel::correct,
        onConfirmSlotGroup = viewModel::confirmSlotGroup,
        onOpenAssistant = onOpenAssistant,
        onAddMedication = onAddMedication,
        onOpenCalendar = onOpenHistory,
        onReviewTimes = onReviewTimes,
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
    onCorrect: (TodayDoseItemUi) -> Unit,
    onConfirmSlotGroup: (TodaySlotGroupUi) -> Unit,
    onOpenAssistant: () -> Unit,
    onAddMedication: () -> Unit,
    onOpenCalendar: () -> Unit,
    onReviewTimes: () -> Unit,
    modifier: Modifier = Modifier
) {
    val listState = rememberLazyListState()
    var activeItem by remember { mutableStateOf<TodayDoseItemUi?>(null) }

    var calendar by rememberSaveable { mutableStateOf(false) }
    var filters by rememberSaveable { mutableStateOf(false) }
    var expanded by rememberSaveable(state.selectedDate) { mutableStateOf(listOf<String>()) }
    LaunchedEffect(state.availableSlots) {
        if (state.selectedSlotFilter != null && state.availableSlots.none { it.first == state.selectedSlotFilter }) {
            onSelectSlotFilter(null)
        }
    }
    val rows = remember(state.slotGroups, expanded, state.selectedSlotFilter) {
        state.slotGroups.flatMap { group ->
            val opened = !group.allCompleted || group.slot in expanded || state.selectedSlotFilter != null ||
                group.items.any { it.status == TodayDoseStatus.Expired }
            val doses = if (opened) group.items.sortedBy { it.status == TodayDoseStatus.Taken || it.status == TodayDoseStatus.Skipped } else emptyList()
            listOf<TodayRow>(TodayRow.SlotHeader(group)) + doses.mapIndexed { i, dose ->
                TodayRow.Dose(dose, i, doses.size)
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
                start = MedboxSpacing.PageHorizontal,
                end = MedboxSpacing.PageHorizontal,
                top = MedboxSpacing.PageTop,
                bottom = MedboxSpacing.PageBottom
            ),
            verticalArrangement = Arrangement.spacedBy(MedboxSpacing.GroupItemGap)
        ) {
            item(key = "header") {
                Row(
                    verticalAlignment = Alignment.CenterVertically,
                    modifier = Modifier.fillMaxWidth().padding(bottom = MedboxSpacing.Space1)
                ) {
                    Row(
                        modifier = Modifier.weight(1f).clip(MedboxPillShape).clickable { calendar = !calendar }
                            .heightIn(min = MedboxThemeTokens.minTouchTarget).testTag("today_heading").semantics { heading() },
                        verticalAlignment = Alignment.CenterVertically
                    ) {
                        Text(formatFullDate(state.selectedDate), style = MaterialTheme.typography.titleMedium,
                            fontWeight = FontWeight.Bold, maxLines = 1, overflow = androidx.compose.ui.text.style.TextOverflow.Ellipsis,
                            modifier = Modifier.weight(1f, fill = false))
                        Icon(if (calendar) Icons.Rounded.ExpandLess else Icons.Rounded.ExpandMore,
                            if (calendar) "收起周历" else "展开周历")
                    }
                    if (state.availableSlots.size > 1) {
                        MedboxIconButton(Icons.Rounded.FilterList, "筛选时段", {
                            if (state.selectedSlotFilter != null) onSelectSlotFilter(null)
                            filters = !filters
                        }, tint = if (filters) MaterialTheme.colorScheme.primary else MaterialTheme.colorScheme.onSurfaceVariant)
                    }
                    MedboxIconButton(Icons.Rounded.History, "用药记录", onOpenCalendar, Modifier.testTag("today_history"))
                    MedboxAssistantButton(onOpenAssistant, Modifier.testTag("topbar_ai_pill"))
                }
                AnimatedVisibility(calendar) {
                    Column(
                        verticalArrangement = Arrangement.spacedBy(MedboxSpacing.Space2),
                        modifier = Modifier.padding(top = MedboxSpacing.Space2, bottom = MedboxSpacing.Space1)
                    ) {
                        Row(verticalAlignment = Alignment.CenterVertically) {
                            WeekNavButton(Icons.Rounded.ChevronLeft, "上一周") { onShiftWeek(-1L) }
                            MedboxButton("今天", onClick = { onJumpToToday(); calendar = false },
                                modifier = Modifier.weight(1f), variant = MedboxButtonVariant.Text)
                            WeekNavButton(Icons.Rounded.ChevronRight, "下一周") { onShiftWeek(1L) }
                        }
                        TodayWeekStrip(state) { onSelectDate(it); calendar = false }
                    }
                }
                AnimatedVisibility(filters && state.availableSlots.size > 1) {
                    Box(Modifier.padding(top = MedboxSpacing.Space2, bottom = MedboxSpacing.Space1)) {
                        TodayFilterRow(state, onSelectSlotFilter)
                    }
                }
            }
            if (state.totalCount > 0) {
                item(key = "progress") {
                    TodayProgressCard(state, onReviewTimes, Modifier.testTag("today_progress_card"))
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
                            expandable = row.group.allCompleted && state.selectedSlotFilter == null &&
                                row.group.items.none { it.status == TodayDoseStatus.Expired },
                            expanded = row.group.slot in expanded,
                            onToggle = {
                                val slot = row.group.slot
                                expanded = if (slot in expanded) expanded - slot else expanded + slot
                            },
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

    activeItem?.let { old -> state.slotGroups.flatMap { it.items }.find { it.occurrence.id == old.occurrence.id } }?.let { item ->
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
                    text = stock,
                    style = MaterialTheme.typography.bodyMedium,
                    color = MaterialTheme.colorScheme.onSurfaceVariant
                )
            }
            Spacer(modifier = Modifier.height(MedboxSpacing.Space4))
            if (state.isSelectedToday && item.status in listOf(TodayDoseStatus.Taken, TodayDoseStatus.Skipped)) {
                MedboxButton(
                    text = if (item.status == TodayDoseStatus.Taken) "撤销已服" else "撤销跳过",
                    onClick = { onCorrect(item); activeItem = null },
                    enabled = !busy, modifier = Modifier.fillMaxWidth().testTag("today_correct")
                )
            } else if (actionable) {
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
                enabled = actionable && !busy
            )
            } else if (item.status == TodayDoseStatus.Expired) {
                Text("药品已过期", color = MaterialTheme.colorScheme.error)
            }
            Spacer(modifier = Modifier.height(MedboxSpacing.Space3))
        }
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
            horizontalArrangement = Arrangement.spacedBy(6.dp),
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
    state: TodayUiState,
    onReviewTimes: () -> Unit,
    modifier: Modifier = Modifier
) {
    val total = state.totalCount
    val percent = (state.progressFraction * 100).toInt()
    val (riseEnter, riseExit) = medboxRiseTransitions()
    val primary = MaterialTheme.colorScheme.primary
    val background = androidx.compose.ui.graphics.lerp(primary, Color.Black,
        if (com.medbox.app.nativeapp.ui.theme.relativeLuminance(primary) > 0.4) 0.62f else 0.32f)
    val ink = Color.White
    val mint = androidx.compose.ui.graphics.lerp(primary, Color.White, 0.78f)

    val reduced = MedboxThemeTokens.reducedMotion
    val canPreview = state.isSelectedToday && state.selectedSlotFilter == null && state.slotGroups.isNotEmpty()
    var previewed by rememberSaveable { mutableStateOf(false) }
    var preview by remember { mutableStateOf(false) }
    LaunchedEffect(canPreview, reduced) {
        if (!canPreview || reduced) {
            preview = false
        } else if (!previewed) {
            previewed = true
            kotlinx.coroutines.delay(220)
            preview = true
        }
    }
    LaunchedEffect(preview) {
        if (preview) {
            kotlinx.coroutines.delay(2600)
            preview = false
        }
    }
    val extra by animateDpAsState(
        if (preview) 12.dp else 0.dp, medboxSpatial(), label = "progressRingExpansion"
    )
    Surface(
        shape = RoundedCornerShape(24.dp + extra * .5f),
        color = background,
        contentColor = ink,
        modifier = modifier.fillMaxWidth().padding(top = MedboxSpacing.Space2, bottom = MedboxSpacing.Space1)
    ) {
        Column {
            Row(
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(14.dp),
                modifier = Modifier.fillMaxWidth().padding(horizontal = 20.dp, vertical = 18.dp)
            ) {
                val ringSize = with(LocalDensity.current) {
                    maxOf(60.dp, MaterialTheme.typography.titleSmall.fontSize.toDp() * 4f) + extra
                }
                Box(contentAlignment = Alignment.Center, modifier = Modifier.size(ringSize).clip(CircleShape)
                    .clickable(enabled = canPreview, onClickLabel = "查看分时进度") { preview = !preview }) {
                    val track = androidx.compose.ui.graphics.lerp(background, ink, 0.17f)
                    val allTaken = state.isSelectedToday && state.allTaken
                    val pulse = remember(state.selectedDate) { Animatable(1f) }
                    var previous by remember(state.selectedDate) { mutableStateOf(state.takenCount) }
                    val motion = medboxSpatialSlow<Float>()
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
                        colors = listOf(mint, androidx.compose.ui.graphics.lerp(primary, ink, .46f)),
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
                                mint, radius + p * spread.toPx(),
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
                if (state.slotGroups.any { it.reviewTime }) {
                    Surface(
                        onClick = onReviewTimes, color = mint, contentColor = background,
                        shape = MedboxPillShape, modifier = Modifier.testTag("today_review_time")
                    ) {
                        Text("核对时间", style = MaterialTheme.typography.labelLarge,
                            modifier = Modifier.padding(horizontal = 12.dp, vertical = 14.dp))
                    }
                }
            }
            AnimatedVisibility(
                visible = preview && canPreview,
                enter = androidx.compose.animation.expandVertically(medboxSpatial(), expandFrom = Alignment.Top) +
                    androidx.compose.animation.fadeIn(com.medbox.app.nativeapp.ui.theme.medboxEffects()),
                exit = androidx.compose.animation.shrinkVertically(medboxSpatial(), shrinkTowards = Alignment.Top) +
                    androidx.compose.animation.fadeOut(com.medbox.app.nativeapp.ui.theme.medboxEffects())
            ) {
                val next = state.slotGroups.firstOrNull { group ->
                    group.items.any { it.status == TodayDoseStatus.Pending }
                }
                Column(Modifier.fillMaxWidth().padding(start = 20.dp, end = 20.dp, bottom = 18.dp),
                    verticalArrangement = Arrangement.spacedBy(10.dp)) {
                    Box(Modifier.fillMaxWidth().height(1.dp).background(ink.copy(alpha = .16f)))
                    if (next != null) {
                        Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                            val label = if (next.reviewTime) next.label else "${next.label}  ${next.timeLabel}"
                            Text(label, Modifier.weight(1f), style = MaterialTheme.typography.titleMedium,
                                color = mint, maxLines = 1, overflow = androidx.compose.ui.text.style.TextOverflow.Ellipsis)
                            Text("待服 ${next.items.count { it.status == TodayDoseStatus.Pending }} 次", style = MaterialTheme.typography.labelLarge)
                        }
                    }
                    Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                        state.slotGroups.sortedBy { group -> state.availableSlots.indexOfFirst { it.first == group.slot } }.take(4).forEach { group ->
                            val taken = group.items.count { it.status == TodayDoseStatus.Taken }
                            Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(6.dp)) {
                                Box(Modifier.fillMaxWidth().height(5.dp).clip(CircleShape).background(ink.copy(alpha = .2f))) {
                                    Box(Modifier.fillMaxWidth(taken.toFloat() / group.items.size.coerceAtLeast(1))
                                        .height(5.dp).background(mint, CircleShape))
                                }
                                Text("${group.label} $taken/${group.items.size}", style = MaterialTheme.typography.labelSmall,
                                    maxLines = 1, overflow = androidx.compose.ui.text.style.TextOverflow.Ellipsis)
                            }
                        }
                    }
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
    expandable: Boolean,
    expanded: Boolean,
    onToggle: () -> Unit,
    isToday: Boolean,
    onConfirmSlotGroup: (TodaySlotGroupUi) -> Unit,
    modifier: Modifier = Modifier
) {
    val action = when {
        isToday && group.pendingCount > 1 -> "batch"
        group.pendingCount == 1 -> "none"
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
        modifier = modifier.fillMaxWidth().padding(top = 18.dp, bottom = 6.dp).heightIn(min = 48.dp)
            .then(if (expandable) Modifier.clip(MedboxPillShape).clickable(onClick = onToggle) else Modifier)
    ) {
        FlowRow(
            modifier = Modifier.weight(1f),
            itemVerticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(8.dp)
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
                text = if (group.reviewTime) group.label else "${group.label}   ${group.timeLabel}",
                style = MaterialTheme.typography.titleSmall,
                fontWeight = FontWeight.Bold,
                color = MaterialTheme.colorScheme.onSurface,
            )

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
                        modifier = Modifier.padding(horizontal = 14.dp, vertical = 12.dp)
                    ) {
                        Icon(
                            imageVector = Icons.Rounded.Check,
                            contentDescription = null,
                            modifier = Modifier.size(16.dp)
                        )
                        Spacer(modifier = Modifier.width(4.dp))
                        Text(
                            text = "整组已服 · ${group.pendingCount}",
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
                "pending" -> Unit
                else -> Spacer(modifier = Modifier.width(0.dp))
            }
        }
        if (expandable) Icon(if (expanded) Icons.Rounded.ExpandLess else Icons.Rounded.ExpandMore,
            if (expanded) "收起" else "展开", Modifier.padding(horizontal = 6.dp))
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
            modifier = Modifier.padding(horizontal = 14.dp, vertical = 12.dp)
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
                    .background(MaterialTheme.colorScheme.surface)
                    .alpha(contentAlpha)
            ) {
                val bmp = thumbBitmap
                if (bmp != null) {
                    androidx.compose.foundation.Image(
                        bitmap = bmp,
                        contentDescription = null,
                        contentScale = androidx.compose.ui.layout.ContentScale.Fit,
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
            Spacer(modifier = Modifier.width(14.dp))
            Column(modifier = Modifier.weight(1f).alpha(contentAlpha)) {
                Text(
                    text = item.medName,
                    style = MaterialTheme.typography.titleSmall,
                    fontWeight = FontWeight.SemiBold,
                    color = MaterialTheme.colorScheme.onSurface,
                )
                if (meta.isNotBlank()) {
                    Spacer(modifier = Modifier.height(4.dp))
                    Text(
                        text = if (item.status == TodayDoseStatus.Missed) "漏服 · $meta" else meta,
                        style = MaterialTheme.typography.bodySmall,
                        color = if (item.status == TodayDoseStatus.Missed) MedboxThemeTokens.extendedColors.warn.fg else MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                }
                item.stockSummary?.takeIf { item.isLowStock }?.let { stock ->
                    Spacer(modifier = Modifier.height(6.dp))
                    MedboxStatusBadge(
                        label = stock,
                        tone = if (item.isLowStock) MedboxStatusTone.Warn else MedboxStatusTone.Ok
                    )
                }
            }
            Spacer(modifier = Modifier.width(12.dp))
            TodayDoseAction(onOpen = onOpen, item = item, isToday = isToday, busy = busy, onConfirm = onConfirm)
        }
    }
}

@Composable
private fun TodayDoseAction(
    onOpen: () -> Unit,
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
            TodayDoseStatus.Expired -> "已过期" to MedboxStatusTone.Danger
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
                    .clickable(onClick = onOpen)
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

private fun formatFullDate(localDate: String): String {
    val date = parseDate(localDate) ?: return localDate
    return "${date.monthValue}月${date.dayOfMonth}日  周${weekdayNames[date.dayOfWeek.value - 1]}"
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
