package io.concordsurge.ui.dns

import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.clickable
import androidx.compose.foundation.horizontalScroll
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
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.rememberScrollState
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.outlined.ContentCopy
import androidx.compose.material.icons.outlined.DeleteSweep
import androidx.compose.material.icons.outlined.Dns
import androidx.compose.material.icons.outlined.Info
import androidx.compose.material.icons.outlined.SearchOff
import androidx.compose.material.icons.outlined.TravelExplore
import androidx.compose.material3.Button
import androidx.compose.material3.FilledTonalButton
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalClipboardManager
import androidx.compose.ui.text.AnnotatedString
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import io.concordsurge.shared.model.DnsFilterMode
import io.concordsurge.shared.model.DnsProbeRecord
import io.concordsurge.shared.model.DnsProbeResult
import io.concordsurge.shared.model.DnsRecord
import io.concordsurge.ui.ChipRow
import io.concordsurge.ui.ConcordChip
import io.concordsurge.ui.ConcordDialog
import io.concordsurge.ui.EmptyState
import io.concordsurge.ui.Formatters
import io.concordsurge.ui.ListBottomPadding
import io.concordsurge.ui.MainUiState
import io.concordsurge.ui.MiniTag
import io.concordsurge.ui.SearchField
import io.concordsurge.ui.ThinDivider
import io.concordsurge.ui.rememberNewestFirstListState
import io.concordsurge.ui.theme.ConcordShapes
import io.concordsurge.ui.theme.extraColors

