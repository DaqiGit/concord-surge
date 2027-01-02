package io.concordsurge.ui

import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.outlined.Apps
import androidx.compose.material.icons.outlined.CloudSync
import androidx.compose.material.icons.outlined.Code
import androidx.compose.material.icons.outlined.ContentCopy
import androidx.compose.material.icons.outlined.ErrorOutline
import androidx.compose.material.icons.outlined.Extension
import androidx.compose.material.icons.outlined.FileOpen
import androidx.compose.material.icons.outlined.Lan
import androidx.compose.material.icons.outlined.Lock
import androidx.compose.material.icons.outlined.Numbers
import androidx.compose.material.icons.outlined.PushPin
import androidx.compose.material.icons.outlined.Route
import androidx.compose.material.icons.outlined.SettingsEthernet
import androidx.compose.material.icons.outlined.WifiTethering
import androidx.compose.material.icons.outlined.Widgets
import androidx.compose.material.icons.rounded.UnfoldMore
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalClipboardManager
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.AnnotatedString
import androidx.compose.ui.text.input.PasswordVisualTransformation
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import io.concordsurge.shared.model.EngineInfo
import io.concordsurge.shared.model.EngineListener
import io.concordsurge.shared.model.PerAppConfig
import io.concordsurge.shared.model.PerAppMode
import io.concordsurge.shared.model.ProfileItem
import io.concordsurge.shared.model.ProxyOverview
import io.concordsurge.shared.model.RulesOverview
import io.concordsurge.shared.model.VpnRunState
import io.concordsurge.ui.theme.ConcordShapes
import io.concordsurge.ui.theme.LockSlash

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

internal data class ConfigureRulesSummary(
    val value: String,
    val parseError: String?,
)

