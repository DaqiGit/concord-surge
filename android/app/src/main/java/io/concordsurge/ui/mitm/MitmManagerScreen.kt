package io.concordsurge.ui.mitm

import android.content.Context
import android.content.Intent
import android.provider.Settings
import androidx.activity.compose.BackHandler
import androidx.compose.animation.AnimatedContent
import androidx.compose.animation.AnimatedVisibility
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.WindowInsetsSides
import androidx.compose.foundation.layout.asPaddingValues
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.navigationBars
import androidx.compose.foundation.layout.only
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.safeDrawing
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.statusBarsPadding
import androidx.compose.foundation.layout.systemBars
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.windowInsetsPadding
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.selection.toggleable
import androidx.compose.foundation.text.BasicTextField
import androidx.compose.foundation.text.KeyboardActions
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.outlined.AddCircle
import androidx.compose.material.icons.outlined.ContentCopy
import androidx.compose.material.icons.outlined.ExpandLess
import androidx.compose.material.icons.outlined.ExpandMore
import androidx.compose.material.icons.outlined.GppBad
import androidx.compose.material.icons.outlined.GppMaybe
import androidx.compose.material.icons.outlined.IosShare
import androidx.compose.material.icons.outlined.MoreVert
import androidx.compose.material.icons.outlined.Refresh
import androidx.compose.material.icons.outlined.RemoveCircle
import androidx.compose.material.icons.outlined.SearchOff
import androidx.compose.material.icons.outlined.Security
import androidx.compose.material.icons.outlined.Verified
import androidx.compose.material.icons.rounded.Check
import androidx.compose.material.icons.rounded.Close
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateListOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.produceState
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.runtime.snapshots.SnapshotStateList
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.SolidColor
import androidx.compose.ui.platform.LocalClipboardManager
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalHapticFeedback
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.text.AnnotatedString
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import io.concordsurge.shared.model.MitmTrustStatus
import io.concordsurge.ui.ChipRow
import io.concordsurge.ui.ConcordDialog
import io.concordsurge.ui.ConcordMenu
import io.concordsurge.ui.ConfirmDialog
import io.concordsurge.ui.DiscardChangesDialog
import io.concordsurge.ui.EmptyState
import io.concordsurge.ui.Formatters
import io.concordsurge.ui.ListBottomPadding
import io.concordsurge.ui.MainUiState
import io.concordsurge.ui.MemoryUsage
import io.concordsurge.ui.MiniTag
import io.concordsurge.ui.MonoText
import io.concordsurge.ui.SurgeCircleButton
import io.concordsurge.ui.SurgeFilterPill
import io.concordsurge.ui.SurgeGroupedRow
import io.concordsurge.ui.SurgeIconTile
import io.concordsurge.ui.SurgeInsetGroup
import io.concordsurge.ui.SurgePillButton
import io.concordsurge.ui.SurgeSearchBar
import io.concordsurge.ui.SurgeSecondaryPage
import io.concordsurge.ui.SurgeSwitch
import io.concordsurge.ui.SurgeTextField
import io.concordsurge.ui.ThinDivider
import io.concordsurge.ui.UsageBar
import io.concordsurge.ui.YamlErrorBanner
import io.concordsurge.ui.requests.MitmExchangeRowCard
import io.concordsurge.ui.surgeHeaderScrim
import io.concordsurge.ui.theme.ConcordShapes
import io.concordsurge.ui.theme.LocalReducedMotion
import io.concordsurge.ui.theme.LockSlash
import io.concordsurge.ui.theme.SurgeAlpha
import io.concordsurge.ui.theme.SurgeHaptics.tick
import io.concordsurge.ui.theme.SurgeMotion
import io.concordsurge.ui.theme.surgeCardMaterial
import io.concordsurge.ui.theme.telemetryColors
import java.security.cert.CertificateFactory
import java.security.interfaces.ECPublicKey
import java.security.interfaces.RSAPublicKey
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.withContext

