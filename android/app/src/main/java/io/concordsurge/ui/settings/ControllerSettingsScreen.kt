package io.concordsurge.ui.settings

import android.content.ClipData
import android.content.ClipboardManager
import android.content.Context
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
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
import androidx.compose.material.icons.outlined.ContentCopy
import androidx.compose.material.icons.outlined.Visibility
import androidx.compose.material.icons.outlined.VisibilityOff
import androidx.compose.material.icons.rounded.Code
import androidx.compose.material.icons.rounded.Hub
import androidx.compose.material.icons.rounded.Lan
import androidx.compose.material.icons.rounded.Terminal
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import io.concordsurge.shared.model.CONTROLLER_ANY_ADDRESS
import io.concordsurge.shared.model.CONTROLLER_LOOPBACK_ADDRESS
import io.concordsurge.shared.model.ControllerState
import io.concordsurge.shared.model.MAX_CONTROLLER_PORT
import io.concordsurge.shared.model.MIN_CONTROLLER_PORT
import io.concordsurge.ui.ConcordDialog
import io.concordsurge.ui.ConfirmDialog
import io.concordsurge.ui.EmptyState
import io.concordsurge.ui.ListBottomPadding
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
import io.concordsurge.ui.SurgeTints
import io.concordsurge.ui.theme.SurgePalette
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.put
import kotlinx.serialization.json.putJsonObject

private val prettyJson = Json { prettyPrint = true }

private val BIND_OPTIONS = listOf(
    CONTROLLER_LOOPBACK_ADDRESS to "仅本机 (127.0.0.1)",
    CONTROLLER_ANY_ADDRESS to "局域网与 Tailscale (0.0.0.0)",
)

