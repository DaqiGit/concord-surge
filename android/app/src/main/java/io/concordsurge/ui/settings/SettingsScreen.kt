package io.concordsurge.ui.settings

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.text.selection.SelectionContainer
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Scaffold
import androidx.compose.material3.SegmentedButton
import androidx.compose.material3.SegmentedButtonDefaults
import androidx.compose.material3.SingleChoiceSegmentedButtonRow
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.unit.dp
import io.concordsurge.BuildConfig
import io.concordsurge.shared.model.CoreSettings
import io.concordsurge.shared.model.DnsMode
import io.concordsurge.shared.model.Ipv6Mode
import io.concordsurge.shared.model.MemoryBudget
import io.concordsurge.ui.DetailTopBar
import io.concordsurge.ui.EmptyState
import io.concordsurge.ui.MainUiState
import io.concordsurge.ui.OptionRow
import io.concordsurge.ui.SectionCard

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
) {
    var confirmClear by remember { mutableStateOf(false) }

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
                contentPadding = PaddingValues(16.dp),
                verticalArrangement = Arrangement.spacedBy(20.dp),
            ) {
                item {
                    SectionCard(title = "内存预设") {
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
                        Row(modifier = Modifier.padding(start = 16.dp, bottom = 12.dp)) {
                            OutlinedButton(onClick = onReleaseMemory) { Text("立即释放内存") }
                        }
                    }
                }
                item {
                    SectionCard(title = "DNS 模式") {
                        OptionRow(
                            title = DnsMode.FAKE_IP.label,
                            summary = "连接更快、分流更准。应用的查询直接得到虚拟地址，DNS 页面看不到这些查询。",
                            selected = loaded.dnsMode == DnsMode.FAKE_IP,
                            enabled = enabled && loaded.yamlParseError == null,
                            onClick = { onSelectDnsMode(DnsMode.FAKE_IP) },
                        )
                        OptionRow(
                            title = DnsMode.REDIR_HOST.label,
                            summary = "返回真实地址，DNS 页面能看到完整的查询记录。首次连接要多等一次解析。",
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
                    }
                }
                item {
                    SectionCard(title = "IPv6") {
                        Ipv6Mode.entries.forEach { mode ->
                            OptionRow(
                                title = mode.label,
                                summary = mode.summary,
                                selected = settings.ipv6Mode == mode,
                                enabled = enabled,
                                onClick = { onSelectIpv6Mode(mode) },
                            )
                        }
                        Note("当前${if (state.status.ipv6) "已开启" else "已关闭"}。VPN 运行时修改会重建连接。")
                    }
                }
                item {
                    SectionCard(title = "历史记录") {
                        HistoryLimit("请求保留条数", settings.maxRequests, enabled) {
                            onSetHistoryLimits(it, settings.maxDns)
                        }
                        HistoryLimit("DNS 保留条数", settings.maxDns, enabled) {
                            onSetHistoryLimits(settings.maxRequests, it)
                        }
                        Row(
                            modifier = Modifier.padding(16.dp),
                            horizontalArrangement = Arrangement.spacedBy(12.dp),
                        ) {
                            OutlinedButton(onClick = { confirmClear = true }, enabled = enabled) { Text("清空历史") }
                            OutlinedButton(onClick = onResetTraffic, enabled = enabled) { Text("重置流量统计") }
                        }
                    }
                }
                item {
                    SectionCard(title = "开机与常驻") {
                        Note(
                            "在系统 VPN 设置中为 Concord Surge 打开「始终开启的 VPN」，系统会在开机后自动启动代理。" +
                                "如果同时打开「屏蔽未使用 VPN 的所有连接」，被分应用代理绕过的应用也会断网。",
                        )
                        Note("启动时会加载当前配置。如果它无法加载，核心会改用上次成功的配置，并在仪表盘提示。")
                        Row(modifier = Modifier.padding(start = 16.dp, bottom = 12.dp)) {
                            OutlinedButton(onClick = onOpenVpnSettings) { Text("打开系统 VPN 设置") }
                        }
                    }
                }
                item {
                    SectionCard(title = "关于") {
                        AboutRow("应用版本", BuildConfig.VERSION_NAME)
                        HorizontalDivider(color = MaterialTheme.colorScheme.outline.copy(alpha = 0.35f))
                        AboutRow("Concord Rust 核心", versionLabel(loaded.coreVersion))
                        HorizontalDivider(color = MaterialTheme.colorScheme.outline.copy(alpha = 0.35f))
                        AboutRow("许可证", "GPL-3.0-or-later")
                    }
                }
            }
        }
    }

    if (confirmClear) {
        AlertDialog(
            onDismissRequest = { confirmClear = false },
            title = { Text("清空历史记录？") },
            text = { Text("已结束的请求和 DNS 查询记录会被删除，进行中的连接不受影响。") },
            confirmButton = {
                TextButton(onClick = {
                    confirmClear = false
                    onClearHistory()
                }) { Text("清空") }
            },
            dismissButton = { TextButton(onClick = { confirmClear = false }) { Text("取消") } },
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

@OptIn(ExperimentalMaterial3Api::class)
@Composable
private fun HistoryLimit(title: String, value: Int, enabled: Boolean, onSelect: (Int) -> Unit) {
    Column(
        modifier = Modifier.padding(start = 16.dp, end = 16.dp, top = 14.dp),
        verticalArrangement = Arrangement.spacedBy(8.dp),
    ) {
        Text(title, style = MaterialTheme.typography.bodyMedium)
        SingleChoiceSegmentedButtonRow(modifier = Modifier.fillMaxWidth()) {
            val choices = CoreSettings.HISTORY_CHOICES
            choices.forEachIndexed { index, choice ->
                SegmentedButton(
                    selected = value == choice,
                    onClick = { if (value != choice) onSelect(choice) },
                    enabled = enabled,
                    shape = SegmentedButtonDefaults.itemShape(index, choices.size),
                    icon = {},
                    label = { Text(choice.toString()) },
                )
            }
        }
    }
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