@Composable
fun MitmManagerScreen(
    state: MainUiState,
    memory: StateFlow<MemoryUsage>,
    onBack: () -> Unit,
    onToggleCapture: (Boolean) -> Unit,
    onSaveMitmConfig: (enable: Boolean, decryptTls: Boolean, caFingerprint: String, hostnames: List<String>) -> Unit,
    onToggleH2: (Boolean) -> Unit = {},
    onOpenRewrites: () -> Unit = {},
    onOpenNetworkScripts: () -> Unit = {},
    onExportFilteredHar: () -> Unit = {},
    onRecheckTrust: () -> Unit,
    onGenerateCa: () -> Unit,
    onExportCa: () -> Unit,
    onSearchGlobalExchanges: (
        text: String,
        method: String?,
        status: String?,
        kind: String?,
        host: String?,
        app: String?,
        rewritten: Boolean?,
        slowMs: Long?,
        before: Long?,
    ) -> Unit,
    onOpenExchange: (Long) -> Unit,
) {
    var showSessions by rememberSaveable { mutableStateOf(false) }
    var sessionMenuOpen by remember { mutableStateOf(false) }
    val reducedMotion = LocalReducedMotion.current
    // Also on entering, for the number of sessions in the list.
    LaunchedEffect(showSessions) {
        onSearchGlobalExchanges(
            state.mitmSearchText,
            state.mitmSearchMethod,
            state.mitmSearchStatus,
            state.mitmSearchKind,
            state.mitmSearchHost,
            state.mitmSearchApp,
            state.mitmSearchRewritten,
            state.mitmSearchSlowMs,
            null,
        )
    }

    // Kept here, so that a look at the sessions does not drop host names that are not saved yet.
    val hostDrafts = remember(state.mitmConfig) {
        mutableStateListOf<String>().apply { addAll(state.mitmConfig.hostnames) }
    }
    var newHostInput by remember { mutableStateOf("") }

    if (showSessions) {
        BackHandler { showSessions = false }
    }

    AnimatedContent(
        targetState = showSessions,
        transitionSpec = { SurgeMotion.pushPopTransition(push = targetState, reducedMotion = reducedMotion) },
        label = "mitmSubPage",
    ) { inSessions ->
        if (inSessions) {
            SurgeSecondaryPage(
                title = "HTTP 会话",
                subtitle = "已捕获 ${state.mitmQueryPage.held} 条 · 命中 ${state.mitmQueryPage.matched} 条",
                onBack = { showSessions = false },
                actions = {
                    SurgeCircleButton(
                        icon = Icons.Outlined.Refresh,
                        contentDescription = "刷新",
                        onClick = {
                            onSearchGlobalExchanges(
                                state.mitmSearchText,
                                state.mitmSearchMethod,
                                state.mitmSearchStatus,
                                state.mitmSearchKind,
                                state.mitmSearchHost,
                                state.mitmSearchApp,
                                state.mitmSearchRewritten,
                                state.mitmSearchSlowMs,
                                null,
                            )
                        },
                    )
                    Box {
                        SurgeCircleButton(
                            icon = Icons.Outlined.MoreVert,
                            contentDescription = "更多操作",
                            onClick = { sessionMenuOpen = true },
                        )
                        ConcordMenu(
                            expanded = sessionMenuOpen,
                            onDismissRequest = { sessionMenuOpen = false },
                        ) {
                            DropdownMenuItem(
                                text = {
                                    Text(
                                        when {
                                            state.mitmHarExporting -> "正在导出 HAR…"
                                            state.mitmSearchLoading -> "正在更新筛选结果…"
                                            state.mitmSearchError != null -> "筛选查询失败，请重试后再导出"
                                            else -> "导出筛选结果为 HAR（最多 50 条 / 16 MiB）"
                                        },
                                    )
                                },
                                leadingIcon = { Icon(Icons.Outlined.IosShare, contentDescription = null) },
                                enabled = state.canExportFilteredMitmHar,
                                onClick = {
                                    sessionMenuOpen = false
                                    onExportFilteredHar()
                                },
                            )
                        }
                    }
                },
            ) { padding ->
                Box(Modifier.fillMaxSize().padding(padding)) {
                    MitmGlobalCaptureSubTab(
                        state = state,
                        onSearch = onSearchGlobalExchanges,
                        onOpenExchange = onOpenExchange,
                    )
                }
            }
        } else {
            MitmConfigPage(
                state = state,
                memory = memory,
                hostDrafts = hostDrafts,
                newHostInput = newHostInput,
                onNewHostInputChange = { newHostInput = it },
                onBack = onBack,
                onToggleCapture = onToggleCapture,
                onToggleH2 = onToggleH2,
                onSaveMitmConfig = onSaveMitmConfig,
                onRecheckTrust = onRecheckTrust,
                onGenerateCa = onGenerateCa,
                onExportCa = onExportCa,
                onOpenSessions = { showSessions = true },
                onOpenRewrites = onOpenRewrites,
                onOpenNetworkScripts = onOpenNetworkScripts,
            )
        }
    }
}

