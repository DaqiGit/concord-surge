package io.concordsurge.ui.rules

import androidx.activity.compose.BackHandler
import androidx.compose.foundation.ExperimentalFoundationApi
import androidx.compose.foundation.clickable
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
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.LazyListScope
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.foundation.relocation.BringIntoViewRequester
import androidx.compose.foundation.relocation.bringIntoViewRequester
import androidx.compose.foundation.rememberScrollState
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.outlined.Rule
import androidx.compose.material.icons.outlined.Add
import androidx.compose.material.icons.outlined.ArrowDownward
import androidx.compose.material.icons.outlined.ArrowUpward
import androidx.compose.material.icons.outlined.Delete
import androidx.compose.material.icons.outlined.Edit
import androidx.compose.material.icons.outlined.MoreVert
import androidx.compose.material.icons.outlined.SearchOff
import androidx.compose.material.icons.outlined.VerticalAlignTop
import androidx.compose.material3.Button
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedTextField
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
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import io.concordsurge.shared.model.RuleLine
import io.concordsurge.shared.model.RulesOverview
import io.concordsurge.ui.ConcordChip
import io.concordsurge.ui.ConcordDialog
import io.concordsurge.ui.ConcordMenu
import io.concordsurge.ui.DiscardChangesDialog
import io.concordsurge.ui.EmptyState
import io.concordsurge.ui.ListBottomPadding
import io.concordsurge.ui.MiniTag
import io.concordsurge.ui.MonoText
import io.concordsurge.ui.SurgeBottomBar
import io.concordsurge.ui.SurgeCircleActionButton
import io.concordsurge.ui.SurgeIndentedDivider
import io.concordsurge.ui.SurgeIosSwitch
import io.concordsurge.ui.SurgePillButton
import io.concordsurge.ui.SurgePillSegments
import io.concordsurge.ui.SurgeSearchBar
import io.concordsurge.ui.SurgeSecondaryPage
import io.concordsurge.ui.YamlErrorBanner
import io.concordsurge.ui.surgeGroupedRow
import io.concordsurge.ui.theme.extraColors

private enum class RulesPage { EDIT, ACTIVE }

