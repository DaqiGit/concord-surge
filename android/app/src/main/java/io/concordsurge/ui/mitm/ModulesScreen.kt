package io.concordsurge.ui.mitm

import androidx.compose.animation.Crossfade
import androidx.compose.animation.core.tween
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.outlined.AltRoute
import androidx.compose.material.icons.outlined.Code
import androidx.compose.material.icons.outlined.Delete
import androidx.compose.material.icons.outlined.Extension
import androidx.compose.material.icons.outlined.FileOpen
import androidx.compose.material.icons.outlined.Info
import androidx.compose.material.icons.outlined.Link
import androidx.compose.material.icons.outlined.Refresh
import androidx.compose.material.icons.outlined.Tune
import androidx.compose.material.icons.outlined.WarningAmber
import androidx.compose.material.icons.rounded.Add
import androidx.compose.material3.Icon
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.alpha
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.ColorFilter
import androidx.compose.ui.graphics.ColorMatrix
import androidx.compose.ui.graphics.Shape
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import io.concordsurge.data.ModuleIconCache
import io.concordsurge.shared.model.MitmModuleArgumentKind
import io.concordsurge.shared.model.MitmModuleArgumentSpec
import io.concordsurge.shared.model.MitmModuleArgumentsState
import io.concordsurge.shared.model.MitmModuleItem
import io.concordsurge.shared.model.MitmModuleViewInfo
import io.concordsurge.shared.model.MitmModulesOverview
import io.concordsurge.ui.ConcordCard
import io.concordsurge.ui.ConcordDialog
import io.concordsurge.ui.ConcordSheet
import io.concordsurge.ui.ConfirmDialog
import io.concordsurge.ui.EmptyState
import io.concordsurge.ui.ListBottomPadding
import io.concordsurge.ui.MiniTag
import io.concordsurge.ui.PendingConsentModule
import io.concordsurge.ui.SheetRow
import io.concordsurge.ui.SurgeCardSurface
import io.concordsurge.ui.SurgeChevron
import io.concordsurge.ui.SurgeCircleButton
import io.concordsurge.ui.SurgeFootnote
import io.concordsurge.ui.SurgeFormPickerRow
import io.concordsurge.ui.SurgeFormSwitchRow
import io.concordsurge.ui.SurgeFormTextRow
import io.concordsurge.ui.SurgeGroupedRow
import io.concordsurge.ui.SurgeIconTile
import io.concordsurge.ui.SurgeIndentedDivider
import io.concordsurge.ui.SurgeInsetGroup
import io.concordsurge.ui.SurgeInsetShape
import io.concordsurge.ui.SurgeKeyValueRow
import io.concordsurge.ui.SurgePillButton
import io.concordsurge.ui.SurgeQuietAction
import io.concordsurge.ui.SurgeSearchBar
import io.concordsurge.ui.SurgeSecondaryPage
import io.concordsurge.ui.SurgeSectionLabel
import io.concordsurge.ui.SurgeSwitch
import io.concordsurge.ui.SurgeTextField
import io.concordsurge.ui.ThinDivider
import io.concordsurge.ui.YamlErrorBanner
import io.concordsurge.ui.surgeGroupedRow
import io.concordsurge.ui.theme.ConcordShapes
import io.concordsurge.ui.theme.LocalReducedMotion
import io.concordsurge.ui.theme.SurgeAlpha
import io.concordsurge.ui.theme.SurgeMotion
import io.concordsurge.ui.theme.telemetryColors

