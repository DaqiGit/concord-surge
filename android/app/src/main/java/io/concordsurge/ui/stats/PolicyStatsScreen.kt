package io.concordsurge.ui.stats

import androidx.compose.animation.AnimatedContent
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.core.tween
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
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
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.outlined.Rule
import androidx.compose.material.icons.outlined.Apps
import androidx.compose.material.icons.outlined.BarChart
import androidx.compose.material.icons.outlined.Block
import androidx.compose.material.icons.outlined.Bolt
import androidx.compose.material.icons.outlined.Dns
import androidx.compose.material.icons.outlined.Hub
import androidx.compose.material.icons.outlined.Info
import androidx.compose.material.icons.outlined.Language
import androidx.compose.material.icons.outlined.NearMe
import androidx.compose.material.icons.outlined.RestartAlt
import androidx.compose.material.icons.outlined.Shield
import androidx.compose.material.icons.outlined.WarningAmber
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.compositeOver
import androidx.compose.ui.platform.LocalHapticFeedback
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import io.concordsurge.data.AppInfoCache
import io.concordsurge.data.AppVisualInfo
import io.concordsurge.shared.model.DnsStormTarget
import io.concordsurge.shared.model.HitTargetItem
import io.concordsurge.shared.model.PerAppConfig
import io.concordsurge.shared.model.PolicyCategory
import io.concordsurge.shared.model.PolicyHitItem
import io.concordsurge.shared.model.PolicyStatsSnapshot
import io.concordsurge.shared.model.RequestFilterMode
import io.concordsurge.shared.model.RulesOverview
import io.concordsurge.shared.model.StormAlert
import io.concordsurge.ui.ConcordSheet
import io.concordsurge.ui.ConfirmDialog
import io.concordsurge.ui.EmptyState
import io.concordsurge.ui.Formatters
import io.concordsurge.ui.ListBottomPadding
import io.concordsurge.ui.SurgeChevron
import io.concordsurge.ui.SurgeCircleButton
import io.concordsurge.ui.SurgeFilterPill
import io.concordsurge.ui.SurgeFootnote
import io.concordsurge.ui.SurgeIndentedDivider
import io.concordsurge.ui.SurgeInsetGroup
import io.concordsurge.ui.SurgePillButton
import io.concordsurge.ui.SurgePillSegments
import io.concordsurge.ui.SurgeQuietAction
import io.concordsurge.ui.SurgeSecondaryPage
import io.concordsurge.ui.SurgeSectionLabel
import io.concordsurge.ui.SurgeTonalAction
import io.concordsurge.ui.pressScale
import io.concordsurge.ui.rules.QuickAddRuleSheet
import io.concordsurge.ui.rules.QuickRuleTargetContext
import io.concordsurge.ui.surgeGroupedRow
import io.concordsurge.ui.theme.ConcordShapes
import io.concordsurge.ui.theme.LocalReducedMotion
import io.concordsurge.ui.theme.SurgeAlpha
import io.concordsurge.ui.theme.SurgeHaptics.tick
import io.concordsurge.ui.theme.SurgeMotion
import io.concordsurge.ui.theme.surgeFloat
import io.concordsurge.ui.theme.surgeSpecularRim
import io.concordsurge.ui.theme.telemetryColors
import kotlinx.coroutines.flow.StateFlow
import java.util.Locale

private enum class StatsTab(val label: String) {
    EXIT("最终策略"),
    GROUPS("策略组"),
    STORMS("风暴排查"),
}

private enum class StormScope(val label: String) {
    REJECT_ONLY("仅看 REJECT"),
    ALL("全部高频"),
    DNS_STORM("DNS 刷屏"),
}

