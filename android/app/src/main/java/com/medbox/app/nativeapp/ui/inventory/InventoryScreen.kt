package com.medbox.app.nativeapp.ui.inventory

import android.graphics.BitmapFactory
import androidx.compose.material.icons.rounded.MoreHoriz
import androidx.compose.material.icons.rounded.FilterList
import androidx.compose.material.icons.rounded.Schedule
import com.medbox.app.nativeapp.ui.components.MedboxSelectSheet
import com.medbox.app.nativeapp.ui.components.MedboxSelectOption
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.rounded.Medication
import androidx.compose.runtime.produceState
import androidx.compose.ui.graphics.ImageBitmap
import androidx.compose.material3.LinearProgressIndicator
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
import androidx.compose.material.icons.rounded.DocumentScanner
import androidx.compose.material.icons.rounded.QrCodeScanner
import androidx.compose.foundation.combinedClickable
import com.medbox.app.nativeapp.ui.medications.MedicationScanSheet
import com.medbox.app.nativeapp.ui.medications.ScannedMedicine
import com.medbox.app.nativeapp.platform.scanner.NativeBarcodeScannerSheet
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
    var scan by remember { mutableStateOf(false) }
    var barcode by remember { mutableStateOf(false) }
    var scanned by remember { mutableStateOf<List<ScannedMedicine>>(emptyList()) }

    LaunchedEffect(viewModel) {
        viewModel.events.collectLatest { event ->
            when (event) {
                is InventoryEvent.ShowMessage -> {
                    snackbarHostState.showSnackbar(MedboxSnackbarVisuals(message = event.message))
                }
            }
        }
    }

    var operations by remember { mutableStateOf(false) }
    var picking by remember { mutableStateOf(false) }
    var timing by remember { mutableStateOf(false) }
    var filters by androidx.compose.runtime.saveable.rememberSaveable { mutableStateOf(false) }
    val list = rememberLazyListState()
    val motion = inventoryMotion(state.filterTab, list, !state.loading && state.totalMedCount > 0) { filters = true; viewModel.selectFilter(it) }
    Box(modifier.fillMaxSize()) {
    LazyColumn(
        state = list,
        contentPadding = PaddingValues(
            start = MedboxSpacing.Space4,
            end = MedboxSpacing.Space4,
            top = MedboxSpacing.Space3,
            bottom = 158.dp
        ),
        verticalArrangement = Arrangement.spacedBy(11.dp),
        modifier = Modifier
            .fillMaxSize()
            .then(motion.swipe)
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
                        style = MaterialTheme.typography.headlineSmall,
                        modifier = Modifier
                            .testTag("inventory_heading")
                            .semantics { heading() }
                    )
                }
                if (state.totalMedCount > 0) {
                    MedboxIconButton(Icons.Rounded.MoreHoriz, "更多操作", { operations = true },
                        modifier = Modifier.testTag("inventory_more"))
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
            item(key = "inv_overview_hero") {
                InventoryOverview(state) { operations = true }
            }

            // Search input
            item(key = "inv_search") {
                Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                OutlinedTextField(
                    value = state.searchQuery,
                    onValueChange = viewModel::updateSearch,
                    placeholder = { Text("搜索药品名称") },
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
                    modifier = Modifier.weight(1f)
                )
                Surface(shape = RoundedCornerShape(18.dp), color = if (filters) MaterialTheme.colorScheme.primaryContainer else MaterialTheme.colorScheme.surface) {
                    MedboxIconButton(Icons.Rounded.FilterList, "筛选", {
                        filters = !filters
                        if (!filters) viewModel.selectFilter(InventoryFilterTab.All)
                    }, modifier = Modifier.testTag("inventory_filters_toggle"))
                }
                }
            }

            if (filters || state.filterTab != InventoryFilterTab.All) item(key = "inv_filters") {
                InventoryFilters(
                    state.filterTab, state.filterCounts, motion.position, viewModel::selectFilter,
                    modifier = medboxAnimateItem().padding(vertical = 5.dp)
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
                        modifier = medboxAnimateItem().then(motion.content)
                    )
                }
            } else {
                items(state.items.size, key = { idx -> state.items[idx].medId }) { idx ->
                    val card = state.items[idx]
                    InventoryMedCard(
                        card = card,
                        shape = RoundedCornerShape(18.dp),
                        onAdjust = { adjustCard = card },
                        modifier = medboxAnimateItem().then(motion.content)
                    )
                }
            }
        }
    }

    if (state.totalMedCount > 0) MedboxButton(
        text = "添加库存", onClick = { picking = true }, leadingIcon = Icons.Rounded.Add,
        modifier = Modifier.align(Alignment.BottomEnd).padding(end = 18.dp, bottom = 92.dp).testTag("inventory_add")
    )
    }
    if (operations) MedboxBottomSheet("库存操作", onDismissRequest = { operations = false }) {
        val actions = listOf(
            Triple("拍照录入", Icons.Rounded.DocumentScanner, "inventory_scan"),
            Triple("扫码入库", Icons.Rounded.QrCodeScanner, "inventory_barcode"),
            Triple("历史操作", Icons.Rounded.History, "inventory_audit_log_btn"),
            Triple("批量补货", Icons.Rounded.PlaylistAdd, "inventory_batch_restock_btn"),
            Triple("购药单", Icons.Rounded.ReceiptLong, "inventory_restock_plan_btn"),
            Triple("扣库存时机", Icons.Rounded.Schedule, "inventory_timing")
        )
        Column(Modifier.verticalScroll(rememberScrollState()), verticalArrangement = Arrangement.spacedBy(10.dp)) {
            actions.chunked(2).forEach { pair ->
                Row(horizontalArrangement = Arrangement.spacedBy(10.dp)) {
                    pair.forEach { (label, icon, tag) ->
                        Surface(onClick = {
                            operations = false
                            when (tag) {
                                "inventory_scan" -> scan = true
                                "inventory_barcode" -> barcode = true
                                "inventory_audit_log_btn" -> showAuditLogSheet = true
                                "inventory_batch_restock_btn" -> showBatchRestockSheet = true
                                "inventory_restock_plan_btn" -> showRestockReceiptSheet = true
                                "inventory_timing" -> timing = true
                            }
                        }, color = MaterialTheme.colorScheme.surfaceContainerLow,
                            shape = RoundedCornerShape(20.dp), modifier = Modifier.weight(1f).testTag(tag)) {
                            Column(Modifier.padding(16.dp), horizontalAlignment = Alignment.CenterHorizontally,
                                verticalArrangement = Arrangement.spacedBy(8.dp)) {
                                Icon(icon, null, tint = MaterialTheme.colorScheme.primary)
                                Text(label, style = MaterialTheme.typography.titleSmall)
                            }
                        }
                    }
                }
            }
        }
    }
    if (timing) MedboxSelectSheet("扣库存时机", listOf(
        MedboxSelectOption(InventoryDeductionMode.Sort, "分药后扣库存"),
        MedboxSelectOption(InventoryDeductionMode.Intake, "服药后扣库存")
    ), state.deductionMode, { viewModel.setDeductionMode(it); timing = false }, onDismiss = { timing = false })
    if (picking) MedboxBottomSheet("添加库存", onDismissRequest = { picking = false }) {
        var query by remember { mutableStateOf("") }
        OutlinedTextField(value = query, onValueChange = { query = it }, singleLine = true,
            placeholder = { Text("搜索药品名称") }, leadingIcon = { Icon(Icons.Rounded.Search, null) },
            shape = RoundedCornerShape(24.dp), modifier = Modifier.fillMaxWidth())
        MedboxButton("新增药品", { picking = false; onAddMedication() }, variant = MedboxButtonVariant.Text)
        LazyColumn(Modifier.fillMaxWidth().heightIn(max = 420.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
            val results = state.allCards.filter { it.medName.contains(query.trim(), true) || it.dosageText.contains(query.trim(), true) }
            if (results.isEmpty()) item { Text("未找到药品") }
            items(results, key = { it.medId }) { card ->
                InventoryMedCard(card, onAdjust = { picking = false; adjustCard = card })
            }
        }
    }
    if (barcode) NativeBarcodeScannerSheet(
        title = "扫码入库",
        onCodeDetected = { code ->
            barcode = false
            scope.launch {
                val card = viewModel.byBarcode(code)
                if (card == null) snackbarHostState.showSnackbar("未匹配到唯一药品")
                else adjustCard = card
            }
        },
        onDismiss = { barcode = false }
    )
    if (scan) MedicationScanSheet(
        onDismiss = { scan = false },
        onSelect = { scanned = listOf(it); scan = false },
        onBatch = { scanned = it; scan = false }
    )
    if (scanned.isNotEmpty()) RestockReview(scanned, state.allCards, { scanned = emptyList() }) {
        viewModel.batchRestock(it)
        scanned = emptyList()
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
    Surface(
        shape = shape,
        border = BorderStroke(.5.dp, MaterialTheme.colorScheme.outlineVariant),
        shadowElevation = 1.dp,
        color = MaterialTheme.colorScheme.surface,
        modifier = modifier
            .fillMaxWidth()
            .testTag("inventory_card_${card.medId}")
    ) {
        Row(
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(9.dp),
            modifier = Modifier.combinedClickable(onClick = onAdjust, onLongClick = onAdjust)
                .testTag("inventory_adjust_btn_${card.medId}").padding(horizontal = 14.dp, vertical = 12.dp)
        ) {
            androidx.compose.runtime.key(card.photoPath) {
                val photo by produceState<ImageBitmap?>(null) {
                    val path = card.photoPath ?: return@produceState
                    value = withContext(Dispatchers.IO) {
                        val options = BitmapFactory.Options().apply { inJustDecodeBounds = true }
                        BitmapFactory.decodeFile(path, options)
                        options.inJustDecodeBounds = false
                        options.inSampleSize = 1
                        while (maxOf(options.outWidth, options.outHeight) / options.inSampleSize > 320) {
                            options.inSampleSize *= 2
                        }
                        BitmapFactory.decodeFile(path, options)?.asImageBitmap()
                    }
                }
                Surface(shape = RoundedCornerShape(14.dp), color = MaterialTheme.colorScheme.surfaceContainerHigh) {
                    Box(Modifier.size(56.dp), contentAlignment = Alignment.Center) {
                        val image = photo
                        if (image != null) Image(image, null, Modifier.fillMaxSize(), contentScale = ContentScale.Fit)
                        else Image(androidx.compose.ui.res.painterResource(com.medbox.app.R.drawable.med_bottle_3d), null, Modifier.size(46.dp))
                    }
                }
            }
            Column(modifier = Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(3.dp)) {
                Text(card.medName, style = MaterialTheme.typography.titleSmall)
                val spec = listOfNotNull(card.dosageText.takeIf { it.isNotBlank() },
                    card.packageQuantity?.takeIf { it > 0 }?.let {
                        "${it.toBigDecimal().stripTrailingZeros().toPlainString()}${card.unit}/${card.packageUnit}"
                    }).distinct().joinToString(" · ")
                if (spec.isNotBlank()) Text(spec, style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant)
                Text(card.stockSummaryText.removePrefix("已过期 · "), style = MaterialTheme.typography.bodySmall)
                if (card.expiryAlert) Text("有效期至 ${card.expiryLocalDate}",
                    color = MaterialTheme.colorScheme.error, style = MaterialTheme.typography.bodySmall)
            }
            val expiring = card.expiryAlert && card.status != StockHealthStatus.Expired && card.status != StockHealthStatus.Empty
            MedboxStatusBadge(label = if (expiring) "临期" else card.statusLabel,
                tone = if (expiring) MedboxStatusTone.Warn else tone)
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
            if (action == "add") (card.packageQuantity ?: 0.0) else (card.remaining ?: 0.0)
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
            card.expiryLocalDate?.let { Text("有效期至 $it", style = MaterialTheme.typography.bodySmall) }
            if (card.dailyConsumption > 0) {
                val daily = card.dailyConsumption.toBigDecimal().stripTrailingZeros().toPlainString()
                Text("日均 $daily${card.unit}", style = MaterialTheme.typography.bodySmall)
            }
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
                        "add" -> card.packageQuantity ?: 0.0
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
                    enabled = action == "set" || amount > 0,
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
                put(c.medId, 0.0)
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
