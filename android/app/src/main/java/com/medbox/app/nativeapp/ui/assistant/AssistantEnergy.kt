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
import androidx.compose.ui.graphics.luminance
import androidx.compose.ui.graphics.lerp
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.LifecycleResumeEffect
import com.medbox.app.nativeapp.ui.theme.MedboxThemeTokens
import com.medbox.app.nativeapp.ui.theme.medboxEffects

internal class AssistantEnergy(
    val phase: State<Float>,
    val intensity: State<Float>,
    val wash: State<Float>,
    val cycle: State<Float>,
    val welcome: State<Float>,
    val primary: Color,
    val highlight: Color
)

// One orbit on entry, then only while actively working in the foreground.
// Both drawings read animation state during drawing, not while composing messages.
@Composable
internal fun rememberAssistantEnergy(streaming: Boolean, welcome: Boolean): AssistantEnergy {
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
    val cycle = remember { Animatable(0f) }
    LaunchedEffect(resumed, streaming, reduced, gentle) {
        if (!resumed || !streaming || reduced) return@LaunchedEffect
        while (true) {
            cycle.snapTo(0f)
            cycle.animateTo(1f, tween(if (gentle) 14500 else 8200, easing = LinearEasing))
            withFrameNanos { }
        }
    }
    val wash = animateFloatAsState(if (streaming) 1f else 0f,
        if (reduced) androidx.compose.animation.core.snap() else tween(if (streaming) 500 else 900), label = "replyWash")
    val welcomeLevel = animateFloatAsState(if (welcome) 1f else 0f, medboxEffects(), label = "welcomeWash")
    val colors = MaterialTheme.colorScheme
    return remember(phase, intensity, colors) {
        AssistantEnergy(phase.asState(), intensity, wash, cycle.asState(), welcomeLevel, colors.primary, lerp(colors.primary, colors.tertiary, .78f))
    }
}

internal fun Modifier.assistantOutline(light: AssistantEnergy) = drawWithCache {
    val width = 2.dp.toPx()
    val inset = width / 2
    val radius = (minOf(38.dp.toPx(), size.minDimension / 2) - inset).coerceAtLeast(0f)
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

// Cache the gradients and cross-fade only the two visible stops. No blur or bitmap layer.
internal fun Modifier.assistantSky(light: AssistantEnergy, surface: Color) = drawWithCache {
    val dark = surface.luminance() < .35f
    val reach = minOf(size.height * .73f, size.width * 1.48f)
    val palette = listOf(0xFF679CFF, 0xFF5BC7DE, 0xFF84DE91, 0xFFF2DE6C, 0xFFEF8AC8, 0xFFAD91FA)
    fun pool(tint: Color, x: Float, y: Float, radius: Float) = Brush.radialGradient(
        listOf(tint, tint.copy(alpha = .53f), tint.copy(alpha = 0f)),
        center = Offset(size.width * x, y), radius = radius.coerceAtLeast(1f)
    )
    val sky = palette.mapIndexed { index, value ->
        pool(lerp(Color(value), light.primary, .22f), if (index % 2 == 0) .28f else .72f, 0f, reach)
    }
    // The scaffold owns the system insets. Meet its exact surface color at both edges.
    val edgeHeight = minOf(76.dp.toPx(), size.height * .2f)
    val transparent = surface.copy(alpha = 0f)
    val bottom = Brush.verticalGradient(listOf(transparent, surface), startY = size.height - edgeHeight, endY = size.height)
    val top = Brush.verticalGradient(listOf(surface, transparent), endY = edgeHeight)
    val base = pool(light.primary, .18f, size.height, reach)
    val side = pool(light.highlight, .92f, size.height, reach * .88f)
    onDrawBehind {
        val welcome = light.welcome.value
        if (welcome > 0f) {
            drawRect(base, alpha = welcome * .16f)
            drawRect(side, alpha = welcome * .19f)
            drawRect(bottom, Offset(0f, size.height - edgeHeight), Size(size.width, edgeHeight))
        }
        val wash = light.wash.value
        if (wash > 0f) {
            val at = light.cycle.value * sky.size
            val i = at.toInt() % sky.size
            val mix = at - at.toInt()
            val strength = wash * if (dark) .31f else .59f
            drawRect(sky[i], alpha = strength * (1f - mix))
            drawRect(sky[(i + 1) % sky.size], alpha = strength * mix)
            drawRect(top, size = Size(size.width, edgeHeight))
        }
    }
}
