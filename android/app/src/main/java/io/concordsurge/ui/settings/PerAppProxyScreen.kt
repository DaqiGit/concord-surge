package io.concordsurge.ui.settings

import androidx.activity.compose.BackHandler
import androidx.compose.animation.animateColorAsState
import androidx.compose.foundation.Image
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.foundation.selection.toggleable
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.CheckCircle
import androidx.compose.material.icons.outlined.Apps
import androidx.compose.material.icons.outlined.RadioButtonUnchecked
import androidx.compose.material.icons.outlined.SearchOff
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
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
import androidx.compose.ui.draw.clip
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import io.concordsurge.data.AppInfoCache
import io.concordsurge.data.InstalledApp
import io.concordsurge.shared.model.PerAppConfig
import io.concordsurge.shared.model.PerAppMode
import io.concordsurge.ui.ChipRow
import io.concordsurge.ui.DiscardChangesDialog
import io.concordsurge.ui.EmptyState
import io.concordsurge.ui.SurgeBottomBar
import io.concordsurge.ui.SurgeFilterPill
import io.concordsurge.ui.SurgeIndentedDivider
import io.concordsurge.ui.SurgePillButton
import io.concordsurge.ui.SurgePillSegments
import io.concordsurge.ui.SurgeSearchBar
import io.concordsurge.ui.SurgeSecondaryPage
import io.concordsurge.ui.surgeGroupedRow
import io.concordsurge.ui.theme.ConcordShapes
import io.concordsurge.ui.theme.SurgeAlpha
import io.concordsurge.ui.theme.telemetryColors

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

    SurgeSecondaryPage(
        title = "分应用代理",
        onBack = leave,
        bottomBar = {
            SurgeBottomBar(Modifier.navigationBarsPadding()) {
                Text(
                    text = when {
                        invalid -> "至少选择一个应用"
                        dirty && vpnRunning -> "保存后会重建 VPN，现有连接会中断"
                        mode == PerAppMode.ALL -> "无需选择应用"
                        else -> "已选 ${selected.size} 个应用"
                    },
                    style = MaterialTheme.typography.bodySmall,
                    color = if (invalid) MaterialTheme.telemetryColors.critical else MaterialTheme.colorScheme.onSurfaceVariant,
                    modifier = Modifier.weight(1f),
                )
                SurgePillButton(
                    text = if (saving) "正在保存" else "保存",
                    onClick = { onSave(PerAppConfig(mode, selected.sorted())) },
                    filled = true,
                    enabled = dirty && !invalid && !saving,
                )
            }
        },
    ) { padding ->
        Column(modifier = Modifier.fillMaxSize().padding(padding)) {
            SurgePillSegments(
                options = PerAppMode.entries,
                selected = mode,
                label = PerAppMode::label,
                enabled = saved != null,
                modifier = Modifier.padding(horizontal = 16.dp),
                onSelect = { mode = it },
            )
            Text(
                text = mode.summary,
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
                modifier = Modifier.padding(horizontal = 20.dp, vertical = 8.dp),
            )
            if (mode == PerAppMode.ALL) {
                EmptyState("所有应用都经过 VPN", "切换到另外两种模式后可以挑选应用", icon = Icons.Outlined.Apps)
                return@Column
            }
            if (apps == null || saved == null) {
                EmptyState("正在读取应用列表", loading = true)
                return@Column
            }
            val shown = remember(apps, filter, query, if (filter == AppFilter.SELECTED) selected else null) {
                filterApps(apps, filter, selected, query)
            }
            SurgeSearchBar(
                query = query,
                placeholder = "搜索应用名或包名",
                modifier = Modifier.padding(horizontal = 16.dp),
                onChange = { query = it },
            )
            val names = remember(shown) { shown.map { it.packageName }.toSet() }
            val allSelected = names.isNotEmpty() && selected.containsAll(names)
            ChipRow(Modifier.padding(top = 4.dp)) {
                AppFilter.entries.forEach { item ->
                    val label = if (item == AppFilter.SELECTED) "${item.label} ${selected.size}" else item.label
                    SurgeFilterPill(label, filter == item) { filter = item }
                }
            }
            Row(
                modifier = Modifier.fillMaxWidth().padding(start = 16.dp, end = 8.dp),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                Text(
                    text = "${shown.size} 个应用",
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                    modifier = Modifier.weight(1f),
                )
                TextButton(
                    onClick = { selected = if (allSelected) selected - names else selected + names },
                    enabled = names.isNotEmpty(),
                ) { Text(if (allSelected) "取消全选" else "全选") }
                TextButton(onClick = { selected = names - selected + (selected - names) }, enabled = names.isNotEmpty()) {
                    Text("反选")
                }
            }
            if (shown.isEmpty()) {
                EmptyState(
                    title = if (filter == AppFilter.SELECTED && query.isBlank()) "还没有选择应用" else "没有匹配的应用",
                    icon = Icons.Outlined.SearchOff,
                )
            } else {
                LazyColumn(
                    modifier = Modifier.fillMaxSize(),
                    contentPadding = PaddingValues(start = 16.dp, end = 16.dp, bottom = 16.dp),
                ) {
                    itemsIndexed(
                        items = shown,
                        key = { _, it -> it.packageName },
                        contentType = { _, _ -> "app_row" },
                    ) { index, app ->
                        val isFirst = index == 0
                        val isLast = index == shown.lastIndex
                        Column(Modifier.surgeGroupedRow(isFirst = isFirst, isLast = isLast)) {
                            AppRow(app, app.packageName in selected, appInfoCache) {
                                selected = if (app.packageName in selected) {
                                    selected - app.packageName
                                } else {
                                    selected + app.packageName
                                }
                            }
                            if (!isLast) SurgeIndentedDivider(start = 64.dp)
                        }
                    }
                }
            }
        }
    }

    if (confirmLeave) DiscardChangesDialog(onDismiss = { confirmLeave = false }, onDiscard = onBack)
}

@Composable
private fun AppRow(app: InstalledApp, checked: Boolean, cache: AppInfoCache, onToggle: () -> Unit) {
    val info by produceState(cache.getCached(app.packageName), app.packageName) {
        value = cache.load(app.packageName)
    }
    val checkTint by animateColorAsState(
        if (checked) MaterialTheme.colorScheme.primary else MaterialTheme.colorScheme.outline.copy(alpha = SurgeAlpha.Secondary),
        label = "appCheck",
    )
    Row(
        modifier = Modifier
            .fillMaxWidth()
            .toggleable(value = checked, role = Role.Checkbox) { onToggle() }
            .padding(horizontal = 16.dp, vertical = 10.dp),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(12.dp),
    ) {
        Box(modifier = Modifier.size(38.dp).clip(ConcordShapes.icon)) {
            val icon = info?.icon
            if (icon != null) {
                Image(bitmap = icon, contentDescription = null, modifier = Modifier.fillMaxSize())
            } else {
                Surface(
                    shape = ConcordShapes.icon,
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
                color = MaterialTheme.colorScheme.onSurfaceVariant,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
            )
        }
        Icon(
            if (checked) Icons.Filled.CheckCircle else Icons.Outlined.RadioButtonUnchecked,
            contentDescription = null,
            tint = checkTint,
            modifier = Modifier.size(22.dp),
        )
    }
}
