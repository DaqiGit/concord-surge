package io.concordsurge.ui.mitm

import android.content.Context
import android.content.Intent
import android.provider.Settings
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.clickable
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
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
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.outlined.ArrowBack
import androidx.compose.material.icons.outlined.Add
import androidx.compose.material.icons.outlined.DeleteOutline
import androidx.compose.material.icons.outlined.Download
import androidx.compose.material.icons.outlined.ExpandLess
import androidx.compose.material.icons.outlined.ExpandMore
import androidx.compose.material.icons.outlined.Refresh
import androidx.compose.material.icons.outlined.Search
import androidx.compose.material.icons.outlined.Security
import androidx.compose.material.icons.outlined.Settings
import androidx.compose.material.icons.outlined.WarningAmber
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.Card
import androidx.compose.material3.CardDefaults
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.FilledTonalButton
import androidx.compose.material3.FilterChip
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Surface
import androidx.compose.material3.Switch
import androidx.compose.material3.Tab
import androidx.compose.material3.TabRow
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.TopAppBar
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateListOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import io.concordsurge.ui.Formatters
import io.concordsurge.ui.MainUiState
import io.concordsurge.ui.YamlErrorBanner
import io.concordsurge.ui.requests.MiniTag
import io.concordsurge.ui.requests.MitmExchangeRowCard

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun MitmManagerScreen(
    state: MainUiState,
    onBack: () -> Unit,
    onToggleCapture: (Boolean) -> Unit,
    onSaveMitmConfig: (enable: Boolean, decryptTls: Boolean, caFingerprint: String, hostnames: List<String>) -> Unit,
    onRecheckTrust: () -> Unit,
    onGenerateCa: () -> Unit,
    onExportCa: () -> Unit,
    onSearchGlobalExchanges: (text: String, method: String?, status: String?, kind: String?, before: Long?) -> Unit,
    onOpenExchange: (Long) -> Unit,
) {
    var selectedTab by remember { mutableIntStateOf(0) }
    val context = LocalContext.current

    LaunchedEffect(selectedTab) {
        if (selectedTab == 1) {
            onSearchGlobalExchanges(
                state.mitmSearchText,
                state.mitmSearchMethod,
                state.mitmSearchStatus,
                state.mitmSearchKind,
                null,
            )
        }
    }

    Scaffold(
        topBar = {
            TopAppBar(
                title = { Text("MITM 抓包与 CA 证书", fontWeight = FontWeight.SemiBold) },
                navigationIcon = {
                    IconButton(onClick = onBack) {
                        Icon(Icons.AutoMirrored.Outlined.ArrowBack, "返回")
                    }
                },
            )
        },
    ) { padding ->
        Column(
            modifier = Modifier
                .fillMaxSize()
                .padding(padding),
        ) {
            TabRow(selectedTabIndex = selectedTab) {
                Tab(
                    selected = selectedTab == 0,
                    onClick = { selectedTab = 0 },
                    text = { Text("抓包与配置") },
                )
                Tab(
                    selected = selectedTab == 1,
                    onClick = { selectedTab = 1 },
                    text = { Text("全局 HTTP 抓包 (${state.mitmQueryPage.matched})") },
                )
            }

            if (selectedTab == 0) {
                MitmConfigSubTab(
                    state = state,
                    context = context,
                    onToggleCapture = onToggleCapture,
                    onSaveMitmConfig = onSaveMitmConfig,
                    onRecheckTrust = onRecheckTrust,
                    onGenerateCa = onGenerateCa,
                    onExportCa = onExportCa,
                )
            } else {
                MitmGlobalCaptureSubTab(
                    state = state,
                    onSearch = onSearchGlobalExchanges,
                    onOpenExchange = onOpenExchange,
                )
            }
        }
    }
}

