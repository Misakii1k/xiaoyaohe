package com.medbox.app.nativeapp.ui.inventory

import android.graphics.BitmapFactory
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.material3.LinearProgressIndicator
import com.medbox.app.nativeapp.ui.theme.medboxEffects
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.Image
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.Add
import androidx.compose.material.icons.rounded.AutoAwesome
import androidx.compose.material.icons.rounded.Close
import androidx.compose.material.icons.rounded.History
import androidx.compose.material.icons.rounded.Inventory2
import androidx.compose.material.icons.rounded.PlaylistAdd
import androidx.compose.material.icons.rounded.ReceiptLong
import androidx.compose.material.icons.rounded.SaveAlt
import androidx.compose.material.icons.rounded.Search
import androidx.compose.material.icons.rounded.Share
import androidx.compose.material.icons.rounded.Undo
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.OutlinedTextFieldDefaults
import androidx.compose.material3.SnackbarHostState
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateMapOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.medbox.app.nativeapp.data.preferences.InventoryDeductionMode
import com.medbox.app.nativeapp.domain.inventory.RestockPlan
import com.medbox.app.nativeapp.domain.inventory.RestockReceiptRenderer
import com.medbox.app.nativeapp.domain.inventory.StockHealthStatus
import com.medbox.app.nativeapp.platform.media.NativeImageSaver
import com.medbox.app.nativeapp.ui.components.MedboxBottomSheet
import com.medbox.app.nativeapp.ui.components.MedboxButton
import com.medbox.app.nativeapp.ui.components.MedboxButtonVariant
import com.medbox.app.nativeapp.ui.components.MedboxEmptyState
import com.medbox.app.nativeapp.ui.components.MedboxIconButton
import com.medbox.app.nativeapp.ui.components.MedboxSegmentOption
import com.medbox.app.nativeapp.ui.components.MedboxSegmentedControl
import com.medbox.app.nativeapp.ui.components.MedboxSlotChip
import com.medbox.app.nativeapp.ui.components.MedboxSlotKind
import com.medbox.app.nativeapp.ui.components.MedboxSnackbarVisuals
import com.medbox.app.nativeapp.ui.components.MedboxStatusBadge
import com.medbox.app.nativeapp.ui.components.MedboxStatusTone
import com.medbox.app.nativeapp.ui.components.MedboxStepper
import com.medbox.app.nativeapp.ui.components.MedboxTopbarPill
import com.medbox.app.nativeapp.ui.theme.MedboxElevation
import com.medbox.app.nativeapp.ui.theme.MedboxShapes
import com.medbox.app.nativeapp.ui.theme.MedboxSpacing
import com.medbox.app.nativeapp.ui.theme.medboxAnimateItem
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.collectLatest
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

