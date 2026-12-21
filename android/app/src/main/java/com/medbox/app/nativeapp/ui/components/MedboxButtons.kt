package com.medbox.app.nativeapp.ui.components

import androidx.compose.animation.core.animateDpAsState
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.core.snap
import androidx.compose.animation.core.spring
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.interaction.collectIsPressedAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.remember
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.graphicsLayer
import com.medbox.app.nativeapp.ui.theme.MedboxAccents
import com.medbox.app.nativeapp.ui.theme.medboxSpatial
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.defaultMinSize
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.FilledTonalButton
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.role
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.semantics.stateDescription
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import com.medbox.app.nativeapp.ui.theme.MedboxElevation
import com.medbox.app.nativeapp.ui.theme.MedboxPillShape
import com.medbox.app.nativeapp.ui.theme.MedboxSpacing
import com.medbox.app.nativeapp.ui.theme.MedboxThemeTokens

enum class MedboxButtonVariant {
    Filled,
    Tonal,
    Outlined,
    Danger,
    Text
}

@Composable
fun MedboxButton(
    text: String,
    onClick: () -> Unit,
    modifier: Modifier = Modifier,
    variant: MedboxButtonVariant = MedboxButtonVariant.Filled,
    leadingIcon: ImageVector? = null,
    enabled: Boolean = true,
    loading: Boolean = false,
    contentDescriptionOverride: String? = null
) {
    val minHeight = MedboxThemeTokens.minTouchTarget
    val interactions = remember { MutableInteractionSource() }
    val pressed by interactions.collectIsPressedAsState()
    val radius by animateDpAsState(
        if (pressed) 12.dp else 26.dp, medboxSpatial(), label = "buttonCorner"
    )
    val pressScale by animateFloatAsState(
        targetValue = if (pressed) 0.96f else 1f,
        animationSpec = if (MedboxThemeTokens.reducedMotion) snap() else spring(dampingRatio = 0.55f, stiffness = 600f),
        label = "buttonPressScale"
    )
    val shape = RoundedCornerShape(radius)
    val effectiveEnabled = enabled && !loading

    val semanticsModifier = modifier
        .graphicsLayer {
            scaleX = pressScale
            scaleY = pressScale
        }
        .defaultMinSize(minWidth = minHeight, minHeight = minHeight)
        .heightIn(min = minHeight)
        .semantics {
            if (contentDescriptionOverride != null) {
                contentDescription = contentDescriptionOverride
            }
            if (loading) {
                stateDescription = "处理中"
            }
        }

    val padding = PaddingValues(horizontal = MedboxSpacing.Space3, vertical = MedboxSpacing.Space2)

    val content: @Composable () -> Unit = {
        Row(
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.Center
        ) {
            if (loading) {
                CircularProgressIndicator(
                    modifier = Modifier.size(18.dp),
                    strokeWidth = 2.dp,
                    color = when (variant) {
                        MedboxButtonVariant.Filled -> MaterialTheme.colorScheme.onPrimary
                        MedboxButtonVariant.Danger -> MaterialTheme.colorScheme.onError
                        MedboxButtonVariant.Tonal -> MaterialTheme.colorScheme.onPrimaryContainer
                        MedboxButtonVariant.Outlined, MedboxButtonVariant.Text -> MaterialTheme.colorScheme.primary
                    }
                )
                Spacer(modifier = Modifier.width(MedboxSpacing.Space2))
            } else if (leadingIcon != null) {
                Icon(
                    imageVector = leadingIcon,
                    contentDescription = null,
                    modifier = Modifier.size(18.dp)
                )
                Spacer(modifier = Modifier.width(MedboxSpacing.Space2))
            }
            Text(
                text = text,
                style = MaterialTheme.typography.labelLarge,
                textAlign = TextAlign.Center
            )
        }
    }

    when (variant) {
        MedboxButtonVariant.Filled -> Button(
            onClick = onClick,
            enabled = effectiveEnabled,
            shape = shape,
            interactionSource = interactions,
            contentPadding = padding,
            colors = ButtonDefaults.buttonColors(
                containerColor = MaterialTheme.colorScheme.primary,
                contentColor = MaterialTheme.colorScheme.onPrimary
            ),
            modifier = semanticsModifier
        ) { content() }

        MedboxButtonVariant.Tonal -> FilledTonalButton(
            onClick = onClick,
            enabled = effectiveEnabled,
            shape = shape,
            interactionSource = interactions,
            contentPadding = padding,
            colors = ButtonDefaults.filledTonalButtonColors(
                containerColor = MaterialTheme.colorScheme.primaryContainer,
                contentColor = MaterialTheme.colorScheme.onPrimaryContainer
            ),
            modifier = semanticsModifier
        ) { content() }

        MedboxButtonVariant.Outlined -> OutlinedButton(
            onClick = onClick,
            enabled = effectiveEnabled,
            shape = shape,
            interactionSource = interactions,
            contentPadding = padding,
            border = BorderStroke(MedboxElevation.BorderWidth, MaterialTheme.colorScheme.outline),
            colors = ButtonDefaults.outlinedButtonColors(
                containerColor = MaterialTheme.colorScheme.surface,
                contentColor = MaterialTheme.colorScheme.primary
            ),
            modifier = semanticsModifier
        ) { content() }

        MedboxButtonVariant.Danger -> Button(
            onClick = onClick,
            enabled = effectiveEnabled,
            shape = shape,
            interactionSource = interactions,
            contentPadding = padding,
            colors = ButtonDefaults.buttonColors(
                containerColor = MaterialTheme.colorScheme.error,
                contentColor = MaterialTheme.colorScheme.onError
            ),
            modifier = semanticsModifier
        ) { content() }

        MedboxButtonVariant.Text -> TextButton(
            onClick = onClick,
            enabled = effectiveEnabled,
            shape = shape,
            interactionSource = interactions,
            contentPadding = padding,
            colors = ButtonDefaults.textButtonColors(
                contentColor = MaterialTheme.colorScheme.primary
            ),
            modifier = semanticsModifier
        ) { content() }
    }
}