@Composable
fun PolicyStatsScreen(
    statsFlow: StateFlow<PolicyStatsSnapshot>,
    appInfoCache: AppInfoCache,
    availableTargets: List<String>,
    rulesOverview: RulesOverview = RulesOverview(),
    perAppConfig: PerAppConfig = PerAppConfig(),
    mitmEnabled: Boolean,
    onBack: () -> Unit,
    onResetStats: () -> Unit,
    onInspectRequests: (query: String, filterMode: RequestFilterMode) -> Unit,
    onAddPermanentRule: (String) -> Unit,
    onAddTemporaryRule: (String) -> Unit,
    onBypassApp: (String) -> Unit,
) {
    val stats by statsFlow.collectAsStateWithLifecycle()
    var tab by rememberSaveable { mutableStateOf(StatsTab.EXIT) }
    var stormScope by rememberSaveable { mutableStateOf(StormScope.REJECT_ONLY) }
    var selectedPolicy by remember { mutableStateOf<PolicyHitItem?>(null) }
    var quickRuleTarget by remember { mutableStateOf<QuickRuleTargetContext?>(null) }
    var resetConfirm by remember { mutableStateOf(false) }
    var guideSheet by remember { mutableStateOf(false) }
    val haptics = LocalHapticFeedback.current
    val reducedMotion = LocalReducedMotion.current

    val stormMatcher = remember(rulesOverview.yamlRules, rulesOverview.temporaryRules, perAppConfig) {
        StormRuleMatcher.from(rulesOverview, perAppConfig)
    }
    val visibleStorms = remember(stats.storms, stormMatcher) {
        stormMatcher.visibleRejectStorms(stats)
    }
    val visibleDnsDomains = remember(stats.hotDnsDomains, stormMatcher) {
        stormMatcher.visibleHotDnsDomains(stats)
    }
    val showDnsStormBanner = remember(stats, stormMatcher) {
        stormMatcher.hasVisibleDnsStorm(stats)
    }

    val stormHosts = remember(stats, stormScope, stormMatcher) {
        if (stormScope == StormScope.REJECT_ONLY) {
            stormMatcher.visibleHotRejectTargets(stats)
        } else {
            aggregateTargets(stats.exitPolicies.flatMap { p -> p.topHosts.map { it.copy(policy = p.name) } })
        }
    }
    val stormApps = remember(stats, stormScope, stormMatcher) {
        if (stormScope == StormScope.REJECT_ONLY) {
            stormMatcher.visibleHotRejectApps(stats)
        } else {
            aggregateTargets(stats.exitPolicies.flatMap { p -> p.topApps.map { it.copy(policy = p.name) } })
        }
    }

    val sinceText = remember(stats.sinceMs) {
        if (stats.sinceMs > 0L) Formatters.formatClock(stats.sinceMs) else ""
    }

    SurgeSecondaryPage(
        title = "策略使用统计",
        subtitle = if (stats.totalHits > 0L && sinceText.isNotEmpty()) {
            "累计 ${formatCompactCount(stats.totalHits)} 次 · 自 $sinceText 起"
        } else {
            "实时监控各策略命中次数与 REJECT 风暴"
        },
        onBack = onBack,
        actions = {
            SurgeCircleButton(
                icon = Icons.Outlined.Info,
                contentDescription = "防风暴建议",
                onClick = { guideSheet = true },
            )
            Spacer(Modifier.width(4.dp))
            SurgeCircleButton(
                icon = Icons.Outlined.RestartAlt,
                contentDescription = "重置计数",
                enabled = stats.totalHits > 0L || stats.dnsTotalHits > 0L,
                onClick = { resetConfirm = true },
            )
        },
    ) { padding ->
        Column(
            modifier = Modifier
                .fillMaxSize()
                .padding(padding),
        ) {
            SurgePillSegments(
                options = StatsTab.entries,
                selected = tab,
                label = StatsTab::label,
                modifier = Modifier.padding(start = 16.dp, end = 16.dp, bottom = 8.dp),
                onSelect = {
                    haptics.tick()
                    tab = it
                },
            )

            AnimatedContent(
                targetState = tab,
                transitionSpec = {
                    if (reducedMotion) SurgeMotion.reducedFade() else SurgeMotion.sectionCrossfade()
                },
                label = "policyStatsTab",
                modifier = Modifier.weight(1f),
            ) { activeTab ->
                LazyColumn(
                    modifier = Modifier.fillMaxSize(),
                    contentPadding = PaddingValues(start = 16.dp, end = 16.dp, top = 8.dp, bottom = ListBottomPadding),
                ) {
                    if (visibleStorms.isNotEmpty()) {
                        item(key = "storm_banner", contentType = "storm_banner") {
                            val alert = visibleStorms.first()
                            StormAlertCard(
                                alert = alert,
                                appInfoCache = appInfoCache,
                                onViewRejectRequests = { onInspectRequests("", RequestFilterMode.REJECT) },
                                onQuickRule = {
                                    quickRuleTarget = QuickRuleTargetContext(
                                        host = alert.topHost,
                                        process = alert.topApp,
                                        suggestedPolicy = "REJECT-DROP",
                                    )
                                },
                                onOpenGuide = { guideSheet = true },
                            )
                            Spacer(Modifier.height(16.dp))
                        }
                    }

                    if (showDnsStormBanner) {
                        item(key = "dns_storm_banner", contentType = "dns_storm_banner") {
                            val topDns = visibleDnsDomains.firstOrNull()
                            DnsStormAlertCard(
                                stats = stats,
                                topDomain = topDns,
                                onViewDnsTab = {
                                    tab = StatsTab.STORMS
                                    stormScope = StormScope.DNS_STORM
                                },
                                onQuickRule = topDns?.let { d ->
                                    {
                                        quickRuleTarget = QuickRuleTargetContext(
                                            host = d.domain,
                                            suggestedPolicy = "REJECT-DROP",
                                        )
                                    }
                                },
                            )
                            Spacer(Modifier.height(16.dp))
                        }
                    }

                    if (activeTab != StatsTab.STORMS) {
                        item(key = "overview", contentType = "overview") {
                            OverviewDistributionCard(
                                stats = stats,
                                onClickReject = { onInspectRequests("", RequestFilterMode.REJECT) },
                            )
                            Spacer(Modifier.height(20.dp))
                        }
                    }

                    when (activeTab) {
                        StatsTab.EXIT -> {
                            if (stats.exitPolicies.isEmpty()) {
                                item(key = "empty_exit", contentType = "empty") {
                                    EmptyState(
                                        title = "暂无策略命中记录",
                                        summary = "启动 VPN 或本地代理后，这里会实时统计 REJECT、DIRECT 与每个节点的使用次数。",
                                        icon = Icons.Outlined.BarChart,
                                    )
                                }
                            } else {
                                val policies = stats.exitPolicies
                                val maxHits = policies.maxOf { it.hits }.coerceAtLeast(1L)
                                val totalHits = stats.totalHits.coerceAtLeast(1L)
                                item(key = "exit_header", contentType = "section_header") {
                                    SurgeSectionLabel("最终策略排行 (${policies.size})")
                                }
                                itemsIndexed(
                                    items = policies,
                                    key = { _, it -> "exit:${it.name}" },
                                    contentType = { _, _ -> "policy_hit_row" },
                                ) { idx, item ->
                                    val isFirst = idx == 0
                                    val isLast = idx == policies.lastIndex
                                    Column(Modifier.surgeGroupedRow(isFirst = isFirst, isLast = isLast)) {
                                        PolicyHitRow(
                                            item = item,
                                            totalHits = totalHits,
                                            maxHits = maxHits,
                                            onClick = { selectedPolicy = item },
                                        )
                                        if (!isLast) SurgeIndentedDivider(start = 52.dp, end = 16.dp)
                                    }
                                }
                                item(key = "exit_footer", contentType = "footnote") {
                                    SurgeFootnote("点击任意策略可查看命中它的 Top 域名与应用，排查高频请求来源。")
                                }
                            }
                        }

                        StatsTab.GROUPS -> {
                            if (stats.groupPolicies.isEmpty()) {
                                item(key = "empty_groups", contentType = "empty") {
                                    EmptyState(
                                        title = "暂无策略组命中记录",
                                        summary = "请求经过策略组（如 Proxy、AdBlock 等）转发时，会按策略组统计使用次数。",
                                        icon = Icons.Outlined.BarChart,
                                    )
                                }
                            } else {
                                val groups = stats.groupPolicies
                                val maxHits = groups.maxOf { it.hits }.coerceAtLeast(1L)
                                val totalHits = stats.totalHits.coerceAtLeast(1L)
                                item(key = "group_header", contentType = "section_header") {
                                    SurgeSectionLabel("策略组排行 (${groups.size})")
                                }
                                itemsIndexed(
                                    items = groups,
                                    key = { _, it -> "group:${it.name}" },
                                    contentType = { _, _ -> "policy_hit_row" },
                                ) { idx, item ->
                                    val isFirst = idx == 0
                                    val isLast = idx == groups.lastIndex
                                    Column(Modifier.surgeGroupedRow(isFirst = isFirst, isLast = isLast)) {
                                        PolicyHitRow(
                                            item = item,
                                            totalHits = totalHits,
                                            maxHits = maxHits,
                                            onClick = { selectedPolicy = item },
                                        )
                                        if (!isLast) SurgeIndentedDivider(start = 52.dp, end = 16.dp)
                                    }
                                }
                                item(key = "group_footer", contentType = "footnote") {
                                    SurgeFootnote("嵌套策略组会同时计入链路上经过的每个策略组。")
                                }
                            }
                        }

                        StatsTab.STORMS -> {
                            item(key = "storm_scope", contentType = "storm_scope") {
                                Row(
                                    horizontalArrangement = Arrangement.spacedBy(8.dp),
                                    modifier = Modifier.padding(bottom = 12.dp),
                                ) {
                                    StormScope.entries.forEach { scope ->
                                        SurgeFilterPill(
                                            text = scope.label,
                                            selected = stormScope == scope,
                                            onClick = {
                                                haptics.tick()
                                                stormScope = scope
                                            },
                                        )
                                    }
                                }
                            }

                            if (stormScope == StormScope.DNS_STORM) {
                                val dnsDomains = visibleDnsDomains.take(25)
                                if (dnsDomains.isEmpty()) {
                                    item(key = "empty_dns_storms", contentType = "empty") {
                                        EmptyState(
                                            title = "暂无高频 DNS 查询",
                                            summary = "当某个域名在 1 分钟内反复触发解析或大量 NXDOMAIN 失败时，会在这里置顶显示。",
                                            icon = Icons.Outlined.Dns,
                                        )
                                    }
                                } else {
                                    item(key = "dns_storm_header", contentType = "section_header") {
                                        SurgeSectionLabel("高频 DNS 域名 (${visibleDnsDomains.size}) · 累计 ${formatCompactCount(stats.dnsTotalHits)} 次")
                                    }
                                    itemsIndexed(
                                        items = dnsDomains,
                                        key = { _, it -> "dns_storm:${it.domain}" },
                                        contentType = { _, _ -> "dns_storm_row" },
                                    ) { idx, dns ->
                                        val isFirst = idx == 0
                                        val isLast = idx == dnsDomains.lastIndex
                                        Column(Modifier.surgeGroupedRow(isFirst = isFirst, isLast = isLast)) {
                                            DnsStormRow(
                                                target = dns,
                                                onClick = { onInspectRequests(dns.domain, RequestFilterMode.ALL) },
                                                onQuickRule = {
                                                    quickRuleTarget = QuickRuleTargetContext(
                                                        host = dns.domain,
                                                        suggestedPolicy = "REJECT-DROP",
                                                    )
                                                },
                                            )
                                            if (!isLast) SurgeIndentedDivider(start = 16.dp, end = 16.dp)
                                        }
                                    }
                                    item(key = "dns_storm_footer", contentType = "footnote") {
                                        SurgeFootnote(
                                            "近 1 分钟 ${stats.dnsRecentMinute}/分 · 峰值 ${stats.dnsPeakPerMinute}/分 · 失败 ${formatCompactCount(stats.dnsFailedHits)} 次。点右侧规则图标可一键创建规则。",
                                        )
                                    }
                                }
                            } else {
                                val shownApps = stormApps.take(15)
                                val shownHosts = stormHosts.take(25)

                                if (shownHosts.isEmpty() && shownApps.isEmpty()) {
                                    item(key = "empty_storms", contentType = "empty") {
                                        EmptyState(
                                            title = if (stormScope == StormScope.REJECT_ONLY) "暂无被 REJECT 的高频目标" else "暂无高频请求目标",
                                            summary = "当某个域名或 App 反复触发拦截并快速重试时，会按近 1 分钟频率置顶显示在这里。",
                                            icon = Icons.Outlined.Shield,
                                        )
                                    }
                                } else {
                                    if (shownApps.isNotEmpty()) {
                                        item(key = "hot_apps_header", contentType = "section_header") {
                                            SurgeSectionLabel(
                                                if (stormScope == StormScope.REJECT_ONLY) "触发 REJECT 最多应用" else "高频应用排行",
                                            )
                                        }
                                        itemsIndexed(
                                            items = shownApps,
                                            key = { _, it -> "hot_app:${it.key}" },
                                            contentType = { _, _ -> "target_app_row" },
                                        ) { idx, app ->
                                            val isFirst = idx == 0
                                            val isLast = idx == shownApps.lastIndex
                                            Column(Modifier.surgeGroupedRow(isFirst = isFirst, isLast = isLast)) {
                                                TargetHitRow(
                                                    target = app,
                                                    isApp = true,
                                                    appInfoCache = appInfoCache,
                                                    onClick = {
                                                        val mode = if (stormScope == StormScope.REJECT_ONLY) {
                                                            RequestFilterMode.REJECT
                                                        } else {
                                                            RequestFilterMode.ALL
                                                        }
                                                        onInspectRequests(app.key.removePrefix("uid:"), mode)
                                                    },
                                                    onQuickRule = {
                                                        quickRuleTarget = QuickRuleTargetContext(
                                                            process = app.key,
                                                            suggestedPolicy = "REJECT-DROP",
                                                        )
                                                    },
                                                )
                                                if (!isLast) SurgeIndentedDivider(start = 52.dp, end = 16.dp)
                                            }
                                        }
                                        item(key = "hot_apps_footer", contentType = "footnote") {
                                            SurgeFootnote("点击应用可直接跳转「最近请求」查看实时明细，或点右侧规则图标快速处理。")
                                            Spacer(Modifier.height(18.dp))
                                        }
                                    }

                                    if (shownHosts.isNotEmpty()) {
                                        item(key = "hot_hosts_header", contentType = "section_header") {
                                            SurgeSectionLabel(
                                                if (stormScope == StormScope.REJECT_ONLY) "触发 REJECT 最多域名" else "高频域名排行",
                                            )
                                        }
                                        itemsIndexed(
                                            items = shownHosts,
                                            key = { _, it -> "hot_host:${it.key}" },
                                            contentType = { _, _ -> "target_host_row" },
                                        ) { idx, host ->
                                            val isFirst = idx == 0
                                            val isLast = idx == shownHosts.lastIndex
                                            Column(Modifier.surgeGroupedRow(isFirst = isFirst, isLast = isLast)) {
                                                TargetHitRow(
                                                    target = host,
                                                    isApp = false,
                                                    appInfoCache = appInfoCache,
                                                    onClick = {
                                                        val mode = if (stormScope == StormScope.REJECT_ONLY) {
                                                            RequestFilterMode.REJECT
                                                        } else {
                                                            RequestFilterMode.ALL
                                                        }
                                                        onInspectRequests(host.key, mode)
                                                    },
                                                    onQuickRule = {
                                                        quickRuleTarget = QuickRuleTargetContext(
                                                            host = host.key,
                                                            suggestedPolicy = if (host.policy.equals("REJECT", true)) "REJECT-DROP" else "DIRECT",
                                                        )
                                                    },
                                                )
                                                if (!isLast) SurgeIndentedDivider(start = 16.dp, end = 16.dp)
                                            }
                                        }
                                        item(key = "hot_hosts_footer", contentType = "footnote") {
                                            SurgeFootnote("按近 1 分钟频率优先排序，其次按累计次数。频率持续 ≥ 20 次/分即为潜在请求风暴。")
                                        }
                                    }
                                }
                            }
                        }
                    }
                }
            }
        }
    }

    selectedPolicy?.let { chosen ->
        val liveItem = remember(stats, chosen.name, chosen.isGroup) {
            val pool = if (chosen.isGroup) stats.groupPolicies else stats.exitPolicies
            pool.firstOrNull { it.name == chosen.name } ?: chosen
        }
        PolicyDetailSheet(
            item = liveItem,
            appInfoCache = appInfoCache,
            onDismiss = { selectedPolicy = null },
            onInspectPolicy = {
                selectedPolicy = null
                val mode = when (liveItem.category) {
                    PolicyCategory.REJECT -> RequestFilterMode.REJECT
                    PolicyCategory.DIRECT -> RequestFilterMode.DIRECT
                    PolicyCategory.PROXY -> RequestFilterMode.ALL
                }
                val query = if (liveItem.name.equals("REJECT", true) || liveItem.name.equals("DIRECT", true)) {
                    ""
                } else {
                    liveItem.name
                }
                onInspectRequests(query, mode)
            },
            onInspectTarget = { query ->
                selectedPolicy = null
                val mode = if (liveItem.category == PolicyCategory.REJECT) {
                    RequestFilterMode.REJECT
                } else {
                    RequestFilterMode.ALL
                }
                onInspectRequests(query, mode)
            },
            onQuickRuleTarget = { ctx ->
                selectedPolicy = null
                quickRuleTarget = ctx
            },
        )
    }

    quickRuleTarget?.let { ctx ->
        QuickAddRuleSheet(
            target = ctx,
            availableTargets = availableTargets,
            mitmEnabled = mitmEnabled,
            onDismiss = { quickRuleTarget = null },
            onAddPermanentRule = onAddPermanentRule,
            onAddTemporaryRule = onAddTemporaryRule,
            onBypassApp = onBypassApp,
        )
    }

    if (resetConfirm) {
        ConfirmDialog(
            title = "重置策略使用统计？",
            text = "将清零所有策略命中次数、1 分钟频率峰值与风暴排行，不会影响代理运行和最近请求历史。",
            confirm = "重置",
            onDismiss = { resetConfirm = false },
            onConfirm = {
                resetConfirm = false
                onResetStats()
            },
        )
    }

    if (guideSheet) {
        StormDefenseGuideSheet(onDismiss = { guideSheet = false })
    }
}

