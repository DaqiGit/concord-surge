package io.concordsurge.ui.theme

import androidx.compose.animation.ContentTransform
import androidx.compose.animation.EnterTransition
import androidx.compose.animation.ExitTransition
import androidx.compose.animation.core.Animatable
import androidx.compose.animation.core.CubicBezierEasing
import androidx.compose.animation.core.Easing
import androidx.compose.animation.core.Spring
import androidx.compose.animation.core.SpringSpec
import androidx.compose.animation.core.VisibilityThreshold
import androidx.compose.animation.core.spring
import androidx.compose.animation.core.tween
import androidx.compose.animation.expandVertically
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.shrinkVertically
import androidx.compose.animation.slideInHorizontally
import androidx.compose.animation.slideOutHorizontally
import androidx.compose.animation.togetherWith
import androidx.compose.foundation.interaction.InteractionSource
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.interaction.PressInteraction
import androidx.compose.material3.MaterialTheme
import androidx.compose.runtime.Composable
import androidx.compose.runtime.Immutable
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.drawWithCache
import androidx.compose.ui.draw.drawWithContent
import androidx.compose.ui.draw.shadow
import androidx.compose.ui.geometry.Rect
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Shape
import androidx.compose.ui.graphics.drawOutline
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.graphics.drawscope.clipRect
import androidx.compose.ui.graphics.drawscope.translate
import androidx.compose.ui.hapticfeedback.HapticFeedback
import androidx.compose.ui.hapticfeedback.HapticFeedbackType
import androidx.compose.ui.layout.Measurable
import androidx.compose.ui.layout.MeasureResult
import androidx.compose.ui.layout.MeasureScope
import androidx.compose.ui.node.LayoutModifierNode
import androidx.compose.ui.node.ModifierNodeElement
import androidx.compose.ui.platform.InspectorInfo
import androidx.compose.ui.unit.Constraints
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.IntOffset
import androidx.compose.ui.unit.dp
import kotlinx.coroutines.Job
import kotlinx.coroutines.launch
import kotlin.math.abs

/**
 * Single source of truth for Concord Surge Tide 2.0's spacing scale, radii, specular material
 * system, motion physics, and zero-recomposition tactile interaction primitives (see `DESIGN.md`).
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
 * How far cards rise off what they lie on. Elevation pairs a low-cost platform shadow tinted with
 * `cardShadow` with a top-lit specular rim ([surgeCardMaterial]) so dark-mode cards keep crisp
 * spatial depth on obsidian surfaces.
 */
object SurgeElevation {
    /** Standard elevated card on canvas or sheet. */
    val card: Dp = 6.dp
    /** Floating frosted capsule dock above scrolling pages. */
    val dock: Dp = 12.dp
}

/**
 * How far from a card at [SurgeElevation.card] its shadow can still be seen; below the card, where the
 * light throws it furthest, it fades out within ~16 dp. A clip that must keep the shadow leaves this.
 */
val SurgeShadowRoom: Dp = 32.dp

/**
 * Lets a card float on a soft shadow in the theme's own hue.
 *
 * Goes BEFORE `clip` and `background` in the chain, and after any `pressScale`, so that the shadow
 * scales with the card. An `alpha` belongs before it, outside, so that card and shadow fade as one layer.
 */
@Composable
fun Modifier.surgeFloat(shape: Shape, elevation: Dp = SurgeElevation.card, strength: Float = 1f): Modifier {
    val base = MaterialTheme.extraColors.cardShadow
    val tint = if (strength == 1f) base else base.copy(alpha = base.alpha * strength)
    return shadow(elevation, shape, clip = false, ambientColor = tint, spotColor = tint)
}

/**
 * Tide 2.0 tactile card material in a single `drawWithCache` pass (zero recomposition, zero extra
 * Compose layers): tinted platform shadow + subtle top-to-bottom surface luminance sheen +
 * crisp 1px directional top-lit specular rim border.
 */
