package io.concordsurge.ui.requests

import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.core.tween
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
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
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.outlined.AltRoute
import androidx.compose.material.icons.automirrored.outlined.Rule
import androidx.compose.material.icons.outlined.ContentCopy
import androidx.compose.material.icons.outlined.Dns
import androidx.compose.material.icons.outlined.ExpandMore
import androidx.compose.material.icons.outlined.Http
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.rotate
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.platform.LocalClipboardManager
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.LocalHapticFeedback
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.text.AnnotatedString
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import io.concordsurge.data.AppInfoCache
import io.concordsurge.data.AppVisualInfo
import io.concordsurge.shared.model.DnsRecord
import io.concordsurge.shared.model.MitmExchangeSummary
import io.concordsurge.shared.model.RequestRecord
import io.concordsurge.ui.Formatters
import io.concordsurge.ui.ListBottomPadding
import io.concordsurge.ui.MiniTag
import io.concordsurge.ui.SurgeCardHeader
import io.concordsurge.ui.SurgeCardSurface
import io.concordsurge.ui.SurgeChevron
import io.concordsurge.ui.SurgeIndentedDivider
import io.concordsurge.ui.SurgeInsetGroup
import io.concordsurge.ui.SurgeInsetShape
import io.concordsurge.ui.SurgeKeyValueRow
import io.concordsurge.ui.SurgeQuietAction
import io.concordsurge.ui.SurgeSecondaryPage
import io.concordsurge.ui.SurgeTonalAction
import io.concordsurge.ui.rules.QuickAddRuleSheet
import io.concordsurge.ui.rules.QuickRuleTargetContext
import io.concordsurge.ui.rules.firstProfileProxyGroup
import io.concordsurge.ui.rules.isIpLiteral
import io.concordsurge.ui.theme.SurgeHaptics.tick
import io.concordsurge.ui.theme.SurgeMotion
import io.concordsurge.ui.theme.extraColors
import io.concordsurge.ui.theme.surgeFloat

