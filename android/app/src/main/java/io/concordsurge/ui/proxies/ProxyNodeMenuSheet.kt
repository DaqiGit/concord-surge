package io.concordsurge.ui.proxies

import androidx.compose.animation.core.Animatable
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.outlined.CheckCircle
import androidx.compose.material.icons.outlined.ContentCopy
import androidx.compose.material.icons.outlined.ErrorOutline
import androidx.compose.material.icons.outlined.Refresh
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.Immutable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.drawBehind
import androidx.compose.ui.geometry.CornerRadius
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.platform.LocalHapticFeedback
import androidx.compose.ui.platform.LocalView
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.compose.ui.window.Dialog
import androidx.compose.ui.window.DialogProperties
import androidx.compose.ui.window.DialogWindowProvider
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.compose.LocalLifecycleOwner
import androidx.lifecycle.repeatOnLifecycle
import io.concordsurge.data.ProxyConfigLineFormatter
import io.concordsurge.data.ProxyDnsLookupResult
import io.concordsurge.data.ProxyHttpProbeResult
import io.concordsurge.data.ProxyOutboundIpResult
import io.concordsurge.data.ServiceProbeItem
import io.concordsurge.data.ServiceProbeResult
import io.concordsurge.shared.model.PolicyHitItem
import io.concordsurge.shared.model.ProxyGroupItem
import io.concordsurge.shared.model.ProxyNodeItem
import io.concordsurge.ui.ConcordSheet
import io.concordsurge.ui.Formatters
import io.concordsurge.ui.MiniTag
import io.concordsurge.ui.SurgeFilterPill
import io.concordsurge.ui.SurgePillButton
import io.concordsurge.ui.SurgeTextField
import io.concordsurge.ui.pressScale
import io.concordsurge.ui.theme.ConcordShapes
import io.concordsurge.ui.theme.LocalReducedMotion
import io.concordsurge.ui.theme.SurgeAlpha
import io.concordsurge.ui.theme.SurgeHaptics.tick
import io.concordsurge.ui.theme.SurgeMotion
import io.concordsurge.ui.theme.SurgeRadius
import io.concordsurge.ui.theme.extraColors
import io.concordsurge.ui.theme.surgeCardMaterial
import io.concordsurge.ui.theme.surgeSpecularRim
import io.concordsurge.ui.theme.telemetryColors
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch

/**
 * Target descriptor passed into [ProxyNodeActionDialog] and [ProxyDiagnosticsSheet].
 */
data class ProxyInspectTarget(
    val name: String,
    val testUrl: String = "",
)

/** Semantic tier for a `probe.services` unlock status string. */
internal enum class ServiceUnlockTier {
    UNLOCKED,
    PARTIAL,
    BLOCKED,
    UNKNOWN,
}

/** Classifies a raw `probe.services` status string into a Tide 2.0 semantic unlock tier. */
internal fun classifyServiceUnlockStatus(status: String): ServiceUnlockTier {
    val norm = status.trim().lowercase()
    if (norm.isEmpty()) return ServiceUnlockTier.UNKNOWN
    return when {
        norm in setOf("yes", "unlocked", "available", "ok", "full", "supported") ->
            ServiceUnlockTier.UNLOCKED
        norm in setOf("originals", "original", "originals-only", "partial", "limited", "app", "web", "app-only", "web-only", "dns") ||
            "original" in norm || "partial" in norm || "only" in norm ->
            ServiceUnlockTier.PARTIAL
        norm in setOf("no", "blocked", "denied", "failed", "error", "timeout", "unavailable", "banned", "unsupported", "not-available", "region-blocked") ||
            "block" in norm || "fail" in norm || "timeout" in norm || "error" in norm || "denied" in norm ->
            ServiceUnlockTier.BLOCKED
        else -> ServiceUnlockTier.UNKNOWN
    }
}

/** Concise human-readable Chinese label for a `probe.services` status string. */
internal fun serviceUnlockLabel(status: String): String {
    val raw = status.trim()
    val norm = raw.lowercase()
    return when (classifyServiceUnlockStatus(norm)) {
        ServiceUnlockTier.UNLOCKED -> "已解锁"
        ServiceUnlockTier.PARTIAL -> when {
            "original" in norm -> "仅自制剧"
            "app" in norm -> "仅 App"
            "web" in norm -> "仅网页"
            else -> "部分支持"
        }
        ServiceUnlockTier.BLOCKED -> when {
            "timeout" in norm -> "超时"
            "fail" in norm || "error" in norm -> "检测失败"
            else -> "不支持"
        }
        ServiceUnlockTier.UNKNOWN -> raw.ifBlank { "未知" }
    }
}

/** Precomputed 5-sample RTT jitter summary for [RttJitterSparkline]. */
@Immutable
internal data class RttJitterSummary(
    val samples: List<Int>,
    val minMs: Int?,
    val maxMs: Int?,
    val jitterMs: Int?,
    val failCount: Int,
    val barFractions: List<Float>,
)

/** Computes min/max/jitter and normalized sparkline bar fractions over up to [maxSamples] recent RTT samples. */
internal fun summarizeRttJitter(
    samples: List<Int>,
    maxSamples: Int = 5,
    minScaleMs: Int = 150,
    maxScaleMs: Int = 600,
): RttJitterSummary {
    val recent = samples.takeLast(maxSamples.coerceAtLeast(1))
    if (recent.isEmpty()) {
        return RttJitterSummary(
            samples = emptyList(),
            minMs = null,
            maxMs = null,
            jitterMs = null,
            failCount = 0,
            barFractions = emptyList(),
        )
    }
    var minPos = Int.MAX_VALUE
    var maxPos = Int.MIN_VALUE
    var posCount = 0
    var failCount = 0
    for (s in recent) {
        if (s > 0) {
            if (s < minPos) minPos = s
            if (s > maxPos) maxPos = s
            posCount++
        } else {
            failCount++
        }
    }
    val minMs = if (posCount > 0) minPos else null
    val maxMs = if (posCount > 0) maxPos else null
    val jitterMs = when {
        posCount >= 2 -> maxPos - minPos
        posCount == 1 -> 0
        else -> null
    }
    val safeMin = minScaleMs.coerceAtLeast(1)
    val safeMax = maxScaleMs.coerceAtLeast(safeMin)
    val scaleMs = (maxMs ?: safeMin).coerceIn(safeMin, safeMax).toFloat()
    val fractions = recent.map { s ->
        if (s <= 0) 1f else (s.toFloat() / scaleMs).coerceIn(0.16f, 1f)
    }
    return RttJitterSummary(
        samples = recent,
        minMs = minMs,
        maxMs = maxMs,
        jitterMs = jitterMs,
        failCount = failCount,
        barFractions = fractions,
    )
}

