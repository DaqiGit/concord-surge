package io.concordsurge.ui

import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.outlined.BatterySaver
import androidx.compose.material.icons.outlined.Close
import androidx.compose.material.icons.outlined.ErrorOutline
import androidx.compose.material.icons.outlined.ExpandLess
import androidx.compose.material.icons.outlined.ExpandMore
import androidx.compose.material.icons.outlined.Info
import androidx.compose.material.icons.outlined.NotificationsOff
import androidx.compose.material.icons.outlined.WarningAmber
import androidx.compose.material3.Button
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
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
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import io.concordsurge.shared.model.CoreStatus
import io.concordsurge.shared.model.CoreWarning
import io.concordsurge.shared.model.SUGGESTED_LOCAL_PORT
import io.concordsurge.shared.model.VPN_CONSENT_DENIED_MESSAGE
import io.concordsurge.shared.model.VPN_CONSENT_DENIED_TITLE
import io.concordsurge.shared.model.VpnRunState
import io.concordsurge.shared.model.WarningLevel
import io.concordsurge.ui.theme.ConcordShapes

/** [color] is for problems. Without one the card is as quiet as any other. */
@Composable
fun NoticeCard(
    icon: ImageVector,
    title: String,
    modifier: Modifier = Modifier,
    color: Color? = null,
    onClick: (() -> Unit)? = null,
    trailing: @Composable () -> Unit = {},
    content: (@Composable () -> Unit)? = null,
) {
    Surface(
        shape = ConcordShapes.card,
        color = color?.copy(alpha = 0.10f) ?: MaterialTheme.colorScheme.surfaceContainer,
        contentColor = MaterialTheme.colorScheme.onSurface,
        border = BorderStroke(1.dp, color?.copy(alpha = 0.35f) ?: MaterialTheme.colorScheme.outlineVariant),
        modifier = modifier.fillMaxWidth().clip(ConcordShapes.card)
            .then(if (onClick != null) Modifier.clickable(onClick = onClick) else Modifier),
    ) {
        Column(
            modifier = Modifier.padding(horizontal = 16.dp, vertical = 12.dp),
            verticalArrangement = Arrangement.spacedBy(8.dp),
        ) {
            Row(verticalAlignment = Alignment.CenterVertically) {
                Icon(
                    icon,
                    contentDescription = null,
                    tint = color ?: MaterialTheme.colorScheme.onSurfaceVariant,
                    modifier = Modifier.size(18.dp),
                )
                Spacer(Modifier.width(10.dp))
                Text(
                    text = title,
                    style = MaterialTheme.typography.labelLarge,
                    fontWeight = if (color == null) FontWeight.Medium else FontWeight.SemiBold,
                    modifier = Modifier.weight(1f),
                )
                trailing()
            }
            content?.invoke()
        }
    }
}

/** Shown wherever the profile text cannot be read, and with it nothing can be edited. */
@Composable
fun YamlErrorBanner(error: String, onOpenEditor: (() -> Unit)?, modifier: Modifier = Modifier) {
    NoticeCard(
        icon = Icons.Outlined.ErrorOutline,
        title = "配置无法读取，已停用编辑",
        color = MaterialTheme.colorScheme.error,
        modifier = modifier,
    ) {
        Text(error, style = MaterialTheme.typography.bodySmall)
        Text(
            text = "原有内容没有改动。请在文本编辑器里修正后再编辑。",
            style = MaterialTheme.typography.bodySmall,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
        )
        if (onOpenEditor != null) TextButton(onClick = onOpenEditor) { Text("用文本编辑器打开") }
    }
}

