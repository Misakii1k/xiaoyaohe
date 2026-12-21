package com.medbox.app.nativeapp.ui.sorting

import androidx.compose.foundation.layout.*
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.DateRange
import androidx.compose.material.icons.rounded.PlayArrow
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import com.medbox.app.nativeapp.ui.components.*
import java.time.LocalDate
import java.time.format.DateTimeFormatter

@Composable
internal fun WeeklyStart(state: WeekState, weekly: WeeklySorting) {
    val plan = state.plan
    val draft = state.draft
    var editing by remember { mutableStateOf(false) }
    var discard by remember { mutableStateOf(false) }
    val mint = Color(0xFFB9F6D1)
    Surface(
        color = Color(0xFF124C40), contentColor = Color.White,
        shape = RoundedCornerShape(24.dp), modifier = Modifier.fillMaxWidth()
    ) {
        Column(Modifier.padding(16.dp), verticalArrangement = Arrangement.spacedBy(10.dp)) {
            if (plan != null) {
                val format = DateTimeFormatter.ofPattern("M月d日")
                val start = LocalDate.parse(plan.dates.first()).format(format)
                val end = LocalDate.parse(plan.dates.last()).format(format)
                Row(verticalAlignment = Alignment.CenterVertically) {
                    Column(Modifier.weight(1f)) {
                        Text("多日分药", style = MaterialTheme.typography.titleLarge, fontWeight = FontWeight.Bold)
                        Text("$start 至 $end", style = MaterialTheme.typography.bodySmall, color = mint)
                    }
                    Surface(
                        onClick = { if (draft == null) editing = true else discard = true },
                        enabled = !state.busy, shape = RoundedCornerShape(18.dp),
                        color = mint, contentColor = Color(0xFF124C40)
                    ) {
                        Row(Modifier.padding(12.dp), verticalAlignment = Alignment.CenterVertically) {
                            Icon(Icons.Rounded.DateRange, null, Modifier.size(18.dp))
                            Spacer(Modifier.width(5.dp))
                            Text(if (draft == null) "选日期" else "重选", style = MaterialTheme.typography.labelLarge)
                        }
                    }
                }
                if (plan.warnings.isNotEmpty()) {
                    Text(plan.warnings.joinToString("\n"), style = MaterialTheme.typography.bodyMedium, color = Color(0xFFFFDBA8))
                }
                if (plan.cards.isEmpty()) {
                    Text(if (plan.warnings.isEmpty()) "这段时间没有待分装的药" else "请先核对上面的药品")
                } else {
                    Text(
                        if (plan.deduct) "逐盒暂存，最后核对实际分装量再扣库存" else "逐盒暂存，确认服药时再扣库存",
                        style = MaterialTheme.typography.bodySmall
                    )
                    MedboxButton(
                        text = when {
                            draft == null -> "开始分 ${plan.dates.size} 天 · ${plan.cards.size} 盒"
                            draft.index == plan.cards.size -> "继续核对汇总"
                            else -> "继续第 ${draft.index + 1} / ${plan.cards.size} 盒"
                        },
                        onClick = { weekly.refresh(open = true) },
                        leadingIcon = Icons.Rounded.PlayArrow,
                        variant = MedboxButtonVariant.Tonal, enabled = !state.busy,
                        modifier = Modifier.fillMaxWidth().testTag("weekly_start")
                    )
                }
            } else if (!state.busy) {
                MedboxButton(text = "重新读取计划", onClick = { weekly.refresh() })
            } else {
                Text("正在核对分药安排")
            }
            if (state.notice.isNotBlank()) Text(state.notice, color = Color(0xFFFFDBA8))
        }
    }
    if (discard) MedboxConfirmDialog(
        title = "重新选择日期？", message = "将清除这次暂存的进度。库存不会变化，请先核对已经放好的药。",
        confirmText = "清除进度", onDismiss = { discard = false },
        onConfirm = { weekly.discard(); discard = false; editing = true }
    )
    if (editing && plan != null) {
        var date by remember { mutableStateOf(plan.dates.first()) }
        var days by remember { mutableIntStateOf(plan.dates.size) }
        var picker by remember { mutableStateOf(false) }
        if (picker) MedboxDatePickerSheet("从哪天开始", date, { date = it; picker = false }, { picker = false })
        else MedboxBottomSheet("选择分药日期", onDismissRequest = { editing = false }) {
            Column(verticalArrangement = Arrangement.spacedBy(12.dp)) {
                MedboxButton(
                    text = "从 $date 开始", onClick = { picker = true }, leadingIcon = Icons.Rounded.DateRange,
                    variant = MedboxButtonVariant.Tonal, modifier = Modifier.fillMaxWidth()
                )
                MedboxStepper(days.toDouble(), { days = it.toInt() }, "分药天数", minValue = 1.0, maxValue = 7.0, unit = "天")
                val valid = date >= LocalDate.now().toString()
                if (!valid) Text("请选择今天或之后的日期", color = MaterialTheme.colorScheme.error)
                MedboxButton(
                    text = "核对用量和余量", enabled = valid,
                    onClick = { weekly.refresh(date, days); editing = false }, modifier = Modifier.fillMaxWidth()
                )
            }
        }
    }
}
