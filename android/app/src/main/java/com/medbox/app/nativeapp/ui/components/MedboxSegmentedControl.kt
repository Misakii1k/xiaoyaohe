package com.medbox.app.nativeapp.ui.components

import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.core.animateDpAsState
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.core.snap
import androidx.compose.animation.core.spring
import androidx.compose.animation.expandHorizontally
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.scaleIn
import androidx.compose.animation.scaleOut
import androidx.compose.animation.shrinkHorizontally
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.interaction.collectIsPressedAsState
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.defaultMinSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.SegmentedButton
import androidx.compose.material3.SegmentedButtonDefaults
import androidx.compose.material3.SingleChoiceSegmentedButtonRow
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import com.medbox.app.nativeapp.ui.theme.MedboxSpacing
import com.medbox.app.nativeapp.ui.theme.MedboxThemeTokens

data class MedboxSegmentOption<T>(
    val value: T,
    val label: String,
    val icon: ImageVector? = null
)

/**
 * Material 3 Expressive single-select segmented control with lively three-segment shape morphing:
 * the selected segment elastically expands in width and morphs its corners into a full pill (26dp)
 * with bouncy spring physics, while unselected segments stay tucked at 6dp inner corners.
 */
@Composable
fun <T> MedboxSegmentedControl(
    options: List<MedboxSegmentOption<T>>,
    selectedValue: T,
    onSelect: (T) -> Unit,
    modifier: Modifier = Modifier,
    itemTagPrefix: String? = null,
    itemTagProvider: ((Int, MedboxSegmentOption<T>) -> String)? = null
) {
    val reducedMotion = MedboxThemeTokens.reducedMotion
    val minHeight = MedboxThemeTokens.minTouchTarget
    val livelyWidthSpring = if (reducedMotion) snap<Float>() else spring(dampingRatio = 0.56f, stiffness = 460f)
    val livelyCornerSpring = if (reducedMotion) snap<Dp>() else spring(dampingRatio = 0.54f, stiffness = 480f)
    val livelyPressSpring = if (reducedMotion) snap<Float>() else spring(dampingRatio = 0.50f, stiffness = 620f)

    SingleChoiceSegmentedButtonRow(
        modifier = modifier.fillMaxWidth(),
        space = 2.dp
    ) {
        options.forEachIndexed { index, option ->
            val active = option.value == selectedValue
            val interactions = remember { MutableInteractionSource() }
            val pressed by interactions.collectIsPressedAsState()

            val weight by animateFloatAsState(
                targetValue = option.label.length.coerceAtLeast(3) + if (active) (if (option.icon != null) 1.8f else 0.7f) else 0f,
                animationSpec = livelyWidthSpring,
                label = "segmentWidth"
            )
            val corner by animateDpAsState(
                targetValue = when {
                    pressed -> 12.dp
                    active -> 26.dp
                    else -> 6.dp
                },
                animationSpec = livelyCornerSpring,
                label = "segmentCorner"
            )
            val pressScale by animateFloatAsState(
                targetValue = if (pressed) 0.95f else 1f,
                animationSpec = livelyPressSpring,
                label = "segmentPressScale"
            )

            SegmentedButton(
                selected = active,
                onClick = { onSelect(option.value) },
                icon = {},
                interactionSource = interactions,
                shape = RoundedCornerShape(
                    topStart = if (index == 0) 26.dp else corner,
                    bottomStart = if (index == 0) 26.dp else corner,
                    topEnd = if (index == options.lastIndex) 26.dp else corner,
                    bottomEnd = if (index == options.lastIndex) 26.dp else corner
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
                    .weight(weight)
                    .graphicsLayer {
                        scaleX = pressScale
                        scaleY = pressScale
                    }
                    .defaultMinSize(minHeight = minHeight)
                    .let { base ->
                        val tag = itemTagProvider?.invoke(index, option)
                            ?: itemTagPrefix?.let { "${it}_$index" }
                        if (tag != null) base.testTag(tag) else base
                    }
            ) {
                Row(
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(4.dp)
                ) {
                    if (option.icon != null) {
                        AnimatedVisibility(
                            visible = active,
                            enter = if (reducedMotion) fadeIn(snap()) else expandHorizontally(
                                animationSpec = spring(dampingRatio = 0.58f, stiffness = 500f)
                            ) + scaleIn(
                                initialScale = 0.5f,
                                animationSpec = spring(dampingRatio = 0.55f, stiffness = 520f)
                            ) + fadeIn(),
                            exit = if (reducedMotion) fadeOut(snap()) else shrinkHorizontally() + scaleOut(targetScale = 0.6f) + fadeOut()
                        ) {
                            Icon(option.icon, null, Modifier.size(16.dp))
                        }
                    }
                    Text(
                        text = option.label,
                        style = if (option.icon != null) MaterialTheme.typography.labelMedium else MaterialTheme.typography.labelLarge,
                        fontWeight = if (active) FontWeight.SemiBold else FontWeight.Medium,
                        textAlign = TextAlign.Center,
                        maxLines = 1,
                        softWrap = false,
                        overflow = TextOverflow.Ellipsis
                    )
                }
            }
        }
    }
}
