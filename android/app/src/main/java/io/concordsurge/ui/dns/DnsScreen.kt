package io.concordsurge.ui.dns

import androidx.activity.compose.BackHandler
import androidx.compose.animation.AnimatedContent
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
import androidx.compose.foundation.layout.systemBarsPadding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.outlined.Rule
import androidx.compose.material.icons.outlined.CleaningServices
import androidx.compose.material.icons.outlined.Code
import androidx.compose.material.icons.outlined.ContentCopy
import androidx.compose.material.icons.outlined.DeleteSweep
import androidx.compose.material.icons.outlined.Dns
import androidx.compose.material.icons.outlined.Info
import androidx.compose.material.icons.outlined.LayersClear
import androidx.compose.material.icons.outlined.SearchOff
import androidx.compose.material.icons.outlined.TravelExplore
import androidx.compose.material.icons.rounded.MoreHoriz
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalClipboardManager
import androidx.compose.ui.text.AnnotatedString
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import io.concordsurge.data.dns.DnsUpstreamTestState
import io.concordsurge.shared.model.DnsConfigState
import io.concordsurge.shared.model.DnsFilterMode
import io.concordsurge.shared.model.DnsProbeRecord
import io.concordsurge.shared.model.DnsProbeResult
import io.concordsurge.shared.model.DnsRecord
import io.concordsurge.ui.ChipRow
import io.concordsurge.ui.ConcordDialog
import io.concordsurge.ui.ConcordMenu
import io.concordsurge.ui.ConcordSheet
import io.concordsurge.ui.DiscardChangesDialog
import io.concordsurge.ui.EmptyState
import io.concordsurge.ui.Formatters
import io.concordsurge.ui.ListBottomPadding
import io.concordsurge.ui.MainUiState
import io.concordsurge.ui.MiniTag
import io.concordsurge.ui.SurgeCardSurface
import io.concordsurge.ui.SurgeCircleButton
import io.concordsurge.ui.SurgeFilterPill
import io.concordsurge.ui.SurgeIndentedDivider
import io.concordsurge.ui.SurgeInsetGroup
import io.concordsurge.ui.SurgeInsetShape
import io.concordsurge.ui.SurgeKeyValueRow
import io.concordsurge.ui.SurgePageHeader
import io.concordsurge.ui.SurgePillButton
import io.concordsurge.ui.SurgePillSegments
import io.concordsurge.ui.SurgeRowGlyph
import io.concordsurge.ui.SurgeSearchBar
import io.concordsurge.ui.SurgeTabPage
import io.concordsurge.ui.SurgeTextField
import io.concordsurge.ui.rememberNewestFirstListState
import io.concordsurge.ui.rules.QuickAddRuleSheet
import io.concordsurge.ui.rules.QuickRuleTargetContext
import io.concordsurge.ui.rules.firstProfileProxyGroup
import io.concordsurge.ui.surgeGroupedRow
import io.concordsurge.ui.theme.LocalReducedMotion
import io.concordsurge.ui.theme.SurgeIcon
import io.concordsurge.ui.theme.SurgeMotion
import io.concordsurge.ui.theme.telemetryColors

private enum class DnsSection(val label: String) {
    CONFIG("DNS 设置"),
    QUERIES("查询记录"),
}

