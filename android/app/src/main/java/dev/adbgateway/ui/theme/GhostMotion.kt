package dev.adbgateway.ui.theme

import androidx.compose.animation.ContentTransform
import androidx.compose.animation.EnterTransition
import androidx.compose.animation.ExitTransition
import androidx.compose.animation.core.CubicBezierEasing
import androidx.compose.animation.core.FiniteAnimationSpec
import androidx.compose.animation.core.SpringSpec
import androidx.compose.animation.core.spring
import androidx.compose.animation.core.tween
import androidx.compose.animation.expandVertically
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.scaleIn
import androidx.compose.animation.scaleOut
import androidx.compose.animation.shrinkVertically
import androidx.compose.animation.slideInHorizontally
import androidx.compose.animation.slideInVertically
import androidx.compose.animation.slideOutHorizontally
import androidx.compose.animation.slideOutVertically
import androidx.compose.animation.togetherWith
import androidx.compose.ui.unit.IntOffset
import androidx.compose.ui.unit.IntSize

/**
 * Canonical Material 3 & Material 3 Expressive (Standard scheme) motion tokens
 * and transition recipes for GhostDroid.
 *
 * - Spatial springs (damping 0.9f): position, bounds, size, shape — crisp settle with natural physics.
 * - Effects springs (damping 1.0f): color, opacity — critically damped, strictly zero overshoot.
 * - Emphasized curves: fast initial launch with long graceful deceleration tail.
 */
object GhostMotion {

    // Official Material 3 Emphasized easing curves
    val Emphasized = CubicBezierEasing(0.2f, 0f, 0f, 1f)
    val EmphasizedDecelerate = CubicBezierEasing(0.05f, 0.7f, 0.1f, 1f)
    val EmphasizedAccelerate = CubicBezierEasing(0.3f, 0f, 0.8f, 0.15f)

    // M3 Expressive Standard MotionScheme — Spatial (dampingRatio = 0.9f)
    fun <T> fastSpatial(): SpringSpec<T> = spring(dampingRatio = 0.9f, stiffness = 1400f)
    fun <T> defaultSpatial(): SpringSpec<T> = spring(dampingRatio = 0.9f, stiffness = 700f)
    fun <T> slowSpatial(): SpringSpec<T> = spring(dampingRatio = 0.9f, stiffness = 300f)

    // M3 Expressive Standard MotionScheme — Effects (dampingRatio = 1.0f, critically damped)
    fun <T> fastEffects(): SpringSpec<T> = spring(dampingRatio = 1.0f, stiffness = 3800f)
    fun <T> defaultEffects(): SpringSpec<T> = spring(dampingRatio = 1.0f, stiffness = 1600f)
    fun <T> slowEffects(): SpringSpec<T> = spring(dampingRatio = 1.0f, stiffness = 800f)

    // Canonical Forward & Backward Subpage Transition (Android 15 / Pixel Settings style):
    // 100% opaque foreground slide with EmphasizedDecelerate long-tail glide + 20% background parallax.
    // Paired with a subtle depth scrim on the background layer in MainActivity.
    fun forwardPush(): ContentTransform {
        val slideSpec: FiniteAnimationSpec<IntOffset> = tween(
            durationMillis = 380,
            easing = EmphasizedDecelerate
        )
        return ContentTransform(
            targetContentEnter = slideInHorizontally(animationSpec = slideSpec) { it },
            initialContentExit = slideOutHorizontally(animationSpec = slideSpec) { -it / 5 },
            targetContentZIndex = 1f
        )
    }

    fun backwardPop(): ContentTransform {
        val slideSpec: FiniteAnimationSpec<IntOffset> = tween(
            durationMillis = 340,
            easing = Emphasized
        )
        return ContentTransform(
            targetContentEnter = slideInHorizontally(animationSpec = slideSpec) { -it / 5 },
            initialContentExit = slideOutHorizontally(animationSpec = slideSpec) { it },
            targetContentZIndex = -1f
        )
    }

    // Canonical M3 Top-Level Fade Through (zero overlap/ghosting: 90ms exit -> 210ms enter + 0.94f scale)
    fun fadeThrough(): ContentTransform {
        val enter = fadeIn(
            animationSpec = tween(
                durationMillis = 210,
                delayMillis = 90,
                easing = EmphasizedDecelerate
            )
        ) + scaleIn(
            initialScale = 0.94f,
            animationSpec = tween(
                durationMillis = 210,
                delayMillis = 90,
                easing = EmphasizedDecelerate
            )
        )
        val exit = fadeOut(
            animationSpec = tween(
                durationMillis = 90,
                easing = EmphasizedAccelerate
            )
        )
        return enter togetherWith exit
    }

    // Canonical M3 Shared Axis X (short horizontal travel + strict 35%/65% non-overlapping fade)
    fun sharedAxisX(forward: Boolean, slideDistancePx: Int): ContentTransform {
        val dir = if (forward) 1 else -1
        val slideSpec: FiniteAnimationSpec<IntOffset> = tween(
            durationMillis = 300,
            easing = Emphasized
        )
        val enter = slideInHorizontally(animationSpec = slideSpec) { dir * slideDistancePx } +
            fadeIn(
                animationSpec = tween(
                    durationMillis = 195,
                    delayMillis = 105,
                    easing = EmphasizedDecelerate
                )
            )
        val exit = slideOutHorizontally(animationSpec = slideSpec) { -dir * slideDistancePx } +
            fadeOut(
                animationSpec = tween(
                    durationMillis = 105,
                    easing = EmphasizedAccelerate
                )
            )
        return enter togetherWith exit
    }

    // Synchronized Bottom NavigationBar enter/exit
    fun bottomBarEnter(): EnterTransition =
        slideInVertically(
            animationSpec = tween(durationMillis = 340, easing = EmphasizedDecelerate)
        ) { it } + fadeIn(
            animationSpec = tween(durationMillis = 200, delayMillis = 60, easing = EmphasizedDecelerate)
        )

    fun bottomBarExit(): ExitTransition =
        slideOutVertically(
            animationSpec = tween(durationMillis = 220, easing = EmphasizedAccelerate)
        ) { it } + fadeOut(
            animationSpec = tween(durationMillis = 120, easing = EmphasizedAccelerate)
        )

    // Component-level vertical expand/collapse (Spatial spring for bounds, Effects spring for alpha)
    fun expandEnter(): EnterTransition =
        expandVertically(animationSpec = defaultSpatial<IntSize>()) +
            fadeIn(animationSpec = defaultEffects())

    fun collapseExit(): ExitTransition =
        shrinkVertically(animationSpec = defaultSpatial<IntSize>()) +
            fadeOut(animationSpec = fastEffects())

    // Small icon/badge morph
    fun iconSwap(): ContentTransform =
        (scaleIn(initialScale = 0.8f, animationSpec = fastSpatial()) + fadeIn(animationSpec = fastEffects())) togetherWith
            (scaleOut(targetScale = 0.8f, animationSpec = fastSpatial()) + fadeOut(animationSpec = fastEffects()))

    // Crisp text swap (e.g., FAB label)
    fun labelSwap(): ContentTransform =
        fadeIn(animationSpec = tween(160, delayMillis = 50, easing = EmphasizedDecelerate)) togetherWith
            fadeOut(animationSpec = tween(70, easing = EmphasizedAccelerate))
}
