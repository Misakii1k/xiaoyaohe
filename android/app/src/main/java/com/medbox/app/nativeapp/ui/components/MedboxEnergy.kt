package com.medbox.app.nativeapp.ui.components

import androidx.compose.animation.core.LinearEasing
import androidx.compose.animation.core.RepeatMode
import androidx.compose.animation.core.animateFloat
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.core.infiniteRepeatable
import androidx.compose.animation.core.rememberInfiniteTransition
import androidx.compose.animation.core.snap
import androidx.compose.animation.core.spring
import androidx.compose.animation.core.tween
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.runtime.Composable
import androidx.compose.runtime.State
import androidx.compose.runtime.getValue
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.geometry.CornerRadius
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import com.medbox.app.nativeapp.ui.theme.MedboxAccents
import com.medbox.app.nativeapp.ui.theme.MedboxPillShape
import com.medbox.app.nativeapp.ui.theme.MedboxThemeTokens
import kotlin.math.PI
import kotlin.math.cos
import kotlin.math.sin

// A periodic signal only while work is in flight. Read in the draw phase to avoid
// recomposing the conversation or photograph on every frame.
@Composable
private fun workPhase(period: Int): State<Float>? {
    if (MedboxThemeTokens.reducedMotion) return null
    return rememberInfiniteTransition(label = "work").animateFloat(
        initialValue = 0f,
        targetValue = 1f,
        animationSpec = infiniteRepeatable(tween(period, easing = LinearEasing), RepeatMode.Restart),
        label = "phase"
    )
}

internal enum class AssistantPhase(val description: String) {
    Idle("等待提问"), Typing("正在输入"), Thinking("正在查询"), Responding("正在回答"), Done("回答完成")
}

@Composable
internal fun AssistantMark(phase: AssistantPhase) {
    val pulse = when (phase) {
        AssistantPhase.Thinking -> workPhase(1750)
        AssistantPhase.Responding -> workPhase(1050)
        else -> null
    }
    val brush = remember { Brush.linearGradient(MedboxAccents.intelligence) }
    Canvas(Modifier.size(24.dp).semantics { contentDescription = phase.description }) {
        val unit = size.minDimension / 24
        val width = 5 * unit
        if (phase == AssistantPhase.Done) {
            val corner = Offset(10 * unit, 17 * unit)
            drawLine(brush, Offset(4 * unit, 11 * unit), corner, width, StrokeCap.Round)
            drawLine(brush, corner, Offset(20 * unit, 6 * unit), width, StrokeCap.Round)
        } else {
            repeat(3) { i ->
                val halfHeight = when (phase) {
                    AssistantPhase.Typing -> 2f + i * 2f
                    AssistantPhase.Idle -> if (i == 1) 7f else 3f
                    else -> 4.5f + 3f * sin(((pulse?.value ?: 0f) * 6.283185f) - i * 1.65f)
                }
                val x = (5 + i * 7) * unit
                drawLine(brush, Offset(x, center.y - halfHeight * unit),
                    Offset(x, center.y + halfHeight * unit), width, StrokeCap.Round)
            }
        }
    }
}

@Composable
internal fun PhotoScanLine(modifier: Modifier) {
    val phase = workPhase(2400)
    val brush = remember { Brush.horizontalGradient(MedboxAccents.intelligence) }
    Canvas(modifier.semantics { contentDescription = "正在识别药片" }) {
        val y = size.height * (0.5f + 0.46f * sin((phase?.value ?: 0f) * 6.283185f))
        drawLine(brush, Offset(0f, y), Offset(size.width, y), 3.dp.toPx())
    }
}

/**
 * Slim luminous accent bar placed at the top of hero cards to communicate module identity
 * and active energy without heavy blur or visual clutter.
 */
@Composable
fun MedboxEnergyAccentBar(
    colors: List<Color> = MedboxAccents.intelligence,
    modifier: Modifier = Modifier,
    height: Dp = 4.dp
) {
    val brush = remember(colors) { Brush.horizontalGradient(colors) }
    Box(
        modifier = modifier
            .fillMaxWidth()
            .height(height)
            .background(brush)
    )
}

/**
 * Physics-spring gradient progress bar replacing flat default LinearProgressIndicator across
 * Today, Inventory, and History screens.
 */
