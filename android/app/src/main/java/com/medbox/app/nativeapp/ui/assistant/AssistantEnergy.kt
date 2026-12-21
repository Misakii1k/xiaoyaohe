package com.medbox.app.nativeapp.ui.assistant

import androidx.compose.animation.core.Animatable
import androidx.compose.animation.core.LinearEasing
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.core.tween
import androidx.compose.material3.MaterialTheme
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.State
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.runtime.withFrameNanos
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.drawWithCache
import androidx.compose.ui.geometry.CornerRadius
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.RoundRect
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.graphics.PathMeasure
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.graphics.drawscope.clipRect
import androidx.compose.ui.graphics.drawscope.translate
import androidx.compose.ui.graphics.lerp
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.LifecycleResumeEffect
import com.medbox.app.nativeapp.ui.theme.MedboxShapeRadii
import com.medbox.app.nativeapp.ui.theme.MedboxThemeTokens
import com.medbox.app.nativeapp.ui.theme.medboxEffects

internal class AssistantEnergy(
    val phase: State<Float>,
    val intensity: State<Float>,
    val primary: Color,
    val highlight: Color
)

// One orbit on entry, then only while actively working in the foreground.
// Both drawings read animation state during drawing, not while composing messages.
@Composable
internal fun rememberAssistantEnergy(streaming: Boolean): AssistantEnergy {
    val reduced = MedboxThemeTokens.reducedMotion
    val gentle = MedboxThemeTokens.gentleMotion
    var resumed by remember { mutableStateOf(false) }
    LifecycleResumeEffect(Unit) {
        resumed = true
        onPauseOrDispose { resumed = false }
    }
    var entering by remember { mutableStateOf(!reduced && !gentle) }
    val phase = remember { Animatable(0f) }
    val running = resumed && (streaming || entering)
    val intensity = animateFloatAsState(if (running) 1f else 0f, medboxEffects(), label = "assistantLight")
    LaunchedEffect(running, reduced, gentle) {
        if (reduced) entering = false
        if (!running || reduced) return@LaunchedEffect
        do {
            phase.snapTo(0f)
            phase.animateTo(1f, tween(if (gentle) 3400 else if (entering) 1450 else 2250, easing = LinearEasing))
            if (entering) entering = false
            // A zero system animator scale can complete a tween immediately.
            withFrameNanos { }
        } while (true)
    }
    val colors = MaterialTheme.colorScheme
    return remember(phase, intensity, colors) {
        AssistantEnergy(phase.asState(), intensity, colors.primary, lerp(colors.primary, colors.surface, .53f))
    }
}

internal fun Modifier.assistantOutline(light: AssistantEnergy) = drawWithCache {
    val width = 2.dp.toPx()
    val inset = width / 2
    val radius = (MedboxShapeRadii.ExtraLarge.toPx() - inset).coerceAtLeast(0f)
    val path = Path().apply {
        addRoundRect(RoundRect(inset, inset, size.width - inset, size.height - inset, CornerRadius(radius)))
    }
    val measure = PathMeasure().apply { setPath(path, true) }
    val segment = Path()
    val stroke = Stroke(width, cap = StrokeCap.Round)
    val length = measure.length
    val ramp = List(40) { i ->
        val t = i / 39f
        lerp(light.highlight, light.primary, t)
    }
    onDrawWithContent {
        drawContent()
        val alpha = light.intensity.value
        if (alpha <= 0f || length <= 0f) return@onDrawWithContent
        drawPath(path, light.primary, alpha * .25f, style = stroke)
        val stride = length * .56f / ramp.size
        val tail = light.phase.value * length
        for (i in ramp.indices) {
            val start = (tail + i * stride) % length
            val end = start + stride
            segment.reset()
            measure.getSegment(start, minOf(end, length), segment)
            if (end > length) measure.getSegment(0f, end - length, segment)
            drawPath(segment, ramp[i], alpha * (i + 1) / ramp.size, style = stroke)
        }
    }
}

internal fun Modifier.assistantHeaderLight(light: AssistantEnergy) = drawWithCache {
    val height = 2.dp.toPx()
    val edge = light.primary.copy(alpha = .08f)
    val colors = listOf(edge, light.highlight, light.primary, light.highlight, edge)
    val brush = Brush.horizontalGradient(colors + colors.drop(1), endX = size.width * 2)
    onDrawWithContent {
        drawContent()
        val alpha = light.intensity.value
        if (alpha > 0f) {
            clipRect {
                translate((light.phase.value - 1f) * size.width, size.height - height) {
                    drawRect(brush, Offset.Zero, Size(size.width * 2, height), alpha)
                }
            }
        }
    }
}
