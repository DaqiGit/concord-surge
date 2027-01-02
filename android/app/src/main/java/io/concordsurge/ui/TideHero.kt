package io.concordsurge.ui

import androidx.compose.animation.animateColorAsState
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.core.tween
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.gestures.detectHorizontalDragGestures
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.PowerSettingsNew
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.Immutable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.alpha
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.drawBehind
import androidx.compose.ui.draw.drawWithCache
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.StrokeJoin
import androidx.compose.ui.graphics.drawscope.DrawScope
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.LocalHapticFeedback
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import io.concordsurge.shared.model.CoreStatus
import io.concordsurge.shared.model.TrafficSnapshot
import io.concordsurge.shared.model.VpnRunState
import io.concordsurge.ui.theme.ConcordShapes
import io.concordsurge.ui.theme.LocalReducedMotion
import io.concordsurge.ui.theme.SurgeAlpha
import io.concordsurge.ui.theme.SurgeHaptics.tick
import io.concordsurge.ui.theme.SurgeInteraction
import io.concordsurge.ui.theme.SurgeMotion
import io.concordsurge.ui.theme.SurgeStroke
import io.concordsurge.ui.theme.extraColors
import io.concordsurge.ui.theme.surgeFloat
import io.concordsurge.ui.theme.surgeSpecularRim
import io.concordsurge.ui.theme.telemetryColors
import kotlinx.coroutines.flow.StateFlow
import kotlin.math.PI
import kotlin.math.min
import kotlin.math.roundToInt
import kotlin.math.sin
import kotlin.math.sqrt

@Immutable
private data class ScrubbedSample(
    val index: Int,
    val secondsAgo: Int,
    val sample: TrafficSample,
)

/**
 * Tide 2.0 "Live Signal Canvas" at the top of Home (DESIGN.md §2):
 * - Scopes [trafficFlow] and [historyFlow] inside inner sub-composables so 1-second traffic ticks
 *   never recompose the hero header, power toggle, or tide-rise background.
 * - Renders a deep atmospheric radial aura when running, dual-channel glowing download/upload
 *   waveforms with 320 ms liquid Y-axis damping, and interactive 60-second horizontal scrubbing.
 */
