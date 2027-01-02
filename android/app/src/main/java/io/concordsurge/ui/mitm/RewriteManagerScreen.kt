package io.concordsurge.ui.mitm

import androidx.activity.compose.BackHandler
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
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.outlined.AutoFixHigh
import androidx.compose.material.icons.outlined.CheckCircle
import androidx.compose.material.icons.outlined.Delete
import androidx.compose.material.icons.outlined.WarningAmber
import androidx.compose.material.icons.rounded.Add
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.derivedStateOf
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateListOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalHapticFeedback
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import io.concordsurge.shared.model.MitmRewriteConfig
import io.concordsurge.shared.model.MitmValidateIssue
import io.concordsurge.shared.model.MitmValidateOutput
import io.concordsurge.ui.ChipRow
import io.concordsurge.ui.ConcordCard
import io.concordsurge.ui.ConcordDialog
import io.concordsurge.ui.ConfirmDialog
import io.concordsurge.ui.DiscardChangesDialog
import io.concordsurge.ui.EmptyState
import io.concordsurge.ui.ListBottomPadding
import io.concordsurge.ui.MiniTag
import io.concordsurge.ui.SurgeBottomBar
import io.concordsurge.ui.SurgeCircleButton
import io.concordsurge.ui.SurgeFilterPill
import io.concordsurge.ui.SurgeIndentedDivider
import io.concordsurge.ui.SurgeInsetShape
import io.concordsurge.ui.SurgePillButton
import io.concordsurge.ui.SurgeSecondaryPage
import io.concordsurge.ui.SurgeTextField
import io.concordsurge.ui.YamlErrorBanner
import io.concordsurge.ui.surgeGroupedRow
import io.concordsurge.ui.theme.SurgeHaptics.tick

enum class RewriteSection(
    val wireKey: String,
    val title: String,
    val shortLabel: String,
    val placeholder: String,
    val syntaxHint: String,
) {
    URL_REWRITE(
        wireKey = "url-rewrite",
        title = "URL 重写",
        shortLabel = "URL 重写",
        placeholder = "^https://example\\.com/ad - reject",
        syntaxHint = "格式：<URL正则> <替换目标或-> <header|302|307|reject|reject-200|reject-img|reject-dict|reject-array>",
    ),
    HEADER_REWRITE(
        wireKey = "header-rewrite",
        title = "Header 重写",
        shortLabel = "Header 重写",
        placeholder = "http-request ^https://api\\.example\\.com header-add X-Test 1",
        syntaxHint = "格式：http-request|http-response <URL正则> header-add|header-replace|header-del|header-replace-regex <Name> [Value]",
    ),
    BODY_REWRITE(
        wireKey = "body-rewrite",
        title = "Body 重写",
        shortLabel = "Body 重写",
        placeholder = "http-response-jq ^https://api\\.example\\.com '.ads = []'",
        syntaxHint = "格式：http-response|http-request <URL正则> <匹配正则> <替换文本>；或 http-response-jq <URL正则> '<jq表达式>'",
    ),
    MAP_LOCAL(
        wireKey = "map-local",
        title = "Map Local",
        shortLabel = "Map Local",
        placeholder = "^https://api\\.example\\.com/mock data-type=text data=\"{\\\"ok\\\":true}\" status-code=200",
        syntaxHint = "格式：<URL正则> data-type=text|tiny-gif|base64|file data=\"...\" [status-code=200] [header=\"...\"]",
    ),
}

data class RewriteDraftSeed(
    val section: RewriteSection,
    val line: String,
)

