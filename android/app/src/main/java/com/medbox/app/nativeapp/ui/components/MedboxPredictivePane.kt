package com.medbox.app.nativeapp.ui.components

import androidx.activity.BackEventCompat
import androidx.activity.compose.PredictiveBackHandler
import androidx.compose.animation.core.Animatable
import androidx.compose.animation.core.Spring
import androidx.compose.animation.core.spring
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.MaterialTheme
import androidx.compose.runtime.Composable
import androidx.compose.runtime.derivedStateOf
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.input.pointer.PointerEventPass
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.semantics.clearAndSetSemantics
import androidx.compose.ui.unit.dp
import com.medbox.app.nativeapp.ui.theme.MedboxThemeTokens
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.launch

/** For an in-page flow that shares a NavHost entry with its parent. */
@Composable
internal fun MedboxPredictivePane(
    active: Boolean,
    busy: Boolean,
    onBack: () -> Unit,
    modifier: Modifier = Modifier,
    pane: @Composable () -> Unit,
    parent: @Composable () -> Unit
) {
    val reduced = MedboxThemeTokens.reducedMotion
    val gentle = MedboxThemeTokens.gentleMotion
    val scope = rememberCoroutineScope()
    val progress = remember(active) { Animatable(0f) }
    val previewing by remember(progress) { derivedStateOf { progress.value > 0f } }
    var edge by remember(active) { mutableFloatStateOf(1f) }
    val canCommit by rememberUpdatedState(active && !busy)
    val exit by rememberUpdatedState(onBack)
    val settle = spring<Float>(dampingRatio = Spring.DampingRatioNoBouncy, stiffness = 550f)
    // Own the gesture while saving too, so it cannot pop the tab underneath.
    PredictiveBackHandler(enabled = active) { events ->
        val accepted = canCommit
        try {
            events.collect { event ->
                if (accepted && !reduced) {
                    edge = if (event.swipeEdge == BackEventCompat.EDGE_RIGHT) -1f else 1f
                    progress.snapTo(event.progress.coerceIn(0f, 1f))
                }
            }
            if (accepted && canCommit) {
                if (!reduced) progress.animateTo(1f, settle)
                if (canCommit) exit() else progress.animateTo(0f, settle)
            } else if (progress.value != 0f) {
                progress.animateTo(0f, settle)
            }
        } catch (cancelled: CancellationException) {
            // Cancellation must not stop speech, change a draft or leave the current step.
            scope.launch { progress.animateTo(0f, settle) }
            throw cancelled
        }
    }

    Box(modifier.fillMaxSize()) {
        if (!active || previewing) {
            val preview = if (!active) Modifier else Modifier
                .clearAndSetSemantics { }
                .pointerInput(Unit) {
                    awaitPointerEventScope {
                        while (true) awaitPointerEvent(PointerEventPass.Initial).changes.forEach { it.consume() }
                    }
                }
                .graphicsLayer {
                    val depth = 1f - progress.value
                    scaleX = 1f - depth * (if (gentle) .015f else .045f)
                    scaleY = scaleX
                    alpha = 1f - depth * .2f
                }
            Box(Modifier.fillMaxSize().then(preview)) { parent() }
        }
        if (active) {
            Box(Modifier.fillMaxSize().graphicsLayer {
                val p = progress.value.coerceIn(0f, 1f)
                translationX = edge * size.width * p
                scaleX = 1f - p * (if (gentle) .015f else .06f)
                scaleY = scaleX
                clip = p > 0f
                shape = RoundedCornerShape(28.dp * p)
            }.background(MaterialTheme.colorScheme.background)) { pane() }
        }
    }
}
