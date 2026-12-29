package io.concordsurge.ui.proxies

import android.content.ClipData
import android.content.ClipboardManager
import android.content.Context
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.ExperimentalFoundationApi
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.combinedClickable
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.interaction.MutableInteractionSource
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
import androidx.compose.foundation.lazy.grid.GridCells
import androidx.compose.foundation.lazy.grid.LazyVerticalGrid
import androidx.compose.foundation.lazy.grid.items
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.selection.selectable
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.outlined.Sort
import androidx.compose.material.icons.automirrored.rounded.Send
import androidx.compose.material.icons.outlined.Add
import androidx.compose.material.icons.outlined.CloudSync
import androidx.compose.material.icons.outlined.Code
import androidx.compose.material.icons.outlined.ContentCopy
import androidx.compose.material.icons.outlined.ContentPaste
import androidx.compose.material.icons.outlined.Delete
import androidx.compose.material.icons.outlined.Edit
import androidx.compose.material.icons.outlined.Hub
import androidx.compose.material.icons.outlined.Link
import androidx.compose.material.icons.outlined.MoreVert
import androidx.compose.material.icons.outlined.SearchOff
import androidx.compose.material.icons.outlined.Speed
import androidx.compose.material.icons.outlined.Stop
import androidx.compose.material.icons.outlined.Tune
import androidx.compose.material.icons.rounded.AccountTree
import androidx.compose.material.icons.rounded.AutoAwesome
import androidx.compose.material.icons.rounded.Balance
import androidx.compose.material.icons.rounded.Block
import androidx.compose.material.icons.rounded.Check
import androidx.compose.material.icons.rounded.Link
import androidx.compose.material.icons.rounded.MoreHoriz
import androidx.compose.material.icons.rounded.MusicNote
import androidx.compose.material.icons.rounded.NearMe
import androidx.compose.material.icons.rounded.PlayCircle
import androidx.compose.material.icons.rounded.Public
import androidx.compose.material.icons.rounded.Speed
import androidx.compose.material.icons.rounded.SportsEsports
import androidx.compose.material.icons.rounded.SwapHoriz
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.Checkbox
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.MaterialTheme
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
import androidx.compose.ui.draw.drawBehind
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.hapticfeedback.HapticFeedbackType
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalHapticFeedback
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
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
import io.concordsurge.ui.SheetRow
import io.concordsurge.ui.SurgeCircleButton
import io.concordsurge.ui.SurgeFilterPill
import io.concordsurge.ui.SurgeIndentedDivider
import io.concordsurge.ui.SurgeLargeHeader
import io.concordsurge.ui.SurgePillButton
import io.concordsurge.ui.SurgePillSegments
import io.concordsurge.ui.SurgeSearchBar
import io.concordsurge.ui.SurgeTextField
import io.concordsurge.ui.YamlErrorBanner
import io.concordsurge.ui.pressScale
import io.concordsurge.ui.surgeGroupedRow
import io.concordsurge.ui.theme.ConcordShapes
import io.concordsurge.ui.theme.SurgePalette
import io.concordsurge.ui.theme.extraColors

private enum class ProxyPage(val label: String) { GROUPS("策略组"), NODES("全部节点") }