@Composable
fun ModulesScreen(
    overview: MitmModulesOverview,
    busy: Boolean,
    iconCache: ModuleIconCache,
    proxyActive: Boolean,
    moduleArguments: MitmModuleArgumentsState?,
    moduleView: MitmModuleViewInfo? = null,
    moduleViewLoading: Boolean = false,
    modulePolicy: Map<String, String> = emptyMap(),
    availablePolicyTargets: List<String> = emptyList(),
    pendingConsentModule: PendingConsentModule? = null,
    onBack: () -> Unit,
    onInstallFromUrl: (url: String, customName: String) -> Unit,
    onInstallFromText: (name: String, text: String) -> Unit,
    onImportLocalFile: () -> Unit,
    onToggleEnabled: (name: String, enabled: Boolean) -> Unit,
    onConfirmConsentEnable: (name: String, contentSha256: String) -> Unit = { _, _ -> },
    onDismissConsentEnable: () -> Unit = {},
    onUpdateModule: (name: String) -> Unit,
    onDeleteModule: (name: String) -> Unit,
    onLoadModuleArguments: (name: String) -> Unit,
    onClearModuleArguments: () -> Unit,
    onOpenModuleArguments: (name: String, title: String) -> Unit,
    onLoadModuleView: (name: String) -> Unit = {},
    onClearModuleView: () -> Unit = {},
    onSaveModulePolicy: (Map<String, String>) -> Unit = {},
    onOpenNetworkScripts: () -> Unit = {},
    onOpenEditor: () -> Unit,
) {
    var addSheetOpen by remember { mutableStateOf(false) }
    var urlDialogOpen by remember { mutableStateOf(false) }
    var pasteDialogOpen by remember { mutableStateOf(false) }
    var selectedModule by remember { mutableStateOf<MitmModuleItem?>(null) }
    var detailSheetModule by remember { mutableStateOf<MitmModuleItem?>(null) }
    var policySheetOpen by remember { mutableStateOf(false) }
    var deleteConfirmTarget by remember { mutableStateOf<MitmModuleItem?>(null) }
    var search by rememberSaveable { mutableStateOf("") }

    val telemetry = MaterialTheme.telemetryColors
    val editable = overview.yamlParseError == null
    val activeCount = remember(overview.modules) { overview.modules.count { it.enabled } }
    val shownModules = remember(overview.modules, search) {
        val needle = search.trim()
        if (needle.isEmpty()) overview.modules else overview.modules.filter {
            it.displayTitle.contains(needle, ignoreCase = true) ||
                it.name.contains(needle, ignoreCase = true) ||
                it.description.contains(needle, ignoreCase = true) ||
                it.author.contains(needle, ignoreCase = true) ||
                it.category.contains(needle, ignoreCase = true)
        }
    }
    val groupedByCategory = remember(shownModules) {
        val distinctCategories = shownModules.mapNotNull { it.category.trim().takeIf(String::isNotEmpty) }.distinct()
        if (distinctCategories.isEmpty()) {
            listOf("已安装模块 (${shownModules.size})" to shownModules)
        } else {
            shownModules
                .groupBy { it.category.trim().ifEmpty { "其他模块" } }
                .entries
                .map { (cat, list) -> "$cat (${list.size})" to list }
        }
    }

    SurgeSecondaryPage(
        title = "模块",
        subtitle = if (overview.modules.isNotEmpty()) {
            "已启用 $activeCount / 共 ${overview.modules.size} 个"
        } else {
            "支持 Surge .sgmodule / Loon / QX / Stash"
        },
        onBack = onBack,
        actions = {
            SurgeCircleButton(
                icon = Icons.Rounded.Add,
                contentDescription = "安装模块",
                isPrimary = true,
                enabled = editable && !busy,
                onClick = { addSheetOpen = true },
            )
        },
    ) { padding ->
        Column(modifier = Modifier.fillMaxSize().padding(padding)) {
            if (busy) LinearProgressIndicator(modifier = Modifier.fillMaxWidth())

            LazyColumn(
                modifier = Modifier.fillMaxSize(),
                contentPadding = PaddingValues(start = 16.dp, end = 16.dp, top = 8.dp, bottom = ListBottomPadding),
            ) {
                overview.yamlParseError?.let { error ->
                    item(key = "yaml_error", contentType = "yaml_error") {
                        YamlErrorBanner(error, onOpenEditor, Modifier.padding(bottom = 18.dp))
                    }
                }

                item(key = "hero", contentType = "hero") {
                    SurgeCardSurface(modifier = Modifier.padding(bottom = 18.dp)) {
                        Column(modifier = Modifier.fillMaxWidth().padding(18.dp)) {
                            Row(verticalAlignment = Alignment.CenterVertically) {
                                SurgeIconTile(
                                    icon = Icons.Outlined.Extension,
                                    color = if (activeCount > 0) telemetry.encrypted else Color.Unspecified,
                                    size = 48.dp,
                                    shape = ConcordShapes.tile,
                                )
                                Spacer(Modifier.weight(1f))
                                MiniTag(
                                    text = "已启用 $activeCount / ${overview.modules.size}",
                                    color = if (activeCount > 0) telemetry.healthy else MaterialTheme.colorScheme.onSurfaceVariant,
                                )
                            }
                            Spacer(Modifier.height(14.dp))
                            Text("模块", style = MaterialTheme.typography.titleLarge)
                            Spacer(Modifier.height(4.dp))
                            Text(
                                text = "用可复用的设置集合覆盖当前配置的部分设定，兼容 Surge .sgmodule、Loon 插件、QX 片段和 Stash 覆写。",
                                style = MaterialTheme.typography.bodyMedium,
                                color = MaterialTheme.colorScheme.onSurfaceVariant,
                            )
                        }
                        SurgeIndentedDivider(start = 18.dp, end = 18.dp)
                        Row(
                            modifier = Modifier
                                .fillMaxWidth()
                                .clickable(enabled = editable && !busy) { addSheetOpen = true }
                                .padding(horizontal = 18.dp, vertical = 14.dp),
                            verticalAlignment = Alignment.CenterVertically,
                        ) {
                            Box(
                                contentAlignment = Alignment.Center,
                                modifier = Modifier.size(22.dp).background(MaterialTheme.colorScheme.primary, CircleShape),
                            ) {
                                Icon(Icons.Rounded.Add, contentDescription = null, tint = MaterialTheme.colorScheme.onPrimary, modifier = Modifier.size(16.dp))
                            }
                            Spacer(Modifier.width(12.dp))
                            Text(
                                text = "安装新模块…",
                                style = MaterialTheme.typography.bodyLarge,
                                color = MaterialTheme.colorScheme.primary,
                                fontWeight = FontWeight.Medium,
                                modifier = Modifier.weight(1f),
                            )
                            SurgeChevron()
                        }
                    }
                }

                // Quick links for Network Scripts & Module Policy Mapping
                item(key = "module_tools", contentType = "module_tools") {
                    SurgeInsetGroup(modifier = Modifier.padding(bottom = 18.dp)) {
                        SurgeGroupedRow(
                            title = "网络脚本",
                            subtitle = "查看已加载脚本并手动运行 generic / cron 脚本",
                            onClick = onOpenNetworkScripts,
                        )
                        SurgeGroupedRow(
                            title = "模块策略映射 (module-policy)",
                            subtitle = "将模块内声明的策略名映射到当前配置的策略组或节点",
                            value = if (modulePolicy.isEmpty()) "未配置" else "${modulePolicy.size} 项",
                            enabled = editable && !busy,
                            divider = false,
                            onClick = { policySheetOpen = true },
                        )
                    }
                }

                if (overview.modules.size >= 5) {
                    item(key = "search", contentType = "search") {
                        SurgeSearchBar(
                            query = search,
                            placeholder = "搜索模块名称、分类、描述或作者",
                            modifier = Modifier.padding(bottom = 16.dp),
                            onChange = { search = it },
                        )
                    }
                }

                if (shownModules.isNotEmpty()) {
                    groupedByCategory.forEachIndexed { groupIdx, (groupTitle, mods) ->
                        item(key = "modules_header_$groupTitle", contentType = "section_header") {
                            SurgeSectionLabel(groupTitle)
                        }
                        itemsIndexed(
                            items = mods,
                            key = { _, it -> "mod:${it.name}" },
                            contentType = { _, _ -> "module_row" },
                        ) { index, mod ->
                            val isFirst = index == 0
                            val isLast = index == mods.lastIndex
                            val hasProblem = !mod.problem.isNullOrBlank()
                            val summary = remember(mod) {
                                when {
                                    !mod.problem.isNullOrBlank() -> "异常：${mod.problem}"
                                    mod.description.isNotBlank() -> mod.description.replace('\n', ' ').trim()
                                    mod.sourceUrl.isNotBlank() -> mod.sourceUrl
                                    mod.path.isNotBlank() -> mod.path
                                    mod.hasInlineText -> "内联模块文本"
                                    else -> null
                                }
                            }
                            Box(modifier = Modifier.surgeGroupedRow(isFirst = isFirst, isLast = isLast)) {
                                SurgeGroupedRow(
                                    title = mod.displayTitle,
                                    subtitle = summary,
                                    subtitleColor = if (hasProblem) telemetry.critical else MaterialTheme.colorScheme.onSurfaceVariant,
                                    subtitleMaxLines = 2,
                                    leading = {
                                        ModuleIconBadge(
                                            module = mod,
                                            iconCache = iconCache,
                                            proxyActive = proxyActive,
                                        )
                                    },
                                    divider = !isLast,
                                    onClick = { selectedModule = mod },
                                    trailing = {
                                        SurgeSwitch(
                                            checked = mod.enabled,
                                            enabled = editable && !busy,
                                            onCheckedChange = { onToggleEnabled(mod.name, it) },
                                        )
                                    },
                                )
                            }
                        }
                        if (groupIdx < groupedByCategory.lastIndex) {
                            item(key = "modules_spacer_$groupTitle", contentType = "spacer") {
                                Spacer(Modifier.height(18.dp))
                            }
                        }
                    }
                    item(key = "modules_footer", contentType = "footnote") {
                        SurgeFootnote(
                            "模块可覆盖当前配置的 MITM 主机名、重写规则、脚本、分流规则与本地映射。确保已在「配置 → MitM 与抓包」中启用并信任 CA 证书。",
                        )
                    }
                }
            }
        }
    }

    if (addSheetOpen) {
        ConcordSheet(title = "安装模块", onDismiss = { addSheetOpen = false }) {
            SheetRow(
                icon = Icons.Outlined.Link,
                title = "从 URL 安装",
                summary = "粘贴 Surge .sgmodule / Loon / QX / Stash 远程链接",
            ) {
                addSheetOpen = false
                urlDialogOpen = true
            }
            SheetRow(
                icon = Icons.Outlined.FileOpen,
                title = "导入本地文件",
                summary = "选择手机里的 .sgmodule / .plugin / .stoverride 文件",
            ) {
                addSheetOpen = false
                onImportLocalFile()
            }
            SheetRow(
                icon = Icons.Outlined.Code,
                title = "粘贴模块文本",
                summary = "直接粘贴模块原文内容并安装",
            ) {
                addSheetOpen = false
                pasteDialogOpen = true
            }
        }
    }

    if (urlDialogOpen) {
        var url by remember { mutableStateOf("") }
        var name by remember { mutableStateOf("") }
        ConcordDialog(
            title = "从 URL 安装模块",
            onDismiss = { urlDialogOpen = false },
            confirmButton = {
                SurgePillButton(
                    text = "安装",
                    filled = true,
                    enabled = url.trim().startsWith("http://", true) || url.trim().startsWith("https://", true),
                    onClick = {
                        urlDialogOpen = false
                        onInstallFromUrl(url.trim(), name.trim())
                    },
                )
            },
            dismissButton = { TextButton(onClick = { urlDialogOpen = false }) { Text("取消") } },
        ) {
            SurgeTextField(
                value = url,
                onValueChange = { url = it },
                label = "模块 URL",
                placeholder = "https://example.com/adblock.sgmodule",
                monospace = true,
            )
            SurgeTextField(
                value = name,
                onValueChange = { name = it },
                label = "自定义名称（可选）",
                placeholder = "留空自动读取模块标题（#!name）",
            )
        }
    }

    if (pasteDialogOpen) {
        var name by remember { mutableStateOf("") }
        var text by remember { mutableStateOf("") }
        ConcordDialog(
            title = "粘贴模块内容",
            onDismiss = { pasteDialogOpen = false },
            confirmButton = {
                SurgePillButton(
                    text = "安装",
                    filled = true,
                    enabled = text.isNotBlank(),
                    onClick = {
                        pasteDialogOpen = false
                        onInstallFromText(name.trim(), text)
                    },
                )
            },
            dismissButton = { TextButton(onClick = { pasteDialogOpen = false }) { Text("取消") } },
        ) {
            SurgeTextField(
                value = name,
                onValueChange = { name = it },
                label = "模块名称（可选）",
                placeholder = "留空自动读取模块标题（#!name）",
            )
            SurgeTextField(
                value = text,
                onValueChange = { text = it },
                label = "模块原文",
                placeholder = "#!name=My Module\n#!desc=...\n#!icon=https://...\n\n[MITM]\nhostname = %APPEND% ...",
                singleLine = false,
                minLines = 6,
                maxLines = 12,
                monospace = true,
            )
        }
    }

    selectedModule?.let { mod ->
        val latest = overview.modules.firstOrNull { it.name == mod.name } ?: mod
        LaunchedEffect(latest.name) {
            onLoadModuleArguments(latest.name)
            onLoadModuleView(latest.name)
        }
        val argsForModule = moduleArguments?.takeIf { it.moduleName == latest.name && it.specs.isNotEmpty() }
        val viewForModule = moduleView?.takeIf { it.moduleName == latest.name }
        ConcordSheet(
            title = latest.displayTitle,
            onDismiss = {
                selectedModule = null
                onClearModuleArguments()
                onClearModuleView()
            },
            skipPartiallyExpanded = true,
            leading = {
                ModuleIconBadge(
                    module = latest,
                    iconCache = iconCache,
                    proxyActive = proxyActive,
                    size = 38.dp,
                    shape = ConcordShapes.icon,
                )
            },
            bottomPadding = 0.dp,
        ) {
            Column(
                modifier = Modifier
                    .fillMaxWidth()
                    .verticalScroll(rememberScrollState())
                    .padding(bottom = 24.dp),
            ) {
                if (latest.description.isNotBlank()) {
                    Text(
                        text = latest.description,
                        style = MaterialTheme.typography.bodyMedium,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                        modifier = Modifier.padding(horizontal = 20.dp, vertical = 4.dp),
                    )
                }
                if (viewForModule?.asksConsent == true) {
                    Surface(
                        shape = SurgeInsetShape,
                        color = telemetry.caution.copy(alpha = SurgeAlpha.Tint),
                        modifier = Modifier
                            .fillMaxWidth()
                            .padding(horizontal = 16.dp, vertical = 6.dp),
                    ) {
                        Row(
                            modifier = Modifier.padding(12.dp),
                            verticalAlignment = Alignment.CenterVertically,
                            horizontalArrangement = Arrangement.spacedBy(8.dp),
                        ) {
                            Icon(
                                imageVector = Icons.Outlined.WarningAmber,
                                contentDescription = null,
                                tint = telemetry.caution,
                                modifier = Modifier.size(18.dp),
                            )
                            Text(
                                text = "高权限模块：会修改 DNS、Hosts、路由或跳过证书校验。",
                                style = MaterialTheme.typography.labelSmall,
                                color = telemetry.caution,
                            )
                        }
                    }
                }
                if (!latest.problem.isNullOrBlank()) {
                    Text(
                        text = "加载异常：${latest.problem}",
                        style = MaterialTheme.typography.bodySmall,
                        color = telemetry.critical,
                        modifier = Modifier.padding(horizontal = 20.dp, vertical = 4.dp),
                    )
                }
                Spacer(Modifier.height(6.dp))
                val details = buildList {
                    add("状态" to if (latest.enabled) (if (latest.inForce) "已启用（生效中）" else "已启用") else "已停用")
                    val fmt = viewForModule?.format.orEmpty()
                    if (fmt.isNotBlank()) add("格式" to fmt)
                    val cat = latest.category.ifBlank { viewForModule?.category.orEmpty() }
                    if (cat.isNotBlank()) add("分类" to cat)
                    if (latest.name != latest.displayTitle) add("标识" to latest.name)
                    if (latest.author.isNotBlank()) add("作者" to latest.author)
                    if (latest.path.isNotBlank()) add("文件" to latest.path)
                    if (latest.sourceUrl.isNotBlank()) add("来源" to latest.sourceUrl)
                }
                SurgeInsetGroup(modifier = Modifier.padding(horizontal = 14.dp)) {
                    details.forEachIndexed { idx, (key, value) ->
                        SurgeKeyValueRow(key, value, last = idx == details.lastIndex)
                    }
                }
                Spacer(Modifier.height(10.dp))
                val detailSummary = when {
                    moduleViewLoading && viewForModule == null -> "正在解析模块规则、重写、脚本与忽略行…"
                    viewForModule != null && viewForModule.error == null -> buildString {
                        append("规则 ${viewForModule.rules.size} · 重写 ${viewForModule.rewrites.size} · 脚本 ${viewForModule.scripts.size}")
                        if (viewForModule.ignored.isNotEmpty()) append(" · 忽略 ${viewForModule.ignored.size}")
                        if (viewForModule.issues.isNotEmpty()) append(" · 问题 ${viewForModule.issues.size}")
                    }
                    else -> "查看生效规则、重写、脚本、远程资源状态与忽略警告"
                }
                SheetRow(
                    icon = Icons.Outlined.Info,
                    title = "模块解析详情",
                    summary = detailSummary,
                ) {
                    selectedModule = null
                    detailSheetModule = latest
                }
                if (argsForModule != null) {
                    val customizedCount = argsForModule.specs.count { spec -> spec.name in argsForModule.currentValues }
                    SheetRow(
                        icon = Icons.Outlined.Tune,
                        title = "参数",
                        summary = if (customizedCount > 0) {
                            "共 ${argsForModule.specs.size} 项 · 已自定义 $customizedCount 项"
                        } else {
                            "共 ${argsForModule.specs.size} 项参数"
                        },
                    ) {
                        selectedModule = null
                        onOpenModuleArguments(latest.name, latest.displayTitle)
                    }
                }
                SheetRow(
                    icon = Icons.Outlined.Refresh,
                    title = if (latest.sourceUrl.isNotBlank()) "更新模块与远程脚本" else "刷新远程脚本资源",
                    summary = if (latest.sourceUrl.isNotBlank()) "重新下载模块文件、图标与引用脚本" else "让核心拉取模块引用的远程脚本",
                ) {
                    selectedModule = null
                    onClearModuleArguments()
                    onClearModuleView()
                    onUpdateModule(latest.name)
                }
                SheetRow(
                    icon = Icons.Outlined.Delete,
                    title = "删除模块",
                    summary = "从当前配置移除并清理本地模块文件",
                    destructive = true,
                ) {
                    selectedModule = null
                    onClearModuleArguments()
                    onClearModuleView()
                    deleteConfirmTarget = latest
                }
            }
        }
    }

    detailSheetModule?.let { mod ->
        val view = moduleView?.takeIf { it.moduleName == mod.name }
        ModuleViewDetailSheet(
            moduleTitle = mod.displayTitle,
            view = view,
            loading = moduleViewLoading && view == null,
            onDismiss = {
                detailSheetModule = null
                onClearModuleView()
            },
        )
    }

    if (policySheetOpen) {
        ModulePolicyMappingSheet(
            currentPolicy = modulePolicy,
            availableTargets = availablePolicyTargets,
            onDismiss = { policySheetOpen = false },
            onSave = { updated ->
                policySheetOpen = false
                onSaveModulePolicy(updated)
            },
        )
    }

    pendingConsentModule?.let { consent ->
        val mod = consent.module
        val digestTag = consent.contentSha256.take(12)
        // Use standalone ConcordDialog (not ConfirmDialog) so clicking Confirm invokes
        // onConfirmConsentEnable directly without calling onDismissConsentEnable first.
        ConcordDialog(
            title = "启用高权限模块「${mod.displayTitle}」？",
            onDismiss = onDismissConsentEnable,
            dismissOnClickOutside = false,
            confirmButton = {
                SurgePillButton(
                    text = "确认启用",
                    filled = true,
                    onClick = { onConfirmConsentEnable(mod.name, consent.contentSha256) },
                )
            },
            dismissButton = {
                TextButton(onClick = onDismissConsentEnable) { Text("取消") }
            },
        ) {
            Text(
                text = "核心检测到该模块会修改全局 DNS、Hosts、路由策略、跳过服务器证书校验或扩大解密范围，可能影响当前配置的非重写流量。\n\n模块版本摘要：$digestTag\n确认信任并启用此模块？",
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
            )
        }
    }

    deleteConfirmTarget?.let { target ->
        ConfirmDialog(
            title = "删除模块「${target.displayTitle}」？",
            text = "将从当前配置文件的 mitm.modules 中移除该模块并重新加载配置。",
            confirm = "删除",
            onDismiss = { deleteConfirmTarget = null },
            onConfirm = { onDeleteModule(target.name) },
        )
    }
}

