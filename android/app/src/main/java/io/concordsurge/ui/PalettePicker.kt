package io.concordsurge.ui

import androidx.compose.animation.animateColorAsState
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.core.tween
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.selection.selectable
import androidx.compose.foundation.selection.selectableGroup
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.drawWithCache
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.StrokeJoin
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.platform.LocalHapticFeedback
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import io.concordsurge.shared.model.ThemePalette
import io.concordsurge.ui.theme.ConcordShapes
import io.concordsurge.ui.theme.SurgeAlpha
import io.concordsurge.ui.theme.SurgeHaptics.tick
import io.concordsurge.ui.theme.SurgeInteraction
import io.concordsurge.ui.theme.SurgeMotion
import io.concordsurge.ui.theme.SurgeSpacing
import io.concordsurge.ui.theme.SurgeStroke
import io.concordsurge.ui.theme.colors
import io.concordsurge.ui.theme.extraColors
import io.concordsurge.ui.theme.surgeSpecularRim
import kotlin.math.PI
import kotlin.math.sin

/**
 * Five miniature Tide 2.0 home-screen swatches, one per [ThemePalette], rendered in each
 * palette's own specular tokens, luminous wave aura, and telemetry accents so the user can
 * compare them live before switching.
 */
@Composable
fun PalettePicker(
    selected: ThemePalette,
    dark: Boolean,
    onSelect: (ThemePalette) -> Unit,
    modifier: Modifier = Modifier,
) {
    Row(
        modifier = modifier
            .fillMaxWidth()
            .selectableGroup(),
        horizontalArrangement = Arrangement.spacedBy(TileSpacing),
    ) {
        ThemePalette.entries.forEach { palette ->
            PaletteTile(
                palette = palette,
                dark = dark,
                selected = palette == selected,
                onSelect = { onSelect(palette) },
                modifier = Modifier.weight(1f),
            )
        }
    }
}

/** Compact inline preview pill showing a palette's sea aura + wave crest (used in MoreScreen). */
@Composable
fun PaletteMiniSwatch(
    palette: ThemePalette,
    dark: Boolean,
    modifier: Modifier = Modifier,
) {
    val preview = palette.colors(dark)
    val extras = preview.extras
    Box(
        modifier = modifier
            .size(width = 34.dp, height = 22.dp)
            .clip(ConcordShapes.tag)
            .drawWithCache {
                val aura = Brush.radialGradient(
                    colors = listOf(extras.seaAura.copy(alpha = 0.65f), Color.Transparent),
                    center = Offset(size.width * 0.78f, size.height * 0.25f),
                    radius = size.maxDimension * 0.9f,
                )
                onDrawBehind {
                    drawRect(extras.sea)
                    drawRect(aura)
                }
            }
            .surgeSpecularRim(
                shape = ConcordShapes.tag,
                specularTop = extras.specularTop,
                specularBottom = extras.specularBottom,
            ),
    ) {
        MiniWave(
            color = extras.seaCrest,
            modifier = Modifier.fillMaxSize(),
        )
    }
}

