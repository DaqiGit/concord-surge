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
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.PathEffect
import androidx.compose.ui.graphics.luminance
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import io.concordsurge.shared.model.PolicyStatsSnapshot
import io.concordsurge.shared.model.ProxyMode
import io.concordsurge.shared.model.TailscaleOverview
import io.concordsurge.shared.model.TailscaleState
import io.concordsurge.shared.model.TrafficSnapshot
import io.concordsurge.shared.model.VpnRunState
import io.concordsurge.ui.stats.formatCompactCount
import io.concordsurge.ui.theme.SurgePalette
import kotlinx.coroutines.flow.StateFlow
import kotlin.math.max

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
    val dark = MaterialTheme.colorScheme.background.luminance() < 0.5f
    val ambientBg = if (dark) {
        Brush.radialGradient(
            colors = listOf(Color(0xFF10253A), Color(0xFF0A111C), Color(0xFF04060A)),
            center = Offset(900f, 120f),
            radius = 1500f,
        )
    } else {
        Brush.verticalGradient(listOf(Color(0xFFEAF0F7), Color(0xFFF2F2F7)))
    }

    Box(modifier = Modifier.fillMaxSize().background(ambientBg)) {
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
                    dark = dark,
                    onOpenRequests = { onJumpToTab(AppTab.REQUESTS) },
                )
            }

            item(key = "network") {
                SurgeNetworkCard(
                    state = state,
                    dark = dark,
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
                        dark = dark,
                        onRelease = onReleaseMemory,
                        modifier = Modifier.weight(1f),
                    )
                    CompactDnsCard(
                        countsFlow = counts,
                        memoryFlow = memory,
                        dark = dark,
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
                        dark = dark,
                        onClick = onOpenTailscale,
                    )
                }
            }

            item(key = "policy_stats_summary") {
                SurgePolicySummaryCard(
                    policyStatsFlow = policyStats,
                    dark = dark,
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

/** Surge 6 translucent glass card container used on the Home screen. */
@Composable
private fun SurgeHomeGlassCard(
    dark: Boolean,
    modifier: Modifier = Modifier,
    onClick: (() -> Unit)? = null,
    content: @Composable () -> Unit,
) {
    val shape = RoundedCornerShape(24.dp)
    val bg = if (dark) Color(0xFF1A202C).copy(alpha = 0.76f) else Color.White.copy(alpha = 0.94f)
    val borderBrush = if (dark) {
        Brush.verticalGradient(listOf(Color.White.copy(alpha = 0.16f), Color.White.copy(alpha = 0.05f)))
    } else {
        Brush.verticalGradient(listOf(Color.White, Color.Black.copy(alpha = 0.07f)))
    }
    val interaction = remember { MutableInteractionSource() }
    Box(
        modifier = modifier
            .fillMaxWidth()
            .then(if (onClick != null) Modifier.pressScale(interaction, pressedScale = 0.985f) else Modifier)
            .clip(shape)
            .background(bg)
            .border(BorderStroke(0.75.dp, borderBrush), shape)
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

/** Left: Surge colorful waveform logo + "Surge". Right: floating glass status pill ("● 运行中"). */
@Composable
private fun SurgeHomeHeader(
    state: MainUiState,
    onToggleVpn: () -> Unit,
) {
    val vpn = state.status.state
    val busy = vpn == VpnRunState.STARTING || vpn == VpnRunState.STOPPING
    val dark = MaterialTheme.colorScheme.background.luminance() < 0.5f
    val pillInteraction = remember { MutableInteractionSource() }
    val dotColor by animateColorAsState(
        when (vpn) {
            VpnRunState.RUNNING -> SurgePalette.green
            VpnRunState.ERROR -> MaterialTheme.colorScheme.error
            VpnRunState.STARTING, VpnRunState.STOPPING -> SurgePalette.amber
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
        SurgeWaveLogo(modifier = Modifier.size(width = 24.dp, height = 22.dp))
        Spacer(Modifier.width(10.dp))
        Text(
            text = "Surge",
            fontSize = 30.sp,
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
            color = if (dark) Color(0xFF1F2633).copy(alpha = 0.88f) else Color.White,
            border = BorderStroke(
                0.75.dp,
                if (vpn == VpnRunState.RUNNING) {
                    dotColor.copy(alpha = if (dark) 0.42f else 0.35f)
                } else if (dark) {
                    Color.White.copy(alpha = 0.14f)
                } else {
                    Color.Black.copy(alpha = 0.08f)
                },
            ),
            modifier = Modifier.pressScale(pillInteraction, pressedScale = 0.95f),
        ) {
            Row(
                modifier = Modifier.padding(horizontal = 14.dp, vertical = 8.dp),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(8.dp),
            ) {
                Box(contentAlignment = Alignment.Center) {
                    if (vpn == VpnRunState.RUNNING) {
                        Box(Modifier.size(14.dp).background(dotColor.copy(alpha = 0.24f), CircleShape))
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

/** Surge's 5-bar gradient waveform logo mark. */
@Composable
private fun SurgeWaveLogo(modifier: Modifier = Modifier) {
    Canvas(modifier = modifier) {
        val barColors = listOf(
            Color(0xFFA855F7),
            Color(0xFFEC4899),
            Color(0xFF818CF8),
            Color(0xFF38BDF8),
            Color(0xFF60A5FA),
        )
        val heights = listOf(0.35f, 0.58f, 0.92f, 0.72f, 0.42f)
        val barW = size.width / 8.5f
        val gap = (size.width - barW * 5) / 4f
        barColors.forEachIndexed { idx, color ->
            val bh = size.height * heights[idx]
            val x = idx * (barW + gap)
            val y = (size.height - bh) / 2f
            drawRoundRect(
                color = color,
                topLeft = Offset(x, y),
                size = Size(barW, bh),
                cornerRadius = CornerRadius(barW / 2f, barW / 2f),
            )
        }
    }
}

/**
 * Signature Surge 6 iOS Activity card:
 * Download (blue) / Upload (orange), bidirectional mirrored bar waveform,
 * -60s / peak / now scale, and Requests / Traffic / Connections counters.
 */
@Composable
private fun SurgeActivityCard(
    trafficFlow: StateFlow<TrafficSnapshot>,
    historyFlow: StateFlow<List<TrafficSample>>,
    countsFlow: StateFlow<ActivityCounts>,
    dark: Boolean,
    onOpenRequests: () -> Unit,
) {
    val traffic by trafficFlow.collectAsStateWithLifecycle()
    val history by historyFlow.collectAsStateWithLifecycle()
    val counts by countsFlow.collectAsStateWithLifecycle()

    val peakDown = remember(history) { history.maxOfOrNull { it.downBps } ?: 0L }
    val peakUp = remember(history) { history.maxOfOrNull { it.upBps } ?: 0L }
    val downloadBlue = Color(0xFF2EA8FF)
    val uploadOrange = Color(0xFFFF9F0A)

    SurgeHomeGlassCard(dark = dark, onClick = onOpenRequests) {
        Column(modifier = Modifier.fillMaxWidth().padding(18.dp)) {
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

            Spacer(Modifier.height(14.dp))

            Row(modifier = Modifier.fillMaxWidth()) {
                Column(modifier = Modifier.weight(1f)) {
                    Text(
                        text = "↓ 下载",
                        style = MaterialTheme.typography.labelLarge,
                        color = downloadBlue,
                    )
                    Spacer(Modifier.height(2.dp))
                    Text(
                        text = Formatters.formatRate(traffic.downBps),
                        style = MaterialTheme.typography.headlineSmall.copy(
                            fontSize = 24.sp,
                            lineHeight = 30.sp,
                            fontWeight = FontWeight.Bold,
                            fontFeatureSettings = "tnum",
                        ),
                        maxLines = 1,
                    )
                }
                Column(modifier = Modifier.weight(1f)) {
                    Text(
                        text = "↑ 上传",
                        style = MaterialTheme.typography.labelLarge,
                        color = uploadOrange,
                    )
                    Spacer(Modifier.height(2.dp))
                    Text(
                        text = Formatters.formatRate(traffic.upBps),
                        style = MaterialTheme.typography.headlineSmall.copy(
                            fontSize = 24.sp,
                            lineHeight = 30.sp,
                            fontWeight = FontWeight.Bold,
                            fontFeatureSettings = "tnum",
                        ),
                        maxLines = 1,
                    )
                }
            }

            Spacer(Modifier.height(16.dp))

            MirroredTrafficBarChart(
                samples = history,
                downColor = downloadBlue,
                upColor = uploadOrange,
                guideColor = MaterialTheme.colorScheme.outlineVariant,
                modifier = Modifier.fillMaxWidth().height(74.dp),
            )

            Spacer(Modifier.height(8.dp))

            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.SpaceBetween,
                verticalAlignment = Alignment.CenterVertically,
            ) {
                Text("-60 s", style = MaterialTheme.typography.labelSmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
                Text(
                    text = "峰值 ↓ ${Formatters.formatRate(peakDown)} ↑ ${Formatters.formatRate(peakUp)}",
                    style = MaterialTheme.typography.labelSmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                )
                Text("现在", style = MaterialTheme.typography.labelSmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
            }

            Spacer(Modifier.height(12.dp))
            ThinDivider()
            Spacer(Modifier.height(12.dp))

            Row(modifier = Modifier.fillMaxWidth()) {
                ActivityFooterStat("请求", counts.requests.toString(), Modifier.weight(1f))
                ActivityFooterStat("流量", Formatters.formatBytes(traffic.totalUp + traffic.totalDown), Modifier.weight(1f))
                ActivityFooterStat("连接", counts.active.toString(), Modifier.weight(1f))
            }
        }
    }
}

/** Surge 6 bidirectional mirrored bar waveform: blue bars up (download), orange bars down (upload). */
@Composable
private fun MirroredTrafficBarChart(
    samples: List<TrafficSample>,
    downColor: Color,
    upColor: Color,
    guideColor: Color,
    modifier: Modifier = Modifier,
) {
    val dash = remember { PathEffect.dashPathEffect(floatArrayOf(6f, 6f)) }
    val downTop = Color(0xFF64D2FF)
    val upBottom = Color(0xFFFFD60A)
    Canvas(modifier = modifier) {
        val w = size.width
        val h = size.height
        if (w <= 0f || h <= 0f || samples.isEmpty()) return@Canvas

        val count = samples.size
        val centerY = h * 0.54f
        val gap = 2.dp.toPx()
        val barW = max(1.8.dp.toPx(), (w - gap * (count - 1)) / count)
        val radius = CornerRadius(barW / 2f, barW / 2f)

        // Subtle dashed axis guide at center
        drawLine(
            color = guideColor,
            start = Offset(0f, centerY),
            end = Offset(w, centerY),
            strokeWidth = 0.75.dp.toPx(),
            pathEffect = dash,
        )

        var maxDown = 2048L
        var maxUp = 2048L
        for (s in samples) {
            if (s.downBps > maxDown) maxDown = s.downBps
            if (s.upBps > maxUp) maxUp = s.upBps
        }
        val maxUpH = centerY - 3.dp.toPx()
        val maxDownH = (h - centerY) - 3.dp.toPx()
        val minBar = 2.5.dp.toPx()

        val downBrush = Brush.verticalGradient(listOf(downTop, downColor), startY = 0f, endY = centerY)
        val upBrush = Brush.verticalGradient(listOf(upColor, upBottom), startY = centerY, endY = h)

        samples.forEachIndexed { idx, sample ->
            val x = idx * (barW + gap)
            val downRatio = (sample.downBps.toFloat() / maxDown.toFloat()).coerceIn(0f, 1f)
            val upRatio = (sample.upBps.toFloat() / maxUp.toFloat()).coerceIn(0f, 1f)

            val blueH = if (sample.downBps > 0L) max(minBar, downRatio * maxUpH) else minBar
            val orangeH = if (sample.upBps > 0L) max(minBar, upRatio * maxDownH) else minBar

            // Download bar (upward from center)
            if (sample.downBps > 0L) {
                drawRoundRect(
                    brush = downBrush,
                    topLeft = Offset(x, centerY - 1.5.dp.toPx() - blueH),
                    size = Size(barW, blueH),
                    cornerRadius = radius,
                )
            } else {
                drawRoundRect(
                    color = downColor.copy(alpha = 0.28f),
                    topLeft = Offset(x, centerY - 1.5.dp.toPx() - blueH),
                    size = Size(barW, blueH),
                    cornerRadius = radius,
                )
            }
            // Upload bar (downward from center)
            if (sample.upBps > 0L) {
                drawRoundRect(
                    brush = upBrush,
                    topLeft = Offset(x, centerY + 1.5.dp.toPx()),
                    size = Size(barW, orangeH),
                    cornerRadius = radius,
                )
            } else {
                drawRoundRect(
                    color = upColor.copy(alpha = 0.28f),
                    topLeft = Offset(x, centerY + 1.5.dp.toPx()),
                    size = Size(barW, orangeH),
                    cornerRadius = radius,
                )
            }
        }
    }
}

@Composable
private fun ActivityFooterStat(label: String, value: String, modifier: Modifier = Modifier) {
    Column(modifier = modifier) {
        Text(
            text = label,
            style = MaterialTheme.typography.labelMedium,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
        )
        Spacer(Modifier.height(2.dp))
        Text(
            text = value,
            style = MaterialTheme.typography.titleLarge.copy(fontFeatureSettings = "tnum"),
            fontWeight = FontWeight.Bold,
            maxLines = 1,
            overflow = TextOverflow.Ellipsis,
        )
    }
}

/** Surge 6 Network card with IPv4/IPv6 badges, Outbound mode dropdown, and visual link bar. */
@Composable
private fun SurgeNetworkCard(
    state: MainUiState,
    dark: Boolean,
    onSelectMode: (ProxyMode) -> Unit,
    onOpenProfiles: () -> Unit,
) {
    var modeMenuOpen by remember { mutableStateOf(false) }
    val running = state.status.state == VpnRunState.RUNNING
    val localPort = state.status.engine.listeners.firstOrNull()?.address

    SurgeHomeGlassCard(dark = dark) {
        Column(modifier = Modifier.fillMaxWidth().padding(18.dp)) {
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
                    color = MaterialTheme.colorScheme.primary.copy(alpha = 0.14f),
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
                        .clip(RoundedCornerShape(8.dp))
                        .clickable(onClick = onOpenProfiles),
                ) {
                    Text("配置", style = MaterialTheme.typography.labelMedium, color = MaterialTheme.colorScheme.onSurfaceVariant)
                    Spacer(Modifier.height(2.dp))
                    Text(
                        text = state.status.profileName,
                        style = MaterialTheme.typography.titleMedium,
                        fontWeight = FontWeight.Bold,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis,
                    )
                }
                Box(modifier = Modifier.weight(1f)) {
                    Column(
                        modifier = Modifier
                            .fillMaxWidth()
                            .clip(RoundedCornerShape(8.dp))
                            .clickable(enabled = state.ipcConnected) { modeMenuOpen = true },
                    ) {
                        Text("出站", style = MaterialTheme.typography.labelMedium, color = MaterialTheme.colorScheme.onSurfaceVariant)
                        Spacer(Modifier.height(2.dp))
                        Row(verticalAlignment = Alignment.CenterVertically) {
                            Text(
                                text = state.status.mode.label,
                                style = MaterialTheme.typography.titleMedium,
                                fontWeight = FontWeight.Bold,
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
    val lineStart = if (active) Color(0xFF34D399) else Color(0xFF636366)
    val lineEnd = if (active) Color(0xFF0A84FF) else Color(0xFF48484A)
    Canvas(modifier = modifier) {
        val cy = size.height / 2f
        val r = 5.dp.toPx()
        val midX = size.width * 0.36f
        val endX = size.width - r
        drawLine(
            brush = Brush.horizontalGradient(listOf(lineStart, lineEnd)),
            start = Offset(r, cy),
            end = Offset(endX, cy),
            strokeWidth = 2.dp.toPx(),
        )
        drawCircle(Color.White, radius = r, center = Offset(r, cy))
        drawCircle(Color(0xFF141B26), radius = r, center = Offset(midX, cy))
        drawCircle(lineStart, radius = r - 1.5.dp.toPx(), center = Offset(midX, cy))
        drawCircle(Color(0xFF141B26), radius = r, center = Offset(endX, cy))
        drawCircle(lineEnd, radius = r - 1.5.dp.toPx(), center = Offset(endX, cy))
    }
}

@Composable
private fun CompactMemoryCard(
    flow: StateFlow<MemoryUsage>,
    budgetMb: Int,
    dark: Boolean,
    onRelease: () -> Unit,
    modifier: Modifier = Modifier,
) {
    val usage by flow.collectAsStateWithLifecycle()
    val limitKb = (budgetMb.toLong() * 1024L).coerceAtLeast(1L)
    val frac = (usage.core.corePssKb.toFloat() / limitKb.toFloat()).coerceIn(0.06f, 1f)
    SurgeHomeGlassCard(dark = dark, modifier = modifier) {
        Column(modifier = Modifier.fillMaxWidth().padding(14.dp)) {
            Row(modifier = Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
                Icon(
                    Icons.Rounded.Memory,
                    contentDescription = null,
                    tint = SurgePalette.purple,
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
            Text(
                text = Formatters.formatKbAsMb(usage.core.corePssKb),
                style = MaterialTheme.typography.titleLarge.copy(fontFeatureSettings = "tnum"),
                fontWeight = FontWeight.Bold,
                maxLines = 1,
            )
            Spacer(Modifier.height(6.dp))
            UsageBar(
                fraction = frac,
                color = when {
                    frac >= 0.85f -> MaterialTheme.colorScheme.error
                    frac >= 0.65f -> SurgePalette.amber
                    else -> SurgePalette.purple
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
    dark: Boolean,
    onClick: () -> Unit,
) {
    val st = overview.status
    val dotColor = when (st.state) {
        TailscaleState.RUNNING -> SurgePalette.green
        TailscaleState.NEEDS_LOGIN, TailscaleState.NEEDS_APPROVAL -> SurgePalette.amber
        TailscaleState.FAILED -> MaterialTheme.colorScheme.error
        TailscaleState.STARTING -> SurgePalette.blue
        TailscaleState.STOPPED -> MaterialTheme.colorScheme.outline
    }
    SurgeHomeGlassCard(dark = dark, onClick = onClick) {
        Row(
            modifier = Modifier.fillMaxWidth().padding(horizontal = 16.dp, vertical = 14.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            Icon(
                Icons.Rounded.Hub,
                contentDescription = null,
                tint = SurgePalette.sky,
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
    dark: Boolean,
    onOpenDns: () -> Unit,
    onClearDns: () -> Unit,
    modifier: Modifier = Modifier,
) {
    val counts by countsFlow.collectAsStateWithLifecycle()
    val usage by memoryFlow.collectAsStateWithLifecycle()
    SurgeHomeGlassCard(dark = dark, modifier = modifier, onClick = onOpenDns) {
        Column(modifier = Modifier.fillMaxWidth().padding(14.dp)) {
            Row(modifier = Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
                Row(modifier = Modifier.weight(1f), verticalAlignment = Alignment.CenterVertically) {
                    Icon(
                        Icons.Rounded.Dns,
                        contentDescription = null,
                        tint = SurgePalette.blue,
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
                fontWeight = FontWeight.Bold,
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
    dark: Boolean,
    onClick: () -> Unit,
) {
    val stats by policyStatsFlow.collectAsStateWithLifecycle()
    val total = stats.totalHits.coerceAtLeast(1L)
    val proxyRatio = stats.proxyHits.toFloat() / total.toFloat()
    val directRatio = stats.directHits.toFloat() / total.toFloat()
    val rejectRatio = stats.rejectHits.toFloat() / total.toFloat()
    val activeStorm = stats.storms.firstOrNull { it.severity == "high" || it.severity == "medium" }

    SurgeHomeGlassCard(dark = dark, onClick = onClick) {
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
                    tint = if (activeStorm != null) MaterialTheme.colorScheme.error else SurgePalette.coral,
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
                            .background(MaterialTheme.colorScheme.error.copy(alpha = 0.16f))
                            .padding(horizontal = 8.dp, vertical = 2.dp),
                    ) {
                        Text(
                            text = "REJECT 风暴 ${activeStorm.recentMinuteHits}/分",
                            style = MaterialTheme.typography.labelSmall.copy(fontFeatureSettings = "tnum"),
                            fontWeight = FontWeight.Bold,
                            color = MaterialTheme.colorScheme.error,
                        )
                    }
                } else if (stats.rejectPeakPerMinute >= 30) {
                    Text(
                        text = "REJECT 峰值 ${stats.rejectPeakPerMinute}/分",
                        style = MaterialTheme.typography.labelSmall.copy(fontFeatureSettings = "tnum"),
                        color = SurgePalette.amber,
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
                                .background(SurgePalette.purple),
                        )
                    }
                    if (directRatio > 0f) {
                        Box(
                            Modifier
                                .weight(directRatio.coerceAtLeast(0.02f))
                                .fillMaxHeight()
                                .background(SurgePalette.green),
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
                PolicySummaryStat("代理", stats.proxyHits, SurgePalette.purple, Modifier.weight(1f))
                PolicySummaryStat("直连", stats.directHits, SurgePalette.green, Modifier.weight(1f))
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
                fontWeight = FontWeight.Bold,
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