@Composable
private fun ModuleIconBadge(
    module: MitmModuleItem,
    iconCache: ModuleIconCache,
    proxyActive: Boolean,
    size: Dp = 34.dp,
    shape: Shape = ConcordShapes.icon,
) {
    val reducedMotion = LocalReducedMotion.current
    val hasRemoteOrCachedIcon = module.iconPath.isNotBlank() || module.iconUrl.isNotBlank()
    // Granular per-module version so invalidating one module does not recompose all other icons.
    val cacheVersion = iconCache.versionFor(module.iconPath, module.iconUrl)
    var bitmap by remember(module.iconPath, module.iconUrl) {
        mutableStateOf(
            if (hasRemoteOrCachedIcon) iconCache.getCached(module.iconPath, module.iconUrl) else null,
        )
    }

    LaunchedEffect(module.iconPath, module.iconUrl, proxyActive, cacheVersion) {
        if (!hasRemoteOrCachedIcon) {
            bitmap = null
            return@LaunchedEffect
        }
        val loaded = iconCache.load(module.iconPath, module.iconUrl)
        if (loaded != null) {
            bitmap = loaded
        }
    }

    val hasProblem = !module.problem.isNullOrBlank()
    val fallbackColor = when {
        hasProblem -> MaterialTheme.telemetryColors.critical
        !module.enabled -> Color.Unspecified
        else -> parseModuleHexColor(module.iconColor) ?: Color.Unspecified
    }
    val disabledFilter = remember {
        ColorFilter.colorMatrix(ColorMatrix().apply { setToSaturation(0.35f) })
    }

    Box(modifier = Modifier.size(size)) {
        Crossfade(
            targetState = bitmap,
            animationSpec = tween(
                durationMillis = if (reducedMotion) 0 else SurgeMotion.MicroMs,
                easing = SurgeMotion.SnappyOutCurve,
            ),
            label = "moduleIcon",
        ) { img ->
            if (img != null) {
                Box(
                    contentAlignment = Alignment.Center,
                    modifier = Modifier
                        .fillMaxSize()
                        .clip(shape)
                        .background(MaterialTheme.colorScheme.surfaceContainerHigh),
                ) {
                    Image(
                        bitmap = img,
                        contentDescription = null,
                        contentScale = ContentScale.Fit,
                        colorFilter = if (module.enabled) null else disabledFilter,
                        modifier = Modifier
                            .fillMaxSize()
                            .alpha(if (module.enabled) 1f else 0.6f),
                    )
                }
            } else {
                SurgeIconTile(
                    icon = Icons.Outlined.Extension,
                    color = fallbackColor,
                    size = size,
                    shape = shape,
                )
            }
        }
        if (hasProblem && bitmap != null) {
            Box(
                modifier = Modifier
                    .align(Alignment.BottomEnd)
                    .size(10.dp)
                    .clip(CircleShape)
                    .background(MaterialTheme.colorScheme.surfaceContainer)
                    .padding(1.5.dp)
                    .clip(CircleShape)
                    .background(MaterialTheme.telemetryColors.critical),
            )
        }
    }
}

