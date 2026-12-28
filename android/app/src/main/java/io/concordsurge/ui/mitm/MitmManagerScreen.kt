package io.concordsurge.ui.mitm

import android.content.Context
import android.content.Intent
import android.provider.Settings
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ColumnScope
import androidx.compose.foundation.layout.IntrinsicSize
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.outlined.Add
import androidx.compose.material.icons.outlined.DeleteOutline
import androidx.compose.material.icons.outlined.Download
import androidx.compose.material.icons.outlined.ExpandLess
import androidx.compose.material.icons.outlined.ExpandMore
import androidx.compose.material.icons.outlined.Refresh
import androidx.compose.material.icons.outlined.SearchOff
import androidx.compose.material.icons.outlined.Security
import androidx.compose.material.icons.outlined.Settings
import androidx.compose.material.icons.outlined.WarningAmber
import androidx.compose.material3.Button
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.FilledTonalButton
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Surface
import androidx.compose.material3.Switch
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateListOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import io.concordsurge.ui.ChipRow
import io.concordsurge.ui.ConcordCard
import io.concordsurge.ui.ConcordChip
import io.concordsurge.ui.ConfirmDialog
import io.concordsurge.ui.DetailTopBar
import io.concordsurge.ui.EmptyState
import io.concordsurge.ui.Formatters
import io.concordsurge.ui.ListBottomPadding
import io.concordsurge.ui.MainUiState
import io.concordsurge.ui.MemoryUsage
import io.concordsurge.ui.MiniTag
import io.concordsurge.ui.SearchField
import io.concordsurge.ui.SegmentedControl
import io.concordsurge.ui.ThinDivider
import io.concordsurge.ui.UsageBar
import io.concordsurge.ui.YamlErrorBanner
import io.concordsurge.ui.requests.MitmExchangeRowCard
import io.concordsurge.ui.theme.ConcordShapes
import kotlinx.coroutines.flow.StateFlow

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun MitmManagerScreen(
    state: MainUiState,
    memory: StateFlow<MemoryUsage>,
    onBack: () -> Unit,
    onToggleCapture: (Boolean) -> Unit,
    onSaveMitmConfig: (enable: Boolean, decryptTls: Boolean, caFingerprint: String, hostnames: List<String>) -> Unit,
    onRecheckTrust: () -> Unit,
    onGenerateCa: () -> Unit,
    onExportCa: () -> Unit,
    onSearchGlobalExchanges: (text: String, method: String?, status: String?, kind: String?, before: Long?) -> Unit,
    onOpenExchange: (Long) -> Unit,
) {
    var selectedTab by rememberSaveable { mutableIntStateOf(0) }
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
            DetailTopBar(title = "MITM 抓包与 CA 证书", onBack = onBack)
        },
    ) { padding ->
        Column(
            modifier = Modifier
                .fillMaxSize()
                .padding(padding),
        ) {
            SegmentedControl(
                options = listOf(0, 1),
                selected = selectedTab,
                label = { if (it == 0) "抓包与配置" else "HTTP 记录 ${state.mitmQueryPage.matched}" },
                modifier = Modifier.padding(start = 16.dp, end = 16.dp, bottom = 4.dp),
                onSelect = { selectedTab = it },
            )

            if (selectedTab == 0) {
                MitmConfigSubTab(
                    state = state,
                    memory = memory,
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
    memory: StateFlow<MemoryUsage>,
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
        contentPadding = PaddingValues(start = 16.dp, end = 16.dp, top = 16.dp, bottom = ListBottomPadding),
        verticalArrangement = Arrangement.spacedBy(12.dp),
    ) {
        state.mitmConfig.yamlParseError?.let { error ->
            item { YamlErrorBanner(error, onOpenEditor = null) }
        }

        // The main switch, and below it the two that mean nothing without it.
        item {
            ConcordCard {
                ToggleRow(
                    title = "启用 MITM",
                    subtitle = "总开关。拦截匹配 Hostname 的 HTTP / HTTPS 流量",
                    checked = enableDraft,
                    enabled = editable,
                    prominent = true,
                    onCheckedChange = {
                        enableDraft = it
                        onSaveMitmConfig(enableDraft, decryptDraft, effectiveFp, hostDrafts.toList())
                    },
                )
                ThinDivider()
                if (!enableDraft) {
                    Text(
                        text = "以下两项要先打开「启用 MITM」才起作用",
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                        modifier = Modifier.padding(start = 16.dp, end = 16.dp, top = 12.dp),
                    )
                }
                Row(modifier = Modifier.height(IntrinsicSize.Min).padding(start = 16.dp, top = 6.dp, bottom = 6.dp)) {
                    Box(
                        Modifier
                            .padding(vertical = 8.dp)
                            .width(2.dp)
                            .fillMaxHeight()
                            .background(
                                if (enableDraft) MaterialTheme.colorScheme.primary else MaterialTheme.colorScheme.outlineVariant,
                            ),
                    )
                    Column {
                        // One that is still on can always be switched off.
                        ToggleRow(
                            title = "解密 HTTPS",
                            subtitle = "系统信任 CA 后才生效，未信任时自动直通",
                            checked = decryptDraft,
                            enabled = editable && (enableDraft || decryptDraft),
                            dimmed = !enableDraft,
                            onCheckedChange = {
                                decryptDraft = it
                                onSaveMitmConfig(enableDraft, decryptDraft, effectiveFp, hostDrafts.toList())
                            },
                        )
                        ToggleRow(
                            title = "记录抓包内容",
                            subtitle = "立即生效，关闭后清空已抓内容并释放内存",
                            checked = state.status.mitmCapture,
                            enabled = state.ipcConnected && (enableDraft || state.status.mitmCapture),
                            dimmed = !enableDraft,
                            onCheckedChange = onToggleCapture,
                        )
                    }
                }
                ThinDivider()
                CaptureMemory(memory)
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
                    shape = ConcordShapes.tile,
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
                        // A name that was typed but not added is meant to be saved too.
                        val typed = newHostInput.trim()
                        if (typed.isNotEmpty() && typed !in hostDrafts) hostDrafts.add(typed)
                        newHostInput = ""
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
        ConfirmDialog(
            title = if (trust.caExists) "轮换 MITM 根证书？" else "生成 MITM 根证书？",
            text = if (trust.caExists) {
                "生成新 CA 后将覆盖旧证书，之前安装的旧 CA 将立即失效，需要在系统安全设置中重新安装并信任新证书。"
            } else {
                "将在 Concord 数据目录生成专属 RSA-2048 根证书（有效期 10 年）。"
            },
            confirm = if (trust.caExists) "轮换" else "生成",
            destructive = trust.caExists,
            onDismiss = { showRotateDialog = false },
            onConfirm = onGenerateCa,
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
                .padding(start = 16.dp, end = 4.dp, top = 8.dp),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(8.dp),
        ) {
            SearchField(
                query = state.mitmSearchText,
                placeholder = "搜索 URL、类型或应用",
                modifier = Modifier.weight(1f),
                onChange = { text ->
                    onSearch(text, state.mitmSearchMethod, state.mitmSearchStatus, state.mitmSearchKind, null)
                },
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
        ChipRow {
            statuses.forEach { st ->
                ConcordChip(st, state.mitmSearchStatus == st) {
                        val next = if (state.mitmSearchStatus == st) null else st
                        onSearch(state.mitmSearchText, state.mitmSearchMethod, next, state.mitmSearchKind, null)
                }
            }
            methods.forEach { m ->
                ConcordChip(m, state.mitmSearchMethod == m) {
                        val next = if (state.mitmSearchMethod == m) null else m
                        onSearch(state.mitmSearchText, next, state.mitmSearchStatus, state.mitmSearchKind, null)
                }
            }
            kinds.forEach { k ->
                ConcordChip(k, state.mitmSearchKind == k) {
                        val next = if (state.mitmSearchKind == k) null else k
                        onSearch(state.mitmSearchText, state.mitmSearchMethod, state.mitmSearchStatus, next, null)
                }
            }
        }

        Text(
            text = "已捕获 ${state.mitmQueryPage.held} 条 · 命中 ${state.mitmQueryPage.matched} 条 · 抓包状态：${if (state.mitmQueryPage.capturing) "开启" else "关闭"}",
            style = MaterialTheme.typography.labelSmall,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
            modifier = Modifier.padding(horizontal = 16.dp, vertical = 4.dp),
        )

        if (state.mitmGlobalExchanges.isEmpty()) {
            val filtered = state.mitmSearchText.isNotBlank() || state.mitmSearchMethod != null ||
                state.mitmSearchStatus != null || state.mitmSearchKind != null
            if (filtered) {
                EmptyState(
                    title = "没有匹配的抓包记录",
                    summary = "换一个搜索词或筛选条件",
                    icon = Icons.Outlined.SearchOff,
                    action = {
                        FilledTonalButton(onClick = { onSearch("", null, null, null, null) }) { Text("清除筛选") }
                    },
                )
            } else {
                EmptyState(
                    title = "暂无 HTTP 抓包记录",
                    summary = "在「抓包与配置」启用 MITM、打开记录并添加目标域名，产生请求后点刷新",
                    icon = Icons.Outlined.Security,
                )
            }
        } else {
            LazyColumn(
                modifier = Modifier.fillMaxSize(),
                contentPadding = PaddingValues(start = 16.dp, end = 16.dp, top = 8.dp, bottom = ListBottomPadding),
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
                            Text("加载更多")
                        }
                    }
                }
            }
        }
    }
}

@Composable
private fun CaptureMemory(flow: StateFlow<MemoryUsage>) {
    val core = flow.collectAsStateWithLifecycle().value.core
    Column(modifier = Modifier.padding(16.dp), verticalArrangement = Arrangement.spacedBy(10.dp)) {
        BudgetUsageBar(
            label = "请求记录占用",
            used = core.mitmCaptureBytes ?: 0L,
            limit = core.mitmCaptureLimitBytes ?: 8_388_608L,
        )
        BudgetUsageBar(
            label = "正文占用",
            used = core.mitmBodyPoolBytes ?: 0L,
            limit = core.mitmBodyPoolLimitBytes ?: 8_388_608L,
        )
    }
}

@Composable
private fun ToggleRow(
    title: String,
    subtitle: String,
    checked: Boolean,
    enabled: Boolean = true,
    prominent: Boolean = false,
    dimmed: Boolean = false,
    onCheckedChange: (Boolean) -> Unit,
) {
    Row(
        modifier = Modifier.fillMaxWidth().padding(horizontal = 16.dp, vertical = if (prominent) 12.dp else 6.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Column(modifier = Modifier.weight(1f)) {
            Text(
                text = title,
                style = if (prominent) MaterialTheme.typography.titleMedium else MaterialTheme.typography.bodyLarge,
                fontWeight = if (prominent) FontWeight.SemiBold else FontWeight.Normal,
                color = if (dimmed) MaterialTheme.colorScheme.onSurfaceVariant else MaterialTheme.colorScheme.onSurface,
            )
            Text(
                text = subtitle,
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
            )
        }
        Spacer(Modifier.width(12.dp))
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
        UsageBar(progress)
    }
}

@Composable
private fun MitmCard(content: @Composable ColumnScope.() -> Unit) {
    ConcordCard { Column(modifier = Modifier.padding(16.dp), content = content) }
}

private fun openSecuritySettings(context: Context) {
    val securityIntent = Intent(Settings.ACTION_SECURITY_SETTINGS).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
    val fallbackIntent = Intent(Settings.ACTION_SETTINGS).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
    runCatching { context.startActivity(securityIntent) }
        .onFailure { runCatching { context.startActivity(fallbackIntent) } }
}
