package io.concordsurge.ui.requests

import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.core.tween
import androidx.compose.animation.expandVertically
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.shrinkVertically
import androidx.compose.foundation.ExperimentalFoundationApi
import androidx.compose.foundation.Image
import androidx.compose.foundation.clickable
import androidx.compose.foundation.combinedClickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.RowScope
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.systemBarsPadding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.outlined.AltRoute
import androidx.compose.material.icons.automirrored.outlined.Rule
import androidx.compose.material.icons.outlined.Apps
import androidx.compose.material.icons.outlined.ContentCopy
import androidx.compose.material.icons.outlined.DeleteSweep
import androidx.compose.material.icons.outlined.FilterList
import androidx.compose.material.icons.outlined.LinkOff
import androidx.compose.material.icons.outlined.MoreVert
import androidx.compose.material.icons.outlined.Pause
import androidx.compose.material.icons.outlined.PlayArrow
import androidx.compose.material.icons.outlined.Search
import androidx.compose.material.icons.outlined.SearchOff
import androidx.compose.material.icons.outlined.SwapVert
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.ui.platform.LocalClipboardManager
import androidx.compose.ui.text.AnnotatedString
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalHapticFeedback
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import io.concordsurge.data.AppInfoCache
import io.concordsurge.shared.model.RequestFilterMode
import io.concordsurge.shared.model.RequestRecord
import io.concordsurge.ui.ChipRow
import io.concordsurge.ui.ConcordMenu
import io.concordsurge.ui.ConcordSheet
import io.concordsurge.ui.ConfirmDialog
import io.concordsurge.ui.EmptyState
import io.concordsurge.ui.Formatters
import io.concordsurge.ui.ListBottomPadding
import io.concordsurge.ui.MainUiState
import io.concordsurge.ui.MiniTag
import io.concordsurge.ui.SheetRow
import io.concordsurge.ui.SurgeCircleButton
import io.concordsurge.ui.SurgeFilterPill
import io.concordsurge.ui.SurgeIndentedDivider
import io.concordsurge.ui.SurgeInsetShape
import io.concordsurge.ui.SurgeLargeHeader
import io.concordsurge.ui.SurgePageHeader
import io.concordsurge.ui.SurgePillButton
import io.concordsurge.ui.SurgeSearchBar
import io.concordsurge.ui.SurgeTabPage
import io.concordsurge.ui.rememberNewestFirstListState
import io.concordsurge.ui.rules.QuickAddRuleSheet
import io.concordsurge.ui.rules.QuickRuleTargetContext
import io.concordsurge.ui.theme.ConcordShapes
import io.concordsurge.ui.theme.SurgeHaptics.longPress
import io.concordsurge.ui.theme.SurgeHaptics.tick
import io.concordsurge.ui.theme.surgeDisclosureClip

internal data class RequestFilterState(
    val mode: RequestFilterMode = RequestFilterMode.ALL,
    val excluded: Set<RequestFilterMode> = emptySet(),
)

internal fun applyFilterClick(state: RequestFilterState, clicked: RequestFilterMode): RequestFilterState {
    if (clicked != RequestFilterMode.ALL && clicked in state.excluded) {
        return state.copy(excluded = state.excluded - clicked)
    }
    return state.copy(mode = clicked)
}

internal fun applyFilterLongPress(state: RequestFilterState, target: RequestFilterMode): RequestFilterState {
    if (target == RequestFilterMode.ALL) return state
    return if (target in state.excluded) {
        state.copy(excluded = state.excluded - target)
    } else {
        val nextMode = if (state.mode == target) RequestFilterMode.ALL else state.mode
        state.copy(mode = nextMode, excluded = state.excluded + target)
    }
}

/**
 * Recent requests as a dense flat list on the canvas: host and time, then route and traffic, then
 * protocol and duration. A finished request has no colour; one in flight or broken says so.
 */
