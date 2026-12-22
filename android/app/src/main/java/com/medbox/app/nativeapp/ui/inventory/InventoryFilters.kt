package com.medbox.app.nativeapp.ui.inventory

import androidx.compose.animation.core.Animatable
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.foundation.background
import androidx.compose.foundation.gestures.awaitEachGesture
import androidx.compose.foundation.gestures.awaitFirstDown
import androidx.compose.foundation.gestures.awaitHorizontalTouchSlopOrCancellation
import androidx.compose.foundation.gestures.horizontalDrag
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.interaction.collectIsPressedAsState
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.lazy.LazyListState
import androidx.compose.foundation.selection.selectable
import androidx.compose.foundation.selection.selectableGroup
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.State
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.drawBehind
import androidx.compose.ui.geometry.CornerRadius
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.input.pointer.positionChange
import androidx.compose.ui.input.pointer.util.VelocityTracker
import androidx.compose.ui.platform.LocalLayoutDirection
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.unit.LayoutDirection
import androidx.compose.ui.unit.dp
import com.medbox.app.nativeapp.ui.theme.MedboxThemeTokens
import com.medbox.app.nativeapp.ui.theme.medboxSpatial
import kotlin.math.abs
import kotlin.math.roundToInt
import kotlin.math.sign

internal class InventoryMotion(
    val swipe: Modifier,
    val content: Modifier,
    val position: State<Float>
)

@Composable
internal fun inventoryMotion(
    tab: InventoryFilterTab,
    list: LazyListState,
    enabled: Boolean,
    select: (InventoryFilterTab) -> Unit
): InventoryMotion {
    val reverse = LocalLayoutDirection.current == LayoutDirection.Rtl
    val direction = if (reverse) -1f else 1f
    val reduced = MedboxThemeTokens.reducedMotion
    val gentle = MedboxThemeTokens.gentleMotion
    val spring = medboxSpatial<Float>()
    val tabs = InventoryFilterTab.entries
    var drag by remember { mutableFloatStateOf(0f) }
    val position = animateFloatAsState(tab.ordinal + drag, spring, label = "inventoryTab")
    val entrance = remember { Animatable(0f) }
    var previous by remember { mutableFloatStateOf(tab.ordinal.toFloat()) }
    LaunchedEffect(tab, reduced) {
        val step = (tab.ordinal - previous).sign
        previous = tab.ordinal.toFloat()
        if (step != 0f && list.firstVisibleItemIndex >= 3) list.requestScrollToItem(3)
        entrance.snapTo(if (reduced) 0f else step)
        if (entrance.value != 0f) entrance.animateTo(0f, spring)
    }
    val content = if (reduced) Modifier else Modifier.graphicsLayer {
        translationX = direction * (entrance.value - drag) * (if (gentle) 12.dp else 34.dp).toPx()
        alpha = 1f - .25f * abs(entrance.value)
    }
    val swipe = if (!enabled) Modifier else Modifier.pointerInput(tab, reverse, reduced) {
        awaitEachGesture {
            val down = awaitFirstDown(requireUnconsumed = false)
            // Leave the search field, app bar and vertical list scrolling in control.
            val layout = list.layoutInfo
            val filters = layout.visibleItemsInfo.firstOrNull { it.key == "inv_filters" }
            val y = down.position.y + layout.viewportStartOffset
            val search = layout.visibleItemsInfo.firstOrNull { it.key == "inv_search" }
            val boundary = filters?.offset ?: search?.let { it.offset + it.size }
            if (boundary != null && y < boundary || boundary == null && list.firstVisibleItemIndex < 3) {
                return@awaitEachGesture
            }
            val onTabs = filters != null && y < filters.offset + filters.size
            val distance = if (onTabs) size.width / tabs.size.toFloat() else size.width * .42f
            val velocity = VelocityTracker()
            velocity.addPosition(down.uptimeMillis, down.position)
            var dx = 0f
            val start = awaitHorizontalTouchSlopOrCancellation(down.id) { change, over ->
                change.consume()
                dx = over
            } ?: return@awaitEachGesture
            try {
                val released = horizontalDrag(start.id) { change ->
                    dx += change.positionChange().x
                    velocity.addPosition(change.uptimeMillis, change.position)
                    change.consume()
                    if (!reduced) {
                        val offset = -direction * dx / distance.coerceAtLeast(1f)
                        drag = offset.coerceIn(if (tab.ordinal == 0) 0f else -1f, if (tab == tabs.last()) 0f else 1f)
                    }
                }
                if (released) {
                    val speed = velocity.calculateVelocity().x
                    if (abs(dx) > distance * .4f || (abs(speed) > 700.dp.toPx() && abs(dx) > 12.dp.toPx())) {
                        tabs.getOrNull(tab.ordinal - (direction * dx).sign.toInt())?.let(select)
                    }
                }
            } finally {
                drag = 0f
            }
        }
    }
    return InventoryMotion(swipe, content, position)
}

@Composable
internal fun InventoryFilters(
    selected: InventoryFilterTab,
    counts: Map<InventoryFilterTab, Int>,
    position: State<Float>,
    onSelect: (InventoryFilterTab) -> Unit,
    modifier: Modifier
) {
    val colors = MaterialTheme.colorScheme
    val tabs = InventoryFilterTab.entries
    val pill = RoundedCornerShape(28.dp)
    val current = position.value.coerceIn(0f, tabs.lastIndex.toFloat())
    val nearest = current.roundToInt()
    val stretch = abs(current - nearest) * .34f
    Row(
        horizontalArrangement = Arrangement.SpaceEvenly,
        modifier = modifier.fillMaxWidth().clip(pill).background(colors.surfaceContainerHigh)
            .padding(3.dp).selectableGroup().drawBehind {
                val width = size.width / tabs.size
                val offset = if (layoutDirection == LayoutDirection.Rtl) tabs.lastIndex - current else current
                drawRoundRect(
                    colors.primary,
                    topLeft = Offset((offset - stretch / 2) * width, 0f),
                    size = Size(width * (1f + stretch), size.height),
                    cornerRadius = CornerRadius(25.dp.toPx())
                )
            }
    ) {
        tabs.forEach { item ->
            val count = counts[item] ?: 0
            val source = remember { MutableInteractionSource() }
            val pressed by source.collectIsPressedAsState()
            val scale by animateFloatAsState(if (pressed) .93f else 1f, medboxSpatial(), label = "filterPress")
            val warning = count > 0 && (item == InventoryFilterTab.Empty || item == InventoryFilterTab.Expiring)
            val tint = when {
                item.ordinal == nearest -> colors.onPrimary
                warning -> colors.error
                else -> colors.onSurfaceVariant
            }
            Column(
                horizontalAlignment = Alignment.CenterHorizontally,
                modifier = Modifier.weight(1f).clip(pill).testTag("inv_filter_$item")
                    .selectable(item == selected, interactionSource = source, indication = null,
                        role = Role.Tab, onClick = { onSelect(item) })
                    .graphicsLayer { scaleX = scale; scaleY = scale }
                    .padding(vertical = 7.dp)
            ) {
                Text("$count", style = MaterialTheme.typography.titleLarge, color = tint, maxLines = 1)
                Text(when (item) {
                    InventoryFilterTab.Low -> "偏低"
                    InventoryFilterTab.Empty -> "耗尽"
                    InventoryFilterTab.Expiring -> "效期"
                    InventoryFilterTab.Unset -> "未设"
                    InventoryFilterTab.All -> "全部"
                }, style = MaterialTheme.typography.labelSmall, color = tint, maxLines = 1)
            }
        }
    }
}