/**
 * Tide 2.0 floating proxy node context popover:
 * - Inset telemetry card with node title, semantic RTT pill, protocol subtitle, Total / Up / Down
 *   bytes, aligned Peak Up / Peak Down speeds, and a 5-sample RTT jitter sparkline.
 * - Lifecycle-gated 1 s stats polling (`repeatOnLifecycle(STARTED)`) and pure draw-phase scrim /
 *   scale animation (zero composition reads of `progress.value`, zero per-frame `setDimAmount` IPC).
 */
@Composable
fun ProxyNodeActionDialog(
    name: String,
    node: ProxyNodeItem?,
    group: ProxyGroupItem?,
    stats: PolicyHitItem?,
    delayMs: Int?,
    testing: Boolean,
    yamlEditable: Boolean,
    onRefreshStats: () -> Unit,
    onDismiss: () -> Unit,
    onEditNode: (() -> Unit)?,
    onEditGroup: (() -> Unit)?,
    onDuplicateNode: (() -> Unit)?,
    onCopyConfigLine: (() -> Unit)?,
    onCopyShareLink: (() -> Unit)?,
    onDeleteNode: (() -> Unit)?,
    onTestDelay: () -> Unit,
    onOpenDiagnostics: () -> Unit,
    rttHistory: List<Int> = emptyList(),
) {
    val haptics = LocalHapticFeedback.current
    val lifecycleOwner = LocalLifecycleOwner.current
    val latestRefreshStats by rememberUpdatedState(onRefreshStats)
    val extras = MaterialTheme.extraColors
    val reducedMotion = LocalReducedMotion.current

    // Poll live traffic & peak speeds ONLY while the Activity is STARTED (zero background IPC leak).
    LaunchedEffect(name, lifecycleOwner) {
        lifecycleOwner.lifecycle.repeatOnLifecycle(Lifecycle.State.STARTED) {
            while (true) {
                latestRefreshStats()
                delay(1_000L)
            }
        }
    }

    // Materialize smoothly from real bounds (scale 0.94 -> 1.0, critically damped, zero bounce).
    val progress = remember { Animatable(if (reducedMotion) 1f else 0f) }
    LaunchedEffect(reducedMotion) {
        if (reducedMotion) {
            progress.snapTo(1f)
        } else {
            progress.animateTo(
                targetValue = 1f,
                animationSpec = SurgeMotion.ContainerCollapseSpring,
            )
        }
    }

    val innerBg = MaterialTheme.colorScheme.surfaceContainerHigh
    val dividerColor = extras.separator
    val outerShape = ConcordShapes.card
    val innerShape = ConcordShapes.tile
    val maxScrimAlpha = extras.scrimAlpha

    val protocolText = remember(node, group, name) { surgeProtocolLabel(node, group, name) }
    val providerTag = node?.provider?.takeIf { it.isNotBlank() }
    val jitterSummary = remember(rttHistory) { summarizeRttJitter(rttHistory) }
    val canEditNode = node != null && node.editable && yamlEditable && onEditNode != null
    val canEditGroup = node == null && group != null && yamlEditable && onEditGroup != null
    val canDuplicate = node != null && node.editable && yamlEditable && onDuplicateNode != null
    val canCopyConfig = node != null && onCopyConfigLine != null
    val canCopyLink = node != null && onCopyShareLink != null
    val canDelete = node != null && node.editable && yamlEditable && onDeleteNode != null
    val hasPrimarySection = canEditNode || canEditGroup || canDuplicate || canCopyConfig || canCopyLink || canDelete

    Dialog(
        onDismissRequest = onDismiss,
        properties = DialogProperties(
            dismissOnBackPress = true,
            dismissOnClickOutside = true,
            usePlatformDefaultWidth = false,
            decorFitsSystemWindows = false,
        ),
    ) {
        // Clear platform dim ONCE on attach; draw the animated scrim strictly in `drawBehind`
        // so opening the popover triggers zero recompositions and zero per-frame WindowManager IPC.
        val view = LocalView.current
        DisposableEffect(view) {
            (view.parent as? DialogWindowProvider)?.window?.setDimAmount(0f)
            onDispose {}
        }
        Box(
            modifier = Modifier
                .fillMaxSize()
                .drawBehind {
                    val alpha = (maxScrimAlpha * progress.value.coerceIn(0f, 1f)).coerceIn(0f, maxScrimAlpha)
                    if (alpha > 0.001f) {
                        drawRect(Color.Black.copy(alpha = alpha))
                    }
                }
                .clickable(
                    interactionSource = remember { MutableInteractionSource() },
                    indication = null,
                    onClick = onDismiss,
                )
                .padding(horizontal = 24.dp, vertical = 32.dp),
            contentAlignment = Alignment.Center,
        ) {
            Column(
                modifier = Modifier
                    .fillMaxWidth()
                    .widthIn(max = 368.dp)
                    .graphicsLayer {
                        val p = progress.value.coerceIn(0f, 1f)
                        val s = 0.94f + 0.06f * p
                        scaleX = s
                        scaleY = s
                        alpha = p
                    }
                    .surgeCardMaterial(shape = outerShape, elevation = 16.dp)
                    .clickable(
                        interactionSource = remember { MutableInteractionSource() },
                        indication = null,
                        onClick = {},
                    )
                    .verticalScroll(rememberScrollState())
                    .padding(bottom = 6.dp),
            ) {
                // ---- Embedded Tide 2.0 Node Telemetry Summary Card ----
                Column(
                    modifier = Modifier
                        .fillMaxWidth()
                        .padding(start = 10.dp, end = 10.dp, top = 10.dp, bottom = 6.dp)
                        .clip(innerShape)
                        .background(innerBg)
                        .surgeSpecularRim(innerShape)
                        .padding(horizontal = 14.dp, vertical = 12.dp),
                ) {
                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(8.dp),
                    ) {
                        Text(
                            text = name,
                            style = MaterialTheme.typography.titleMedium.copy(
                                letterSpacing = (-0.2).sp,
                            ),
                            fontWeight = FontWeight.SemiBold,
                            color = MaterialTheme.colorScheme.onSurface,
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis,
                            modifier = Modifier.weight(1f),
                        )
                        RttCapsuleBadge(
                            delayMs = delayMs,
                            testing = testing,
                            onClick = {
                                haptics.tick()
                                onTestDelay()
                            },
                        )
                    }

                    Spacer(Modifier.height(2.dp))
                    Row(
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(6.dp),
                    ) {
                        Text(
                            text = protocolText,
                            style = MaterialTheme.typography.bodySmall,
                            color = node?.let { proxyProtocolColor(it.type) }
                                ?: group?.let { policyGroupTypeColor(it.type) }
                                ?: MaterialTheme.colorScheme.onSurfaceVariant,
                            fontWeight = FontWeight.Medium,
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis,
                        )
                        if (providerTag != null) {
                            MiniTag("订阅 $providerTag", MaterialTheme.colorScheme.onSurfaceVariant)
                        }
                    }

                    if (jitterSummary.samples.isNotEmpty()) {
                        Spacer(Modifier.height(10.dp))
                        HorizontalDivider(thickness = 0.5.dp, color = dividerColor)
                        Spacer(Modifier.height(8.dp))
                        RttJitterSparklineRow(summary = jitterSummary)
                    }

                    Spacer(Modifier.height(12.dp))

                    val totalBytes = stats?.totalBytes ?: 0L
                    val upBytes = stats?.uploadBytes ?: 0L
                    val downBytes = stats?.downloadBytes ?: 0L
                    val peakUp = stats?.peakUploadBps ?: 0L
                    val peakDown = stats?.peakDownloadBps ?: 0L

                    // Row 1: Total / Upload / Download totals (3 equal columns, tabular figures)
                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        horizontalArrangement = Arrangement.spacedBy(8.dp),
                    ) {
                        TrafficMetricColumn(
                            label = "总计",
                            value = Formatters.formatBytes(totalBytes),
                            modifier = Modifier.weight(1f),
                        )
                        TrafficMetricColumn(
                            label = "上传",
                            value = Formatters.formatBytes(upBytes),
                            modifier = Modifier.weight(1f),
                        )
                        TrafficMetricColumn(
                            label = "下载",
                            value = Formatters.formatBytes(downBytes),
                            modifier = Modifier.weight(1f),
                        )
                    }

                    Spacer(Modifier.height(10.dp))

                    // Row 2: Peak speed aligned under Total / Upload / Download
                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(8.dp),
                    ) {
                        Text(
                            text = "最高速度",
                            style = MaterialTheme.typography.labelMedium,
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                            maxLines = 1,
                            modifier = Modifier.weight(1f),
                        )
                        Text(
                            text = "↑ ${formatPeakSpeed(peakUp)}",
                            style = MaterialTheme.typography.bodySmall.copy(
                                fontFeatureSettings = "tnum",
                            ),
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis,
                            modifier = Modifier.weight(1f),
                        )
                        Text(
                            text = "↓ ${formatPeakSpeed(peakDown)}",
                            style = MaterialTheme.typography.bodySmall.copy(
                                fontFeatureSettings = "tnum",
                            ),
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis,
                            modifier = Modifier.weight(1f),
                        )
                    }
                }

                // ---- Section 1: Node Configuration & Clipboard Actions ----
                if (hasPrimarySection) {
                    HorizontalDivider(
                        modifier = Modifier.padding(horizontal = 14.dp, vertical = 4.dp),
                        thickness = 0.55.dp,
                        color = dividerColor,
                    )
                    if (canEditNode) {
                        SurgeContextActionRow(
                            label = "编辑代理...",
                            onClick = {
                                onDismiss()
                                onEditNode?.invoke()
                            },
                        )
                    }
                    if (canEditGroup) {
                        SurgeContextActionRow(
                            label = "编辑策略组...",
                            onClick = {
                                onDismiss()
                                onEditGroup?.invoke()
                            },
                        )
                    }
                    if (canDuplicate) {
                        SurgeContextActionRow(
                            label = "创建副本",
                            onClick = {
                                onDismiss()
                                onDuplicateNode?.invoke()
                            },
                        )
                    }
                    if (canCopyConfig) {
                        SurgeContextActionRow(
                            label = "复制代理配置行",
                            onClick = {
                                onDismiss()
                                onCopyConfigLine?.invoke()
                            },
                        )
                    }
                    if (canCopyLink) {
                        SurgeContextActionRow(
                            label = "复制分享链接",
                            onClick = {
                                onDismiss()
                                onCopyShareLink?.invoke()
                            },
                        )
                    }
                    if (canDelete) {
                        SurgeContextActionRow(
                            label = "删除代理...",
                            destructive = true,
                            onClick = {
                                onDismiss()
                                onDeleteNode?.invoke()
                            },
                        )
                    }
                }

                // ---- Section 2: Latency Test & Diagnostics ----
                HorizontalDivider(
                    modifier = Modifier.padding(horizontal = 14.dp, vertical = 4.dp),
                    thickness = 0.55.dp,
                    color = dividerColor,
                )
                SurgeContextActionRow(
                    label = if (testing) "正在测试代理延迟..." else "测试代理延迟",
                    enabled = !testing,
                    trailing = if (testing) {
                        {
                            CircularProgressIndicator(
                                modifier = Modifier.size(14.dp),
                                strokeWidth = 1.8.dp,
                                color = MaterialTheme.telemetryColors.flow,
                            )
                        }
                    } else {
                        null
                    },
                    onClick = {
                        haptics.tick()
                        onTestDelay()
                    },
                )
                SurgeContextActionRow(
                    label = "诊断工具",
                    onClick = {
                        haptics.tick()
                        onDismiss()
                        onOpenDiagnostics()
                    },
                )
            }
        }
    }
}

