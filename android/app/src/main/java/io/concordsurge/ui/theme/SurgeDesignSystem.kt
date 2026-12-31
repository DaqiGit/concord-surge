package io.concordsurge.ui.theme

import androidx.compose.animation.ContentTransform
import androidx.compose.animation.EnterTransition
import androidx.compose.animation.ExitTransition
import androidx.compose.animation.core.CubicBezierEasing
import androidx.compose.animation.core.Easing
import androidx.compose.animation.core.FastOutSlowInEasing
import androidx.compose.animation.core.Spring
import androidx.compose.animation.core.SpringSpec
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.core.spring
import androidx.compose.animation.core.tween
import androidx.compose.animation.expandVertically
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.shrinkVertically
import androidx.compose.animation.slideInHorizontally
import androidx.compose.animation.slideOutHorizontally
import androidx.compose.animation.togetherWith
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.interaction.collectIsPressedAsState
import androidx.compose.material3.MaterialTheme
import androidx.compose.runtime.Composable
import androidx.compose.runtime.Immutable
import androidx.compose.runtime.getValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.drawWithContent
import androidx.compose.ui.draw.shadow
import androidx.compose.ui.geometry.Rect
import androidx.compose.ui.graphics.Shape
import androidx.compose.ui.graphics.drawscope.clipRect
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.hapticfeedback.HapticFeedback
import androidx.compose.ui.hapticfeedback.HapticFeedbackType
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.IntOffset
import androidx.compose.ui.unit.dp

/**
 * Single source of truth for Concord Surge's spacing scale, radii, motion physics,
 * and tactile interaction primitives (see root `DESIGN.md`).
 */
object SurgeSpacing {
    val xxs: Dp = 4.dp
    val xs: Dp = 8.dp
    val sm: Dp = 12.dp
    val md: Dp = 16.dp
    val lg: Dp = 20.dp
    val xl: Dp = 24.dp
    val sectionGap: Dp = 24.dp
    val cardPadding: Dp = 16.dp
}

/** Corner radii (DESIGN.md §1). Nested corners are concentric: inner = outer − inset padding. */
object SurgeRadius {
    val tag: Dp = 6.dp
    val icon: Dp = 10.dp
    val inset: Dp = 12.dp
    /** Compact grid cards (policy groups), menus and popovers. */
    val compact: Dp = 16.dp
    val policyCard: Dp = compact
    val card: Dp = 20.dp
    val sheet: Dp = 24.dp
}

/**
 * How far cards rise off what they lie on. Elevation is a platform shadow tinted with `cardShadow`:
 * the render thread draws it from the outline, which costs next to nothing, where a blur would not.
 */
object SurgeElevation {
    /** Every card on the canvas or on a sheet: ~24/255 darker right below it, ~9/255 at the sides. */
    val card: Dp = 6.dp
    /**
     * The navigation dock, above everything that scrolls under it. Higher than a card, so its shadow
     * reaches a little further, but drawn at strength 0.6 ([surgeFloat]): ~20/255 right below it, lighter
     * than a card's, and nearly gone by the screen edge 31 dp below.
     */
    val dock: Dp = 10.dp
}

/**
 * How far from a card at [SurgeElevation.card] its shadow can still be seen; below the card, where the
 * light throws it furthest, it fades out within ~16 dp. A clip that must keep the shadow leaves this.
 */
val SurgeShadowRoom: Dp = 32.dp

/**
 * Lets a card float on a soft shadow in the theme's own hue, with no border.
 *
 * Goes BEFORE `clip` and `background` in the chain, and after any `pressScale`, so that the shadow
 * scales with the card. What it is put on must be opaque: the shadow lies under the whole outline and
 * would show through a translucent card. An `alpha` belongs before it, outside, so that card and
 * shadow fade as one layer.
 *
 * [strength] scales the alpha of the tint. A platform shadow grows darker as well as wider with
 * elevation, so something that must sit clearly above the cards (the dock) would at full strength be
 * darker below it than any card and still visible at the screen edge; it rises higher at less strength.
 */