internal fun resolveConfigureRulesSummary(
    activeProfile: ProfileItem?,
    rulesOverview: RulesOverview,
): ConfigureRulesSummary {
    val parseError = when {
        activeProfile != null -> activeProfile.yamlParseError
        else -> rulesOverview.yamlParseError
    }
    val value = when {
        parseError != null -> ""
        activeProfile != null -> "${activeProfile.ruleCount} 条"
        rulesOverview.rulesDigest.isNotEmpty() || rulesOverview.yamlRules.isNotEmpty() ->
            "${rulesOverview.yamlRules.size} 条"
        else -> ""
    }
    return ConfigureRulesSummary(value = value, parseError = parseError)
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
 * The profile in force as the title, then its editable sections in one grouped list. Rows stay
 * neutral; only live or abnormal states carry a colour (`DESIGN.md` §1).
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
    onOpenScripting: () -> Unit,
    onToggleLocalProxy: (Boolean) -> Unit,
    onSetLocalPort: (Int) -> Unit,
    scriptCount: Int = 0,
    // --- Package D ---
    onUpdateLanProxyConfig: (allowLan: Boolean, bindAddress: String, username: String, password: String) -> Unit = { _, _, _, _ -> },
    onToast: (String) -> Unit = {},
) {
    var portDialogOpen by remember { mutableStateOf(false) }
    var lanAuthDialogOpen by remember { mutableStateOf(false) }
    val clipboard = LocalClipboardManager.current
    val group = Modifier.padding(horizontal = 16.dp)

    val activeProfile = state.profiles.firstOrNull { it.active }
        ?: state.profiles.firstOrNull { it.id == state.activeProfileId }
    val proxySummary = resolveConfigureProxySummary(
        activeProfile = activeProfile,
        proxyOverview = state.proxyOverview,
        proxiesLoaded = state.proxiesLoaded,
    )
    val proxyParseError = proxySummary.parseError
    val proxyValue = proxySummary.value

    val rulesSummary = resolveConfigureRulesSummary(
        activeProfile = activeProfile,
        rulesOverview = state.rulesOverview,
    )
    val rulesParseError = rulesSummary.parseError
    val rulesValue = rulesSummary.value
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
        ConfigureMitmStatus.CAPTURING, ConfigureMitmStatus.ENABLED -> MaterialTheme.colorScheme.secondary
        ConfigureMitmStatus.UNTRUSTED -> MaterialTheme.colorScheme.tertiary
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
    val localProxySubtitleColor = if (state.status.localProxy == VpnRunState.ERROR) {
        MaterialTheme.colorScheme.error
    } else {
        MaterialTheme.colorScheme.onSurfaceVariant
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
            item(key = "routing") {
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
                            { StatusTrailing("配置异常", MaterialTheme.colorScheme.error) }
                        } else {
                            null
                        },
                        onClick = onOpenProxyConfig,
                    )
                    SurgeGroupedRow(
                        title = "分流规则",
                        icon = Icons.Outlined.PushPin,
                        value = rulesValue,
                        trailing = if (rulesParseError != null) {
                            { StatusTrailing("配置异常", MaterialTheme.colorScheme.error) }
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

            item(key = "capture_rewrite") {
                SurgeInsetGroup(title = "抓包与改写", modifier = group) {
                    SurgeGroupedRow(
                        title = "MitM 与抓包",
                        icon = LockSlash,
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
                            { StatusTrailing("配置异常", MaterialTheme.colorScheme.error) }
                        } else {
                            null
                        },
                        onClick = onOpenModulesManager,
                    )
                    SurgeGroupedRow(
                        title = "脚本与小部件",
                        icon = Icons.Outlined.Widgets,
                        value = if (scriptCount > 0) "$scriptCount 个" else "",
                        divider = false,
                        onClick = onOpenScripting,
                    )
                }
            }

            item(key = "local_access") {
                val lanCfg = state.lanProxyConfig
                val lanHttpPort = lanCfg.effectiveHttpPort.takeIf { it > 0 } ?: runningPort.toIntOrNull() ?: 0
                val lanSocksPort = lanCfg.effectiveSocksPort.takeIf { it > 0 } ?: runningPort.toIntOrNull() ?: 0
                val lanAddressRows = remember(lanCfg.allowLan, lanCfg.lanIps, lanHttpPort, lanSocksPort) {
                    if (!lanCfg.allowLan) {
                        emptyList()
                    } else {
                        buildList {
                            val primaryIp = lanCfg.lanIps.firstOrNull()
                            if (primaryIp != null && lanHttpPort > 0) {
                                add("局域网 HTTP 代理" to "http://$primaryIp:$lanHttpPort")
                            }
                            if (primaryIp != null && lanSocksPort > 0) {
                                add("局域网 SOCKS5 代理" to "socks5://$primaryIp:$lanSocksPort")
                            }
                        }
                    }
                }
                val lanHintRow = lanCfg.allowLan && lanAddressRows.isEmpty()
                val hasExtraRows = displayedListeners.isNotEmpty() || engineFaults.isNotEmpty()
                SurgeInsetGroup(title = "本机接入", footer = localAccessFooter, modifier = group) {
                    SurgeGroupedRow(
                        title = "本地代理端口",
                        icon = Icons.Outlined.Lan,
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
                        value = runningPort.ifBlank { lanHttpPort.takeIf { it > 0 }?.toString().orEmpty() },
                        enabled = state.ipcConnected && !state.settingsBusy,
                        divider = true,
                        onClick = { portDialogOpen = true },
                    )
                    // --- Package D ---
                    SurgeGroupedRow(
                        title = "允许局域网连接",
                        icon = Icons.Outlined.WifiTethering,
                        subtitle = if (lanCfg.allowLan) {
                            "已绑定 ${lanCfg.bindAddress}，同网段设备可接入代理"
                        } else {
                            "仅本机回环可访问本地代理端口"
                        },
                        onClick = null,
                        divider = true,
                        trailing = {
                            SurgeSwitch(
                                checked = lanCfg.allowLan,
                                onCheckedChange = { allow ->
                                    onUpdateLanProxyConfig(
                                        allow,
                                        lanCfg.bindAddress.ifBlank { "*" },
                                        lanCfg.username,
                                        lanCfg.password,
                                    )
                                },
                                enabled = state.ipcConnected && !state.lanProxyBusy && lanCfg.yamlParseError == null,
                                modifier = Modifier.semantics { contentDescription = "允许局域网连接" },
                            )
                        },
                    )
                    SurgeGroupedRow(
                        title = "局域网代理鉴权",
                        icon = Icons.Outlined.Lock,
                        value = if (lanCfg.hasAuth) lanCfg.username else "未设置",
                        enabled = state.ipcConnected && !state.lanProxyBusy && lanCfg.yamlParseError == null,
                        divider = lanAddressRows.isNotEmpty() || lanHintRow || hasExtraRows,
                        onClick = { lanAuthDialogOpen = true },
                    )
                    if (lanHintRow) {
                        val hintText = when {
                            lanHttpPort <= 0 && lanSocksPort <= 0 -> "请先在上方设置代理端口号"
                            else -> "未检测到局域网 IP（请连接 Wi-Fi 或开启热点）"
                        }
                        SurgeGroupedRow(
                            title = "局域网接入地址",
                            icon = Icons.Outlined.SettingsEthernet,
                            subtitle = hintText,
                            divider = hasExtraRows,
                            showChevron = false,
                            onClick = null,
                        )
                    }
                    lanAddressRows.forEachIndexed { index, (label, url) ->
                        SurgeGroupedRow(
                            title = label,
                            icon = Icons.Outlined.SettingsEthernet,
                            subtitle = url,
                            divider = index < lanAddressRows.lastIndex || hasExtraRows,
                            showChevron = false,
                            trailing = {
                                Icon(
                                    imageVector = Icons.Outlined.ContentCopy,
                                    contentDescription = "复制 $label",
                                    tint = MaterialTheme.colorScheme.onSurfaceVariant,
                                    modifier = Modifier.size(18.dp),
                                )
                            },
                            onClick = {
                                clipboard.setText(AnnotatedString(url))
                                onToast("已复制 $url")
                            },
                        )
                    }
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
                            titleColor = MaterialTheme.colorScheme.error,
                            icon = Icons.Outlined.ErrorOutline,
                            iconColor = MaterialTheme.colorScheme.error,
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

    // --- Package D ---
    if (lanAuthDialogOpen) {
        val currentLan = state.lanProxyConfig
        var username by remember(currentLan.username) { mutableStateOf(currentLan.username) }
        var password by remember(currentLan.password) { mutableStateOf(currentLan.password) }
        val invalidPartial = (username.isNotBlank() && password.isEmpty()) ||
            (username.isBlank() && password.isNotEmpty())
        val invalidColon = ':' in username
        ConcordDialog(
            title = "局域网代理鉴权",
            onDismiss = { lanAuthDialogOpen = false },
            dismissOnClickOutside = false,
            confirmButton = {
                SurgePillButton(
                    text = "保存",
                    filled = true,
                    enabled = !invalidPartial && !invalidColon && !state.lanProxyBusy,
                    onClick = {
                        lanAuthDialogOpen = false
                        onUpdateLanProxyConfig(
                            currentLan.allowLan,
                            currentLan.bindAddress.ifBlank { "*" },
                            username.trim(),
                            password,
                        )
                    },
                )
            },
            dismissButton = {
                Row(horizontalArrangement = Arrangement.spacedBy(4.dp)) {
                    if (currentLan.hasAuth) {
                        TextButton(
                            onClick = {
                                lanAuthDialogOpen = false
                                onUpdateLanProxyConfig(
                                    currentLan.allowLan,
                                    currentLan.bindAddress.ifBlank { "*" },
                                    "",
                                    "",
                                )
                            },
                        ) { Text("清除", color = MaterialTheme.colorScheme.error) }
                    }
                    TextButton(onClick = { lanAuthDialogOpen = false }) { Text("取消") }
                }
            },
        ) {
            SurgeTextField(
                value = username,
                onValueChange = { username = it },
                label = "用户名",
                placeholder = "留空则不启用鉴权",
                isError = invalidColon,
                supportingText = if (invalidColon) "用户名不能包含冒号 (:)" else null,
            )
            SurgeTextField(
                value = password,
                onValueChange = { password = it },
                label = "密码",
                placeholder = "输入访问密码",
                visualTransformation = PasswordVisualTransformation(),
                isError = invalidPartial,
                supportingText = if (invalidPartial) "用户名与密码需同时填写或同时留空" else null,
            )
        }
    }
}

@Composable
private fun ConfigureHeader(
    profileName: String,
    onOpenProfilesManager: () -> Unit,
    onImportYaml: () -> Unit,
    onOpenEditor: () -> Unit,
) {
    Row(
        modifier = Modifier
            .fillMaxWidth()
            .heightIn(min = 64.dp)
            .padding(start = 20.dp, end = 8.dp, top = 8.dp, bottom = 8.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        // The page is the profile, so its name is the title and switching starts there.
        Row(
            modifier = Modifier
                .weight(1f)
                .heightIn(min = 48.dp)
                .clip(ConcordShapes.icon)
                .clickable(role = Role.Button, onClickLabel = "切换配置", onClick = onOpenProfilesManager),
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
        Text(
            text = text,
            style = MaterialTheme.typography.bodyMedium,
            color = color,
            maxLines = 1,
            overflow = TextOverflow.Ellipsis,
            modifier = Modifier.widthIn(max = 160.dp),
        )
        Spacer(Modifier.width(6.dp))
        SurgeChevron()
    }
}