@Composable
private fun StormAlertCard(
    alert: StormAlert,
    appInfoCache: AppInfoCache,
    onViewRejectRequests: () -> Unit,
    onQuickRule: () -> Unit,
    onOpenGuide: () -> Unit,
) {
    val telemetry = MaterialTheme.telemetryColors
    val active = alert.severity == "high" || alert.severity == "medium"
    val accent = if (alert.severity == "high") telemetry.critical else telemetry.caution
    val appInfo = rememberAppVisual(alert.topApp, appInfoCache)
    val shape = ConcordShapes.compact

    Column(
        modifier = Modifier
            .fillMaxWidth()
            .surgeFloat(shape)
            .clip(shape)
            .background(accent.copy(alpha = SurgeAlpha.Tint).compositeOver(MaterialTheme.colorScheme.background))
            .surgeSpecularRim(shape)
            .padding(16.dp),
        verticalArrangement = Arrangement.spacedBy(10.dp),
    ) {
        Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            Icon(
                imageVector = if (active) Icons.Outlined.Bolt else Icons.Outlined.WarningAmber,
                contentDescription = null,
                tint = accent,
                modifier = Modifier.size(20.dp),
            )
            Text(
                text = if (active) {
                    "检测到 ${alert.policy} 请求风暴"
                } else {
                    "近期出现过 ${alert.policy} 高频风暴"
                },
                style = MaterialTheme.typography.titleSmall,
                fontWeight = FontWeight.SemiBold,
                color = accent,
                modifier = Modifier.weight(1f),
            )
            Text(
                text = if (active) "${alert.recentMinuteHits} 次/分" else "峰值 ${alert.peakPerMinute}/分",
                style = MaterialTheme.typography.labelMedium,
                fontWeight = FontWeight.SemiBold,
                color = accent,
            )
        }

        val summary = buildString {
            if (!alert.topApp.isNullOrBlank()) {
                val appLabel = appInfo?.label ?: alert.topApp
                append("主要来源应用：$appLabel")
                if (alert.topAppRecentHits > 0) append("（近1分 ${alert.topAppRecentHits} 次）")
            }
            if (!alert.topHost.isNullOrBlank()) {
                if (isNotEmpty()) append("\n")
                append("高频域名：${alert.topHost}")
                if (alert.topHostRecentHits > 0) append("（近1分 ${alert.topHostRecentHits} 次）")
            }
            if (active && alert.peakPerMinute > alert.recentMinuteHits) {
                if (isNotEmpty()) append("\n")
                append("会话峰值：${alert.peakPerMinute} 次/分")
            }
        }
        if (summary.isNotEmpty()) {
            Text(
                text = summary,
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurface,
            )
        }

        Row(
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(8.dp),
        ) {
            SurgeTonalAction(text = "一键规则处理", accentDot = accent, onClick = onQuickRule)
            SurgeQuietAction(text = "查看请求", onClick = onViewRejectRequests)
            SurgeQuietAction(text = "建议", onClick = onOpenGuide)
        }
    }
}

