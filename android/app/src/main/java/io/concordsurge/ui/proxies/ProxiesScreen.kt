package io.concordsurge.ui.proxies

import android.content.ClipData
import android.content.ClipboardManager
import android.content.Context
import androidx.compose.animation.AnimatedVisibility
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.ExperimentalFoundationApi
import androidx.compose.foundation.clickable
import androidx.compose.foundation.combinedClickable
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
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.outlined.Sort
import androidx.compose.material.icons.outlined.Add
import androidx.compose.material.icons.outlined.Close
import androidx.compose.material.icons.outlined.Code
import androidx.compose.material.icons.outlined.ContentCopy
import androidx.compose.material.icons.outlined.ContentPaste
import androidx.compose.material.icons.outlined.Delete
import androidx.compose.material.icons.outlined.Edit
import androidx.compose.material.icons.outlined.ExpandLess
import androidx.compose.material.icons.outlined.ExpandMore
import androidx.compose.material.icons.outlined.Link
import androidx.compose.material.icons.outlined.MoreVert
import androidx.compose.material.icons.outlined.Search
import androidx.compose.material.icons.outlined.Speed
import androidx.compose.material.icons.outlined.Stop
import androidx.compose.material.icons.outlined.Tune
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.Card
import androidx.compose.material3.CardDefaults
import androidx.compose.material3.Checkbox
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.DropdownMenu
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.FilterChip
import androidx.compose.material3.FloatingActionButton
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.ListItem
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.ModalBottomSheet
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.SegmentedButton
import androidx.compose.material3.SegmentedButtonDefaults
import androidx.compose.material3.SingleChoiceSegmentedButtonRow
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.foundation.verticalScroll
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateMapOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import io.concordsurge.shared.model.DecodeLinksResult
import io.concordsurge.shared.model.ProxyGroupItem
import io.concordsurge.shared.model.ProxyNodeItem
import io.concordsurge.ui.MainUiState
import io.concordsurge.shared.model.NodeReferences
import io.concordsurge.ui.YamlErrorBanner
import io.concordsurge.ui.requests.MiniTag

