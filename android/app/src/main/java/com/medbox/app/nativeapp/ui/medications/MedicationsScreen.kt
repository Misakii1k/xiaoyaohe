package com.medbox.app.nativeapp.ui.medications

import android.graphics.BitmapFactory
import android.content.Context
import androidx.compose.animation.Crossfade
import androidx.compose.animation.core.animateDpAsState
import androidx.compose.material.icons.rounded.CloseFullscreen
import androidx.compose.material.icons.rounded.OpenInFull
import androidx.compose.material3.HorizontalDivider
import androidx.compose.ui.platform.LocalContext
import androidx.compose.material.icons.rounded.GridView
import androidx.compose.material.icons.rounded.ViewList
import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.expandVertically
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.shrinkVertically
import androidx.compose.foundation.layout.aspectRatio
import androidx.compose.foundation.layout.heightIn
import androidx.compose.ui.draw.clip
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.material.icons.rounded.Bedtime
import androidx.compose.material.icons.rounded.LightMode
import androidx.compose.material.icons.rounded.WbSunny
import androidx.compose.material.icons.rounded.WbTwilight
import androidx.compose.foundation.Image
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import com.medbox.app.nativeapp.ui.components.MedboxStepper
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.ui.graphics.graphicsLayer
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
import androidx.compose.foundation.lazy.grid.rememberLazyGridState
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.Add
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
import androidx.compose.animation.core.Animatable
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.key
import androidx.compose.runtime.mutableIntStateOf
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
import com.medbox.app.nativeapp.ui.components.MedboxAssistantButton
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
    var focused by remember { mutableStateOf<String?>(null) }
    var action by remember { mutableStateOf("detail") }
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
        val columns = when {
            compact -> 1
            maxWidth >= 720.dp * typeScale -> 3
            else -> 2
        }

        val activeColumns = if (listMode) 1 else columns
        var anchorIndex by remember { mutableIntStateOf(0) }
        var anchorOffset by remember { mutableIntStateOf(0) }
        val reducedMotion = MedboxThemeTokens.reducedMotion
        val fadeEffects = com.medbox.app.nativeapp.ui.theme.medboxEffects<Float>()

        Column(modifier = Modifier.fillMaxSize()) {
            Row(
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.SpaceBetween,
                modifier = Modifier.fillMaxWidth().padding(horizontal = MedboxSpacing.PageHorizontal, vertical = 10.dp)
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
                    horizontalArrangement = Arrangement.spacedBy(4.dp)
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
                    MedboxAssistantButton(onOpenAssistant, Modifier.testTag("meds_topbar_ai_pill"))
                }
            }
            // Recreate the grid per column mode so items never mutate GridItemSpan inside
            // SharedTransitionLayout's lookahead pass (avoids "Place was called on a node which was placed already").
            Box(Modifier.weight(1f).fillMaxWidth()) {
                key(activeColumns) {
                    val gridState = rememberLazyGridState(
                        initialFirstVisibleItemIndex = anchorIndex,
                        initialFirstVisibleItemScrollOffset = anchorOffset
                    )
                    DisposableEffect(gridState) {
                        onDispose {
                            anchorIndex = gridState.firstVisibleItemIndex
                            anchorOffset = gridState.firstVisibleItemScrollOffset
                        }
                    }
                    val enterAlpha = remember { Animatable(if (reducedMotion) 1f else 0.72f) }
                    LaunchedEffect(activeColumns, reducedMotion) {
                        if (reducedMotion) enterAlpha.snapTo(1f)
                        else enterAlpha.animateTo(1f, fadeEffects)
                    }
                    LazyVerticalGrid(
                        state = gridState,
                        columns = GridCells.Fixed(activeColumns),
                        contentPadding = PaddingValues(
                            start = MedboxSpacing.PageHorizontal,
                            end = MedboxSpacing.PageHorizontal,
                            top = MedboxSpacing.Space2,
                            bottom = MedboxSpacing.PageBottom
                        ),
                        horizontalArrangement = Arrangement.spacedBy(MedboxSpacing.CardGap),
                        verticalArrangement = Arrangement.spacedBy(MedboxSpacing.CardGap),
                        modifier = Modifier.fillMaxSize().graphicsLayer { alpha = enterAlpha.value }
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
                        key = { it.id }
                    ) { card ->
                        MedicationGridCard(
                            card = card,
                            batchMode = state.batchMode,
                            singleColumn = activeColumns == 1,
                            onLongClick = if (state.batchMode) null else ({
                                action = "menu"
                                focused = card.id
                            }),
                            onClick = {
                                if (state.batchMode) {
                                    viewModel.toggleSelection(card.id)
                                } else {
                                    action = "detail"
                                    focused = card.id
                                }
                            },
                            modifier = medboxAnimateItem()
                                .medboxShared("med_${card.id}")
                        )
                    }
                }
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

    state.items.find { it.id == focused }?.let { card ->
        val close = { focused = null }
        val edit = { focused = null; onEditMedication(card.id) }
        when (action) {
            "delete" -> MedboxConfirmDialog(
                "移出${card.name}？", "停止提醒，保留历史。", "移出",
                onConfirm = { close(); viewModel.softDeleteMedications(listOf(card.id)) },
                onDismiss = close, isDanger = true
            )
            "stock" -> MedboxBottomSheet("补货 · ${card.name}", onDismissRequest = close) {
                var amount by remember(card.id) { mutableStateOf(0.0) }
                MedboxStepper(amount, { amount = it }, "入库量", unit = card.stockUnit,
                    allowDecimal = true, step = card.packageSize?.takeIf { it > 0 } ?: 1.0)
                MedboxButton("确认入库", { viewModel.restock(card, amount); close() },
                    enabled = amount > 0 && !state.busy, modifier = Modifier.fillMaxWidth())
            }
            else -> MedboxBottomSheet(card.name, onDismissRequest = close) {
                if (action == "detail") {
                    MedicationDetails(card, viewModel, Modifier.weight(1f, fill = false))
                }
                val controls = if (action == "detail") Modifier.padding(top = 16.dp)
                    else Modifier.verticalScroll(rememberScrollState())
                Column(controls, verticalArrangement = Arrangement.spacedBy(8.dp)) {
                    Row(horizontalArrangement = Arrangement.spacedBy(12.dp)) {
                        MedboxButton("编辑", edit, Modifier.weight(1f))
                        MedboxButton("补货", { if (card.stockUnit.isBlank()) edit() else action = "stock" },
                            Modifier.weight(1f), variant = MedboxButtonVariant.Tonal)
                    }
                    if (action == "menu") {
                        if (card.slots.isNotEmpty()) MedboxButton(if (card.reminderEnabled) "暂停提醒" else "恢复提醒",
                            { viewModel.batchSetReminderEnabled(!card.reminderEnabled, listOf(card.id)); close() },
                            Modifier.fillMaxWidth(), variant = MedboxButtonVariant.Outlined)
                        MedboxButton("移出", { action = "delete" }, Modifier.fillMaxWidth(), variant = MedboxButtonVariant.Text)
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
private fun MedicationDetails(card: MedicationCardUi, viewModel: MedicationsViewModel, modifier: Modifier) {
    val colors = MaterialTheme.colorScheme
    val type = MaterialTheme.typography
    val expired = card.stockBadgeState == MedStockBadgeState.Expired
    val image by produceState<ImageBitmap?>(null, card.photoPath) {
        value = card.photoPath?.let { withContext(Dispatchers.IO) { decodeSampledBitmap(it, 1000) } }
    }
    val history by produceState<List<com.medbox.app.nativeapp.data.entity.IntakeLogEntity>>(emptyList(), card.id) {
        value = viewModel.recentDoses(card.id)
    }
    Column(
        modifier.fillMaxWidth().verticalScroll(rememberScrollState()).testTag("med_detail_${card.id}"),
        verticalArrangement = Arrangement.spacedBy(18.dp)
    ) {
        Surface(shape = RoundedCornerShape(24.dp), color = colors.surfaceContainerLow) {
            Column(Modifier.fillMaxWidth().padding(16.dp), verticalArrangement = Arrangement.spacedBy(12.dp)) {
                image?.let { bitmap ->
                    var expanded by remember(card.id) { mutableStateOf(false) }
                    val height by animateDpAsState(
                        if (expanded) 310.dp else 140.dp, medboxSpatial(), label = "packageHeight"
                    )
                    Surface(
                        onClick = { expanded = !expanded },
                        shape = RoundedCornerShape(16.dp),
                        color = colors.surface,
                        modifier = Modifier.fillMaxWidth().testTag("med_detail_photo")
                    ) {
                        Box(Modifier.height(height), contentAlignment = Alignment.Center) {
                            Image(bitmap, card.name, Modifier.fillMaxSize().padding(6.dp), contentScale = ContentScale.Fit)
                            Surface(
                                shape = RoundedCornerShape(12.dp), color = colors.primaryContainer,
                                modifier = Modifier.align(Alignment.BottomEnd).padding(6.dp)
                            ) {
                                Icon(
                                    if (expanded) Icons.Rounded.CloseFullscreen else Icons.Rounded.OpenInFull,
                                    if (expanded) "收起药盒" else "放大药盒",
                                    Modifier.padding(7.dp).size(16.dp), tint = colors.onPrimaryContainer
                                )
                            }
                        }
                    }
                }
                Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(12.dp)) {
                    if (card.photoPath == null) {
                        Image(
                            androidx.compose.ui.res.painterResource(com.medbox.app.R.drawable.med_bottle_3d),
                            contentDescription = null, modifier = Modifier.size(58.dp)
                        )
                    }
                    Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(4.dp)) {
                        if (expired) Text("已过期", style = type.titleMedium, color = colors.error)
                        Text(card.doseLabel, style = type.headlineSmall, color = if (expired) colors.onSurfaceVariant else colors.primary)
                        if (card.dosageText.isNotBlank() && card.dosageText != card.doseLabel) {
                            Text(card.dosageText, style = type.bodyMedium, color = colors.onSurfaceVariant)
                        }
                    }
                }
                FlowRow(
                    horizontalArrangement = Arrangement.spacedBy(6.dp),
                    verticalArrangement = Arrangement.spacedBy(6.dp),
                    itemVerticalAlignment = Alignment.CenterVertically
                ) {
                    Icon(
                        if (card.reminderEnabled) Icons.Rounded.NotificationsActive else Icons.Rounded.NotificationsOff,
                        contentDescription = "提醒", tint = colors.onSurfaceVariant, modifier = Modifier.size(18.dp)
                    )
                    if (!card.reminderEnabled || card.slotLabels.isEmpty()) {
                        Text(if (card.slots.isEmpty()) "无定时提醒" else "提醒已关", style = type.bodyMedium, color = colors.onSurfaceVariant)
                    } else {
                        card.slots.zip(card.slotLabels).sortedBy { slotOrder[it.first] ?: Int.MAX_VALUE }.forEach { (_, label) ->
                            Surface(shape = RoundedCornerShape(12.dp), color = colors.primaryContainer) {
                                Text(label, Modifier.padding(horizontal = 10.dp, vertical = 5.dp),
                                    style = type.labelLarge, color = colors.onPrimaryContainer)
                            }
                        }
                    }
                }
            }
        }
        if (card.stockSummary != null || !card.expiryLocalDate.isNullOrBlank()) {
            FlowRow(
                horizontalArrangement = Arrangement.spacedBy(22.dp),
                verticalArrangement = Arrangement.spacedBy(10.dp),
                modifier = Modifier.fillMaxWidth().padding(horizontal = 4.dp)
            ) {
                if (card.stockSummary != null && !expired) {
                    Column(verticalArrangement = Arrangement.spacedBy(5.dp)) {
                        Text("库存", style = type.labelMedium, color = colors.onSurfaceVariant)
                        val low = card.stockBadgeState == MedStockBadgeState.Low || card.stockBadgeState == MedStockBadgeState.Empty
                        Text(card.stockSummary.removePrefix("余 "), style = type.titleLarge,
                            color = if (low) colors.error else colors.onSurface)
                        if (card.stockBadgeState == MedStockBadgeState.Low) {
                            Text("库存不足", style = type.labelMedium, color = colors.error)
                        }
                    }
                }
                card.daysLeft?.let { days ->
                    Column(verticalArrangement = Arrangement.spacedBy(5.dp)) {
                        Text("预计可用", style = type.labelMedium, color = colors.onSurfaceVariant)
                        Text(if (days == 0) "不足 1 天" else "$days 天", style = type.titleLarge)
                    }
                }
                card.expiryLocalDate?.takeIf { it.isNotBlank() }?.let { date ->
                    val soon = card.stockBadgeState == MedStockBadgeState.Expiring
                    Column(verticalArrangement = Arrangement.spacedBy(5.dp)) {
                        Text(if (soon) "即将到期" else "有效期至", style = type.labelMedium, color = colors.onSurfaceVariant)
                        Text(date, style = type.titleMedium, color = if (expired || soon) colors.error else colors.onSurface)
                    }
                }
            }
        }
        if (card.instructions.isNotBlank()) {
            Column(Modifier.padding(horizontal = 4.dp), verticalArrangement = Arrangement.spacedBy(6.dp)) {
                Text("备注", style = type.labelMedium, color = colors.onSurfaceVariant)
                Text(card.instructions, style = type.bodyMedium)
            }
        }
        if (history.isNotEmpty()) {
            val format = remember { java.time.format.DateTimeFormatter.ofPattern("M月d日") }
            val clock = remember { java.time.format.DateTimeFormatter.ofPattern("HH:mm") }
            Column(Modifier.padding(horizontal = 4.dp)) {
                HorizontalDivider(color = colors.outlineVariant)
                Text("最近用药", Modifier.padding(top = 16.dp, bottom = 6.dp), style = type.titleMedium)
                history.forEach { log ->
                    val at = java.time.Instant.ofEpochMilli(log.actedAt ?: log.dueAt).atZone(java.time.ZoneId.systemDefault())
                    val status = when (log.status) {
                        "taken" -> "已服"
                        "skipped" -> "跳过"
                        "missed" -> "漏服"
                        else -> "待核对"
                    }
                    val tint = when (log.status) {
                        "taken" -> colors.primary
                        "missed" -> colors.error
                        else -> colors.onSurfaceVariant
                    }
                    Row(
                        Modifier.fillMaxWidth().padding(vertical = 9.dp),
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(10.dp)
                    ) {
                        Surface(Modifier.size(7.dp), shape = RoundedCornerShape(4.dp), color = tint) {}
                        Text(at.format(format), Modifier.weight(1f), style = type.bodyMedium)
                        Text(at.format(clock), Modifier.weight(1f), style = type.bodyMedium, color = colors.onSurfaceVariant)
                        Text(status, style = type.labelLarge, color = tint)
                    }
                }
            }
        }
    }
}

@OptIn(ExperimentalLayoutApi::class, androidx.compose.animation.ExperimentalSharedTransitionApi::class)
@Composable
private fun MedicationGridCard(
    card: MedicationCardUi,
    batchMode: Boolean,
    singleColumn: Boolean,
    onLongClick: (() -> Unit)?,
    onClick: () -> Unit,
    modifier: Modifier = Modifier
) {
    val photoBitmap by androidx.compose.runtime.key(card.photoPath) {
        produceState<ImageBitmap?>(initialValue = null, card.photoPath) {
            value = card.photoPath?.let { path ->
                withContext(Dispatchers.IO) { decodeSampledBitmap(path, reqSizePx = 280) }
            }
        }
    }
    val times = remember(card.slots, card.slotLabels, card.isDailyActive) {
        if (card.isDailyActive) card.slots.zip(card.slotLabels)
            .sortedBy { (slot, _) -> slotOrder[slot] ?: Int.MAX_VALUE }
        else emptyList()
    }
    val standard = times.filter { it.first in slotOrder }
    val additional = times.filter { it.first !in slotOrder || it.second != defaultSlotNames[it.first] }
    val days = card.daysLeft?.let { if (it == 0) "不足 1 天" else "约 $it 天" }
    val warning = when (card.stockBadgeState) {
        MedStockBadgeState.Low -> "不足"
        MedStockBadgeState.Expiring -> "临期"
        else -> null
    }
    val selected = batchMode && card.selected
    MedboxSelectableCard(
        selected = selected,
        onClick = onClick,
        onLongClick = onLongClick,
        contentDescriptionText = buildString {
            append(card.name)
            if (card.dosageText.isNotBlank()) append("，").append(card.dosageText)
            append("，").append(card.doseLabel)
            append("，").append(times.joinToString("、") { it.second }.ifBlank { "无定时提醒" })
            if (warning != null) append("，").append(warning)
            if (card.stockSummary != null) append("，").append(card.stockSummary)
            if (days != null) append("，").append(days)
            if (batchMode) append(if (selected) "，已选中" else "，未选中")
        },
        modifier = modifier.fillMaxWidth().testTag("med_card_${card.id}")
    ) {
        val tilt by animateFloatAsState(
            targetValue = if (selected) -5f else 0f,
            animationSpec = medboxSpatial(),
            label = "medication_selection"
        )
        val mark = MaterialTheme.typography.labelSmall
        val glyphWidth = with(LocalDensity.current) { mark.fontSize.toDp() }
        val markHeight = with(LocalDensity.current) { maxOf(13.dp, mark.lineHeight.toDp()) + 5.dp }
        val scale = (glyphWidth / 12.dp).coerceAtLeast(1f)
        BoxWithConstraints(Modifier.fillMaxWidth()) {
            val horizontal = singleColumn && maxWidth >= 212.dp * scale
            val fullLabels = maxWidth >= 132.dp * scale
            val railWidth = if (standard.isEmpty()) 0.dp else
                32.dp + glyphWidth * (if (fullLabels) 2 else 1)
            val photoSize = if (horizontal) 66.dp else 76.dp
            val headerHeight = maxOf(photoSize, markHeight * standard.size)
            val photoWidth = if (horizontal) photoSize else (maxWidth - railWidth).coerceAtLeast(1.dp)

            Box(
                contentAlignment = Alignment.Center,
                modifier = Modifier.align(if (horizontal) Alignment.CenterStart else Alignment.TopStart)
                    .size(photoWidth, headerHeight)
            ) {
                val bitmap = photoBitmap
                if (bitmap == null) {
                    Image(
                        painter = androidx.compose.ui.res.painterResource(com.medbox.app.R.drawable.med_bottle_3d),
                        contentDescription = null,
                        modifier = Modifier.size(photoSize).graphicsLayer { rotationZ = tilt }
                    )
                } else {
                    // Clip to the actual package photograph. No colored side bars or cropping of the label.
                    Image(
                        bitmap = bitmap,
                        contentDescription = null,
                        contentScale = ContentScale.Fit,
                        modifier = Modifier.graphicsLayer { rotationZ = tilt }
                            .clip(RoundedCornerShape(10.dp))
                            .aspectRatio(bitmap.width.toFloat() / bitmap.height)
                    )
                }
            }
            if (standard.isNotEmpty()) {
                Column(
                    verticalArrangement = Arrangement.spacedBy(2.dp, Alignment.CenterVertically),
                    modifier = Modifier.align(if (horizontal) Alignment.CenterEnd else Alignment.TopEnd)
                        .heightIn(min = headerHeight)
                ) {
                    standard.forEach { (slot, label) -> MedicationTimeMark(slot, label, fullLabels) }
                }
            }
            Column(
                verticalArrangement = Arrangement.spacedBy(4.dp),
                modifier = Modifier.align(if (horizontal) Alignment.CenterStart else Alignment.TopStart)
                    .padding(
                        start = if (horizontal) photoSize + 14.dp else 0.dp,
                        top = if (horizontal) 0.dp else headerHeight + 10.dp,
                        end = if (horizontal) railWidth else 0.dp
                    ).fillMaxWidth()
            ) {
                Text(
                    text = card.name,
                    style = MaterialTheme.typography.titleSmall,
                    fontWeight = FontWeight.Bold,
                    color = MaterialTheme.colorScheme.onSurface
                )
                Text(
                    text = listOf(card.dosageText, card.doseLabel)
                        .filter { it.isNotBlank() }.distinct().joinToString(" · "),
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant
                )
                if (!card.isDailyActive || additional.isNotEmpty()) {
                    Text(
                        text = if (card.isDailyActive) additional.joinToString(" · ") { it.second }
                            else "无定时提醒",
                        style = MaterialTheme.typography.labelMedium,
                        color = MaterialTheme.colorScheme.onSurfaceVariant
                    )
                }
                if (card.stockSummary != null) {
                    val tone = when (card.stockBadgeState) {
                        MedStockBadgeState.Expired, MedStockBadgeState.Empty -> MedboxStatusTone.Danger
                        MedStockBadgeState.Low, MedStockBadgeState.Expiring -> MedboxStatusTone.Warn
                        MedStockBadgeState.Ok -> MedboxStatusTone.Ok
                        MedStockBadgeState.None -> MedboxStatusTone.Muted
                    }
                    FlowRow(
                        horizontalArrangement = Arrangement.spacedBy(6.dp),
                        verticalArrangement = Arrangement.spacedBy(2.dp),
                        itemVerticalAlignment = Alignment.CenterVertically,
                        modifier = Modifier.fillMaxWidth()
                    ) {
                        if (warning != null) MedboxStatusBadge(label = warning, tone = tone)
                        if (tone == MedboxStatusTone.Danger) {
                            MedboxStatusBadge(label = card.stockSummary, tone = tone)
                        } else {
                            Text(
                                text = card.stockSummary,
                                style = MaterialTheme.typography.labelLarge,
                                fontWeight = FontWeight.SemiBold,
                                color = MaterialTheme.colorScheme.primary
                            )
                        }
                        if (days != null) {
                            Text(
                                text = days,
                                style = MaterialTheme.typography.labelMedium,
                                color = MaterialTheme.colorScheme.onSurfaceVariant
                            )
                        }
                    }
                }
            }
        }
    }
}

private val defaultSlotNames = mapOf("morning" to "早上", "noon" to "中午", "evening" to "晚上", "bedtime" to "睡前")
private val slotOrder = defaultSlotNames.keys.withIndex().associate { it.value to it.index }

@Composable
private fun MedicationTimeMark(slot: String, label: String, fullLabel: Boolean) {
    val colors = MedboxThemeTokens.extendedColors
    val (palette, icon, shortLabel) = when (slot) {
        "morning" -> Triple(colors.morning, Icons.Rounded.WbSunny, "早")
        "noon" -> Triple(colors.noon, Icons.Rounded.LightMode, "中")
        "evening" -> Triple(colors.evening, Icons.Rounded.WbTwilight, "晚")
        else -> Triple(colors.bedtime, Icons.Rounded.Bedtime, "睡")
    }
    Surface(shape = RoundedCornerShape(7.dp), color = palette.bg, contentColor = palette.fg) {
        Row(
            horizontalArrangement = Arrangement.spacedBy(3.dp),
            verticalAlignment = Alignment.CenterVertically,
            modifier = Modifier.padding(horizontal = 5.dp, vertical = 1.dp)
        ) {
            Icon(icon, contentDescription = label, modifier = Modifier.size(13.dp))
            Text(
                if (fullLabel) defaultSlotNames.getValue(slot) else shortLabel,
                style = MaterialTheme.typography.labelSmall,
                maxLines = 1,
                softWrap = false
            )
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
