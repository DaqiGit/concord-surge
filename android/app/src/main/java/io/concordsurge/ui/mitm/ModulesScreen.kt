package io.concordsurge.ui.mitm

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
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.outlined.Code
import androidx.compose.material.icons.outlined.Delete
import androidx.compose.material.icons.outlined.FileOpen
import androidx.compose.material.icons.outlined.Link
import androidx.compose.material.icons.outlined.Refresh
import androidx.compose.material.icons.rounded.Add
import androidx.compose.material.icons.rounded.Extension
import androidx.compose.material3.Icon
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
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import io.concordsurge.shared.model.MitmModuleItem
import io.concordsurge.shared.model.MitmModulesOverview
import io.concordsurge.ui.ConcordDialog
import io.concordsurge.ui.ConcordSheet
import io.concordsurge.ui.ConfirmDialog
import io.concordsurge.ui.ListBottomPadding
import io.concordsurge.ui.MiniTag
import io.concordsurge.ui.SheetRow
import io.concordsurge.ui.SurgeCardSurface
import io.concordsurge.ui.SurgeChevron
import io.concordsurge.ui.SurgeCircleButton
import io.concordsurge.ui.SurgeGroupedRow
import io.concordsurge.ui.SurgeIconTile
import io.concordsurge.ui.SurgeIndentedDivider
import io.concordsurge.ui.SurgeInsetGroup
import io.concordsurge.ui.SurgeKeyValueRow
import io.concordsurge.ui.SurgePillButton
import io.concordsurge.ui.SurgeSearchBar
import io.concordsurge.ui.SurgeSecondaryPage
import io.concordsurge.ui.SurgeSwitch
import io.concordsurge.ui.SurgeTextField
import io.concordsurge.ui.YamlErrorBanner
import io.concordsurge.ui.theme.SurgePalette

