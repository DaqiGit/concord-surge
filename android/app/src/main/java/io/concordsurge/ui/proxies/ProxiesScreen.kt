package io.concordsurge.ui.proxies

import android.content.ClipData
import android.content.ClipboardManager
import android.content.Context
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.ExperimentalFoundationApi
import androidx.compose.foundation.clickable
import androidx.compose.foundation.combinedClickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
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
import androidx.compose.foundation.layout.sizeIn
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.outlined.ChevronRight
import androidx.compose.material.icons.outlined.CloudSync
import androidx.compose.material.icons.outlined.Code
import androidx.compose.material.icons.outlined.ContentCopy
import androidx.compose.material.icons.outlined.ContentPaste
import androidx.compose.material.icons.outlined.Delete
import androidx.compose.material.icons.outlined.Edit
import androidx.compose.material.icons.outlined.ExpandMore
import androidx.compose.material.icons.outlined.Hub
import androidx.compose.material.icons.outlined.Link
import androidx.compose.material.icons.outlined.MoreVert
import androidx.compose.material.icons.outlined.SearchOff
import androidx.compose.material.icons.outlined.Speed
import androidx.compose.material.icons.outlined.Stop
import androidx.compose.material.icons.outlined.Tune
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.Checkbox
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.DropdownMenuItem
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
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateMapOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.hapticfeedback.HapticFeedbackType
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalHapticFeedback
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import io.concordsurge.shared.model.DecodeLinksResult
import io.concordsurge.shared.model.NodeReferences
import io.concordsurge.shared.model.ProxyGroupItem
import io.concordsurge.shared.model.ProxyNodeItem
import io.concordsurge.ui.ChipRow
import io.concordsurge.ui.ConcordCard
import io.concordsurge.ui.ConcordChip
import io.concordsurge.ui.ConcordDialog
import io.concordsurge.ui.ConcordMenu
import io.concordsurge.ui.ConcordSheet
import io.concordsurge.ui.EmptyState
import io.concordsurge.ui.ListBottomPadding
import io.concordsurge.ui.MainUiState
import io.concordsurge.ui.MiniTag
import io.concordsurge.ui.MonoText
import io.concordsurge.ui.SearchField
import io.concordsurge.ui.SegmentedControl
import io.concordsurge.ui.SheetRow
import io.concordsurge.ui.YamlErrorBanner
import io.concordsurge.ui.theme.ConcordShapes
import io.concordsurge.ui.theme.extraColors

private enum class ProxyPage { GROUPS, NODES }

