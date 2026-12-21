package com.medbox.app.nativeapp.ui.medications

import android.graphics.BitmapFactory
import android.content.Context
import androidx.compose.animation.Crossfade
import androidx.compose.ui.platform.LocalContext
import androidx.compose.material.icons.rounded.GridView
import androidx.compose.material.icons.rounded.ViewList
import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.expandVertically
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.shrinkVertically
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.Image
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.lazy.grid.GridCells
import androidx.compose.foundation.lazy.grid.GridItemSpan
import androidx.compose.foundation.lazy.grid.LazyVerticalGrid
import androidx.compose.foundation.lazy.grid.items
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.Add
import androidx.compose.material.icons.rounded.AutoAwesome
import androidx.compose.material.icons.rounded.Checklist
import androidx.compose.material.icons.rounded.Close
import androidx.compose.material.icons.rounded.DeleteOutline
import androidx.compose.material.icons.rounded.Medication
import androidx.compose.material.icons.rounded.NotificationsActive
import androidx.compose.material.icons.rounded.NotificationsOff
import androidx.compose.material.icons.rounded.Schedule
import androidx.compose.material.icons.rounded.Search
import androidx.compose.material.icons.automirrored.rounded.Sort
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.OutlinedTextFieldDefaults
import androidx.compose.material3.SnackbarHostState
import androidx.compose.material3.SnackbarResult
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.produceState
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.ImageBitmap
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.IntSize
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.medbox.app.nativeapp.ui.components.MedboxBottomSheet
import com.medbox.app.nativeapp.ui.components.MedboxButton
import com.medbox.app.nativeapp.ui.components.MedboxButtonVariant
import com.medbox.app.nativeapp.ui.components.MedboxConfirmDialog
import com.medbox.app.nativeapp.ui.components.MedboxEmptyState
import com.medbox.app.nativeapp.ui.components.MedboxIconButton
import com.medbox.app.nativeapp.ui.components.MedboxSelectOption
import com.medbox.app.nativeapp.ui.components.MedboxSelectSheet
import com.medbox.app.nativeapp.ui.components.MedboxSelectableCard
import com.medbox.app.nativeapp.ui.components.MedboxSlotChip
import com.medbox.app.nativeapp.ui.components.MedboxSlotKind
import com.medbox.app.nativeapp.ui.components.MedboxSnackbarVisuals
import com.medbox.app.nativeapp.ui.components.MedboxStatusBadge
import com.medbox.app.nativeapp.ui.components.MedboxStatusTone
import com.medbox.app.nativeapp.ui.components.MedboxTopbarPill
import com.medbox.app.nativeapp.ui.navigation.medboxShared
import com.medbox.app.nativeapp.ui.theme.MedboxElevation
import com.medbox.app.nativeapp.ui.theme.MedboxShapes
import com.medbox.app.nativeapp.ui.theme.MedboxSpacing
import com.medbox.app.nativeapp.ui.theme.MedboxThemeTokens
import com.medbox.app.nativeapp.ui.theme.medboxAnimateItem
import com.medbox.app.nativeapp.ui.theme.medboxEffects
import com.medbox.app.nativeapp.ui.theme.medboxSpatial
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.collectLatest
import kotlinx.coroutines.withContext
import java.io.File

