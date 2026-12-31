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
import androidx.compose.foundation.selection.selectable
import androidx.compose.foundation.selection.selectableGroup
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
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
import kotlin.math.PI
import kotlin.math.sin

/**
 * Five miniature home-screen swatches, one per [ThemePalette], rendered in each palette's own
 * tokens rather than the active theme so the user can compare them before switching.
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
                    .border(
                        width = surgeSeparatorThickness(),
                        color = hairlineColor,
                        shape = ConcordShapes.compact,
                    )
                    .padding(PreviewPadding),
                verticalArrangement = Arrangement.spacedBy(SurgeSpacing.xxs),
            ) {
                // Miniature TideHero (~60% of the inner height); concentric 16 dp - 6 dp = icon (10 dp).
                Box(
                    modifier = Modifier
                        .fillMaxWidth()
                        .weight(HeroWeight)
                        .clip(ConcordShapes.icon)
                        .background(extras.sea),
                ) {
                    MiniWave(
                        color = extras.seaCrest,
                        modifier = Modifier.fillMaxSize(),
                    )
                }
                // Miniature surface bar holding a short primary pill on its left.
                Box(
                    contentAlignment = Alignment.CenterStart,
                    modifier = Modifier
                        .fillMaxWidth()
                        .weight(BarWeight)
                        .clip(ConcordShapes.tag)
                        .background(scheme.surfaceContainer)
                        .padding(horizontal = SurgeSpacing.xxs),
                ) {
                    Box(
                        modifier = Modifier
                            .fillMaxWidth(BarPillFraction)
                            .height(BarPillHeight)
                            .clip(ConcordShapes.chip)
                            .background(scheme.primary),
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

/** One smooth sine crest across the miniature hero, echoing the app's wave mark. */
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
private val PreviewHeight = 64.dp
private val PreviewPadding = 6.dp
private val RingGap = 2.dp
private val RingRoom = RingGap + SurgeStroke.focus
private val BarPillHeight = 6.dp
private val WaveMaxAmplitude = 4.dp

private const val HeroWeight = 0.65f
private const val BarWeight = 0.35f
private const val BarPillFraction = 0.48f
private const val WaveInsetFraction = 0.16f
private const val WaveCenterY = 0.52f
private const val WaveAmplitudeFraction = 0.14f
private const val WavePeriods = 1.5
private const val WaveSteps = 24
