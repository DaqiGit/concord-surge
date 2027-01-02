package io.concordsurge.ui.settings

import android.content.ClipData
import android.content.ClipboardManager
import android.content.Context
import androidx.compose.foundation.background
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
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.outlined.Cable
import androidx.compose.material.icons.outlined.CellTower
import androidx.compose.material.icons.outlined.Code
import androidx.compose.material.icons.outlined.ContentCopy
import androidx.compose.material.icons.outlined.Download
import androidx.compose.material.icons.outlined.Hub
import androidx.compose.material.icons.outlined.Lan
import androidx.compose.material.icons.outlined.PhoneAndroid
import androidx.compose.material.icons.outlined.Terminal
import androidx.compose.material.icons.outlined.Visibility
import androidx.compose.material.icons.outlined.VisibilityOff
import androidx.compose.material.icons.outlined.Wifi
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
import androidx.compose.runtime.mutableLongStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalHapticFeedback
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import io.concordsurge.shared.model.CONTROLLER_ANY_ADDRESS
import io.concordsurge.shared.model.CONTROLLER_LOOPBACK_ADDRESS
import io.concordsurge.shared.model.ControllerAccessMode
import io.concordsurge.shared.model.ControllerConfig
import io.concordsurge.shared.model.ControllerNetworkAddress
import io.concordsurge.shared.model.ControllerState
import io.concordsurge.shared.model.ControllerStatus
import io.concordsurge.shared.model.MAX_CONTROLLER_PORT
import io.concordsurge.shared.model.MIN_CONTROLLER_PORT
import io.concordsurge.shared.model.formatControllerHostForUrl
import io.concordsurge.ui.ConcordDialog
import io.concordsurge.ui.ConfirmDialog
import io.concordsurge.ui.EmptyState
import io.concordsurge.ui.Formatters
import io.concordsurge.ui.ListBottomPadding
import io.concordsurge.ui.SurgeEndpointRow
import io.concordsurge.ui.SurgeFormActionRow
import io.concordsurge.ui.SurgeFormNavRow
import io.concordsurge.ui.SurgeFormPickerRow
import io.concordsurge.ui.SurgeFormSwitchRow
import io.concordsurge.ui.SurgeIndentedDivider
import io.concordsurge.ui.SurgeInsetGroup
import io.concordsurge.ui.SurgeListRow
import io.concordsurge.ui.SurgePillButton
import io.concordsurge.ui.SurgeSecondaryPage
import io.concordsurge.ui.SurgeTextField
import io.concordsurge.ui.theme.SurgeAlpha
import io.concordsurge.ui.theme.SurgeHaptics.tick
import io.concordsurge.ui.theme.extraColors
import io.concordsurge.ui.theme.telemetryColors
import kotlinx.coroutines.delay
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.put
import kotlinx.serialization.json.putJsonObject

private val prettyJson = Json { prettyPrint = true }

private val BIND_OPTIONS = listOf(
    CONTROLLER_LOOPBACK_ADDRESS to "仅本机 (127.0.0.1)",
    CONTROLLER_ANY_ADDRESS to "局域网与 Tailscale (0.0.0.0)",
)

internal data class ControllerEndpointCandidate(
    val host: String,
    val label: String,
    val isTailscale: Boolean,
    val selectable: Boolean,
    val badge: String? = null,
    val interfaceKind: String = "other",
)

internal data class ResolvedControllerEndpoints(
    val candidates: List<ControllerEndpointCandidate>,
    val active: ControllerEndpointCandidate?,
    val fallbackNotice: String? = null,
)

internal fun formatLocalInterfaceLabel(item: ControllerNetworkAddress): String {
    val iface = item.interfaceName.trim()
    val prefix = when (item.kind) {
        "wifi" -> "Wi-Fi"
        "ethernet" -> "以太网"
        "cellular" -> "蜂窝网络"
        else -> if (iface.isNotEmpty()) "其他网络" else "局域网地址"
    }
    return if (iface.isNotEmpty()) "$prefix · $iface" else prefix
}

