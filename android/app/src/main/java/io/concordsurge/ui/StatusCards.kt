package io.concordsurge.ui

import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.outlined.ErrorOutline
import androidx.compose.material.icons.outlined.ExpandLess
import androidx.compose.material.icons.outlined.ExpandMore
import androidx.compose.material.icons.outlined.Info
import androidx.compose.material.icons.outlined.NotificationsOff
import androidx.compose.material.icons.outlined.WarningAmber
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Surface
import androidx.compose.material3.Switch
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import io.concordsurge.shared.model.CoreWarning
import io.concordsurge.shared.model.SUGGESTED_LOCAL_PORT
import io.concordsurge.shared.model.VPN_CONSENT_DENIED_MESSAGE
import io.concordsurge.shared.model.VPN_CONSENT_DENIED_TITLE
import io.concordsurge.shared.model.VpnRunState
import io.concordsurge.shared.model.WarningLevel

@Composable
private fun NoticeCard(
    icon: ImageVector,
    title: String,
    color: Color,
    modifier: Modifier = Modifier,
    trailing: @Composable () -> Unit = {},
    content: @Composable () -> Unit = {},
) {
    Surface(
        shape = RoundedCornerShape(12.dp),
        color = color.copy(alpha = 0.12f),
        border = BorderStroke(1.dp, color.copy(alpha = 0.4f)),
        modifier = modifier.fillMaxWidth(),
    ) {
        Column(modifier = Modifier.padding(12.dp), verticalArrangement = Arrangement.spacedBy(6.dp)) {
            Row(verticalAlignment = Alignment.CenterVertically) {
                Icon(icon, contentDescription = null, tint = color, modifier = Modifier.size(18.dp))
                Spacer(Modifier.width(8.dp))
                Text(
                    text = title,
                    style = MaterialTheme.typography.labelLarge,
                    fontWeight = FontWeight.SemiBold,
                    modifier = Modifier.weight(1f),
                )
                trailing()
            }
            content()
        }
    }
}

/** Shown wherever the profile text cannot be read, and with it nothing can be edited. */
@Composable
fun YamlErrorBanner(error: String, onOpenEditor: (() -> Unit)?, modifier: Modifier = Modifier) {
    NoticeCard(Icons.Outlined.ErrorOutline, "配置无法读取，已停用编辑", MaterialTheme.colorScheme.error, modifier) {
        Text(error, style = MaterialTheme.typography.bodySmall)
        Text(
            text = "原有内容没有改动。请在文本编辑器里修正后再编辑。",
            style = MaterialTheme.typography.bodySmall,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
        )
        if (onOpenEditor != null) TextButton(onClick = onOpenEditor) { Text("用文本编辑器打开") }
    }
}

/** Problems first and open; what is merely worth knowing stays neutral and folded. */
@Composable
fun WarningCards(shown: List<CoreWarning>, total: Int, onShowAll: () -> Unit) {
    val problems = shown.filter { it.level != WarningLevel.INFO }
    val infos = shown.filter { it.level == WarningLevel.INFO }
    Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
        if (problems.isNotEmpty()) {
            val worst = problems.minOf { it.level }
            WarningGroup(
                title = "配置告警 ${problems.size} 条",
                warnings = problems,
                icon = if (worst == WarningLevel.ERROR) Icons.Outlined.ErrorOutline else Icons.Outlined.WarningAmber,
                color = if (worst == WarningLevel.ERROR) MaterialTheme.colorScheme.error else MaterialTheme.colorScheme.tertiary,
                preview = 3,
            )
        }
        if (infos.isNotEmpty()) {
            WarningGroup(
                title = "配置提示 ${infos.size} 条",
                warnings = infos,
                icon = Icons.Outlined.Info,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
                preview = 0,
            )
        }
        if (total > shown.size) {
            TextButton(onClick = onShowAll) { Text("共 $total 条，加载其余 ${total - shown.size} 条") }
        }
    }
}

@Composable
private fun WarningGroup(title: String, warnings: List<CoreWarning>, icon: ImageVector, color: Color, preview: Int) {
    var expanded by rememberSaveable { mutableStateOf(false) }
    val expandable = warnings.size > preview
    NoticeCard(
        icon = icon,
        title = title,
        color = color,
        modifier = Modifier.clickable(enabled = expandable) { expanded = !expanded },
        trailing = {
            if (expandable) {
                Icon(
                    if (expanded) Icons.Outlined.ExpandLess else Icons.Outlined.ExpandMore,
                    contentDescription = if (expanded) "收起" else "查看全部",
                    tint = MaterialTheme.colorScheme.onSurfaceVariant,
                )
            }
        },
    ) {
        (if (expanded) warnings else warnings.take(preview)).forEach { warning ->
            Text(
                text = "• ${warning.friendlyText}",
                style = MaterialTheme.typography.bodySmall,
                maxLines = if (expanded) Int.MAX_VALUE else 2,
                overflow = TextOverflow.Ellipsis,
            )
        }
    }
}

