package io.concordsurge.ui

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.Apps
import androidx.compose.material.icons.rounded.BatteryChargingFull
import androidx.compose.material.icons.rounded.Contrast
import androidx.compose.material.icons.rounded.Dns
import androidx.compose.material.icons.rounded.History
import androidx.compose.material.icons.rounded.Hub
import androidx.compose.material.icons.rounded.Info
import androidx.compose.material.icons.rounded.Language
import androidx.compose.material.icons.rounded.Lan
import androidx.compose.material.icons.rounded.Memory
import androidx.compose.material.icons.rounded.Notifications
import androidx.compose.material.icons.rounded.RocketLaunch
import androidx.compose.material.icons.rounded.Settings
import androidx.compose.material.icons.rounded.SystemUpdate
import androidx.compose.material.icons.rounded.Terminal
import androidx.compose.material.icons.rounded.VpnKey
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.unit.dp
import io.concordsurge.BuildConfig
import io.concordsurge.shared.model.ThemeMode
import io.concordsurge.shared.model.VpnRunState
import io.concordsurge.ui.settings.versionLabel
import io.concordsurge.ui.theme.SurgePalette

@Composable
fun MoreScreen(
    state: MainUiState,
    onSelectTheme: (ThemeMode) -> Unit,
    onOpenDns: () -> Unit,
    onOpenTailscale: () -> Unit,
    onOpenSettings: () -> Unit,
    onOpenControllerSettings: () -> Unit,
    onOpenAppUpdate: () -> Unit,
    onOpenPerAppProxy: () -> Unit,
    onOpenVpnSettings: () -> Unit,
    onDisableBatteryOptimization: () -> Unit,
    onOpenNotificationSettings: () -> Unit,
    onOpenAppDetails: () -> Unit,
) {
    var themeSheet by remember { mutableStateOf(false) }
    val loaded = state.settings
    val settings = loaded?.settings
    val group = Modifier.padding(horizontal = 16.dp)

    LazyColumn(
        modifier = Modifier.fillMaxSize(),
        contentPadding = PaddingValues(bottom = ListBottomPadding),
        verticalArrangement = Arrangement.spacedBy(24.dp),
    ) {
        item {
            SurgeLargeHeader(AppTab.MORE.label)
            SurgeInsetGroup(title = "外观", modifier = group) {
                SurgeGroupedRow(
                    title = "深色外观",
                    icon = Icons.Rounded.Contrast,
                    iconColor = SurgePalette.indigo,
                    value = state.themeMode.label,
                    divider = false,
                    onClick = { themeSheet = true },
                )
            }
        }
        item {
            SurgeInsetGroup(title = "网络与代理", modifier = group) {
                SurgeGroupedRow(
                    title = "DNS 设置",
                    icon = Icons.Rounded.Dns,
                    iconColor = SurgePalette.blue,
                    value = when {
                        loaded == null -> ""
                        loaded.yamlParseError != null -> "无法读取"
                        else -> loaded.dnsMode?.label ?: "配置未指定"
                    },
                    onClick = onOpenDns,
                )
                SurgeGroupedRow(
                    title = "Tailscale",
                    icon = Icons.Rounded.Hub,
                    iconColor = SurgePalette.sky,
                    value = tailscaleBadge(state),
                    onClick = onOpenTailscale,
                )
                SurgeGroupedRow(
                    title = "IPv6",
                    icon = Icons.Rounded.Language,
                    iconColor = SurgePalette.sky,
                    value = settings?.ipv6Mode?.label.orEmpty(),
                    onClick = onOpenSettings,
                )
                SurgeGroupedRow(
                    title = "本地代理端口",
                    icon = Icons.Rounded.Lan,
                    iconColor = SurgePalette.green,
                    value = when (state.status.localProxy) {
                        VpnRunState.RUNNING -> "运行中"
                        VpnRunState.STARTING -> "启动中"
                        VpnRunState.STOPPING -> "停止中"
                        VpnRunState.ERROR -> "出错"
                        VpnRunState.STOPPED -> "未开启"
                    },
                    onClick = onOpenSettings,
                )
                SurgeGroupedRow(
                    title = "分应用代理",
                    icon = Icons.Rounded.Apps,
                    iconColor = SurgePalette.coral,
                    value = perAppLabel(settings?.perApp),
                    onClick = onOpenPerAppProxy,
                )
                SurgeGroupedRow(
                    title = "远程控制 (MCP / CLI)",
                    icon = Icons.Rounded.Terminal,
                    iconColor = SurgePalette.indigo,
                    value = when {
                        state.controllerState?.status?.running == true -> "运行中 :${state.controllerState.config.port}"
                        state.controllerState?.config?.enabled == true -> "已开启"
                        else -> "未开启"
                    },
                    onClick = onOpenControllerSettings,
                )
                SurgeGroupedRow(
                    title = "始终开启的 VPN",
                    icon = Icons.Rounded.VpnKey,
                    iconColor = SurgePalette.purple,
                    value = "系统设置",
                    divider = false,
                    onClick = onOpenVpnSettings,
                )
            }
        }
        item {
            SurgeInsetGroup(
                title = "内存与保活",
                footer = "小米等系统还要在「自启动与省电策略」中允许自启动，并把省电策略设为无限制。",
                modifier = group,
            ) {
                SurgeGroupedRow(
                    title = "内存预设",
                    icon = Icons.Rounded.Memory,
                    iconColor = SurgePalette.magenta,
                    value = settings?.memoryBudget?.let { "${it.label} ${it.megabytes} MB" }.orEmpty(),
                    onClick = onOpenSettings,
                )
                SurgeGroupedRow(
                    title = "历史记录上限",
                    icon = Icons.Rounded.History,
                    iconColor = SurgePalette.amber,
                    value = settings?.let { "请求 ${it.maxRequests} · DNS ${it.maxDns}" }.orEmpty(),
                    onClick = onOpenSettings,
                )
                SurgeGroupedRow(
                    title = "忽略电池优化",
                    icon = Icons.Rounded.BatteryChargingFull,
                    iconColor = SurgePalette.green,
                    value = if (state.batteryUnrestricted) "已允许" else "去设置",
                    onClick = onDisableBatteryOptimization,
                )
                SurgeGroupedRow(
                    title = "自启动与省电策略",
                    icon = Icons.Rounded.RocketLaunch,
                    iconColor = SurgePalette.coral,
                    divider = false,
                    onClick = onOpenAppDetails,
                )
            }
        }
        item {
            SurgeInsetGroup(title = "关于与系统", modifier = group) {
                SurgeGroupedRow(
                    title = "通知",
                    icon = Icons.Rounded.Notifications,
                    iconColor = SurgePalette.berry,
                    value = if (state.notificationsEnabled) "已开启" else "已关闭",
                    onClick = onOpenNotificationSettings,
                )
                SurgeGroupedRow(
                    title = "全部设置",
                    icon = Icons.Rounded.Settings,
                    iconColor = SurgePalette.gray,
                    onClick = onOpenSettings,
                )
                val avail = state.appUpdate.availableRelease
                SurgeGroupedRow(
                    title = "应用更新",
                    icon = Icons.Rounded.SystemUpdate,
                    iconColor = if (avail != null) SurgePalette.green else SurgePalette.sky,
                    subtitle = avail?.let { "发现新版本 v${it.versionName}，点击下载安装" },
                    value = if (avail != null) "新版本 v${avail.versionName}" else versionLabel(BuildConfig.VERSION_NAME),
                    onClick = onOpenAppUpdate,
                )
                SurgeGroupedRow(
                    title = "关于 Concord Surge",
                    icon = Icons.Rounded.Info,
                    iconColor = SurgePalette.blue,
                    subtitle = loaded?.let { "Concord Rust 核心 ${versionLabel(it.coreVersion)}" },
                    value = versionLabel(BuildConfig.VERSION_NAME),
                    divider = false,
                    onClick = onOpenSettings,
                )
            }
        }
    }

    if (themeSheet) {
        ConcordSheet(title = "深色外观", onDismiss = { themeSheet = false }) {
            SurgeInsetGroup(modifier = Modifier.padding(horizontal = 16.dp)) {
                ThemeMode.entries.forEachIndexed { index, mode ->
                    SurgeCheckRow(
                        title = mode.label,
                        summary = when (mode) {
                            ThemeMode.SYSTEM -> "跟随系统深色模式自动切换"
                            ThemeMode.DARK -> "纯黑画布，OLED 屏幕更省电"
                            ThemeMode.LIGHT -> "浅灰分组画布与洁净白色卡片"
                        },
                        selected = mode == state.themeMode,
                        enabled = true,
                    ) {
                        themeSheet = false
                        onSelectTheme(mode)
                    }
                    if (index < ThemeMode.entries.lastIndex) {
                        SurgeIndentedDivider(start = 16.dp, end = 16.dp)
                    }
                }
            }
        }
    }
}
