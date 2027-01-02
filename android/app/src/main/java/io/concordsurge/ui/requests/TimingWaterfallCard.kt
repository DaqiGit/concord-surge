package io.concordsurge.ui.requests

import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.core.tween
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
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
import androidx.compose.material.icons.outlined.Info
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
import androidx.compose.ui.draw.clip
import androidx.compose.ui.geometry.CornerRadius
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import io.concordsurge.shared.model.ConnectionTiming
import io.concordsurge.shared.model.TimingPhaseKey
import io.concordsurge.shared.model.TimingSegment
import io.concordsurge.shared.model.TimingWaterfall
import io.concordsurge.shared.model.TimingWaterfallData
import io.concordsurge.ui.MiniTag
import io.concordsurge.ui.SurgeCardSurface
import io.concordsurge.ui.SurgeIndentedDivider
import io.concordsurge.ui.SurgeInsetShape
import io.concordsurge.ui.SurgeRowGlyph
import io.concordsurge.ui.theme.LocalReducedMotion
import io.concordsurge.ui.theme.SurgeAlpha
import io.concordsurge.ui.theme.SurgeIcon
import io.concordsurge.ui.theme.SurgeMotion
import io.concordsurge.ui.theme.extraColors
import io.concordsurge.ui.theme.telemetryColors
import kotlin.math.roundToInt

/** Severity of a phase or total setup duration, on the 150 / 400 ms latency scale. */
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

/** Rounded percentage share (0..100) of [segmentDurationUs] relative to [totalUs]. */
internal fun waterfallSharePercent(segmentDurationUs: Long, totalUs: Long): Int {
    if (segmentDurationUs <= 0L || totalUs <= 0L) return 0
    return ((segmentDurationUs.toDouble() / totalUs.toDouble()) * 100.0)
        .roundToInt()
        .coerceIn(0, 100)
}

/** Actionable diagnostic hint when the bottleneck phase exceeds 150 ms. */
internal fun slowPhaseDiagnosticHint(phase: TimingPhaseKey, durationUs: Long): String? {
    if (durationUs < 150_000L) return null
    return when (phase) {
        TimingPhaseKey.DNS -> "DNS 解析偏慢，建议排查上游延迟或开启 Fake-IP"
        TimingPhaseKey.ROUTE -> "规则路由匹配耗时偏高，可精简正则或前移高频规则"
        TimingPhaseKey.TCP -> "TCP 建连延迟偏高，可对节点测速并切换更近线路"
        TimingPhaseKey.TLS_HANDSHAKE -> "TLS / 协议握手耗时较长，链路可能存在丢包或高 RTT"
        TimingPhaseKey.MITM_DECRYPT -> "MITM 证书签发或本地 TLS 解密耗时偏高"
    }
}

/** Harmonized Tide 2.0 5-stage semantic palette for timing waterfall segments. */
@Composable
private fun stageSemanticColor(phase: TimingPhaseKey): Color {
    val t = MaterialTheme.telemetryColors
    return when (phase) {
        TimingPhaseKey.DNS -> t.dns
        TimingPhaseKey.ROUTE -> t.flow
        TimingPhaseKey.TCP -> t.healthy
        TimingPhaseKey.TLS_HANDSHAKE -> t.encrypted
        TimingPhaseKey.MITM_DECRYPT -> t.caution
    }
}

@Composable
private fun severityTint(severity: WaterfallSeverity, normal: Color): Color {
    val t = MaterialTheme.telemetryColors
    return when (severity) {
        WaterfallSeverity.CRITICAL -> t.critical
        WaterfallSeverity.SLOW -> t.caution
        WaterfallSeverity.NORMAL -> normal
    }
}