internal fun resolveControllerEndpoints(
    config: ControllerConfig,
    status: ControllerStatus,
    preferredHost: String?,
): ResolvedControllerEndpoints {
    if (!config.isLan) {
        val loopback = ControllerEndpointCandidate(
            host = CONTROLLER_LOOPBACK_ADDRESS,
            label = "本机回环",
            isTailscale = false,
            selectable = true,
            interfaceKind = "loopback",
        )
        return ResolvedControllerEndpoints(candidates = listOf(loopback), active = loopback)
    }

    val candidates = buildList {
        status.tailscaleIps.forEach { ip ->
            add(
                ControllerEndpointCandidate(
                    host = ip,
                    label = if (':' in ip) "Tailscale IPv6" else "Tailscale IPv4",
                    isTailscale = true,
                    selectable = status.tailscaleControllerExposed,
                    badge = if (!status.tailscaleControllerExposed) "未放行" else null,
                    interfaceKind = "tailscale",
                ),
            )
        }
        val localItems = if (status.localInterfaces.isNotEmpty()) {
            status.localInterfaces
        } else {
            status.localIps.map { ControllerNetworkAddress(address = it) }
        }
        localItems.forEach { item ->
            add(
                ControllerEndpointCandidate(
                    host = item.address,
                    label = formatLocalInterfaceLabel(item),
                    isTailscale = false,
                    selectable = true,
                    interfaceKind = item.kind,
                ),
            )
        }
    }

    val selectable = candidates.filter { it.selectable }
    val defaultCandidate = selectable.firstOrNull { it.isTailscale && ':' !in it.host }
        ?: selectable.firstOrNull { it.isTailscale }
        ?: selectable.firstOrNull()

    if (preferredHost.isNullOrBlank()) {
        return ResolvedControllerEndpoints(candidates = candidates, active = defaultCandidate)
    }

    val matchedSelectable = selectable.firstOrNull { it.host == preferredHost }
    if (matchedSelectable != null) {
        return ResolvedControllerEndpoints(candidates = candidates, active = matchedSelectable)
    }

    // Selected address vanished or its Tailscale inbound port exposure was turned off: fall back & warn explicitly.
    val unexposedTailscale = candidates.firstOrNull { it.host == preferredHost && it.isTailscale && !it.selectable }
    val notice = when {
        unexposedTailscale != null && defaultCandidate != null ->
            "Tailscale 入站端口未放行，当前配置地址已自动切换为 ${defaultCandidate.label}。"
        unexposedTailscale != null ->
            "Tailscale 入站端口未放行，当前暂无其他可用局域网地址。"
        defaultCandidate != null ->
            "原选地址 $preferredHost 已不可用，当前配置地址已自动切换为 ${defaultCandidate.label}。"
        else ->
            "原选地址 $preferredHost 已不可用，当前暂无可用局域网地址。"
    }
    return ResolvedControllerEndpoints(
        candidates = candidates,
        active = defaultCandidate,
        fallbackNotice = notice,
    )
}

internal enum class ExportStatusTone {
    HEALTHY,
    FLOW,
    NEUTRAL,
}

internal data class RequestExportTelemetryUi(
    val badgeLabel: String,
    val badgeTone: ExportStatusTone,
    val bufferSummary: String,
    val bufferFraction: Float,
    val latestSeqText: String,
    val totalServedText: String,
    val lastPollText: String,
    val instanceShortId: String?,
)

internal fun buildRequestExportEndpointUrl(baseUrl: String): String {
    val clean = baseUrl.trim().trimEnd('/')
    return "$clean/api/v1/connections/export"
}

/**
 * Generates a Termux / macOS launch command referencing a mode-600 token file rather than
 * embedding the raw controller token in shell command arguments.
 */
internal fun buildCollectorLaunchCommand(
    baseUrl: String,
    waitMs: Int = 25_000,
    tokenFile: String = "\$HOME/.config/concord-collector/token",
): String {
    val cleanUrl = baseUrl.trim().trimEnd('/')
    val safeWaitMs = waitMs.coerceIn(0, 30_000)
    return buildString {
        append("CONCORD_BASE_URL=\"").append(cleanUrl).append("\" \\\n")
        append("CONCORD_TOKEN_FILE=\"").append(tokenFile).append("\" \\\n")
        append("CONCORD_WAIT_MS=").append(safeWaitMs).append(" \\\n")
        append("  ./tools/request-collector/termux-start.sh")
    }
}

internal fun formatExportLastPollTime(
    lastPollAtMs: Long,
    nowMs: Long = System.currentTimeMillis(),
): String {
    if (lastPollAtMs <= 0L) return "尚未采集"
    val deltaMs = nowMs - lastPollAtMs
    return when {
        deltaMs < 0L -> Formatters.formatClock(lastPollAtMs)
        deltaMs < 5_000L -> "刚刚"
        deltaMs < 60_000L -> "${deltaMs / 1_000L} 秒前"
        deltaMs < 3_600_000L -> "${deltaMs / 60_000L} 分钟前"
        deltaMs < 86_400_000L -> "${deltaMs / 3_600_000L} 小时前"
        else -> "${deltaMs / 86_400_000L} 天前"
    }
}