@Composable
fun Modifier.surgeFloat(shape: Shape, elevation: Dp = SurgeElevation.card, strength: Float = 1f): Modifier {
    val base = MaterialTheme.extraColors.cardShadow
    val tint = if (strength == 1f) base else base.copy(alpha = base.alpha * strength)
    return shadow(elevation, shape, clip = false, ambientColor = tint, spotColor = tint)
}

/**
 * The clip of a disclosure that holds a floating card. Like the clip of an expanding
 * `AnimatedVisibility`, nothing shows above its top edge, but the card's shadow keeps [SurgeShadowRoom]
 * at the sides and below. Put it on the `AnimatedVisibility` and make its transitions with `clip = false`.
 */
fun Modifier.surgeDisclosureClip(): Modifier = drawWithContent {
    val room = SurgeShadowRoom.toPx()
    clipRect(left = -room, top = 0f, right = size.width + room, bottom = size.height + room) {
        this@drawWithContent.drawContent()
    }
}

/** 3 stroke weights (DESIGN.md §1). Hairlines are physical-pixel-rounded via `surgeSeparatorThickness()`. */
object SurgeStroke {
    /** Separators and input outlines. */
    val hairline: Dp = 0.5.dp
    /** Chart strokes, progress, accent outlines. */
    val data: Dp = 1.5.dp
    /** Focus and strong selection. */
    val focus: Dp = 2.dp
}

/** Leading-glyph geometry: bare glyph rows vs. entity-container rows (DESIGN.md §1). */
object SurgeIcon {
    /** Bare glyph in list rows and single-line sheet rows. */
    val rowGlyph: Dp = 22.dp
    /** Bare glyph in card headers. */
    val headerGlyph: Dp = 20.dp
    /** Neutral container reserved for entities and two-line creation choices. */
    val container: Dp = 34.dp
    /** Text start / separator indent after a bare glyph: 16 + 22 + 16. */
    val bareIndent: Dp = 54.dp
    /** Text start / separator indent after a container: 16 + 34 + 16. */
    val containerIndent: Dp = 66.dp
}

/**
 * Unified motion choreography & physics curves for Concord Surge.
 * Screens should never hardcode easing curves or durations; use these canonical specs.
 */
object SurgeMotion {
    /** Crisp deceleration for pages that slide in and out. */
    val NavigationCurve: Easing = CubicBezierEasing(0.28f, 0.85f, 0.22f, 1.0f)

    /** Snappy ease-out for micro UI state transitions. */
    val SnappyOutCurve: Easing = CubicBezierEasing(0.23f, 1.0f, 0.32f, 1.0f)

    const val PressDownMs = 90
    const val PressUpMs = 170
    const val MicroMs = 150
    const val StandardMs = 200
    const val NavigationMs = 270
    /** The tide rising through the home hero: the one long, authored moment of the app. */
    const val TideMs = 1100
    val TideCurve: Easing = CubicBezierEasing(0.33f, 0f, 0.15f, 1f)

    /** Crisp, nearly critically-damped spring for spatial card expansion (~250ms settle). */
    val ContainerMorphSpring: SpringSpec<Float> = spring(
        dampingRatio = 0.92f,
        stiffness = 460f,
        visibilityThreshold = 0.0005f,
    )

    /** Strictly critically-damped spring for collapse: zero overshoot below 0, snappy exit. */
    val ContainerCollapseSpring: SpringSpec<Float> = spring(
        dampingRatio = Spring.DampingRatioNoBouncy,
        stiffness = 560f,
        visibilityThreshold = 0.0005f,
    )

    /** Tactile spring for switches, segmented thumbs, and floating tab indicators. */
    fun <T> tactileSpring(): SpringSpec<T> = spring(
        dampingRatio = 0.84f,
        stiffness = Spring.StiffnessMedium,
    )

    /** Snappy spring for pill selectors and micro shifts. */
    fun <T> snappySpring(): SpringSpec<T> = spring(
        dampingRatio = 0.88f,
        stiffness = Spring.StiffnessMedium,
    )

