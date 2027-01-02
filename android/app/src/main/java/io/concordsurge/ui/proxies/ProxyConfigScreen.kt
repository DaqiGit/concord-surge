package io.concordsurge.ui.proxies

import android.content.ClipData
import android.content.ClipboardManager
import android.content.Context
import androidx.compose.foundation.ExperimentalFoundationApi
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.combinedClickable
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.asPaddingValues
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.statusBarsPadding
import androidx.compose.foundation.layout.systemBars
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.outlined.Power
import androidx.compose.material.icons.rounded.Add
import androidx.compose.material.icons.rounded.Check
import androidx.compose.material.icons.rounded.Close
import androidx.compose.material.icons.rounded.KeyboardArrowDown
import androidx.compose.material.icons.rounded.KeyboardArrowUp
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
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
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalHapticFeedback
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import io.concordsurge.data.ProxyDnsLookupResult
import io.concordsurge.data.ProxyHttpProbeResult
import io.concordsurge.data.ProxyOutboundIpResult
import io.concordsurge.data.ServiceUnlockItem
import io.concordsurge.shared.model.NodeReferences
import io.concordsurge.shared.model.PolicyStatsSnapshot
import io.concordsurge.shared.model.ProxyGroupItem
import io.concordsurge.shared.model.ProxyNodeItem
import io.concordsurge.ui.ConcordDialog
import io.concordsurge.ui.ListBottomPadding
import io.concordsurge.ui.MainUiState
import io.concordsurge.ui.MiniTag
import io.concordsurge.ui.SurgeCardSurface
import io.concordsurge.ui.SurgeChevron
import io.concordsurge.ui.SurgeCircleButton
import io.concordsurge.ui.SurgeIconTile
import io.concordsurge.ui.SurgeIndentedDivider
import io.concordsurge.ui.SurgeSearchBar
import io.concordsurge.ui.SurgeSectionLabel
import io.concordsurge.ui.YamlErrorBanner
import io.concordsurge.ui.surgeGroupedRow
import io.concordsurge.ui.surgeHeaderScrim
import io.concordsurge.ui.theme.ConcordShapes
import io.concordsurge.ui.theme.SurgeHaptics.longPress
import io.concordsurge.ui.theme.telemetryColors
import kotlinx.coroutines.flow.StateFlow

/**
 * Tide 2.0 "代理" configuration page (opened from Configure -> 代理节点与策略组):
 * - Floating scrim header with close / centered title / primary confirm check.
 * - Specular Hero card with node, visible group, and hidden group count pills + creation actions.
 * - Virtualized `surgeGroupedRow(isFirst, isLast)` inset-grouped proxy node, visible group, and
 *   expandable hidden policy group lists with semantic `telemetryColors` protocol & type badges.
 */
