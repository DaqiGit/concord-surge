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
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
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
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalHapticFeedback
import androidx.compose.ui.text.font.FontFamily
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
import io.concordsurge.ui.theme.SurgeHaptics.tick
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

            // 1.5 Security & access guardrails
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
                    SurgeIndentedDivider(start = 16.dp, end = 16.dp)
                    SurgeFormSwitchRow(
                        title = "请求增量导出",
                        subtitle = "开启后允许通过只读导出接口拉取未折叠的完整上网记录（含应用、域名、IP、规则与拦截方式）；关闭时不缓存原始事件。",
                        checked = config.requestExportEnabled,
                        enabled = !busy,
                        onCheckedChange = { onUpdateConfig(null, null, null, null, null, null, it) },
                    )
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