@Composable
fun TideHero(
    status: CoreStatus,
    connected: Boolean,
    trafficFlow: StateFlow<TrafficSnapshot>,
    historyFlow: StateFlow<List<TrafficSample>>,
    onToggleVpn: () -> Unit,
    onOpenRequests: () -> Unit,
    modifier: Modifier = Modifier,
    egressLabel: String? = null,
    egressDelayMs: Int? = null,
) {
    val live = status.state == VpnRunState.RUNNING
    val busy = status.state == VpnRunState.STARTING || status.state == VpnRunState.STOPPING
    val isError = status.state == VpnRunState.ERROR

    val extras = MaterialTheme.extraColors
    val telemetry = MaterialTheme.telemetryColors
    val reducedMotion = LocalReducedMotion.current

    val level = animateFloatAsState(
        targetValue = when {
            live -> 1f
            status.state == VpnRunState.STARTING -> 0.16f
            else -> 0f
        },
        animationSpec = if (reducedMotion) {
            tween(SurgeMotion.MicroMs, easing = SurgeMotion.SnappyOutCurve)
        } else {
            tween(SurgeMotion.TideMs, easing = SurgeMotion.TideCurve)
        },
        label = "tideLevel",
    )
    // Text washes cleanly into onSea as the tide passes across it.
    val wash = tween<Color>(
        durationMillis = if (reducedMotion) SurgeMotion.MicroMs else 320,
        delayMillis = if (reducedMotion) 0 else if (live) 260 else 80,
    )
    val ink by animateColorAsState(if (live) extras.onSea else MaterialTheme.colorScheme.onSurface, wash, label = "heroInk")
    val dim by animateColorAsState(
        if (live) extras.onSeaVariant else MaterialTheme.colorScheme.onSurfaceVariant,
        wash,
        label = "heroDim",
    )
    val sea = extras.sea
    val seaAura = extras.seaAura
    val surface = remember { Path() }
    val rimTop = if (isError) telemetry.critical.copy(alpha = 0.55f) else extras.specularTop
    val rimBottom = if (isError) telemetry.critical.copy(alpha = 0.16f) else extras.specularBottom

    val statusDotColor = when {
        isError -> telemetry.critical
        live -> telemetry.healthy
        busy -> telemetry.caution
        else -> MaterialTheme.colorScheme.outline
    }
    val startedAtText = remember(status.startedAtMs) {
        if (status.startedAtMs > 0L) Formatters.formatClock(status.startedAtMs).substringBeforeLast(':') else ""
    }

    Column(
        modifier = modifier
            .fillMaxWidth()
            .surgeFloat(ConcordShapes.sheet)
            .clip(ConcordShapes.sheet)
            .drawWithCache {
                val restingBg = Brush.verticalGradient(
                    colors = listOf(extras.cardSheenTop, extras.cardSheenBottom),
                    startY = 0f,
                    endY = size.height,
                )
                val auraCenter = Offset(size.width * 0.82f, size.height * 0.22f)
                val auraRadius = size.maxDimension * 0.85f
                val auraBrush = Brush.radialGradient(
                    colors = listOf(seaAura.copy(alpha = 0.58f), Color.Transparent),
                    center = auraCenter,
                    radius = auraRadius.coerceAtLeast(1f),
                )
                onDrawBehind {
                    drawRect(brush = restingBg)
                    drawTide(level.value, sea, auraBrush, surface)
                }
            }
            .surgeSpecularRim(
                shape = ConcordShapes.sheet,
                specularTop = rimTop,
                specularBottom = rimBottom,
            ),
    ) {
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .padding(start = 20.dp, end = 16.dp, top = 16.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            Column(modifier = Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(3.dp)) {
                Row(
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(8.dp),
                ) {
                    Box(
                        modifier = Modifier
                            .size(8.dp)
                            .background(statusDotColor, CircleShape),
                    )
                    Text(
                        text = when {
                            !connected -> "连接中"
                            live -> "运行中"
                            status.state == VpnRunState.STARTING -> "启动中"
                            status.state == VpnRunState.STOPPING -> "停止中"
                            isError -> "异常"
                            else -> "未启动"
                        },
                        style = MaterialTheme.typography.titleLarge,
                        color = if (isError) telemetry.critical else ink,
                    )
                }
                Text(
                    text = when {
                        live && startedAtText.isNotEmpty() -> "核心接管中 · $startedAtText 启动"
                        live -> "核心接管中"
                        isError -> "核心启动异常，请检查配置"
                        else -> "轻触右侧按钮开始接管流量"
                    },
                    style = MaterialTheme.typography.bodySmall,
                    color = dim,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                )
                if (!egressLabel.isNullOrBlank() && live) {
                    EgressPill(
                        label = egressLabel,
                        delayMs = egressDelayMs,
                        ink = ink,
                        dim = dim,
                        modifier = Modifier.padding(top = 4.dp),
                    )
                }
            }
            Spacer(Modifier.width(12.dp))
            PowerButton(live = live, busy = busy, enabled = connected && !busy, onClick = onToggleVpn)
        }

        // Traffic & waveform live inside their own recomposition boundary (header never recomposes on 1s ticks).
        TideSignalArea(
            live = live,
            ink = ink,
            dim = dim,
            trafficFlow = trafficFlow,
            historyFlow = historyFlow,
            onOpenRequests = onOpenRequests,
        )
    }
}

