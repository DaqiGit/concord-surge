package io.concordsurge.ui

import androidx.compose.foundation.background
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
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.outlined.ArrowDownward
import androidx.compose.material.icons.outlined.ArrowUpward
import androidx.compose.material.icons.outlined.ChevronRight
import androidx.compose.material.icons.outlined.EditNote
import androidx.compose.material.icons.outlined.FileOpen
import androidx.compose.material.icons.outlined.PowerSettingsNew
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.FilledTonalIconButton
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Switch
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import io.concordsurge.shared.model.ProxyMode
import io.concordsurge.shared.model.TrafficSnapshot
import io.concordsurge.shared.model.VpnRunState
import io.concordsurge.ui.theme.ConcordShapes
import kotlinx.coroutines.flow.StateFlow

/** The flows tick by themselves; only the card that shows one collects it. */
@Composable
fun DashboardScreen(
    state: MainUiState,
    traffic: StateFlow<TrafficSnapshot>,
    memory: StateFlow<MemoryUsage>,
    counts: StateFlow<ActivityCounts>,
    onToggleVpn: () -> Unit,
    onImportYaml: () -> Unit,
    onOpenEditor: () -> Unit,
    onOpenProfilesManager: () -> Unit,
    onSelectMode: (ProxyMode) -> Unit,
    onReleaseMemory: () -> Unit,
    onToggleMitmCapture: (Boolean) -> Unit,
    onOpenMitmManager: () -> Unit,
    onToggleLocalProxy: (Boolean) -> Unit,
    onShowAllWarnings: () -> Unit,
    onOpenNotificationSettings: () -> Unit,
    onDisableBatteryOptimization: () -> Unit,
    onOpenAppDetails: () -> Unit,
    onDismissBatteryHint: () -> Unit,
    onJumpToTab: (AppTab) -> Unit,
) {
    LazyColumn(
        modifier = Modifier.fillMaxSize(),
        contentPadding = PaddingValues(start = 16.dp, end = 16.dp, top = 4.dp, bottom = ListBottomPadding),
        verticalArrangement = Arrangement.spacedBy(12.dp),
    ) {
        item(key = "control") {
            ConcordCard {
                VpnSection(state, onToggleVpn)
                ThinDivider()
                LocalProxySection(state.status, state.ipcConnected, onToggleLocalProxy)
            }
        }
        item(key = "mode") {
            SegmentedControl(
                options = ProxyMode.entries,
                selected = state.status.mode,
                label = ProxyMode::label,
                enabled = state.ipcConnected,
                onSelect = onSelectMode,
            )
        }
        item(key = "profile") { ProfileCard(state, onOpenProfilesManager, onImportYaml, onOpenEditor) }

        val warnings = state.allWarnings ?: state.status.warnings
        if (warnings.isNotEmpty()) {
            item(key = "warnings") {
                WarningCards(shown = warnings, total = state.status.warningTotal, onShowAll = onShowAllWarnings)
            }
        }
        if (!state.notificationsEnabled) {
            item(key = "notifications") { NotificationsOffCard(onOpenSettings = onOpenNotificationSettings) }
        }
        item(key = "traffic") { TrafficCard(traffic) }
        if (!state.batteryUnrestricted && !state.batteryHintDismissed) {
            item(key = "battery") {
                BatteryHintCard(onDisableBatteryOptimization, onOpenAppDetails, onDismissBatteryHint)
            }
        }
        item(key = "activity") { ActivityCard(counts, onJumpToTab) }
        item(key = "mitm") { MitmCard(state, onOpenMitmManager, onToggleMitmCapture) }
        item(key = "memory") { MemoryCard(memory, onReleaseMemory) }
    }
}

