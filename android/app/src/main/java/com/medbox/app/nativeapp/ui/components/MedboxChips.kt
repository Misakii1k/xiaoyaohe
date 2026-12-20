package com.medbox.app.nativeapp.ui.components

import androidx.compose.animation.animateColorAsState
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ColumnScope
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.defaultMinSize
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.role
import androidx.compose.ui.semantics.selected
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.unit.dp
import com.medbox.app.nativeapp.ui.theme.MedboxElevation
import com.medbox.app.nativeapp.ui.theme.MedboxPillShape
import com.medbox.app.nativeapp.ui.theme.MedboxShapes
import com.medbox.app.nativeapp.ui.theme.MedboxSpacing
import com.medbox.app.nativeapp.ui.theme.MedboxThemeTokens
import com.medbox.app.nativeapp.ui.theme.medboxPressScale
import com.medbox.app.nativeapp.ui.theme.medboxTween

enum class MedboxStatusTone {
    Ok,
    Warn,
    Danger,
    Info,
    Muted
}

enum class MedboxSlotKind {
    Morning,
    Noon,
    Evening,
    Bedtime,
    Custom
}

/**
 * Compact non-wrapping status capsule (design/design.md 4.4: never split Chinese badges vertically).
 */
@Composable
fun MedboxStatusBadge(
    label: String,
    tone: MedboxStatusTone,
    modifier: Modifier = Modifier,
    icon: ImageVector? = null
) {
    val extended = MedboxThemeTokens.extendedColors
    val colors = when (tone) {
        MedboxStatusTone.Ok -> extended.ok
        MedboxStatusTone.Warn -> extended.warn
        MedboxStatusTone.Danger -> extended.danger
        MedboxStatusTone.Info -> extended.info
        MedboxStatusTone.Muted -> extended.muted
    }
    Surface(
        shape = MedboxPillShape,
        color = colors.bg,
        contentColor = colors.fg,
        border = BorderStroke(MedboxElevation.BorderWidth, colors.border),
        modifier = modifier
    ) {
        Row(
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.Center,
            modifier = Modifier.padding(horizontal = MedboxSpacing.Space3, vertical = 4.dp)
        ) {
            if (icon != null) {
                Icon(
                    imageVector = icon,
                    contentDescription = null,
                    modifier = Modifier.size(16.dp)
                )
                Spacer(modifier = Modifier.width(MedboxSpacing.Space1))
            }
            Text(
                text = label,
                style = MaterialTheme.typography.labelMedium,
                maxLines = 1,
                softWrap = false
            )
        }
    }
}

/**
 * Interactive or display time-slot chip with isolated slot palette and >= 48dp touch target when clickable.
 */
@Composable
fun MedboxSlotChip(
    label: String,
    slotKind: MedboxSlotKind,
    selected: Boolean = false,
    onClick: (() -> Unit)? = null,
    modifier: Modifier = Modifier,
    icon: ImageVector? = null,
    contentDescriptionText: String? = null
) {
    val extended = MedboxThemeTokens.extendedColors
    val minHeight = MedboxThemeTokens.minTouchTarget
    val accent = when (slotKind) {
        MedboxSlotKind.Morning -> extended.morning
        MedboxSlotKind.Noon -> extended.noon
        MedboxSlotKind.Evening -> extended.evening
        MedboxSlotKind.Bedtime -> extended.bedtime
        MedboxSlotKind.Custom -> com.medbox.app.nativeapp.ui.theme.SlotAccentColors(
            fg = MaterialTheme.colorScheme.onPrimaryContainer,
            bg = MaterialTheme.colorScheme.primaryContainer
        )
    }

    val containerColor by animateColorAsState(
        targetValue = if (selected) MaterialTheme.colorScheme.primary else accent.bg,
        animationSpec = medboxTween(),
        label = "slot_chip_container"
    )
    val contentColor by animateColorAsState(
        targetValue = if (selected) MaterialTheme.colorScheme.onPrimary else accent.fg,
        animationSpec = medboxTween(),
        label = "slot_chip_content"
    )
    val borderColor by animateColorAsState(
        targetValue = if (selected) {
            MaterialTheme.colorScheme.primary
        } else {
            MaterialTheme.colorScheme.outlineVariant
        },
        animationSpec = medboxTween(),
        label = "slot_chip_border"
    )
    val border = BorderStroke(
        if (selected) MedboxElevation.SelectedBorderWidth else MedboxElevation.BorderWidth,
        borderColor
    )

    val chipContent: @Composable () -> Unit = {
        Row(
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.Center,
            modifier = Modifier.padding(horizontal = MedboxSpacing.Space3, vertical = MedboxSpacing.Space2)
        ) {
            if (icon != null) {
                Icon(
                    imageVector = icon,
                    contentDescription = null,
                    modifier = Modifier.size(18.dp)
                )
                Spacer(modifier = Modifier.width(MedboxSpacing.Space1))
            }
            Text(
                text = label,
                style = MaterialTheme.typography.labelMedium,
                maxLines = 1,
                softWrap = false
            )
        }
    }

    if (onClick != null) {
        Surface(
            onClick = onClick,
            shape = MedboxPillShape,
            color = containerColor,
            contentColor = contentColor,
            border = border,
            modifier = modifier
                .defaultMinSize(minWidth = minHeight, minHeight = minHeight)
                .semantics {
                    role = Role.Checkbox
                    this.selected = selected
                    if (contentDescriptionText != null) {
                        contentDescription = contentDescriptionText
                    }
                }
        ) {
            Box(contentAlignment = Alignment.Center) { chipContent() }
        }
    } else {
        Surface(
            shape = MedboxPillShape,
            color = containerColor,
            contentColor = contentColor,
            border = border,
            modifier = modifier
        ) {
            chipContent()
        }
    }
}

/**
 * Dense grid card with lightweight 2dp primary outline selection state (no full solid tint or bulky checkmark).
 */
@Composable
fun MedboxSelectableCard(
    selected: Boolean,
    onClick: () -> Unit,
    modifier: Modifier = Modifier,
    contentDescriptionText: String? = null,
    content: @Composable ColumnScope.() -> Unit
) {
    val minTarget = MedboxThemeTokens.minTouchTarget
    val interactionSource = remember { MutableInteractionSource() }
    val borderColor by animateColorAsState(
        targetValue = if (selected) {
            MaterialTheme.colorScheme.primary
        } else {
            MaterialTheme.colorScheme.outlineVariant
        },
        animationSpec = medboxTween(),
        label = "selectable_card_border"
    )
    val border = BorderStroke(
        if (selected) MedboxElevation.SelectedBorderWidth else MedboxElevation.BorderWidth,
        borderColor
    )

    Surface(
        onClick = onClick,
        shape = MedboxShapes.large,
        color = MaterialTheme.colorScheme.surface,
        contentColor = MaterialTheme.colorScheme.onSurface,
        border = border,
        tonalElevation = MedboxElevation.None,
        shadowElevation = MedboxElevation.Card,
        interactionSource = interactionSource,
        modifier = modifier
            .defaultMinSize(minHeight = minTarget)
            .medboxPressScale(interactionSource, pressedScale = 0.98f)
            .semantics {
                this.selected = selected
                if (contentDescriptionText != null) {
                    contentDescription = contentDescriptionText
                }
            }
    ) {
        Column(
            modifier = Modifier.padding(MedboxSpacing.Space4),
            content = content
        )
    }
}
