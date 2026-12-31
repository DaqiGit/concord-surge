package io.concordsurge.ui

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.outlined.Apps
import androidx.compose.material.icons.outlined.BatteryChargingFull
import androidx.compose.material.icons.outlined.Contrast
import androidx.compose.material.icons.outlined.Dns
import androidx.compose.material.icons.outlined.History
import androidx.compose.material.icons.outlined.Hub
import androidx.compose.material.icons.outlined.Info
import androidx.compose.material.icons.outlined.Lan
import androidx.compose.material.icons.outlined.Language
import androidx.compose.material.icons.outlined.Memory
import androidx.compose.material.icons.outlined.Notifications
import androidx.compose.material.icons.outlined.RocketLaunch
import androidx.compose.material.icons.outlined.Settings
import androidx.compose.material.icons.outlined.SystemUpdate
import androidx.compose.material.icons.outlined.Terminal
import androidx.compose.material.icons.outlined.VpnKey
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.unit.dp
import io.concordsurge.BuildConfig
import io.concordsurge.shared.model.ThemeMode
import io.concordsurge.shared.model.ThemePalette
import io.concordsurge.shared.model.VpnRunState
import io.concordsurge.ui.settings.versionLabel
import io.concordsurge.ui.theme.SurgeSpacing
import io.concordsurge.ui.theme.isDark

@Composable
fun MoreScreen(
    state: MainUiState,
    onSelectTheme: (ThemeMode) -> Unit,
    onSelectPalette: (ThemePalette) -> Unit,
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
            SurgeInsetGroup(title = "个性化", modifier = group) {
                SurgeGroupedRow(
                    title = "外观",
                    icon = Icons.Outlined.Contrast,
                    value = "${state.themePalette.label} · ${state.themeMode.label}",
                    divider = false,
                    onClick = { themeSheet = true },
                )
            }
        }
        item {
            SurgeInsetGroup(title = "网络与代理", modifier = group) {
                SurgeGroupedRow(
                    title = "DNS 设置",
                    icon = Icons.Outlined.Dns,
                    value = when {
                        loaded == null -> ""
                        loaded.yamlParseError != null -> "无法读取"
                        else -> loaded.dnsMode?.label ?: "配置未指定"
                    },
                    onClick = onOpenDns,
                )
                SurgeGroupedRow(
                    title = "Tailscale",
                    icon = Icons.Outlined.Hub,
                    value = tailscaleBadge(state),
                    onClick = onOpenTailscale,
                )
                SurgeGroupedRow(
                    title = "IPv6",
                    icon = Icons.Outlined.Language,
                    value = settings?.ipv6Mode?.label.orEmpty(),
                    onClick = onOpenSettings,
                )
                SurgeGroupedRow(
                    title = "本地代理端口",
                    icon = Icons.Outlined.Lan,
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
                    icon = Icons.Outlined.Apps,
                    value = perAppLabel(settings?.perApp),
                    onClick = onOpenPerAppProxy,
                )
                SurgeGroupedRow(
                    title = "远程控制 (MCP / CLI)",
                    icon = Icons.Outlined.Terminal,
                    value = when {
                        state.controllerState?.status?.running == true -> "运行中 :${state.controllerState.config.port}"
                        state.controllerState?.config?.enabled == true -> "已开启"
                        else -> "未开启"
                    },
                    onClick = onOpenControllerSettings,
                )
                SurgeGroupedRow(
                    title = "始终开启的 VPN",
                    icon = Icons.Outlined.VpnKey,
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
                    icon = Icons.Outlined.Memory,
                    value = settings?.memoryBudget?.let { "${it.label} ${it.megabytes} MB" }.orEmpty(),
                    onClick = onOpenSettings,
                )
                SurgeGroupedRow(
                    title = "历史记录上限",
                    icon = Icons.Outlined.History,
                    value = settings?.let { "请求 ${it.maxRequests} · DNS ${it.maxDns}" }.orEmpty(),
                    onClick = onOpenSettings,
                )
                SurgeGroupedRow(
                    title = "忽略电池优化",
                    icon = Icons.Outlined.BatteryChargingFull,
                    value = if (state.batteryUnrestricted) "已允许" else "去设置",
                    onClick = onDisableBatteryOptimization,
                )
                SurgeGroupedRow(
                    title = "自启动与省电策略",
                    icon = Icons.Outlined.RocketLaunch,
                    divider = false,
                    onClick = onOpenAppDetails,
                )
            }
        }
        item {
            SurgeInsetGroup(title = "关于与系统", modifier = group) {
                SurgeGroupedRow(
                    title = "通知",
                    icon = Icons.Outlined.Notifications,
                    value = if (state.notificationsEnabled) "已开启" else "已关闭",
                    onClick = onOpenNotificationSettings,
                )
                SurgeGroupedRow(
                    title = "全部设置",
                    icon = Icons.Outlined.Settings,
                    onClick = onOpenSettings,
                )
                val avail = state.appUpdate.availableRelease
                SurgeGroupedRow(
                    title = "应用更新",
                    icon = Icons.Outlined.SystemUpdate,
                    subtitle = avail?.let { "发现新版本 v${it.versionName}，点击下载安装" },
                    value = if (avail != null) "新版本 v${avail.versionName}" else versionLabel(BuildConfig.VERSION_NAME),
                    onClick = onOpenAppUpdate,
                )
                SurgeGroupedRow(
                    title = "关于 Concord Surge",
                    icon = Icons.Outlined.Info,
                    subtitle = loaded?.let { "Concord Rust 核心 ${versionLabel(it.coreVersion)}" },
                    value = versionLabel(BuildConfig.VERSION_NAME),
                    divider = false,
                    onClick = onOpenSettings,
                )
            }
        }
    }

    if (themeSheet) {
        // The sheet's bottom space lies inside the scroll, so the last card's shadow is not cut flat.
        ConcordSheet(
            title = "外观",
            onDismiss = { themeSheet = false },
            skipPartiallyExpanded = true,
            bottomPadding = 0.dp,
        ) {
            Column(
                modifier = Modifier
                    .fillMaxWidth()
                    .verticalScroll(rememberScrollState())
                    .padding(start = 16.dp, end = 16.dp, bottom = 24.dp),
                verticalArrangement = Arrangement.spacedBy(SurgeSpacing.lg),
            ) {
                SurgeInsetGroup(title = "配色") {
                    PalettePicker(
                        selected = state.themePalette,
                        dark = state.themeMode.isDark(),
                        onSelect = onSelectPalette,
                        modifier = Modifier.padding(SurgeSpacing.cardPadding),
                    )
                }
                SurgeInsetGroup(title = "深浅") {
                    ThemeMode.entries.forEachIndexed { index, mode ->
                        SurgeCheckRow(
                            title = mode.label,
                            summary = when (mode) {
                                ThemeMode.SYSTEM -> "跟随系统深色模式自动切换"
                                ThemeMode.DARK -> "始终使用深色"
                                ThemeMode.LIGHT -> "始终使用浅色"
                            },
                            selected = mode == state.themeMode,
                            enabled = true,
                        ) {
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
}