/** Phase label with harmonized color dot; MITM decryption keeps a subtle tag. */
@Composable
private fun PhaseLabel(
    phase: TimingPhaseKey,
    stageColor: Color,
    isBottleneck: Boolean,
    modifier: Modifier = Modifier,
) {
    Row(modifier = modifier, verticalAlignment = Alignment.CenterVertically) {
        Box(
            modifier = Modifier
                .size(6.dp)
                .clip(CircleShape)
                .background(stageColor),
        )
        Spacer(Modifier.width(6.dp))
        if (phase == TimingPhaseKey.MITM_DECRYPT) {
            MiniTag("MITM", stageColor)
            Spacer(Modifier.width(4.dp))
        }
        Text(
            text = if (phase == TimingPhaseKey.MITM_DECRYPT) "解密" else phase.label,
            style = MaterialTheme.typography.labelSmall,
            fontWeight = if (isBottleneck) FontWeight.SemiBold else FontWeight.Normal,
            color = if (isBottleneck) MaterialTheme.colorScheme.onSurface else MaterialTheme.colorScheme.onSurfaceVariant,
            maxLines = 1,
            overflow = TextOverflow.Ellipsis,
        )
    }
}

/**
 * Tide 2.0 multi-color connection timing waterfall card:
 * - Total setup duration in tappable header with severity tint (150/400ms scale)
 * - 6dp stacked proportional silhouette ribbon right below the header
 * - Harmonized 5-stage semantic bars (`DNS` sky, `ROUTE` flow, `TCP` healthy, `TLS` encrypted, `MITM` caution)
 * - Whisper-quiet 0%/50%/100% vertical reference hairlines, bottleneck share %, and slow-stage hint
 * - Adapts automatically to two-line rows at large system font scales (>= 1.3x).
 */
@Composable
fun TimingWaterfallCard(
    timing: ConnectionTiming?,
    modifier: Modifier = Modifier,
) {
    val waterfall = remember(timing) { TimingWaterfall.build(timing) }
    var expanded by remember(timing) { mutableStateOf(false) }
    val reducedMotion = LocalReducedMotion.current
    val hasData = waterfall != null && (waterfall.segments.isNotEmpty() || waterfall.milestones.isNotEmpty())
    val expandable = waterfall != null && waterfall.milestones.isNotEmpty()
    val chevronRot by animateFloatAsState(
        targetValue = if (expanded) 180f else 0f,
        animationSpec = tween(
            durationMillis = if (reducedMotion) 0 else SurgeMotion.StandardMs,
            easing = SurgeMotion.SnappyOutCurve,
        ),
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
                val totalSeverity = waterfallSeverity(waterfall.totalSetupUs)
                val totalColor = severityTint(totalSeverity, MaterialTheme.colorScheme.onSurface)
                Text(
                    text = TimingWaterfall.formatDurationUs(waterfall.totalSetupUs),
                    style = MaterialTheme.typography.titleSmall.copy(
                        fontWeight = FontWeight.SemiBold,
                    ),
                    color = totalColor,
                    maxLines = 1,
                )
                if (expandable) {
                    Spacer(Modifier.width(4.dp))
                    Icon(
                        imageVector = Icons.Outlined.ExpandMore,
                        contentDescription = if (expanded) "收起建连明细" else "展开建连明细",
                        tint = MaterialTheme.colorScheme.onSurfaceVariant,
                        modifier = Modifier
                            .size(19.dp)
                            .graphicsLayer { rotationZ = chevronRot },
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
                    reducedMotion = reducedMotion,
                )
            }
        }
    }
}

