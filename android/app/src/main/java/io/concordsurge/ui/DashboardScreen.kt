package io.concordsurge.ui

import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.IntrinsicSize
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxHeight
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
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.material3.minimumInteractiveComponentSize
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalHapticFeedback
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.SpanStyle
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.buildAnnotatedString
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
import io.concordsurge.ui.stats.StormRuleMatcher
import io.concordsurge.ui.stats.formatCompactCount
import io.concordsurge.ui.theme.ConcordShapes
import io.concordsurge.ui.theme.SurgeHaptics.tick
import io.concordsurge.ui.theme.SurgeInteraction
import io.concordsurge.ui.theme.extraColors
import io.concordsurge.ui.theme.surgeFloat
import kotlinx.coroutines.flow.StateFlow

/**
 * Home: the sea window first ([TideHero]), then the totals and the outbound mode directly on the
 * canvas, then the few cards that lead somewhere.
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

    @Composable
    fun HomeCardSlot(card: HomeCardId, modifier: Modifier = Modifier) {
        when (card) {
            HomeCardId.TOTALS -> HomeTotals(
                trafficFlow = traffic,
                countsFlow = counts,
                onOpenRequests = { onJumpToTab(AppTab.REQUESTS) },
                // --- Package B ---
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

    Box(modifier = Modifier.fillMaxSize().background(MaterialTheme.colorScheme.background)) {
        LazyColumn(
            modifier = Modifier.fillMaxSize(),
            contentPadding = PaddingValues(start = 16.dp, end = 16.dp, top = 8.dp, bottom = ListBottomPadding),
            verticalArrangement = Arrangement.spacedBy(16.dp),
        ) {
            item(key = "header") {
                HomeHeader(profile = state.status.profileName, onOpenProfiles = onOpenProfilesManager)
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

            item(key = "tide") {
                TideHero(
                    status = state.status,
                    connected = state.ipcConnected,
                    trafficFlow = traffic,
                    historyFlow = trafficHistory,
                    onToggleVpn = onToggleVpn,
                    onOpenRequests = { onJumpToTab(AppTab.REQUESTS) },
                )
            }

            cardRows.forEach { row ->
                when (row) {
                    is HomeCardRow.Pair -> item(key = "pair_${row.first.id}_${row.second.id}") {
                        Row(
                            modifier = Modifier.fillMaxWidth().height(IntrinsicSize.Min),
                            horizontalArrangement = Arrangement.spacedBy(12.dp),
                        ) {
                            HomeCardSlot(row.first, Modifier.weight(1f).fillMaxHeight())
                            HomeCardSlot(row.second, Modifier.weight(1f).fillMaxHeight())
                        }
                    }

                    is HomeCardRow.Full -> item(key = "card_${row.card.id}") {
                        HomeCardSlot(row.card, Modifier.fillMaxWidth())
                    }
                }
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

            item(key = "edit_home") {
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

/** The mark and the name on the left; the profile in force, which opens the profiles, on the right. */
@Composable
private fun HomeHeader(profile: String, onOpenProfiles: () -> Unit) {
    val interaction = remember { MutableInteractionSource() }
    Row(
        modifier = Modifier.fillMaxWidth().padding(start = 4.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        WaveMark(color = MaterialTheme.colorScheme.secondary, modifier = Modifier.size(28.dp))
        Spacer(Modifier.width(8.dp))
        Text(text = "Surge", style = MaterialTheme.typography.headlineMedium, maxLines = 1)
        Spacer(Modifier.weight(1f).widthIn(min = 16.dp))
        Row(
            modifier = Modifier
                .minimumInteractiveComponentSize()
                .pressScale(interaction, pressedScale = SurgeInteraction.ScalePill)
                .clip(CircleShape)
                .clickable(
                    interactionSource = interaction,
                    indication = null,
                    role = Role.Button,
                    onClickLabel = "切换配置",
                    onClick = onOpenProfiles,
                )
                .heightIn(min = 36.dp)
                .padding(start = 12.dp, end = 4.dp),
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
                modifier = Modifier.size(18.dp),
            )
        }
    }
}

