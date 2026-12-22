package com.medbox.app.nativeapp.ui.theme

import androidx.compose.animation.EnterTransition
import androidx.compose.animation.ExitTransition
import androidx.compose.animation.core.FiniteAnimationSpec
import androidx.compose.animation.core.snap
import androidx.compose.animation.core.spring
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.scaleIn
import androidx.compose.animation.scaleOut
import androidx.compose.animation.slideInHorizontally
import androidx.compose.animation.slideInVertically
import androidx.compose.animation.slideOutHorizontally
import androidx.compose.animation.slideOutVertically
import androidx.compose.foundation.lazy.LazyItemScope
import androidx.compose.foundation.lazy.grid.LazyGridItemScope
import androidx.compose.runtime.Composable
import androidx.compose.runtime.ReadOnlyComposable
import androidx.compose.ui.Modifier

/**
 * Motion follows the Material 3 expressive motion scheme: everything is spring based, position,
 * size and shape use the spatial springs, opacity and colour use the effects springs. No fixed
 * durations or custom curves. Reduced motion (system "remove animations") turns every change into
 * an instant state change.
 */
object MedboxMotion {
    /** Distance both pages travel in a shared-axis X transition. */
    const val SharedAxisOffsetDp = 56

    /** Incoming content starts at this scale in a fade-through transition. */
    const val EnterScale = 0.92f

    // The expressive motion tokens of material3 1.4.0. That version keeps its motion scheme
    // internal (MotionScheme and MaterialExpressiveTheme are not visible to app code), so the same
    // six springs are spelled out here for the transitions this app builds itself.
    private const val DefaultSpatialDamping = 0.8f
    private const val DefaultSpatialStiffness = 380f
    private const val FastSpatialDamping = 0.6f
    private const val FastSpatialStiffness = 800f
    private const val SlowSpatialDamping = 0.8f
    private const val SlowSpatialStiffness = 200f
    private const val DefaultEffectsDamping = 1f
    private const val DefaultEffectsStiffness = 1600f
    private const val FastEffectsDamping = 1f
    private const val FastEffectsStiffness = 3800f

    /** Movement, size and shape changes. Slight overshoot, the expressive default. */
    fun <T> spatial(): FiniteAnimationSpec<T> =
        spring(dampingRatio = DefaultSpatialDamping, stiffness = DefaultSpatialStiffness)

    /** Smaller or quicker movement, and the leaving half of a transition. */
    fun <T> fastSpatial(): FiniteAnimationSpec<T> =
        spring(dampingRatio = FastSpatialDamping, stiffness = FastSpatialStiffness)

    /** Larger movement, such as a whole page travelling. */
    fun <T> slowSpatial(): FiniteAnimationSpec<T> =
        spring(dampingRatio = SlowSpatialDamping, stiffness = SlowSpatialStiffness)

    /** Opacity and colour changes, no overshoot. */
    fun <T> effects(): FiniteAnimationSpec<T> =
        spring(dampingRatio = DefaultEffectsDamping, stiffness = DefaultEffectsStiffness)

    /** Opacity and colour changes that should finish quickly, mostly exits. */
    fun <T> fastEffects(): FiniteAnimationSpec<T> =
        spring(dampingRatio = FastEffectsDamping, stiffness = FastEffectsStiffness)
}

// ─── Animation specs (instant under reduced motion) ────────────────────────────

@Composable
@ReadOnlyComposable
fun <T> medboxSpatial(): FiniteAnimationSpec<T> = when {
    MedboxThemeTokens.reducedMotion -> snap()
    MedboxThemeTokens.gentleMotion -> spring(dampingRatio = 1f, stiffness = 720f)
    else -> MedboxMotion.spatial()
}

@Composable
@ReadOnlyComposable
fun <T> medboxSpatialSlow(): FiniteAnimationSpec<T> = when {
    MedboxThemeTokens.reducedMotion -> snap()
    MedboxThemeTokens.gentleMotion -> spring(dampingRatio = 1f, stiffness = 500f)
    else -> MedboxMotion.slowSpatial()
}

@Composable
@ReadOnlyComposable
fun <T> medboxEffects(): FiniteAnimationSpec<T> =
    if (MedboxThemeTokens.reducedMotion) snap() else MedboxMotion.effects()

@Composable
@ReadOnlyComposable
fun <T> medboxEffectsFast(): FiniteAnimationSpec<T> =
    if (MedboxThemeTokens.reducedMotion) snap() else MedboxMotion.fastEffects()

// ─── Page transitions (used by the navigation host) ─────────────────────────────

/**
 * Shared axis X: both pages move the same way by a short distance while they cross-fade.
 * [offsetPx] is [MedboxMotion.SharedAxisOffsetDp] resolved in pixels.
 */
