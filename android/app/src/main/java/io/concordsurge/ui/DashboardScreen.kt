package io.concordsurge.ui

import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.core.tween
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.outlined.ArrowDownward
import androidx.compose.material.icons.outlined.ArrowUpward
import androidx.compose.material.icons.outlined.Edit
import androidx.compose.material.icons.outlined.ErrorOutline
import androidx.compose.material.icons.rounded.UnfoldMore
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.LocalContentColor
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.material3.minimumInteractiveComponentSize
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.drawWithCache
import androidx.compose.ui.geometry.CornerRadius
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.LocalHapticFeedback
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.SpanStyle
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.buildAnnotatedString
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.text.withStyle
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import io.concordsurge.data.HomeCardId
import io.concordsurge.data.HomeCardItem
import io.concordsurge.data.HomeCardLayout
import io.concordsurge.data.HomeCardRow
import io.concordsurge.data.buildHomeCardRows
import io.concordsurge.shared.model.PerAppConfig
import io.concordsurge.shared.model.PolicyStatsSnapshot
import io.concordsurge.shared.model.ProxyMode
import io.concordsurge.shared.model.StormMatcherRules
import io.concordsurge.shared.model.TailscaleOverview
import io.concordsurge.shared.model.TailscaleState
import io.concordsurge.shared.model.TrafficSnapshot
import io.concordsurge.shared.model.VpnRunState
import io.concordsurge.ui.stats.StormRuleMatcher
import io.concordsurge.ui.stats.formatCompactCount
import io.concordsurge.ui.theme.ConcordShapes
import io.concordsurge.ui.theme.LocalReducedMotion
import io.concordsurge.ui.theme.SurgeAlpha
import io.concordsurge.ui.theme.SurgeHaptics.tick
import io.concordsurge.ui.theme.SurgeInteraction
import io.concordsurge.ui.theme.SurgeMotion
import io.concordsurge.ui.theme.extraColors
import io.concordsurge.ui.theme.surgeCardMaterial
import io.concordsurge.ui.theme.telemetryColors
import kotlinx.coroutines.flow.StateFlow