@Composable
fun DnsScreen(
    state: MainUiState,
    availableTargets: List<String>,
    mitmEnabled: Boolean,
    onQueryChange: (String) -> Unit,
    onFilterModeChange: (DnsFilterMode) -> Unit,
    onOpenProbeDialog: (String) -> Unit,
    onClearDnsCache: () -> Unit,
    onFlushFakeIp: () -> Unit,
    onClearHistory: () -> Unit,
    onDismissHint: () -> Unit,
    onSaveDnsConfig: (DnsConfigState) -> Unit,
    onTestDnsUpstream: suspend (String) -> DnsUpstreamTestState,
    onOpenYamlEditor: () -> Unit,
    onAddQuickRule: (String) -> Unit,
    onAddTemporaryRule: (String) -> Unit,
    onCopied: (String) -> Unit,
    onBack: () -> Unit,
) {
    var activeSection by rememberSaveable { mutableStateOf(DnsSection.CONFIG) }
    var lastSyncedConfig by remember { mutableStateOf(state.dnsConfig) }
    var draft by remember { mutableStateOf(state.dnsConfig) }
    var wasSaving by remember { mutableStateOf(false) }
    var discardConfirmOpen by remember { mutableStateOf(false) }
    var selectedRecord by remember { mutableStateOf<DnsRecord?>(null) }
    var quickRuleTarget by remember { mutableStateOf<QuickRuleTargetContext?>(null) }
    var menuOpen by remember { mutableStateOf(false) }
    val reducedMotion = LocalReducedMotion.current
    val firstProxyGroup = remember(availableTargets) { firstProfileProxyGroup(availableTargets) }

    LaunchedEffect(state.dnsConfig, state.dnsConfigSaving, state.dnsConfigError) {
        val justSaved = wasSaving && !state.dnsConfigSaving && state.dnsConfigError == null
        wasSaving = state.dnsConfigSaving
        if (justSaved) {
            draft = state.dnsConfig
            lastSyncedConfig = state.dnsConfig
        } else if (!state.dnsConfigSaving && state.dnsConfig != lastSyncedConfig) {
            if (draft == lastSyncedConfig) {
                draft = state.dnsConfig
            }
            lastSyncedConfig = state.dnsConfig
        }
    }

    val isDirty = draft != state.dnsConfig
    fun requestBack() {
        if (isDirty) discardConfirmOpen = true else onBack()
    }
    BackHandler(enabled = isDirty) { discardConfirmOpen = true }

    SurgeTabPage(Modifier.systemBarsPadding()) {
        Column(modifier = Modifier.fillMaxSize()) {
            SurgePageHeader(
                title = "DNS",
                subtitle = when (activeSection) {
                    DnsSection.CONFIG -> buildString {
                        append(if (state.dnsConfig.enable) state.dnsConfig.enhancedMode else "未启用")
                        if (state.dnsConfig.nameserver.isNotEmpty()) {
                            append(" · ${state.dnsConfig.nameserver.size} 个上游")
                        }
                    }
                    DnsSection.QUERIES -> if (state.dnsPage.items.isNotEmpty()) "${state.dnsPage.items.size} 条查询记录" else null
                },
                onBack = ::requestBack,
            ) {
                SurgeCircleButton(
                    icon = Icons.Outlined.TravelExplore,
                    contentDescription = "实时探测",
                    isPrimary = true,
                    onClick = { onOpenProbeDialog(state.dnsQuery) },
                )
                Box {
                    SurgeCircleButton(Icons.Rounded.MoreHoriz, "DNS 操作", onClick = { menuOpen = true })
                    ConcordMenu(expanded = menuOpen, onDismissRequest = { menuOpen = false }) {
                        DropdownMenuItem(
                            text = { Text("清空 DNS 缓存") },
                            leadingIcon = { Icon(Icons.Outlined.CleaningServices, contentDescription = null) },
                            onClick = {
                                menuOpen = false
                                onClearDnsCache()
                            },
                        )
                        DropdownMenuItem(
                            text = { Text("清空 Fake-IP 映射") },
                            leadingIcon = { Icon(Icons.Outlined.LayersClear, contentDescription = null) },
                            onClick = {
                                menuOpen = false
                                onFlushFakeIp()
                            },
                        )
                        DropdownMenuItem(
                            text = { Text("编辑原始 YAML") },
                            leadingIcon = { Icon(Icons.Outlined.Code, contentDescription = null) },
                            onClick = {
                                menuOpen = false
                                onOpenYamlEditor()
                            },
                        )
                        DropdownMenuItem(
                            text = { Text("清空查询历史", color = MaterialTheme.telemetryColors.critical) },
                            leadingIcon = {
                                Icon(
                                    Icons.Outlined.DeleteSweep,
                                    contentDescription = null,
                                    tint = MaterialTheme.telemetryColors.critical,
                                )
                            },
                            onClick = {
                                menuOpen = false
                                onClearHistory()
                            },
                        )
                    }
                }
            }

            SurgePillSegments(
                options = DnsSection.entries,
                selected = activeSection,
                label = { sec ->
                    if (sec == DnsSection.QUERIES && state.dnsPage.items.isNotEmpty()) {
                        "${sec.label} (${state.dnsPage.items.size})"
                    } else {
                        sec.label
                    }
                },
                modifier = Modifier.padding(start = 16.dp, end = 16.dp, bottom = 10.dp),
                onSelect = { activeSection = it },
            )

            AnimatedContent(
                targetState = activeSection,
                transitionSpec = {
                    if (reducedMotion) SurgeMotion.reducedFade() else SurgeMotion.sectionCrossfade()
                },
                label = "dnsSectionCrossfade",
                modifier = Modifier.weight(1f),
            ) { section ->
                if (section == DnsSection.CONFIG) {
                    DnsConfigEditorPane(
                        saved = state.dnsConfig,
                        draft = draft,
                        loading = state.dnsConfigLoading,
                        saving = state.dnsConfigSaving,
                        error = state.dnsConfigError,
                        onDraftChange = { draft = it },
                        onSave = onSaveDnsConfig,
                        onReset = { draft = state.dnsConfig },
                        onTestUpstream = onTestDnsUpstream,
                        onOpenYamlEditor = onOpenYamlEditor,
                    )
                } else {
                    Column(modifier = Modifier.fillMaxSize()) {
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

                        if (!state.dnsHintDismissed) {
                            SurgeCardSurface(
                                modifier = Modifier.padding(horizontal = 16.dp, vertical = 6.dp),
                            ) {
                                Row(
                                    modifier = Modifier.padding(horizontal = 14.dp, vertical = 10.dp),
                                    verticalAlignment = Alignment.CenterVertically,
                                ) {
                                    SurgeRowGlyph(Icons.Outlined.Info, tint = MaterialTheme.telemetryColors.dns, size = SurgeIcon.headerGlyph)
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
                            if (filtered) {
                                EmptyState(
                                    title = "暂无匹配的 DNS 记录",
                                    summary = "换一个搜索词或筛选条件",
                                    icon = Icons.Outlined.SearchOff,
                                    action = {
                                        SurgePillButton("清除筛选", onClick = {
                                            onQueryChange("")
                                            onFilterModeChange(DnsFilterMode.ALL)
                                        })
                                    },
                                )
                            } else {
                                EmptyState(
                                    title = "暂无 DNS 查询记录",
                                    summary = "启动代理或打开本地代理端口后显示",
                                    icon = Icons.Outlined.Dns,
                                )
                            }
                        } else {
                            val items = state.dnsPage.items
                            LazyColumn(
                                state = rememberNewestFirstListState(items.first().id),
                                modifier = Modifier.fillMaxSize(),
                                contentPadding = PaddingValues(start = 16.dp, end = 16.dp, top = 4.dp, bottom = ListBottomPadding),
                            ) {
                                itemsIndexed(
                                    items = items,
                                    key = { idx, it ->
                                        if (it.id != 0L) "${it.id}-${it.timeMs}" else "0-${it.timeMs}-${it.domain}-${it.qtype}-$idx"
                                    },
                                    contentType = { _, _ -> "dns_row" },
                                ) { index, rec ->
                                    val isFirst = index == 0
                                    val isLast = index == items.lastIndex
                                    Column(Modifier.surgeGroupedRow(isFirst = isFirst, isLast = isLast)) {
                                        CompactDnsRow(rec = rec, onClick = { selectedRecord = rec })
                                        if (!isLast) SurgeIndentedDivider(start = 16.dp)
                                    }
                                }
                            }
                        }
                    }
                }
            }
        }

        if (discardConfirmOpen) {
            DiscardChangesDialog(
                onDismiss = { discardConfirmOpen = false },
                onDiscard = {
                    discardConfirmOpen = false
                    draft = state.dnsConfig
                    onBack()
                },
            )
        }

        selectedRecord?.let { rec ->
            DnsRecordDetailDialog(
                rec = rec,
                firstProxyGroup = firstProxyGroup,
                onDismiss = { selectedRecord = null },
                onProbe = {
                    selectedRecord = null
                    onOpenProbeDialog(rec.domain)
                },
                onAddQuickRule = { rule ->
                    selectedRecord = null
                    onAddQuickRule(rule)
                },
                onMoreRuleOptions = {
                    selectedRecord = null
                    quickRuleTarget = QuickRuleTargetContext(
                        host = rec.domain,
                        suggestedPolicy = "REJECT-DROP",
                    )
                },
                onCopied = onCopied,
            )
        }

        quickRuleTarget?.let { target ->
            QuickAddRuleSheet(
                target = target,
                availableTargets = availableTargets,
                mitmEnabled = mitmEnabled,
                onDismiss = { quickRuleTarget = null },
                onAddPermanentRule = onAddQuickRule,
                onAddTemporaryRule = onAddTemporaryRule,
            )
        }
    }
}

@Composable
private fun dnsQtypeColor(qtype: String): Color {
    val t = MaterialTheme.telemetryColors
    return when (qtype.uppercase()) {
        "A" -> t.dns
        "AAAA" -> t.encrypted
        "HTTPS", "SVCB" -> t.flow
        "CNAME", "TXT", "MX", "SRV" -> t.caution
        else -> MaterialTheme.colorScheme.onSurfaceVariant
    }
}

@Composable
private fun dnsDelayColor(delayMs: Long, isFailed: Boolean): Color {
    val t = MaterialTheme.telemetryColors
    return when {
        isFailed -> t.critical
        delayMs >= 400L -> t.critical
        delayMs >= 150L -> t.caution
        delayMs in 1L..49L -> t.healthy
        else -> MaterialTheme.colorScheme.onSurfaceVariant
    }
}

@Composable
private fun CompactDnsRow(
    rec: DnsRecord,
    onClick: () -> Unit,
) {
    val telemetry = MaterialTheme.telemetryColors
    val qtypeUpper = remember(rec.qtype) { rec.qtype.uppercase() }
    val answerText = remember(rec.error, rec.answers, rec.rcode) {
        rec.error.ifBlank {
            rec.answers.joinToString(", ").ifBlank { rec.rcode.ifBlank { "NOANSWER" } }
        }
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
            MiniTag(text = qtypeUpper, color = dnsQtypeColor(qtypeUpper))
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
                MiniTag(text = "缓存", color = telemetry.healthy)
            }
            if (rec.isFailed && rec.rcode.isNotBlank()) {
                Spacer(Modifier.width(6.dp))
                MiniTag(text = rec.rcode.uppercase(), color = telemetry.critical)
            }
            Spacer(Modifier.width(6.dp))
            Text(
                text = "${rec.delayMs} ms",
                style = MaterialTheme.typography.labelSmall,
                fontWeight = if (rec.isFailed || rec.delayMs >= 150L) FontWeight.SemiBold else FontWeight.Normal,
                color = dnsDelayColor(rec.delayMs, rec.isFailed),
            )
        }
        Spacer(Modifier.height(4.dp))
        Row(
            modifier = Modifier.fillMaxWidth(),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            Text(
                text = answerText,
                style = MaterialTheme.typography.bodySmall,
                color = if (rec.isFailed) telemetry.critical else MaterialTheme.colorScheme.onSurfaceVariant,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
                modifier = Modifier.weight(1f),
            )
            Spacer(Modifier.width(8.dp))
            Text(
                text = Formatters.formatClock(rec.timeMs),
                style = MaterialTheme.typography.labelSmall,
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
    firstProxyGroup: String?,
    onDismiss: () -> Unit,
    onProbe: () -> Unit,
    onAddQuickRule: (String) -> Unit,
    onMoreRuleOptions: () -> Unit,
    onCopied: (String) -> Unit,
) {
    val clipboard = LocalClipboardManager.current
    val telemetry = MaterialTheme.telemetryColors
    ConcordSheet(
        title = "${rec.domain} [${rec.qtype}]",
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
                SurgeKeyValueRow("发起方", rec.initiator)
                SurgeKeyValueRow("耗时", "${rec.delayMs} ms" + if (rec.cached) " (缓存)" else "")
                if (rec.upstream.isNotBlank()) SurgeKeyValueRow("上游 DNS", rec.upstream)
                if (rec.rcode.isNotBlank()) SurgeKeyValueRow("RCode", rec.rcode, last = rec.error.isBlank() && rec.answers.isEmpty())
                if (rec.error.isNotBlank()) SurgeKeyValueRow("错误", rec.error, last = rec.answers.isEmpty())
                if (rec.answers.isNotEmpty()) {
                    SurgeKeyValueRow("应答 (${rec.answers.size})", rec.answers.joinToString("\n"), last = true)
                }
            }
            FlowRow(
                horizontalArrangement = Arrangement.spacedBy(8.dp),
                verticalArrangement = Arrangement.spacedBy(8.dp),
            ) {
                SurgePillButton(
                    text = "复制域名",
                    icon = Icons.Outlined.ContentCopy,
                    tint = MaterialTheme.colorScheme.onSurfaceVariant,
                    onClick = {
                        clipboard.setText(AnnotatedString(rec.domain))
                        onCopied("已复制 ${rec.domain}")
                    },
                )
                SurgePillButton("探测 TTL", onProbe, icon = Icons.Outlined.TravelExplore, tint = telemetry.dns)
                SurgePillButton(
                    text = "直连",
                    tint = telemetry.direct,
                    onClick = { onAddQuickRule("DOMAIN,${rec.domain},DIRECT") },
                )
                if (firstProxyGroup != null) {
                    SurgePillButton(
                        text = firstProxyGroup,
                        tint = telemetry.flow,
                        onClick = { onAddQuickRule("DOMAIN,${rec.domain},$firstProxyGroup") },
                    )
                }
                SurgePillButton(
                    text = "静默拒绝",
                    tint = telemetry.critical,
                    onClick = { onAddQuickRule("DOMAIN,${rec.domain},REJECT-DROP") },
                )
                SurgePillButton(
                    text = "拒绝",
                    tint = telemetry.critical,
                    onClick = { onAddQuickRule("DOMAIN,${rec.domain},REJECT") },
                )
                SurgePillButton(
                    text = "更多规则选项…",
                    icon = Icons.AutoMirrored.Outlined.Rule,
                    onClick = onMoreRuleOptions,
                )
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
    val qtypes = remember { listOf("A", "AAAA", "HTTPS", "TXT", "CNAME") }
    val telemetry = MaterialTheme.telemetryColors

    ConcordDialog(
        title = "实时 DNS 探测",
        onDismiss = onDismiss,
        confirmButton = {
            SurgePillButton(
                text = if (loading) "查询中…" else "查询",
                filled = true,
                enabled = !loading && domain.isNotBlank(),
                onClick = { if (domain.isNotBlank()) onRunProbe(domain.trim(), qtype) },
            )
        },
        dismissButton = {
            TextButton(onClick = onDismiss) { Text("关闭") }
        },
    ) {
        SurgeTextField(
            value = domain,
            onValueChange = { domain = it },
            label = "域名",
            placeholder = "example.com",
            monospace = true,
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
            Text("错误：$error", style = MaterialTheme.typography.bodySmall, color = telemetry.critical)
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
                    val rcodeColor = if (res.rcode == 0) telemetry.healthy else telemetry.critical
                    Row(
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(6.dp),
                    ) {
                        MiniTag("${Formatters.rcodeLabel(res.rcode)} (${res.rcode})", rcodeColor)
                        if (flags.isNotBlank()) {
                            Text(
                                text = "Flags: $flags",
                                style = MaterialTheme.typography.labelSmall,
                                color = MaterialTheme.colorScheme.onSurfaceVariant,
                            )
                        }
                    }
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
        )
    }
}
