package io.concordsurge.ui

import androidx.compose.animation.AnimatedContent
import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.animateColorAsState
import androidx.compose.animation.core.tween
import androidx.compose.animation.expandVertically
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.shrinkVertically
import androidx.compose.animation.togetherWith
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ColumnScope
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
import androidx.compose.foundation.selection.selectable
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.rounded.AltRoute
import androidx.compose.material.icons.outlined.Code
import androidx.compose.material.icons.outlined.FileOpen
import androidx.compose.material.icons.outlined.History
import androidx.compose.material.icons.rounded.Apps
import androidx.compose.material.icons.rounded.Check
import androidx.compose.material.icons.rounded.CloudSync
import androidx.compose.material.icons.rounded.Explore
import androidx.compose.material.icons.rounded.Extension
import androidx.compose.material.icons.rounded.Hub
import androidx.compose.material.icons.rounded.KeyboardArrowDown
import androidx.compose.material.icons.rounded.Lan
import androidx.compose.material.icons.rounded.PushPin
import androidx.compose.material.icons.rounded.Radar
import androidx.compose.material.icons.rounded.Terminal
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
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
import androidx.compose.ui.graphics.luminance
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.hapticfeedback.HapticFeedbackType
import androidx.compose.ui.platform.LocalHapticFeedback
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import io.concordsurge.shared.model.ProxyMode
import io.concordsurge.shared.model.TailscaleState
import io.concordsurge.shared.model.VpnRunState
import io.concordsurge.ui.theme.LockSlash
import io.concordsurge.ui.theme.SurgeHaptics.tick
import io.concordsurge.ui.theme.SurgeMotion
import io.concordsurge.ui.theme.SurgePalette
import io.concordsurge.ui.theme.extraColors

private enum class ConfigureSection(val label: String) {
    GENERAL("通用"),
    CAPTURE("捕获"),
    MODIFY("修改"),
}

/**
 * Surge 6 for iOS Configure tab:
 * Profile switcher header + top-right </> / history / import capsule,
 * General / Capture / Modify sub-tabs, and colored-accent feature cards.
 */
