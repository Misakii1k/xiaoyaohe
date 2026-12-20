package com.medbox.app.nativeapp.ui.theme

import androidx.compose.animation.EnterTransition
import androidx.compose.animation.ExitTransition
import androidx.compose.animation.core.CubicBezierEasing
import androidx.compose.animation.core.Easing
import androidx.compose.animation.core.FiniteAnimationSpec
import androidx.compose.animation.core.LinearEasing
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.core.snap
import androidx.compose.animation.core.spring
import androidx.compose.animation.core.tween
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.scaleIn
import androidx.compose.animation.scaleOut
import androidx.compose.animation.slideInHorizontally
import androidx.compose.animation.slideInVertically
import androidx.compose.animation.slideOutHorizontally
import androidx.compose.animation.slideOutVertically
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.interaction.collectIsPressedAsState
import androidx.compose.foundation.lazy.LazyItemScope
import androidx.compose.foundation.lazy.grid.LazyGridItemScope
import androidx.compose.runtime.Composable
import androidx.compose.runtime.ReadOnlyComposable
import androidx.compose.runtime.getValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.graphicsLayer

/**
 * Motion tokens aligned with design/design.md 6.2:
 * micro 180ms, medium 260ms, page/modal 320ms, each with its own curve.
 * Pages and panels move by position, not by a bare cross-fade; small state changes pop.
 * Large panels never bounce. Reduced motion (system "remove animations") drops every transition.
 */
object MedboxMotion {
    const val MicroMillis = 180
    const val MediumMillis = 260
    const val PageMillis = 320

    /** Outgoing content leaves quickly, so it uses an accelerating curve instead of the entering one. */
    const val ExitMillis = 140

    val MicroEasing: Easing = CubicBezierEasing(0.22f, 0.8f, 0.25f, 1f)
    val MediumEasing: Easing = CubicBezierEasing(0.32f, 0.72f, 0f, 1f)
    val PageEasing: Easing = CubicBezierEasing(0.16f, 1f, 0.3f, 1f)
    val ExitEasing: Easing = CubicBezierEasing(0.3f, 0f, 0.8f, 0.15f)
    val Linear: Easing = LinearEasing

    /** Press feedback for tappable surfaces. */
    const val PressedScale = 0.96f
    const val PressDampingRatio = 0.8f
    const val PressStiffness = 600f

    /** Share of the page width travelled by the page that is being covered or uncovered. */
    const val ParallaxFraction = 4
}

/** Tween that collapses to an instant state change when the system asks for reduced motion. */
@Composable
@ReadOnlyComposable
fun <T> medboxTween(
    durationMillis: Int = MedboxMotion.MicroMillis,
    easing: Easing = MedboxMotion.MicroEasing,
    delayMillis: Int = 0
): FiniteAnimationSpec<T> =
    if (MedboxThemeTokens.reducedMotion) snap() else tween(durationMillis, delayMillis, easing)

/** Spring for press feedback and small state changes; instant under reduced motion. */
@Composable
@ReadOnlyComposable
fun <T> medboxSpring(
    dampingRatio: Float = MedboxMotion.PressDampingRatio,
    stiffness: Float = MedboxMotion.PressStiffness
): FiniteAnimationSpec<T> =
    if (MedboxThemeTokens.reducedMotion) snap() else spring(dampingRatio = dampingRatio, stiffness = stiffness)

// ─── Page transitions ──────────────────────────────────────────────────────────

/**
 * Lateral navigation between primary tabs. Both pages travel the same way by a third of the
 * screen, so the switch reads as one continuous move instead of a faint cross-fade.
 */
fun medboxAxisEnter(forward: Boolean): EnterTransition = slideInHorizontally(
    animationSpec = tween(MedboxMotion.PageMillis, easing = MedboxMotion.PageEasing),
    initialOffsetX = { full -> if (forward) full / 3 else -full / 3 }
) + fadeIn(animationSpec = tween(MedboxMotion.MediumMillis, delayMillis = 60, easing = MedboxMotion.Linear))

fun medboxAxisExit(forward: Boolean): ExitTransition = slideOutHorizontally(
    animationSpec = tween(MedboxMotion.PageMillis, easing = MedboxMotion.ExitEasing),
    targetOffsetX = { full -> if (forward) -full / 3 else full / 3 }
) + fadeOut(animationSpec = tween(MedboxMotion.MediumMillis, easing = MedboxMotion.Linear))

/** Push: the new page slides in from the right edge, the covered page drifts left underneath it. */
fun medboxPushEnter(): EnterTransition = slideInHorizontally(
    animationSpec = tween(MedboxMotion.PageMillis, easing = MedboxMotion.PageEasing),
    initialOffsetX = { it }
) + fadeIn(animationSpec = tween(MedboxMotion.MicroMillis, easing = MedboxMotion.Linear))

fun medboxPushExit(): ExitTransition = slideOutHorizontally(
    animationSpec = tween(MedboxMotion.PageMillis, easing = MedboxMotion.ExitEasing),
    targetOffsetX = { full -> -full / MedboxMotion.ParallaxFraction }
) + fadeOut(animationSpec = tween(MedboxMotion.MediumMillis, easing = MedboxMotion.Linear))

