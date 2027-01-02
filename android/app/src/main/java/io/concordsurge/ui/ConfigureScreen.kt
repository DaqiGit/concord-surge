package io.concordsurge.ui

import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.outlined.Apps
import androidx.compose.material.icons.outlined.CloudSync
import androidx.compose.material.icons.outlined.Code
import androidx.compose.material.icons.outlined.ErrorOutline
import androidx.compose.material.icons.outlined.Extension
import androidx.compose.material.icons.outlined.FileOpen
import androidx.compose.material.icons.outlined.Lan
import androidx.compose.material.icons.outlined.Numbers
import androidx.compose.material.icons.outlined.PushPin
import androidx.compose.material.icons.outlined.Route
import androidx.compose.material.icons.outlined.SettingsEthernet
import androidx.compose.material.icons.rounded.UnfoldMore
import androidx.compose.material3.Icon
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
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import io.concordsurge.shared.model.EngineInfo
import io.concordsurge.shared.model.EngineListener
import io.concordsurge.shared.model.PerAppConfig
import io.concordsurge.shared.model.PerAppMode
import io.concordsurge.shared.model.ProfileItem
import io.concordsurge.shared.model.ProxyOverview
import io.concordsurge.shared.model.VpnRunState
import io.concordsurge.ui.theme.ConcordShapes
import io.concordsurge.ui.theme.LockSlash
import io.concordsurge.ui.theme.SurgeAlpha
import io.concordsurge.ui.theme.SurgeInteraction
import io.concordsurge.ui.theme.telemetryColors

internal enum class ConfigureMitmStatus(val label: String) {
    CAPTURING("正在抓包"),
    DISABLED("未开启"),
    UNTRUSTED("证书未信任"),
    ENABLED("已启用"),
}

internal fun resolveConfigureMitmStatus(
    capturing: Boolean,
    mitmEnabled: Boolean,
    mitmTrusted: Boolean,
): ConfigureMitmStatus = when {
    capturing -> ConfigureMitmStatus.CAPTURING
    !mitmEnabled -> ConfigureMitmStatus.DISABLED
    !mitmTrusted -> ConfigureMitmStatus.UNTRUSTED
    else -> ConfigureMitmStatus.ENABLED
}

internal data class ConfigureProxySummary(
    val value: String,
    val parseError: String?,
)

internal fun resolveConfigureProxySummary(
    activeProfile: ProfileItem?,
    proxyOverview: ProxyOverview,
    proxiesLoaded: Boolean,
): ConfigureProxySummary {
    val parseError = when {
        activeProfile != null -> activeProfile.yamlParseError
        proxiesLoaded -> proxyOverview.yamlParseError
        else -> null
    }
    val value = when {
        parseError != null -> ""
        activeProfile != null -> "${activeProfile.proxyCount} 节点 · ${activeProfile.groupCount} 组"
        proxiesLoaded -> {
            val groupCount = proxyOverview.groups.count { !it.hidden }
            "${proxyOverview.nodes.size} 节点 · $groupCount 组"
        }
        else -> ""
    }
    return ConfigureProxySummary(value = value, parseError = parseError)
}

private val LOCAL_PROXY_SERVICES = setOf("mixed", "http", "socks", "listener")

internal fun selectRunningLocalProxyListener(listeners: List<EngineListener>): EngineListener? {
    val proxyListeners = listeners.filter { it.service in LOCAL_PROXY_SERVICES }
    return proxyListeners.firstOrNull { it.service == "mixed" }
        ?: proxyListeners.firstOrNull()
}

internal fun extractRunningLocalAddress(listeners: List<EngineListener>): String =
    selectRunningLocalProxyListener(listeners)?.address.orEmpty()

internal fun extractRunningLocalPort(listeners: List<EngineListener>): String {
    val preferred = selectRunningLocalProxyListener(listeners) ?: return ""
    val port = preferred.address.substringAfterLast(':', "")
    return port.takeIf { it.toIntOrNull() in 1..65535 }.orEmpty()
}

