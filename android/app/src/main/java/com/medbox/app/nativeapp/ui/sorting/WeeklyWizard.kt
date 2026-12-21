package com.medbox.app.nativeapp.ui.sorting

import android.graphics.BitmapFactory
import androidx.compose.animation.animateColorAsState
import androidx.compose.animation.core.Animatable
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.Close
import androidx.compose.material.icons.rounded.ExpandMore
import androidx.compose.material.icons.rounded.Replay
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.ImageBitmap
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.semantics.clearAndSetSemantics
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import com.medbox.app.nativeapp.ui.components.MedboxBottomSheet
import com.medbox.app.nativeapp.ui.components.MedboxButton
import com.medbox.app.nativeapp.ui.components.MedboxButtonVariant
import com.medbox.app.nativeapp.ui.components.MedboxIconButton
import com.medbox.app.nativeapp.ui.components.medboxExpressiveItemShape
import com.medbox.app.nativeapp.ui.theme.MedboxThemeTokens
import com.medbox.app.nativeapp.ui.theme.medboxEffects
import com.medbox.app.nativeapp.ui.theme.medboxSpatial
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import java.time.LocalDate

private val slots = listOf("早", "中", "晚", "睡前")

private fun dayLabel(iso: String): String {
    val d = LocalDate.parse(iso)
    return "${d.monthValue}/${d.dayOfMonth} ${"一二三四五六日"[d.dayOfWeek.value - 1]}"
}

private fun WeeklyCard.end(ends: Map<String, Int>): Int {
    val last = (ends[id] ?: limit).coerceIn(-1, limit)
    return (last downTo 0).firstOrNull { cells[it].amount > 0 } ?: -1
}