@OptIn(ExperimentalLayoutApi::class)
@Composable
fun MedicationsScreen(
    viewModel: MedicationsViewModel,
    snackbarHostState: SnackbarHostState,
    onAddMedication: () -> Unit,
    onEditMedication: (String) -> Unit,
    onOpenAssistant: () -> Unit,
    modifier: Modifier = Modifier
) {
    val state by viewModel.uiState.collectAsStateWithLifecycle()
    val context = LocalContext.current
    val preferences = remember(context) {
        context.getSharedPreferences("medication_layout", Context.MODE_PRIVATE)
    }
    var listMode by remember(preferences) { mutableStateOf(preferences.getBoolean("list", false)) }
    var showSortSheet by remember { mutableStateOf(false) }
    var showBatchSlotSheet by remember { mutableStateOf(false) }
    var showBatchDeleteConfirm by remember { mutableStateOf(false) }
    val barFade = medboxEffects<Float>()
    val barSize = medboxSpatial<IntSize>()

    LaunchedEffect(state.batchMode) {
        if (state.batchMode) {
            snackbarHostState.currentSnackbarData?.dismiss()
        }
    }

    LaunchedEffect(viewModel) {
        viewModel.events.collectLatest { event ->
            when (event) {
                is MedicationsEvent.ShowUndoDelete -> {
                    val res = snackbarHostState.showSnackbar(
                        MedboxSnackbarVisuals(
                            message = event.message,
                            actionLabel = "撤销"
                        )
                    )
                    if (res == SnackbarResult.ActionPerformed) {
                        viewModel.restoreDeletedMedications(event.deletedMedIds)
                    }
                }
                is MedicationsEvent.ShowMessage -> {
                    snackbarHostState.showSnackbar(
                        MedboxSnackbarVisuals(message = event.message, actionLabel = null)
                    )
                }
            }
        }
    }

    BoxWithConstraints(
        modifier = modifier
            .fillMaxSize()
            .testTag("medications_screen")
    ) {
        val typeScale = LocalDensity.current.fontScale * if (MedboxThemeTokens.careMode) 1.24f else 1f
        val compact = maxWidth < 320.dp * typeScale
        val compactActions = maxWidth < 420.dp * typeScale
        val columns = when {
            compact -> 1
            maxWidth >= 720.dp * typeScale -> 3
            else -> 2
        }

        Column(modifier = Modifier.fillMaxSize()) {
            Row(
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.SpaceBetween,
                modifier = Modifier.fillMaxWidth().padding(horizontal = 12.dp, vertical = 6.dp)
            ) {
                Column(modifier = Modifier.weight(1f)) {
                    Text(
                        text = "药品",
                        style = MaterialTheme.typography.headlineSmall,
                        modifier = Modifier
                            .testTag("meds_heading")
                            .semantics { heading() }
                    )
                    if (state.totalMedCount > 0) {
                        Text(
                            text = if (state.items.size == state.totalMedCount) "共 ${state.totalMedCount} 种"
                                else "${state.items.size} / ${state.totalMedCount} 种",
                            style = MaterialTheme.typography.labelMedium,
                            color = MaterialTheme.colorScheme.onSurfaceVariant
                        )
                    }
                }
                Row(
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(2.dp)
                ) {
                    if (!compact && state.totalMedCount > 0) {
                        androidx.compose.material3.FilledTonalIconButton(
                            onClick = {
                                listMode = !listMode
                                preferences.edit().putBoolean("list", listMode).apply()
                            },
                            modifier = Modifier.size(MedboxThemeTokens.minTouchTarget).testTag("meds_layout_toggle")
                        ) {
                            Crossfade(listMode, animationSpec = barFade, label = "layout_icon") { list ->
                                Icon(
                                    if (list) Icons.Rounded.GridView else Icons.Rounded.ViewList,
                                    contentDescription = if (list) "切换为网格" else "切换为列表"
                                )
                            }
                        }
                    }
                    if (state.totalMedCount > 0 && !state.batchMode) {
                        androidx.compose.material3.FilledIconButton(
                            onClick = onAddMedication,
                            modifier = Modifier.size(MedboxThemeTokens.minTouchTarget).testTag("meds_add_fab")
                        ) {
                            Icon(Icons.Rounded.Add, contentDescription = "添加药品")
                        }
                    }
                    if (state.totalMedCount > 0) {
                        MedboxIconButton(
                            icon = if (state.batchMode) Icons.Rounded.Close else Icons.Rounded.Checklist,
                            contentDescriptionText = if (state.batchMode) "退出批量管理" else "批量管理",
                            onClick = { viewModel.toggleBatchMode() },
                            modifier = Modifier.testTag("meds_batch_toggle_btn")
                        )
                    }
                    if (compactActions) {
                        MedboxIconButton(
                            icon = Icons.Rounded.AutoAwesome,
                            onClick = onOpenAssistant,
                            contentDescriptionText = "打开 AI 助手",
                            modifier = Modifier.testTag("meds_topbar_ai_pill")
                        )
                    } else {
                        MedboxTopbarPill(
                            label = "AI 助手",
                            icon = Icons.Rounded.AutoAwesome,
                            onClick = onOpenAssistant,
                            contentDescriptionText = "打开 AI 助手",
                            modifier = Modifier.testTag("meds_topbar_ai_pill")
                        )
                    }
                }
            }
            // Keep one grid and stable medicine keys so placement animations retain the scroll anchor.
            LazyVerticalGrid(
                columns = GridCells.Fixed(columns),
                contentPadding = PaddingValues(start = 12.dp, end = 12.dp, top = 4.dp, bottom = 96.dp),
                horizontalArrangement = Arrangement.spacedBy(8.dp),
                verticalArrangement = Arrangement.spacedBy(8.dp),
                modifier = Modifier.weight(1f).fillMaxWidth()
            ) {
                // Search & sort row (when there are medications or query active)
                if (state.totalMedCount > 0 || state.searchQuery.isNotBlank()) {
                    item(key = "meds_search_bar", span = { GridItemSpan(maxLineSpan) }) {
                        Row(
                            verticalAlignment = Alignment.CenterVertically,
                            horizontalArrangement = Arrangement.spacedBy(MedboxSpacing.Space2),
                            modifier = medboxAnimateItem()
                                .fillMaxWidth()
                        ) {
                            OutlinedTextField(
                                value = state.searchQuery,
                                onValueChange = viewModel::updateSearchQuery,
                                placeholder = { Text(if (compact) "搜索" else "搜索药名、规格或别名") },
                                leadingIcon = { Icon(Icons.Rounded.Search, contentDescription = null) },
                                trailingIcon = if (state.searchQuery.isNotEmpty()) {
                                    {
                                        MedboxIconButton(
                                            icon = Icons.Rounded.Close,
                                            contentDescriptionText = "清空搜索",
                                            onClick = { viewModel.updateSearchQuery("") }
                                        )
                                    }
                                } else null,
                                singleLine = true,
                                shape = com.medbox.app.nativeapp.ui.theme.MedboxPillShape,
                                colors = com.medbox.app.nativeapp.ui.components.medboxExpressiveFieldColors(),
                                modifier = Modifier
                                    .weight(1f)
                                    .testTag("meds_search_input")
                            )
                            MedboxIconButton(
                                icon = Icons.AutoMirrored.Rounded.Sort,
                                contentDescriptionText = "排序方式：${state.sortOption.label}",
                                onClick = { showSortSheet = true },
                                modifier = Modifier.testTag("meds_sort_btn")
                            )
                        }
                    }

                    // Category filter segmented control (M3 Expressive morphing connected group)
                    item(key = "meds_filters", span = { GridItemSpan(maxLineSpan) }) {
                        com.medbox.app.nativeapp.ui.components.MedboxSegmentedControl(
                            options = MedCategoryFilter.entries.map { category ->
                                com.medbox.app.nativeapp.ui.components.MedboxSegmentOption(
                                    value = category,
                                    label = when (category) {
                                        MedCategoryFilter.All -> "全部"
                                        MedCategoryFilter.Daily -> "日常"
                                        MedCategoryFilter.Standby -> "常备"
                                        MedCategoryFilter.LowStock -> "预警"
                                    }
                                )
                            },
                            selectedValue = state.categoryFilter,
                            onSelect = viewModel::selectCategory,
                            itemTagPrefix = "meds_cat",
                            modifier = medboxAnimateItem().fillMaxWidth()
                        )
                    }
                }

                // Batch hint bar
                if (state.batchMode) {
                    item(key = "meds_batch_banner", span = { GridItemSpan(maxLineSpan) }) {
                        Surface(
                            shape = RoundedCornerShape(22.dp),
                            color = MaterialTheme.colorScheme.primaryContainer,
                            modifier = medboxAnimateItem()
                                .fillMaxWidth()
                        ) {
                            Row(
                                verticalAlignment = Alignment.CenterVertically,
                                horizontalArrangement = Arrangement.SpaceBetween,
                                modifier = Modifier
                                    .fillMaxWidth()
                                    .padding(horizontal = MedboxSpacing.Space4, vertical = MedboxSpacing.Space2)
                            ) {
                                Text(
                                    text = "已选择 ${state.selectedIds.size} 款药品",
                                    style = MaterialTheme.typography.titleSmall,
                                    color = MaterialTheme.colorScheme.onPrimaryContainer,
                                    modifier = Modifier.weight(1f).testTag("meds_batch_count")
                                )
                                MedboxButton(
                                    text = if (state.items.isNotEmpty() && state.items.all { it.selected }) "取消全选" else "全选",
                                    onClick = viewModel::toggleSelectAllVisible,
                                    variant = MedboxButtonVariant.Text,
                                    modifier = Modifier.testTag("meds_batch_select_all")
                                )
                            }
                        }
                    }
                }

                // Empty states
                if (!state.loading && state.totalMedCount == 0) {
                    item(key = "meds_empty_db", span = { GridItemSpan(maxLineSpan) }) {
                        MedboxEmptyState(
                            illustration = com.medbox.app.R.drawable.stat_pillbox,
                            title = "药箱还是空的",
                            description = "把常用药放进来，随时查看用法和余量。",
                            icon = Icons.Rounded.Medication,
                            primaryActionLabel = "添加药品",
                            onPrimaryAction = onAddMedication,
                            modifier = medboxAnimateItem()
                                .testTag("meds_empty_state")
                        )
                    }
                } else if (!state.loading && state.items.isEmpty()) {
                    item(key = "meds_empty_filter", span = { GridItemSpan(maxLineSpan) }) {
                        MedboxEmptyState(
                            title = "没有匹配的药品",
                            description = "换个关键词或分类试试。",
                            icon = Icons.Rounded.Search,
                            primaryActionLabel = "重置筛选",
                            onPrimaryAction = {
                                viewModel.updateSearchQuery("")
                                viewModel.selectCategory(MedCategoryFilter.All)
                            },
                            modifier = medboxAnimateItem()
                                .testTag("meds_empty_filter_state")
                        )
                    }
                } else if (!state.loading) {
                    items(
                        state.items,
                        key = { it.id },
                        span = { GridItemSpan(if (listMode) maxLineSpan else 1) }
                    ) { card ->
                        MedicationGridCard(
                            card = card,
                            batchMode = state.batchMode,
                            singleColumn = columns == 1 || listMode,
                            onClick = {
                                if (state.batchMode) {
                                    viewModel.toggleSelection(card.id)
                                } else {
                                    onEditMedication(card.id)
                                }
                            },
                            modifier = medboxAnimateItem()
                                .medboxShared("med_${card.id}")
                        )
                    }
                }
            }

            // Batch action footer (solid surface, >= 48dp buttons)
            AnimatedVisibility(
                visible = state.batchMode,
                enter = fadeIn(barFade) + expandVertically(animationSpec = barSize),
                exit = fadeOut(barFade) + shrinkVertically(animationSpec = barSize)
            ) {
                Surface(
                    shape = RoundedCornerShape(topStart = 28.dp, topEnd = 28.dp),
                    color = MaterialTheme.colorScheme.surfaceContainerHigh,
                    shadowElevation = MedboxElevation.Raised,
                    modifier = Modifier
                        .fillMaxWidth()
                        .testTag("meds_batch_bar")
                ) {
                    FlowRow(
                        horizontalArrangement = Arrangement.spacedBy(MedboxSpacing.Space2),
                        verticalArrangement = Arrangement.spacedBy(MedboxSpacing.Space2),
                        modifier = Modifier
                            .fillMaxWidth()
                            .padding(horizontal = MedboxSpacing.Space4, vertical = MedboxSpacing.Space3)
                    ) {
                        val hasSelection = state.selectedIds.isNotEmpty() && !state.busy
                        MedboxButton(
                            text = "改时段",
                            onClick = { showBatchSlotSheet = true },
                            variant = MedboxButtonVariant.Tonal,
                            leadingIcon = Icons.Rounded.Schedule,
                            enabled = hasSelection,
                            modifier = Modifier.testTag("meds_batch_slots_btn")
                        )
                        MedboxButton(
                            text = "启用",
                            onClick = { viewModel.batchSetReminderEnabled(true) },
                            variant = MedboxButtonVariant.Outlined,
                            leadingIcon = Icons.Rounded.NotificationsActive,
                            enabled = hasSelection,
                            modifier = Modifier.testTag("meds_batch_enable_btn")
                        )
                        MedboxButton(
                            text = "停用",
                            onClick = { viewModel.batchSetReminderEnabled(false) },
                            variant = MedboxButtonVariant.Outlined,
                            leadingIcon = Icons.Rounded.NotificationsOff,
                            enabled = hasSelection,
                            modifier = Modifier.testTag("meds_batch_disable_btn")
                        )
                        MedboxButton(
                            text = "删除",
                            onClick = { showBatchDeleteConfirm = true },
                            variant = MedboxButtonVariant.Danger,
                            leadingIcon = Icons.Rounded.DeleteOutline,
                            enabled = hasSelection,
                            modifier = Modifier.testTag("meds_batch_delete_btn")
                        )
                    }
                }
            }
        }

    }

    if (showSortSheet) {
        MedboxSelectSheet(
            title = "排序方式",
            options = MedSortOption.entries.map { MedboxSelectOption(it, it.label) },
            selectedValue = state.sortOption,
            onSelect = viewModel::selectSort,
            onDismiss = { showSortSheet = false }
        )
    }

    if (showBatchSlotSheet) {
        BatchSlotPickerSheet(
            periods = state.availablePeriods.map { it.slot to (it.name?.takeIf { n -> n.isNotBlank() } ?: it.slot) },
            onConfirm = { slots ->
                viewModel.batchUpdateSlots(slots)
                showBatchSlotSheet = false
            },
            onDismiss = { showBatchSlotSheet = false }
        )
    }

    if (showBatchDeleteConfirm) {
        MedboxConfirmDialog(
            title = "移出所选药品？",
            message = "移出后停止提醒，历史记录保留，5 秒内可撤销。",
            confirmText = "确认移出",
            isDanger = true,
            onConfirm = {
                showBatchDeleteConfirm = false
                viewModel.batchSoftDeleteSelected()
            },
            onDismiss = { showBatchDeleteConfirm = false }
        )
    }
}