internal fun subtitleLocalProxyListener(
    localProxyRunning: Boolean,
    listeners: List<EngineListener>,
): EngineListener? = if (localProxyRunning) {
    selectRunningLocalProxyListener(listeners)?.takeIf { it.address.isNotBlank() }
} else {
    null
}

internal fun resolveDisplayedLocalListeners(
    engineRunning: Boolean,
    listeners: List<EngineListener>,
    localProxyRunning: Boolean,
): List<EngineListener> {
    if (!engineRunning || listeners.isEmpty()) return emptyList()
    val subtitleListener = subtitleLocalProxyListener(localProxyRunning, listeners)
    if (listeners.size == 1 && listeners.single() == subtitleListener) {
        return emptyList()
    }
    return listeners
}

internal fun engineListenerLabel(listener: EngineListener): String =
    listener.name.ifBlank { listener.service }

internal fun resolveLocalAccessFooter(engine: EngineInfo): String? =
    if (engine.running && engine.listeners.isEmpty() && engine.faults.isEmpty()) {
        "核心运行中，配置没有打开本地端口"
    } else {
        null
    }

internal fun perAppLabel(config: PerAppConfig?): String = when (config?.mode) {
    null -> ""
    PerAppMode.ALL -> config.mode.label
    else -> "${config.mode.label} ${config.packages.size} 个"
}

/**
 * Tide 2.0 Configure screen: active profile selector header with tactile press-scale, specular
 * inset groups, and harmonized semantic status pills (`healthy`, `flow`, `encrypted`, `caution`, `critical`).
 */