@Composable
private fun EgressPill(
    label: String,
    delayMs: Int?,
    ink: Color,
    dim: Color,
    modifier: Modifier = Modifier,
) {
    val telemetry = MaterialTheme.telemetryColors
    val delayColor = when {
        delayMs == null -> dim
        delayMs <= 0 -> telemetry.critical
        delayMs < 150 -> telemetry.healthy
        delayMs <= 400 -> telemetry.caution
        else -> telemetry.critical
    }
    Row(
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(6.dp),
        modifier = modifier
            .clip(CircleShape)
            .background(ink.copy(alpha = SurgeAlpha.Tint))
            .padding(horizontal = 10.dp, vertical = 4.dp),
    ) {
        Text(
            text = label,
            style = MaterialTheme.typography.labelSmall,
            fontWeight = FontWeight.SemiBold,
            color = ink,
            maxLines = 1,
            overflow = TextOverflow.Ellipsis,
            modifier = Modifier.weight(1f, fill = false),
        )
        if (delayMs != null) {
            Box(
                modifier = Modifier
                    .size(5.dp)
                    .background(delayColor, CircleShape),
            )
            Text(
                text = if (delayMs <= 0) "超时" else "$delayMs ms",
                style = MaterialTheme.typography.labelSmall,
                color = ink.copy(alpha = 0.88f),
                maxLines = 1,
            )
        }
    }
}

@Composable
private fun TideSignalArea(
    live: Boolean,
    ink: Color,
    dim: Color,
    trafficFlow: StateFlow<TrafficSnapshot>,
    historyFlow: StateFlow<List<TrafficSample>>,
    onOpenRequests: () -> Unit,
) {
    var scrubbed by remember(live) { mutableStateOf<ScrubbedSample?>(null) }
    val tapInteraction = remember { MutableInteractionSource() }

    Column(
        modifier = Modifier
            .pressScale(tapInteraction, pressedScale = SurgeInteraction.ScaleWideCard)
            .clickable(
                interactionSource = tapInteraction,
                indication = null,
                onClickLabel = "查看请求",
                onClick = onOpenRequests,
            ),
    ) {
        HeroRatesRow(
            trafficFlow = trafficFlow,
            scrubbed = scrubbed,
            ink = ink,
            dim = dim,
        )

        TideChartSection(
            historyFlow = historyFlow,
            live = live,
            scrubbed = scrubbed,
            onScrubChange = { scrubbed = it },
            ink = ink,
            dim = dim,
        )
    }
}

@Composable
private fun HeroRatesRow(
    trafficFlow: StateFlow<TrafficSnapshot>,
    scrubbed: ScrubbedSample?,
    ink: Color,
    dim: Color,
) {
    val traffic by trafficFlow.collectAsStateWithLifecycle()
    val downBps = scrubbed?.sample?.downBps ?: traffic.downBps
    val upBps = scrubbed?.sample?.upBps ?: traffic.upBps
    val downLabel = if (scrubbed != null) "下载 (-${scrubbed.secondsAgo}s)" else "下载"
    val upLabel = if (scrubbed != null) "上传 (-${scrubbed.secondsAgo}s)" else "上传"

    Row(
        modifier = Modifier
            .fillMaxWidth()
            .padding(start = 20.dp, end = 20.dp, top = 18.dp),
        horizontalArrangement = Arrangement.spacedBy(16.dp),
    ) {
        HeroRate(downLabel, downBps, MaterialTheme.typography.displayMedium, ink, dim, Modifier.weight(1f).alignByBaseline())
        HeroRate(upLabel, upBps, MaterialTheme.typography.headlineMedium, ink, dim, Modifier.alignByBaseline())
    }
}

