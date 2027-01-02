package io.concordsurge.ui.requests

import androidx.compose.animation.AnimatedVisibility
import androidx.compose.foundation.ExperimentalFoundationApi
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.combinedClickable
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.RowScope
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.systemBarsPadding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.foundation.rememberScrollState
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
import androidx.compose.ui.draw.drawBehind
import androidx.compose.ui.geometry.CornerRadius
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalClipboardManager
import androidx.compose.ui.platform.LocalHapticFeedback
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.text.AnnotatedString
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import io.concordsurge.data.AppInfoCache
import io.concordsurge.shared.model.RequestFilterMode
import io.concordsurge.shared.model.RequestRecord
import io.concordsurge.shared.model.TimingWaterfall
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
import io.concordsurge.ui.theme.LocalReducedMotion
import io.concordsurge.ui.theme.SurgeAlpha
import io.concordsurge.ui.theme.SurgeHaptics.longPress
import io.concordsurge.ui.theme.SurgeHaptics.tick
import io.concordsurge.ui.theme.SurgeInteraction
import io.concordsurge.ui.theme.SurgeMotion
import io.concordsurge.ui.theme.surgeDisclosureClip
import io.concordsurge.ui.theme.surgePressScale
import io.concordsurge.ui.theme.telemetryColors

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

private data class RequestAppBucket(
    val packageName: String,
    val count: Int,
)