@Composable
fun ConfigureScreen(
    state: MainUiState,
    onOpenProfilesManager: () -> Unit,
    onOpenEditor: () -> Unit,
    onImportYaml: () -> Unit,
    onOpenProxyConfig: () -> Unit,
    onOpenRulesManager: () -> Unit,
    onOpenProviders: () -> Unit,
    onOpenPerAppProxy: () -> Unit,
    onOpenMitmManager: () -> Unit,
    onOpenModulesManager: () -> Unit,
    onToggleLocalProxy: (Boolean) -> Unit,
    onSetLocalPort: (Int) -> Unit,
) {
    var portDialogOpen by remember { mutableStateOf(false) }
    val group = Modifier.padding(horizontal = 16.dp)
    val telemetry = MaterialTheme.telemetryColors

    val activeProfile = state.profiles.firstOrNull { it.active }
        ?: state.profiles.firstOrNull { it.id == state.activeProfileId }
    val proxySummary = resolveConfigureProxySummary(
        activeProfile = activeProfile,
        proxyOverview = state.proxyOverview,
        proxiesLoaded = state.proxiesLoaded,
    )
    val proxyParseError = proxySummary.parseError
    val proxyValue = proxySummary.value

    val rulesParseError = state.rulesOverview.yamlParseError
    val providersValue = state.providers
        ?.takeIf { it.error == null }
        ?.let { "${it.providers.size} 个" }
        .orEmpty()
    val perAppValue = perAppLabel(state.settings?.settings?.perApp)

    val mitmStatus = resolveConfigureMitmStatus(
        capturing = state.status.mitmCapture,
        mitmEnabled = state.mitmConfig.enable,
        mitmTrusted = state.status.mitmTrusted,
    )
    val mitmStatusColor = when (mitmStatus) {
        ConfigureMitmStatus.CAPTURING -> telemetry.encrypted
        ConfigureMitmStatus.ENABLED -> telemetry.flow
        ConfigureMitmStatus.UNTRUSTED -> telemetry.caution
        ConfigureMitmStatus.DISABLED -> MaterialTheme.colorScheme.onSurfaceVariant
    }

    val modulesParseError = state.mitmModules.yamlParseError
    val totalModules = state.mitmModules.modules.size
    val enabledModules = state.mitmModules.modules.count { it.enabled }

    val engine = state.status.engine
    val localProxyRunning = state.status.localProxy == VpnRunState.RUNNING
    val localProxyBusy = state.status.localProxy == VpnRunState.STARTING ||
        state.status.localProxy == VpnRunState.STOPPING
    val subtitleListener = subtitleLocalProxyListener(
        localProxyRunning = localProxyRunning,
        listeners = engine.listeners,
    )
    val localProxySubtitle = when {
        state.status.localProxy == VpnRunState.STARTING -> "正在启动…"
        state.status.localProxy == VpnRunState.STOPPING -> "正在停止…"
        state.status.localProxy == VpnRunState.ERROR -> "启动失败"
        subtitleListener != null -> "正在监听 ${subtitleListener.address}"
        localProxyRunning -> "运行中"
        else -> "无需系统 VPN，供本机或局域网应用连接"
    }
    val localProxySubtitleColor = when {
        state.status.localProxy == VpnRunState.ERROR -> telemetry.critical
        localProxyRunning -> telemetry.healthy
        else -> MaterialTheme.colorScheme.onSurfaceVariant
    }
    val runningPort = extractRunningLocalPort(engine.listeners)
    val displayedListeners = resolveDisplayedLocalListeners(
        engineRunning = engine.running,
        listeners = engine.listeners,
        localProxyRunning = localProxyRunning,
    )
    val engineFaults = engine.faults
    val localAccessFooter = resolveLocalAccessFooter(engine)

    SurgeTabPage {
        LazyColumn(
            modifier = Modifier.fillMaxSize(),
            contentPadding = PaddingValues(bottom = ListBottomPadding),
            verticalArrangement = Arrangement.spacedBy(24.dp),
        ) {
            item(key = "routing", contentType = "config_section") {
                ConfigureHeader(
                    profileName = state.status.profileName,
                    onOpenProfilesManager = onOpenProfilesManager,
                    onImportYaml = onImportYaml,
                    onOpenEditor = onOpenEditor,
                )
                SurgeInsetGroup(title = "分流", modifier = group) {
                    SurgeGroupedRow(
                        title = "代理节点与策略组",
                        icon = Icons.Outlined.Route,
                        value = proxyValue,
                        trailing = if (proxyParseError != null) {
                            { StatusTrailing("配置异常", telemetry.critical) }
                        } else {
                            null
                        },
                        onClick = onOpenProxyConfig,
                    )
                    SurgeGroupedRow(
                        title = "分流规则",
                        icon = Icons.Outlined.PushPin,
                        value = if (rulesParseError == null) "${state.rulesOverview.yamlRules.size} 条" else "",
                        trailing = if (rulesParseError != null) {
                            { StatusTrailing("配置异常", telemetry.critical) }
                        } else {
                            null
                        },
                        onClick = onOpenRulesManager,
                    )
                    SurgeGroupedRow(
                        title = "Providers 订阅集",
                        icon = Icons.Outlined.CloudSync,
                        value = providersValue,
                        onClick = onOpenProviders,
                    )
                    SurgeGroupedRow(
                        title = "分应用代理",
                        icon = Icons.Outlined.Apps,
                        value = perAppValue,
                        divider = false,
                        onClick = onOpenPerAppProxy,
                    )
                }
            }

            item(key = "capture_rewrite", contentType = "config_section") {
                SurgeInsetGroup(title = "抓包与改写", modifier = group) {
                    SurgeGroupedRow(
                        title = "MitM 与抓包",
                        icon = LockSlash,
                        iconColor = if (mitmStatus != ConfigureMitmStatus.DISABLED) mitmStatusColor else Color.Unspecified,
                        value = if (mitmStatus == ConfigureMitmStatus.DISABLED) mitmStatus.label else "",
                        trailing = if (mitmStatus != ConfigureMitmStatus.DISABLED) {
                            { StatusTrailing(mitmStatus.label, mitmStatusColor) }
                        } else {
                            null
                        },
                        onClick = onOpenMitmManager,
                    )
                    SurgeGroupedRow(
                        title = "模块",
                        icon = Icons.Outlined.Extension,
                        value = if (modulesParseError == null) "$enabledModules / $totalModules" else "",
                        trailing = if (modulesParseError != null) {
                            { StatusTrailing("配置异常", telemetry.critical) }
                        } else {
                            null
                        },
                        divider = false,
                        onClick = onOpenModulesManager,
                    )
                }
            }

            item(key = "local_access", contentType = "config_section") {
                val hasExtraRows = displayedListeners.isNotEmpty() || engineFaults.isNotEmpty()
                SurgeInsetGroup(title = "本机接入", footer = localAccessFooter, modifier = group) {
                    SurgeGroupedRow(
                        title = "本地代理端口",
                        icon = Icons.Outlined.Lan,
                        iconColor = if (localProxyRunning) telemetry.healthy else Color.Unspecified,
                        subtitle = localProxySubtitle,
                        subtitleColor = localProxySubtitleColor,
                        onClick = null,
                        trailing = {
                            SurgeSwitch(
                                checked = localProxyRunning,
                                onCheckedChange = onToggleLocalProxy,
                                enabled = state.ipcConnected && !localProxyBusy,
                                modifier = Modifier.semantics { contentDescription = "本地代理端口" },
                            )
                        },
                    )
                    SurgeGroupedRow(
                        title = "端口号",
                        icon = Icons.Outlined.Numbers,
                        value = runningPort,
                        enabled = state.ipcConnected && !state.settingsBusy,
                        divider = hasExtraRows,
                        onClick = { portDialogOpen = true },
                    )
                    displayedListeners.forEachIndexed { index, listener ->
                        SurgeGroupedRow(
                            title = engineListenerLabel(listener),
                            icon = Icons.Outlined.SettingsEthernet,
                            subtitle = listener.address,
                            divider = index < displayedListeners.lastIndex || engineFaults.isNotEmpty(),
                            onClick = null,
                        )
                    }
                    engineFaults.forEachIndexed { index, fault ->
                        SurgeGroupedRow(
                            title = "${fault.title}：${fault.reasonText}",
                            titleColor = telemetry.critical,
                            icon = Icons.Outlined.ErrorOutline,
                            iconColor = telemetry.critical,
                            divider = index < engineFaults.lastIndex,
                            onClick = null,
                        )
                    }
                }
            }
        }
    }

    if (portDialogOpen) {
        LocalPortDialog(
            title = "设置代理端口",
            confirm = "写入配置",
            busy = state.settingsBusy || !state.ipcConnected,
            onConfirm = {
                portDialogOpen = false
                onSetLocalPort(it)
            },
            onDismiss = { portDialogOpen = false },
        )
    }
}