@Composable
fun RequestsScreen(
    state: MainUiState,
    appInfoCache: AppInfoCache,
    availableTargets: List<String>,
    mitmEnabled: Boolean,
    onQueryChange: (String) -> Unit,
    onFilterModeChange: (RequestFilterMode) -> Unit,
    onFilterExcludeToggle: (RequestFilterMode) -> Unit = {},
    onClearFilters: () -> Unit = {
        onQueryChange("")
        onFilterModeChange(RequestFilterMode.ALL)
    },
    onTogglePause: () -> Unit,
    onClearHistory: () -> Unit,
    // --- Package C ---
    onCloseConnection: (Long) -> Unit = {},
    onCloseAllConnections: () -> Unit = {},
    onCloseConnections: (List<Long>) -> Unit = {},
    onCopied: (String) -> Unit = {},
    onSelectRequest: (RequestRecord) -> Unit,
    onAddQuickRule: (String) -> Unit,
    onAddTemporaryRule: (String) -> Unit,
    onBypassApp: (String) -> Unit,
    onBack: (() -> Unit)? = null,
) {
    val clipboard = LocalClipboardManager.current
    var searchOpen by rememberSaveable { mutableStateOf(state.requestQuery.isNotEmpty()) }
    var quickRuleTarget by remember { mutableStateOf<QuickRuleTargetContext?>(null) }
    var actionSheetRecord by remember { mutableStateOf<RequestRecord?>(null) }
    var moreMenuOpen by remember { mutableStateOf(false) }
    var confirmCloseAll by remember { mutableStateOf(false) }
    var confirmCloseFiltered by remember { mutableStateOf(false) }
    val displayedItems = if (state.requestsPaused) {
        state.pausedRequestSnapshot
    } else {
        state.requestsPage.items
    }
    val filteredActiveIds = remember(displayedItems) {
        displayedItems.filter { it.active }.map { it.id }.distinct()
    }
    val snapshotNowMs = remember(displayedItems) { System.currentTimeMillis() }

    fun openQuickRule(record: RequestRecord) {
        val suggested = when {
            record.exitNode.equals("REJECT", ignoreCase = true) -> "REJECT-DROP"
            record.isReject -> "DIRECT"
            else -> "REJECT-DROP"
        }
        quickRuleTarget = QuickRuleTargetContext(
            host = record.sniffHost?.takeIf { it.isNotBlank() } ?: record.host?.takeIf { it.isNotBlank() },
            ip = record.destinationIp,
            process = record.process,
            suggestedPolicy = suggested,
        )
    }

    SurgeTabPage(if (onBack != null) Modifier.systemBarsPadding() else Modifier) {
        Column(modifier = Modifier.fillMaxSize()) {
            val actions: @Composable RowScope.() -> Unit = {
                SurgeCircleButton(
                    icon = if (state.requestsPaused) Icons.Outlined.PlayArrow else Icons.Outlined.Pause,
                    contentDescription = if (state.requestsPaused) "恢复滚动" else "暂停滚动",
                    onClick = onTogglePause,
                    tint = if (state.requestsPaused) MaterialTheme.colorScheme.primary else MaterialTheme.colorScheme.onSurface,
                )
                Box {
                    SurgeCircleButton(
                        icon = Icons.Outlined.MoreVert,
                        contentDescription = "更多操作",
                        onClick = { moreMenuOpen = true },
                    )
                    ConcordMenu(
                        expanded = moreMenuOpen,
                        onDismissRequest = { moreMenuOpen = false },
                    ) {
                        DropdownMenuItem(
                            text = { Text("清空历史") },
                            leadingIcon = { Icon(Icons.Outlined.DeleteSweep, contentDescription = null) },
                            onClick = {
                                moreMenuOpen = false
                                onClearHistory()
                            },
                        )
                        DropdownMenuItem(
                            text = {
                                val activeCount = state.requestsPage.activeCount
                                Text(
                                    text = if (activeCount > 0) "断开全部活跃连接 ($activeCount)" else "断开全部活跃连接",
                                    color = MaterialTheme.colorScheme.error,
                                )
                            },
                            leadingIcon = {
                                Icon(
                                    Icons.Outlined.LinkOff,
                                    contentDescription = null,
                                    tint = MaterialTheme.colorScheme.error,
                                )
                            },
                            onClick = {
                                moreMenuOpen = false
                                confirmCloseAll = true
                            },
                        )
                        DropdownMenuItem(
                            text = { Text("断开当前筛选结果 (${filteredActiveIds.size})") },
                            leadingIcon = { Icon(Icons.Outlined.FilterList, contentDescription = null) },
                            enabled = filteredActiveIds.isNotEmpty(),
                            onClick = {
                                moreMenuOpen = false
                                confirmCloseFiltered = true
                            },
                        )
                    }
                }
                SurgeCircleButton(
                    icon = Icons.Outlined.Search,
                    contentDescription = "搜索",
                    isPrimary = searchOpen,
                    onClick = {
                        searchOpen = !searchOpen
                        if (!searchOpen && state.requestQuery.isNotEmpty()) onQueryChange("")
                    },
                )
            }
            if (onBack != null) {
                SurgePageHeader(title = "最近请求", onBack = onBack, actions = actions)
            } else {
                SurgeLargeHeader("最近请求", actions = actions)
            }

            // The bar floats: its shadow needs room below, which the disclosure's own clip would cut.
            AnimatedVisibility(
                visible = searchOpen || state.requestQuery.isNotEmpty(),
                modifier = Modifier.surgeDisclosureClip(),
                enter = expandVertically(tween(180), clip = false) + fadeIn(tween(150)),
                exit = shrinkVertically(tween(150), clip = false) + fadeOut(tween(120)),
            ) {
                SurgeSearchBar(
                    query = state.requestQuery,
                    placeholder = "搜索域名、应用或策略",
                    modifier = Modifier.padding(start = 16.dp, end = 16.dp, bottom = 6.dp),
                    onChange = onQueryChange,
                )
            }

            ChipRow(Modifier.padding(bottom = 4.dp)) {
                val haptics = LocalHapticFeedback.current
                RequestFilterMode.entries.forEach { mode ->
                    val active = state.requestsPage.activeCount
                    val excluded = mode in state.requestExcludedModes
                    val canExclude = mode != RequestFilterMode.ALL
                    SurgeFilterPill(
                        text = if (mode == RequestFilterMode.ACTIVE && active > 0) "${mode.label} $active" else mode.label,
                        selected = !excluded && state.requestFilterMode == mode,
                        excluded = excluded,
                        onLongClick = if (canExclude) {
                            {
                                haptics.longPress()
                                onFilterExcludeToggle(mode)
                            }
                        } else {
                            null
                        },
                        excludeActionLabel = if (excluded) "取消排除${mode.label}" else "排除${mode.label}",
                        onClick = { onFilterModeChange(mode) },
                    )
                }
            }

            AnimatedVisibility(
                visible = state.requestsPaused,
                enter = expandVertically(tween(180)) + fadeIn(tween(150)),
                exit = shrinkVertically(tween(150)) + fadeOut(tween(120)),
            ) {
                Surface(
                    onClick = onTogglePause,
                    color = MaterialTheme.colorScheme.surfaceContainerHigh,
                    modifier = Modifier
                        .fillMaxWidth()
                        .padding(horizontal = 16.dp, vertical = 4.dp),
                    shape = SurgeInsetShape,
                ) {
                    Row(
                        modifier = Modifier.padding(horizontal = 14.dp, vertical = 8.dp),
                        horizontalArrangement = Arrangement.SpaceBetween,
                        verticalAlignment = Alignment.CenterVertically,
                    ) {
                        Text(
                            text = if (state.pausedNewRequests > 0) {
                                "已暂停 · ${state.pausedNewRequests} 条新请求"
                            } else {
                                "已暂停滚动 · 点击恢复实时流"
                            },
                            style = MaterialTheme.typography.labelMedium,
                            color = MaterialTheme.colorScheme.onSurface,
                            fontWeight = FontWeight.Medium,
                        )
                        Text(
                            text = "恢复",
                            style = MaterialTheme.typography.labelMedium,
                            color = MaterialTheme.colorScheme.primary,
                            fontWeight = FontWeight.SemiBold,
                        )
                    }
                }
            }

            SurgeIndentedDivider(start = 0.dp, end = 0.dp)

            val filtered = state.requestQuery.isNotBlank() ||
                state.requestFilterMode != RequestFilterMode.ALL ||
                state.requestExcludedModes.isNotEmpty()
            if (displayedItems.isEmpty()) {
                if (filtered) {
                    EmptyState(
                        title = "暂无匹配请求",
                        summary = "换一个搜索词或筛选条件",
                        icon = Icons.Outlined.SearchOff,
                        action = {
                            SurgePillButton("清除筛选", onClick = onClearFilters)
                        },
                    )
                } else {
                    EmptyState(
                        title = "暂无请求记录",
                        summary = "启动代理或打开本地代理端口后显示",
                        icon = Icons.Outlined.SwapVert,
                    )
                }
            } else {
                LazyColumn(
                    state = rememberNewestFirstListState(displayedItems.first().id),
                    modifier = Modifier.fillMaxSize(),
                    contentPadding = PaddingValues(bottom = ListBottomPadding),
                ) {
                    itemsIndexed(displayedItems, key = { _, it -> it.id }) { index, record ->
                        SurgeFlatRequestRow(
                            record = record,
                            nowMs = if (record.active) snapshotNowMs else 0L,
                            appInfoCache = appInfoCache,
                            onClick = { onSelectRequest(record) },
                            onLongClick = { actionSheetRecord = record },
                            onQuickRule = { openQuickRule(record) },
                        )
                        if (index < displayedItems.lastIndex) {
                            SurgeIndentedDivider(start = 58.dp, end = 0.dp)
                        }
                    }
                }
            }
        }

        actionSheetRecord?.let { rec ->
            ConcordSheet(
                title = rec.displayHost,
                onDismiss = { actionSheetRecord = null },
            ) {
                SheetRow(
                    icon = Icons.Outlined.ContentCopy,
                    title = "复制域名 / 目标",
                    summary = "${rec.displayHost}:${rec.destinationPort}",
                ) {
                    clipboard.setText(AnnotatedString(rec.displayHost))
                    onCopied("已复制 ${rec.displayHost}")
                    actionSheetRecord = null
                }
                if (rec.active) {
                    SheetRow(
                        icon = Icons.Outlined.LinkOff,
                        title = "断开此连接",
                        summary = "立即关闭连接 #${rec.id}",
                        destructive = true,
                    ) {
                        actionSheetRecord = null
                        onCloseConnection(rec.id)
                    }
                }
                val proc = rec.process?.takeIf { it.isNotBlank() }
                if (proc != null) {
                    SheetRow(
                        icon = Icons.Outlined.Apps,
                        title = "仅看此应用",
                        summary = proc,
                    ) {
                        actionSheetRecord = null
                        searchOpen = true
                        onQueryChange(proc)
                    }
                }
                val policy = rec.exitNode.takeIf { it.isNotBlank() }
                if (policy != null) {
                    SheetRow(
                        icon = Icons.AutoMirrored.Outlined.AltRoute,
                        title = "仅看此策略",
                        summary = policy,
                    ) {
                        actionSheetRecord = null
                        searchOpen = true
                        onQueryChange(policy)
                    }
                }
                SheetRow(
                    icon = Icons.AutoMirrored.Outlined.Rule,
                    title = "添加规则…",
                    summary = "为此连接创建永久或临时分流规则",
                ) {
                    actionSheetRecord = null
                    openQuickRule(rec)
                }
            }
        }

        if (confirmCloseAll) {
            ConfirmDialog(
                title = "断开全部活跃连接？",
                text = "将调用内核关闭当前所有活跃 TCP/UDP 连接，正在传输的请求会中断并由应用重连。",
                confirm = "全部断开",
                destructive = true,
                onDismiss = { confirmCloseAll = false },
                onConfirm = onCloseAllConnections,
            )
        }

        if (confirmCloseFiltered) {
            ConfirmDialog(
                title = "断开当前筛选的 ${filteredActiveIds.size} 条活跃连接？",
                text = "仅关闭当前列表中处于活跃状态的匹配连接。",
                confirm = "断开所选",
                destructive = true,
                onDismiss = { confirmCloseFiltered = false },
                onConfirm = { onCloseConnections(filteredActiveIds) },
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
                onBypassApp = onBypassApp,
            )
        }
    }
}

