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
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.text.selection.SelectionContainer
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.outlined.Article
import androidx.compose.material.icons.outlined.Backup
import androidx.compose.material.icons.outlined.BatterySaver
import androidx.compose.material.icons.outlined.Block
import androidx.compose.material.icons.outlined.Contrast
import androidx.compose.material.icons.outlined.DeleteSweep
import androidx.compose.material.icons.outlined.FlashOff
import androidx.compose.material.icons.outlined.History
import androidx.compose.material.icons.outlined.Info
import androidx.compose.material.icons.outlined.Language
import androidx.compose.material.icons.outlined.Memory
import androidx.compose.material.icons.outlined.Notifications
import androidx.compose.material.icons.outlined.RestartAlt
import androidx.compose.material.icons.outlined.RocketLaunch
import androidx.compose.material.icons.outlined.Route
import androidx.compose.material.icons.outlined.SystemUpdate
import androidx.compose.material.icons.outlined.Terminal
import androidx.compose.material.icons.outlined.TravelExplore
import androidx.compose.material.icons.outlined.VpnKey
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.LocalHapticFeedback
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import io.concordsurge.BuildConfig
import io.concordsurge.shared.model.ControllerState
import io.concordsurge.shared.model.CoreSettings
import io.concordsurge.shared.model.Ipv6Mode
import io.concordsurge.shared.model.MemoryBudget
import io.concordsurge.shared.model.QuicBlockMode
import io.concordsurge.shared.model.RejectDropMode
import io.concordsurge.shared.model.ThemeMode
import io.concordsurge.shared.model.ThemePalette
import io.concordsurge.ui.theme.SurgeAlpha
import io.concordsurge.ui.theme.SurgeHaptics.tick
import io.concordsurge.ui.theme.SurgeSpacing
import io.concordsurge.ui.theme.isDark
import io.concordsurge.ui.theme.telemetryColors

private enum class MoreSheet {
    IPV6,
    REJECT_DROP_MODE,
    QUIC_BLOCK_MODE,
    MEMORY,
    HISTORY,
    THEME,
    ABOUT,
}

