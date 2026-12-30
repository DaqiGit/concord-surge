package io.concordsurge.ui.tailscale

import android.content.ClipData
import android.content.ClipboardManager
import android.content.Context
import android.content.Intent
import android.net.Uri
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
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.outlined.ContentCopy
import androidx.compose.material.icons.outlined.ErrorOutline
import androidx.compose.material.icons.outlined.OpenInBrowser
import androidx.compose.material.icons.outlined.Radar
import androidx.compose.material.icons.rounded.Computer
import androidx.compose.material.icons.rounded.Hub
import androidx.compose.material.icons.rounded.Terminal
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.text.input.PasswordVisualTransformation
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import io.concordsurge.shared.model.TailscaleConfig
import io.concordsurge.shared.model.TailscaleLoginState
import io.concordsurge.shared.model.TailscaleOverview
import io.concordsurge.shared.model.TailscalePeer
import io.concordsurge.shared.model.TailscalePingResult
import io.concordsurge.shared.model.TailscaleState
import io.concordsurge.shared.model.VpnRunState
import io.concordsurge.ui.ConcordDialog
import io.concordsurge.ui.ConcordSheet
import io.concordsurge.ui.ConfirmDialog
import io.concordsurge.ui.EmptyState
import io.concordsurge.ui.Formatters
import io.concordsurge.ui.ListBottomPadding
import io.concordsurge.ui.MainUiState
import io.concordsurge.ui.NoticeCard
import io.concordsurge.ui.SurgeFormActionRow
import io.concordsurge.ui.SurgeFormNavRow
import io.concordsurge.ui.SurgeFormPickerRow
import io.concordsurge.ui.SurgeFormSwitchRow
import io.concordsurge.ui.SurgeIndentedDivider
import io.concordsurge.ui.theme.SurgeIcon
import io.concordsurge.ui.SurgeInsetGroup
import io.concordsurge.ui.SurgeKeyValueRow
import io.concordsurge.ui.SurgeListRow
import io.concordsurge.ui.SurgePillButton
import io.concordsurge.ui.SurgePillSegments
import io.concordsurge.ui.SurgeSecondaryPage
import io.concordsurge.ui.SurgeTextField
import io.concordsurge.ui.SurgeTints
import java.net.URI
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

private enum class TailscaleSection(val label: String) {
    STATUS("状态与设备"),
    SETTINGS("设置"),
}

private enum class TailscaleEditDialog {
    HOSTNAME,
    CONTROL_URL,
    AUTH_KEY,
    INBOUND_TCP,
    INBOUND_UDP,
}

