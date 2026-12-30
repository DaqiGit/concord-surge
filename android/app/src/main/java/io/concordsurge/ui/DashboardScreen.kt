package io.concordsurge.ui

import androidx.compose.animation.animateColorAsState
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.outlined.ErrorOutline
import androidx.compose.material.icons.rounded.Check
import androidx.compose.material.icons.rounded.Dns
import androidx.compose.material.icons.rounded.Hub
import androidx.compose.material.icons.rounded.KeyboardArrowDown
import androidx.compose.material.icons.rounded.Memory
import androidx.compose.material.icons.rounded.QueryStats
import androidx.compose.material.icons.rounded.SwapHoriz
import androidx.compose.material3.DropdownMenuItem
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
import androidx.compose.ui.geometry.RoundRect
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.text.SpanStyle
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.buildAnnotatedString
import androidx.compose.ui.text.drawText
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.rememberTextMeasurer
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.text.withStyle
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import io.concordsurge.shared.model.PolicyStatsSnapshot
import io.concordsurge.shared.model.ProxyMode
import io.concordsurge.shared.model.TailscaleOverview
import io.concordsurge.shared.model.TailscaleState
import io.concordsurge.shared.model.TrafficSnapshot
import io.concordsurge.shared.model.VpnRunState
import io.concordsurge.ui.stats.StormRuleMatcher
import io.concordsurge.ui.stats.formatCompactCount
import io.concordsurge.ui.theme.ConcordShapes
import io.concordsurge.ui.theme.SurgeAlpha
import io.concordsurge.ui.theme.SurgeInteraction
import io.concordsurge.ui.theme.SurgeStroke
import io.concordsurge.ui.theme.extraColors
import kotlinx.coroutines.flow.StateFlow
import kotlin.math.max
import kotlin.math.min
import kotlin.math.sqrt

/**
 * Surge 6 for iOS Home screen:
 * ambient deep-navy canvas, Surge logo + floating status pill, Activity mirrored bar waveform card,
 * Network card with inline Outbound dropdown & link path, and compact 2-column Memory / DNS cards.
 */
@Composable
fun DashboardScreen(
    state: MainUiState,
    traffic: StateFlow<TrafficSnapshot>,
    trafficHistory: StateFlow<List<TrafficSample>>,
    memory: StateFlow<MemoryUsage>,
    counts: StateFlow<ActivityCounts>,
    policyStats: StateFlow<PolicyStatsSnapshot>,
    onToggleVpn: () -> Unit,
    onOpenProfilesManager: () -> Unit,
    onOpenPolicyStats: () -> Unit,
    onOpenTailscale: () -> Unit,
    onSelectMode: (ProxyMode) -> Unit,
    onReleaseMemory: () -> Unit,
    onClearDnsCache: () -> Unit,
    onShowAllWarnings: () -> Unit,
    onOpenNotificationSettings: () -> Unit,
    onDisableBatteryOptimization: () -> Unit,
    onOpenAppDetails: () -> Unit,
    onDismissBatteryHint: () -> Unit,
    onJumpToTab: (AppTab) -> Unit,
) {
    Box(modifier = Modifier.fillMaxSize().background(MaterialTheme.colorScheme.background)) {
        LazyColumn(
            modifier = Modifier.fillMaxSize(),
            contentPadding = PaddingValues(start = 16.dp, end = 16.dp, top = 8.dp, bottom = ListBottomPadding),
            verticalArrangement = Arrangement.spacedBy(14.dp),
        ) {
            item(key = "header") {
                SurgeHomeHeader(state = state, onToggleVpn = onToggleVpn)
            }

            state.status.lastError?.takeIf { it.isNotBlank() }?.let { error ->
                item(key = "vpn_error") {
                    NoticeCard(
                        icon = Icons.Outlined.ErrorOutline,
                        title = "运行异常",
                        color = MaterialTheme.colorScheme.error,
                    ) {
                        Text(error, style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.error)
                    }
                }
            }

            item(key = "activity") {
                SurgeActivityCard(
                    trafficFlow = traffic,
                    historyFlow = trafficHistory,
                    countsFlow = counts,
                    onOpenRequests = { onJumpToTab(AppTab.REQUESTS) },
                )
            }

            item(key = "network") {
                SurgeNetworkCard(
                    state = state,
                    onSelectMode = onSelectMode,
                    onOpenProfiles = onOpenProfilesManager,
                )
            }

            item(key = "bottom_tiles") {
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.spacedBy(12.dp),
                ) {
                    CompactMemoryCard(
                        flow = memory,
                        budgetMb = state.settings?.settings?.memoryBudget?.megabytes ?: 128,
                        onRelease = onReleaseMemory,
                        modifier = Modifier.weight(1f),
                    )
                    CompactDnsCard(
                        countsFlow = counts,
                        memoryFlow = memory,
                        onOpenDns = { onJumpToTab(AppTab.DNS) },
                        onClearDns = onClearDnsCache,
                        modifier = Modifier.weight(1f),
                    )
                }
            }

            state.tailscaleOverview?.takeIf { it.config.enable }?.let { ts ->
                item(key = "tailscale_summary") {
                    SurgeTailscaleSummaryCard(
                        overview = ts,
                        onClick = onOpenTailscale,
                    )
                }
            }

            item(key = "policy_stats_summary") {
                SurgePolicySummaryCard(
                    policyStatsFlow = policyStats,
                    rulesOverview = state.rulesOverview,
                    perAppConfig = state.settings?.settings?.perApp ?: io.concordsurge.shared.model.PerAppConfig(),
                    onClick = onOpenPolicyStats,
                )
            }

            val warnings = state.allWarnings ?: state.status.warnings
            if (warnings.isNotEmpty()) {
                item(key = "warnings") {
                    WarningCards(shown = warnings, total = state.status.warningTotal, onShowAll = onShowAllWarnings)
                }
            }
            if (!state.notificationsEnabled) {
                item(key = "notifications") { NotificationsOffCard(onOpenSettings = onOpenNotificationSettings) }
            }
            if (state.status.engine.faults.isNotEmpty()) {
                item(key = "engine_faults") { EngineFaultsBanner(state) }
            }
            if (!state.batteryUnrestricted && !state.batteryHintDismissed) {
                item(key = "battery") {
                    BatteryHintCard(onDisableBatteryOptimization, onOpenAppDetails, onDismissBatteryHint)
                }
            }
        }
    }
}