@Composable
fun ModulesScreen(
    overview: MitmModulesOverview,
    busy: Boolean,
    onBack: () -> Unit,
    onInstallFromUrl: (url: String, customName: String) -> Unit,
    onInstallFromText: (name: String, text: String) -> Unit,
    onImportLocalFile: () -> Unit,
    onToggleEnabled: (name: String, enabled: Boolean) -> Unit,
    onUpdateModule: (name: String) -> Unit,
    onDeleteModule: (name: String) -> Unit,
    onOpenEditor: () -> Unit,
) {
    var addSheetOpen by remember { mutableStateOf(false) }
    var urlDialogOpen by remember { mutableStateOf(false) }
    var pasteDialogOpen by remember { mutableStateOf(false) }
    var selectedModule by remember { mutableStateOf<MitmModuleItem?>(null) }
    var deleteConfirmName by remember { mutableStateOf<String?>(null) }
    var search by rememberSaveable { mutableStateOf("") }

    val editable = overview.yamlParseError == null
    val activeCount = remember(overview.modules) { overview.modules.count { it.enabled } }
    val shownModules = remember(overview.modules, search) {
        val needle = search.trim()
        if (needle.isEmpty()) overview.modules else overview.modules.filter {
            it.name.contains(needle, ignoreCase = true) ||
                it.description.contains(needle, ignoreCase = true) ||
                it.author.contains(needle, ignoreCase = true)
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
                verticalArrangement = Arrangement.spacedBy(18.dp),
            ) {
                overview.yamlParseError?.let { error ->
                    item(key = "yaml_error") { YamlErrorBanner(error, onOpenEditor) }
                }

                // Surge 6 Hero card
                item(key = "hero") {
                    SurgeCardSurface(glow = SurgePalette.purple) {
                        Column(modifier = Modifier.fillMaxWidth().padding(18.dp)) {
                            Row(verticalAlignment = Alignment.CenterVertically) {
                                SurgeIconTile(
                                    icon = Icons.Rounded.Extension,
                                    color = SurgePalette.purple,
                                    endColor = Color(0xFF6B21A8),
                                    size = 50.dp,
                                    shape = RoundedCornerShape(14.dp),
                                )
                                Spacer(Modifier.weight(1f))
                                MiniTag("已启用 $activeCount / ${overview.modules.size}", SurgePalette.purple)
                            }
                            Spacer(Modifier.height(14.dp))
                            Text("模块", fontSize = 22.sp, fontWeight = FontWeight.Bold)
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
                                modifier = Modifier.size(22.dp).background(SurgePalette.green, CircleShape),
                            ) {
                                Icon(Icons.Rounded.Add, contentDescription = null, tint = Color.Black, modifier = Modifier.size(16.dp))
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

                if (overview.modules.size >= 5) {
                    item(key = "search") {
                        SurgeSearchBar(
                            query = search,
                            placeholder = "搜索模块名称、描述或作者",
                            onChange = { search = it },
                        )
                    }
                }

                if (shownModules.isNotEmpty()) {
                    item(key = "modules_list") {
                        SurgeInsetGroup(
                            title = "已安装模块 (${shownModules.size})",
                            footer = "模块可覆盖当前配置的 MITM 主机名、重写规则、脚本、分流规则与本地映射。确保已在「配置 → 捕获 → MitM」中启用并信任 CA 证书。",
                        ) {
                            shownModules.forEachIndexed { index, mod ->
                                val summary = when {
                                    !mod.problem.isNullOrBlank() -> "异常：${mod.problem}"
                                    mod.description.isNotBlank() -> mod.description
                                    mod.sourceUrl.isNotBlank() -> mod.sourceUrl
                                    mod.path.isNotBlank() -> mod.path
                                    mod.hasInlineText -> "内联模块文本"
                                    else -> null
                                }
                                SurgeGroupedRow(
                                    title = mod.name,
                                    subtitle = summary,
                                    icon = Icons.Rounded.Extension,
                                    iconColor = when {
                                        !mod.problem.isNullOrBlank() -> Color(0xFFFF453A)
                                        mod.enabled -> SurgePalette.purple
                                        else -> SurgePalette.gray
                                    },
                                    divider = index < shownModules.lastIndex,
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
                iconColor = SurgePalette.blue,
            ) {
                addSheetOpen = false
                urlDialogOpen = true
            }
            SheetRow(
                icon = Icons.Outlined.FileOpen,
                title = "导入本地文件",
                summary = "选择手机里的 .sgmodule / .plugin / .stoverride 文件",
                iconColor = SurgePalette.indigo,
            ) {
                addSheetOpen = false
                onImportLocalFile()
            }
            SheetRow(
                icon = Icons.Outlined.Code,
                title = "粘贴模块文本",
                summary = "直接粘贴模块原文内容并安装",
                iconColor = SurgePalette.purple,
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
                placeholder = "留空自动读取 #!name",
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
                placeholder = "留空自动读取 #!name",
            )
            SurgeTextField(
                value = text,
                onValueChange = { text = it },
                label = "模块原文",
                placeholder = "#!name=My Module\n#!desc=...\n\n[MITM]\nhostname = %APPEND% ...",
                singleLine = false,
                minLines = 6,
                maxLines = 12,
                monospace = true,
            )
        }
    }

    selectedModule?.let { mod ->
        val latest = overview.modules.firstOrNull { it.name == mod.name } ?: mod
        ConcordSheet(title = latest.name, onDismiss = { selectedModule = null }) {
            if (latest.description.isNotBlank()) {
                Text(
                    text = latest.description,
                    style = MaterialTheme.typography.bodyMedium,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                    modifier = Modifier.padding(horizontal = 20.dp, vertical = 4.dp),
                )
            }
            if (!latest.problem.isNullOrBlank()) {
                Text(
                    text = "加载异常：${latest.problem}",
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.error,
                    modifier = Modifier.padding(horizontal = 20.dp, vertical = 4.dp),
                )
            }
            Spacer(Modifier.height(6.dp))
            SurgeInsetGroup(modifier = Modifier.padding(horizontal = 14.dp)) {
                SurgeKeyValueRow("状态", if (latest.enabled) "已启用" else "已停用", last = latest.author.isBlank() && latest.path.isBlank() && latest.sourceUrl.isBlank())
                if (latest.author.isNotBlank()) SurgeKeyValueRow("作者", latest.author, last = latest.path.isBlank() && latest.sourceUrl.isBlank())
                if (latest.path.isNotBlank()) SurgeKeyValueRow("文件", latest.path, last = latest.sourceUrl.isBlank())
                if (latest.sourceUrl.isNotBlank()) SurgeKeyValueRow("来源", latest.sourceUrl, last = true)
            }
            Spacer(Modifier.height(10.dp))
            SheetRow(
                icon = Icons.Outlined.Refresh,
                title = if (latest.sourceUrl.isNotBlank()) "更新模块与远程脚本" else "刷新远程脚本资源",
                summary = if (latest.sourceUrl.isNotBlank()) "重新下载模块文件并拉取引用脚本" else "让核心拉取模块引用的远程脚本",
                iconColor = SurgePalette.blue,
            ) {
                selectedModule = null
                onUpdateModule(latest.name)
            }
            SheetRow(
                icon = Icons.Outlined.Delete,
                title = "删除模块",
                summary = "从当前配置移除并清理本地模块文件",
                destructive = true,
            ) {
                selectedModule = null
                deleteConfirmName = latest.name
            }
        }
    }

    deleteConfirmName?.let { target ->
        ConfirmDialog(
            title = "删除模块「$target」？",
            text = "将从当前配置文件的 mitm.modules 中移除该模块并重新加载配置。",
            confirm = "删除",
            onDismiss = { deleteConfirmName = null },
            onConfirm = { onDeleteModule(target) },
        )
    }
}
