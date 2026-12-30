package io.concordsurge.ui

import androidx.compose.animation.AnimatedContent
import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.animateColorAsState
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.RowScope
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
import androidx.compose.material.icons.rounded.Dns
import androidx.compose.material.icons.rounded.Extension
import androidx.compose.material.icons.rounded.Hub
import androidx.compose.material.icons.rounded.KeyboardArrowDown
import androidx.compose.material.icons.rounded.Lan
import androidx.compose.material.icons.rounded.PushPin
import androidx.compose.material.icons.rounded.Radar
import androidx.compose.material.icons.rounded.Terminal
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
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
import io.concordsurge.ui.theme.SurgeIcon
import io.concordsurge.ui.theme.SurgeMotion
import io.concordsurge.ui.theme.extraColors

private enum class ConfigureSection(val label: String) {
    GENERAL("通用"),
    CAPTURE("捕获"),
    MODIFY("修改"),
}

/**
 * Calm neutral Configure tab following Concord Surge Color Restraint rules (`DESIGN.md` §1):
 * neutral cards, primary-text titles, neutral icon containers, real status indicators,
 * and quiet footer actions (no rainbow glows or colored titles).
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
                        fontSize = 28.sp,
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
                            BorderStroke(0.5.dp, MaterialTheme.extraColors.cardBorder),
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
                                    Modifier.border(BorderStroke(0.5.dp, MaterialTheme.extraColors.cardBorder), CircleShape)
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
                                    onSelect = onSelectMode,
                                    onOpenProxies = onJumpToProxies,
                                    onOpenRules = onOpenRulesManager,
                                )
                            }
                            item(key = "dns") {
                                val dnsModeLabel = state.settings?.dnsMode?.label
                                ConfigureFeatureCard(
                                    icon = Icons.Rounded.Dns,
                                    title = "DNS",
                                    description = "修改上游 DNS、Fake-IP、分流策略，查看解析历史或发起实时探测。",
                                    statusText = dnsModeLabel,
                                    actions = {
                                        SurgeQuietAction("DNS 设置", onClick = onOpenDns)
                                        SurgeQuietAction("实时探测", onClick = onOpenDnsProbe)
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
                                    title = "Tailscale",
                                    description = tsDesc,
                                    onClick = onOpenTailscale,
                                    trailing = {
                                        SurgeSwitch(
                                            checked = tsEnabled,
                                            onCheckedChange = onToggleTailscale,
                                            enabled = state.ipcConnected && !state.tailscaleBusy,
                                        )
                                    },
                                    actions = {
                                        SurgeQuietAction("状态与设置", onClick = onOpenTailscale)
                                    },
                                )
                            }
                            item(key = "local_port") {
                                val running = state.status.localProxy == VpnRunState.RUNNING
                                val busy = state.status.localProxy == VpnRunState.STARTING || state.status.localProxy == VpnRunState.STOPPING
                                val addr = state.status.engine.listeners.firstOrNull()?.address
                                ConfigureFeatureCard(
                                    icon = Icons.Rounded.Lan,
                                    title = "本地代理端口",
                                    description = if (running && !addr.isNullOrBlank()) {
                                        "正在监听 $addr，可供本机或局域网应用手动连接。"
                                    } else {
                                        "无需系统 VPN，单独开启本地 HTTP / SOCKS5 混合代理端口。"
                                    },
                                    onClick = onOpenSettings,
                                    trailing = {
                                        SurgeSwitch(
                                            checked = running,
                                            onCheckedChange = onToggleLocalProxy,
                                            enabled = state.ipcConnected && !busy,
                                        )
                                    },
                                    actions = {
                                        SurgeQuietAction("端口设置", onClick = onOpenSettings)
                                    },
                                )
                            }
                        }

                        ConfigureSection.CAPTURE -> {
                            item(key = "capture_traffic") {
                                ConfigureFeatureCard(
                                    icon = Icons.Rounded.Radar,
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
                                        SurgeQuietAction("请求", onClick = onOpenRequests)
                                        SurgeQuietAction("设置", onClick = onOpenMitmManager)
                                    },
                                )
                            }
                            item(key = "mitm") {
                                val mitmStatus = when {
                                    !state.mitmConfig.enable -> "未开启" to MaterialTheme.colorScheme.onSurfaceVariant
                                    !state.status.mitmTrusted -> "证书未信任" to MaterialTheme.colorScheme.tertiary
                                    else -> "已启用" to MaterialTheme.colorScheme.secondary
                                }
                                ConfigureFeatureCard(
                                    icon = LockSlash,
                                    title = "MitM",
                                    description = when {
                                        !state.mitmConfig.enable -> "解密 HTTPS 流量，以查看和重写其中的请求。"
                                        !state.status.mitmTrusted -> "MitM 已启用，但 CA 证书尚未安装或未受系统信任。"
                                        else -> "MitM 已启用且 CA 证书已受信任，共配置 ${state.mitmConfig.hostnames.size} 个主机名。"
                                    },
                                    statusText = mitmStatus.first,
                                    statusDotColor = if (state.mitmConfig.enable) mitmStatus.second else null,
                                    onClick = onOpenMitmManager,
                                    actions = {
                                        SurgeQuietAction("设置与证书", onClick = onOpenMitmManager)
                                        SurgeQuietAction("主机名", onClick = onOpenMitmManager)
                                    },
                                )
                            }
                            item(key = "logs") {
                                ConfigureFeatureCard(
                                    icon = Icons.Rounded.Terminal,
                                    title = "核心日志",
                                    description = "实时查看 Concord Rust 核心运行日志与连接诊断输出。",
                                    onClick = onOpenLogs,
                                )
                            }
                        }

                        ConfigureSection.MODIFY -> {
                            item(key = "modules") {
                                val total = state.mitmModules.modules.size
                                val enabled = state.mitmModules.modules.count { it.enabled }
                                ConfigureFeatureCard(
                                    icon = Icons.Rounded.Extension,
                                    title = "模块",
                                    description = if (total > 0) {
                                        "用可复用的设置集合覆盖当前配置的部分设定（已启用 $enabled / 共 $total 个）。"
                                    } else {
                                        "支持 Surge .sgmodule、Loon 插件、QX 片段和 Stash 覆写。"
                                    },
                                    statusText = if (total > 0) "$enabled / $total" else null,
                                    onClick = onOpenModulesManager,
                                )
                            }
                            item(key = "rules") {
                                ConfigureFeatureCard(
                                    icon = Icons.Rounded.PushPin,
                                    title = "分流规则",
                                    description = if (state.rulesOverview.yamlParseError != null) {
                                        "当前配置存在语法错误，请先在文本编辑器中修正。"
                                    } else {
                                        "查看、添加或重排规则，当前配置共 ${state.rulesOverview.yamlRules.size} 条规则。"
                                    },
                                    statusText = if (state.rulesOverview.yamlParseError != null) {
                                        "配置异常"
                                    } else {
                                        "${state.rulesOverview.yamlRules.size} 条"
                                    },
                                    statusDotColor = if (state.rulesOverview.yamlParseError != null) {
                                        MaterialTheme.colorScheme.error
                                    } else {
                                        null
                                    },
                                    onClick = onOpenRulesManager,
                                )
                            }
                            item(key = "providers") {
                                ConfigureFeatureCard(
                                    icon = Icons.Rounded.CloudSync,
                                    title = "Providers 订阅集",
                                    description = "管理远程代理集合与规则集合，支持更新与健康检查。",
                                    onClick = onOpenProviders,
                                )
                            }
                            item(key = "per_app") {
                                val label = perAppLabel(state.settings?.settings?.perApp).ifBlank { "全部应用" }
                                ConfigureFeatureCard(
                                    icon = Icons.Rounded.Apps,
                                    title = "分应用代理",
                                    description = "控制指定应用走代理或绕过 VPN。",
                                    statusText = label,
                                    onClick = onOpenPerAppProxy,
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

/** Neutral Outbound Mode card: primary accent is reserved strictly for the active selection row and links. */
@Composable
private fun OutboundModeCard(
    selected: ProxyMode,
    enabled: Boolean,
    onSelect: (ProxyMode) -> Unit,
    onOpenProxies: () -> Unit,
    onOpenRules: () -> Unit,
) {
    val accent = MaterialTheme.colorScheme.primary
    val selectedBg = accent.copy(alpha = 0.12f)
    val ordered = listOf(ProxyMode.DIRECT, ProxyMode.GLOBAL, ProxyMode.RULE)
    val haptics = LocalHapticFeedback.current

    SurgeCardSurface {
        Column(modifier = Modifier.fillMaxWidth().padding(start = 16.dp, end = 16.dp, top = 16.dp, bottom = 12.dp)) {
            Row(verticalAlignment = Alignment.CenterVertically) {
                SurgeRowGlyph(Icons.AutoMirrored.Rounded.AltRoute, size = SurgeIcon.headerGlyph)
                Spacer(Modifier.width(12.dp))
                Text(
                    text = "出站模式",
                    style = MaterialTheme.typography.titleMedium,
                    fontWeight = FontWeight.SemiBold,
                    color = MaterialTheme.colorScheme.onSurface,
                )
            }
            Spacer(Modifier.height(12.dp))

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
                            color = if (isSelected) MaterialTheme.colorScheme.onSurface else MaterialTheme.colorScheme.onSurface.copy(alpha = 0.72f),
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
        }
        SurgeIndentedDivider(start = 16.dp)
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .padding(horizontal = 10.dp, vertical = 4.dp),
            horizontalArrangement = Arrangement.spacedBy(4.dp, Alignment.End),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            SurgeQuietAction("代理", onClick = onOpenProxies)
            SurgeQuietAction("规则", onClick = onOpenRules)
        }
    }
}

