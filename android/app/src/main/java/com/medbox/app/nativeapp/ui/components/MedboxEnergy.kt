package com.medbox.app.nativeapp.ui.components

import androidx.compose.animation.core.LinearEasing
import androidx.compose.animation.core.RepeatMode
import androidx.compose.animation.core.animateFloat
import androidx.compose.animation.core.infiniteRepeatable
import androidx.compose.animation.core.rememberInfiniteTransition
import androidx.compose.animation.core.tween
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.layout.size
import androidx.compose.runtime.Composable
import androidx.compose.runtime.State
import androidx.compose.runtime.remember
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.unit.dp
import com.medbox.app.nativeapp.ui.theme.MedboxAccents
import com.medbox.app.nativeapp.ui.theme.MedboxThemeTokens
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