@Composable
private fun TideChartSection(
    historyFlow: StateFlow<List<TrafficSample>>,
    live: Boolean,
    scrubbed: ScrubbedSample?,
    onScrubChange: (ScrubbedSample?) -> Unit,
    ink: Color,
    dim: Color,
) {
    val history by historyFlow.collectAsStateWithLifecycle()
    TideChart(
        samples = history,
        live = live,
        scrubIndex = scrubbed?.index,
        onScrubChange = onScrubChange,
        modifier = Modifier
            .fillMaxWidth()
            .padding(top = 10.dp)
            .height(126.dp),
    )

    Row(
        modifier = Modifier
            .fillMaxWidth()
            .padding(start = 20.dp, end = 20.dp, top = 6.dp, bottom = 16.dp),
        horizontalArrangement = Arrangement.SpaceBetween,
        verticalAlignment = Alignment.CenterVertically,
    ) {
        if (scrubbed != null) {
            Text(
                text = "${scrubbed.secondsAgo} 秒前 · ↓ ${Formatters.formatRate(scrubbed.sample.downBps)} · ↑ ${Formatters.formatRate(scrubbed.sample.upBps)}",
                style = MaterialTheme.typography.labelSmall,
                fontWeight = FontWeight.SemiBold,
                color = ink,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
            )
        } else {
            val peak = remember(history) { history.maxOfOrNull { it.downBps } ?: 0L }
            Text(
                text = if (live) "最近 60 秒 · 左右滑动查看" else "最近 60 秒",
                style = MaterialTheme.typography.labelSmall,
                color = dim,
            )
            if (peak > 0L) {
                Text(
                    text = "峰值 ${Formatters.formatRate(peak)}",
                    style = MaterialTheme.typography.labelSmall,
                    color = dim,
                )
            }
        }
    }
}

/** Sculpted backlit power toggle: solid ink at rest; luminous frosted disc with halo when live. */
@Composable
private fun PowerButton(live: Boolean, busy: Boolean, enabled: Boolean, onClick: () -> Unit) {
    val interaction = remember { MutableInteractionSource() }
    val haptics = LocalHapticFeedback.current
    val extras = MaterialTheme.extraColors
    val onSea = extras.onSea
    val seaCrest = extras.seaCrest
    val fill by animateColorAsState(
        targetValue = if (live) onSea.copy(alpha = 0.14f) else MaterialTheme.colorScheme.primary,
        animationSpec = tween(300, easing = SurgeMotion.SnappyOutCurve),
        label = "powerFill",
    )
    val haloAlpha = animateFloatAsState(
        targetValue = if (live) 0.42f else 0f,
        animationSpec = tween(340, easing = SurgeMotion.SnappyOutCurve),
        label = "powerHalo",
    )
    val glyph = if (live) onSea else MaterialTheme.colorScheme.onPrimary

    Box(
        contentAlignment = Alignment.Center,
        modifier = Modifier
            .pressScale(interaction, pressedScale = SurgeInteraction.ScaleIcon)
            .size(56.dp)
            .alpha(if (enabled || busy) 1f else SurgeAlpha.Disabled)
            .drawBehind {
                val a = haloAlpha.value
                if (a > 0.01f) {
                    drawCircle(
                        color = seaCrest.copy(alpha = a * 0.32f),
                        radius = size.minDimension * 0.54f,
                    )
                    drawCircle(
                        color = seaCrest.copy(alpha = a),
                        radius = size.minDimension * 0.49f,
                        style = Stroke(width = 1.5.dp.toPx()),
                    )
                }
            }
            .clip(CircleShape)
            .background(fill)
            .clickable(
                interactionSource = interaction,
                indication = null,
                enabled = enabled,
                role = Role.Button,
                onClick = {
                    haptics.tick()
                    onClick()
                },
            )
            .semantics { contentDescription = if (live) "停止 VPN" else "启动 VPN" },
    ) {
        if (busy) {
            CircularProgressIndicator(Modifier.size(24.dp), color = glyph, strokeWidth = SurgeStroke.focus)
        } else {
            Icon(Icons.Rounded.PowerSettingsNew, contentDescription = null, tint = glyph, modifier = Modifier.size(26.dp))
        }
    }
}