@Composable
fun ControllerSettingsScreen(
    state: ControllerState?,
    busy: Boolean,
    onBack: () -> Unit,
    onUpdateConfig: (enabled: Boolean?, bindAddress: String?, port: Int?, keepAlive: Boolean?) -> Unit,
    onRegenerateToken: () -> Unit,
    onOpenTailscale: () -> Unit,
    onToast: (String) -> Unit,
) {
    val context = LocalContext.current
    var showToken by remember { mutableStateOf(false) }
    var portDialogOpen by remember { mutableStateOf(false) }
    var regenerateConfirmOpen by remember { mutableStateOf(false) }
    var preferredHost by remember { mutableStateOf<String?>(null) }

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
        val allHosts = buildList {
            if (config.isLan) {
                status.tailscaleIps.forEach { add("Tailscale · $it" to it) }
                status.localIps.forEach { add("局域网 · $it" to it) }
            }
        }
        val activeHost = preferredHost?.takeIf { chosen -> allHosts.any { it.second == chosen } }
            ?: status.tailscaleIps.firstOrNull { ':' !in it }?.takeIf { config.isLan && status.tailscaleControllerExposed }
            ?: status.tailscaleIps.firstOrNull()?.takeIf { config.isLan && status.tailscaleControllerExposed }
            ?: status.localIps.firstOrNull()?.takeIf { config.isLan }
        val baseUrl = config.baseUrl(status.localIps, preferredHost = activeHost)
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
                SurgeInsetGroup(title = "控制器服务", footer = footer) {
                    SurgeFormSwitchRow(
                        title = "启用远程控制",
                        checked = config.enabled,
                        enabled = !busy,
                        onCheckedChange = { onUpdateConfig(it, null, null, null) },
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
                            status.running -> SurgePalette.green
                            problem != null -> MaterialTheme.colorScheme.error
                            else -> MaterialTheme.colorScheme.onSurfaceVariant.copy(alpha = 0.5f)
                        }
                        Box(Modifier.size(8.dp).background(dotColor, CircleShape))
                        Spacer(Modifier.width(7.dp))
                        Text(
                            text = when {
                                status.running -> "运行中 (${status.bindAddress}:${status.port})"
                                problem != null -> "启动失败"
                                else -> "已停止"
                            },
                            style = MaterialTheme.typography.bodyMedium,
                            color = when {
                                status.running -> SurgePalette.green
                                problem != null -> MaterialTheme.colorScheme.error
                                else -> MaterialTheme.colorScheme.onSurfaceVariant
                            },
                        )
                    }
                    SurgeIndentedDivider(start = 16.dp, end = 16.dp)
                    SurgeFormSwitchRow(
                        title = "后台保持运行",
                        subtitle = "独立于 VPN 保持监听，应用退到后台或停止 VPN 后仍可远程操作。",
                        checked = config.keepAliveInBackground,
                        enabled = !busy,
                        onCheckedChange = { onUpdateConfig(null, null, null, it) },
                    )
                }
            }

            // 2. Network bind address & port
            item(key = "connection") {
                val footer = if (config.isLan) {
                    "当前监听 0.0.0.0（明文 HTTP），请仅在受信任的局域网或 Tailscale 网络下使用，并妥善保管访问令牌。"
                } else {
                    "仅本机监听时，可通过 USB 连接电脑并用 concord-cli --adb 自动端口转发（或 adb forward tcp:${config.port} tcp:${config.port}）。"
                }
                SurgeInsetGroup(title = "连接设置", footer = footer) {
                    val selectedBind = BIND_OPTIONS.firstOrNull { it.first == config.bindAddress } ?: BIND_OPTIONS.first()
                    SurgeFormPickerRow(
                        title = "监听地址",
                        selected = selectedBind,
                        options = BIND_OPTIONS,
                        optionLabel = { it.second },
                        enabled = !busy,
                        onSelect = { onUpdateConfig(null, it.first, null, null) },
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

            // 3. Access Token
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
                        IconButton(onClick = { copy("Controller Token", config.token, "已复制访问令牌") }) {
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

            // 4. Quick client integration
            item(key = "clients") {
                val clientsFooter = if (config.isLan) {
                    if (status.tailscaleIps.isNotEmpty() && !status.tailscaleControllerExposed) {
                        "检测到 Tailscale IP，请在 Tailscale 设置中开启「自动放行 MCP 控制器端口」以允许跨网访问。"
                    } else {
                        "当前复制配置将使用：$baseUrl"
                    }
                } else {
                    "当前复制配置将使用：$baseUrl（USB ADB 转发）"
                }
                SurgeInsetGroup(title = "快速接入", footer = clientsFooter) {
                    if (config.isLan) {
                        if (status.tailscaleIps.isNotEmpty()) {
                            status.tailscaleIps.forEach { ip ->
                                val hostUrl = if (':' in ip) "[$ip]" else ip
                                SurgeListRow(
                                    title = if (':' in ip) "Tailscale IPv6" else "Tailscale 地址",
                                    summary = if (status.tailscaleControllerExposed) {
                                        "Tailscale 加密内网（已放行入站端口）"
                                    } else {
                                        "Tailscale 内网（需放行入站端口 ${config.port}）"
                                    },
                                    icon = Icons.Rounded.Hub,
                                    tint = SurgeTints.Blue,
                                    value = "$hostUrl:${config.port}",
                                    onClick = {
                                        preferredHost = ip
                                        copy("Tailscale Controller URL", "http://$hostUrl:${config.port}", "已复制 Tailscale 地址 http://$hostUrl:${config.port}")
                                    },
                                )
                                SurgeIndentedDivider()
                            }
                        } else {
                            SurgeListRow(
                                title = "Tailscale 地址",
                                summary = "开启内置 Tailscale 后可跨网远程访问 MCP / CLI",
                                icon = Icons.Rounded.Hub,
                                tint = SurgeTints.Blue,
                                value = "去配置",
                                onClick = onOpenTailscale,
                            )
                            SurgeIndentedDivider()
                        }
                        status.localIps.forEach { ip ->
                            SurgeListRow(
                                title = "局域网地址",
                                icon = Icons.Rounded.Lan,
                                tint = SurgeTints.Green,
                                value = "$ip:${config.port}",
                                onClick = {
                                    preferredHost = ip
                                    copy("Controller URL", "http://$ip:${config.port}", "已复制 http://$ip:${config.port}")
                                },
                            )
                            SurgeIndentedDivider()
                        }
                        if (allHosts.size > 1) {
                            val selectedPair = allHosts.firstOrNull { it.second == activeHost } ?: allHosts.first()
                            SurgeFormPickerRow(
                                title = "默认复制地址",
                                selected = selectedPair,
                                options = allHosts,
                                optionLabel = { it.first },
                                onSelect = { preferredHost = it.second },
                            )
                            SurgeIndentedDivider(start = 16.dp, end = 16.dp)
                        }
                    }
                    SurgeListRow(
                        title = "复制 MCP 配置 JSON",
                        summary = "直接粘贴到 Alma / Claude Code / Cursor（Streamable HTTP）",
                        icon = Icons.Rounded.Code,
                        tint = SurgeTints.Purple,
                        onClick = {
                            copy("MCP JSON", buildMcpClientJson(baseUrl, config.token), "已复制 MCP 配置 JSON ($baseUrl)")
                        },
                    )
                    SurgeIndentedDivider()
                    SurgeListRow(
                        title = "复制 CLI 配置命令",
                        summary = "保存 concord-cli 连接信息与令牌",
                        icon = Icons.Rounded.Terminal,
                        tint = SurgeTints.Blue,
                        onClick = {
                            val adbFlag = if (config.isLan) " --adb false" else " --adb true"
                            val cmd = "concord-cli config set --url $baseUrl --token ${config.token}$adbFlag"
                            copy("CLI Command", cmd, "已复制 concord-cli 配置命令 ($baseUrl)")
                        },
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
                            onUpdateConfig(null, null, parsed, null)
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