@Composable
private fun MitmConfigSubTab(
    state: MainUiState,
    context: Context,
    onToggleCapture: (Boolean) -> Unit,
    onSaveMitmConfig: (enable: Boolean, decryptTls: Boolean, caFingerprint: String, hostnames: List<String>) -> Unit,
    onRecheckTrust: () -> Unit,
    onGenerateCa: () -> Unit,
    onExportCa: () -> Unit,
) {
    var showRotateDialog by remember { mutableStateOf(false) }
    var showGuideSteps by remember { mutableStateOf(false) }

    var enableDraft by remember(state.mitmConfig) { mutableStateOf(state.mitmConfig.enable) }
    var decryptDraft by remember(state.mitmConfig) { mutableStateOf(state.mitmConfig.decryptTls) }
    val hostDrafts = remember(state.mitmConfig) {
        mutableStateListOf<String>().apply { addAll(state.mitmConfig.hostnames) }
    }
    val editable = state.mitmConfig.yamlParseError == null
    var newHostInput by remember { mutableStateOf("") }

    val trust = state.mitmTrust
    val effectiveFp = trust.fingerprint.orEmpty().ifBlank { state.mitmConfig.caFingerprint }

    LazyColumn(
        modifier = Modifier.fillMaxSize(),
        contentPadding = PaddingValues(16.dp),
        verticalArrangement = Arrangement.spacedBy(12.dp),
    ) {
        state.mitmConfig.yamlParseError?.let { error ->
            item { YamlErrorBanner(error, onOpenEditor = null) }
        }

        // 1. Master Controls + Memory Pool Progress Bars
        item {
            MitmCard {
                Text("抓包开关", style = MaterialTheme.typography.titleSmall, fontWeight = FontWeight.SemiBold)
                Spacer(Modifier.height(10.dp))

                ToggleRow(
                    title = "记录抓包内容",
                    subtitle = "立即生效，关闭后清空已抓内容并释放内存",
                    checked = state.status.mitmCapture,
                    onCheckedChange = onToggleCapture,
                )
                ToggleRow(
                    title = "启用 MITM",
                    subtitle = "拦截匹配 hostname 的 HTTP/HTTPS 流量",
                    checked = enableDraft,
                    enabled = editable,
                    onCheckedChange = {
                        enableDraft = it
                        onSaveMitmConfig(enableDraft, decryptDraft, effectiveFp, hostDrafts.toList())
                    },
                )
                ToggleRow(
                    title = "解密 HTTPS",
                    subtitle = "仅当系统已信任 CA 时生效，未信任时自动直通保护连接",
                    checked = decryptDraft,
                    enabled = editable,
                    onCheckedChange = {
                        decryptDraft = it
                        onSaveMitmConfig(enableDraft, decryptDraft, effectiveFp, hostDrafts.toList())
                    },
                )

                Spacer(Modifier.height(10.dp))
                BudgetUsageBar(
                    label = "请求记录占用",
                    used = state.memory.mitmCaptureBytes ?: 0L,
                    limit = state.memory.mitmCaptureLimitBytes ?: 8_388_608L,
                )
                Spacer(Modifier.height(8.dp))
                BudgetUsageBar(
                    label = "正文占用",
                    used = state.memory.mitmBodyPoolBytes ?: 0L,
                    limit = state.memory.mitmBodyPoolLimitBytes ?: 8_388_608L,
                )
            }
        }

        // 2. Non-Root Android CA Certificate & Installation Guide Card
        item {
            MitmCard {
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.SpaceBetween,
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    Row(verticalAlignment = Alignment.CenterVertically) {
                        Icon(Icons.Outlined.Security, null, Modifier.size(18.dp), tint = MaterialTheme.colorScheme.primary)
                        Spacer(Modifier.width(6.dp))
                        Text("MITM 根证书 (CA)", style = MaterialTheme.typography.titleSmall, fontWeight = FontWeight.SemiBold)
                    }
                    val badgeColor = when {
                        !trust.caExists -> MaterialTheme.colorScheme.onSurfaceVariant
                        trust.trusted -> MaterialTheme.colorScheme.secondary
                        else -> MaterialTheme.colorScheme.tertiary
                    }
                    MiniTag(
                        text = when {
                            !trust.caExists -> "未生成"
                            trust.trusted -> "已信任"
                            else -> "未信任"
                        },
                        color = badgeColor,
                    )
                }

                Spacer(Modifier.height(8.dp))
                // Prominent Android 7+ non-root expectation banner
                Surface(
                    shape = RoundedCornerShape(10.dp),
                    color = MaterialTheme.colorScheme.tertiary.copy(alpha = 0.14f),
                    border = BorderStroke(1.dp, MaterialTheme.colorScheme.tertiary.copy(alpha = 0.4f)),
                ) {
                    Row(modifier = Modifier.padding(10.dp), verticalAlignment = Alignment.Top) {
                        Icon(
                            imageVector = Icons.Outlined.WarningAmber,
                            contentDescription = null,
                            tint = MaterialTheme.colorScheme.tertiary,
                            modifier = Modifier.size(16.dp),
                        )
                        Spacer(Modifier.width(8.dp))
                        Text(
                            text = "Android 7+ 非 Root 下，多数第三方 App 默认不信任用户级 CA，MITM 主要对浏览器及信任用户证书的 App 生效；如需全量解密第三方 App 需 Root 移入系统证书。",
                            style = MaterialTheme.typography.labelSmall,
                            color = MaterialTheme.colorScheme.onSurface,
                        )
                    }
                }

                Spacer(Modifier.height(10.dp))
                if (trust.caExists) {
                    Text(
                        text = "主题：${trust.subject ?: "Concord CA"}",
                        style = MaterialTheme.typography.bodySmall,
                        fontWeight = FontWeight.Medium,
                    )
                    Text(
                        text = "SHA-256：${trust.fingerprint.orEmpty()}",
                        style = MaterialTheme.typography.labelSmall,
                        fontFamily = FontFamily.Monospace,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                    if (!trust.notAfter.isNullOrBlank()) {
                        Text(
                            text = "有效期至：${trust.notAfter}",
                            style = MaterialTheme.typography.labelSmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                        )
                    }
                } else {
                    Text(
                        text = "尚未生成 MITM CA 证书，请先点击下方按钮生成。",
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                }

                Spacer(Modifier.height(10.dp))
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.spacedBy(8.dp),
                ) {
                    FilledTonalButton(
                        onClick = { showRotateDialog = true },
                        modifier = Modifier.weight(1f),
                        contentPadding = PaddingValues(horizontal = 8.dp, vertical = 8.dp),
                    ) {
                        Text(if (trust.caExists) "轮换 CA" else "生成 CA", style = MaterialTheme.typography.labelMedium)
                    }
                    OutlinedButton(
                        onClick = onExportCa,
                        enabled = trust.caExists,
                        modifier = Modifier.weight(1f),
                        contentPadding = PaddingValues(horizontal = 8.dp, vertical = 8.dp),
                    ) {
                        Icon(Icons.Outlined.Download, null, Modifier.size(15.dp))
                        Spacer(Modifier.width(4.dp))
                        Text("导出 .crt", style = MaterialTheme.typography.labelMedium)
                    }
                }
                Spacer(Modifier.height(6.dp))
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.spacedBy(8.dp),
                ) {
                    OutlinedButton(
                        onClick = { openSecuritySettings(context) },
                        modifier = Modifier.weight(1f),
                        contentPadding = PaddingValues(horizontal = 8.dp, vertical = 8.dp),
                    ) {
                        Icon(Icons.Outlined.Settings, null, Modifier.size(15.dp))
                        Spacer(Modifier.width(4.dp))
                        Text("系统安全设置", style = MaterialTheme.typography.labelMedium)
                    }
                    OutlinedButton(
                        onClick = onRecheckTrust,
                        modifier = Modifier.weight(1f),
                        contentPadding = PaddingValues(horizontal = 8.dp, vertical = 8.dp),
                    ) {
                        Icon(Icons.Outlined.Refresh, null, Modifier.size(15.dp))
                        Spacer(Modifier.width(4.dp))
                        Text("重新检测信任", style = MaterialTheme.typography.labelMedium)
                    }
                }

                Spacer(Modifier.height(8.dp))
                Row(
                    modifier = Modifier
                        .fillMaxWidth()
                        .clickable { showGuideSteps = !showGuideSteps }
                        .padding(vertical = 4.dp),
                    horizontalArrangement = Arrangement.SpaceBetween,
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    Text(
                        text = "查看 3 步安装指引（小米 / 原生 / 三星 & OPPO）",
                        style = MaterialTheme.typography.labelMedium,
                        color = MaterialTheme.colorScheme.primary,
                    )
                    Icon(
                        imageVector = if (showGuideSteps) Icons.Outlined.ExpandLess else Icons.Outlined.ExpandMore,
                        contentDescription = null,
                        tint = MaterialTheme.colorScheme.primary,
                        modifier = Modifier.size(18.dp),
                    )
                }
                if (showGuideSteps) {
                    Spacer(Modifier.height(4.dp))
                    Text(
                        text = """
                        1. 点击「导出 .crt」将证书保存至 Downloads/ConcordSurge-CA.crt。
                        2. 点击「系统安全设置」进入加密与凭据 -> 安装证书 -> CA 证书：
                           • 小米 HyperOS / MIUI：更多安全设置 → 加密与凭据 → 安装证书 → CA 证书 → 仍然安装
                           • 原生 Android / Pixel：安全与隐私 → 更多安全设置 → 加密与凭据 → 安装证书 → CA 证书
                           • 三星 / OPPO：安全与隐私 → 其他安全设置 → 从设备存储空间安装 → CA 证书
                        3. 返回本页点击「重新检测信任」，状态变为「已信任」即可开启 HTTPS 解密。
                        """.trimIndent(),
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                }
            }
        }

        // 3. Visual MITM Hostname List Editor
        item {
            MitmCard {
                Text("MITM Hostname 列表", style = MaterialTheme.typography.titleSmall, fontWeight = FontWeight.SemiBold)
                Text(
                    text = "支持通配符（如 *.example.com）与排除项（如 -api.apple.com）",
                    style = MaterialTheme.typography.labelSmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
                Spacer(Modifier.height(8.dp))
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(8.dp),
                ) {
                    OutlinedTextField(
                        value = newHostInput,
                        onValueChange = { newHostInput = it },
                        placeholder = { Text("*.example.com 或 -skip.com") },
                        singleLine = true,
                        textStyle = MaterialTheme.typography.bodySmall,
                        modifier = Modifier.weight(1f),
                    )
                    FilledTonalButton(
                        onClick = {
                            val clean = newHostInput.trim()
                            if (clean.isNotEmpty() && clean !in hostDrafts) {
                                hostDrafts.add(clean)
                                newHostInput = ""
                            }
                        },
                        contentPadding = PaddingValues(horizontal = 10.dp, vertical = 10.dp),
                    ) {
                        Icon(Icons.Outlined.Add, "添加", Modifier.size(18.dp))
                    }
                }
                Spacer(Modifier.height(8.dp))
                if (hostDrafts.isEmpty()) {
                    Text(
                        text = "当前未配置任何 MITM 域名。",
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                } else {
                    Column(verticalArrangement = Arrangement.spacedBy(4.dp)) {
                        hostDrafts.forEach { host ->
                            Row(
                                modifier = Modifier.fillMaxWidth(),
                                horizontalArrangement = Arrangement.SpaceBetween,
                                verticalAlignment = Alignment.CenterVertically,
                            ) {
                                Text(
                                    text = host,
                                    style = MaterialTheme.typography.bodySmall,
                                    fontFamily = FontFamily.Monospace,
                                    color = if (host.startsWith("-")) MaterialTheme.colorScheme.tertiary else MaterialTheme.colorScheme.onSurface,
                                    modifier = Modifier.weight(1f),
                                )
                                IconButton(
                                    onClick = { hostDrafts.remove(host) },
                                    modifier = Modifier.size(30.dp),
                                ) {
                                    Icon(Icons.Outlined.DeleteOutline, "删除", Modifier.size(16.dp))
                                }
                            }
                        }
                    }
                }
                Spacer(Modifier.height(10.dp))
                Button(
                    onClick = {
                        onSaveMitmConfig(enableDraft, decryptDraft, effectiveFp, hostDrafts.toList())
                    },
                    enabled = editable,
                    modifier = Modifier.fillMaxWidth(),
                ) {
                    Text("保存并生效")
                }
            }
        }
    }

    if (showRotateDialog) {
        AlertDialog(
            onDismissRequest = { showRotateDialog = false },
            title = { Text(if (trust.caExists) "轮换 MITM 根证书？" else "生成 MITM 根证书？") },
            text = {
                Text(
                    if (trust.caExists) {
                        "生成新 CA 后将覆盖旧证书，之前安装的旧 CA 将立即失效，需要在系统安全设置中重新安装并信任新证书。"
                    } else {
                        "将在 Concord 数据目录生成专属 RSA-2048 根证书（有效期 10 年）。"
                    },
                )
            },
            confirmButton = {
                Button(onClick = {
                    showRotateDialog = false
                    onGenerateCa()
                }) {
                    Text("确认")
                }
            },
            dismissButton = {
                TextButton(onClick = { showRotateDialog = false }) { Text("取消") }
            },
        )
    }
}

@Composable
private fun MitmGlobalCaptureSubTab(
    state: MainUiState,
    onSearch: (text: String, method: String?, status: String?, kind: String?, before: Long?) -> Unit,
    onOpenExchange: (Long) -> Unit,
) {
    val methods = listOf("GET", "POST", "PUT", "DELETE")
    val statuses = listOf("2xx", "3xx", "4xx", "5xx", "failed")
    val kinds = listOf("json", "html", "image", "text")

    Column(modifier = Modifier.fillMaxSize()) {
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .padding(horizontal = 12.dp, vertical = 8.dp),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(8.dp),
        ) {
            OutlinedTextField(
                value = state.mitmSearchText,
                onValueChange = { text ->
                    onSearch(text, state.mitmSearchMethod, state.mitmSearchStatus, state.mitmSearchKind, null)
                },
                placeholder = { Text("搜索 URL / Host / Content-Type / App") },
                leadingIcon = { Icon(Icons.Outlined.Search, null, Modifier.size(18.dp)) },
                singleLine = true,
                textStyle = MaterialTheme.typography.bodySmall,
                modifier = Modifier.weight(1f),
            )
            IconButton(
                onClick = {
                    onSearch(
                        state.mitmSearchText,
                        state.mitmSearchMethod,
                        state.mitmSearchStatus,
                        state.mitmSearchKind,
                        null,
                    )
                },
            ) {
                Icon(Icons.Outlined.Refresh, "刷新")
            }
        }

        // Method + Status + Kind filter chips
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .horizontalScroll(rememberScrollState())
                .padding(horizontal = 12.dp),
            horizontalArrangement = Arrangement.spacedBy(6.dp),
        ) {
            statuses.forEach { st ->
                FilterChip(
                    selected = state.mitmSearchStatus == st,
                    onClick = {
                        val next = if (state.mitmSearchStatus == st) null else st
                        onSearch(state.mitmSearchText, state.mitmSearchMethod, next, state.mitmSearchKind, null)
                    },
                    label = { Text(st, style = MaterialTheme.typography.labelSmall) },
                )
            }
            methods.forEach { m ->
                FilterChip(
                    selected = state.mitmSearchMethod == m,
                    onClick = {
                        val next = if (state.mitmSearchMethod == m) null else m
                        onSearch(state.mitmSearchText, next, state.mitmSearchStatus, state.mitmSearchKind, null)
                    },
                    label = { Text(m, style = MaterialTheme.typography.labelSmall) },
                )
            }
            kinds.forEach { k ->
                FilterChip(
                    selected = state.mitmSearchKind == k,
                    onClick = {
                        val next = if (state.mitmSearchKind == k) null else k
                        onSearch(state.mitmSearchText, state.mitmSearchMethod, state.mitmSearchStatus, next, null)
                    },
                    label = { Text(k, style = MaterialTheme.typography.labelSmall) },
                )
            }
        }

        Text(
            text = "已捕获 ${state.mitmQueryPage.held} 条 · 命中 ${state.mitmQueryPage.matched} 条 · 抓包状态：${if (state.mitmQueryPage.capturing) "开启" else "关闭"}",
            style = MaterialTheme.typography.labelSmall,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
            modifier = Modifier.padding(horizontal = 14.dp, vertical = 4.dp),
        )

        if (state.mitmGlobalExchanges.isEmpty()) {
            Column(
                modifier = Modifier
                    .fillMaxSize()
                    .padding(32.dp),
                horizontalAlignment = Alignment.CenterHorizontally,
                verticalArrangement = Arrangement.Center,
            ) {
                Text("暂无全局 HTTP 抓包记录", style = MaterialTheme.typography.titleMedium, fontWeight = FontWeight.SemiBold)
                Spacer(Modifier.height(6.dp))
                Text(
                    text = "请在「抓包与配置」开启 MITM 抓包并配置目标域名，触发请求后点击刷新即可查看。",
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
            }
        } else {
            LazyColumn(
                modifier = Modifier.fillMaxSize(),
                contentPadding = PaddingValues(12.dp),
                verticalArrangement = Arrangement.spacedBy(8.dp),
            ) {
                items(state.mitmGlobalExchanges, key = { it.id }) { ex ->
                    MitmExchangeRowCard(exchange = ex, onClick = { onOpenExchange(ex.id) })
                }
                val nextCursor = state.mitmQueryPage.nextBefore
                if (nextCursor != null) {
                    item {
                        OutlinedButton(
                            onClick = {
                                onSearch(
                                    state.mitmSearchText,
                                    state.mitmSearchMethod,
                                    state.mitmSearchStatus,
                                    state.mitmSearchKind,
                                    nextCursor,
                                )
                            },
                            modifier = Modifier.fillMaxWidth(),
                        ) {
                            Text("加载更多 (游标 #$nextCursor)")
                        }
                    }
                }
            }
        }
    }
}