internal fun parseModuleHexColor(raw: String): Color? {
    val hex = raw.trim().removePrefix("#").removePrefix("0x").removePrefix("0X")
    val argb = when (hex.length) {
        3 -> {
            val r = hex[0].digitToIntOrNull(16) ?: return null
            val g = hex[1].digitToIntOrNull(16) ?: return null
            val b = hex[2].digitToIntOrNull(16) ?: return null
            (0xFFL shl 24) or ((r * 17L) shl 16) or ((g * 17L) shl 8) or (b * 17L)
        }
        6 -> {
            val rgb = hex.toLongOrNull(16) ?: return null
            (0xFFL shl 24) or rgb
        }
        8 -> hex.toLongOrNull(16) ?: return null
        else -> return null
    }
    return Color(argb.toInt())
}

@Composable
fun ModuleArgumentsScreen(
    moduleTitle: String,
    state: MitmModuleArgumentsState?,
    loading: Boolean,
    saving: Boolean,
    saveError: String?,
    onBack: () -> Unit,
    onSave: (Map<String, String>) -> Unit,
) {
    val specs = state?.specs.orEmpty()
    val defaultValues = remember(specs) {
        specs.associate { spec -> spec.name to defaultValueForSpec(spec) }
    }
    var draftValues by remember(state?.moduleName, specs, state?.currentValues) {
        mutableStateOf(
            specs.associate { spec ->
                spec.name to initialValueForSpec(spec, state?.currentValues.orEmpty())
            },
        )
    }
    val allAtDefault = remember(draftValues, defaultValues) {
        specs.all { spec -> (draftValues[spec.name] ?: "") == (defaultValues[spec.name] ?: "") }
    }

    SurgeSecondaryPage(
        title = "模块参数",
        subtitle = moduleTitle.ifBlank { state?.moduleName },
        onBack = onBack,
        bottomBar = {
            if (!loading && specs.isNotEmpty()) {
                Surface(
                    color = MaterialTheme.colorScheme.background,
                    contentColor = MaterialTheme.colorScheme.onBackground,
                ) {
                    Column(modifier = Modifier.fillMaxWidth()) {
                        ThinDivider()
                        Row(
                            modifier = Modifier
                                .fillMaxWidth()
                                .navigationBarsPadding()
                                .padding(horizontal = 16.dp, vertical = 12.dp),
                            verticalAlignment = Alignment.CenterVertically,
                            horizontalArrangement = Arrangement.spacedBy(12.dp),
                        ) {
                            TextButton(
                                enabled = !saving && !allAtDefault,
                                onClick = { draftValues = defaultValues },
                            ) {
                                Text("恢复默认")
                            }
                            Spacer(Modifier.weight(1f))
                            SurgePillButton(
                                text = if (saving) "保存中…" else "保存",
                                filled = true,
                                enabled = !saving,
                                onClick = { onSave(draftValues) },
                            )
                        }
                    }
                }
            }
        },
    ) { innerPadding ->
        Column(modifier = Modifier.fillMaxSize().padding(innerPadding)) {
            if (saving) LinearProgressIndicator(modifier = Modifier.fillMaxWidth())
            when {
                loading -> EmptyState("正在读取模块参数", loading = true)
                state == null || !state.error.isNullOrBlank() -> EmptyState(
                    title = "无法读取模块参数",
                    summary = state?.error ?: "模块内容不可读",
                    icon = Icons.Outlined.Tune,
                )
                specs.isEmpty() -> EmptyState(
                    title = "该模块没有可配置参数",
                    icon = Icons.Outlined.Tune,
                )
                else -> LazyColumn(
                    modifier = Modifier.fillMaxSize(),
                    contentPadding = PaddingValues(start = 16.dp, end = 16.dp, top = 8.dp, bottom = 24.dp),
                    verticalArrangement = Arrangement.spacedBy(16.dp),
                ) {
                    if (!saveError.isNullOrBlank()) {
                        item(key = "save_error", contentType = "save_error") {
                            ConcordCard {
                                Text(
                                    text = saveError,
                                    style = MaterialTheme.typography.bodySmall,
                                    color = MaterialTheme.colorScheme.error,
                                    modifier = Modifier.fillMaxWidth().padding(16.dp),
                                )
                            }
                        }
                    }
                    item(key = "arguments_form", contentType = "arguments_form") {
                        val footer = buildString {
                            if (state.argumentsDesc.isNotBlank()) {
                                append(state.argumentsDesc)
                                append("\n")
                            }
                            append("修改完成后点击「保存」，将一次性校验并应用到当前配置。")
                        }
                        SurgeInsetGroup(
                            title = "参数配置 (${specs.size})",
                            footer = footer,
                        ) {
                            specs.forEachIndexed { index, spec ->
                                val currentVal = draftValues[spec.name] ?: defaultValues[spec.name].orEmpty()
                                when (spec.kind) {
                                    MitmModuleArgumentKind.SWITCH -> {
                                        SurgeFormSwitchRow(
                                            title = spec.displayLabel,
                                            subtitle = spec.desc,
                                            checked = currentVal.equals("true", ignoreCase = true),
                                            enabled = !saving,
                                            onCheckedChange = { checked ->
                                                draftValues = draftValues + (spec.name to checked.toString())
                                            },
                                        )
                                    }
                                    MitmModuleArgumentKind.SELECT -> {
                                        val options = spec.options.ifEmpty { listOf(currentVal) }
                                        val selected = if (currentVal in options) currentVal else options.first()
                                        SurgeFormPickerRow(
                                            title = spec.displayLabel,
                                            subtitle = spec.desc,
                                            selected = selected,
                                            options = options,
                                            optionLabel = { it },
                                            enabled = !saving,
                                            onSelect = { chosen ->
                                                draftValues = draftValues + (spec.name to chosen)
                                            },
                                        )
                                    }
                                    MitmModuleArgumentKind.TEXT -> {
                                        SurgeFormTextRow(
                                            label = spec.displayLabel,
                                            value = currentVal,
                                            onValueChange = { next ->
                                                draftValues = draftValues + (spec.name to next)
                                            },
                                            placeholder = spec.defaultValue.ifBlank { "留空使用默认" },
                                            subtitle = spec.desc,
                                            enabled = !saving,
                                            keyboardOptions = if (spec.number) {
                                                KeyboardOptions(keyboardType = KeyboardType.Number)
                                            } else {
                                                KeyboardOptions.Default
                                            },
                                        )
                                    }
                                }
                                if (index < specs.lastIndex) {
                                    SurgeIndentedDivider(start = 16.dp, end = 16.dp)
                                }
                            }
                        }
                    }
                }
            }
        }
    }
}