fun Modifier.surgeCardMaterial(
    shape: Shape,
    elevation: Dp = SurgeElevation.card,
    strength: Float = 1f,
    containerTop: Color,
    containerBottom: Color,
    specularTop: Color,
    specularBottom: Color,
    shadowTint: Color,
    showSpecularRim: Boolean = true,
): Modifier {
    val effectiveShadowTint = if (strength == 1f) {
        shadowTint
    } else {
        shadowTint.copy(alpha = shadowTint.alpha * strength)
    }
    val withShadow = if (elevation > 0.dp) {
        shadow(
            elevation = elevation,
            shape = shape,
            clip = false,
            ambientColor = effectiveShadowTint,
            spotColor = effectiveShadowTint,
        )
    } else {
        this
    }
    return withShadow
        .clip(shape)
        .drawWithCache {
            val fillBrush = Brush.verticalGradient(
                colors = listOf(containerTop, containerBottom),
                startY = 0f,
                endY = size.height,
            )
            val strokePx = maxOf(1f, 0.75.dp.toPx())
            val inset = strokePx / 2f
            val rimBrush = if (showSpecularRim) {
                Brush.verticalGradient(
                    colors = listOf(specularTop, specularBottom),
                    startY = 0f,
                    endY = size.height,
                )
            } else {
                null
            }
            val rimOutline = if (showSpecularRim) {
                shape.createOutline(
                    size = Size(
                        width = (size.width - strokePx).coerceAtLeast(0f),
                        height = (size.height - strokePx).coerceAtLeast(0f),
                    ),
                    layoutDirection = layoutDirection,
                    density = this,
                )
            } else {
                null
            }
            val rimStroke = Stroke(width = strokePx)
            onDrawWithContent {
                drawRect(brush = fillBrush)
                drawContent()
                if (rimBrush != null && rimOutline != null) {
                    translate(left = inset, top = inset) {
                        drawOutline(
                            outline = rimOutline,
                            brush = rimBrush,
                            style = rimStroke,
                        )
                    }
                }
            }
        }
}

/** Convenience overload reading the active Tide 2.0 theme's sheen, specular rim, and shadow tint. */
@Composable
fun Modifier.surgeCardMaterial(
    shape: Shape = ConcordShapes.card,
    elevation: Dp = SurgeElevation.card,
    strength: Float = 1f,
    showSpecularRim: Boolean = true,
): Modifier {
    val extras = MaterialTheme.extraColors
    return surgeCardMaterial(
        shape = shape,
        elevation = elevation,
        strength = strength,
        containerTop = extras.cardSheenTop,
        containerBottom = extras.cardSheenBottom,
        specularTop = extras.specularTop,
        specularBottom = extras.specularBottom,
        shadowTint = extras.cardShadow,
        showSpecularRim = showSpecularRim,
    )
}

/**
 * Draws only the directional top-lit 1px specular rim over a custom-painted surface (such as
 * `TideHero`, frosted glass capsules, or semantic alert banners) in a single `drawWithCache` pass.
 */
fun Modifier.surgeSpecularRim(
    shape: Shape,
    specularTop: Color,
    specularBottom: Color,
    strokeWidth: Dp = 0.75.dp,
): Modifier = drawWithCache {
    val strokePx = maxOf(1f, strokeWidth.toPx())
    val inset = strokePx / 2f
    val rimBrush = Brush.verticalGradient(
        colors = listOf(specularTop, specularBottom),
        startY = 0f,
        endY = size.height,
    )
    val rimOutline = shape.createOutline(
        size = Size(
            width = (size.width - strokePx).coerceAtLeast(0f),
            height = (size.height - strokePx).coerceAtLeast(0f),
        ),
        layoutDirection = layoutDirection,
        density = this,
    )
    val rimStroke = Stroke(width = strokePx)
    onDrawWithContent {
        drawContent()
        translate(left = inset, top = inset) {
            drawOutline(
                outline = rimOutline,
                brush = rimBrush,
                style = rimStroke,
            )
        }
    }
}

