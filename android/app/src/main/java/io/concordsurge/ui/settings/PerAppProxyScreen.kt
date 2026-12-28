package io.concordsurge.ui.settings

import androidx.activity.compose.BackHandler
import androidx.compose.foundation.Image
import androidx.compose.foundation.clickable
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.Checkbox
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.FilterChip
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Scaffold
import androidx.compose.material3.SegmentedButton
import androidx.compose.material3.SegmentedButtonDefaults
import androidx.compose.material3.SingleChoiceSegmentedButtonRow
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.produceState
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import io.concordsurge.data.AppInfoCache
import io.concordsurge.data.InstalledApp
import io.concordsurge.shared.model.PerAppConfig
import io.concordsurge.shared.model.PerAppMode
import io.concordsurge.ui.DetailTopBar
import io.concordsurge.ui.EmptyState
import io.concordsurge.ui.SearchField

enum class AppFilter(val label: String) { USER("用户应用"), SYSTEM("系统应用"), SELECTED("已选") }

fun filterApps(
    apps: List<InstalledApp>,
    filter: AppFilter,
    selected: Set<String>,
    query: String,
): List<InstalledApp> {
    val needle = query.trim()
    return apps.filter { app ->
        val inFilter = when (filter) {
            AppFilter.USER -> !app.system
            AppFilter.SYSTEM -> app.system
            AppFilter.SELECTED -> app.packageName in selected
        }
        inFilter && (
            needle.isEmpty() ||
                app.label.contains(needle, ignoreCase = true) ||
                app.packageName.contains(needle, ignoreCase = true)
            )
    }
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun PerAppProxyScreen(
    saved: PerAppConfig?,
    apps: List<InstalledApp>?,
    saving: Boolean,
    vpnRunning: Boolean,
    appInfoCache: AppInfoCache,
    onBack: () -> Unit,
    onSave: (PerAppConfig) -> Unit,
) {
    var mode by remember(saved) { mutableStateOf(saved?.mode ?: PerAppMode.ALL) }
    var selected by remember(saved) { mutableStateOf(saved?.packages.orEmpty().toSet()) }
    var filter by remember { mutableStateOf(AppFilter.USER) }
    var query by remember { mutableStateOf("") }
    var confirmLeave by remember { mutableStateOf(false) }

    val dirty = saved != null && (mode != saved.mode || selected != saved.packages.toSet())
    val invalid = mode == PerAppMode.ONLY_SELECTED && selected.isEmpty()
    val leave = { if (dirty) confirmLeave = true else onBack() }
    BackHandler(enabled = dirty) { confirmLeave = true }

    Scaffold(
        topBar = { DetailTopBar(title = "分应用代理", onBack = leave) },
        bottomBar = {
            Surface(color = MaterialTheme.colorScheme.surfaceContainer) {
                Row(
                    modifier = Modifier.fillMaxWidth().padding(horizontal = 16.dp, vertical = 10.dp),
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    Text(
                        text = when {
                            invalid -> "至少选择一个应用"
                            dirty && vpnRunning -> "保存后会重建 VPN，现有连接会中断"
                            mode == PerAppMode.ALL -> "无需选择应用"
                            else -> "已选 ${selected.size} 个应用"
                        },
                        style = MaterialTheme.typography.bodySmall,
                        color = if (invalid) MaterialTheme.colorScheme.error else MaterialTheme.colorScheme.onSurfaceVariant,
                        modifier = Modifier.weight(1f),
                    )
                    Button(
                        onClick = { onSave(PerAppConfig(mode, selected.sorted())) },
                        enabled = dirty && !invalid && !saving,
                    ) { Text(if (saving) "正在保存" else "保存") }
                }
            }
        },
    ) { padding ->
        Column(modifier = Modifier.fillMaxSize().padding(padding)) {
            SingleChoiceSegmentedButtonRow(modifier = Modifier.fillMaxWidth().padding(horizontal = 16.dp)) {
                PerAppMode.entries.forEachIndexed { index, item ->
                    SegmentedButton(
                        selected = mode == item,
                        onClick = { mode = item },
                        enabled = saved != null,
                        shape = SegmentedButtonDefaults.itemShape(index, PerAppMode.entries.size),
                        label = { Text(item.label, maxLines = 1) },
                    )
                }
            }
            Text(
                text = mode.summary,
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
                modifier = Modifier.padding(horizontal = 20.dp, vertical = 8.dp),
            )
            if (mode == PerAppMode.ALL) return@Column
            if (apps == null || saved == null) {
                EmptyState("正在读取应用列表", loading = true)
                return@Column
            }
            val shown = remember(apps, filter, query, if (filter == AppFilter.SELECTED) selected else null) {
                filterApps(apps, filter, selected, query)
            }
            SearchField(
                query = query,
                placeholder = "搜索应用名或包名",
                modifier = Modifier.padding(horizontal = 16.dp),
                onChange = { query = it },
            )
            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .horizontalScroll(rememberScrollState())
                    .padding(horizontal = 16.dp),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(8.dp),
            ) {
                AppFilter.entries.forEach { item ->
                    FilterChip(selected = filter == item, onClick = { filter = item }, label = { Text(item.label) })
                }
                val names = shown.map { it.packageName }.toSet()
                val allSelected = names.isNotEmpty() && selected.containsAll(names)
                TextButton(
                    onClick = { selected = if (allSelected) selected - names else selected + names },
                    enabled = names.isNotEmpty(),
                ) { Text(if (allSelected) "取消全选" else "全选") }
                TextButton(onClick = { selected = names - selected + (selected - names) }, enabled = names.isNotEmpty()) {
                    Text("反选")
                }
            }
            if (shown.isEmpty()) {
                EmptyState(if (filter == AppFilter.SELECTED && query.isBlank()) "还没有选择应用" else "没有匹配的应用")
            } else {
                LazyColumn(modifier = Modifier.fillMaxSize()) {
                    items(shown, key = InstalledApp::packageName) { app ->
                        AppRow(app, app.packageName in selected, appInfoCache) {
                            selected = if (app.packageName in selected) {
                                selected - app.packageName
                            } else {
                                selected + app.packageName
                            }
                        }
                    }
                }
            }
        }
    }

    if (confirmLeave) {
        AlertDialog(
            onDismissRequest = { confirmLeave = false },
            title = { Text("放弃未保存的修改？") },
            confirmButton = {
                TextButton(onClick = {
                    confirmLeave = false
                    onBack()
                }) { Text("放弃") }
            },
            dismissButton = { TextButton(onClick = { confirmLeave = false }) { Text("继续编辑") } },
        )
    }
}