internal fun summarizeRequestExportTelemetry(
    status: ControllerStatus,
    enabled: Boolean,
    nowMs: Long = System.currentTimeMillis(),
): RequestExportTelemetryUi {
    val capacity = status.exportBufferCapacity.coerceAtLeast(1)
    val buffered = status.exportBufferedCount.coerceAtLeast(0)
    val fraction = (buffered.toFloat() / capacity.toFloat()).coerceIn(0f, 1f)
    val waiters = status.exportActiveWaiters.coerceAtLeast(0)
    val (label, tone) = when {
        !enabled -> "已关闭" to ExportStatusTone.NEUTRAL
        waiters > 1 -> "长轮询连接中 ($waiters)" to ExportStatusTone.HEALTHY
        waiters == 1 -> "长轮询连接中" to ExportStatusTone.HEALTHY
        status.running -> "等待采集" to ExportStatusTone.FLOW
        else -> "已开启" to ExportStatusTone.NEUTRAL
    }
    return RequestExportTelemetryUi(
        badgeLabel = label,
        badgeTone = tone,
        bufferSummary = "$buffered / $capacity",
        bufferFraction = fraction,
        latestSeqText = "#${status.exportLatestSeq.coerceAtLeast(0L)}",
        totalServedText = "${status.exportTotalServed.coerceAtLeast(0L)} 条",
        lastPollText = formatExportLastPollTime(status.exportLastPollAtMs, nowMs),
        instanceShortId = status.exportInstanceId?.trim()?.takeIf { it.isNotEmpty() }?.take(8),
    )
}

private fun endpointIcon(kind: String): ImageVector = when (kind) {
    "tailscale" -> Icons.Outlined.Hub
    "wifi" -> Icons.Outlined.Wifi
    "ethernet" -> Icons.Outlined.Cable
    "cellular" -> Icons.Outlined.CellTower
    "loopback" -> Icons.Outlined.PhoneAndroid
    else -> Icons.Outlined.Lan
}