@Composable
private fun MitmConfigPage(
    state: MainUiState,
    memory: StateFlow<MemoryUsage>,
    hostDrafts: SnapshotStateList<String>,
    newHostInput: String,
    onNewHostInputChange: (String) -> Unit,
    onBack: () -> Unit,
    onToggleCapture: (Boolean) -> Unit,
    onToggleH2: (Boolean) -> Unit,
    onSaveMitmConfig: (enable: Boolean, decryptTls: Boolean, caFingerprint: String, hostnames: List<String>) -> Unit,
    onRecheckTrust: () -> Unit,
    onGenerateCa: () -> Unit,
    onExportCa: () -> Unit,
    onOpenSessions: () -> Unit,
    onOpenRewrites: () -> Unit,
    onOpenNetworkScripts: () -> Unit,
) {
    val context = LocalContext.current
    val reducedMotion = LocalReducedMotion.current
    val telemetry = MaterialTheme.telemetryColors
    var showRotateDialog by remember { mutableStateOf(false) }
    var showGuideSteps by rememberSaveable { mutableStateOf(false) }
    var confirmLeave by remember { mutableStateOf(false) }

    var enableDraft by remember(state.mitmConfig) { mutableStateOf(state.mitmConfig.enable) }
    var decryptDraft by remember(state.mitmConfig) { mutableStateOf(state.mitmConfig.decryptTls) }
    var h2Draft by remember(state.mitmConfig.h2, state.mitmRewriteConfig.h2) {
        mutableStateOf(state.mitmConfig.h2 || state.mitmRewriteConfig.h2)
    }
    val editable = state.mitmConfig.yamlParseError == null

    val trust = state.mitmTrust
    val effectiveFp = trust.fingerprint.orEmpty().ifBlank { state.mitmConfig.caFingerprint }

    // The switches save themselves; only host names wait for the button.
    val dirty = editable && (newHostInput.isNotBlank() || hostDrafts.toList() != state.mitmConfig.hostnames)

    fun addTypedHost() {
        val typed = newHostInput.trim()
        if (typed.isNotEmpty() && typed !in hostDrafts) hostDrafts.add(typed)
        onNewHostInputChange("")
    }

    fun save() = onSaveMitmConfig(enableDraft, decryptDraft, effectiveFp, hostDrafts.toList())

    fun leave() {
        if (dirty) confirmLeave = true else onBack()
    }

    BackHandler(onBack = ::leave)

    val bars = WindowInsets.systemBars.asPaddingValues()
    Box(
        Modifier
            .fillMaxSize()
            .windowInsetsPadding(WindowInsets.safeDrawing.only(WindowInsetsSides.Horizontal)),
    ) {
        LazyColumn(
            modifier = Modifier.fillMaxSize(),
            contentPadding = PaddingValues(
                start = 16.dp,
                end = 16.dp,
                top = bars.calculateTopPadding() + 76.dp,
                bottom = bars.calculateBottomPadding() + ListBottomPadding,
            ),
            verticalArrangement = Arrangement.spacedBy(24.dp),
        ) {
            state.mitmConfig.yamlParseError?.let { error ->
                item(key = "yaml_error", contentType = "yaml_error") {
                    YamlErrorBanner(error, onOpenEditor = null)
                }
            }
            item(key = "mitm_hero", contentType = "hero") {
                MitmHero(
                    trust = trust,
                    capturing = state.status.mitmCapture,
                    mitmEnabled = enableDraft,
                )
            }
            item(key = "ca_generate", contentType = "group") {
                SurgeInsetGroup(
                    footer = if (trust.caExists) {
                        "新证书会覆盖旧证书，之前安装的证书立即失效，需要重新安装并信任。"
                    } else {
                        "在本机生成专属根证书，私钥不会离开这台设备。"
                    },
                ) {
                    SurgeGroupedRow(
                        title = if (trust.caExists) "生成新的 CA 证书" else "生成 CA 证书",
                        divider = false,
                        onClick = { showRotateDialog = true },
                    )
                }
            }
            item(key = "ca_install", contentType = "group") {
                SurgeInsetGroup(
                    footer = "Android 7+ 非 Root 下，多数第三方 App 默认不信任用户级 CA，MITM 主要对浏览器及信任用户证书的 App " +
                        "生效；如需全量解密第三方 App 需 Root 移入系统证书。",
                ) {
                    SurgeGroupedRow(title = "导出证书", value = ".crt", enabled = trust.caExists, onClick = onExportCa)
                    SurgeGroupedRow(title = "安装证书", value = "系统安全设置", onClick = { openSecuritySettings(context) })
                    SurgeGroupedRow(
                        title = "安装指引",
                        subtitle = "小米 / 原生 / 三星 & OPPO",
                        divider = !showGuideSteps,
                        trailing = { ExpandIcon(showGuideSteps) },
                        onClick = { showGuideSteps = !showGuideSteps },
                    )
                    AnimatedVisibility(
                        visible = showGuideSteps,
                        enter = SurgeMotion.disclosureEnter(reducedMotion = reducedMotion),
                        exit = SurgeMotion.disclosureExit(reducedMotion = reducedMotion),
                    ) {
                        Column {
                            Text(
                                text = INSTALL_GUIDE,
                                style = MaterialTheme.typography.bodySmall,
                                color = MaterialTheme.colorScheme.onSurfaceVariant,
                                modifier = Modifier.padding(start = 16.dp, end = 16.dp, bottom = 12.dp),
                            )
                            ThinDivider(Modifier.padding(horizontal = 16.dp))
                        }
                    }
                    SurgeGroupedRow(title = "重新检测信任", divider = false, onClick = onRecheckTrust)
                }
            }
            item(key = "mitm_options", contentType = "group") {
                SurgeInsetGroup(
                    title = "选项",
                    footer = if (enableDraft) {
                        "系统信任 CA 后才会解密 HTTPS，未信任时自动直通。关闭「记录抓包内容」会清空已抓内容并释放内存。"
                    } else {
                        "「解密 HTTPS」和「记录抓包内容」要先打开「启用 MitM」才起作用。"
                    },
                ) {
                    ToggleRow(
                        title = "启用 MitM",
                        subtitle = "拦截匹配 Hostname 的 HTTP / HTTPS 流量",
                        checked = enableDraft,
                        enabled = editable,
                        onCheckedChange = {
                            enableDraft = it
                            save()
                        },
                    )
                    // The rows below mean nothing without it. One that is still on can always be switched off.
                    ToggleRow(
                        title = "解密 HTTPS",
                        checked = decryptDraft,
                        enabled = editable && (enableDraft || decryptDraft),
                        child = true,
                        dimmed = !enableDraft,
                        onCheckedChange = {
                            decryptDraft = it
                            save()
                        },
                    )
                    ToggleRow(
                        title = "HTTP/2 解密 (mitm.h2)",
                        subtitle = "对支持的 HTTPS 主机启用 HTTP/2 MITM 协商",
                        checked = h2Draft,
                        enabled = editable && (enableDraft || h2Draft),
                        child = true,
                        dimmed = !enableDraft,
                        onCheckedChange = {
                            h2Draft = it
                            onToggleH2(it)
                        },
                    )
                    ToggleRow(
                        title = "记录抓包内容",
                        checked = state.status.mitmCapture,
                        enabled = state.ipcConnected && (enableDraft || state.status.mitmCapture),
                        child = true,
                        dimmed = !enableDraft,
                        onCheckedChange = onToggleCapture,
                    )
                    CaptureMemory(memory)
                }
            }
            item(key = "mitm_sessions_entry", contentType = "group") {
                SurgeInsetGroup(title = "抓包、重写与脚本") {
                    SurgeGroupedRow(
                        title = "已捕获 HTTP 会话",
                        value = "${state.mitmQueryPage.held} 条",
                        onClick = onOpenSessions,
                    )
                    SurgeGroupedRow(
                        title = "重写与本地映射",
                        subtitle = "URL / Header / Body 重写与 Map Local",
                        value = if (state.mitmRewriteConfig.totalRuleCount > 0) "${state.mitmRewriteConfig.totalRuleCount} 条" else "",
                        onClick = onOpenRewrites,
                    )
                    SurgeGroupedRow(
                        title = "网络脚本",
                        subtitle = "查看已加载的 QuickJS 脚本与手动执行",
                        divider = false,
                        onClick = onOpenNetworkScripts,
                    )
                }
            }
            item(key = "mitm_hostnames", contentType = "group") {
                SurgeInsetGroup(
                    title = "Hostname",
                    footer = "支持通配符（如 *.example.com）与排除项（如 -api.apple.com）。增删后点右上角 ✓ 保存并生效。",
                ) {
                    if (hostDrafts.isEmpty()) {
                        Text(
                            text = "还没有域名，MitM 不会拦截任何流量",
                            style = MaterialTheme.typography.bodyMedium,
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                            modifier = Modifier.padding(16.dp),
                        )
                    }
                    hostDrafts.forEach { host ->
                        Row(
                            modifier = Modifier.fillMaxWidth().padding(start = 16.dp, end = 4.dp),
                            verticalAlignment = Alignment.CenterVertically,
                        ) {
                            Text(
                                text = host,
                                style = MaterialTheme.typography.bodyMedium,
                                color = if (host.startsWith("-")) telemetry.caution else MaterialTheme.colorScheme.onSurface,
                                modifier = Modifier.weight(1f),
                            )
                            IconButton(onClick = { hostDrafts.remove(host) }, enabled = editable) {
                                Icon(
                                    Icons.Outlined.RemoveCircle,
                                    contentDescription = "删除 $host",
                                    tint = telemetry.critical,
                                    modifier = Modifier.size(20.dp),
                                )
                            }
                        }
                        ThinDivider(Modifier.padding(horizontal = 16.dp))
                    }
                    Row(
                        modifier = Modifier.fillMaxWidth().padding(start = 16.dp, end = 4.dp),
                        verticalAlignment = Alignment.CenterVertically,
                    ) {
                        val style = MaterialTheme.typography.bodyMedium.copy(
                            color = MaterialTheme.colorScheme.onSurface,
                            fontFamily = FontFamily.Monospace,
                        )
                        BasicTextField(
                            value = newHostInput,
                            onValueChange = onNewHostInputChange,
                            enabled = editable,
                            singleLine = true,
                            textStyle = style,
                            cursorBrush = SolidColor(MaterialTheme.colorScheme.primary),
                            keyboardOptions = KeyboardOptions(
                                autoCorrectEnabled = false,
                                keyboardType = KeyboardType.Uri,
                                imeAction = ImeAction.Done,
                            ),
                            keyboardActions = KeyboardActions(onDone = { addTypedHost() }),
                            modifier = Modifier.weight(1f),
                            decorationBox = { field ->
                                Box(Modifier.heightIn(min = 48.dp), contentAlignment = Alignment.CenterStart) {
                                    if (newHostInput.isEmpty()) {
                                        Text(
                                            "*.example.com 或 -skip.com",
                                            style = style,
                                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                                        )
                                    }
                                    field()
                                }
                            },
                        )
                        IconButton(onClick = ::addTypedHost, enabled = editable && newHostInput.isNotBlank()) {
                            Icon(
                                Icons.Outlined.AddCircle,
                                contentDescription = "添加",
                                tint = MaterialTheme.colorScheme.primary.copy(alpha = if (newHostInput.isBlank()) 0.4f else 1f),
                                modifier = Modifier.size(22.dp),
                            )
                        }
                    }
                }
            }
        }

        // The list fades out below the two buttons instead of running into them.
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .surgeHeaderScrim()
                .statusBarsPadding()
                .padding(horizontal = 13.dp, vertical = 8.dp),
            horizontalArrangement = Arrangement.SpaceBetween,
        ) {
            SurgeCircleButton(Icons.Rounded.Close, contentDescription = "关闭", onClick = ::leave)
            SurgeCircleButton(
                icon = Icons.Rounded.Check,
                contentDescription = if (dirty) "保存并生效" else "完成",
                isPrimary = true,
                onClick = {
                    if (dirty) {
                        // A name that was typed but not added is meant to be saved too.
                        addTypedHost()
                        save()
                    } else {
                        onBack()
                    }
                },
            )
        }
    }

    if (confirmLeave) DiscardChangesDialog(onDismiss = { confirmLeave = false }, onDiscard = onBack)

    if (showRotateDialog) {
        ConfirmDialog(
            title = if (trust.caExists) "轮换 MITM 根证书？" else "生成 MITM 根证书？",
            text = if (trust.caExists) {
                "生成新 CA 后将覆盖旧证书，之前安装的旧 CA 将立即失效，需要在系统安全设置中重新安装并信任新证书。"
            } else {
                "将在 Concord 数据目录生成专属 ECDSA P-256 根证书（有效期 10 年）。"
            },
            confirm = if (trust.caExists) "轮换" else "生成",
            destructive = trust.caExists,
            onDismiss = { showRotateDialog = false },
            onConfirm = onGenerateCa,
        )
    }
}