@Composable
fun ProxyConfigScreen(
    state: MainUiState,
    policyStats: StateFlow<PolicyStatsSnapshot>,
    onBack: () -> Unit,
    onAddNodeManual: () -> Unit,
    onEditNode: (String) -> Unit,
    onAddGroup: () -> Unit,
    onEditGroup: (String) -> Unit,
    onDuplicateNode: (String) -> Unit,
    onDeleteNode: (String) -> Unit,
    onLoadNodeReferences: (String, (NodeReferences?) -> Unit) -> Unit,
    onCopyNodeConfigLine: (String, (String) -> Unit) -> Unit,
    onEncodeNodeLink: (String, (String) -> Unit) -> Unit,
    onTestSingleProxy: (String, String) -> Unit,
    onRefreshPolicyStats: () -> Unit,
    onLookupDns: suspend (String) -> Result<ProxyDnsLookupResult>,
    onProbeOutboundIp: suspend (String) -> Result<ProxyOutboundIpResult>,
    onProbeHttp: suspend (String, String) -> Result<ProxyHttpProbeResult>,
    onProbeServices: (suspend (String) -> Result<List<ServiceUnlockItem>>)? = null,
    onOpenProviders: () -> Unit,
    onOpenEditor: () -> Unit,
    onToast: (String) -> Unit,
    rttHistory: Map<String, List<Int>> = emptyMap(),
) {
    var search by rememberSaveable { mutableStateOf("") }
    var showHiddenGroups by rememberSaveable { mutableStateOf(false) }
    var inspectTarget by remember { mutableStateOf<ProxyInspectTarget?>(null) }
    var diagnosticsTarget by remember { mutableStateOf<ProxyInspectTarget?>(null) }
    var deleteConfirmNode by remember { mutableStateOf<String?>(null) }
    val context = LocalContext.current
    val haptics = LocalHapticFeedback.current
    val telemetry = MaterialTheme.telemetryColors
    val overview = state.proxyOverview
    val editable = overview.yamlParseError == null
    val nodesByName = remember(overview.nodes) { overview.nodes.associateBy { it.name } }
    val groupsByName = remember(overview.groups) { overview.groups.associateBy { it.name } }
    val partitionedGroups = remember(overview.groups, search) {
        partitionProxyGroups(overview.groups, search)
    }
    val visibleGroups = partitionedGroups.visible
    val hiddenGroups = partitionedGroups.hidden
    val hiddenExpanded = showHiddenGroups || search.isNotBlank()
    val totalHiddenCount = remember(overview.groups) { overview.groups.count { it.hidden } }
    val visibleNodes = remember(overview.nodes, search) {
        val needle = search.trim()
        if (needle.isEmpty()) overview.nodes else overview.nodes.filter {
            it.name.contains(needle, ignoreCase = true) ||
                it.server.contains(needle, ignoreCase = true) ||
                it.type.contains(needle, ignoreCase = true)
        }
    }
    val bars = WindowInsets.systemBars.asPaddingValues()
    val canvas = MaterialTheme.colorScheme.background

    Box(modifier = Modifier.fillMaxSize().background(canvas)) {
        LazyColumn(
            modifier = Modifier.fillMaxSize(),
            contentPadding = PaddingValues(
                start = 16.dp,
                end = 16.dp,
                top = bars.calculateTopPadding() + 68.dp,
                bottom = bars.calculateBottomPadding() + ListBottomPadding,
            ),
        ) {
            overview.yamlParseError?.let { error ->
                item(key = "yaml_error", contentType = "yaml_error") {
                    YamlErrorBanner(error, onOpenEditor, Modifier.padding(bottom = 16.dp))
                }
            }

            item(key = "hero", contentType = "proxy_config_hero") {
                SurgeCardSurface(modifier = Modifier.padding(bottom = 18.dp)) {
                    Column(modifier = Modifier.fillMaxWidth().padding(horizontal = 18.dp, vertical = 18.dp)) {
                        Row(verticalAlignment = Alignment.CenterVertically) {
                            SurgeIconTile(
                                icon = Icons.Outlined.Power,
                                color = telemetry.flow,
                                size = 48.dp,
                                shape = ConcordShapes.tile,
                            )
                            Spacer(Modifier.weight(1f))
                            MiniTag("${overview.nodes.size} 节点", telemetry.flow)
                            Spacer(Modifier.width(6.dp))
                            MiniTag("${overview.groups.count { !it.hidden }} 策略组", telemetry.encrypted)
                            if (totalHiddenCount > 0) {
                                Spacer(Modifier.width(6.dp))
                                MiniTag("$totalHiddenCount 隐藏", MaterialTheme.colorScheme.onSurfaceVariant)
                            }
                        }
                        Spacer(Modifier.height(14.dp))
                        Text(
                            text = "代理",
                            style = MaterialTheme.typography.titleLarge,
                        )
                        Spacer(Modifier.height(4.dp))
                        Text(
                            text = "规则与全局模式可用于转发请求的代理服务器和策略组。",
                            style = MaterialTheme.typography.bodyMedium,
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                        )
                    }
                    SurgeIndentedDivider(start = 18.dp, end = 18.dp)
                    HeroActionRow(
                        label = "添加代理…",
                        enabled = editable,
                        onClick = onAddNodeManual,
                    )
                    SurgeIndentedDivider(start = 52.dp, end = 18.dp)
                    HeroActionRow(
                        label = "新的策略组…",
                        enabled = editable,
                        onClick = onAddGroup,
                    )
                    SurgeIndentedDivider(start = 52.dp, end = 18.dp)
                    HeroActionRow(
                        label = "Providers 订阅集…",
                        enabled = true,
                        onClick = onOpenProviders,
                    )
                }
            }

            if (overview.nodes.size > 6) {
                item(key = "search", contentType = "proxy_config_search") {
                    SurgeSearchBar(
                        query = search,
                        placeholder = "搜索代理节点、地址或策略组",
                        modifier = Modifier.padding(bottom = 16.dp),
                        onChange = { search = it },
                    )
                }
            }

            // Virtualized 2-line inset-grouped proxy nodes list
            if (visibleNodes.isNotEmpty()) {
                item(key = "nodes_header", contentType = "section_header") {
                    SurgeSectionLabel("代理 (${visibleNodes.size})")
                }
                itemsIndexed(
                    items = visibleNodes,
                    key = { _, it -> "node:${it.name}" },
                    contentType = { _, _ -> "proxy_node_row" },
                ) { index, node ->
                    val isFirst = index == 0
                    val isLast = index == visibleNodes.lastIndex
                    Column(Modifier.surgeGroupedRow(isFirst = isFirst, isLast = isLast)) {
                        SurgeProxyNodeRow(
                            node = node,
                            delayMs = state.liveDelays[node.name] ?: node.delayMs,
                            onClick = if (node.editable) ({ onEditNode(node.name) }) else ({ inspectTarget = ProxyInspectTarget(node.name) }),
                            onLongClick = {
                                haptics.longPress()
                                inspectTarget = ProxyInspectTarget(node.name)
                            },
                        )
                        if (!isLast) {
                            SurgeIndentedDivider(start = 16.dp, end = 16.dp)
                        }
                    }
                }
                item(key = "nodes_spacer", contentType = "spacer") { Spacer(Modifier.height(22.dp)) }
            }

            // Virtualized 2-line inset-grouped policy groups list
            if (visibleGroups.isNotEmpty()) {
                item(key = "groups_header", contentType = "section_header") {
                    SurgeSectionLabel("策略组 (${visibleGroups.size})")
                }
                itemsIndexed(
                    items = visibleGroups,
                    key = { _, it -> "group:${it.name}" },
                    contentType = { _, _ -> "policy_group_row" },
                ) { index, group ->
                    val isFirst = index == 0
                    val isLast = index == visibleGroups.lastIndex
                    Column(Modifier.surgeGroupedRow(isFirst = isFirst, isLast = isLast)) {
                        SurgePolicyGroupListRow(
                            group = group,
                            onClick = if (editable) ({ onEditGroup(group.name) }) else onOpenEditor,
                        )
                        if (!isLast) {
                            SurgeIndentedDivider(start = 16.dp, end = 16.dp)
                        }
                    }
                }
            }

            // Hidden policy groups remain reachable for editing / unhiding
            if (hiddenGroups.isNotEmpty()) {
                item(key = "hidden_groups_spacer", contentType = "spacer") {
                    if (visibleGroups.isNotEmpty()) Spacer(Modifier.height(22.dp))
                }
                item(key = "hidden_groups_toggle", contentType = "section_header") {
                    Row(
                        modifier = Modifier
                            .fillMaxWidth()
                            .clickable(enabled = search.isBlank()) { showHiddenGroups = !showHiddenGroups }
                            .padding(start = 4.dp, end = 4.dp, bottom = 10.dp),
                        verticalAlignment = Alignment.CenterVertically,
                    ) {
                        Text(
                            text = "隐藏的策略组 (${hiddenGroups.size})",
                            style = MaterialTheme.typography.titleSmall,
                            color = MaterialTheme.colorScheme.onSurface,
                            modifier = Modifier.weight(1f),
                        )
                        if (search.isBlank()) {
                            Text(
                                text = if (hiddenExpanded) "收起" else "展开编辑",
                                style = MaterialTheme.typography.labelMedium,
                                color = MaterialTheme.colorScheme.onSurfaceVariant,
                            )
                            Spacer(Modifier.width(2.dp))
                            Icon(
                                imageVector = if (hiddenExpanded) Icons.Rounded.KeyboardArrowUp else Icons.Rounded.KeyboardArrowDown,
                                contentDescription = if (hiddenExpanded) "收起隐藏策略组" else "展开隐藏策略组",
                                tint = MaterialTheme.colorScheme.onSurfaceVariant,
                                modifier = Modifier.size(18.dp),
                            )
                        }
                    }
                }
                if (hiddenExpanded) {
                    itemsIndexed(
                        items = hiddenGroups,
                        key = { _, it -> "hidden_group:${it.name}" },
                        contentType = { _, _ -> "policy_group_row" },
                    ) { index, group ->
                        val isFirst = index == 0
                        val isLast = index == hiddenGroups.lastIndex
                        Column(Modifier.surgeGroupedRow(isFirst = isFirst, isLast = isLast)) {
                            SurgePolicyGroupListRow(
                                group = group,
                                showHiddenTag = true,
                                onClick = if (editable) ({ onEditGroup(group.name) }) else onOpenEditor,
                            )
                            if (!isLast) {
                                SurgeIndentedDivider(start = 16.dp, end = 16.dp)
                            }
                        }
                    }
                }
            }
        }

        // Header on a scrim of the canvas; the list scrolls below it.
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .surgeHeaderScrim()
                .statusBarsPadding()
                .padding(horizontal = 14.dp, vertical = 8.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            SurgeCircleButton(Icons.Rounded.Close, "关闭", onBack)
            Text(
                text = "代理",
                style = MaterialTheme.typography.titleMedium,
                fontWeight = FontWeight.SemiBold,
                modifier = Modifier.weight(1f),
                textAlign = TextAlign.Center,
            )
            SurgeCircleButton(Icons.Rounded.Check, "完成", onBack, isPrimary = true)
        }
    }

    inspectTarget?.let { target ->
        val statsSnap by policyStats.collectAsStateWithLifecycle()
        val node = nodesByName[target.name]
        val group = groupsByName[target.name]
        val policyStat = remember(statsSnap, target.name) {
            statsSnap.exitPolicies.firstOrNull { it.name == target.name }
                ?: statsSnap.groupPolicies.firstOrNull { it.name == target.name }
        }
        val memberDelay = state.liveDelays[target.name] ?: node?.delayMs
        ProxyNodeActionDialog(
            name = target.name,
            node = node,
            group = group,
            stats = policyStat,
            delayMs = memberDelay,
            rttHistory = rttHistory[target.name].orEmpty(),
            testing = target.name in state.testingProxies,
            yamlEditable = editable,
            onRefreshStats = onRefreshPolicyStats,
            onDismiss = { inspectTarget = null },
            onEditNode = { onEditNode(target.name) },
            onEditGroup = { onEditGroup(target.name) },
            onDuplicateNode = { onDuplicateNode(target.name) },
            onCopyConfigLine = {
                onCopyNodeConfigLine(target.name) { line ->
                    val cm = context.getSystemService(Context.CLIPBOARD_SERVICE) as? ClipboardManager
                    cm?.setPrimaryClip(ClipData.newPlainText("Proxy Config", line))
                    onToast("已复制「${target.name}」配置行")
                }
            },
            onCopyShareLink = {
                onEncodeNodeLink(target.name) { link ->
                    val cm = context.getSystemService(Context.CLIPBOARD_SERVICE) as? ClipboardManager
                    cm?.setPrimaryClip(ClipData.newPlainText("Proxy Link", link))
                    onToast("已复制「${target.name}」分享链接")
                }
            },
            onDeleteNode = { deleteConfirmNode = target.name },
            onTestDelay = { onTestSingleProxy(target.name, target.testUrl) },
            onOpenDiagnostics = { diagnosticsTarget = target },
        )
    }

    diagnosticsTarget?.let { target ->
        val statsSnap by policyStats.collectAsStateWithLifecycle()
        val node = nodesByName[target.name]
        val group = groupsByName[target.name]
        val policyStat = remember(statsSnap, target.name) {
            statsSnap.exitPolicies.firstOrNull { it.name == target.name }
                ?: statsSnap.groupPolicies.firstOrNull { it.name == target.name }
        }
        val memberDelay = state.liveDelays[target.name] ?: node?.delayMs
        ProxyDiagnosticsSheet(
            name = target.name,
            node = node,
            group = group,
            stats = policyStat,
            delayMs = memberDelay,
            testingDelay = target.name in state.testingProxies,
            defaultTestUrl = target.testUrl,
            onTestDelay = { onTestSingleProxy(target.name, target.testUrl) },
            onLookupDns = onLookupDns,
            onProbeOutboundIp = onProbeOutboundIp,
            onProbeHttp = onProbeHttp,
            onProbeServices = onProbeServices,
            onCopyReport = { report ->
                val cm = context.getSystemService(Context.CLIPBOARD_SERVICE) as? ClipboardManager
                cm?.setPrimaryClip(ClipData.newPlainText("Proxy Diagnostics", report))
                onToast("已复制诊断报告")
            },
            onDismiss = { diagnosticsTarget = null },
            rttHistory = rttHistory[target.name].orEmpty(),
        )
    }

    deleteConfirmNode?.let { targetName ->
        var loaded by remember(targetName) { mutableStateOf(false) }
        var references by remember(targetName) { mutableStateOf<NodeReferences?>(null) }
        LaunchedEffect(targetName) {
            onLoadNodeReferences(targetName) {
                references = it
                loaded = true
            }
        }
        ConcordDialog(
            title = "删除节点",
            onDismiss = { deleteConfirmNode = null },
            confirmButton = {
                TextButton(
                    onClick = {
                        deleteConfirmNode = null
                        onDeleteNode(targetName)
                    },
                    enabled = references != null,
                    colors = ButtonDefaults.textButtonColors(contentColor = MaterialTheme.colorScheme.error),
                ) { Text("删除") }
            },
            dismissButton = { TextButton(onClick = { deleteConfirmNode = null }) { Text("取消") } },
        ) {
            Text(
                when {
                    !loaded -> "正在检查引用…"
                    else -> references?.let { describeDeletion(targetName, it) } ?: "无法读取配置，不能删除"
                },
            )
        }
    }
}