@Composable
fun MedboxGradientProgressBar(
    progress: Float,
    modifier: Modifier = Modifier,
    colors: List<Color> = MedboxAccents.intelligence,
    trackColor: Color = MaterialTheme.colorScheme.surface,
    height: Dp = 10.dp
) {
    val reducedMotion = MedboxThemeTokens.reducedMotion
    val animatedProgress by animateFloatAsState(
        targetValue = progress.coerceIn(0f, 1f),
        animationSpec = if (reducedMotion) snap() else spring(dampingRatio = 0.76f, stiffness = 340f),
        label = "energyProgress"
    )
    val brush = remember(colors) { Brush.horizontalGradient(colors) }
    Canvas(
        modifier = modifier
            .fillMaxWidth()
            .height(height)
            .clip(MedboxPillShape)
    ) {
        val r = CornerRadius(size.height / 2f, size.height / 2f)
        drawRoundRect(color = trackColor, cornerRadius = r)
        val fillW = (size.width * animatedProgress).coerceAtLeast(if (animatedProgress > 0f) size.height else 0f)
        if (fillW > 0f) {
            drawRoundRect(
                brush = brush,
                size = Size(fillW.coerceAtMost(size.width), size.height),
                cornerRadius = r
            )
        }
    }
}

/**
 * Single-hue refined gradient icon badge inspired by Google AI Era modern iconography.
 */
@Composable
fun MedboxGradientIconBadge(
    icon: ImageVector,
    colors: List<Color>,
    modifier: Modifier = Modifier,
    size: Dp = 38.dp,
    iconSize: Dp = 20.dp
) {
    val brush = remember(colors) { Brush.linearGradient(colors) }
    Box(
        contentAlignment = Alignment.Center,
        modifier = modifier
            .size(size)
            .clip(CircleShape)
            .background(brush)
    ) {
        Icon(
            imageVector = icon,
            contentDescription = null,
            tint = Color.White,
            modifier = Modifier.size(iconSize)
        )
    }
}

/**
 * Material 3 Expressive wavy linear progress indicator with spring progression & gradient energy.
 * Track renders only on the remaining uncompleted segment with a clean rounded gap (never poking under the wave).
 */
@Composable
fun MedboxWavyLinearProgress(
    progress: Float,
    modifier: Modifier = Modifier,
    colors: List<Color> = MedboxAccents.intelligence,
    trackColor: Color = MaterialTheme.colorScheme.surface,
    strokeWidth: Dp = 5.dp
) {
    val reducedMotion = MedboxThemeTokens.reducedMotion
    val animatedProgress by animateFloatAsState(
        targetValue = progress.coerceIn(0f, 1f),
        animationSpec = if (reducedMotion) snap() else spring(dampingRatio = 0.74f, stiffness = 320f),
        label = "wavyLinearProgress"
    )
    val isActiveWave = animatedProgress in 0.02f..0.985f
    val phase = if (isActiveWave) workPhase(1800) else null
    val brush = remember(colors) { Brush.horizontalGradient(colors) }

    Canvas(
        modifier = modifier
            .fillMaxWidth()
            .height(14.dp)
    ) {
        val strokePx = strokeWidth.toPx()
        val cy = size.height / 2f
        val startX = strokePx / 2f
        val maxEndX = size.width - strokePx / 2f
        val span = (maxEndX - startX).coerceAtLeast(0f)
        val endX = startX + span * animatedProgress
        val gapPx = 6.dp.toPx()

        // Remaining track only (clean M3 Expressive split track)
        val trackStart = if (animatedProgress <= 0.005f) startX else (endX + gapPx)
        if (trackStart < maxEndX) {
            drawLine(
                color = trackColor,
                start = Offset(trackStart, cy),
                end = Offset(maxEndX, cy),
                strokeWidth = strokePx,
                cap = StrokeCap.Round
            )
        }

        if (endX > startX + 2f) {
            val taper = sin(PI * animatedProgress.toDouble()).toFloat().coerceIn(0f, 1f)
            val amplitude = (size.height - strokePx) * 0.24f * taper
            val wavelength = 24.dp.toPx()
            val phaseRad = (phase?.value ?: 0f) * (2.0 * PI).toFloat()
            val path = Path()
            var x = startX
            var first = true
            while (x <= endX) {
                val y = cy + amplitude * sin((x / wavelength) * 2.0 * PI - phaseRad).toFloat()
                if (first) {
                    path.moveTo(x, y)
                    first = false
                } else {
                    path.lineTo(x, y)
                }
                x += 3f
            }
            path.lineTo(endX, cy + amplitude * sin((endX / wavelength) * 2.0 * PI - phaseRad).toFloat())
            drawPath(
                path = path,
                brush = brush,
                style = Stroke(width = strokePx, cap = StrokeCap.Round, join = androidx.compose.ui.graphics.StrokeJoin.Round)
            )
        }
    }
}