private val INSTALL_GUIDE = """
    1. 点击「导出证书」将证书保存至 Downloads/ConcordSurge-CA.crt。
    2. 点击「安装证书」进入系统安全设置，再进入加密与凭据 → 安装证书 → CA 证书：
       • 小米 HyperOS / MIUI：更多安全设置 → 加密与凭据 → 安装证书 → CA 证书 → 仍然安装
       • 原生 Android / Pixel：安全与隐私 → 更多安全设置 → 加密与凭据 → 安装证书 → CA 证书
       • 三星 / OPPO：安全与隐私 → 其他安全设置 → 从设备存储空间安装 → CA 证书
    3. 返回本页点击「重新检测信任」，状态变为「系统已信任」即可开启 HTTPS 解密。
""".trimIndent()

@Composable
private fun ExpandIcon(expanded: Boolean) = Icon(
    imageVector = if (expanded) Icons.Outlined.ExpandLess else Icons.Outlined.ExpandMore,
    contentDescription = if (expanded) "收起" else "展开",
    tint = MaterialTheme.colorScheme.outline,
    modifier = Modifier.size(22.dp),
)

@Composable
private fun MitmHero(
    trust: MitmTrustStatus,
    capturing: Boolean,
    mitmEnabled: Boolean,
) {
    var details by rememberSaveable { mutableStateOf(false) }
    val reducedMotion = LocalReducedMotion.current
    val telemetry = MaterialTheme.telemetryColors
    val clipboard = LocalClipboardManager.current
    val haptics = LocalHapticFeedback.current
    var fpCopyPulse by remember { mutableIntStateOf(0) }
    var fpCopied by remember { mutableStateOf(false) }
    LaunchedEffect(fpCopyPulse) {
        if (fpCopyPulse > 0) {
            fpCopied = true
            delay(900L)
            fpCopied = false
        }
    }

    // Parse X.509 certificate key algorithm off the main thread.
    val caName by produceState(
        initialValue = caDisplayNameFallback(trust.fingerprint),
        trust.fingerprint,
        trust.pem,
    ) {
        value = withContext(Dispatchers.Default) {
            caDisplayName(trust.fingerprint, trust.pem)
        }
    }

    Column(
        modifier = Modifier
            .fillMaxWidth()
            .surgeCardMaterial(ConcordShapes.card),
    ) {
        Column(Modifier.padding(start = 20.dp, end = 20.dp, top = 18.dp, bottom = 14.dp)) {
            Row(verticalAlignment = Alignment.CenterVertically) {
                SurgeIconTile(
                    icon = LockSlash,
                    color = if (mitmEnabled || capturing) telemetry.encrypted else Color.Unspecified,
                    size = 48.dp,
                    shape = ConcordShapes.tile,
                )
                Spacer(Modifier.weight(1f))
                when {
                    capturing -> MiniTag("正在抓包", telemetry.healthy)
                    mitmEnabled && trust.trusted -> MiniTag("已启用", telemetry.encrypted)
                    mitmEnabled && !trust.trusted -> MiniTag("证书未信任", telemetry.caution)
                    else -> MiniTag("未启用", MaterialTheme.colorScheme.onSurfaceVariant)
                }
            }
            Spacer(Modifier.height(12.dp))
            Text("MitM", style = MaterialTheme.typography.titleLarge)
            Spacer(Modifier.height(2.dp))
            Text(
                text = "用系统信任的 CA 证书解密 HTTPS 流量，以查看和重写其中的请求。",
                style = MaterialTheme.typography.bodyMedium,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
            )
        }
        ThinDivider(Modifier.padding(horizontal = 20.dp))
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .clickable(enabled = trust.caExists) { details = !details }
                .padding(horizontal = 20.dp, vertical = 14.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            Icon(
                imageVector = when {
                    !trust.caExists -> Icons.Outlined.GppBad
                    trust.trusted -> Icons.Outlined.Verified
                    else -> Icons.Outlined.GppMaybe
                },
                contentDescription = null,
                tint = when {
                    !trust.caExists -> MaterialTheme.colorScheme.outline
                    trust.trusted -> telemetry.healthy
                    else -> telemetry.caution
                },
                modifier = Modifier.size(28.dp),
            )
            Spacer(Modifier.width(14.dp))
            Column(Modifier.weight(1f)) {
                Text(if (trust.caExists) caName else "尚未生成 CA 证书", style = MaterialTheme.typography.bodyLarge)
                Text(
                    text = when {
                        !trust.caExists -> "在下方生成后再安装"
                        trust.trusted -> "系统已信任"
                        else -> "系统未信任"
                    },
                    style = MaterialTheme.typography.bodySmall,
                    color = when {
                        !trust.caExists -> MaterialTheme.colorScheme.onSurfaceVariant
                        trust.trusted -> telemetry.healthy
                        else -> telemetry.caution
                    },
                )
            }
            if (trust.caExists) ExpandIcon(details)
        }
        AnimatedVisibility(
            visible = details && trust.caExists,
            enter = SurgeMotion.disclosureEnter(reducedMotion = reducedMotion),
            exit = SurgeMotion.disclosureExit(reducedMotion = reducedMotion),
        ) {
            Column(
                modifier = Modifier.padding(start = 20.dp, end = 20.dp, bottom = 16.dp),
                verticalArrangement = Arrangement.spacedBy(6.dp),
            ) {
                val color = MaterialTheme.colorScheme.onSurfaceVariant
                Text("主题：${trust.subject ?: "Concord CA"}", style = MaterialTheme.typography.bodySmall, color = color)
                val fp = trust.fingerprint.orEmpty()
                Row(
                    modifier = Modifier
                        .fillMaxWidth()
                        .clickable(enabled = fp.isNotBlank(), role = Role.Button) {
                            haptics.tick()
                            clipboard.setText(AnnotatedString(fp))
                            fpCopyPulse++
                        },
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    MonoText("SHA-256：$fp", color = color, modifier = Modifier.weight(1f))
                    if (fp.isNotBlank()) {
                        Spacer(Modifier.width(8.dp))
                        Icon(
                            imageVector = if (fpCopied) Icons.Rounded.Check else Icons.Outlined.ContentCopy,
                            contentDescription = if (fpCopied) "已复制指纹" else "复制 SHA-256 指纹",
                            tint = if (fpCopied) telemetry.healthy else color.copy(alpha = SurgeAlpha.Secondary),
                            modifier = Modifier.size(16.dp),
                        )
                    }
                }
                if (!trust.notAfter.isNullOrBlank()) {
                    Text("有效期至：${trust.notAfter}", style = MaterialTheme.typography.bodySmall, color = color)
                }
            }
        }
    }
}

