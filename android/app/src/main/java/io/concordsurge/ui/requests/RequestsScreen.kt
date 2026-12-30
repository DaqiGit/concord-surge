package io.concordsurge.ui.requests

import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.core.tween
import androidx.compose.animation.expandVertically
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.shrinkVertically
import androidx.compose.foundation.ExperimentalFoundationApi
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.combinedClickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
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
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.outlined.Rule
import androidx.compose.material.icons.outlined.Apps
import androidx.compose.material.icons.outlined.DeleteSweep
import androidx.compose.material.icons.outlined.Pause
import androidx.compose.material.icons.outlined.PlayArrow
import androidx.compose.material.icons.outlined.Search
import androidx.compose.material.icons.outlined.SearchOff
import androidx.compose.material.icons.outlined.SwapVert
import androidx.compose.material.icons.rounded.ChevronLeft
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
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalHapticFeedback
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import io.concordsurge.data.AppInfoCache
import io.concordsurge.shared.model.RequestFilterMode
import io.concordsurge.shared.model.RequestRecord
import io.concordsurge.ui.ChipRow
import io.concordsurge.ui.EmptyState
import io.concordsurge.ui.Formatters
import io.concordsurge.ui.ListBottomPadding
import io.concordsurge.ui.MainUiState
import io.concordsurge.ui.MiniTag
import io.concordsurge.ui.SurgeChevron
import io.concordsurge.ui.SurgeCircleButton
import io.concordsurge.ui.SurgeFilterPill
import io.concordsurge.ui.SurgeIndentedDivider
import io.concordsurge.ui.SurgeInsetShape
import io.concordsurge.ui.SurgePillButton
import io.concordsurge.ui.SurgeSearchBar
import io.concordsurge.ui.SurgeTabPage
import io.concordsurge.ui.rememberNewestFirstListState
import io.concordsurge.ui.rules.QuickAddRuleSheet
import io.concordsurge.ui.rules.QuickRuleTargetContext
import io.concordsurge.ui.theme.ConcordShapes
import io.concordsurge.ui.theme.SurgeHaptics.longPress
import io.concordsurge.ui.theme.SurgeHaptics.tick
import io.concordsurge.ui.theme.SurgePalette
import io.concordsurge.ui.theme.extraColors

/**
 * Surge 6 for iOS Recent Requests screen:
 * pure-black flat high-density 3-line rows with status dot, traffic/policy line,
 * bold host, solid color protocol pill + request # & clock, and trailing chevron.
 */