@Composable
private fun DnsStormAlertCard(
    stats: PolicyStatsSnapshot,
    topDomain: DnsStormTarget?,
    onViewDnsTab: () -> Unit,
    onQuickRule: (() -> Unit)?,
) {
    val telemetry = MaterialTheme.telemetryColors
    val top = topDomain
    val accent = if (stats.dnsRecentMinute >= 120 || (top?.recentMinuteHits ?: 0) >= 60) {
        telemetry.critical
    } else {
        telemetry.caution
    }
    val shape = ConcordShapes.compact

    Column(
        modifier = Modifier
            .fillMaxWidth()
            .surgeFloat(shape)
            .clip(shape)
            .background(accent.copy(alpha = SurgeAlpha.Tint).compositeOver(MaterialTheme.colorScheme.background))
            .surgeSpecularRim(shape)
            .padding(16.dp),
        verticalArrangement = Arrangement.spacedBy(10.dp),
    ) {
        Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            Icon(
                imageVector = Icons.Outlined.Dns,
                contentDescription = null,
                tint = accent,
                modifier = Modifier.size(20.dp),
            )
            Text(
                text = "检测到 DNS 高频查询风暴",
                style = MaterialTheme.typography.titleSmall,
                fontWeight = FontWeight.SemiBold,
                color = accent,
                modifier = Modifier.weight(1f),
            )
            Text(
                text = "${stats.dnsRecentMinute} 次/分",
                style = MaterialTheme.typography.labelMedium,
                fontWeight = FontWeight.SemiBold,
                color = accent,
            )
        }

        val summary = buildString {
            if (top != null) {
                append("最频繁域名：${top.domain}（近1分 ${top.recentMinuteHits} 次")
                if (top.failedHits > 0L) append("，失败 ${formatCompactCount(top.failedHits)} 次")
                append("）")
            }
            if (stats.dnsFailedHits > 0L) {
                if (isNotEmpty()) append("\n")
                append("累计失败/NXDOMAIN：${formatCompactCount(stats.dnsFailedHits)} 次 · 峰值 ${stats.dnsPeakPerMinute}/分")
            }
        }
        if (summary.isNotEmpty()) {
            Text(
                text = summary,
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurface,
            )
        }

        Row(
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(8.dp),
        ) {
            if (onQuickRule != null) {
                SurgeTonalAction(text = "一键规则处理", accentDot = accent, onClick = onQuickRule)
                SurgeQuietAction(text = "查看 DNS 刷屏", onClick = onViewDnsTab)
            } else {
                SurgeTonalAction(text = "查看 DNS 刷屏", accentDot = accent, onClick = onViewDnsTab)
            }
        }
    }
}