@Composable
private fun RttJitterSparklineRow(
    summary: RttJitterSummary,
    modifier: Modifier = Modifier,
) {
    val telemetry = MaterialTheme.telemetryColors
    val caption = remember(summary) {
        buildString {
            val count = summary.samples.size
            when {
                summary.minMs == null -> append("近 $count 次均失败")
                summary.minMs == summary.maxMs -> {
                    append("稳定 · ${summary.minMs} ms")
                    if (summary.failCount > 0) append(" · ${summary.failCount} 失败")
                }
                else -> {
                    append("${summary.minMs}–${summary.maxMs} ms · 抖动 ${summary.jitterMs ?: 0} ms")
                    if (summary.failCount > 0) append(" · ${summary.failCount} 失败")
                }
            }
        }
    }
    val captionColor = when {
        summary.minMs == null || summary.failCount >= 2 -> telemetry.critical
        (summary.jitterMs ?: 0) >= 120 || summary.failCount > 0 -> telemetry.caution
        else -> MaterialTheme.colorScheme.onSurfaceVariant
    }

    Row(
        modifier = modifier.fillMaxWidth(),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(10.dp),
    ) {
        Column(modifier = Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(1.dp)) {
            Text(
                text = "近 ${summary.samples.size} 次测速趋势",
                style = MaterialTheme.typography.labelSmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
                maxLines = 1,
            )
            Text(
                text = caption,
                style = MaterialTheme.typography.labelMedium.copy(fontFeatureSettings = "tnum"),
                color = captionColor,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
            )
        }
        RttJitterSparkline(
            summary = summary,
            modifier = Modifier.width(64.dp).height(22.dp),
        )
    }
}