@Composable
fun TailscaleScreen(
    state: MainUiState,
    onBack: () -> Unit,
    onSaveConfig: (TailscaleConfig) -> Unit,
    onLogin: ((String) -> Unit) -> Unit,
    onLogout: () -> Unit,
    onPingPeer: (String) -> Unit,
    onStartVpn: () -> Unit,
    onOpenControllerSettings: () -> Unit,
    onToast: (String) -> Unit,
) {
    val context = LocalContext.current
    val overview = state.tailscaleOverview
    var section by rememberSaveable { mutableStateOf(TailscaleSection.STATUS) }
    var selectedPeer by remember { mutableStateOf<TailscalePeer?>(null) }
    var editDialog by remember { mutableStateOf<TailscaleEditDialog?>(null) }
    var disableConfirmOpen by remember { mutableStateOf(false) }
    var logoutConfirmOpen by remember { mutableStateOf(false) }

    fun copy(label: String, value: String, toast: String) {
        val cm = context.getSystemService(Context.CLIPBOARD_SERVICE) as? ClipboardManager ?: return
        cm.setPrimaryClip(ClipData.newPlainText(label, value))
        onToast(toast)
    }

    fun openUrl(url: String) {
        runCatching {
            context.startActivity(Intent(Intent.ACTION_VIEW, Uri.parse(url)))
        }.onFailure {
            copy("Tailscale Login URL", url, "无法打开浏览器，已复制登录链接")
        }
    }

    val statusSubtitle = overview?.let { ov ->
        when {
            !ov.config.enable -> "未启用"
            ov.status.state == TailscaleState.RUNNING ->
                listOfNotNull(ov.status.ipv4, ov.status.tailnetName.takeIf { it.isNotBlank() }).joinToString(" · ")
                    .ifBlank { "已连接" }
            else -> ov.status.state.label
        }
    }

    SurgeSecondaryPage(
        title = "Tailscale",
        subtitle = statusSubtitle,
        onBack = onBack,
    ) { padding ->
        if (overview == null) {
            Box(Modifier.fillMaxSize().padding(padding)) {
                EmptyState("正在读取 Tailscale 状态", loading = true)
            }
            return@SurgeSecondaryPage
        }

        val config = overview.config
        val status = overview.status
        val engineRunning = state.status.state == VpnRunState.RUNNING || state.status.localProxy == VpnRunState.RUNNING

        Column(modifier = Modifier.fillMaxSize().padding(padding)) {
            if (state.tailscaleBusy) {
                LinearProgressIndicator(modifier = Modifier.fillMaxWidth())
            }
            SurgePillSegments(
                options = TailscaleSection.entries,
                selected = section,
                label = TailscaleSection::label,
                modifier = Modifier.padding(start = 16.dp, end = 16.dp, top = 4.dp, bottom = 10.dp),
                onSelect = { section = it },
            )

            if (section == TailscaleSection.STATUS) {
                TailscaleStatusTab(
                    overview = overview,
                    engineRunning = engineRunning,
                    busy = state.tailscaleBusy,
                    loginLoading = state.tailscaleLoginLoading,
                    onToggleEnable = { next ->
                        if (!next && status.state == TailscaleState.RUNNING) {
                            disableConfirmOpen = true
                        } else {
                            onSaveConfig(config.copy(enable = next))
                        }
                    },
                    onSelectExitNode = { exitNode -> onSaveConfig(config.copy(exitNode = exitNode)) },
                    onLogin = { onLogin(::openUrl) },
                    onOpenUrl = ::openUrl,
                    onCopy = ::copy,
                    onStartVpn = onStartVpn,
                    onSelectPeer = { selectedPeer = it },
                    onOpenControllerSettings = onOpenControllerSettings,
                )
            } else {
                TailscaleSettingsTab(
                    overview = overview,
                    busy = state.tailscaleBusy,
                    onSaveConfig = onSaveConfig,
                    onOpenEditDialog = { editDialog = it },
                    onRequestLogout = { logoutConfirmOpen = true },
                )
            }
        }
    }

    selectedPeer?.let { peer ->
        val livePeer = overview?.status?.peers?.firstOrNull { it.id == peer.id } ?: peer
        val tailnetName = overview?.status?.tailnetName.orEmpty()
        val isExit = overview?.status?.exitNode == livePeer.id && livePeer.id.isNotBlank()
        val primaryAddr = livePeer.addrs.firstOrNull()
        TailscalePeerDetailSheet(
            peer = livePeer,
            tailnetName = tailnetName,
            isExit = isExit,
            pingResult = primaryAddr?.let { state.tailscalePingResults[it] },
            pinging = primaryAddr != null && primaryAddr in state.tailscalePingingAddrs,
            onDismiss = { selectedPeer = null },
            onPing = { addr -> onPingPeer(addr) },
            onCopy = ::copy,
        )
    }

    if (editDialog != null && overview != null) {
        TailscaleTextEditDialog(
            kind = editDialog!!,
            config = overview.config,
            onDismiss = { editDialog = null },
            onConfirm = { updated ->
                editDialog = null
                onSaveConfig(updated)
            },
        )
    }

    if (disableConfirmOpen && overview != null) {
        ConfirmDialog(
            title = "关闭 Tailscale？",
            text = "正在使用的 Tailscale 连接与入站端口转发将断开，本机不再自动加入 tailnet。",
            confirm = "关闭",
            onDismiss = { disableConfirmOpen = false },
            onConfirm = {
                disableConfirmOpen = false
                onSaveConfig(overview.config.copy(enable = false))
            },
        )
    }

    if (logoutConfirmOpen) {
        ConfirmDialog(
            title = "退出 Tailscale 登录？",
            text = "退出后本机将离开当前 tailnet，再次连接需要重新登录授权。",
            confirm = "退出登录",
            onDismiss = { logoutConfirmOpen = false },
            onConfirm = {
                logoutConfirmOpen = false
                onLogout()
            },
        )
    }
}