@Composable
fun ConfigureScreen(
    state: MainUiState,
    onOpenProfilesManager: () -> Unit,
    onOpenEditor: () -> Unit,
    onImportYaml: () -> Unit,
    onSelectMode: (ProxyMode) -> Unit,
    onJumpToProxies: () -> Unit,
    onOpenRulesManager: () -> Unit,
    onOpenDns: () -> Unit,
    onOpenDnsProbe: () -> Unit,
    onOpenTailscale: () -> Unit,
    onToggleTailscale: (Boolean) -> Unit,
    onToggleLocalProxy: (Boolean) -> Unit,
    onOpenSettings: () -> Unit,
    onToggleMitmCapture: (Boolean) -> Unit,
    onOpenRequests: () -> Unit,
    onOpenMitmManager: () -> Unit,
    onOpenModulesManager: () -> Unit,
    onOpenLogs: () -> Unit,
    onOpenProviders: () -> Unit,
    onOpenPerAppProxy: () -> Unit,
) {
    var section by rememberSaveable { mutableStateOf(ConfigureSection.GENERAL) }
    val dark = MaterialTheme.colorScheme.background.luminance() < 0.5f

    SurgeTabPage {
        Column(modifier = Modifier.fillMaxSize()) {
            // Top Profile Header + right action capsule (</>, Profiles, Import)
            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(start = 18.dp, end = 16.dp, top = 10.dp, bottom = 10.dp),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                Column(
                    modifier = Modifier
                        .weight(1f)
                        .clip(RoundedCornerShape(10.dp))
                        .clickable(onClick = onOpenProfilesManager),
                ) {
                    Row(verticalAlignment = Alignment.CenterVertically) {
                        Text(
                            text = "配置",
                            style = MaterialTheme.typography.bodySmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                        )
                        Spacer(Modifier.width(2.dp))
                        Icon(
                            Icons.Rounded.KeyboardArrowDown,
                            contentDescription = "切换配置",
                            tint = MaterialTheme.colorScheme.onSurfaceVariant,
                            modifier = Modifier.size(15.dp),
                        )
                    }
                    Text(
                        text = state.status.profileName,
                        fontSize = 26.sp,
                        lineHeight = 32.sp,
                        fontWeight = FontWeight.Bold,
                        letterSpacing = (-0.4).sp,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis,
                    )
                }
                Spacer(Modifier.width(10.dp))
                Row(
                    modifier = Modifier
                        .clip(CircleShape)
                        .background(MaterialTheme.colorScheme.surfaceContainer)
                        .border(
                            BorderStroke(0.75.dp, MaterialTheme.colorScheme.outlineVariant),
                            CircleShape,
                        )
                        .padding(horizontal = 4.dp, vertical = 2.dp),
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    HeaderCapsuleIcon(Icons.Outlined.Code, "YAML 编辑器", onOpenEditor)
                    HeaderCapsuleIcon(Icons.Outlined.History, "配置与订阅", onOpenProfilesManager)
                    HeaderCapsuleIcon(Icons.Outlined.FileOpen, "导入配置文件", onImportYaml)
                }
            }

            // Sub-tab pills: 通用 | 捕获 | 修改
            val haptics = LocalHapticFeedback.current
            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(start = 16.dp, end = 16.dp, bottom = 12.dp),
                horizontalArrangement = Arrangement.spacedBy(6.dp),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                ConfigureSection.entries.forEach { tab ->
                    val selected = tab == section
                    val interaction = remember { MutableInteractionSource() }
                    val bg by animateColorAsState(
                        if (selected) MaterialTheme.colorScheme.surfaceContainerHigh else Color.Transparent,
                        label = "cfgTabBg",
                    )
                    val fg by animateColorAsState(
                        if (selected) MaterialTheme.colorScheme.onSurface else MaterialTheme.colorScheme.onSurfaceVariant,
                        label = "cfgTabFg",
                    )
                    Box(
                        contentAlignment = Alignment.Center,
                        modifier = Modifier
                            .pressScale(interaction, pressedScale = 0.94f)
                            .height(34.dp)
                            .clip(CircleShape)
                            .background(bg)
                            .then(
                                if (selected) {
                                    Modifier.border(BorderStroke(0.6.dp, MaterialTheme.extraColors.cardBorder), CircleShape)
                                } else {
                                    Modifier
                                },
                            )
                            .selectable(
                                selected = selected,
                                interactionSource = interaction,
                                indication = null,
                                role = Role.Tab,
                            ) {
                                if (!selected) {
                                    haptics.performHapticFeedback(HapticFeedbackType.TextHandleMove)
                                    section = tab
                                }
                            }
                            .padding(horizontal = 16.dp),
                    ) {
                        Text(
                            text = tab.label,
                            style = MaterialTheme.typography.titleSmall,
                            fontWeight = FontWeight.SemiBold,
                            color = fg,
                        )
                    }
                }
            }

            AnimatedContent(
                targetState = section,
                transitionSpec = { SurgeMotion.sectionCrossfade() },
                label = "configureSection",
                modifier = Modifier.fillMaxSize(),
            ) { activeSection ->
            LazyColumn(
                modifier = Modifier.fillMaxSize(),
                contentPadding = PaddingValues(start = 16.dp, end = 16.dp, bottom = ListBottomPadding),
                verticalArrangement = Arrangement.spacedBy(14.dp),
            ) {
                when (activeSection) {
                    ConfigureSection.GENERAL -> {
                        item(key = "outbound") {
                            OutboundModeCard(
                                selected = state.status.mode,
                                enabled = state.ipcConnected,
                                dark = dark,
                                onSelect = onSelectMode,
                                onOpenProxies = onJumpToProxies,
                                onOpenRules = onOpenRulesManager,
                            )
                        }
                        item(key = "dns") {
                            ConfigureFeatureCard(
                                icon = Icons.Rounded.Explore,
                                accent = SurgePalette.green,
                                title = "DNS",
                                description = "修改上游 DNS、Fake-IP、分流策略，查看解析历史或发起实时探测。",
                                actions = {
                                    SurgeTintedPill("DNS 设置", SurgePalette.green, onOpenDns)
                                    SurgeTintedPill("实时探测", SurgePalette.green, onOpenDnsProbe)
                                },
                            )
                        }
                        item(key = "tailscale") {
                            val tsOv = state.tailscaleOverview
                            val tsEnabled = tsOv?.config?.enable == true
                            val tsStatus = tsOv?.status
                            val tsDesc = when {
                                !tsEnabled -> "内置 Tailscale 组网，可与代理 VPN 共存，并支持通过 Tailscale IP 访问 MCP 控制器。"
                                tsStatus?.state == TailscaleState.RUNNING -> buildString {
                                    append("已连接")
                                    tsStatus.ipv4?.let { append(" · $it") }
                                    if (tsStatus.tailnetName.isNotBlank()) append(" (${tsStatus.tailnetName})")
                                    if (tsStatus.peers.isNotEmpty()) append(" · ${tsStatus.onlinePeersCount}/${tsStatus.peers.size} 台设备在线")
                                }
                                tsStatus?.state == TailscaleState.NEEDS_LOGIN -> "等待登录授权，点击进入获取登录链接。"
                                tsStatus?.state == TailscaleState.NEEDS_APPROVAL -> "已登录，等待 tailnet 管理员批准。"
                                tsStatus?.state == TailscaleState.FAILED -> tsStatus.error.ifBlank { "Tailscale 连接失败，点击查看详情。" }
                                else -> "已启用，${tsStatus?.state?.label ?: "等待服务启动"}。"
                            }
                            ConfigureFeatureCard(
                                icon = Icons.Rounded.Hub,
                                accent = SurgePalette.sky,
                                title = "Tailscale",
                                description = tsDesc,
                                trailing = {
                                    SurgeSwitch(
                                        checked = tsEnabled,
                                        onCheckedChange = onToggleTailscale,
                                        enabled = state.ipcConnected && !state.tailscaleBusy,
                                    )
                                },
                                actions = {
                                    SurgeTintedPill("状态与设置", SurgePalette.sky, onOpenTailscale)
                                },
                            )
                        }
                        item(key = "local_port") {
                            val running = state.status.localProxy == VpnRunState.RUNNING
                            val busy = state.status.localProxy == VpnRunState.STARTING || state.status.localProxy == VpnRunState.STOPPING
                            val addr = state.status.engine.listeners.firstOrNull()?.address
                            ConfigureFeatureCard(
                                icon = Icons.Rounded.Lan,
                                accent = SurgePalette.amber,
                                title = "本地代理端口",
                                description = if (running && !addr.isNullOrBlank()) {
                                    "正在监听 $addr，可供本机或局域网应用手动连接。"
                                } else {
                                    "无需系统 VPN，单独开启本地 HTTP / SOCKS5 混合代理端口。"
                                },
                                trailing = {
                                    SurgeSwitch(
                                        checked = running,
                                        onCheckedChange = onToggleLocalProxy,
                                        enabled = state.ipcConnected && !busy,
                                    )
                                },
                                actions = {
                                    SurgeTintedPill("端口设置", SurgePalette.amber, onOpenSettings)
                                },
                            )
                        }
                    }

                    ConfigureSection.CAPTURE -> {
                        item(key = "capture_traffic") {
                            ConfigureFeatureCard(
                                icon = Icons.Rounded.Radar,
                                accent = SurgePalette.amber,
                                title = "捕获流量",
                                description = "记录请求并捕获 HTTP 内容以供查看。",
                                trailing = {
                                    SurgeSwitch(
                                        checked = state.status.mitmCapture,
                                        onCheckedChange = onToggleMitmCapture,
                                        enabled = state.ipcConnected,
                                    )
                                },
                                actions = {
                                    SurgeTintedPill("请求", SurgePalette.amber, onOpenRequests)
                                    SurgeTintedPill("设置", SurgePalette.amber, onOpenMitmManager)
                                },
                            )
                        }
                        item(key = "mitm") {
                            ConfigureFeatureCard(
                                icon = LockSlash,
                                accent = SurgePalette.berry,
                                title = "MitM",
                                description = when {
                                    !state.mitmConfig.enable -> "解密 HTTPS 流量，以查看和重写其中的请求。"
                                    !state.status.mitmTrusted -> "MitM 已启用，但 CA 证书尚未安装或未受系统信任。"
                                    else -> "MitM 已启用且 CA 证书已受信任，共配置 ${state.mitmConfig.hostnames.size} 个主机名。"
                                },
                                actions = {
                                    SurgeTintedPill("设置", SurgePalette.berry, onOpenMitmManager)
                                    SurgeTintedPill("主机名", SurgePalette.berry, onOpenMitmManager)
                                },
                            )
                        }
                        item(key = "logs") {
                            ConfigureFeatureCard(
                                icon = Icons.Rounded.Terminal,
                                accent = SurgePalette.blue,
                                title = "核心日志",
                                description = "实时查看 Concord Rust 核心运行日志与连接诊断输出。",
                                actions = {
                                    SurgeTintedPill("日志", SurgePalette.blue, onOpenLogs)
                                },
                            )
                        }
                    }

                    ConfigureSection.MODIFY -> {
                        item(key = "modules") {
                            val total = state.mitmModules.modules.size
                            val enabled = state.mitmModules.modules.count { it.enabled }
                            ConfigureFeatureCard(
                                icon = Icons.Rounded.Extension,
                                accent = SurgePalette.purple,
                                title = "模块",
                                description = if (total > 0) {
                                    "用可复用的设置集合覆盖当前配置的部分设定（已启用 $enabled / 共 $total 个）。"
                                } else {
                                    "支持 Surge .sgmodule、Loon 插件、QX 片段和 Stash 覆写。"
                                },
                                actions = {
                                    SurgeTintedPill("模块", SurgePalette.purple, onOpenModulesManager)
                                },
                            )
                        }
                        item(key = "rules") {
                            ConfigureFeatureCard(
                                icon = Icons.Rounded.PushPin,
                                accent = SurgePalette.coral,
                                title = "分流规则",
                                description = if (state.rulesOverview.yamlParseError != null) {
                                    "当前配置存在语法错误，请先在文本编辑器中修正。"
                                } else {
                                    "查看、添加或重排规则，当前配置共 ${state.rulesOverview.yamlRules.size} 条规则。"
                                },
                                actions = {
                                    SurgeTintedPill("编辑规则", SurgePalette.coral, onOpenRulesManager)
                                },
                            )
                        }
                        item(key = "providers") {
                            ConfigureFeatureCard(
                                icon = Icons.Rounded.CloudSync,
                                accent = SurgePalette.green,
                                title = "Providers 订阅集",
                                description = "管理远程代理集合与规则集合，支持更新与健康检查。",
                                actions = {
                                    SurgeTintedPill("订阅集", SurgePalette.green, onOpenProviders)
                                },
                            )
                        }
                        item(key = "per_app") {
                            ConfigureFeatureCard(
                                icon = Icons.Rounded.Apps,
                                accent = SurgePalette.purple,
                                title = "分应用代理",
                                description = "当前模式：${perAppLabel(state.settings?.settings?.perApp).ifBlank { "全部应用" }}。",
                                actions = {
                                    SurgeTintedPill("应用列表", SurgePalette.purple, onOpenPerAppProxy)
                                },
                            )
                        }
                    }
                }
            }
            }
        }
    }
}

