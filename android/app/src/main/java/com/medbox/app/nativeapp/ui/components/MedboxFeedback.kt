package com.medbox.app.nativeapp.ui.components

import androidx.compose.animation.core.Animatable
import androidx.compose.animation.core.LinearEasing
import androidx.compose.animation.core.tween
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.defaultMinSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.Add
import androidx.compose.foundation.Image
import androidx.compose.ui.res.painterResource
import androidx.compose.material.icons.rounded.ErrorOutline
import androidx.compose.material.icons.rounded.Inbox
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.SnackbarData
import androidx.compose.material3.SnackbarDuration
import androidx.compose.material3.SnackbarHost
import androidx.compose.material3.SnackbarHostState
import androidx.compose.material3.SnackbarVisuals
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.semantics.LiveRegionMode
import androidx.compose.ui.semantics.liveRegion
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import com.medbox.app.nativeapp.ui.theme.MedboxElevation
import com.medbox.app.nativeapp.ui.theme.MedboxPillShape
import com.medbox.app.nativeapp.ui.theme.MedboxShapes
import com.medbox.app.nativeapp.ui.theme.MedboxSpacing
import com.medbox.app.nativeapp.ui.theme.MedboxThemeTokens
import kotlinx.coroutines.delay

const val MEDBOX_UNDO_WINDOW_MS = 5_000L

data class MedboxSnackbarVisuals(
    override val message: String,
    override val actionLabel: String? = null,
    override val withDismissAction: Boolean = false,
    override val duration: SnackbarDuration = if (actionLabel != null) SnackbarDuration.Indefinite else SnackbarDuration.Short,
    val autoDismissMs: Long = if (actionLabel != null) MEDBOX_UNDO_WINDOW_MS else 3_000L
) : SnackbarVisuals

/**
 * Solid high-contrast Snackbar host with a 5-second countdown indicator and >= 48dp Undo button.
 */
@Composable
fun MedboxSnackbarHost(
    hostState: SnackbarHostState,
    modifier: Modifier = Modifier
) {
    SnackbarHost(
        hostState = hostState,
        modifier = modifier.padding(horizontal = MedboxSpacing.Space4, vertical = MedboxSpacing.Space2)
    ) { data ->
        MedboxSnackbarCard(data = data)
    }
}

@Composable
private fun MedboxSnackbarCard(data: SnackbarData) {
    val visuals = data.visuals
    val custom = visuals as? MedboxSnackbarVisuals
    val totalMs = custom?.autoDismissMs ?: if (visuals.actionLabel != null) MEDBOX_UNDO_WINDOW_MS else 3_000L
    val hasAction = !visuals.actionLabel.isNullOrBlank()
    val minHeight = MedboxThemeTokens.minTouchTarget
    val reducedMotion = MedboxThemeTokens.reducedMotion
    val progress = remember(data) { Animatable(1f) }

    // Visual countdown bar runs on frame clock; never couple dismissal to animator scale,
    // otherwise ANIMATOR_DURATION_SCALE=0 (reduced motion) would dismiss the 5s Undo bar instantly.
    LaunchedEffect(data, reducedMotion) {
        if (hasAction || custom != null) {
            progress.snapTo(1f)
            if (!reducedMotion) {
                progress.animateTo(
                    targetValue = 0f,
                    animationSpec = tween(durationMillis = totalMs.toInt(), easing = LinearEasing)
                )
            }
        }
    }

    // Wall-clock dismissal guarantees the full 5-second undo window even under reduced motion.
    LaunchedEffect(data) {
        delay(totalMs)
        data.dismiss()
    }

    Surface(
        shape = MedboxShapes.medium,
        color = MaterialTheme.colorScheme.inverseSurface,
        contentColor = MaterialTheme.colorScheme.inverseOnSurface,
        border = BorderStroke(MedboxElevation.BorderWidth, MaterialTheme.colorScheme.outline),
        shadowElevation = MedboxElevation.Raised,
        modifier = Modifier
            .fillMaxWidth()
            .semantics { liveRegion = LiveRegionMode.Polite }
    ) {
        Column(modifier = Modifier.fillMaxWidth()) {
            Row(
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.SpaceBetween,
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(horizontal = MedboxSpacing.Space4, vertical = MedboxSpacing.Space2)
            ) {
                Text(
                    text = visuals.message,
                    style = MaterialTheme.typography.bodyMedium,
                    color = MaterialTheme.colorScheme.inverseOnSurface,
                    modifier = Modifier.weight(1f)
                )
                if (hasAction) {
                    TextButton(
                        onClick = { data.performAction() },
                        modifier = Modifier.defaultMinSize(minWidth = minHeight, minHeight = minHeight)
                    ) {
                        Text(
                            text = visuals.actionLabel.orEmpty(),
                            style = MaterialTheme.typography.labelLarge,
                            color = MaterialTheme.colorScheme.inversePrimary,
                        )
                    }
                }
            }
            if (hasAction) {
                Box(
                    modifier = Modifier
                        .fillMaxWidth()
                        .height(3.dp)
                        .background(MaterialTheme.colorScheme.inverseOnSurface.copy(alpha = 0.16f))
                ) {
                    Box(
                        modifier = Modifier
                            .fillMaxWidth(progress.value.coerceIn(0f, 1f))
                            .height(3.dp)
                            .clip(MedboxPillShape)
                            .background(MaterialTheme.colorScheme.inversePrimary)
                    )
                }
            }
        }
    }
}

