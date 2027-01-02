package io.concordsurge.ui.mitm

import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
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
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.text.selection.SelectionContainer
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.outlined.Code
import androidx.compose.material.icons.outlined.ContentCopy
import androidx.compose.material.icons.outlined.PlayArrow
import androidx.compose.material.icons.outlined.Refresh
import androidx.compose.material.icons.outlined.SearchOff
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalClipboardManager
import androidx.compose.ui.platform.LocalHapticFeedback
import androidx.compose.ui.text.AnnotatedString
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import io.concordsurge.shared.model.MitmScriptItem
import io.concordsurge.shared.model.MitmScriptKind
import io.concordsurge.shared.model.MitmScriptRunOutput
import io.concordsurge.shared.model.NetworkScriptsOverview
import io.concordsurge.ui.ChipRow
import io.concordsurge.ui.ConcordSheet
import io.concordsurge.ui.EmptyState
import io.concordsurge.ui.ListBottomPadding
import io.concordsurge.ui.MiniTag
import io.concordsurge.ui.SurgeCircleButton
import io.concordsurge.ui.SurgeFilterPill
import io.concordsurge.ui.SurgeIndentedDivider
import io.concordsurge.ui.SurgeInsetGroup
import io.concordsurge.ui.SurgeInsetShape
import io.concordsurge.ui.SurgeKeyValueRow
import io.concordsurge.ui.SurgePillButton
import io.concordsurge.ui.SurgeQuietAction
import io.concordsurge.ui.SurgeSearchBar
import io.concordsurge.ui.SurgeSecondaryPage
import io.concordsurge.ui.theme.SurgeHaptics.tick

private val SCRIPT_KIND_ORDER = listOf(
    MitmScriptKind.HTTP_REQUEST,
    MitmScriptKind.HTTP_RESPONSE,
    MitmScriptKind.CRON,
    MitmScriptKind.EVENT,
    MitmScriptKind.GENERIC,
    MitmScriptKind.RULE,
    MitmScriptKind.DNS,
)

