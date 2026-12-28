package io.concordsurge.ui.rules

import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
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
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.outlined.ArrowBack
import androidx.compose.material.icons.outlined.Add
import androidx.compose.material.icons.outlined.ArrowDownward
import androidx.compose.material.icons.outlined.ArrowUpward
import androidx.compose.material.icons.outlined.Close
import androidx.compose.material.icons.outlined.Delete
import androidx.compose.material.icons.outlined.Edit
import androidx.compose.material.icons.outlined.Search
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.Card
import androidx.compose.material3.CardDefaults
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.FilterChip
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Scaffold
import androidx.compose.material3.SegmentedButton
import androidx.compose.material3.SegmentedButtonDefaults
import androidx.compose.material3.SingleChoiceSegmentedButtonRow
import androidx.compose.material3.Surface
import androidx.compose.material3.Switch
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
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import io.concordsurge.shared.model.RuleLine
import io.concordsurge.shared.model.RulesOverview
import io.concordsurge.ui.YamlErrorBanner
import io.concordsurge.ui.requests.MiniTag

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun RulesScreen(
    overview: RulesOverview,
    saving: Boolean,
    onBack: () -> Unit,
    onSaveRules: (rules: List<String>, baseDigest: String) -> Unit,
    onOpenEditor: () -> Unit,
) {
    var segment by remember { mutableIntStateOf(0) } // 0 = 编辑规则, 1 = 当前生效规则
    var query by remember { mutableStateOf("") }
    // Without the rules of the profile there is nothing an edit could be based on.
    val parseError = overview.yamlParseError
    val editable = parseError == null && !saving

    val draftRules = remember { mutableStateListOf<String>() }
    LaunchedEffect(overview.yamlRules, parseError) {
        // A failed reload must not take the unsaved edits with it.
        if (parseError != null) return@LaunchedEffect
        draftRules.clear()
        draftRules.addAll(overview.yamlRules)
    }
    val dirty = parseError == null && draftRules.toList() != overview.yamlRules

    fun save() = onSaveRules(draftRules.toList(), overview.rulesDigest)

    var addDialogOpen by remember { mutableStateOf(false) }
    var editingIndex by remember { mutableStateOf<Int?>(null) }

    Scaffold(
        topBar = {
            TopAppBar(
                title = { Text("规则管理", fontWeight = FontWeight.SemiBold) },
                navigationIcon = {
                    IconButton(onClick = onBack) {
                        Icon(Icons.AutoMirrored.Outlined.ArrowBack, contentDescription = "返回")
                    }
                },
                actions = {
                    IconButton(onClick = { addDialogOpen = true }, enabled = editable) {
                        Icon(Icons.Outlined.Add, contentDescription = "添加规则")
                    }
                    if (dirty) {
                        Button(
                            onClick = ::save,
                            enabled = !saving,
                            contentPadding = PaddingValues(horizontal = 12.dp, vertical = 6.dp),
                            modifier = Modifier.padding(end = 8.dp),
                        ) {
                            Text(if (saving) "校验中…" else "保存生效")
                        }
                    }
                },
            )
        },
    ) { innerPadding ->
        Column(
            modifier = Modifier
                .fillMaxSize()
                .padding(innerPadding),
        ) {
            SingleChoiceSegmentedButtonRow(
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(horizontal = 16.dp, vertical = 6.dp),
            ) {
                SegmentedButton(
                    selected = segment == 0,
                    onClick = { segment = 0 },
                    shape = SegmentedButtonDefaults.itemShape(0, 2),
                    label = { Text("编辑规则 (${draftRules.size})") },
                )
                SegmentedButton(
                    selected = segment == 1,
                    onClick = { segment = 1 },
                    shape = SegmentedButtonDefaults.itemShape(1, 2),
                    label = { Text("生效规则 (${overview.activeRules.size})") },
                )
            }

            OutlinedTextField(
                value = query,
                onValueChange = { query = it },
                placeholder = { Text("搜索规则类型、域名/IP 或目标策略") },
                leadingIcon = { Icon(Icons.Outlined.Search, null, Modifier.size(18.dp)) },
                trailingIcon = {
                    if (query.isNotEmpty()) {
                        IconButton(onClick = { query = "" }) {
                            Icon(Icons.Outlined.Close, null, Modifier.size(16.dp))
                        }
                    }
                },
                singleLine = true,
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(horizontal = 16.dp, vertical = 6.dp),
            )

            if (parseError != null) {
                YamlErrorBanner(parseError, onOpenEditor, Modifier.padding(horizontal = 16.dp, vertical = 4.dp))
            }

            if (dirty && segment == 0) {
                Surface(
                    color = MaterialTheme.colorScheme.primaryContainer.copy(alpha = 0.55f),
                    modifier = Modifier
                        .fillMaxWidth()
                        .padding(horizontal = 16.dp, vertical = 4.dp),
                    shape = RoundedCornerShape(10.dp),
                ) {
                    Row(
                        modifier = Modifier.padding(horizontal = 12.dp, vertical = 8.dp),
                        horizontalArrangement = Arrangement.SpaceBetween,
                        verticalAlignment = Alignment.CenterVertically,
                    ) {
                        Text(
                            text = "规则有未保存的修改",
                            style = MaterialTheme.typography.bodySmall,
                            modifier = Modifier.weight(1f),
                        )
                        TextButton(
                            onClick = ::save,
                            enabled = !saving,
                        ) {
                            Text("立即应用")
                        }
                    }
                }
            }

            if (segment == 0) {
                val q = query.trim().lowercase()
                val indexed = draftRules.mapIndexed { idx, line -> idx to line }
                    .filter { (_, line) -> q.isEmpty() || line.lowercase().contains(q) }

                if (indexed.isEmpty()) {
                    Box(Modifier.fillMaxSize(), contentAlignment = Alignment.Center) {
                        Text(
                            text = when {
                                parseError != null -> "规则没有读出来，可以在「生效规则」查看正在使用的规则"
                                draftRules.isEmpty() -> "暂无规则，点右上角 + 添加规则"
                                else -> "无匹配规则"
                            },
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                        )
                    }
                } else {
                    LazyColumn(
                        modifier = Modifier.fillMaxSize(),
                        contentPadding = PaddingValues(16.dp),
                        verticalArrangement = Arrangement.spacedBy(8.dp),
                    ) {
                        itemsIndexed(indexed, key = { _, pair -> "${pair.first}:${pair.second}" }) { _, (origIdx, ruleLine) ->
                            val parsed = remember(ruleLine) { RuleLine.parse(ruleLine) }
                            Card(
                                shape = RoundedCornerShape(12.dp),
                                colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surfaceContainer),
                                border = BorderStroke(1.dp, MaterialTheme.colorScheme.outline.copy(alpha = 0.3f)),
                            ) {
                                Row(
                                    modifier = Modifier
                                        .fillMaxWidth()
                                        .padding(horizontal = 12.dp, vertical = 8.dp),
                                    verticalAlignment = Alignment.CenterVertically,
                                ) {
                                    Column(modifier = Modifier.weight(1f)) {
                                        Row(verticalAlignment = Alignment.CenterVertically) {
                                            Text(
                                                text = "#${origIdx + 1}",
                                                style = MaterialTheme.typography.labelSmall,
                                                fontFamily = FontFamily.Monospace,
                                                color = MaterialTheme.colorScheme.onSurfaceVariant,
                                            )
                                            Spacer(Modifier.width(6.dp))
                                            MiniTag(text = parsed.type, color = MaterialTheme.colorScheme.primary)
                                            if (parsed.target.isNotBlank()) {
                                                Spacer(Modifier.width(6.dp))
                                                MiniTag(
                                                    text = parsed.target,
                                                    color = when (parsed.target.uppercase()) {
                                                        "DIRECT" -> MaterialTheme.colorScheme.secondary
                                                        "REJECT", "REJECT-DROP" -> MaterialTheme.colorScheme.error
                                                        else -> MaterialTheme.colorScheme.tertiary
                                                    },
                                                )
                                            }
                                        }
                                        if (parsed.payload.isNotBlank()) {
                                            Spacer(Modifier.height(4.dp))
                                            Text(
                                                text = (listOf(parsed.payload) + parsed.params).joinToString(","),
                                                style = MaterialTheme.typography.bodySmall,
                                                fontFamily = FontFamily.Monospace,
                                                maxLines = 2,
                                                overflow = TextOverflow.Ellipsis,
                                            )
                                        }
                                    }

                                    // Reorder / Edit / Delete controls
                                    if (q.isEmpty()) {
                                        IconButton(
                                            onClick = {
                                                if (origIdx > 0) {
                                                    val item = draftRules.removeAt(origIdx)
                                                    draftRules.add(origIdx - 1, item)
                                                }
                                            },
                                            enabled = editable && origIdx > 0,
                                            modifier = Modifier.size(32.dp),
                                        ) {
                                            Icon(Icons.Outlined.ArrowUpward, "上移", Modifier.size(16.dp))
                                        }
                                        IconButton(
                                            onClick = {
                                                if (origIdx < draftRules.lastIndex) {
                                                    val item = draftRules.removeAt(origIdx)
                                                    draftRules.add(origIdx + 1, item)
                                                }
                                            },
                                            enabled = editable && origIdx < draftRules.lastIndex,
                                            modifier = Modifier.size(32.dp),
                                        ) {
                                            Icon(Icons.Outlined.ArrowDownward, "下移", Modifier.size(16.dp))
                                        }
                                    }
                                    IconButton(
                                        onClick = { editingIndex = origIdx },
                                        enabled = editable,
                                        modifier = Modifier.size(32.dp),
                                    ) {
                                        Icon(Icons.Outlined.Edit, "编辑", Modifier.size(16.dp))
                                    }
                                    IconButton(
                                        onClick = {
                                            draftRules.removeAt(origIdx)
                                        },
                                        enabled = editable,
                                        modifier = Modifier.size(32.dp),
                                    ) {
                                        Icon(
                                            Icons.Outlined.Delete,
                                            "删除",
                                            tint = MaterialTheme.colorScheme.error,
                                            modifier = Modifier.size(16.dp),
                                        )
                                    }
                                }
                            }
                        }
                    }
                }
            } else {
                val q = query.trim().lowercase()
                val active = overview.activeRules.filter { r ->
                    q.isEmpty() ||
                        r.type.lowercase().contains(q) ||
                        r.payload.lowercase().contains(q) ||
                        r.target.lowercase().contains(q)
                }
                if (active.isEmpty()) {
                    Box(Modifier.fillMaxSize(), contentAlignment = Alignment.Center) {
                        Text("暂无生效规则", color = MaterialTheme.colorScheme.onSurfaceVariant)
                    }
                } else {
                    LazyColumn(
                        modifier = Modifier.fillMaxSize(),
                        contentPadding = PaddingValues(16.dp),
                        verticalArrangement = Arrangement.spacedBy(8.dp),
                    ) {
                        itemsIndexed(active, key = { _, r -> "${r.index}:${r.type}:${r.payload}" }) { _, r ->
                            Card(
                                shape = RoundedCornerShape(12.dp),
                                colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surfaceContainer),
                                border = BorderStroke(1.dp, MaterialTheme.colorScheme.outline.copy(alpha = 0.28f)),
                            ) {
                                Row(
                                    modifier = Modifier
                                        .fillMaxWidth()
                                        .padding(12.dp),
                                    verticalAlignment = Alignment.CenterVertically,
                                    horizontalArrangement = Arrangement.SpaceBetween,
                                ) {
                                    Column(modifier = Modifier.weight(1f)) {
                                        Row(verticalAlignment = Alignment.CenterVertically) {
                                            Text(
                                                text = "#${r.index + 1}",
                                                style = MaterialTheme.typography.labelSmall,
                                                fontFamily = FontFamily.Monospace,
                                                color = MaterialTheme.colorScheme.onSurfaceVariant,
                                            )
                                            Spacer(Modifier.width(6.dp))
                                            MiniTag(text = r.type, color = MaterialTheme.colorScheme.primary)
                                        }
                                        if (r.payload.isNotBlank()) {
                                            Spacer(Modifier.height(4.dp))
                                            Text(
                                                text = r.payload,
                                                style = MaterialTheme.typography.bodySmall,
                                                fontFamily = FontFamily.Monospace,
                                            )
                                        }
                                    }
                                    Spacer(Modifier.width(8.dp))
                                    MiniTag(
                                        text = r.target,
                                        color = when (r.target.uppercase()) {
                                            "DIRECT" -> MaterialTheme.colorScheme.secondary
                                            "REJECT", "REJECT-DROP" -> MaterialTheme.colorScheme.error
                                            else -> MaterialTheme.colorScheme.tertiary
                                        },
                                    )
                                }
                            }
                        }
                    }
                }
            }
        }
    }

    if (addDialogOpen) {
        RuleEditorDialog(
            title = "添加分流规则",
            initialRule = null,
            availableTargets = overview.availableTargets.ifEmpty { listOf("PROXY", "DIRECT", "REJECT") },
            showPositionOption = true,
            onDismiss = { addDialogOpen = false },
            onConfirm = { line, atTop ->
                addDialogOpen = false
                if (atTop) {
                    draftRules.add(0, line)
                } else {
                    val matchIdx = draftRules.indexOfFirst { it.startsWith("MATCH,", ignoreCase = true) }
                    if (matchIdx >= 0 && !line.startsWith("MATCH,", ignoreCase = true)) {
                        draftRules.add(matchIdx, line)
                    } else {
                        draftRules.add(line)
                    }
                }
                save()
            },
        )
    }

    editingIndex?.let { idx ->
        val existing = draftRules.getOrNull(idx)
        if (existing != null) {
            RuleEditorDialog(
                title = "编辑规则 #${idx + 1}",
                initialRule = existing,
                availableTargets = overview.availableTargets.ifEmpty { listOf("PROXY", "DIRECT", "REJECT") },
                showPositionOption = false,
                onDismiss = { editingIndex = null },
                onConfirm = { line, _ ->
                    editingIndex = null
                    draftRules[idx] = line
                    save()
                },
            )
        } else {
            editingIndex = null
        }
    }
}