@Composable
private fun OverviewDistributionCard(
    stats: PolicyStatsSnapshot,
    onClickReject: () -> Unit,
) {
    val telemetry = MaterialTheme.telemetryColors
    val reducedMotion = LocalReducedMotion.current
    val total = stats.totalHits.coerceAtLeast(1L)
    val proxyTarget = if (stats.totalHits > 0L) stats.proxyHits.toFloat() / total.toFloat() else 0f
    val directTarget = if (stats.totalHits > 0L) stats.directHits.toFloat() / total.toFloat() else 0f
    val rejectTarget = if (stats.totalHits > 0L) stats.rejectHits.toFloat() / total.toFloat() else 0f

    val animSpec = tween<Float>(
        durationMillis = if (reducedMotion) 0 else SurgeMotion.StandardMs,
        easing = SurgeMotion.SnappyOutCurve,
    )
    val proxyRatio by animateFloatAsState(proxyTarget, animSpec, label = "proxyShare")
    val directRatio by animateFloatAsState(directTarget, animSpec, label = "directShare")
    val rejectRatio by animateFloatAsState(rejectTarget, animSpec, label = "rejectShare")

    SurgeInsetGroup {
        Column(
            modifier = Modifier
                .fillMaxWidth()
                .padding(16.dp),
            verticalArrangement = Arrangement.spacedBy(12.dp),
        ) {
            Row(
                modifier = Modifier.fillMaxWidth(),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                Column(modifier = Modifier.weight(1f)) {
                    Text(
                        text = "累计请求",
                        style = MaterialTheme.typography.labelMedium,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                    Text(
                        text = formatFullCount(stats.totalHits),
                        style = MaterialTheme.typography.headlineMedium.copy(
                            fontWeight = FontWeight.SemiBold,
                        ),
                    )
                }

                val rejectHot = stats.rejectRecentMinute >= 20
                val pillColor = when {
                    stats.rejectRecentMinute >= 60 -> telemetry.critical
                    rejectHot -> telemetry.caution
                    else -> MaterialTheme.colorScheme.onSurfaceVariant
                }
                Surface(
                    onClick = onClickReject,
                    shape = CircleShape,
                    color = pillColor.copy(alpha = if (rejectHot) 0.16f else 0.10f),
                ) {
                    Row(
                        modifier = Modifier.padding(horizontal = 12.dp, vertical = 6.dp),
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(5.dp),
                    ) {
                        Box(Modifier.size(7.dp).background(pillColor, CircleShape))
                        Text(
                            text = if (stats.rejectPeakPerMinute > 0) {
                                "REJECT ${stats.rejectRecentMinute}/分 · 峰 ${stats.rejectPeakPerMinute}"
                            } else {
                                "REJECT ${stats.rejectRecentMinute}/分"
                            },
                            style = MaterialTheme.typography.labelMedium,
                            fontWeight = FontWeight.SemiBold,
                            color = pillColor,
                        )
                    }
                }
            }

            // Smooth animated proportional stacked bar
            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .height(8.dp)
                    .clip(CircleShape)
                    .background(MaterialTheme.colorScheme.surfaceContainerHighest),
                horizontalArrangement = Arrangement.spacedBy(2.dp),
            ) {
                if (stats.totalHits > 0L) {
                    if (proxyRatio > 0.001f) {
                        Box(
                            Modifier
                                .weight(proxyRatio.coerceAtLeast(0.015f))
                                .fillMaxHeight()
                                .background(telemetry.flow),
                        )
                    }
                    if (directRatio > 0.001f) {
                        Box(
                            Modifier
                                .weight(directRatio.coerceAtLeast(0.015f))
                                .fillMaxHeight()
                                .background(telemetry.direct),
                        )
                    }
                    if (rejectRatio > 0.001f) {
                        Box(
                            Modifier
                                .weight(rejectRatio.coerceAtLeast(0.015f))
                                .fillMaxHeight()
                                .background(telemetry.critical),
                        )
                    }
                }
            }

            Row(modifier = Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(10.dp)) {
                CategoryStatTile(
                    label = "代理",
                    count = stats.proxyHits,
                    pct = proxyTarget * 100f,
                    color = telemetry.flow,
                    modifier = Modifier.weight(1f),
                )
                CategoryStatTile(
                    label = "直连",
                    count = stats.directHits,
                    pct = directTarget * 100f,
                    color = telemetry.direct,
                    modifier = Modifier.weight(1f),
                )
                CategoryStatTile(
                    label = "拒绝",
                    count = stats.rejectHits,
                    pct = rejectTarget * 100f,
                    color = telemetry.critical,
                    modifier = Modifier.weight(1f),
                )
            }
        }
    }
}