@OptIn(ExperimentalLayoutApi::class)
@Composable
fun NetworkScriptsScreen(
    overview: NetworkScriptsOverview,
    loading: Boolean,
    runningScriptName: String?,
    lastRunOutput: MitmScriptRunOutput?,
    onBack: () -> Unit,
    onRefresh: () -> Unit,
    onRunScript: (String) -> Unit,
    onClearRunOutput: () -> Unit,
    onCopied: (String) -> Unit,
) {
    val haptics = LocalHapticFeedback.current
    val clipboard = LocalClipboardManager.current
    var selectedKind by rememberSaveable { mutableStateOf<MitmScriptKind?>(null) }
    var search by rememberSaveable { mutableStateOf("") }
    var inspectedScript by remember { mutableStateOf<MitmScriptItem?>(null) }

    val filteredScripts = remember(overview.scripts, selectedKind, search) {
        val needle = search.trim()
        overview.scripts.filter { s ->
            (selectedKind == null || s.kind == selectedKind) &&
                (
                    needle.isEmpty() ||
                        s.name.contains(needle, ignoreCase = true) ||
                        s.source.contains(needle, ignoreCase = true) ||
                        s.path.contains(needle, ignoreCase = true) ||
                        (s.pattern?.contains(needle, ignoreCase = true) == true) ||
                        (s.cronexp?.contains(needle, ignoreCase = true) == true)
                    )
        }
    }

    val grouped = remember(filteredScripts) {
        SCRIPT_KIND_ORDER.mapNotNull { kind ->
            val items = filteredScripts.filter { it.kind == kind }
            if (items.isEmpty()) null else kind to items
        }
    }

    val countsByKind = remember(overview.scripts) {
        overview.scripts.groupingBy { it.kind }.eachCount()
    }

    SurgeSecondaryPage(
        title = "网络脚本",
        subtitle = if (overview.scripts.isNotEmpty()) {
            "共 ${overview.scripts.size} 个内核脚本（来自配置与已启用模块）"
        } else {
            "QuickJS 网络脚本 · mitm.runScript"
        },
        onBack = onBack,
        actions = {
            SurgeCircleButton(
                icon = Icons.Outlined.Refresh,
                contentDescription = "刷新脚本列表",
                enabled = !loading,
                onClick = onRefresh,
            )
        },
    ) { innerPadding ->
        Column(
            modifier = Modifier
                .fillMaxSize()
                .padding(innerPadding),
        ) {
            if (loading) LinearProgressIndicator(modifier = Modifier.fillMaxWidth())

            if (overview.scripts.size >= 5) {
                SurgeSearchBar(
                    query = search,
                    placeholder = "搜索脚本名称、来源或匹配正则",
                    modifier = Modifier.padding(start = 16.dp, end = 16.dp, top = 6.dp, bottom = 2.dp),
                    onChange = { search = it },
                )
            }

            if (overview.scripts.isNotEmpty()) {
                ChipRow(Modifier.padding(vertical = 4.dp)) {
                    SurgeFilterPill(
                        text = "全部 ${overview.scripts.size}",
                        selected = selectedKind == null,
                        onClick = {
                            haptics.tick()
                            selectedKind = null
                        },
                    )
                    SCRIPT_KIND_ORDER.forEach { kind ->
                        val count = countsByKind[kind] ?: 0
                        if (count > 0) {
                            SurgeFilterPill(
                                text = "${kind.label} $count",
                                selected = selectedKind == kind,
                                onClick = {
                                    haptics.tick()
                                    selectedKind = if (selectedKind == kind) null else kind
                                },
                            )
                        }
                    }
                }
            }

            when {
                loading && overview.scripts.isEmpty() -> {
                    EmptyState("正在加载内核网络脚本…", loading = true)
                }

                !overview.error.isNullOrBlank() && overview.scripts.isEmpty() -> {
                    EmptyState(
                        title = "读取网络脚本失败",
                        summary = overview.error.orEmpty(),
                        icon = Icons.Outlined.Code,
                        action = { SurgePillButton("重试", onClick = onRefresh) },
                    )
                }

                overview.scripts.isEmpty() -> {
                    EmptyState(
                        title = "暂无已加载的网络脚本",
                        summary = "在当前配置的 mitm.script 或已启用模块中声明脚本后，将自动汇总展示在此处。",
                        icon = Icons.Outlined.Code,
                    )
                }

                grouped.isEmpty() -> {
                    EmptyState(
                        title = "无匹配脚本",
                        summary = "换一个搜索词或类型筛选条件",
                        icon = Icons.Outlined.SearchOff,
                        action = {
                            SurgePillButton(
                                text = "清除筛选",
                                onClick = {
                                    search = ""
                                    selectedKind = null
                                },
                            )
                        },
                    )
                }

                else -> {
                    LazyColumn(
                        modifier = Modifier.fillMaxSize(),
                        contentPadding = PaddingValues(
                            start = 16.dp,
                            end = 16.dp,
                            top = 8.dp,
                            bottom = ListBottomPadding,
                        ),
                        verticalArrangement = Arrangement.spacedBy(18.dp),
                    ) {
                        grouped.forEach { (kind, items) ->
                            item(key = "group_${kind.name}") {
                                SurgeInsetGroup(
                                    title = "${kind.label} (${items.size})",
                                    footer = if (kind.canRunManually) {
                                        "可点击「运行」立即通过内核 mitm.runScript 执行并查看日志与 \$done 输出。"
                                    } else {
                                        null
                                    },
                                ) {
                                    items.forEachIndexed { idx, script ->
                                        val isRunning = runningScriptName == script.name
                                        ScriptItemRow(
                                            script = script,
                                            running = isRunning,
                                            anyRunning = runningScriptName != null,
                                            onInspect = { inspectedScript = script },
                                            onRun = {
                                                haptics.tick()
                                                onRunScript(script.name)
                                            },
                                        )
                                        if (idx < items.lastIndex) {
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
    }

    inspectedScript?.let { script ->
        ConcordSheet(
            title = script.name,
            onDismiss = { inspectedScript = null },
            skipPartiallyExpanded = true,
            bottomPadding = 0.dp,
        ) {
            Column(
                modifier = Modifier
                    .fillMaxWidth()
                    .verticalScroll(rememberScrollState())
                    .padding(bottom = 24.dp),
                verticalArrangement = Arrangement.spacedBy(12.dp),
            ) {
                SurgeInsetGroup(modifier = Modifier.padding(horizontal = 14.dp)) {
                    SurgeKeyValueRow("类型", script.kind.label)
                    SurgeKeyValueRow("来源", if (script.sourceModule != null) "模块 · ${script.source}" else "配置 · ${script.source}")
                    if (!script.pattern.isNullOrBlank()) SurgeKeyValueRow("匹配正则", script.pattern!!)
                    if (!script.cronexp.isNullOrBlank()) SurgeKeyValueRow("Cron 表达式", script.cronexp!!)
                    if (!script.event.isNullOrBlank()) SurgeKeyValueRow("事件名称", script.event!!)
                    if (!script.requestHead.isNullOrBlank()) SurgeKeyValueRow("请求头条件", script.requestHead!!)
                    if (!script.responseHead.isNullOrBlank()) SurgeKeyValueRow("响应头条件", script.responseHead!!)
                    SurgeKeyValueRow("需要正文 (requires-body)", if (script.requiresBody) "是" else "否")
                    if (script.binaryBody) SurgeKeyValueRow("二进制正文", "是")
                    if (script.maxSize != null) SurgeKeyValueRow("最大正文限制", "${script.maxSize} B")
                    if (script.timeoutMs > 0L) SurgeKeyValueRow("超时", "${script.timeoutMs} ms")
                    SurgeKeyValueRow("路径 / URL", script.path.ifBlank { "—" }, last = true)
                }

                if (script.kind.canRunManually) {
                    Row(
                        modifier = Modifier
                            .fillMaxWidth()
                            .padding(horizontal = 16.dp),
                        horizontalArrangement = Arrangement.End,
                    ) {
                        SurgePillButton(
                            text = if (runningScriptName == script.name) "运行中…" else "立即运行",
                            filled = true,
                            enabled = runningScriptName == null,
                            onClick = {
                                inspectedScript = null
                                onRunScript(script.name)
                            },
                        )
                    }
                }
            }
        }
    }

    lastRunOutput?.let { out ->
        ConcordSheet(
            title = "运行结果 · ${out.name}",
            onDismiss = onClearRunOutput,
            skipPartiallyExpanded = true,
            bottomPadding = 0.dp,
        ) {
            Column(
                modifier = Modifier
                    .fillMaxWidth()
                    .verticalScroll(rememberScrollState())
                    .padding(start = 16.dp, end = 16.dp, bottom = 24.dp),
                verticalArrangement = Arrangement.spacedBy(12.dp),
            ) {
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(8.dp),
                ) {
                    Text(
                        text = if (out.ok) "执行成功" else "执行失败",
                        style = MaterialTheme.typography.titleSmall,
                        fontWeight = FontWeight.SemiBold,
                        color = if (out.ok) MaterialTheme.colorScheme.onSurface else MaterialTheme.colorScheme.error,
                    )
                    Text(
                        text = "${out.elapsedMs} ms",
                        style = MaterialTheme.typography.labelMedium,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                    Spacer(Modifier.weight(1f))
                    val fullOutputText = remember(out) {
                        buildString {
                            if (!out.error.isNullOrBlank()) appendLine("Error: ${out.error}")
                            if (!out.result.isNullOrBlank()) appendLine("\$done: ${out.result}")
                            if (out.logs.isNotEmpty()) {
                                appendLine("Logs:")
                                out.logs.forEach { appendLine(it) }
                            }
                        }.trim()
                    }
                    if (fullOutputText.isNotBlank()) {
                        SurgeQuietAction(
                            text = "复制输出",
                            icon = Icons.Outlined.ContentCopy,
                            onClick = {
                                clipboard.setText(AnnotatedString(fullOutputText))
                                onCopied("已复制脚本执行输出")
                            },
                        )
                    }
                }

                if (!out.error.isNullOrBlank()) {
                    Surface(
                        shape = SurgeInsetShape,
                        color = MaterialTheme.colorScheme.surfaceContainerHigh,
                        modifier = Modifier.fillMaxWidth(),
                    ) {
                        SelectionContainer {
                            Text(
                                text = out.error!!,
                                style = MaterialTheme.typography.bodySmall,
                                fontFamily = FontFamily.Monospace,
                                color = MaterialTheme.colorScheme.error,
                                modifier = Modifier.padding(12.dp),
                            )
                        }
                    }
                }

                if (!out.result.isNullOrBlank()) {
                    Column(verticalArrangement = Arrangement.spacedBy(4.dp)) {
                        Text(
                            text = "\$done 返回值",
                            style = MaterialTheme.typography.labelMedium,
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                        )
                        Surface(
                            shape = SurgeInsetShape,
                            color = MaterialTheme.colorScheme.surfaceContainerHigh,
                            modifier = Modifier.fillMaxWidth(),
                        ) {
                            SelectionContainer {
                                Text(
                                    text = out.result!!,
                                    style = MaterialTheme.typography.bodySmall,
                                    fontFamily = FontFamily.Monospace,
                                    modifier = Modifier.padding(12.dp),
                                )
                            }
                        }
                    }
                }

                Column(verticalArrangement = Arrangement.spacedBy(4.dp)) {
                    Text(
                        text = "控制台日志 (${out.logs.size})",
                        style = MaterialTheme.typography.labelMedium,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                    Surface(
                        shape = SurgeInsetShape,
                        color = MaterialTheme.colorScheme.surfaceContainerHigh,
                        modifier = Modifier.fillMaxWidth(),
                    ) {
                        if (out.logs.isEmpty()) {
                            Text(
                                text = "(无 console.log 输出)",
                                style = MaterialTheme.typography.bodySmall,
                                color = MaterialTheme.colorScheme.onSurfaceVariant,
                                modifier = Modifier.padding(12.dp),
                            )
                        } else {
                            SelectionContainer {
                                Text(
                                    text = out.logs.joinToString("\n"),
                                    style = MaterialTheme.typography.bodySmall,
                                    fontFamily = FontFamily.Monospace,
                                    modifier = Modifier.padding(12.dp),
                                )
                            }
                        }
                    }
                }
            }
        }
    }
}

@OptIn(ExperimentalLayoutApi::class)
@Composable
private fun ScriptItemRow(
    script: MitmScriptItem,
    running: Boolean,
    anyRunning: Boolean,
    onInspect: () -> Unit,
    onRun: () -> Unit,
) {
    Row(
        modifier = Modifier
            .fillMaxWidth()
            .clickable(onClick = onInspect)
            .padding(horizontal = 16.dp, vertical = 12.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Column(
            modifier = Modifier.weight(1f),
            verticalArrangement = Arrangement.spacedBy(4.dp),
        ) {
            Text(
                text = script.name,
                style = MaterialTheme.typography.bodyLarge,
                fontWeight = FontWeight.Medium,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
            )
            val expr = script.pattern?.takeIf { it.isNotBlank() }
                ?: script.cronexp?.takeIf { it.isNotBlank() }?.let { "cron: $it" }
                ?: script.event?.takeIf { it.isNotBlank() }?.let { "event: $it" }
                ?: script.path.substringAfterLast('/')
            if (expr.isNotBlank()) {
                Text(
                    text = expr,
                    style = MaterialTheme.typography.bodySmall,
                    fontFamily = FontFamily.Monospace,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                    maxLines = 2,
                    overflow = TextOverflow.Ellipsis,
                )
            }
            FlowRow(
                horizontalArrangement = Arrangement.spacedBy(6.dp),
                verticalArrangement = Arrangement.spacedBy(4.dp),
            ) {
                MiniTag(
                    text = if (script.sourceModule != null) script.source else "配置",
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
                if (script.timeoutMs > 0L) {
                    val sec = script.timeoutMs / 1000L
                    val label = if (sec > 0L && script.timeoutMs % 1000L == 0L) "${sec}s" else "${script.timeoutMs}ms"
                    MiniTag(text = "超时 $label", color = MaterialTheme.colorScheme.onSurfaceVariant)
                }
                if (script.requiresBody) {
                    MiniTag(text = "requires-body", color = MaterialTheme.colorScheme.onSurfaceVariant)
                }
                if (script.binaryBody) {
                    MiniTag(text = "binary", color = MaterialTheme.colorScheme.onSurfaceVariant)
                }
            }
        }

        if (script.kind.canRunManually) {
            Spacer(Modifier.width(10.dp))
            if (running) {
                CircularProgressIndicator(modifier = Modifier.size(20.dp), strokeWidth = 2.dp)
            } else {
                SurgeQuietAction(
                    text = "运行",
                    icon = Icons.Outlined.PlayArrow,
                    enabled = !anyRunning,
                    onClick = onRun,
                )
            }
        }
    }
}
