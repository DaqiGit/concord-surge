package io.concordsurge.ui.requests

import androidx.compose.foundation.BorderStroke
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
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.outlined.ArrowBack
import androidx.compose.material.icons.outlined.Close
import androidx.compose.material.icons.outlined.ContentCopy
import androidx.compose.material.icons.outlined.Dns
import androidx.compose.material.icons.outlined.Http
import androidx.compose.material3.Card
import androidx.compose.material3.CardDefaults
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.FilledTonalButton
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TopAppBar
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalClipboardManager
import androidx.compose.ui.text.AnnotatedString
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import io.concordsurge.data.AppInfoCache
import io.concordsurge.data.AppVisualInfo
import io.concordsurge.shared.model.DnsRecord
import io.concordsurge.shared.model.MitmExchangeSummary
import io.concordsurge.shared.model.RequestRecord
import io.concordsurge.ui.Formatters

@OptIn(ExperimentalMaterial3Api::class, ExperimentalLayoutApi::class)
@Composable
fun RequestDetailScreen(
    record: RequestRecord,
    associatedDns: List<DnsRecord>,
    exchanges: List<MitmExchangeSummary>,
    exchangesLoading: Boolean,
    appInfoCache: AppInfoCache,
    onBack: () -> Unit,
    onCloseConnection: (Long) -> Unit,
    onAddQuickRule: (String) -> Unit,
    onProbeDns: (String) -> Unit,
    onOpenExchange: (Long) -> Unit,
    onCopied: (String) -> Unit,
) {
    val clipboard = LocalClipboardManager.current
    var appInfo by remember(record.process) { mutableStateOf<AppVisualInfo?>(appInfoCache.getCached(record.process)) }
    LaunchedEffect(record.process) {
        if (!record.process.isNullOrBlank()) {
            appInfo = appInfoCache.load(record.process)
        }
    }

    val totalDurationText = remember(record) {
        val endMs = record.end?.endedAt ?: 0L
        when {
            record.active -> "活跃中 (${Formatters.formatDurationMs((System.currentTimeMillis() - record.startMs).coerceAtLeast(0L))})"
            endMs > record.startMs && record.startMs > 0L -> Formatters.formatDurationMs(endMs - record.startMs)
            else -> "—"
        }
    }

    Scaffold(
        topBar = {
            TopAppBar(
                title = {
                    Text(
                        text = record.displayHost,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis,
                        fontWeight = FontWeight.SemiBold,
                    )
                },
                navigationIcon = {
                    IconButton(onClick = onBack) {
                        Icon(Icons.AutoMirrored.Outlined.ArrowBack, "返回")
                    }
                },
                actions = {
                    if (record.active) {
                        IconButton(onClick = { onCloseConnection(record.id) }) {
                            Icon(Icons.Outlined.Close, "断开连接", tint = MaterialTheme.colorScheme.error)
                        }
                    }
                },
            )
        },
    ) { padding ->
        LazyColumn(
            modifier = Modifier
                .fillMaxSize()
                .padding(padding),
            contentPadding = PaddingValues(16.dp),
            verticalArrangement = Arrangement.spacedBy(12.dp),
        ) {
            // 1. Summary Header Card (Qualitative status, App, Endpoints, Traffic)
            item {
                DetailCard {
                    Row(
                        modifier = Modifier.fillMaxWidth(),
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
                        val statusColor = strategyColor(record)
                        Surface(
                            shape = RoundedCornerShape(8.dp),
                            color = statusColor.copy(alpha = 0.16f),
                        ) {
                            Text(
                                text = when {
                                    record.active -> "ACTIVE"
                                    record.failure != null -> "FAILED · ${record.failure!!.kind}"
                                    else -> record.end?.reason?.uppercase() ?: "CLOSED"
                                },
                                style = MaterialTheme.typography.labelSmall,
                                color = statusColor,
                                fontWeight = FontWeight.SemiBold,
                                modifier = Modifier.padding(horizontal = 8.dp, vertical = 4.dp),
                            )
                        }
                    }

                    Spacer(Modifier.height(12.dp))
                    KeyValueRow("Host / SNI", listOfNotNull(record.host, record.sniffHost).distinct().joinToString(" / ").ifBlank { record.displayHost })
                    KeyValueRow("目标地址", "${record.destinationIp ?: "—"}:${record.destinationPort}")
                    KeyValueRow("源地址", "${record.sourceIp}:${record.sourcePort}")
                    KeyValueRow("协议 / 入站", "${record.displayProtocol} (${record.network.uppercase()}) · ${record.inboundType}")
                    KeyValueRow("耗时", totalDurationText)
                    KeyValueRow("流量", "↑ ${Formatters.formatBytes(record.upload)}  ↓ ${Formatters.formatBytes(record.download)}")
                    record.failure?.let { f ->
                        Spacer(Modifier.height(4.dp))
                        Text(
                            text = "拨号失败 (${f.kind})：${f.message}",
                            style = MaterialTheme.typography.bodySmall,
                            color = MaterialTheme.colorScheme.error,
                        )
                    }
                    record.end?.message?.takeIf { it.isNotBlank() && record.failure == null }?.let { msg ->
                        Spacer(Modifier.height(4.dp))
                        Text(
                            text = "关闭信息：$msg",
                            style = MaterialTheme.typography.bodySmall,
                            color = MaterialTheme.colorScheme.error,
                        )
                    }
                    if (record.active) {
                        Spacer(Modifier.height(8.dp))
                        OutlinedButton(
                            onClick = { onCloseConnection(record.id) },
                            modifier = Modifier.fillMaxWidth(),
                        ) {
                            Text("立即断开此连接", color = MaterialTheme.colorScheme.error)
                        }
                    }
                }
            }

            // 2. Rule & Policy Chain Card + One-Tap Routing Rules
            item {
                DetailCard {
                    Text(
                        text = "规则与策略链",
                        style = MaterialTheme.typography.titleSmall,
                        fontWeight = FontWeight.SemiBold,
                    )
                    Spacer(Modifier.height(8.dp))
                    val ruleText = buildString {
                        append(record.rule.ifBlank { "—" })
                        if (record.rulePayload.isNotBlank()) append(", ${record.rulePayload}")
                        record.ruleIndex?.let { append(" (#$it)") }
                    }
                    KeyValueRow("命中规则", ruleText)
                    val visualChain = record.chains.asReversed().joinToString(" → ").ifBlank { "—" }
                    KeyValueRow("策略链", visualChain)
                    if (record.dnsMode != null) {
                        KeyValueRow("DNS 模式", record.dnsMode!!)
                    }

                    Spacer(Modifier.height(10.dp))
                    val targetHost = record.displayHost
                    val isIp = targetHost.matches(Regex("""^[\d.:a-fA-F]+$"""))
                    val ruleType = if (isIp) "IP-CIDR" else "DOMAIN"
                    val ruleTarget = if (isIp && !targetHost.contains("/")) {
                        if (targetHost.contains(":")) "$targetHost/128" else "$targetHost/32"
                    } else {
                        targetHost
                    }

                    FlowRow(
                        horizontalArrangement = Arrangement.spacedBy(8.dp),
                        verticalArrangement = Arrangement.spacedBy(6.dp),
                    ) {
                        OutlinedButton(
                            onClick = {
                                clipboard.setText(AnnotatedString(targetHost))
                                onCopied("已复制 $targetHost")
                            },
                            contentPadding = PaddingValues(horizontal = 10.dp, vertical = 6.dp),
                        ) {
                            Icon(Icons.Outlined.ContentCopy, null, Modifier.size(14.dp))
                            Spacer(Modifier.width(4.dp))
                            Text("复制域名", style = MaterialTheme.typography.labelMedium)
                        }
                        FilledTonalButton(
                            onClick = { onAddQuickRule("$ruleType,$ruleTarget,DIRECT") },
                            contentPadding = PaddingValues(horizontal = 10.dp, vertical = 6.dp),
                        ) {
                            Text("一键直连", style = MaterialTheme.typography.labelMedium)
                        }
                        FilledTonalButton(
                            onClick = { onAddQuickRule("$ruleType,$ruleTarget,PROXY") },
                            contentPadding = PaddingValues(horizontal = 10.dp, vertical = 6.dp),
                        ) {
                            Text("一键代理", style = MaterialTheme.typography.labelMedium)
                        }
                        OutlinedButton(
                            onClick = { onAddQuickRule("$ruleType,$ruleTarget,REJECT") },
                            contentPadding = PaddingValues(horizontal = 10.dp, vertical = 6.dp),
                        ) {
                            Text("一键拒绝", style = MaterialTheme.typography.labelMedium, color = MaterialTheme.colorScheme.tertiary)
                        }
                    }
                }
            }

            // 3. Timing Waterfall + Associated DNS Card
            item {
                DetailCard {
                    TimingWaterfallSection(timing = record.timing)

                    Spacer(Modifier.height(12.dp))
                    HorizontalDivider(color = MaterialTheme.colorScheme.outline.copy(alpha = 0.3f))
                    Spacer(Modifier.height(10.dp))

                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        horizontalArrangement = Arrangement.SpaceBetween,
                        verticalAlignment = Alignment.CenterVertically,
                    ) {
                        Row(verticalAlignment = Alignment.CenterVertically) {
                            Icon(Icons.Outlined.Dns, null, Modifier.size(16.dp), tint = MaterialTheme.colorScheme.primary)
                            Spacer(Modifier.width(6.dp))
                            Text(
                                text = "关联 DNS 查询 (${associatedDns.size})",
                                style = MaterialTheme.typography.titleSmall,
                                fontWeight = FontWeight.SemiBold,
                            )
                        }
                        OutlinedButton(
                            onClick = { onProbeDns(record.displayHost) },
                            contentPadding = PaddingValues(horizontal = 10.dp, vertical = 4.dp),
                        ) {
                            Text("dns.query 探测", style = MaterialTheme.typography.labelSmall)
                        }
                    }

                    Spacer(Modifier.height(6.dp))
                    if (associatedDns.isEmpty()) {
                        Text(
                            text = if (record.isFakeIp) {
                                "此连接使用 Fake-IP 分配，内核不触发上游 dns.watch 记录；可点击右上角「dns.query 探测」查看实时解析与 TTL。"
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
                                    shape = RoundedCornerShape(8.dp),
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
                                                text = "${dns.delayMs} ms" + if (dns.cached) " · CACHE" else "",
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

            // 4. MITM HTTP Exchanges Card (at bottom)
            item {
                DetailCard {
                    Row(verticalAlignment = Alignment.CenterVertically) {
                        Icon(Icons.Outlined.Http, null, Modifier.size(18.dp), tint = Color(0xFFBC8CFF))
                        Spacer(Modifier.width(6.dp))
                        Text(
                            text = "MITM HTTP 交易 (${exchanges.size})",
                            style = MaterialTheme.typography.titleSmall,
                            fontWeight = FontWeight.SemiBold,
                        )
                    }
                    Spacer(Modifier.height(8.dp))
                    when {
                        exchangesLoading -> Text(
                            text = "正在加载 HTTP 交易…",
                            style = MaterialTheme.typography.bodySmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                        )

                        exchanges.isEmpty() -> Text(
                            text = if (record.mitm) {
                                "连接已 MITM 解密，但当前未开启 MITM 抓包记录或交易已从捕获池淘汰。"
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
        shape = RoundedCornerShape(10.dp),
        color = MaterialTheme.colorScheme.surfaceContainerHigh,
        modifier = Modifier
            .fillMaxWidth()
            .clickable(onClick = onClick),
    ) {
        Column(modifier = Modifier.padding(10.dp)) {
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
                    MiniTag(text = "REWRITE", color = Color(0xFFBC8CFF))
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
private fun DetailCard(content: @Composable () -> Unit) {
    Card(
        shape = RoundedCornerShape(14.dp),
        colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surfaceContainer),
        border = BorderStroke(1.dp, MaterialTheme.colorScheme.outline.copy(alpha = 0.35f)),
    ) {
        Column(modifier = Modifier.padding(14.dp)) {
            content()
        }
    }
}

@Composable
private fun KeyValueRow(key: String, value: String) {
    Row(
        modifier = Modifier
            .fillMaxWidth()
            .padding(vertical = 2.dp),
        horizontalArrangement = Arrangement.SpaceBetween,
    ) {
        Text(
            text = key,
            style = MaterialTheme.typography.bodySmall,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
            modifier = Modifier.width(88.dp),
        )
        Text(
            text = value,
            style = MaterialTheme.typography.bodySmall,
            fontFamily = FontFamily.Monospace,
            modifier = Modifier.weight(1f),
        )
    }
}