private fun defaultValueForSpec(spec: MitmModuleArgumentSpec): String = when (spec.kind) {
    MitmModuleArgumentKind.SWITCH ->
        if (spec.defaultValue.trim().equals("true", ignoreCase = true)) "true" else "false"
    MitmModuleArgumentKind.SELECT ->
        if (spec.defaultValue in spec.options) spec.defaultValue else spec.options.firstOrNull().orEmpty()
    MitmModuleArgumentKind.TEXT -> spec.defaultValue
}

private fun initialValueForSpec(
    spec: MitmModuleArgumentSpec,
    saved: Map<String, String>,
): String {
    val raw = saved[spec.name]
    return when (spec.kind) {
        MitmModuleArgumentKind.SWITCH -> when (raw?.trim()?.lowercase()) {
            "true" -> "true"
            "false" -> "false"
            else -> defaultValueForSpec(spec)
        }
        MitmModuleArgumentKind.SELECT ->
            if (raw != null && raw in spec.options) raw else defaultValueForSpec(spec)
        MitmModuleArgumentKind.TEXT -> raw ?: spec.defaultValue
    }
}

@Composable
private fun ModuleViewDetailSheet(
    moduleTitle: String,
    view: MitmModuleViewInfo?,
    loading: Boolean,
    onDismiss: () -> Unit,
) {
    val telemetry = MaterialTheme.telemetryColors
    ConcordSheet(
        title = "解析详情 · $moduleTitle",
        onDismiss = onDismiss,
        skipPartiallyExpanded = true,
        bottomPadding = 0.dp,
    ) {
        Column(
            modifier = Modifier
                .fillMaxWidth()
                .verticalScroll(rememberScrollState())
                .padding(start = 16.dp, end = 16.dp, bottom = 28.dp),
            verticalArrangement = Arrangement.spacedBy(14.dp),
        ) {
            when {
                loading -> {
                    Text(
                        text = "正在通过内核 mitm.readModule 解析模块…",
                        style = MaterialTheme.typography.bodyMedium,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                }

                view == null || !view.error.isNullOrBlank() -> {
                    Text(
                        text = view?.error ?: "无法读取模块详情",
                        style = MaterialTheme.typography.bodyMedium,
                        color = telemetry.critical,
                    )
                }

                else -> {
                    SurgeInsetGroup(title = "元信息") {
                        SurgeKeyValueRow("格式", view.format.ifBlank { "未知" })
                        if (view.category.isNotBlank()) SurgeKeyValueRow("分类", view.category)
                        if (view.author.isNotBlank()) SurgeKeyValueRow("作者", view.author)
                        if (view.requirement.isNotBlank()) SurgeKeyValueRow("运行条件", view.requirement)
                        if (view.system.isNotBlank()) SurgeKeyValueRow("声明平台", view.system)
                        if (!view.offReason.isNullOrBlank()) SurgeKeyValueRow("未生效原因", view.offReason!!)
                        SurgeKeyValueRow(
                            "权限影响",
                            if (view.asksConsent) "高权限（改写 DNS/路由/证书校验）" else "仅限模块自身规则与重写",
                            last = true,
                        )
                    }

                    if (view.hostnames.isNotEmpty()) {
                        SurgeInsetGroup(title = "MITM Hostname (${view.hostnames.size})") {
                            Text(
                                text = view.hostnames.joinToString(", "),
                                style = MaterialTheme.typography.bodySmall,
                                fontFamily = FontFamily.Monospace,
                                modifier = Modifier.padding(14.dp),
                            )
                        }
                    }

                    if (view.resources.isNotEmpty()) {
                        SurgeInsetGroup(title = "远程脚本与资源状态 (${view.resources.size})") {
                            view.resources.forEachIndexed { idx, res ->
                                val stateColor = when (res.state.lowercase()) {
                                    "ok" -> telemetry.healthy
                                    "fetching" -> telemetry.caution
                                    "failed", "missing" -> telemetry.critical
                                    else -> MaterialTheme.colorScheme.onSurfaceVariant
                                }
                                Column(
                                    modifier = Modifier
                                        .fillMaxWidth()
                                        .padding(horizontal = 14.dp, vertical = 10.dp),
                                    verticalArrangement = Arrangement.spacedBy(3.dp),
                                ) {
                                    Row(
                                        verticalAlignment = Alignment.CenterVertically,
                                        horizontalArrangement = Arrangement.spacedBy(6.dp),
                                    ) {
                                        MiniTag(res.kind.ifBlank { "resource" }, MaterialTheme.colorScheme.onSurfaceVariant)
                                        Text(
                                            text = res.state,
                                            style = MaterialTheme.typography.labelSmall,
                                            color = stateColor,
                                            fontWeight = FontWeight.SemiBold,
                                        )
                                    }
                                    Text(
                                        text = res.url,
                                        style = MaterialTheme.typography.bodySmall,
                                        fontFamily = FontFamily.Monospace,
                                        maxLines = 2,
                                        overflow = TextOverflow.Ellipsis,
                                    )
                                    if (!res.error.isNullOrBlank()) {
                                        Text(
                                            text = "错误：${res.error}",
                                            style = MaterialTheme.typography.labelSmall,
                                            color = telemetry.critical,
                                        )
                                    }
                                }
                                if (idx < view.resources.lastIndex) SurgeIndentedDivider(start = 14.dp, end = 14.dp)
                            }
                        }
                    }

                    if (view.scripts.isNotEmpty()) {
                        SurgeInsetGroup(title = "脚本 (${view.scripts.size})") {
                            view.scripts.forEachIndexed { idx, script ->
                                Column(
                                    modifier = Modifier
                                        .fillMaxWidth()
                                        .padding(horizontal = 14.dp, vertical = 10.dp),
                                    verticalArrangement = Arrangement.spacedBy(3.dp),
                                ) {
                                    Row(
                                        verticalAlignment = Alignment.CenterVertically,
                                        horizontalArrangement = Arrangement.spacedBy(6.dp),
                                    ) {
                                        Text(
                                            text = script.name,
                                            style = MaterialTheme.typography.bodyMedium,
                                            fontWeight = FontWeight.Medium,
                                            modifier = Modifier.weight(1f),
                                        )
                                        MiniTag(script.kind.label, telemetry.encrypted)
                                    }
                                    val detail = script.pattern ?: script.cronexp ?: script.event ?: script.path
                                    if (detail.isNotBlank()) {
                                        Text(
                                            text = detail,
                                            style = MaterialTheme.typography.labelSmall,
                                            fontFamily = FontFamily.Monospace,
                                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                                            maxLines = 2,
                                            overflow = TextOverflow.Ellipsis,
                                        )
                                    }
                                }
                                if (idx < view.scripts.lastIndex) SurgeIndentedDivider(start = 14.dp, end = 14.dp)
                            }
                        }
                    }

                    if (view.rewrites.isNotEmpty()) {
                        SurgeInsetGroup(title = "重写与本地映射 (${view.rewrites.size})") {
                            view.rewrites.take(40).forEachIndexed { idx, rw ->
                                Column(
                                    modifier = Modifier
                                        .fillMaxWidth()
                                        .padding(horizontal = 14.dp, vertical = 8.dp),
                                    verticalArrangement = Arrangement.spacedBy(2.dp),
                                ) {
                                    MiniTag(rw.section, telemetry.flow)
                                    Text(
                                        text = rw.summary,
                                        style = MaterialTheme.typography.bodySmall,
                                        fontFamily = FontFamily.Monospace,
                                        maxLines = 3,
                                        overflow = TextOverflow.Ellipsis,
                                    )
                                }
                                if (idx < minOf(view.rewrites.size, 40) - 1) SurgeIndentedDivider(start = 14.dp, end = 14.dp)
                            }
                            if (view.rewrites.size > 40) {
                                Text(
                                    text = "…另有 ${view.rewrites.size - 40} 条",
                                    style = MaterialTheme.typography.labelSmall,
                                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                                    modifier = Modifier.padding(14.dp),
                                )
                            }
                        }
                    }

                    if (view.rules.isNotEmpty()) {
                        SurgeInsetGroup(title = "分流规则 (${view.rules.size})") {
                            view.rules.take(40).forEachIndexed { idx, r ->
                                Row(
                                    modifier = Modifier
                                        .fillMaxWidth()
                                        .padding(horizontal = 14.dp, vertical = 8.dp),
                                    verticalAlignment = Alignment.CenterVertically,
                                    horizontalArrangement = Arrangement.spacedBy(8.dp),
                                ) {
                                    Text(
                                        text = r.rule,
                                        style = MaterialTheme.typography.bodySmall,
                                        fontFamily = FontFamily.Monospace,
                                        modifier = Modifier.weight(1f),
                                        maxLines = 2,
                                        overflow = TextOverflow.Ellipsis,
                                    )
                                    if (r.policy.isNotBlank()) {
                                        MiniTag(r.policy, telemetry.flow)
                                    }
                                }
                                if (idx < minOf(view.rules.size, 40) - 1) SurgeIndentedDivider(start = 14.dp, end = 14.dp)
                            }
                            if (view.rules.size > 40) {
                                Text(
                                    text = "…另有 ${view.rules.size - 40} 条规则",
                                    style = MaterialTheme.typography.labelSmall,
                                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                                    modifier = Modifier.padding(14.dp),
                                )
                            }
                        }
                    }

                    if (view.refusedRules.isNotEmpty()) {
                        SurgeInsetGroup(
                            title = "被拒绝的规则 (${view.refusedRules.size})",
                            footer = "可在「模块策略映射 (module-policy)」中为模块使用的策略名绑定有效策略组。",
                        ) {
                            view.refusedRules.forEachIndexed { idx, line ->
                                Text(
                                    text = line,
                                    style = MaterialTheme.typography.bodySmall,
                                    fontFamily = FontFamily.Monospace,
                                    color = telemetry.caution,
                                    modifier = Modifier.padding(horizontal = 14.dp, vertical = 8.dp),
                                )
                                if (idx < view.refusedRules.lastIndex) SurgeIndentedDivider(start = 14.dp, end = 14.dp)
                            }
                        }
                    }

                    if (view.issues.isNotEmpty()) {
                        SurgeInsetGroup(title = "解析错误 (${view.issues.size})") {
                            view.issues.forEachIndexed { idx, issue ->
                                Column(
                                    modifier = Modifier
                                        .fillMaxWidth()
                                        .padding(horizontal = 14.dp, vertical = 8.dp),
                                    verticalArrangement = Arrangement.spacedBy(2.dp),
                                ) {
                                    Text(
                                        text = "${issue.section} · 第 ${issue.index} 行 (${issue.kind})",
                                        style = MaterialTheme.typography.labelSmall,
                                        color = telemetry.critical,
                                        fontWeight = FontWeight.SemiBold,
                                    )
                                    Text(
                                        text = issue.message,
                                        style = MaterialTheme.typography.bodySmall,
                                    )
                                }
                                if (idx < view.issues.lastIndex) SurgeIndentedDivider(start = 14.dp, end = 14.dp)
                            }
                        }
                    }

                    if (view.ignored.isNotEmpty()) {
                        SurgeInsetGroup(
                            title = "已忽略行 (${view.ignored.size})",
                            footer = "这些行在 Concord 内核中不生效，可能是原客户端专有配置或条件未满足。",
                        ) {
                            view.ignored.take(50).forEachIndexed { idx, ig ->
                                Column(
                                    modifier = Modifier
                                        .fillMaxWidth()
                                        .padding(horizontal = 14.dp, vertical = 8.dp),
                                    verticalArrangement = Arrangement.spacedBy(2.dp),
                                ) {
                                    Text(
                                        text = "第 ${ig.line} 行 · ${ig.reasonLabel.ifBlank { ig.reason }}",
                                        style = MaterialTheme.typography.labelSmall,
                                        color = telemetry.caution,
                                        fontWeight = FontWeight.Medium,
                                    )
                                    if (ig.text.isNotBlank()) {
                                        Text(
                                            text = ig.text,
                                            style = MaterialTheme.typography.bodySmall,
                                            fontFamily = FontFamily.Monospace,
                                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                                            maxLines = 2,
                                            overflow = TextOverflow.Ellipsis,
                                        )
                                    }
                                }
                                if (idx < minOf(view.ignored.size, 50) - 1) SurgeIndentedDivider(start = 14.dp, end = 14.dp)
                            }
                        }
                    }
                }
            }
        }
    }
}

@Composable
private fun ModulePolicyMappingSheet(
    currentPolicy: Map<String, String>,
    availableTargets: List<String>,
    onDismiss: () -> Unit,
    onSave: (Map<String, String>) -> Unit,
) {
    var draftMap by remember(currentPolicy) { mutableStateOf(LinkedHashMap(currentPolicy)) }
    var newPolicyName by remember { mutableStateOf("") }
    var newTarget by remember { mutableStateOf(availableTargets.firstOrNull() ?: "PROXY") }
    var targetPickerOpen by remember { mutableStateOf(false) }

    ConcordSheet(
        title = "模块策略映射 (module-policy)",
        onDismiss = onDismiss,
        skipPartiallyExpanded = true,
        bottomPadding = 0.dp,
    ) {
        Column(
            modifier = Modifier
                .fillMaxWidth()
                .verticalScroll(rememberScrollState())
                .padding(start = 16.dp, end = 16.dp, bottom = 24.dp),
            verticalArrangement = Arrangement.spacedBy(14.dp),
        ) {
            Text(
                text = "当 Surge/Loon 模块中的规则引用了未在当前配置定义的策略名（如 PROXY、Apple、Emby）时，在此将其映射到你的策略组或节点。",
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
            )

            if (draftMap.isEmpty()) {
                Surface(
                    shape = SurgeInsetShape,
                    color = MaterialTheme.colorScheme.surfaceContainerHigh,
                    modifier = Modifier.fillMaxWidth(),
                ) {
                    Text(
                        text = "暂无策略映射",
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                        modifier = Modifier.padding(14.dp),
                    )
                }
            } else {
                SurgeInsetGroup(title = "已配置映射 (${draftMap.size})") {
                    val entries = draftMap.entries.toList()
                    entries.forEachIndexed { idx, (src, dst) ->
                        Row(
                            modifier = Modifier
                                .fillMaxWidth()
                                .padding(start = 14.dp, end = 8.dp, top = 10.dp, bottom = 10.dp),
                            verticalAlignment = Alignment.CenterVertically,
                        ) {
                            Icon(
                                imageVector = Icons.AutoMirrored.Outlined.AltRoute,
                                contentDescription = null,
                                tint = MaterialTheme.colorScheme.onSurfaceVariant,
                                modifier = Modifier.size(18.dp),
                            )
                            Spacer(Modifier.width(10.dp))
                            Text(
                                text = "$src  →  $dst",
                                style = MaterialTheme.typography.bodyMedium,
                                modifier = Modifier.weight(1f),
                                maxLines = 1,
                                overflow = TextOverflow.Ellipsis,
                            )
                            SurgeQuietAction(
                                text = "删除",
                                onClick = {
                                    val next = LinkedHashMap(draftMap)
                                    next.remove(src)
                                    draftMap = next
                                },
                            )
                        }
                        if (idx < entries.lastIndex) SurgeIndentedDivider(start = 14.dp, end = 14.dp)
                    }
                }
            }

            SurgeTextField(
                value = newPolicyName,
                onValueChange = { newPolicyName = it },
                label = "模块原策略名",
                placeholder = "例如 PROXY、Streaming",
            )
            Row(
                modifier = Modifier.fillMaxWidth(),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(8.dp),
            ) {
                SurgeTextField(
                    value = newTarget,
                    onValueChange = { newTarget = it },
                    label = "映射目标策略",
                    placeholder = "例如 节点选择、DIRECT",
                    modifier = Modifier.weight(1f),
                )
                if (availableTargets.isNotEmpty()) {
                    SurgeQuietAction(text = "选择", onClick = { targetPickerOpen = true })
                }
            }

            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.SpaceBetween,
                verticalAlignment = Alignment.CenterVertically,
            ) {
                SurgePillButton(
                    text = "添加映射",
                    enabled = newPolicyName.trim().isNotEmpty() && newTarget.trim().isNotEmpty(),
                    onClick = {
                        val next = LinkedHashMap(draftMap)
                        next[newPolicyName.trim()] = newTarget.trim()
                        draftMap = next
                        newPolicyName = ""
                    },
                )
                SurgePillButton(
                    text = "保存生效",
                    filled = true,
                    onClick = { onSave(draftMap) },
                )
            }
        }
    }

    if (targetPickerOpen) {
        ConcordDialog(
            title = "选择目标策略",
            onDismiss = { targetPickerOpen = false },
            confirmButton = { TextButton(onClick = { targetPickerOpen = false }) { Text("关闭") } },
        ) {
            Column(
                modifier = Modifier
                    .fillMaxWidth()
                    .verticalScroll(rememberScrollState()),
                verticalArrangement = Arrangement.spacedBy(4.dp),
            ) {
                availableTargets.forEach { target ->
                    SurgeGroupedRow(
                        title = target,
                        divider = false,
                        onClick = {
                            newTarget = target
                            targetPickerOpen = false
                        },
                    )
                }
            }
        }
    }
}
