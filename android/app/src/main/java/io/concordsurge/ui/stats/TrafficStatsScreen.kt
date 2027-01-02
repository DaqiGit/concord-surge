package io.concordsurge.ui.stats

import androidx.compose.foundation.Canvas
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.outlined.Apps
import androidx.compose.material.icons.outlined.BarChart
import androidx.compose.material.icons.outlined.DeleteSweep
import androidx.compose.material.icons.outlined.Hub
import androidx.compose.material.icons.outlined.Language
import androidx.compose.material.icons.outlined.Refresh
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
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
import androidx.compose.ui.geometry.CornerRadius
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalHapticFeedback
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import io.concordsurge.data.AppInfoCache
import io.concordsurge.shared.model.UsageDailyPoint
import io.concordsurge.shared.model.UsageDimension
import io.concordsurge.shared.model.UsageRange
import io.concordsurge.shared.model.UsageRankItem
import io.concordsurge.shared.model.UsageStatsReport
import io.concordsurge.ui.ChipRow
import io.concordsurge.ui.ConfirmDialog
import io.concordsurge.ui.EmptyState
import io.concordsurge.ui.Formatters
import io.concordsurge.ui.ListBottomPadding
import io.concordsurge.ui.SurgeCardSurface
import io.concordsurge.ui.SurgeCircleButton
import io.concordsurge.ui.SurgeFilterPill
import io.concordsurge.ui.SurgeIndentedDivider
import io.concordsurge.ui.SurgeInsetGroup
import io.concordsurge.ui.SurgePillSegments
import io.concordsurge.ui.SurgeSecondaryPage
import io.concordsurge.ui.theme.ConcordShapes
import io.concordsurge.ui.theme.SurgeAlpha
import io.concordsurge.ui.theme.SurgeHaptics.tick
import io.concordsurge.ui.theme.SurgeRadius
import io.concordsurge.ui.theme.SurgeSpacing
import io.concordsurge.ui.theme.extraColors
import java.time.LocalDate
import java.time.format.DateTimeFormatter