@Composable
fun MoreScreen(
    state: MainUiState,
    // --- Package B ---
    onOpenRouteTester: () -> Unit,
    onOpenLogs: () -> Unit,
    onSelectIpv6Mode: (Ipv6Mode) -> Unit,
    onSelectRejectDropMode: (RejectDropMode) -> Unit,
    onSelectQuicBlockMode: (QuicBlockMode) -> Unit,
    onSetSmartUrlTest: (Boolean) -> Unit,
    onOpenControllerSettings: () -> Unit,
    onOpenVpnSettings: () -> Unit,
    onSelectMemoryBudget: (MemoryBudget) -> Unit,
    onDisableBatteryOptimization: () -> Unit,
    onOpenAppDetails: () -> Unit,
    onSetHistoryLimits: (maxRequests: Int, maxDns: Int) -> Unit,
    onResetTraffic: () -> Unit,
    onClearHistory: () -> Unit,
    onSelectTheme: (ThemeMode) -> Unit,
    onSelectPalette: (ThemePalette) -> Unit,
    onOpenNotificationSettings: () -> Unit,
    onOpenAppUpdate: () -> Unit,
    // --- Package D ---
    onOpenBackupRestore: () -> Unit = {},
) {
    var activeSheet by remember { mutableStateOf<MoreSheet?>(null) }
    var confirmClearHistory by remember { mutableStateOf(false) }
    val loaded = state.settings
    val settings = loaded?.settings
    val canEditSettings = settings != null && !state.settingsBusy
    val group = Modifier.padding(horizontal = 16.dp)
    val haptics = LocalHapticFeedback.current
    val telemetry = MaterialTheme.telemetryColors
    val dark = state.themeMode.isDark()
    val fontScale = LocalDensity.current.fontScale

    SurgeTabPage {
        Box(modifier = Modifier.fillMaxSize()) {
            LazyColumn(
                modifier = Modifier.fillMaxSize(),
                contentPadding = PaddingValues(bottom = ListBottomPadding),
                verticalArrangement = Arrangement.spacedBy(24.dp),
            ) {
                item(key = "diagnostics", contentType = "more_section") {
                    SurgeLargeHeader(AppTab.MORE.label)
                    SurgeInsetGroup(title = "诊断", modifier = group) {
                        // --- Package B ---
                        SurgeGroupedRow(
                            title = "路由测试",
                            icon = Icons.Outlined.TravelExplore,
                            onClick = onOpenRouteTester,
                        )
                        SurgeGroupedRow(
                            title = "核心日志",
                            icon = Icons.AutoMirrored.Outlined.Article,
                            divider = false,
                            onClick = onOpenLogs,
                        )
                    }
                }

                item(key = "network", contentType = "more_section") {
                    SurgeInsetGroup(
                        title = "网络",
                        footer = "如果同时打开「屏蔽未使用 VPN 的所有连接」，被分应用代理绕过的应用也会断网。",
                        modifier = group,
                    ) {
                        SurgeGroupedRow(
                            title = "IPv6",
                            icon = Icons.Outlined.Language,
                            value = settings?.ipv6Mode?.label.orEmpty(),
                            enabled = canEditSettings,
                            onClick = { activeSheet = MoreSheet.IPV6 },
                        )
                        SurgeGroupedRow(
                            title = "REJECT-DROP 拦截方式",
                            icon = Icons.Outlined.Block,
                            value = settings?.rejectDropMode?.label.orEmpty(),
                            enabled = canEditSettings,
                            onClick = { activeSheet = MoreSheet.REJECT_DROP_MODE },
                        )
                        SurgeGroupedRow(
                            title = "屏蔽 QUIC",
                            icon = Icons.Outlined.FlashOff,
                            value = settings?.quicBlockMode?.label.orEmpty(),
                            enabled = canEditSettings,
                            onClick = { activeSheet = MoreSheet.QUIC_BLOCK_MODE },
                        )
                        val smartUrlTest = settings?.smartUrlTest == true
                        SurgeGroupedRow(
                            title = "自动测速组改用智能选路",
                            icon = Icons.Outlined.Route,
                            subtitle = "运行时将自动测速（url-test）策略组以智能选路执行，请求失败时自动尝试其他可用节点；不修改原配置。",
                            enabled = canEditSettings,
                            showChevron = false,
                            onClick = {
                                haptics.tick()
                                onSetSmartUrlTest(!smartUrlTest)
                            },
                            trailing = {
                                SurgeSwitch(
                                    checked = smartUrlTest,
                                    onCheckedChange = null,
                                    enabled = canEditSettings,
                                )
                            },
                        )
                        val controllerRunning = state.controllerState?.status?.running == true
                        val controllerLabel = controllerStatusLabel(state.controllerState)
                        SurgeGroupedRow(
                            title = "远程控制 (MCP / CLI)",
                            icon = Icons.Outlined.Terminal,
                            iconColor = if (controllerRunning) telemetry.healthy else Color.Unspecified,
                            value = if (controllerRunning) "" else controllerLabel,
                            trailing = if (controllerRunning) {
                                { MoreStatusPill(controllerLabel, telemetry.healthy) }
                            } else {
                                null
                            },
                            onClick = onOpenControllerSettings,
                        )
                        SurgeGroupedRow(
                            title = "始终开启的 VPN",
                            icon = Icons.Outlined.VpnKey,
                            subtitle = "在系统 VPN 设置中打开后，开机自动启动代理",
                            divider = false,
                            onClick = onOpenVpnSettings,
                        )
                    }
                }

                item(key = "background_memory", contentType = "more_section") {
                    SurgeInsetGroup(
                        title = "后台与内存",
                        footer = "小米等系统还要在「自启动与省电策略」中允许自启动，并把省电策略设为无限制。" +
                            "当前配置无法加载时，核心会改用上次成功的配置，并在首页提示。",
                        modifier = group,
                    ) {
                        SurgeGroupedRow(
                            title = "内存预设",
                            icon = Icons.Outlined.Memory,
                            value = memoryBudgetLabel(settings),
                            enabled = canEditSettings,
                            onClick = { activeSheet = MoreSheet.MEMORY },
                        )
                        SurgeGroupedRow(
                            title = "忽略电池优化",
                            icon = Icons.Outlined.BatterySaver,
                            iconColor = if (state.batteryUnrestricted) telemetry.healthy else telemetry.caution,
                            subtitle = if (state.batteryUnrestricted) {
                                "已允许在后台持续运行"
                            } else {
                                "未允许，系统可能在后台结束代理"
                            },
                            trailing = {
                                MoreStatusPill(
                                    text = if (state.batteryUnrestricted) "已允许" else "去设置",
                                    color = if (state.batteryUnrestricted) telemetry.healthy else telemetry.caution,
                                )
                            },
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

                item(key = "history_maintenance", contentType = "more_section") {
                    SurgeInsetGroup(title = "历史与维护", modifier = group) {
                        // --- Package D ---
                        SurgeGroupedRow(
                            title = "备份与恢复",
                            icon = Icons.Outlined.Backup,
                            subtitle = "整机加密 ZIP 备份与一键安全恢复",
                            onClick = onOpenBackupRestore,
                        )
                        // Adaptive SurgeGroupedRow stacks this cleanly onto a full-width line at >= 1.2x font scale.
                        SurgeGroupedRow(
                            title = "保留条数",
                            icon = Icons.Outlined.History,
                            value = historyLimitsLabel(settings),
                            enabled = canEditSettings,
                            onClick = { activeSheet = MoreSheet.HISTORY },
                        )
                        SurgeGroupedRow(
                            title = "重置流量统计",
                            icon = Icons.Outlined.RestartAlt,
                            subtitle = "累计上传和下载从零开始",
                            enabled = state.ipcConnected && !state.settingsBusy,
                            showChevron = false,
                            onClick = onResetTraffic,
                        )
                        SurgeGroupedRow(
                            title = "清空历史记录",
                            titleColor = telemetry.critical,
                            icon = Icons.Outlined.DeleteSweep,
                            iconColor = telemetry.critical,
                            subtitle = "删除已结束的请求和 DNS 记录",
                            enabled = state.ipcConnected && !state.settingsBusy,
                            divider = false,
                            showChevron = false,
                            onClick = { confirmClearHistory = true },
                        )
                    }
                }

                item(key = "app", contentType = "more_section") {
                    SurgeInsetGroup(title = "应用", modifier = group) {
                        val appearanceText = "${state.themePalette.label} · ${state.themeMode.label}"
                        val stackAppearance = shouldStackGroupedRowValue("外观", appearanceText, fontScale)
                        SurgeGroupedRow(
                            title = "外观",
                            icon = Icons.Outlined.Contrast,
                            subtitle = if (stackAppearance) appearanceText else null,
                            trailing = {
                                Row(verticalAlignment = Alignment.CenterVertically) {
                                    if (!stackAppearance) {
                                        Text(
                                            text = appearanceText,
                                            style = MaterialTheme.typography.bodyMedium,
                                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                                            maxLines = 1,
                                        )
                                        Spacer(Modifier.width(8.dp))
                                    }
                                    PaletteMiniSwatch(palette = state.themePalette, dark = dark)
                                    Spacer(Modifier.width(6.dp))
                                    SurgeChevron()
                                }
                            },
                            onClick = { activeSheet = MoreSheet.THEME },
                        )
                        SurgeGroupedRow(
                            title = "通知",
                            icon = Icons.Outlined.Notifications,
                            iconColor = if (state.notificationsEnabled) Color.Unspecified else telemetry.caution,
                            value = if (state.notificationsEnabled) "已开启" else "",
                            trailing = if (!state.notificationsEnabled) {
                                { MoreStatusPill("已关闭", telemetry.caution) }
                            } else {
                                null
                            },
                            onClick = onOpenNotificationSettings,
                        )
                        val avail = state.appUpdate.availableRelease
                        SurgeGroupedRow(
                            title = "应用更新",
                            icon = Icons.Outlined.SystemUpdate,
                            iconColor = if (avail != null) telemetry.flow else Color.Unspecified,
                            subtitle = avail?.let { "发现新版本 v${it.versionName}，点击下载安装" },
                            value = if (avail == null) versionLabel(BuildConfig.VERSION_NAME) else "",
                            trailing = if (avail != null) {
                                { MoreStatusPill("v${avail.versionName}", telemetry.flow) }
                            } else {
                                null
                            },
                            onClick = onOpenAppUpdate,
                        )
                        SurgeGroupedRow(
                            title = "关于",
                            icon = Icons.Outlined.Info,
                            subtitle = loaded?.let { "Concord Rust 核心 ${versionLabel(it.coreVersion)}" },
                            value = versionLabel(BuildConfig.VERSION_NAME),
                            divider = false,
                            onClick = { activeSheet = MoreSheet.ABOUT },
                        )
                    }
                }
            }

            if (state.settingsBusy) {
                LinearProgressIndicator(
                    modifier = Modifier
                        .fillMaxWidth()
                        .align(Alignment.TopCenter),
                )
            }
        }
    }

    when (activeSheet) {
        MoreSheet.IPV6 -> {
            ConcordSheet(
                title = "IPv6",
                onDismiss = { activeSheet = null },
                skipPartiallyExpanded = true,
                bottomPadding = 0.dp,
            ) {
                Box(modifier = Modifier.fillMaxWidth()) {
                    Column(
                        modifier = Modifier
                            .fillMaxWidth()
                            .verticalScroll(rememberScrollState())
                            .padding(start = 16.dp, end = 16.dp, bottom = 24.dp),
                        verticalArrangement = Arrangement.spacedBy(SurgeSpacing.lg),
                    ) {
                        SurgeInsetGroup(footer = ipv6SheetFooter(state.status.ipv6)) {
                            Ipv6Mode.entries.forEachIndexed { index, mode ->
                                SurgeCheckRow(
                                    title = mode.label,
                                    summary = mode.summary,
                                    selected = settings?.ipv6Mode == mode,
                                    enabled = canEditSettings,
                                ) {
                                    haptics.tick()
                                    onSelectIpv6Mode(mode)
                                }
                                if (index < Ipv6Mode.entries.lastIndex) {
                                    SurgeIndentedDivider(start = 16.dp, end = 16.dp)
                                }
                            }
                        }
                    }
                    if (state.settingsBusy) {
                        LinearProgressIndicator(
                            modifier = Modifier
                                .fillMaxWidth()
                                .align(Alignment.TopCenter),
                        )
                    }
                }
            }
        }

        MoreSheet.REJECT_DROP_MODE -> {
            ConcordSheet(
                title = "REJECT-DROP 拦截方式",
                onDismiss = { activeSheet = null },
                skipPartiallyExpanded = true,
                bottomPadding = 0.dp,
            ) {
                Box(modifier = Modifier.fillMaxWidth()) {
                    Column(
                        modifier = Modifier
                            .fillMaxWidth()
                            .verticalScroll(rememberScrollState())
                            .padding(start = 16.dp, end = 16.dp, bottom = 24.dp),
                        verticalArrangement = Arrangement.spacedBy(SurgeSpacing.lg),
                    ) {
                        SurgeInsetGroup(
                            footer = "仅对新建立的 TUN TCP 连接生效。普通 REJECT、UDP/QUIC 及其他入站行为不变；" +
                                "遇到需要嗅探 SNI、MITM、DNS 解析或应用查询的规则时会自动回退到握手后挂起，绝不误杀。",
                        ) {
                            RejectDropMode.entries.forEachIndexed { index, mode ->
                                SurgeCheckRow(
                                    title = mode.label,
                                    summary = mode.summary,
                                    selected = settings?.rejectDropMode == mode,
                                    enabled = canEditSettings,
                                ) {
                                    haptics.tick()
                                    onSelectRejectDropMode(mode)
                                }
                                if (index < RejectDropMode.entries.lastIndex) {
                                    SurgeIndentedDivider(start = 16.dp, end = 16.dp)
                                }
                            }
                        }
                    }
                    if (state.settingsBusy) {
                        LinearProgressIndicator(
                            modifier = Modifier
                                .fillMaxWidth()
                                .align(Alignment.TopCenter),
                        )
                    }
                }
            }
        }

        MoreSheet.QUIC_BLOCK_MODE -> {
            ConcordSheet(
                title = "屏蔽 QUIC",
                onDismiss = { activeSheet = null },
                skipPartiallyExpanded = true,
                bottomPadding = 0.dp,
            ) {
                Box(modifier = Modifier.fillMaxWidth()) {
                    Column(
                        modifier = Modifier
                            .fillMaxWidth()
                            .verticalScroll(rememberScrollState())
                            .padding(start = 16.dp, end = 16.dp, bottom = 24.dp),
                        verticalArrangement = Arrangement.spacedBy(SurgeSpacing.lg),
                    ) {
                        SurgeInsetGroup(
                            footer = "实时生效，不修改原始配置。对支持的 TUN 流量尝试返回 ICMP 端口不可达，帮助浏览器与客户端更快降级到 TCP；" +
                                "不会影响节点自身的底层 UDP 隧道（如 Hysteria2、TUIC、WireGuard）或内核自身流量。",
                        ) {
                            QuicBlockMode.entries.forEachIndexed { index, mode ->
                                SurgeCheckRow(
                                    title = mode.label,
                                    summary = mode.summary,
                                    selected = settings?.quicBlockMode == mode,
                                    enabled = canEditSettings,
                                ) {
                                    haptics.tick()
                                    onSelectQuicBlockMode(mode)
                                }
                                if (index < QuicBlockMode.entries.lastIndex) {
                                    SurgeIndentedDivider(start = 16.dp, end = 16.dp)
                                }
                            }
                        }
                    }
                    if (state.settingsBusy) {
                        LinearProgressIndicator(
                            modifier = Modifier
                                .fillMaxWidth()
                                .align(Alignment.TopCenter),
                        )
                    }
                }
            }
        }

        MoreSheet.MEMORY -> {
            ConcordSheet(
                title = "内存预设",
                onDismiss = { activeSheet = null },
                skipPartiallyExpanded = true,
                bottomPadding = 0.dp,
            ) {
                Box(modifier = Modifier.fillMaxWidth()) {
                    Column(
                        modifier = Modifier
                            .fillMaxWidth()
                            .verticalScroll(rememberScrollState())
                            .padding(start = 16.dp, end = 16.dp, bottom = 24.dp),
                        verticalArrangement = Arrangement.spacedBy(SurgeSpacing.lg),
                    ) {
                        SurgeInsetGroup(
                            footer = "这是核心在启动后可以新增的内存，不含 Android 进程自带的部分。" +
                                "超出时核心会断开现有连接并清理缓存。切换预设会重新加载配置。",
                        ) {
                            MemoryBudget.entries.forEachIndexed { index, budget ->
                                SurgeCheckRow(
                                    title = budget.label,
                                    summary = budget.summary,
                                    value = "${budget.megabytes} MB",
                                    selected = settings?.memoryBudget == budget,
                                    enabled = canEditSettings,
                                ) {
                                    haptics.tick()
                                    onSelectMemoryBudget(budget)
                                }
                                if (index < MemoryBudget.entries.lastIndex) {
                                    SurgeIndentedDivider(start = 16.dp, end = 16.dp)
                                }
                            }
                        }
                    }
                    if (state.settingsBusy) {
                        LinearProgressIndicator(
                            modifier = Modifier
                                .fillMaxWidth()
                                .align(Alignment.TopCenter),
                        )
                    }
                }
            }
        }

        MoreSheet.HISTORY -> {
            ConcordSheet(
                title = "保留条数",
                onDismiss = { activeSheet = null },
                skipPartiallyExpanded = true,
                bottomPadding = 0.dp,
            ) {
                Box(modifier = Modifier.fillMaxWidth()) {
                    Column(
                        modifier = Modifier
                            .fillMaxWidth()
                            .verticalScroll(rememberScrollState())
                            .padding(start = 16.dp, end = 16.dp, bottom = 24.dp),
                        verticalArrangement = Arrangement.spacedBy(SurgeSpacing.lg),
                    ) {
                        SurgeInsetGroup(title = "请求保留条数") {
                            SurgePillSegments(
                                options = CoreSettings.HISTORY_CHOICES,
                                selected = settings?.maxRequests,
                                label = Int::toString,
                                enabled = canEditSettings,
                                modifier = Modifier.padding(SurgeSpacing.cardPadding),
                            ) { maxRequests ->
                                settings?.let { onSetHistoryLimits(maxRequests, it.maxDns) }
                            }
                        }
                        SurgeInsetGroup(title = "DNS 保留条数") {
                            SurgePillSegments(
                                options = CoreSettings.HISTORY_CHOICES,
                                selected = settings?.maxDns,
                                label = Int::toString,
                                enabled = canEditSettings,
                                modifier = Modifier.padding(SurgeSpacing.cardPadding),
                            ) { maxDns ->
                                settings?.let { onSetHistoryLimits(it.maxRequests, maxDns) }
                            }
                        }
                    }
                    if (state.settingsBusy) {
                        LinearProgressIndicator(
                            modifier = Modifier
                                .fillMaxWidth()
                                .align(Alignment.TopCenter),
                        )
                    }
                }
            }
        }

        MoreSheet.THEME -> {
            // The sheet's bottom space lies inside the scroll, so the last card's shadow is not cut flat.
            ConcordSheet(
                title = "外观",
                onDismiss = { activeSheet = null },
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
                            dark = dark,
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
                                haptics.tick()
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

        MoreSheet.ABOUT -> {
            ConcordSheet(
                title = "关于 Concord Surge",
                onDismiss = { activeSheet = null },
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
                    SurgeInsetGroup {
                        SelectionContainer {
                            Column {
                                SurgeKeyValueRow("应用版本", "${BuildConfig.VERSION_NAME} (Build ${BuildConfig.VERSION_CODE})")
                                SurgeKeyValueRow("Concord Rust 核心", versionLabel(loaded?.coreVersion.orEmpty()))
                                SurgeKeyValueRow("许可证", "GPL-3.0-or-later", last = true)
                            }
                        }
                    }
                }
            }
        }

        null -> Unit
    }

    if (confirmClearHistory) {
        ConfirmDialog(
            title = "清空历史记录？",
            text = "已结束的请求和 DNS 查询记录会被删除，进行中的连接不受影响。",
            confirm = "清空",
            onDismiss = { confirmClearHistory = false },
            onConfirm = onClearHistory,
        )
    }
}

@Composable
private fun MoreStatusPill(text: String, color: Color) {
    Row(verticalAlignment = Alignment.CenterVertically) {
        Row(
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(5.dp),
            modifier = Modifier
                .clip(CircleShape)
                .background(color.copy(alpha = SurgeAlpha.Tint))
                .padding(horizontal = 9.dp, vertical = 3.dp),
        ) {
            Box(Modifier.size(6.dp).background(color, CircleShape))
            Text(
                text = text,
                style = MaterialTheme.typography.labelMedium,
                fontWeight = FontWeight.SemiBold,
                color = color,
                maxLines = 1,
            )
        }
        Spacer(Modifier.width(4.dp))
        SurgeChevron()
    }
}

fun versionLabel(raw: String): String = when {
    raw.isBlank() -> "未连接"
    raw.startsWith("v") -> raw
    else -> "v$raw"
}

internal fun controllerStatusLabel(state: ControllerState?): String = when {
    state == null -> ""
    state.status.running -> "运行中 :${state.config.port}"
    state.config.enabled -> "已开启"
    else -> "未开启"
}

internal fun memoryBudgetLabel(settings: CoreSettings?): String =
    settings?.memoryBudget?.let { "${it.label} ${it.megabytes} MB" }.orEmpty()

internal fun historyLimitsLabel(settings: CoreSettings?): String =
    settings?.let { "请求 ${it.maxRequests} · DNS ${it.maxDns}" }.orEmpty()

internal fun ipv6SheetFooter(ipv6Active: Boolean): String =
    "当前${if (ipv6Active) "已开启" else "已关闭"}，VPN 运行时修改会重建连接。"