@OptIn(ExperimentalLayoutApi::class)
@Composable
fun InventoryScreen(
    viewModel: InventoryViewModel,
    snackbarHostState: SnackbarHostState,
    onAddMedication: () -> Unit,
    onOpenAssistant: () -> Unit,
    modifier: Modifier = Modifier
) {
    val state by viewModel.uiState.collectAsStateWithLifecycle()
    val context = LocalContext.current
    val scope = rememberCoroutineScope()

    var adjustCard by remember { mutableStateOf<InventoryMedCardUi?>(null) }
    var showAuditLogSheet by remember { mutableStateOf(false) }
    var showBatchRestockSheet by remember { mutableStateOf(false) }
    var showRestockReceiptSheet by remember { mutableStateOf(false) }

    LaunchedEffect(viewModel) {
        viewModel.events.collectLatest { event ->
            when (event) {
                is InventoryEvent.ShowMessage -> {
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
            bottom = 96.dp
        ),
        verticalArrangement = Arrangement.spacedBy(MedboxSpacing.Space4),
        modifier = modifier
            .fillMaxSize()
            .testTag("inventory_screen")
    ) {
        item(key = "inv_header") {
            Row(
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.SpaceBetween,
                modifier = Modifier.fillMaxWidth()
            ) {
                Column(modifier = Modifier.weight(1f)) {
                    Text(
                        text = "库存",
                        style = MaterialTheme.typography.headlineLarge,
                        modifier = Modifier
                            .testTag("inventory_heading")
                            .semantics { heading() }
                    )
                }
                if (state.totalMedCount > 0) {
                    MedboxIconButton(
                        icon = Icons.Rounded.History,
                        contentDescriptionText = "库存记录与撤销",
                        onClick = { showAuditLogSheet = true },
                        modifier = Modifier.testTag("inventory_audit_log_btn")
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

        if (!state.loading && state.totalMedCount == 0) {
            item(key = "inv_empty_db") {
                MedboxEmptyState(
                    illustration = com.medbox.app.R.drawable.inventory_health_shield,
                    title = "暂无库存",
                    description = "记录剩余药量，提前安排补货。",
                    icon = Icons.Rounded.Inventory2,
                    primaryActionLabel = "添加药品",
                    onPrimaryAction = onAddMedication,
                    modifier = medboxAnimateItem()
                        .testTag("inventory_empty_state")
                )
            }
        } else if (!state.loading) {
            // Inventory health overview card
            item(key = "inv_overview_hero") {
                Surface(
                    shape = MedboxShapes.extraLarge,
                    color = MaterialTheme.colorScheme.primaryContainer,
                    contentColor = MaterialTheme.colorScheme.onPrimaryContainer,
                    modifier = Modifier.fillMaxWidth().testTag("inventory_overview_card")
                ) {
                    Column(modifier = Modifier.fillMaxWidth()) {
                        com.medbox.app.nativeapp.ui.components.MedboxEnergyAccentBar(
                            colors = com.medbox.app.nativeapp.ui.theme.MedboxAccents.inventoryGradient,
                            height = 4.dp
                        )
                        Column(
                            verticalArrangement = Arrangement.spacedBy(MedboxSpacing.Space3),
                            modifier = Modifier.padding(MedboxSpacing.Space4)
                        ) {
                            FlowRow(
                                horizontalArrangement = Arrangement.spacedBy(MedboxSpacing.Space2),
                                verticalArrangement = Arrangement.spacedBy(MedboxSpacing.Space1)
                            ) {
                                Text(
                                    text = "已录入 ${state.trackedCount} / ${state.totalMedCount} 种",
                                    style = MaterialTheme.typography.titleLarge
                                )
                                MedboxStatusBadge(
                                    label = if (state.deductionMode == InventoryDeductionMode.Sort) "分药后扣" else "服药后扣",
                                    tone = MedboxStatusTone.Info
                                )
                            }
                            com.medbox.app.nativeapp.ui.components.MedboxWavyLinearProgress(
                                progress = state.trackedCount.toFloat() / state.totalMedCount.coerceAtLeast(1),
                                colors = com.medbox.app.nativeapp.ui.theme.MedboxAccents.inventoryGradient,
                                trackColor = MaterialTheme.colorScheme.surface
                            )
                            Text(
                                text = "低库存 ${state.lowOrEmptyCount} 种 · 临期或过期 ${state.expiringOrExpiredCount} 种",
                                style = MaterialTheme.typography.bodyMedium
                            )
                            FlowRow(
                                horizontalArrangement = Arrangement.spacedBy(MedboxSpacing.Space2),
                                verticalArrangement = Arrangement.spacedBy(MedboxSpacing.Space2)
                            ) {
                                MedboxButton(
                                    text = "购药单",
                                    onClick = { showRestockReceiptSheet = true },
                                    variant = MedboxButtonVariant.Filled,
                                    leadingIcon = Icons.Rounded.ReceiptLong,
                                    modifier = Modifier.testTag("inventory_restock_plan_btn")
                                )
                                MedboxButton(
                                    text = "批量补货",
                                    onClick = { showBatchRestockSheet = true },
                                    variant = MedboxButtonVariant.Tonal,
                                    leadingIcon = Icons.Rounded.PlaylistAdd,
                                    modifier = Modifier.testTag("inventory_batch_restock_btn")
                                )
                            }
                        }
                    }
                }
            }

            // Search input
            item(key = "inv_search") {
                OutlinedTextField(
                    value = state.searchQuery,
                    onValueChange = viewModel::updateSearch,
                    placeholder = { Text("搜索药品") },
                    leadingIcon = { Icon(Icons.Rounded.Search, contentDescription = null) },
                    trailingIcon = if (state.searchQuery.isNotEmpty()) {
                        {
                            MedboxIconButton(
                                icon = Icons.Rounded.Close,
                                contentDescriptionText = "清空搜索",
                                onClick = { viewModel.updateSearch("") }
                            )
                        }
                    } else null,
                    singleLine = true,
                    shape = com.medbox.app.nativeapp.ui.theme.MedboxPillShape,
                    colors = com.medbox.app.nativeapp.ui.components.medboxExpressiveFieldColors(),
                    modifier = medboxAnimateItem()
                        .fillMaxWidth()
                )
            }

            // 5-state filter segmented control (M3 Expressive morphing connected group)
            item(key = "inv_filters") {
                MedboxSegmentedControl(
                    options = InventoryFilterTab.entries.map { tab ->
                        MedboxSegmentOption(
                            value = tab,
                            label = when (tab) {
                                InventoryFilterTab.Empty -> "耗尽"
                                InventoryFilterTab.Unset -> "未设"
                                else -> tab.label
                            }
                        )
                    },
                    selectedValue = state.filterTab,
                    onSelect = viewModel::selectFilter,
                    itemTagPrefix = "inv_filter",
                    modifier = medboxAnimateItem().fillMaxWidth()
                )
            }

            if (state.items.isEmpty()) {
                item(key = "inv_empty_filter") {
                    MedboxEmptyState(
                        title = "没有匹配的药品",
                        description = "试试其他药名或分类。",
                        icon = Icons.Rounded.Inventory2,
                        primaryActionLabel = "查看全部",
                        onPrimaryAction = {
                            viewModel.updateSearch("")
                            viewModel.selectFilter(InventoryFilterTab.All)
                        },
                        modifier = medboxAnimateItem()
                    )
                }
            } else {
                items(state.items.size, key = { idx -> state.items[idx].medId }) { idx ->
                    val card = state.items[idx]
                    InventoryMedCard(
                        card = card,
                        shape = com.medbox.app.nativeapp.ui.components.medboxExpressiveItemShape(idx, state.items.size),
                        onAdjust = { adjustCard = card },
                        modifier = medboxAnimateItem()
                    )
                }
            }
        }
    }

    val activeAdjust = adjustCard
    if (activeAdjust != null) {
        StockAdjustBottomSheet(
            card = activeAdjust,
            onApply = { action, amount, note ->
                viewModel.adjustStock(activeAdjust.medId, action, amount, activeAdjust.unit, note)
                adjustCard = null
            },
            onDismiss = { adjustCard = null }
        )
    }

    if (showAuditLogSheet) {
        InventoryAuditLogSheet(
            operations = state.recentOperations,
            onUndo = viewModel::undoOperation,
            onDismiss = { showAuditLogSheet = false }
        )
    }

    if (showBatchRestockSheet) {
        BatchRestockSheet(
            cards = state.items,
            onConfirm = { entries ->
                viewModel.batchRestock(entries)
                showBatchRestockSheet = false
            },
            onDismiss = { showBatchRestockSheet = false }
        )
    }

    val plan = state.restockPlan
    if (showRestockReceiptSheet && plan != null) {
        RestockReceiptSheet(
            plan = plan,
            targetDays = state.restockTargetDays,
            onSelectDays = viewModel::selectRestockTargetDays,
            onSaveGallery = { pngBytes ->
                scope.launch {
                    val res = withContext(Dispatchers.IO) {
                        NativeImageSaver.savePngToGallery(context, pngBytes, "小药盒-购药对账单-${plan.today}.png")
                    }
                    val msg = if (res.isSuccess) "购药对账单已保存到系统相册「小药盒」" else "保存失败：${res.exceptionOrNull()?.message}"
                    snackbarHostState.showSnackbar(MedboxSnackbarVisuals(message = msg))
                }
            },
            onShare = { pngBytes ->
                scope.launch {
                    val res = withContext(Dispatchers.IO) {
                        NativeImageSaver.sharePng(context, pngBytes, "小药盒-购药对账单-${plan.today}.png")
                    }
                    if (res.isFailure) {
                        snackbarHostState.showSnackbar(MedboxSnackbarVisuals(message = "分享失败：${res.exceptionOrNull()?.message}"))
                    }
                }
            },
            onDismiss = { showRestockReceiptSheet = false }
        )
    }
}

@OptIn(ExperimentalLayoutApi::class)
@Composable
private fun InventoryMedCard(
    card: InventoryMedCardUi,
    shape: androidx.compose.ui.graphics.Shape = MedboxShapes.large,
    onAdjust: () -> Unit,
    modifier: Modifier = Modifier
) {
    val tone = when (card.status) {
        StockHealthStatus.Expired, StockHealthStatus.Empty -> MedboxStatusTone.Danger
        StockHealthStatus.Low, StockHealthStatus.DaysLow, StockHealthStatus.Expiring, StockHealthStatus.Shortfall -> MedboxStatusTone.Warn
        StockHealthStatus.Ok -> MedboxStatusTone.Ok
        StockHealthStatus.Unset -> MedboxStatusTone.Muted
    }
    val interactionSource = remember { MutableInteractionSource() }
    Surface(
        onClick = onAdjust,
        shape = shape,
        color = MaterialTheme.colorScheme.surface,
        interactionSource = interactionSource,
        modifier = modifier
            .fillMaxWidth()
            .testTag("inventory_card_${card.medId}")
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
                MedboxIconButton(
                    icon = Icons.Rounded.Add,
                    contentDescriptionText = "补货或盘点 ${card.medName}",
                    onClick = onAdjust,
                    tint = MaterialTheme.colorScheme.primary,
                    modifier = Modifier.testTag("inventory_adjust_btn_${card.medId}")
                )
            }
            if (card.dosageText.isNotBlank()) {
                Text(card.dosageText, style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant)
            }
            FlowRow(
                horizontalArrangement = Arrangement.spacedBy(MedboxSpacing.Space2),
                verticalArrangement = Arrangement.spacedBy(MedboxSpacing.Space1)
            ) {
                MedboxStatusBadge(label = card.statusLabel, tone = tone)
                if (card.remaining != null) {
                    Text(
                        text = if (card.status == StockHealthStatus.Empty) "0${card.unit}" else card.stockSummaryText,
                        style = MaterialTheme.typography.titleSmall
                    )
                }
            }
            FlowRow(
                horizontalArrangement = Arrangement.spacedBy(MedboxSpacing.Space2),
                verticalArrangement = Arrangement.spacedBy(MedboxSpacing.Space1)
            ) {
                if (!card.expiryLocalDate.isNullOrBlank()) {
                    MedboxStatusBadge("效期至 ${card.expiryLocalDate}", MedboxStatusTone.Muted)
                }
                if (card.dailyConsumption > 0.0) {
                    val dailyStr = if (card.dailyConsumption % 1.0 == 0.0) card.dailyConsumption.toInt().toString() else card.dailyConsumption.toString()
                    MedboxStatusBadge("日均 $dailyStr${card.unit}", MedboxStatusTone.Muted)
                }
            }
        }
    }
}

@Composable
private fun StockAdjustBottomSheet(
    card: InventoryMedCardUi,
    onApply: (action: String, amount: Double, note: String?) -> Unit,
    onDismiss: () -> Unit
) {
    var action by remember { mutableStateOf("add") }
    var amount by remember {
        mutableStateOf(
            if (action == "add") (card.packageQuantity ?: 10.0) else (card.remaining ?: 0.0)
        )
    }
    var note by remember { mutableStateOf("") }

    MedboxBottomSheet(title = "调整库存", onDismissRequest = onDismiss) {
        Column(
            verticalArrangement = Arrangement.spacedBy(MedboxSpacing.Space3),
            modifier = Modifier.verticalScroll(rememberScrollState())
        ) {
            Text(card.medName, style = MaterialTheme.typography.titleMedium)
            Text(card.stockSummaryText, style = MaterialTheme.typography.bodyMedium)
            MedboxSegmentedControl(
                options = listOf(
                    MedboxSegmentOption("add", "补货"),
                    MedboxSegmentOption("set", "盘点"),
                    MedboxSegmentOption("deduct", "扣减")
                ),
                selectedValue = action,
                onSelect = { next ->
                    action = next
                    amount = when (next) {
                        "add" -> card.packageQuantity ?: 10.0
                        "set" -> card.remaining ?: 0.0
                        else -> 1.0
                    }
                },
                itemTagPrefix = "inv_adjust_mode"
            )
            MedboxStepper(
                value = amount,
                onValueChange = { amount = it },
                label = when (action) {
                    "add" -> "补货数量"
                    "set" -> "实际余量"
                    else -> "扣减数量"
                },
                minValue = 0.0,
                maxValue = 9999.0,
                step = 1.0,
                unit = card.unit,
                allowDecimal = true,
                minusTag = "inv_adjust_minus",
                plusTag = "inv_adjust_plus",
                valueTag = "inv_adjust_value"
            )
            OutlinedTextField(
                value = note,
                onValueChange = { note = it },
                label = { Text("备注（选填）") },
                placeholder = { Text("如：新买一盒") },
                shape = androidx.compose.foundation.shape.RoundedCornerShape(18.dp),
                colors = com.medbox.app.nativeapp.ui.components.medboxExpressiveFieldColors(),
                modifier = Modifier.fillMaxWidth()
            )
            Row(
                horizontalArrangement = Arrangement.spacedBy(MedboxSpacing.Space2),
                modifier = Modifier.fillMaxWidth()
            ) {
                MedboxButton(
                    text = "标记用完",
                    onClick = { onApply("mark_empty", 0.0, "手动标记用完") },
                    variant = MedboxButtonVariant.Outlined,
                    modifier = Modifier.weight(1f)
                )
                MedboxButton(
                    text = "保存",
                    onClick = { onApply(action, amount, note) },
                    variant = MedboxButtonVariant.Filled,
                    modifier = Modifier
                        .weight(1f)
                        .testTag("inv_adjust_confirm_btn")
                )
            }
        }
    }
}

@Composable
private fun InventoryAuditLogSheet(
    operations: List<InventoryOperationRowUi>,
    onUndo: (String) -> Unit,
    onDismiss: () -> Unit
) {
    MedboxBottomSheet(title = "库存记录", onDismissRequest = onDismiss) {
        if (operations.isEmpty()) {
            Text(
                text = "暂无记录",
                style = MaterialTheme.typography.bodyMedium,
                color = MaterialTheme.colorScheme.onSurfaceVariant
            )
        } else {
            Column(
                verticalArrangement = Arrangement.spacedBy(3.dp),
                modifier = Modifier
                    .fillMaxWidth()
                    .heightIn(max = 420.dp)
                    .verticalScroll(rememberScrollState())
            ) {
                operations.forEachIndexed { idx, op ->
                    Surface(
                        shape = com.medbox.app.nativeapp.ui.components.medboxExpressiveItemShape(idx, operations.size),
                        color = MaterialTheme.colorScheme.surfaceContainerLow,
                        modifier = Modifier
                            .fillMaxWidth()
                            .testTag("inv_audit_row_${op.id}")
                    ) {
                        Row(
                            verticalAlignment = Alignment.CenterVertically,
                            horizontalArrangement = Arrangement.SpaceBetween,
                            modifier = Modifier
                                .fillMaxWidth()
                                .padding(MedboxSpacing.Space3)
                        ) {
                            Column(modifier = Modifier.weight(1f)) {
                                Text(text = "${op.medName} · ${op.actionLabel}", style = MaterialTheme.typography.titleSmall)
                                Text(
                                    text = "${op.sourceLabel} · ${op.balanceTransition} (${op.deltaText})",
                                    style = MaterialTheme.typography.bodySmall,
                                    color = MaterialTheme.colorScheme.onSurfaceVariant
                                )
                                if (!op.note.isNullOrBlank()) {
                                    Text(
                                        text = op.note,
                                        style = MaterialTheme.typography.bodySmall,
                                        color = MaterialTheme.colorScheme.onSurfaceVariant
                                    )
                                }
                            }
                            if (op.canUndo) {
                                MedboxButton(
                                    text = "撤销",
                                    onClick = { onUndo(op.id) },
                                    variant = MedboxButtonVariant.Tonal,
                                    leadingIcon = Icons.Rounded.Undo,
                                    modifier = Modifier.testTag("inv_audit_undo_${op.id}")
                                )
                            }
                        }
                    }
                }
            }
        }
    }
}

@Composable
private fun BatchRestockSheet(
    cards: List<InventoryMedCardUi>,
    onConfirm: (List<Pair<String, Double>>) -> Unit,
    onDismiss: () -> Unit
) {
    val quantities = remember(cards) {
        mutableStateMapOf<String, Double>().apply {
            cards.forEach { c ->
                put(c.medId, if (c.status != StockHealthStatus.Ok) (c.packageQuantity ?: 10.0) else 0.0)
            }
        }
    }
    MedboxBottomSheet(title = "批量补货", onDismissRequest = onDismiss) {
        Column(
            verticalArrangement = Arrangement.spacedBy(MedboxSpacing.Space3),
            modifier = Modifier
                .fillMaxWidth()
                .weight(1f, fill = false)
                .verticalScroll(rememberScrollState())
        ) {
            cards.forEach { c ->
                MedboxStepper(
                    value = quantities[c.medId] ?: 0.0,
                    onValueChange = { quantities[c.medId] = it },
                    label = "${c.medName} · ${c.stockSummaryText}",
                    minValue = 0.0,
                    maxValue = 9999.0,
                    step = c.packageQuantity ?: 1.0,
                    unit = c.unit,
                    allowDecimal = true
                )
            }
        }
        Spacer(modifier = Modifier.height(MedboxSpacing.Space3))
        MedboxButton(
            text = "确认入库",
            onClick = {
                val selected = quantities.entries.filter { it.value > 0.0 }.map { it.key to it.value }
                onConfirm(selected)
            },
            modifier = Modifier
                .fillMaxWidth()
                .testTag("inv_batch_restock_confirm_btn")
        )
    }
}

@Composable
private fun RestockReceiptSheet(
    plan: RestockPlan,
    targetDays: Int,
    onSelectDays: (Int) -> Unit,
    onSaveGallery: (ByteArray) -> Unit,
    onShare: (ByteArray) -> Unit,
    onDismiss: () -> Unit
) {
    val pngBytes = remember(plan) { RestockReceiptRenderer.renderRestockReceiptPng(plan) }
    val previewBmp = remember(pngBytes) {
        BitmapFactory.decodeByteArray(pngBytes, 0, pngBytes.size)?.asImageBitmap()
    }

    MedboxBottomSheet(title = "购药对账单", onDismissRequest = onDismiss) {
        Column(
            verticalArrangement = Arrangement.spacedBy(MedboxSpacing.Space3),
            modifier = Modifier
                .fillMaxWidth()
                .heightIn(max = 520.dp)
                .verticalScroll(rememberScrollState())
        ) {
            MedboxSegmentedControl(
                options = listOf(14, 30, 60, 90).map { MedboxSegmentOption(it, "${it}天") },
                selectedValue = targetDays,
                onSelect = onSelectDays,
                itemTagPrefix = "restock_days"
            )
            if (previewBmp != null) {
                Surface(
                    shape = androidx.compose.foundation.shape.RoundedCornerShape(20.dp),
                    color = MaterialTheme.colorScheme.surfaceContainerLow,
                    modifier = Modifier.fillMaxWidth()
                ) {
                    Image(
                        bitmap = previewBmp,
                        contentDescription = "购药对账单小票预览",
                        contentScale = ContentScale.FillWidth,
                        modifier = Modifier
                            .fillMaxWidth()
                            .clip(MedboxShapes.medium)
                            .testTag("restock_receipt_preview")
                    )
                }
            }
            Row(
                horizontalArrangement = Arrangement.spacedBy(MedboxSpacing.Space3),
                modifier = Modifier.fillMaxWidth()
            ) {
                MedboxButton(
                    text = "保存",
                    onClick = { onSaveGallery(pngBytes) },
                    variant = MedboxButtonVariant.Tonal,
                    leadingIcon = Icons.Rounded.SaveAlt,
                    modifier = Modifier
                        .weight(1f)
                        .testTag("restock_save_gallery_btn")
                )
                MedboxButton(
                    text = "分享",
                    onClick = { onShare(pngBytes) },
                    variant = MedboxButtonVariant.Filled,
                    leadingIcon = Icons.Rounded.Share,
                    modifier = Modifier
                        .weight(1f)
                        .testTag("restock_share_btn")
                )
            }
        }
    }
}