/** Plain card of the home screen: tone lifts it off the canvas, and a soft shadow lets it float. */
@Composable
private fun HomeCard(modifier: Modifier = Modifier, onClick: (() -> Unit)? = null, content: @Composable () -> Unit) {
    val interaction = remember { MutableInteractionSource() }
    Box(
        modifier = modifier
            .fillMaxWidth()
            .then(if (onClick != null) Modifier.pressScale(interaction, pressedScale = SurgeInteraction.ScaleWideCard) else Modifier)
            .surgeFloat(ConcordShapes.card)
            .clip(ConcordShapes.card)
            .background(MaterialTheme.colorScheme.surfaceContainer)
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

/** One Text, so that the small unit shares the baseline of the value. */
@Composable
private fun Figure(value: String, unit: String = "", style: TextStyle = MaterialTheme.typography.titleLarge) {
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
        maxLines = 1,
        overflow = TextOverflow.Ellipsis,
    )
}

/** What has gone through since the start, without a card around it. */
@Composable
private fun HomeTotals(
    trafficFlow: StateFlow<TrafficSnapshot>,
    countsFlow: StateFlow<ActivityCounts>,
    onOpenRequests: () -> Unit,
    // --- Package B ---
    onOpenTrafficStats: () -> Unit,
    modifier: Modifier = Modifier,
) {
    val traffic by trafficFlow.collectAsStateWithLifecycle()
    val counts by countsFlow.collectAsStateWithLifecycle()
    val (volume, volumeUnit) = Formatters.formatBytesParts(traffic.totalUp + traffic.totalDown)
    Row(
        modifier = modifier
            .fillMaxWidth()
            .padding(horizontal = 4.dp, vertical = 4.dp),
        horizontalArrangement = Arrangement.spacedBy(12.dp),
    ) {
        Total(
            label = "请求",
            value = counts.requests.toString(),
            unit = "",
            modifier = Modifier
                .weight(1f)
                .clip(ConcordShapes.tile)
                .clickable(onClickLabel = "查看请求", onClick = onOpenRequests),
        )
        Total(
            label = "连接",
            value = counts.active.toString(),
            unit = "",
            modifier = Modifier
                .weight(1f)
                .clip(ConcordShapes.tile)
                .clickable(onClickLabel = "查看请求", onClick = onOpenRequests),
        )
        // --- Package B ---
        Total(
            label = "流量",
            value = volume,
            unit = volumeUnit,
            modifier = Modifier
                .weight(1f)
                .clip(ConcordShapes.tile)
                .clickable(onClickLabel = "查看流量统计", onClick = onOpenTrafficStats),
        )
    }
}

@Composable
private fun Total(label: String, value: String, unit: String, modifier: Modifier) {
    Column(modifier) {
        Text(label, style = MaterialTheme.typography.labelMedium, color = MaterialTheme.colorScheme.onSurfaceVariant)
        Figure(value, unit)
    }
}

/** The outbound mode, one tap away, and under it the two quiet facts about the local side. */
@Composable
private fun HomeOutbound(state: MainUiState, onSelectMode: (ProxyMode) -> Unit, modifier: Modifier = Modifier) {
    val localPort = extractRunningLocalAddress(state.status.engine.listeners).ifBlank { "未开启" }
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
            horizontalArrangement = Arrangement.spacedBy(12.dp),
        ) {
            Text(
                text = "本地端口 $localPort",
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
                modifier = Modifier.weight(1f),
            )
            Text(
                text = if (state.mitmConfig.enable) "MITM 已启用" else "MITM 未启用",
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
                maxLines = 1,
            )
        }
    }
}

