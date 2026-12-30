package io.concordsurge.ui.proxies

import androidx.compose.animation.core.Animatable
import androidx.compose.animation.core.Spring
import androidx.compose.animation.core.spring
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.interaction.collectIsPressedAsState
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
import androidx.compose.material.icons.outlined.ContentCopy
import androidx.compose.material.icons.outlined.Refresh
import androidx.compose.material.icons.rounded.CheckCircle
import androidx.compose.material.icons.rounded.ErrorOutline
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.shadow
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.graphics.luminance
import androidx.compose.ui.platform.LocalHapticFeedback
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.compose.ui.window.Dialog
import androidx.compose.ui.window.DialogProperties
import io.concordsurge.data.ProxyConfigLineFormatter
import io.concordsurge.data.ProxyDnsLookupResult
import io.concordsurge.data.ProxyHttpProbeResult
import io.concordsurge.data.ProxyOutboundIpResult
import io.concordsurge.shared.model.PolicyHitItem
import io.concordsurge.shared.model.ProxyGroupItem
import io.concordsurge.shared.model.ProxyNodeItem
import io.concordsurge.ui.ConcordSheet
import io.concordsurge.ui.Formatters
import io.concordsurge.ui.MiniTag
import io.concordsurge.ui.SurgeFilterPill
import io.concordsurge.ui.SurgePillButton
import io.concordsurge.ui.SurgeTextField
import io.concordsurge.ui.theme.SurgeHaptics.tick
import io.concordsurge.ui.theme.SurgePalette
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch

/**
 * Target descriptor passed into [ProxyNodeActionDialog] and [ProxyDiagnosticsSheet].
 */
data class ProxyInspectTarget(
    val name: String,
    val testUrl: String = "",
)