@Composable
fun ProxiesScreen(
    state: MainUiState,
    addSheetOpen: Boolean,
    onAddSheetChange: (Boolean) -> Unit,
    onOpenProviders: () -> Unit,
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
    var openGroupName by rememberSaveable { mutableStateOf<String?>(null) }
    // Groups that share their members would all show the spinner, so the one that was tapped is kept.
    var testedGroup by remember { mutableStateOf<String?>(null) }

    val context = LocalContext.current
    val overview = state.proxyOverview

    Column(modifier = Modifier.fillMaxSize()) {
        SurgeLargeHeader("策略组") {
            SurgeCircleButton(Icons.Outlined.CloudSync, "Providers 订阅集", onOpenProviders)
            ProxiesMenu(
                state = state,
                onAddNode = { onAddSheetChange(true) },
                onImportLinks = onOpenLinkImport,
                onTestAll = {
                    testedGroup = null
                    onRunBatchDelayTest(overview.nodes.map { it.name }, "")
                },
                onCancelDelayTest = onCancelDelayTest,
                onToggleSortByDelay = onToggleSortByDelay,
                onOpenProviders = onOpenProviders,
            )
        }
        SurgePillSegments(
            options = ProxyPage.entries,
            selected = page,
            label = ProxyPage::label,
            modifier = Modifier.padding(start = 16.dp, end = 16.dp, bottom = 10.dp),
            onSelect = { page = it },
        )

        overview.yamlParseError?.let { error ->
            YamlErrorBanner(error, onOpenEditor, Modifier.padding(start = 16.dp, end = 16.dp, top = 8.dp))
        }

        when {
            !state.proxiesLoaded -> EmptyState("正在读取策略组", loading = true)

            page == ProxyPage.GROUPS -> PolicyGroupGrid(
                state = state,
                testedGroup = testedGroup,
                onOpenGroup = { openGroupName = it },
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

    overview.groups.firstOrNull { it.name == openGroupName }?.let { group ->
        PolicyGroupSheet(
            group = group,
            state = state,
            testing = testedGroup == group.name && state.activeDelayRunId != null,
            onDismiss = { openGroupName = null },
            onSelect = { onSelectProxy(group.name, it) },
            onTestSingle = { onTestSingleProxy(it, group.testUrl) },
            onTestAll = {
                testedGroup = group.name
                onRunBatchDelayTest(group.all, group.testUrl)
            },
            onCancelTest = onCancelDelayTest,
            onToggleSortByDelay = onToggleSortByDelay,
        )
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
                iconColor = SurgePalette.blue,
            ) { choose { onOpenNodeEditor(null, false) } }
            SheetRow(
                icon = Icons.Outlined.Link,
                title = "导入分享链接",
                summary = "一次可以粘贴多条，解析后再勾选",
                iconColor = SurgePalette.purple,
            ) { choose(onOpenLinkImport) }
            SheetRow(
                icon = Icons.Outlined.Code,
                title = "粘贴节点 YAML",
                summary = "可以使用表单里没有的字段，保存前先校验",
                iconColor = SurgePalette.indigo,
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

@Composable
private fun ProxiesMenu(
    state: MainUiState,
    onAddNode: () -> Unit,
    onImportLinks: () -> Unit,
    onTestAll: () -> Unit,
    onCancelDelayTest: () -> Unit,
    onToggleSortByDelay: () -> Unit,
    onOpenProviders: () -> Unit,
) {
    var open by remember { mutableStateOf(false) }
    val editable = state.proxyOverview.yamlParseError == null
    val testing = state.activeDelayRunId != null
    Box {
        SurgeCircleButton(Icons.Rounded.MoreHoriz, contentDescription = "策略组操作", onClick = { open = true })
        ConcordMenu(expanded = open, onDismissRequest = { open = false }) {
            @Composable
            fun entry(text: String, icon: ImageVector, enabled: Boolean = true, checked: Boolean = false, action: () -> Unit) =
                DropdownMenuItem(
                    text = { Text(text) },
                    leadingIcon = { Icon(icon, contentDescription = null) },
                    trailingIcon = if (checked) {
                        { Icon(Icons.Rounded.Check, contentDescription = "已开启", tint = MaterialTheme.colorScheme.primary) }
                    } else {
                        null
                    },
                    enabled = enabled,
                    onClick = {
                        open = false
                        action()
                    },
                )
            entry("添加节点", Icons.Outlined.Add, editable, action = onAddNode)
            entry("导入分享链接", Icons.Outlined.Link, editable, action = onImportLinks)
            if (testing) {
                entry("停止测速", Icons.Outlined.Stop, action = onCancelDelayTest)
            } else {
                entry("全部测速", Icons.Outlined.Speed, state.proxyOverview.nodes.isNotEmpty(), action = onTestAll)
            }
            entry("按延迟排序", Icons.AutoMirrored.Outlined.Sort, checked = state.sortByDelay, action = onToggleSortByDelay)
            entry("Providers 订阅集", Icons.Outlined.CloudSync, action = onOpenProviders)
        }
    }
}

@Composable
private fun PolicyGroupGrid(state: MainUiState, testedGroup: String?, onOpenGroup: (String) -> Unit) {
    val overview = state.proxyOverview
    val groups = remember(overview.groups) {
        overview.groups.filterNot { it.hidden }.sortedBy { it.name.equals("GLOBAL", ignoreCase = true) }
    }
    val byName = remember(overview.groups) { overview.groups.associateBy { it.name } }
    if (groups.isEmpty()) {
        EmptyState(
            title = "暂无策略组",
            summary = "点右上角「…」添加节点，或在「工具 → 配置与订阅」中导入订阅",
            icon = Icons.Outlined.Hub,
        )
        return
    }
    LazyVerticalGrid(
        columns = GridCells.Fixed(2),
        modifier = Modifier.fillMaxSize(),
        contentPadding = PaddingValues(start = 16.dp, end = 16.dp, top = 6.dp, bottom = ListBottomPadding),
        horizontalArrangement = Arrangement.spacedBy(14.dp),
        verticalArrangement = Arrangement.spacedBy(14.dp),
    ) {
        items(groups, key = { it.name }) { group ->
            val target = finalTarget(group, byName)
            PolicyGroupCard(
                group = group,
                proxied = leadsThroughProxy(group, byName),
                delayMs = state.liveDelays[group.now] ?: state.liveDelays[target],
                testing = testedGroup == group.name && state.activeDelayRunId != null,
                onClick = { onOpenGroup(group.name) },
            )
        }
    }
}

@Composable
private fun PolicyGroupCard(group: ProxyGroupItem, proxied: Boolean, delayMs: Int?, testing: Boolean, onClick: () -> Unit) {
    val titleColor = if (proxied) Color.White else MaterialTheme.colorScheme.onSurface
    val subColor = if (proxied) Color.White.copy(alpha = 0.82f) else MaterialTheme.colorScheme.onSurfaceVariant
    val (emoji, title) = remember(group.name) { splitLeadingEmoji(group.name) }
    val interaction = remember { MutableInteractionSource() }
    val borderBrush = if (proxied) {
        Brush.verticalGradient(listOf(Color.White.copy(alpha = 0.24f), Color.White.copy(alpha = 0.04f)))
    } else {
        Brush.verticalGradient(listOf(MaterialTheme.extraColors.cardBorder, MaterialTheme.extraColors.cardBorder))
    }
    Box(
        modifier = Modifier
            .fillMaxWidth()
            .pressScale(interaction, pressedScale = 0.965f)
            .clip(ConcordShapes.card)
            .then(if (proxied) Modifier.proxiedGroupBackground() else Modifier.background(MaterialTheme.colorScheme.surfaceContainer))
            .border(BorderStroke(0.65.dp, borderBrush), ConcordShapes.card)
            .clickable(
                interactionSource = interaction,
                indication = null,
                onClickLabel = "选择节点",
                onClick = onClick,
            ),
    ) {
        Column(
            modifier = Modifier.fillMaxWidth().heightIn(min = 104.dp).padding(horizontal = 14.dp, vertical = 12.dp),
            verticalArrangement = Arrangement.SpaceBetween,
        ) {
            Row(modifier = Modifier.fillMaxWidth().height(32.dp), verticalAlignment = Alignment.CenterVertically) {
                if (emoji != null) {
                    Text(emoji, fontSize = 25.sp)
                } else {
                    Icon(
                        groupIcon(group),
                        contentDescription = null,
                        tint = if (proxied) Color.White else MaterialTheme.colorScheme.primary,
                        modifier = Modifier.size(28.dp),
                    )
                }
                Spacer(Modifier.weight(1f))
                if (testing) {
                    CircularProgressIndicator(Modifier.size(14.dp), color = subColor, strokeWidth = 2.dp)
                } else if (delayMs != null) {
                    val (label, color) = latency(delayMs)
                    // On the purple cards only the dot carries the colour.
                    Box(Modifier.size(7.dp).background(if (proxied) latencyDotOnPurple(delayMs) else color, CircleShape))
                    Spacer(Modifier.width(5.dp))
                    Text(label, style = MaterialTheme.typography.labelMedium, color = subColor, maxLines = 1)
                }
            }
            Column(Modifier.padding(top = 8.dp)) {
                Text(
                    text = title,
                    style = MaterialTheme.typography.titleMedium,
                    fontWeight = FontWeight.Bold,
                    color = titleColor,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                )
                Text(
                    text = group.now.ifBlank { groupTypeLabel(group.type) },
                    style = MaterialTheme.typography.bodySmall,
                    color = subColor,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                )
            }
        }
    }
}

/** Indigo, with wide arcs of light that spread from the upper left and end one after another on the right. */
private fun Modifier.proxiedGroupBackground(): Modifier = drawBehind {
    drawRect(Brush.linearGradient(listOf(SurgePalette.groupStart, SurgePalette.groupEnd)))
    val center = Offset(size.width * 0.04f, -size.height * 0.08f)
    drawCircle(Color.White.copy(alpha = 0.05f), radius = size.width * 0.90f, center = center)
    drawCircle(Color.White.copy(alpha = 0.06f), radius = size.width * 0.62f, center = center)
    drawCircle(Color.White.copy(alpha = 0.11f), radius = size.width * 0.33f, center = center)
}

/** Surge iOS style inset-grouped node list inside a policy group sheet. */
@OptIn(ExperimentalFoundationApi::class)
@Composable
private fun PolicyGroupSheet(
    group: ProxyGroupItem,
    state: MainUiState,
    testing: Boolean,
    onDismiss: () -> Unit,
    onSelect: (String) -> Unit,
    onTestSingle: (String) -> Unit,
    onTestAll: () -> Unit,
    onCancelTest: () -> Unit,
    onToggleSortByDelay: () -> Unit,
) {
    val overview = state.proxyOverview
    val nodesByName = remember(overview.nodes) { overview.nodes.associateBy { it.name } }
    val groupNames = remember(overview.groups) { overview.groups.map { it.name }.toSet() }
    val members = remember(group.all, state.sortByDelay, state.liveDelays) {
        if (state.sortByDelay) sortByDelay(group.all, state.liveDelays) else group.all
    }
    val haptics = LocalHapticFeedback.current

    ConcordSheet(title = group.name, onDismiss = onDismiss) {
        Row(
            modifier = Modifier.fillMaxWidth().padding(start = 20.dp, end = 16.dp, bottom = 10.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            Column(Modifier.weight(1f)) {
                Text(
                    text = "${groupTypeLabel(group.type)} · ${group.all.size} 个节点",
                    style = MaterialTheme.typography.bodyMedium,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
                Text(
                    text = "点按切换，长按单独测速",
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
            }
            SurgeFilterPill("按延迟排序", selected = state.sortByDelay, onClick = onToggleSortByDelay)
            Spacer(Modifier.width(6.dp))
            SurgeCircleButton(
                icon = if (testing) Icons.Outlined.Stop else Icons.Outlined.Speed,
                contentDescription = if (testing) "停止测速" else "测速整组",
                isPrimary = !testing,
                onClick = if (testing) onCancelTest else onTestAll,
            )
        }
        if (testing) {
            LinearProgressIndicator(
                modifier = Modifier.fillMaxWidth().padding(horizontal = 20.dp, vertical = 2.dp),
            )
        }
        LazyColumn(
            modifier = Modifier.fillMaxWidth().weight(1f, fill = false),
            contentPadding = PaddingValues(start = 16.dp, end = 16.dp, top = 4.dp, bottom = 12.dp),
        ) {
            items(members.size, key = { members[it] }) { index ->
                val name = members[index]
                val node = nodesByName[name]
                val badge = node?.protocolBadge ?: builtinBadge(name, name in groupNames)
                val selected = name == group.now
                val delayMs = state.liveDelays[name] ?: node?.delayMs
                val nodeTesting = name in state.testingProxies

                Column(
                    modifier = Modifier
                        .surgeGroupedRow(index, members.size)
                        .background(
                            if (selected) {
                                MaterialTheme.colorScheme.primary.copy(alpha = 0.12f)
                            } else {
                                MaterialTheme.colorScheme.surfaceContainerHigh
                            },
                        ),
                ) {
                    Row(
                        modifier = Modifier
                            .fillMaxWidth()
                            .combinedClickable(
                                onLongClickLabel = "单独测速",
                                onLongClick = {
                                    haptics.performHapticFeedback(HapticFeedbackType.LongPress)
                                    onTestSingle(name)
                                },
                                onClick = {
                                    haptics.performHapticFeedback(HapticFeedbackType.TextHandleMove)
                                    onSelect(name)
                                },
                            )
                            .padding(horizontal = 16.dp, vertical = 12.dp),
                        verticalAlignment = Alignment.CenterVertically,
                    ) {
                        Column(Modifier.weight(1f)) {
                            Text(
                                text = name,
                                style = MaterialTheme.typography.bodyLarge,
                                fontWeight = if (selected) FontWeight.SemiBold else FontWeight.Normal,
                                color = if (selected) MaterialTheme.colorScheme.primary else MaterialTheme.colorScheme.onSurface,
                                maxLines = 1,
                                overflow = TextOverflow.Ellipsis,
                            )
                            Text(
                                text = badge,
                                style = MaterialTheme.typography.labelSmall,
                                color = MaterialTheme.colorScheme.onSurfaceVariant,
                                maxLines = 1,
                                overflow = TextOverflow.Ellipsis,
                            )
                        }
                        Spacer(Modifier.width(10.dp))
                        LatencyBadge(delayMs = delayMs, testing = nodeTesting)
                        Spacer(Modifier.width(8.dp))
                        Box(Modifier.size(20.dp), contentAlignment = Alignment.Center) {
                            if (selected) {
                                Icon(
                                    Icons.Rounded.Check,
                                    contentDescription = "已选中",
                                    tint = MaterialTheme.colorScheme.primary,
                                    modifier = Modifier.size(19.dp),
                                )
                            }
                        }
                    }
                    if (index < members.lastIndex) SurgeIndentedDivider(start = 14.dp, end = 14.dp)
                }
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
            modifier = Modifier.fillMaxWidth().padding(start = 16.dp, end = 16.dp, top = 6.dp),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(8.dp),
        ) {
            SurgeSearchBar(
                query = search,
                placeholder = "搜索节点、地址或策略组",
                modifier = Modifier.weight(1f),
                onChange = { search = it },
            )
            SurgePillButton(
                text = if (testing) "停止" else "测速",
                icon = if (testing) Icons.Outlined.Stop else Icons.Outlined.Speed,
                tint = if (testing) MaterialTheme.colorScheme.error else MaterialTheme.colorScheme.primary,
                filled = !testing,
                enabled = testing || filtered.isNotEmpty(),
                onClick = { if (testing) onCancelDelayTest() else onRunBatchDelayTest(filtered.map { it.name }) },
            )
        }

        if (protocols.size > 1) {
            ChipRow {
                SurgeFilterPill("全部", protocol == null) { protocol = null }
                protocols.forEach { type ->
                    SurgeFilterPill(type.uppercase(), protocol == type) { protocol = if (protocol == type) null else type }
                }
            }
        } else {
            Spacer(Modifier.height(8.dp))
        }

        if (nodes.isEmpty()) {
            EmptyState("暂无节点", "点右上角「…」添加，或导入分享链接", icon = Icons.Outlined.Hub)
        } else if (filtered.isEmpty()) {
            EmptyState(
                title = "无匹配节点",
                icon = Icons.Outlined.SearchOff,
                action = {
                    SurgePillButton("清除筛选", onClick = {
                        search = ""
                        protocol = null
                    })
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
private fun latency(delayMs: Int?): Pair<String, Color> = when {
    delayMs == null -> "—" to MaterialTheme.colorScheme.onSurfaceVariant
    delayMs == -1 -> "超时" to MaterialTheme.colorScheme.error
    delayMs <= 0 -> "失败" to MaterialTheme.colorScheme.error
    delayMs < 150 -> "$delayMs ms" to MaterialTheme.colorScheme.secondary
    delayMs <= 400 -> "$delayMs ms" to MaterialTheme.colorScheme.tertiary
    else -> "$delayMs ms" to MaterialTheme.extraColors.slow
}

/** The same steps as [latency] in colours that show on purple in both themes. */
private fun latencyDotOnPurple(delayMs: Int): Color = when {
    delayMs <= 0 -> Color(0xFFFF6961)
    delayMs < 150 -> SurgePalette.green
    delayMs <= 400 -> SurgePalette.amber
    else -> SurgePalette.coral
}

@Composable
private fun LatencyBadge(delayMs: Int?, testing: Boolean) {
    if (testing) {
        CircularProgressIndicator(modifier = Modifier.size(14.dp), strokeWidth = 2.dp)
        return
    }
    val (label, color) = latency(delayMs)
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
            SurgePillButton(
                text = "导入 (${chosen.size})",
                filled = true,
                enabled = chosen.isNotEmpty(),
                onClick = {
                    val groups = selectedGroups.filterValues { it }.keys.toList()
                    onImport(chosen, groups)
                },
            )
        },
        dismissButton = {
            TextButton(onClick = onDismiss) { Text("取消") }
        },
    ) {
        SurgeTextField(
            value = rawText,
            onValueChange = { rawText = it },
            label = "分享链接（每行一条）",
            placeholder = "vless://, ss://, trojan://, hy2://...",
            singleLine = false,
            minLines = 4,
            maxLines = 8,
            monospace = true,
        )
        Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            SurgePillButton(
                text = "粘贴剪贴板",
                icon = Icons.Outlined.ContentPaste,
                tint = MaterialTheme.colorScheme.onSurfaceVariant,
                onClick = {
                    val cm = context.getSystemService(Context.CLIPBOARD_SERVICE) as? ClipboardManager
                    val text = cm?.primaryClip?.getItemAt(0)?.coerceToText(context)?.toString().orEmpty()
                    if (text.isNotBlank()) rawText = text
                },
            )
            SurgePillButton(
                text = if (loading) "解析中…" else "解析链接",
                filled = true,
                enabled = !loading && rawText.isNotBlank(),
                onClick = { onDecode(rawText) },
            )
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
internal fun groupTypeLabel(type: String): String = when (type.lowercase().replace("-", "")) {
    "select", "selector" -> "手动"
    "urltest" -> "自动测速"
    "fallback" -> "故障转移"
    "loadbalance" -> "负载均衡"
    "relay" -> "链式"
    else -> type.uppercase()
}

/** Where the traffic of [group] ends up after following groups inside groups; blank when that is unknown. */
internal fun finalTarget(group: ProxyGroupItem, groups: Map<String, ProxyGroupItem>): String {
    val seen = mutableSetOf(group.name)
    var target = group.now
    while (seen.add(target)) target = groups[target]?.now ?: return target
    // Groups that name each other in a circle.
    return ""
}

/** False for a group that connects directly or has nothing selected. */
internal fun leadsThroughProxy(group: ProxyGroupItem, groups: Map<String, ProxyGroupItem>): Boolean {
    // These use several members at once and so report no selection.
    if (group.now.isBlank()) return group.type.lowercase().replace("-", "") in setOf("loadbalance", "relay")
    return finalTarget(group, groups).uppercase() !in setOf("", "DIRECT", "PASS", "COMPATIBLE")
}

/** Splits "🇭🇰 香港" into the flag and the rest. A name that is nothing but an emoji stays whole. */
internal fun splitLeadingEmoji(name: String): Pair<String?, String> {
    val text = name.trim()
    if (text.isEmpty()) return null to name
    fun isRegional(cp: Int) = cp in 0x1F1E6..0x1F1FF
    fun isPictograph(cp: Int) = cp in 0x1F300..0x1FAFF || cp in 0x2600..0x27BF || cp in 0x2B00..0x2BFF || cp in 0x2300..0x23FF
    val first = text.codePointAt(0)
    var end = Character.charCount(first)
    if (isRegional(first)) {
        if (end >= text.length || !isRegional(text.codePointAt(end))) return null to text
        end += 2
    } else if (isPictograph(first)) {
        while (end < text.length) {
            val cp = text.codePointAt(end)
            end += when {
                // Variation selector, skin tones, the parts of a flag of a region.
                cp == 0xFE0F || cp in 0x1F3FB..0x1F3FF || cp in 0xE0020..0xE007F -> Character.charCount(cp)
                // A joiner always takes the next symbol along.
                cp == 0x200D && end + 1 < text.length -> 1 + Character.charCount(text.codePointAt(end + 1))
                else -> break
            }
        }
    } else {
        return null to text
    }
    val rest = text.substring(end).trim()
    return text.substring(0, end) to rest.ifEmpty { text }
}

private val AiName = Regex("""\bai\b|openai|gpt|claude|gemini|人工智能""")
private val AdName = Regex("""\bads?\b|adblock|reject|广告|拦截|净化""")

private fun groupIcon(group: ProxyGroupItem): ImageVector {
    val name = group.name.lowercase()
    fun has(vararg words: String) = words.any { it in name }
    return when {
        has("telegram", "电报") -> Icons.AutoMirrored.Rounded.Send
        AiName.containsMatchIn(name) -> Icons.Rounded.AutoAwesome
        AdName.containsMatchIn(name) -> Icons.Rounded.Block
        has("youtube", "netflix", "disney", "媒体", "视频", "tiktok", "bilibili", "stream") -> Icons.Rounded.PlayCircle
        has("spotify", "音乐", "music") -> Icons.Rounded.MusicNote
        has("steam", "game", "游戏") -> Icons.Rounded.SportsEsports
        has("direct", "直连", "国内") -> Icons.Rounded.NearMe
        has("global", "全球", "国外", "漏网", "final") -> Icons.Rounded.Public
        else -> when (group.type.lowercase().replace("-", "")) {
            "urltest" -> Icons.Rounded.Speed
            "fallback" -> Icons.Rounded.SwapHoriz
            "loadbalance" -> Icons.Rounded.Balance
            "relay" -> Icons.Rounded.Link
            else -> Icons.Rounded.AccountTree
        }
    }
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