private fun caDisplayNameFallback(fingerprint: String?): String {
    val id = fingerprint.orEmpty().filter(Char::isLetterOrDigit).take(8).uppercase()
    return listOfNotNull("ConcordSurge Generated CA", id.ifEmpty { null }).joinToString(" ")
}

/** The start of the fingerprint tells two generated CAs apart; the kind of key is read from the certificate. */
internal fun caDisplayName(fingerprint: String?, pem: String?): String {
    val id = fingerprint.orEmpty().filter(Char::isLetterOrDigit).take(8).uppercase()
    val key = runCatching {
        val certificate = CertificateFactory.getInstance("X.509").generateCertificate(pem.orEmpty().trim().byteInputStream())
        when (val key = certificate.publicKey) {
            is RSAPublicKey -> "RSA ${key.modulus.bitLength()}"
            is ECPublicKey -> "ECDSA P-${key.params.order.bitLength()}"
            else -> key.algorithm
        }
    }.getOrNull()
    return listOfNotNull("ConcordSurge Generated CA", id.ifEmpty { null }, key?.let { "($it)" }).joinToString(" ")
}

@Composable
private fun MitmGlobalCaptureSubTab(
    state: MainUiState,
    onSearch: (
        text: String,
        method: String?,
        status: String?,
        kind: String?,
        host: String?,
        app: String?,
        rewritten: Boolean?,
        slowMs: Long?,
        before: Long?,
    ) -> Unit,
    onOpenExchange: (Long) -> Unit,
) {
    val methods = remember { listOf("GET", "POST", "PUT", "DELETE") }
    val statuses = remember { listOf("2xx", "3xx", "4xx", "5xx", "failed") }
    val kinds = remember { listOf("json", "html", "image", "text") }

    var hostFilterDialogOpen by remember { mutableStateOf(false) }
    var appFilterDialogOpen by remember { mutableStateOf(false) }

    val availableApps = remember(state.mitmQueryPage.facets, state.mitmGlobalExchanges) {
        val fromFacets = state.mitmQueryPage.facets?.apps?.entries
            ?.filter { it.key.isNotBlank() }
            ?.sortedByDescending { it.value }
            ?.map { it.key to it.value }
            .orEmpty()
        if (fromFacets.isNotEmpty()) {
            fromFacets
        } else {
            state.mitmGlobalExchanges
                .mapNotNull { it.appProcess?.takeIf(String::isNotBlank) }
                .groupingBy { it }
                .eachCount()
                .entries
                .sortedByDescending { it.value }
                .map { it.key to it.value.toLong() }
        }
    }
    val availableHosts = remember(state.mitmGlobalExchanges) {
        state.mitmGlobalExchanges
            .mapNotNull { it.host.takeIf(String::isNotBlank) }
            .groupingBy { it }
            .eachCount()
            .entries
            .sortedByDescending { it.value }
            .map { it.key to it.value }
    }

    fun triggerSearch(
        text: String = state.mitmSearchText,
        method: String? = state.mitmSearchMethod,
        status: String? = state.mitmSearchStatus,
        kind: String? = state.mitmSearchKind,
        host: String? = state.mitmSearchHost,
        app: String? = state.mitmSearchApp,
        rewritten: Boolean? = state.mitmSearchRewritten,
        slowMs: Long? = state.mitmSearchSlowMs,
        before: Long? = null,
    ) = onSearch(text, method, status, kind, host, app, rewritten, slowMs, before)

    val bottom = ListBottomPadding + WindowInsets.navigationBars.asPaddingValues().calculateBottomPadding()

    Column(modifier = Modifier.fillMaxSize()) {
        SurgeSearchBar(
            query = state.mitmSearchText,
            placeholder = "搜索 URL、类型或应用",
            modifier = Modifier.padding(horizontal = 16.dp),
            onChange = { text -> triggerSearch(text = text) },
        )

        // Extended filter chips: Rewritten, Slow, App, Host + Status, Method, Kind
        ChipRow(Modifier.padding(top = 2.dp)) {
            SurgeFilterPill(
                text = "已改写",
                selected = state.mitmSearchRewritten == true,
            ) {
                triggerSearch(rewritten = if (state.mitmSearchRewritten == true) null else true)
            }
            SurgeFilterPill(
                text = "慢请求 ≥1s",
                selected = state.mitmSearchSlowMs != null,
            ) {
                triggerSearch(slowMs = if (state.mitmSearchSlowMs != null) null else 1_000L)
            }
            SurgeFilterPill(
                text = state.mitmSearchApp?.let { "应用: ${it.substringAfterLast('.')}" } ?: "应用",
                selected = !state.mitmSearchApp.isNullOrBlank(),
            ) {
                if (!state.mitmSearchApp.isNullOrBlank()) {
                    triggerSearch(app = null)
                } else {
                    appFilterDialogOpen = true
                }
            }
            SurgeFilterPill(
                text = state.mitmSearchHost?.let { "域名: $it" } ?: "域名",
                selected = !state.mitmSearchHost.isNullOrBlank(),
            ) {
                if (!state.mitmSearchHost.isNullOrBlank()) {
                    triggerSearch(host = null)
                } else {
                    hostFilterDialogOpen = true
                }
            }
            statuses.forEach { st ->
                SurgeFilterPill(if (st == "failed") "失败" else st, state.mitmSearchStatus == st) {
                    val next = if (state.mitmSearchStatus == st) null else st
                    triggerSearch(status = next)
                }
            }
            methods.forEach { m ->
                SurgeFilterPill(m, state.mitmSearchMethod == m) {
                    val next = if (state.mitmSearchMethod == m) null else m
                    triggerSearch(method = next)
                }
            }
            kinds.forEach { k ->
                SurgeFilterPill(k, state.mitmSearchKind == k) {
                    val next = if (state.mitmSearchKind == k) null else k
                    triggerSearch(kind = next)
                }
            }
        }

        if (state.mitmGlobalExchanges.isEmpty()) {
            val filtered = state.mitmSearchText.isNotBlank() ||
                state.mitmSearchMethod != null ||
                state.mitmSearchStatus != null ||
                state.mitmSearchKind != null ||
                !state.mitmSearchHost.isNullOrBlank() ||
                !state.mitmSearchApp.isNullOrBlank() ||
                state.mitmSearchRewritten != null ||
                state.mitmSearchSlowMs != null
            if (filtered) {
                EmptyState(
                    title = "没有匹配的抓包记录",
                    summary = "换一个搜索词或筛选条件",
                    icon = Icons.Outlined.SearchOff,
                    action = {
                        SurgePillButton("清除筛选", onClick = {
                            onSearch("", null, null, null, null, null, null, null, null)
                        })
                    },
                )
            } else {
                EmptyState(
                    title = "暂无 HTTP 抓包记录",
                    summary = "在 MitM 页启用 MitM、打开记录并添加目标域名，产生请求后点刷新",
                    icon = Icons.Outlined.Security,
                )
            }
        } else {
            LazyColumn(
                modifier = Modifier.fillMaxSize(),
                contentPadding = PaddingValues(start = 16.dp, end = 16.dp, top = 6.dp, bottom = bottom),
                verticalArrangement = Arrangement.spacedBy(8.dp),
            ) {
                items(
                    items = state.mitmGlobalExchanges,
                    key = { it.id },
                    contentType = { "mitm_exchange" },
                ) { ex ->
                    MitmExchangeRowCard(
                        exchange = ex,
                        onClick = { onOpenExchange(ex.id) },
                        container = MaterialTheme.colorScheme.surfaceContainer,
                    )
                }
                val nextCursor = state.mitmQueryPage.nextBefore
                if (nextCursor != null) {
                    val canLoadMore = !state.mitmSearchLoading &&
                        state.mitmSearchError == null &&
                        state.mitmSearchGeneration == state.mitmSearchSucceededGeneration
                    item(key = "load_more", contentType = "load_more") {
                        Box(Modifier.fillMaxWidth().padding(vertical = 8.dp), contentAlignment = Alignment.Center) {
                            SurgePillButton(
                                text = if (state.mitmSearchLoading) "加载中…" else "加载更多",
                                enabled = canLoadMore,
                                onClick = { triggerSearch(before = nextCursor) },
                            )
                        }
                    }
                }
            }
        }
    }

    if (hostFilterDialogOpen) {
        var hostInput by remember { mutableStateOf(state.mitmSearchHost.orEmpty()) }
        ConcordDialog(
            title = "按域名筛选 (hosts)",
            onDismiss = { hostFilterDialogOpen = false },
            confirmButton = {
                SurgePillButton(
                    text = "应用",
                    filled = true,
                    onClick = {
                        hostFilterDialogOpen = false
                        triggerSearch(host = hostInput.trim().takeIf(String::isNotEmpty))
                    },
                )
            },
            dismissButton = { TextButton(onClick = { hostFilterDialogOpen = false }) { Text("取消") } },
        ) {
            SurgeTextField(
                value = hostInput,
                onValueChange = { hostInput = it },
                label = "精确域名",
                placeholder = "api.example.com",
                monospace = true,
            )
            if (availableHosts.isNotEmpty()) {
                Spacer(Modifier.height(6.dp))
                availableHosts.take(8).forEach { (h, cnt) ->
                    SurgeGroupedRow(
                        title = h,
                        value = "$cnt 条",
                        divider = false,
                        onClick = {
                            hostFilterDialogOpen = false
                            triggerSearch(host = h)
                        },
                    )
                }
            }
        }
    }

    if (appFilterDialogOpen) {
        var appInput by remember { mutableStateOf(state.mitmSearchApp.orEmpty()) }
        ConcordDialog(
            title = "按应用筛选 (apps)",
            onDismiss = { appFilterDialogOpen = false },
            confirmButton = {
                SurgePillButton(
                    text = "应用",
                    filled = true,
                    onClick = {
                        appFilterDialogOpen = false
                        triggerSearch(app = appInput.trim().takeIf(String::isNotEmpty))
                    },
                )
            },
            dismissButton = { TextButton(onClick = { appFilterDialogOpen = false }) { Text("取消") } },
        ) {
            SurgeTextField(
                value = appInput,
                onValueChange = { appInput = it },
                label = "应用包名 / 进程名",
                placeholder = "com.example.app",
                monospace = true,
            )
            if (availableApps.isNotEmpty()) {
                Spacer(Modifier.height(6.dp))
                availableApps.take(8).forEach { (pkg, cnt) ->
                    SurgeGroupedRow(
                        title = pkg,
                        value = "$cnt 条",
                        divider = false,
                        onClick = {
                            appFilterDialogOpen = false
                            triggerSearch(app = pkg)
                        },
                    )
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

/** The whole row is the switch. A [child] is set in below the switch it depends on. */
@Composable
private fun ToggleRow(
    title: String,
    checked: Boolean,
    subtitle: String? = null,
    enabled: Boolean = true,
    child: Boolean = false,
    dimmed: Boolean = false,
    onCheckedChange: (Boolean) -> Unit,
) {
    val start = if (child) 32.dp else 16.dp
    Row(
        modifier = Modifier
            .fillMaxWidth()
            .toggleable(value = checked, enabled = enabled, role = Role.Switch, onValueChange = onCheckedChange)
            .heightIn(min = 54.dp)
            .padding(start = start, end = 16.dp, top = 9.dp, bottom = 9.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Column(modifier = Modifier.weight(1f)) {
            Text(
                text = title,
                style = MaterialTheme.typography.bodyLarge,
                color = if (dimmed) MaterialTheme.colorScheme.onSurfaceVariant else MaterialTheme.colorScheme.onSurface,
            )
            if (subtitle != null) {
                Text(
                    text = subtitle,
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
            }
        }
        Spacer(Modifier.width(12.dp))
        SurgeSwitch(checked = checked, onCheckedChange = null, enabled = enabled)
    }
    ThinDivider(Modifier.padding(start = start, end = 16.dp))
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
            )
        }
        Spacer(Modifier.height(4.dp))
        UsageBar(progress)
    }
}

private fun openSecuritySettings(context: Context) {
    val securityIntent = Intent(Settings.ACTION_SECURITY_SETTINGS).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
    val fallbackIntent = Intent(Settings.ACTION_SETTINGS).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
    runCatching { context.startActivity(securityIntent) }
        .onFailure { runCatching { context.startActivity(fallbackIntent) } }
}