/**
 * Surge-style floating proxy node context popover:
 * - Inset telemetry card with node title, RTT pill, protocol subtitle, Total / Up / Down bytes,
 *   and aligned Peak Up / Peak Down speeds (live-updated while open).
 * - Grouped action rows: Edit, Duplicate, Copy config line, Copy share link, Delete,
 *   separated by a hairline divider from Test Latency and Diagnostics.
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
) {
    val dark = MaterialTheme.colorScheme.background.luminance() < 0.5f
    val haptics = LocalHapticFeedback.current

    // Keep traffic & peak speeds fresh every second while the popover is visible.
    LaunchedEffect(name) {
        while (true) {
            onRefreshStats()
            delay(1_000L)
        }
    }

    // Materialize smoothly from real bounds (scale 0.94 -> 1.0, critically damped, zero bounce).
    val progress = remember { Animatable(0f) }
    LaunchedEffect(Unit) {
        progress.animateTo(
            targetValue = 1f,
            animationSpec = spring(
                dampingRatio = Spring.DampingRatioNoBouncy,
                stiffness = 520f,
            ),
        )
    }

    val outerBg = if (dark) Color(0xFF1D1E24).copy(alpha = 0.96f) else Color(0xFFFCFCFE).copy(alpha = 0.98f)
    val outerBorder = if (dark) {
        Brush.verticalGradient(listOf(Color.White.copy(alpha = 0.16f), Color.White.copy(alpha = 0.06f)))
    } else {
        Brush.verticalGradient(listOf(Color.Black.copy(alpha = 0.08f), Color.Black.copy(alpha = 0.05f)))
    }
    val innerBg = if (dark) Color(0xFF282A32) else Color(0xFFF2F2F7)
    val innerBorder = if (dark) Color.White.copy(alpha = 0.08f) else Color.Black.copy(alpha = 0.05f)
    val dividerColor = if (dark) Color.White.copy(alpha = 0.10f) else Color.Black.copy(alpha = 0.08f)

    val outerShape = RoundedCornerShape(20.dp)
    val innerShape = RoundedCornerShape(14.dp)

    val protocolText = remember(node, group, name) { surgeProtocolLabel(node, group, name) }
    val providerTag = node?.provider?.takeIf { it.isNotBlank() }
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
        val p = progress.value
        Box(
            modifier = Modifier
                .fillMaxSize()
                .background(Color.Black.copy(alpha = (if (dark) 0.46f else 0.34f) * p))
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
                        val s = 0.94f + 0.06f * p
                        scaleX = s
                        scaleY = s
                        alpha = p.coerceIn(0f, 1f)
                    }
                    .shadow(elevation = if (dark) 24.dp else 18.dp, shape = outerShape, clip = false)
                    .clip(outerShape)
                    .background(outerBg)
                    .border(BorderStroke(0.7.dp, outerBorder), outerShape)
                    .clickable(
                        interactionSource = remember { MutableInteractionSource() },
                        indication = null,
                        onClick = {},
                    )
                    .verticalScroll(rememberScrollState())
                    .padding(bottom = 6.dp),
            ) {
                // ---- Embedded Surge Node Telemetry Summary Card ----
                Column(
                    modifier = Modifier
                        .fillMaxWidth()
                        .padding(start = 10.dp, end = 10.dp, top = 10.dp, bottom = 6.dp)
                        .clip(innerShape)
                        .background(innerBg)
                        .border(BorderStroke(0.55.dp, innerBorder), innerShape)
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
                                fontSize = 17.sp,
                                letterSpacing = (-0.2).sp,
                            ),
                            fontWeight = FontWeight.Bold,
                            color = MaterialTheme.colorScheme.onSurface,
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis,
                            modifier = Modifier.weight(1f),
                        )
                        RttCapsuleBadge(
                            delayMs = delayMs,
                            testing = testing,
                            dark = dark,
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
                            style = MaterialTheme.typography.bodySmall.copy(fontSize = 13.sp),
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis,
                        )
                        if (providerTag != null) {
                            MiniTag("Provider · $providerTag", MaterialTheme.colorScheme.primary)
                        }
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
                            style = MaterialTheme.typography.labelMedium.copy(fontSize = 12.sp),
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                            maxLines = 1,
                            modifier = Modifier.weight(1f),
                        )
                        Text(
                            text = "↑ ${formatPeakSpeed(peakUp)}",
                            style = MaterialTheme.typography.bodySmall.copy(
                                fontSize = 12.5.sp,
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
                                fontSize = 12.5.sp,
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
                            dark = dark,
                            onClick = {
                                onDismiss()
                                onEditNode?.invoke()
                            },
                        )
                    }
                    if (canEditGroup) {
                        SurgeContextActionRow(
                            label = "编辑策略组...",
                            dark = dark,
                            onClick = {
                                onDismiss()
                                onEditGroup?.invoke()
                            },
                        )
                    }
                    if (canDuplicate) {
                        SurgeContextActionRow(
                            label = "创建副本",
                            dark = dark,
                            onClick = {
                                onDismiss()
                                onDuplicateNode?.invoke()
                            },
                        )
                    }
                    if (canCopyConfig) {
                        SurgeContextActionRow(
                            label = "复制代理配置行",
                            dark = dark,
                            onClick = {
                                onDismiss()
                                onCopyConfigLine?.invoke()
                            },
                        )
                    }
                    if (canCopyLink) {
                        SurgeContextActionRow(
                            label = "复制分享链接",
                            dark = dark,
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
                            dark = dark,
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
                    dark = dark,
                    enabled = !testing,
                    trailing = if (testing) {
                        {
                            CircularProgressIndicator(
                                modifier = Modifier.size(14.dp),
                                strokeWidth = 1.8.dp,
                                color = MaterialTheme.colorScheme.primary,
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
                    dark = dark,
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
private fun TrafficMetricColumn(
    label: String,
    value: String,
    modifier: Modifier = Modifier,
) {
    Column(modifier = modifier, verticalArrangement = Arrangement.spacedBy(3.dp)) {
        Text(
            text = label,
            style = MaterialTheme.typography.labelSmall.copy(fontSize = 11.5.sp),
            color = MaterialTheme.colorScheme.onSurfaceVariant,
            maxLines = 1,
        )
        Text(
            text = value,
            style = MaterialTheme.typography.titleMedium.copy(
                fontSize = 16.5.sp,
                fontFeatureSettings = "tnum",
                letterSpacing = (-0.2).sp,
            ),
            fontWeight = FontWeight.Bold,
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
    dark: Boolean,
    onClick: () -> Unit,
) {
    val (bgColor, textColor, label) = when {
        testing -> Triple(
            MaterialTheme.colorScheme.primary.copy(alpha = if (dark) 0.22f else 0.14f),
            MaterialTheme.colorScheme.primary,
            "测速中",
        )
        delayMs == null -> Triple(
            MaterialTheme.colorScheme.onSurface.copy(alpha = if (dark) 0.10f else 0.08f),
            MaterialTheme.colorScheme.onSurfaceVariant,
            "未测速",
        )
        delayMs == -1 -> Triple(
            MaterialTheme.colorScheme.error.copy(alpha = if (dark) 0.24f else 0.14f),
            if (dark) Color(0xFFFF6961) else Color(0xFFD70015),
            "超时",
        )
        delayMs <= 0 -> Triple(
            MaterialTheme.colorScheme.error.copy(alpha = if (dark) 0.24f else 0.14f),
            if (dark) Color(0xFFFF6961) else Color(0xFFD70015),
            "失败",
        )
        delayMs < 150 -> Triple(
            Color(0xFF28A745).copy(alpha = if (dark) 0.28f else 0.16f),
            if (dark) Color(0xFF6BE884) else Color(0xFF1B8038),
            "RTT $delayMs ms",
        )
        delayMs <= 400 -> Triple(
            SurgePalette.amber.copy(alpha = if (dark) 0.24f else 0.18f),
            if (dark) Color(0xFFFFC966) else Color(0xFF946200),
            "RTT $delayMs ms",
        )
        else -> Triple(
            SurgePalette.coral.copy(alpha = if (dark) 0.24f else 0.16f),
            if (dark) Color(0xFFFF8A65) else Color(0xFFC43E00),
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
                fontSize = 12.5.sp,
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
    dark: Boolean,
    destructive: Boolean = false,
    enabled: Boolean = true,
    trailing: (@Composable () -> Unit)? = null,
    onClick: () -> Unit,
) {
    val interaction = remember { MutableInteractionSource() }
    val pressed by interaction.collectIsPressedAsState()
    val pressBg = when {
        !pressed -> Color.Transparent
        dark -> Color.White.copy(alpha = 0.09f)
        else -> Color.Black.copy(alpha = 0.06f)
    }
    val textColor = when {
        !enabled -> MaterialTheme.colorScheme.onSurface.copy(alpha = 0.45f)
        destructive -> MaterialTheme.colorScheme.error
        else -> MaterialTheme.colorScheme.onSurface
    }

    Row(
        modifier = Modifier
            .fillMaxWidth()
            .padding(horizontal = 6.dp)
            .clip(RoundedCornerShape(10.dp))
            .background(pressBg)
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
            style = MaterialTheme.typography.bodyLarge.copy(fontSize = 16.sp),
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

/**
 * Interactive proxy node diagnostics sheet backed by Concord's native `delay.test`,
 * `dns.lookup`, `probe.outboundIp` + `geo.lookup`, and `probe.http` RPCs.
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
) {
    val scope = rememberCoroutineScope()
    val haptics = LocalHapticFeedback.current
    val dark = MaterialTheme.colorScheme.background.luminance() < 0.5f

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

    val serverHost = node?.server?.trim().orEmpty()
    val needsDns = serverHost.isNotEmpty() && !ProxyConfigLineFormatter.isIpLiteral(serverHost)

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
    }

    val cardBg = if (dark) Color(0xFF23242B) else Color(0xFFF2F2F7)
    val cardBorder = if (dark) Color.White.copy(alpha = 0.08f) else Color.Black.copy(alpha = 0.06f)

    ConcordSheet(title = "诊断工具", skipPartiallyExpanded = true, onDismiss = onDismiss) {
        Column(
            modifier = Modifier
                .fillMaxWidth()
                .heightIn(max = 560.dp)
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
                        fontWeight = FontWeight.Bold,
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
                        style = MaterialTheme.typography.labelMedium.copy(fontFamily = FontFamily.Monospace),
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis,
                    )
                }
                RttCapsuleBadge(
                    delayMs = delayMs,
                    testing = testingDelay,
                    dark = dark,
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
                            ),
                        )
                    },
                )
            }

            // 1. Outbound IP & GeoIP
            DiagCard(title = "出口 IP 与归属", bg = cardBg, border = cardBorder, loading = ipLoading) {
                when {
                    ipError != null -> DiagErrorText(ipError!!)
                    ipResult != null -> {
                        val r = ipResult!!
                        if (!r.error.isNullOrBlank() && r.ip.isBlank()) {
                            DiagErrorText(r.error)
                        } else {
                            DiagKvRow("出口 IP", r.ip.ifBlank { "未知" }, monospace = true)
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
                                DiagKvRow("探测耗时", "${r.delayMs} ms", tabular = true)
                            }
                        }
                    }
                    !ipLoading -> Text("等待探测…", style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
                }
            }

            // 2. Server DNS Resolution
            if (serverHost.isNotEmpty()) {
                DiagCard(title = "节点域名解析", bg = cardBg, border = cardBorder, loading = dnsLoading) {
                    when {
                        !needsDns -> DiagKvRow("服务器地址", "$serverHost（IP 直连，无需 DNS 解析）", monospace = true)
                        dnsError != null -> DiagErrorText(dnsError!!)
                        dnsResult != null -> {
                            val d = dnsResult!!
                            DiagKvRow("域名", d.query, monospace = true)
                            DiagKvRow(
                                "解析结果",
                                if (d.addresses.isEmpty()) "无记录 (${d.rcode.ifBlank { "EMPTY" }})" else d.addresses.joinToString(", "),
                                monospace = true,
                            )
                            val source = when {
                                d.hostsHit -> "Hosts"
                                !d.upstream.isNullOrBlank() -> d.upstream
                                else -> "系统 / 默认"
                            }
                            DiagKvRow(
                                "来源 / 耗时",
                                "$source · ${d.delayMs} ms" + if (d.cached) " (缓存)" else "",
                                tabular = true,
                            )
                        }
                        !dnsLoading -> Text("等待解析…", style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
                    }
                }
            }

            // 3. HTTP Connectivity Probe
            DiagCard(title = "HTTP 连通性探测", bg = cardBg, border = cardBorder, loading = httpLoading) {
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
                                Icon(
                                    imageVector = if (okStatus) Icons.Rounded.CheckCircle else Icons.Rounded.ErrorOutline,
                                    contentDescription = null,
                                    tint = if (okStatus) SurgePalette.green else SurgePalette.amber,
                                    modifier = Modifier.size(16.dp),
                                )
                                Text(
                                    text = buildString {
                                        append("HTTP ${h.status ?: "--"}")
                                        h.delayMs?.let { append(" · $it ms") }
                                    },
                                    style = MaterialTheme.typography.titleSmall.copy(fontFeatureSettings = "tnum"),
                                    fontWeight = FontWeight.SemiBold,
                                    color = if (okStatus) SurgePalette.green else MaterialTheme.colorScheme.onSurface,
                                )
                            }
                            if (h.chains.isNotEmpty()) {
                                DiagKvRow("链路", h.chains.joinToString(" → "))
                            }
                            if (h.finalUrl.isNotBlank() && h.finalUrl != h.url) {
                                DiagKvRow("最终 URL", h.finalUrl, monospace = true)
                            }
                        }
                    }
                    !httpLoading -> Text("选择预设或输入 URL 发起探测", style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
                }
            }

            // 4. Session telemetry recap
            DiagCard(title = "会话统计", bg = cardBg, border = cardBorder, loading = false) {
                val s = stats
                DiagKvRow(
                    "流量（总 / ↑ / ↓）",
                    "${Formatters.formatBytes(s?.totalBytes ?: 0L)}  (↑ ${Formatters.formatBytes(s?.uploadBytes ?: 0L)} · ↓ ${Formatters.formatBytes(s?.downloadBytes ?: 0L)})",
                    tabular = true,
                )
                DiagKvRow(
                    "最高速度",
                    "↑ ${formatPeakSpeed(s?.peakUploadBps ?: 0L)}   ↓ ${formatPeakSpeed(s?.peakDownloadBps ?: 0L)}",
                    tabular = true,
                )
                DiagKvRow(
                    "请求 / 活跃连接",
                    "${s?.hits ?: 0L} 次 · ${s?.activeCount ?: 0} 活跃",
                    tabular = true,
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
private fun DiagCard(
    title: String,
    bg: Color,
    border: Color,
    loading: Boolean,
    content: @Composable () -> Unit,
) {
    val shape = RoundedCornerShape(14.dp)
    Column(
        modifier = Modifier
            .fillMaxWidth()
            .clip(shape)
            .background(bg)
            .border(BorderStroke(0.55.dp, border), shape)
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
                    color = MaterialTheme.colorScheme.primary,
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
    monospace: Boolean = false,
    tabular: Boolean = false,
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
            style = MaterialTheme.typography.bodySmall.copy(
                fontFamily = if (monospace) FontFamily.Monospace else FontFamily.Default,
                fontFeatureSettings = if (tabular || monospace) "tnum" else null,
            ),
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
            imageVector = Icons.Rounded.ErrorOutline,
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
