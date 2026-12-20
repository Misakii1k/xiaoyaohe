package com.medbox.app.nativeapp.ui.components

import androidx.compose.animation.core.animateDpAsState
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.ui.Alignment
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.material3.Icon
import com.medbox.app.nativeapp.ui.theme.medboxSpatial
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.defaultMinSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.SegmentedButton
import androidx.compose.material3.SegmentedButtonDefaults
import androidx.compose.material3.SingleChoiceSegmentedButtonRow
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.unit.dp
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.text.style.TextAlign
import com.medbox.app.nativeapp.ui.theme.MedboxSpacing
import com.medbox.app.nativeapp.ui.theme.MedboxThemeTokens

data class MedboxSegmentOption<T>(
    val value: T,
    val label: String,
    val icon: ImageVector? = null
)

/**
 * Single-select segmented control built from the library's segmented buttons, so the selection
 * morphs with the library's own shape and colour animation.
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
    SingleChoiceSegmentedButtonRow(
        modifier = modifier.fillMaxWidth(),
        space = -2.dp
    ) {
        options.forEachIndexed { index, option ->
            val active = option.value == selectedValue
            val weight = animateFloatAsState(
                targetValue = option.label.length.coerceAtLeast(3) + if (active && option.icon != null) 1.2f else 0f,
                animationSpec = medboxSpatial(), label = "segmentWidth"
            )
            val corner = animateDpAsState(if (active) 26.dp else 6.dp, medboxSpatial(), label = "segmentCorner")
            SegmentedButton(
                selected = active,
                onClick = { onSelect(option.value) },
                icon = {},
                shape = RoundedCornerShape(
                    topStart = if (index == 0) 26.dp else corner.value,
                    bottomStart = if (index == 0) 26.dp else corner.value,
                    topEnd = if (index == options.lastIndex) 26.dp else corner.value,
                    bottomEnd = if (index == options.lastIndex) 26.dp else corner.value
                ),
                colors = SegmentedButtonDefaults.colors(
                    activeContainerColor = MaterialTheme.colorScheme.primary,
                    activeContentColor = MaterialTheme.colorScheme.onPrimary,
                    activeBorderColor = MaterialTheme.colorScheme.primary,
                    inactiveContainerColor = MaterialTheme.colorScheme.surfaceContainerHigh,
                    inactiveContentColor = MaterialTheme.colorScheme.onSurfaceVariant,
                    inactiveBorderColor = MaterialTheme.colorScheme.surfaceContainerHigh
                ),
                contentPadding = PaddingValues(horizontal = MedboxSpacing.Space1, vertical = MedboxSpacing.Space2),
                modifier = Modifier
                    .weight(weight.value)
                    .defaultMinSize(minHeight = minHeight)
                    .let { base ->
                        if (itemTagPrefix != null) base.testTag("${itemTagPrefix}_$index") else base
                    }
            ) {
                Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(4.dp)) {
                    if (active && option.icon != null) Icon(option.icon, null, Modifier.size(16.dp))
                    Text(
                        text = option.label,
                        style = if (option.icon != null) MaterialTheme.typography.labelMedium else MaterialTheme.typography.labelLarge,
                        textAlign = TextAlign.Center
                    )
                }
            }
        }
    }
}
