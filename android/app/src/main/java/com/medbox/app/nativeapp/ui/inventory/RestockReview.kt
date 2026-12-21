package com.medbox.app.nativeapp.ui.inventory

import androidx.compose.foundation.layout.*
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Modifier
import androidx.compose.ui.unit.dp
import com.medbox.app.nativeapp.ui.components.*
import com.medbox.app.nativeapp.ui.medications.ScannedMedicine

internal fun matchStock(row: ScannedMedicine, cards: List<InventoryMedCardUi>): InventoryMedCardUi? =
    cards.singleOrNull {
        it.medName.trim() == row.name.trim() &&
            (row.dosageText.isBlank() || it.dosageText.trim().equals(row.dosageText.trim(), true))
    }

internal fun scannedQuantity(row: ScannedMedicine, card: InventoryMedCardUi): Double {
    val boxes = row.boxes ?: return 0.0
    val pack = row.packageQuantity?.toDouble() ?: card.packageQuantity ?: return 0.0
    if (row.unit.isNotBlank() && row.unit != card.unit) return 0.0
    if (row.packageQuantity != null && card.packageQuantity != null && pack != card.packageQuantity) return 0.0
    return (boxes * pack).takeIf { it in 0.001..9999.0 } ?: 0.0
}

@Composable
internal fun RestockReview(
    rows: List<ScannedMedicine>, cards: List<InventoryMedCardUi>,
    dismiss: () -> Unit, confirm: (List<Pair<String, Double>>) -> Unit
) {
    val selected = remember(rows, cards) { rows.map { matchStock(it, cards) }.toMutableStateList() }
    val amounts = remember(rows, cards) {
        rows.mapIndexed { i, row -> selected[i]?.let { scannedQuantity(row, it) } ?: 0.0 }.toMutableStateList()
    }
    var picking by remember { mutableIntStateOf(-1) }
    if (picking >= 0) {
        MedboxBottomSheet("匹配药品", onDismissRequest = { picking = -1 }) {
            Column(Modifier.verticalScroll(rememberScrollState())) {
                cards.forEach { card ->
                    MedboxButton("${card.medName}  ${card.dosageText}", onClick = {
                        selected[picking] = card
                        amounts[picking] = 0.0
                        picking = -1
                    }, variant = MedboxButtonVariant.Text, modifier = Modifier.fillMaxWidth())
                }
            }
        }
        return
    }
    val entries = selected.mapIndexedNotNull { i, card ->
        card?.takeIf { amounts[i] > 0 }?.let { it.medId to amounts[i] }
    }
    val repeated = entries.groupBy { it.first }.filterValues { it.size > 1 }.keys
    MedboxBottomSheet("核对入库", onDismissRequest = dismiss) {
        Column(Modifier.weight(1f, fill = false).verticalScroll(rememberScrollState()),
            verticalArrangement = Arrangement.spacedBy(8.dp)) {
            rows.forEachIndexed { i, row ->
                val card = selected[i]
                Text(row.source, style = MaterialTheme.typography.bodySmall)
                MedboxButton(card?.let { "${it.medName}  ${it.dosageText}" } ?: "选择药品",
                    onClick = { picking = i }, variant = MedboxButtonVariant.Tonal, modifier = Modifier.fillMaxWidth())
                if (card != null) {
                    if (card.medId in repeated) Text("重复药品，请合并数量", color = MaterialTheme.colorScheme.error)
                    MedboxStepper(amounts[i], { amounts[i] = it }, "入库量", unit = card.unit,
                        step = card.packageQuantity ?: 1.0, allowDecimal = true)
                }
                HorizontalDivider()
            }
        }
        MedboxButton("确认入库 · ${entries.size} 种", onClick = { confirm(entries) },
            enabled = entries.isNotEmpty() && repeated.isEmpty(), modifier = Modifier.fillMaxWidth())
    }
}