@OptIn(ExperimentalMaterial3Api::class, ExperimentalLayoutApi::class)
@Composable
fun RequestDetailScreen(
    record: RequestRecord,
    associatedDns: List<DnsRecord>,
    exchanges: List<MitmExchangeSummary>,
    exchangesLoading: Boolean,
    appInfoCache: AppInfoCache,
    availableTargets: List<String>,
    mitmEnabled: Boolean,
    // --- Package C ---
    mitmTrusted: Boolean = false,
    onEnableMitmForHost: (String) -> Unit = {},
    onBack: () -> Unit,
    onCloseConnection: (Long) -> Unit,
    onAddQuickRule: (String) -> Unit,
    onAddTemporaryRule: (String) -> Unit,
    onBypassApp: (String) -> Unit,
    onProbeDns: (String) -> Unit,
    onOpenExchange: (Long) -> Unit,
    onCopied: (String) -> Unit,
) {
    val clipboard = LocalClipboardManager.current
    val haptics = LocalHapticFeedback.current
    var quickRuleOpen by remember { mutableStateOf(false) }
    var dnsExplainExpanded by remember(record.id) { mutableStateOf(false) }
    var mitmExplainExpanded by remember(record.id) { mutableStateOf(false) }
    val firstProxyGroup = remember(availableTargets) { firstProfileProxyGroup(availableTargets) }
    var appInfo by remember(record.process) { mutableStateOf<AppVisualInfo?>(appInfoCache.getCached(record.process)) }
    LaunchedEffect(record.process) {
        if (!record.process.isNullOrBlank()) {
            appInfo = appInfoCache.load(record.process)
        }
    }

    val totalDurationText = remember(record) {
        val elapsed = record.durationMs(System.currentTimeMillis())?.let(Formatters::formatElapsedMs)
        when {
            record.isDropping -> "丢弃中 (${elapsed ?: "—"})"
            record.active -> "活跃中 (${elapsed ?: "—"})"
            else -> elapsed ?: "—"
        }
    }

    val dnsEmptyExplanation = if (record.isFakeIp) {
        "Fake-IP 直接分配虚拟地址，未在此处记录上游 DNS 查询；点击「实时探测」可查询真实解析结果。"
    } else {
        "无关联上游 DNS 记录（可能命中本地 hosts、直连 IP、缓存或代理远端解析）。"
    }
    val mitmEmptyExplanation = if (record.mitm) {
        "连接已启用 MITM 解密，但未开启抓包记录，或记录已被较新内容替换。"
    } else {
        "此连接未触发 MITM 抓包（需在 MITM 管理页开启抓包并配置目标 Hostname）。"
    }
    val canOneClickMitm = !record.mitm &&
        record.destinationPort == 443 &&
        mitmTrusted &&
        record.displayHost.isNotBlank() &&
        record.displayHost != "unknown" &&
        !isIpLiteral(record.displayHost)

    // Keep top bar uncluttered so long domain titles get full width; disconnect lives in the Summary Card.
    SurgeSecondaryPage(
        title = record.displayHost,
        subtitle = "#${record.id} · ${record.displayProtocol} · ${Formatters.formatClock(record.beganMs)}",
        onBack = onBack,
    ) { padding ->
        LazyColumn(
            modifier = Modifier
                .fillMaxSize()
                .padding(padding),
            contentPadding = PaddingValues(start = 16.dp, end = 16.dp, top = 8.dp, bottom = ListBottomPadding),
            verticalArrangement = Arrangement.spacedBy(16.dp),
        ) {
            // 1. Summary Header Card (Connection outcome, app identity, traffic metrics, endpoints, disconnect)
            item {
                // Finished is the normal end of a request and stays neutral; only live and failed are coloured.
                val statusColor = when {
                    record.isDropping -> MaterialTheme.colorScheme.tertiary
                    record.isFailed || record.isReject -> MaterialTheme.colorScheme.error
                    record.active -> MaterialTheme.colorScheme.secondary
                    else -> MaterialTheme.colorScheme.onSurfaceVariant
                }
                SurgeCardSurface {
                    Row(
                        modifier = Modifier
                            .fillMaxWidth()
                            .padding(start = 16.dp, end = 16.dp, top = 16.dp, bottom = 12.dp),
                        verticalAlignment = Alignment.CenterVertically,
                    ) {
                        AppIconBadge(packageName = record.process, appInfoCache = appInfoCache, sizeDp = 42)
                        Spacer(Modifier.width(12.dp))
                        Column(modifier = Modifier.weight(1f)) {
                            Text(
                                text = appInfo?.label ?: record.process ?: "未知应用 / 系统",
                                style = MaterialTheme.typography.titleSmall,
                                fontWeight = FontWeight.SemiBold,
                                maxLines = 1,
                                overflow = TextOverflow.Ellipsis,
                            )
                            Text(
                                text = listOfNotNull(
                                    record.process?.takeIf { it.isNotBlank() },
                                    record.uid?.let { "UID $it" },
                                ).joinToString(" · ").ifBlank { record.inboundType.uppercase() },
                                style = MaterialTheme.typography.labelSmall,
                                color = MaterialTheme.colorScheme.onSurfaceVariant,
                                maxLines = 1,
                                overflow = TextOverflow.Ellipsis,
                            )
                        }
                        Spacer(Modifier.width(8.dp))
                        // DESIGN.md §1.1: express status via pure text color without tinted pill background
                        Text(
                            text = record.statusLabel,
                            style = MaterialTheme.typography.labelMedium,
                            color = statusColor,
                            fontWeight = FontWeight.SemiBold,
                        )
                    }

                    Row(
                        modifier = Modifier
                            .fillMaxWidth()
                            .padding(start = 16.dp, end = 16.dp, bottom = 14.dp),
                        horizontalArrangement = Arrangement.spacedBy(8.dp),
                    ) {
                        val isCollapsed = record.collapsedCount > 1
                        RequestMetricTile(
                            if (isCollapsed) "累计下载" else "下载",
                            Formatters.formatBytes(record.download),
                            MaterialTheme.colorScheme.onSurface,
                            Modifier.weight(1f),
                        )
                        RequestMetricTile(
                            if (isCollapsed) "累计上传" else "上传",
                            Formatters.formatBytes(record.upload),
                            MaterialTheme.colorScheme.onSurface,
                            Modifier.weight(1f),
                        )
                        RequestMetricTile(
                            if (isCollapsed) "最近耗时" else "耗时",
                            totalDurationText,
                            MaterialTheme.colorScheme.onSurface,
                            Modifier.weight(1f),
                        )
                    }

                    SurgeIndentedDivider(start = 16.dp)
                    if (record.collapsedCount > 1) {
                        SurgeKeyValueRow("合并统计", "5 分钟内已合并 ${record.collapsedCount} 次拦截尝试")
                    }
                    val hostDisplay = listOfNotNull(record.host, record.sniffHost)
                        .distinct()
                        .joinToString(" / ")
                        .ifBlank { record.displayHost }
                    CopyableKeyValueRow(
                        key = "Host / SNI",
                        value = hostDisplay,
                        onCopy = {
                            haptics.tick()
                            clipboard.setText(AnnotatedString(record.displayHost))
                            onCopied("已复制 ${record.displayHost}")
                        },
                    )
                    SurgeKeyValueRow("目标地址", "${record.destinationIp ?: record.displayHost}:${record.destinationPort}")
                    SurgeKeyValueRow("源地址", "${record.sourceIp}:${record.sourcePort}")
                    SurgeKeyValueRow("协议 / 入站", "${record.displayProtocol} (${record.network.uppercase()}) · ${record.inboundType}", last = true)

                    record.failure?.let { f ->
                        Text(
                            modifier = Modifier.padding(horizontal = 16.dp, vertical = 8.dp),
                            text = "拨号失败 (${f.kind})：${f.message}",
                            style = MaterialTheme.typography.bodySmall,
                            color = MaterialTheme.colorScheme.error,
                        )
                    }
                    record.end?.message?.takeIf { it.isNotBlank() && record.failure == null && !record.isReject }?.let { msg ->
                        Text(
                            modifier = Modifier.padding(horizontal = 16.dp, vertical = 8.dp),
                            text = "关闭信息：$msg",
                            style = MaterialTheme.typography.bodySmall,
                            color = MaterialTheme.colorScheme.error,
                        )
                    }
                    if (record.active && !(record.isDropping && record.collapsedCount > 1)) {
                        SurgeIndentedDivider(start = 16.dp)
                        Text(
                            text = "断开此连接",
                            style = MaterialTheme.typography.bodyLarge,
                            fontWeight = FontWeight.Medium,
                            color = MaterialTheme.colorScheme.error,
                            textAlign = TextAlign.Center,
                            modifier = Modifier
                                .fillMaxWidth()
                                .heightIn(min = 50.dp)
                                .clickable(role = Role.Button) {
                                    haptics.tick()
                                    onCloseConnection(record.id)
                                }
                                .padding(vertical = 14.dp),
                        )
                    }
                }
            }

            // 2. Rule & Policy Chain Card + Explicit Top-Rule Shortcuts
            item {
                SurgeCardSurface {
                    SurgeCardHeader("规则与策略链", Icons.AutoMirrored.Outlined.AltRoute)
                    SurgeIndentedDivider(start = 16.dp)

                    val ruleText = buildString {
                        append(record.rule.ifBlank { "—" })
                        if (record.rulePayload.isNotBlank()) append(", ${record.rulePayload}")
                        record.ruleIndex?.let { append(" (#$it)") }
                    }
                    SurgeKeyValueRow("命中规则", ruleText)

                    val hops = record.chains.asReversed()
                    PolicyChainRow(hops = hops, last = record.dnsMode == null)

                    if (record.dnsMode != null) {
                        SurgeKeyValueRow("DNS 模式", record.dnsMode!!, last = true)
                    }

                    val targetHost = record.displayHost
                    val isIp = isIpLiteral(targetHost)
                    val ruleType = when {
                        isIp && targetHost.contains(":") -> "IP-CIDR6"
                        isIp -> "IP-CIDR"
                        else -> "DOMAIN"
                    }
                    val ruleTarget = if (isIp && !targetHost.contains("/")) {
                        if (targetHost.contains(":")) "$targetHost/128" else "$targetHost/32"
                    } else {
                        targetHost
                    }
                    val ruleSuffix = if (isIp) ",no-resolve" else ""
                    val proxyButtonLabel = firstProxyGroup?.let { group ->
                        if (group.length <= 8) group else "代理"
                    }
                    val scopeDetail = buildString {
                        append(if (isIp) "作用于目标 IP：$ruleTarget" else "作用于精确域名：$ruleTarget")
                        if (firstProxyGroup != null && firstProxyGroup.length > 8) {
                            append(" · 代理组：$firstProxyGroup")
                        }
                    }

                    SurgeIndentedDivider(start = 16.dp)
                    Column(
                        modifier = Modifier
                            .fillMaxWidth()
                            .padding(start = 16.dp, end = 16.dp, top = 12.dp, bottom = 14.dp),
                        verticalArrangement = Arrangement.spacedBy(10.dp),
                    ) {
                        Column(verticalArrangement = Arrangement.spacedBy(2.dp)) {
                            Text(
                                text = "一键添加置顶规则",
                                style = MaterialTheme.typography.labelLarge,
                                fontWeight = FontWeight.SemiBold,
                                color = MaterialTheme.colorScheme.onSurface,
                            )
                            Text(
                                text = scopeDetail,
                                style = MaterialTheme.typography.bodySmall,
                                color = MaterialTheme.colorScheme.onSurfaceVariant,
                                maxLines = 2,
                                overflow = TextOverflow.Ellipsis,
                            )
                        }

                        Row(
                            modifier = Modifier.fillMaxWidth(),
                            horizontalArrangement = Arrangement.spacedBy(8.dp),
                        ) {
                            SurgeTonalAction(
                                text = "直连",
                                accentDot = MaterialTheme.extraColors.direct,
                                modifier = Modifier.weight(1f),
                                onClick = {
                                    haptics.tick()
                                    onAddQuickRule("$ruleType,$ruleTarget,DIRECT$ruleSuffix")
                                },
                            )
                            SurgeTonalAction(
                                text = "静默拒绝",
                                accentDot = MaterialTheme.colorScheme.error,
                                modifier = Modifier.weight(1f),
                                onClick = {
                                    haptics.tick()
                                    onAddQuickRule("$ruleType,$ruleTarget,REJECT-DROP$ruleSuffix")
                                },
                            )
                            if (firstProxyGroup != null && proxyButtonLabel != null) {
                                SurgeTonalAction(
                                    text = proxyButtonLabel,
                                    accentDot = MaterialTheme.colorScheme.secondary,
                                    modifier = Modifier.weight(1f),
                                    onClick = {
                                        haptics.tick()
                                        onAddQuickRule("$ruleType,$ruleTarget,$firstProxyGroup$ruleSuffix")
                                    },
                                )
                            }
                        }
                    }

                    SurgeIndentedDivider(start = 16.dp)
                    Row(
                        modifier = Modifier
                            .fillMaxWidth()
                            .heightIn(min = 50.dp)
                            .clickable(role = Role.Button) {
                                haptics.tick()
                                quickRuleOpen = true
                            }
                            .padding(horizontal = 16.dp, vertical = 12.dp),
                        verticalAlignment = Alignment.CenterVertically,
                    ) {
                        Icon(
                            imageVector = Icons.AutoMirrored.Outlined.Rule,
                            contentDescription = null,
                            tint = MaterialTheme.colorScheme.primary,
                            modifier = Modifier.size(18.dp),
                        )
                        Spacer(Modifier.width(10.dp))
                        Text(
                            text = "自定义规则…",
                            style = MaterialTheme.typography.bodyMedium,
                            fontWeight = FontWeight.Medium,
                            color = MaterialTheme.colorScheme.primary,
                            modifier = Modifier.weight(1f),
                        )
                        SurgeChevron()
                    }
                }
            }

            // 3. Timing Waterfall Card (total duration in tappable header)
            item {
                TimingWaterfallCard(timing = record.timing)
            }

            // 4. Associated Diagnostics: compact grouped card when both DNS & MITM are empty, full cards when populated
            if (associatedDns.isEmpty() && exchanges.isEmpty() && !exchangesLoading) {
                item {
                    SurgeInsetGroup(title = "关联诊断") {
                        // DNS compact diagnostic row
                        Column(modifier = Modifier.fillMaxWidth()) {
                            val dnsRot by animateFloatAsState(
                                targetValue = if (dnsExplainExpanded) 180f else 0f,
                                animationSpec = tween(180),
                                label = "dnsDiagChevron",
                            )
                            Row(
                                modifier = Modifier
                                    .fillMaxWidth()
                                    .heightIn(min = 54.dp)
                                    .clickable { dnsExplainExpanded = !dnsExplainExpanded }
                                    .padding(start = 16.dp, end = 8.dp, top = 8.dp, bottom = 8.dp),
                                verticalAlignment = Alignment.CenterVertically,
                            ) {
                                Column(
                                    modifier = Modifier.weight(1f),
                                    verticalArrangement = Arrangement.spacedBy(2.dp),
                                ) {
                                    Text(
                                        text = "DNS 查询",
                                        style = MaterialTheme.typography.bodyLarge,
                                        color = MaterialTheme.colorScheme.onSurface,
                                    )
                                    Row(
                                        verticalAlignment = Alignment.CenterVertically,
                                        horizontalArrangement = Arrangement.spacedBy(4.dp),
                                    ) {
                                        Text(
                                            text = "无关联记录",
                                            style = MaterialTheme.typography.bodySmall,
                                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                                        )
                                        Icon(
                                            imageVector = Icons.Outlined.ExpandMore,
                                            contentDescription = if (dnsExplainExpanded) "收起说明" else "展开说明",
                                            tint = MaterialTheme.colorScheme.onSurfaceVariant,
                                            modifier = Modifier.size(15.dp).rotate(dnsRot),
                                        )
                                    }
                                }
                                SurgeQuietAction(
                                    text = "实时探测",
                                    onClick = {
                                        haptics.tick()
                                        onProbeDns(record.displayHost)
                                    },
                                )
                            }
                            AnimatedVisibility(
                                visible = dnsExplainExpanded,
                                enter = SurgeMotion.disclosureEnter(),
                                exit = SurgeMotion.disclosureExit(),
                            ) {
                                Text(
                                    text = dnsEmptyExplanation,
                                    style = MaterialTheme.typography.bodySmall,
                                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                                    modifier = Modifier.padding(start = 16.dp, end = 16.dp, bottom = 12.dp),
                                )
                            }
                        }

                        SurgeIndentedDivider(start = 16.dp)

                        // MITM compact diagnostic row
                        Column(modifier = Modifier.fillMaxWidth()) {
                            val mitmRot by animateFloatAsState(
                                targetValue = if (mitmExplainExpanded) 180f else 0f,
                                animationSpec = tween(180),
                                label = "mitmDiagChevron",
                            )
                            Row(
                                modifier = Modifier
                                    .fillMaxWidth()
                                    .heightIn(min = 54.dp)
                                    .clickable { mitmExplainExpanded = !mitmExplainExpanded }
                                    .padding(start = 16.dp, end = if (canOneClickMitm) 8.dp else 16.dp, top = 8.dp, bottom = 8.dp),
                                verticalAlignment = Alignment.CenterVertically,
                            ) {
                                Column(
                                    modifier = Modifier.weight(1f),
                                    verticalArrangement = Arrangement.spacedBy(2.dp),
                                ) {
                                    Text(
                                        text = "MITM 交易",
                                        style = MaterialTheme.typography.bodyLarge,
                                        color = MaterialTheme.colorScheme.onSurface,
                                    )
                                    Row(
                                        verticalAlignment = Alignment.CenterVertically,
                                        horizontalArrangement = Arrangement.spacedBy(4.dp),
                                    ) {
                                        Text(
                                            text = if (record.mitm) "已解密 · 无捕获记录" else "未捕获交易",
                                            style = MaterialTheme.typography.bodySmall,
                                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                                        )
                                        if (canOneClickMitm) {
                                            Icon(
                                                imageVector = Icons.Outlined.ExpandMore,
                                                contentDescription = if (mitmExplainExpanded) "收起说明" else "展开说明",
                                                tint = MaterialTheme.colorScheme.onSurfaceVariant,
                                                modifier = Modifier.size(15.dp).rotate(mitmRot),
                                            )
                                        }
                                    }
                                }
                                if (canOneClickMitm) {
                                    SurgeQuietAction(
                                        text = "对此域名启用",
                                        onClick = {
                                            haptics.tick()
                                            onEnableMitmForHost(record.displayHost)
                                        },
                                    )
                                } else {
                                    Icon(
                                        imageVector = Icons.Outlined.ExpandMore,
                                        contentDescription = if (mitmExplainExpanded) "收起说明" else "展开说明",
                                        tint = MaterialTheme.colorScheme.onSurfaceVariant,
                                        modifier = Modifier.size(19.dp).rotate(mitmRot),
                                    )
                                }
                            }
                            AnimatedVisibility(
                                visible = mitmExplainExpanded,
                                enter = SurgeMotion.disclosureEnter(),
                                exit = SurgeMotion.disclosureExit(),
                            ) {
                                Text(
                                    text = mitmEmptyExplanation,
                                    style = MaterialTheme.typography.bodySmall,
                                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                                    modifier = Modifier.padding(start = 16.dp, end = 16.dp, bottom = 12.dp),
                                )
                            }
                        }
                    }
                }
            } else {
                // Full DNS Card
                item {
                    DetailCard(
                        title = "关联 DNS 查询 (${associatedDns.size})",
                        icon = Icons.Outlined.Dns,
                        trailing = {
                            SurgeQuietAction(
                                text = "实时探测",
                                onClick = {
                                    haptics.tick()
                                    onProbeDns(record.displayHost)
                                },
                            )
                        },
                    ) {
                        if (associatedDns.isEmpty()) {
                            Text(
                                text = dnsEmptyExplanation,
                                style = MaterialTheme.typography.bodySmall,
                                color = MaterialTheme.colorScheme.onSurfaceVariant,
                            )
                        } else {
                            Column(verticalArrangement = Arrangement.spacedBy(6.dp)) {
                                associatedDns.forEach { dns ->
                                    Surface(
                                        shape = SurgeInsetShape,
                                        color = MaterialTheme.colorScheme.surfaceContainerHigh,
                                        modifier = Modifier.fillMaxWidth(),
                                    ) {
                                        Column(modifier = Modifier.padding(10.dp)) {
                                            Row(
                                                modifier = Modifier.fillMaxWidth(),
                                                horizontalArrangement = Arrangement.SpaceBetween,
                                            ) {
                                                Text(
                                                    text = "${dns.domain} [${dns.qtype}]",
                                                    style = MaterialTheme.typography.bodySmall,
                                                    fontWeight = FontWeight.Medium,
                                                    modifier = Modifier.weight(1f),
                                                )
                                                Spacer(Modifier.width(8.dp))
                                                Text(
                                                    text = "${dns.delayMs} ms" + if (dns.cached) " · 缓存" else "",
                                                    style = MaterialTheme.typography.labelSmall,
                                                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                                                )
                                            }
                                            Text(
                                                text = dns.error.ifBlank { dns.answers.joinToString(", ").ifBlank { dns.rcode } },
                                                style = MaterialTheme.typography.labelSmall,
                                                color = MaterialTheme.colorScheme.onSurfaceVariant,
                                            )
                                            if (dns.upstream.isNotBlank()) {
                                                Text(
                                                    text = "上游：${dns.upstream}",
                                                    style = MaterialTheme.typography.labelSmall,
                                                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                                                )
                                            }
                                        }
                                    }
                                }
                            }
                        }
                    }
                }

                // Full MITM Exchanges Card
                item {
                    DetailCard(
                        title = "MITM HTTP 交易 (${exchanges.size})",
                        icon = Icons.Outlined.Http,
                        trailing = {
                            if (canOneClickMitm && exchanges.isEmpty()) {
                                SurgeQuietAction(
                                    text = "对此域名启用",
                                    onClick = {
                                        haptics.tick()
                                        onEnableMitmForHost(record.displayHost)
                                    },
                                )
                            }
                        },
                    ) {
                        when {
                            exchangesLoading -> Text(
                                text = "正在加载 HTTP 交易…",
                                style = MaterialTheme.typography.bodySmall,
                                color = MaterialTheme.colorScheme.onSurfaceVariant,
                            )

                            exchanges.isEmpty() -> Text(
                                text = mitmEmptyExplanation,
                                style = MaterialTheme.typography.bodySmall,
                                color = MaterialTheme.colorScheme.onSurfaceVariant,
                            )

                            else -> Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                                exchanges.forEach { ex ->
                                    MitmExchangeRowCard(exchange = ex, onClick = { onOpenExchange(ex.id) })
                                }
                            }
                        }
                    }
                }
            }
        }
    }

    if (quickRuleOpen) {
        val suggested = when {
            record.exitNode.equals("REJECT", ignoreCase = true) -> "REJECT-DROP"
            record.isReject -> "DIRECT"
            else -> "REJECT-DROP"
        }
        QuickAddRuleSheet(
            target = QuickRuleTargetContext(
                host = record.sniffHost?.takeIf { it.isNotBlank() } ?: record.host?.takeIf { it.isNotBlank() },
                ip = record.destinationIp,
                process = record.process,
                suggestedPolicy = suggested,
            ),
            availableTargets = availableTargets,
            mitmEnabled = mitmEnabled,
            onDismiss = { quickRuleOpen = false },
            onAddPermanentRule = onAddQuickRule,
            onAddTemporaryRule = onAddTemporaryRule,
            onBypassApp = onBypassApp,
        )
    }
}

