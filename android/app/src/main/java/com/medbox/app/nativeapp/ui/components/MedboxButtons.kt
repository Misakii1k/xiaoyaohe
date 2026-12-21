package com.medbox.app.nativeapp.ui.components

import androidx.compose.animation.core.animateDpAsState
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.core.snap
import androidx.compose.animation.core.spring
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.interaction.collectIsPressedAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.wrapContentWidth
import androidx.compose.ui.draw.clipToBounds
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.semantics.clearAndSetSemantics
import androidx.compose.ui.semantics.onClick as accessibilityClick
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.role
import androidx.compose.material3.Surface
import androidx.compose.runtime.remember
import androidx.compose.ui.graphics.graphicsLayer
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
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.AutoAwesome
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.FilledTonalButton
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.semantics.stateDescription
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import com.medbox.app.nativeapp.ui.theme.MedboxElevation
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

internal val LocalAssistantIntroduced = androidx.compose.runtime.staticCompositionLocalOf<androidx.compose.runtime.MutableState<Boolean>?> { null }

@Composable
fun MedboxAssistantButton(onClick: () -> Unit, modifier: Modifier = Modifier) {
    val introduced = LocalAssistantIntroduced.current
    val reduced = MedboxThemeTokens.reducedMotion
    val gentle = MedboxThemeTokens.gentleMotion
    var expanded by remember { mutableStateOf(false) }
    var emphasized by remember { mutableStateOf(false) }
    LaunchedEffect(introduced, reduced) {
        if (introduced == null || introduced.value) return@LaunchedEffect
        introduced.value = true
        try {
            kotlinx.coroutines.delay(280)
            emphasized = true
            kotlinx.coroutines.delay(140)
            expanded = true
            kotlinx.coroutines.delay(1850)
        } finally {
            expanded = false
            emphasized = false
        }
    }
    val reveal by animateFloatAsState(
        if (expanded) 1f else 0f,
        if (reduced || gentle) medboxSpatial() else spring(dampingRatio = .63f, stiffness = 245f),
        label = "assistantPillWidth"
    )
    val scale by animateFloatAsState(if (emphasized && !reduced) 1.32f else 1f,
        medboxSpatial(), label = "assistantStar")
    val colors = MaterialTheme.colorScheme
    val tap = maxOf(48.dp, MedboxThemeTokens.minTouchTarget)
    val textStyle = MaterialTheme.typography.labelLarge
    val length = with(LocalDensity.current) { textStyle.fontSize.toDp() * 3.9f + 12.dp }
    val progress = reveal.coerceIn(0f, 1f)
    Surface(
        onClick = onClick,
        color = colors.primaryContainer.copy(alpha = progress),
        shape = androidx.compose.foundation.shape.CircleShape,
        modifier = modifier.clearAndSetSemantics {
            role = Role.Button
            contentDescription = "AI 助手"
            accessibilityClick { onClick(); true }
        }
    ) {
        Row(verticalAlignment = Alignment.CenterVertically) {
            Box(Modifier.size(tap), contentAlignment = Alignment.Center) {
                Icon(Icons.Rounded.AutoAwesome, null, tint = colors.primary,
                    modifier = Modifier.size(if (MedboxThemeTokens.careMode) 24.dp else 20.dp)
                        .graphicsLayer { scaleX = scale; scaleY = scale })
            }
            Box(Modifier.width(length * reveal.coerceAtLeast(0f)).clipToBounds()) {
                Text("AI 助手", color = colors.onPrimaryContainer, style = textStyle, maxLines = 1,
                    modifier = Modifier.wrapContentWidth(Alignment.Start, unbounded = true)
                        .graphicsLayer { alpha = progress })
            }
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
