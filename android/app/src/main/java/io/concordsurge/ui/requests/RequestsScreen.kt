package io.concordsurge.ui.requests

import androidx.compose.foundation.Image
import androidx.compose.foundation.clickable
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
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.outlined.Apps
import androidx.compose.material.icons.outlined.DeleteSweep
import androidx.compose.material.icons.outlined.Pause
import androidx.compose.material.icons.outlined.PlayArrow
import androidx.compose.material.icons.outlined.SearchOff
import androidx.compose.material.icons.outlined.SwapVert
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import io.concordsurge.data.AppInfoCache
import io.concordsurge.shared.model.RequestFilterMode
import io.concordsurge.shared.model.RequestRecord
import io.concordsurge.ui.ChipRow
import io.concordsurge.ui.EmptyState
import io.concordsurge.ui.Formatters
import io.concordsurge.ui.MainUiState
import io.concordsurge.ui.MiniTag
import io.concordsurge.ui.SurgeCircleActionButton
import io.concordsurge.ui.SurgeFilterPill
import io.concordsurge.ui.SurgeIndentedDivider
import io.concordsurge.ui.SurgeInsetShape
import io.concordsurge.ui.SurgePageHeader
import io.concordsurge.ui.SurgePillButton
import io.concordsurge.ui.SurgeSearchBar
import io.concordsurge.ui.SurgeTabBottomPadding
import io.concordsurge.ui.SurgeTabPage
import io.concordsurge.ui.rememberNewestFirstListState
import io.concordsurge.ui.surgeGroupedRow
import io.concordsurge.ui.theme.ConcordShapes
import io.concordsurge.ui.theme.extraColors