/** Back: the dismissed page slides out to the right, the revealed page drifts back under it. */
fun medboxPopEnter(): EnterTransition = slideInHorizontally(
    animationSpec = tween(MedboxMotion.PageMillis, easing = MedboxMotion.PageEasing),
    initialOffsetX = { full -> -full / MedboxMotion.ParallaxFraction }
) + fadeIn(animationSpec = tween(MedboxMotion.MediumMillis, easing = MedboxMotion.Linear))

fun medboxPopExit(): ExitTransition = slideOutHorizontally(
    animationSpec = tween(MedboxMotion.PageMillis, easing = MedboxMotion.ExitEasing),
    targetOffsetX = { it }
) + fadeOut(animationSpec = tween(MedboxMotion.MicroMillis, easing = MedboxMotion.Linear))

// ─── In-page state changes ─────────────────────────────────────────────────────

/** Badges and status swaps pop in with a slight overshoot, so the change is noticed. */
fun medboxStateEnter(): EnterTransition = fadeIn(
    animationSpec = tween(MedboxMotion.MicroMillis, easing = MedboxMotion.Linear)
) + scaleIn(
    initialScale = 0.6f,
    animationSpec = spring(dampingRatio = 0.6f, stiffness = 500f)
)

fun medboxStateExit(): ExitTransition = fadeOut(
    animationSpec = tween(MedboxMotion.ExitMillis, easing = MedboxMotion.Linear)
) + scaleOut(
    targetScale = 0.6f,
    animationSpec = tween(MedboxMotion.ExitMillis, easing = MedboxMotion.ExitEasing)
)

/** Text that replaces other text in the same slot moves vertically: old line up, new line in from below. */
fun medboxRiseEnter(): EnterTransition = fadeIn(
    animationSpec = tween(MedboxMotion.MicroMillis, easing = MedboxMotion.Linear)
) + slideInVertically(
    animationSpec = tween(MedboxMotion.MediumMillis, easing = MedboxMotion.MediumEasing),
    initialOffsetY = { it / 2 }
)

fun medboxRiseExit(): ExitTransition = fadeOut(
    animationSpec = tween(MedboxMotion.ExitMillis, easing = MedboxMotion.Linear)
) + slideOutVertically(
    animationSpec = tween(MedboxMotion.MediumMillis, easing = MedboxMotion.ExitEasing),
    targetOffsetY = { -it / 2 }
)

@Composable
@ReadOnlyComposable
fun medboxStateTransitions(): Pair<EnterTransition, ExitTransition> =
    if (MedboxThemeTokens.reducedMotion) {
        EnterTransition.None to ExitTransition.None
    } else {
        medboxStateEnter() to medboxStateExit()
    }

@Composable
@ReadOnlyComposable
fun medboxRiseTransitions(): Pair<EnterTransition, ExitTransition> =
    if (MedboxThemeTokens.reducedMotion) {
        EnterTransition.None to ExitTransition.None
    } else {
        medboxRiseEnter() to medboxRiseExit()
    }

// ─── Lists and press feedback ──────────────────────────────────────────────────

/**
 * Placement animation for keyed lazy list items: reordering, insertion and removal all settle
 * with the medium curve. Returns a plain modifier under reduced motion.
 */
@Composable
fun LazyItemScope.medboxAnimateItem(): Modifier {
    if (MedboxThemeTokens.reducedMotion) return Modifier
    return Modifier.animateItem(
        fadeInSpec = tween(MedboxMotion.MediumMillis, easing = MedboxMotion.MicroEasing),
        placementSpec = tween(MedboxMotion.MediumMillis, easing = MedboxMotion.MediumEasing),
        fadeOutSpec = tween(MedboxMotion.ExitMillis, easing = MedboxMotion.MicroEasing)
    )
}

/** Same placement animation for keyed lazy grid items. */
@Composable
fun LazyGridItemScope.medboxAnimateItem(): Modifier {
    if (MedboxThemeTokens.reducedMotion) return Modifier
    return Modifier.animateItem(
        fadeInSpec = tween(MedboxMotion.MediumMillis, easing = MedboxMotion.MicroEasing),
        placementSpec = tween(MedboxMotion.MediumMillis, easing = MedboxMotion.MediumEasing),
        fadeOutSpec = tween(MedboxMotion.ExitMillis, easing = MedboxMotion.MicroEasing)
    )
}

/**
 * Press feedback for tappable surfaces that already own an interaction source.
 * Uses a graphics layer so the scale never triggers recomposition or relayout.
 */
@Composable
fun Modifier.medboxPressScale(
    interactionSource: MutableInteractionSource,
    pressedScale: Float = MedboxMotion.PressedScale
): Modifier {
    val reducedMotion = MedboxThemeTokens.reducedMotion
    val isPressed by interactionSource.collectIsPressedAsState()
    val scale by animateFloatAsState(
        targetValue = if (isPressed && !reducedMotion) pressedScale else 1f,
        animationSpec = medboxSpring(),
        label = "medbox_press_scale"
    )
    return this.graphicsLayer {
        scaleX = scale
        scaleY = scale
    }
}