@Composable
internal fun WeeklyWizard(
    plan: WeeklyPlan,
    index: Int,
    ends: Map<String, Int>,
    busy: Boolean,
    onEnd: (Int) -> Unit,
    onMove: (Int) -> Unit,
    onExit: () -> Unit,
    autoSpeak: Boolean,
    onSpeak: () -> Unit,
    onConfirm: () -> Unit,
    modifier: Modifier = Modifier
) {
    val card = plan.cards.getOrNull(index)
    val count = plan.cards.size
    val end = card?.end(ends) ?: -1
    var adjusting by remember(card?.id) { mutableStateOf(false) }
    var showPhoto by remember(card?.id) { mutableStateOf(false) }
    val photo = key(card?.id, card?.photo) { rememberPackagePhoto(card?.photo) }
    var preview by remember(card?.id) { mutableStateOf(false) }
    var inspected by remember(card?.id) { mutableStateOf(false) }
    var spoken by remember(card?.id) { mutableStateOf(false) }
    val lifecycle = androidx.lifecycle.compose.LocalLifecycleOwner.current.lifecycle
    val live by lifecycle.currentStateFlow.collectAsState()
    val resumed = live == androidx.lifecycle.Lifecycle.State.RESUMED
    val currentSpeak by rememberUpdatedState(onSpeak)
    LaunchedEffect(card?.id, resumed, autoSpeak) {
        if (resumed && card != null && autoSpeak && !spoken) {
            spoken = true
            currentSpeak()
        }
    }
    LaunchedEffect(card?.id, photo, resumed, inspected) {
        if (photo == null || !resumed || inspected) return@LaunchedEffect
        preview = true
        kotlinx.coroutines.delay(4000)
        preview = false
        inspected = true
    }
    val reduced = MedboxThemeTokens.reducedMotion
    val motion = com.medbox.app.nativeapp.ui.theme.medboxSpatialSlow<Float>()
    val gentle = MedboxThemeTokens.gentleMotion
    var previous by remember { mutableIntStateOf(-1) }
    // One clock for every changing layer. The underlying date / slot grid never travels.
    val offset = remember(index, reduced) {
        Animatable(if (reduced || previous == index) 0f else if (index > previous) 1f else -1f)
    }
    LaunchedEffect(offset) {
        previous = index
        offset.animateTo(0f, motion)
    }
    val moving = Modifier.graphicsLayer {
        translationX = offset.value * (if (gentle) 8.dp else 28.dp).toPx()
        alpha = (1f - kotlin.math.abs(offset.value)).coerceIn(0f, 1f)
    }
    val photoMotion = Modifier.graphicsLayer {
        val fraction = kotlin.math.abs(offset.value).coerceIn(0f, 1f)
        scaleX = 1f - fraction * .08f
        scaleY = scaleX
        translationX = offset.value * (if (gentle) 8.dp else 28.dp).toPx()
        alpha = 1f - fraction
    }
    var lastPress by remember { mutableLongStateOf(0L) }
    fun step(action: () -> Unit) {
        val now = android.os.SystemClock.elapsedRealtime()
        if (busy || now - lastPress < 300L) return
        lastPress = now
        action()
    }

    Column(modifier.fillMaxSize().padding(horizontal = 14.dp).testTag("weekly_wizard")) {
        Row(verticalAlignment = Alignment.CenterVertically) {
            MedboxIconButton(Icons.Rounded.Close, "暂存并退出", onExit, enabled = !busy, modifier = Modifier.testTag("weekly_exit"))
            Text(
                if (card == null) "分药汇总" else "第 ${index + 1} / $count 盒",
                Modifier.weight(1f), textAlign = TextAlign.Center,
                style = MaterialTheme.typography.titleMedium, fontWeight = FontWeight.Bold
            )
            if (card == null) Spacer(Modifier.width(MedboxThemeTokens.minTouchTarget))
            else MedboxIconButton(Icons.Rounded.Replay, "重听用量", { spoken = true; onSpeak() }, enabled = !busy)
        }
        Row(Modifier.fillMaxWidth().padding(bottom = 8.dp), horizontalArrangement = Arrangement.spacedBy(2.dp)) {
            val steps = count.coerceIn(1, 32)
            val focus = (index.toLong() * steps / count.coerceAtLeast(1)).toInt()
            repeat(steps) { i ->
                val active = i * count < (index + 1) * steps
                val color by animateColorAsState(
                    if (active) MaterialTheme.colorScheme.primary else MaterialTheme.colorScheme.outlineVariant,
                    animationSpec = medboxEffects(), label = "weekly_progress"
                )
                val width by androidx.compose.animation.core.animateFloatAsState(
                    if (i == focus && steps > 1) 1.85f else 1f,
                    medboxSpatial(), label = "activeBox"
                )
                Spacer(Modifier.weight(width.coerceAtLeast(.5f)).height(5.dp).background(color, RoundedCornerShape(3.dp)))
            }
        }

        BoxWithConstraints(Modifier.weight(1f).fillMaxWidth()) {
            val wide = maxWidth >= 600.dp
            val tall = maxHeight >= 525.dp
            val size = if (wide) 152.dp else if (tall) 110.dp else 104.dp
            val rowHeight = ((maxHeight - (if (wide) 38.dp else size + 120.dp)) / 7f)
                .coerceIn(29.dp, 52.dp)
            if (card == null) {
                Summary(plan, ends, busy, onMove, moving)
            } else {
                val hero: @Composable () -> Unit = {
                    MedicineHeader(card, photo, end, size, wide, photoMotion) { inspected = true; showPhoto = true }
                    Spacer(Modifier.height(4.dp))
                    MedboxButton(
                        text = if (end < 0) "本盒暂不分" else "分到 ${weekdayLabel(plan.dates[end / 4])} · ${slots[end % 4]}",
                        onClick = { adjusting = true },
                        leadingIcon = Icons.Rounded.ExpandMore,
                        enabled = !busy && card.quantity(card.limit) > 0.0,
                        variant = MedboxButtonVariant.Tonal,
                        modifier = Modifier.fillMaxWidth().testTag("weekly_adjust")
                    )
                }
                val board: @Composable () -> Unit = {
                    DoseGrid(plan.dates, card, end, rowHeight, moving)
                }
                val scroll = Modifier.verticalScroll(key(card.id) { rememberScrollState() })
                if (wide) {
                    Row(scroll, horizontalArrangement = Arrangement.spacedBy(12.dp)) {
                        Column(Modifier.weight(.4f)) { hero() }
                        Column(Modifier.weight(.6f)) { board() }
                    }
                } else {
                    Column(scroll) {
                        hero()
                        board()
                    }
                }
                if (photo != null) {
                    key(card.id) {
                        PackageSpotlight(card, photo, preview, wide, size, maxHeight, maxWidth) {
                            inspected = true
                            preview = false
                        }
                    }
                }
            }
        }
        Row(
            Modifier.fillMaxWidth().padding(vertical = 8.dp),
            horizontalArrangement = Arrangement.spacedBy(8.dp)
        ) {
            MedboxButton(
                text = if (index > 0) "上一盒" else "暂存",
                onClick = { step { if (index > 0) onMove(index - 1) else onExit() } },
                enabled = !busy, variant = MedboxButtonVariant.Outlined,
                modifier = Modifier.weight(1f)
            )
            MedboxButton(
                text = when {
                    card == null -> if (plan.deduct) "确认并扣库存" else "确认已分装"
                    index == count - 1 -> "查看汇总"
                    else -> "下一盒"
                },
                onClick = { step { if (card == null) onConfirm() else onMove(index + 1) } },
                loading = busy,
                enabled = card != null || plan.cards.any { it.quantity(it.end(ends)) > 0 },
                modifier = Modifier.weight(1.7f).testTag(if (card == null) "weekly_confirm" else "weekly_next")
            )
        }
    }
    if (card != null && adjusting) {
        CutoffSheet(plan.dates, card, end, onDismiss = { adjusting = false }) {
            adjusting = false
            onEnd(it)
        }
    }
    if (card != null && showPhoto) {
        MedboxBottomSheet("核对药盒", onDismissRequest = { showPhoto = false }) {
            Column(Modifier.verticalScroll(rememberScrollState())) {
                Text(card.name, style = MaterialTheme.typography.titleMedium)
                Text(card.spec, style = MaterialTheme.typography.bodyMedium)
                MedicineImage(card, photo, Modifier.fillMaxWidth().height(300.dp))
            }
        }
    }
}

