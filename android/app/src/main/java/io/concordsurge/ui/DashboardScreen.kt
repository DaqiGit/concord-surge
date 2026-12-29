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
import androidx.compose.material.icons.filled.Shield
import androidx.compose.material.icons.outlined.ArrowDownward
import androidx.compose.material.icons.outlined.ArrowUpward
import androidx.compose.material.icons.outlined.Bolt
import androidx.compose.material.icons.outlined.Description
import androidx.compose.material.icons.outlined.Dns
import androidx.compose.material.icons.outlined.EditNote
import androidx.compose.material.icons.outlined.FileOpen
import androidx.compose.material.icons.outlined.FolderCopy
import androidx.compose.material.icons.outlined.LockOpen
import androidx.compose.material.icons.outlined.Memory
import androidx.compose.material.icons.outlined.Shield
import androidx.compose.material.icons.outlined.SwapVert
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.layout.layout
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.offset
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import io.concordsurge.shared.model.ProxyMode
import io.concordsurge.shared.model.TrafficSnapshot
import io.concordsurge.shared.model.VpnRunState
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
    SurgeTabPage {
        LazyColumn(
            modifier = Modifier.fillMaxSize(),
            contentPadding = PaddingValues(start = 16.dp, end = 16.dp, bottom = SurgeTabBottomPadding),
            verticalArrangement = Arrangement.spacedBy(14.dp),
        ) {
            item(key = "header") {
                // The header brings its own margins, which the cards get from the list.
                SurgePageHeader(title = "首页", modifier = Modifier.bleed(16.dp)) {
                    SurgeCircleActionButton(Icons.Outlined.FolderCopy, "配置与订阅", onOpenProfilesManager)
                }
            }
            item(key = "control") {
                SurgeCardSurface(glow = SurgeTints.Green.takeIf { state.status.state == VpnRunState.RUNNING }) {
                    VpnSection(state, onToggleVpn)
                    SurgeIndentedDivider(start = 16.dp)
                    LocalProxySection(state.status, state.ipcConnected, onToggleLocalProxy)
                }
            }
            item(key = "mode") {
                SurgePillSegments(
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
            item(key = "activity") { ActivityCard(counts, onJumpToTab) }
            if (!state.batteryUnrestricted && !state.batteryHintDismissed) {
                item(key = "battery") {
                    BatteryHintCard(onDisableBatteryOptimization, onOpenAppDetails, onDismissBatteryHint)
                }
            }
            item(key = "mitm") { MitmCard(state, onOpenMitmManager, onToggleMitmCapture) }
            item(key = "memory") { MemoryCard(memory, onReleaseMemory) }
        }
    }
}

/** Wider than the list allows by [margin] on both sides. */
private fun Modifier.bleed(margin: Dp) = layout { measurable, constraints ->
    val extra = margin.roundToPx() * 2
    val placeable = measurable.measure(constraints.offset(horizontal = extra))
    layout(constraints.maxWidth, placeable.height) { placeable.place(-extra / 2, 0) }
}

@Composable
private fun VpnSection(state: MainUiState, onToggleVpn: () -> Unit) {
    val vpn = state.status.state
    val busy = vpn == VpnRunState.STARTING || vpn == VpnRunState.STOPPING
    val running = vpn == VpnRunState.RUNNING
    Column(modifier = Modifier.padding(16.dp)) {
        Row(verticalAlignment = Alignment.CenterVertically) {
            Box(
                contentAlignment = Alignment.Center,
                modifier = Modifier.size(48.dp).background(
                    shape = CircleShape,
                    color = when (vpn) {
                        VpnRunState.RUNNING -> SurgeTints.Green
                        VpnRunState.ERROR -> MaterialTheme.colorScheme.error
                        VpnRunState.STARTING, VpnRunState.STOPPING -> MaterialTheme.colorScheme.tertiary
                        VpnRunState.STOPPED -> MaterialTheme.colorScheme.surfaceContainerHighest
                    },
                ),
            ) {
                Icon(
                    if (running) Icons.Filled.Shield else Icons.Outlined.Shield,
                    contentDescription = null,
                    tint = if (vpn == VpnRunState.STOPPED) MaterialTheme.colorScheme.onSurfaceVariant else Color.White,
                    modifier = Modifier.size(26.dp),
                )
            }
            Spacer(Modifier.width(14.dp))
            Column(modifier = Modifier.weight(1f)) {
                Text(
                    text = when (vpn) {
                        VpnRunState.RUNNING -> "VPN 运行中"
                        VpnRunState.STARTING -> "VPN 启动中…"
                        VpnRunState.STOPPING -> "VPN 正在停止…"
                        VpnRunState.ERROR -> "VPN 启动异常"
                        VpnRunState.STOPPED -> "VPN 未启动"
                    },
                    style = MaterialTheme.typography.titleLarge,
                    fontWeight = FontWeight.Bold,
                )
                Text(
                    text = when {
                        !state.ipcConnected -> "正在连接核心服务…"
                        running -> "${state.status.mode.label}模式，已接管系统流量"
                        else -> "启动后接管系统流量"
                    },
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
            }
            Spacer(Modifier.width(12.dp))
            val stop = running || vpn == VpnRunState.STOPPING
            Button(
                onClick = onToggleVpn,
                enabled = state.ipcConnected && !busy,
                shape = CircleShape,
                colors = if (stop) {
                    ButtonDefaults.buttonColors(
                        containerColor = SurgeTints.Green.copy(alpha = 0.22f),
                        contentColor = MaterialTheme.colorScheme.secondary,
                    )
                } else {
                    // Dark text: white is hard to read on this green.
                    ButtonDefaults.buttonColors(containerColor = SurgeTints.Green, contentColor = Color(0xFF00210B))
                },
                contentPadding = PaddingValues(horizontal = 22.dp, vertical = 12.dp),
            ) {
                Text(if (stop) "停止" else "启动", fontWeight = FontWeight.Bold)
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
    SurgeCardSurface(onClick = onOpen) {
        Row(
            modifier = Modifier.fillMaxWidth().padding(start = 16.dp, end = 12.dp, top = 12.dp, bottom = 12.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            SurgeRowBadgeIcon(Icons.Outlined.Description, SurgeTints.Indigo)
            Spacer(Modifier.width(12.dp))
            Column(modifier = Modifier.weight(1f)) {
                Text(
                    text = "当前配置 · ${Formatters.formatBytes(state.profileMeta.sizeBytes)}",
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
                Text(
                    text = state.status.profileName,
                    style = MaterialTheme.typography.bodyLarge,
                    fontWeight = FontWeight.SemiBold,
                    maxLines = 2,
                    overflow = TextOverflow.Ellipsis,
                )
            }
            Spacer(Modifier.width(8.dp))
            SurgeCircleActionButton(Icons.Outlined.FileOpen, "导入配置文件", onImport)
            SurgeCircleActionButton(Icons.Outlined.EditNote, "编辑配置", onEdit)
        }
    }
}

@Composable
private fun TrafficCard(flow: StateFlow<TrafficSnapshot>) {
    val traffic by flow.collectAsStateWithLifecycle()
    SurgeCardSurface {
        Row(modifier = Modifier.fillMaxWidth().padding(16.dp), horizontalArrangement = Arrangement.spacedBy(12.dp)) {
            RateBlock("上传", Icons.Outlined.ArrowUpward, SurgeTints.Green, traffic.upBps, traffic.totalUp, Modifier.weight(1f))
            RateBlock("下载", Icons.Outlined.ArrowDownward, SurgeTints.Blue, traffic.downBps, traffic.totalDown, Modifier.weight(1f))
        }
    }
}

@Composable
private fun RateBlock(label: String, icon: ImageVector, tint: Color, bps: Long, total: Long, modifier: Modifier) {
    Column(modifier = modifier) {
        Row(verticalAlignment = Alignment.CenterVertically) {
            SurgeRowBadgeIcon(icon, tint, size = 28.dp)
            Spacer(Modifier.width(10.dp))
            Text(label, style = MaterialTheme.typography.bodyMedium, color = MaterialTheme.colorScheme.onSurfaceVariant)
        }
        Spacer(Modifier.height(8.dp))
        MetricValue(value = Formatters.formatRate(bps), sub = "累计 ${Formatters.formatBytes(total)}")
    }
}

@Composable
private fun ActivityCard(flow: StateFlow<ActivityCounts>, onJumpToTab: (AppTab) -> Unit) {
    val counts by flow.collectAsStateWithLifecycle()
    Row(modifier = Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(10.dp)) {
        CountTile("活跃连接", Icons.Outlined.Bolt, SurgeTints.Orange, counts.active, Modifier.weight(1f)) { onJumpToTab(AppTab.REQUESTS) }
        CountTile("最近请求", Icons.Outlined.SwapVert, SurgeTints.Blue, counts.requests, Modifier.weight(1f)) { onJumpToTab(AppTab.REQUESTS) }
        CountTile("DNS 查询", Icons.Outlined.Dns, SurgeTints.Purple, counts.dns, Modifier.weight(1f)) { onJumpToTab(AppTab.DNS) }
    }
}

@Composable
private fun CountTile(title: String, icon: ImageVector, tint: Color, count: Int, modifier: Modifier, onClick: () -> Unit) {
    SurgeCardSurface(modifier = modifier, onClick = onClick) {
        Column(modifier = Modifier.padding(14.dp)) {
            SurgeRowBadgeIcon(icon, tint, size = 28.dp)
            Spacer(Modifier.height(10.dp))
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
    SurgeCardSurface {
        SurgeListRow(
            title = "记录 MITM 抓包",
            icon = Icons.Outlined.LockOpen,
            tint = SurgeTints.Pink,
            summary = when {
                !state.mitmConfig.enable -> "MITM 未启用，点按进入设置"
                !state.status.mitmTrusted -> "需要先安装并信任 CA 证书"
                else -> "MITM 已启用，证书已信任"
            },
            onClick = onOpen,
        ) {
            SurgeIosSwitch(
                checked = state.status.mitmCapture,
                onCheckedChange = onToggleCapture,
                enabled = state.ipcConnected,
                label = "记录 MITM 抓包",
            )
        }
    }
}

@Composable
private fun MemoryCard(flow: StateFlow<MemoryUsage>, onRelease: () -> Unit) {
    val usage by flow.collectAsStateWithLifecycle()
    val core = usage.core
    SurgeCardSurface {
        SurgeCardHeader("内存占用", Icons.Outlined.Memory, SurgeTints.Teal) { SurgePillButton("释放", onRelease) }
        SurgeIndentedDivider(start = 16.dp)
        Column(modifier = Modifier.padding(horizontal = 16.dp, vertical = 12.dp)) {
            Row(modifier = Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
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
) {
    Column(modifier = modifier) {
        Text(
            text = label,
            style = MaterialTheme.typography.labelMedium,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
        )
        Spacer(Modifier.height(2.dp))
        MetricValue(value, sub)
    }
}

@Composable
private fun MetricValue(value: String, sub: String) {
    Column {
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
