package io.concordsurge.ui.requests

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
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.outlined.AltRoute
import androidx.compose.material.icons.automirrored.outlined.Rule
import androidx.compose.material.icons.outlined.Close
import androidx.compose.material.icons.outlined.ContentCopy
import androidx.compose.material.icons.outlined.Dns
import androidx.compose.material.icons.outlined.Http
import androidx.compose.material.icons.outlined.Timer
import androidx.compose.material3.ExperimentalMaterial3Api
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
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.platform.LocalClipboardManager
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.text.AnnotatedString
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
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
import io.concordsurge.ui.SurgeCircleActionButton
import io.concordsurge.ui.SurgeIndentedDivider
import io.concordsurge.ui.SurgeInsetShape
import io.concordsurge.ui.SurgeKeyValueRow
import io.concordsurge.ui.SurgePillButton
import io.concordsurge.ui.SurgeSecondaryPage
import io.concordsurge.ui.SurgeTints
import io.concordsurge.ui.rules.QuickAddRuleSheet
import io.concordsurge.ui.rules.QuickRuleTargetContext
import io.concordsurge.ui.rules.firstProfileProxyGroup
import io.concordsurge.ui.rules.isIpLiteral
import io.concordsurge.ui.theme.extraColors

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
    var quickRuleOpen by remember { mutableStateOf(false) }
    val firstProxyGroup = remember(availableTargets) { firstProfileProxyGroup(availableTargets) }
    var appInfo by remember(record.process) { mutableStateOf<AppVisualInfo?>(appInfoCache.getCached(record.process)) }
    LaunchedEffect(record.process) {
        if (!record.process.isNullOrBlank()) {
            appInfo = appInfoCache.load(record.process)
        }
    }

    val totalDurationText = remember(record) {
        val elapsed = record.durationMs(System.currentTimeMillis())?.let(Formatters::formatElapsedMs)
        if (record.active) "活跃中 (${elapsed ?: "—"})" else elapsed ?: "—"
    }

    SurgeSecondaryPage(
        title = record.displayHost,
        subtitle = "#${record.id} · ${record.displayProtocol} · ${Formatters.formatClock(record.beganMs)}",
        onBack = onBack,
        actions = {
            if (record.active) {
                SurgeCircleActionButton(
                    icon = Icons.Outlined.Close,
                    contentDescription = "断开连接",
                    onClick = { onCloseConnection(record.id) },
                    tint = MaterialTheme.colorScheme.error,
                )
            }
        },
    ) { padding ->
        LazyColumn(
            modifier = Modifier
                .fillMaxSize()
                .padding(padding),
            contentPadding = PaddingValues(start = 16.dp, end = 16.dp, top = 8.dp, bottom = ListBottomPadding),
            verticalArrangement = Arrangement.spacedBy(16.dp),
        ) {
            // 1. Summary Header Card (Qualitative status, App, Metrics Strip, Endpoints)
            item {
                val statusColor = strategyColor(record)
                SurgeCardSurface(glow = if (record.isFailed || record.isReject) statusColor else null) {
                    Row(
                        modifier = Modifier.fillMaxWidth().padding(start = 16.dp, end = 16.dp, top = 16.dp, bottom = 12.dp),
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
                            )
                        }
                        Surface(
                            shape = CircleShape,
                            color = statusColor.copy(alpha = 0.16f),
                        ) {
                            Text(
                                text = record.statusLabel,
                                style = MaterialTheme.typography.labelSmall,
                                color = statusColor,
                                fontWeight = FontWeight.SemiBold,
                                modifier = Modifier.padding(horizontal = 10.dp, vertical = 5.dp),
                            )
                        }
                    }

                    Row(
                        modifier = Modifier.fillMaxWidth().padding(start = 16.dp, end = 16.dp, bottom = 14.dp),
                        horizontalArrangement = Arrangement.spacedBy(8.dp),
                    ) {
                        RequestMetricTile("↓ 下载", Formatters.formatBytes(record.download), MaterialTheme.colorScheme.primary, Modifier.weight(1f))
                        RequestMetricTile("↑ 上传", Formatters.formatBytes(record.upload), MaterialTheme.colorScheme.tertiary, Modifier.weight(1f))
                        RequestMetricTile("耗时", totalDurationText, MaterialTheme.colorScheme.onSurface, Modifier.weight(1f))
                    }

                    SurgeIndentedDivider(start = 16.dp)
                    SurgeKeyValueRow("Host / SNI", listOfNotNull(record.host, record.sniffHost).distinct().joinToString(" / ").ifBlank { record.displayHost })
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
                    if (record.active) {
                        SurgeIndentedDivider(start = 16.dp)
                        Text(
                            text = "立即断开此连接",
                            style = MaterialTheme.typography.bodyLarge,
                            fontWeight = FontWeight.Medium,
                            color = MaterialTheme.colorScheme.error,
                            textAlign = TextAlign.Center,
                            modifier = Modifier
                                .fillMaxWidth()
                                .clickable(role = Role.Button) { onCloseConnection(record.id) }
                                .padding(vertical = 14.dp),
                        )
                    }
                }
            }

            // 2. Rule & Policy Chain Card + One-Tap Routing Rules
            item {
                SurgeCardSurface {
                    SurgeCardHeader("规则与策略链", Icons.AutoMirrored.Outlined.AltRoute, SurgeTints.Green) {
                        SurgePillButton("复制域名", icon = Icons.Outlined.ContentCopy, onClick = {
                            clipboard.setText(AnnotatedString(record.displayHost))
                            onCopied("已复制 ${record.displayHost}")
                        })
                    }
                    SurgeIndentedDivider(start = 16.dp)
                    val ruleText = buildString {
                        append(record.rule.ifBlank { "—" })
                        if (record.rulePayload.isNotBlank()) append(", ${record.rulePayload}")
                        record.ruleIndex?.let { append(" (#$it)") }
                    }
                    SurgeKeyValueRow("命中规则", ruleText)
                    val hops = record.chains.asReversed()
                    if (hops.isNotEmpty()) {
                        Column(
                            modifier = Modifier.fillMaxWidth().padding(horizontal = 16.dp, vertical = 10.dp),
                            verticalArrangement = Arrangement.spacedBy(6.dp),
                        ) {
                            Text("策略链", style = MaterialTheme.typography.bodyMedium, color = MaterialTheme.colorScheme.onSurfaceVariant)
                            FlowRow(
                                horizontalArrangement = Arrangement.spacedBy(6.dp),
                                verticalArrangement = Arrangement.spacedBy(6.dp),
                            ) {
                                hops.forEachIndexed { idx, hop ->
                                    val hopColor = when {
                                        hop.equals("DIRECT", true) -> MaterialTheme.colorScheme.secondary
                                        hop.startsWith("REJECT", true) -> MaterialTheme.colorScheme.error
                                        idx == hops.lastIndex -> MaterialTheme.colorScheme.primary
                                        else -> MaterialTheme.extraColors.violet
                                    }
                                    MiniTag(hop, hopColor)
                                    if (idx < hops.lastIndex) {
                                        Text(
                                            "→",
                                            style = MaterialTheme.typography.labelSmall,
                                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                                        )
                                    }
                                }
                            }
                        }
                        if (record.dnsMode != null) SurgeIndentedDivider(start = 16.dp)
                    } else {
                        SurgeKeyValueRow("策略链", "—", last = record.dnsMode == null)
                    }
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

                    FlowRow(
                        modifier = Modifier.padding(start = 16.dp, end = 16.dp, top = 4.dp, bottom = 14.dp),
                        horizontalArrangement = Arrangement.spacedBy(8.dp),
                        verticalArrangement = Arrangement.spacedBy(8.dp),
                    ) {
                        SurgePillButton(
                            text = "直连",
                            tint = MaterialTheme.colorScheme.secondary,
                            onClick = { onAddQuickRule("$ruleType,$ruleTarget,DIRECT$ruleSuffix") },
                        )
                        SurgePillButton(
                            text = "静默拒绝",
                            tint = MaterialTheme.colorScheme.error,
                            onClick = { onAddQuickRule("$ruleType,$ruleTarget,REJECT-DROP$ruleSuffix") },
                        )
                        if (firstProxyGroup != null) {
                            SurgePillButton(
                                text = firstProxyGroup,
                                onClick = { onAddQuickRule("$ruleType,$ruleTarget,$firstProxyGroup$ruleSuffix") },
                            )
                        }
                        SurgePillButton(
                            text = "快捷添加规则…",
                            icon = Icons.AutoMirrored.Outlined.Rule,
                            onClick = { quickRuleOpen = true },
                        )
                    }
                }
            }

            // 3. Timing Waterfall Card
            item {
                DetailCard("建连耗时", Icons.Outlined.Timer, SurgeTints.Orange) {
                    TimingWaterfallSection(timing = record.timing)
                }
            }

            // 4. Associated DNS Card
            item {
                DetailCard(
                    title = "关联 DNS 查询 (${associatedDns.size})",
                    icon = Icons.Outlined.Dns,
                    tint = SurgeTints.Blue,
                    trailing = { SurgePillButton("实时探测", onClick = { onProbeDns(record.displayHost) }) },
                ) {
                    if (associatedDns.isEmpty()) {
                        Text(
                            text = if (record.isFakeIp) {
                                "Fake-IP 直接分配地址，没有向上游查询，因此没有记录。点击「实时探测」可查看真实解析结果。"
                            } else {
                                "无关联上游 DNS 记录（可能命中本地 hosts、直连 IP 或代理远端解析）。"
                            },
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
                                            )
                                            Text(
                                                text = "${dns.delayMs} ms" + if (dns.cached) " · 缓存" else "",
                                                style = MaterialTheme.typography.labelSmall,
                                                fontFamily = FontFamily.Monospace,
                                                color = MaterialTheme.colorScheme.primary,
                                            )
                                        }
                                        Text(
                                            text = dns.error.ifBlank { dns.answers.joinToString(", ").ifBlank { dns.rcode } },
                                            style = MaterialTheme.typography.labelSmall,
                                            fontFamily = FontFamily.Monospace,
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

            // 5. MITM HTTP Exchanges Card (at bottom)
            item {
                DetailCard("MITM HTTP 交易 (${exchanges.size})", Icons.Outlined.Http, SurgeTints.Purple) {
                    when {
                        exchangesLoading -> Text(
                            text = "正在加载 HTTP 交易…",
                            style = MaterialTheme.typography.bodySmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                        )

                        exchanges.isEmpty() -> Text(
                            text = if (record.mitm) {
                                "连接已 MITM 解密，但没有开启抓包记录，或者记录已被较新的内容替换。"
                            } else {
                                "此连接未触发 MITM 抓包（需在 MITM 管理页开启抓包并配置目标 Hostname）。"
                            },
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
fun MitmExchangeRowCard(
    exchange: MitmExchangeSummary,
    onClick: () -> Unit,
) {
    val statusColor = when {
        exchange.error.isNotBlank() || exchange.statusClass == "failed" -> MaterialTheme.colorScheme.error
        exchange.status in 200..299 -> MaterialTheme.colorScheme.secondary
        exchange.status in 300..399 -> MaterialTheme.colorScheme.primary
        exchange.status in 400..499 -> MaterialTheme.colorScheme.tertiary
        exchange.status >= 500 -> MaterialTheme.colorScheme.error
        else -> MaterialTheme.colorScheme.onSurfaceVariant
    }
    Surface(
        onClick = onClick,
        shape = SurgeInsetShape,
        color = MaterialTheme.colorScheme.surfaceContainerHigh,
        modifier = Modifier.fillMaxWidth(),
    ) {
        Column(modifier = Modifier.padding(12.dp)) {
            Row(
                modifier = Modifier.fillMaxWidth(),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                MiniTag(text = exchange.method.ifBlank { "HTTP" }, color = MaterialTheme.colorScheme.primary)
                Spacer(Modifier.width(6.dp))
                MiniTag(
                    text = if (exchange.status > 0) exchange.status.toString() else exchange.statusClass.uppercase(),
                    color = statusColor,
                )
                if (exchange.rewritten) {
                    Spacer(Modifier.width(6.dp))
                    MiniTag(text = "REWRITE", color = MaterialTheme.extraColors.violet)
                }
                Spacer(Modifier.weight(1f))
                Text(
                    text = "${exchange.durationMs} ms · ${Formatters.formatBytes(exchange.responseSize)}",
                    style = MaterialTheme.typography.labelSmall,
                    fontFamily = FontFamily.Monospace,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
            }
            Spacer(Modifier.height(4.dp))
            Text(
                text = exchange.path.ifBlank { exchange.url },
                style = MaterialTheme.typography.bodySmall,
                fontFamily = FontFamily.Monospace,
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
                style = MaterialTheme.typography.titleSmall.copy(fontFeatureSettings = "tnum"),
                fontWeight = FontWeight.Bold,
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
    tint: Color,
    trailing: @Composable () -> Unit = {},
    content: @Composable () -> Unit,
) {
    SurgeCardSurface {
        SurgeCardHeader(title, icon, tint, trailing)
        SurgeIndentedDivider(start = 16.dp)
        Column(modifier = Modifier.padding(horizontal = 16.dp, vertical = 12.dp)) { content() }
    }
}