@Composable
private fun CategoryStatTile(
    label: String,
    count: Long,
    pct: Float,
    color: Color,
    modifier: Modifier = Modifier,
) {
    Column(modifier = modifier, verticalArrangement = Arrangement.spacedBy(2.dp)) {
        Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(5.dp)) {
            Box(Modifier.size(7.dp).background(color, CircleShape))
            Text(label, style = MaterialTheme.typography.labelMedium, color = MaterialTheme.colorScheme.onSurfaceVariant)
        }
        Text(
            text = formatCompactCount(count),
            style = MaterialTheme.typography.titleMedium.copy(
                fontWeight = FontWeight.SemiBold,
            ),
            maxLines = 1,
        )
        Text(
            text = String.format(Locale.US, "%.1f%%", pct),
            style = MaterialTheme.typography.labelSmall,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
        )
    }
}

@Composable
private fun PolicyHitRow(
    item: PolicyHitItem,
    totalHits: Long,
    maxHits: Long,
    onClick: () -> Unit,
) {
    val telemetry = MaterialTheme.telemetryColors
    val reducedMotion = LocalReducedMotion.current
    val accent = categoryColor(item.category)
    val icon = when {
        item.category == PolicyCategory.REJECT -> Icons.Outlined.Block
        item.category == PolicyCategory.DIRECT -> Icons.Outlined.NearMe
        item.isGroup -> Icons.Outlined.Hub
        else -> Icons.Outlined.Language
    }
    val pct = item.hits.toFloat() / totalHits.toFloat() * 100f
    val targetFraction = (item.hits.toFloat() / maxHits.toFloat()).coerceIn(0.03f, 1f)
    val animatedFraction by animateFloatAsState(
        targetValue = targetFraction,
        animationSpec = tween(
            durationMillis = if (reducedMotion) 0 else SurgeMotion.StandardMs,
            easing = SurgeMotion.SnappyOutCurve,
        ),
        label = "policyBarFraction",
    )
    val isStorm = item.category == PolicyCategory.REJECT && item.recentMinuteHits >= 20
    val interaction = remember { MutableInteractionSource() }

    Column(
        modifier = Modifier
            .fillMaxWidth()
            .pressScale(interaction, pressedScale = 0.99f)
            .clickable(interactionSource = interaction, indication = null, onClick = onClick)
            .padding(horizontal = 14.dp, vertical = 12.dp),
        verticalArrangement = Arrangement.spacedBy(8.dp),
    ) {
        Row(verticalAlignment = Alignment.CenterVertically) {
            Box(
                modifier = Modifier
                    .size(30.dp)
                    .clip(ConcordShapes.icon)
                    .background(accent.copy(alpha = SurgeAlpha.Tint)),
                contentAlignment = Alignment.Center,
            ) {
                Icon(icon, contentDescription = null, tint = accent, modifier = Modifier.size(17.dp))
            }
            Spacer(Modifier.width(10.dp))
            Column(modifier = Modifier.weight(1f)) {
                Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                    Text(
                        text = item.name,
                        style = MaterialTheme.typography.bodyLarge,
                        fontWeight = FontWeight.SemiBold,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis,
                        modifier = Modifier.weight(1f, fill = false),
                    )
                    if (isStorm) {
                        Box(
                            modifier = Modifier
                                .clip(ConcordShapes.tag)
                                .background(telemetry.critical.copy(alpha = SurgeAlpha.Track))
                                .padding(horizontal = 6.dp, vertical = 1.dp),
                        ) {
                            Text(
                                text = "风暴",
                                style = MaterialTheme.typography.labelSmall,
                                fontWeight = FontWeight.SemiBold,
                                color = telemetry.critical,
                            )
                        }
                    }
                }
                val meta = buildString {
                    append(String.format(Locale.US, "%.1f%%", pct))
                    if (item.recentMinuteHits > 0) {
                        append(" · 近1分 ${item.recentMinuteHits} 次")
                    }
                    if (item.peakPerMinute >= 10) {
                        append(" · 峰 ${item.peakPerMinute}/分")
                    }
                    if (item.totalBytes > 0L) {
                        append(" · ${Formatters.formatBytes(item.totalBytes)}")
                    }
                }
                Text(
                    text = meta,
                    style = MaterialTheme.typography.bodySmall,
                    color = if (isStorm) telemetry.critical else MaterialTheme.colorScheme.onSurfaceVariant,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                )
            }
            Spacer(Modifier.width(8.dp))
            Column(horizontalAlignment = Alignment.End) {
                Text(
                    text = "${formatCompactCount(item.hits)} 次",
                    style = MaterialTheme.typography.titleSmall.copy(
                        fontWeight = FontWeight.SemiBold,
                    ),
                    color = if (item.category == PolicyCategory.REJECT && item.hits > 0L) accent else MaterialTheme.colorScheme.onSurface,
                )
                if (item.activeCount > 0) {
                    Text(
                        text = "${item.activeCount} 活跃",
                        style = MaterialTheme.typography.labelSmall,
                        color = telemetry.healthy,
                    )
                }
            }
            Spacer(Modifier.width(4.dp))
            SurgeChevron()
        }

        // Animated proportional progress track
        Box(
            modifier = Modifier
                .fillMaxWidth()
                .padding(start = 40.dp)
                .height(4.dp)
                .clip(CircleShape)
                .background(MaterialTheme.colorScheme.surfaceContainerHighest),
        ) {
            Box(
                modifier = Modifier
                    .fillMaxWidth(animatedFraction)
                    .fillMaxHeight()
                    .clip(CircleShape)
                    .background(accent),
            )
        }
    }
}