@Composable
private fun CopyableKeyValueRow(
    key: String,
    value: String,
    onCopy: () -> Unit,
) {
    Row(
        modifier = Modifier
            .fillMaxWidth()
            .clickable(role = Role.Button, onClick = onCopy)
            .padding(horizontal = 16.dp, vertical = 9.dp),
        horizontalArrangement = Arrangement.spacedBy(12.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Text(
            text = key,
            style = MaterialTheme.typography.bodyMedium,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
        )
        Text(
            text = value,
            style = MaterialTheme.typography.bodySmall.copy(lineHeight = 20.sp),
            textAlign = TextAlign.End,
            modifier = Modifier.weight(1f),
        )
        Icon(
            imageVector = Icons.Outlined.ContentCopy,
            contentDescription = "复制域名",
            tint = MaterialTheme.colorScheme.onSurfaceVariant.copy(alpha = 0.72f),
            modifier = Modifier.size(16.dp),
        )
    }
    SurgeIndentedDivider(start = 16.dp)
}

@OptIn(ExperimentalLayoutApi::class)
@Composable
private fun PolicyChainRow(
    hops: List<String>,
    last: Boolean,
) {
    if (hops.isEmpty()) {
        SurgeKeyValueRow("策略链", "—", last = last)
        return
    }

    val largeFont = LocalDensity.current.fontScale >= 1.3f
    val exitHop = hops.last()
    val exitColor = when {
        exitHop.equals("DIRECT", true) -> MaterialTheme.colorScheme.onSurfaceVariant
        exitHop.startsWith("REJECT", true) -> MaterialTheme.colorScheme.error
        else -> MaterialTheme.colorScheme.secondary
    }

    val fitsInline = !largeFont && (
        hops.size == 1 ||
            (hops.size == 2 && hops.sumOf { it.length } <= 20)
        )

    if (fitsInline) {
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .padding(horizontal = 16.dp, vertical = 9.dp),
            horizontalArrangement = Arrangement.spacedBy(16.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            Text(
                text = "策略链",
                style = MaterialTheme.typography.bodyMedium,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
            )
            Row(
                modifier = Modifier.weight(1f),
                horizontalArrangement = Arrangement.End,
                verticalAlignment = Alignment.CenterVertically,
            ) {
                if (hops.size == 2) {
                    Text(
                        text = hops[0],
                        style = MaterialTheme.typography.labelMedium,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis,
                        modifier = Modifier.weight(1f, fill = false),
                    )
                    Text(
                        text = " → ",
                        style = MaterialTheme.typography.labelSmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant.copy(alpha = 0.72f),
                    )
                }
                MiniTag(text = exitHop, color = exitColor)
            }
        }
    } else {
        Column(
            modifier = Modifier
                .fillMaxWidth()
                .padding(horizontal = 16.dp, vertical = 10.dp),
            verticalArrangement = Arrangement.spacedBy(6.dp),
        ) {
            Text(
                text = "策略链",
                style = MaterialTheme.typography.bodyMedium,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
            )
            FlowRow(
                horizontalArrangement = Arrangement.spacedBy(6.dp),
                verticalArrangement = Arrangement.spacedBy(6.dp),
            ) {
                hops.forEachIndexed { idx, hop ->
                    // Keep the arrow paired with the following hop so an orphan arrow never wraps alone.
                    Row(verticalAlignment = Alignment.CenterVertically) {
                        if (idx > 0) {
                            Text(
                                text = "→ ",
                                style = MaterialTheme.typography.labelSmall,
                                color = MaterialTheme.colorScheme.onSurfaceVariant.copy(alpha = 0.72f),
                            )
                        }
                        if (idx == hops.lastIndex) {
                            MiniTag(text = hop, color = exitColor)
                        } else {
                            Surface(
                                shape = MaterialTheme.shapes.extraSmall,
                                color = MaterialTheme.colorScheme.surfaceContainerHigh,
                            ) {
                                Text(
                                    text = hop,
                                    style = MaterialTheme.typography.labelSmall,
                                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                                    maxLines = 1,
                                    overflow = TextOverflow.Ellipsis,
                                    modifier = Modifier.padding(horizontal = 6.dp, vertical = 2.dp),
                                )
                            }
                        }
                    }
                }
            }
        }
    }

    if (!last) SurgeIndentedDivider(start = 16.dp)
}

@Composable
fun MitmExchangeRowCard(
    exchange: MitmExchangeSummary,
    onClick: () -> Unit,
    // Sunken by default, for a row nested in a card; on the bare canvas pass the card colour instead,
    // and it floats like every card there.
    container: Color = MaterialTheme.colorScheme.surfaceContainerHigh,
) {
    val statusColor = when {
        exchange.error.isNotBlank() || exchange.statusClass == "failed" -> MaterialTheme.colorScheme.error
        exchange.status in 200..399 -> MaterialTheme.colorScheme.onSurface
        exchange.status in 400..499 -> MaterialTheme.colorScheme.tertiary
        exchange.status >= 500 -> MaterialTheme.colorScheme.error
        else -> MaterialTheme.colorScheme.onSurfaceVariant
    }
    val floats = container == MaterialTheme.colorScheme.surfaceContainer
    Surface(
        onClick = onClick,
        shape = SurgeInsetShape,
        color = container,
        modifier = Modifier.fillMaxWidth().then(if (floats) Modifier.surgeFloat(SurgeInsetShape) else Modifier),
    ) {
        Column(modifier = Modifier.padding(12.dp)) {
            Row(
                modifier = Modifier.fillMaxWidth(),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                MiniTag(text = exchange.method.ifBlank { "HTTP" }, color = MaterialTheme.colorScheme.onSurface)
                Spacer(Modifier.width(6.dp))
                MiniTag(
                    text = if (exchange.status > 0) exchange.status.toString() else exchange.statusClass.uppercase(),
                    color = statusColor,
                )
                if (exchange.rewritten) {
                    Spacer(Modifier.width(6.dp))
                    MiniTag(text = "REWRITE", color = MaterialTheme.colorScheme.onSurfaceVariant)
                }
                Spacer(Modifier.weight(1f))
                Text(
                    text = "${exchange.durationMs} ms · ${Formatters.formatBytes(exchange.responseSize)}",
                    style = MaterialTheme.typography.labelSmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
            }
            Spacer(Modifier.height(4.dp))
            Text(
                text = exchange.path.ifBlank { exchange.url },
                style = MaterialTheme.typography.bodySmall,
                maxLines = 2,
                overflow = TextOverflow.Ellipsis,
            )
            if (exchange.host.isNotBlank()) {
                Text(
                    text = listOfNotNull(
                        exchange.host,
                        exchange.contentType.takeIf { it.isNotBlank() },
                    ).joinToString(" · "),
                    style = MaterialTheme.typography.labelSmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                )
            }
        }
    }
}

@Composable
private fun RequestMetricTile(label: String, value: String, accent: Color, modifier: Modifier = Modifier) {
    Surface(
        shape = SurgeInsetShape,
        color = MaterialTheme.colorScheme.surfaceContainerHigh,
        modifier = modifier,
    ) {
        Column(modifier = Modifier.padding(horizontal = 10.dp, vertical = 8.dp)) {
            Text(label, style = MaterialTheme.typography.labelSmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
            Spacer(Modifier.height(2.dp))
            Text(
                text = value,
                style = MaterialTheme.typography.titleSmall,
                fontWeight = FontWeight.SemiBold,
                color = accent,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
            )
        }
    }
}

@Composable
private fun DetailCard(
    title: String,
    icon: ImageVector,
    tint: Color = Color.Unspecified,
    trailing: @Composable () -> Unit = {},
    content: @Composable () -> Unit,
) {
    SurgeCardSurface {
        SurgeCardHeader(title, icon, tint, trailing)
        SurgeIndentedDivider(start = 16.dp)
        Column(modifier = Modifier.padding(horizontal = 16.dp, vertical = 12.dp)) { content() }
    }
}
