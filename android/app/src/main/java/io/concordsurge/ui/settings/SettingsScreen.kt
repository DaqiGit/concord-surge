package io.concordsurge.ui.settings

import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.text.selection.SelectionContainer
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.outlined.ChevronRight
import androidx.compose.material3.Icon
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.unit.dp
import io.concordsurge.BuildConfig
import io.concordsurge.shared.model.CoreSettings
import io.concordsurge.shared.model.DnsMode
import io.concordsurge.shared.model.Ipv6Mode
import io.concordsurge.shared.model.MemoryBudget
import io.concordsurge.shared.model.ThemeMode
import io.concordsurge.ui.CardTitle
import io.concordsurge.ui.ConfirmDialog
import io.concordsurge.ui.DetailTopBar
import io.concordsurge.ui.EmptyState
import io.concordsurge.ui.ListBottomPadding
import io.concordsurge.ui.LocalPortDialog
import io.concordsurge.ui.LocalProxySection
import io.concordsurge.ui.MainUiState
import io.concordsurge.ui.OptionRow
import io.concordsurge.ui.SectionCard
import io.concordsurge.ui.SegmentedControl
import io.concordsurge.ui.ThinDivider

@Composable
fun SettingsScreen(
    state: MainUiState,
    onBack: () -> Unit,
    onSelectMemoryBudget: (MemoryBudget) -> Unit,
    onSelectDnsMode: (DnsMode) -> Unit,
    onSetHistoryLimits: (maxRequests: Int, maxDns: Int) -> Unit,
    onClearHistory: () -> Unit,
    onResetTraffic: () -> Unit,
    onReleaseMemory: () -> Unit,
    onOpenVpnSettings: () -> Unit,
    onSelectIpv6Mode: (Ipv6Mode) -> Unit,
    onSelectTheme: (ThemeMode) -> Unit,
    onToggleLocalProxy: (Boolean) -> Unit,
    onSetLocalPort: (Int) -> Unit,
    onDisableBatteryOptimization: () -> Unit,
    onOpenAppDetails: () -> Unit,
) {
    var confirmClear by remember { mutableStateOf(false) }
    var portDialogOpen by remember { mutableStateOf(false) }

    Scaffold(topBar = { DetailTopBar(title = "系统设置", onBack = onBack) }) { padding ->
        val loaded = state.settings
        if (loaded == null) {
            Column(Modifier.padding(padding)) { EmptyState("正在读取设置", loading = true) }
            return@Scaffold
        }
        val settings = loaded.settings
        val enabled = !state.settingsBusy
        Column(modifier = Modifier.fillMaxSize().padding(padding)) {
            if (state.settingsBusy) LinearProgressIndicator(modifier = Modifier.fillMaxWidth())
            LazyColumn(
                contentPadding = PaddingValues(start = 16.dp, end = 16.dp, top = 8.dp, bottom = ListBottomPadding),
                verticalArrangement = Arrangement.spacedBy(20.dp),
            ) {
                item {
                    SectionCard(title = "外观") {
                        SubTitle("主题")
                        SegmentedControl(
                            options = ThemeMode.entries,
                            selected = state.themeMode,
                            label = ThemeMode::label,
                            modifier = Modifier.padding(start = 16.dp, end = 16.dp, top = 8.dp, bottom = 16.dp),
                            onSelect = onSelectTheme,
                        )
                    }
                }
                item {
                    SectionCard(title = "网络与代理") {
                        SubTitle("DNS 模式")
                        OptionRow(
                            title = DnsMode.FAKE_IP.label,
                            summary = "连接更快、分流更准。应用得到虚拟地址，DNS 页面看不到这些查询",
                            selected = loaded.dnsMode == DnsMode.FAKE_IP,
                            enabled = enabled && loaded.yamlParseError == null,
                            onClick = { onSelectDnsMode(DnsMode.FAKE_IP) },
                        )
                        OptionRow(
                            title = DnsMode.REDIR_HOST.label,
                            summary = "返回真实地址，DNS 页面能看到完整记录，首次连接多等一次解析",
                            selected = loaded.dnsMode == DnsMode.REDIR_HOST,
                            enabled = enabled && loaded.yamlParseError == null,
                            onClick = { onSelectDnsMode(DnsMode.REDIR_HOST) },
                        )
                        Note(
                            if (loaded.yamlParseError != null) {
                                "无法修改：${loaded.yamlParseError}"
                            } else if (loaded.dnsMode == null) {
                                "当前配置没有指定 DNS 模式。选择后会写入当前配置文件。"
                            } else {
                                "修改会写入当前配置文件。"
                            },
                        )
                        ThinDivider()
                        SubTitle("IPv6")
                        SegmentedControl(
                            options = Ipv6Mode.entries,
                            selected = settings.ipv6Mode,
                            label = Ipv6Mode::label,
                            enabled = enabled,
                            modifier = Modifier.padding(start = 16.dp, end = 16.dp, top = 8.dp),
                            onSelect = onSelectIpv6Mode,
                        )
                        Note(
                            "${settings.ipv6Mode.summary}。当前${if (state.status.ipv6) "已开启" else "已关闭"}，" +
                                "VPN 运行时修改会重建连接。",
                        )
                        ThinDivider()
                        LocalProxySection(state.status, state.ipcConnected, onToggleLocalProxy)
                        ActionRow("设置代理端口", "写入当前配置的 mixed-port", enabled) { portDialogOpen = true }
                    }
                }
                item {
                    SectionCard(title = "内存与历史") {
                        SubTitle("内存预设")
                        MemoryBudget.entries.forEach { budget ->
                            OptionRow(
                                title = budget.label,
                                summary = budget.summary,
                                trailing = "${budget.megabytes} MB",
                                selected = settings.memoryBudget == budget,
                                enabled = enabled,
                                onClick = { onSelectMemoryBudget(budget) },
                            )
                        }
                        Note(
                            "这是核心在启动后可以新增的内存，不含 Android 进程自带的部分。" +
                                "超出时核心会断开现有连接并清理缓存。切换预设会重新加载配置。",
                        )
                        ThinDivider()
                        HistoryLimit("请求保留条数", settings.maxRequests, enabled) {
                            onSetHistoryLimits(it, settings.maxDns)
                        }
                        HistoryLimit("DNS 保留条数", settings.maxDns, enabled) {
                            onSetHistoryLimits(settings.maxRequests, it)
                        }
                        Spacer(Modifier.height(16.dp))
                        ActionRow("释放核心内存", "清理缓存，不影响现有连接", enabled, onClick = onReleaseMemory)
                        ActionRow("重置流量统计", "累计上传和下载从零开始", enabled, onClick = onResetTraffic)
                        ActionRow("清空历史记录", "删除已结束的请求和 DNS 记录", enabled) { confirmClear = true }
                    }
                }
                item {
                    SectionCard(title = "后台保活与系统") {
                        ActionRow(
                            title = "忽略电池优化",
                            summary = if (state.batteryUnrestricted) "已允许在后台持续运行" else "未允许，系统可能在后台结束代理",
                            value = if (state.batteryUnrestricted) "已允许" else "去设置",
                            onClick = onDisableBatteryOptimization,
                        )
                        ActionRow(
                            title = "应用详情",
                            summary = "小米等系统要在这里允许自启动，并把省电策略设为无限制",
                            onClick = onOpenAppDetails,
                        )
                        ActionRow(
                            title = "始终开启的 VPN",
                            summary = "在系统 VPN 设置中打开后，开机自动启动代理",
                            onClick = onOpenVpnSettings,
                        )
                        Note(
                            "如果同时打开「屏蔽未使用 VPN 的所有连接」，被分应用代理绕过的应用也会断网。" +
                                "当前配置无法加载时，核心会改用上次成功的配置，并在仪表盘提示。",
                        )
                    }
                }
                item {
                    SectionCard(title = "关于") {
                        AboutRow("应用版本", BuildConfig.VERSION_NAME)
                        ThinDivider()
                        AboutRow("Concord Rust 核心", versionLabel(loaded.coreVersion))
                        ThinDivider()
                        AboutRow("许可证", "GPL-3.0-or-later")
                    }
                }
            }
        }
    }

    if (portDialogOpen) {
        LocalPortDialog(
            title = "设置代理端口",
            confirm = "写入配置",
            busy = state.settingsBusy,
            onConfirm = {
                portDialogOpen = false
                onSetLocalPort(it)
            },
            onDismiss = { portDialogOpen = false },
        )
    }

    if (confirmClear) {
        ConfirmDialog(
            title = "清空历史记录？",
            text = "已结束的请求和 DNS 查询记录会被删除，进行中的连接不受影响。",
            confirm = "清空",
            onDismiss = { confirmClear = false },
            onConfirm = onClearHistory,
        )
    }
}