/**
 * Authentic empty-state card (never shows fabricated sample medications or records).
 */
@Composable
fun MedboxEmptyState(
    title: String,
    description: String,
    modifier: Modifier = Modifier,
    icon: ImageVector = Icons.Rounded.Inbox,
    primaryActionLabel: String? = null,
    onPrimaryAction: (() -> Unit)? = null,
    secondaryActionLabel: String? = null,
    onSecondaryAction: (() -> Unit)? = null,
    @androidx.annotation.DrawableRes illustration: Int? = null
) {
    Surface(
        shape = MedboxShapes.extraLarge,
        color = MaterialTheme.colorScheme.surface,
        modifier = modifier.fillMaxWidth()
    ) {
        Column(
            horizontalAlignment = Alignment.CenterHorizontally,
            verticalArrangement = Arrangement.spacedBy(MedboxSpacing.Space2),
            modifier = Modifier.fillMaxWidth().padding(horizontal = 20.dp, vertical = 26.dp)
        ) {
            if (illustration != null) {
                Image(
                    painter = painterResource(illustration),
                    contentDescription = null,
                    modifier = Modifier.fillMaxWidth().height(146.dp)
                )
                Spacer(Modifier.height(8.dp))
            } else Surface(
                shape = MedboxPillShape,
                color = MaterialTheme.colorScheme.primaryContainer,
                modifier = Modifier.size(56.dp)
            ) {
                Box(contentAlignment = Alignment.Center) {
                    Icon(
                        imageVector = icon,
                        contentDescription = null,
                        tint = MaterialTheme.colorScheme.onPrimaryContainer,
                        modifier = Modifier.size(28.dp)
                    )
                }
            }
            Text(
                text = title,
                style = MaterialTheme.typography.titleLarge,
                color = MaterialTheme.colorScheme.onSurface,
                textAlign = TextAlign.Center
            )
            Text(
                text = description,
                style = MaterialTheme.typography.bodyMedium,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
                textAlign = TextAlign.Center
            )
            if (primaryActionLabel != null && onPrimaryAction != null) {
                Spacer(modifier = Modifier.height(MedboxSpacing.Space3))
                MedboxButton(
                    text = primaryActionLabel,
                    onClick = onPrimaryAction,
                    variant = MedboxButtonVariant.Filled,
                    leadingIcon = if (illustration != null) Icons.Rounded.Add else null
                )
            }
            if (secondaryActionLabel != null && onSecondaryAction != null) {
                MedboxButton(
                    text = secondaryActionLabel,
                    onClick = onSecondaryAction,
                    variant = MedboxButtonVariant.Tonal,
                    modifier = Modifier.fillMaxWidth()
                )
            }
        }
    }
}

/**
 * Recoverable error state with plain Chinese wording (never exposes technical stack traces).
 */
@Composable
fun MedboxErrorState(
    title: String,
    description: String,
    onRetry: (() -> Unit)? = null,
    retryLabel: String = "重试",
    modifier: Modifier = Modifier
) {
    val danger = MedboxThemeTokens.extendedColors.danger
    Surface(
        shape = MedboxShapes.large,
        color = danger.bg,
        border = BorderStroke(MedboxElevation.BorderWidth, danger.border),
        modifier = modifier.fillMaxWidth()
    ) {
        Column(
            horizontalAlignment = Alignment.CenterHorizontally,
            verticalArrangement = Arrangement.spacedBy(MedboxSpacing.Space3),
            modifier = Modifier
                .fillMaxWidth()
                .padding(MedboxSpacing.Space5)
        ) {
            Icon(
                imageVector = Icons.Rounded.ErrorOutline,
                contentDescription = null,
                tint = danger.fg,
                modifier = Modifier.size(32.dp)
            )
            Text(
                text = title,
                style = MaterialTheme.typography.titleMedium,
                color = danger.fg,
                textAlign = TextAlign.Center
            )
            Text(
                text = description,
                style = MaterialTheme.typography.bodyMedium,
                color = MaterialTheme.colorScheme.onSurface,
                textAlign = TextAlign.Center
            )
            if (onRetry != null) {
                MedboxButton(
                    text = retryLabel,
                    onClick = onRetry,
                    variant = MedboxButtonVariant.Outlined,
                    modifier = Modifier.fillMaxWidth()
                )
            }
        }
    }
}