@Composable
fun DnsScreen(
    state: MainUiState,
    onQueryChange: (String) -> Unit,
    onFilterModeChange: (DnsFilterMode) -> Unit,
    onOpenProbeDialog: (String) -> Unit,
    onClearDnsCache: () -> Unit,
    onFlushFakeIp: () -> Unit,
    onClearHistory: () -> Unit,
    onDismissHint: () -> Unit,
    onAddQuickRule: (String) -> Unit,
    onCopied: (String) -> Unit,
) {
    var selectedRecord by remember { mutableStateOf<DnsRecord?>(null) }

    Column(modifier = Modifier.fillMaxSize()) {
        Row(
            modifier = Modifier.fillMaxWidth().padding(start = 16.dp, end = 4.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            SearchField(
                query = state.dnsQuery,
                placeholder = "搜索域名或应答",
                modifier = Modifier.weight(1f),
                onChange = onQueryChange,
            )
            Spacer(Modifier.width(4.dp))
            IconButton(onClick = onClearHistory) {
                Icon(Icons.Outlined.DeleteSweep, "清空历史")
            }
        }
        ChipRow {
            DnsFilterMode.entries.forEach { mode ->
                ConcordChip(mode.label, state.dnsFilterMode == mode) { onFilterModeChange(mode) }
            }
        }
        Row(
            modifier = Modifier.fillMaxWidth().padding(horizontal = 16.dp),
            horizontalArrangement = Arrangement.spacedBy(8.dp),
        ) {
            val padding = PaddingValues(horizontal = 6.dp)
            FilledTonalButton(
                onClick = { onOpenProbeDialog(state.dnsQuery) },
                shape = ConcordShapes.tile,
                contentPadding = padding,
                modifier = Modifier.weight(1.2f),
            ) {
                Icon(Icons.Outlined.TravelExplore, null, Modifier.size(16.dp))
                Spacer(Modifier.width(6.dp))
                Text("实时探测", maxLines = 1)
            }
            OutlinedButton(
                onClick = onClearDnsCache,
                shape = ConcordShapes.tile,
                contentPadding = padding,
                modifier = Modifier.weight(1f),
            ) { Text("清缓存", maxLines = 1) }
            OutlinedButton(
                onClick = onFlushFakeIp,
                shape = ConcordShapes.tile,
                contentPadding = padding,
                modifier = Modifier.weight(1.1f),
            ) { Text("清 Fake-IP", maxLines = 1) }
        }

        // Collapsible Fake-IP explanation banner
        if (!state.dnsHintDismissed) {
            Surface(
                shape = ConcordShapes.tile,
                color = MaterialTheme.colorScheme.surfaceContainerHigh,
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(horizontal = 16.dp, vertical = 6.dp),
            ) {
                Row(
                    modifier = Modifier.padding(horizontal = 10.dp, vertical = 8.dp),
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    Icon(
                        imageVector = Icons.Outlined.Info,
                        contentDescription = null,
                        tint = MaterialTheme.colorScheme.primary,
                        modifier = Modifier.size(16.dp),
                    )
                    Spacer(Modifier.width(8.dp))
                    Text(
                        text = "Fake-IP 和本地 hosts 直接返回地址，不会出现在这里。用「实时探测」可以查看真实解析结果。",
                        style = MaterialTheme.typography.labelSmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                        modifier = Modifier.weight(1f),
                    )
                    TextButton(
                        onClick = onDismissHint,
                        contentPadding = PaddingValues(horizontal = 6.dp, vertical = 0.dp),
                    ) {
                        Text("知道了", style = MaterialTheme.typography.labelSmall)
                    }
                }
            }
        }

        val filtered = state.dnsQuery.isNotBlank() || state.dnsFilterMode != DnsFilterMode.ALL
        if (state.dnsPage.items.isEmpty() && filtered) {
            EmptyState(
                title = "暂无匹配的 DNS 记录",
                summary = "换一个搜索词或筛选条件",
                icon = Icons.Outlined.SearchOff,
                action = {
                    FilledTonalButton(onClick = {
                        onQueryChange("")
                        onFilterModeChange(DnsFilterMode.ALL)
                    }) { Text("清除筛选") }
                },
            )
        } else if (state.dnsPage.items.isEmpty()) {
            EmptyState(
                title = "暂无 DNS 查询记录",
                summary = "启动代理或打开本地代理端口后显示",
                icon = Icons.Outlined.Dns,
            )
        } else {
            LazyColumn(
                state = rememberNewestFirstListState(state.dnsPage.items.first().id),
                modifier = Modifier.fillMaxSize(),
                contentPadding = PaddingValues(bottom = ListBottomPadding),
            ) {
                items(
                    items = state.dnsPage.items,
                    key = { "${it.id}-${it.timeMs}-${it.domain}-${it.qtype}" },
                ) { rec ->
                    CompactDnsRow(rec = rec, onClick = { selectedRecord = rec })
                    ThinDivider()
                }
            }
        }
    }

    selectedRecord?.let { rec ->
        DnsRecordDetailDialog(
            rec = rec,
            onDismiss = { selectedRecord = null },
            onProbe = {
                selectedRecord = null
                onOpenProbeDialog(rec.domain)
            },
            onAddQuickRule = { rule ->
                selectedRecord = null
                onAddQuickRule(rule)
            },
            onCopied = onCopied,
        )
    }
}

@Composable
private fun CompactDnsRow(
    rec: DnsRecord,
    onClick: () -> Unit,
) {
    val qtypeColor = when (rec.qtype.uppercase()) {
        "A" -> MaterialTheme.colorScheme.primary
        "AAAA" -> MaterialTheme.extraColors.violet
        "HTTPS", "SVCB" -> MaterialTheme.colorScheme.secondary
        else -> MaterialTheme.colorScheme.tertiary
    }
    Column(
        modifier = Modifier
            .fillMaxWidth()
            .clickable(onClick = onClick)
            .padding(horizontal = 14.dp, vertical = 10.dp),
    ) {
        Row(
            modifier = Modifier.fillMaxWidth(),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            MiniTag(text = rec.qtype.uppercase(), color = qtypeColor)
            Spacer(Modifier.width(6.dp))
            Text(
                text = rec.domain,
                style = MaterialTheme.typography.bodyMedium,
                fontWeight = FontWeight.Medium,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
                modifier = Modifier.weight(1f),
            )
            if (rec.cached) {
                Spacer(Modifier.width(6.dp))
                MiniTag(text = "CACHE", color = MaterialTheme.colorScheme.secondary)
            }
            Spacer(Modifier.width(6.dp))
            Text(
                text = "${rec.delayMs} ms",
                style = MaterialTheme.typography.labelSmall,
                fontFamily = FontFamily.Monospace,
                color = if (rec.isFailed) MaterialTheme.colorScheme.error else MaterialTheme.colorScheme.primary,
            )
        }
        Spacer(Modifier.height(4.dp))
        Row(
            modifier = Modifier.fillMaxWidth(),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            Text(
                text = rec.error.ifBlank {
                    rec.answers.joinToString(", ").ifBlank { rec.rcode.ifBlank { "NOANSWER" } }
                },
                style = MaterialTheme.typography.bodySmall,
                fontFamily = FontFamily.Monospace,
                color = if (rec.isFailed) MaterialTheme.colorScheme.error else MaterialTheme.colorScheme.onSurfaceVariant,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
                modifier = Modifier.weight(1f),
            )
            Spacer(Modifier.width(8.dp))
            Text(
                text = Formatters.formatClock(rec.timeMs),
                style = MaterialTheme.typography.labelSmall,
                fontFamily = FontFamily.Monospace,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
            )
        }
        Spacer(Modifier.height(2.dp))
        Row(
            horizontalArrangement = Arrangement.spacedBy(6.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            MiniTag(text = rec.initiator, color = MaterialTheme.colorScheme.onSurfaceVariant)
            if (rec.upstream.isNotBlank()) {
                Text(
                    text = rec.upstream,
                    style = MaterialTheme.typography.labelSmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                )
            }
        }
    }
}

@OptIn(ExperimentalLayoutApi::class)
@Composable
private fun DnsRecordDetailDialog(
    rec: DnsRecord,
    onDismiss: () -> Unit,
    onProbe: () -> Unit,
    onAddQuickRule: (String) -> Unit,
    onCopied: (String) -> Unit,
) {
    val clipboard = LocalClipboardManager.current
    ConcordDialog(
        title = "${rec.domain} [${rec.qtype}]",
        onDismiss = onDismiss,
        confirmButton = { TextButton(onClick = onDismiss) { Text("关闭") } },
    ) {
        Text("发起方：${rec.initiator} · 耗时：${rec.delayMs} ms" + if (rec.cached) " (缓存命中)" else "", style = MaterialTheme.typography.bodySmall)
        if (rec.upstream.isNotBlank()) {
            Text("上游 DNS：${rec.upstream}", style = MaterialTheme.typography.bodySmall, fontFamily = FontFamily.Monospace)
        }
        if (rec.rcode.isNotBlank()) {
            Text("RCode：${rec.rcode}", style = MaterialTheme.typography.bodySmall, fontFamily = FontFamily.Monospace)
        }
        if (rec.error.isNotBlank()) {
            Text("错误：${rec.error}", style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.error)
        }
        if (rec.answers.isNotEmpty()) {
            Text("应答记录 (${rec.answers.size})：", style = MaterialTheme.typography.labelMedium, fontWeight = FontWeight.SemiBold)
            rec.answers.forEach { ans ->
                Text("• $ans", style = MaterialTheme.typography.bodySmall, fontFamily = FontFamily.Monospace)
            }
        }
        Spacer(Modifier.height(6.dp))
        FlowRow(
            horizontalArrangement = Arrangement.spacedBy(8.dp),
            verticalArrangement = Arrangement.spacedBy(6.dp),
        ) {
            OutlinedButton(
                onClick = {
                    clipboard.setText(AnnotatedString(rec.domain))
                    onCopied("已复制 ${rec.domain}")
                },
                contentPadding = PaddingValues(horizontal = 10.dp, vertical = 4.dp),
            ) {
                Icon(Icons.Outlined.ContentCopy, null, Modifier.size(14.dp))
                Spacer(Modifier.width(4.dp))
                Text("复制域名", style = MaterialTheme.typography.labelSmall)
            }
            OutlinedButton(
                onClick = onProbe,
                contentPadding = PaddingValues(horizontal = 10.dp, vertical = 4.dp),
            ) {
                Text("探测 TTL", style = MaterialTheme.typography.labelSmall)
            }
            OutlinedButton(
                onClick = { onAddQuickRule("DOMAIN,${rec.domain},DIRECT") },
                contentPadding = PaddingValues(horizontal = 10.dp, vertical = 4.dp),
            ) {
                Text("直连", style = MaterialTheme.typography.labelSmall)
            }
            OutlinedButton(
                onClick = { onAddQuickRule("DOMAIN,${rec.domain},PROXY") },
                contentPadding = PaddingValues(horizontal = 10.dp, vertical = 4.dp),
            ) {
                Text("代理", style = MaterialTheme.typography.labelSmall)
            }
            OutlinedButton(
                onClick = { onAddQuickRule("DOMAIN,${rec.domain},REJECT") },
                contentPadding = PaddingValues(horizontal = 10.dp, vertical = 4.dp),
            ) {
                Text("拒绝", style = MaterialTheme.typography.labelSmall)
            }
        }
    }
}

@Composable
fun DnsProbeDialog(
    initialDomain: String,
    loading: Boolean,
    result: DnsProbeResult?,
    error: String?,
    onDismiss: () -> Unit,
    onRunProbe: (domain: String, qtype: String) -> Unit,
) {
    var domain by remember(initialDomain) { mutableStateOf(initialDomain) }
    var qtype by remember { mutableStateOf("A") }
    val qtypes = listOf("A", "AAAA", "HTTPS", "TXT", "CNAME")

    ConcordDialog(
        title = "实时 DNS 探测",
        onDismiss = onDismiss,
        confirmButton = {
            Button(
                onClick = { if (domain.isNotBlank()) onRunProbe(domain.trim(), qtype) },
                enabled = !loading && domain.isNotBlank(),
            ) {
                Text("查询")
            }
        },
        dismissButton = {
            TextButton(onClick = onDismiss) { Text("关闭") }
        },
    ) {
        OutlinedTextField(
            value = domain,
            onValueChange = { domain = it },
            label = { Text("域名") },
            placeholder = { Text("example.com") },
            singleLine = true,
            modifier = Modifier.fillMaxWidth(),
        )
        Row(
            modifier = Modifier.horizontalScroll(rememberScrollState()),
            horizontalArrangement = Arrangement.spacedBy(6.dp),
        ) {
            qtypes.forEach { t ->
                ConcordChip(t, qtype == t) { qtype = t }
            }
        }

        if (loading) {
            Text("正在向 Concord DNS 引擎查询…", style = MaterialTheme.typography.bodySmall)
        }
        if (!error.isNullOrBlank()) {
            Text("错误：$error", style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.error)
        }
        result?.let { res ->
            Surface(
                shape = ConcordShapes.tile,
                color = MaterialTheme.colorScheme.surfaceContainerHigh,
                border = BorderStroke(1.dp, MaterialTheme.colorScheme.outlineVariant),
                modifier = Modifier.fillMaxWidth(),
            ) {
                Column(
                    modifier = Modifier.padding(10.dp),
                    verticalArrangement = Arrangement.spacedBy(6.dp),
                ) {
                    val flags = buildList {
                        if (res.recursionDesired) add("RD")
                        if (res.recursionAvailable) add("RA")
                        if (res.authenticData) add("AD")
                        if (res.checkingDisabled) add("CD")
                        if (res.truncated) add("TC")
                    }.joinToString(" ")
                    Text(
                        text = "RCode: ${Formatters.rcodeLabel(res.rcode)} (${res.rcode}) · Flags: ${flags.ifBlank { "—" }}",
                        style = MaterialTheme.typography.labelSmall,
                        fontFamily = FontFamily.Monospace,
                        color = MaterialTheme.colorScheme.primary,
                    )
                    ProbeRecordSection("Answers", res.answers)
                    ProbeRecordSection("Authorities", res.authorities)
                    ProbeRecordSection("Additionals", res.additionals)
                }
            }
        }
    }
}

@Composable
private fun ProbeRecordSection(title: String, records: List<DnsProbeRecord>) {
    if (records.isEmpty()) return
    Text(
        text = "$title (${records.size})",
        style = MaterialTheme.typography.labelSmall,
        fontWeight = FontWeight.SemiBold,
    )
    records.forEach { r ->
        Text(
            text = "${Formatters.rtypeLabel(r.rtype)}  TTL=${r.ttl}s  ${r.data}",
            style = MaterialTheme.typography.bodySmall,
            fontFamily = FontFamily.Monospace,
        )
    }
}