fun versionLabel(raw: String): String = when {
    raw.isBlank() -> "未连接"
    raw.startsWith("v") -> raw
    else -> "v$raw"
}

@Composable
private fun Note(text: String) {
    Text(
        text = text,
        style = MaterialTheme.typography.bodySmall,
        color = MaterialTheme.colorScheme.onSurfaceVariant,
        modifier = Modifier.padding(horizontal = 16.dp, vertical = 10.dp),
    )
}

@Composable
private fun SubTitle(text: String) = CardTitle(text, Modifier.padding(start = 16.dp, end = 16.dp, top = 14.dp, bottom = 2.dp))

@Composable
private fun ActionRow(
    title: String,
    summary: String,
    enabled: Boolean = true,
    value: String = "",
    onClick: () -> Unit,
) {
    Row(
        modifier = Modifier
            .fillMaxWidth()
            .clickable(enabled = enabled, onClick = onClick)
            .padding(horizontal = 16.dp, vertical = 10.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Column(modifier = Modifier.weight(1f)) {
            Text(title, style = MaterialTheme.typography.bodyLarge)
            Text(
                text = summary,
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
            )
        }
        Spacer(Modifier.width(12.dp))
        Text(value, style = MaterialTheme.typography.bodyMedium, color = MaterialTheme.colorScheme.onSurfaceVariant)
        Icon(Icons.Outlined.ChevronRight, contentDescription = null, tint = MaterialTheme.colorScheme.onSurfaceVariant)
    }
}

@Composable
private fun HistoryLimit(title: String, value: Int, enabled: Boolean, onSelect: (Int) -> Unit) {
    SubTitle(title)
    SegmentedControl(
        options = CoreSettings.HISTORY_CHOICES,
        selected = value,
        label = Int::toString,
        enabled = enabled,
        modifier = Modifier.padding(start = 16.dp, end = 16.dp, top = 8.dp),
        onSelect = onSelect,
    )
}

@Composable
private fun AboutRow(label: String, value: String) {
    Row(
        modifier = Modifier.fillMaxWidth().padding(horizontal = 16.dp, vertical = 12.dp),
        horizontalArrangement = Arrangement.SpaceBetween,
    ) {
        Text(label, style = MaterialTheme.typography.bodyMedium)
        SelectionContainer {
            Text(
                text = value,
                style = MaterialTheme.typography.bodyMedium,
                fontFamily = FontFamily.Monospace,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
            )
        }
    }
}
