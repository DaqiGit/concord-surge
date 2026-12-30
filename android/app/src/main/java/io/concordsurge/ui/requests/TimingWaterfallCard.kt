package io.concordsurge.ui.requests

import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.core.tween
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.outlined.ExpandMore
import androidx.compose.material.icons.outlined.Timer
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.rotate
import androidx.compose.ui.geometry.CornerRadius
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.luminance
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import io.concordsurge.shared.model.ConnectionTiming
import io.concordsurge.shared.model.TimingPhaseKey
import io.concordsurge.shared.model.TimingWaterfall
import io.concordsurge.shared.model.TimingWaterfallData
import io.concordsurge.ui.SurgeCardSurface
import io.concordsurge.ui.SurgeIndentedDivider
import io.concordsurge.ui.MiniTag
import io.concordsurge.ui.SurgeRowGlyph
import io.concordsurge.ui.SurgeTints
import io.concordsurge.ui.theme.SurgeAlpha
import io.concordsurge.ui.theme.SurgeIcon
import io.concordsurge.ui.theme.SurgeMotion
import io.concordsurge.ui.theme.extraColors

/** Severity of the slowest phase, on the same 150 / 400 ms scale as proxy latency (DESIGN.md §1). */
internal enum class WaterfallSeverity { NORMAL, SLOW, CRITICAL }

internal fun waterfallSeverity(durationUs: Long): WaterfallSeverity = when {
    durationUs >= 400_000L -> WaterfallSeverity.CRITICAL
    durationUs >= 150_000L -> WaterfallSeverity.SLOW
    else -> WaterfallSeverity.NORMAL
}

/** Index of the longest phase (the bottleneck), or -1 when there are no segments. */
internal fun waterfallBottleneckIndex(durationsUs: List<Long>): Int {
    if (durationsUs.isEmpty()) return -1
    var best = 0
    durationsUs.forEachIndexed { i, d -> if (d > durationsUs[best]) best = i }
    return best
}

/**
 * Achromatic waterfall: every phase is neutral at 48%, the bottleneck at full onSurface, and only a
 * bottleneck past 150 ms / 400 ms turns amber / red. Phases are never colour-coded by category.
 */
@Composable
private fun phaseColor(isBottleneck: Boolean, severity: WaterfallSeverity): Color = when {
    !isBottleneck -> MaterialTheme.colorScheme.onSurface.copy(alpha = SurgeAlpha.Disabled)
    severity == WaterfallSeverity.CRITICAL -> MaterialTheme.colorScheme.error
    severity == WaterfallSeverity.SLOW -> MaterialTheme.colorScheme.tertiary
    else -> MaterialTheme.colorScheme.onSurface
}

/** Phase label; MITM keeps the indigo semantic tag instead of a coloured bar. */
@Composable
private fun PhaseLabel(phase: TimingPhaseKey, modifier: Modifier = Modifier) {
    Row(modifier = modifier, verticalAlignment = Alignment.CenterVertically) {
        if (phase == TimingPhaseKey.MITM_DECRYPT) {
            MiniTag("MITM", MaterialTheme.extraColors.indigo)
            Spacer(Modifier.width(4.dp))
        }
        Text(
            text = if (phase == TimingPhaseKey.MITM_DECRYPT) "解密" else phase.label,
            style = MaterialTheme.typography.labelSmall,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
            maxLines = 1,
            overflow = TextOverflow.Ellipsis,
        )
    }
}

/**
 * Self-contained timing card: puts total setup duration directly in the tappable card header
 * alongside the disclosure chevron, keeps durations right-aligned in tabular monospace, and
 * adapts automatically to two-line rows at large system font scales (>= 1.3x).
 */