@Composable
fun RequestsScreen(
    state: MainUiState,
    appInfoCache: AppInfoCache,
    availableTargets: List<String>,
    mitmEnabled: Boolean,
    onQueryChange: (String) -> Unit,
    onFilterModeChange: (RequestFilterMode) -> Unit,
    onTogglePause: () -> Unit,
    onClearHistory: () -> Unit,
    onSelectRequest: (RequestRecord) -> Unit,
    onAddQuickRule: (String) -> Unit,
    onAddTemporaryRule: (String) -> Unit,
    onBypassApp: (String) -> Unit,
    onBack: (() -> Unit)? = null,
) {
    var searchOpen by rememberSaveable { mutableStateOf(state.requestQuery.isNotEmpty()) }
    var quickRuleTarget by remember { mutableStateOf<QuickRuleTargetContext?>(null) }
    val displayedItems = if (state.requestsPaused) {
        state.pausedRequestSnapshot
    } else {
        state.requestsPage.items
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
            // Top bar: < back on left; pause, clear, search circles on right (matching Surge 6 iOS)
            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(horizontal = 14.dp, vertical = 6.dp),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                if (onBack != null) {
                    SurgeCircleButton(Icons.Rounded.ChevronLeft, "返回", onBack, iconSize = 24.dp)
                }
                Spacer(Modifier.weight(1f))
                SurgeCircleButton(
                    icon = if (state.requestsPaused) Icons.Outlined.PlayArrow else Icons.Outlined.Pause,
                    contentDescription = if (state.requestsPaused) "恢复滚动" else "暂停滚动",
                    onClick = onTogglePause,
                    tint = if (state.requestsPaused) MaterialTheme.colorScheme.tertiary else MaterialTheme.colorScheme.onSurface,
                )
                Spacer(Modifier.width(4.dp))
                SurgeCircleButton(Icons.Outlined.DeleteSweep, "清空历史", onClearHistory)
                Spacer(Modifier.width(4.dp))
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

            Text(
                text = "最近请求",
                style = MaterialTheme.typography.displaySmall,
                modifier = Modifier.padding(start = 18.dp, end = 18.dp, top = 2.dp, bottom = 6.dp),
            )

            AnimatedVisibility(
                visible = searchOpen || state.requestQuery.isNotEmpty(),
                enter = expandVertically(tween(180)) + fadeIn(tween(150)),
                exit = shrinkVertically(tween(150)) + fadeOut(tween(120)),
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
                    SurgeFilterPill(
                        text = if (mode == RequestFilterMode.ACTIVE && active > 0) "${mode.label} $active" else mode.label,
                        selected = state.requestFilterMode == mode,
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
                    color = MaterialTheme.colorScheme.tertiary.copy(alpha = 0.16f),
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
                            color = MaterialTheme.colorScheme.tertiary,
                            fontWeight = FontWeight.SemiBold,
                        )
                        Text(
                            text = "恢复",
                            style = MaterialTheme.typography.labelMedium,
                            color = MaterialTheme.colorScheme.primary,
                            fontWeight = FontWeight.Bold,
                        )
                    }
                }
            }

            SurgeIndentedDivider(start = 0.dp, end = 0.dp)

            val filtered = state.requestQuery.isNotBlank() || state.requestFilterMode != RequestFilterMode.ALL
            if (displayedItems.isEmpty()) {
                if (filtered) {
                    EmptyState(
                        title = "暂无匹配请求",
                        summary = "换一个搜索词或筛选条件",
                        icon = Icons.Outlined.SearchOff,
                        action = {
                            SurgePillButton("清除筛选", onClick = {
                                onQueryChange("")
                                onFilterModeChange(RequestFilterMode.ALL)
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
                    itemsIndexed(displayedItems, key = { _, it -> it.id }) { index, record ->
                        SurgeFlatRequestRow(
                            record = record,
                            nowMs = snapshotNowMs,
                            appInfoCache = appInfoCache,
                            onClick = { onSelectRequest(record) },
                            onQuickRule = { openQuickRule(record) },
                        )
                        if (index < displayedItems.lastIndex) {
                            SurgeIndentedDivider(start = 58.dp, end = 0.dp)
                        }
                    }
                }
            }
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
                .clip(RoundedCornerShape(8.dp)),
        )
    } else {
        Surface(
            shape = RoundedCornerShape(8.dp),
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
    onQuickRule: () -> Unit,
) {
    val haptics = LocalHapticFeedback.current
    val statusDotColor = when {
        record.isFailed || record.isReject -> MaterialTheme.colorScheme.error
        record.active -> SurgePalette.amber
        else -> SurgePalette.green
    }
    val statusText = when {
        record.isFailed -> "失败"
        record.isReject -> "拒绝"
        record.active -> "活跃"
        else -> "已完成"
    }
    val duration = record.durationMs(nowMs)?.let(Formatters::formatElapsedMs)

    Row(
        modifier = Modifier
            .fillMaxWidth()
            .combinedClickable(
                onClick = onClick,
                onLongClick = {
                    haptics.longPress()
                    onQuickRule()
                },
            )
            .padding(start = 14.dp, end = 10.dp, top = 9.dp, bottom = 9.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        AppIconBadge(packageName = record.process, appInfoCache = appInfoCache, sizeDp = 32)
        Spacer(Modifier.width(12.dp))

        Column(modifier = Modifier.weight(1f)) {
            // Line 1: ● 状态 · ↓ download ↑ upload · policy
            Row(
                modifier = Modifier.fillMaxWidth(),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                Box(Modifier.size(7.dp).background(statusDotColor, CircleShape))
                Spacer(Modifier.width(4.dp))
                Text(
                    text = statusText,
                    fontSize = 11.sp,
                    lineHeight = 14.sp,
                    fontWeight = FontWeight.SemiBold,
                    color = statusDotColor,
                )
                Spacer(Modifier.width(6.dp))
                Text(
                    text = "↓${Formatters.formatBytes(record.download)} ↑${Formatters.formatBytes(record.upload)}",
                    fontSize = 11.sp,
                    lineHeight = 14.sp,
                    fontFamily = FontFamily.Monospace,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                    maxLines = 1,
                )
                Spacer(Modifier.width(6.dp))
                Text(
                    text = record.exitNode.ifBlank { "—" },
                    fontSize = 11.sp,
                    lineHeight = 14.sp,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                    modifier = Modifier.weight(1f),
                )
            }

            Spacer(Modifier.height(2.dp))

            // Line 2: Bold host:port
            Text(
                text = record.displayHost,
                fontSize = 15.5.sp,
                lineHeight = 20.sp,
                fontWeight = FontWeight.SemiBold,
                color = MaterialTheme.colorScheme.onSurface,
                maxLines = 2,
                overflow = TextOverflow.Ellipsis,
            )

            Spacer(Modifier.height(4.dp))

            // Line 3: Solid colored protocol pill + #id HH:mm:ss + duration + MITM/Fake-IP
            Row(
                modifier = Modifier.fillMaxWidth(),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(5.dp),
            ) {
                ProtocolSolidPill(record.displayProtocol)
                Text(
                    text = "#${record.id} ${Formatters.formatClock(record.beganMs)}" +
                        (duration?.let { " · $it" } ?: ""),
                    fontSize = 11.sp,
                    lineHeight = 14.sp,
                    fontFamily = FontFamily.Monospace,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                )
                if (record.mitm) {
                    MiniTag(text = "MITM", color = MaterialTheme.extraColors.violet)
                }
                if (record.isFakeIp) {
                    MiniTag(text = "Fake-IP", color = MaterialTheme.colorScheme.onSurfaceVariant)
                }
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
        SurgeChevron()
    }
}

@Composable
private fun ProtocolSolidPill(protocol: String) {
    val upper = protocol.uppercase()
    val (bg, fg) = when {
        "HTTPS" in upper -> Color(0xFFEAB308) to Color(0xFF1A1400)
        "QUIC" in upper -> Color(0xFFC084FC) to Color(0xFF19062A)
        "HTTP" in upper -> Color(0xFF60A5FA) to Color(0xFF031730)
        "TCP" in upper -> Color(0xFF2DD4BF) to Color(0xFF04221F)
        "UDP" in upper -> Color(0xFF818CF8) to Color(0xFF0B0E2E)
        else -> MaterialTheme.colorScheme.surfaceContainerHighest to MaterialTheme.colorScheme.onSurface
    }
    Box(
        modifier = Modifier
            .clip(RoundedCornerShape(4.dp))
            .background(bg)
            .padding(horizontal = 5.dp, vertical = 1.dp),
    ) {
        Text(
            text = upper,
            fontSize = 10.sp,
            lineHeight = 13.sp,
            fontWeight = FontWeight.Bold,
            color = fg,
            maxLines = 1,
        )
    }
}

@Composable
fun strategyColor(record: RequestRecord): Color =
    when {
        record.isFailed -> MaterialTheme.colorScheme.error
        record.isDirect -> MaterialTheme.colorScheme.secondary
        record.isReject -> MaterialTheme.colorScheme.tertiary
        else -> MaterialTheme.colorScheme.primary
    }