@Composable
private fun VpnSection(state: MainUiState, onToggleVpn: () -> Unit) {
    val vpn = state.status.state
    val busy = vpn == VpnRunState.STARTING || vpn == VpnRunState.STOPPING
    Column(modifier = Modifier.padding(16.dp)) {
        Row(verticalAlignment = Alignment.CenterVertically) {
            Column(modifier = Modifier.weight(1f)) {
                Row(verticalAlignment = Alignment.CenterVertically) {
                    Box(
                        Modifier.size(10.dp).background(
                            shape = CircleShape,
                            color = when (vpn) {
                                VpnRunState.RUNNING -> MaterialTheme.colorScheme.secondary
                                VpnRunState.ERROR -> MaterialTheme.colorScheme.error
                                VpnRunState.STARTING, VpnRunState.STOPPING -> MaterialTheme.colorScheme.tertiary
                                VpnRunState.STOPPED -> MaterialTheme.colorScheme.outline
                            },
                        ),
                    )
                    Spacer(Modifier.width(10.dp))
                    Text(
                        text = when (vpn) {
                            VpnRunState.RUNNING -> "VPN 运行中"
                            VpnRunState.STARTING -> "VPN 启动中…"
                            VpnRunState.STOPPING -> "VPN 正在停止…"
                            VpnRunState.ERROR -> "VPN 启动异常"
                            VpnRunState.STOPPED -> "VPN 未启动"
                        },
                        style = MaterialTheme.typography.titleMedium,
                        fontWeight = FontWeight.SemiBold,
                    )
                }
                Spacer(Modifier.height(4.dp))
                Text(
                    text = when {
                        !state.ipcConnected -> "正在连接核心服务…"
                        vpn == VpnRunState.RUNNING -> "${state.status.mode.label}模式，已接管系统流量"
                        else -> "启动后接管系统流量"
                    },
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                    modifier = Modifier.padding(start = 20.dp),
                )
            }
            Spacer(Modifier.width(12.dp))
            Button(
                onClick = onToggleVpn,
                enabled = state.ipcConnected && !busy,
                shape = ConcordShapes.card,
                colors = if (vpn == VpnRunState.RUNNING) {
                    ButtonDefaults.buttonColors(
                        containerColor = MaterialTheme.colorScheme.secondary,
                        contentColor = MaterialTheme.colorScheme.onSecondary,
                    )
                } else {
                    ButtonDefaults.buttonColors()
                },
                contentPadding = PaddingValues(horizontal = 18.dp, vertical = 14.dp),
            ) {
                Icon(Icons.Outlined.PowerSettingsNew, contentDescription = null, modifier = Modifier.size(20.dp))
                Spacer(Modifier.width(6.dp))
                Text(if (vpn == VpnRunState.RUNNING || vpn == VpnRunState.STOPPING) "停止" else "启动", fontWeight = FontWeight.SemiBold)
            }
        }
        state.status.lastError?.takeIf { it.isNotBlank() }?.let { error ->
            Spacer(Modifier.height(10.dp))
            Text(
                text = error,
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.error,
                maxLines = 4,
                overflow = TextOverflow.Ellipsis,
            )
        }
    }
}