/** 5-bar RTT jitter mini-sparkline painted in a single Canvas (newest sample right-aligned). */
@Composable
private fun RttJitterSparkline(
    summary: RttJitterSummary,
    modifier: Modifier = Modifier,
) {
    val telemetry = MaterialTheme.telemetryColors
    val neutral = MaterialTheme.colorScheme.onSurfaceVariant
    val slotColor = MaterialTheme.colorScheme.surfaceContainerHighest.copy(alpha = 0.6f)
    Canvas(modifier = modifier) {
        val slots = 5
        val gap = 4.dp.toPx()
        val barW = ((size.width - gap * (slots - 1)) / slots).coerceAtLeast(3.dp.toPx())
        val radius = CornerRadius(barW / 2f, barW / 2f)
        val count = summary.samples.size.coerceAtMost(slots)
        val startSlot = slots - count
        for (slot in 0 until slots) {
            val x = slot * (barW + gap)
            drawRoundRect(
                color = slotColor,
                topLeft = Offset(x, 0f),
                size = Size(barW, size.height),
                cornerRadius = radius,
            )
            val sampleIdx = slot - startSlot
            if (sampleIdx >= 0) {
                val delayMs = summary.samples[sampleIdx]
                val fraction = summary.barFractions.getOrElse(sampleIdx) { 0f }
                val barH = (size.height * fraction).coerceIn(barW, size.height)
                val ageAlpha = if (count <= 1) {
                    1f
                } else {
                    0.56f + 0.44f * (sampleIdx.toFloat() / (count - 1).toFloat())
                }
                val color = latencyColor(delayMs, telemetry, neutral).copy(alpha = ageAlpha)
                drawRoundRect(
                    color = color,
                    topLeft = Offset(x, size.height - barH),
                    size = Size(barW, barH),
                    cornerRadius = radius,
                )
            }
        }
    }
}

@Composable
private fun TrafficMetricColumn(
    label: String,
    value: String,
    modifier: Modifier = Modifier,
) {
    Column(modifier = modifier, verticalArrangement = Arrangement.spacedBy(3.dp)) {
        Text(
            text = label,
            style = MaterialTheme.typography.labelSmall,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
            maxLines = 1,
        )
        Text(
            text = value,
            style = MaterialTheme.typography.titleMedium.copy(
                fontFeatureSettings = "tnum",
                letterSpacing = (-0.2).sp,
            ),
            fontWeight = FontWeight.SemiBold,
            color = MaterialTheme.colorScheme.onSurface,
            maxLines = 1,
            overflow = TextOverflow.Ellipsis,
        )
    }
}

@Composable
private fun RttCapsuleBadge(
    delayMs: Int?,
    testing: Boolean,
    onClick: () -> Unit,
) {
    val telemetry = MaterialTheme.telemetryColors
    val (bgColor, textColor, label) = when {
        testing -> Triple(
            telemetry.flow.copy(alpha = SurgeAlpha.Tint),
            telemetry.flow,
            "测速中",
        )
        delayMs == null -> Triple(
            MaterialTheme.colorScheme.surfaceContainerHighest,
            MaterialTheme.colorScheme.onSurfaceVariant,
            "未测速",
        )
        delayMs == -1 -> Triple(
            telemetry.critical.copy(alpha = SurgeAlpha.Tint),
            telemetry.critical,
            "超时",
        )
        delayMs <= 0 -> Triple(
            telemetry.critical.copy(alpha = SurgeAlpha.Tint),
            telemetry.critical,
            "失败",
        )
        delayMs < 150 -> Triple(
            telemetry.healthy.copy(alpha = SurgeAlpha.Tint),
            telemetry.healthy,
            "RTT $delayMs ms",
        )
        delayMs <= 400 -> Triple(
            telemetry.caution.copy(alpha = SurgeAlpha.Tint),
            telemetry.caution,
            "RTT $delayMs ms",
        )
        else -> Triple(
            telemetry.critical.copy(alpha = SurgeAlpha.Tint),
            telemetry.critical,
            "RTT $delayMs ms",
        )
    }

    Row(
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(5.dp),
        modifier = Modifier
            .clip(CircleShape)
            .background(bgColor)
            .clickable(enabled = !testing, onClickLabel = "测试代理延迟", onClick = onClick)
            .padding(horizontal = 10.dp, vertical = 4.dp),
    ) {
        if (testing) {
            CircularProgressIndicator(
                modifier = Modifier.size(11.dp),
                strokeWidth = 1.6.dp,
                color = textColor,
            )
        }
        Text(
            text = label,
            style = MaterialTheme.typography.labelMedium.copy(
                fontFeatureSettings = "tnum",
            ),
            fontWeight = FontWeight.SemiBold,
            color = textColor,
            maxLines = 1,
            softWrap = false,
        )
    }
}