@Composable
private fun TimingWaterfallBody(
    waterfall: TimingWaterfallData,
    expanded: Boolean,
    reducedMotion: Boolean,
) {
    val trackBg = MaterialTheme.colorScheme.surfaceContainerHigh
    val gridColor = MaterialTheme.extraColors.separator
    val totalUs = waterfall.totalSetupUs.coerceAtLeast(1L)
    val largeFont = LocalDensity.current.fontScale >= 1.3f

    val bottleneck = remember(waterfall) { waterfallBottleneckIndex(waterfall.segments.map { it.durationUs }) }
    val segmentDurationsSum = remember(waterfall) {
        waterfall.segments.sumOf { it.durationUs }.coerceAtLeast(1L)
    }
    val formattedDurations = remember(waterfall, bottleneck, segmentDurationsSum) {
        waterfall.segments.mapIndexed { idx, seg ->
            val base = TimingWaterfall.formatDurationUs(seg.durationUs)
            if (idx == bottleneck && waterfall.segments.size > 1) {
                val pct = waterfallSharePercent(seg.durationUs, segmentDurationsSum)
                if (pct > 0) "$base · $pct%" else base
            } else {
                base
            }
        }
    }
    val maxDurationChars = remember(formattedDurations) {
        formattedDurations.maxOfOrNull { it.length } ?: 6
    }
    val durationColumnWidth = remember(maxDurationChars) {
        (maxDurationChars * 6.8f + 10f).coerceIn(62f, 112f).dp
    }

    val stageColors = waterfall.segments.map { stageSemanticColor(it.phase) }

    // Top 6dp stacked proportional silhouette ribbon
    if (waterfall.segments.isNotEmpty()) {
        ProportionalSilhouetteRibbon(
            segments = waterfall.segments,
            colors = stageColors,
            trackColor = trackBg,
            modifier = Modifier
                .fillMaxWidth()
                .height(6.dp),
        )
        Spacer(Modifier.height(12.dp))
    }

    Column(verticalArrangement = Arrangement.spacedBy(if (largeFont) 10.dp else 8.dp)) {
        waterfall.segments.forEachIndexed { index, seg ->
            val isBottleneck = index == bottleneck
            val stageColor = stageColors[index]
            val segSeverity = waterfallSeverity(seg.durationUs)
            val durationText = formattedDurations[index]
            val durationColor = if (isBottleneck) {
                severityTint(segSeverity, MaterialTheme.colorScheme.onSurface)
            } else {
                MaterialTheme.colorScheme.onSurfaceVariant
            }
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
                        PhaseLabel(
                            phase = seg.phase,
                            stageColor = stageColor,
                            isBottleneck = isBottleneck,
                            modifier = Modifier.weight(1f),
                        )
                        Spacer(Modifier.width(8.dp))
                        Text(
                            text = durationText,
                            style = MaterialTheme.typography.labelSmall,
                            fontWeight = durationWeight,
                            color = durationColor,
                            textAlign = TextAlign.End,
                        )
                    }
                    TimelineBarCanvas(
                        startUs = seg.startUs,
                        endUs = seg.endUs,
                        totalUs = totalUs,
                        trackColor = trackBg,
                        gridColor = gridColor,
                        barColor = stageColor,
                        isBottleneck = isBottleneck,
                        modifier = Modifier.fillMaxWidth().height(9.dp),
                    )
                }
            } else {
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    Row(
                        modifier = Modifier.width(96.dp),
                        verticalAlignment = Alignment.CenterVertically,
                    ) {
                        PhaseLabel(
                            phase = seg.phase,
                            stageColor = stageColor,
                            isBottleneck = isBottleneck,
                        )
                    }
                    TimelineBarCanvas(
                        startUs = seg.startUs,
                        endUs = seg.endUs,
                        totalUs = totalUs,
                        trackColor = trackBg,
                        gridColor = gridColor,
                        barColor = stageColor,
                        isBottleneck = isBottleneck,
                        modifier = Modifier.weight(1f).height(9.dp),
                    )
                    Spacer(Modifier.width(8.dp))
                    Text(
                        text = durationText,
                        style = MaterialTheme.typography.labelSmall,
                        fontWeight = durationWeight,
                        color = durationColor,
                        textAlign = TextAlign.End,
                        maxLines = 1,
                        modifier = Modifier.widthIn(min = durationColumnWidth),
                    )
                }
            }
        }
    }

    // Slow-stage diagnostic callout when bottleneck >= 150ms
    val bottleneckSeg = waterfall.segments.getOrNull(bottleneck)
    if (bottleneckSeg != null) {
        val hint = slowPhaseDiagnosticHint(bottleneckSeg.phase, bottleneckSeg.durationUs)
        if (hint != null) {
            val hintColor = severityTint(
                waterfallSeverity(bottleneckSeg.durationUs),
                MaterialTheme.telemetryColors.caution,
            )
            Spacer(Modifier.height(10.dp))
            Surface(
                shape = SurgeInsetShape,
                color = hintColor.copy(alpha = SurgeAlpha.Tint),
                modifier = Modifier.fillMaxWidth(),
            ) {
                Row(
                    modifier = Modifier.padding(horizontal = 10.dp, vertical = 8.dp),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(8.dp),
                ) {
                    Icon(
                        imageVector = Icons.Outlined.Info,
                        contentDescription = null,
                        tint = hintColor,
                        modifier = Modifier.size(16.dp),
                    )
                    Text(
                        text = hint,
                        style = MaterialTheme.typography.labelSmall,
                        color = hintColor,
                    )
                }
            }
        }
    }

    AnimatedVisibility(
        visible = expanded && waterfall.milestones.isNotEmpty(),
        enter = SurgeMotion.disclosureEnter(reducedMotion = reducedMotion),
        exit = SurgeMotion.disclosureExit(reducedMotion = reducedMotion),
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
                            style = MaterialTheme.typography.bodySmall,
                            textAlign = TextAlign.End,
                        )
                    }
                }
            }
        }
    }
}