    /** Hierarchical push/pop parallax transition with strict zIndex ordering. */
    fun pushPopTransition(push: Boolean): ContentTransform {
        val slideSpec = tween<IntOffset>(durationMillis = NavigationMs, easing = NavigationCurve)
        return if (push) {
            (slideInHorizontally(slideSpec) { it } + fadeIn(tween(MicroMs, easing = NavigationCurve)))
                .togetherWith(slideOutHorizontally(slideSpec) { -it / 4 } + fadeOut(tween(220, easing = NavigationCurve)))
                .apply { targetContentZIndex = 2f }
        } else {
            (slideInHorizontally(slideSpec) { -it / 4 } + fadeIn(tween(StandardMs, easing = NavigationCurve)))
                .togetherWith(slideOutHorizontally(slideSpec) { it } + fadeOut(tween(220, easing = NavigationCurve)))
                .apply { targetContentZIndex = 0f }
        }
    }

    /** Clean crossfade for in-place section switches (e.g. Configure sub-tabs). */
    fun sectionCrossfade(): ContentTransform =
        fadeIn(tween(180, easing = SnappyOutCurve))
            .togetherWith(fadeOut(tween(130, easing = SnappyOutCurve)))

    /** [clip] = false for a disclosure that holds a floating card; see [surgeDisclosureClip]. */
    fun disclosureEnter(clip: Boolean = true): EnterTransition =
        expandVertically(tween(StandardMs, easing = SnappyOutCurve), clip = clip) +
            fadeIn(tween(160, easing = SnappyOutCurve))

    fun disclosureExit(clip: Boolean = true): ExitTransition =
        shrinkVertically(tween(160, easing = SnappyOutCurve), clip = clip) +
            fadeOut(tween(120, easing = SnappyOutCurve))

    /** Apple exponential-decay momentum projection (WWDC Designing Fluid Interfaces). */
    fun projectDrag(velocityPxPerSec: Float, decelerationRate: Float = 0.996f): Float =
        (velocityPxPerSec / 1000f) * decelerationRate / (1f - decelerationRate)
}

/** Standardized tactile feedback & press-scale tokens. */
object SurgeInteraction {
    const val ScaleCard = 0.97f
    const val ScaleWideCard = 0.985f
    const val ScalePill = 0.945f
    const val ScaleTab = 0.93f
    const val ScaleIcon = 0.90f
}

/** Standardized haptic vocabulary aligned to Apple's Causality/Harmony/Utility principles. */
object SurgeHaptics {
    fun HapticFeedback.tick() = performHapticFeedback(HapticFeedbackType.TextHandleMove)
    fun HapticFeedback.longPress() = performHapticFeedback(HapticFeedbackType.LongPress)
}

/** Pure-GPU press compression feedback on pointer-down (zero relayout). */
@Composable
fun Modifier.surgePressScale(
    interactionSource: MutableInteractionSource,
    pressedScale: Float = SurgeInteraction.ScaleCard,
): Modifier {
    val pressed by interactionSource.collectIsPressedAsState()
    val scale by animateFloatAsState(
        targetValue = if (pressed) pressedScale else 1f,
        animationSpec = tween(
            durationMillis = if (pressed) SurgeMotion.PressDownMs else SurgeMotion.PressUpMs,
            easing = FastOutSlowInEasing,
        ),
        label = "surgePressScale",
    )
    return graphicsLayer {
        scaleX = scale
        scaleY = scale
    }
}

/** Captured viewport-relative geometry of a card that can expand spatially into an overlay. */
@Immutable
data class SurgeCardBounds(
    val left: Float,
    val top: Float,
    val width: Float,
    val height: Float,
) {
    val right: Float get() = left + width
    val bottom: Float get() = top + height

    companion object {
        fun fromRect(rect: Rect) = SurgeCardBounds(rect.left, rect.top, rect.width, rect.height)
    }
}

/** Drives a smooth interruptible 0..1 morph between [from] and [to]. */
fun lerpFloat(start: Float, stop: Float, fraction: Float): Float =
    start + (stop - start) * fraction