@Composable
private fun HeaderCapsuleIcon(icon: ImageVector, contentDescription: String, onClick: () -> Unit) {
    val interaction = remember { MutableInteractionSource() }
    Box(
        contentAlignment = Alignment.Center,
        modifier = Modifier
            .pressScale(interaction, pressedScale = 0.88f)
            .size(36.dp)
            .clip(CircleShape)
            .clickable(interactionSource = interaction, indication = null, onClick = onClick),
    ) {
        Icon(
            icon,
            contentDescription = contentDescription,
            tint = MaterialTheme.colorScheme.onSurface,
            modifier = Modifier.size(19.dp),
        )
    }
}

/** Surge 6 Outbound Mode card with deep-blue translucent selection block + bottom-right action pills. */
@Composable
private fun OutboundModeCard(
    selected: ProxyMode,
    enabled: Boolean,
    dark: Boolean,
    onSelect: (ProxyMode) -> Unit,
    onOpenProxies: () -> Unit,
    onOpenRules: () -> Unit,
) {
    val accent = Color(0xFF4C7EFF)
    val selectedBg = if (dark) Color(0xFF1A2B45) else Color(0xFFDCEBFF)
    val ordered = listOf(ProxyMode.DIRECT, ProxyMode.GLOBAL, ProxyMode.RULE)
    val haptics = LocalHapticFeedback.current

    SurgeCardSurface(glow = accent) {
        Column(modifier = Modifier.fillMaxWidth().padding(16.dp)) {
            Row(verticalAlignment = Alignment.CenterVertically) {
                Icon(Icons.AutoMirrored.Rounded.AltRoute, contentDescription = null, tint = accent, modifier = Modifier.size(20.dp))
                Spacer(Modifier.width(8.dp))
                Text(
                    text = "出站模式",
                    style = MaterialTheme.typography.titleMedium,
                    fontWeight = FontWeight.Bold,
                    color = accent,
                )
            }
            Spacer(Modifier.height(10.dp))

            ordered.forEach { mode ->
                val isSelected = mode == selected
                val rowBg by animateColorAsState(if (isSelected) selectedBg else Color.Transparent, label = "modeBg")
                val summary = when (mode) {
                    ProxyMode.DIRECT -> "所有请求直接连接，不经过代理。"
                    ProxyMode.GLOBAL -> "所有请求均通过全局代理转发。"
                    ProxyMode.RULE -> "由规则决定每个请求如何处理。"
                }
                Row(
                    modifier = Modifier
                        .fillMaxWidth()
                        .clip(RoundedCornerShape(14.dp))
                        .background(rowBg)
                        .selectable(selected = isSelected, enabled = enabled, role = Role.RadioButton) {
                            if (!isSelected) {
                                haptics.performHapticFeedback(HapticFeedbackType.TextHandleMove)
                                onSelect(mode)
                            }
                        }
                        .padding(horizontal = 12.dp, vertical = if (isSelected) 12.dp else 10.dp),
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    Box(Modifier.width(24.dp), contentAlignment = Alignment.CenterStart) {
                        if (isSelected) {
                            Icon(
                                Icons.Rounded.Check,
                                contentDescription = "已选中",
                                tint = accent,
                                modifier = Modifier.size(18.dp),
                            )
                        }
                    }
                    Column(Modifier.weight(1f)) {
                        Text(
                            text = mode.label,
                            style = MaterialTheme.typography.bodyLarge,
                            fontWeight = if (isSelected) FontWeight.SemiBold else FontWeight.Medium,
                        )
                        AnimatedVisibility(
                            visible = isSelected,
                            enter = SurgeMotion.disclosureEnter(),
                            exit = SurgeMotion.disclosureExit(),
                        ) {
                            Text(
                                text = summary,
                                style = MaterialTheme.typography.bodySmall,
                                color = MaterialTheme.colorScheme.onSurfaceVariant,
                                modifier = Modifier.padding(top = 2.dp),
                            )
                        }
                    }
                }
            }

            Spacer(Modifier.height(12.dp))
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.spacedBy(8.dp, Alignment.End),
            ) {
                SurgeTintedPill("代理", accent, onOpenProxies)
                SurgeTintedPill("规则", accent, onOpenRules)
            }
        }
    }
}