@Composable
private fun rememberPackagePhoto(path: String?): ImageBitmap? {
    val photo by produceState<ImageBitmap?>(null, path) {
        if (path == null) return@produceState
        value = withContext(Dispatchers.IO) {
            runCatching {
                val opts = BitmapFactory.Options().apply { inJustDecodeBounds = true; inSampleSize = 1 }
                BitmapFactory.decodeFile(path, opts)
                while (maxOf(opts.outWidth, opts.outHeight) / opts.inSampleSize > 1200) opts.inSampleSize *= 2
                opts.inJustDecodeBounds = false
                BitmapFactory.decodeFile(path, opts)?.asImageBitmap()
            }.getOrNull()
        }
    }
    return photo
}

@Composable
private fun MedicineImage(card: WeeklyCard, photo: ImageBitmap?, modifier: Modifier) {
    Box(modifier.clip(RoundedCornerShape(18.dp)).background(MaterialTheme.colorScheme.surface), contentAlignment = Alignment.Center) {
        val bitmap = photo
        if (bitmap == null) {
            Text(if (card.photo == null) "暂无照片" else "药盒照片", color = MaterialTheme.colorScheme.onSurface,
                style = MaterialTheme.typography.labelMedium)
        } else {
            Image(bitmap, "${card.name}药盒", Modifier.fillMaxSize(), contentScale = ContentScale.Fit)
        }
    }
}