/**
 * Material 3 Expressive wavy circular progress ring (for Today hero adherence ring).
 * - Remaining track draws only on the uncompleted arc with clean rounded gap (never overlaps behind wave).
 * - Wave amplitude smoothly tapers to 0 at 0% and 100%, forming a crisp full celebratory ring at 100%.
 */
@Composable
fun MedboxWavyCircularProgress(
    progress: Float,
    modifier: Modifier = Modifier,
    colors: List<Color> = MedboxAccents.intelligence,
    trackColor: Color = MaterialTheme.colorScheme.surface,
    strokeWidth: Dp = 6.5.dp
) {
    val reducedMotion = MedboxThemeTokens.reducedMotion
    val animatedProgress by animateFloatAsState(
        targetValue = progress.coerceIn(0f, 1f),
        animationSpec = if (reducedMotion) snap() else spring(dampingRatio = 0.76f, stiffness = 300f),
        label = "wavyCircularProgress"
    )
    val isActiveWave = animatedProgress in 0.02f..0.985f
    val phase = if (isActiveWave) workPhase(2600) else null
    val brush = remember(colors) { Brush.linearGradient(colors) }

    Canvas(modifier = modifier) {
        val strokePx = strokeWidth.toPx()
        val maxAmp = 1.6.dp.toPx()
        val baseRadius = (size.minDimension / 2f) - strokePx / 2f - maxAmp
        val cx = size.width / 2f
        val cy = size.height / 2f
        val arcTopLeft = Offset(cx - baseRadius, cy - baseRadius)
        val arcSize = Size(baseRadius * 2f, baseRadius * 2f)

        if (animatedProgress <= 0.005f) {
            drawCircle(
                color = trackColor,
                radius = baseRadius,
                center = Offset(cx, cy),
                style = Stroke(width = strokePx)
            )
            return@Canvas
        }

        if (animatedProgress >= 0.992f) {
            drawCircle(
                brush = brush,
                radius = baseRadius,
                center = Offset(cx, cy),
                style = Stroke(width = strokePx)
            )
            return@Canvas
        }

        // Clean split track only on remaining arc with rounded gap
        val sweepDeg = 360f * animatedProgress
        val gapDeg = 12f
        val remainingSweep = (360f - sweepDeg - gapDeg * 2f).coerceAtLeast(0f)
        if (remainingSweep > 2f) {
            drawArc(
                color = trackColor,
                startAngle = -90f + sweepDeg + gapDeg,
                sweepAngle = remainingSweep,
                useCenter = false,
                topLeft = arcTopLeft,
                size = arcSize,
                style = Stroke(width = strokePx, cap = StrokeCap.Round)
            )
        }

        // Smooth wavy active arc with tapered amplitude
        val taper = sin(PI * animatedProgress.toDouble()).toFloat().coerceIn(0f, 1f)
        val amplitude = maxAmp * taper
        val totalAngle = 2.0 * PI * animatedProgress
        val startAngle = -PI / 2.0
        val waves = 6.0
        val phaseRad = (phase?.value ?: 0f) * (2.0 * PI).toFloat()
        val steps = (120 * animatedProgress).toInt().coerceAtLeast(24)
        val path = Path()
        for (i in 0..steps) {
            val frac = i.toDouble() / steps.toDouble()
            val angle = startAngle + totalAngle * frac
            val edgeTaper = sin(PI * frac).toFloat().coerceIn(0f, 1f)
            val r = baseRadius + amplitude * edgeTaper * sin(waves * (angle - startAngle) - phaseRad).toFloat()
            val x = cx + (r * cos(angle)).toFloat()
            val y = cy + (r * sin(angle)).toFloat()
            if (i == 0) path.moveTo(x, y) else path.lineTo(x, y)
        }
        drawPath(
            path = path,
            brush = brush,
            style = Stroke(width = strokePx, cap = StrokeCap.Round, join = androidx.compose.ui.graphics.StrokeJoin.Round)
        )
    }
}