@Composable
private fun ConfigureHeader(
    profileName: String,
    onOpenProfilesManager: () -> Unit,
    onImportYaml: () -> Unit,
    onOpenEditor: () -> Unit,
) {
    val profileInteraction = remember { MutableInteractionSource() }
    Row(
        modifier = Modifier
            .fillMaxWidth()
            .heightIn(min = 64.dp)
            .padding(start = 20.dp, end = 8.dp, top = 8.dp, bottom = 8.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        // The page is the profile, so its name is the title and switching starts there with tactile press feedback.
        Row(
            modifier = Modifier
                .weight(1f)
                .heightIn(min = 48.dp)
                .pressScale(profileInteraction, pressedScale = SurgeInteraction.ScaleWideCard)
                .clip(ConcordShapes.icon)
                .clickable(
                    interactionSource = profileInteraction,
                    indication = null,
                    role = Role.Button,
                    onClickLabel = "切换配置",
                    onClick = onOpenProfilesManager,
                ),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            Text(
                text = profileName.ifBlank { "选择配置" },
                style = MaterialTheme.typography.headlineMedium,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
                modifier = Modifier.weight(1f, fill = false).semantics { heading() },
            )
            Spacer(Modifier.width(4.dp))
            Icon(
                Icons.Rounded.UnfoldMore,
                contentDescription = null,
                tint = MaterialTheme.colorScheme.onSurfaceVariant,
                modifier = Modifier.size(22.dp),
            )
        }
        SurgeCircleButton(Icons.Outlined.FileOpen, "导入配置文件", onImportYaml)
        SurgeCircleButton(Icons.Outlined.Code, "YAML 编辑器", onOpenEditor)
    }
}

@Composable
private fun StatusTrailing(text: String, color: Color) {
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
                overflow = TextOverflow.Ellipsis,
            )
        }
        Spacer(Modifier.width(4.dp))
        SurgeChevron()
    }
}