@Composable
private fun MedicineHeader(
    card: WeeklyCard, photo: ImageBitmap?, end: Int, size: Dp, wide: Boolean, moving: Modifier, onClick: () -> Unit
) {
    val qty = card.quantity(end)
    val missing = (card.needed - qty).coerceAtLeast(0.0)
    val large = LocalDensity.current.fontScale > 1.15f || MedboxThemeTokens.careMode
    val info: @Composable () -> Unit = {
        Text(card.name, style = MaterialTheme.typography.titleMedium, fontWeight = FontWeight.Bold,
            maxLines = if (large || wide) Int.MAX_VALUE else 2, overflow = TextOverflow.Ellipsis)
        if (card.spec.isNotBlank()) Text(card.spec, color = MaterialTheme.colorScheme.onPrimary.copy(alpha = .86f), style = MaterialTheme.typography.bodySmall,
            maxLines = if (large || wide) Int.MAX_VALUE else 1, overflow = TextOverflow.Ellipsis)
        val stock = card.remaining?.let { "余 ${num(it)}${card.unit}" } ?: "库存待核"
        Text("本次 ${num(qty)}${card.unit} · $stock", style = MaterialTheme.typography.labelLarge)
        if (missing > 0.00001) {
            Text("待补 ${num(missing)}${card.unit}", color = MaterialTheme.colorScheme.onPrimary,
                style = MaterialTheme.typography.labelLarge, fontWeight = FontWeight.Bold)
        }
    }
    Surface(onClick = onClick, color = MaterialTheme.colorScheme.primary, contentColor = MaterialTheme.colorScheme.onPrimary,
        shape = RoundedCornerShape(24.dp), modifier = Modifier.fillMaxWidth()) {
        if (wide) {
            Column(moving.padding(10.dp), verticalArrangement = Arrangement.spacedBy(4.dp)) {
                MedicineImage(card, photo, Modifier.fillMaxWidth().height(size))
                info()
            }
        } else {
            Row(moving.padding(8.dp), verticalAlignment = Alignment.CenterVertically) {
                MedicineImage(card, photo, Modifier.size(size))
                Spacer(Modifier.width(10.dp))
                Column(Modifier.weight(1f)) { info() }
            }
        }
    }
}

@Composable
private fun PackageSpotlight(
    card: WeeklyCard, photo: ImageBitmap, expanded: Boolean, wide: Boolean,
    thumb: Dp, height: Dp, width: Dp, dismiss: () -> Unit
) {
    val motion = com.medbox.app.nativeapp.ui.theme.medboxSpatialSlow<Float>()
    val progress by androidx.compose.animation.core.animateFloatAsState(
        if (expanded) 1f else 0f, motion, label = "packageSpotlight"
    )
    if (progress <= 0f || height < 156.dp) return
    val p = progress.coerceIn(0f, 1f)
    val colors = MaterialTheme.colorScheme
    val baseWidth = if (wide) (width - 12.dp) * .4f else width
    val baseHeight = if (wide) thumb + 104.dp else thumb + 16.dp
    val targetHeight = minOf(height, width * 1.2f + 92.dp)
    val imageWidth = if (wide) baseWidth - 20.dp else thumb
    val inset = (if (wide) 10.dp else 8.dp) + 5.dp * p
    val labelHeight = minOf(92.dp, targetHeight * .28f)
    // Overlay the stationary grid. Only the frame and the single decoded package image grow.
    Surface(
        onClick = dismiss, shape = RoundedCornerShape(24.dp + 10.dp * p),
        color = colors.primary, contentColor = colors.onPrimary,
        modifier = Modifier.width(baseWidth + (width - baseWidth) * p)
            .height(baseHeight + (targetHeight - baseHeight) * p)
            .graphicsLayer { alpha = (p * 3.5f).coerceAtMost(1f) }
            .testTag("weekly_photo_spotlight")
    ) {
        Box(Modifier.padding(inset)) {
            val imageH = thumb + (targetHeight - labelHeight - inset * 2 - thumb) * p
            Image(photo, "核对${card.name}药盒，点按收起", contentScale = ContentScale.Fit,
                modifier = Modifier.align(Alignment.TopStart)
                    .width(imageWidth + (width - inset * 2 - imageWidth) * p)
                    .height(imageH.coerceAtLeast(1.dp))
                    .clip(RoundedCornerShape(18.dp + 6.dp * p)).background(colors.surface))
            Row(Modifier.align(Alignment.BottomStart).fillMaxWidth().height(labelHeight)
                .graphicsLayer { alpha = ((p - .77f) / .23f).coerceIn(0f, 1f) }
                .padding(horizontal = 6.dp), verticalAlignment = Alignment.CenterVertically) {
                Column(Modifier.weight(1f)) {
                    Text(card.name, style = MaterialTheme.typography.titleLarge, fontWeight = FontWeight.Bold,
                        maxLines = if (card.spec.isBlank()) 2 else 1, overflow = TextOverflow.Ellipsis)
                    if (card.spec.isNotBlank()) Text(card.spec, style = MaterialTheme.typography.bodyMedium,
                        maxLines = 1, overflow = TextOverflow.Ellipsis)
                }
                androidx.compose.material3.Icon(Icons.Rounded.ExpandMore, "收起药盒",
                    Modifier.graphicsLayer { rotationZ = 180f })
            }
        }
    }
}