@OptIn(ExperimentalLayoutApi::class)
@Composable
private fun RuleEditorDialog(
    title: String,
    initialRule: String?,
    availableTargets: List<String>,
    showPositionOption: Boolean,
    onDismiss: () -> Unit,
    onConfirm: (ruleLine: String, atTop: Boolean) -> Unit,
) {
    val parsed = remember(initialRule) { initialRule?.let(RuleLine::parse) }
    var type by remember(initialRule) { mutableStateOf(parsed?.type ?: "DOMAIN-SUFFIX") }
    var payload by remember(initialRule) { mutableStateOf(parsed?.payload.orEmpty()) }
    var target by remember(initialRule) {
        mutableStateOf(parsed?.target?.ifBlank { null } ?: availableTargets.firstOrNull().orEmpty())
    }
    var params by remember(initialRule) { mutableStateOf(parsed?.params.orEmpty()) }
    // The whole rule as text: for nested expressions, which fields would tear apart.
    var text by remember(initialRule) { mutableStateOf(initialRule.takeIf { parsed?.textOnly == true }) }
    var atTop by remember { mutableStateOf(true) }

    val isMatch = type.equals("MATCH", ignoreCase = true)
    val types = remember(parsed) { (RuleLine.COMMON_TYPES + listOfNotNull(parsed?.type)).distinct() }
    val targets = remember(parsed, availableTargets) {
        (availableTargets + listOfNotNull(parsed?.target?.ifBlank { null })).distinct()
    }

    AlertDialog(
        onDismissRequest = onDismiss,
        title = { Text(title) },
        text = {
            Column(
                modifier = Modifier.verticalScroll(rememberScrollState()),
                verticalArrangement = Arrangement.spacedBy(10.dp),
            ) {
                // An existing nested rule keeps its type; switching it would lose the expression.
                if (parsed?.textOnly != true) {
                    Text("规则类型", style = MaterialTheme.typography.labelMedium)
                    Row(
                        modifier = Modifier
                            .fillMaxWidth()
                            .horizontalScroll(rememberScrollState()),
                        horizontalArrangement = Arrangement.spacedBy(6.dp),
                    ) {
                        types.forEach { t ->
                            FilterChip(
                                selected = type.equals(t, ignoreCase = true),
                                onClick = {
                                    type = t
                                    text = if (RuleLine.isComposite(t)) RuleLine.template(t, target) else null
                                    if (!RuleLine.takesNoResolve(t)) params = params - "no-resolve"
                                    if (!RuleLine.takesParams(t)) params = emptyList()
                                },
                                label = { Text(t) },
                            )
                        }
                    }
                }

                val currentText = text
                if (currentText != null) {
                    OutlinedTextField(
                        value = currentText,
                        onValueChange = { text = it.replace("\n", "") },
                        label = { Text("完整规则") },
                        supportingText = { Text("组合规则只能作为文本编辑，保存时由核心校验") },
                        textStyle = MaterialTheme.typography.bodySmall.copy(fontFamily = FontFamily.Monospace),
                        modifier = Modifier.fillMaxWidth(),
                    )
                } else {
                    if (!isMatch) {
                        OutlinedTextField(
                            value = payload,
                            onValueChange = { payload = it },
                            label = { Text("匹配值 (Payload，如 google.com / 192.168.0.0/16)") },
                            singleLine = true,
                            modifier = Modifier.fillMaxWidth(),
                        )
                    }

                    Text("目标策略", style = MaterialTheme.typography.labelMedium)
                    FlowRow(
                        horizontalArrangement = Arrangement.spacedBy(6.dp),
                        verticalArrangement = Arrangement.spacedBy(4.dp),
                    ) {
                        targets.forEach { tgt ->
                            FilterChip(
                                selected = target == tgt,
                                onClick = { target = tgt },
                                label = { Text(tgt) },
                            )
                        }
                    }

                    if (RuleLine.takesNoResolve(type)) {
                        Row(
                            modifier = Modifier.fillMaxWidth(),
                            horizontalArrangement = Arrangement.SpaceBetween,
                            verticalAlignment = Alignment.CenterVertically,
                        ) {
                            Text("附加 no-resolve", style = MaterialTheme.typography.bodySmall)
                            Switch(
                                checked = "no-resolve" in params,
                                onCheckedChange = { params = if (it) params + "no-resolve" else params - "no-resolve" },
                            )
                        }
                    }
                    val others = params - "no-resolve"
                    if (others.isNotEmpty()) {
                        Text("其他参数会保留：${others.joinToString(",")}", style = MaterialTheme.typography.bodySmall)
                    }
                }

                if (showPositionOption) {
                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        horizontalArrangement = Arrangement.SpaceBetween,
                        verticalAlignment = Alignment.CenterVertically,
                    ) {
                        Text("插入规则顶部（最高优先级）", style = MaterialTheme.typography.bodySmall)
                        Switch(checked = atTop, onCheckedChange = { atTop = it })
                    }
                }
            }
        },
        confirmButton = {
            val line = text?.trim() ?: RuleLine.format(type, payload, target, params)
            val valid = if (text != null) {
                RuleLine.parse(line).let { it.type.isNotEmpty() && it.target.isNotEmpty() }
            } else {
                target.isNotBlank() && (isMatch || payload.isNotBlank())
            }
            Button(enabled = valid, onClick = { onConfirm(line, atTop) }) { Text("确定") }
        },
        dismissButton = {
            TextButton(onClick = onDismiss) { Text("取消") }
        },
    )
}
