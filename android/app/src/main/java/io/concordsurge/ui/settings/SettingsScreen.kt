package io.concordsurge.ui.settings

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ColumnScope
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.text.selection.SelectionContainer
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.outlined.BatterySaver
import androidx.compose.material.icons.outlined.Contrast
import androidx.compose.material.icons.outlined.DeleteSweep
import androidx.compose.material.icons.outlined.Dns
import androidx.compose.material.icons.outlined.Hub
import androidx.compose.material.icons.outlined.Info
import androidx.compose.material.icons.outlined.Language
import androidx.compose.material.icons.outlined.Memory
import androidx.compose.material.icons.outlined.Numbers
import androidx.compose.material.icons.outlined.Palette
import androidx.compose.material.icons.outlined.RestartAlt
import androidx.compose.material.icons.outlined.SwapVert
import androidx.compose.material.icons.outlined.SystemUpdate
import androidx.compose.material.icons.outlined.Terminal
import androidx.compose.material.icons.outlined.VpnKey
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.unit.dp
import io.concordsurge.BuildConfig
import io.concordsurge.shared.model.CoreSettings
import io.concordsurge.shared.model.DnsMode
import io.concordsurge.shared.model.Ipv6Mode
import io.concordsurge.shared.model.MemoryBudget
import io.concordsurge.shared.model.ThemeMode
import io.concordsurge.shared.model.ThemePalette
import io.concordsurge.ui.ConfirmDialog
import io.concordsurge.ui.EmptyState
import io.concordsurge.ui.ListBottomPadding
import io.concordsurge.ui.LocalPortDialog
import io.concordsurge.ui.LocalProxySection
import io.concordsurge.ui.MainUiState
import io.concordsurge.ui.PalettePicker
import io.concordsurge.ui.SurgeCardSurface
import io.concordsurge.ui.SurgeCheckRow
import io.concordsurge.ui.SurgeFootnote
import io.concordsurge.ui.SurgeIndentedDivider
import io.concordsurge.ui.SurgeKeyValueRow
import io.concordsurge.ui.SurgeListRow
import io.concordsurge.ui.SurgePillSegments
import io.concordsurge.ui.SurgeSecondaryPage
import io.concordsurge.ui.SurgeSectionLabel
import io.concordsurge.ui.tailscaleBadge
import io.concordsurge.ui.theme.isDark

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
    onSelectPalette: (ThemePalette) -> Unit,
    onToggleLocalProxy: (Boolean) -> Unit,
    onSetLocalPort: (Int) -> Unit,
    onOpenTailscale: () -> Unit,
    onOpenControllerSettings: () -> Unit,
    onOpenAppUpdate: () -> Unit,
    onDisableBatteryOptimization: () -> Unit,
    onOpenAppDetails: () -> Unit,
) {
    var confirmClear by remember { mutableStateOf(false) }
    var portDialogOpen by remember { mutableStateOf(false) }

    SurgeSecondaryPage(title = "系统设置", onBack = onBack) { padding ->
        val loaded = state.settings
        if (loaded == null) {
            Column(Modifier.padding(padding)) { EmptyState("正在读取设置", loading = true) }
            return@SurgeSecondaryPage
        }
        val settings = loaded.settings
        val enabled = !state.settingsBusy
        Column(modifier = Modifier.fillMaxSize().padding(padding)) {
            if (state.settingsBusy) LinearProgressIndicator(modifier = Modifier.fillMaxWidth())
            LazyColumn(
                contentPadding = PaddingValues(start = 16.dp, end = 16.dp, top = 8.dp, bottom = ListBottomPadding),
                verticalArrangement = Arrangement.spacedBy(24.dp),
            ) {
                item {
                    Section("外观") {
                        SurgeListRow("深浅", icon = Icons.Outlined.Contrast)
                        CardSegments(ThemeMode.entries, state.themeMode, ThemeMode::label, onSelect = onSelectTheme)
                        SurgeIndentedDivider(start = 16.dp)
                        SurgeListRow("配色", icon = Icons.Outlined.Palette)
                        PalettePicker(
                            selected = state.themePalette,
                            dark = state.themeMode.isDark(),
                            onSelect = onSelectPalette,
                            modifier = Modifier.padding(start = 16.dp, end = 16.dp, bottom = 14.dp),
                        )
                    }
                }
                item {
                    Section(
                        title = "DNS 模式",
                        note = if (loaded.yamlParseError != null) {
                            "无法修改：${loaded.yamlParseError}"
                        } else if (loaded.dnsMode == null) {
                            "当前配置没有指定 DNS 模式。选择后会写入当前配置文件。"
                        } else {
                            "修改会写入当前配置文件。"
                        },
                    ) {
                        SurgeCheckRow(
                            title = DnsMode.FAKE_IP.label,
                            summary = "连接更快、分流更准。应用得到虚拟地址，DNS 页面看不到这些查询",
                            selected = loaded.dnsMode == DnsMode.FAKE_IP,
                            enabled = enabled && loaded.yamlParseError == null,
                            onClick = { onSelectDnsMode(DnsMode.FAKE_IP) },
                        )
                        SurgeIndentedDivider(start = 16.dp)
                        SurgeCheckRow(
                            title = DnsMode.REDIR_HOST.label,
                            summary = "返回真实地址，DNS 页面能看到完整记录，首次连接多等一次解析",
                            selected = loaded.dnsMode == DnsMode.REDIR_HOST,
                            enabled = enabled && loaded.yamlParseError == null,
                            onClick = { onSelectDnsMode(DnsMode.REDIR_HOST) },
                        )
                    }
                }
                item {
                    Section(
                        title = "网络与代理",
                        note = "IPv6：${settings.ipv6Mode.summary}。当前${if (state.status.ipv6) "已开启" else "已关闭"}，" +
                            "VPN 运行时修改会重建连接。",
                    ) {
                        SurgeListRow("IPv6", icon = Icons.Outlined.Language)
                        CardSegments(Ipv6Mode.entries, settings.ipv6Mode, Ipv6Mode::label, enabled, onSelectIpv6Mode)
                        SurgeIndentedDivider(start = 16.dp)
                        LocalProxySection(state.status, state.ipcConnected, onToggleLocalProxy)
                        SurgeIndentedDivider()
                        SurgeListRow(
                            title = "设置代理端口",
                            icon = Icons.Outlined.Numbers,
                            summary = "写入当前配置的 mixed-port",
                            enabled = enabled,
                            onClick = { portDialogOpen = true },
                        )
                        SurgeIndentedDivider()
                        SurgeListRow(
                            title = "Tailscale",
                            icon = Icons.Outlined.Hub,
                            summary = "内置 Tailscale 组网、出口节点与入站端口转发",
                            value = tailscaleBadge(state).ifBlank { "未开启" },
                            onClick = onOpenTailscale,
                        )
                        SurgeIndentedDivider()
                        SurgeListRow(
                            title = "远程控制 (MCP / CLI)",
                            icon = Icons.Outlined.Terminal,
                            summary = "HTTP REST API 与 Streamable HTTP /mcp 控制器",
                            value = if (state.controllerState?.status?.running == true) {
                                "运行中 :${state.controllerState.config.port}"
                            } else {
                                "未开启"
                            },
                            onClick = onOpenControllerSettings,
                        )
                    }
                }
                item {
                    Section(
                        title = "内存预设",
                        note = "这是核心在启动后可以新增的内存，不含 Android 进程自带的部分。" +
                            "超出时核心会断开现有连接并清理缓存。切换预设会重新加载配置。",
                    ) {
                        MemoryBudget.entries.forEachIndexed { index, budget ->
                            if (index > 0) SurgeIndentedDivider(start = 16.dp)
                            SurgeCheckRow(
                                title = budget.label,
                                summary = budget.summary,
                                value = "${budget.megabytes} MB",
                                selected = settings.memoryBudget == budget,
                                enabled = enabled,
                                onClick = { onSelectMemoryBudget(budget) },
                            )
                        }
                    }
                }
                item {
                    Section("历史与维护") {
                        SurgeListRow("请求保留条数", icon = Icons.Outlined.SwapVert)
                        CardSegments(CoreSettings.HISTORY_CHOICES, settings.maxRequests, Int::toString, enabled) {
                            onSetHistoryLimits(it, settings.maxDns)
                        }
                        SurgeIndentedDivider(start = 16.dp)
                        SurgeListRow("DNS 保留条数", icon = Icons.Outlined.Dns)
                        CardSegments(CoreSettings.HISTORY_CHOICES, settings.maxDns, Int::toString, enabled) {
                            onSetHistoryLimits(settings.maxRequests, it)
                        }
                        SurgeIndentedDivider(start = 16.dp)
                        SurgeListRow(
                            title = "释放核心内存",
                            icon = Icons.Outlined.Memory,
                            summary = "清理缓存，不影响现有连接",
                            enabled = enabled,
                            onClick = onReleaseMemory,
                        )
                        SurgeIndentedDivider()
                        SurgeListRow(
                            title = "重置流量统计",
                            icon = Icons.Outlined.RestartAlt,
                            summary = "累计上传和下载从零开始",
                            enabled = enabled,
                            onClick = onResetTraffic,
                        )
                        SurgeIndentedDivider()
                        SurgeListRow(
                            title = "清空历史记录",
                            icon = Icons.Outlined.DeleteSweep,
                            tint = MaterialTheme.colorScheme.error,
                            summary = "删除已结束的请求和 DNS 记录",
                            enabled = enabled,
                            onClick = { confirmClear = true },
                        )
                    }
                }
                item {
                    Section(
                        title = "后台保活与系统",
                        note = "如果同时打开「屏蔽未使用 VPN 的所有连接」，被分应用代理绕过的应用也会断网。" +
                            "当前配置无法加载时，核心会改用上次成功的配置，并在首页提示。",
                    ) {
                        SurgeListRow(
                            title = "忽略电池优化",
                            icon = Icons.Outlined.BatterySaver,
                            summary = if (state.batteryUnrestricted) "已允许在后台持续运行" else "未允许，系统可能在后台结束代理",
                            value = if (state.batteryUnrestricted) "已允许" else "去设置",
                            onClick = onDisableBatteryOptimization,
                        )
                        SurgeIndentedDivider()
                        SurgeListRow(
                            title = "应用详情",
                            icon = Icons.Outlined.Info,
                            summary = "小米等系统要在这里允许自启动，并把省电策略设为无限制",
                            onClick = onOpenAppDetails,
                        )
                        SurgeIndentedDivider()
                        SurgeListRow(
                            title = "始终开启的 VPN",
                            icon = Icons.Outlined.VpnKey,
                            summary = "在系统 VPN 设置中打开后，开机自动启动代理",
                            onClick = onOpenVpnSettings,
                        )
                    }
                }
                item {
                    Section("关于") {
                        val avail = state.appUpdate.availableRelease
                        SurgeListRow(
                            title = "检查应用更新",
                            icon = Icons.Outlined.SystemUpdate,
                            summary = avail?.let { "发现新版本 v${it.versionName}，支持软件内下载与覆盖安装" }
                                ?: "支持 GitHub Releases 与自定义更新源",
                            value = avail?.let { "v${it.versionName}" } ?: versionLabel(BuildConfig.VERSION_NAME),
                            onClick = onOpenAppUpdate,
                        )
                        SurgeIndentedDivider()
                        SelectionContainer {
                            Column {
                                SurgeKeyValueRow("应用版本", "${BuildConfig.VERSION_NAME} (Build ${BuildConfig.VERSION_CODE})")
                                SurgeKeyValueRow("Concord Rust 核心", versionLabel(loaded.coreVersion))
                                SurgeKeyValueRow("许可证", "GPL-3.0-or-later", last = true)
                            }
                        }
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

/** A card with its title above and what there is to know about it below. */
@Composable
private fun Section(title: String, note: String? = null, content: @Composable ColumnScope.() -> Unit) = Column {
    SurgeSectionLabel(title)
    SurgeCardSurface(content = content)
    if (note != null) SurgeFootnote(note)
}

/** The choices for the row above them. */
@Composable
private fun <T> CardSegments(
    options: List<T>,
    selected: T,
    label: (T) -> String,
    enabled: Boolean = true,
    onSelect: (T) -> Unit,
) = SurgePillSegments(
    options = options,
    selected = selected,
    label = label,
    enabled = enabled,
    modifier = Modifier.padding(start = 16.dp, end = 16.dp, bottom = 14.dp),
    onSelect = onSelect,
)