/**
 * Tide 2.0 real-time request console:
 * - Instant visual scan via 2.5dp leading semantic rail (active / dropping / fail / reject / slow setup)
 * - Harmonized protocol, status & REJECT-DROP 5m fold (`×N`) tags, long-press filter exclusion,
 *   Reqable-style app-icon quick filter strip, context action sheet, and active connection bulk close
 * - Completed rows receive `activeNowMs = 0L` so live 250ms ticks skip them cleanly.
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
    var selectedAppPkg by rememberSaveable { mutableStateOf<String?>(null) }
    var quickRuleTarget by remember { mutableStateOf<QuickRuleTargetContext?>(null) }
    var actionSheetRecord by remember { mutableStateOf<RequestRecord?>(null) }
    var moreMenuOpen by remember { mutableStateOf(false) }
    var confirmCloseAll by remember { mutableStateOf(false) }
    var confirmCloseFiltered by remember { mutableStateOf(false) }
    val reducedMotion = LocalReducedMotion.current
    val haptics = LocalHapticFeedback.current
    val telemetry = MaterialTheme.telemetryColors

    val rawItems = if (state.requestsPaused) {
        state.pausedRequestSnapshot
    } else {
        state.requestsPage.items
    }

    val appBuckets = remember(rawItems) {
        val counts = LinkedHashMap<String, Int>()
        for (item in rawItems) {
            val pkg = item.process?.takeIf { it.isNotBlank() } ?: continue
            counts[pkg] = (counts[pkg] ?: 0) + 1
        }
        counts.entries
            .sortedByDescending { it.value }
            .take(12)
            .map { RequestAppBucket(packageName = it.key, count = it.value) }
    }

    // Clear stale app selection only when rawItems has loaded and no longer contains it
    val activeSelectedPkg = selectedAppPkg?.takeIf { pkg ->
        rawItems.isEmpty() || rawItems.any { it.process == pkg }
    }
    val displayedItems = remember(rawItems, activeSelectedPkg) {
        if (activeSelectedPkg == null) rawItems else rawItems.filter { it.process == activeSelectedPkg }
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
                    tint = if (state.requestsPaused) telemetry.caution else MaterialTheme.colorScheme.onSurface,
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
                enter = SurgeMotion.disclosureEnter(clip = false, reducedMotion = reducedMotion),
                exit = SurgeMotion.disclosureExit(clip = false, reducedMotion = reducedMotion),
            ) {
                SurgeSearchBar(
                    query = state.requestQuery,
                    placeholder = "搜索域名、应用或策略",
                    modifier = Modifier.padding(start = 16.dp, end = 16.dp, bottom = 6.dp),
                    onChange = onQueryChange,
                )
            }

            ChipRow(Modifier.padding(bottom = 4.dp)) {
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

            // Reqable-style horizontal App Icon Filter Strip (1-tap app isolation)
            if (appBuckets.size >= 2 || activeSelectedPkg != null) {
                RequestAppFilterStrip(
                    buckets = appBuckets,
                    selectedPkg = activeSelectedPkg,
                    appInfoCache = appInfoCache,
                    onTogglePkg = { pkg ->
                        haptics.tick()
                        selectedAppPkg = if (selectedAppPkg == pkg) null else pkg
                    },
                )
            }

            AnimatedVisibility(
                visible = state.requestsPaused,
                enter = SurgeMotion.disclosureEnter(clip = true, reducedMotion = reducedMotion),
                exit = SurgeMotion.disclosureExit(clip = true, reducedMotion = reducedMotion),
            ) {
                Surface(
                    onClick = onTogglePause,
                    color = telemetry.caution.copy(alpha = SurgeAlpha.Tint),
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
                            color = telemetry.caution,
                            fontWeight = FontWeight.SemiBold,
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
                state.requestExcludedModes.isNotEmpty() ||
                activeSelectedPkg != null
            if (displayedItems.isEmpty()) {
                if (filtered) {
                    EmptyState(
                        title = "暂无匹配请求",
                        summary = "换一个搜索词或筛选条件",
                        icon = Icons.Outlined.SearchOff,
                        action = {
                            SurgePillButton("清除筛选", onClick = {
                                selectedAppPkg = null
                                onClearFilters()
                            })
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
                    itemsIndexed(
                        items = displayedItems,
                        key = { _, it -> it.id },
                        contentType = { _, _ -> "request_row" },
                    ) { index, record ->
                        // Completed rows get activeNowMs = 0L so live 250ms ticks skip them completely.
                        val activeNowMs = if (record.active) snapshotNowMs else 0L
                        SurgeFlatRequestRow(
                            record = record,
                            activeNowMs = activeNowMs,
                            isLast = index == displayedItems.lastIndex,
                            appInfoCache = appInfoCache,
                            onClick = { onSelectRequest(record) },
                            onLongClick = { actionSheetRecord = record },
                            onQuickRule = { openQuickRule(record) },
                        )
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
                onConfirm = {
                    confirmCloseAll = false
                    haptics.tick()
                    onCloseAllConnections()
                },
            )
        }

        if (confirmCloseFiltered) {
            ConfirmDialog(
                title = "断开当前筛选的 ${filteredActiveIds.size} 条活跃连接？",
                text = "仅关闭当前列表中处于活跃状态的匹配连接。",
                confirm = "断开所选",
                destructive = true,
                onDismiss = { confirmCloseFiltered = false },
                onConfirm = {
                    confirmCloseFiltered = false
                    haptics.tick()
                    onCloseConnections(filteredActiveIds)
                },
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
private fun RequestAppFilterStrip(
    buckets: List<RequestAppBucket>,
    selectedPkg: String?,
    appInfoCache: AppInfoCache,
    onTogglePkg: (String) -> Unit,
) {
    Row(
        modifier = Modifier
            .fillMaxWidth()
            .horizontalScroll(rememberScrollState())
            .padding(horizontal = 16.dp, vertical = 4.dp),
        horizontalArrangement = Arrangement.spacedBy(8.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        buckets.forEach { bucket ->
            val selected = bucket.packageName == selectedPkg
            val interaction = remember { MutableInteractionSource() }
            var visual by remember(bucket.packageName) {
                mutableStateOf(appInfoCache.getCached(bucket.packageName))
            }
            LaunchedEffect(bucket.packageName) {
                if (visual == null) visual = appInfoCache.load(bucket.packageName)
            }
            val label = visual?.label ?: bucket.packageName.substringAfterLast('.')
            val bg = if (selected) MaterialTheme.colorScheme.primary else MaterialTheme.colorScheme.surfaceContainer
            val fg = if (selected) MaterialTheme.colorScheme.onPrimary else MaterialTheme.colorScheme.onSurface
            val countColor = if (selected) {
                MaterialTheme.colorScheme.onPrimary.copy(alpha = SurgeAlpha.Secondary)
            } else {
                MaterialTheme.colorScheme.onSurfaceVariant
            }
            Row(
                verticalAlignment = Alignment.CenterVertically,
                modifier = Modifier
                    .surgePressScale(interaction, pressedScale = SurgeInteraction.ScalePill)
                    .clip(CircleShape)
                    .background(bg)
                    .clickable(
                        interactionSource = interaction,
                        indication = null,
                        role = Role.Button,
                        onClick = { onTogglePkg(bucket.packageName) },
                    )
                    .height(32.dp)
                    .padding(start = 6.dp, end = 10.dp),
            ) {
                AppIconBadge(packageName = bucket.packageName, appInfoCache = appInfoCache, sizeDp = 20)
                Spacer(Modifier.width(6.dp))
                Text(
                    text = label,
                    style = MaterialTheme.typography.labelMedium,
                    fontWeight = if (selected) FontWeight.SemiBold else FontWeight.Medium,
                    color = fg,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                    modifier = Modifier.widthIn(max = 96.dp),
                )
                Spacer(Modifier.width(4.dp))
                Text(
                    text = bucket.count.toString(),
                    style = MaterialTheme.typography.labelSmall,
                    color = countColor,
                    maxLines = 1,
                )
            }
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
    activeNowMs: Long,
    isLast: Boolean,
    appInfoCache: AppInfoCache,
    onClick: () -> Unit,
    onLongClick: () -> Unit,
    onQuickRule: () -> Unit,
) {
    val haptics = LocalHapticFeedback.current
    val telemetry = MaterialTheme.telemetryColors
    val setupUs = remember(record.timing) { TimingWaterfall.build(record.timing)?.totalSetupUs ?: 0L }
    val setupSeverity = waterfallSeverity(setupUs)

    val railColor: Color? = when {
        record.isDropping -> telemetry.caution
        record.isFailed || record.isReject -> telemetry.critical
        record.active -> telemetry.healthy
        setupSeverity == WaterfallSeverity.CRITICAL -> telemetry.critical
        setupSeverity == WaterfallSeverity.SLOW -> telemetry.caution
        else -> null
    }

    val stateBadge: Pair<String, Color>? = when {
        record.isDropping -> "丢弃中" to telemetry.caution
        record.isFailed -> "失败" to telemetry.critical
        record.isReject -> "已拒绝" to telemetry.critical
        record.active -> "活跃" to telemetry.healthy
        else -> null
    }

    val protoUpper = remember(record.network, record.destinationPort, record.mitm) {
        record.displayProtocol.uppercase()
    }
    val protoColor = when (protoUpper) {
        "QUIC", "UDP" -> telemetry.encrypted
        "HTTP" -> telemetry.dns
        else -> telemetry.flow
    }

    val exitColor = when {
        record.isDropping -> telemetry.caution
        record.isReject -> telemetry.critical
        record.isDirect -> telemetry.direct
        record.isProxy -> telemetry.flow
        else -> MaterialTheme.colorScheme.onSurfaceVariant
    }

    val durationMs = if (record.active) {
        record.durationMs(activeNowMs)
    } else {
        record.durationMs(0L)
    }
    val durationText = durationMs?.let(Formatters::formatElapsedMs)
    val durationColor = when {
        setupSeverity == WaterfallSeverity.CRITICAL -> telemetry.critical
        setupSeverity == WaterfallSeverity.SLOW -> telemetry.caution
        else -> MaterialTheme.colorScheme.onSurfaceVariant
    }

    val quickRuleInteraction = remember { MutableInteractionSource() }

    Column(modifier = Modifier.fillMaxWidth()) {
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .drawBehind {
                    if (railColor != null) {
                        val railW = 2.5.dp.toPx()
                        val insetY = 8.dp.toPx()
                        val h = (size.height - insetY * 2f).coerceAtLeast(4f)
                        drawRoundRect(
                            color = railColor,
                            topLeft = Offset(3.dp.toPx(), insetY),
                            size = Size(railW, h),
                            cornerRadius = CornerRadius(railW / 2f, railW / 2f),
                        )
                    }
                }
                .combinedClickable(
                    onClick = onClick,
                    onLongClick = {
                        haptics.longPress()
                        onLongClick()
                    },
                )
                .padding(start = 16.dp, end = 6.dp, top = 11.dp, bottom = 11.dp),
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
                    if (stateBadge != null) {
                        Text(
                            text = stateBadge.first,
                            style = MaterialTheme.typography.labelMedium,
                            fontWeight = FontWeight.SemiBold,
                            color = stateBadge.second,
                        )
                        Spacer(Modifier.width(6.dp))
                    }
                    Text(
                        text = record.exitNode.ifBlank { "—" },
                        style = MaterialTheme.typography.labelMedium,
                        color = exitColor,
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
                    MiniTag(protoUpper, protoColor)
                    if (record.mitm) MiniTag("MITM", telemetry.encrypted)
                    if (record.isFakeIp) MiniTag("Fake-IP", telemetry.dns)
                    if (record.collapsedCount > 1) {
                        MiniTag(
                            text = "×${record.collapsedCount}",
                            color = if (record.isDropping) telemetry.caution else telemetry.critical,
                        )
                    }
                    Text(
                        text = "#${record.id}",
                        style = MaterialTheme.typography.labelSmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                        maxLines = 1,
                    )
                    if (durationText != null) {
                        Text(
                            text = durationText,
                            style = MaterialTheme.typography.labelSmall,
                            fontWeight = if (setupSeverity != WaterfallSeverity.NORMAL) FontWeight.SemiBold else FontWeight.Normal,
                            color = durationColor,
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis,
                        )
                    }
                }
            }

            Spacer(Modifier.width(4.dp))
            Box(
                modifier = Modifier
                    .size(40.dp)
                    .surgePressScale(quickRuleInteraction, pressedScale = SurgeInteraction.ScaleIcon)
                    .clip(CircleShape)
                    .clickable(
                        interactionSource = quickRuleInteraction,
                        indication = null,
                        role = Role.Button,
                        onClick = {
                            haptics.tick()
                            onQuickRule()
                        },
                    ),
                contentAlignment = Alignment.Center,
            ) {
                Icon(
                    imageVector = Icons.AutoMirrored.Outlined.Rule,
                    contentDescription = "快捷添加规则",
                    tint = MaterialTheme.colorScheme.onSurfaceVariant,
                    modifier = Modifier.size(19.dp),
                )
            }
        }
        if (!isLast) {
            SurgeIndentedDivider(start = 58.dp, end = 0.dp)
        }
    }
}