@Composable
fun RequestsScreen(
    state: MainUiState,
    appInfoCache: AppInfoCache,
    onQueryChange: (String) -> Unit,
    onFilterModeChange: (RequestFilterMode) -> Unit,
    onTogglePause: () -> Unit,
    onClearHistory: () -> Unit,
    onSelectRequest: (RequestRecord) -> Unit,
) {
    val displayedItems = if (state.requestsPaused) {
        state.pausedRequestSnapshot
    } else {
        state.requestsPage.items
    }

    SurgeTabPage {
        Column(modifier = Modifier.fillMaxSize()) {
            SurgePageHeader(title = "请求") {
                SurgeCircleActionButton(
                    icon = if (state.requestsPaused) Icons.Outlined.PlayArrow else Icons.Outlined.Pause,
                    contentDescription = if (state.requestsPaused) "恢复滚动" else "暂停滚动",
                    onClick = onTogglePause,
                    tint = if (state.requestsPaused) MaterialTheme.colorScheme.tertiary else MaterialTheme.colorScheme.onSurface,
                )
                SurgeCircleActionButton(Icons.Outlined.DeleteSweep, "清空历史", onClearHistory)
            }
            SurgeSearchBar(
                query = state.requestQuery,
                placeholder = "搜索域名、应用或策略",
                modifier = Modifier.padding(horizontal = 16.dp),
                onChange = onQueryChange,
            )
            ChipRow(Modifier.padding(vertical = 2.dp)) {
                RequestFilterMode.entries.forEach { mode ->
                    val active = state.requestsPage.activeCount
                    SurgeFilterPill(
                        text = if (mode == RequestFilterMode.ACTIVE && active > 0) "${mode.label} $active" else mode.label,
                        selected = state.requestFilterMode == mode,
                        onClick = { onFilterModeChange(mode) },
                    )
                }
            }

            // Pause indicator banner
            if (state.requestsPaused) {
                Surface(
                    onClick = onTogglePause,
                    color = MaterialTheme.colorScheme.tertiary.copy(alpha = 0.16f),
                    modifier = Modifier
                        .fillMaxWidth()
                        .padding(horizontal = 16.dp, vertical = 4.dp),
                    shape = SurgeInsetShape,
                ) {
                    Row(
                        modifier = Modifier.padding(horizontal = 14.dp, vertical = 10.dp),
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

            Spacer(Modifier.height(4.dp))

            val filtered = state.requestQuery.isNotBlank() || state.requestFilterMode != RequestFilterMode.ALL
            if (displayedItems.isEmpty()) {
                Box(Modifier.padding(bottom = SurgeTabBottomPadding)) {
                    if (filtered) EmptyState(
                        title = "暂无匹配请求",
                        summary = "换一个搜索词或筛选条件",
                        icon = Icons.Outlined.SearchOff,
                        action = {
                            SurgePillButton("清除筛选", onClick = {
                                onQueryChange("")
                                onFilterModeChange(RequestFilterMode.ALL)
                            })
                        },
                    ) else EmptyState(
                        title = "暂无请求记录",
                        summary = "启动代理或打开本地代理端口后显示",
                        icon = Icons.Outlined.SwapVert,
                    )
                }
            } else {
                LazyColumn(
                    state = rememberNewestFirstListState(displayedItems.first().id),
                    modifier = Modifier.fillMaxSize(),
                    contentPadding = PaddingValues(start = 16.dp, end = 16.dp, bottom = SurgeTabBottomPadding),
                ) {
                    itemsIndexed(displayedItems, key = { _, it -> it.id }) { index, record ->
                        Column(Modifier.surgeGroupedRow(index, displayedItems.size)) {
                            CompactRequestRow(
                                record = record,
                                appInfoCache = appInfoCache,
                                onClick = { onSelectRequest(record) },
                            )
                            if (index < displayedItems.lastIndex) SurgeIndentedDivider(start = 60.dp)
                        }
                    }
                }
            }
        }
    }
}

@Composable
fun AppIconBadge(
    packageName: String?,
    appInfoCache: AppInfoCache,
    sizeDp: Int = 34,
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
                .clip(ConcordShapes.tile),
        )
    } else {
        Surface(
            shape = ConcordShapes.tile,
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

@Composable
private fun CompactRequestRow(
    record: RequestRecord,
    appInfoCache: AppInfoCache,
    onClick: () -> Unit,
) {
    val accentColor = strategyColor(record)
    val nowMs = remember(record.id, record.active, record.upload, record.download) {
        System.currentTimeMillis()
    }
    val statusRightText = when {
        record.isFailed || record.isReject && !record.active -> record.statusLabel
        else -> record.durationMs(nowMs)?.let(Formatters::formatElapsedMs) ?: record.statusLabel
    }

    Row(
        modifier = Modifier
            .fillMaxWidth()
            .clickable(onClick = onClick)
            .padding(vertical = 11.dp, horizontal = 14.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        AppIconBadge(packageName = record.process, appInfoCache = appInfoCache, sizeDp = 34)
        Spacer(Modifier.width(12.dp))

        Column(modifier = Modifier.weight(1f)) {
            // Top row: Host + MITM/Fake-IP badges + Status/Duration
            Row(
                modifier = Modifier.fillMaxWidth(),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                if (record.active) {
                    Surface(
                        shape = CircleShape,
                        color = accentColor,
                        modifier = Modifier.size(7.dp),
                    ) {}
                    Spacer(Modifier.width(5.dp))
                }
                Text(
                    text = record.displayHost,
                    style = MaterialTheme.typography.bodyMedium,
                    fontWeight = FontWeight.Medium,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                    modifier = Modifier.weight(1f),
                )
                if (record.mitm) {
                    Spacer(Modifier.width(4.dp))
                    MiniTag(text = "MITM", color = MaterialTheme.extraColors.violet)
                }
                if (record.isFakeIp) {
                    Spacer(Modifier.width(4.dp))
                    MiniTag(text = "Fake-IP", color = MaterialTheme.colorScheme.onSurfaceVariant)
                }
                Spacer(Modifier.width(6.dp))
                Text(
                    text = statusRightText,
                    style = MaterialTheme.typography.labelSmall,
                    fontFamily = FontFamily.Monospace,
                    fontWeight = if (record.isFailed || record.active) FontWeight.SemiBold else FontWeight.Normal,
                    color = when {
                        record.isFailed -> MaterialTheme.colorScheme.error
                        record.active -> accentColor
                        else -> MaterialTheme.colorScheme.onSurfaceVariant
                    },
                )
            }

            Spacer(Modifier.height(3.dp))

            // Bottom row: Exit Strategy + Protocol + Total Traffic & HH:mm:ss
            Row(
                modifier = Modifier.fillMaxWidth(),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                Row(modifier = Modifier.weight(1f), verticalAlignment = Alignment.CenterVertically) {
                    Text(
                        text = record.exitNode.ifBlank { "—" },
                        style = MaterialTheme.typography.labelSmall,
                        color = accentColor,
                        fontWeight = FontWeight.Medium,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis,
                        modifier = Modifier.weight(1f, fill = false),
                    )
                    Spacer(Modifier.width(6.dp))
                    Text(
                        text = record.displayProtocol,
                        style = MaterialTheme.typography.labelSmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                }
                Spacer(Modifier.width(6.dp))
                Text(
                    text = "${Formatters.formatBytes(record.totalTrafficBytes)} · ${Formatters.formatClock(record.beganMs)}",
                    style = MaterialTheme.typography.labelSmall,
                    fontFamily = FontFamily.Monospace,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
            }
        }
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