@Composable
private fun HeroActionRow(label: String, enabled: Boolean, onClick: () -> Unit) {
    Row(
        modifier = Modifier
            .fillMaxWidth()
            .clickable(enabled = enabled, onClick = onClick)
            .padding(horizontal = 18.dp, vertical = 14.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Box(
            contentAlignment = Alignment.Center,
            modifier = Modifier
                .size(22.dp)
                .background(MaterialTheme.colorScheme.primary, CircleShape),
        ) {
            Icon(Icons.Rounded.Add, contentDescription = null, tint = MaterialTheme.colorScheme.onPrimary, modifier = Modifier.size(16.dp))
        }
        Spacer(Modifier.width(12.dp))
        Text(
            text = label,
            style = MaterialTheme.typography.bodyLarge,
            color = MaterialTheme.colorScheme.primary,
            fontWeight = FontWeight.Medium,
            modifier = Modifier.weight(1f),
        )
        SurgeChevron()
    }
}

@OptIn(ExperimentalFoundationApi::class)
@Composable
private fun SurgeProxyNodeRow(
    node: ProxyNodeItem,
    delayMs: Int?,
    onClick: () -> Unit,
    onLongClick: () -> Unit,
) {
    val protoColor = proxyProtocolColor(node.type)
    val telemetry = MaterialTheme.telemetryColors
    val delayLabel = when {
        delayMs == null -> null
        delayMs == -1 -> "超时"
        delayMs <= 0 -> "失败"
        else -> "$delayMs ms"
    }
    Row(
        modifier = Modifier
            .fillMaxWidth()
            .combinedClickable(
                onClickLabel = if (node.editable) "编辑节点" else "查看节点详情",
                onLongClickLabel = "节点详情与操作",
                onClick = onClick,
                onLongClick = onLongClick,
            )
            .padding(horizontal = 16.dp, vertical = 11.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Column(Modifier.weight(1f)) {
            Text(
                text = node.name,
                style = MaterialTheme.typography.bodyLarge,
                fontWeight = FontWeight.Medium,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
            )
            Spacer(Modifier.height(4.dp))
            Row(verticalAlignment = Alignment.CenterVertically) {
                MiniTag(node.protocolBadge, protoColor)
                if (node.server.isNotBlank()) {
                    Spacer(Modifier.width(7.dp))
                    Text(
                        text = node.server,
                        style = MaterialTheme.typography.labelMedium,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis,
                    )
                }
            }
        }
        if (delayLabel != null) {
            Spacer(Modifier.width(8.dp))
            Text(
                text = delayLabel,
                style = MaterialTheme.typography.labelMedium,
                fontWeight = FontWeight.SemiBold,
                color = latencyColor(delayMs, telemetry, MaterialTheme.colorScheme.onSurfaceVariant),
                maxLines = 1,
            )
        }
        if (node.editable) {
            Spacer(Modifier.width(6.dp))
            SurgeChevron()
        }
    }
}

internal data class PartitionedProxyGroups(
    val visible: List<ProxyGroupItem>,
    val hidden: List<ProxyGroupItem>,
)

internal fun partitionProxyGroups(
    groups: List<ProxyGroupItem>,
    query: String,
): PartitionedProxyGroups {
    val needle = query.trim()
    val matched = if (needle.isEmpty()) {
        groups
    } else {
        groups.filter {
            it.name.contains(needle, ignoreCase = true) ||
                it.type.contains(needle, ignoreCase = true)
        }
    }
    val (hidden, visible) = matched.partition { it.hidden }
    return PartitionedProxyGroups(visible = visible, hidden = hidden)
}

@Composable
private fun SurgePolicyGroupListRow(
    group: ProxyGroupItem,
    showHiddenTag: Boolean = false,
    onClick: () -> Unit,
) {
    val typeColor = policyGroupTypeColor(group.type)
    Row(
        modifier = Modifier
            .fillMaxWidth()
            .clickable(onClick = onClick)
            .padding(horizontal = 16.dp, vertical = 11.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Column(Modifier.weight(1f)) {
            Text(
                text = group.name,
                style = MaterialTheme.typography.bodyLarge,
                fontWeight = FontWeight.Medium,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
            )
            Spacer(Modifier.height(4.dp))
            Row(verticalAlignment = Alignment.CenterVertically) {
                MiniTag("${groupTypeLabel(group.type)}策略组", typeColor)
                if (showHiddenTag) {
                    Spacer(Modifier.width(6.dp))
                    MiniTag("已隐藏", MaterialTheme.colorScheme.onSurfaceVariant)
                }
                Spacer(Modifier.width(7.dp))
                Text(
                    text = "${group.all.size} 个策略",
                    style = MaterialTheme.typography.labelMedium,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                    maxLines = 1,
                )
            }
        }
        Spacer(Modifier.width(8.dp))
        SurgeChevron()
    }
}
