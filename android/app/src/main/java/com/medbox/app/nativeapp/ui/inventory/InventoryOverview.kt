package com.medbox.app.nativeapp.ui.inventory

import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.Image
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.*
import androidx.compose.material3.*
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import com.medbox.app.R
import com.medbox.app.nativeapp.domain.inventory.StockHealthStatus
import com.medbox.app.nativeapp.ui.theme.MedboxThemeTokens

@Composable
internal fun InventoryOverview(state: InventoryUiState, open: () -> Unit) {
    val colors = MaterialTheme.colorScheme
    val extra = MedboxThemeTokens.extendedColors
    val expired = state.allCards.count { it.status == StockHealthStatus.Expired }
    val expiring = state.expiringOrExpiredCount - expired
    val empty = state.allCards.count { it.status == StockHealthStatus.Empty }
    val low = state.lowOrEmptyCount - empty
    val unset = state.totalMedCount - state.trackedCount
    val title = when {
        expired > 0 -> "有药品已过期"
        empty > 0 -> "有药品缺货"
        low > 0 -> "库存待补充"
        expiring > 0 -> "有药品临期"
        unset > 0 -> "库存待录入"
        else -> "库存充足"
    }
    val risks = buildList {
        if (expired > 0) add("$expired 种已过期")
        if (expiring > 0) add("$expiring 种临期")
        if (empty > 0) add("$empty 种缺货")
        if (low > 0) add("$low 种需补充")
        if (unset > 0) add("$unset 种未录入")
    }
    val tone = when {
        expired + empty > 0 -> extra.danger
        low + expiring > 0 -> extra.warn
        unset > 0 -> extra.muted
        else -> extra.ok
    }
    Surface(onClick = open, shape = RoundedCornerShape(22.dp), color = colors.surface,
        shadowElevation = 2.dp, border = BorderStroke(.5.dp, colors.outlineVariant),
        modifier = Modifier.fillMaxWidth().testTag("inventory_overview_card")) {
        Column(Modifier.padding(18.dp), verticalArrangement = Arrangement.spacedBy(16.dp)) {
            Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(14.dp)) {
                Surface(shape = CircleShape, color = tone.bg, contentColor = tone.fg) {
                    Box(Modifier.size(48.dp), contentAlignment = Alignment.Center) {
                        if (risks.isEmpty()) Image(painterResource(R.drawable.inventory_health_shield), null, Modifier.size(34.dp))
                        else Icon(if (tone == extra.muted) Icons.Rounded.Inventory2 else Icons.Rounded.Warning, null)
                    }
                }
                Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(4.dp)) {
                    Text(title, style = MaterialTheme.typography.titleMedium, fontWeight = FontWeight.Bold)
                    if (risks.isNotEmpty()) Text(risks.joinToString(" · "), style = MaterialTheme.typography.bodySmall,
                        color = colors.onSurfaceVariant)
                }
                Icon(Icons.Rounded.ChevronRight, "库存操作", tint = colors.onSurfaceVariant)
            }
            HorizontalDivider(color = colors.outlineVariant)
            val stats = listOf("全部药品" to state.totalMedCount, "日常服用" to state.scheduledCount,
                "需补充" to state.lowOrEmptyCount, "已过期" to expired)
            val span = if (androidx.compose.ui.platform.LocalDensity.current.fontScale > 1.25f) 2 else 4
            stats.chunked(span).forEach { group ->
                Row(Modifier.fillMaxWidth()) {
                    group.forEach { (label, value) ->
                        Column(Modifier.weight(1f), horizontalAlignment = Alignment.CenterHorizontally,
                            verticalArrangement = Arrangement.spacedBy(4.dp)) {
                            Text(label, style = MaterialTheme.typography.labelMedium, color = colors.onSurfaceVariant)
                            Text("$value 种", style = MaterialTheme.typography.titleMedium, fontWeight = FontWeight.Bold,
                                color = when {
                                    value > 0 && label == "需补充" -> extra.warn.fg
                                    value > 0 && label == "已过期" -> colors.error
                                    else -> colors.onSurface
                                })
                        }
                    }
                }
            }
        }
    }
}