@Composable
private fun SurgeContextActionRow(
    label: String,
    destructive: Boolean = false,
    enabled: Boolean = true,
    trailing: (@Composable () -> Unit)? = null,
    onClick: () -> Unit,
) {
    val interaction = remember { MutableInteractionSource() }
    val textColor = when {
        !enabled -> MaterialTheme.colorScheme.onSurface.copy(alpha = SurgeAlpha.Disabled)
        destructive -> MaterialTheme.colorScheme.error
        else -> MaterialTheme.colorScheme.onSurface
    }

    Row(
        modifier = Modifier
            .fillMaxWidth()
            .padding(horizontal = 6.dp)
            .pressScale(interaction, pressedScale = 0.985f)
            .clip(RoundedCornerShape(SurgeRadius.icon))
            .clickable(
                interactionSource = interaction,
                indication = null,
                enabled = enabled,
                onClick = onClick,
            )
            .heightIn(min = 46.dp)
            .padding(horizontal = 12.dp, vertical = 10.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Text(
            text = label,
            style = MaterialTheme.typography.bodyLarge,
            fontWeight = FontWeight.Normal,
            color = textColor,
            maxLines = 1,
            overflow = TextOverflow.Ellipsis,
            modifier = Modifier.weight(1f),
        )
        if (trailing != null) {
            Spacer(Modifier.width(8.dp))
            trailing()
        }
    }
}

private val PRESET_PROBE_URLS = listOf(
    "gstatic 204" to "https://www.gstatic.com/generate_204",
    "GitHub" to "https://github.com",
    "Cloudflare" to "https://1.1.1.1/cdn-cgi/trace",
    "ChatGPT" to "https://chatgpt.com",
)

private val PRESET_UNLOCK_SERVICES = listOf(
    "ChatGPT" to "chatgpt",
    "Claude" to "claude",
    "Gemini" to "gemini",
    "Netflix" to "netflix",
    "YouTube" to "youtube",
    "Disney+" to "disney",
    "Spotify" to "spotify",
)

/**
 * Interactive proxy node diagnostics sheet backed by Concord's native `delay.test`,
 * `dns.lookup`, `probe.outboundIp` + `geo.lookup`, `probe.services`, and `probe.http` RPCs.
 */
@OptIn(ExperimentalLayoutApi::class)
@Composable
fun ProxyDiagnosticsSheet(
    name: String,
    node: ProxyNodeItem?,
    group: ProxyGroupItem?,
    stats: PolicyHitItem?,
    delayMs: Int?,
    testingDelay: Boolean,
    defaultTestUrl: String,
    onTestDelay: () -> Unit,
    onLookupDns: suspend (host: String) -> Result<ProxyDnsLookupResult>,
    onProbeOutboundIp: suspend (proxyName: String) -> Result<ProxyOutboundIpResult>,
    onProbeHttp: suspend (proxyName: String, url: String) -> Result<ProxyHttpProbeResult>,
    onCopyReport: (String) -> Unit,
    onDismiss: () -> Unit,
    rttHistory: List<Int> = emptyList(),
    onProbeServices: (suspend (proxyName: String, names: List<String>) -> Result<ServiceProbeResult>)? = null,
) {
    val scope = rememberCoroutineScope()
    val haptics = LocalHapticFeedback.current
    val telemetry = MaterialTheme.telemetryColors
    var runEpoch by remember(name) { mutableIntStateOf(0) }
    var probeUrl by remember(name) {
        mutableStateOf(defaultTestUrl.ifBlank { PRESET_PROBE_URLS.first().second })
    }

    var dnsLoading by remember(name) { mutableStateOf(false) }
    var dnsResult by remember(name) { mutableStateOf<ProxyDnsLookupResult?>(null) }
    var dnsError by remember(name) { mutableStateOf<String?>(null) }

    var ipLoading by remember(name) { mutableStateOf(false) }
    var ipResult by remember(name) { mutableStateOf<ProxyOutboundIpResult?>(null) }
    var ipError by remember(name) { mutableStateOf<String?>(null) }

    var httpLoading by remember(name) { mutableStateOf(false) }
    var httpResult by remember(name) { mutableStateOf<ProxyHttpProbeResult?>(null) }
    var httpError by remember(name) { mutableStateOf<String?>(null) }

    var selectedUnlockServices by remember(name) { mutableStateOf<Set<String>>(emptySet()) }
    var servicesLoading by remember(name) { mutableStateOf(false) }
    var servicesResult by remember(name) { mutableStateOf<ServiceProbeResult?>(null) }
    var servicesError by remember(name) { mutableStateOf<String?>(null) }

    val serverHost = node?.server?.trim().orEmpty()
    val needsDns = serverHost.isNotEmpty() && !ProxyConfigLineFormatter.isIpLiteral(serverHost)
    val jitterSummary = remember(rttHistory) { summarizeRttJitter(rttHistory) }

    fun runHttpOnly(targetUrl: String) {
        val clean = targetUrl.trim()
        if (clean.isEmpty()) return
        scope.launch {
            httpLoading = true
            httpError = null
            onProbeHttp(name, clean)
                .onSuccess { httpResult = it }
                .onFailure { httpError = it.message ?: "HTTP 探测失败" }
            httpLoading = false
        }
    }

    fun runServicesProbe(names: List<String>) {
        val prober = onProbeServices ?: return
        scope.launch {
            servicesLoading = true
            servicesError = null
            prober(name, names)
                .onSuccess { res ->
                    if (!res.error.isNullOrBlank() && res.items.isEmpty()) {
                        servicesError = res.error
                    } else {
                        servicesResult = res
                    }
                }
                .onFailure { servicesError = it.message ?: "流媒体与 AI 解锁探测失败" }
            servicesLoading = false
        }
    }

    LaunchedEffect(name, runEpoch) {
        onTestDelay()
        if (needsDns) {
            launch {
                dnsLoading = true
                dnsError = null
                onLookupDns(serverHost)
                    .onSuccess { dnsResult = it }
                    .onFailure { dnsError = it.message ?: "DNS 解析失败" }
                dnsLoading = false
            }
        } else {
            dnsLoading = false
            dnsResult = null
            dnsError = null
        }
        launch {
            ipLoading = true
            ipError = null
            onProbeOutboundIp(name)
                .onSuccess { ipResult = it }
                .onFailure { ipError = it.message ?: "出口 IP 探测失败" }
            ipLoading = false
        }
        launch {
            httpLoading = true
            httpError = null
            onProbeHttp(name, probeUrl.trim().ifBlank { PRESET_PROBE_URLS.first().second })
                .onSuccess { httpResult = it }
                .onFailure { httpError = it.message ?: "HTTP 探测失败" }
            httpLoading = false
        }
        // Re-run unlock probe on manual "重新诊断" only if the user already triggered it once.
        if (runEpoch > 0 && servicesResult != null && onProbeServices != null) {
            runServicesProbe(selectedUnlockServices.toList())
        }
    }

    val cardBg = MaterialTheme.colorScheme.surfaceContainerHigh

    ConcordSheet(title = "诊断工具", skipPartiallyExpanded = true, onDismiss = onDismiss) {
        Column(
            modifier = Modifier
                .fillMaxWidth()
                .heightIn(max = 580.dp)
                .verticalScroll(rememberScrollState())
                .padding(horizontal = 20.dp),
            verticalArrangement = Arrangement.spacedBy(12.dp),
        ) {
            // Node header + actions
            Row(
                modifier = Modifier.fillMaxWidth(),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(8.dp),
            ) {
                Column(modifier = Modifier.weight(1f)) {
                    Text(
                        text = name,
                        style = MaterialTheme.typography.titleMedium,
                        fontWeight = FontWeight.SemiBold,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis,
                    )
                    val meta = buildString {
                        append(surgeProtocolLabel(node, group, name))
                        if (serverHost.isNotEmpty()) {
                            append(" · ")
                            append(serverHost)
                            if ((node?.port ?: 0) > 0) append(":${node?.port}")
                        }
                    }
                    Text(
                        text = meta,
                        style = MaterialTheme.typography.labelMedium,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis,
                    )
                }
                RttCapsuleBadge(
                    delayMs = delayMs,
                    testing = testingDelay,
                    onClick = {
                        haptics.tick()
                        onTestDelay()
                    },
                )
            }

            Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                SurgePillButton(
                    text = "重新诊断",
                    icon = Icons.Outlined.Refresh,
                    filled = true,
                    onClick = {
                        haptics.tick()
                        runEpoch++
                    },
                )
                SurgePillButton(
                    text = "复制诊断报告",
                    icon = Icons.Outlined.ContentCopy,
                    filled = false,
                    onClick = {
                        haptics.tick()
                        onCopyReport(
                            buildDiagnosticsReport(
                                name = name,
                                node = node,
                                group = group,
                                stats = stats,
                                delayMs = delayMs,
                                dnsResult = dnsResult,
                                dnsError = dnsError,
                                ipResult = ipResult,
                                ipError = ipError,
                                httpResult = httpResult,
                                httpError = httpError,
                                servicesResult = servicesResult,
                                servicesError = servicesError,
                            ),
                        )
                    },
                )
            }

            if (jitterSummary.samples.isNotEmpty()) {
                DiagCard(title = "延迟稳定性", bg = cardBg, loading = testingDelay) {
                    RttJitterSparklineRow(summary = jitterSummary)
                }
            }

            // 1. Outbound IP & GeoIP
            DiagCard(title = "出口 IP 与归属", bg = cardBg, loading = ipLoading) {
                when {
                    ipError != null -> DiagErrorText(ipError!!)
                    ipResult != null -> {
                        val r = ipResult!!
                        if (!r.error.isNullOrBlank() && r.ip.isBlank()) {
                            DiagErrorText(r.error)
                        } else {
                            DiagKvRow("出口 IP", r.ip.ifBlank { "未知" })
                            val geoSummary = buildList {
                                if (r.countryCodes.isNotEmpty()) add(r.countryCodes.joinToString(" / "))
                                r.asn?.let { add("AS$it") }
                                r.asOrg?.let { add(it) }
                            }.joinToString(" · ")
                            if (geoSummary.isNotBlank()) {
                                DiagKvRow("地区 / ASN", geoSummary)
                            }
                            if (r.chains.isNotEmpty()) {
                                DiagKvRow("出站链路", r.chains.joinToString(" → "))
                            }
                            if (r.delayMs > 0L) {
                                DiagKvRow("探测耗时", "${r.delayMs} ms")
                            }
                        }
                    }
                    !ipLoading -> Text("等待探测…", style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
                }
            }

            // 2. Streaming & AI Unlock Probe (`probe.services`)
            if (onProbeServices != null) {
                DiagCard(title = "流媒体与 AI 解锁", bg = cardBg, loading = servicesLoading) {
                    FlowRow(
                        horizontalArrangement = Arrangement.spacedBy(6.dp),
                        verticalArrangement = Arrangement.spacedBy(6.dp),
                    ) {
                        SurgeFilterPill(
                            text = "全部",
                            selected = selectedUnlockServices.isEmpty(),
                            onClick = {
                                haptics.tick()
                                selectedUnlockServices = emptySet()
                            },
                        )
                        PRESET_UNLOCK_SERVICES.forEach { (label, key) ->
                            val isSelected = key in selectedUnlockServices
                            SurgeFilterPill(
                                text = label,
                                selected = isSelected,
                                onClick = {
                                    haptics.tick()
                                    selectedUnlockServices = if (isSelected) {
                                        selectedUnlockServices - key
                                    } else {
                                        selectedUnlockServices + key
                                    }
                                },
                            )
                        }
                    }
                    Spacer(Modifier.height(4.dp))
                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(10.dp),
                    ) {
                        SurgePillButton(
                            text = when {
                                servicesLoading -> "检测中…"
                                servicesResult != null -> "重新检测"
                                else -> "开始检测"
                            },
                            filled = true,
                            enabled = !servicesLoading,
                            onClick = {
                                haptics.tick()
                                runServicesProbe(selectedUnlockServices.toList())
                            },
                        )
                        val items = servicesResult?.items.orEmpty()
                        if (items.isNotEmpty() && !servicesLoading) {
                            val unlockedCount = items.count { classifyServiceUnlockStatus(it.status) == ServiceUnlockTier.UNLOCKED }
                            val partialCount = items.count { classifyServiceUnlockStatus(it.status) == ServiceUnlockTier.PARTIAL }
                            Text(
                                text = buildString {
                                    append("已解锁 $unlockedCount / ${items.size}")
                                    if (partialCount > 0) append(" · 部分 $partialCount")
                                },
                                style = MaterialTheme.typography.labelMedium,
                                fontWeight = FontWeight.SemiBold,
                                color = when {
                                    unlockedCount > 0 -> telemetry.healthy
                                    partialCount > 0 -> telemetry.caution
                                    else -> telemetry.critical
                                },
                                maxLines = 1,
                                overflow = TextOverflow.Ellipsis,
                            )
                        }
                    }
                    when {
                        servicesError != null -> DiagErrorText(servicesError!!)
                        servicesResult != null -> {
                            val items = servicesResult!!.items
                            if (items.isEmpty()) {
                                Text(
                                    text = servicesResult!!.error ?: "未返回解锁检测项",
                                    style = MaterialTheme.typography.bodySmall,
                                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                                )
                            } else {
                                Spacer(Modifier.height(4.dp))
                                Column(verticalArrangement = Arrangement.spacedBy(6.dp)) {
                                    items.forEach { item ->
                                        ServiceUnlockItemRow(
                                            item = item,
                                            primaryOutboundIp = ipResult?.ip,
                                        )
                                    }
                                }
                            }
                        }
                        !servicesLoading -> Text(
                            text = "选择目标服务或保持「全部」，点击开始检测节点解锁状态",
                            style = MaterialTheme.typography.bodySmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                        )
                    }
                }
            }

            // 3. Server DNS Resolution
            if (serverHost.isNotEmpty()) {
                DiagCard(title = "节点域名解析", bg = cardBg, loading = dnsLoading) {
                    when {
                        !needsDns -> DiagKvRow("服务器地址", "$serverHost（IP 直连，无需 DNS 解析）")
                        dnsError != null -> DiagErrorText(dnsError!!)
                        dnsResult != null -> {
                            val d = dnsResult!!
                            DiagKvRow("域名", d.query)
                            DiagKvRow(
                                "解析结果",
                                if (d.addresses.isEmpty()) "无记录 (${d.rcode.ifBlank { "EMPTY" }})" else d.addresses.joinToString(", "),
                            )
                            val source = when {
                                d.hostsHit -> "Hosts"
                                !d.upstream.isNullOrBlank() -> d.upstream
                                else -> "系统 / 默认"
                            }
                            DiagKvRow(
                                "来源 / 耗时",
                                "$source · ${d.delayMs} ms" + if (d.cached) " (缓存)" else "",
                            )
                        }
                        !dnsLoading -> Text("等待解析…", style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
                    }
                }
            }

            // 4. HTTP Connectivity Probe
            DiagCard(title = "HTTP 连通性探测", bg = cardBg, loading = httpLoading) {
                FlowRow(
                    horizontalArrangement = Arrangement.spacedBy(6.dp),
                    verticalArrangement = Arrangement.spacedBy(6.dp),
                ) {
                    PRESET_PROBE_URLS.forEach { (label, url) ->
                        SurgeFilterPill(
                            text = label,
                            selected = probeUrl == url,
                            onClick = {
                                haptics.tick()
                                probeUrl = url
                                runHttpOnly(url)
                            },
                        )
                    }
                }
                Spacer(Modifier.height(6.dp))
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(8.dp),
                ) {
                    SurgeTextField(
                        value = probeUrl,
                        onValueChange = { probeUrl = it },
                        placeholder = "https://www.gstatic.com/generate_204",
                        monospace = true,
                        modifier = Modifier.weight(1f),
                    )
                    SurgePillButton(
                        text = "探测",
                        filled = true,
                        enabled = !httpLoading && probeUrl.isNotBlank(),
                        onClick = {
                            haptics.tick()
                            runHttpOnly(probeUrl)
                        },
                    )
                }
                Spacer(Modifier.height(6.dp))
                when {
                    httpError != null -> DiagErrorText(httpError!!)
                    httpResult != null -> {
                        val h = httpResult!!
                        if (!h.error.isNullOrBlank()) {
                            DiagErrorText("${h.errorKind?.let { "[$it] " }.orEmpty()}${h.error}")
                        } else {
                            Row(
                                verticalAlignment = Alignment.CenterVertically,
                                horizontalArrangement = Arrangement.spacedBy(6.dp),
                            ) {
                                val okStatus = (h.status ?: 0) in 200..399
                                val statusTint = when {
                                    (h.status ?: 0) in 200..299 -> telemetry.healthy
                                    (h.status ?: 0) in 300..399 -> telemetry.dns
                                    (h.status ?: 0) in 400..499 -> telemetry.caution
                                    else -> telemetry.critical
                                }
                                Icon(
                                    imageVector = if (okStatus) Icons.Outlined.CheckCircle else Icons.Outlined.ErrorOutline,
                                    contentDescription = null,
                                    tint = statusTint,
                                    modifier = Modifier.size(16.dp),
                                )
                                Text(
                                    text = buildString {
                                        append("HTTP ${h.status ?: "--"}")
                                        h.delayMs?.let { append(" · $it ms") }
                                    },
                                    style = MaterialTheme.typography.titleSmall.copy(fontFeatureSettings = "tnum"),
                                    fontWeight = FontWeight.SemiBold,
                                    color = statusTint,
                                )
                            }
                            if (h.chains.isNotEmpty()) {
                                DiagKvRow("链路", h.chains.joinToString(" → "))
                            }
                            if (h.finalUrl.isNotBlank() && h.finalUrl != h.url) {
                                DiagKvRow("最终 URL", h.finalUrl)
                            }
                        }
                    }
                    !httpLoading -> Text("选择预设或输入 URL 发起探测", style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
                }
            }

            // 5. Session telemetry recap
            DiagCard(title = "会话统计", bg = cardBg, loading = false) {
                val s = stats
                DiagKvRow(
                    "流量（总 / ↑ / ↓）",
                    "${Formatters.formatBytes(s?.totalBytes ?: 0L)}  (↑ ${Formatters.formatBytes(s?.uploadBytes ?: 0L)} · ↓ ${Formatters.formatBytes(s?.downloadBytes ?: 0L)})",
                )
                DiagKvRow(
                    "最高速度",
                    "↑ ${formatPeakSpeed(s?.peakUploadBps ?: 0L)}   ↓ ${formatPeakSpeed(s?.peakDownloadBps ?: 0L)}",
                )
                DiagKvRow(
                    "请求 / 活跃连接",
                    "${s?.hits ?: 0L} 次 · ${s?.activeCount ?: 0} 活跃",
                )
                if (node != null && node.groups.isNotEmpty()) {
                    DiagKvRow("所属策略组", node.groups.joinToString("、"))
                }
            }

            Spacer(Modifier.height(6.dp))
        }
    }
}

@Composable
private fun ServiceUnlockItemRow(
    item: ServiceProbeItem,
    primaryOutboundIp: String?,
) {
    val telemetry = MaterialTheme.telemetryColors
    val muted = MaterialTheme.colorScheme.onSurfaceVariant
    val tier = remember(item.status) { classifyServiceUnlockStatus(item.status) }
    val badgeColor = when (tier) {
        ServiceUnlockTier.UNLOCKED -> telemetry.healthy
        ServiceUnlockTier.PARTIAL -> telemetry.caution
        ServiceUnlockTier.BLOCKED -> telemetry.critical
        ServiceUnlockTier.UNKNOWN -> muted
    }
    val statusText = remember(item.status) { serviceUnlockLabel(item.status) }
    val delayText = item.delayMs?.takeIf { it > 0L }?.let { "${it} ms" }
    val delayTint = item.delayMs?.takeIf { it > 0L }?.let {
        latencyColor(it.coerceAtMost(Int.MAX_VALUE.toLong()).toInt(), telemetry, muted)
    } ?: muted
    val distinctIp = item.ip?.takeIf { it.isNotBlank() && it != primaryOutboundIp }

    Row(
        modifier = Modifier
            .fillMaxWidth()
            .clip(ConcordShapes.icon)
            .background(MaterialTheme.colorScheme.surfaceContainer)
            .surgeSpecularRim(ConcordShapes.icon)
            .padding(horizontal = 12.dp, vertical = 9.dp),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(8.dp),
    ) {
        Column(modifier = Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(2.dp)) {
            Row(
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(6.dp),
            ) {
                Text(
                    text = item.name.ifBlank { "未知服务" },
                    style = MaterialTheme.typography.titleSmall,
                    fontWeight = FontWeight.SemiBold,
                    color = MaterialTheme.colorScheme.onSurface,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                    modifier = Modifier.weight(1f, fill = false),
                )
                if (item.region.isNotBlank()) {
                    MiniTag(item.region.uppercase(), telemetry.dns)
                }
            }
            if (distinctIp != null) {
                Text(
                    text = "出口 $distinctIp",
                    style = MaterialTheme.typography.labelSmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                )
            }
        }
        if (delayText != null) {
            Text(
                text = delayText,
                style = MaterialTheme.typography.labelSmall.copy(fontFeatureSettings = "tnum"),
                color = delayTint,
                maxLines = 1,
            )
        }
        MiniTag(text = statusText, color = badgeColor)
    }
}

@Composable
private fun DiagCard(
    title: String,
    bg: Color,
    loading: Boolean,
    content: @Composable () -> Unit,
) {
    val shape = ConcordShapes.tile
    Column(
        modifier = Modifier
            .fillMaxWidth()
            .clip(shape)
            .background(bg)
            .surgeSpecularRim(shape)
            .padding(horizontal = 14.dp, vertical = 12.dp),
        verticalArrangement = Arrangement.spacedBy(6.dp),
    ) {
        Row(
            modifier = Modifier.fillMaxWidth(),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.SpaceBetween,
        ) {
            Text(
                text = title,
                style = MaterialTheme.typography.labelLarge,
                fontWeight = FontWeight.SemiBold,
                color = MaterialTheme.colorScheme.onSurface,
            )
            if (loading) {
                CircularProgressIndicator(
                    modifier = Modifier.size(13.dp),
                    strokeWidth = 1.8.dp,
                    color = MaterialTheme.telemetryColors.flow,
                )
            }
        }
        content()
    }
}

@Composable
private fun DiagKvRow(
    label: String,
    value: String,
) {
    Row(
        modifier = Modifier.fillMaxWidth(),
        horizontalArrangement = Arrangement.SpaceBetween,
        verticalAlignment = Alignment.Top,
    ) {
        Text(
            text = label,
            style = MaterialTheme.typography.bodySmall,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
            modifier = Modifier.padding(end = 12.dp),
        )
        Text(
            text = value,
            style = MaterialTheme.typography.bodySmall,
            color = MaterialTheme.colorScheme.onSurface,
            modifier = Modifier.weight(1f, fill = false),
        )
    }
}

@Composable
private fun DiagErrorText(message: String) {
    Row(
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(6.dp),
    ) {
        Icon(
            imageVector = Icons.Outlined.ErrorOutline,
            contentDescription = null,
            tint = MaterialTheme.colorScheme.error,
            modifier = Modifier.size(16.dp),
        )
        Text(
            text = message,
            style = MaterialTheme.typography.bodySmall,
            color = MaterialTheme.colorScheme.error,
        )
    }
}

internal fun surgeProtocolLabel(node: ProxyNodeItem?, group: ProxyGroupItem?, name: String): String {
    if (node != null) {
        return when (node.type.lowercase()) {
            "vless" -> "VLESS"
            "vmess" -> "VMess"
            "snell" -> if (node.version != null && node.version!! > 0) "Snell v${node.version}" else "Snell"
            "shadowsocks", "ss" -> "Shadowsocks"
            "hysteria2", "hy2" -> "Hysteria2"
            "hysteria", "hy1" -> "Hysteria"
            "trojan" -> "Trojan"
            "tuic" -> "TUIC"
            "wireguard", "wg" -> "WireGuard"
            "naive" -> "Naive"
            "anytls" -> "AnyTLS"
            "socks5", "socks" -> "SOCKS5"
            "http" -> "HTTP"
            "ssh" -> "SSH"
            "tailscale" -> "Tailscale"
            else -> node.protocolBadge.ifBlank { node.type.uppercase() }
        }
    }
    if (group != null) return "${groupTypeLabel(group.type)}策略组"
    return when (name.uppercase()) {
        "DIRECT", "PASS", "REJECT", "REJECT-DROP", "COMPATIBLE" -> "内置策略"
        else -> "代理节点"
    }
}

/** Surge-compact peak rate formatting: `0 B/s`, `512 KB/s`, `2.4 MB/s`, `28.7 MB/s`. */
internal fun formatPeakSpeed(bps: Long): String {
    val safe = bps.coerceAtLeast(0L)
    if (safe < 1024L) return "$safe B/s"
    val kb = safe / 1024.0
    if (kb < 1024.0) return String.format(java.util.Locale.US, "%.1f KB/s", kb)
    val mb = kb / 1024.0
    return String.format(java.util.Locale.US, "%.1f MB/s", mb)
}

private fun buildDiagnosticsReport(
    name: String,
    node: ProxyNodeItem?,
    group: ProxyGroupItem?,
    stats: PolicyHitItem?,
    delayMs: Int?,
    dnsResult: ProxyDnsLookupResult?,
    dnsError: String?,
    ipResult: ProxyOutboundIpResult?,
    ipError: String?,
    httpResult: ProxyHttpProbeResult?,
    httpError: String?,
    servicesResult: ServiceProbeResult? = null,
    servicesError: String? = null,
): String = buildString {
    appendLine("Concord Surge 节点诊断报告")
    appendLine("节点: $name (${surgeProtocolLabel(node, group, name)})")
    if (node != null && node.server.isNotBlank()) {
        appendLine("地址: ${node.server}:${node.port}")
    }
    val rttText = when {
        delayMs == null -> "未测速"
        delayMs == -1 -> "超时"
        delayMs <= 0 -> "失败"
        else -> "$delayMs ms"
    }
    appendLine("RTT: $rttText")
    if (stats != null) {
        appendLine("流量: 总计 ${Formatters.formatBytes(stats.totalBytes)} / 上传 ${Formatters.formatBytes(stats.uploadBytes)} / 下载 ${Formatters.formatBytes(stats.downloadBytes)}")
        appendLine("最高速度: ↑ ${formatPeakSpeed(stats.peakUploadBps)} / ↓ ${formatPeakSpeed(stats.peakDownloadBps)}")
    }
    if (ipResult != null) {
        val geo = listOfNotNull(
            ipResult.countryCodes.takeIf { it.isNotEmpty() }?.joinToString("/"),
            ipResult.asn?.let { "AS$it" },
            ipResult.asOrg,
        ).joinToString(" · ")
        appendLine("出口 IP: ${ipResult.ip.ifBlank { ipResult.error ?: "未知" }}" + if (geo.isNotBlank()) " ($geo)" else "")
        if (ipResult.chains.isNotEmpty()) appendLine("链路: ${ipResult.chains.joinToString(" -> ")}")
    } else if (ipError != null) {
        appendLine("出口 IP 错误: $ipError")
    }
    if (servicesResult != null && servicesResult.items.isNotEmpty()) {
        val summary = servicesResult.items.joinToString(", ") { item ->
            val region = item.region.takeIf(String::isNotBlank)?.let { "($it)" }.orEmpty()
            val delay = item.delayMs?.takeIf { it > 0L }?.let { " ${it}ms" }.orEmpty()
            "${item.name}: ${serviceUnlockLabel(item.status)}$region$delay"
        }
        appendLine("流媒体与 AI 解锁: $summary")
    } else if (servicesError != null) {
        appendLine("流媒体与 AI 解锁错误: $servicesError")
    }
    if (dnsResult != null) {
        appendLine("DNS: ${dnsResult.query} -> ${dnsResult.addresses.joinToString(", ").ifEmpty { dnsResult.rcode }} (${dnsResult.delayMs} ms)")
    } else if (dnsError != null) {
        appendLine("DNS 错误: $dnsError")
    }
    if (httpResult != null) {
        appendLine("HTTP 探测 (${httpResult.url}): ${httpResult.error ?: "HTTP ${httpResult.status} (${httpResult.delayMs ?: 0} ms)"}")
    } else if (httpError != null) {
        appendLine("HTTP 探测错误: $httpError")
    }
}.trimEnd()