@Composable
fun RulesScreen(
    overview: RulesOverview,
    saving: Boolean,
    onBack: () -> Unit,
    onSaveRules: (rules: List<String>, baseDigest: String) -> Unit,
    onOpenEditor: () -> Unit,
) {
    var page by rememberSaveable { mutableStateOf(RulesPage.EDIT) }
    var query by rememberSaveable { mutableStateOf("") }
    // Without the rules of the profile there is nothing an edit could be based on.
    val parseError = overview.yamlParseError
    val editable = parseError == null && !saving

    val draftRules = remember { mutableStateListOf<String>().apply { addAll(overview.yamlRules) } }
    LaunchedEffect(overview.yamlRules, parseError) {
        // A failed reload must not take the unsaved edits with it.
        if (parseError != null || draftRules.toList() == overview.yamlRules) return@LaunchedEffect
        draftRules.clear()
        draftRules.addAll(overview.yamlRules)
    }
    val dirty by remember(overview.yamlRules, parseError) {
        derivedStateOf { parseError == null && draftRules.toList() != overview.yamlRules }
    }

    fun save() = onSaveRules(draftRules.toList(), overview.rulesDigest)

    fun move(from: Int, to: Int) = draftRules.add(to, draftRules.removeAt(from))

    var addDialogOpen by remember { mutableStateOf(false) }
    var editingIndex by remember { mutableStateOf<Int?>(null) }
    var confirmLeave by remember { mutableStateOf(false) }
    BackHandler(enabled = dirty) { confirmLeave = true }

    SurgeSecondaryPage(
        title = "规则管理",
        onBack = { if (dirty) confirmLeave = true else onBack() },
        actions = {
            SurgeCircleActionButton(Icons.Outlined.Add, "添加规则", { addDialogOpen = true }, enabled = editable)
        },
        bottomBar = {
            if (dirty) {
                SurgeBottomBar(Modifier.navigationBarsPadding()) {
                    Text(
                        text = "规则有未保存的修改",
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.tertiary,
                        modifier = Modifier.weight(1f),
                    )
                    SurgePillButton(if (saving) "校验中…" else "保存并生效", ::save, filled = true, enabled = !saving)
                }
            }
        },
    ) { innerPadding ->
        Column(modifier = Modifier.fillMaxSize().padding(innerPadding)) {
            SurgePillSegments(
                options = RulesPage.entries,
                selected = page,
                label = { if (it == RulesPage.EDIT) "可编辑 ${draftRules.size}" else "已生效 ${overview.activeRules.size}" },
                modifier = Modifier.padding(horizontal = 16.dp),
                onSelect = { page = it },
            )
            SurgeSearchBar(
                query = query,
                placeholder = "搜索规则类型、内容或策略",
                modifier = Modifier.padding(horizontal = 16.dp, vertical = 10.dp),
                onChange = { query = it },
            )
            if (parseError != null) {
                YamlErrorBanner(parseError, onOpenEditor, Modifier.padding(start = 16.dp, end = 16.dp, bottom = 8.dp))
            }

            val needle = query.trim()
            if (page == RulesPage.EDIT) {
                val lines = draftRules.withIndex().filter { needle.isEmpty() || it.value.contains(needle, ignoreCase = true) }
                if (lines.isEmpty()) {
                    when {
                        parseError != null -> EmptyState("规则没有读出来", "可以在「已生效」查看正在使用的规则")
                        draftRules.isEmpty() -> EmptyState("暂无规则", "点右上角 + 添加规则", icon = Icons.AutoMirrored.Outlined.Rule)
                        else -> NoMatch { query = "" }
                    }
                } else {
                    RuleList {
                        itemsIndexed(lines, key = { _, it -> "${it.index}:${it.value}" }) { position, (index, line) ->
                            val rule = remember(line) { RuleLine.parse(line) }
                            RuleRow(
                                position = position,
                                count = lines.size,
                                index = index,
                                type = rule.type,
                                payload = rule.payload,
                                target = rule.target,
                                params = rule.params,
                                onClick = if (editable) ({ editingIndex = index }) else null,
                            ) {
                                RuleMenu(
                                    enabled = editable,
                                    // Places in a filtered list say nothing about the order.
                                    canMoveUp = needle.isEmpty() && index > 0,
                                    canMoveDown = needle.isEmpty() && index < draftRules.lastIndex,
                                    onMoveUp = { move(index, index - 1) },
                                    onMoveDown = { move(index, index + 1) },
                                    onMoveToTop = { move(index, 0) },
                                    onEdit = { editingIndex = index },
                                    onDelete = { draftRules.removeAt(index) },
                                )
                            }
                        }
                    }
                }
            } else {
                val active = remember(overview.activeRules, needle) {
                    overview.activeRules.filter { rule ->
                        needle.isEmpty() ||
                            listOf(rule.type, rule.payload, rule.target).any { it.contains(needle, ignoreCase = true) }
                    }
                }
                when {
                    active.isNotEmpty() -> RuleList {
                        itemsIndexed(active, key = { _, it -> "${it.index}:${it.type}:${it.payload}" }) { position, rule ->
                            RuleRow(position, active.size, rule.index, rule.type, rule.payload, rule.target, emptyList(), onClick = null)
                        }
                    }

                    needle.isEmpty() -> EmptyState("暂无生效规则", icon = Icons.AutoMirrored.Outlined.Rule)
                    else -> NoMatch { query = "" }
                }
            }
        }
    }

    if (confirmLeave) DiscardChangesDialog(onDismiss = { confirmLeave = false }, onDiscard = onBack)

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

@Composable
private fun NoMatch(onClear: () -> Unit) = EmptyState(
    title = "无匹配规则",
    icon = Icons.Outlined.SearchOff,
    action = { SurgePillButton("清除搜索", onClear) },
)

@Composable
private fun RuleList(content: LazyListScope.() -> Unit) = LazyColumn(
    modifier = Modifier.fillMaxSize(),
    contentPadding = PaddingValues(start = 16.dp, end = 16.dp, bottom = ListBottomPadding),
    content = content,
)

@Composable
private fun RuleRow(
    position: Int,
    count: Int,
    index: Int,
    type: String,
    payload: String,
    target: String,
    params: List<String>,
    onClick: (() -> Unit)?,
    actions: @Composable () -> Unit = {},
) {
    Column(Modifier.surgeGroupedRow(position, count)) {
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .then(if (onClick != null) Modifier.clickable(onClick = onClick) else Modifier)
                .padding(start = 14.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            Text(
                text = "${index + 1}",
                style = MaterialTheme.typography.labelMedium,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
                textAlign = TextAlign.End,
                modifier = Modifier.widthIn(min = 22.dp),
            )
            Spacer(Modifier.width(12.dp))
            Column(
                modifier = Modifier.weight(1f).padding(vertical = 10.dp),
                verticalArrangement = Arrangement.spacedBy(5.dp),
            ) {
                if (payload.isBlank()) {
                    Text("其余全部流量", style = MaterialTheme.typography.bodySmall)
                } else {
                    MonoText(payload, maxLines = 3)
                }
                Row(horizontalArrangement = Arrangement.spacedBy(5.dp)) {
                    MiniTag(type, MaterialTheme.colorScheme.primary)
                    if (target.isNotBlank()) MiniTag(target, targetColor(target), Modifier.weight(1f, fill = false))
                    params.forEach { MiniTag(it, MaterialTheme.colorScheme.onSurfaceVariant) }
                }
            }
            actions()
            Spacer(Modifier.width(8.dp))
        }
        if (position < count - 1) SurgeIndentedDivider(start = 48.dp)
    }
}

@Composable
private fun targetColor(target: String): Color = when (target.uppercase()) {
    "DIRECT" -> MaterialTheme.colorScheme.secondary
    "REJECT", "REJECT-DROP" -> MaterialTheme.colorScheme.error
    else -> MaterialTheme.extraColors.violet
}

@Composable
private fun RuleMenu(
    enabled: Boolean,
    canMoveUp: Boolean,
    canMoveDown: Boolean,
    onMoveUp: () -> Unit,
    onMoveDown: () -> Unit,
    onMoveToTop: () -> Unit,
    onEdit: () -> Unit,
    onDelete: () -> Unit,
) {
    var open by remember { mutableStateOf(false) }
    Box {
        IconButton(onClick = { open = true }, enabled = enabled) {
            Icon(
                Icons.Outlined.MoreVert,
                contentDescription = "规则操作",
                tint = MaterialTheme.colorScheme.onSurfaceVariant,
            )
        }
        ConcordMenu(expanded = open, onDismissRequest = { open = false }) {
            @Composable
            fun entry(text: String, icon: ImageVector, enabled: Boolean = true, onClick: () -> Unit) = DropdownMenuItem(
                text = { Text(text) },
                leadingIcon = { Icon(icon, contentDescription = null) },
                enabled = enabled,
                onClick = {
                    open = false
                    onClick()
                },
            )
            entry("编辑", Icons.Outlined.Edit, onClick = onEdit)
            entry("上移", Icons.Outlined.ArrowUpward, canMoveUp, onMoveUp)
            entry("下移", Icons.Outlined.ArrowDownward, canMoveDown, onMoveDown)
            entry("移到最前", Icons.Outlined.VerticalAlignTop, canMoveUp, onMoveToTop)
            entry("删除", Icons.Outlined.Delete, onClick = onDelete)
        }
    }
}

/** What a rule made of other rules means, and how it is written. */
private fun compositeHelp(type: String): String = when (type.uppercase()) {
    "AND" -> "括号里的条件全部满足才命中：AND,((条件一),(条件二)),策略"
    "OR" -> "括号里的条件满足任意一个就命中：OR,((条件一),(条件二)),策略"
    "NOT" -> "括号里的条件不满足时命中，只能写一个：NOT,((条件)),策略"
    "SUB-RULE" -> "满足条件后转到一组子规则：SUB-RULE,(条件),子规则名称"
    else -> "这条规则含有逗号或引号，只能作为整行文本编辑"
}

@OptIn(ExperimentalLayoutApi::class, ExperimentalFoundationApi::class)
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

    ConcordDialog(
        title = title,
        onDismiss = onDismiss,
        dismissOnClickOutside = false,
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
                    val selected = type.equals(t, ignoreCase = true)
                    val requester = remember { BringIntoViewRequester() }
                    // The type of an existing rule may lie outside the row's first screen.
                    if (selected) LaunchedEffect(Unit) { requester.bringIntoView() }
                    Box(modifier = Modifier.bringIntoViewRequester(requester)) {
                        ConcordChip(t, selected) {
                            type = t
                            text = if (RuleLine.isComposite(t)) RuleLine.template(t, target) else null
                            if (!RuleLine.takesNoResolve(t)) params = params - "no-resolve"
                            if (!RuleLine.takesParams(t)) params = emptyList()
                        }
                    }
                }
            }
        }

        val currentText = text
        if (currentText != null) {
            OutlinedTextField(
                value = currentText,
                onValueChange = { text = it.replace("\n", "") },
                label = { Text("完整规则") },
                supportingText = { Text("${compositeHelp(RuleLine.parse(currentText).type)}。保存时由核心校验。") },
                textStyle = MaterialTheme.typography.bodySmall.copy(fontFamily = FontFamily.Monospace),
                modifier = Modifier.fillMaxWidth(),
            )
        } else {
            if (!isMatch) {
                OutlinedTextField(
                    value = payload,
                    onValueChange = { payload = it },
                    label = { Text("匹配内容") },
                    singleLine = true,
                    modifier = Modifier.fillMaxWidth(),
                )
            }

            Text("目标策略", style = MaterialTheme.typography.labelMedium)
            FlowRow(
                horizontalArrangement = Arrangement.spacedBy(6.dp),
            ) {
                targets.forEach { tgt ->
                    ConcordChip(tgt, target == tgt) { target = tgt }
                }
            }

            if (RuleLine.takesNoResolve(type)) {
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.SpaceBetween,
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    Column(Modifier.weight(1f)) {
                        Text("no-resolve", style = MaterialTheme.typography.bodyMedium)
                        Text(
                            text = "目标是域名时不为这条规则解析 DNS",
                            style = MaterialTheme.typography.bodySmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                        )
                    }
                    SurgeIosSwitch(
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
                SurgeIosSwitch(checked = atTop, onCheckedChange = { atTop = it })
            }
        }
    }
}