@Composable
private fun TailscaleStatusTab(
    overview: TailscaleOverview,
    engineRunning: Boolean,
    busy: Boolean,
    loginLoading: Boolean,
    onToggleEnable: (Boolean) -> Unit,
    onSelectExitNode: (String) -> Unit,
    onLogin: () -> Unit,
    onOpenUrl: (String) -> Unit,
    onCopy: (label: String, value: String, toast: String) -> Unit,
    onStartVpn: () -> Unit,
    onSelectPeer: (TailscalePeer) -> Unit,
    onOpenControllerSettings: () -> Unit,
) {
    val config = overview.config
    val status = overview.status

    val dotColor = when {
        !config.enable -> MaterialTheme.colorScheme.onSurfaceVariant.copy(alpha = 0.48f)
        status.state == TailscaleState.RUNNING -> MaterialTheme.colorScheme.secondary
        status.state == TailscaleState.NEEDS_LOGIN || status.state == TailscaleState.NEEDS_APPROVAL -> MaterialTheme.colorScheme.tertiary
        status.state == TailscaleState.FAILED -> MaterialTheme.colorScheme.error
        status.state == TailscaleState.STARTING -> MaterialTheme.colorScheme.primary
        else -> MaterialTheme.colorScheme.onSurfaceVariant.copy(alpha = 0.48f)
    }

    LazyColumn(
        modifier = Modifier.fillMaxSize(),
        contentPadding = PaddingValues(start = 16.dp, end = 16.dp, top = 4.dp, bottom = ListBottomPadding),
        verticalArrangement = Arrangement.spacedBy(20.dp),
    ) {
        item(key = "master") {
            val footer = buildString {
                append("内置 Tailscale 运行在 Concord 用户态，无需额外系统 VPN，可直接与代理分流共存。")
                if (config.enable) {
                    append(" 规则与策略组可使用内置策略 TAILSCALE 路由至 Tailscale 出口节点。")
                }
            }
            SurgeInsetGroup(title = "Tailscale 网络", footer = footer) {
                SurgeFormSwitchRow(
                    title = "启用 Tailscale",
                    checked = config.enable,
                    enabled = !busy,
                    onCheckedChange = onToggleEnable,
                )
                SurgeIndentedDivider(start = 16.dp, end = 16.dp)
                Row(
                    modifier = Modifier
                        .fillMaxWidth()
                        .heightIn(min = 52.dp)
                        .padding(horizontal = 16.dp, vertical = 12.dp),
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    Text("连接状态", style = MaterialTheme.typography.bodyLarge, modifier = Modifier.weight(1f))
                    Box(Modifier.size(8.dp).background(dotColor, CircleShape))
                    Spacer(Modifier.width(7.dp))
                    Text(
                        text = when {
                            !config.enable -> "未启用"
                            !engineRunning && status.state == TailscaleState.STOPPED -> "等待服务启动"
                            else -> status.state.label
                        },
                        style = MaterialTheme.typography.bodyMedium,
                        color = dotColor,
                    )
                }
                if (status.tailnetName.isNotBlank()) {
                    SurgeIndentedDivider(start = 16.dp, end = 16.dp)
                    SurgeKeyValueRow("Tailnet", status.tailnetName, last = status.goMemoryBytes == null)
                }
                status.goMemoryBytes?.takeIf { it > 0L }?.let { bytes ->
                    SurgeIndentedDivider(start = 16.dp, end = 16.dp)
                    SurgeKeyValueRow("tsnet 运行时内存", Formatters.formatBytes(bytes), last = true)
                }
            }
        }

        if (config.enable && !engineRunning && status.state == TailscaleState.STOPPED) {
            item(key = "start_hint") {
                NoticeCard(
                    icon = Icons.Rounded.Hub,
                    title = "等待代理服务启动",
                    color = MaterialTheme.colorScheme.primary,
                ) {
                    Text(
                        text = "Concord Surge 的 VPN 或本地代理启动后，内置 Tailscale 会自动连接。",
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                    Spacer(Modifier.height(10.dp))
                    SurgePillButton(
                        text = "立即启动 VPN",
                        filled = true,
                        onClick = onStartVpn,
                    )
                }
            }
        }

        if (config.enable && status.state == TailscaleState.FAILED && status.error.isNotBlank()) {
            item(key = "error") {
                NoticeCard(
                    icon = Icons.Outlined.ErrorOutline,
                    title = "Tailscale 连接失败",
                    color = MaterialTheme.colorScheme.error,
                ) {
                    Text(status.error, style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.error)
                }
            }
        }

        if (config.enable && status.state == TailscaleState.NEEDS_LOGIN) {
            item(key = "login") {
                val hasUrl = status.loginUrl.isNotBlank()
                val fetching = loginLoading || status.loginState == TailscaleLoginState.FETCHING
                NoticeCard(
                    icon = Icons.Outlined.OpenInBrowser,
                    title = "需要登录 Tailscale",
                    color = MaterialTheme.colorScheme.tertiary,
                ) {
                    if (status.loginError.isNotBlank()) {
                        Text(
                            text = status.loginError,
                            style = MaterialTheme.typography.bodySmall,
                            color = MaterialTheme.colorScheme.error,
                        )
                        Spacer(Modifier.height(8.dp))
                    } else {
                        Text(
                            text = if (hasUrl) {
                                "请在浏览器中打开下方授权链接完成设备登录，完成后页面会自动更新为已连接。"
                            } else {
                                "点击下方按钮获取 Tailscale 登录链接，或在「设置」中填写预授权密钥 (Auth Key)。"
                            },
                            style = MaterialTheme.typography.bodySmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                        )
                        Spacer(Modifier.height(10.dp))
                    }
                    if (hasUrl) {
                        Text(
                            text = status.loginUrl,
                            style = MaterialTheme.typography.bodySmall,
                            fontFamily = FontFamily.Monospace,
                            color = MaterialTheme.colorScheme.primary,
                            maxLines = 2,
                            overflow = TextOverflow.Ellipsis,
                        )
                        Spacer(Modifier.height(10.dp))
                    }
                    Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                        SurgePillButton(
                            text = when {
                                fetching -> "获取中…"
                                hasUrl -> "浏览器打开"
                                else -> "登录 Tailscale"
                            },
                            icon = Icons.Outlined.OpenInBrowser,
                            filled = true,
                            enabled = !fetching,
                            onClick = { if (hasUrl) onOpenUrl(status.loginUrl) else onLogin() },
                        )
                        if (hasUrl) {
                            SurgePillButton(
                                text = "复制链接",
                                icon = Icons.Outlined.ContentCopy,
                                onClick = { onCopy("Tailscale Login", status.loginUrl, "已复制登录链接") },
                            )
                        }
                    }
                }
            }
        }

        if (config.enable && status.state == TailscaleState.NEEDS_APPROVAL) {
            item(key = "approval") {
                NoticeCard(
                    icon = Icons.Rounded.Hub,
                    title = "等待管理员批准",
                    color = MaterialTheme.colorScheme.tertiary,
                ) {
                    Text(
                        text = "设备已完成登录，请前往 Tailscale 管理控制台批准此设备加入网络。",
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                }
            }
        }

        // This device card
        val own = status.own
        if (config.enable && own != null) {
            item(key = "own_device") {
                val displayName = own.displayName(status.tailnetName)
                val dnsName = own.dnsName.trimEnd('.')
                SurgeInsetGroup(title = "本机信息") {
                    if (displayName.isNotBlank()) {
                        SurgeListRow(
                            title = "设备名称",
                            value = displayName,
                            onClick = { onCopy("Device Name", displayName, "已复制 $displayName") },
                        )
                        SurgeIndentedDivider(start = 16.dp, end = 16.dp)
                    }
                    own.addrs.forEachIndexed { idx, addr ->
                        val isV6 = ':' in addr
                        SurgeListRow(
                            title = if (isV6) "Tailscale IPv6" else "Tailscale IPv4",
                            value = addr,
                            onClick = { onCopy("Tailscale IP", addr, "已复制 $addr") },
                        )
                        if (idx < own.addrs.lastIndex || dnsName.isNotBlank() || status.controllerExposed) {
                            SurgeIndentedDivider(start = 16.dp, end = 16.dp)
                        }
                    }
                    if (dnsName.isNotBlank()) {
                        SurgeListRow(
                            title = "MagicDNS",
                            value = dnsName,
                            onClick = { onCopy("MagicDNS", dnsName, "已复制 $dnsName") },
                        )
                        if (status.controllerExposed) SurgeIndentedDivider(start = 16.dp, end = 16.dp)
                    }
                    if (status.controllerExposed && status.ipv4 != null) {
                        val mcpAddr = "${status.ipv4}:${overview.controllerPort}"
                        SurgeListRow(
                            title = "MCP 控制器入口",
                            summary = "已自动放行入站 TCP ${overview.controllerPort}",
                            icon = Icons.Rounded.Terminal,
                            value = mcpAddr,
                            onClick = onOpenControllerSettings,
                        )
                    }
                }
            }
        }

        // Exit node selector when connected
        if (config.enable && status.state == TailscaleState.RUNNING) {
            item(key = "exit_node") {
                val candidates = status.peers.filter { it.exitOption && it.addrs.isNotEmpty() }
                val options = buildList {
                    add("" to "不使用出口节点")
                    candidates.forEach { p ->
                        val label = buildString {
                            append(p.displayName(status.tailnetName))
                            p.addrs.firstOrNull()?.let { append(" ($it)") }
                            if (!p.online) append(" · 离线")
                        }
                        add((p.addrs.firstOrNull() ?: p.name) to label)
                    }
                }
                val activePeer = status.peers.firstOrNull { it.id == status.exitNode }
                val selectedOption = options.firstOrNull { (key, _) ->
                    key.isNotEmpty() && (
                        key == config.exitNode ||
                            (activePeer != null && (key in activePeer.addrs || key == activePeer.name))
                        )
                } ?: options.first()

                SurgeInsetGroup(
                    title = "出口节点 (Exit Node)",
                    footer = if (candidates.isEmpty()) {
                        "当前 tailnet 中暂无可用的出口节点。出口节点仅用于指向 TAILSCALE 策略的流量。"
                    } else {
                        "出口节点仅用于规则或策略组指向 TAILSCALE 的流量，不影响其他分流规则。"
                    },
                ) {
                    SurgeFormPickerRow(
                        title = "出口节点",
                        selected = selectedOption,
                        options = options,
                        optionLabel = { it.second },
                        enabled = !busy && options.size > 1,
                        onSelect = { onSelectExitNode(it.first) },
                    )
                }
            }

            // Peers lists
            val sortedPeers = status.peers.sortedBy { it.displayName(status.tailnetName).lowercase() }
            val online = sortedPeers.filter { it.online }
            val offline = sortedPeers.filterNot { it.online }

            if (sortedPeers.isEmpty()) {
                item(key = "no_peers") {
                    SurgeInsetGroup(title = "网络设备") {
                        SurgeKeyValueRow("设备", "当前 tailnet 暂无其他设备", last = true)
                    }
                }
            } else {
                if (online.isNotEmpty()) {
                    item(key = "online_peers") {
                        SurgeInsetGroup(title = "在线设备 (${online.size})") {
                            online.forEachIndexed { idx, peer ->
                                TailscalePeerRow(
                                    peer = peer,
                                    tailnetName = status.tailnetName,
                                    isExit = status.exitNode.isNotBlank() && status.exitNode == peer.id,
                                    onClick = { onSelectPeer(peer) },
                                )
                                if (idx < online.lastIndex) SurgeIndentedDivider(start = SurgeIcon.containerIndent)
                            }
                        }
                    }
                }
                if (offline.isNotEmpty()) {
                    item(key = "offline_peers") {
                        SurgeInsetGroup(title = "离线设备 (${offline.size})") {
                            offline.forEachIndexed { idx, peer ->
                                TailscalePeerRow(
                                    peer = peer,
                                    tailnetName = status.tailnetName,
                                    isExit = status.exitNode.isNotBlank() && status.exitNode == peer.id,
                                    onClick = { onSelectPeer(peer) },
                                )
                                if (idx < offline.lastIndex) SurgeIndentedDivider(start = SurgeIcon.containerIndent)
                            }
                        }
                    }
                }
            }
        }
    }
}

@Composable
private fun TailscalePeerRow(
    peer: TailscalePeer,
    tailnetName: String,
    isExit: Boolean,
    onClick: () -> Unit,
) {
    val name = peer.displayName(tailnetName)
    val ip = peer.addrs.firstOrNull().orEmpty()
    val badge = when {
        isExit -> "当前出口"
        peer.exitOption -> "可作出口"
        peer.routes.isNotEmpty() -> "${peer.routes.size} 条路由"
        peer.os.isNotBlank() -> peer.os
        else -> ""
    }
    SurgeListRow(
        title = name,
        summary = listOfNotNull(ip.takeIf { it.isNotBlank() }, peer.os.takeIf { it.isNotBlank() && badge != it })
            .joinToString(" · ")
            .ifBlank { null },
        icon = Icons.Rounded.Computer,
        tint = if (peer.online) SurgeTints.Green else SurgeTints.Neutral,
        iconInContainer = true,
        value = badge,
        onClick = onClick,
    )
}

@Composable
private fun TailscaleSettingsTab(
    overview: TailscaleOverview,
    busy: Boolean,
    onSaveConfig: (TailscaleConfig) -> Unit,
    onOpenEditDialog: (TailscaleEditDialog) -> Unit,
    onRequestLogout: () -> Unit,
) {
    val config = overview.config
    val status = overview.status

    val dialerOptions = remember(overview.availableDialerProxies) {
        buildList {
            add("" to "直连 (DIRECT)")
            overview.availableDialerProxies.forEach { add(it to it) }
        }
    }
    val selectedDialer = dialerOptions.firstOrNull { it.first == config.dialerProxy } ?: dialerOptions.first()

    LazyColumn(
        modifier = Modifier.fillMaxSize(),
        contentPadding = PaddingValues(start = 16.dp, end = 16.dp, top = 4.dp, bottom = ListBottomPadding),
        verticalArrangement = Arrangement.spacedBy(20.dp),
    ) {
        item(key = "dialer") {
            SurgeInsetGroup(
                title = "前置代理",
                footer = "Tailscale 自身连接控制服务器与 DERP 中继时使用的代理；切换配置若该策略不存在则自动回退直连。",
            ) {
                SurgeFormPickerRow(
                    title = "Tailscale 出口代理",
                    selected = selectedDialer,
                    options = dialerOptions,
                    optionLabel = { it.second },
                    enabled = !busy,
                    onSelect = { onSaveConfig(config.copy(dialerProxy = it.first)) },
                )
            }
        }

        item(key = "device") {
            SurgeInsetGroup(title = "本机身份") {
                SurgeFormNavRow(
                    title = "设备名称 (hostname)",
                    value = config.hostname.ifBlank { "默认" },
                    enabled = !busy,
                    onClick = { onOpenEditDialog(TailscaleEditDialog.HOSTNAME) },
                )
                SurgeIndentedDivider(start = 16.dp, end = 16.dp)
                SurgeFormSwitchRow(
                    title = "临时设备 (ephemeral)",
                    subtitle = "离线后自动从 tailnet 移除，不保留持久登录状态。",
                    checked = config.ephemeral,
                    enabled = !busy,
                    onCheckedChange = { onSaveConfig(config.copy(ephemeral = it)) },
                )
            }
        }

        item(key = "routing") {
            SurgeInsetGroup(title = "路由") {
                SurgeFormSwitchRow(
                    title = "接受子网路由 (accept-routes)",
                    subtitle = "允许访问其他 Tailscale 节点广播的局域网子网。",
                    checked = config.acceptRoutes,
                    enabled = !busy,
                    onCheckedChange = { onSaveConfig(config.copy(acceptRoutes = it)) },
                )
                SurgeIndentedDivider(start = 16.dp, end = 16.dp)
                SurgeFormSwitchRow(
                    title = "出口节点允许局域网访问",
                    checked = config.exitNodeAllowLanAccess,
                    enabled = !busy,
                    onCheckedChange = { onSaveConfig(config.copy(exitNodeAllowLanAccess = it)) },
                )
            }
        }

        item(key = "inbound") {
            val effectiveSummary = buildString {
                append("Tailnet 内的其他设备可通过本机 Tailscale IP 访问以下转发至本机 127.0.0.1 的端口。")
                if (status.effectiveInboundTcpPorts.isNotEmpty() || status.effectiveInboundUdpPorts.isNotEmpty()) {
                    append("\n当前生效：")
                    if (status.effectiveInboundTcpPorts.isNotEmpty()) {
                        append("TCP ${status.effectiveInboundTcpPorts.joinToString(", ")}")
                    }
                    if (status.effectiveInboundUdpPorts.isNotEmpty()) {
                        if (status.effectiveInboundTcpPorts.isNotEmpty()) append(" · ")
                        append("UDP ${status.effectiveInboundUdpPorts.joinToString(", ")}")
                    }
                }
            }
            SurgeInsetGroup(title = "入站端口转发", footer = effectiveSummary) {
                SurgeFormSwitchRow(
                    title = "自动放行 MCP 控制器端口",
                    subtitle = if (overview.controllerLanEnabled) {
                        "远程控制监听 0.0.0.0:${overview.controllerPort}，开启后可通过 Tailscale IP 直接连接 MCP / CLI。"
                    } else {
                        "远程控制设为「局域网与 Tailscale (0.0.0.0)」后自动放行端口 ${overview.controllerPort}。"
                    },
                    checked = config.exposeControllerPort,
                    enabled = !busy,
                    onCheckedChange = { onSaveConfig(config.copy(exposeControllerPort = it)) },
                )
                SurgeIndentedDivider(start = 16.dp, end = 16.dp)
                SurgeFormNavRow(
                    title = "自定义 TCP 端口",
                    value = config.inboundTcpPorts.joinToString(", ").ifBlank { "无" },
                    enabled = !busy,
                    onClick = { onOpenEditDialog(TailscaleEditDialog.INBOUND_TCP) },
                )
                SurgeIndentedDivider(start = 16.dp, end = 16.dp)
                SurgeFormNavRow(
                    title = "自定义 UDP 端口",
                    value = config.inboundUdpPorts.joinToString(", ").ifBlank { "无" },
                    enabled = !busy,
                    onClick = { onOpenEditDialog(TailscaleEditDialog.INBOUND_UDP) },
                )
            }
        }

        item(key = "auth") {
            SurgeInsetGroup(
                title = "登录与控制服务器",
                footer = "留空控制服务器将使用 Tailscale 官方服务器；自建 Headscale 请填完整 https:// 地址。",
            ) {
                SurgeFormNavRow(
                    title = "控制服务器 (control-url)",
                    value = config.controlUrl.ifBlank { "Tailscale 官方" },
                    enabled = !busy,
                    onClick = { onOpenEditDialog(TailscaleEditDialog.CONTROL_URL) },
                )
                SurgeIndentedDivider(start = 16.dp, end = 16.dp)
                SurgeFormNavRow(
                    title = "预授权密钥 (auth-key)",
                    value = if (config.authKey.isBlank()) "浏览器登录" else "••••••••",
                    enabled = !busy,
                    onClick = { onOpenEditDialog(TailscaleEditDialog.AUTH_KEY) },
                )
            }
        }

        if (config.enable && status.state == TailscaleState.RUNNING) {
            item(key = "sign_out") {
                SurgeInsetGroup {
                    SurgeFormActionRow(
                        label = "退出 Tailscale 登录",
                        color = MaterialTheme.colorScheme.error,
                        enabled = !busy,
                        onClick = onRequestLogout,
                    )
                }
            }
        }
    }
}

@Composable
private fun TailscalePeerDetailSheet(
    peer: TailscalePeer,
    tailnetName: String,
    isExit: Boolean,
    pingResult: TailscalePingResult?,
    pinging: Boolean,
    onDismiss: () -> Unit,
    onPing: (String) -> Unit,
    onCopy: (label: String, value: String, toast: String) -> Unit,
) {
    val name = peer.displayName(tailnetName)
    val dnsName = peer.dnsName.trimEnd('.')
    val primaryAddr = peer.addrs.firstOrNull()

    ConcordSheet(title = name, onDismiss = onDismiss) {
        Column(
            modifier = Modifier
                .fillMaxWidth()
                .verticalScroll(rememberScrollState())
                .padding(horizontal = 16.dp),
            verticalArrangement = Arrangement.spacedBy(14.dp),
        ) {
            SurgeInsetGroup {
                SurgeListRow(
                    title = "设备名",
                    value = name,
                    onClick = { onCopy("Peer Name", name, "已复制 $name") },
                )
                SurgeIndentedDivider(start = 16.dp, end = 16.dp)
                SurgeKeyValueRow("状态", if (peer.online) "在线" else "离线")
                if (isExit || peer.exitOption) {
                    SurgeKeyValueRow("出口节点", if (isExit) "当前使用中" else "可选作出口节点")
                }
                peer.addrs.forEach { addr ->
                    SurgeIndentedDivider(start = 16.dp, end = 16.dp)
                    SurgeListRow(
                        title = if (':' in addr) "IPv6" else "IPv4",
                        value = addr,
                        onClick = { onCopy("Peer IP", addr, "已复制 $addr") },
                    )
                }
                if (dnsName.isNotBlank()) {
                    SurgeIndentedDivider(start = 16.dp, end = 16.dp)
                    SurgeListRow(
                        title = "MagicDNS",
                        value = dnsName,
                        onClick = { onCopy("Peer DNS", dnsName, "已复制 $dnsName") },
                    )
                }
                if (peer.os.isNotBlank()) {
                    SurgeIndentedDivider(start = 16.dp, end = 16.dp)
                    SurgeKeyValueRow("系统", peer.os)
                }
                if (peer.routes.isNotEmpty()) {
                    SurgeIndentedDivider(start = 16.dp, end = 16.dp)
                    SurgeKeyValueRow("子网路由", peer.routes.joinToString("\n"))
                }
                if (peer.rx > 0L || peer.tx > 0L) {
                    SurgeIndentedDivider(start = 16.dp, end = 16.dp)
                    SurgeKeyValueRow("流量", "↓ ${Formatters.formatBytes(peer.rx)}  ↑ ${Formatters.formatBytes(peer.tx)}")
                }
                if (!peer.online && peer.lastSeenMs > 0L) {
                    SurgeIndentedDivider(start = 16.dp, end = 16.dp)
                    SurgeKeyValueRow("上次在线", formatEpoch(peer.lastSeenMs))
                }
                if (peer.keyExpiryMs > 0L) {
                    SurgeIndentedDivider(start = 16.dp, end = 16.dp)
                    SurgeKeyValueRow("密钥过期", formatEpoch(peer.keyExpiryMs), last = true)
                }
            }

            if (peer.online && primaryAddr != null) {
                SurgeInsetGroup(title = "连通性探测") {
                    Row(
                        modifier = Modifier
                            .fillMaxWidth()
                            .heightIn(min = 52.dp)
                            .padding(horizontal = 16.dp, vertical = 10.dp),
                        verticalAlignment = Alignment.CenterVertically,
                    ) {
                        Column(modifier = Modifier.weight(1f)) {
                            Text("Ping $primaryAddr", style = MaterialTheme.typography.bodyMedium, fontWeight = FontWeight.Medium)
                            val detail = when {
                                pinging -> "正在探测链路…"
                                pingResult == null -> "测试直连或 DERP 中继延迟"
                                !pingResult.ok -> pingResult.error ?: "Ping 失败"
                                else -> {
                                    val pathLabel = when (pingResult.path.lowercase()) {
                                        "direct" -> "直连 (${pingResult.via})"
                                        "relay" -> "DERP 中继 (${pingResult.via})"
                                        "peer" -> "经由节点 (${pingResult.via})"
                                        else -> pingResult.via.ifBlank { pingResult.path }
                                    }
                                    "$pathLabel · ${"%.1f".format(pingResult.latencyMs)} ms"
                                }
                            }
                            Text(
                                text = detail,
                                style = MaterialTheme.typography.bodySmall,
                                fontFamily = FontFamily.Monospace,
                                color = when {
                                    pingResult != null && !pingResult.ok -> MaterialTheme.colorScheme.error
                                    pingResult != null && pingResult.ok -> MaterialTheme.colorScheme.secondary
                                    else -> MaterialTheme.colorScheme.onSurfaceVariant
                                },
                            )
                        }
                        Spacer(Modifier.width(10.dp))
                        if (pinging) {
                            CircularProgressIndicator(modifier = Modifier.size(20.dp), strokeWidth = 2.dp)
                        } else {
                            SurgePillButton(
                                text = "Ping",
                                icon = Icons.Outlined.Radar,
                                filled = true,
                                onClick = { onPing(primaryAddr) },
                            )
                        }
                    }
                }
            }
        }
    }
}

@Composable
private fun TailscaleTextEditDialog(
    kind: TailscaleEditDialog,
    config: TailscaleConfig,
    onDismiss: () -> Unit,
    onConfirm: (TailscaleConfig) -> Unit,
) {
    val initial = when (kind) {
        TailscaleEditDialog.HOSTNAME -> config.hostname
        TailscaleEditDialog.CONTROL_URL -> config.controlUrl
        TailscaleEditDialog.AUTH_KEY -> config.authKey
        TailscaleEditDialog.INBOUND_TCP -> config.inboundTcpPorts.joinToString(", ")
        TailscaleEditDialog.INBOUND_UDP -> config.inboundUdpPorts.joinToString(", ")
    }
    var text by remember(kind, initial) { mutableStateOf(initial) }

    val errorMsg: String? = remember(kind, text) {
        val trimmed = text.trim()
        when (kind) {
            TailscaleEditDialog.HOSTNAME -> null
            TailscaleEditDialog.CONTROL_URL -> {
                if (trimmed.isEmpty()) null
                else {
                    val uri = runCatching { URI(trimmed) }.getOrNull()
                    if (uri?.scheme?.lowercase() !in setOf("http", "https") || uri?.host.isNullOrBlank()) {
                        "请输入有效的 http:// 或 https:// 地址"
                    } else null
                }
            }
            TailscaleEditDialog.AUTH_KEY -> null
            TailscaleEditDialog.INBOUND_TCP -> validatePortListText(trimmed, forbidPort1 = true)
            TailscaleEditDialog.INBOUND_UDP -> validatePortListText(trimmed, forbidPort1 = false)
        }
    }

    val title = when (kind) {
        TailscaleEditDialog.HOSTNAME -> "设备名称"
        TailscaleEditDialog.CONTROL_URL -> "控制服务器"
        TailscaleEditDialog.AUTH_KEY -> "预授权密钥 (Auth Key)"
        TailscaleEditDialog.INBOUND_TCP -> "自定义 TCP 入站端口"
        TailscaleEditDialog.INBOUND_UDP -> "自定义 UDP 入站端口"
    }

    ConcordDialog(
        title = title,
        onDismiss = onDismiss,
        confirmButton = {
            SurgePillButton(
                text = "保存",
                filled = true,
                enabled = errorMsg == null,
                onClick = {
                    val clean = text.trim()
                    val updated = when (kind) {
                        TailscaleEditDialog.HOSTNAME -> config.copy(hostname = clean)
                        TailscaleEditDialog.CONTROL_URL -> config.copy(controlUrl = clean)
                        TailscaleEditDialog.AUTH_KEY -> config.copy(authKey = clean)
                        TailscaleEditDialog.INBOUND_TCP -> config.copy(inboundTcpPorts = parsePortList(clean))
                        TailscaleEditDialog.INBOUND_UDP -> config.copy(inboundUdpPorts = parsePortList(clean))
                    }
                    onConfirm(updated)
                },
            )
        },
        dismissButton = {
            TextButton(onClick = onDismiss) { Text("取消") }
        },
    ) {
        SurgeTextField(
            value = text,
            onValueChange = { text = it },
            label = when (kind) {
                TailscaleEditDialog.HOSTNAME -> "主机名（可选）"
                TailscaleEditDialog.CONTROL_URL -> "URL（留空用官方）"
                TailscaleEditDialog.AUTH_KEY -> "tskey-auth-...（留空用浏览器登录）"
                TailscaleEditDialog.INBOUND_TCP -> "端口列表（逗号或空格分隔）"
                TailscaleEditDialog.INBOUND_UDP -> "端口列表（逗号或空格分隔）"
            },
            placeholder = when (kind) {
                TailscaleEditDialog.HOSTNAME -> "android-phone"
                TailscaleEditDialog.CONTROL_URL -> "https://headscale.example.com"
                TailscaleEditDialog.AUTH_KEY -> "tskey-auth-..."
                TailscaleEditDialog.INBOUND_TCP -> "22, 8080, 19091"
                TailscaleEditDialog.INBOUND_UDP -> "5353, 8443"
            },
            monospace = true,
            visualTransformation = if (kind == TailscaleEditDialog.AUTH_KEY) {
                PasswordVisualTransformation()
            } else {
                androidx.compose.ui.text.input.VisualTransformation.None
            },
            keyboardOptions = when (kind) {
                TailscaleEditDialog.CONTROL_URL -> KeyboardOptions(keyboardType = KeyboardType.Uri)
                TailscaleEditDialog.INBOUND_TCP, TailscaleEditDialog.INBOUND_UDP -> KeyboardOptions(keyboardType = KeyboardType.Text)
                else -> KeyboardOptions.Default
            },
            supportingText = errorMsg ?: when (kind) {
                TailscaleEditDialog.INBOUND_TCP -> "范围 2–65535（TCP 端口 1 为 PeerAPI 保留）。"
                TailscaleEditDialog.INBOUND_UDP -> "范围 1–65535。"
                else -> null
            },
        )
    }
}

private val PORT_SPLIT = Regex("[\\s,，、]+")

private fun parsePortList(raw: String): List<Int> =
    raw.split(PORT_SPLIT)
        .filter { it.isNotEmpty() }
        .mapNotNull { it.toIntOrNull() }
        .distinct()
        .sorted()

private fun validatePortListText(raw: String, forbidPort1: Boolean): String? {
    if (raw.isEmpty()) return null
    for (token in raw.split(PORT_SPLIT)) {
        if (token.isEmpty()) continue
        val port = token.toIntOrNull() ?: return "无效端口：$token"
        if (port !in 1..65535) return "端口必须在 1–65535 之间：$port"
        if (forbidPort1 && port == 1) return "TCP 端口 1 由 PeerAPI 保留，不能配置"
    }
    return null
}

private fun formatEpoch(ms: Long): String =
    runCatching { SimpleDateFormat("yyyy-MM-dd HH:mm", Locale.getDefault()).format(Date(ms)) }
        .getOrDefault(ms.toString())
