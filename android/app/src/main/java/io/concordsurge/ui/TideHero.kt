package io.concordsurge.ui

import androidx.compose.animation.animateColorAsState
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.core.tween
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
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
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.PowerSettingsNew
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.alpha
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.drawBehind
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.StrokeJoin
import androidx.compose.ui.graphics.drawscope.DrawScope
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.graphics.drawscope.scale
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import io.concordsurge.shared.model.CoreStatus
import io.concordsurge.shared.model.TrafficSnapshot
import io.concordsurge.shared.model.VpnRunState
import io.concordsurge.ui.theme.ConcordShapes
import io.concordsurge.ui.theme.SurgeAlpha
import io.concordsurge.ui.theme.SurgeInteraction
import io.concordsurge.ui.theme.SurgeMotion
import io.concordsurge.ui.theme.SurgeStroke
import io.concordsurge.ui.theme.extraColors
import io.concordsurge.ui.theme.surgeFloat
import kotlinx.coroutines.flow.StateFlow
import kotlin.math.PI
import kotlin.math.min
import kotlin.math.sin
import kotlin.math.sqrt

/**
 * The window onto the sea at the top of Home (DESIGN.md §2). It is the one coloured field of the
 * app and answers the first question from arm's length: with the VPN on it is full of water, off it
 * is drained to a plain card. Turning it on lets the tide rise through it.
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
) {
    val traffic by trafficFlow.collectAsStateWithLifecycle()
    val history by historyFlow.collectAsStateWithLifecycle()
    val live = status.state == VpnRunState.RUNNING
    val busy = status.state == VpnRunState.STARTING || status.state == VpnRunState.STOPPING

    val extras = MaterialTheme.extraColors
    val level = animateFloatAsState(
        targetValue = when {
            live -> 1f
            status.state == VpnRunState.STARTING -> 0.16f
            else -> 0f
        },
        animationSpec = tween(SurgeMotion.TideMs, easing = SurgeMotion.TideCurve),
        label = "tideLevel",
    )
    // The words change colour as the water passes them, not before.
    val wash = tween<Color>(durationMillis = 320, delayMillis = if (live) 260 else 80)
    val ink by animateColorAsState(if (live) extras.onSea else MaterialTheme.colorScheme.onSurface, wash, label = "heroInk")
    val dim by animateColorAsState(
        if (live) extras.onSeaVariant else MaterialTheme.colorScheme.onSurfaceVariant,
        wash,
        label = "heroDim",
    )
    val sea = extras.sea
    val surface = remember { Path() }

    Column(
        modifier = modifier
            .fillMaxWidth()
            .surgeFloat(ConcordShapes.sheet)
            .clip(ConcordShapes.sheet)
            .background(MaterialTheme.colorScheme.surfaceContainer)
            .drawBehind { drawTide(level.value, sea, surface) },
    ) {
        Row(
            modifier = Modifier.fillMaxWidth().padding(start = 20.dp, end = 16.dp, top = 16.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            Column(Modifier.weight(1f)) {
                Text(
                    text = when {
                        !connected -> "连接中"
                        live -> "运行中"
                        status.state == VpnRunState.STARTING -> "启动中"
                        status.state == VpnRunState.STOPPING -> "停止中"
                        status.state == VpnRunState.ERROR -> "异常"
                        else -> "未启动"
                    },
                    style = MaterialTheme.typography.titleLarge,
                    color = if (status.state == VpnRunState.ERROR) MaterialTheme.colorScheme.error else ink,
                )
                Text(
                    text = when {
                        live && status.startedAtMs > 0L ->
                            "核心接管中，${Formatters.formatClock(status.startedAtMs).substringBeforeLast(':')} 启动"
                        live -> "核心接管中"
                        else -> "未接管流量"
                    },
                    style = MaterialTheme.typography.bodySmall,
                    color = dim,
                )
            }
            PowerButton(live = live, busy = busy, enabled = connected && !busy, onClick = onToggleVpn)
        }

        Column(
            Modifier.clickable(
                interactionSource = null,
                indication = null,
                onClickLabel = "查看请求",
                onClick = onOpenRequests,
            ),
        ) {
            Row(
                modifier = Modifier.fillMaxWidth().padding(start = 20.dp, end = 20.dp, top = 20.dp),
                horizontalArrangement = Arrangement.spacedBy(16.dp),
            ) {
                HeroRate("下载", traffic.downBps, MaterialTheme.typography.displayMedium, ink, dim, Modifier.weight(1f).alignByBaseline())
                HeroRate("上传", traffic.upBps, MaterialTheme.typography.headlineMedium, ink, dim, Modifier.alignByBaseline())
            }

            TideChart(
                samples = history,
                live = live,
                modifier = Modifier.fillMaxWidth().padding(top = 12.dp).height(124.dp),
            )

            Row(
                modifier = Modifier.fillMaxWidth().padding(start = 20.dp, end = 20.dp, top = 8.dp, bottom = 16.dp),
                horizontalArrangement = Arrangement.SpaceBetween,
            ) {
                val peak = remember(history) { history.maxOfOrNull { it.downBps } ?: 0L }
                Text("最近 60 秒", style = MaterialTheme.typography.labelSmall, color = dim)
                if (peak > 0L) {
                    Text("下载峰值 ${Formatters.formatRate(peak)}", style = MaterialTheme.typography.labelSmall, color = dim)
                }
            }
        }
    }
}

/** Ink while there is something to start; a quiet disc in the water once it runs. */
@Composable
private fun PowerButton(live: Boolean, busy: Boolean, enabled: Boolean, onClick: () -> Unit) {
    val interaction = remember { MutableInteractionSource() }
    val onSea = MaterialTheme.extraColors.onSea
    val fill by animateColorAsState(
        if (live) onSea.copy(alpha = SurgeAlpha.Tint) else MaterialTheme.colorScheme.primary,
        tween(320),
        label = "powerFill",
    )
    val glyph = if (live) onSea else MaterialTheme.colorScheme.onPrimary
    Box(
        contentAlignment = Alignment.Center,
        modifier = Modifier
            .pressScale(interaction, pressedScale = SurgeInteraction.ScaleIcon)
            .size(56.dp)
            .alpha(if (enabled || busy) 1f else SurgeAlpha.Disabled)
            .clip(CircleShape)
            .background(fill)
            .clickable(
                interactionSource = interaction,
                indication = null,
                enabled = enabled,
                role = Role.Button,
                onClick = onClick,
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
        Text(label, style = MaterialTheme.typography.labelMedium, color = dim)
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

/** Fills the card with [sea] up to [level] (0..1); the surface only swells while it is moving. */
private fun DrawScope.drawTide(level: Float, sea: Color, path: Path) {
    if (level <= 0.001f) return
    if (level >= 0.999f) {
        drawRect(sea)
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
}

/**
 * The last minute as water. Download swells above the datum, upload is its reflection below, both on
 * one square-root scale so that their heights can be compared. Tone deepens in steps towards the
 * datum, like the soundings of a chart, instead of a gradient. Still water is a hairline.
 */
@Composable
private fun TideChart(samples: List<TrafficSample>, live: Boolean, modifier: Modifier = Modifier) {
    val extras = MaterialTheme.extraColors
    val water = extras.seaWater
    val crest = extras.seaCrest
    val still = if (live) extras.onSeaVariant else MaterialTheme.colorScheme.onSurfaceVariant
    val area = remember { Path() }
    val line = remember { Path() }

    Canvas(modifier) {
        val datum = size.height * 0.68f
        val pad = SurgeStroke.focus.toPx()
        val rootDown = sqrt(samples.maxOfOrNull { it.downBps }?.toFloat() ?: 0f)
        val rootUp = sqrt(samples.maxOfOrNull { it.upBps }?.toFloat() ?: 0f)
        val flowing = live && samples.size > 1 && (rootDown > 0f || rootUp > 0f)

        if (flowing) {
            // A trickle must not look like a flood, hence the floor of 8 KB/s.
            val floor = sqrt(8_192f)
            val unit = min((datum - pad) / maxOf(rootDown, floor), (size.height - datum) / maxOf(rootUp, floor))
            val dx = size.width / (samples.size - 1)

            traceWater(area, samples.size, dx, datum, closed = true) { -sqrt(samples[it].upBps.toFloat()) * unit }
            drawPath(area, water.copy(alpha = 0.18f))
            scale(1f, 0.5f, Offset(0f, datum)) { drawPath(area, water.copy(alpha = 0.18f)) }

            traceWater(area, samples.size, dx, datum, closed = true) { sqrt(samples[it].downBps.toFloat()) * unit }
            traceWater(line, samples.size, dx, datum, closed = false) { sqrt(samples[it].downBps.toFloat()) * unit }
            drawPath(area, water.copy(alpha = 0.20f))
            scale(1f, 0.64f, Offset(0f, datum)) { drawPath(area, water.copy(alpha = 0.26f)) }
            scale(1f, 0.32f, Offset(0f, datum)) { drawPath(area, water.copy(alpha = 0.36f)) }
            drawPath(line, crest, style = Stroke(SurgeStroke.focus.toPx(), cap = StrokeCap.Round, join = StrokeJoin.Round))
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
 * Lays a smooth curve through [count] heights above [datum]. The control points stay level with the
 * samples they belong to, so the curve never overshoots a peak or dips below zero.
 */
private inline fun traceWater(
    path: Path,
    count: Int,
    dx: Float,
    datum: Float,
    closed: Boolean,
    heightAt: (Int) -> Float,
) {
    path.reset()
    var y = datum - heightAt(0)
    if (closed) {
        path.moveTo(0f, datum)
        path.lineTo(0f, y)
    } else {
        path.moveTo(0f, y)
    }
    for (i in 1 until count) {
        val x = i * dx
        val next = datum - heightAt(i)
        path.cubicTo(x - dx / 2f, y, x - dx / 2f, next, x, next)
        y = next
    }
    if (closed) {
        path.lineTo((count - 1) * dx, datum)
        path.close()
    }
}

/** Two waves in step: the mark of the app, the same as on its icon and in the status bar. */
@Composable
fun WaveMark(color: Color, modifier: Modifier = Modifier) {
    Canvas(modifier) {
        val u = size.width / 24f
        val stroke = Stroke(2.6f * u, cap = StrokeCap.Round)
        for (row in 0..1) {
            val y = (8.5f + row * 7f) * u
            val path = Path().apply {
                moveTo(3f * u, y)
                relativeCubicTo(3f * u, -3.5f * u, 6f * u, -3.5f * u, 9f * u, 0f)
                relativeCubicTo(3f * u, 3.5f * u, 6f * u, 3.5f * u, 9f * u, 0f)
            }
            drawPath(path, color, style = stroke)
        }
    }
}
