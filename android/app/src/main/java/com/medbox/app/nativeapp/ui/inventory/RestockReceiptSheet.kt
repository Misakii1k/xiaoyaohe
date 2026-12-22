package com.medbox.app.nativeapp.ui.inventory

import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.*
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.PathEffect
import androidx.compose.ui.graphics.toArgb
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import com.medbox.app.nativeapp.domain.inventory.*
import com.medbox.app.nativeapp.ui.components.*
import com.medbox.app.nativeapp.ui.theme.medboxAnimateItem
import kotlinx.coroutines.*

@Composable
internal fun RestockReceiptSheet(
    plan: RestockPlan, targetDays: Int, onSelectDays: (Int) -> Unit,
    onSaveGallery: (ByteArray) -> Unit, onShare: (ByteArray) -> Unit, onDismiss: () -> Unit
) {
    val colors = MaterialTheme.colorScheme
    val scope = rememberCoroutineScope()
    val context = androidx.compose.ui.platform.LocalContext.current
    val accent = colors.primary.toArgb()
    var exporting by remember { mutableStateOf<String?>(null) }
    var failed by remember(plan) { mutableStateOf(false) }
    fun export(action: String) {
        if (exporting != null) return
        exporting = action
        failed = false
        scope.launch {
            try {
                val bytes = withContext(Dispatchers.Default) {
                    RestockReceiptRenderer.renderRestockReceiptPng(plan, accent)
                }
                if (action == "save") onSaveGallery(bytes) else onShare(bytes)
            } catch (cancel: CancellationException) {
                throw cancel
            } catch (_: Exception) {
                failed = true
            } finally {
                exporting = null
            }
        }
    }
    MedboxBottomSheet("购药单", onDismissRequest = onDismiss) {
        MedboxSegmentedControl(
            options = listOf(14, 30, 60, 90).map { MedboxSegmentOption(it, "${it}天") },
            selectedValue = targetDays, onSelect = { if (exporting == null) onSelectDays(it) },
            itemTagPrefix = "restock_days"
        )
        Spacer(Modifier.height(16.dp))
        Surface(
            shape = RoundedCornerShape(26.dp), color = colors.surfaceContainerLow,
            modifier = Modifier.weight(1f, fill = false).fillMaxWidth().testTag("restock_receipt_preview")
        ) {
            LazyColumn(Modifier.fillMaxWidth()) {
                item("summary") {
                    Row(Modifier.fillMaxWidth().background(colors.primaryContainer)
                        .padding(horizontal = 20.dp, vertical = 14.dp),
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(12.dp)) {
                        Column(Modifier.weight(1f)) {
                            Text(plan.today.replace("-", " / "), style = MaterialTheme.typography.labelMedium,
                                color = colors.onPrimaryContainer)
                            MedboxSwap(plan.needToBuy.size) { count ->
                                Text(when {
                                    count > 0 -> "需补购 $count 种"
                                    plan.uncalculated.isNotEmpty() -> "有药品待核对"
                                    else -> "暂无需补购"
                                }, style = MaterialTheme.typography.headlineSmall,
                                    fontWeight = FontWeight.SemiBold, color = colors.onPrimaryContainer)
                            }
                        }
                        Icon(Icons.Rounded.ShoppingBag, null, Modifier.size(44.dp), tint = colors.onPrimaryContainer)
                    }
                    Canvas(Modifier.fillMaxWidth().height(16.dp)) {
                        val h = size.height / 2
                        drawRect(colors.primaryContainer, size = size.copy(height = h))
                        drawLine(colors.onSurfaceVariant.copy(alpha = .4f), Offset(h, h), Offset(size.width - h, h),
                            strokeWidth = 1.dp.toPx(), pathEffect = PathEffect.dashPathEffect(floatArrayOf(4.dp.toPx(), 4.dp.toPx())))
                        drawCircle(colors.surface, h, Offset(0f, h))
                        drawCircle(colors.surface, h, Offset(size.width, h))
                    }
                }
                itemsIndexed(plan.needToBuy, key = { _, row -> "buy/${row.medId}" }) { index, row ->
                    Column(medboxAnimateItem()) {
                        if (index > 0) HorizontalDivider(Modifier.padding(horizontal = 18.dp), color = colors.outlineVariant)
                        ReceiptLine(row)
                    }
                }
                if (plan.uncalculated.isNotEmpty()) item("review") {
                    var open by remember { mutableStateOf(false) }
                    Column(Modifier.fillMaxWidth().padding(horizontal = 10.dp, vertical = 6.dp)) {
                        MedboxButton(if (open) "收起待核对药品" else "待核对 ${plan.uncalculated.size} 种",
                            { open = !open }, variant = MedboxButtonVariant.Text,
                            leadingIcon = if (open) Icons.Rounded.ExpandLess else Icons.Rounded.ExpandMore)
                        MedboxExpand(open, Modifier.padding(horizontal = 10.dp)) {
                            plan.uncalculated.forEach {
                                Text("${it.medName} · ${it.reason}", style = MaterialTheme.typography.bodyMedium)
                            }
                            Spacer(Modifier.height(6.dp))
                        }
                    }
                }
                if (plan.sufficientMedIds.isNotEmpty()) item("enough") {
                    Text("${plan.sufficientMedIds.size} 种库存充足", modifier = Modifier.padding(18.dp, 12.dp),
                        color = colors.onSurfaceVariant, style = MaterialTheme.typography.bodyMedium)
                }
            }
        }
        MedboxExpand(failed) {
            Text("图片生成失败", color = colors.error)
            MedboxButton("分享文字清单", {
                val intent = android.content.Intent(android.content.Intent.ACTION_SEND)
                    .setType("text/plain")
                    .putExtra(android.content.Intent.EXTRA_TEXT, RestockReceiptRenderer.buildRestockShareText(plan))
                context.startActivity(android.content.Intent.createChooser(intent, "分享购药单"))
            }, variant = MedboxButtonVariant.Text)
        }
        Row(Modifier.fillMaxWidth().padding(top = 16.dp), horizontalArrangement = Arrangement.spacedBy(12.dp)) {
            MedboxButton("保存", { export("save") }, Modifier.weight(1f).testTag("restock_save_gallery_btn"),
                variant = MedboxButtonVariant.Tonal, leadingIcon = Icons.Rounded.SaveAlt,
                enabled = exporting == null, loading = exporting == "save")
            MedboxButton("分享", { export("share") }, Modifier.weight(1f).testTag("restock_share_btn"),
                leadingIcon = Icons.Rounded.Share, enabled = exporting == null, loading = exporting == "share")
        }
    }
}

