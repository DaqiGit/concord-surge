package io.concordsurge.ui.dns

import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.clickable
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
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
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.outlined.Clear
import androidx.compose.material.icons.outlined.ContentCopy
import androidx.compose.material.icons.outlined.DeleteSweep
import androidx.compose.material.icons.outlined.Info
import androidx.compose.material.icons.outlined.Search
import androidx.compose.material.icons.outlined.TravelExplore
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.FilterChip
import androidx.compose.material3.HorizontalDivider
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
import androidx.compose.ui.graphics.Color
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
import io.concordsurge.ui.Formatters
import io.concordsurge.ui.MainUiState
import io.concordsurge.ui.requests.MiniTag

@Composable
fun DnsScreen(
    state: MainUiState,
    onQueryChange: (String) -> Unit,
    onFilterModeChange: (DnsFilterMode) -> Unit,
    onOpenProbeDialog: (String) -> Unit,
    onClearDnsCache: () -> Unit,
    onFlushFakeIp: () -> Unit,
    onClearHistory: () -> Unit,
    onAddQuickRule: (String) -> Unit,
    onCopied: (String) -> Unit,
) {
    var showHint by remember { mutableStateOf(true) }
    var selectedRecord by remember { mutableStateOf<DnsRecord?>(null) }

    Column(modifier = Modifier.fillMaxSize()) {
        // Search + Probe + Clear row
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .padding(horizontal = 12.dp, vertical = 8.dp),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(6.dp),
        ) {
            OutlinedTextField(
                value = state.dnsQuery,
                onValueChange = onQueryChange,
                placeholder = { Text("过滤域名 / 上游 DNS / 应答 IP", maxLines = 1) },
                leadingIcon = { Icon(Icons.Outlined.Search, null, Modifier.size(18.dp)) },
                trailingIcon = {
                    if (state.dnsQuery.isNotEmpty()) {
                        IconButton(onClick = { onQueryChange("") }) {
                            Icon(Icons.Outlined.Clear, "清除", Modifier.size(16.dp))
                        }
                    }
                },
                singleLine = true,
                textStyle = MaterialTheme.typography.bodySmall,
                modifier = Modifier.weight(1f),
            )
            IconButton(onClick = { onOpenProbeDialog(state.dnsQuery) }) {
                Icon(
                    imageVector = Icons.Outlined.TravelExplore,
                    contentDescription = "实时 DNS 探测",
                    tint = MaterialTheme.colorScheme.primary,
                )
            }
            IconButton(onClick = onClearHistory) {
                Icon(Icons.Outlined.DeleteSweep, "清空历史")
            }
        }

        // Filter chips + quick maintenance actions
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .horizontalScroll(rememberScrollState())
                .padding(horizontal = 12.dp),
            horizontalArrangement = Arrangement.spacedBy(6.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            DnsFilterMode.entries.forEach { mode ->
                FilterChip(
                    selected = state.dnsFilterMode == mode,
                    onClick = { onFilterModeChange(mode) },
                    label = { Text(mode.label, style = MaterialTheme.typography.labelMedium) },
                )
            }
            OutlinedButton(
                onClick = { onOpenProbeDialog("") },
                contentPadding = PaddingValues(horizontal = 10.dp, vertical = 4.dp),
            ) {
                Text("实时探测", style = MaterialTheme.typography.labelSmall)
            }
            OutlinedButton(
                onClick = onClearDnsCache,
                contentPadding = PaddingValues(horizontal = 10.dp, vertical = 4.dp),
            ) {
                Text("清缓存", style = MaterialTheme.typography.labelSmall)
            }
            OutlinedButton(
                onClick = onFlushFakeIp,
                contentPadding = PaddingValues(horizontal = 10.dp, vertical = 4.dp),
            ) {
                Text("清 Fake-IP", style = MaterialTheme.typography.labelSmall)
            }
        }

        // Collapsible Fake-IP explanation banner
        if (showHint) {
            Surface(
                shape = RoundedCornerShape(8.dp),
                color = MaterialTheme.colorScheme.surfaceContainerHigh,
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(horizontal = 12.dp, vertical = 6.dp),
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
                        text = "Fake-IP 与本地 hosts 分配不进入 dns.watch 实时流；点击「实时探测」可查完整解析与 TTL。",
                        style = MaterialTheme.typography.labelSmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                        modifier = Modifier.weight(1f),
                    )
                    TextButton(
                        onClick = { showHint = false },
                        contentPadding = PaddingValues(horizontal = 6.dp, vertical = 0.dp),
                    ) {
                        Text("收起", style = MaterialTheme.typography.labelSmall)
                    }
                }
            }
        }

        if (state.dnsPage.items.isEmpty()) {
            Box(
                modifier = Modifier
                    .fillMaxSize()
                    .padding(32.dp),
                contentAlignment = Alignment.Center,
            ) {
                Column(horizontalAlignment = Alignment.CenterHorizontally) {
                    Text("暂无 DNS 查询记录", style = MaterialTheme.typography.titleMedium, fontWeight = FontWeight.SemiBold)
                    Spacer(Modifier.height(6.dp))
                    Text(
                        text = "内核发生上游 DNS 或缓存查询后将实时显示于此。",
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                }
            }
        } else {
            LazyColumn(
                modifier = Modifier.fillMaxSize(),
                contentPadding = PaddingValues(bottom = 16.dp),
            ) {
                items(
                    items = state.dnsPage.items,
                    key = { "${it.id}-${it.timeMs}-${it.domain}-${it.qtype}" },
                ) { rec ->
                    CompactDnsRow(rec = rec, onClick = { selectedRecord = rec })
                    HorizontalDivider(
                        color = MaterialTheme.colorScheme.outline.copy(alpha = 0.22f),
                        thickness = 0.5.dp,
                    )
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
        "AAAA" -> Color(0xFFBC8CFF)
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
    AlertDialog(
        onDismissRequest = onDismiss,
        title = {
            Text(
                text = "${rec.domain} [${rec.qtype}]",
                maxLines = 2,
                overflow = TextOverflow.Ellipsis,
            )
        },
        text = {
            Column(
                modifier = Modifier
                    .heightIn(max = 360.dp)
                    .verticalScroll(rememberScrollState()),
                verticalArrangement = Arrangement.spacedBy(6.dp),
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
        },
        confirmButton = {
            TextButton(onClick = onDismiss) { Text("关闭") }
        },
    )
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

    AlertDialog(
        onDismissRequest = onDismiss,
        title = { Text("实时 DNS 探测 (dns.query)") },
        text = {
            Column(
                modifier = Modifier
                    .fillMaxWidth()
                    .heightIn(max = 420.dp)
                    .verticalScroll(rememberScrollState()),
                verticalArrangement = Arrangement.spacedBy(8.dp),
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
                        FilterChip(
                            selected = qtype == t,
                            onClick = { qtype = t },
                            label = { Text(t, style = MaterialTheme.typography.labelSmall) },
                        )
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
                        shape = RoundedCornerShape(8.dp),
                        color = MaterialTheme.colorScheme.surfaceContainerHigh,
                        border = BorderStroke(1.dp, MaterialTheme.colorScheme.outline.copy(alpha = 0.3f)),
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
        },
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
    )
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
