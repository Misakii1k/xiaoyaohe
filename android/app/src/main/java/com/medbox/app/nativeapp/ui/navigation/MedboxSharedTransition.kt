package com.medbox.app.nativeapp.ui.navigation

import androidx.compose.animation.AnimatedVisibilityScope
import androidx.compose.animation.SharedTransitionScope
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.runtime.Composable
import androidx.compose.runtime.compositionLocalOf
import androidx.compose.ui.Modifier

/**
 * Container transform between a card or row and the page it opens. Both sides ask for the same
 * key; the library morphs one container into the other while the content cross-fades.
 */
class MedboxSharedTransition(
    private val scope: SharedTransitionScope,
    private val visibility: AnimatedVisibilityScope
) {
    @Composable
    fun Modifier.shared(key: String): Modifier = with(scope) {
        this@shared.sharedBounds(
            sharedContentState = rememberSharedContentState(key),
            animatedVisibilityScope = visibility,
            enter = fadeIn(),
            exit = fadeOut()
        )
    }
}

/** The transition of the page currently being shown, or null outside the navigation host. */
val LocalMedboxSharedTransition = compositionLocalOf<MedboxSharedTransition?> { null }

/**
 * Marks this node as one end of a container transform. Without a matching partner it is a plain
 * modifier, so screens also work on their own (previews, tests).
 */
@Composable
fun Modifier.medboxShared(key: String?): Modifier {
    if (key == null) return this
    val shared = LocalMedboxSharedTransition.current ?: return this
    return with(shared) { this@medboxShared.shared(key) }
}