private val LatencyGreen = Color(0xFF22C55E)
private val LatencyAmber = Color(0xFFF59E0B)
private val LatencyOrange = Color(0xFFF97316)
private val LatencyRed = Color(0xFFEF4444)

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun ProxiesScreen(
    state: MainUiState,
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
    var segment by remember { mutableIntStateOf(0) } // 0 = 策略组, 1 = 全部节点
    var addSheetOpen by remember { mutableStateOf(false) }
    var deleteConfirmNode by remember { mutableStateOf<String?>(null) }

    val context = LocalContext.current
    val nodesByName = remember(state.proxyOverview.nodes) {
        state.proxyOverview.nodes.associateBy { it.name }
    }

    Box(modifier = Modifier.fillMaxSize()) {
        Column(modifier = Modifier.fillMaxSize()) {
            // Top segmented switch
            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(horizontal = 16.dp, vertical = 8.dp),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                SingleChoiceSegmentedButtonRow(modifier = Modifier.weight(1f)) {
                    SegmentedButton(
                        selected = segment == 0,
                        onClick = { segment = 0 },
                        shape = SegmentedButtonDefaults.itemShape(0, 2),
                        label = { Text("策略组 (${state.proxyOverview.groups.count { !it.hidden }})") },
                    )
                    SegmentedButton(
                        selected = segment == 1,
                        onClick = { segment = 1 },
                        shape = SegmentedButtonDefaults.itemShape(1, 2),
                        label = { Text("全部节点 (${state.proxyOverview.nodes.size})") },
                    )
                }
            }

            state.proxyOverview.yamlParseError?.let { error ->
                YamlErrorBanner(error, onOpenEditor, Modifier.padding(horizontal = 16.dp, vertical = 4.dp))
            }

            if (segment == 0) {
                PolicyGroupsView(
                    state = state,
                    nodesByName = nodesByName,
                    onSelectProxy = onSelectProxy,
                    onTestSingleProxy = onTestSingleProxy,
                    onRunBatchDelayTest = onRunBatchDelayTest,
                    onCancelDelayTest = onCancelDelayTest,
                    onToggleSortByDelay = onToggleSortByDelay,
                )
            } else {
                AllNodesView(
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

        if (state.proxyOverview.yamlParseError == null) {
            FloatingActionButton(
                onClick = { addSheetOpen = true },
                containerColor = MaterialTheme.colorScheme.primary,
                contentColor = MaterialTheme.colorScheme.onPrimary,
                modifier = Modifier
                    .align(Alignment.BottomEnd)
                    .padding(16.dp),
            ) {
                Icon(Icons.Outlined.Add, contentDescription = "添加节点")
            }
        }
    }

    if (addSheetOpen) {
        ModalBottomSheet(onDismissRequest = { addSheetOpen = false }) {
            Column(modifier = Modifier.padding(bottom = 24.dp)) {
                Text(
                    text = "添加节点",
                    style = MaterialTheme.typography.titleMedium,
                    fontWeight = FontWeight.SemiBold,
                    modifier = Modifier.padding(horizontal = 20.dp, vertical = 8.dp),
                )
                ListItem(
                    headlineContent = { Text("手动添加节点") },
                    supportingContent = { Text("支持 Snell v1-6 / VLESS / Hysteria2 / Trojan / SS / VMess / TUIC / WireGuard / Naive / HTTP / SOCKS5") },
                    leadingContent = { Icon(Icons.Outlined.Tune, null, tint = MaterialTheme.colorScheme.primary) },
                    modifier = Modifier.clickable {
                        addSheetOpen = false
                        onOpenNodeEditor(null, false)
                    },
                )
                ListItem(
                    headlineContent = { Text("从剪贴板导入分享链接") },
                    supportingContent = { Text("支持多行 vless://、ss://、trojan://、hy2://、vmess://、tuic:// 自动解析与勾选导入") },
                    leadingContent = { Icon(Icons.Outlined.Link, null, tint = MaterialTheme.colorScheme.secondary) },
                    modifier = Modifier.clickable {
                        addSheetOpen = false
                        onOpenLinkImport()
                    },
                )
                ListItem(
                    headlineContent = { Text("粘贴单节点 YAML") },
                    supportingContent = { Text("直接进入单节点 YAML 编辑器，支持任意扩展字段与 Concord 预校验") },
                    leadingContent = { Icon(Icons.Outlined.Code, null, tint = MaterialTheme.colorScheme.tertiary) },
                    modifier = Modifier.clickable {
                        addSheetOpen = false
                        onOpenNodeEditor(null, true)
                    },
                )
            }
        }
    }

    if (state.linkImportOpen) {
        LinkImportDialog(
            availableGroups = state.proxyOverview.yamlGroupNames,
            defaultGroup = state.proxyOverview.groups
                .firstOrNull { !it.name.equals("GLOBAL", true) && it.type.equals("select", true) }
                ?.name
                ?: state.proxyOverview.yamlGroupNames.firstOrNull(),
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
        AlertDialog(
            onDismissRequest = { deleteConfirmNode = null },
            title = { Text("删除节点") },
            text = {
                Text(
                    text = when {
                        !loaded -> "正在检查引用…"
                        else -> references?.let { describeDeletion(targetName, it) } ?: "无法读取配置，不能删除"
                    },
                    modifier = Modifier.verticalScroll(rememberScrollState()),
                )
            },
            confirmButton = {
                Button(
                    onClick = {
                        deleteConfirmNode = null
                        onDeleteNode(targetName)
                    },
                    enabled = references != null,
                ) { Text("删除") }
            },
            dismissButton = {
                TextButton(onClick = { deleteConfirmNode = null }) { Text("取消") }
            },
        )
    }
}

@OptIn(ExperimentalFoundationApi::class)
@Composable
private fun PolicyGroupsView(
    state: MainUiState,
    nodesByName: Map<String, ProxyNodeItem>,
    onSelectProxy: (String, String) -> Unit,
    onTestSingleProxy: (String, String) -> Unit,
    onRunBatchDelayTest: (List<String>, String) -> Unit,
    onCancelDelayTest: () -> Unit,
    onToggleSortByDelay: () -> Unit,
) {
    val visibleGroups = remember(state.proxyOverview.groups) {
        val nonHidden = state.proxyOverview.groups.filterNot { it.hidden }
        val nonGlobal = nonHidden.filterNot { it.name.equals("GLOBAL", ignoreCase = true) }
        val global = nonHidden.filter { it.name.equals("GLOBAL", ignoreCase = true) }
        nonGlobal + global
    }
    val expandedState = remember { mutableStateMapOf<String, Boolean>() }

    if (visibleGroups.isEmpty()) {
        Box(
            modifier = Modifier
                .fillMaxSize()
                .padding(32.dp),
            contentAlignment = Alignment.Center,
        ) {
            Column(horizontalAlignment = Alignment.CenterHorizontally) {
                Text("暂无策略组", style = MaterialTheme.typography.titleMedium, fontWeight = FontWeight.SemiBold)
                Spacer(Modifier.height(6.dp))
                Text(
                    text = "点右下角 + 添加节点，或在「更多 → 配置与订阅」中导入订阅或新建空白配置。",
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
            }
        }
        return
    }

    LazyColumn(
        modifier = Modifier.fillMaxSize(),
        contentPadding = PaddingValues(start = 16.dp, end = 16.dp, top = 4.dp, bottom = 88.dp),
        verticalArrangement = Arrangement.spacedBy(12.dp),
    ) {
        items(visibleGroups, key = { it.name }) { group ->
            val defaultExpanded = !group.name.equals("GLOBAL", ignoreCase = true)
            val expanded = expandedState[group.name] ?: defaultExpanded
            val isGroupTesting = group.all.any { it in state.testingProxies }

            Card(
                shape = RoundedCornerShape(14.dp),
                colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surfaceContainer),
                border = BorderStroke(1.dp, MaterialTheme.colorScheme.outline.copy(alpha = 0.35f)),
            ) {
                Column(modifier = Modifier.padding(12.dp)) {
                    Row(
                        modifier = Modifier
                            .fillMaxWidth()
                            .clickable { expandedState[group.name] = !expanded },
                        verticalAlignment = Alignment.CenterVertically,
                    ) {
                        Column(modifier = Modifier.weight(1f)) {
                            Row(verticalAlignment = Alignment.CenterVertically) {
                                Text(
                                    text = group.name,
                                    style = MaterialTheme.typography.titleSmall,
                                    fontWeight = FontWeight.SemiBold,
                                    maxLines = 1,
                                    overflow = TextOverflow.Ellipsis,
                                )
                                Spacer(Modifier.width(6.dp))
                                MiniTag(
                                    text = group.type.uppercase(),
                                    color = MaterialTheme.colorScheme.primary,
                                )
                                Spacer(Modifier.width(6.dp))
                                Text(
                                    text = "${group.all.size}",
                                    style = MaterialTheme.typography.labelSmall,
                                    fontFamily = FontFamily.Monospace,
                                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                                )
                            }
                            if (group.now.isNotBlank()) {
                                Spacer(Modifier.height(2.dp))
                                Text(
                                    text = "当前：${group.now}",
                                    style = MaterialTheme.typography.bodySmall,
                                    color = MaterialTheme.colorScheme.secondary,
                                    maxLines = 1,
                                    overflow = TextOverflow.Ellipsis,
                                )
                            }
                        }

                        IconButton(onClick = onToggleSortByDelay, modifier = Modifier.size(34.dp)) {
                            Icon(
                                imageVector = Icons.AutoMirrored.Outlined.Sort,
                                contentDescription = "按延迟排序",
                                tint = if (state.sortByDelay) MaterialTheme.colorScheme.primary else MaterialTheme.colorScheme.onSurfaceVariant,
                                modifier = Modifier.size(18.dp),
                            )
                        }
                        IconButton(
                            onClick = {
                                if (isGroupTesting) {
                                    onCancelDelayTest()
                                } else {
                                    onRunBatchDelayTest(group.all, group.testUrl)
                                }
                            },
                            modifier = Modifier.size(34.dp),
                        ) {
                            Icon(
                                imageVector = if (isGroupTesting) Icons.Outlined.Stop else Icons.Outlined.Speed,
                                contentDescription = if (isGroupTesting) "停止测速" else "并发测速",
                                tint = if (isGroupTesting) LatencyRed else MaterialTheme.colorScheme.primary,
                                modifier = Modifier.size(18.dp),
                            )
                        }
                        Icon(
                            imageVector = if (expanded) Icons.Outlined.ExpandLess else Icons.Outlined.ExpandMore,
                            contentDescription = null,
                            tint = MaterialTheme.colorScheme.onSurfaceVariant,
                        )
                    }

                    AnimatedVisibility(visible = expanded) {
                        val orderedMembers = remember(group.all, state.sortByDelay, state.liveDelays) {
                            if (!state.sortByDelay) {
                                group.all
                            } else {
                                group.all.sortedBy { name ->
                                    val d = state.liveDelays[name]
                                    when {
                                        d != null && d > 0 -> d
                                        d != null && d <= 0 -> Int.MAX_VALUE - 1
                                        else -> Int.MAX_VALUE
                                    }
                                }
                            }
                        }

                        Column(
                            modifier = Modifier.padding(top = 10.dp),
                            verticalArrangement = Arrangement.spacedBy(8.dp),
                        ) {
                            orderedMembers.chunked(2).forEach { pair ->
                                Row(
                                    modifier = Modifier.fillMaxWidth(),
                                    horizontalArrangement = Arrangement.spacedBy(8.dp),
                                ) {
                                    pair.forEach { memberName ->
                                        val selected = memberName == group.now
                                        val node = nodesByName[memberName]
                                        val delayVal = state.liveDelays[memberName] ?: node?.delayMs
                                        val testing = memberName in state.testingProxies

                                        CompactProxyTile(
                                            name = memberName,
                                            protocolBadge = node?.protocolBadge ?: inferBuiltinBadge(memberName),
                                            selected = selected,
                                            delayMs = delayVal,
                                            testing = testing,
                                            onClick = { onSelectProxy(group.name, memberName) },
                                            onLongClick = { onTestSingleProxy(memberName, group.testUrl) },
                                            modifier = Modifier.weight(1f),
                                        )
                                    }
                                    if (pair.size == 1) {
                                        Spacer(Modifier.weight(1f))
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

@OptIn(ExperimentalFoundationApi::class)
@Composable
private fun CompactProxyTile(
    name: String,
    protocolBadge: String,
    selected: Boolean,
    delayMs: Int?,
    testing: Boolean,
    onClick: () -> Unit,
    onLongClick: () -> Unit,
    modifier: Modifier = Modifier,
) {
    val bgColor = if (selected) {
        MaterialTheme.colorScheme.primary.copy(alpha = 0.16f)
    } else {
        MaterialTheme.colorScheme.surfaceContainerHigh
    }
    val borderColor = if (selected) {
        MaterialTheme.colorScheme.primary
    } else {
        MaterialTheme.colorScheme.outline.copy(alpha = 0.25f)
    }

    Surface(
        shape = RoundedCornerShape(10.dp),
        color = bgColor,
        border = BorderStroke(if (selected) 1.5.dp else 1.dp, borderColor),
        modifier = modifier.combinedClickable(
            onClick = onClick,
            onLongClick = onLongClick,
        ),
    ) {
        Column(modifier = Modifier.padding(horizontal = 10.dp, vertical = 9.dp)) {
            Text(
                text = name,
                style = MaterialTheme.typography.bodyMedium,
                fontWeight = if (selected) FontWeight.SemiBold else FontWeight.Medium,
                color = if (selected) MaterialTheme.colorScheme.primary else MaterialTheme.colorScheme.onSurface,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
            )
            Spacer(Modifier.height(5.dp))
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.SpaceBetween,
                verticalAlignment = Alignment.CenterVertically,
            ) {
                Text(
                    text = protocolBadge,
                    style = MaterialTheme.typography.labelSmall,
                    fontFamily = FontFamily.Monospace,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                )
                LatencyBadge(delayMs = delayMs, testing = testing)
            }
        }
    }
}

@OptIn(ExperimentalLayoutApi::class)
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
    var search by remember { mutableStateOf("") }
    var selectedProto by remember { mutableStateOf<String?>(null) }

    val availableProtos = remember(state.proxyOverview.nodes) {
        state.proxyOverview.nodes.map { it.type.lowercase() }.filter { it.isNotBlank() }.distinct().sorted()
    }

    val filtered = remember(state.proxyOverview.nodes, search, selectedProto) {
        val q = search.trim().lowercase()
        state.proxyOverview.nodes.filter { node ->
            val protoOk = selectedProto == null || node.type.equals(selectedProto, ignoreCase = true)
            val queryOk = q.isEmpty() ||
                node.name.lowercase().contains(q) ||
                node.server.lowercase().contains(q) ||
                node.type.lowercase().contains(q) ||
                node.groups.any { it.lowercase().contains(q) }
            protoOk && queryOk
        }
    }

    val isTestingAny = state.activeDelayRunId != null || state.testingProxies.isNotEmpty()

    Column(modifier = Modifier.fillMaxSize()) {
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .padding(horizontal = 16.dp, vertical = 4.dp),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(8.dp),
        ) {
            OutlinedTextField(
                value = search,
                onValueChange = { search = it },
                placeholder = { Text("搜索节点名、域名、协议或策略组") },
                leadingIcon = { Icon(Icons.Outlined.Search, null, Modifier.size(18.dp)) },
                trailingIcon = {
                    if (search.isNotEmpty()) {
                        IconButton(onClick = { search = "" }) {
                            Icon(Icons.Outlined.Close, null, Modifier.size(16.dp))
                        }
                    }
                },
                singleLine = true,
                modifier = Modifier.weight(1f),
            )
            OutlinedButton(
                onClick = {
                    if (isTestingAny) {
                        onCancelDelayTest()
                    } else {
                        onRunBatchDelayTest(filtered.map { it.name })
                    }
                },
                contentPadding = PaddingValues(horizontal = 12.dp, vertical = 14.dp),
            ) {
                Icon(
                    imageVector = if (isTestingAny) Icons.Outlined.Stop else Icons.Outlined.Speed,
                    contentDescription = null,
                    modifier = Modifier.size(18.dp),
                )
                Spacer(Modifier.width(4.dp))
                Text(if (isTestingAny) "停止" else "测速")
            }
        }

        if (availableProtos.isNotEmpty()) {
            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .horizontalScroll(rememberScrollState())
                    .padding(horizontal = 16.dp, vertical = 4.dp),
                horizontalArrangement = Arrangement.spacedBy(6.dp),
            ) {
                FilterChip(
                    selected = selectedProto == null,
                    onClick = { selectedProto = null },
                    label = { Text("全部 (${state.proxyOverview.nodes.size})") },
                )
                availableProtos.forEach { proto ->
                    FilterChip(
                        selected = selectedProto == proto,
                        onClick = { selectedProto = if (selectedProto == proto) null else proto },
                        label = { Text(proto.uppercase()) },
                    )
                }
            }
        }

        if (filtered.isEmpty()) {
            Box(
                modifier = Modifier
                    .fillMaxSize()
                    .padding(32.dp),
                contentAlignment = Alignment.Center,
            ) {
                Text(
                    text = if (state.proxyOverview.nodes.isEmpty()) "暂无节点，点击右下角 + 手动添加或导入链接" else "无匹配节点",
                    style = MaterialTheme.typography.bodyMedium,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
            }
        } else {
            LazyColumn(
                modifier = Modifier.fillMaxSize(),
                contentPadding = PaddingValues(start = 16.dp, end = 16.dp, top = 4.dp, bottom = 88.dp),
                verticalArrangement = Arrangement.spacedBy(8.dp),
            ) {
                items(filtered, key = { it.name }) { node ->
                    var menuOpen by remember { mutableStateOf(false) }
                    val delayVal = state.liveDelays[node.name] ?: node.delayMs
                    val testing = node.name in state.testingProxies

                    Card(
                        shape = RoundedCornerShape(12.dp),
                        colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surfaceContainer),
                        border = BorderStroke(1.dp, MaterialTheme.colorScheme.outline.copy(alpha = 0.3f)),
                        modifier = Modifier.clickable(enabled = node.editable) { onEditNode(node.name) },
                    ) {
                        Row(
                            modifier = Modifier
                                .fillMaxWidth()
                                .padding(start = 12.dp, top = 10.dp, bottom = 10.dp, end = 4.dp),
                            verticalAlignment = Alignment.CenterVertically,
                        ) {
                            Column(modifier = Modifier.weight(1f)) {
                                Row(verticalAlignment = Alignment.CenterVertically) {
                                    Text(
                                        text = node.name,
                                        style = MaterialTheme.typography.titleSmall,
                                        fontWeight = FontWeight.SemiBold,
                                        maxLines = 1,
                                        overflow = TextOverflow.Ellipsis,
                                        modifier = Modifier.weight(1f, fill = false),
                                    )
                                    Spacer(Modifier.width(6.dp))
                                    MiniTag(
                                        text = node.protocolBadge,
                                        color = MaterialTheme.colorScheme.primary,
                                    )
                                    if (!node.provider.isNullOrBlank()) {
                                        Spacer(Modifier.width(4.dp))
                                        MiniTag(
                                            text = node.provider!!,
                                            color = MaterialTheme.colorScheme.tertiary,
                                        )
                                    }
                                }
                                Spacer(Modifier.height(3.dp))
                                Text(
                                    text = if (node.server.isNotBlank()) "${node.server}:${node.port}" else "Provider 节点",
                                    style = MaterialTheme.typography.bodySmall,
                                    fontFamily = FontFamily.Monospace,
                                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                                    maxLines = 1,
                                    overflow = TextOverflow.Ellipsis,
                                )
                                if (node.groups.isNotEmpty()) {
                                    Spacer(Modifier.height(4.dp))
                                    FlowRow(
                                        horizontalArrangement = Arrangement.spacedBy(4.dp),
                                        verticalArrangement = Arrangement.spacedBy(4.dp),
                                    ) {
                                        node.groups.take(4).forEach { g ->
                                            MiniTag(text = g, color = MaterialTheme.colorScheme.secondary)
                                        }
                                    }
                                }
                            }

                            Spacer(Modifier.width(8.dp))
                            LatencyBadge(delayMs = delayVal, testing = testing)

                            Box {
                                IconButton(onClick = { menuOpen = true }) {
                                    Icon(Icons.Outlined.MoreVert, contentDescription = "节点操作")
                                }
                                DropdownMenu(
                                    expanded = menuOpen,
                                    onDismissRequest = { menuOpen = false },
                                ) {
                                    if (node.editable) {
                                        DropdownMenuItem(
                                            text = { Text("编辑节点") },
                                            leadingIcon = { Icon(Icons.Outlined.Edit, null) },
                                            onClick = {
                                                menuOpen = false
                                                onEditNode(node.name)
                                            },
                                        )
                                    }
                                    DropdownMenuItem(
                                        text = { Text("立即测速") },
                                        leadingIcon = { Icon(Icons.Outlined.Speed, null) },
                                        onClick = {
                                            menuOpen = false
                                            onTestSingleProxy(node.name)
                                        },
                                    )
                                    DropdownMenuItem(
                                        text = { Text("复制分享链接") },
                                        leadingIcon = { Icon(Icons.Outlined.Link, null) },
                                        onClick = {
                                            menuOpen = false
                                            onCopyLink(node.name)
                                        },
                                    )
                                    if (node.editable) {
                                        DropdownMenuItem(
                                            text = { Text("复制节点") },
                                            leadingIcon = { Icon(Icons.Outlined.ContentCopy, null) },
                                            onClick = {
                                                menuOpen = false
                                                onDuplicateNode(node.name)
                                            },
                                        )
                                        DropdownMenuItem(
                                            text = { Text("删除节点", color = LatencyRed) },
                                            leadingIcon = { Icon(Icons.Outlined.Delete, null, tint = LatencyRed) },
                                            onClick = {
                                                menuOpen = false
                                                onRequestDelete(node.name)
                                            },
                                        )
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

@Composable
private fun LatencyBadge(delayMs: Int?, testing: Boolean) {
    if (testing) {
        CircularProgressIndicator(
            modifier = Modifier.size(14.dp),
            strokeWidth = 2.dp,
            color = MaterialTheme.colorScheme.primary,
        )
        return
    }
    val (label, color) = when {
        delayMs == null -> "—" to MaterialTheme.colorScheme.onSurfaceVariant
        delayMs == -1 -> "超时" to LatencyRed
        delayMs <= 0 -> "失败" to LatencyRed
        delayMs < 150 -> "${delayMs}ms" to LatencyGreen
        delayMs <= 400 -> "${delayMs}ms" to LatencyAmber
        else -> "${delayMs}ms" to LatencyOrange
    }
    Text(
        text = label,
        style = MaterialTheme.typography.labelSmall,
        fontFamily = FontFamily.Monospace,
        fontWeight = FontWeight.SemiBold,
        color = color,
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

    AlertDialog(
        onDismissRequest = onDismiss,
        title = { Text("导入分享链接") },
        text = {
            Column(verticalArrangement = Arrangement.spacedBy(10.dp)) {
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
                        LazyColumn(
                            modifier = Modifier
                                .fillMaxWidth()
                                .height(150.dp),
                            verticalArrangement = Arrangement.spacedBy(4.dp),
                        ) {
                            items(result.proxies.indices.toList()) { idx ->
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
                                verticalArrangement = Arrangement.spacedBy(4.dp),
                            ) {
                                availableGroups.forEach { g ->
                                    FilterChip(
                                        selected = selectedGroups[g] == true,
                                        onClick = { selectedGroups[g] = !(selectedGroups[g] == true) },
                                        label = { Text(g) },
                                    )
                                }
                            }
                        }
                    }
                }
            }
        },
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
    )
}

private fun inferBuiltinBadge(name: String): String =
    when (name.uppercase()) {
        "DIRECT" -> "DIRECT"
        "REJECT", "REJECT-DROP" -> "REJECT"
        "PASS" -> "PASS"
        else -> "GROUP"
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
