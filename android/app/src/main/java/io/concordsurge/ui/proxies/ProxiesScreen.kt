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
import androidx.compose.foundation.interaction.MutableInteractionSource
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
import androidx.compose.foundation.layout.sizeIn
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.grid.GridCells
import androidx.compose.foundation.lazy.grid.LazyVerticalGrid
import androidx.compose.foundation.lazy.grid.items
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.outlined.Sort
import androidx.compose.material.icons.automirrored.rounded.Send
import androidx.compose.material.icons.outlined.AccountTree
import androidx.compose.material.icons.outlined.Add
import androidx.compose.material.icons.outlined.CloudSync
import androidx.compose.material.icons.outlined.Code
import androidx.compose.material.icons.outlined.ContentPaste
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
import androidx.compose.material.icons.rounded.QueryStats
import androidx.compose.material.icons.rounded.Speed
import androidx.compose.material.icons.rounded.SportsEsports
import androidx.compose.material.icons.rounded.SwapHoriz
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.Checkbox
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.key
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
import androidx.compose.ui.geometry.Rect
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.graphics.luminance
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.layout.onGloballyPositioned
import androidx.compose.ui.layout.positionInRoot
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.LocalHapticFeedback
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.compose.ui.unit.toSize
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import io.concordsurge.data.ProxyDnsLookupResult
import io.concordsurge.data.ProxyHttpProbeResult
import io.concordsurge.data.ProxyOutboundIpResult
import io.concordsurge.shared.model.DecodeLinksResult
import io.concordsurge.shared.model.NodeReferences
import io.concordsurge.shared.model.PolicyStatsSnapshot
import io.concordsurge.shared.model.ProxyGroupItem
import io.concordsurge.shared.model.ProxyNodeItem
import io.concordsurge.ui.stats.formatCompactCount
import kotlinx.coroutines.flow.StateFlow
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
import io.concordsurge.ui.SheetRow
import io.concordsurge.ui.SurgeCircleButton
import io.concordsurge.ui.SurgeExpandableCardOverlay
import io.concordsurge.ui.SurgeFilterPill
import io.concordsurge.ui.SurgeLargeHeader
import io.concordsurge.ui.SurgePillButton
import io.concordsurge.ui.SurgePillSegments
import io.concordsurge.ui.SurgeSearchBar
import io.concordsurge.ui.SurgeTextField
import io.concordsurge.ui.YamlErrorBanner
import io.concordsurge.ui.pressScale
import io.concordsurge.ui.theme.ConcordShapes
import io.concordsurge.ui.theme.SurgeCardBounds
import io.concordsurge.ui.theme.SurgeHaptics.longPress
import io.concordsurge.ui.theme.SurgeHaptics.tick
import io.concordsurge.ui.theme.SurgeInteraction
import io.concordsurge.ui.theme.SurgePalette
import io.concordsurge.ui.theme.SurgeRadius
import io.concordsurge.ui.theme.extraColors

private enum class ProxyPage(val label: String) { GROUPS("策略组"), NODES("全部节点") }