/**
 * Tide 2.0 Bento Telemetry Dashboard:
 * - Subtle atmospheric top wash when VPN is live.
 * - [TideHero] live signal canvas with egress node/RTT pill & 60s scrub.
 * - Specular Bento telemetry pods, clipped-layer Outbound Mode switcher, fixed-height balanced
 *   Memory & DNS gauge tiles (zero `IntrinsicSize.Min` double-measure), and smoothly animated
 *   [PolicyShareCard].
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
    // --- Package B ---
    onOpenTrafficStats: () -> Unit,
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
    onSetHomeCardVisible: (HomeCardId, Boolean) -> Unit,
    onMoveHomeCardUp: (HomeCardId) -> Unit,
    onMoveHomeCardDown: (HomeCardId) -> Unit,
    onResetHomeCardLayout: () -> Unit,
) {
    var editSheetOpen by remember { mutableStateOf(false) }
    val cardRows = remember(state.homeCardLayout) { buildHomeCardRows(state.homeCardLayout) }
    val memoryBudgetMb = state.settings?.settings?.memoryBudget?.megabytes ?: 96
    val vpnLive = state.status.state == VpnRunState.RUNNING
    val extras = MaterialTheme.extraColors
    val canvas = MaterialTheme.colorScheme.background

    // Derive primary active proxy node + latest RTT for the TideHero egress pill.
    val primaryEgress = remember(state.proxyOverview.groups, state.liveDelays, state.status.mode) {
        if (state.status.mode == ProxyMode.DIRECT) {
            "直连模式" to null
        } else {
            val primaryGroup = state.proxyOverview.groups.firstOrNull {
                !it.hidden && !it.name.equals("GLOBAL", ignoreCase = true) && it.now.isNotBlank()
            } ?: state.proxyOverview.groups.firstOrNull { !it.hidden && it.now.isNotBlank() }
            val nodeName = primaryGroup?.now?.takeIf { it.isNotBlank() }
            if (nodeName != null) {
                nodeName to state.liveDelays[nodeName]
            } else {
                null
            }
        }
    }

    @Composable
    fun HomeCardSlot(card: HomeCardId, modifier: Modifier = Modifier) {
        when (card) {
            HomeCardId.TOTALS -> HomeTotals(
                trafficFlow = traffic,
                countsFlow = counts,
                onOpenRequests = { onJumpToTab(AppTab.REQUESTS) },
                onOpenTrafficStats = onOpenTrafficStats,
                modifier = modifier,
            )

            HomeCardId.OUTBOUND -> HomeOutbound(
                state = state,
                onSelectMode = onSelectMode,
                modifier = modifier,
            )

            HomeCardId.MEMORY -> MemoryTile(
                flow = memory,
                budgetMb = memoryBudgetMb,
                onRelease = onReleaseMemory,
                modifier = modifier,
            )

            HomeCardId.DNS -> DnsTile(
                countsFlow = counts,
                memoryFlow = memory,
                onOpenDns = { onJumpToTab(AppTab.DNS) },
                onClearDns = onClearDnsCache,
                modifier = modifier,
            )

            HomeCardId.TAILSCALE -> TailscaleCard(
                overview = state.tailscaleOverview,
                onClick = onOpenTailscale,
                modifier = modifier,
            )

            HomeCardId.POLICY_STATS -> PolicyShareCard(
                policyStatsFlow = policyStats,
                stormMatcherRules = state.stormMatcherRules,
                perAppConfig = state.settings?.settings?.perApp ?: PerAppConfig(),
                onClick = onOpenPolicyStats,
                modifier = modifier,
            )
        }
    }

    Box(
        modifier = Modifier
            .fillMaxSize()
            .drawWithCache {
                val topAura = Brush.radialGradient(
                    colors = listOf(extras.seaAura.copy(alpha = 0.16f), Color.Transparent),
                    center = Offset(size.width * 0.5f, 0f),
                    radius = size.width * 0.92f,
                )
                onDrawBehind {
                    drawRect(canvas)
                    if (vpnLive) {
                        drawRect(topAura, size = Size(size.width, size.height * 0.45f))
                    }
                }
            },
    ) {
        LazyColumn(
            modifier = Modifier.fillMaxSize(),
            contentPadding = PaddingValues(start = 16.dp, end = 16.dp, top = 8.dp, bottom = ListBottomPadding),
            verticalArrangement = Arrangement.spacedBy(14.dp),
        ) {
            item(key = "header", contentType = "header") {
                HomeHeader(profile = state.status.profileName, onOpenProfiles = onOpenProfilesManager)
            }

            state.status.lastError?.takeIf { it.isNotBlank() }?.let { error ->
                item(key = "vpn_error", contentType = "notice") {
                    NoticeCard(
                        icon = Icons.Outlined.ErrorOutline,
                        title = "运行异常",
                        color = MaterialTheme.colorScheme.error,
                    ) {
                        Text(error, style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.error)
                    }
                }
            }

            item(key = "tide", contentType = "hero") {
                TideHero(
                    status = state.status,
                    connected = state.ipcConnected,
                    trafficFlow = traffic,
                    historyFlow = trafficHistory,
                    onToggleVpn = onToggleVpn,
                    onOpenRequests = { onJumpToTab(AppTab.REQUESTS) },
                    egressLabel = primaryEgress?.first,
                    egressDelayMs = primaryEgress?.second,
                )
            }

            cardRows.forEach { row ->
                when (row) {
                    is HomeCardRow.Pair -> item(
                        key = "pair_${row.first.id}_${row.second.id}",
                        contentType = "home_pair",
                    ) {
                        // Fixed balanced tile height replaces IntrinsicSize.Min (eliminates double-measure on counts ticks).
                        Row(
                            modifier = Modifier
                                .fillMaxWidth()
                                .animateItem(placementSpec = SurgeMotion.placementSpring()),
                            horizontalArrangement = Arrangement.spacedBy(12.dp),
                        ) {
                            HomeCardSlot(row.first, Modifier.weight(1f))
                            HomeCardSlot(row.second, Modifier.weight(1f))
                        }
                    }

                    is HomeCardRow.Full -> item(
                        key = "card_${row.card.id}",
                        contentType = "home_${row.card.id}",
                    ) {
                        HomeCardSlot(
                            card = row.card,
                            modifier = Modifier
                                .fillMaxWidth()
                                .animateItem(placementSpec = SurgeMotion.placementSpring()),
                        )
                    }
                }
            }

            val warnings = state.allWarnings ?: state.status.warnings
            if (warnings.isNotEmpty()) {
                item(key = "warnings", contentType = "notice") {
                    WarningCards(shown = warnings, total = state.status.warningTotal, onShowAll = onShowAllWarnings)
                }
            }
            if (!state.notificationsEnabled) {
                item(key = "notifications", contentType = "notice") {
                    NotificationsOffCard(onOpenSettings = onOpenNotificationSettings)
                }
            }
            if (state.status.engine.faults.isNotEmpty()) {
                item(key = "engine_faults", contentType = "notice") { EngineFaultsBanner(state) }
            }
            if (!state.batteryUnrestricted && !state.batteryHintDismissed) {
                item(key = "battery", contentType = "notice") {
                    BatteryHintCard(onDisableBatteryOptimization, onOpenAppDetails, onDismissBatteryHint)
                }
            }

            item(key = "edit_home", contentType = "footer_action") {
                Box(
                    modifier = Modifier.fillMaxWidth().padding(top = 4.dp),
                    contentAlignment = Alignment.Center,
                ) {
                    SurgeQuietAction(
                        text = "编辑首页",
                        icon = Icons.Outlined.Edit,
                        tint = MaterialTheme.colorScheme.onSurfaceVariant,
                        onClick = { editSheetOpen = true },
                    )
                }
            }
        }
    }

    if (editSheetOpen) {
        HomeLayoutEditorSheet(
            layout = state.homeCardLayout,
            onMoveUp = onMoveHomeCardUp,
            onMoveDown = onMoveHomeCardDown,
            onToggleVisible = onSetHomeCardVisible,
            onReset = onResetHomeCardLayout,
            onDismiss = { editSheetOpen = false },
        )
    }
}

/** The mark and the name on the left; the profile pill on the right opens Profiles. */
@Composable
private fun HomeHeader(profile: String, onOpenProfiles: () -> Unit) {
    val interaction = remember { MutableInteractionSource() }
    Row(
        modifier = Modifier.fillMaxWidth().padding(start = 4.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        WaveMark(color = MaterialTheme.telemetryColors.flow, modifier = Modifier.size(28.dp))
        Spacer(Modifier.width(8.dp))
        Text(text = "Surge", style = MaterialTheme.typography.headlineMedium, maxLines = 1)
        Spacer(Modifier.weight(1f).widthIn(min = 16.dp))
        Row(
            modifier = Modifier
                .minimumInteractiveComponentSize()
                .pressScale(interaction, pressedScale = SurgeInteraction.ScalePill)
                .surgeCardMaterial(shape = CircleShape, elevation = 2.dp)
                .clickable(
                    interactionSource = interaction,
                    indication = null,
                    role = Role.Button,
                    onClickLabel = "切换配置",
                    onClick = onOpenProfiles,
                )
                .heightIn(min = 36.dp)
                .padding(start = 12.dp, end = 8.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            Text(
                text = profile.ifBlank { "选择配置" },
                style = MaterialTheme.typography.titleSmall,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
                modifier = Modifier.widthIn(max = 168.dp),
            )
            Spacer(Modifier.width(2.dp))
            Icon(
                Icons.Rounded.UnfoldMore,
                contentDescription = null,
                tint = MaterialTheme.colorScheme.onSurfaceVariant,
                modifier = Modifier.size(17.dp),
            )
        }
    }
}

/** Specular elevated card of the home screen with tactile press compression when clickable. */
@Composable
private fun HomeCard(modifier: Modifier = Modifier, onClick: (() -> Unit)? = null, content: @Composable () -> Unit) {
    val interaction = remember { MutableInteractionSource() }
    CompositionLocalProvider(LocalContentColor provides MaterialTheme.colorScheme.onSurface) {
        Box(
            modifier = modifier
                .fillMaxWidth()
                .then(if (onClick != null) Modifier.pressScale(interaction, pressedScale = SurgeInteraction.ScaleWideCard) else Modifier)
                .surgeCardMaterial(ConcordShapes.card)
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
}

/** One Text, so that the small unit shares the baseline of the value. */
@Composable
private fun Figure(
    value: String,
    unit: String = "",
    style: TextStyle = MaterialTheme.typography.titleLarge,
    color: Color = MaterialTheme.colorScheme.onSurface,
) {
    val unitStyle = MaterialTheme.typography.labelMedium.toSpanStyle()
    val unitColor = MaterialTheme.colorScheme.onSurfaceVariant
    Text(
        text = buildAnnotatedString {
            append(value)
            if (unit.isNotEmpty()) {
                withStyle(SpanStyle(fontSize = unitStyle.fontSize, fontWeight = unitStyle.fontWeight, color = unitColor)) {
                    append(" ")
                    append(unit)
                }
            }
        },
        style = style,
        color = color,
        maxLines = 1,
        overflow = TextOverflow.Ellipsis,
    )
}

/** Bento 3-pod specular totals strip: Requests, Active connections (with live indicator), and Total volume. */
@Composable
private fun HomeTotals(
    trafficFlow: StateFlow<TrafficSnapshot>,
    countsFlow: StateFlow<ActivityCounts>,
    onOpenRequests: () -> Unit,
    onOpenTrafficStats: () -> Unit,
    modifier: Modifier = Modifier,
) {
    val traffic by trafficFlow.collectAsStateWithLifecycle()
    val counts by countsFlow.collectAsStateWithLifecycle()
    val (volume, volumeUnit) = Formatters.formatBytesParts(traffic.totalUp + traffic.totalDown)
    val telemetry = MaterialTheme.telemetryColors

    Row(
        modifier = modifier.fillMaxWidth(),
        horizontalArrangement = Arrangement.spacedBy(10.dp),
    ) {
        BentoTotalPod(
            label = "请求",
            value = formatCompactCount(counts.requests.toLong()),
            unit = "",
            dotColor = null,
            onClickLabel = "查看请求",
            onClick = onOpenRequests,
            modifier = Modifier.weight(1f),
        )
        BentoTotalPod(
            label = "活跃连接",
            value = counts.active.toString(),
            unit = "",
            dotColor = if (counts.active > 0) telemetry.healthy else null,
            valueColor = if (counts.active > 0) telemetry.flow else MaterialTheme.colorScheme.onSurface,
            onClickLabel = "查看请求",
            onClick = onOpenRequests,
            modifier = Modifier.weight(1f),
        )
        BentoTotalPod(
            label = "总流量",
            value = volume,
            unit = volumeUnit,
            dotColor = null,
            onClickLabel = "查看流量统计",
            onClick = onOpenTrafficStats,
            modifier = Modifier.weight(1.15f),
        )
    }
}

@Composable
private fun BentoTotalPod(
    label: String,
    value: String,
    unit: String,
    dotColor: Color?,
    onClickLabel: String,
    onClick: () -> Unit,
    modifier: Modifier = Modifier,
    valueColor: Color = MaterialTheme.colorScheme.onSurface,
) {
    val interaction = remember { MutableInteractionSource() }
    Column(
        modifier = modifier
            .pressScale(interaction, pressedScale = SurgeInteraction.ScaleCard)
            .surgeCardMaterial(ConcordShapes.compact)
            .clickable(
                interactionSource = interaction,
                indication = null,
                onClickLabel = onClickLabel,
                onClick = onClick,
            )
            .padding(horizontal = 13.dp, vertical = 11.dp),
        verticalArrangement = Arrangement.spacedBy(4.dp),
    ) {
        Row(
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(5.dp),
        ) {
            if (dotColor != null) {
                Box(Modifier.size(6.dp).background(dotColor, CircleShape))
            }
            Text(
                text = label,
                style = MaterialTheme.typography.labelSmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
            )
        }
        Figure(
            value = value,
            unit = unit,
            style = MaterialTheme.typography.titleMedium,
            color = valueColor,
        )
    }
}

/** Outbound mode clipped-layer switcher + live local-proxy and MITM status pills. */
@Composable
private fun HomeOutbound(state: MainUiState, onSelectMode: (ProxyMode) -> Unit, modifier: Modifier = Modifier) {
    val localAddress = extractRunningLocalAddress(state.status.engine.listeners)
    val localListening = localAddress.isNotBlank()
    val mitmCapturing = state.status.mitmCapture
    val mitmEnabled = state.mitmConfig.enable
    val telemetry = MaterialTheme.telemetryColors

    Column(modifier = modifier, verticalArrangement = Arrangement.spacedBy(8.dp)) {
        SurgePillSegments(
            options = ProxyMode.entries,
            selected = state.status.mode,
            label = { it.label },
            enabled = state.ipcConnected,
            onSelect = onSelectMode,
        )
        Row(
            modifier = Modifier.fillMaxWidth().padding(horizontal = 4.dp),
            horizontalArrangement = Arrangement.spacedBy(10.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            StatusChipInline(
                label = if (localListening) "本地 $localAddress" else "本地端口未开启",
                dotColor = if (localListening) telemetry.healthy else MaterialTheme.colorScheme.outline.copy(alpha = SurgeAlpha.Disabled),
                modifier = Modifier.weight(1f),
            )
            StatusChipInline(
                label = when {
                    mitmCapturing -> "MITM 抓包中"
                    mitmEnabled -> "MITM 已启用"
                    else -> "MITM 未启用"
                },
                dotColor = when {
                    mitmCapturing -> telemetry.encrypted
                    mitmEnabled -> telemetry.flow
                    else -> MaterialTheme.colorScheme.outline.copy(alpha = SurgeAlpha.Disabled)
                },
            )
        }
    }
}

@Composable
private fun StatusChipInline(
    label: String,
    dotColor: Color,
    modifier: Modifier = Modifier,
) {
    Row(
        modifier = modifier,
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(6.dp),
    ) {
        Box(Modifier.size(6.dp).background(dotColor, CircleShape))
        Text(
            text = label,
            style = MaterialTheme.typography.bodySmall,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
            maxLines = 1,
            overflow = TextOverflow.Ellipsis,
        )
    }
}

/**
 * Balanced fixed-height Bento tile: label + quiet action on top, primary figure + gauge bar +
 * context line below. Uniform height lets paired tiles sit side-by-side without `IntrinsicSize.Min`.
 */
@Composable
private fun HomeTile(
    title: String,
    action: String,
    onAction: () -> Unit,
    modifier: Modifier = Modifier,
    onClick: (() -> Unit)? = null,
    content: @Composable () -> Unit,
) {
    val growth = 1f + (LocalDensity.current.fontScale - 1f).coerceIn(0f, 0.8f) * 0.55f
    HomeCard(modifier = modifier.heightIn(min = 132.dp * growth), onClick = onClick) {
        Column(
            modifier = Modifier
                .fillMaxWidth()
                .padding(start = 15.dp, end = 12.dp, top = 8.dp, bottom = 14.dp),
            verticalArrangement = Arrangement.spacedBy(6.dp),
        ) {
            Row(verticalAlignment = Alignment.CenterVertically) {
                Row(modifier = Modifier.weight(1f), verticalAlignment = Alignment.CenterVertically) {
                    Text(title, style = MaterialTheme.typography.titleSmall, maxLines = 1)
                    if (onClick != null) SurgeChevron()
                }
                SurgeQuietAction(action, onAction)
            }
            content()
        }
    }
}

@Composable
private fun MemoryTile(
    flow: StateFlow<MemoryUsage>,
    budgetMb: Int,
    onRelease: () -> Unit,
    modifier: Modifier = Modifier,
) {
    val usage by flow.collectAsStateWithLifecycle()
    val telemetry = MaterialTheme.telemetryColors
    val coreMb = usage.core.corePssKb / 1024f
    val budget = budgetMb.coerceAtLeast(32).toFloat()
    val fraction = (coreMb / budget).coerceIn(0f, 1f)
    val gaugeColor = when {
        fraction >= 0.90f -> telemetry.critical
        fraction >= 0.72f -> telemetry.caution
        else -> telemetry.healthy
    }
    HomeTile(title = "内存", action = "释放", onAction = onRelease, modifier = modifier) {
        val (value, unit) = Formatters.splitValueUnit(Formatters.formatKbAsMb(usage.core.corePssKb))
        Figure(value, unit)
        UsageBar(fraction = fraction, color = gaugeColor)
        TileNote(
            buildString {
                append("界面 ${Formatters.formatKbAsMb(usage.appPssKb)}")
                usage.core.tailscaleGoBytes?.takeIf { it > 0L }?.let { append(" · TS ${Formatters.formatBytes(it)}") }
            },
        )
    }
}

@Composable
private fun DnsTile(
    countsFlow: StateFlow<ActivityCounts>,
    memoryFlow: StateFlow<MemoryUsage>,
    onOpenDns: () -> Unit,
    onClearDns: () -> Unit,
    modifier: Modifier = Modifier,
) {
    val counts by countsFlow.collectAsStateWithLifecycle()
    val usage by memoryFlow.collectAsStateWithLifecycle()
    val telemetry = MaterialTheme.telemetryColors
    val cacheEntries = usage.core.dnsCacheEntries
    val cacheFill = ((cacheEntries ?: 0).toFloat() / 500f).coerceIn(0f, 1f)
    HomeTile(title = "DNS", action = "清空", onAction = onClearDns, onClick = onOpenDns, modifier = modifier) {
        Figure(counts.dns.toString(), "次查询")
        UsageBar(
            fraction = if (cacheEntries != null && cacheEntries > 0) cacheFill.coerceAtLeast(0.06f) else 0f,
            color = telemetry.dns,
        )
        TileNote(cacheEntries?.let { "缓存 $it 条" } ?: "最近的查询记录")
    }
}

@Composable
private fun TileNote(text: String) = Text(
    text = text,
    style = MaterialTheme.typography.labelSmall,
    color = MaterialTheme.colorScheme.onSurfaceVariant,
    maxLines = 1,
    overflow = TextOverflow.Ellipsis,
)

@Composable
private fun TailscaleCard(overview: TailscaleOverview?, onClick: () -> Unit, modifier: Modifier = Modifier) {
    val telemetry = MaterialTheme.telemetryColors
    val enabled = overview?.config?.enable == true
    val st = overview?.status
    val (subtitle, badge, tone) = if (!enabled || st == null) {
        Triple(
            "内置组网，可与代理 VPN 共存",
            "未开启",
            MaterialTheme.colorScheme.onSurfaceVariant,
        )
    } else {
        val summary = when (st.state) {
            TailscaleState.RUNNING -> listOfNotNull(
                st.ipv4,
                st.tailnetName.takeIf { it.isNotBlank() },
                if (st.peers.isNotEmpty()) "${st.onlinePeersCount}/${st.peers.size} 在线" else null,
            ).joinToString("  ").ifBlank { "已连接" }
            TailscaleState.NEEDS_LOGIN -> "需要浏览器登录授权"
            TailscaleState.NEEDS_APPROVAL -> "等待管理员批准"
            TailscaleState.FAILED -> st.error.ifBlank { "连接失败" }
            else -> st.state.label
        }
        val stateTone = when (st.state) {
            TailscaleState.RUNNING -> telemetry.healthy
            TailscaleState.STARTING, TailscaleState.STOPPED -> MaterialTheme.colorScheme.onSurfaceVariant
            TailscaleState.NEEDS_LOGIN, TailscaleState.NEEDS_APPROVAL -> telemetry.caution
            TailscaleState.FAILED -> telemetry.critical
        }
        Triple(summary, st.state.label, stateTone)
    }
    HomeCard(modifier = modifier, onClick = onClick) {
        Row(
            modifier = Modifier.fillMaxWidth().padding(start = 16.dp, end = 12.dp, top = 14.dp, bottom = 14.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            Column(modifier = Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(2.dp)) {
                Text("Tailscale", style = MaterialTheme.typography.titleSmall)
                Text(
                    text = subtitle,
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                )
            }
            Spacer(Modifier.width(12.dp))
            Row(
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(6.dp),
                modifier = Modifier
                    .clip(CircleShape)
                    .background(tone.copy(alpha = SurgeAlpha.Tint))
                    .padding(horizontal = 10.dp, vertical = 4.dp),
            ) {
                Box(Modifier.size(6.dp).background(tone, CircleShape))
                Text(badge, style = MaterialTheme.typography.labelMedium, fontWeight = FontWeight.SemiBold, color = tone)
            }
            Spacer(Modifier.width(4.dp))
            SurgeChevron()
        }
    }
}

/** Animated 3-segment proportional ribbon (`flow` Proxy / `direct` Direct / `critical` Reject). */
@Composable
private fun PolicyShareCard(
    policyStatsFlow: StateFlow<PolicyStatsSnapshot>,
    stormMatcherRules: StormMatcherRules,
    perAppConfig: PerAppConfig,
    onClick: () -> Unit,
    modifier: Modifier = Modifier,
) {
    val stats by policyStatsFlow.collectAsStateWithLifecycle()
    val telemetry = MaterialTheme.telemetryColors
    val reducedMotion = LocalReducedMotion.current
    val stormMatcher = remember(stormMatcherRules, perAppConfig) {
        StormRuleMatcher.from(stormMatcherRules, perAppConfig)
    }
    val visibleStorms = remember(stats.storms, stormMatcher) { stormMatcher.visibleRejectStorms(stats) }
    val activeStorm = visibleStorms.firstOrNull { it.severity == "high" || it.severity == "medium" }

    val total = stats.totalHits.coerceAtLeast(1L).toFloat()
    val targetProxy = if (stats.totalHits > 0L) stats.proxyHits / total else 0f
    val targetDirect = if (stats.totalHits > 0L) stats.directHits / total else 0f
    val targetReject = if (stats.totalHits > 0L) stats.rejectHits / total else 0f

    val spec = if (reducedMotion) tween<Float>(0) else tween(SurgeMotion.StandardMs, easing = SurgeMotion.SnappyOutCurve)
    val animProxy = animateFloatAsState(targetProxy, spec, label = "shareProxy")
    val animDirect = animateFloatAsState(targetDirect, spec, label = "shareDirect")
    val animReject = animateFloatAsState(targetReject, spec, label = "shareReject")
    val trackColor = MaterialTheme.colorScheme.surfaceContainerHighest

    HomeCard(modifier = modifier, onClick = onClick) {
        Column(
            modifier = Modifier.fillMaxWidth().padding(16.dp),
            verticalArrangement = Arrangement.spacedBy(12.dp),
        ) {
            Row(modifier = Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
                Text("策略命中", style = MaterialTheme.typography.titleSmall)
                SurgeChevron()
                Spacer(Modifier.weight(1f))
                when {
                    activeStorm != null -> MiniTag("REJECT 风暴 ${activeStorm.recentMinuteHits}/分", telemetry.critical)
                    visibleStorms.isNotEmpty() && stats.rejectPeakPerMinute >= 30 ->
                        ShareNote("REJECT 峰值 ${stats.rejectPeakPerMinute}/分", telemetry.caution)
                    stats.totalHits > 0L ->
                        ShareNote("累计 ${formatCompactCount(stats.totalHits)} 次", MaterialTheme.colorScheme.onSurfaceVariant)
                }
            }

            // Single draw-phase proportional ribbon with animated shares and 2dp gaps.
            Canvas(
                modifier = Modifier
                    .fillMaxWidth()
                    .height(10.dp)
                    .clip(CircleShape),
            ) {
                val radius = CornerRadius(size.height / 2f, size.height / 2f)
                drawRoundRect(color = trackColor, cornerRadius = radius)
                val p = animProxy.value
                val d = animDirect.value
                val r = animReject.value
                val sum = p + d + r
                if (sum > 0.001f) {
                    val gap = 2.dp.toPx()
                    val activeSegments = (if (p > 0.001f) 1 else 0) + (if (d > 0.001f) 1 else 0) + (if (r > 0.001f) 1 else 0)
                    val usableW = (size.width - gap * (activeSegments - 1).coerceAtLeast(0)).coerceAtLeast(0f)
                    var cursor = 0f
                    fun drawSeg(frac: Float, color: Color) {
                        if (frac <= 0.001f) return
                        val w = (usableW * (frac / sum)).coerceAtLeast(4.dp.toPx()).coerceAtMost(size.width - cursor)
                        if (w > 0f) {
                            drawRect(color = color, topLeft = Offset(cursor, 0f), size = Size(w, size.height))
                            cursor += w + gap
                        }
                    }
                    drawSeg(p, telemetry.flow)
                    drawSeg(d, telemetry.direct)
                    drawSeg(r, telemetry.critical)
                }
            }

            Row(modifier = Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(12.dp)) {
                ShareLegend("代理", stats.proxyHits, telemetry.flow, Modifier.weight(1f))
                ShareLegend("直连", stats.directHits, telemetry.direct, Modifier.weight(1f))
                ShareLegend("拒绝", stats.rejectHits, telemetry.critical, Modifier.weight(1f))
            }
        }
    }
}

@Composable
private fun ShareNote(text: String, color: Color) =
    Text(text, style = MaterialTheme.typography.labelSmall, color = color, maxLines = 1)

@Composable
private fun ShareLegend(label: String, hits: Long, color: Color, modifier: Modifier = Modifier) {
    Row(
        modifier = modifier,
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(6.dp),
    ) {
        Box(Modifier.size(8.dp).background(color, CircleShape))
        Text(label, style = MaterialTheme.typography.labelMedium, color = MaterialTheme.colorScheme.onSurfaceVariant)
        Text(formatCompactCount(hits), style = MaterialTheme.typography.titleSmall, maxLines = 1)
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

@Composable
private fun HomeLayoutEditorSheet(
    layout: HomeCardLayout,
    onMoveUp: (HomeCardId) -> Unit,
    onMoveDown: (HomeCardId) -> Unit,
    onToggleVisible: (HomeCardId, Boolean) -> Unit,
    onReset: () -> Unit,
    onDismiss: () -> Unit,
) {
    val haptics = LocalHapticFeedback.current
    // Bottom space stays inside the scroll so the last card's shadow is not clipped.
    ConcordSheet(
        title = "编辑首页",
        onDismiss = onDismiss,
        skipPartiallyExpanded = true,
        bottomPadding = 0.dp,
    ) {
        Column(
            modifier = Modifier
                .fillMaxWidth()
                .verticalScroll(rememberScrollState())
                .padding(start = 16.dp, end = 16.dp, bottom = 24.dp),
            verticalArrangement = Arrangement.spacedBy(16.dp),
        ) {
            SurgeInsetGroup(
                footer = "出站模式、释放内存、DNS 与 Tailscale 仅在首页提供入口；隐藏后可随时在此重新显示。",
            ) {
                layout.items.forEachIndexed { index, item ->
                    HomeCardEditRow(
                        item = item,
                        canMoveUp = index > 0,
                        canMoveDown = index < layout.items.lastIndex,
                        onMoveUp = {
                            haptics.tick()
                            onMoveUp(item.card)
                        },
                        onMoveDown = {
                            haptics.tick()
                            onMoveDown(item.card)
                        },
                        onToggleVisible = { visible -> onToggleVisible(item.card, visible) },
                    )
                    if (index < layout.items.lastIndex) {
                        SurgeIndentedDivider(start = 16.dp, end = 16.dp)
                    }
                }
            }

            SurgeInsetGroup {
                SurgeFormActionRow(
                    label = "恢复默认",
                    enabled = !layout.isDefault,
                    onClick = {
                        haptics.tick()
                        onReset()
                    },
                )
            }
        }
    }
}

@Composable
private fun HomeCardEditRow(
    item: HomeCardItem,
    canMoveUp: Boolean,
    canMoveDown: Boolean,
    onMoveUp: () -> Unit,
    onMoveDown: () -> Unit,
    onToggleVisible: (Boolean) -> Unit,
) {
    val titleColor = if (item.visible) {
        MaterialTheme.colorScheme.onSurface
    } else {
        MaterialTheme.colorScheme.onSurfaceVariant
    }
    Row(
        modifier = Modifier
            .fillMaxWidth()
            .heightIn(min = 56.dp)
            .padding(start = 16.dp, end = 12.dp, top = 6.dp, bottom = 6.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Column(
            modifier = Modifier
                .weight(1f)
                .padding(end = 4.dp),
        ) {
            Text(
                text = item.card.label,
                style = MaterialTheme.typography.bodyLarge,
                color = titleColor,
                maxLines = 2,
                overflow = TextOverflow.Ellipsis,
            )
            item.card.subtitle?.let { subtitle ->
                Text(
                    text = subtitle,
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                    maxLines = 2,
                    overflow = TextOverflow.Ellipsis,
                )
            }
        }
        IconButton(
            onClick = onMoveUp,
            enabled = canMoveUp,
            modifier = Modifier.size(48.dp),
        ) {
            Icon(
                imageVector = Icons.Outlined.ArrowUpward,
                contentDescription = "上移 ${item.card.label}",
                tint = if (canMoveUp) {
                    MaterialTheme.colorScheme.onSurfaceVariant
                } else {
                    MaterialTheme.colorScheme.onSurfaceVariant.copy(alpha = 0.24f)
                },
                modifier = Modifier.size(18.dp),
            )
        }
        IconButton(
            onClick = onMoveDown,
            enabled = canMoveDown,
            modifier = Modifier.size(48.dp),
        ) {
            Icon(
                imageVector = Icons.Outlined.ArrowDownward,
                contentDescription = "下移 ${item.card.label}",
                tint = if (canMoveDown) {
                    MaterialTheme.colorScheme.onSurfaceVariant
                } else {
                    MaterialTheme.colorScheme.onSurfaceVariant.copy(alpha = 0.24f)
                },
                modifier = Modifier.size(18.dp),
            )
        }
        Spacer(Modifier.width(4.dp))
        SurgeSwitch(
            checked = item.visible,
            onCheckedChange = onToggleVisible,
            modifier = Modifier.semantics { contentDescription = "显示${item.card.label}" },
        )
    }
}