@Composable
fun TrafficStatsScreen(
    report: UsageStatsReport,
    selectedRange: UsageRange,
    loading: Boolean,
    appInfoCache: AppInfoCache,
    onBack: () -> Unit,
    onSelectRange: (UsageRange) -> Unit,
    onRefresh: () -> Unit,
    onClearStats: () -> Unit,
) {
    var dimension by rememberSaveable { mutableStateOf(UsageDimension.APP) }
    var confirmClear by remember { mutableStateOf(false) }
    var selectedDayEpoch by remember(report.days, report.generatedAtMs) { mutableStateOf<Long?>(null) }
    val haptics = LocalHapticFeedback.current

    val items = remember(report, dimension) {
        when (dimension) {
            UsageDimension.APP -> report.topApps
            UsageDimension.DOMAIN -> report.topDomains
            UsageDimension.NODE -> report.topNodes
        }
    }
    val maxItemBytes = remember(items) { items.maxOfOrNull { it.totalBytes }?.coerceAtLeast(1L) ?: 1L }

    SurgeSecondaryPage(
        title = "流量统计",
        subtitle = if (report.totalBytes > 0L) {
            "${selectedRange.label}共 ${Formatters.formatBytes(report.totalBytes)} · 保留最近 90 天"
        } else {
            "按应用、域名与节点持久统计 · 保留最近 90 天"
        },
        onBack = onBack,
        actions = {
            if (loading) {
                Box(
                    modifier = Modifier.size(40.dp),
                    contentAlignment = Alignment.Center,
                ) {
                    CircularProgressIndicator(
                        modifier = Modifier.size(16.dp),
                        strokeWidth = 2.dp,
                        color = MaterialTheme.colorScheme.primary,
                    )
                }
            } else {
                SurgeCircleButton(
                    icon = Icons.Outlined.Refresh,
                    contentDescription = "刷新流量统计",
                    onClick = {
                        haptics.tick()
                        onRefresh()
                    },
                )
            }
            Spacer(Modifier.width(4.dp))
            SurgeCircleButton(
                icon = Icons.Outlined.DeleteSweep,
                contentDescription = "清空流量统计",
                enabled = report.totalBytes > 0L || report.totalConnections > 0L,
                onClick = { confirmClear = true },
            )
        },
    ) { padding ->
        LazyColumn(
            modifier = Modifier
                .fillMaxSize()
                .padding(padding),
            contentPadding = PaddingValues(
                start = SurgeSpacing.md,
                end = SurgeSpacing.md,
                top = SurgeSpacing.xs,
                bottom = ListBottomPadding,
            ),
            verticalArrangement = Arrangement.spacedBy(SurgeSpacing.md),
        ) {
            // Top range segments: 今天 / 7 天 / 30 天
            item(key = "range") {
                SurgePillSegments(
                    options = UsageRange.entries,
                    selected = selectedRange,
                    label = { it.label },
                    onSelect = {
                        haptics.tick()
                        onSelectRange(it)
                    },
                )
            }

            if (!report.error.isNullOrBlank()) {
                item(key = "error") {
                    SurgeCardSurface(modifier = Modifier.fillMaxWidth()) {
                        Text(
                            text = report.error!!,
                            style = MaterialTheme.typography.bodySmall,
                            color = MaterialTheme.colorScheme.error,
                            modifier = Modifier.padding(SurgeSpacing.cardPadding),
                        )
                    }
                }
            }

            // Summary card
            item(key = "summary") {
                TrafficSummaryCard(report = report, rangeLabel = selectedRange.label)
            }

            // Daily trend chart (single shared scale, proxy=secondary, direct=extraColors.direct)
            if (report.daily.isNotEmpty()) {
                item(key = "trend") {
                    DailyTrafficChartCard(
                        daily = report.daily,
                        selectedDayEpoch = selectedDayEpoch,
                        onSelectDay = { day ->
                            haptics.tick()
                            selectedDayEpoch = if (selectedDayEpoch == day) null else day
                        },
                    )
                }
            }

            // Dimension filter pills (应用 / 域名 / 节点)
            item(key = "dimension_filter") {
                ChipRow {
                    UsageDimension.entries.forEach { d ->
                        SurgeFilterPill(
                            text = d.label,
                            selected = dimension == d,
                            onClick = {
                                haptics.tick()
                                dimension = d
                            },
                        )
                    }
                }
            }

            // Ranking list
            if (items.isEmpty()) {
                item(key = "empty") {
                    EmptyState(
                        title = "暂无${selectedRange.label}流量记录",
                        summary = "开启代理或本地代理后，核心会定时持久化流量统计",
                        icon = Icons.Outlined.BarChart,
                    )
                }
            } else {
                item(key = "ranking") {
                    SurgeInsetGroup(title = "${dimension.label}排行 (${items.size})") {
                        items.forEachIndexed { idx, item ->
                            UsageRankRow(
                                dimension = dimension,
                                item = item,
                                maxBytes = maxItemBytes,
                                appInfoCache = appInfoCache,
                                last = idx == items.lastIndex,
                            )
                        }
                    }
                }
            }
        }
    }

    if (confirmClear) {
        ConfirmDialog(
            title = "清空历史流量统计？",
            text = "将永久删除本地保存的全部每日流量统计（最多 90 天），此操作不可撤销。",
            confirm = "清空",
            onDismiss = { confirmClear = false },
            onConfirm = {
                confirmClear = false
                onClearStats()
            },
        )
    }
}