@Composable
fun RewriteManagerScreen(
    config: MitmRewriteConfig,
    loaded: Boolean,
    configVersion: Long,
    lastSavedVersion: Long,
    saving: Boolean,
    validating: Boolean,
    validationOutput: MitmValidateOutput?,
    initialSeed: RewriteDraftSeed? = null,
    onConsumeSeed: () -> Unit = {},
    onBack: () -> Unit,
    onValidate: (
        urlRewrite: List<String>,
        headerRewrite: List<String>,
        bodyRewrite: List<String>,
        mapLocal: List<String>,
    ) -> Unit,
    onSave: (
        urlRewrite: List<String>,
        headerRewrite: List<String>,
        bodyRewrite: List<String>,
        mapLocal: List<String>,
    ) -> Unit,
    onClearValidation: () -> Unit,
    onOpenEditor: () -> Unit,
) {
    val haptics = LocalHapticFeedback.current
    var activeSection by rememberSaveable { mutableStateOf(initialSeed?.section ?: RewriteSection.URL_REWRITE) }

    val urlDrafts = remember { mutableStateListOf<String>() }
    val headerDrafts = remember { mutableStateListOf<String>() }
    val bodyDrafts = remember { mutableStateListOf<String>() }
    val mapLocalDrafts = remember { mutableStateListOf<String>() }

    var baseConfig by remember { mutableStateOf<MitmRewriteConfig?>(null) }
    var initializedVersion by remember { mutableStateOf<Long?>(null) }
    var externalChangeConflict by remember { mutableStateOf(false) }
    var confirmOverwriteConflict by remember { mutableStateOf(false) }

    val parseError = config.yamlParseError
    val editable = loaded && parseError == null && !saving

    val dirty by remember(baseConfig, loaded, parseError) {
        derivedStateOf {
            val base = baseConfig
            loaded && parseError == null && base != null && (
                urlDrafts.toList() != base.urlRewrite ||
                    headerDrafts.toList() != base.headerRewrite ||
                    bodyDrafts.toList() != base.bodyRewrite ||
                    mapLocalDrafts.toList() != base.mapLocal
                )
        }
    }

    LaunchedEffect(loaded, configVersion, lastSavedVersion, config) {
        if (!loaded || config.yamlParseError != null) return@LaunchedEffect
        val prevVersion = initializedVersion
        val isOwnSaveRefresh = lastSavedVersion == configVersion && configVersion > 0L
        if (prevVersion == null || !dirty || isOwnSaveRefresh) {
            urlDrafts.clear(); urlDrafts.addAll(config.urlRewrite)
            headerDrafts.clear(); headerDrafts.addAll(config.headerRewrite)
            bodyDrafts.clear(); bodyDrafts.addAll(config.bodyRewrite)
            mapLocalDrafts.clear(); mapLocalDrafts.addAll(config.mapLocal)
            baseConfig = config
            initializedVersion = configVersion
            externalChangeConflict = false
        } else if (prevVersion != configVersion) {
            // Preserve user's unsaved edits and require explicit reload or overwrite confirmation.
            externalChangeConflict = true
        }
    }

    var editingIndex by remember { mutableStateOf<Int?>(null) }
    var dialogOpen by remember { mutableStateOf(false) }
    var dialogText by remember { mutableStateOf("") }
    var confirmLeave by remember { mutableStateOf(false) }

    LaunchedEffect(initialSeed, loaded, parseError) {
        if (initialSeed != null && loaded && parseError == null) {
            activeSection = initialSeed.section
            editingIndex = null
            dialogText = initialSeed.line
            dialogOpen = true
            onConsumeSeed()
        }
    }

    fun listFor(section: RewriteSection) = when (section) {
        RewriteSection.URL_REWRITE -> urlDrafts
        RewriteSection.HEADER_REWRITE -> headerDrafts
        RewriteSection.BODY_REWRITE -> bodyDrafts
        RewriteSection.MAP_LOCAL -> mapLocalDrafts
    }

    val currentList = listFor(activeSection)
    val totalCount = urlDrafts.size + headerDrafts.size + bodyDrafts.size + mapLocalDrafts.size
    val issuesBySection = remember(validationOutput) {
        validationOutput?.issues.orEmpty().groupBy { it.section }
    }

    fun runValidate() {
        onValidate(urlDrafts.toList(), headerDrafts.toList(), bodyDrafts.toList(), mapLocalDrafts.toList())
    }

    fun runSave() {
        onSave(urlDrafts.toList(), headerDrafts.toList(), bodyDrafts.toList(), mapLocalDrafts.toList())
    }

    BackHandler(enabled = dirty) { confirmLeave = true }

    SurgeSecondaryPage(
        title = "重写与本地映射",
        subtitle = "共 $totalCount 条规则",
        onBack = { if (dirty) confirmLeave = true else onBack() },
        actions = {
            SurgeCircleButton(
                icon = Icons.Outlined.CheckCircle,
                contentDescription = "校验规则",
                enabled = editable && !validating,
                onClick = {
                    haptics.tick()
                    runValidate()
                },
            )
            SurgeCircleButton(
                icon = Icons.Rounded.Add,
                contentDescription = "添加规则",
                isPrimary = true,
                enabled = editable,
                onClick = {
                    editingIndex = null
                    dialogText = ""
                    dialogOpen = true
                },
            )
        },
        bottomBar = {
            if (dirty) {
                SurgeBottomBar(Modifier.navigationBarsPadding()) {
                    Box(Modifier.size(8.dp).background(MaterialTheme.colorScheme.tertiary, CircleShape))
                    Spacer(Modifier.width(8.dp))
                    Text(
                        text = "有未保存修改",
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.tertiary,
                        modifier = Modifier.weight(1f),
                    )
                    SurgePillButton(
                        text = if (validating) "校验中…" else "校验",
                        enabled = !validating && !saving,
                        onClick = ::runValidate,
                    )
                    Spacer(Modifier.width(8.dp))
                    SurgePillButton(
                        text = if (saving) "保存中…" else "保存生效",
                        filled = true,
                        enabled = editable && !validating && !externalChangeConflict,
                        onClick = ::runSave,
                    )
                }
            }
        },
    ) { innerPadding ->
        Column(
            modifier = Modifier
                .fillMaxSize()
                .padding(innerPadding),
        ) {
            if (!loaded || saving || validating) LinearProgressIndicator(modifier = Modifier.fillMaxWidth())

            if (!loaded) {
                EmptyState(
                    title = "正在加载重写配置…",
                    summary = "配置加载完成前暂不可编辑，防止覆盖已有规则",
                    loading = true,
                )
                return@Column
            }

            if (externalChangeConflict) {
                ConcordCard(modifier = Modifier.padding(horizontal = 16.dp, vertical = 6.dp)) {
                    Column(
                        modifier = Modifier
                            .fillMaxWidth()
                            .padding(horizontal = 14.dp, vertical = 10.dp),
                        verticalArrangement = Arrangement.spacedBy(8.dp),
                    ) {
                        Row(verticalAlignment = Alignment.CenterVertically) {
                            Icon(
                                imageVector = Icons.Outlined.WarningAmber,
                                contentDescription = null,
                                tint = MaterialTheme.colorScheme.tertiary,
                                modifier = Modifier.size(18.dp),
                            )
                            Spacer(Modifier.width(8.dp))
                            Text(
                                text = "配置已在外部更新，为防止覆盖已禁用直接保存",
                                style = MaterialTheme.typography.bodySmall,
                                color = MaterialTheme.colorScheme.onSurface,
                                modifier = Modifier.weight(1f),
                            )
                        }
                        Row(
                            modifier = Modifier.fillMaxWidth(),
                            horizontalArrangement = Arrangement.End,
                        ) {
                            TextButton(
                                onClick = {
                                    urlDrafts.clear(); urlDrafts.addAll(config.urlRewrite)
                                    headerDrafts.clear(); headerDrafts.addAll(config.headerRewrite)
                                    bodyDrafts.clear(); bodyDrafts.addAll(config.bodyRewrite)
                                    mapLocalDrafts.clear(); mapLocalDrafts.addAll(config.mapLocal)
                                    baseConfig = config
                                    initializedVersion = configVersion
                                    externalChangeConflict = false
                                    onClearValidation()
                                },
                            ) { Text("重新加载最新配置") }
                            TextButton(
                                enabled = editable && !validating,
                                onClick = { confirmOverwriteConflict = true },
                            ) { Text("覆盖保存", color = MaterialTheme.colorScheme.error) }
                        }
                    }
                }
            }

            ChipRow(Modifier.padding(top = 4.dp, bottom = 6.dp)) {
                RewriteSection.entries.forEach { sec ->
                    val count = listFor(sec).size
                    val issueCount = issuesBySection[sec.wireKey]?.size ?: 0
                    val label = buildString {
                        append(sec.shortLabel)
                        if (count > 0) append(" $count")
                        if (issueCount > 0) append(" (!)")
                    }
                    SurgeFilterPill(
                        text = label,
                        selected = activeSection == sec,
                        onClick = {
                            haptics.tick()
                            activeSection = sec
                        },
                    )
                }
            }

            if (parseError != null) {
                YamlErrorBanner(
                    error = parseError,
                    onOpenEditor = onOpenEditor,
                    modifier = Modifier.padding(horizontal = 16.dp, vertical = 6.dp),
                )
            }

            validationOutput?.let { out ->
                ValidationSummaryBanner(
                    output = out,
                    onDismiss = onClearValidation,
                    modifier = Modifier.padding(start = 16.dp, end = 16.dp, bottom = 8.dp),
                )
            }

            if (currentList.isEmpty()) {
                EmptyState(
                    title = "暂无${activeSection.title}规则",
                    summary = activeSection.syntaxHint,
                    icon = Icons.Outlined.AutoFixHigh,
                    action = if (editable) {
                        {
                            SurgePillButton(
                                text = "添加${activeSection.title}",
                                filled = true,
                                onClick = {
                                    editingIndex = null
                                    dialogText = ""
                                    dialogOpen = true
                                },
                            )
                        }
                    } else {
                        null
                    },
                )
            } else {
                val sectionIssues = issuesBySection[activeSection.wireKey].orEmpty()
                val issuesByIndex = remember(sectionIssues) { sectionIssues.groupBy { it.index } }
                LazyColumn(
                    modifier = Modifier.fillMaxSize(),
                    contentPadding = PaddingValues(
                        start = 16.dp,
                        end = 16.dp,
                        top = 4.dp,
                        bottom = ListBottomPadding,
                    ),
                ) {
                    itemsIndexed(currentList, key = { idx, line -> "${activeSection.wireKey}:$idx:$line" }) { idx, line ->
                        val rowIssues = issuesByIndex[idx].orEmpty()
                        Column(Modifier.surgeGroupedRow(idx, currentList.size)) {
                            Row(
                                modifier = Modifier
                                    .fillMaxWidth()
                                    .clickable(enabled = editable) {
                                        editingIndex = idx
                                        dialogText = line
                                        dialogOpen = true
                                    }
                                    .padding(start = 14.dp, end = 4.dp, top = 11.dp, bottom = 11.dp),
                                verticalAlignment = Alignment.CenterVertically,
                            ) {
                                Text(
                                    text = "${idx + 1}",
                                    style = MaterialTheme.typography.labelMedium,
                                    color = if (rowIssues.isNotEmpty()) {
                                        MaterialTheme.colorScheme.error
                                    } else {
                                        MaterialTheme.colorScheme.onSurfaceVariant
                                    },
                                    textAlign = TextAlign.End,
                                    modifier = Modifier.widthIn(min = 22.dp),
                                )
                                Spacer(Modifier.width(12.dp))
                                Column(
                                    modifier = Modifier.weight(1f),
                                    verticalArrangement = Arrangement.spacedBy(4.dp),
                                ) {
                                    Text(
                                        text = line,
                                        style = MaterialTheme.typography.bodySmall,
                                        fontFamily = FontFamily.Monospace,
                                        maxLines = 4,
                                        overflow = TextOverflow.Ellipsis,
                                    )
                                    rowIssues.forEach { issue ->
                                        Text(
                                            text = "[${issue.kind}] ${issue.message}",
                                            style = MaterialTheme.typography.labelSmall,
                                            color = MaterialTheme.colorScheme.error,
                                        )
                                    }
                                }
                                IconButton(
                                    enabled = editable,
                                    onClick = {
                                        haptics.tick()
                                        if (idx in currentList.indices) {
                                            currentList.removeAt(idx)
                                            onClearValidation()
                                        }
                                    },
                                ) {
                                    Icon(
                                        imageVector = Icons.Outlined.Delete,
                                        contentDescription = "删除",
                                        tint = MaterialTheme.colorScheme.error,
                                        modifier = Modifier.size(19.dp),
                                    )
                                }
                            }
                            if (idx < currentList.lastIndex) SurgeIndentedDivider(start = 48.dp)
                        }
                    }
                    item(key = "syntax_footer") {
                        Text(
                            text = activeSection.syntaxHint,
                            style = MaterialTheme.typography.bodySmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                            modifier = Modifier.padding(horizontal = 4.dp, vertical = 12.dp),
                        )
                    }
                }
            }
        }
    }

    if (dialogOpen) {
        val isEdit = editingIndex != null
        ConcordDialog(
            title = if (isEdit) "编辑${activeSection.title}" else "添加${activeSection.title}",
            onDismiss = { dialogOpen = false },
            confirmButton = {
                SurgePillButton(
                    text = if (isEdit) "更新" else "添加",
                    filled = true,
                    enabled = dialogText.trim().isNotEmpty(),
                    onClick = {
                        val cleaned = dialogText.trim().replace("\r", "").replace("\n", " ")
                        val idx = editingIndex
                        if (idx != null && idx in currentList.indices) {
                            currentList[idx] = cleaned
                        } else {
                            currentList.add(cleaned)
                        }
                        onClearValidation()
                        dialogOpen = false
                    },
                )
            },
            dismissButton = {
                TextButton(onClick = { dialogOpen = false }) { Text("取消") }
            },
        ) {
            SurgeTextField(
                value = dialogText,
                onValueChange = { dialogText = it },
                label = "${activeSection.title}规则行",
                placeholder = activeSection.placeholder,
                singleLine = false,
                minLines = 3,
                maxLines = 6,
                monospace = true,
            )
            Text(
                text = activeSection.syntaxHint,
                style = MaterialTheme.typography.labelSmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
            )
            // Quick template chips for convenience
            val templates = remember(activeSection) { quickTemplatesFor(activeSection) }
            if (templates.isNotEmpty() && !isEdit) {
                Spacer(Modifier.height(4.dp))
                Text(
                    text = "快速模板",
                    style = MaterialTheme.typography.labelSmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
                ChipRow(Modifier.padding(horizontal = 0.dp)) {
                    templates.forEach { (label, tpl) ->
                        SurgeFilterPill(text = label, selected = false) {
                            dialogText = tpl
                        }
                    }
                }
            }
        }
    }

    if (confirmOverwriteConflict) {
        ConfirmDialog(
            title = "确认覆盖外部更新？",
            text = "配置在你编辑期间已被外部修改。继续保存将用当前草稿覆盖磁盘上的重写与本地映射规则。",
            confirm = "覆盖保存",
            destructive = true,
            onDismiss = { confirmOverwriteConflict = false },
            onConfirm = {
                confirmOverwriteConflict = false
                runSave()
            },
        )
    }

    if (confirmLeave) {
        DiscardChangesDialog(onDismiss = { confirmLeave = false }, onDiscard = onBack)
    }
}

@Composable
private fun ValidationSummaryBanner(
    output: MitmValidateOutput,
    onDismiss: () -> Unit,
    modifier: Modifier = Modifier,
) {
    val ok = output.isValid
    ConcordCard(modifier = modifier) {
        Column(
            modifier = Modifier
                .fillMaxWidth()
                .padding(horizontal = 14.dp, vertical = 12.dp),
            verticalArrangement = Arrangement.spacedBy(6.dp),
        ) {
            Row(verticalAlignment = Alignment.CenterVertically) {
                Icon(
                    imageVector = if (ok) Icons.Outlined.CheckCircle else Icons.Outlined.WarningAmber,
                    contentDescription = null,
                    tint = if (ok) MaterialTheme.colorScheme.onSurface else MaterialTheme.colorScheme.error,
                    modifier = Modifier.size(18.dp),
                )
                Spacer(Modifier.width(8.dp))
                Text(
                    text = when {
                        ok -> "校验通过：所有重写与本地映射语法有效"
                        !output.error.isNullOrBlank() -> "校验失败：${output.error}"
                        else -> "发现 ${output.issues.size} 处语法或配置问题"
                    },
                    style = MaterialTheme.typography.bodySmall,
                    fontWeight = FontWeight.Medium,
                    color = if (ok) MaterialTheme.colorScheme.onSurface else MaterialTheme.colorScheme.error,
                    modifier = Modifier.weight(1f),
                )
                TextButton(onClick = onDismiss) { Text("收起") }
            }
            if (!ok && output.issues.isNotEmpty()) {
                Surface(
                    shape = SurgeInsetShape,
                    color = MaterialTheme.colorScheme.surfaceContainerHigh,
                    modifier = Modifier.fillMaxWidth(),
                ) {
                    Column(
                        modifier = Modifier.padding(10.dp),
                        verticalArrangement = Arrangement.spacedBy(4.dp),
                    ) {
                        output.issues.take(8).forEach { issue ->
                            Row(
                                horizontalArrangement = Arrangement.spacedBy(6.dp),
                                verticalAlignment = Alignment.CenterVertically,
                            ) {
                                MiniTag("${issue.section} #${issue.index + 1}", MaterialTheme.colorScheme.error)
                                Text(
                                    text = issue.message,
                                    style = MaterialTheme.typography.labelSmall,
                                    color = MaterialTheme.colorScheme.onSurface,
                                )
                            }
                        }
                        if (output.issues.size > 8) {
                            Text(
                                text = "…另有 ${output.issues.size - 8} 处问题",
                                style = MaterialTheme.typography.labelSmall,
                                color = MaterialTheme.colorScheme.onSurfaceVariant,
                            )
                        }
                    }
                }
            }
        }
    }
}

private fun quickTemplatesFor(section: RewriteSection): List<Pair<String, String>> = when (section) {
    RewriteSection.URL_REWRITE -> listOf(
        "拒绝请求" to "^https://example\\.com/ad - reject",
        "返回 200" to "^https://example\\.com/ad - reject-200",
        "返回空 JSON" to "^https://api\\.example\\.com/ad - reject-dict",
        "302 重定向" to "^https://old\\.example\\.com/(.*) https://new.example.com/\$1 302",
    )
    RewriteSection.HEADER_REWRITE -> listOf(
        "添加请求头" to "http-request ^https://api\\.example\\.com header-add X-Debug 1",
        "替换 UA" to "http-request ^https://example\\.com header-replace User-Agent CustomUA/1.0",
        "删除响应头" to "http-response ^https://example\\.com header-del X-Frame-Options",
    )
    RewriteSection.BODY_REWRITE -> listOf(
        "jq 修改 JSON" to "http-response-jq ^https://api\\.example\\.com '.ads = []'",
        "正则替换" to "http-response ^https://example\\.com \"old\" \"new\"",
    )
    RewriteSection.MAP_LOCAL -> listOf(
        "JSON Mock" to "^https://api\\.example\\.com/mock data-type=text data=\"{\\\"ok\\\":true}\" status-code=200",
        "透明 GIF" to "^https://example\\.com/banner\\.png data-type=tiny-gif status-code=200",
    )
}
