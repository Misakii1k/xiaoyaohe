package com.medbox.app.nativeapp.ui.components

import androidx.compose.animation.*
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.ui.unit.dp
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.unit.IntSize
import com.medbox.app.nativeapp.ui.theme.*

@Composable
fun MedboxExpand(visible: Boolean, modifier: Modifier = Modifier, content: @Composable () -> Unit) {
    val size = medboxSpatial<IntSize>()
    AnimatedVisibility(
        visible = visible, modifier = modifier,
        enter = expandVertically(size, Alignment.Top) + fadeIn(medboxEffects()),
        exit = shrinkVertically(size, Alignment.Top) + fadeOut(medboxEffectsFast())
    ) { Column(verticalArrangement = Arrangement.spacedBy(8.dp)) { content() } }
}

@Composable
fun <T> MedboxSwap(target: T, modifier: Modifier = Modifier, content: @Composable (T) -> Unit) {
    val size = medboxSpatial<IntSize>()
    val enter = medboxEffects<Float>()
    val exit = medboxEffectsFast<Float>()
    AnimatedContent(target, modifier, transitionSpec = {
        (fadeIn(enter) togetherWith fadeOut(exit)).using(SizeTransform { _, _ -> size })
    }, label = "medboxContent") { value -> Column(verticalArrangement = Arrangement.spacedBy(8.dp)) { content(value) } }
}
