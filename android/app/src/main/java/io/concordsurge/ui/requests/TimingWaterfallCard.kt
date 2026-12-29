package io.concordsurge.ui.requests

import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.core.tween
import androidx.compose.animation.expandVertically
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.shrinkVertically
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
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
import androidx.compose.material.icons.outlined.ExpandMore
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
import androidx.compose.ui.draw.rotate
import androidx.compose.ui.geometry.CornerRadius
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import io.concordsurge.shared.model.ConnectionTiming
import io.concordsurge.shared.model.TimingPhaseKey
import io.concordsurge.shared.model.TimingWaterfall
import io.concordsurge.ui.SurgeIndentedDivider
import io.concordsurge.ui.SurgeInsetShape
import io.concordsurge.ui.theme.extraColors

@Composable
private fun phaseColor(phase: TimingPhaseKey): Color = when (phase) {
    TimingPhaseKey.DNS -> MaterialTheme.colorScheme.primary
    TimingPhaseKey.ROUTE -> MaterialTheme.colorScheme.outline
    TimingPhaseKey.TCP -> MaterialTheme.colorScheme.secondary
    TimingPhaseKey.TLS_HANDSHAKE -> MaterialTheme.colorScheme.tertiary
    TimingPhaseKey.MITM_DECRYPT -> MaterialTheme.extraColors.violet
}

@Composable
fun TimingWaterfallSection(
    timing: ConnectionTiming?,
    modifier: Modifier = Modifier,
) {
    val waterfall = remember(timing) { TimingWaterfall.build(timing) }
    var expanded by remember { mutableStateOf(false) }

    if (waterfall == null || (waterfall.segments.isEmpty() && waterfall.milestones.isEmpty())) {
        Text(
            text = "没有建连耗时数据",
            style = MaterialTheme.typography.bodySmall,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
        )
        return
    }

    val trackBg = MaterialTheme.colorScheme.surfaceContainerHigh
    val totalUs = waterfall.totalSetupUs.coerceAtLeast(1L)

    Column(modifier = modifier.fillMaxWidth()) {
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .clip(SurgeInsetShape)
                .clickable { expanded = !expanded }
                .padding(vertical = 8.dp),
            horizontalArrangement = Arrangement.SpaceBetween,
            verticalAlignment = Alignment.CenterVertically,
        ) {
            Text(
                text = "合计 ${TimingWaterfall.formatDurationUs(waterfall.totalSetupUs)}",
                style = MaterialTheme.typography.titleSmall,
                fontWeight = FontWeight.SemiBold,
            )
            Row(verticalAlignment = Alignment.CenterVertically) {
                val rotation by animateFloatAsState(if (expanded) 180f else 0f, tween(200), label = "wfChevron")
                Text(
                    text = if (expanded) "收起明细" else "查看明细",
                    style = MaterialTheme.typography.labelSmall,
                    color = MaterialTheme.colorScheme.primary,
                )
                Icon(
                    imageVector = Icons.Outlined.ExpandMore,
                    contentDescription = null,
                    tint = MaterialTheme.colorScheme.primary,
                    modifier = Modifier.size(18.dp).rotate(rotation),
                )
            }
        }

        Spacer(Modifier.height(10.dp))

        // Compact 5-segment waterfall bars
        Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
            waterfall.segments.forEach { seg ->
                val color = phaseColor(seg.phase)
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    Row(
                        modifier = Modifier.width(86.dp),
                        verticalAlignment = Alignment.CenterVertically,
                    ) {
                        Surface(
                            shape = CircleShape,
                            color = color,
                            modifier = Modifier.size(7.dp),
                        ) {}
                        Spacer(Modifier.width(6.dp))
                        Text(
                            text = seg.phase.label,
                            style = MaterialTheme.typography.labelSmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                        )
                    }
                    Canvas(
                        modifier = Modifier
                            .weight(1f)
                            .height(10.dp),
                    ) {
                        val radius = CornerRadius(5.dp.toPx(), 5.dp.toPx())
                        drawRoundRect(
                            color = trackBg,
                            topLeft = Offset.Zero,
                            size = size,
                            cornerRadius = radius,
                        )
                        val startFrac = (seg.startUs.toFloat() / totalUs.toFloat()).coerceIn(0f, 1f)
                        val endFrac = (seg.endUs.toFloat() / totalUs.toFloat()).coerceIn(startFrac, 1f)
                        val barX = size.width * startFrac
                        val barW = ((endFrac - startFrac) * size.width).coerceAtLeast(3.dp.toPx())
                            .coerceAtMost(size.width - barX)
                        drawRoundRect(
                            color = color,
                            topLeft = Offset(barX, 0f),
                            size = Size(barW, size.height),
                            cornerRadius = radius,
                        )
                    }
                    Spacer(Modifier.width(8.dp))
                    Text(
                        text = TimingWaterfall.formatDurationUs(seg.durationUs),
                        style = MaterialTheme.typography.labelSmall,
                        fontFamily = FontFamily.Monospace,
                        modifier = Modifier.width(66.dp),
                    )
                }
            }
        }

        AnimatedVisibility(
            visible = expanded && waterfall.milestones.isNotEmpty(),
            enter = expandVertically(tween(200)) + fadeIn(tween(160)),
            exit = shrinkVertically(tween(160)) + fadeOut(tween(120)),
        ) {
            Column {
                Spacer(Modifier.height(10.dp))
                SurgeIndentedDivider(start = 0.dp, end = 0.dp)
                Spacer(Modifier.height(8.dp))
                Text(
                    text = "各阶段相对连接建立的时间",
                    style = MaterialTheme.typography.labelSmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
                Spacer(Modifier.height(6.dp))
                Column(verticalArrangement = Arrangement.spacedBy(4.dp)) {
                    waterfall.milestones.forEach { m ->
                        Row(
                            modifier = Modifier.fillMaxWidth(),
                            horizontalArrangement = Arrangement.SpaceBetween,
                        ) {
                            Text(
                                text = "${m.label} (${m.key})",
                                style = MaterialTheme.typography.bodySmall,
                                color = MaterialTheme.colorScheme.onSurfaceVariant,
                            )
                            Text(
                                text = "+${TimingWaterfall.formatDurationUs(m.offsetUs)}",
                                style = MaterialTheme.typography.bodySmall,
                                fontFamily = FontFamily.Monospace,
                            )
                        }
                    }
                }
            }
        }
    }
}