@Composable
fun TimingWaterfallCard(
    timing: ConnectionTiming?,
    modifier: Modifier = Modifier,
) {
    val waterfall = remember(timing) { TimingWaterfall.build(timing) }
    var expanded by remember(timing) { mutableStateOf(false) }
    val hasData = waterfall != null && (waterfall.segments.isNotEmpty() || waterfall.milestones.isNotEmpty())
    val expandable = waterfall != null && waterfall.milestones.isNotEmpty()
    val chevronRot by animateFloatAsState(
        targetValue = if (expanded) 180f else 0f,
        animationSpec = tween(200),
        label = "wfHeaderChevron",
    )

    SurgeCardSurface(modifier = modifier) {
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .heightIn(min = 54.dp)
                .then(
                    if (expandable) {
                        Modifier.clickable(role = Role.Button) { expanded = !expanded }
                    } else {
                        Modifier
                    },
                )
                .padding(horizontal = 16.dp, vertical = 10.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            SurgeRowGlyph(Icons.Outlined.Timer, size = SurgeIcon.headerGlyph)
            Spacer(Modifier.width(12.dp))
            Text(
                text = "建连耗时",
                style = MaterialTheme.typography.titleMedium,
                fontWeight = FontWeight.SemiBold,
                modifier = Modifier.weight(1f),
            )
            if (hasData) {
                Text(
                    text = TimingWaterfall.formatDurationUs(waterfall.totalSetupUs),
                    style = MaterialTheme.typography.titleSmall.copy(
                        fontFamily = FontFamily.Monospace,
                        fontFeatureSettings = "tnum",
                        fontWeight = FontWeight.SemiBold,
                    ),
                    color = MaterialTheme.colorScheme.onSurface,
                    maxLines = 1,
                )
                if (expandable) {
                    Spacer(Modifier.width(4.dp))
                    Icon(
                        imageVector = Icons.Outlined.ExpandMore,
                        contentDescription = if (expanded) "收起建连明细" else "展开建连明细",
                        tint = MaterialTheme.colorScheme.onSurfaceVariant,
                        modifier = Modifier.size(19.dp).rotate(chevronRot),
                    )
                }
            }
        }

        SurgeIndentedDivider(start = 16.dp)

        Column(modifier = Modifier.padding(horizontal = 16.dp, vertical = 12.dp)) {
            if (!hasData) {
                Text(
                    text = "没有建连耗时数据",
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
            } else {
                TimingWaterfallBody(
                    waterfall = waterfall,
                    expanded = expanded,
                )
            }
        }
    }
}

@Composable
fun TimingWaterfallSection(
    timing: ConnectionTiming?,
    modifier: Modifier = Modifier,
) {
    val waterfall = remember(timing) { TimingWaterfall.build(timing) }
    var expanded by remember(timing) { mutableStateOf(false) }

    if (waterfall == null || (waterfall.segments.isEmpty() && waterfall.milestones.isEmpty())) {
        Text(
            text = "没有建连耗时数据",
            style = MaterialTheme.typography.bodySmall,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
        )
        return
    }

    Column(modifier = modifier.fillMaxWidth()) {
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .clickable(enabled = waterfall.milestones.isNotEmpty()) { expanded = !expanded }
                .padding(bottom = 10.dp),
            horizontalArrangement = Arrangement.SpaceBetween,
            verticalAlignment = Alignment.CenterVertically,
        ) {
            Text(
                text = "合计 ${TimingWaterfall.formatDurationUs(waterfall.totalSetupUs)}",
                style = MaterialTheme.typography.titleSmall.copy(
                    fontFamily = FontFamily.Monospace,
                    fontFeatureSettings = "tnum",
                ),
                fontWeight = FontWeight.SemiBold,
            )
            if (waterfall.milestones.isNotEmpty()) {
                val rotation by animateFloatAsState(if (expanded) 180f else 0f, tween(200), label = "wfChevron")
                Icon(
                    imageVector = Icons.Outlined.ExpandMore,
                    contentDescription = if (expanded) "收起明细" else "查看明细",
                    tint = MaterialTheme.colorScheme.onSurfaceVariant,
                    modifier = Modifier.size(18.dp).rotate(rotation),
                )
            }
        }
        TimingWaterfallBody(waterfall = waterfall, expanded = expanded)
    }
}