@Composable
fun ProxiesScreen(
    state: MainUiState,
    addSheetOpen: Boolean,
    onAddSheetChange: (Boolean) -> Unit,
    onOpenProviders: () -> Unit,
    onToggleGroup: (groupName: String) -> Unit,
    onSelectProxy: (groupName: String, proxyName: String) -> Unit,
    onTestSingleProxy: (proxyName: String, testUrl: String) -> Unit,
    onRunBatchDelayTest: (proxies: List<String>, testUrl: String) -> Unit,
    onCancelDelayTest: () -> Unit,
    onToggleSortByDelay: () -> Unit,
    onOpenNodeEditor: (originalName: String?, initialYamlMode: Boolean) -> Unit,
    onDuplicateNode: (nodeName: String) -> Unit,
    onDeleteNode: (nodeName: String) -> Unit,
    onLoadNodeReferences: (nodeName: String, onLoaded: (NodeReferences?) -> Unit) -> Unit,
    onOpenEditor: () -> Unit,
    onEncodeNodeLink: (nodeName: String, onEncoded: (String) -> Unit) -> Unit,
    onOpenLinkImport: () -> Unit,
    onCloseLinkImport: () -> Unit,
    onDecodeLinks: (String) -> Unit,
    onImportDecodedNodes: (List<String>, List<String>) -> Unit,
    onToast: (String) -> Unit,
) {
    var page by rememberSaveable { mutableStateOf(ProxyPage.GROUPS) }
    var deleteConfirmNode by remember { mutableStateOf<String?>(null) }

    val context = LocalContext.current
    val overview = state.proxyOverview

    Column(modifier = Modifier.fillMaxSize()) {
        val groupCount = overview.groups.count { !it.hidden }
        SegmentedControl(
            options = ProxyPage.entries,
            selected = page,
            label = { if (it == ProxyPage.GROUPS) "策略组 $groupCount" else "全部节点 ${overview.nodes.size}" },
            modifier = Modifier.padding(horizontal = 16.dp),
            onSelect = { page = it },
        )

        overview.yamlParseError?.let { error ->
            YamlErrorBanner(error, onOpenEditor, Modifier.padding(start = 16.dp, end = 16.dp, top = 8.dp))
        }

        when {
            !state.proxiesLoaded -> EmptyState("正在读取策略组", loading = true)

            page == ProxyPage.GROUPS -> PolicyGroupsView(
                state = state,
                onOpenProviders = onOpenProviders,
                onToggleGroup = onToggleGroup,
                onSelectProxy = onSelectProxy,
                onTestSingleProxy = onTestSingleProxy,
                onRunBatchDelayTest = onRunBatchDelayTest,
                onCancelDelayTest = onCancelDelayTest,
                onToggleSortByDelay = onToggleSortByDelay,
            )

            else -> AllNodesView(
                state = state,
                onEditNode = { onOpenNodeEditor(it, false) },
                onTestSingleProxy = { onTestSingleProxy(it, "") },
                onRunBatchDelayTest = { names -> onRunBatchDelayTest(names, "") },
                onCancelDelayTest = onCancelDelayTest,
                onCopyLink = { name ->
                    onEncodeNodeLink(name) { link ->
                        copyText(context, "Proxy Link", link)
                        onToast("已复制「$name」分享链接")
                    }
                },
                onDuplicateNode = onDuplicateNode,
                onRequestDelete = { deleteConfirmNode = it },
            )
        }
    }

    if (addSheetOpen) {
        fun choose(action: () -> Unit) {
            onAddSheetChange(false)
            action()
        }
        ConcordSheet(title = "添加节点", onDismiss = { onAddSheetChange(false) }) {
            SheetRow(
                icon = Icons.Outlined.Tune,
                title = "手动填写",
                summary = "Snell、VLESS、Hysteria2、Trojan、SS、VMess、TUIC、WireGuard、Naive、HTTP、SOCKS5",
            ) { choose { onOpenNodeEditor(null, false) } }
            SheetRow(
                icon = Icons.Outlined.Link,
                title = "导入分享链接",
                summary = "一次可以粘贴多条，解析后再勾选",
            ) { choose(onOpenLinkImport) }
            SheetRow(
                icon = Icons.Outlined.Code,
                title = "粘贴节点 YAML",
                summary = "可以使用表单里没有的字段，保存前先校验",
            ) { choose { onOpenNodeEditor(null, true) } }
        }
    }

    if (state.linkImportOpen) {
        LinkImportDialog(
            availableGroups = overview.yamlGroupNames,
            defaultGroup = overview.groups
                .firstOrNull { !it.name.equals("GLOBAL", true) && it.type.equals("select", true) }
                ?.name
                ?: overview.yamlGroupNames.firstOrNull(),
            loading = state.linkImportLoading,
            result = state.decodeLinksResult,
            onDismiss = onCloseLinkImport,
            onDecode = onDecodeLinks,
            onImport = onImportDecodedNodes,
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

/** [names] with the fastest first, then those that failed and at last the untested ones. */
internal fun sortByDelay(names: List<String>, delays: Map<String, Int>): List<String> = names.sortedBy { name ->
    val delay = delays[name]
    when {
        delay == null -> Int.MAX_VALUE
        delay <= 0 -> Int.MAX_VALUE - 1
        else -> delay
    }
}

/**
 * Headers and rows of nodes are items of one lazy list, so an open group with hundreds of nodes
 * costs no more than what is on screen.
 */
@Composable
private fun PolicyGroupsView(
    state: MainUiState,
    onOpenProviders: () -> Unit,
    onToggleGroup: (String) -> Unit,
    onSelectProxy: (String, String) -> Unit,
    onTestSingleProxy: (String, String) -> Unit,
    onRunBatchDelayTest: (List<String>, String) -> Unit,
    onCancelDelayTest: () -> Unit,
    onToggleSortByDelay: () -> Unit,
) {
    val overview = state.proxyOverview
    val groups = remember(overview.groups) {
        overview.groups.filterNot { it.hidden }.sortedBy { it.name.equals("GLOBAL", ignoreCase = true) }
    }
    val nodesByName = remember(overview.nodes) { overview.nodes.associateBy { it.name } }
    val groupNames = remember(overview.groups) { overview.groups.map { it.name }.toSet() }
    // Groups that share their members would all show the spinner, so the one that was tapped is kept.
    var testedGroup by remember { mutableStateOf<String?>(null) }

    LazyColumn(
        modifier = Modifier.fillMaxSize(),
        contentPadding = PaddingValues(start = 16.dp, end = 16.dp, bottom = ListBottomPadding),
        verticalArrangement = Arrangement.spacedBy(8.dp),
    ) {
        item(key = "toolbar") {
            Row(
                modifier = Modifier.fillMaxWidth().padding(top = 2.dp),
                horizontalArrangement = Arrangement.SpaceBetween,
                verticalAlignment = Alignment.CenterVertically,
            ) {
                TextButton(onClick = onOpenProviders, contentPadding = PaddingValues(horizontal = 4.dp)) {
                    Icon(Icons.Outlined.CloudSync, contentDescription = null, modifier = Modifier.size(18.dp))
                    Spacer(Modifier.width(6.dp))
                    Text("Providers / 订阅集")
                    Icon(Icons.Outlined.ChevronRight, contentDescription = null, modifier = Modifier.size(18.dp))
                }
                ConcordChip("按延迟排序", selected = state.sortByDelay, onClick = onToggleSortByDelay)
            }
        }

        if (groups.isEmpty()) {
            item(key = "empty") {
                Box(Modifier.fillParentMaxHeight(0.7f)) {
                    EmptyState(
                        title = "暂无策略组",
                        summary = "点右上角 + 添加节点，或在「更多 → 配置与订阅」中导入订阅",
                        icon = Icons.Outlined.Hub,
                    )
                }
            }
        }

        groups.forEach { group ->
            val expanded = group.name in state.expandedGroups
            item(key = "group:${group.name}", contentType = "group") {
                GroupHeader(
                    group = group,
                    expanded = expanded,
                    delayMs = state.liveDelays[group.now],
                    testing = testedGroup == group.name && state.activeDelayRunId != null,
                    onToggle = { onToggleGroup(group.name) },
                    onTest = {
                        testedGroup = group.name
                        onRunBatchDelayTest(group.all, group.testUrl)
                    },
                    onCancelTest = onCancelDelayTest,
                )
            }
            if (expanded) {
                val members = if (state.sortByDelay) sortByDelay(group.all, state.liveDelays) else group.all
                item(key = "hint:${group.name}", contentType = "hint") {
                    Text(
                        text = "点按切换，长按单独测速",
                        style = MaterialTheme.typography.labelSmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                        modifier = Modifier.padding(start = 4.dp),
                    )
                }
                val rows = members.chunked(2)
                items(rows.size, key = { "row:${group.name}:$it" }, contentType = { "row" }) { index ->
                    Row(
                        modifier = Modifier
                            .fillMaxWidth()
                            .height(IntrinsicSize.Min)
                            .padding(bottom = if (index == rows.lastIndex) 8.dp else 0.dp),
                        horizontalArrangement = Arrangement.spacedBy(8.dp),
                    ) {
                        rows[index].forEach { name ->
                            val node = nodesByName[name]
                            ProxyTile(
                                name = name,
                                badge = node?.protocolBadge ?: builtinBadge(name, name in groupNames),
                                selected = name == group.now,
                                delayMs = state.liveDelays[name] ?: node?.delayMs,
                                testing = name in state.testingProxies,
                                onClick = { onSelectProxy(group.name, name) },
                                onLongClick = { onTestSingleProxy(name, group.testUrl) },
                                modifier = Modifier.weight(1f).fillMaxHeight(),
                            )
                        }
                        if (rows[index].size == 1) Spacer(Modifier.weight(1f))
                    }
                }
            }
        }
    }
}

@Composable
private fun GroupHeader(
    group: ProxyGroupItem,
    expanded: Boolean,
    delayMs: Int?,
    testing: Boolean,
    onToggle: () -> Unit,
    onTest: () -> Unit,
    onCancelTest: () -> Unit,
) {
    ConcordCard(onClick = onToggle) {
        Row(
            modifier = Modifier.fillMaxWidth().padding(start = 16.dp, top = 8.dp, bottom = 8.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            Icon(
                imageVector = if (expanded) Icons.Outlined.ExpandMore else Icons.Outlined.ChevronRight,
                contentDescription = if (expanded) "收起" else "展开",
                tint = MaterialTheme.colorScheme.onSurfaceVariant,
                modifier = Modifier.size(20.dp),
            )
            Spacer(Modifier.width(10.dp))
            Column(modifier = Modifier.weight(1f)) {
                Row(verticalAlignment = Alignment.CenterVertically) {
                    Text(
                        text = group.name,
                        style = MaterialTheme.typography.titleSmall,
                        fontWeight = FontWeight.SemiBold,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis,
                        modifier = Modifier.weight(1f, fill = false),
                    )
                    Spacer(Modifier.width(8.dp))
                    MiniTag(groupTypeLabel(group.type), MaterialTheme.colorScheme.onSurfaceVariant)
                    Spacer(Modifier.width(6.dp))
                    Text(
                        text = "${group.all.size}",
                        style = MaterialTheme.typography.labelSmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                }
                if (group.now.isNotBlank()) {
                    Spacer(Modifier.height(2.dp))
                    Text(
                        text = group.now,
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.primary,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis,
                    )
                }
            }
            if (delayMs != null) {
                Spacer(Modifier.width(8.dp))
                LatencyBadge(delayMs, testing = false)
            }
            // Material's icon button is 48 dp wide and high.
            IconButton(onClick = if (testing) onCancelTest else onTest) {
                if (testing) {
                    Box(contentAlignment = Alignment.Center) {
                        CircularProgressIndicator(modifier = Modifier.size(28.dp), strokeWidth = 2.dp)
                        Icon(
                            Icons.Outlined.Stop,
                            contentDescription = "停止测速",
                            tint = MaterialTheme.colorScheme.error,
                            modifier = Modifier.size(16.dp),
                        )
                    }
                } else {
                    Icon(
                        Icons.Outlined.Speed,
                        contentDescription = "测速整组",
                        tint = MaterialTheme.colorScheme.primary,
                        modifier = Modifier.size(22.dp),
                    )
                }
            }
        }
    }
}

@OptIn(ExperimentalFoundationApi::class)
@Composable
private fun ProxyTile(
    name: String,
    badge: String,
    selected: Boolean,
    delayMs: Int?,
    testing: Boolean,
    onClick: () -> Unit,
    onLongClick: () -> Unit,
    modifier: Modifier = Modifier,
) {
    val haptics = LocalHapticFeedback.current
    Surface(
        shape = ConcordShapes.tile,
        color = if (selected) MaterialTheme.colorScheme.primaryContainer else MaterialTheme.colorScheme.surfaceContainer,
        contentColor = if (selected) MaterialTheme.colorScheme.onPrimaryContainer else MaterialTheme.colorScheme.onSurface,
        border = BorderStroke(
            if (selected) 1.5.dp else 1.dp,
            if (selected) MaterialTheme.colorScheme.primary else MaterialTheme.colorScheme.outlineVariant,
        ),
        modifier = modifier.clip(ConcordShapes.tile).combinedClickable(
            onLongClickLabel = "单独测速",
            onLongClick = {
                haptics.performHapticFeedback(HapticFeedbackType.LongPress)
                onLongClick()
            },
            onClick = onClick,
        ),
    ) {
        Column(
            modifier = Modifier.padding(horizontal = 12.dp, vertical = 10.dp),
            verticalArrangement = Arrangement.SpaceBetween,
        ) {
            Text(
                text = name,
                style = MaterialTheme.typography.bodyMedium,
                fontWeight = if (selected) FontWeight.SemiBold else FontWeight.Medium,
                maxLines = 2,
                overflow = TextOverflow.Ellipsis,
            )
            Row(
                modifier = Modifier.fillMaxWidth().padding(top = 6.dp),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                Text(
                    text = badge,
                    style = MaterialTheme.typography.labelSmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                    modifier = Modifier.weight(1f),
                )
                LatencyBadge(delayMs = delayMs, testing = testing)
            }
        }
    }
}

@Composable
private fun AllNodesView(
    state: MainUiState,
    onEditNode: (String) -> Unit,
    onTestSingleProxy: (String) -> Unit,
    onRunBatchDelayTest: (List<String>) -> Unit,
    onCancelDelayTest: () -> Unit,
    onCopyLink: (String) -> Unit,
    onDuplicateNode: (String) -> Unit,
    onRequestDelete: (String) -> Unit,
) {
    var search by rememberSaveable { mutableStateOf("") }
    var protocol by rememberSaveable { mutableStateOf<String?>(null) }
    val nodes = state.proxyOverview.nodes
    val protocols = remember(nodes) {
        nodes.map { it.type.lowercase() }.filter { it.isNotBlank() }.distinct().sorted()
    }
    val filtered = remember(nodes, search, protocol) {
        val needle = search.trim()
        nodes.filter { node ->
            (protocol == null || node.type.equals(protocol, ignoreCase = true)) &&
                (needle.isEmpty() || (node.groups + node.name + node.server + node.type).any { it.contains(needle, ignoreCase = true) })
        }
    }
    val testing = state.activeDelayRunId != null || state.testingProxies.isNotEmpty()

    Column(modifier = Modifier.fillMaxSize()) {
        Row(
            modifier = Modifier.fillMaxWidth().padding(start = 16.dp, end = 16.dp, top = 8.dp),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(8.dp),
        ) {
            SearchField(
                query = search,
                placeholder = "搜索节点、地址或策略组",
                modifier = Modifier.weight(1f),
                onChange = { search = it },
            )
            FilledTonalButton(
                onClick = { if (testing) onCancelDelayTest() else onRunBatchDelayTest(filtered.map { it.name }) },
                enabled = testing || filtered.isNotEmpty(),
                shape = ConcordShapes.tile,
                contentPadding = PaddingValues(horizontal = 14.dp),
                modifier = Modifier.height(46.dp),
            ) {
                Icon(
                    imageVector = if (testing) Icons.Outlined.Stop else Icons.Outlined.Speed,
                    contentDescription = null,
                    modifier = Modifier.size(18.dp),
                )
                Spacer(Modifier.width(6.dp))
                Text(if (testing) "停止" else "测速")
            }
        }

        if (protocols.size > 1) {
            ChipRow {
                ConcordChip("全部", protocol == null) { protocol = null }
                protocols.forEach { type ->
                    ConcordChip(type.uppercase(), protocol == type) { protocol = if (protocol == type) null else type }
                }
            }
        } else {
            Spacer(Modifier.height(8.dp))
        }

        if (nodes.isEmpty()) {
            EmptyState("暂无节点", "点右上角 + 手动添加，或导入分享链接", icon = Icons.Outlined.Hub)
        } else if (filtered.isEmpty()) {
            EmptyState(
                title = "无匹配节点",
                icon = Icons.Outlined.SearchOff,
                action = {
                    FilledTonalButton(onClick = {
                        search = ""
                        protocol = null
                    }) { Text("清除筛选") }
                },
            )
        } else {
            LazyColumn(
                modifier = Modifier.fillMaxSize(),
                contentPadding = PaddingValues(start = 16.dp, end = 16.dp, bottom = ListBottomPadding),
                verticalArrangement = Arrangement.spacedBy(8.dp),
            ) {
                items(filtered, key = { it.name }) { node ->
                    NodeCard(
                        node = node,
                        delayMs = state.liveDelays[node.name] ?: node.delayMs,
                        testing = node.name in state.testingProxies,
                        onEdit = { onEditNode(node.name) },
                        onTest = { onTestSingleProxy(node.name) },
                        onCopyLink = { onCopyLink(node.name) },
                        onDuplicate = { onDuplicateNode(node.name) },
                        onDelete = { onRequestDelete(node.name) },
                    )
                }
            }
        }
    }
}

@OptIn(ExperimentalLayoutApi::class)
@Composable
private fun NodeCard(
    node: ProxyNodeItem,
    delayMs: Int?,
    testing: Boolean,
    onEdit: () -> Unit,
    onTest: () -> Unit,
    onCopyLink: () -> Unit,
    onDuplicate: () -> Unit,
    onDelete: () -> Unit,
) {
    var menuOpen by remember { mutableStateOf(false) }
    ConcordCard(onClick = if (node.editable) onEdit else null) {
        Row(
            modifier = Modifier.fillMaxWidth().padding(start = 16.dp, top = 10.dp, bottom = 10.dp, end = 4.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            Column(modifier = Modifier.weight(1f)) {
                Text(
                    text = node.name,
                    style = MaterialTheme.typography.titleSmall,
                    fontWeight = FontWeight.SemiBold,
                    maxLines = 2,
                    overflow = TextOverflow.Ellipsis,
                )
                if (node.server.isNotBlank()) {
                    val color = MaterialTheme.colorScheme.onSurfaceVariant
                    Row {
                        MonoText(node.server, Modifier.weight(1f, fill = false), color, maxLines = 1)
                        MonoText(":${node.port}", color = color, maxLines = 1)
                    }
                }
                Spacer(Modifier.height(6.dp))
                FlowRow(
                    horizontalArrangement = Arrangement.spacedBy(5.dp),
                    verticalArrangement = Arrangement.spacedBy(5.dp),
                ) {
                    MiniTag(node.protocolBadge, MaterialTheme.colorScheme.primary)
                    node.provider?.takeIf { it.isNotBlank() }?.let {
                        MiniTag("Provider · $it", MaterialTheme.colorScheme.tertiary)
                    }
                    node.groups.take(4).forEach { MiniTag(it, MaterialTheme.colorScheme.onSurfaceVariant) }
                    if (node.groups.size > 4) {
                        MiniTag("+${node.groups.size - 4}", MaterialTheme.colorScheme.onSurfaceVariant)
                    }
                }
            }
            Spacer(Modifier.width(4.dp))
            // Tapping the figure measures it again.
            Box(
                contentAlignment = Alignment.Center,
                modifier = Modifier
                    .sizeIn(minWidth = 48.dp, minHeight = 48.dp)
                    .clip(ConcordShapes.chip)
                    .clickable(enabled = !testing, onClickLabel = "测速", onClick = onTest),
            ) {
                if (delayMs == null && !testing) {
                    Icon(
                        Icons.Outlined.Speed,
                        contentDescription = "测速",
                        tint = MaterialTheme.colorScheme.onSurfaceVariant,
                        modifier = Modifier.size(20.dp),
                    )
                } else {
                    LatencyBadge(delayMs, testing)
                }
            }
            Box {
                IconButton(onClick = { menuOpen = true }) {
                    Icon(
                        Icons.Outlined.MoreVert,
                        contentDescription = "节点操作",
                        tint = MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                }
                ConcordMenu(expanded = menuOpen, onDismissRequest = { menuOpen = false }) {
                    @Composable
                    fun entry(text: String, icon: ImageVector, color: Color = MaterialTheme.colorScheme.onSurface, action: () -> Unit) =
                        DropdownMenuItem(
                            text = { Text(text, color = color) },
                            leadingIcon = { Icon(icon, contentDescription = null, tint = color) },
                            onClick = {
                                menuOpen = false
                                action()
                            },
                        )
                    if (node.editable) entry("编辑节点", Icons.Outlined.Edit, action = onEdit)
                    entry("立即测速", Icons.Outlined.Speed, action = onTest)
                    entry("复制分享链接", Icons.Outlined.Link, action = onCopyLink)
                    if (node.editable) {
                        entry("复制节点", Icons.Outlined.ContentCopy, action = onDuplicate)
                        entry("删除节点", Icons.Outlined.Delete, MaterialTheme.colorScheme.error, onDelete)
                    }
                }
            }
        }
    }
}

@Composable
private fun LatencyBadge(delayMs: Int?, testing: Boolean) {
    if (testing) {
        CircularProgressIndicator(modifier = Modifier.size(14.dp), strokeWidth = 2.dp)
        return
    }
    val (label, color) = when {
        delayMs == null -> "—" to MaterialTheme.colorScheme.onSurfaceVariant
        delayMs == -1 -> "超时" to MaterialTheme.colorScheme.error
        delayMs <= 0 -> "失败" to MaterialTheme.colorScheme.error
        delayMs < 150 -> "$delayMs ms" to MaterialTheme.colorScheme.secondary
        delayMs <= 400 -> "$delayMs ms" to MaterialTheme.colorScheme.tertiary
        else -> "$delayMs ms" to MaterialTheme.extraColors.slow
    }
    Text(
        text = label,
        style = MaterialTheme.typography.labelMedium,
        fontWeight = FontWeight.SemiBold,
        color = color,
        maxLines = 1,
        softWrap = false,
    )
}

@OptIn(ExperimentalLayoutApi::class)
@Composable
private fun LinkImportDialog(
    availableGroups: List<String>,
    defaultGroup: String?,
    loading: Boolean,
    result: DecodeLinksResult?,
    onDismiss: () -> Unit,
    onDecode: (String) -> Unit,
    onImport: (List<String>, List<String>) -> Unit,
) {
    val context = LocalContext.current
    var rawText by remember { mutableStateOf("") }
    val selectedIndices = remember(result) {
        mutableStateMapOf<Int, Boolean>().apply {
            result?.proxies?.indices?.forEach { put(it, true) }
        }
    }
    val selectedGroups = remember(availableGroups, defaultGroup) {
        mutableStateMapOf<String, Boolean>().apply {
            availableGroups.forEach { put(it, it == defaultGroup) }
        }
    }

    ConcordDialog(
        title = "导入分享链接",
        onDismiss = onDismiss,
        dismissOnClickOutside = false,
        confirmButton = {
            val chosen = result?.proxies
                ?.filterIndexed { idx, _ -> selectedIndices[idx] == true }
                ?.map { it.rawJson }
                .orEmpty()
            Button(
                enabled = chosen.isNotEmpty(),
                onClick = {
                    val groups = selectedGroups.filterValues { it }.keys.toList()
                    onImport(chosen, groups)
                },
            ) {
                Text("导入 (${chosen.size})")
            }
        },
        dismissButton = {
            TextButton(onClick = onDismiss) { Text("取消") }
        },
    ) {
        OutlinedTextField(
            value = rawText,
            onValueChange = { rawText = it },
            label = { Text("每行一条分享链接 (vless://, ss://, trojan://, hy2://...)") },
            textStyle = MaterialTheme.typography.bodySmall.copy(fontFamily = FontFamily.Monospace),
            modifier = Modifier
                .fillMaxWidth()
                .height(110.dp),
        )
        Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            OutlinedButton(
                onClick = {
                    val cm = context.getSystemService(Context.CLIPBOARD_SERVICE) as? ClipboardManager
                    val text = cm?.primaryClip?.getItemAt(0)?.coerceToText(context)?.toString().orEmpty()
                    if (text.isNotBlank()) rawText = text
                },
            ) {
                Icon(Icons.Outlined.ContentPaste, null, Modifier.size(16.dp))
                Spacer(Modifier.width(4.dp))
                Text("粘贴剪贴板")
            }
            Button(
                onClick = { onDecode(rawText) },
                enabled = !loading && rawText.isNotBlank(),
            ) {
                Text(if (loading) "解析中…" else "解析链接")
            }
        }

        if (result != null) {
            if (!result.ok || result.proxies.isEmpty()) {
                Text(
                    text = result.error ?: "未解析出有效节点",
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.error,
                )
            } else {
                Text(
                    text = "已解析 ${result.proxies.size} 个节点：",
                    style = MaterialTheme.typography.labelMedium,
                    fontWeight = FontWeight.SemiBold,
                )
                LazyColumn(Modifier.fillMaxWidth().heightIn(max = 200.dp)) {
                    items(result.proxies.size) { idx ->
                        val p = result.proxies[idx]
                        Row(
                            verticalAlignment = Alignment.CenterVertically,
                            modifier = Modifier
                                .fillMaxWidth()
                                .clickable { selectedIndices[idx] = !(selectedIndices[idx] ?: true) },
                        ) {
                            Checkbox(
                                checked = selectedIndices[idx] ?: true,
                                onCheckedChange = { selectedIndices[idx] = it },
                            )
                            Column(modifier = Modifier.weight(1f)) {
                                Text(p.name, style = MaterialTheme.typography.bodySmall, maxLines = 1, overflow = TextOverflow.Ellipsis)
                                Text(
                                    "${p.type.uppercase()} · ${p.server}:${p.port}",
                                    style = MaterialTheme.typography.labelSmall,
                                    fontFamily = FontFamily.Monospace,
                                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                                )
                            }
                        }
                    }
                }

                if (availableGroups.isNotEmpty()) {
                    Text("加入策略组：", style = MaterialTheme.typography.labelMedium)
                    FlowRow(
                        horizontalArrangement = Arrangement.spacedBy(6.dp),
                    ) {
                        availableGroups.forEach { g ->
                            ConcordChip(g, selectedGroups[g] == true) { selectedGroups[g] = !(selectedGroups[g] == true) }
                        }
                    }
                }
            }
        }
    }
}

private fun builtinBadge(name: String, isGroup: Boolean): String = when {
    isGroup -> "策略组"
    name.uppercase() in setOf("DIRECT", "PASS") -> "内置"
    name.uppercase().startsWith("REJECT") -> "拒绝"
    else -> ""
}

/** The core answers with Mihomo's names (`Selector`), profiles use others (`select`). */
private fun groupTypeLabel(type: String): String = when (type.lowercase().replace("-", "")) {
    "select", "selector" -> "手动"
    "urltest" -> "自动测速"
    "fallback" -> "故障转移"
    "loadbalance" -> "负载均衡"
    "relay" -> "链式"
    else -> type.uppercase()
}

private fun copyText(context: Context, label: String, text: String) {
    val cm = context.getSystemService(Context.CLIPBOARD_SERVICE) as? ClipboardManager ?: return
    cm.setPrimaryClip(ClipData.newPlainText(label, text))
}

/** What deleting a node changes besides the node itself. */
internal fun describeDeletion(nodeName: String, refs: NodeReferences): String = buildString {
    append("确定删除节点「$nodeName」？")
    if (refs.isEmpty) return@buildString
    fun section(title: String, items: List<String>) {
        if (items.isEmpty()) return
        append("\n\n$title")
        items.take(5).forEach { append("\n· $it") }
        if (items.size > 5) append("\n· 等 ${items.size} 项")
    }
    section("从这些策略组移除：", refs.groups)
    section("这些规则改为指向「${refs.ruleFallback}」：", refs.rules)
    section("这些节点不再经它中转，改为直接连接：", refs.dialers)
    section("以下位置仍会引用它，需要手动修改：", refs.others)
}