@Composable
private fun ProfileCard(state: MainUiState, onOpen: () -> Unit, onImport: () -> Unit, onEdit: () -> Unit) {
    ConcordCard(onClick = onOpen) {
        Row(
            modifier = Modifier.fillMaxWidth().padding(start = 16.dp, end = 12.dp, top = 12.dp, bottom = 12.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            Column(modifier = Modifier.weight(1f)) {
                Row(verticalAlignment = Alignment.CenterVertically) {
                    Text(
                        text = "当前配置",
                        style = MaterialTheme.typography.labelMedium,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                    Icon(
                        imageVector = Icons.Outlined.ChevronRight,
                        contentDescription = null,
                        tint = MaterialTheme.colorScheme.onSurfaceVariant,
                        modifier = Modifier.size(16.dp),
                    )
                }
                Text(
                    text = state.status.profileName,
                    style = MaterialTheme.typography.titleSmall,
                    fontWeight = FontWeight.SemiBold,
                    maxLines = 2,
                    overflow = TextOverflow.Ellipsis,
                )
                Text(
                    text = Formatters.formatBytes(state.profileMeta.sizeBytes),
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
            }
            Spacer(Modifier.width(12.dp))
            FilledTonalIconButton(onClick = onImport) {
                Icon(Icons.Outlined.FileOpen, contentDescription = "导入配置文件", modifier = Modifier.size(20.dp))
            }
            FilledTonalIconButton(onClick = onEdit) {
                Icon(Icons.Outlined.EditNote, contentDescription = "编辑配置", modifier = Modifier.size(22.dp))
            }
        }
    }
}

@Composable
private fun TrafficCard(flow: StateFlow<TrafficSnapshot>) {
    val traffic by flow.collectAsStateWithLifecycle()
    ConcordCard {
        Row(modifier = Modifier.fillMaxWidth().padding(16.dp)) {
            MetricBlock(
                label = "上传",
                value = Formatters.formatRate(traffic.upBps),
                sub = "累计 ${Formatters.formatBytes(traffic.totalUp)}",
                icon = Icons.Outlined.ArrowUpward,
                iconTint = MaterialTheme.colorScheme.secondary,
                modifier = Modifier.weight(1f),
            )
            MetricBlock(
                label = "下载",
                value = Formatters.formatRate(traffic.downBps),
                sub = "累计 ${Formatters.formatBytes(traffic.totalDown)}",
                icon = Icons.Outlined.ArrowDownward,
                iconTint = MaterialTheme.colorScheme.primary,
                modifier = Modifier.weight(1f),
            )
        }
    }
}

@Composable
private fun ActivityCard(flow: StateFlow<ActivityCounts>, onJumpToTab: (AppTab) -> Unit) {
    val counts by flow.collectAsStateWithLifecycle()
    Row(modifier = Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
        CountTile("活跃连接", counts.active, Modifier.weight(1f)) { onJumpToTab(AppTab.REQUESTS) }
        CountTile("最近请求", counts.requests, Modifier.weight(1f)) { onJumpToTab(AppTab.REQUESTS) }
        CountTile("DNS 查询", counts.dns, Modifier.weight(1f)) { onJumpToTab(AppTab.DNS) }
    }
}

@Composable
private fun CountTile(title: String, count: Int, modifier: Modifier, onClick: () -> Unit) {
    ConcordCard(modifier = modifier, onClick = onClick) {
        Column(modifier = Modifier.padding(horizontal = 14.dp, vertical = 12.dp)) {
            Text(
                text = count.toString(),
                style = MaterialTheme.typography.titleLarge,
                fontFamily = FontFamily.Monospace,
                fontWeight = FontWeight.SemiBold,
            )
            Text(
                text = title,
                style = MaterialTheme.typography.labelSmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
            )
        }
    }
}

@Composable
private fun MitmCard(state: MainUiState, onOpen: () -> Unit, onToggleCapture: (Boolean) -> Unit) {
    ConcordCard(onClick = onOpen) {
        Row(
            modifier = Modifier.fillMaxWidth().padding(start = 16.dp, end = 16.dp, top = 10.dp, bottom = 10.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            Column(modifier = Modifier.weight(1f)) {
                Row(verticalAlignment = Alignment.CenterVertically) {
                    CardTitle("记录 MITM 抓包")
                    Icon(
                        imageVector = Icons.Outlined.ChevronRight,
                        contentDescription = "进入 MITM 管理",
                        tint = MaterialTheme.colorScheme.onSurfaceVariant,
                        modifier = Modifier.size(18.dp),
                    )
                }
                Text(
                    text = when {
                        !state.mitmConfig.enable -> "MITM 未启用，点按进入设置"
                        !state.status.mitmTrusted -> "需要先安装并信任 CA 证书"
                        else -> "MITM 已启用，证书已信任"
                    },
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
            }
            Spacer(Modifier.width(12.dp))
            Switch(checked = state.status.mitmCapture, onCheckedChange = onToggleCapture, enabled = state.ipcConnected)
        }
    }
}

@Composable
private fun MemoryCard(flow: StateFlow<MemoryUsage>, onRelease: () -> Unit) {
    val usage by flow.collectAsStateWithLifecycle()
    val core = usage.core
    ConcordCard {
        Column(modifier = Modifier.padding(start = 16.dp, end = 16.dp, bottom = 14.dp)) {
            Row(verticalAlignment = Alignment.CenterVertically) {
                CardTitle("内存占用", Modifier.weight(1f))
                TextButton(onClick = onRelease, contentPadding = PaddingValues(horizontal = 4.dp)) { Text("释放") }
            }
            Row(modifier = Modifier.fillMaxWidth()) {
                MetricBlock(
                    label = "核心进程",
                    value = Formatters.formatKbAsMb(core.corePssKb),
                    sub = "私有 ${Formatters.formatKbAsMb(core.corePrivateDirtyKb)}",
                    modifier = Modifier.weight(1f),
                )
                MetricBlock(
                    label = "界面进程",
                    value = Formatters.formatKbAsMb(usage.appPssKb),
                    sub = "后台可回收",
                    modifier = Modifier.weight(1f),
                )
                MetricBlock(
                    label = "核心 RSS",
                    value = Formatters.formatBytesAsMb(core.coreRssBytes),
                    sub = core.dnsCacheEntries?.let { "DNS 缓存 $it" } ?: "含共享页",
                    modifier = Modifier.weight(1f),
                )
            }
        }
    }
}

@Composable
private fun MetricBlock(
    label: String,
    value: String,
    sub: String,
    modifier: Modifier = Modifier,
    icon: ImageVector? = null,
    iconTint: Color = MaterialTheme.colorScheme.onSurfaceVariant,
) {
    Column(modifier = modifier) {
        Row(verticalAlignment = Alignment.CenterVertically) {
            if (icon != null) {
                Icon(icon, contentDescription = null, tint = iconTint, modifier = Modifier.size(14.dp))
                Spacer(Modifier.width(4.dp))
            }
            Text(
                text = label,
                style = MaterialTheme.typography.labelMedium,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
            )
        }
        Spacer(Modifier.height(2.dp))
        Text(
            text = value,
            style = MaterialTheme.typography.titleMedium,
            fontFamily = FontFamily.Monospace,
            fontWeight = FontWeight.SemiBold,
            maxLines = 1,
        )
        Text(
            text = sub,
            style = MaterialTheme.typography.labelSmall,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
            maxLines = 1,
            overflow = TextOverflow.Ellipsis,
        )
    }
}