@Composable
private fun AppRow(app: InstalledApp, checked: Boolean, cache: AppInfoCache, onToggle: () -> Unit) {
    val info by produceState(cache.getCached(app.packageName), app.packageName) {
        value = cache.load(app.packageName)
    }
    Row(
        modifier = Modifier
            .fillMaxWidth()
            .clickable(onClick = onToggle)
            .padding(start = 16.dp, end = 8.dp, top = 6.dp, bottom = 6.dp),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(12.dp),
    ) {
        Box(modifier = Modifier.size(36.dp)) {
            val icon = info?.icon
            if (icon != null) {
                Image(bitmap = icon, contentDescription = null, modifier = Modifier.fillMaxSize())
            } else {
                Surface(
                    shape = RoundedCornerShape(8.dp),
                    color = MaterialTheme.colorScheme.surfaceContainerHigh,
                    modifier = Modifier.fillMaxSize(),
                ) {}
            }
        }
        Column(modifier = Modifier.weight(1f)) {
            Text(app.label, style = MaterialTheme.typography.bodyMedium, maxLines = 1, overflow = TextOverflow.Ellipsis)
            Text(
                text = app.packageName,
                style = MaterialTheme.typography.labelSmall,
                fontFamily = FontFamily.Monospace,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
            )
        }
        Checkbox(checked = checked, onCheckedChange = { onToggle() })
    }
}