@Composable
private fun HeroRate(label: String, bps: Long, style: TextStyle, ink: Color, dim: Color, modifier: Modifier = Modifier) {
    val (value, unit) = Formatters.formatHeroRateParts(bps)
    // Already large: a big system font may enlarge these a little, but not push them out of the card.
    val fontScale = LocalDensity.current.fontScale
    val cap = if (fontScale > MAX_HERO_FONT_SCALE) MAX_HERO_FONT_SCALE / fontScale else 1f
    Column(modifier) {
        Text(label, style = MaterialTheme.typography.labelMedium, color = dim, maxLines = 1)
        Row {
            Text(
                text = value,
                style = style.copy(fontSize = style.fontSize * cap, lineHeight = style.lineHeight * cap),
                color = ink,
                maxLines = 1,
                softWrap = false,
                modifier = Modifier.alignByBaseline(),
            )
            Spacer(Modifier.size(5.dp))
            Text(
                text = unit,
                style = MaterialTheme.typography.labelLarge,
                color = dim,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
                modifier = Modifier.alignByBaseline(),
            )
        }
    }
}

private const val MAX_HERO_FONT_SCALE = 1.15f

/** Fills the card with [sea] + atmospheric [auraBrush] up to [level] (0..1); swells only while rising. */
private fun DrawScope.drawTide(level: Float, sea: Color, auraBrush: Brush, path: Path) {
    if (level <= 0.001f) return
    if (level >= 0.999f) {
        drawRect(sea)
        drawRect(auraBrush)
        return
    }
    val swell = 12.dp.toPx() * sin(level * PI).toFloat()
    val top = size.height * (1f - level)
    val steps = 48
    path.reset()
    path.moveTo(0f, size.height)
    for (i in 0..steps) {
        val t = i / steps.toFloat()
        path.lineTo(size.width * t, top + swell * sin((t * 1.6 + level * 1.4) * 2.0 * PI).toFloat())
    }
    path.lineTo(size.width, size.height)
    path.close()
    drawPath(path, sea)
    drawPath(path, auraBrush, alpha = level.coerceIn(0f, 1f))
}

/**
 * Dual-channel glowing signal waveform:
 * - Download above datum: vertical luminous gradient + 2-pass glowing crest stroke + live leading dot.
 * - Upload below datum: mirrored reflection in harmonized iris/sea tint.
 * - 320 ms damped Y-axis scale normalization so spikes swell smoothly like fluid instead of snapping.
 * - Single `traceWater` pass per channel (derives fill area from crest stroke path).
 * - Interactive horizontal drag scrubbing with crosshair, snapped points, and haptic feedback.
 */