/** Solid Home card: 26dp card shape, surfaceContainer fill and the shared top-lit hairline rim. */
@Composable
private fun SurgeHomeCard(
    modifier: Modifier = Modifier,
    onClick: (() -> Unit)? = null,
    content: @Composable () -> Unit,
) {
    val shape = ConcordShapes.card
    val interaction = remember { MutableInteractionSource() }
    Box(
        modifier = modifier
            .fillMaxWidth()
            .then(if (onClick != null) Modifier.pressScale(interaction, pressedScale = SurgeInteraction.ScaleGlassCard) else Modifier)
            .clip(shape)
            .background(MaterialTheme.colorScheme.surfaceContainer)
            .border(surgeCardRim(), shape)
            .then(
                if (onClick != null) {
                    Modifier.clickable(interactionSource = interaction, indication = null, onClick = onClick)
                } else {
                    Modifier
                },
            ),
    ) {
        content()
    }
}

/** Left: restrained monochrome Surge waveform logo + "Surge". Right: floating status pill. */
@Composable
private fun SurgeHomeHeader(
    state: MainUiState,
    onToggleVpn: () -> Unit,
) {
    val vpn = state.status.state
    val busy = vpn == VpnRunState.STARTING || vpn == VpnRunState.STOPPING
    val pillInteraction = remember { MutableInteractionSource() }
    val dotColor by animateColorAsState(
        when (vpn) {
            VpnRunState.RUNNING -> MaterialTheme.colorScheme.secondary
            VpnRunState.ERROR -> MaterialTheme.colorScheme.error
            VpnRunState.STARTING, VpnRunState.STOPPING -> MaterialTheme.colorScheme.tertiary
            VpnRunState.STOPPED -> MaterialTheme.colorScheme.outline
        },
        label = "homeDot",
    )

    Row(
        modifier = Modifier
            .fillMaxWidth()
            .padding(vertical = 8.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        SurgeWaveLogo(
            color = MaterialTheme.colorScheme.primary,
            modifier = Modifier.size(width = 24.dp, height = 22.dp),
        )
        Spacer(Modifier.width(10.dp))
        Text(
            text = "Surge",
            fontSize = 28.sp,
            lineHeight = 36.sp,
            fontWeight = FontWeight.Bold,
            letterSpacing = (-0.5).sp,
            modifier = Modifier.weight(1f),
        )
        Surface(
            onClick = onToggleVpn,
            enabled = state.ipcConnected && !busy,
            interactionSource = pillInteraction,
            shape = CircleShape,
            color = MaterialTheme.colorScheme.surfaceContainer,
            border = if (vpn == VpnRunState.RUNNING) {
                BorderStroke(surgeSeparatorThickness(), MaterialTheme.colorScheme.secondary.copy(alpha = SurgeAlpha.Track))
            } else {
                surgeCardRim()
            },
            modifier = Modifier.pressScale(pillInteraction, pressedScale = 0.95f),
        ) {
            Row(
                modifier = Modifier.padding(horizontal = 14.dp, vertical = 8.dp),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(8.dp),
            ) {
                Box(contentAlignment = Alignment.Center) {
                    if (vpn == VpnRunState.RUNNING) {
                        Box(Modifier.size(14.dp).background(dotColor.copy(alpha = SurgeAlpha.Track), CircleShape))
                    }
                    Box(Modifier.size(8.dp).background(dotColor, CircleShape))
                }
                Text(
                    text = when {
                        !state.ipcConnected -> "连接中"
                        vpn == VpnRunState.RUNNING -> "运行中"
                        vpn == VpnRunState.STARTING -> "启动中"
                        vpn == VpnRunState.STOPPING -> "停止中"
                        vpn == VpnRunState.ERROR -> "异常"
                        else -> "未启动"
                    },
                    style = MaterialTheme.typography.titleSmall,
                    fontWeight = FontWeight.SemiBold,
                    color = MaterialTheme.colorScheme.onSurface,
                )
            }
        }
    }
}

/** Restrained monochrome 5-bar waveform logo mark. */
@Composable
private fun SurgeWaveLogo(color: Color, modifier: Modifier = Modifier) {
    Canvas(modifier = modifier) {
        val alphas = listOf(SurgeAlpha.Disabled, SurgeAlpha.Secondary, SurgeAlpha.Full, SurgeAlpha.Secondary, SurgeAlpha.Disabled)
        val heights = listOf(0.35f, 0.58f, 0.92f, 0.72f, 0.42f)
        val barW = size.width / 8.5f
        val gap = (size.width - barW * 5) / 4f
        alphas.forEachIndexed { idx, alpha ->
            val bh = size.height * heights[idx]
            val x = idx * (barW + gap)
            val y = (size.height - bh) / 2f
            drawRoundRect(
                color = color.copy(alpha = alpha),
                topLeft = Offset(x, y),
                size = Size(barW, bh),
                cornerRadius = CornerRadius(barW / 2f, barW / 2f),
            )
        }
    }
}

/**
 * Hero Activity card: large tabular download / upload rates with small units, a full-bleed
 * mirrored bar waveform on one shared sqrt scale, and Requests / Traffic / Connections counters.
 */
@Composable
private fun SurgeActivityCard(
    trafficFlow: StateFlow<TrafficSnapshot>,
    historyFlow: StateFlow<List<TrafficSample>>,
    countsFlow: StateFlow<ActivityCounts>,
    onOpenRequests: () -> Unit,
) {
    val traffic by trafficFlow.collectAsStateWithLifecycle()
    val history by historyFlow.collectAsStateWithLifecycle()
    val counts by countsFlow.collectAsStateWithLifecycle()

    val downloadBlue = MaterialTheme.colorScheme.primary
    val uploadAmber = MaterialTheme.colorScheme.tertiary
    val axisLabelColor = MaterialTheme.colorScheme.onSurfaceVariant

    SurgeHomeCard(onClick = onOpenRequests) {
        Column(modifier = Modifier.fillMaxWidth().padding(vertical = 16.dp)) {
            Column(modifier = Modifier.fillMaxWidth().padding(horizontal = 16.dp)) {
                Row(verticalAlignment = Alignment.CenterVertically) {
                    Text(
                        text = "活动",
                        style = MaterialTheme.typography.titleMedium,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                        fontWeight = FontWeight.SemiBold,
                    )
                    Spacer(Modifier.width(2.dp))
                    SurgeChevron()
                }

                Spacer(Modifier.height(12.dp))

                Row(modifier = Modifier.fillMaxWidth()) {
                    HeroRate(label = "下载", legend = downloadBlue, bps = traffic.downBps, modifier = Modifier.weight(1f))
                    HeroRate(label = "上传", legend = uploadAmber, bps = traffic.upBps, modifier = Modifier.weight(1f))
                }
            }

            Spacer(Modifier.height(16.dp))

            // Full-bleed: spans card edge to edge; the card clip rounds the corners.
            MirroredTrafficBarChart(
                samples = history,
                downColor = downloadBlue,
                upColor = uploadAmber,
                modifier = Modifier.fillMaxWidth().height(88.dp),
            )

            Spacer(Modifier.height(6.dp))

            Row(
                modifier = Modifier.fillMaxWidth().padding(horizontal = 16.dp),
                horizontalArrangement = Arrangement.SpaceBetween,
                verticalAlignment = Alignment.CenterVertically,
            ) {
                Text("-60 s", style = MaterialTheme.typography.labelSmall, color = axisLabelColor)
                Text("现在", style = MaterialTheme.typography.labelSmall, color = axisLabelColor)
            }

            Column(modifier = Modifier.fillMaxWidth().padding(horizontal = 16.dp)) {
                Spacer(Modifier.height(12.dp))
                ThinDivider()
                Spacer(Modifier.height(12.dp))

                Row(modifier = Modifier.fillMaxWidth()) {
                    ActivityFooterStat("请求", counts.requests.toString(), modifier = Modifier.weight(1f))
                    val (trafficValue, trafficUnit) = Formatters.formatBytesParts(traffic.totalUp + traffic.totalDown)
                    ActivityFooterStat("流量", trafficValue, trafficUnit, Modifier.weight(1f))
                    ActivityFooterStat("连接", counts.active.toString(), modifier = Modifier.weight(1f))
                }
            }
        }
    }
}

/** Gray label behind a 6dp colour legend dot, then the big tabular rate with a small gray unit. */
@Composable
private fun HeroRate(label: String, legend: Color, bps: Long, modifier: Modifier = Modifier) {
    val (value, unit) = Formatters.formatRateParts(bps)
    Column(modifier = modifier) {
        Row(verticalAlignment = Alignment.CenterVertically) {
            Box(Modifier.size(6.dp).background(legend, CircleShape))
            Spacer(Modifier.width(6.dp))
            Text(
                text = label,
                style = MaterialTheme.typography.labelMedium,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
            )
        }
        Spacer(Modifier.height(2.dp))
        ValueUnitText(
            value = value,
            unit = unit,
            style = MaterialTheme.typography.headlineMedium.copy(
                fontWeight = FontWeight.SemiBold,
                fontFeatureSettings = "tnum",
            ),
        )
    }
}

/** One Text so the small unit shares the value's baseline: value in [style], unit 13sp Medium gray. */
@Composable
private fun ValueUnitText(value: String, unit: String, style: TextStyle, modifier: Modifier = Modifier) {
    val unitStyle = MaterialTheme.typography.labelMedium
    val unitColor = MaterialTheme.colorScheme.onSurfaceVariant
    Text(
        text = buildAnnotatedString {
            append(value)
            if (unit.isNotEmpty()) {
                withStyle(
                    SpanStyle(
                        fontSize = unitStyle.fontSize,
                        fontWeight = FontWeight.Medium,
                        color = unitColor,
                        letterSpacing = unitStyle.letterSpacing,
                    ),
                ) {
                    append(" ")
                    append(unit)
                }
            }
        },
        style = style,
        color = MaterialTheme.colorScheme.onSurface,
        maxLines = 1,
        overflow = TextOverflow.Ellipsis,
        modifier = modifier,
    )
}

/**
 * Bidirectional mirrored bar waveform. Download (up) and upload (down) share one sqrt scale;
 * bars are rounded only at their outer end, idle samples are neutral stubs, and older samples fade.
 */
@Composable
private fun MirroredTrafficBarChart(
    samples: List<TrafficSample>,
    downColor: Color,
    upColor: Color,
    modifier: Modifier = Modifier,
) {
    val idleColor = MaterialTheme.colorScheme.onSurface.copy(alpha = SurgeAlpha.Tint)
    val axisColor = MaterialTheme.extraColors.separator
    val cursorColor = MaterialTheme.colorScheme.onSurface.copy(alpha = SurgeAlpha.Track)
    val hairline = surgeSeparatorThickness()
    val labelStyle = MaterialTheme.typography.labelSmall.copy(
        color = MaterialTheme.colorScheme.onSurfaceVariant,
        fontFeatureSettings = "tnum",
    )
    val textMeasurer = rememberTextMeasurer()
    val peakDown = remember(samples) { samples.maxOfOrNull { it.downBps } ?: 0L }
    val peakUp = remember(samples) { samples.maxOfOrNull { it.upBps } ?: 0L }
    val peakLabel = remember(peakDown) { "峰值 ${Formatters.formatRate(peakDown)}" }
    val barPath = remember { Path() }

    Canvas(modifier = modifier) {
        val w = size.width
        val h = size.height
        if (w <= 0f || h <= 0f) return@Canvas

        // Download side gets extra headroom for the peak label.
        val centerY = h * 0.58f
        val axisGap = 1.dp.toPx()
        val edgePad = 2.dp.toPx()
        val maxBarH = (h - centerY) - axisGap - edgePad
        val hairlinePx = hairline.toPx()
        val scaleMax = max(max(peakDown, peakUp), 2048L).toFloat()
        fun barHeight(bps: Long): Float = sqrt((bps.toFloat() / scaleMax).coerceIn(0f, 1f)) * maxBarH

        // Solid hairline axis.
        drawLine(
            color = axisColor,
            start = Offset(0f, centerY),
            end = Offset(w, centerY),
            strokeWidth = hairlinePx,
        )

        // Faint peak reference line at the tallest download bar (drawn behind the bars).
        val peakLineY = centerY - axisGap - barHeight(peakDown)
        if (peakDown > 0L) {
            drawLine(
                color = axisColor,
                start = Offset(0f, peakLineY),
                end = Offset(w, peakLineY),
                strokeWidth = hairlinePx,
            )
        }

        if (samples.isNotEmpty()) {
            val count = samples.size
            val gap = 2.dp.toPx()
            val barW = max(1.8.dp.toPx(), (w - gap * (count - 1)) / count)
            val idleH = 2.dp.toPx()
            val minBar = 2.5.dp.toPx()

            fun drawBar(x: Float, barH: Float, upward: Boolean, color: Color) {
                val r = min(barW / 2f, barH / 2f)
                val corner = CornerRadius(r, r)
                barPath.reset()
                barPath.addRoundRect(
                    if (upward) {
                        val bottom = centerY - axisGap
                        RoundRect(
                            left = x, top = bottom - barH, right = x + barW, bottom = bottom,
                            topLeftCornerRadius = corner, topRightCornerRadius = corner,
                            bottomRightCornerRadius = CornerRadius.Zero, bottomLeftCornerRadius = CornerRadius.Zero,
                        )
                    } else {
                        val top = centerY + axisGap
                        RoundRect(
                            left = x, top = top, right = x + barW, bottom = top + barH,
                            topLeftCornerRadius = CornerRadius.Zero, topRightCornerRadius = CornerRadius.Zero,
                            bottomRightCornerRadius = corner, bottomLeftCornerRadius = corner,
                        )
                    },
                )
                drawPath(barPath, color)
            }

            samples.forEachIndexed { idx, sample ->
                val x = idx * (barW + gap)
                // Time encoding: oldest (left) 0.35 -> newest (right) 1.0.
                val age = if (count > 1) idx.toFloat() / (count - 1) else 1f
                val timeAlpha = 0.35f + 0.65f * age

                if (sample.downBps > 0L) {
                    drawBar(x, max(minBar, barHeight(sample.downBps)), upward = true, downColor.copy(alpha = downColor.alpha * timeAlpha))
                } else {
                    drawBar(x, idleH, upward = true, idleColor)
                }
                if (sample.upBps > 0L) {
                    drawBar(x, max(minBar, barHeight(sample.upBps)), upward = false, upColor.copy(alpha = upColor.alpha * timeAlpha))
                } else {
                    drawBar(x, idleH, upward = false, idleColor)
                }
            }
        }

        // Peak value label, inset 16dp at the oldest (faintest) end, sitting just above the line.
        if (peakDown > 0L) {
            val layout = textMeasurer.measure(peakLabel, labelStyle)
            val labelY = (peakLineY - layout.size.height - 1.dp.toPx()).coerceAtLeast(0f)
            drawText(layout, topLeft = Offset(16.dp.toPx(), labelY))
        }

        // "Now" cursor at the right edge.
        val cursorW = 1.dp.toPx()
        drawLine(
            color = cursorColor,
            start = Offset(w - cursorW / 2f, 0f),
            end = Offset(w - cursorW / 2f, h),
            strokeWidth = cursorW,
        )
    }
}

@Composable
private fun ActivityFooterStat(label: String, value: String, unit: String = "", modifier: Modifier = Modifier) {
    Column(modifier = modifier) {
        Text(
            text = label,
            style = MaterialTheme.typography.labelMedium,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
        )
        Spacer(Modifier.height(2.dp))
        ValueUnitText(
            value = value,
            unit = unit,
            style = MaterialTheme.typography.titleLarge.copy(
                fontWeight = FontWeight.SemiBold,
                fontFeatureSettings = "tnum",
            ),
        )
    }
}

/** Surge 6 Network card with IPv4/IPv6 badges, Outbound mode dropdown, and visual link bar. */
@Composable
private fun SurgeNetworkCard(
    state: MainUiState,
    onSelectMode: (ProxyMode) -> Unit,
    onOpenProfiles: () -> Unit,
) {
    var modeMenuOpen by remember { mutableStateOf(false) }
    val running = state.status.state == VpnRunState.RUNNING
    val localPort = state.status.engine.listeners.firstOrNull()?.address

    SurgeHomeCard {
        Column(modifier = Modifier.fillMaxWidth().padding(16.dp)) {
            Row(
                modifier = Modifier.fillMaxWidth(),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                Text(
                    text = "网络",
                    style = MaterialTheme.typography.titleMedium,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                    fontWeight = FontWeight.SemiBold,
                )
                Spacer(Modifier.width(8.dp))
                MiniTag("IPv4", MaterialTheme.colorScheme.onSurfaceVariant)
                Spacer(Modifier.width(5.dp))
                MiniTag("IPv6", MaterialTheme.colorScheme.onSurfaceVariant)
                Spacer(Modifier.weight(1f))
                Surface(
                    onClick = onOpenProfiles,
                    shape = CircleShape,
                    color = MaterialTheme.colorScheme.primary.copy(alpha = SurgeAlpha.Tint),
                ) {
                    Row(
                        modifier = Modifier.padding(horizontal = 9.dp, vertical = 4.dp),
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(3.dp),
                    ) {
                        Icon(
                            Icons.Rounded.SwapHoriz,
                            contentDescription = "切换配置",
                            tint = MaterialTheme.colorScheme.primary,
                            modifier = Modifier.size(14.dp),
                        )
                        Text(
                            text = "切换",
                            style = MaterialTheme.typography.labelSmall,
                            fontWeight = FontWeight.SemiBold,
                            color = MaterialTheme.colorScheme.primary,
                        )
                    }
                }
            }

            Spacer(Modifier.height(12.dp))

            Row(modifier = Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(12.dp)) {
                Column(
                    modifier = Modifier
                        .weight(1f)
                        .clip(RoundedCornerShape(10.dp))
                        .clickable(onClick = onOpenProfiles),
                ) {
                    Text("配置", style = MaterialTheme.typography.labelMedium, color = MaterialTheme.colorScheme.onSurfaceVariant)
                    Spacer(Modifier.height(2.dp))
                    Text(
                        text = state.status.profileName,
                        style = MaterialTheme.typography.titleMedium,
                        fontWeight = FontWeight.SemiBold,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis,
                    )
                }
                Box(modifier = Modifier.weight(1f)) {
                    Column(
                        modifier = Modifier
                            .fillMaxWidth()
                            .clip(RoundedCornerShape(10.dp))
                            .clickable(enabled = state.ipcConnected) { modeMenuOpen = true },
                    ) {
                        Text("出站", style = MaterialTheme.typography.labelMedium, color = MaterialTheme.colorScheme.onSurfaceVariant)
                        Spacer(Modifier.height(2.dp))
                        Row(verticalAlignment = Alignment.CenterVertically) {
                            Text(
                                text = state.status.mode.label,
                                style = MaterialTheme.typography.titleMedium,
                                fontWeight = FontWeight.SemiBold,
                                maxLines = 1,
                            )
                            Icon(
                                Icons.Rounded.KeyboardArrowDown,
                                contentDescription = "切换出站模式",
                                tint = MaterialTheme.colorScheme.onSurfaceVariant,
                                modifier = Modifier.size(18.dp),
                            )
                        }
                    }
                    ConcordMenu(expanded = modeMenuOpen, onDismissRequest = { modeMenuOpen = false }) {
                        ProxyMode.entries.forEach { mode ->
                            DropdownMenuItem(
                                text = { Text(mode.label) },
                                trailingIcon = if (mode == state.status.mode) {
                                    { Icon(Icons.Rounded.Check, contentDescription = null, tint = MaterialTheme.colorScheme.primary) }
                                } else {
                                    null
                                },
                                onClick = {
                                    modeMenuOpen = false
                                    onSelectMode(mode)
                                },
                            )
                        }
                    }
                }
            }

            Spacer(Modifier.height(14.dp))

            // Surge 6 visual network path indicator (Device -> Core -> Outbound)
            NetworkPathBar(active = running, modifier = Modifier.fillMaxWidth().height(16.dp))

            Spacer(Modifier.height(4.dp))
            Row(modifier = Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceBetween) {
                Text("设备", style = MaterialTheme.typography.labelSmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
                Text(
                    if (running) "核心接管中" else "未接管",
                    style = MaterialTheme.typography.labelSmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
                Text(state.status.mode.label, style = MaterialTheme.typography.labelSmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
            }

            Spacer(Modifier.height(12.dp))
            ThinDivider()
            Spacer(Modifier.height(10.dp))

            Row(modifier = Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceBetween) {
                Text(
                    text = "本地端口 ${localPort ?: "未开启"}",
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                )
                Text(
                    text = if (state.mitmConfig.enable) "MITM 已启用" else "MITM 未启用",
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
            }
        }
    }
}

@Composable
private fun NetworkPathBar(active: Boolean, modifier: Modifier = Modifier) {
    // Neutral link; only the end node carries state (green when the core is routing).
    val line = MaterialTheme.colorScheme.onSurfaceVariant.copy(alpha = if (active) SurgeAlpha.Disabled else SurgeAlpha.Track)
    val nodeStart = if (active) MaterialTheme.colorScheme.onSurfaceVariant else MaterialTheme.colorScheme.outline
    val nodeEnd = if (active) MaterialTheme.colorScheme.secondary else MaterialTheme.colorScheme.outline
    val cardBg = MaterialTheme.colorScheme.surfaceContainer
    Canvas(modifier = modifier) {
        val cy = size.height / 2f
        val r = 5.dp.toPx()
        val midX = size.width * 0.36f
        val endX = size.width - r
        drawLine(
            color = line,
            start = Offset(r, cy),
            end = Offset(endX, cy),
            strokeWidth = SurgeStroke.data.toPx(),
        )
        drawCircle(nodeStart, radius = r, center = Offset(r, cy))
        drawCircle(cardBg, radius = r, center = Offset(midX, cy))
        drawCircle(line, radius = r - 1.5.dp.toPx(), center = Offset(midX, cy))
        drawCircle(cardBg, radius = r, center = Offset(endX, cy))
        drawCircle(nodeEnd, radius = r - 1.5.dp.toPx(), center = Offset(endX, cy))
    }
}

@Composable
private fun CompactMemoryCard(
    flow: StateFlow<MemoryUsage>,
    budgetMb: Int,
    onRelease: () -> Unit,
    modifier: Modifier = Modifier,
) {
    val usage by flow.collectAsStateWithLifecycle()
    val limitKb = (budgetMb.toLong() * 1024L).coerceAtLeast(1L)
    val frac = (usage.core.corePssKb.toFloat() / limitKb.toFloat()).coerceIn(0.06f, 1f)
    SurgeHomeCard(modifier = modifier) {
        Column(modifier = Modifier.fillMaxWidth().padding(14.dp)) {
            Row(modifier = Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
                Icon(
                    Icons.Rounded.Memory,
                    contentDescription = null,
                    tint = MaterialTheme.colorScheme.onSurfaceVariant,
                    modifier = Modifier.size(16.dp),
                )
                Spacer(Modifier.width(5.dp))
                Text(
                    text = "内存",
                    style = MaterialTheme.typography.titleSmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                    modifier = Modifier.weight(1f),
                )
                Text(
                    text = "释放",
                    style = MaterialTheme.typography.labelMedium,
                    color = MaterialTheme.colorScheme.primary,
                    fontWeight = FontWeight.SemiBold,
                    modifier = Modifier.clip(CircleShape).clickable(onClick = onRelease).padding(horizontal = 5.dp, vertical = 2.dp),
                )
            }
            Spacer(Modifier.height(10.dp))
            val (memValue, memUnit) = Formatters.splitValueUnit(Formatters.formatKbAsMb(usage.core.corePssKb))
            ValueUnitText(
                value = memValue,
                unit = memUnit,
                style = MaterialTheme.typography.titleLarge.copy(
                    fontWeight = FontWeight.SemiBold,
                    fontFeatureSettings = "tnum",
                ),
            )
            Spacer(Modifier.height(6.dp))
            UsageBar(
                fraction = frac,
                color = when {
                    frac >= 0.85f -> MaterialTheme.colorScheme.error
                    frac >= 0.65f -> MaterialTheme.colorScheme.tertiary
                    else -> MaterialTheme.colorScheme.primary
                },
            )
            Spacer(Modifier.height(6.dp))
            Text(
                text = buildString {
                    append("核心 · 界面 ${Formatters.formatKbAsMb(usage.appPssKb)}")
                    usage.core.tailscaleGoBytes?.takeIf { it > 0L }?.let {
                        append(" · TS ${Formatters.formatBytes(it)}")
                    }
                },
                style = MaterialTheme.typography.labelSmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
            )
        }
    }
}

@Composable
private fun SurgeTailscaleSummaryCard(
    overview: TailscaleOverview,
    onClick: () -> Unit,
) {
    val st = overview.status
    val dotColor = when (st.state) {
        TailscaleState.RUNNING -> MaterialTheme.colorScheme.secondary
        TailscaleState.NEEDS_LOGIN, TailscaleState.NEEDS_APPROVAL -> MaterialTheme.colorScheme.tertiary
        TailscaleState.FAILED -> MaterialTheme.colorScheme.error
        TailscaleState.STARTING -> MaterialTheme.colorScheme.primary
        TailscaleState.STOPPED -> MaterialTheme.colorScheme.outline
    }
    SurgeHomeCard(onClick = onClick) {
        Row(
            modifier = Modifier.fillMaxWidth().padding(horizontal = 16.dp, vertical = 14.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            Icon(
                Icons.Rounded.Hub,
                contentDescription = null,
                tint = MaterialTheme.colorScheme.onSurfaceVariant,
                modifier = Modifier.size(18.dp),
            )
            Spacer(Modifier.width(10.dp))
            Column(modifier = Modifier.weight(1f)) {
                Text(
                    text = "Tailscale",
                    style = MaterialTheme.typography.titleSmall,
                    fontWeight = FontWeight.SemiBold,
                )
                val sub = when (st.state) {
                    TailscaleState.RUNNING -> listOfNotNull(
                        st.ipv4,
                        st.tailnetName.takeIf { it.isNotBlank() },
                        if (st.peers.isNotEmpty()) "${st.onlinePeersCount}/${st.peers.size} 在线" else null,
                    ).joinToString(" · ").ifBlank { "已连接" }
                    TailscaleState.NEEDS_LOGIN -> "需要浏览器登录授权"
                    TailscaleState.NEEDS_APPROVAL -> "等待管理员批准"
                    TailscaleState.FAILED -> st.error.ifBlank { "连接失败" }
                    else -> st.state.label
                }
                Text(
                    text = sub,
                    style = MaterialTheme.typography.labelSmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                )
            }
            Spacer(Modifier.width(8.dp))
            Box(Modifier.size(8.dp).background(dotColor, CircleShape))
            Spacer(Modifier.width(6.dp))
            Text(
                text = st.state.label,
                style = MaterialTheme.typography.labelMedium,
                color = dotColor,
                fontWeight = FontWeight.SemiBold,
            )
            SurgeChevron()
        }
    }
}

@Composable
private fun CompactDnsCard(
    countsFlow: StateFlow<ActivityCounts>,
    memoryFlow: StateFlow<MemoryUsage>,
    onOpenDns: () -> Unit,
    onClearDns: () -> Unit,
    modifier: Modifier = Modifier,
) {
    val counts by countsFlow.collectAsStateWithLifecycle()
    val usage by memoryFlow.collectAsStateWithLifecycle()
    SurgeHomeCard(modifier = modifier, onClick = onOpenDns) {
        Column(modifier = Modifier.fillMaxWidth().padding(14.dp)) {
            Row(modifier = Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
                Row(modifier = Modifier.weight(1f), verticalAlignment = Alignment.CenterVertically) {
                    Icon(
                        Icons.Rounded.Dns,
                        contentDescription = null,
                        tint = MaterialTheme.colorScheme.onSurfaceVariant,
                        modifier = Modifier.size(16.dp),
                    )
                    Spacer(Modifier.width(5.dp))
                    Text(
                        text = "DNS",
                        style = MaterialTheme.typography.titleSmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                    SurgeChevron()
                }
                Text(
                    text = "清空",
                    style = MaterialTheme.typography.labelMedium,
                    color = MaterialTheme.colorScheme.primary,
                    fontWeight = FontWeight.SemiBold,
                    modifier = Modifier.clip(CircleShape).clickable(onClick = onClearDns).padding(horizontal = 5.dp, vertical = 2.dp),
                )
            }
            Spacer(Modifier.height(10.dp))
            Text(
                text = "${counts.dns}",
                style = MaterialTheme.typography.titleLarge.copy(fontFeatureSettings = "tnum"),
                fontWeight = FontWeight.SemiBold,
                maxLines = 1,
            )
            Spacer(Modifier.height(11.dp))
            Text(
                text = usage.core.dnsCacheEntries?.let { "最近查询 · 缓存 $it" } ?: "最近查询记录",
                style = MaterialTheme.typography.labelSmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
            )
        }
    }
}

@Composable
private fun SurgePolicySummaryCard(
    policyStatsFlow: StateFlow<PolicyStatsSnapshot>,
    rulesOverview: io.concordsurge.shared.model.RulesOverview,
    perAppConfig: io.concordsurge.shared.model.PerAppConfig,
    onClick: () -> Unit,
) {
    val stats by policyStatsFlow.collectAsStateWithLifecycle()
    val stormMatcher = remember(rulesOverview.yamlRules, rulesOverview.temporaryRules, perAppConfig) {
        StormRuleMatcher.from(rulesOverview, perAppConfig)
    }
    val visibleStorms = remember(stats.storms, stormMatcher) {
        stormMatcher.visibleRejectStorms(stats)
    }
    val total = stats.totalHits.coerceAtLeast(1L)
    val proxyRatio = stats.proxyHits.toFloat() / total.toFloat()
    val directRatio = stats.directHits.toFloat() / total.toFloat()
    val rejectRatio = stats.rejectHits.toFloat() / total.toFloat()
    val activeStorm = visibleStorms.firstOrNull { it.severity == "high" || it.severity == "medium" }

    SurgeHomeCard(onClick = onClick) {
        Column(
            modifier = Modifier
                .fillMaxWidth()
                .padding(horizontal = 16.dp, vertical = 14.dp),
            verticalArrangement = Arrangement.spacedBy(10.dp),
        ) {
            Row(
                modifier = Modifier.fillMaxWidth(),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                Icon(
                    imageVector = Icons.Rounded.QueryStats,
                    contentDescription = null,
                    tint = if (activeStorm != null) MaterialTheme.colorScheme.error else MaterialTheme.colorScheme.onSurfaceVariant,
                    modifier = Modifier.size(16.dp),
                )
                Spacer(Modifier.width(6.dp))
                Text(
                    text = "策略命中",
                    style = MaterialTheme.typography.titleSmall,
                    fontWeight = FontWeight.SemiBold,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
                Spacer(Modifier.width(2.dp))
                SurgeChevron()
                Spacer(Modifier.weight(1f))
                if (activeStorm != null) {
                    Box(
                        modifier = Modifier
                            .clip(CircleShape)
                            .background(MaterialTheme.colorScheme.error.copy(alpha = SurgeAlpha.Tint))
                            .padding(horizontal = 8.dp, vertical = 2.dp),
                    ) {
                        Text(
                            text = "REJECT 风暴 ${activeStorm.recentMinuteHits}/分",
                            style = MaterialTheme.typography.labelSmall.copy(fontFeatureSettings = "tnum"),
                            fontWeight = FontWeight.SemiBold,
                            color = MaterialTheme.colorScheme.error,
                        )
                    }
                } else if (visibleStorms.isNotEmpty() && stats.rejectPeakPerMinute >= 30) {
                    Text(
                        text = "REJECT 峰值 ${stats.rejectPeakPerMinute}/分",
                        style = MaterialTheme.typography.labelSmall.copy(fontFeatureSettings = "tnum"),
                        color = MaterialTheme.colorScheme.tertiary,
                    )
                } else if (stats.totalHits > 0L) {
                    Text(
                        text = "累计 ${formatCompactCount(stats.totalHits)} 次",
                        style = MaterialTheme.typography.labelSmall.copy(fontFeatureSettings = "tnum"),
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                }
            }

            if (stats.totalHits > 0L) {
                Row(
                    modifier = Modifier
                        .fillMaxWidth()
                        .height(6.dp)
                        .clip(CircleShape)
                        .background(MaterialTheme.colorScheme.surfaceContainerHighest),
                    horizontalArrangement = Arrangement.spacedBy(2.dp),
                ) {
                    if (proxyRatio > 0f) {
                        Box(
                            Modifier
                                .weight(proxyRatio.coerceAtLeast(0.02f))
                                .fillMaxHeight()
                                .background(MaterialTheme.extraColors.indigo),
                        )
                    }
                    if (directRatio > 0f) {
                        Box(
                            Modifier
                                .weight(directRatio.coerceAtLeast(0.02f))
                                .fillMaxHeight()
                                .background(MaterialTheme.colorScheme.secondary),
                        )
                    }
                    if (rejectRatio > 0f) {
                        Box(
                            Modifier
                                .weight(rejectRatio.coerceAtLeast(0.02f))
                                .fillMaxHeight()
                                .background(MaterialTheme.colorScheme.error),
                        )
                    }
                }
            }

            Row(modifier = Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(12.dp)) {
                PolicySummaryStat("代理", stats.proxyHits, MaterialTheme.extraColors.indigo, Modifier.weight(1f))
                PolicySummaryStat("直连", stats.directHits, MaterialTheme.colorScheme.secondary, Modifier.weight(1f))
                PolicySummaryStat("拒绝", stats.rejectHits, MaterialTheme.colorScheme.error, Modifier.weight(1f))
            }
        }
    }
}

@Composable
private fun PolicySummaryStat(
    label: String,
    count: Long,
    dotColor: Color,
    modifier: Modifier = Modifier,
) {
    Row(
        modifier = modifier,
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(5.dp),
    ) {
        Box(Modifier.size(7.dp).background(dotColor, CircleShape))
        Text(label, style = MaterialTheme.typography.labelMedium, color = MaterialTheme.colorScheme.onSurfaceVariant)
        Text(
            text = formatCompactCount(count),
            style = MaterialTheme.typography.titleSmall.copy(
                fontWeight = FontWeight.SemiBold,
                fontFeatureSettings = "tnum",
            ),
            maxLines = 1,
        )
    }
}

@Composable
private fun EngineFaultsBanner(state: MainUiState) {
    NoticeCard(
        icon = Icons.Outlined.ErrorOutline,
        title = "本地服务异常",
        color = MaterialTheme.colorScheme.error,
    ) {
        state.status.engine.faults.forEach { fault ->
            Text(
                text = "${fault.title}：${fault.reasonText}",
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.error,
            )
        }
    }
}