@Composable
private fun TargetHitRow(
    target: HitTargetItem,
    isApp: Boolean,
    appInfoCache: AppInfoCache,
    onClick: () -> Unit,
    onQuickRule: (() -> Unit)? = null,
) {
    val haptics = LocalHapticFeedback.current
    val telemetry = MaterialTheme.telemetryColors
    val visual = if (isApp) rememberAppVisual(target.key, appInfoCache) else null
    val hot = target.recentMinuteHits >= 15
    val rateColor = when {
        target.recentMinuteHits >= 30 -> telemetry.critical
        hot -> telemetry.caution
        else -> MaterialTheme.colorScheme.onSurfaceVariant
    }

    Row(
        modifier = Modifier
            .fillMaxWidth()
            .clickable(onClick = onClick)
            .padding(horizontal = 14.dp, vertical = 11.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        if (isApp) {
            if (visual?.icon != null) {
                Image(
                    bitmap = visual.icon,
                    contentDescription = visual.label,
                    modifier = Modifier
                        .size(28.dp)
                        .clip(ConcordShapes.tag),
                )
            } else {
                Box(
                    modifier = Modifier
                        .size(28.dp)
                        .clip(ConcordShapes.tag)
                        .background(MaterialTheme.colorScheme.surfaceContainerHigh),
                    contentAlignment = Alignment.Center,
                ) {
                    Icon(
                        Icons.Outlined.Apps,
                        contentDescription = null,
                        tint = MaterialTheme.colorScheme.onSurfaceVariant,
                        modifier = Modifier.size(16.dp),
                    )
                }
            }
            Spacer(Modifier.width(10.dp))
        }

        Column(modifier = Modifier.weight(1f)) {
            Text(
                text = visual?.label ?: target.key,
                style = MaterialTheme.typography.bodyMedium,
                fontWeight = FontWeight.Medium,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
            )
            val sub = buildString {
                if (isApp && visual != null && visual.label != target.key) {
                    append(target.key)
                }
                if (target.policy.isNotBlank()) {
                    if (isNotEmpty()) append(" · ")
                    append(target.policy)
                }
            }
            if (sub.isNotEmpty()) {
                Text(
                    text = sub,
                    style = MaterialTheme.typography.labelSmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                )
            }
        }

        Spacer(Modifier.width(8.dp))
        Column(horizontalAlignment = Alignment.End) {
            Text(
                text = "${formatCompactCount(target.hits)} 次",
                style = MaterialTheme.typography.bodyMedium.copy(
                    fontWeight = FontWeight.SemiBold,
                ),
            )
            if (target.recentMinuteHits > 0) {
                Text(
                    text = "${target.recentMinuteHits}/分",
                    style = MaterialTheme.typography.labelSmall.copy(
                        fontWeight = if (hot) FontWeight.SemiBold else FontWeight.Normal,
                    ),
                    color = rateColor,
                )
            }
        }
        if (onQuickRule != null) {
            Spacer(Modifier.width(4.dp))
            Box(
                modifier = Modifier
                    .size(36.dp)
                    .clip(CircleShape)
                    .clickable {
                        haptics.tick()
                        onQuickRule()
                    },
                contentAlignment = Alignment.Center,
            ) {
                Icon(
                    imageVector = Icons.AutoMirrored.Outlined.Rule,
                    contentDescription = "快捷添加规则",
                    tint = MaterialTheme.colorScheme.onSurfaceVariant,
                    modifier = Modifier.size(18.dp),
                )
            }
        }
        Spacer(Modifier.width(4.dp))
        SurgeChevron()
    }
}

@Composable
private fun DnsStormRow(
    target: DnsStormTarget,
    onClick: () -> Unit,
    onQuickRule: () -> Unit,
) {
    val haptics = LocalHapticFeedback.current
    val telemetry = MaterialTheme.telemetryColors
    val hot = target.recentMinuteHits >= 20
    val rateColor = when {
        target.recentMinuteHits >= 60 -> telemetry.critical
        hot -> telemetry.caution
        else -> MaterialTheme.colorScheme.onSurfaceVariant
    }

    Row(
        modifier = Modifier
            .fillMaxWidth()
            .clickable(onClick = onClick)
            .padding(horizontal = 14.dp, vertical = 11.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Column(modifier = Modifier.weight(1f)) {
            Text(
                text = target.domain,
                style = MaterialTheme.typography.bodyMedium,
                fontWeight = FontWeight.Medium,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
            )
            val meta = buildString {
                if (target.failedHits > 0L) append("失败/NX ${formatCompactCount(target.failedHits)}")
                if (target.cachedHits > 0L) {
                    if (isNotEmpty()) append(" · ")
                    append("缓存 ${formatCompactCount(target.cachedHits)}")
                }
                if (isEmpty()) append("正常解析")
            }
            Text(
                text = meta,
                style = MaterialTheme.typography.labelSmall,
                color = if (target.failedHits > 0L) telemetry.critical else MaterialTheme.colorScheme.onSurfaceVariant,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
            )
        }

        Spacer(Modifier.width(8.dp))
        Column(horizontalAlignment = Alignment.End) {
            Text(
                text = "${formatCompactCount(target.hits)} 次",
                style = MaterialTheme.typography.bodyMedium.copy(
                    fontWeight = FontWeight.SemiBold,
                ),
            )
            if (target.recentMinuteHits > 0) {
                Text(
                    text = "${target.recentMinuteHits}/分",
                    style = MaterialTheme.typography.labelSmall.copy(
                        fontWeight = if (hot) FontWeight.SemiBold else FontWeight.Normal,
                    ),
                    color = rateColor,
                )
            }
        }
        Spacer(Modifier.width(4.dp))
        Box(
            modifier = Modifier
                .size(36.dp)
                .clip(CircleShape)
                .clickable {
                    haptics.tick()
                    onQuickRule()
                },
            contentAlignment = Alignment.Center,
        ) {
            Icon(
                imageVector = Icons.AutoMirrored.Outlined.Rule,
                contentDescription = "快捷添加规则",
                tint = MaterialTheme.colorScheme.onSurfaceVariant,
                modifier = Modifier.size(18.dp),
            )
        }
        SurgeChevron()
    }
}

@Composable
private fun PolicyDetailSheet(
    item: PolicyHitItem,
    appInfoCache: AppInfoCache,
    onDismiss: () -> Unit,
    onInspectPolicy: () -> Unit,
    onInspectTarget: (String) -> Unit,
    onQuickRuleTarget: (QuickRuleTargetContext) -> Unit,
) {
    ConcordSheet(
        title = item.name,
        onDismiss = onDismiss,
        skipPartiallyExpanded = true,
        bottomPadding = 0.dp,
    ) {
        Column(
            modifier = Modifier
                .fillMaxWidth()
                .verticalScroll(rememberScrollState())
                .padding(start = 16.dp, end = 16.dp, bottom = 24.dp),
            verticalArrangement = Arrangement.spacedBy(14.dp),
        ) {
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.spacedBy(8.dp),
            ) {
                MetricBox("累计命中", "${formatFullCount(item.hits)} 次", Modifier.weight(1f))
                MetricBox("近 1 分钟", "${item.recentMinuteHits} 次/分", Modifier.weight(1f))
                MetricBox("峰值速率", "${item.peakPerMinute} 次/分", Modifier.weight(1f))
            }

            if (item.topApps.isNotEmpty()) {
                SurgeInsetGroup(title = "Top 来源应用") {
                    val topApps = item.topApps.take(5)
                    topApps.forEachIndexed { idx, app ->
                        TargetHitRow(
                            target = app,
                            isApp = true,
                            appInfoCache = appInfoCache,
                            onClick = { onInspectTarget(app.key.removePrefix("uid:")) },
                            onQuickRule = {
                                onQuickRuleTarget(
                                    QuickRuleTargetContext(
                                        process = app.key,
                                        suggestedPolicy = if (item.name.equals("REJECT", true)) "REJECT-DROP" else "DIRECT",
                                    ),
                                )
                            },
                        )
                        if (idx < topApps.lastIndex) {
                            SurgeIndentedDivider(start = 52.dp, end = 16.dp)
                        }
                    }
                }
            }

            if (item.topHosts.isNotEmpty()) {
                SurgeInsetGroup(title = "Top 目标域名") {
                    val topHosts = item.topHosts.take(6)
                    topHosts.forEachIndexed { idx, host ->
                        TargetHitRow(
                            target = host,
                            isApp = false,
                            appInfoCache = appInfoCache,
                            onClick = { onInspectTarget(host.key) },
                            onQuickRule = {
                                onQuickRuleTarget(
                                    QuickRuleTargetContext(
                                        host = host.key,
                                        suggestedPolicy = if (item.name.equals("REJECT", true)) "REJECT-DROP" else "DIRECT",
                                    ),
                                )
                            },
                        )
                        if (idx < topHosts.lastIndex) {
                            SurgeIndentedDivider(start = 16.dp, end = 16.dp)
                        }
                    }
                }
            }

            SurgePillButton(
                text = "在「最近请求」中查看明细",
                filled = true,
                modifier = Modifier.fillMaxWidth(),
                onClick = onInspectPolicy,
            )
        }
    }
}

@Composable
private fun MetricBox(label: String, value: String, modifier: Modifier = Modifier) {
    Column(
        modifier = modifier
            .clip(ConcordShapes.tile)
            .background(MaterialTheme.colorScheme.surfaceContainerHigh)
            .padding(horizontal = 12.dp, vertical = 10.dp),
        verticalArrangement = Arrangement.spacedBy(2.dp),
    ) {
        Text(label, style = MaterialTheme.typography.labelSmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
        Text(
            text = value,
            style = MaterialTheme.typography.titleSmall.copy(
                fontWeight = FontWeight.SemiBold,
            ),
            maxLines = 1,
            overflow = TextOverflow.Ellipsis,
        )
    }
}

@Composable
private fun StormDefenseGuideSheet(onDismiss: () -> Unit) {
    ConcordSheet(
        title = "应对 REJECT 请求风暴建议",
        onDismiss = onDismiss,
        skipPartiallyExpanded = true,
        bottomPadding = 0.dp,
    ) {
        Column(
            modifier = Modifier
                .fillMaxWidth()
                .verticalScroll(rememberScrollState())
                .padding(start = 16.dp, end = 16.dp, bottom = 24.dp),
            verticalArrangement = Arrangement.spacedBy(12.dp),
        ) {
            SurgeInsetGroup {
                GuideRow(
                    title = "1. 优先用 REJECT-DROP 替代 REJECT",
                    body = "普通 REJECT 会毫秒级断连，部分广告/统计 SDK 会立刻死循环重试导致 CPU 发热；REJECT-DROP 静默丢包让客户端等待超时，大幅降低重试频率。",
                )
                SurgeIndentedDivider(start = 16.dp, end = 16.dp)
                GuideRow(
                    title = "2. 对 HTTP(S) 广告接口返回空成功响应",
                    body = "若开启了 MITM，使用 REJECT-200 / REJECT-DICT / REJECT-TINYGIF 返回合法空内容，SDK 会认为上报或拉取成功而停止重试。",
                )
                SurgeIndentedDivider(start = 16.dp, end = 16.dp)
                GuideRow(
                    title = "3. 排查误杀并精准放行",
                    body = "在「风暴排查」中定位高频 App 与域名：如果是心跳/推送/登录探测域名被大规则集误杀，针对该域名加一条 DIRECT 规则即可立刻降温。",
                )
                SurgeIndentedDivider(start = 16.dp, end = 16.dp)
                GuideRow(
                    title = "4. 分应用代理或系统省电限制",
                    body = "对于纯国内且不需去广告的顽固后台 App，可加入分应用代理绕过列表，或在系统电池设置中限制其后台自启。",
                )
            }
        }
    }
}

@Composable
private fun GuideRow(title: String, body: String) {
    Column(
        modifier = Modifier
            .fillMaxWidth()
            .padding(horizontal = 14.dp, vertical = 12.dp),
        verticalArrangement = Arrangement.spacedBy(4.dp),
    ) {
        Text(title, style = MaterialTheme.typography.titleSmall, fontWeight = FontWeight.SemiBold)
        Text(body, style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
    }
}

@Composable
private fun rememberAppVisual(key: String?, appInfoCache: AppInfoCache): AppVisualInfo? {
    val pkg = key?.takeIf { '.' in it && !it.startsWith("uid:") }
    var info by remember(pkg) { mutableStateOf(appInfoCache.getCached(pkg)) }
    LaunchedEffect(pkg) {
        if (pkg != null && info == null) {
            info = appInfoCache.load(pkg)
        }
    }
    return info
}

@Composable
private fun categoryColor(category: PolicyCategory): Color {
    val t = MaterialTheme.telemetryColors
    return when (category) {
        PolicyCategory.REJECT -> t.critical
        PolicyCategory.DIRECT -> t.direct
        PolicyCategory.PROXY -> t.flow
    }
}

private fun aggregateTargets(items: List<HitTargetItem>): List<HitTargetItem> {
    val byKey = LinkedHashMap<String, HitTargetItem>()
    for (item in items) {
        val prev = byKey[item.key]
        if (prev == null) {
            byKey[item.key] = item
        } else {
            val dominantPolicy = if (item.hits > prev.hits) item.policy else prev.policy
            byKey[item.key] = prev.copy(
                uid = prev.uid ?: item.uid,
                policy = dominantPolicy,
                hits = prev.hits + item.hits,
                recentMinuteHits = prev.recentMinuteHits + item.recentMinuteHits,
                lastHitMs = maxOf(prev.lastHitMs, item.lastHitMs),
            )
        }
    }
    return byKey.values.sortedWith(
        compareByDescending<HitTargetItem> { it.recentMinuteHits }.thenByDescending { it.hits },
    )
}

internal fun formatCompactCount(count: Long): String = when {
    count >= 1_000_000L -> String.format(Locale.US, "%.1fM", count / 1_000_000.0)
    count >= 10_000L -> String.format(Locale.US, "%.1fk", count / 1_000.0)
    else -> String.format(Locale.US, "%,d", count)
}

private fun formatFullCount(count: Long): String = String.format(Locale.US, "%,d", count)