fun medboxSharedAxisXEnter(forward: Boolean, offsetPx: Int): EnterTransition =
    slideInHorizontally(
        animationSpec = spring(dampingRatio = 0.72f, stiffness = 360f),
        initialOffsetX = { if (forward) offsetPx else -offsetPx }
    ) + scaleIn(
        initialScale = 0.93f,
        animationSpec = spring(dampingRatio = 0.76f, stiffness = 380f)
    ) + fadeIn(animationSpec = MedboxMotion.effects())

fun medboxSharedAxisXExit(forward: Boolean, offsetPx: Int): ExitTransition =
    slideOutHorizontally(
        animationSpec = spring(dampingRatio = 0.85f, stiffness = 480f),
        targetOffsetX = { if (forward) -offsetPx else offsetPx }
    ) + scaleOut(
        targetScale = 0.94f,
        animationSpec = spring(dampingRatio = 0.85f, stiffness = 480f)
    ) + fadeOut(animationSpec = MedboxMotion.fastEffects())

/** Fade through: the old page fades out, the new one fades in while growing from 92%. */
fun medboxFadeThroughEnter(): EnterTransition =
    fadeIn(animationSpec = MedboxMotion.effects()) +
        scaleIn(initialScale = MedboxMotion.EnterScale, animationSpec = MedboxMotion.spatial())

fun medboxFadeThroughExit(): ExitTransition =
    fadeOut(animationSpec = MedboxMotion.fastEffects())

/** Pages reached through a container transform: the shared container morphs, so the page only cross-fades. */
fun medboxContainerEnter(): EnterTransition =
    fadeIn(animationSpec = MedboxMotion.effects())

fun medboxContainerExit(): ExitTransition =
    fadeOut(animationSpec = MedboxMotion.fastEffects())

// ─── In-page state changes ─────────────────────────────────────────────────────

/** Badges and status swaps pop in with a slight overshoot, so the change is noticed. */
@Composable
@ReadOnlyComposable
fun medboxStateTransitions(): Pair<EnterTransition, ExitTransition> {
    if (MedboxThemeTokens.reducedMotion) return EnterTransition.None to ExitTransition.None
    if (MedboxThemeTokens.gentleMotion) return medboxContainerEnter() to medboxContainerExit()
    return (
        fadeIn(animationSpec = MedboxMotion.fastEffects()) +
            scaleIn(initialScale = 0.6f, animationSpec = MedboxMotion.spatial())
        ) to (
        fadeOut(animationSpec = MedboxMotion.fastEffects()) +
            scaleOut(targetScale = 0.6f, animationSpec = MedboxMotion.fastSpatial())
        )
}

/** Layered vertical rise with spring depth scale (used for sorting wizard entry and lively swaps). */
@Composable
@ReadOnlyComposable
fun medboxRiseTransitions(): Pair<EnterTransition, ExitTransition> {
    if (MedboxThemeTokens.reducedMotion) return EnterTransition.None to ExitTransition.None
    if (MedboxThemeTokens.gentleMotion) return medboxContainerEnter() to medboxContainerExit()
    return (
        fadeIn(animationSpec = MedboxMotion.effects()) +
            scaleIn(initialScale = 0.94f, animationSpec = spring(dampingRatio = 0.74f, stiffness = 380f)) +
            slideInVertically(animationSpec = spring(dampingRatio = 0.76f, stiffness = 380f), initialOffsetY = { it / 6 })
        ) to (
        fadeOut(animationSpec = MedboxMotion.fastEffects()) +
            scaleOut(targetScale = 0.94f, animationSpec = spring(dampingRatio = 0.86f, stiffness = 480f)) +
            slideOutVertically(animationSpec = spring(dampingRatio = 0.86f, stiffness = 480f), targetOffsetY = { -it / 10 })
        )
}

// ─── Lists ─────────────────────────────────────────────────────────────────────

/**
 * Placement animation for keyed lazy list items: reordering, insertion and removal all settle
 * with the spatial spring. Returns a plain modifier under reduced motion.
 */
@Composable
fun LazyItemScope.medboxAnimateItem(): Modifier {
    if (MedboxThemeTokens.reducedMotion) return Modifier
    return Modifier.animateItem(
        fadeInSpec = MedboxMotion.effects(),
        placementSpec = medboxSpatial(),
        fadeOutSpec = MedboxMotion.fastEffects()
    )
}

/** Same placement animation for keyed lazy grid items. */
@Composable
fun LazyGridItemScope.medboxAnimateItem(): Modifier {
    if (MedboxThemeTokens.reducedMotion) return Modifier
    return Modifier.animateItem(
        fadeInSpec = MedboxMotion.effects(),
        placementSpec = medboxSpatial(),
        fadeOutSpec = MedboxMotion.fastEffects()
    )
}