@Composable
private fun ToggleRow(
    title: String,
    subtitle: String,
    checked: Boolean,
    enabled: Boolean = true,
    onCheckedChange: (Boolean) -> Unit,
) {
    Row(
        modifier = Modifier
            .fillMaxWidth()
            .padding(vertical = 4.dp),
        horizontalArrangement = Arrangement.SpaceBetween,
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Column(modifier = Modifier.weight(1f)) {
            Text(title, style = MaterialTheme.typography.bodyMedium, fontWeight = FontWeight.Medium)
            Text(
                text = subtitle,
                style = MaterialTheme.typography.labelSmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
                maxLines = 2,
                overflow = TextOverflow.Ellipsis,
            )
        }
        Spacer(Modifier.width(8.dp))
        Switch(checked = checked, onCheckedChange = onCheckedChange, enabled = enabled)
    }
}

@Composable
private fun BudgetUsageBar(
    label: String,
    used: Long,
    limit: Long,
) {
    val safeLimit = limit.coerceAtLeast(1L)
    val progress = (used.toFloat() / safeLimit.toFloat()).coerceIn(0f, 1f)
    Column {
        Row(
            modifier = Modifier.fillMaxWidth(),
            horizontalArrangement = Arrangement.SpaceBetween,
        ) {
            Text(label, style = MaterialTheme.typography.labelSmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
            Text(
                text = "${Formatters.formatBytes(used)} / ${Formatters.formatBytes(limit)}",
                style = MaterialTheme.typography.labelSmall,
                fontFamily = FontFamily.Monospace,
            )
        }
        Spacer(Modifier.height(4.dp))
        LinearProgressIndicator(
            progress = { progress },
            modifier = Modifier
                .fillMaxWidth()
                .height(6.dp),
        )
    }
}

@Composable
private fun MitmCard(content: @Composable () -> Unit) {
    Card(
        shape = RoundedCornerShape(14.dp),
        colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surfaceContainer),
        border = BorderStroke(1.dp, MaterialTheme.colorScheme.outline.copy(alpha = 0.35f)),
    ) {
        Column(modifier = Modifier.padding(14.dp)) {
            content()
        }
    }
}

private fun openSecuritySettings(context: Context) {
    val securityIntent = Intent(Settings.ACTION_SECURITY_SETTINGS).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
    val fallbackIntent = Intent(Settings.ACTION_SETTINGS).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
    runCatching { context.startActivity(securityIntent) }
        .onFailure { runCatching { context.startActivity(fallbackIntent) } }
}