@Composable
fun AppIconBadge(
    packageName: String?,
    appInfoCache: AppInfoCache,
    sizeDp: Int = 32,
) {
    var visual by remember(packageName) { mutableStateOf(appInfoCache.getCached(packageName)) }
    LaunchedEffect(packageName) {
        if (visual == null && !packageName.isNullOrBlank()) {
            visual = appInfoCache.load(packageName)
        }
    }
    val bmp = visual?.icon
    if (bmp != null) {
        Image(
            bitmap = bmp,
            contentDescription = visual?.label,
            modifier = Modifier
                .size(sizeDp.dp)
                .clip(ConcordShapes.icon),
        )
    } else {
        Surface(
            shape = ConcordShapes.icon,
            color = MaterialTheme.colorScheme.surfaceContainerHigh,
            modifier = Modifier.size(sizeDp.dp),
        ) {
            Box(contentAlignment = Alignment.Center) {
                Icon(
                    imageVector = Icons.Outlined.Apps,
                    contentDescription = null,
                    tint = MaterialTheme.colorScheme.onSurfaceVariant,
                    modifier = Modifier.size((sizeDp * 0.55f).dp),
                )
            }
        }
    }
}

@OptIn(ExperimentalFoundationApi::class)
@Composable
private fun SurgeFlatRequestRow(
    record: RequestRecord,
    nowMs: Long,
    appInfoCache: AppInfoCache,
    onClick: () -> Unit,
    onLongClick: () -> Unit,
    onQuickRule: () -> Unit,
) {
    val haptics = LocalHapticFeedback.current
    // Only what is not the normal course of things gets a word and a colour: in flight, dropping, or broken.
    val state: Pair<String, Color>? = when {
        record.isDropping -> "丢弃中" to MaterialTheme.colorScheme.tertiary
        record.isFailed -> "失败" to MaterialTheme.colorScheme.error
        record.isReject -> "已拒绝" to MaterialTheme.colorScheme.error
        record.active -> "活跃" to MaterialTheme.colorScheme.secondary
        else -> null
    }
    val duration = record.durationMs(nowMs)?.let(Formatters::formatElapsedMs)

    Row(
        modifier = Modifier
            .fillMaxWidth()
            .combinedClickable(
                onClick = onClick,
                onLongClick = {
                    haptics.longPress()
                    onLongClick()
                },
            )
            .padding(start = 16.dp, end = 8.dp, top = 11.dp, bottom = 11.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        AppIconBadge(packageName = record.process, appInfoCache = appInfoCache, sizeDp = 32)
        Spacer(Modifier.width(12.dp))

        Column(modifier = Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(2.dp)) {
            Row {
                Text(
                    text = record.displayHost,
                    style = MaterialTheme.typography.titleSmall,
                    maxLines = 2,
                    overflow = TextOverflow.Ellipsis,
                    modifier = Modifier.weight(1f).alignByBaseline(),
                )
                Spacer(Modifier.width(8.dp))
                Text(
                    text = Formatters.formatClock(record.beganMs),
                    style = MaterialTheme.typography.labelSmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                    maxLines = 1,
                    modifier = Modifier.alignByBaseline(),
                )
            }
            Row(verticalAlignment = Alignment.CenterVertically) {
                if (state != null) {
                    Text(state.first, style = MaterialTheme.typography.labelMedium, color = state.second)
                    Spacer(Modifier.width(6.dp))
                }
                Text(
                    text = record.exitNode.ifBlank { "—" },
                    style = MaterialTheme.typography.labelMedium,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                    modifier = Modifier.weight(1f),
                )
                Spacer(Modifier.width(8.dp))
                Text(
                    text = "↓ ${Formatters.formatBytes(record.download)}  ↑ ${Formatters.formatBytes(record.upload)}",
                    style = MaterialTheme.typography.labelMedium,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                    maxLines = 1,
                )
            }
            Row(
                modifier = Modifier.padding(top = 2.dp),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(6.dp),
            ) {
                MiniTag(record.displayProtocol.uppercase(), MaterialTheme.colorScheme.onSurfaceVariant)
                if (record.mitm) MiniTag("MITM", MaterialTheme.colorScheme.onSurfaceVariant)
                if (record.isFakeIp) MiniTag("Fake-IP", MaterialTheme.colorScheme.onSurfaceVariant)
                if (record.collapsedCount > 1) {
                    MiniTag(
                        text = "×${record.collapsedCount}",
                        color = if (record.isDropping) {
                            MaterialTheme.colorScheme.tertiary
                        } else {
                            MaterialTheme.colorScheme.error
                        },
                    )
                }
                Text(
                    text = listOfNotNull("#${record.id}", duration).joinToString("  "),
                    style = MaterialTheme.typography.labelSmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                )
            }
        }

        Spacer(Modifier.width(4.dp))
        Box(
            modifier = Modifier
                .size(34.dp)
                .clip(CircleShape)
                .clickable {
                    haptics.tick()
                    onQuickRule()
                },
            contentAlignment = Alignment.Center,
        ) {
            Icon(
                imageVector = Icons.AutoMirrored.Outlined.Rule,
                contentDescription = "快捷添加规则",
                tint = MaterialTheme.colorScheme.onSurfaceVariant,
                modifier = Modifier.size(18.dp),
            )
        }
    }
}