@Composable
fun Modifier.surgeSpecularRim(
    shape: Shape = ConcordShapes.card,
    strokeWidth: Dp = 0.75.dp,
): Modifier {
    val extras = MaterialTheme.extraColors
    return surgeSpecularRim(
        shape = shape,
        specularTop = extras.specularTop,
        specularBottom = extras.specularBottom,
        strokeWidth = strokeWidth,
    )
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
 * Unified motion choreography & physics curves for Concord Surge Tide 2.0.
 * Screens should never hardcode easing curves or durations; use these canonical specs.
 */
object SurgeMotion {
    /** Crisp deceleration for pages that slide in and out. */
    val NavigationCurve: Easing = CubicBezierEasing(0.28f, 0.85f, 0.22f, 1.0f)

    /** Snappy ease-out for micro UI state transitions (Emil Kowalski strong ease-out). */
    val SnappyOutCurve: Easing = CubicBezierEasing(0.23f, 1.0f, 0.32f, 1.0f)

    const val PressDownMs = 85
    const val PressUpMs = 170
    const val MicroMs = 150
    const val StandardMs = 200
    const val NavigationMs = 270
    /** The tide rising through the home hero: the one long, authored moment of the app. */
    const val TideMs = 1100
    val TideCurve: Easing = CubicBezierEasing(0.33f, 0f, 0.15f, 1f)

    /** Crisp spring for tactile press release (interruptible, snappy bounce-free recovery). */
    val PressReleaseSpring: SpringSpec<Float> = spring(
        dampingRatio = 0.88f,
        stiffness = 600f,
        visibilityThreshold = 0.0005f,
    )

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

    /** Pixel-exact placement spring for `LazyItemScope.animateItem` card reordering. */
    fun placementSpring(): SpringSpec<IntOffset> = spring(
        dampingRatio = 0.88f,
        stiffness = Spring.StiffnessMedium,
        visibilityThreshold = IntOffset.VisibilityThreshold,
    )

    /** Gentle reduced-motion crossfade replacing vestibular slides/morphs. */
    fun reducedFade(): ContentTransform =
        fadeIn(tween(MicroMs, easing = SnappyOutCurve))
            .togetherWith(fadeOut(tween(120, easing = SnappyOutCurve)))

    /** Hierarchical push/pop parallax transition with strict zIndex ordering & reduced-motion fallback. */
    fun pushPopTransition(push: Boolean, reducedMotion: Boolean = false): ContentTransform {
        if (reducedMotion) return reducedFade()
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

    /** Clean crossfade for in-place section switches (e.g. Configure/Proxies/DNS sub-tabs). */
    fun sectionCrossfade(): ContentTransform =
        fadeIn(tween(180, easing = SnappyOutCurve))
            .togetherWith(fadeOut(tween(130, easing = SnappyOutCurve)))

    /** [clip] = false for a disclosure that holds a floating card; see [surgeDisclosureClip]. */
    fun disclosureEnter(clip: Boolean = true, reducedMotion: Boolean = false): EnterTransition =
        if (reducedMotion) {
            fadeIn(tween(MicroMs, easing = SnappyOutCurve))
        } else {
            expandVertically(tween(StandardMs, easing = SnappyOutCurve), clip = clip) +
                fadeIn(tween(160, easing = SnappyOutCurve))
        }

    fun disclosureExit(clip: Boolean = true, reducedMotion: Boolean = false): ExitTransition =
        if (reducedMotion) {
            fadeOut(tween(120, easing = SnappyOutCurve))
        } else {
            shrinkVertically(tween(160, easing = SnappyOutCurve), clip = clip) +
                fadeOut(tween(120, easing = SnappyOutCurve))
        }

    /** Apple exponential-decay momentum projection (WWDC Designing Fluid Interfaces). */
    fun projectDrag(velocityPxPerSec: Float, decelerationRate: Float = 0.996f): Float =
        (velocityPxPerSec / 1000f) * decelerationRate / (1f - decelerationRate)

    /**
     * Apple asymptotic rubber-band curve (WWDC Designing Fluid Interfaces): resists progressively
     * past boundaries without ever hitting a hard stop, bounded strictly below [dimension].
     */
    fun rubberband(overshoot: Float, dimension: Float, constant: Float = 0.55f): Float {
        if (dimension <= 0f || overshoot == 0f) return 0f
        val c = constant.coerceAtLeast(0.01f)
        return (overshoot * dimension * c) / (dimension + c * abs(overshoot))
    }

    /**
     * Converts a downward dismissal flick velocity (px/s) into a bounded negative normalized
     * progress velocity (`1/s`) for [ContainerCollapseSpring] velocity handoff.
     */
    fun normalizedDismissVelocity(
        velocityPxPerSec: Float,
        travelDistancePx: Float,
        maxAbsVelocity: Float = 6f,
    ): Float {
        if (velocityPxPerSec <= 0f || travelDistancePx <= 1f) return 0f
        return -(velocityPxPerSec / travelDistancePx).coerceIn(0f, maxAbsVelocity)
    }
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

/**
 * Pure-GPU, zero-recomposition press compression feedback on pointer-down (asymmetric 85ms
 * `SnappyOutCurve` down, crisp spring release) implemented as a [ModifierNodeElement].
 */
@Composable
fun Modifier.surgePressScale(
    interactionSource: MutableInteractionSource,
    pressedScale: Float = SurgeInteraction.ScaleCard,
): Modifier {
    val reducedMotion = LocalReducedMotion.current
    return this then SurgePressScaleElement(
        interactionSource = interactionSource,
        pressedScale = pressedScale,
        reducedMotion = reducedMotion,
    )
}

private data class SurgePressScaleElement(
    val interactionSource: InteractionSource,
    val pressedScale: Float,
    val reducedMotion: Boolean,
) : ModifierNodeElement<SurgePressScaleNode>() {
    override fun create(): SurgePressScaleNode = SurgePressScaleNode(
        interactionSource = interactionSource,
        pressedScale = pressedScale,
        reducedMotion = reducedMotion,
    )

    override fun update(node: SurgePressScaleNode) {
        node.update(interactionSource, pressedScale, reducedMotion)
    }

    override fun InspectorInfo.inspectableProperties() {
        name = "surgePressScale"
        properties["pressedScale"] = pressedScale
        properties["reducedMotion"] = reducedMotion
    }
}

private class SurgePressScaleNode(
    private var interactionSource: InteractionSource,
    private var pressedScale: Float,
    private var reducedMotion: Boolean,
) : Modifier.Node(), LayoutModifierNode {

    private val scale = Animatable(1f)
    private var collectJob: Job? = null
    private var animJob: Job? = null

    override fun onAttach() {
        startCollecting()
    }

    override fun onDetach() {
        collectJob?.cancel()
        collectJob = null
        animJob?.cancel()
        animJob = null
    }

    fun update(
        interactionSource: InteractionSource,
        pressedScale: Float,
        reducedMotion: Boolean,
    ) {
        val sourceChanged = this.interactionSource != interactionSource
        this.interactionSource = interactionSource
        this.pressedScale = pressedScale
        this.reducedMotion = reducedMotion
        if (reducedMotion && isAttached) {
            animJob?.cancel()
            animJob = coroutineScope.launch { scale.snapTo(1f) }
        }
        if (sourceChanged && isAttached) {
            startCollecting()
        }
    }

    private fun startCollecting() {
        collectJob?.cancel()
        collectJob = coroutineScope.launch {
            var activePresses = 0
            interactionSource.interactions.collect { interaction ->
                when (interaction) {
                    is PressInteraction.Press -> activePresses++
                    is PressInteraction.Release, is PressInteraction.Cancel ->
                        activePresses = (activePresses - 1).coerceAtLeast(0)
                }
                val pressed = activePresses > 0
                animJob?.cancel()
                animJob = coroutineScope.launch {
                    if (reducedMotion) {
                        scale.snapTo(1f)
                    } else if (pressed) {
                        scale.animateTo(
                            targetValue = pressedScale,
                            animationSpec = tween(
                                durationMillis = SurgeMotion.PressDownMs,
                                easing = SurgeMotion.SnappyOutCurve,
                            ),
                        )
                    } else {
                        scale.animateTo(
                            targetValue = 1f,
                            animationSpec = SurgeMotion.PressReleaseSpring,
                        )
                    }
                }
            }
        }
    }

    override fun MeasureScope.measure(
        measurable: Measurable,
        constraints: Constraints,
    ): MeasureResult {
        val placeable = measurable.measure(constraints)
        return layout(placeable.width, placeable.height) {
            placeable.placeWithLayer(0, 0) {
                val s = scale.value
                scaleX = s
                scaleY = s
            }
        }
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