@Composable
fun MedboxTopbarPill(
    label: String,
    onClick: () -> Unit,
    modifier: Modifier = Modifier,
    icon: ImageVector? = null,
    contentDescriptionText: String = label
) {
    val minHeight = MedboxThemeTokens.minTouchTarget
    val interactions = remember { MutableInteractionSource() }
    val pressed by interactions.collectIsPressedAsState()
    val pressScale by animateFloatAsState(
        targetValue = if (pressed) 0.94f else 1f,
        animationSpec = if (MedboxThemeTokens.reducedMotion) snap() else spring(dampingRatio = 0.55f, stiffness = 600f),
        label = "topbarPillScale"
    )
    val energyBorder = remember { Brush.horizontalGradient(MedboxAccents.intelligence) }
    Surface(
        onClick = onClick,
        shape = MedboxPillShape,
        color = MaterialTheme.colorScheme.surface,
        contentColor = MaterialTheme.colorScheme.primary,
        border = BorderStroke(1.5.dp, energyBorder),
        shadowElevation = 2.dp,
        interactionSource = interactions,
        modifier = modifier
            .graphicsLayer {
                scaleX = pressScale
                scaleY = pressScale
            }
            .defaultMinSize(minWidth = minHeight, minHeight = minHeight)
            .semantics {
                role = Role.Button
                contentDescription = contentDescriptionText
            }
    ) {
        Row(
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.Center,
            modifier = Modifier.defaultMinSize(minHeight = minHeight)
        ) {
            Spacer(modifier = Modifier.width(MedboxSpacing.Space3))
            if (icon != null) {
                Icon(
                    imageVector = icon,
                    contentDescription = null,
                    tint = MedboxAccents.jade,
                    modifier = Modifier.size(18.dp)
                )
                Spacer(modifier = Modifier.width(MedboxSpacing.Space1))
            }
            Text(
                text = label,
                style = MaterialTheme.typography.labelMedium,
            )
            Spacer(modifier = Modifier.width(MedboxSpacing.Space3))
        }
    }
}

@Composable
fun MedboxIconButton(
    icon: ImageVector,
    contentDescriptionText: String,
    onClick: () -> Unit,
    modifier: Modifier = Modifier,
    enabled: Boolean = true,
    tint: androidx.compose.ui.graphics.Color = MaterialTheme.colorScheme.onSurface
) {
    val minSize = MedboxThemeTokens.minTouchTarget
    IconButton(
        onClick = onClick,
        enabled = enabled,
        modifier = modifier.defaultMinSize(minWidth = minSize, minHeight = minSize)
    ) {
        Icon(
            imageVector = icon,
            contentDescription = contentDescriptionText,
            modifier = Modifier.size(if (MedboxThemeTokens.careMode) 24.dp else 20.dp),
            tint = if (enabled) tint else MaterialTheme.colorScheme.onSurfaceVariant
        )
    }
}