@Composable
private fun TrafficSummaryCard(
    report: UsageStatsReport,
    rangeLabel: String,
) {
    val total = report.totalBytes
    val proxyColor = MaterialTheme.colorScheme.secondary
    val directColor = MaterialTheme.extraColors.direct
    val trackColor = MaterialTheme.colorScheme.surfaceContainerHighest

    SurgeCardSurface(modifier = Modifier.fillMaxWidth()) {
        Column(
            modifier = Modifier
                .fillMaxWidth()
                .padding(SurgeSpacing.cardPadding),
            verticalArrangement = Arrangement.spacedBy(SurgeSpacing.sm),
        ) {
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.SpaceBetween,
                verticalAlignment = Alignment.Bottom,
            ) {
                Column(verticalArrangement = Arrangement.spacedBy(2.dp)) {
                    Text(
                        text = "${rangeLabel}总流量",
                        style = MaterialTheme.typography.labelMedium,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                    Text(
                        text = Formatters.formatBytes(total),
                        style = MaterialTheme.typography.headlineMedium,
                        color = MaterialTheme.colorScheme.onSurface,
                    )
                }
                Column(horizontalAlignment = Alignment.End, verticalArrangement = Arrangement.spacedBy(2.dp)) {
                    Text(
                        text = "↑ ${Formatters.formatBytes(report.totalUpBytes)}",
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                    Text(
                        text = "↓ ${Formatters.formatBytes(report.totalDownBytes)}",
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                }
            }

            // Single proportional bar: proxy (secondary) + 2dp gap + direct (extraColors.direct)
            RatioBar(
                proxyBytes = report.proxyBytes,
                directBytes = report.directBytes,
                proxyColor = proxyColor,
                directColor = directColor,
                trackColor = trackColor,
                modifier = Modifier
                    .fillMaxWidth()
                    .height(8.dp),
            )

            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.SpaceBetween,
                verticalAlignment = Alignment.CenterVertically,
            ) {
                Row(
                    horizontalArrangement = Arrangement.spacedBy(14.dp),
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    LegendDot(
                        color = proxyColor,
                        label = "代理 ${Formatters.formatBytes(report.proxyBytes)}",
                    )
                    LegendDot(
                        color = directColor,
                        label = "直连 ${Formatters.formatBytes(report.directBytes)}",
                    )
                }
                if (report.totalConnections > 0L) {
                    Text(
                        text = "${formatCompactCount(report.totalConnections)} 次连接",
                        style = MaterialTheme.typography.labelSmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                }
            }
        }
    }
}

@Composable
private fun DailyTrafficChartCard(
    daily: List<UsageDailyPoint>,
    selectedDayEpoch: Long?,
    onSelectDay: (Long) -> Unit,
) {
    val proxyColor = MaterialTheme.colorScheme.secondary
    val directColor = MaterialTheme.extraColors.direct
    val trackColor = MaterialTheme.colorScheme.surfaceContainerHighest
    val highlightColor = MaterialTheme.colorScheme.primary.copy(alpha = SurgeAlpha.Subtle)

    // Single shared scale across all bars (DESIGN.md §3)
    val maxDayBytes = remember(daily) {
        daily.maxOfOrNull { it.totalBytes }?.coerceAtLeast(1L) ?: 1L
    }
    val hasData = remember(daily) { daily.any { it.totalBytes > 0L } }
    val selectedPoint = remember(daily, selectedDayEpoch) {
        daily.firstOrNull { it.dayEpoch == selectedDayEpoch }
    }

    SurgeCardSurface(modifier = Modifier.fillMaxWidth()) {
        Column(
            modifier = Modifier
                .fillMaxWidth()
                .padding(SurgeSpacing.cardPadding),
            verticalArrangement = Arrangement.spacedBy(SurgeSpacing.sm),
        ) {
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.SpaceBetween,
                verticalAlignment = Alignment.CenterVertically,
            ) {
                Text(
                    text = "每日流量趋势",
                    style = MaterialTheme.typography.titleSmall,
                    color = MaterialTheme.colorScheme.onSurface,
                )
                Text(
                    text = if (hasData) "峰值 ${Formatters.formatBytes(maxDayBytes)}" else "无数据",
                    style = MaterialTheme.typography.labelSmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
            }

            // Bars row
            val barSpacing = if (daily.size > 14) 3.dp else 6.dp
            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .height(124.dp),
                horizontalArrangement = Arrangement.spacedBy(barSpacing),
                verticalAlignment = Alignment.Bottom,
            ) {
                daily.forEach { point ->
                    val isSelected = point.dayEpoch == selectedDayEpoch
                    Box(
                        modifier = Modifier
                            .weight(1f)
                            .fillMaxHeight()
                            .clip(RoundedCornerShape(SurgeRadius.tag))
                            .background(if (isSelected) highlightColor else Color.Transparent)
                            .clickable { onSelectDay(point.dayEpoch) }
                            .padding(horizontal = if (daily.size > 14) 0.5.dp else 2.dp, vertical = 4.dp),
                        contentAlignment = Alignment.BottomCenter,
                    ) {
                        Canvas(modifier = Modifier.fillMaxSize()) {
                            val w = size.width
                            val h = size.height
                            val corner = CornerRadius(w.coerceAtMost(8f) / 2f)
                            // Neutral baseline track when day has zero bytes
                            if (point.totalBytes <= 0L) {
                                val stubH = 3.dp.toPx().coerceAtMost(h)
                                drawRoundRect(
                                    color = trackColor,
                                    topLeft = Offset(0f, h - stubH),
                                    size = Size(w, stubH),
                                    cornerRadius = corner,
                                )
                            } else {
                                val totalRatio = (point.totalBytes.toFloat() / maxDayBytes.toFloat()).coerceIn(0.04f, 1f)
                                val totalBarH = (h * totalRatio).coerceAtLeast(4.dp.toPx())
                                val gapPx = if (point.proxyBytes > 0L && point.directBytes > 0L) 2.dp.toPx() else 0f
                                val availH = (totalBarH - gapPx).coerceAtLeast(2f)
                                val proxyFrac = point.proxyBytes.toFloat() / point.totalBytes.toFloat()
                                val proxyH = if (point.proxyBytes > 0L) (availH * proxyFrac).coerceAtLeast(2.dp.toPx()) else 0f
                                val directH = if (point.directBytes > 0L) (availH - proxyH).coerceAtLeast(2.dp.toPx()) else 0f

                                // Bottom: proxy (secondary)
                                if (proxyH > 0f) {
                                    drawRoundRect(
                                        color = proxyColor,
                                        topLeft = Offset(0f, h - proxyH),
                                        size = Size(w, proxyH),
                                        cornerRadius = corner,
                                    )
                                }
                                // Top: direct (extraColors.direct)
                                if (directH > 0f) {
                                    val directBottom = h - proxyH - gapPx
                                    drawRoundRect(
                                        color = directColor,
                                        topLeft = Offset(0f, (directBottom - directH).coerceAtLeast(0f)),
                                        size = Size(w, directH),
                                        cornerRadius = corner,
                                    )
                                }
                            }
                        }
                    }
                }
            }

            // Axis labels (first / middle / last for dense ranges, or all labels for <= 7 days)
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.SpaceBetween,
            ) {
                if (daily.size == 1) {
                    Text(
                        text = formatDayLabel(daily.first().dayEpoch),
                        style = MaterialTheme.typography.labelSmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                } else if (daily.size <= 7) {
                    daily.forEach { pt ->
                        Text(
                            text = formatDayLabel(pt.dayEpoch),
                            style = MaterialTheme.typography.labelSmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                        )
                    }
                } else {
                    Text(
                        text = formatDayLabel(daily.first().dayEpoch),
                        style = MaterialTheme.typography.labelSmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                    Text(
                        text = formatDayLabel(daily[daily.size / 2].dayEpoch),
                        style = MaterialTheme.typography.labelSmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                    Text(
                        text = formatDayLabel(daily.last().dayEpoch),
                        style = MaterialTheme.typography.labelSmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                }
            }

            // Tapped day detail bar
            if (selectedPoint != null) {
                Row(
                    modifier = Modifier
                        .fillMaxWidth()
                        .clip(ConcordShapes.tile)
                        .background(MaterialTheme.colorScheme.surfaceContainerHigh)
                        .padding(horizontal = 12.dp, vertical = 8.dp),
                    horizontalArrangement = Arrangement.SpaceBetween,
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    Text(
                        text = formatFullDayLabel(selectedPoint.dayEpoch),
                        style = MaterialTheme.typography.labelMedium,
                        color = MaterialTheme.colorScheme.onSurface,
                    )
                    Text(
                        text = "总 ${Formatters.formatBytes(selectedPoint.totalBytes)} · 代理 ${Formatters.formatBytes(selectedPoint.proxyBytes)} · 直连 ${Formatters.formatBytes(selectedPoint.directBytes)}",
                        style = MaterialTheme.typography.labelSmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis,
                    )
                }
            }
        }
    }
}

@Composable
private fun UsageRankRow(
    dimension: UsageDimension,
    item: UsageRankItem,
    maxBytes: Long,
    appInfoCache: AppInfoCache,
    last: Boolean,
) {
    val isApp = dimension == UsageDimension.APP
    var visual by remember(isApp, item.key) {
        mutableStateOf(if (isApp && item.key.isNotBlank()) appInfoCache.getCached(item.key) else null)
    }
    LaunchedEffect(isApp, item.key) {
        if (isApp && item.key.isNotBlank() && visual == null) {
            visual = appInfoCache.load(item.key)
        }
    }

    val title = when (dimension) {
        UsageDimension.APP -> when {
            item.key.isBlank() -> "系统 / 未识别应用"
            visual != null -> visual!!.label
            else -> item.key
        }
        UsageDimension.DOMAIN -> item.key.ifBlank { "未归类域名" }
        UsageDimension.NODE -> item.key.ifBlank { "未知节点" }
    }
    val subKey = if (isApp && item.key.isNotBlank() && visual != null && visual!!.label != item.key) {
        item.key
    } else {
        null
    }

    val proxyColor = MaterialTheme.colorScheme.secondary
    val directColor = MaterialTheme.extraColors.direct
    val trackColor = MaterialTheme.colorScheme.surfaceContainerHighest
    val fraction = (item.totalBytes.toFloat() / maxBytes.toFloat()).coerceIn(0f, 1f)

    Column(modifier = Modifier.fillMaxWidth()) {
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .padding(horizontal = 16.dp, vertical = 12.dp),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(12.dp),
        ) {
            if (isApp) {
                val icon = visual?.icon
                if (icon != null) {
                    Image(
                        bitmap = icon,
                        contentDescription = null,
                        modifier = Modifier
                            .size(34.dp)
                            .clip(RoundedCornerShape(SurgeRadius.icon)),
                    )
                } else {
                    Box(
                        modifier = Modifier
                            .size(34.dp)
                            .clip(RoundedCornerShape(SurgeRadius.icon))
                            .background(MaterialTheme.colorScheme.surfaceContainerHigh),
                        contentAlignment = Alignment.Center,
                    ) {
                        Icon(
                            imageVector = Icons.Outlined.Apps,
                            contentDescription = null,
                            tint = MaterialTheme.colorScheme.onSurfaceVariant,
                            modifier = Modifier.size(18.dp),
                        )
                    }
                }
            } else {
                Icon(
                    imageVector = if (dimension == UsageDimension.DOMAIN) Icons.Outlined.Language else Icons.Outlined.Hub,
                    contentDescription = null,
                    tint = MaterialTheme.colorScheme.onSurfaceVariant,
                    modifier = Modifier.size(22.dp),
                )
            }

            Column(modifier = Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(4.dp)) {
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.SpaceBetween,
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    Text(
                        text = title,
                        style = MaterialTheme.typography.bodyMedium,
                        fontWeight = FontWeight.Medium,
                        color = MaterialTheme.colorScheme.onSurface,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis,
                        modifier = Modifier.weight(1f).padding(end = 8.dp),
                    )
                    Text(
                        text = Formatters.formatBytes(item.totalBytes),
                        style = MaterialTheme.typography.titleSmall,
                        fontWeight = FontWeight.SemiBold,
                        color = MaterialTheme.colorScheme.onSurface,
                    )
                }

                if (subKey != null) {
                    Text(
                        text = subKey,
                        style = MaterialTheme.typography.labelSmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis,
                    )
                }

                // Proportional bar sharing the top item's scale
                Box(
                    modifier = Modifier
                        .fillMaxWidth()
                        .height(4.dp)
                        .clip(CircleShape)
                        .background(trackColor),
                ) {
                    if (fraction > 0f) {
                        RatioBar(
                            proxyBytes = item.proxyBytes,
                            directBytes = item.directBytes,
                            proxyColor = proxyColor,
                            directColor = directColor,
                            trackColor = Color.Transparent,
                            modifier = Modifier
                                .fillMaxWidth(fraction.coerceAtLeast(0.02f))
                                .fillMaxHeight(),
                        )
                    }
                }

                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.SpaceBetween,
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    Text(
                        text = "↑ ${Formatters.formatBytes(item.upBytes)} · ↓ ${Formatters.formatBytes(item.downBytes)}",
                        style = MaterialTheme.typography.labelSmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                    if (item.connections > 0L) {
                        Text(
                            text = "${formatCompactCount(item.connections)} 次连接",
                            style = MaterialTheme.typography.labelSmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                        )
                    }
                }
            }
        }
        if (!last) {
            SurgeIndentedDivider(start = if (isApp) 62.dp else 50.dp, end = 16.dp)
        }
    }
}

@Composable
private fun RatioBar(
    proxyBytes: Long,
    directBytes: Long,
    proxyColor: Color,
    directColor: Color,
    trackColor: Color,
    modifier: Modifier = Modifier,
) {
    Canvas(modifier = modifier.clip(CircleShape)) {
        val w = size.width
        val h = size.height
        val corner = CornerRadius(h / 2f)
        if (trackColor != Color.Transparent) {
            drawRoundRect(color = trackColor, size = Size(w, h), cornerRadius = corner)
        }
        val total = proxyBytes + directBytes
        if (total <= 0L) return@Canvas
        val gap = if (proxyBytes > 0L && directBytes > 0L) 2.dp.toPx() else 0f
        val avail = (w - gap).coerceAtLeast(0f)
        val proxyW = if (proxyBytes > 0L) (avail * (proxyBytes.toFloat() / total.toFloat())).coerceAtLeast(2.dp.toPx()) else 0f
        val directW = if (directBytes > 0L) (avail - proxyW).coerceAtLeast(0f) else 0f
        if (proxyW > 0f) {
            drawRoundRect(
                color = proxyColor,
                topLeft = Offset.Zero,
                size = Size(proxyW.coerceAtMost(w), h),
                cornerRadius = corner,
            )
        }
        if (directW > 0f) {
            val startX = (proxyW + gap).coerceAtMost(w)
            drawRoundRect(
                color = directColor,
                topLeft = Offset(startX, 0f),
                size = Size((w - startX).coerceAtLeast(0f), h),
                cornerRadius = corner,
            )
        }
    }
}

@Composable
private fun LegendDot(color: Color, label: String) {
    Row(
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(5.dp),
    ) {
        Box(
            modifier = Modifier
                .size(7.dp)
                .clip(CircleShape)
                .background(color),
        )
        Text(
            text = label,
            style = MaterialTheme.typography.labelSmall,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
        )
    }
}

private val SHORT_DAY_FMT: DateTimeFormatter = DateTimeFormatter.ofPattern("M/d")
private val FULL_DAY_FMT: DateTimeFormatter = DateTimeFormatter.ofPattern("yyyy-MM-dd")

private fun formatDayLabel(dayEpoch: Long): String =
    runCatching { LocalDate.ofEpochDay(dayEpoch).format(SHORT_DAY_FMT) }.getOrDefault("--")

private fun formatFullDayLabel(dayEpoch: Long): String =
    runCatching { LocalDate.ofEpochDay(dayEpoch).format(FULL_DAY_FMT) }.getOrDefault("--")