@Composable
private fun ConfigureFeatureCard(
    icon: ImageVector,
    accent: Color,
    title: String,
    description: String,
    trailing: (@Composable () -> Unit)? = null,
    actions: @Composable () -> Unit,
) {
    SurgeCardSurface(glow = accent) {
        Column(modifier = Modifier.fillMaxWidth().padding(16.dp)) {
            Row(
                modifier = Modifier.fillMaxWidth(),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                Icon(icon, contentDescription = null, tint = accent, modifier = Modifier.size(20.dp))
                Spacer(Modifier.width(8.dp))
                Text(
                    text = title,
                    style = MaterialTheme.typography.titleMedium,
                    fontWeight = FontWeight.Bold,
                    color = accent,
                    modifier = Modifier.weight(1f),
                )
                trailing?.invoke()
            }
            Spacer(Modifier.height(6.dp))
            Text(
                text = description,
                style = MaterialTheme.typography.bodyMedium,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
            )
            Spacer(Modifier.height(14.dp))
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.spacedBy(8.dp, Alignment.End),
                content = { actions() },
            )
        }
    }
}

@Composable
private fun SurgeTintedPill(text: String, tint: Color, onClick: () -> Unit) {
    val interaction = remember { MutableInteractionSource() }
    Surface(
        onClick = onClick,
        interactionSource = interaction,
        shape = CircleShape,
        color = tint.copy(alpha = 0.16f),
        contentColor = tint,
        border = BorderStroke(0.6.dp, tint.copy(alpha = 0.22f)),
        modifier = Modifier.pressScale(interaction, pressedScale = 0.94f),
    ) {
        Text(
            text = text,
            style = MaterialTheme.typography.labelLarge,
            fontWeight = FontWeight.SemiBold,
            modifier = Modifier.padding(horizontal = 15.dp, vertical = 7.dp),
        )
    }
}