@Composable
private fun DoseGrid(dates: List<String>, card: WeeklyCard, end: Int, rowHeight: Dp, moving: Modifier) {
    val palette = MedboxThemeTokens.extendedColors
    val colors = MaterialTheme.colorScheme
    val regular = palette.ok.copy(fg = colors.onPrimaryContainer, bg = colors.primaryContainer)
    val labels = remember(dates) { dates.map(::weekdayLabel) }
    Column(verticalArrangement = Arrangement.spacedBy(3.dp), modifier = Modifier.fillMaxWidth()) {
        Row(Modifier.heightIn(min = 30.dp), verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(3.dp)) {
            Text("单位 · ${card.unit}", Modifier.weight(1.42f).then(moving),
                style = MaterialTheme.typography.labelSmall, textAlign = TextAlign.Center)
            slots.forEachIndexed { i, name ->
                Text(name, Modifier.weight(1f), color = colors.primary, fontWeight = FontWeight.Bold,
                    style = MaterialTheme.typography.labelLarge, textAlign = TextAlign.Center)
            }
        }
        labels.forEachIndexed { day, date ->
            Row(
                horizontalArrangement = Arrangement.spacedBy(3.dp),
                verticalAlignment = Alignment.CenterVertically,
                modifier = Modifier.fillMaxWidth()
            ) {
                Text(date, Modifier.weight(1.42f), style = MaterialTheme.typography.labelLarge,
                    textAlign = TextAlign.Center, fontWeight = FontWeight.Medium)
                val start = day * 4
                val off = card.cells.subList(start, start + 4).all { it.note == "未排" }
                if (off) {
                    Box(Modifier.weight(4f).heightIn(min = rowHeight)
                        .background(palette.warn.bg, RoundedCornerShape(10.dp)), Alignment.Center) {
                        Text("当天未排", moving, color = palette.warn.fg, style = MaterialTheme.typography.labelMedium)
                    }
                } else {
                    slots.forEachIndexed { i, name ->
                        val position = start + i
                        val cell = card.cells[position]
                        val previous = card.cells.getOrNull(position - 4)
                        val active = cell.amount > 0
                        val deferred = active && position > end
                        val changed = previous != null && previous.amount > 0 && previous.amount != cell.amount
                        val warning = deferred || cell.note == "过期" || cell.note == "核对"
                        val tone = when {
                            warning -> palette.danger
                            active && (changed || cell.note.isNotEmpty()) -> palette.warn
                            active -> regular
                            else -> palette.muted
                        }
                        val label = when {
                            deferred -> "待补"
                            active -> cell.note + num(cell.amount)
                            else -> cell.note.ifBlank { "—" }
                        }
                        val cellColor by animateColorAsState(tone.bg, medboxEffects(), label = "doseTint")
                        val spoken = if (active && !deferred) label + card.unit else label
                        Box(
                            Modifier.weight(1f).heightIn(min = rowHeight)
                                .background(cellColor, RoundedCornerShape(10.dp))
                                .clearAndSetSemantics { contentDescription = "$date $name $spoken" },
                            contentAlignment = Alignment.Center
                        ) {
                            Text(label, moving, color = tone.fg,
                                style = if (active && !deferred && label.length <= 4)
                                    MaterialTheme.typography.titleMedium else MaterialTheme.typography.labelMedium,
                                fontWeight = if (active) FontWeight.Bold else FontWeight.Normal,
                                textAlign = TextAlign.Center)
                        }
                    }
                }
            }
        }
    }
}