@Composable
fun ProxiesScreen(
    state: MainUiState,
    policyStats: StateFlow<PolicyStatsSnapshot>,
    addSheetOpen: Boolean,
    onAddSheetChange: (Boolean) -> Unit,
    onOpenPolicyStats: () -> Unit,
    onOpenProviders: () -> Unit,
    onSelectProxy: (groupName: String, proxyName: String) -> Unit,
    onTestSingleProxy: (proxyName: String, testUrl: String) -> Unit,
    onRunBatchDelayTest: (proxies: List<String>, testUrl: String) -> Unit,
    onCancelDelayTest: () -> Unit,
    onToggleSortByDelay: () -> Unit,
    onOpenNodeEditor: (originalName: String?, initialYamlMode: Boolean) -> Unit,
    onOpenGroupEditor: (originalName: String?) -> Unit,
    onDuplicateNode: (nodeName: String) -> Unit,
    onDeleteNode: (nodeName: String) -> Unit,
    onLoadNodeReferences: (nodeName: String, onLoaded: (NodeReferences?) -> Unit) -> Unit,
    onOpenEditor: () -> Unit,
    onCopyNodeConfigLine: (nodeName: String, onLoaded: (String) -> Unit) -> Unit,
    onEncodeNodeLink: (nodeName: String, onEncoded: (String) -> Unit) -> Unit,
    onRefreshPolicyStats: () -> Unit,
    onLookupDns: suspend (host: String) -> Result<ProxyDnsLookupResult>,
    onProbeOutboundIp: suspend (proxyName: String) -> Result<ProxyOutboundIpResult>,
    onProbeHttp: suspend (proxyName: String, url: String) -> Result<ProxyHttpProbeResult>,
    onOpenLinkImport: () -> Unit,
    onToast: (String) -> Unit,
) {
    var page by rememberSaveable { mutableStateOf(ProxyPage.GROUPS) }
    var deleteConfirmNode by remember { mutableStateOf<String?>(null) }
    var inspectTarget by remember { mutableStateOf<ProxyInspectTarget?>(null) }
    var diagnosticsTarget by remember { mutableStateOf<ProxyInspectTarget?>(null) }
    var openGroupName by rememberSaveable { mutableStateOf<String?>(null) }
    var cardExpanded by remember { mutableStateOf(openGroupName != null) }
    var containerPosInRoot by remember { mutableStateOf(Offset.Zero) }
    val cardRootBounds = remember { mutableStateMapOf<String, Rect>() }
    // Groups that share their members would all show the spinner, so the one that was tapped is kept.
    var testedGroup by remember { mutableStateOf<String?>(null) }

    val context = LocalContext.current
    val overview = state.proxyOverview
    val groupsByName = remember(overview.groups) { overview.groups.associateBy { it.name } }
    val nodesByName = remember(overview.nodes) { overview.nodes.associateBy { it.name } }

    Box(
        modifier = Modifier
            .fillMaxSize()
            .onGloballyPositioned { containerPosInRoot = it.positionInRoot() },
    ) {
        Column(modifier = Modifier.fillMaxSize()) {
            SurgeLargeHeader("策略组") {
                SurgeCircleButton(Icons.Rounded.QueryStats, "策略使用统计", onOpenPolicyStats)
                SurgeCircleButton(Icons.Outlined.CloudSync, "Providers 订阅集", onOpenProviders)
                ProxiesMenu(
                    state = state,
                    onAddNode = { onAddSheetChange(true) },
                    onAddGroup = { onOpenGroupEditor(null) },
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
                    policyStats = policyStats,
                    testedGroup = testedGroup,
                    openGroupName = openGroupName,
                    onReportBounds = { name, rect -> cardRootBounds[name] = rect },
                    onOpenGroup = { name ->
                        openGroupName = name
                        cardExpanded = true
                    },
                )

                else -> AllNodesView(
                    state = state,
                    onInspectNode = { inspectTarget = ProxyInspectTarget(name = it) },
                    onTestSingleProxy = { onTestSingleProxy(it, "") },
                    onRunBatchDelayTest = { names -> onRunBatchDelayTest(names, "") },
                    onCancelDelayTest = onCancelDelayTest,
                )
            }
        }

        // In-place Surge iOS expanding card overlay (unified gradient, 2-column member grid, flicker-free handoff)
        overview.groups.firstOrNull { it.name == openGroupName }?.let { group ->
            key(group.name) {
                val statsSnap by policyStats.collectAsStateWithLifecycle()
                val groupHitCount = remember(statsSnap, group.name) {
                    statsSnap.groupPolicies.firstOrNull { it.name == group.name }?.hits ?: 0L
                }
                val target = finalTarget(group, groupsByName)
                val originBounds = cardRootBounds[group.name]?.let { rect ->
                    SurgeCardBounds.fromRect(rect.translate(-containerPosInRoot.x, -containerPosInRoot.y))
                }
                PolicyGroupExpandedOverlay(
                    group = group,
                    groupsByName = groupsByName,
                    proxied = leadsThroughProxy(group, groupsByName),
                    delayMs = state.liveDelays[group.now] ?: state.liveDelays[target],
                    hitCount = groupHitCount,
                    originBounds = originBounds,
                    expanded = cardExpanded,
                    state = state,
                    testing = testedGroup == group.name && state.activeDelayRunId != null,
                    editable = overview.yamlParseError == null,
                    onDismissRequest = { cardExpanded = false },
                    onCollapsed = { openGroupName = null },
                    onSelect = { onSelectProxy(group.name, it) },
                    onInspectMember = { memberName ->
                        inspectTarget = ProxyInspectTarget(name = memberName, testUrl = group.testUrl)
                    },
                    onTestAll = {
                        testedGroup = group.name
                        onRunBatchDelayTest(group.all, group.testUrl)
                    },
                    onCancelTest = onCancelDelayTest,
                    onToggleSortByDelay = onToggleSortByDelay,
                    onEditGroup = {
                        cardExpanded = false
                        openGroupName = null
                        onOpenGroupEditor(group.name)
                    },
                )
            }
        }
    }

    if (addSheetOpen) {
        fun choose(action: () -> Unit) {
            onAddSheetChange(false)
            action()
        }
        ConcordSheet(title = "添加代理与策略组", onDismiss = { onAddSheetChange(false) }) {
            SheetRow(
                icon = Icons.Outlined.AccountTree,
                title = "添加策略组",
                summary = "创建手动选择、自动测速、故障转移、负载均衡或链式代理组",
                iconColor = SurgePalette.purple,
            ) { choose { onOpenGroupEditor(null) } }
            SheetRow(
                icon = Icons.Outlined.Tune,
                title = "手动填写节点",
                summary = "Snell、VLESS、Hysteria2、Trojan、SS、VMess、TUIC、WireGuard、Naive、HTTP、SOCKS5",
                iconColor = SurgePalette.blue,
            ) { choose { onOpenNodeEditor(null, false) } }
            SheetRow(
                icon = Icons.Outlined.Link,
                title = "导入分享链接",
                summary = "一次可以粘贴多条，解析后再勾选",
                iconColor = SurgePalette.indigo,
            ) { choose(onOpenLinkImport) }
            SheetRow(
                icon = Icons.Outlined.Code,
                title = "粘贴节点 YAML",
                summary = "可以使用表单里没有的字段，保存前先校验",
                iconColor = SurgePalette.sky,
            ) { choose { onOpenNodeEditor(null, true) } }
        }
    }

    inspectTarget?.let { target ->
        val statsSnap by policyStats.collectAsStateWithLifecycle()
        val node = nodesByName[target.name]
        val group = groupsByName[target.name]
        val policyStat = remember(statsSnap, target.name, group) {
            if (group != null && node == null) {
                statsSnap.groupPolicies.firstOrNull { it.name == target.name }
                    ?: statsSnap.exitPolicies.firstOrNull { it.name == target.name }
            } else {
                statsSnap.exitPolicies.firstOrNull { it.name == target.name }
                    ?: statsSnap.groupPolicies.firstOrNull { it.name == target.name }
            }
        }
        val memberDelay = state.liveDelays[target.name]
            ?: group?.let { state.liveDelays[it.now] ?: state.liveDelays[finalTarget(it, groupsByName)] }
            ?: node?.delayMs
        ProxyNodeActionDialog(
            name = target.name,
            node = node,
            group = group,
            stats = policyStat,
            delayMs = memberDelay,
            testing = target.name in state.testingProxies,
            yamlEditable = overview.yamlParseError == null,
            onRefreshStats = onRefreshPolicyStats,
            onDismiss = { inspectTarget = null },
            onEditNode = {
                cardExpanded = false
                openGroupName = null
                onOpenNodeEditor(target.name, false)
            },
            onEditGroup = {
                cardExpanded = false
                openGroupName = null
                onOpenGroupEditor(target.name)
            },
            onDuplicateNode = { onDuplicateNode(target.name) },
            onCopyConfigLine = {
                onCopyNodeConfigLine(target.name) { line ->
                    copyText(context, "Proxy Config", line)
                    onToast("已复制「${target.name}」配置行")
                }
            },
            onCopyShareLink = {
                onEncodeNodeLink(target.name) { link ->
                    copyText(context, "Proxy Link", link)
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
        val policyStat = remember(statsSnap, target.name, group) {
            if (group != null && node == null) {
                statsSnap.groupPolicies.firstOrNull { it.name == target.name }
                    ?: statsSnap.exitPolicies.firstOrNull { it.name == target.name }
            } else {
                statsSnap.exitPolicies.firstOrNull { it.name == target.name }
                    ?: statsSnap.groupPolicies.firstOrNull { it.name == target.name }
            }
        }
        val memberDelay = state.liveDelays[target.name]
            ?: group?.let { state.liveDelays[it.now] ?: state.liveDelays[finalTarget(it, groupsByName)] }
            ?: node?.delayMs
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
            onCopyReport = { report ->
                copyText(context, "Proxy Diagnostics", report)
                onToast("已复制诊断报告")
            },
            onDismiss = { diagnosticsTarget = null },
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
    onAddGroup: () -> Unit,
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
            entry("添加策略组", Icons.Outlined.AccountTree, editable, action = onAddGroup)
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

private val PolicyCardShape = RoundedCornerShape(SurgeRadius.policyCard)
private val PolicyMemberShape = RoundedCornerShape(SurgeRadius.inset)
private val PolicyCardHeight = 104.dp

@Composable
private fun PolicyGroupGrid(
    state: MainUiState,
    policyStats: StateFlow<PolicyStatsSnapshot>,
    testedGroup: String?,
    openGroupName: String?,
    onReportBounds: (String, Rect) -> Unit,
    onOpenGroup: (String) -> Unit,
) {
    val statsSnap by policyStats.collectAsStateWithLifecycle()
    val groupHits = remember(statsSnap.groupPolicies) {
        statsSnap.groupPolicies.associate { it.name to it.hits }
    }
    val overview = state.proxyOverview
    val groups = remember(overview.groups) {
        overview.groups.filterNot { it.hidden }.sortedBy { it.name.equals("GLOBAL", ignoreCase = true) }
    }
    val byName = remember(overview.groups) { overview.groups.associateBy { it.name } }
    if (groups.isEmpty()) {
        EmptyState(
            title = "暂无策略组",
            summary = "点右上角「…」添加节点或策略组，或在「工具 → 配置与订阅」中导入订阅",
            icon = Icons.Outlined.Hub,
        )
        return
    }
    LazyVerticalGrid(
        columns = GridCells.Fixed(2),
        modifier = Modifier.fillMaxSize(),
        contentPadding = PaddingValues(start = 16.dp, end = 16.dp, top = 6.dp, bottom = ListBottomPadding),
        horizontalArrangement = Arrangement.spacedBy(12.dp),
        verticalArrangement = Arrangement.spacedBy(12.dp),
    ) {
        items(groups, key = { it.name }) { group ->
            val target = finalTarget(group, byName)
            val isOrigin = openGroupName == group.name
            PolicyGroupCard(
                group = group,
                proxied = leadsThroughProxy(group, byName),
                delayMs = state.liveDelays[group.now] ?: state.liveDelays[target],
                hitCount = groupHits[group.name] ?: 0L,
                testing = testedGroup == group.name && state.activeDelayRunId != null,
                modifier = Modifier
                    .onGloballyPositioned { coords ->
                        val pos = coords.positionInRoot()
                        onReportBounds(group.name, Rect(pos, coords.size.toSize()))
                    }
                    .graphicsLayer {
                        // Keep slot strictly hidden while the morph overlay owns its exact pixels;
                        // switches atomically back to 1f on the single frame the overlay unmounts.
                        alpha = if (isOrigin) 0f else 1f
                    },
                onClick = { onOpenGroup(group.name) },
            )
        }
    }
}

@Composable
private fun policyCardBackground(proxied: Boolean): Modifier =
    if (proxied) Modifier.proxiedGroupBackground() else Modifier.background(MaterialTheme.colorScheme.surfaceContainer)

@Composable
private fun policyCardBorderBrush(proxied: Boolean): Brush = if (proxied) {
    Brush.verticalGradient(listOf(Color.White.copy(alpha = 0.18f), Color.White.copy(alpha = 0.03f)))
} else {
    Brush.verticalGradient(listOf(MaterialTheme.extraColors.cardBorder, MaterialTheme.extraColors.cardBorder))
}

@Composable
private fun PolicyGroupCard(
    group: ProxyGroupItem,
    proxied: Boolean,
    delayMs: Int?,
    hitCount: Long,
    testing: Boolean,
    modifier: Modifier = Modifier,
    onClick: () -> Unit,
) {
    val interaction = remember { MutableInteractionSource() }
    val borderBrush = policyCardBorderBrush(proxied)
    Box(
        modifier = modifier
            .fillMaxWidth()
            .height(PolicyCardHeight)
            .pressScale(interaction, pressedScale = SurgeInteraction.ScaleCard)
            .clip(PolicyCardShape)
            .then(policyCardBackground(proxied))
            .border(BorderStroke(0.55.dp, borderBrush), PolicyCardShape)
            .clickable(
                interactionSource = interaction,
                indication = null,
                onClickLabel = "展开策略组",
                onClick = onClick,
            ),
    ) {
        PolicyGroupCardCollapsedContent(
            group = group,
            proxied = proxied,
            delayMs = delayMs,
            hitCount = hitCount,
            testing = testing,
        )
    }
}

/** Shared by both [PolicyGroupCard] and the morph overlay's collapsed crossfade layer for pixel-exact handoff. */
@Composable
private fun PolicyGroupCardCollapsedContent(
    group: ProxyGroupItem,
    proxied: Boolean,
    delayMs: Int?,
    hitCount: Long,
    testing: Boolean,
) {
    val titleColor = if (proxied) Color.White else MaterialTheme.colorScheme.onSurface
    val subColor = if (proxied) Color.White.copy(alpha = 0.78f) else MaterialTheme.colorScheme.onSurfaceVariant
    val (emoji, title) = remember(group.name) { splitLeadingEmoji(group.name) }
    Column(
        modifier = Modifier
            .fillMaxSize()
            .padding(horizontal = 14.dp, vertical = 12.dp),
        verticalArrangement = Arrangement.SpaceBetween,
    ) {
        Row(modifier = Modifier.fillMaxWidth().height(30.dp), verticalAlignment = Alignment.CenterVertically) {
            if (emoji != null) {
                Text(emoji, fontSize = 25.sp)
            } else {
                Icon(
                    groupIcon(group),
                    contentDescription = null,
                    tint = if (proxied) Color.White else MaterialTheme.colorScheme.primary,
                    modifier = Modifier.size(26.dp),
                )
            }
            Spacer(Modifier.weight(1f))
            if (testing) {
                CircularProgressIndicator(Modifier.size(13.dp), color = subColor, strokeWidth = 1.8.dp)
            } else if (delayMs != null) {
                val (label, color) = latency(delayMs)
                Box(Modifier.size(6.5.dp).background(if (proxied) latencyDotOnPurple(delayMs) else color, CircleShape))
                Spacer(Modifier.width(5.dp))
                Text(label, style = MaterialTheme.typography.labelMedium, color = subColor, maxLines = 1)
            }
        }
        Column {
            Text(
                text = title,
                style = MaterialTheme.typography.titleMedium,
                fontWeight = FontWeight.Bold,
                color = titleColor,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
            )
            Row(
                modifier = Modifier.fillMaxWidth(),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(6.dp),
            ) {
                Text(
                    text = group.now.ifBlank { groupTypeLabel(group.type) },
                    style = MaterialTheme.typography.bodySmall,
                    color = subColor,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                    modifier = Modifier.weight(1f),
                )
                if (hitCount > 0L) {
                    Text(
                        text = "${formatCompactCount(hitCount)}次",
                        style = MaterialTheme.typography.labelSmall.copy(fontFeatureSettings = "tnum"),
                        color = subColor.copy(alpha = if (proxied) 0.85f else 0.9f),
                        maxLines = 1,
                    )
                }
            }
        }
    }
}

/** Indigo, with wide arcs of light that spread from the upper left and end one after another on the right. */
private fun Modifier.proxiedGroupBackground(): Modifier = drawBehind {
    drawRect(
        Brush.linearGradient(
            colors = listOf(SurgePalette.groupStart, SurgePalette.groupEnd),
            start = Offset.Zero,
            end = Offset(size.width, size.height),
        ),
    )
    val center = Offset(size.width * 0.04f, -size.height * 0.08f)
    drawCircle(Color.White.copy(alpha = 0.055f), radius = size.width * 0.90f, center = center)
    drawCircle(Color.White.copy(alpha = 0.065f), radius = size.width * 0.62f, center = center)
    drawCircle(Color.White.copy(alpha = 0.11f), radius = size.width * 0.33f, center = center)
}

/**
 * Surge iOS faithful in-place expanding Policy Group card:
 * - Expands directly at the card's row and wraps its 2-column member grid height.
 * - Preserves a single unified gradient/dark background across the whole expanded card.
 * - Clean single-row header with circular speedometer action (tap header, tap scrim, drag down, or Back to collapse).
 */
@Composable
private fun PolicyGroupExpandedOverlay(
    group: ProxyGroupItem,
    groupsByName: Map<String, ProxyGroupItem>,
    proxied: Boolean,
    delayMs: Int?,
    hitCount: Long,
    originBounds: SurgeCardBounds?,
    expanded: Boolean,
    state: MainUiState,
    testing: Boolean,
    editable: Boolean,
    onDismissRequest: () -> Unit,
    onCollapsed: () -> Unit,
    onSelect: (String) -> Unit,
    onInspectMember: (String) -> Unit,
    onTestAll: () -> Unit,
    onCancelTest: () -> Unit,
    onToggleSortByDelay: () -> Unit,
    onEditGroup: () -> Unit,
) {
    val overview = state.proxyOverview
    val nodesByName = remember(overview.nodes) { overview.nodes.associateBy { it.name } }
    val members = remember(group.all, state.sortByDelay, state.liveDelays) {
        if (state.sortByDelay) sortByDelay(group.all, state.liveDelays) else group.all
    }
    val (emoji, title) = remember(group.name) { splitLeadingEmoji(group.name) }
    val haptics = LocalHapticFeedback.current
    val dark = MaterialTheme.colorScheme.background.luminance() < 0.5f
    val titleColor = if (proxied) Color.White else MaterialTheme.colorScheme.onSurface
    val subColor = if (proxied) Color.White.copy(alpha = 0.78f) else MaterialTheme.colorScheme.onSurfaceVariant

    val fontScale = LocalDensity.current.fontScale.coerceIn(1f, 1.35f)
    val headerHeight = (64f * fontScale).dp
    val tileHeight = (84f * fontScale).dp
    val rowGap = 10.dp
    val gridTopPadding = 2.dp
    val gridBottomPadding = 14.dp
    val rowCount = ((members.size + 1) / 2).coerceAtLeast(1)
    val desiredExpandedHeight = headerHeight + gridTopPadding + gridBottomPadding +
        tileHeight * rowCount + rowGap * (rowCount - 1).coerceAtLeast(0)

    var moreMenuOpen by remember { mutableStateOf(false) }

    SurgeExpandableCardOverlay(
        originBounds = originBounds,
        expanded = expanded,
        desiredExpandedHeight = desiredExpandedHeight,
        onDismissRequest = onDismissRequest,
        onCollapsed = onCollapsed,
        cardBackground = policyCardBackground(proxied),
        borderBrush = policyCardBorderBrush(proxied),
        collapsedCorner = SurgeRadius.policyCard,
        expandedCorner = SurgeRadius.card,
        horizontalMargin = 16.dp,
        collapsedContent = {
            PolicyGroupCardCollapsedContent(
                group = group,
                proxied = proxied,
                delayMs = delayMs,
                hitCount = hitCount,
                testing = testing,
            )
        },
        expandedContent = { dragModifier, onClose ->
            Column(modifier = Modifier.fillMaxSize()) {
                // Single-row compact Surge header: tap header or swipe down to collapse
                Row(
                    modifier = Modifier
                        .fillMaxWidth()
                        .height(headerHeight)
                        .then(dragModifier)
                        .clickable(
                            interactionSource = remember { MutableInteractionSource() },
                            indication = null,
                            enabled = expanded,
                            onClickLabel = "收起策略组",
                            onClick = onClose,
                        )
                        .padding(start = 14.dp, end = 12.dp),
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    if (emoji != null) {
                        Text(emoji, fontSize = 26.sp)
                    } else {
                        Icon(
                            groupIcon(group),
                            contentDescription = null,
                            tint = if (proxied) Color.White else MaterialTheme.colorScheme.primary,
                            modifier = Modifier.size(26.dp),
                        )
                    }
                    Spacer(Modifier.width(10.dp))
                    Column(Modifier.weight(1f)) {
                        Text(
                            text = title,
                            style = MaterialTheme.typography.titleMedium.copy(fontSize = 17.sp),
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
                    Spacer(Modifier.width(4.dp))
                    Row(
                        horizontalArrangement = Arrangement.spacedBy(2.dp),
                        verticalAlignment = Alignment.CenterVertically,
                    ) {
                        Box {
                            PolicyHeaderCircleButton(
                                proxied = proxied,
                                visualSize = 32.dp,
                                enabled = expanded,
                                contentDescription = "策略组操作",
                                onClick = { moreMenuOpen = true },
                            ) {
                                Icon(
                                    imageVector = Icons.Rounded.MoreHoriz,
                                    contentDescription = null,
                                    tint = if (proxied) Color.White.copy(alpha = 0.85f) else MaterialTheme.colorScheme.onSurfaceVariant,
                                    modifier = Modifier.size(17.dp),
                                )
                            }
                            ConcordMenu(expanded = moreMenuOpen, onDismissRequest = { moreMenuOpen = false }) {
                                if (editable) {
                                    DropdownMenuItem(
                                        text = { Text("编辑策略组") },
                                        leadingIcon = { Icon(Icons.Outlined.Edit, contentDescription = null) },
                                        onClick = {
                                            moreMenuOpen = false
                                            onEditGroup()
                                        },
                                    )
                                }
                                DropdownMenuItem(
                                    text = { Text("按延迟排序") },
                                    leadingIcon = { Icon(Icons.AutoMirrored.Outlined.Sort, contentDescription = null) },
                                    trailingIcon = if (state.sortByDelay) {
                                        { Icon(Icons.Rounded.Check, contentDescription = "已开启", tint = MaterialTheme.colorScheme.primary) }
                                    } else {
                                        null
                                    },
                                    onClick = {
                                        moreMenuOpen = false
                                        haptics.tick()
                                        onToggleSortByDelay()
                                    },
                                )
                            }
                        }

                        // Iconic Surge circular speedometer button
                        PolicyHeaderCircleButton(
                            proxied = proxied,
                            visualSize = 34.dp,
                            enabled = expanded,
                            contentDescription = if (testing) "停止测速" else "整组测速",
                            onClick = {
                                haptics.tick()
                                if (testing) onCancelTest() else onTestAll()
                            },
                        ) {
                            if (testing) {
                                CircularProgressIndicator(
                                    modifier = Modifier.size(26.dp),
                                    color = if (proxied) Color.White else MaterialTheme.colorScheme.primary,
                                    strokeWidth = 2.dp,
                                )
                                Icon(
                                    imageVector = Icons.Outlined.Stop,
                                    contentDescription = null,
                                    tint = if (proxied) Color.White else MaterialTheme.colorScheme.primary,
                                    modifier = Modifier.size(13.dp),
                                )
                            } else {
                                Icon(
                                    imageVector = Icons.Outlined.Speed,
                                    contentDescription = null,
                                    tint = if (proxied) Color.White.copy(alpha = 0.92f) else MaterialTheme.colorScheme.onSurface,
                                    modifier = Modifier.size(18.dp),
                                )
                            }
                        }
                    }
                }

                // 2-column translucent sub-card grid (matches original Surge iOS)
                if (members.isEmpty()) {
                    Box(
                        modifier = Modifier
                            .fillMaxWidth()
                            .weight(1f)
                            .padding(bottom = gridBottomPadding),
                        contentAlignment = Alignment.Center,
                    ) {
                        Text(
                            text = "该策略组暂无成员",
                            style = MaterialTheme.typography.bodyMedium,
                            color = subColor,
                        )
                    }
                } else {
                    LazyVerticalGrid(
                        columns = GridCells.Fixed(2),
                        modifier = Modifier.fillMaxWidth().weight(1f),
                        contentPadding = PaddingValues(
                            start = 12.dp,
                            end = 12.dp,
                            top = gridTopPadding,
                            bottom = gridBottomPadding,
                        ),
                        horizontalArrangement = Arrangement.spacedBy(10.dp),
                        verticalArrangement = Arrangement.spacedBy(rowGap),
                    ) {
                        items(members, key = { it }) { name ->
                            val nestedGroup = groupsByName[name]
                            val node = nodesByName[name]
                            val subtitle = nestedGroup?.now?.takeIf { it.isNotBlank() }
                                ?: node?.protocolBadge?.takeIf { it.isNotBlank() }
                                ?: builtinSubtitle(name, nestedGroup != null)
                            val memberDelay = state.liveDelays[name]
                                ?: nestedGroup?.let { state.liveDelays[it.now] ?: state.liveDelays[finalTarget(it, groupsByName)] }
                                ?: node?.delayMs
                            val nodeTesting = name in state.testingProxies
                            val selected = name == group.now

                            PolicyMemberTile(
                                name = name,
                                subtitle = subtitle,
                                delayMs = memberDelay,
                                testing = nodeTesting,
                                selected = selected,
                                proxied = proxied,
                                dark = dark,
                                height = tileHeight,
                                enabled = expanded,
                                onClick = {
                                    haptics.tick()
                                    onSelect(name)
                                },
                                onLongClick = {
                                    haptics.longPress()
                                    onInspectMember(name)
                                },
                            )
                        }
                    }
                }
            }
        },
    )
}

@Composable
private fun PolicyHeaderCircleButton(
    proxied: Boolean,
    visualSize: Dp,
    enabled: Boolean,
    contentDescription: String,
    onClick: () -> Unit,
    content: @Composable () -> Unit,
) {
    val interaction = remember { MutableInteractionSource() }
    val fill = if (proxied) {
        Color.Black.copy(alpha = 0.24f)
    } else {
        MaterialTheme.colorScheme.surfaceContainerHigh
    }
    val rim = if (proxied) {
        Color.White.copy(alpha = 0.20f)
    } else {
        MaterialTheme.extraColors.cardBorder
    }
    Box(
        contentAlignment = Alignment.Center,
        modifier = Modifier
            .size(42.dp)
            .clip(CircleShape)
            .clickable(
                interactionSource = interaction,
                indication = null,
                enabled = enabled,
                role = Role.Button,
                onClickLabel = contentDescription,
                onClick = onClick,
            ),
    ) {
        Box(
            contentAlignment = Alignment.Center,
            modifier = Modifier
                .size(visualSize)
                .pressScale(interaction, pressedScale = SurgeInteraction.ScaleIcon)
                .clip(CircleShape)
                .background(fill)
                .border(BorderStroke(0.6.dp, rim), CircleShape),
        ) {
            content()
        }
    }
}

@OptIn(ExperimentalFoundationApi::class)
@Composable
private fun PolicyMemberTile(
    name: String,
    subtitle: String,
    delayMs: Int?,
    testing: Boolean,
    selected: Boolean,
    proxied: Boolean,
    dark: Boolean,
    height: Dp,
    enabled: Boolean,
    onClick: () -> Unit,
    onLongClick: () -> Unit,
) {
    val interaction = remember { MutableInteractionSource() }
    val tileBg = when {
        proxied && selected -> Color(0xFF0A0812).copy(alpha = 0.68f)
        proxied -> Color(0xFF0A0812).copy(alpha = 0.28f)
        selected -> MaterialTheme.colorScheme.primary.copy(alpha = if (dark) 0.22f else 0.14f)
        else -> MaterialTheme.colorScheme.surfaceContainerHigh
    }
    val tileBorder = when {
        proxied && selected -> BorderStroke(0.55.dp, Color.White.copy(alpha = 0.14f))
        !proxied && selected -> BorderStroke(0.55.dp, MaterialTheme.colorScheme.primary.copy(alpha = 0.30f))
        else -> null
    }
    val titleColor = when {
        proxied && selected -> Color.White
        proxied -> Color.White.copy(alpha = 0.90f)
        selected -> MaterialTheme.colorScheme.primary
        else -> MaterialTheme.colorScheme.onSurface
    }
    val subColor = if (proxied) {
        Color.White.copy(alpha = if (selected) 0.66f else 0.58f)
    } else {
        MaterialTheme.colorScheme.onSurfaceVariant
    }

    Box(
        modifier = Modifier
            .fillMaxWidth()
            .height(height)
            .pressScale(interaction, pressedScale = 0.965f)
            .clip(PolicyMemberShape)
            .background(tileBg)
            .then(if (tileBorder != null) Modifier.border(tileBorder, PolicyMemberShape) else Modifier)
            .combinedClickable(
                interactionSource = interaction,
                indication = null,
                enabled = enabled,
                onClickLabel = "切换节点",
                onLongClickLabel = "节点详情与操作",
                onLongClick = onLongClick,
                onClick = onClick,
            )
            .padding(horizontal = 11.dp, vertical = 10.dp),
    ) {
        Column(
            modifier = Modifier.fillMaxSize(),
            verticalArrangement = Arrangement.SpaceBetween,
        ) {
            Text(
                text = name,
                style = MaterialTheme.typography.titleSmall.copy(lineHeight = 18.sp),
                fontWeight = if (selected) FontWeight.SemiBold else FontWeight.Medium,
                color = titleColor,
                maxLines = 2,
                overflow = TextOverflow.Ellipsis,
            )
            Row(
                modifier = Modifier.fillMaxWidth(),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(6.dp),
            ) {
                Text(
                    text = subtitle,
                    style = MaterialTheme.typography.labelMedium,
                    color = subColor,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                    modifier = Modifier.weight(1f),
                )
                if (testing) {
                    CircularProgressIndicator(
                        modifier = Modifier.size(13.dp),
                        strokeWidth = 1.8.dp,
                        color = if (proxied) Color.White else MaterialTheme.colorScheme.primary,
                    )
                } else if (delayMs != null) {
                    PolicyLatencyPill(delayMs = delayMs)
                }
            }
        }
    }
}

/** Surge iOS solid semantic latency pill inside expanded member tiles (e.g. crisp green "133 ms"). */
@Composable
private fun PolicyLatencyPill(delayMs: Int) {
    val label = when {
        delayMs == -1 -> "超时"
        delayMs <= 0 -> "失败"
        else -> "$delayMs ms"
    }
    val pillBg = when {
        delayMs <= 0 -> Color(0xFFC9352B)
        delayMs < 150 -> Color(0xFF28A745)
        delayMs <= 400 -> Color(0xFFD48806)
        else -> Color(0xFFD9532F)
    }
    Box(
        contentAlignment = Alignment.Center,
        modifier = Modifier
            .clip(ConcordShapes.tag)
            .background(pillBg)
            .padding(horizontal = 6.dp, vertical = 2.dp),
    ) {
        Text(
            text = label,
            style = MaterialTheme.typography.labelSmall,
            fontWeight = FontWeight.SemiBold,
            color = Color.White,
            maxLines = 1,
            softWrap = false,
        )
    }
}

@Composable
private fun AllNodesView(
    state: MainUiState,
    onInspectNode: (String) -> Unit,
    onTestSingleProxy: (String) -> Unit,
    onRunBatchDelayTest: (List<String>) -> Unit,
    onCancelDelayTest: () -> Unit,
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
                        onInspect = { onInspectNode(node.name) },
                        onTest = { onTestSingleProxy(node.name) },
                    )
                }
            }
        }
    }
}

@OptIn(ExperimentalLayoutApi::class, ExperimentalFoundationApi::class)
@Composable
private fun NodeCard(
    node: ProxyNodeItem,
    delayMs: Int?,
    testing: Boolean,
    onInspect: () -> Unit,
    onTest: () -> Unit,
) {
    val haptics = LocalHapticFeedback.current
    ConcordCard {
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .combinedClickable(
                    onClickLabel = "查看节点详情与操作",
                    onLongClickLabel = "查看节点详情与操作",
                    onClick = onInspect,
                    onLongClick = {
                        haptics.longPress()
                        onInspect()
                    },
                )
                .padding(start = 16.dp, top = 10.dp, bottom = 10.dp, end = 4.dp),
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
            IconButton(onClick = onInspect) {
                Icon(
                    Icons.Outlined.MoreVert,
                    contentDescription = "节点详情与操作",
                    tint = MaterialTheme.colorScheme.onSurfaceVariant,
                )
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
fun LinkImportDialog(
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

private fun builtinSubtitle(name: String, isGroup: Boolean): String = when {
    isGroup -> "策略组"
    name.uppercase() in setOf("DIRECT", "PASS", "REJECT", "REJECT-DROP", "COMPATIBLE") -> name.uppercase()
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