@Composable
fun ControllerSettingsScreen(
    state: ControllerState?,
    busy: Boolean,
    onBack: () -> Unit,
    onUpdateConfig: (
        enabled: Boolean?,
        bindAddress: String?,
        port: Int?,
        keepAlive: Boolean?,
        accessMode: ControllerAccessMode?,
        redactSecrets: Boolean?,
        requestExportEnabled: Boolean?,
    ) -> Unit,
    onRegenerateToken: () -> Unit,
    onOpenTailscale: () -> Unit,
    onToast: (String) -> Unit,
) {
    val context = LocalContext.current
    val haptics = LocalHapticFeedback.current
    var showToken by remember { mutableStateOf(false) }
    var portDialogOpen by remember { mutableStateOf(false) }
    var regenerateConfirmOpen by remember { mutableStateOf(false) }
    var preferredHost by remember { mutableStateOf<String?>(null) }
    var persistedFallbackNotice by remember { mutableStateOf<String?>(null) }

    fun copy(label: String, text: String, toast: String) {
        val cm = context.getSystemService(Context.CLIPBOARD_SERVICE) as? ClipboardManager ?: return
        cm.setPrimaryClip(ClipData.newPlainText(label, text))
        onToast(toast)
    }

    SurgeSecondaryPage(
        title = "远程控制 (MCP / CLI)",
        subtitle = state?.let {
            if (it.status.running) "运行中 · ${it.status.bindAddress}:${it.status.port}" else "未运行"
        },
        onBack = onBack,
    ) { padding ->
        if (state == null) {
            Box(Modifier.fillMaxSize().padding(padding)) {
                EmptyState("正在读取控制器状态", loading = true)
            }
            return@SurgeSecondaryPage
        }

        val config = state.config
        val status = state.status
        val problem = if (config.enabled) {
            when (status.errorCode) {
                null -> null
                "bind_failed" -> "无法监听端口 ${config.port}，请检查端口是否被占用。"
                "background_start_refused" -> "系统拒绝在后台启动前台服务，请在前台重新开启开关。"
                else -> status.error
            }
        } else {
            null
        }

        val resolved = remember(config, status, preferredHost) {
            resolveControllerEndpoints(config, status, preferredHost)
        }
        LaunchedEffect(resolved.fallbackNotice, resolved.active?.host) {
            val notice = resolved.fallbackNotice
            if (notice != null) {
                persistedFallbackNotice = notice
                preferredHost = resolved.active?.host
            }
        }
        LaunchedEffect(status.tailscaleControllerExposed) {
            if (status.tailscaleControllerExposed) {
                persistedFallbackNotice = null
            }
        }
        val activeFallbackNotice = resolved.fallbackNotice ?: persistedFallbackNotice
        val activeCandidate = resolved.active
        val baseUrl = config.baseUrl(status.localIps, preferredHost = activeCandidate?.host)
        val exportEndpointUrl = buildRequestExportEndpointUrl(baseUrl)
        val collectorLaunchCommand = buildCollectorLaunchCommand(baseUrl)
        var telemetryNowMs by remember { mutableLongStateOf(System.currentTimeMillis()) }
        LaunchedEffect(config.requestExportEnabled) {
            telemetryNowMs = System.currentTimeMillis()
            if (config.requestExportEnabled) {
                while (true) {
                    delay(5_000L)
                    telemetryNowMs = System.currentTimeMillis()
                }
            }
        }
        LaunchedEffect(status.exportLastPollAtMs, status.exportLatestSeq, status.exportActiveWaiters) {
            telemetryNowMs = System.currentTimeMillis()
        }
        val exportTelemetry = summarizeRequestExportTelemetry(
            status = status,
            enabled = config.requestExportEnabled,
            nowMs = telemetryNowMs,
        )
        val maskedToken = if (config.token.length >= 8) {
            "••••••••${config.token.takeLast(4)}"
        } else {
            "••••••••"
        }

        LazyColumn(
            modifier = Modifier.fillMaxSize().padding(padding),
            contentPadding = PaddingValues(start = 16.dp, end = 16.dp, top = 8.dp, bottom = ListBottomPadding),
            verticalArrangement = Arrangement.spacedBy(22.dp),
        ) {
            if (busy) {
                item(key = "busy") {
                    LinearProgressIndicator(modifier = Modifier.fillMaxWidth())
                }
            }

            // 1. Service control & status
            item(key = "service") {
                val footer = buildString {
                    if (!problem.isNullOrBlank()) {
                        append(problem)
                        append("\n")
                    }
                    append("同一端口同时提供 /api/v1/* REST API 与标准 Streamable HTTP /mcp 端点，供 concord-cli、Alma 或 Claude Code 远程控制与诊断。")
                }
                SurgeInsetGroup(title = "服务", footer = footer) {
                    SurgeFormSwitchRow(
                        title = "启用远程控制",
                        checked = config.enabled,
                        enabled = !busy,
                        onCheckedChange = { onUpdateConfig(it, null, null, null, null, null, null) },
                    )
                    SurgeIndentedDivider(start = 16.dp, end = 16.dp)
                    Row(
                        modifier = Modifier
                            .fillMaxWidth()
                            .heightIn(min = 52.dp)
                            .padding(horizontal = 16.dp, vertical = 12.dp),
                        verticalAlignment = Alignment.CenterVertically,
                    ) {
                        Text("运行状态", style = MaterialTheme.typography.bodyLarge, modifier = Modifier.weight(1f))
                        val dotColor = when {
                            status.running -> MaterialTheme.colorScheme.secondary
                            problem != null -> MaterialTheme.colorScheme.error
                            else -> MaterialTheme.colorScheme.onSurfaceVariant.copy(alpha = 0.48f)
                        }
                        Box(Modifier.size(8.dp).background(dotColor, CircleShape))
                        Spacer(Modifier.width(7.dp))
                        Text(
                            text = when {
                                status.running -> "运行中 (${status.bindAddress}:${status.port})"
                                problem != null -> "启动失败"
                                else -> "已停止"
                            },
                            style = MaterialTheme.typography.bodyMedium.copy(fontFeatureSettings = "tnum"),
                            color = when {
                                status.running -> MaterialTheme.colorScheme.secondary
                                problem != null -> MaterialTheme.colorScheme.error
                                else -> MaterialTheme.colorScheme.onSurfaceVariant
                            },
                        )
                    }
                    SurgeIndentedDivider(start = 16.dp, end = 16.dp)
                    SurgeFormSwitchRow(
                        title = "后台保活",
                        subtitle = "独立于 VPN 保持监听，应用退到后台或停止 VPN 后仍可远程操作。",
                        checked = config.keepAliveInBackground,
                        enabled = !busy,
                        onCheckedChange = { onUpdateConfig(null, null, null, it, null, null, null) },
                    )
                }
            }

            // 1.25 Security & access guardrails
            item(key = "guardrails") {
                val guardFooter = when (config.accessMode) {
                    ControllerAccessMode.READ_ONLY ->
                        "当前为只读模式：仅允许查看状态、日志、规则与诊断，所有修改配置、切换节点和开关 VPN 的操作均会被拒绝。"
                    ControllerAccessMode.FULL_CONTROL ->
                        "当前为完全控制模式：允许远程修改配置、编辑规则、切换节点与开关 VPN。永久修改配置后会发送系统通知。"
                }
                SurgeInsetGroup(title = "安全与权限", footer = guardFooter) {
                    SurgeFormPickerRow(
                        title = "访问权限",
                        selected = config.accessMode,
                        options = ControllerAccessMode.entries,
                        optionLabel = { it.label },
                        enabled = !busy,
                        onSelect = { mode ->
                            if (mode != config.accessMode) {
                                onUpdateConfig(null, null, null, null, mode, null, null)
                            }
                        },
                    )
                    SurgeIndentedDivider(start = 16.dp, end = 16.dp)
                    SurgeFormSwitchRow(
                        title = "配置与抓包脱敏",
                        subtitle = "隐藏密码、私钥、订阅链接与认证头，并在回写配置时自动保护原密钥。",
                        checked = config.redactSecrets,
                        enabled = !busy,
                        onCheckedChange = { onUpdateConfig(null, null, null, null, null, it, null) },
                    )
                }
            }

            // 1.5 Read-only incremental request export & live collector telemetry
            item(key = "request-export") {
                val telemetry = MaterialTheme.telemetryColors
                val extras = MaterialTheme.extraColors
                val exportFooter = buildString {
                    if (config.requestExportEnabled) {
                        append("只读接口 GET /api/v1/connections/export 支持增量游标、长轮询 (wait_ms)、gzip 与 Keep-Alive。")
                        if (exportTelemetry.instanceShortId != null) {
                            append(" 当前导出实例 ")
                            append(exportTelemetry.instanceShortId)
                            append("。")
                        }
                    } else {
                        append("关闭时不缓存未折叠原始连接事件，零额外内存占用；开启后即可供远端采集器持续拉取历史请求。")
                    }
                }
                SurgeInsetGroup(title = "请求增量导出", footer = exportFooter) {
                    SurgeFormSwitchRow(
                        title = "请求增量导出",
                        subtitle = "只读增量游标导出，支持长轮询 / gzip / Keep-Alive，供远端设备持续归档未折叠的完整上网记录，不影响本地清空记录。",
                        checked = config.requestExportEnabled,
                        enabled = !busy,
                        onCheckedChange = { onUpdateConfig(null, null, null, null, null, null, it) },
                    )
                    if (config.requestExportEnabled) {
                        val badgeColor = when (exportTelemetry.badgeTone) {
                            ExportStatusTone.HEALTHY -> telemetry.healthy
                            ExportStatusTone.FLOW -> telemetry.flow
                            ExportStatusTone.NEUTRAL -> telemetry.direct
                        }
                        val barColor = when {
                            exportTelemetry.bufferFraction >= 0.95f -> telemetry.critical
                            exportTelemetry.bufferFraction >= 0.80f -> telemetry.caution
                            else -> telemetry.flow
                        }
                        SurgeIndentedDivider(start = 16.dp, end = 16.dp)
                        Column(
                            modifier = Modifier
                                .fillMaxWidth()
                                .padding(horizontal = 16.dp, vertical = 12.dp),
                            verticalArrangement = Arrangement.spacedBy(10.dp),
                        ) {
                            Row(
                                modifier = Modifier.fillMaxWidth(),
                                verticalAlignment = Alignment.CenterVertically,
                            ) {
                                Text(
                                    text = "导出状态",
                                    style = MaterialTheme.typography.bodyMedium,
                                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                                    modifier = Modifier.weight(1f),
                                )
                                Surface(
                                    shape = CircleShape,
                                    color = badgeColor.copy(alpha = SurgeAlpha.Tint),
                                ) {
                                    Row(
                                        modifier = Modifier.padding(horizontal = 10.dp, vertical = 4.dp),
                                        verticalAlignment = Alignment.CenterVertically,
                                        horizontalArrangement = Arrangement.spacedBy(6.dp),
                                    ) {
                                        Box(
                                            modifier = Modifier
                                                .size(6.dp)
                                                .background(badgeColor, CircleShape),
                                        )
                                        Text(
                                            text = exportTelemetry.badgeLabel,
                                            style = MaterialTheme.typography.labelMedium,
                                            fontWeight = FontWeight.Medium,
                                            color = badgeColor,
                                        )
                                    }
                                }
                            }

                            Column(verticalArrangement = Arrangement.spacedBy(6.dp)) {
                                Row(
                                    modifier = Modifier.fillMaxWidth(),
                                    horizontalArrangement = Arrangement.SpaceBetween,
                                    verticalAlignment = Alignment.CenterVertically,
                                ) {
                                    Text(
                                        text = "缓冲进度 · ${exportTelemetry.bufferSummary}",
                                        style = MaterialTheme.typography.bodySmall.copy(fontFeatureSettings = "tnum"),
                                        color = MaterialTheme.colorScheme.onSurface,
                                    )
                                    Text(
                                        text = "最新序号 ${exportTelemetry.latestSeqText}",
                                        style = MaterialTheme.typography.labelMedium.copy(
                                            fontFamily = FontFamily.Monospace,
                                            fontFeatureSettings = "tnum",
                                        ),
                                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                                    )
                                }
                                Box(
                                    modifier = Modifier
                                        .fillMaxWidth()
                                        .height(4.dp)
                                        .clip(CircleShape)
                                        .background(extras.separator),
                                ) {
                                    if (exportTelemetry.bufferFraction > 0f) {
                                        Box(
                                            modifier = Modifier
                                                .fillMaxWidth(exportTelemetry.bufferFraction)
                                                .fillMaxHeight()
                                                .clip(CircleShape)
                                                .background(barColor),
                                        )
                                    }
                                }
                            }

                            Row(
                                modifier = Modifier.fillMaxWidth(),
                                horizontalArrangement = Arrangement.SpaceBetween,
                                verticalAlignment = Alignment.CenterVertically,
                            ) {
                                Column(verticalArrangement = Arrangement.spacedBy(2.dp)) {
                                    Text(
                                        text = "已导出总计",
                                        style = MaterialTheme.typography.labelSmall,
                                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                                    )
                                    Text(
                                        text = exportTelemetry.totalServedText,
                                        style = MaterialTheme.typography.bodyMedium.copy(fontFeatureSettings = "tnum"),
                                        fontWeight = FontWeight.Medium,
                                        color = MaterialTheme.colorScheme.onSurface,
                                    )
                                }
                                Column(
                                    horizontalAlignment = Alignment.End,
                                    verticalArrangement = Arrangement.spacedBy(2.dp),
                                ) {
                                    Text(
                                        text = "最近采集",
                                        style = MaterialTheme.typography.labelSmall,
                                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                                    )
                                    Text(
                                        text = exportTelemetry.lastPollText,
                                        style = MaterialTheme.typography.bodyMedium.copy(fontFeatureSettings = "tnum"),
                                        fontWeight = FontWeight.Medium,
                                        color = MaterialTheme.colorScheme.onSurface,
                                    )
                                }
                            }
                        }

                        SurgeIndentedDivider(start = 16.dp, end = 16.dp)
                        SurgeListRow(
                            title = "复制导出接口地址",
                            summary = exportEndpointUrl,
                            icon = Icons.Outlined.Download,
                            trailing = {
                                Icon(
                                    imageVector = Icons.Outlined.ContentCopy,
                                    contentDescription = "复制导出接口地址",
                                    tint = MaterialTheme.colorScheme.onSurfaceVariant,
                                    modifier = Modifier.size(19.dp),
                                )
                            },
                            onClick = {
                                haptics.tick()
                                copy("Request Export URL", exportEndpointUrl, "已复制导出接口地址")
                            },
                        )
                        SurgeIndentedDivider()
                        SurgeListRow(
                            title = "复制采集器启动命令",
                            summary = "Termux / macOS 长轮询启动脚本（引用 token 文件，不含明文令牌）",
                            icon = Icons.Outlined.Terminal,
                            trailing = {
                                Icon(
                                    imageVector = Icons.Outlined.ContentCopy,
                                    contentDescription = "复制采集器启动命令",
                                    tint = MaterialTheme.colorScheme.onSurfaceVariant,
                                    modifier = Modifier.size(19.dp),
                                )
                            },
                            onClick = {
                                haptics.tick()
                                copy(
                                    "Collector Launch Command",
                                    collectorLaunchCommand,
                                    "已复制采集器启动命令 ($baseUrl)",
                                )
                            },
                        )
                    }
                }
            }

            // 2. Listen address & port
            item(key = "connection") {
                val footer = if (config.isLan) {
                    "当前监听 0.0.0.0（明文 HTTP），请仅在受信任的局域网或 Tailscale 网络下使用，并妥善保管访问令牌。"
                } else {
                    "仅本机监听时，可通过 USB 连接电脑并用 concord-cli --adb 自动端口转发（或 adb forward tcp:${config.port} tcp:${config.port}）。"
                }
                SurgeInsetGroup(title = "监听设置", footer = footer) {
                    val selectedBind = BIND_OPTIONS.firstOrNull { it.first == config.bindAddress } ?: BIND_OPTIONS.first()
                    SurgeFormPickerRow(
                        title = "监听范围",
                        selected = selectedBind,
                        options = BIND_OPTIONS,
                        optionLabel = { it.second },
                        enabled = !busy,
                        onSelect = {
                            persistedFallbackNotice = null
                            onUpdateConfig(null, it.first, null, null, null, null, null)
                        },
                    )
                    SurgeIndentedDivider(start = 16.dp, end = 16.dp)
                    SurgeFormNavRow(
                        title = "端口",
                        value = config.port.toString(),
                        enabled = !busy,
                        onClick = { portDialogOpen = true },
                    )
                }
            }

            // 3. Access Endpoints (dedicated two-line SurgeEndpointRow: full monospace address + independent copy)
            item(key = "endpoints") {
                val endpointsFooter = buildString {
                    if (!activeFallbackNotice.isNullOrBlank()) {
                        append(activeFallbackNotice)
                        append("\n")
                    }
                    if (config.isLan) {
                        append("点击地址行可设为当前配置地址，点击右侧图标仅复制 URL。")
                        if (status.tailscaleIps.isNotEmpty()) {
                            append(
                                if (status.tailscaleControllerExposed) {
                                    " Tailscale 加密内网已放行入站端口 ${config.port}。"
                                } else {
                                    " 检测到 Tailscale 地址但未放行入站端口 ${config.port}，已暂停自动选用。"
                                },
                            )
                        }
                    } else {
                        append("仅本机监听模式下，客户端配置将默认指向本机回环地址，配合 USB ADB 转发使用。")
                    }
                }
                SurgeInsetGroup(title = "接入地址", footer = endpointsFooter) {
                    if (resolved.candidates.isEmpty()) {
                        Text(
                            text = "当前未检测到可用局域网或 Tailscale 地址",
                            style = MaterialTheme.typography.bodySmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                            modifier = Modifier.padding(horizontal = 16.dp, vertical = 14.dp),
                        )
                    } else {
                        resolved.candidates.forEachIndexed { index, candidate ->
                            val icon = endpointIcon(candidate.interfaceKind)
                            val formattedHost = formatControllerHostForUrl(candidate.host)
                            val endpointText = "$formattedHost:${config.port}"
                            val urlText = "http://$endpointText"
                            val isSelected = candidate.selectable && activeCandidate?.host == candidate.host
                            SurgeEndpointRow(
                                title = candidate.label,
                                endpoint = endpointText,
                                icon = icon,
                                badge = candidate.badge,
                                badgeColor = MaterialTheme.colorScheme.tertiary,
                                selected = isSelected,
                                onSelect = if (config.isLan && candidate.selectable) {
                                    {
                                        haptics.tick()
                                        preferredHost = candidate.host
                                        persistedFallbackNotice = null
                                    }
                                } else {
                                    null
                                },
                                onCopy = {
                                    haptics.tick()
                                    copy("Controller URL", urlText, "已复制 $urlText")
                                },
                                copyDescription = "复制 ${candidate.label} 地址",
                            )
                            if (index < resolved.candidates.lastIndex) {
                                SurgeIndentedDivider(start = 54.dp)
                            }
                        }
                    }

                    if (config.isLan && status.tailscaleIps.isEmpty()) {
                        if (resolved.candidates.isNotEmpty()) SurgeIndentedDivider(start = 54.dp)
                        SurgeListRow(
                            title = "配置 Tailscale 远程接入",
                            summary = "开启内置 Tailscale 后可跨网远程访问 MCP / CLI",
                            icon = Icons.Outlined.Hub,
                            value = "去配置",
                            onClick = onOpenTailscale,
                        )
                    } else if (config.isLan && status.tailscaleIps.isNotEmpty() && !status.tailscaleControllerExposed) {
                        SurgeIndentedDivider(start = 16.dp, end = 16.dp)
                        SurgeFormNavRow(
                            title = "在 Tailscale 中放行控制器端口",
                            value = "去配置",
                            valueColor = MaterialTheme.colorScheme.primary,
                            onClick = onOpenTailscale,
                        )
                    }
                }
            }

            // 4. Client Configuration (separated from addresses; honest Copy trailing icons instead of chevrons)
            item(key = "clients") {
                SurgeInsetGroup(title = "客户端配置") {
                    Column(
                        modifier = Modifier
                            .fillMaxWidth()
                            .padding(horizontal = 16.dp, vertical = 12.dp),
                        verticalArrangement = Arrangement.spacedBy(3.dp),
                    ) {
                        Text(
                            text = if (activeCandidate != null) {
                                "当前配置地址 · ${activeCandidate.label}"
                            } else {
                                "当前配置地址"
                            },
                            style = MaterialTheme.typography.labelMedium,
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                        )
                        Text(
                            text = baseUrl,
                            style = MaterialTheme.typography.bodySmall.copy(
                                fontFamily = FontFamily.Monospace,
                                fontFeatureSettings = "tnum",
                                lineHeight = 18.sp,
                            ),
                            color = MaterialTheme.colorScheme.onSurface,
                        )
                    }
                    SurgeIndentedDivider(start = 16.dp, end = 16.dp)
                    SurgeListRow(
                        title = "复制 MCP 配置 JSON",
                        summary = "直接粘贴到 Alma / Claude Code / Cursor（Streamable HTTP）",
                        icon = Icons.Outlined.Code,
                        trailing = {
                            Icon(
                                imageVector = Icons.Outlined.ContentCopy,
                                contentDescription = "复制 MCP 配置 JSON",
                                tint = MaterialTheme.colorScheme.onSurfaceVariant,
                                modifier = Modifier.size(19.dp),
                            )
                        },
                        onClick = {
                            haptics.tick()
                            copy("MCP JSON", buildMcpClientJson(baseUrl, config.token), "已复制 MCP 配置 JSON ($baseUrl)")
                        },
                    )
                    SurgeIndentedDivider()
                    SurgeListRow(
                        title = "复制 CLI 配置命令",
                        summary = "保存 concord-cli 连接信息与令牌",
                        icon = Icons.Outlined.Terminal,
                        trailing = {
                            Icon(
                                imageVector = Icons.Outlined.ContentCopy,
                                contentDescription = "复制 CLI 配置命令",
                                tint = MaterialTheme.colorScheme.onSurfaceVariant,
                                modifier = Modifier.size(19.dp),
                            )
                        },
                        onClick = {
                            haptics.tick()
                            val adbFlag = if (config.isLan) " --adb false" else " --adb true"
                            val cmd = "concord-cli config set --url $baseUrl --token ${config.token}$adbFlag"
                            copy("CLI Command", cmd, "已复制 concord-cli 配置命令 ($baseUrl)")
                        },
                    )
                }
            }

            // 5. Access Token (placed after Client Configuration since most users copy full snippets)
            item(key = "token") {
                SurgeInsetGroup(
                    title = "访问令牌 (Token)",
                    footer = "除 /api/v1/ping 外，所有 REST 与 /mcp 请求都必须通过 Authorization: Bearer 或 X-Key 携带此令牌。",
                ) {
                    Row(
                        modifier = Modifier
                            .fillMaxWidth()
                            .heightIn(min = 52.dp)
                            .padding(start = 16.dp, end = 6.dp, top = 6.dp, bottom = 6.dp),
                        verticalAlignment = Alignment.CenterVertically,
                    ) {
                        Text(
                            text = if (showToken) config.token else maskedToken,
                            style = MaterialTheme.typography.bodyMedium.copy(fontFamily = FontFamily.Monospace),
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis,
                            modifier = Modifier.weight(1f),
                        )
                        IconButton(onClick = { showToken = !showToken }) {
                            Icon(
                                imageVector = if (showToken) Icons.Outlined.VisibilityOff else Icons.Outlined.Visibility,
                                contentDescription = if (showToken) "隐藏令牌" else "显示令牌",
                                tint = MaterialTheme.colorScheme.onSurfaceVariant,
                            )
                        }
                        IconButton(onClick = {
                            haptics.tick()
                            copy("Controller Token", config.token, "已复制访问令牌")
                        }) {
                            Icon(
                                imageVector = Icons.Outlined.ContentCopy,
                                contentDescription = "复制令牌",
                                tint = MaterialTheme.colorScheme.onSurfaceVariant,
                            )
                        }
                    }
                    SurgeIndentedDivider(start = 16.dp, end = 16.dp)
                    SurgeFormActionRow(
                        label = "重新生成令牌",
                        color = MaterialTheme.colorScheme.error,
                        enabled = !busy,
                        onClick = { regenerateConfirmOpen = true },
                    )
                }
            }
        }
    }

    if (portDialogOpen && state != null) {
        var portText by remember(state.config.port) { mutableStateOf(state.config.port.toString()) }
        val parsed = portText.trim().toIntOrNull()
        val valid = parsed != null && parsed in MIN_CONTROLLER_PORT..MAX_CONTROLLER_PORT
        ConcordDialog(
            title = "修改控制器端口",
            onDismiss = { portDialogOpen = false },
            confirmButton = {
                SurgePillButton(
                    text = "保存",
                    filled = true,
                    enabled = valid,
                    onClick = {
                        portDialogOpen = false
                        if (parsed != null && parsed != state.config.port) {
                            onUpdateConfig(null, null, parsed, null, null, null, null)
                        }
                    },
                )
            },
            dismissButton = {
                TextButton(onClick = { portDialogOpen = false }) { Text("取消") }
            },
        ) {
            SurgeTextField(
                value = portText,
                onValueChange = { portText = it.filter(Char::isDigit).take(5) },
                label = "端口 ($MIN_CONTROLLER_PORT–$MAX_CONTROLLER_PORT)",
                placeholder = "19091",
                monospace = true,
                keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Number),
                supportingText = if (!valid && portText.isNotEmpty()) {
                    "请输入 $MIN_CONTROLLER_PORT–$MAX_CONTROLLER_PORT 之间的端口号"
                } else {
                    "默认 19091，可与 FlClash-MCP (19090) 共存。"
                },
            )
        }
    }

    if (regenerateConfirmOpen) {
        ConfirmDialog(
            title = "重新生成访问令牌？",
            text = "生成后旧令牌会立即失效，已配置的 concord-cli 与 MCP 客户端需要同步更新。",
            confirm = "重新生成",
            onDismiss = { regenerateConfirmOpen = false },
            onConfirm = {
                regenerateConfirmOpen = false
                onRegenerateToken()
            },
        )
    }
}

private fun buildMcpClientJson(baseUrl: String, token: String): String =
    prettyJson.encodeToString(
        kotlinx.serialization.json.JsonObject.serializer(),
        buildJsonObject {
            putJsonObject("mcpServers") {
                putJsonObject("concord-surge-android") {
                    put("type", "http")
                    put("url", "$baseUrl/mcp")
                    putJsonObject("headers") {
                        put("Authorization", "Bearer $token")
                    }
                }
            }
        },
    )