@Composable
private fun CutoffSheet(
    dates: List<String>, card: WeeklyCard, end: Int, onDismiss: () -> Unit, onSelect: (Int) -> Unit
) {
    MedboxBottomSheet("实际分到哪一格", onDismissRequest = onDismiss) {
        Column(Modifier.verticalScroll(rememberScrollState()), verticalArrangement = Arrangement.spacedBy(4.dp)) {
            Text(card.name, style = MaterialTheme.typography.bodyMedium)
            MedboxButton("这盒暂不分", onClick = { onSelect(-1) },
                variant = if (end == -1) MedboxButtonVariant.Filled else MedboxButtonVariant.Outlined,
                modifier = Modifier.fillMaxWidth())
            dates.forEachIndexed { day, iso ->
                Row(verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(3.dp)) {
                    Text(weekdayLabel(iso), Modifier.weight(1.42f), style = MaterialTheme.typography.labelMedium)
                    slots.forEachIndexed { i, name ->
                        val pos = day * 4 + i
                        val amount = card.cells[pos].amount
                        val allowed = pos <= card.limit && amount > 0
                        val colors = MaterialTheme.colorScheme
                        Surface(
                            onClick = { onSelect(pos) }, enabled = allowed,
                            color = when {
                                pos == end -> colors.primary
                                allowed -> colors.primaryContainer
                                else -> colors.surfaceContainer
                            },
                            contentColor = when {
                                pos == end -> colors.onPrimary
                                allowed -> colors.onPrimaryContainer
                                else -> colors.onSurfaceVariant
                            },
                            shape = RoundedCornerShape(12.dp),
                            modifier = Modifier.weight(1f).heightIn(min = MedboxThemeTokens.minTouchTarget)
                        ) {
                            Box(contentAlignment = Alignment.Center) {
                                Text(if (allowed) "$name\n${num(amount)}" else "—",
                                    style = MaterialTheme.typography.labelMedium, textAlign = TextAlign.Center)
                            }
                        }
                    }
                }
            }
        }
    }
}

@Composable
private fun Summary(plan: WeeklyPlan, ends: Map<String, Int>, busy: Boolean, onMove: (Int) -> Unit, moving: Modifier) {
    val count = plan.cards.count { it.quantity(it.end(ends)) > 0 }
    val dates = plan.dates
    val range = listOf(dates.first(), dates.last()).distinct().joinToString(" 至 ") { dayLabel(it) }
    Column(
        Modifier.fillMaxSize().verticalScroll(rememberScrollState()).then(moving),
        verticalArrangement = Arrangement.spacedBy(4.dp)
    ) {
        Surface(color = MaterialTheme.colorScheme.primary, contentColor = MaterialTheme.colorScheme.onPrimary, shape = RoundedCornerShape(22.dp)) {
            Column(Modifier.fillMaxWidth().padding(16.dp), verticalArrangement = Arrangement.spacedBy(5.dp)) {
                Text(range, color = MaterialTheme.colorScheme.onPrimary.copy(alpha = .86f), style = MaterialTheme.typography.labelLarge)
                Text("本次分装 $count 种", style = MaterialTheme.typography.titleLarge)
                Text(when {
                    count == 0 -> "没有可确认的用量，请返回核对。"
                    plan.deduct -> "仅扣已分用量"
                    else -> "服药时扣库存"
                }, style = MaterialTheme.typography.bodyMedium)
            }
        }
        plan.warnings.forEach {
            Text(it, color = MaterialTheme.colorScheme.error, style = MaterialTheme.typography.bodyMedium)
        }
        plan.cards.forEachIndexed { index, card ->
            val end = card.end(ends)
            val qty = card.quantity(end)
            val pending = card.needed - qty
            Surface(
                onClick = { onMove(index) }, enabled = !busy,
                color = MaterialTheme.colorScheme.surface, shape = medboxExpressiveItemShape(index, plan.cards.size)
            ) {
                Row(Modifier.fillMaxWidth().padding(12.dp), verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    Column(Modifier.weight(1f)) {
                        Text(card.name, style = MaterialTheme.typography.titleSmall)
                        if (card.spec.isNotBlank()) Text(card.spec, style = MaterialTheme.typography.bodySmall)
                        if (end >= 0) Text("分到 ${dayLabel(dates[end / 4])} · ${slots[end % 4]}",
                            style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.primary)
                    }
                    Column(horizontalAlignment = Alignment.End) {
                        Text("${num(qty)}${card.unit}", style = MaterialTheme.typography.titleMedium)
                        if (pending > 0.00001) Text("待补 ${num(pending)}${card.unit}",
                            color = MaterialTheme.colorScheme.error, style = MaterialTheme.typography.labelMedium)
                    }
                }
            }
        }
    }
}