@OptIn(ExperimentalLayoutApi::class)
@Composable
private fun MedicationGridCard(
    card: MedicationCardUi,
    batchMode: Boolean,
    singleColumn: Boolean,
    onClick: () -> Unit,
    modifier: Modifier = Modifier
) {
    val photoBitmap by produceState<ImageBitmap?>(initialValue = null, card.photoPath) {
        value = card.photoPath?.let { path ->
            withContext(Dispatchers.IO) { decodeSampledBitmap(path, reqSizePx = 220) }
        }
    }

    // Design rule: centered vertical flow card, lightweight 2dp primary outline when selected,
    // no bulky left checkbox column or heavy solid tint fill.
    MedboxSelectableCard(
        selected = batchMode && card.selected,
        onClick = onClick,
        contentDescriptionText = buildString {
            append(card.name)
            append("，")
            append(card.doseLabel)
            if (card.dosageText.isNotBlank()) append("，").append(card.dosageText)
            if (card.isDailyActive) append("，").append(card.slotLabels.joinToString("、"))
            if (card.stockSummary != null) append("，").append(card.stockSummary)
            if (batchMode) append(if (card.selected) "，已选中" else "，未选中")
        },
        modifier = modifier
            .fillMaxWidth()
            .testTag("med_card_${card.id}")
    ) {
        val artwork: @Composable (Boolean) -> Unit = { horizontal ->
            val tilt by animateFloatAsState(
                targetValue = if (batchMode && card.selected) -6f else 0f,
                animationSpec = medboxSpatial(),
                label = "medication_selection"
            )
            Surface(
                shape = RoundedCornerShape(14.dp),
                color = if (card.isDailyActive) MaterialTheme.colorScheme.primaryContainer
                    else MaterialTheme.colorScheme.tertiaryContainer,
                modifier = if (horizontal) Modifier.size(60.dp) else Modifier.fillMaxWidth().height(64.dp)
            ) {
                val bitmap = photoBitmap
                if (bitmap != null) {
                    Image(
                        bitmap = bitmap,
                        contentDescription = null,
                        contentScale = ContentScale.Fit,
                        modifier = Modifier.fillMaxSize().graphicsLayer { rotationZ = tilt }
                    )
                } else {
                    Box(contentAlignment = Alignment.Center) {
                        Image(
                            painter = androidx.compose.ui.res.painterResource(com.medbox.app.R.drawable.med_bottle_3d),
                            contentDescription = null,
                            modifier = Modifier.size(58.dp).graphicsLayer { rotationZ = tilt }
                        )
                    }
                }
            }
        }
        val details: @Composable (Boolean) -> Unit = { horizontal ->
            val alignment = if (horizontal) TextAlign.Start else TextAlign.Center
            // Long names wrap naturally (never clipped to single line)
            Text(
                text = card.name,
                style = MaterialTheme.typography.titleSmall,
                color = MaterialTheme.colorScheme.onSurface,
                textAlign = alignment
            )

            Text(
                text = listOf(card.dosageText, card.doseLabel)
                    .filter { it.isNotBlank() }.distinct().joinToString(" · "),
                style = MaterialTheme.typography.labelMedium,
                color = MaterialTheme.colorScheme.primary,
                textAlign = alignment
            )
            Text(
                text = if (card.isDailyActive) card.slotLabels.joinToString(" · ") {
                    when (it) {
                        "早上" -> "早"
                        "中午" -> "中"
                        "晚上" -> "晚"
                        else -> it
                    }
                }.ifBlank { "日常" }
                    else "无定时提醒",
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
                textAlign = alignment
            )

            if (card.stockSummary != null) {
                val tone = when (card.stockBadgeState) {
                    MedStockBadgeState.Expired, MedStockBadgeState.Empty -> MedboxStatusTone.Danger
                    MedStockBadgeState.Low, MedStockBadgeState.Expiring -> MedboxStatusTone.Warn
                    MedStockBadgeState.Ok -> MedboxStatusTone.Ok
                    MedStockBadgeState.None -> MedboxStatusTone.Muted
                }
                FlowRow(
                    horizontalArrangement = Arrangement.spacedBy(4.dp, if (horizontal) Alignment.Start else Alignment.CenterHorizontally),
                    verticalArrangement = Arrangement.spacedBy(2.dp),
                    modifier = Modifier.fillMaxWidth()
                ) {
                    when (card.stockBadgeState) {
                        MedStockBadgeState.Low -> MedboxStatusBadge(label = "不足", tone = tone)
                        MedStockBadgeState.Expiring -> MedboxStatusBadge(label = "临期", tone = tone)
                        else -> Unit
                    }
                    MedboxStatusBadge(label = card.stockSummary, tone = tone)
                    card.daysLeft?.let { days ->
                        Text(
                            text = if (days == 0) "不足 1 天" else "约 $days 天",
                            style = MaterialTheme.typography.labelMedium,
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                            modifier = Modifier.padding(vertical = 3.dp)
                        )
                    }
                }
            }
        }
        Crossfade(singleColumn, animationSpec = medboxEffects(), label = "medication_layout") { horizontal ->
            if (horizontal) {
                Row(
                    horizontalArrangement = Arrangement.spacedBy(12.dp),
                    verticalAlignment = Alignment.CenterVertically,
                    modifier = Modifier.fillMaxWidth()
                ) {
                    artwork(true)
                    Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(2.dp)) {
                        details(true)
                    }
                }
            } else {
                Column(
                    horizontalAlignment = Alignment.CenterHorizontally,
                    verticalArrangement = Arrangement.spacedBy(3.dp),
                    modifier = Modifier.fillMaxWidth()
                ) {
                    artwork(false)
                    details(false)
                }
            }
        }
    }
}