@Composable
private fun ProportionalSilhouetteRibbon(
    segments: List<TimingSegment>,
    colors: List<Color>,
    trackColor: Color,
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
        val nonZero = segments.mapIndexedNotNull { idx, seg ->
            if (seg.durationUs > 0L) idx to seg.durationUs else null
        }
        if (nonZero.isEmpty()) return@Canvas
        val sumUs = nonZero.sumOf { it.second }.coerceAtLeast(1L)
        val gapPx = 2.dp.toPx()
        val totalGap = gapPx * (nonZero.size - 1).coerceAtLeast(0)
        val availW = (size.width - totalGap).coerceAtLeast(0f)
        val minSlicePx = 3.dp.toPx()
        var cursorX = 0f
        nonZero.forEachIndexed { pos, (segIdx, durUs) ->
            val rawW = (durUs.toFloat() / sumUs.toFloat()) * availW
            val sliceW = if (pos == nonZero.lastIndex) {
                (size.width - cursorX).coerceAtLeast(0f)
            } else {
                rawW.coerceAtLeast(minSlicePx).coerceAtMost((size.width - cursorX).coerceAtLeast(0f))
            }
            if (sliceW > 0.5f) {
                drawRoundRect(
                    color = colors[segIdx],
                    topLeft = Offset(cursorX, 0f),
                    size = Size(sliceW, size.height),
                    cornerRadius = radius,
                )
            }
            cursorX += sliceW + gapPx
        }
    }
}

@Composable
private fun TimelineBarCanvas(
    startUs: Long,
    endUs: Long,
    totalUs: Long,
    trackColor: Color,
    gridColor: Color,
    barColor: Color,
    isBottleneck: Boolean,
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
        // Subtle 0% / 50% / 100% vertical scale reference hairlines
        val hairlineW = maxOf(1f, 0.5.dp.toPx())
        val midX = size.width * 0.5f
        drawLine(
            color = gridColor,
            start = Offset(hairlineW * 0.5f, 0f),
            end = Offset(hairlineW * 0.5f, size.height),
            strokeWidth = hairlineW,
        )
        drawLine(
            color = gridColor,
            start = Offset(midX, 0f),
            end = Offset(midX, size.height),
            strokeWidth = hairlineW,
        )
        drawLine(
            color = gridColor,
            start = Offset(size.width - hairlineW * 0.5f, 0f),
            end = Offset(size.width - hairlineW * 0.5f, size.height),
            strokeWidth = hairlineW,
        )

        val startFrac = (startUs.toFloat() / totalUs.toFloat()).coerceIn(0f, 1f)
        val endFrac = (endUs.toFloat() / totalUs.toFloat()).coerceIn(startFrac, 1f)
        val rawWidth = (endFrac - startFrac) * size.width
        val minTickPx = 2.dp.toPx()
        val barX = (size.width * startFrac).coerceIn(0f, (size.width - minTickPx).coerceAtLeast(0f))
        val effectiveColor = if (isBottleneck) barColor else barColor.copy(alpha = 0.78f)
        if (rawWidth < minTickPx) {
            drawRoundRect(
                color = effectiveColor,
                topLeft = Offset(barX, 0f),
                size = Size(minTickPx, size.height),
                cornerRadius = CornerRadius(minTickPx / 2f, minTickPx / 2f),
            )
        } else {
            val barW = rawWidth.coerceAtMost(size.width - barX)
            drawRoundRect(
                color = effectiveColor,
                topLeft = Offset(barX, 0f),
                size = Size(barW, size.height),
                cornerRadius = radius,
            )
        }
    }
}