/** Problems first and in colour; what is merely worth knowing is one neutral line until opened. */
@Composable
fun WarningCards(shown: List<CoreWarning>, total: Int, onShowAll: () -> Unit) {
    val problems = shown.filter { it.level != WarningLevel.INFO }
    val infos = shown.filter { it.level == WarningLevel.INFO }
    Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
        if (problems.isNotEmpty()) {
            val error = problems.any { it.level == WarningLevel.ERROR }
            WarningGroup(
                title = "配置告警 ${problems.size} 条",
                warnings = problems,
                icon = if (error) Icons.Outlined.ErrorOutline else Icons.Outlined.WarningAmber,
                color = if (error) MaterialTheme.colorScheme.error else MaterialTheme.colorScheme.tertiary,
                preview = 3,
            )
        }
        if (infos.isNotEmpty()) {
            WarningGroup(
                title = "配置提示 ${infos.size} 条",
                warnings = infos,
                icon = Icons.Outlined.Info,
                color = null,
                preview = 0,
            )
        }
        if (total > shown.size) {
            TextButton(onClick = onShowAll) { Text("共 $total 条，加载其余 ${total - shown.size} 条") }
        }
    }
}

@Composable
private fun WarningGroup(title: String, warnings: List<CoreWarning>, icon: ImageVector, color: Color?, preview: Int) {
    var expanded by rememberSaveable { mutableStateOf(false) }
    val expandable = warnings.size > preview
    val visible = if (expanded) warnings else warnings.take(preview)
    NoticeCard(
        icon = icon,
        title = title,
        color = color,
        onClick = if (expandable) ({ expanded = !expanded }) else null,
        trailing = {
            if (expandable) {
                Icon(
                    if (expanded) Icons.Outlined.ExpandLess else Icons.Outlined.ExpandMore,
                    contentDescription = if (expanded) "收起" else "展开",
                    tint = MaterialTheme.colorScheme.onSurfaceVariant,
                )
            }
        },
        content = if (visible.isEmpty()) null else ({ visible.forEach { WarningLine(it, full = expanded) } }),
    )
}

@Composable
private fun WarningLine(warning: CoreWarning, full: Boolean) {
    Column(modifier = Modifier.padding(start = 28.dp)) {
        if (warning.location.isNotBlank()) {
            Text(
                text = warning.location,
                style = MaterialTheme.typography.bodySmall,
                fontFamily = FontFamily.Monospace,
                fontWeight = FontWeight.SemiBold,
            )
        }
        Text(
            text = warning.explanation,
            style = MaterialTheme.typography.bodySmall,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
            maxLines = if (full) Int.MAX_VALUE else 2,
            overflow = TextOverflow.Ellipsis,
        )
    }
}

