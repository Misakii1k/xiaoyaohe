package com.medbox.app.nativeapp.ui.components

import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.IntrinsicSize
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.defaultMinSize
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.offset
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.selection.selectable
import androidx.compose.foundation.selection.selectableGroup
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.lerp
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.IntOffset
import androidx.compose.ui.unit.dp
import com.medbox.app.nativeapp.ui.theme.MedboxElevation
import com.medbox.app.nativeapp.ui.theme.MedboxShapes
import com.medbox.app.nativeapp.ui.theme.MedboxSpacing
import com.medbox.app.nativeapp.ui.theme.MedboxThemeTokens
import com.medbox.app.nativeapp.ui.theme.medboxSpring
import kotlin.math.abs

data class MedboxSegmentOption<T>(
    val value: T,
    val label: String
)

/**
 * Single-select segmented control with one sliding selection pill.
 * The pill position drives the label colors, so text and background always move together.
 */
@Composable
fun <T> MedboxSegmentedControl(
    options: List<MedboxSegmentOption<T>>,
    selectedValue: T,
    onSelect: (T) -> Unit,
    modifier: Modifier = Modifier,
    itemTagPrefix: String? = null
) {
    val minHeight = MedboxThemeTokens.minTouchTarget
    val gap = MedboxSpacing.Space1
    val selectedIndex = options.indexOfFirst { it.value == selectedValue }.coerceAtLeast(0)
    val indicatorPosition by animateFloatAsState(
        targetValue = selectedIndex.toFloat(),
        animationSpec = medboxSpring(dampingRatio = 0.85f, stiffness = 500f),
        label = "segment_indicator"
    )
    val unselectedFg = MaterialTheme.colorScheme.onSurfaceVariant
    val selectedFg = MaterialTheme.colorScheme.onPrimary

    Surface(
        shape = MedboxShapes.medium,
        color = MaterialTheme.colorScheme.surfaceContainer,
        border = BorderStroke(MedboxElevation.BorderWidth, MaterialTheme.colorScheme.outlineVariant),
        modifier = modifier.fillMaxWidth()
    ) {
        BoxWithConstraints(
            modifier = Modifier
                .fillMaxWidth()
                .padding(MedboxSpacing.Space1)
        ) {
            val itemWidth = (maxWidth - gap * (options.size - 1)) / options.size.coerceAtLeast(1)
            // The pill lives behind the row and is moved by offset, so it never takes part in the row's layout.
            Box(modifier = Modifier.matchParentSize()) {
                Box(
                    modifier = Modifier
                        .offset { IntOffset(((itemWidth + gap) * indicatorPosition).roundToPx(), 0) }
                        .width(itemWidth)
                        .fillMaxHeight()
                        .clip(MedboxShapes.small)
                        .background(MaterialTheme.colorScheme.primary)
                )
            }
            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .height(IntrinsicSize.Min)
                    .selectableGroup(),
                horizontalArrangement = Arrangement.spacedBy(gap),
                verticalAlignment = Alignment.CenterVertically
            ) {
                options.forEachIndexed { index, option ->
                    val isSelected = option.value == selectedValue
                    val proximity = (1f - abs(indicatorPosition - index)).coerceIn(0f, 1f)
                    val itemModifier = Modifier
                        .weight(1f)
                        .fillMaxHeight()
                        .defaultMinSize(minHeight = minHeight)
                        .clip(MedboxShapes.small)
                        .selectable(
                            selected = isSelected,
                            onClick = { onSelect(option.value) },
                            role = Role.Tab
                        )
                        .let { base ->
                            if (itemTagPrefix != null) base.testTag("${itemTagPrefix}_$index") else base
                        }

                    Surface(
                        shape = MedboxShapes.small,
                        color = Color.Transparent,
                        contentColor = lerp(unselectedFg, selectedFg, proximity),
                        modifier = itemModifier
                    ) {
                        Box(
                            contentAlignment = Alignment.Center,
                            modifier = Modifier
                                .defaultMinSize(minHeight = minHeight)
                                .padding(horizontal = MedboxSpacing.Space2)
                        ) {
                            Text(
                                text = option.label,
                                style = MaterialTheme.typography.labelLarge,
                                maxLines = 1,
                                softWrap = false,
                                overflow = TextOverflow.Ellipsis
                            )
                        }
                    }
                }
            }
        }
    }
}