private fun Double.receiptValue() = toBigDecimal().stripTrailingZeros().toPlainString()

@Composable
private fun ReceiptLine(row: RestockBuyItem) {
    val colors = MaterialTheme.colorScheme
    val type = MaterialTheme.typography
    val urgent = row.status in setOf(StockHealthStatus.Expired, StockHealthStatus.Empty) || (row.daysLeft ?: 99) <= 3
    val reason = when (row.status) {
        StockHealthStatus.Expired -> "已过期，需更换"
        StockHealthStatus.Empty -> "已用完"
        StockHealthStatus.Expiring -> "临近过期"
        else -> row.daysLeft?.let { if (it <= 0) "不足 1 天" else "约剩 $it 天" }.orEmpty()
    }
    val amount = row.recommendedPackages?.let { "$it ${row.packageUnit}" }
        ?: "${row.recommendedQuantity.receiptValue()} ${row.unit}"
    val pack = row.packageQuantity?.takeIf { it.isFinite() && it > 0 }?.let {
        "${it.receiptValue()}${row.unit}/${row.packageUnit}"
    }
    val spec = listOfNotNull(row.dosageText.takeIf { it.isNotBlank() }, pack).distinct().joinToString(" · ")
    Row(Modifier.fillMaxWidth().padding(horizontal = 18.dp, vertical = 15.dp),
        verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(10.dp)) {
        Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(4.dp)) {
            Text(row.medName, style = type.titleMedium, fontWeight = FontWeight.SemiBold)
            if (spec.isNotBlank()) Text(spec, style = type.bodyMedium, color = colors.onSurfaceVariant)
            MedboxSwap(reason to row.remaining) { (label, left) ->
                Text(listOf("余 ${left.receiptValue()}${row.unit}", label).filter { it.isNotEmpty() }.joinToString(" · "),
                    style = type.labelMedium, color = if (urgent) colors.error else colors.onSurfaceVariant)
            }
        }
        Column(Modifier.widthIn(max = 124.dp), horizontalAlignment = Alignment.End,
            verticalArrangement = Arrangement.spacedBy(4.dp)) {
            MedboxSwap(amount) {
                Text(it, style = type.titleLarge, color = colors.primary, fontWeight = FontWeight.Bold)
            }
            if (row.recommendedPackages != null) MedboxSwap(row.recommendedQuantity) {
                Text("缺 ${it.receiptValue()}${row.unit}", style = type.labelMedium, color = colors.onSurfaceVariant)
            }
        }
    }
}
