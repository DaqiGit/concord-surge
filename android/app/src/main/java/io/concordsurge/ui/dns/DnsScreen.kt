package io.concordsurge.ui.dns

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
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.systemBarsPadding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.foundation.rememberScrollState
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.outlined.ContentCopy
import androidx.compose.material.icons.outlined.DeleteSweep
import androidx.compose.material.icons.outlined.Dns
import androidx.compose.material.icons.outlined.Info
import androidx.compose.material.icons.outlined.SearchOff
import androidx.compose.material.icons.outlined.TravelExplore
import androidx.compose.material3.Button
import androidx.compose.material3.MaterialTheme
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
import io.concordsurge.ui.ConcordDialog
import io.concordsurge.ui.EmptyState
import io.concordsurge.ui.Formatters
import io.concordsurge.ui.ListBottomPadding
import io.concordsurge.ui.MainUiState
import io.concordsurge.ui.MiniTag
import io.concordsurge.ui.SurgeCardSurface
import io.concordsurge.ui.SurgeCircleActionButton
import io.concordsurge.ui.SurgeFilterPill
import io.concordsurge.ui.SurgeIndentedDivider
import io.concordsurge.ui.SurgeInsetShape
import io.concordsurge.ui.SurgePageHeader
import io.concordsurge.ui.SurgePillButton
import io.concordsurge.ui.SurgeRowBadgeIcon
import io.concordsurge.ui.SurgeSearchBar
import io.concordsurge.ui.SurgeTabBottomPadding
import io.concordsurge.ui.SurgeTabPage
import io.concordsurge.ui.SurgeTints
import io.concordsurge.ui.rememberNewestFirstListState
import io.concordsurge.ui.surgeGroupedRow
import io.concordsurge.ui.theme.extraColors

/** Without [onBack] this is a tab, with it a page of its own that keeps clear of the system bars. */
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
    onBack: (() -> Unit)? = null,
) {
    // On top of the tabs the page has the screen to itself; as a tab it ends below the floating bar.
    val bottomPadding = if (onBack == null) SurgeTabBottomPadding else ListBottomPadding
    var selectedRecord by remember { mutableStateOf<DnsRecord?>(null) }

    SurgeTabPage(if (onBack == null) Modifier else Modifier.systemBarsPadding()) {
        Column(modifier = Modifier.fillMaxSize()) {
            SurgePageHeader(title = "DNS", onBack = onBack) {
                SurgeCircleActionButton(Icons.Outlined.DeleteSweep, "清空历史", onClearHistory)
            }
            SurgeSearchBar(
                query = state.dnsQuery,
                placeholder = "搜索域名或应答",
                modifier = Modifier.padding(horizontal = 16.dp),
                onChange = onQueryChange,
            )
            ChipRow(Modifier.padding(vertical = 2.dp)) {
                DnsFilterMode.entries.forEach { mode ->
                    SurgeFilterPill(mode.label, state.dnsFilterMode == mode) { onFilterModeChange(mode) }
                }
            }
            ChipRow {
                SurgePillButton("实时探测", { onOpenProbeDialog(state.dnsQuery) }, icon = Icons.Outlined.TravelExplore)
                SurgePillButton("清缓存", onClearDnsCache, tint = MaterialTheme.colorScheme.onSurfaceVariant)
                SurgePillButton("清 Fake-IP", onFlushFakeIp, tint = MaterialTheme.colorScheme.onSurfaceVariant)
            }

            // Collapsible Fake-IP explanation banner
            if (!state.dnsHintDismissed) {
                SurgeCardSurface(
                    modifier = Modifier.padding(horizontal = 16.dp, vertical = 6.dp),
                ) {
                    Row(
                        modifier = Modifier.padding(horizontal = 14.dp, vertical = 10.dp),
                        verticalAlignment = Alignment.CenterVertically,
                    ) {
                        SurgeRowBadgeIcon(Icons.Outlined.Info, SurgeTints.Blue)
                        Spacer(Modifier.width(12.dp))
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
            if (state.dnsPage.items.isEmpty()) {
                Box(Modifier.padding(bottom = bottomPadding)) {
                    if (filtered) EmptyState(
                        title = "暂无匹配的 DNS 记录",
                        summary = "换一个搜索词或筛选条件",
                        icon = Icons.Outlined.SearchOff,
                        action = {
                            SurgePillButton("清除筛选", onClick = {
                                onQueryChange("")
                                onFilterModeChange(DnsFilterMode.ALL)
                            })
                        },
                    ) else EmptyState(
                        title = "暂无 DNS 查询记录",
                        summary = "启动代理或打开本地代理端口后显示",
                        icon = Icons.Outlined.Dns,
                    )
                }
            } else {
                LazyColumn(
                    state = rememberNewestFirstListState(state.dnsPage.items.first().id),
                    modifier = Modifier.fillMaxSize(),
                    contentPadding = PaddingValues(start = 16.dp, end = 16.dp, top = 4.dp, bottom = bottomPadding),
                ) {
                    itemsIndexed(
                        items = state.dnsPage.items,
                        key = { _, it -> "${it.id}-${it.timeMs}-${it.domain}-${it.qtype}" },
                    ) { index, rec ->
                        Column(Modifier.surgeGroupedRow(index, state.dnsPage.items.size)) {
                            CompactDnsRow(rec = rec, onClick = { selectedRecord = rec })
                            if (index < state.dnsPage.items.lastIndex) SurgeIndentedDivider(start = 16.dp)
                        }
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
            .padding(horizontal = 16.dp, vertical = 11.dp),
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
        FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            SurgePillButton(
                text = "复制域名",
                icon = Icons.Outlined.ContentCopy,
                tint = MaterialTheme.colorScheme.onSurfaceVariant,
                onClick = {
                    clipboard.setText(AnnotatedString(rec.domain))
                    onCopied("已复制 ${rec.domain}")
                },
            )
            SurgePillButton("探测 TTL", onProbe, tint = MaterialTheme.colorScheme.onSurfaceVariant)
            SurgePillButton(
                text = "直连",
                tint = MaterialTheme.colorScheme.secondary,
                onClick = { onAddQuickRule("DOMAIN,${rec.domain},DIRECT") },
            )
            SurgePillButton("代理", { onAddQuickRule("DOMAIN,${rec.domain},PROXY") })
            SurgePillButton(
                text = "拒绝",
                tint = MaterialTheme.colorScheme.error,
                onClick = { onAddQuickRule("DOMAIN,${rec.domain},REJECT") },
            )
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
                SurgeFilterPill(t, qtype == t) { qtype = t }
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
                shape = SurgeInsetShape,
                color = MaterialTheme.colorScheme.surfaceContainerHigh,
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