@Composable
private fun PaletteTile(
    palette: ThemePalette,
    dark: Boolean,
    selected: Boolean,
    onSelect: () -> Unit,
    modifier: Modifier = Modifier,
) {
    val preview = palette.colors(dark)
    val scheme = preview.scheme
    val extras = preview.extras
    val interaction = remember { MutableInteractionSource() }
    val haptics = LocalHapticFeedback.current

    val ringAlpha by animateFloatAsState(
        targetValue = if (selected) SurgeAlpha.Full else 0f,
        animationSpec = tween(SurgeMotion.MicroMs, easing = SurgeMotion.SnappyOutCurve),
        label = "paletteRingAlpha",
    )
    val labelColor by animateColorAsState(
        targetValue = if (selected) {
            MaterialTheme.colorScheme.onSurface
        } else {
            MaterialTheme.colorScheme.onSurfaceVariant
        },
        animationSpec = tween(SurgeMotion.MicroMs, easing = SurgeMotion.SnappyOutCurve),
        label = "paletteLabelColor",
    )
    val ringColor = MaterialTheme.colorScheme.primary
    val cardBorder = MaterialTheme.extraColors.cardBorder
    val hairlineColor = cardBorder.copy(alpha = cardBorder.alpha * (SurgeAlpha.Full - ringAlpha))

    Column(
        modifier = modifier
            .heightIn(min = 48.dp)
            .pressScale(interaction, pressedScale = SurgeInteraction.ScaleCard)
            .selectable(
                selected = selected,
                interactionSource = interaction,
                indication = null,
                role = Role.RadioButton,
            ) {
                if (!selected) {
                    haptics.tick()
                    onSelect()
                }
            }
            .semantics { contentDescription = palette.label },
        horizontalAlignment = Alignment.CenterHorizontally,
    ) {
        // Reserve the focus ring's thickness + gap in every tile so selecting never shifts layout.
        // Concentricity: card (20 dp) - 2 dp stroke - 2 dp gap = compact (16 dp).
        Box(
            modifier = Modifier
                .fillMaxWidth()
                .border(
                    width = SurgeStroke.focus,
                    color = ringColor.copy(alpha = ringAlpha),
                    shape = ConcordShapes.card,
                )
                .padding(RingRoom),
        ) {
            Column(
                modifier = Modifier
                    .fillMaxWidth()
                    .height(PreviewHeight)
                    .clip(ConcordShapes.compact)
                    .background(scheme.background)
                    .surgeSpecularRim(
                        shape = ConcordShapes.compact,
                        specularTop = extras.specularTop,
                        specularBottom = hairlineColor,
                    )
                    .padding(PreviewPadding),
                verticalArrangement = Arrangement.spacedBy(SurgeSpacing.xxs),
            ) {
                // Miniature TideHero 2.0 (~62% height) with radial aura + glowing wave crest.
                Box(
                    modifier = Modifier
                        .fillMaxWidth()
                        .weight(HeroWeight)
                        .clip(ConcordShapes.icon)
                        .drawWithCache {
                            val aura = Brush.radialGradient(
                                colors = listOf(extras.seaAura.copy(alpha = 0.65f), Color.Transparent),
                                center = Offset(size.width * 0.78f, size.height * 0.25f),
                                radius = size.maxDimension * 0.9f,
                            )
                            onDrawBehind {
                                drawRect(extras.sea)
                                drawRect(aura)
                            }
                        },
                ) {
                    MiniWave(
                        color = extras.seaCrest,
                        modifier = Modifier.fillMaxSize(),
                    )
                }
                // Miniature Bento bar holding primary pill + crisp telemetry dot.
                Row(
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.SpaceBetween,
                    modifier = Modifier
                        .fillMaxWidth()
                        .weight(BarWeight)
                        .clip(ConcordShapes.tag)
                        .background(scheme.surfaceContainer)
                        .surgeSpecularRim(
                            shape = ConcordShapes.tag,
                            specularTop = extras.specularTop,
                            specularBottom = extras.specularBottom,
                        )
                        .padding(horizontal = SurgeSpacing.xxs),
                ) {
                    Box(
                        modifier = Modifier
                            .fillMaxWidth(BarPillFraction)
                            .height(BarPillHeight)
                            .clip(ConcordShapes.chip)
                            .background(scheme.primary),
                    )
                    Box(
                        modifier = Modifier
                            .size(5.dp)
                            .background(extras.telemetry.healthy, CircleShape),
                    )
                }
            }
        }
        Spacer(Modifier.height(SurgeSpacing.xxs))
        Text(
            text = palette.label,
            style = MaterialTheme.typography.labelMedium,
            fontWeight = if (selected) FontWeight.SemiBold else FontWeight.Medium,
            color = labelColor,
            textAlign = TextAlign.Center,
            maxLines = 1,
            softWrap = false,
            overflow = TextOverflow.Ellipsis,
        )
    }
}

/** One glowing sine crest across the miniature hero, echoing the app's Tide 2.0 signal canvas. */
@Composable
private fun MiniWave(color: Color, modifier: Modifier = Modifier) {
    val path = remember { Path() }
    Canvas(modifier) {
        val padX = size.width * WaveInsetFraction
        val span = (size.width - padX * 2f).coerceAtLeast(1f)
        val midY = size.height * WaveCenterY
        val amp = (size.height * WaveAmplitudeFraction).coerceAtMost(WaveMaxAmplitude.toPx())
        path.reset()
        for (i in 0..WaveSteps) {
            val t = i / WaveSteps.toFloat()
            val x = padX + span * t
            val y = midY - amp * sin(t * WavePeriods * 2.0 * PI).toFloat()
            if (i == 0) path.moveTo(x, y) else path.lineTo(x, y)
        }
        drawPath(
            path = path,
            color = color.copy(alpha = 0.30f),
            style = Stroke(
                width = (SurgeStroke.data * 2.4f).toPx(),
                cap = StrokeCap.Round,
                join = StrokeJoin.Round,
            ),
        )
        drawPath(
            path = path,
            color = color,
            style = Stroke(
                width = SurgeStroke.data.toPx(),
                cap = StrokeCap.Round,
                join = StrokeJoin.Round,
            ),
        )
    }
}

private val TileSpacing = 10.dp
private val PreviewHeight = 66.dp
private val PreviewPadding = 6.dp
private val RingGap = 2.dp
private val RingRoom = RingGap + SurgeStroke.focus
private val BarPillHeight = 5.5.dp
private val WaveMaxAmplitude = 4.dp

private const val HeroWeight = 0.64f
private const val BarWeight = 0.36f
private const val BarPillFraction = 0.50f
private const val WaveInsetFraction = 0.14f
private const val WaveCenterY = 0.52f
private const val WaveAmplitudeFraction = 0.15f
private const val WavePeriods = 1.5
private const val WaveSteps = 24