@Composable
private fun TideChart(
    samples: List<TrafficSample>,
    live: Boolean,
    scrubIndex: Int?,
    onScrubChange: (ScrubbedSample?) -> Unit,
    modifier: Modifier = Modifier,
) {
    val extras = MaterialTheme.extraColors
    val telemetry = MaterialTheme.telemetryColors
    val reducedMotion = LocalReducedMotion.current
    val haptics = LocalHapticFeedback.current

    val water = extras.seaWater
    val crest = extras.seaCrest
    val uploadTint = telemetry.encrypted
    val still = if (live) extras.onSeaVariant else MaterialTheme.colorScheme.onSurfaceVariant
    val crosshairColor = extras.onSea

    val floorRoot = remember { sqrt(8_192f) }
    val rawRootDown = remember(samples) { sqrt((samples.maxOfOrNull { it.downBps } ?: 0L).coerceAtLeast(0L).toFloat()) }
    val rawRootUp = remember(samples) { sqrt((samples.maxOfOrNull { it.upBps } ?: 0L).coerceAtLeast(0L).toFloat()) }
    val targetRootDown = maxOf(rawRootDown, floorRoot)
    val targetRootUp = maxOf(rawRootUp, floorRoot)

    // Smooth 320 ms liquid damping on vertical scale normalization (read strictly in draw phase).
    val dampedRootDown = animateFloatAsState(
        targetValue = targetRootDown,
        animationSpec = if (reducedMotion) tween(0) else tween(320, easing = SurgeMotion.SnappyOutCurve),
        label = "tideScaleDown",
    )
    val dampedRootUp = animateFloatAsState(
        targetValue = targetRootUp,
        animationSpec = if (reducedMotion) tween(0) else tween(320, easing = SurgeMotion.SnappyOutCurve),
        label = "tideScaleUp",
    )

    val downLine = remember { Path() }
    val downArea = remember { Path() }
    val upLine = remember { Path() }
    val upArea = remember { Path() }

    val latestSamples by rememberUpdatedState(samples)
    val latestOnScrubChange by rememberUpdatedState(onScrubChange)

    val scrubModifier = if (live) {
        Modifier.pointerInput(live) {
            var lastTickBucket = -1
            fun updateAt(x: Float) {
                val cur = latestSamples
                if (cur.size <= 1) return
                val dx = size.width.toFloat() / (cur.size - 1)
                if (dx <= 0f) return
                val idx = (x / dx).roundToInt().coerceIn(0, cur.lastIndex)
                val bucket = idx / 5
                if (bucket != lastTickBucket) {
                    lastTickBucket = bucket
                    haptics.tick()
                }
                latestOnScrubChange(
                    ScrubbedSample(
                        index = idx,
                        secondsAgo = (cur.lastIndex - idx).coerceAtLeast(0),
                        sample = cur[idx],
                    ),
                )
            }
            detectHorizontalDragGestures(
                onDragStart = { offset ->
                    lastTickBucket = -1
                    updateAt(offset.x)
                },
                onHorizontalDrag = { change, _ ->
                    change.consume()
                    updateAt(change.position.x)
                },
                onDragEnd = { latestOnScrubChange(null) },
                onDragCancel = { latestOnScrubChange(null) },
            )
        }
    } else {
        Modifier
    }

    Canvas(modifier = modifier.then(scrubModifier)) {
        val datum = size.height * 0.68f
        val pad = 4.dp.toPx()
        val hairlinePx = maxOf(1f, 0.5.dp.toPx())
        val flowing = live && samples.size > 1 && (rawRootDown > 0f || rawRootUp > 0f)

        // Subtle reference grid: 50% horizontal hairline + 30s midpoint vertical tick.
        if (live) {
            val gridColor = still.copy(alpha = 0.16f)
            drawLine(
                color = gridColor,
                start = Offset(0f, datum * 0.5f),
                end = Offset(size.width, datum * 0.5f),
                strokeWidth = hairlinePx,
            )
            val midX = size.width * 0.5f
            drawLine(
                color = gridColor,
                start = Offset(midX, datum - 5.dp.toPx()),
                end = Offset(midX, datum + 5.dp.toPx()),
                strokeWidth = hairlinePx,
            )
        }

        if (flowing) {
            val unit = min(
                (datum - pad) / dampedRootDown.value.coerceAtLeast(floorRoot),
                (size.height - datum - pad) / dampedRootUp.value.coerceAtLeast(floorRoot),
            )
            val dx = size.width / (samples.size - 1)
            val lastX = size.width

            // Upload mirrored reflection (single pass -> derive area from line path).
            traceWaterLine(upLine, samples.size, dx, datum) { -sqrt(samples[it].upBps.coerceAtLeast(0L).toFloat()) * unit }
            upArea.reset()
            upArea.addPath(upLine)
            upArea.lineTo(lastX, datum)
            upArea.lineTo(0f, datum)
            upArea.close()

            drawPath(
                path = upArea,
                brush = Brush.verticalGradient(
                    colors = listOf(uploadTint.copy(alpha = 0.28f), uploadTint.copy(alpha = 0.03f)),
                    startY = datum,
                    endY = size.height,
                ),
            )
            drawPath(
                path = upLine,
                color = still.copy(alpha = 0.65f),
                style = Stroke(width = 1.25.dp.toPx(), cap = StrokeCap.Round, join = StrokeJoin.Round),
            )

            // Download luminous waveform (single pass -> derive area from crest line).
            traceWaterLine(downLine, samples.size, dx, datum) { sqrt(samples[it].downBps.coerceAtLeast(0L).toFloat()) * unit }
            downArea.reset()
            downArea.addPath(downLine)
            downArea.lineTo(lastX, datum)
            downArea.lineTo(0f, datum)
            downArea.close()

            drawPath(
                path = downArea,
                brush = Brush.verticalGradient(
                    colors = listOf(water.copy(alpha = 0.36f), water.copy(alpha = 0.03f)),
                    startY = pad,
                    endY = datum,
                ),
            )
            // Soft outer halo glow + crisp core crest stroke.
            drawPath(
                path = downLine,
                color = crest.copy(alpha = 0.24f),
                style = Stroke(width = 5.5.dp.toPx(), cap = StrokeCap.Round, join = StrokeJoin.Round),
            )
            drawPath(
                path = downLine,
                color = crest,
                style = Stroke(width = SurgeStroke.focus.toPx(), cap = StrokeCap.Round, join = StrokeJoin.Round),
            )

            // Datum hairline separating download & upload.
            drawLine(
                color = still.copy(alpha = 0.28f),
                start = Offset(0f, datum),
                end = Offset(size.width, datum),
                strokeWidth = hairlinePx,
            )

            // Live leading beacon dot at the rightmost sample (or scrub crosshair when scrubbing).
            val activeIdx = scrubIndex?.coerceIn(0, samples.lastIndex) ?: samples.lastIndex
            val activeX = activeIdx * dx
            val activeDownY = datum - sqrt(samples[activeIdx].downBps.coerceAtLeast(0L).toFloat()) * unit
            val activeUpY = datum + sqrt(samples[activeIdx].upBps.coerceAtLeast(0L).toFloat()) * unit

            if (scrubIndex != null) {
                drawLine(
                    color = crosshairColor.copy(alpha = 0.45f),
                    start = Offset(activeX, pad),
                    end = Offset(activeX, size.height - pad),
                    strokeWidth = 1.dp.toPx(),
                )
                drawCircle(
                    color = still.copy(alpha = 0.85f),
                    radius = 3.dp.toPx(),
                    center = Offset(activeX, activeUpY),
                )
            }
            // Beacon halo + crisp core dot on download curve.
            drawCircle(
                color = crest.copy(alpha = 0.28f),
                radius = if (scrubIndex != null) 7.dp.toPx() else 5.5.dp.toPx(),
                center = Offset(activeX, activeDownY),
            )
            drawCircle(
                color = crest,
                radius = if (scrubIndex != null) 3.5.dp.toPx() else 2.8.dp.toPx(),
                center = Offset(activeX, activeDownY),
            )
        } else {
            drawLine(
                color = still.copy(alpha = SurgeAlpha.Disabled),
                start = Offset(0f, datum),
                end = Offset(size.width, datum),
                strokeWidth = SurgeStroke.data.toPx(),
            )
        }
    }
}