/** The port-only mode, the addresses in service and the services that failed to start. */
@Composable
fun LocalProxyCard(state: MainUiState, onToggle: (Boolean) -> Unit) {
    val status = state.status
    val running = status.localProxy == VpnRunState.RUNNING
    val busy = status.localProxy == VpnRunState.STARTING || status.localProxy == VpnRunState.STOPPING
    SectionCard(title = "本地代理端口") {
        Row(
            modifier = Modifier.fillMaxWidth().padding(horizontal = 16.dp, vertical = 12.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            Column(modifier = Modifier.weight(1f)) {
                Text("本地代理端口模式（无 VPN）", style = MaterialTheme.typography.bodyLarge)
                Text(
                    text = when {
                        status.localProxy == VpnRunState.STARTING -> "正在启动…"
                        status.localProxy == VpnRunState.STOPPING -> "正在停止…"
                        running && status.state == VpnRunState.RUNNING -> "VPN 停止后端口继续可用"
                        running -> "运行中，不占用系统 VPN"
                        status.localProxy == VpnRunState.ERROR -> "启动失败"
                        else -> "只打开配置里的代理端口，供其他应用手动连接"
                    },
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
            }
            Switch(checked = running, onCheckedChange = onToggle, enabled = state.ipcConnected && !busy)
        }
        Column(
            modifier = Modifier.padding(start = 16.dp, end = 16.dp, bottom = 12.dp),
            verticalArrangement = Arrangement.spacedBy(6.dp),
        ) {
            val engine = status.engine
            if (engine.running) {
                if (engine.listeners.isEmpty()) {
                    Text(
                        text = "核心运行中，配置没有打开本地端口",
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                }
                engine.listeners.forEach { listener ->
                    Text(
                        text = "${listener.name.ifBlank { listener.service }}  ${listener.address}",
                        style = MaterialTheme.typography.bodySmall,
                        fontFamily = FontFamily.Monospace,
                    )
                }
            }
            engine.faults.forEach { fault ->
                Text(
                    text = "${fault.title}：${fault.reasonText}",
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.error,
                )
            }
        }
    }
}

@Composable
fun NotificationsOffCard(onOpenSettings: () -> Unit) {
    NoticeCard(Icons.Outlined.NotificationsOff, "通知已关闭", MaterialTheme.colorScheme.onSurfaceVariant) {
        Text(
            text = "代理仍会正常启动，但看不到运行状态通知。MIUI 等系统也更容易在后台结束它。",
            style = MaterialTheme.typography.bodySmall,
        )
        TextButton(onClick = onOpenSettings) { Text("打开通知设置") }
    }
}

@Composable
fun VpnConsentDeniedDialog(onOpenVpnSettings: () -> Unit, onDismiss: () -> Unit) {
    AlertDialog(
        onDismissRequest = onDismiss,
        title = { Text(VPN_CONSENT_DENIED_TITLE) },
        text = { Text(VPN_CONSENT_DENIED_MESSAGE) },
        confirmButton = { Button(onClick = onOpenVpnSettings) { Text("打开系统 VPN 设置") } },
        dismissButton = { TextButton(onClick = onDismiss) { Text("取消") } },
    )
}

@Composable
fun LocalPortDialog(busy: Boolean, onConfirm: (Int) -> Unit, onDismiss: () -> Unit) {
    var text by remember { mutableStateOf(SUGGESTED_LOCAL_PORT.toString()) }
    val port = text.toIntOrNull()?.takeIf { it in 1024..65535 }
    AlertDialog(
        onDismissRequest = onDismiss,
        title = { Text("配置没有本地代理端口") },
        text = {
            Column(verticalArrangement = Arrangement.spacedBy(10.dp)) {
                Text("需要在当前配置里写入 mixed-port，它同时支持 HTTP 和 SOCKS5。端口不能与其他代理应用相同。")
                OutlinedTextField(
                    value = text,
                    onValueChange = { text = it.filter(Char::isDigit).take(5) },
                    label = { Text("端口") },
                    supportingText = { Text("1024 到 65535") },
                    isError = port == null,
                    singleLine = true,
                    keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Number),
                    modifier = Modifier.fillMaxWidth(),
                )
            }
        },
        confirmButton = {
            Button(onClick = { port?.let(onConfirm) }, enabled = port != null && !busy) { Text("写入并启动") }
        },
        dismissButton = { TextButton(onClick = onDismiss) { Text("取消") } },
    )
}