@OptIn(ExperimentalLayoutApi::class)
@Composable
private fun BatchSlotPickerSheet(
    periods: List<Pair<String, String>>,
    onConfirm: (List<String>) -> Unit,
    onDismiss: () -> Unit
) {
    val fallback = periods.ifEmpty {
        listOf("morning" to "早上", "noon" to "中午", "evening" to "晚上", "bedtime" to "睡前")
    }
    var chosen by remember { mutableStateOf(setOf("morning")) }

    MedboxBottomSheet(title = "批量调整服药时段", onDismissRequest = onDismiss) {
        Column(verticalArrangement = Arrangement.spacedBy(MedboxSpacing.Space4)) {
            FlowRow(
                horizontalArrangement = Arrangement.spacedBy(MedboxSpacing.Space2),
                verticalArrangement = Arrangement.spacedBy(MedboxSpacing.Space2)
            ) {
                fallback.forEach { (slot, label) ->
                    val isSelected = slot in chosen
                    MedboxSlotChip(
                        label = label,
                        slotKind = when (slot) {
                            "morning" -> MedboxSlotKind.Morning
                            "noon" -> MedboxSlotKind.Noon
                            "evening" -> MedboxSlotKind.Evening
                            "bedtime" -> MedboxSlotKind.Bedtime
                            else -> MedboxSlotKind.Custom
                        },
                        selected = isSelected,
                        onClick = {
                            chosen = if (isSelected) chosen - slot else chosen + slot
                        },
                        modifier = Modifier.testTag("batch_slot_chip_$slot")
                    )
                }
            }
            Row(
                horizontalArrangement = Arrangement.spacedBy(MedboxSpacing.Space3),
                modifier = Modifier.fillMaxWidth()
            ) {
                MedboxButton(
                    text = "取消",
                    onClick = onDismiss,
                    variant = MedboxButtonVariant.Tonal,
                    modifier = Modifier.weight(1f)
                )
                MedboxButton(
                    text = "应用时段",
                    onClick = { onConfirm(chosen.toList()) },
                    enabled = chosen.isNotEmpty(),
                    variant = MedboxButtonVariant.Filled,
                    modifier = Modifier
                        .weight(1f)
                        .testTag("batch_slot_confirm_btn")
                )
            }
        }
    }
}

private fun decodeSampledBitmap(filePath: String, reqSizePx: Int): ImageBitmap? {
    val file = File(filePath)
    if (!file.isFile) return null
    return runCatching {
        val bounds = BitmapFactory.Options().apply { inJustDecodeBounds = true }
        BitmapFactory.decodeFile(filePath, bounds)
        var sample = 1
        while (bounds.outWidth / sample > reqSizePx * 2 || bounds.outHeight / sample > reqSizePx * 2) {
            sample *= 2
        }
        val opts = BitmapFactory.Options().apply { inSampleSize = sample }
        BitmapFactory.decodeFile(filePath, opts)?.asImageBitmap()
    }.getOrNull()
}
