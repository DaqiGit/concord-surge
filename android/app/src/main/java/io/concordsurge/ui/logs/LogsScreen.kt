package io.concordsurge.ui.logs

import android.content.ClipData
import android.content.ClipboardManager
import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.text.selection.SelectionContainer
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.outlined.ArrowUpward
import androidx.compose.material.icons.outlined.ContentCopy
import androidx.compose.material.icons.outlined.DeleteSweep
import androidx.compose.material.icons.outlined.SearchOff
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.derivedStateOf
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.unit.dp
import io.concordsurge.shared.model.LogLevel
import io.concordsurge.shared.model.LogRecord
import io.concordsurge.ui.ChipRow
import io.concordsurge.ui.EmptyState
import io.concordsurge.ui.Formatters
import io.concordsurge.ui.ListBottomPadding
import io.concordsurge.ui.MiniTag
import io.concordsurge.ui.SurgeCircleActionButton
import io.concordsurge.ui.SurgeFilterPill
import io.concordsurge.ui.SurgeIndentedDivider
import io.concordsurge.ui.SurgePillButton
import io.concordsurge.ui.SurgeSearchBar
import io.concordsurge.ui.SurgeSecondaryPage
import io.concordsurge.ui.surgeGroupedRow
import kotlinx.coroutines.launch

/** Lines at or above [minLevel] that contain [query]. */
fun filterLogs(logs: List<LogRecord>, minLevel: LogLevel, query: String): List<LogRecord> {
    val needle = query.trim()
    return logs.filter { it.level >= minLevel && (needle.isEmpty() || it.text.contains(needle, ignoreCase = true)) }
}

fun formatLogLine(record: LogRecord): String =
    "${Formatters.formatClock(record.timeMs)} [${record.level.label}] ${record.text}"

@Composable
fun LogsScreen(
    logs: List<LogRecord>,
    dropped: Long,
    connected: Boolean,
    onBack: () -> Unit,
    onClear: () -> Unit,
    onCopied: (String) -> Unit,
) {
    val context = LocalContext.current
    var minLevel by rememberSaveable { mutableStateOf(LogLevel.INFO) }
    var query by rememberSaveable { mutableStateOf("") }
    val shown = remember(logs, minLevel, query) { filterLogs(logs, minLevel, query).asReversed() }

    // Newest on top. Follow new lines only while the reader is at the top.
    val listState = rememberLazyListState()
    val scope = rememberCoroutineScope()
    val atTop by remember { derivedStateOf { listState.firstVisibleItemIndex <= 1 } }
    val showScrollTop by remember { derivedStateOf { listState.firstVisibleItemIndex > 4 } }
    LaunchedEffect(shown.firstOrNull()?.seq) {
        if (atTop && !listState.isScrollInProgress) listState.scrollToItem(0)
    }

    SurgeSecondaryPage(
        title = "核心日志",
        subtitle = if (logs.isNotEmpty()) "显示 ${shown.size} / 共 ${logs.size} 条" else null,
        onBack = onBack,
        actions = {
            SurgeCircleActionButton(
                icon = Icons.Outlined.ContentCopy,
                contentDescription = "复制当前显示的日志",
                onClick = {
                    val text = shown.asReversed().joinToString("\n", transform = ::formatLogLine)
                    context.getSystemService(ClipboardManager::class.java)
                        .setPrimaryClip(ClipData.newPlainText("Concord Surge 日志", text))
                    onCopied("已复制 ${shown.size} 条日志")
                },
                enabled = shown.isNotEmpty(),
            )
            SurgeCircleActionButton(Icons.Outlined.DeleteSweep, "清空日志", onClear, enabled = logs.isNotEmpty())
        },
    ) { padding ->
        Column(modifier = Modifier.fillMaxSize().padding(padding)) {
            SurgeSearchBar(
                query = query,
                placeholder = "搜索日志内容",
                modifier = Modifier.padding(horizontal = 16.dp),
                onChange = { query = it },
            )
            ChipRow {
                LogLevel.entries.forEach { level ->
                    SurgeFilterPill(
                        text = if (level == LogLevel.ERROR) level.label else "${level.label}+",
                        selected = minLevel == level,
                        onClick = { minLevel = level },
                    )
                }
            }
            if (dropped > 0) {
                Text(
                    text = "日志过快，已略过 $dropped 条",
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.tertiary,
                    modifier = Modifier.padding(horizontal = 16.dp, vertical = 4.dp),
                )
            }
            when {
                !connected -> EmptyState("正在连接核心服务", loading = true)
                logs.isEmpty() -> EmptyState("等待新日志", "核心启动后持续记录，最多保留 500 条。调试级别只在打开本页时接收")
                shown.isEmpty() -> EmptyState(
                    title = "没有符合条件的日志",
                    summary = "换一个级别或搜索词试试",
                    icon = Icons.Outlined.SearchOff,
                )
                else -> Box(Modifier.fillMaxSize()) {
                    SelectionContainer {
                        LazyColumn(
                            state = listState,
                            modifier = Modifier.fillMaxSize(),
                            contentPadding = PaddingValues(start = 16.dp, end = 16.dp, top = 4.dp, bottom = ListBottomPadding),
                        ) {
                            itemsIndexed(shown, key = { _, it -> it.seq }) { index, record ->
                                Column(Modifier.surgeGroupedRow(index, shown.size)) {
                                    LogLine(record)
                                    if (index < shown.lastIndex) SurgeIndentedDivider(start = 16.dp)
                                }
                            }
                        }
                    }
                    androidx.compose.animation.AnimatedVisibility(
                        visible = showScrollTop,
                        enter = fadeIn(),
                        exit = fadeOut(),
                        modifier = Modifier
                            .align(Alignment.BottomEnd)
                            .navigationBarsPadding()
                            .padding(end = 20.dp, bottom = 18.dp),
                    ) {
                        SurgePillButton(
                            text = "最新",
                            icon = Icons.Outlined.ArrowUpward,
                            filled = true,
                            onClick = { scope.launch { listState.animateScrollToItem(0) } },
                        )
                    }
                }
            }
        }
    }
}

@Composable
private fun LogLine(record: LogRecord) {
    Column(modifier = Modifier.fillMaxWidth().padding(horizontal = 16.dp, vertical = 9.dp)) {
        Row(
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(8.dp),
        ) {
            Text(
                text = Formatters.formatClock(record.timeMs),
                style = MaterialTheme.typography.labelSmall,
                fontFamily = FontFamily.Monospace,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
            )
            MiniTag(text = record.level.label, color = levelColor(record.level))
        }
        Text(
            text = record.text,
            style = MaterialTheme.typography.bodySmall,
            fontFamily = FontFamily.Monospace,
            modifier = Modifier.padding(top = 2.dp),
        )
    }
}

@Composable
private fun levelColor(level: LogLevel): Color = when (level) {
    LogLevel.DEBUG -> MaterialTheme.colorScheme.onSurfaceVariant
    LogLevel.INFO -> MaterialTheme.colorScheme.onSurface
    LogLevel.WARNING -> MaterialTheme.colorScheme.tertiary
    LogLevel.ERROR -> MaterialTheme.colorScheme.error
}