@Composable
private fun ConfigureFeatureCard(
    icon: ImageVector,
    title: String,
    description: String,
    statusText: String? = null,
    statusDotColor: Color? = null,
    onClick: (() -> Unit)? = null,
    trailing: (@Composable () -> Unit)? = null,
    actions: (@Composable RowScope.() -> Unit)? = null,
) {
    SurgeCardSurface(onClick = onClick) {
        Column(modifier = Modifier.fillMaxWidth().padding(horizontal = 16.dp, vertical = 14.dp)) {
            Row(
                modifier = Modifier.fillMaxWidth(),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                SurgeRowGlyph(icon, size = SurgeIcon.headerGlyph)
                Spacer(Modifier.width(12.dp))
                Text(
                    text = title,
                    style = MaterialTheme.typography.titleMedium,
                    fontWeight = FontWeight.SemiBold,
                    color = MaterialTheme.colorScheme.onSurface,
                    modifier = Modifier.weight(1f),
                )
                if (trailing != null) {
                    trailing()
                } else {
                    if (!statusText.isNullOrBlank()) {
                        Row(
                            verticalAlignment = Alignment.CenterVertically,
                            horizontalArrangement = Arrangement.spacedBy(5.dp),
                        ) {
                            if (statusDotColor != null) {
                                Box(Modifier.size(7.dp).background(statusDotColor, CircleShape))
                            }
                            Text(
                                text = statusText,
                                style = MaterialTheme.typography.labelMedium,
                                color = statusDotColor ?: MaterialTheme.colorScheme.onSurfaceVariant,
                                maxLines = 1,
                            )
                        }
                        if (onClick != null && actions == null) {
                            Spacer(Modifier.width(6.dp))
                        }
                    }
                    if (onClick != null && actions == null) {
                        SurgeChevron()
                    }
                }
            }
            Spacer(Modifier.height(8.dp))
            Text(
                text = description,
                style = MaterialTheme.typography.bodyMedium,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
            )
        }
        if (actions != null) {
            SurgeIndentedDivider(start = 16.dp)
            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(horizontal = 10.dp, vertical = 4.dp),
                horizontalArrangement = Arrangement.spacedBy(4.dp, Alignment.End),
                verticalAlignment = Alignment.CenterVertically,
                content = actions,
            )
        }
    }
}