/** Label and its one action on top, then the figure, then a line of context. */
@Composable
private fun HomeTile(
    title: String,
    action: String,
    onAction: () -> Unit,
    modifier: Modifier = Modifier,
    onClick: (() -> Unit)? = null,
    content: @Composable () -> Unit,
) {
    HomeCard(modifier = modifier, onClick = onClick) {
        Column(modifier = Modifier.fillMaxWidth().padding(start = 16.dp, end = 12.dp, top = 6.dp, bottom = 16.dp)) {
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
private fun MemoryTile(flow: StateFlow<MemoryUsage>, onRelease: () -> Unit, modifier: Modifier = Modifier) {
    val usage by flow.collectAsStateWithLifecycle()
    HomeTile(title = "内存", action = "释放", onAction = onRelease, modifier = modifier) {
        val (value, unit) = Formatters.splitValueUnit(Formatters.formatKbAsMb(usage.core.corePssKb))
        Figure(value, unit)
        TileNote(
            buildString {
                append("界面 ${Formatters.formatKbAsMb(usage.appPssKb)}")
                usage.core.tailscaleGoBytes?.takeIf { it > 0L }?.let { append("，TS ${Formatters.formatBytes(it)}") }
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
    HomeTile(title = "DNS", action = "清空", onAction = onClearDns, onClick = onOpenDns, modifier = modifier) {
        Figure(counts.dns.toString(), "次查询")
        TileNote(usage.core.dnsCacheEntries?.let { "缓存 $it 条" } ?: "最近的查询记录")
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
            TailscaleState.RUNNING -> MaterialTheme.colorScheme.secondary
            TailscaleState.STARTING, TailscaleState.STOPPED -> MaterialTheme.colorScheme.onSurfaceVariant
            TailscaleState.NEEDS_LOGIN, TailscaleState.NEEDS_APPROVAL -> MaterialTheme.colorScheme.tertiary
            TailscaleState.FAILED -> MaterialTheme.colorScheme.error
        }
        Triple(summary, st.state.label, stateTone)
    }
    HomeCard(modifier = modifier, onClick = onClick) {
        Row(
            modifier = Modifier.fillMaxWidth().padding(start = 16.dp, end = 12.dp, top = 14.dp, bottom = 14.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            Column(modifier = Modifier.weight(1f)) {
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
            Text(badge, style = MaterialTheme.typography.labelLarge, color = tone)
            SurgeChevron()
        }
    }
}

/** How the traffic was divided: one bar, three shares, and what needs attention beside the title. */
@Composable
private fun PolicyShareCard(
    policyStatsFlow: StateFlow<PolicyStatsSnapshot>,
    stormMatcherRules: StormMatcherRules,
    perAppConfig: PerAppConfig,
    onClick: () -> Unit,
    modifier: Modifier = Modifier,
) {
    val stats by policyStatsFlow.collectAsStateWithLifecycle()
    val stormMatcher = remember(stormMatcherRules, perAppConfig) {
        StormRuleMatcher.from(stormMatcherRules, perAppConfig)
    }
    val visibleStorms = remember(stats.storms, stormMatcher) { stormMatcher.visibleRejectStorms(stats) }
    val activeStorm = visibleStorms.firstOrNull { it.severity == "high" || it.severity == "medium" }
    val shares = listOf(
        Triple("代理", stats.proxyHits, MaterialTheme.colorScheme.secondary),
        Triple("直连", stats.directHits, MaterialTheme.extraColors.direct),
        Triple("拒绝", stats.rejectHits, MaterialTheme.colorScheme.error),
    )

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
                    activeStorm != null -> MiniTag("REJECT 风暴 ${activeStorm.recentMinuteHits}/分", MaterialTheme.colorScheme.error)
                    visibleStorms.isNotEmpty() && stats.rejectPeakPerMinute >= 30 ->
                        ShareNote("REJECT 峰值 ${stats.rejectPeakPerMinute}/分", MaterialTheme.colorScheme.tertiary)
                    stats.totalHits > 0L ->
                        ShareNote("累计 ${formatCompactCount(stats.totalHits)} 次", MaterialTheme.colorScheme.onSurfaceVariant)
                }
            }
            if (stats.totalHits > 0L) {
                Row(
                    modifier = Modifier.fillMaxWidth().height(10.dp).clip(ConcordShapes.tag),
                    horizontalArrangement = Arrangement.spacedBy(2.dp),
                ) {
                    shares.filter { it.second > 0L }.forEach { (_, hits, color) ->
                        // A sliver of a share still has to be visible.
                        val weight = (hits.toFloat() / stats.totalHits).coerceAtLeast(0.02f)
                        Box(Modifier.weight(weight).fillMaxHeight().background(color))
                    }
                }
            }
            Row(modifier = Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(12.dp)) {
                shares.forEach { (label, hits, color) -> ShareLegend(label, hits, color, Modifier.weight(1f)) }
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