@Composable
private fun TimingWaterfallBody(
    waterfall: TimingWaterfallData,
    expanded: Boolean,
) {
    val trackBg = MaterialTheme.colorScheme.surfaceContainerHigh
    val totalUs = waterfall.totalSetupUs.coerceAtLeast(1L)
    val largeFont = LocalDensity.current.fontScale >= 1.3f

    val formattedDurations = remember(waterfall) {
        waterfall.segments.map { TimingWaterfall.formatDurationUs(it.durationUs) }
    }
    val bottleneck = remember(waterfall) { waterfallBottleneckIndex(waterfall.segments.map { it.durationUs }) }
    val maxDurationChars = remember(formattedDurations) {
        formattedDurations.maxOfOrNull { it.length } ?: 6
    }
    val durationColumnWidth = remember(maxDurationChars) {
        (maxDurationChars * 7.5f + 8f).coerceIn(58f, 92f).dp
    }

    Column(verticalArrangement = Arrangement.spacedBy(if (largeFont) 10.dp else 8.dp)) {
        waterfall.segments.forEachIndexed { index, seg ->
            val isBottleneck = index == bottleneck
            val color = phaseColor(isBottleneck, waterfallSeverity(seg.durationUs))
            val durationText = formattedDurations[index]
            val durationWeight = if (isBottleneck) FontWeight.SemiBold else FontWeight.Normal

            if (largeFont) {
                Column(
                    modifier = Modifier.fillMaxWidth(),
                    verticalArrangement = Arrangement.spacedBy(5.dp),
                ) {
                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        verticalAlignment = Alignment.CenterVertically,
                    ) {
                        PhaseLabel(seg.phase, Modifier.weight(1f))
                        Spacer(Modifier.width(8.dp))
                        Text(
                            text = durationText,
                            style = MaterialTheme.typography.labelSmall.copy(
                                fontFamily = FontFamily.Monospace,
                                fontFeatureSettings = "tnum",
                            ),
                            fontWeight = durationWeight,
                            color = MaterialTheme.colorScheme.onSurface,
                            textAlign = TextAlign.End,
                        )
                    }
                    TimelineBarCanvas(
                        startUs = seg.startUs,
                        endUs = seg.endUs,
                        totalUs = totalUs,
                        trackColor = trackBg,
                        barColor = color,
                        modifier = Modifier.fillMaxWidth().height(9.dp),
                    )
                }
            } else {
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    Row(
                        modifier = Modifier.width(86.dp),
                        verticalAlignment = Alignment.CenterVertically,
                    ) {
                        PhaseLabel(seg.phase)
                    }
                    TimelineBarCanvas(
                        startUs = seg.startUs,
                        endUs = seg.endUs,
                        totalUs = totalUs,
                        trackColor = trackBg,
                        barColor = color,
                        modifier = Modifier.weight(1f).height(9.dp),
                    )
                    Spacer(Modifier.width(8.dp))
                    Text(
                        text = durationText,
                        style = MaterialTheme.typography.labelSmall.copy(
                            fontFamily = FontFamily.Monospace,
                            fontFeatureSettings = "tnum",
                        ),
                        fontWeight = durationWeight,
                        color = MaterialTheme.colorScheme.onSurface,
                        textAlign = TextAlign.End,
                        maxLines = 1,
                        modifier = Modifier.widthIn(min = durationColumnWidth),
                    )
                }
            }
        }
    }

    AnimatedVisibility(
        visible = expanded && waterfall.milestones.isNotEmpty(),
        enter = SurgeMotion.disclosureEnter(),
        exit = SurgeMotion.disclosureExit(),
    ) {
        Column {
            Spacer(Modifier.height(12.dp))
            SurgeIndentedDivider(start = 0.dp, end = 0.dp)
            Spacer(Modifier.height(10.dp))
            Text(
                text = "各阶段相对连接建立的时间",
                style = MaterialTheme.typography.labelSmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
            )
            Spacer(Modifier.height(6.dp))
            Column(verticalArrangement = Arrangement.spacedBy(5.dp)) {
                waterfall.milestones.forEach { m ->
                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        horizontalArrangement = Arrangement.SpaceBetween,
                        verticalAlignment = Alignment.CenterVertically,
                    ) {
                        Text(
                            text = "${m.label} (${m.key})",
                            style = MaterialTheme.typography.bodySmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                            modifier = Modifier.weight(1f),
                        )
                        Spacer(Modifier.width(12.dp))
                        Text(
                            text = "+${TimingWaterfall.formatDurationUs(m.offsetUs)}",
                            style = MaterialTheme.typography.bodySmall.copy(
                                fontFamily = FontFamily.Monospace,
                                fontFeatureSettings = "tnum",
                            ),
                            textAlign = TextAlign.End,
                        )
                    }
                }
            }
        }
    }
}

@Composable
private fun TimelineBarCanvas(
    startUs: Long,
    endUs: Long,
    totalUs: Long,
    trackColor: Color,
    barColor: Color,
    modifier: Modifier = Modifier,
) {
    Canvas(modifier = modifier) {
        val radius = CornerRadius(size.height / 2f, size.height / 2f)
        drawRoundRect(
            color = trackColor,
            topLeft = Offset.Zero,
            size = size,
            cornerRadius = radius,
        )
        val startFrac = (startUs.toFloat() / totalUs.toFloat()).coerceIn(0f, 1f)
        val endFrac = (endUs.toFloat() / totalUs.toFloat()).coerceIn(startFrac, 1f)
        val rawWidth = (endFrac - startFrac) * size.width
        val minTickPx = 2.dp.toPx()
        val barX = (size.width * startFrac).coerceIn(0f, (size.width - minTickPx).coerceAtLeast(0f))
        if (rawWidth < minTickPx) {
            // Keep sub-millisecond spikes crisp & truthful as a thin marker rather than inflating duration.
            drawRoundRect(
                color = barColor,
                topLeft = Offset(barX, 0f),
                size = Size(minTickPx, size.height),
                cornerRadius = CornerRadius(minTickPx / 2f, minTickPx / 2f),
            )
        } else {
            val barW = rawWidth.coerceAtMost(size.width - barX)
            drawRoundRect(
                color = barColor,
                topLeft = Offset(barX, 0f),
                size = Size(barW, size.height),
                cornerRadius = radius,
            )
        }
    }
}