/**
 * Lays a smooth open cubic-bezier curve through [count] heights above [datum]. Control points
 * stay level with their samples so the curve never overshoots a peak or dips below zero.
 */
private inline fun traceWaterLine(
    path: Path,
    count: Int,
    dx: Float,
    datum: Float,
    heightAt: (Int) -> Float,
) {
    path.reset()
    var y = datum - heightAt(0)
    path.moveTo(0f, y)
    for (i in 1 until count) {
        val x = i * dx
        val next = datum - heightAt(i)
        path.cubicTo(x - dx / 2f, y, x - dx / 2f, next, x, next)
        y = next
    }
}

/** Two waves in step: the mark of the app, the same as on its icon and in the status bar. */
@Composable
fun WaveMark(color: Color, modifier: Modifier = Modifier) {
    val path = remember { Path() }
    Canvas(modifier) {
        val u = size.width / 24f
        val stroke = Stroke(2.6f * u, cap = StrokeCap.Round)
        for (row in 0..1) {
            val y = (8.5f + row * 7f) * u
            path.reset()
            path.moveTo(3f * u, y)
            path.relativeCubicTo(3f * u, -3.5f * u, 6f * u, -3.5f * u, 9f * u, 0f)
            path.relativeCubicTo(3f * u, 3.5f * u, 6f * u, 3.5f * u, 9f * u, 0f)
            drawPath(path, color, style = stroke)
        }
    }
}
