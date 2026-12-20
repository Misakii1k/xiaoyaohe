package com.medbox.app.nativeapp.ui.components

import androidx.compose.animation.animateColorAsState
import androidx.compose.animation.core.tween
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.defaultMinSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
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
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import com.medbox.app.nativeapp.ui.theme.MedboxElevation
import com.medbox.app.nativeapp.ui.theme.MedboxShapes
import com.medbox.app.nativeapp.ui.theme.MedboxSpacing
import com.medbox.app.nativeapp.ui.theme.MedboxThemeTokens

data class MedboxSegmentOption<T>(
    val value: T,
    val label: String
)

@Composable
fun <T> MedboxSegmentedControl(
    options: List<MedboxSegmentOption<T>>,
    selectedValue: T,
    onSelect: (T) -> Unit,
    modifier: Modifier = Modifier,
    itemTagPrefix: String? = null
) {
    val minHeight = MedboxThemeTokens.minTouchTarget
    val reducedMotion = MedboxThemeTokens.reducedMotion

    Surface(
        shape = MedboxShapes.medium,
        color = MaterialTheme.colorScheme.surfaceContainer,
        border = BorderStroke(MedboxElevation.BorderWidth, MaterialTheme.colorScheme.outlineVariant),
        modifier = modifier.fillMaxWidth()
    ) {
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .padding(MedboxSpacing.Space1)
                .selectableGroup(),
            horizontalArrangement = Arrangement.spacedBy(MedboxSpacing.Space1),
            verticalAlignment = Alignment.CenterVertically
        ) {
            options.forEachIndexed { index, option ->
                val isSelected = option.value == selectedValue
                val targetBg = if (isSelected) {
                    MaterialTheme.colorScheme.primary
                } else {
                    MaterialTheme.colorScheme.surfaceContainer
                }
                val targetFg = if (isSelected) {
                    MaterialTheme.colorScheme.onPrimary
                } else {
                    MaterialTheme.colorScheme.onSurfaceVariant
                }
                val bg by animateColorAsState(
                    targetValue = targetBg,
                    animationSpec = tween(durationMillis = if (reducedMotion) 0 else 180),
                    label = "segment_bg"
                )
                val fg by animateColorAsState(
                    targetValue = targetFg,
                    animationSpec = tween(durationMillis = if (reducedMotion) 0 else 180),
                    label = "segment_fg"
                )
                val itemModifier = Modifier
                    .weight(1f)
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
                    color = bg,
                    contentColor = fg,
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