/** The port-only mode, the addresses in service and the services that failed to start. */
@Composable
fun LocalProxySection(status: CoreStatus, connected: Boolean, onToggle: (Boolean) -> Unit) {
    val running = status.localProxy == VpnRunState.RUNNING
    val busy = status.localProxy == VpnRunState.STARTING || status.localProxy == VpnRunState.STOPPING
    val engine = status.engine
    Column(
        modifier = Modifier.fillMaxWidth().padding(start = 16.dp, end = 16.dp, top = 10.dp, bottom = 12.dp),
        verticalArrangement = Arrangement.spacedBy(6.dp),
    ) {
        Row(verticalAlignment = Alignment.CenterVertically) {
            Column(modifier = Modifier.weight(1f)) {
                Text("本地代理端口", style = MaterialTheme.typography.bodyLarge)
                Text(
                    text = when {
                        status.localProxy == VpnRunState.STARTING -> "正在启动…"
                        status.localProxy == VpnRunState.STOPPING -> "正在停止…"
                        running && status.state == VpnRunState.RUNNING -> "VPN 停止后端口继续可用"
                        running -> "运行中，不占用系统 VPN"
                        status.localProxy == VpnRunState.ERROR -> "启动失败"
                        else -> "无需 VPN，供其他应用手动连接"
                    },
                    style = MaterialTheme.typography.bodySmall,
                    color = if (status.localProxy == VpnRunState.ERROR) {
                        MaterialTheme.colorScheme.error
                    } else {
                        MaterialTheme.colorScheme.onSurfaceVariant
                    },
                )
            }
            Spacer(Modifier.width(12.dp))
            Switch(checked = running, onCheckedChange = onToggle, enabled = connected && !busy)
        }
        if (engine.running) {
            if (engine.listeners.isEmpty() && engine.faults.isEmpty()) {
                Text(
                    text = "核心运行中，配置没有打开本地端口",
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
            }
            engine.listeners.forEach { listener ->
                Row(verticalAlignment = Alignment.CenterVertically) {
                    MiniTag(listener.name.ifBlank { listener.service }, MaterialTheme.colorScheme.secondary)
                    Spacer(Modifier.width(8.dp))
                    MonoText(listener.address)
                }
            }
        }
        engine.faults.forEach { fault ->
            Row(verticalAlignment = Alignment.Top) {
                Icon(
                    Icons.Outlined.ErrorOutline,
                    contentDescription = null,
                    tint = MaterialTheme.colorScheme.error,
                    modifier = Modifier.size(16.dp),
                )
                Spacer(Modifier.width(6.dp))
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
    NoticeCard(
        icon = Icons.Outlined.NotificationsOff,
        title = "通知已关闭，看不到运行状态",
        onClick = onOpenSettings,
        trailing = { Text("去开启", style = MaterialTheme.typography.labelLarge, color = MaterialTheme.colorScheme.primary) },
    )
}

@Composable
fun BatteryHintCard(onAllow: () -> Unit, onOpenAppDetails: () -> Unit, onDismiss: () -> Unit) {
    NoticeCard(
        icon = Icons.Outlined.BatterySaver,
        title = "避免系统在后台结束代理",
        trailing = {
            IconButton(onClick = onDismiss, modifier = Modifier.size(32.dp)) {
                Icon(
                    Icons.Outlined.Close,
                    contentDescription = "不再提示",
                    tint = MaterialTheme.colorScheme.onSurfaceVariant,
                    modifier = Modifier.size(18.dp),
                )
            }
        },
    ) {
        Text(
            text = "关闭电池优化。小米等系统还要在应用详情里允许自启动。以后可以在「系统设置」里找到。",
            style = MaterialTheme.typography.bodySmall,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
        )
        Row(horizontalArrangement = Arrangement.spacedBy(16.dp)) {
            val padding = PaddingValues(0.dp)
            TextButton(onClick = onAllow, contentPadding = padding) { Text("关闭电池优化") }
            TextButton(onClick = onOpenAppDetails, contentPadding = padding) { Text("应用详情") }
        }
    }
}

@Composable
fun VpnConsentDeniedDialog(onOpenVpnSettings: () -> Unit, onDismiss: () -> Unit) {
    ConcordDialog(
        title = VPN_CONSENT_DENIED_TITLE,
        onDismiss = onDismiss,
        confirmButton = { Button(onClick = onOpenVpnSettings) { Text("打开系统 VPN 设置") } },
        dismissButton = { TextButton(onClick = onDismiss) { Text("取消") } },
    ) { Text(VPN_CONSENT_DENIED_MESSAGE) }
}

@Composable
fun LocalPortDialog(title: String, confirm: String, busy: Boolean, onConfirm: (Int) -> Unit, onDismiss: () -> Unit) {
    var text by remember { mutableStateOf(SUGGESTED_LOCAL_PORT.toString()) }
    val port = text.toIntOrNull()?.takeIf { it in 1024..65535 }
    ConcordDialog(
        title = title,
        onDismiss = onDismiss,
        confirmButton = {
            Button(onClick = { port?.let(onConfirm) }, enabled = port != null && !busy) { Text(confirm) }
        },
        dismissButton = { TextButton(onClick = onDismiss) { Text("取消") } },
    ) {
        Text(
            text = "会在当前配置里写入 mixed-port，它同时支持 HTTP 和 SOCKS5。端口不能与其他代理应用相同。",
            style = MaterialTheme.typography.bodyMedium,
        )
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
}
