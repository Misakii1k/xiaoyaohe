package com.medbox.app.nativeapp.ui.components

import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.defaultMinSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.SegmentedButton
import androidx.compose.material3.SegmentedButtonDefaults
import androidx.compose.material3.SingleChoiceSegmentedButtonRow
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.text.style.TextOverflow
import com.medbox.app.nativeapp.ui.theme.MedboxSpacing
import com.medbox.app.nativeapp.ui.theme.MedboxThemeTokens

data class MedboxSegmentOption<T>(
    val value: T,
    val label: String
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
        space = MedboxSpacing.Space1
    ) {
        options.forEachIndexed { index, option ->
            SegmentedButton(
                selected = option.value == selectedValue,
                onClick = { onSelect(option.value) },
                shape = SegmentedButtonDefaults.itemShape(index = index, count = options.size),
                colors = SegmentedButtonDefaults.colors(
                    activeContainerColor = MaterialTheme.colorScheme.primary,
                    activeContentColor = MaterialTheme.colorScheme.onPrimary,
                    activeBorderColor = MaterialTheme.colorScheme.primary,
                    inactiveContainerColor = MaterialTheme.colorScheme.surface,
                    inactiveContentColor = MaterialTheme.colorScheme.onSurfaceVariant,
                    inactiveBorderColor = MaterialTheme.colorScheme.outlineVariant
                ),
                contentPadding = PaddingValues(horizontal = MedboxSpacing.Space2),
                modifier = Modifier
                    .weight(1f)
                    .defaultMinSize(minHeight = minHeight)
                    .let { base ->
                        if (itemTagPrefix != null) base.testTag("${itemTagPrefix}_$index") else base
                    }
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
