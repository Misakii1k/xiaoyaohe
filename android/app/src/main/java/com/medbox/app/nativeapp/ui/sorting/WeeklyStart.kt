package com.medbox.app.nativeapp.ui.sorting

import androidx.compose.foundation.layout.*
import androidx.compose.animation.animateColorAsState
import androidx.compose.animation.animateContentSize
import androidx.compose.animation.core.Animatable
import androidx.compose.foundation.background
import androidx.compose.ui.graphics.graphicsLayer
import com.medbox.app.nativeapp.ui.theme.MedboxThemeTokens
import com.medbox.app.nativeapp.ui.theme.medboxSpatialSlow
import com.medbox.app.nativeapp.ui.theme.medboxEffects
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.DateRange
import androidx.compose.material.icons.rounded.PlayArrow
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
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
    val colors = MaterialTheme.colorScheme
    val spatial = medboxSpatialSlow<androidx.compose.ui.unit.IntSize>()
    Surface(
        color = colors.primaryContainer, contentColor = colors.onPrimaryContainer,
        shape = RoundedCornerShape(30.dp), modifier = Modifier.fillMaxWidth().animateContentSize(spatial)
    ) {
        Column(Modifier.padding(20.dp), verticalArrangement = Arrangement.spacedBy(18.dp)) {
            if (plan != null) {
                val format = DateTimeFormatter.ofPattern("M月d日")
                val start = LocalDate.parse(plan.dates.first()).format(format)
                val end = LocalDate.parse(plan.dates.last()).format(format)
                Row(verticalAlignment = Alignment.CenterVertically) {
                    Column(Modifier.weight(1f)) {
                        Text(start + if (start == end) "" else " – $end", style = MaterialTheme.typography.titleMedium, fontWeight = FontWeight.Bold)
                        Text("${plan.dates.size} 天  ·  ${plan.cards.size} 盒", style = MaterialTheme.typography.bodyMedium)
                    }
                    Surface(
                        onClick = { if (draft == null) editing = true else discard = true },
                        enabled = !state.busy, shape = RoundedCornerShape(18.dp),
                        color = colors.surface, contentColor = colors.primary
                    ) {
                        Row(Modifier.padding(12.dp), verticalAlignment = Alignment.CenterVertically) {
                            Icon(Icons.Rounded.DateRange, null, Modifier.size(18.dp))
                            Spacer(Modifier.width(5.dp))
                            Text(if (draft == null) "选日期" else "重选", style = MaterialTheme.typography.labelLarge)
                        }
                    }
                }
                WeekStrip(plan, enabled = !state.busy && draft == null) { days ->
                    weekly.refresh(plan.dates.first(), days)
                }
                if (draft != null && plan.cards.isNotEmpty()) {
                    LinearProgressIndicator(
                        progress = { draft.index.toFloat() / plan.cards.size },
                        modifier = Modifier.fillMaxWidth(), trackColor = colors.surface
                    )
                }
                if (plan.warnings.isNotEmpty()) {
                    var expanded by remember(plan.warnings) { mutableStateOf(false) }
                    Surface(onClick = { expanded = !expanded }, shape = RoundedCornerShape(16.dp),
                        color = colors.surface, contentColor = colors.error) {
                        Column(Modifier.fillMaxWidth().padding(14.dp), verticalArrangement = Arrangement.spacedBy(6.dp)) {
                            Text(plan.warnings.first(), style = MaterialTheme.typography.labelLarge)
                            if (plan.warnings.size > 1) {
                                com.medbox.app.nativeapp.ui.components.MedboxExpand(expanded) {
                                    Text(plan.warnings.drop(1).joinToString("\n"), style = MaterialTheme.typography.bodyMedium)
                                }
                                Text(if (expanded) "收起" else "另有 ${plan.warnings.size - 1} 条，查看全部",
                                    style = MaterialTheme.typography.labelMedium, color = colors.primary)
                            }
                        }
                    }
                }
                if (plan.cards.isEmpty()) {
                    Text(if (plan.warnings.isEmpty()) "这段时间没有待分装的药" else "请先核对上面的药品")
                } else {
                    MedboxButton(
                        text = when {
                            draft == null -> "开始分药"
                            draft.index == plan.cards.size -> "继续核对汇总"
                            else -> "继续第 ${draft.index + 1} / ${plan.cards.size} 盒"
                        },
                        onClick = { weekly.refresh(open = true) },
                        leadingIcon = Icons.Rounded.PlayArrow,
                        variant = MedboxButtonVariant.Filled, enabled = !state.busy,
                        modifier = Modifier.fillMaxWidth().testTag("weekly_start")
                    )
                }
            } else if (!state.busy) {
                MedboxButton(text = "重新读取计划", onClick = { weekly.refresh() })
            } else {
                Text("正在核对分药安排")
            }
            if (state.notice.isNotBlank()) Text(state.notice, color = colors.onPrimaryContainer)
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

@Composable
private fun WeekStrip(plan: WeeklyPlan, enabled: Boolean, selectDays: (Int) -> Unit) {
    val colors = MaterialTheme.colorScheme
    val first = LocalDate.parse(plan.dates.first())
    val reduced = MedboxThemeTokens.reducedMotion
    val reveal = remember(first, reduced) { Animatable(if (reduced) 1f else 0f) }
    val spec = medboxSpatialSlow<Float>()
    LaunchedEffect(reveal) { reveal.animateTo(1f, spec) }
    Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(4.dp)) {
        repeat(7) { i ->
            val day = first.plusDays(i.toLong())
            val last = i == plan.dates.lastIndex
            val selected = i < plan.dates.size
            val bg by animateColorAsState(when {
                last -> colors.primary
                selected -> colors.surface
                else -> colors.onPrimaryContainer.copy(alpha = .06f)
            }, medboxEffects(), label = "dateFill")
            val fg by animateColorAsState(if (last) colors.onPrimary else colors.onPrimaryContainer,
                medboxEffects(), label = "dateText")
            Surface(
                onClick = { if (!last) selectDays(i + 1) },
                enabled = enabled, shape = RoundedCornerShape(22.dp), color = bg, contentColor = fg,
                modifier = Modifier.weight(1f).testTag("weekly_days_${i + 1}").graphicsLayer {
                    val p = (reveal.value * 1.65f - i * .105f).coerceIn(0f, 1f)
                    translationY = (1f - p) * 14.dp.toPx()
                    alpha = p
                    scaleY = .8f + .2f * p
                }
            ) {
                Column(Modifier.padding(vertical = 12.dp), horizontalAlignment = Alignment.CenterHorizontally,
                    verticalArrangement = Arrangement.spacedBy(8.dp)) {
                    Text("一二三四五六日"[day.dayOfWeek.value - 1].toString(), style = MaterialTheme.typography.labelSmall)
                    Text(day.dayOfMonth.toString(), style = MaterialTheme.typography.titleMedium, fontWeight = FontWeight.Bold)
                    Box(Modifier.size(5.dp).background(if (selected) fg else androidx.compose.ui.graphics.Color.Transparent,
                        androidx.compose.foundation.shape.CircleShape))
                }
            }
        }
    }
}
