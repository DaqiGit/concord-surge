package io.concordsurge.ui.proxies

import androidx.activity.compose.BackHandler
import androidx.compose.animation.AnimatedContent
import androidx.compose.animation.AnimatedVisibility
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.outlined.ArrowDownward
import androidx.compose.material.icons.outlined.ArrowUpward
import androidx.compose.material.icons.outlined.Remove
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateListOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalHapticFeedback
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import io.concordsurge.shared.model.ProxyGroupDraft
import io.concordsurge.shared.model.ProxyGroupEditData
import io.concordsurge.ui.ConfirmDialog
import io.concordsurge.ui.EmptyState
import io.concordsurge.ui.SurgeCardSurface
import io.concordsurge.ui.SurgeFormActionRow
import io.concordsurge.ui.SurgeFormCheckRow
import io.concordsurge.ui.SurgeFormNavRow
import io.concordsurge.ui.SurgeFormPickerRow
import io.concordsurge.ui.SurgeFormSwitchRow
import io.concordsurge.ui.SurgeFormTextRow
import io.concordsurge.ui.SurgeIndentedDivider
import io.concordsurge.ui.SurgeInsetGroup
import io.concordsurge.ui.SurgeModalFormPage
import io.concordsurge.ui.SurgeSearchBar
import io.concordsurge.ui.YamlErrorBanner
import io.concordsurge.ui.theme.ConcordShapes
import io.concordsurge.ui.theme.extraColors
import io.concordsurge.ui.theme.SurgeHaptics.tick
import io.concordsurge.ui.theme.SurgeMotion
import io.concordsurge.ui.theme.surgeDisclosureClip

internal enum class GroupTypeOption(
    val wire: String,
    val label: String,
    val summary: String,
) {
    SELECT("select", "手动选择", "可在界面上方便地切换使用策略。"),
    URL_TEST("url-test", "自动测速", "定时测速并自动切换到延迟最低的可用节点。"),
    FALLBACK("fallback", "故障转移", "按顺序优先使用靠前节点，不可用时自动切换下一节点。"),
    LOAD_BALANCE("load-balance", "负载均衡", "将并发连接按策略分摊到多个节点上。"),
    SMART("smart", "智能", "根据测速与连接表现自动选择合适节点。"),
    ;

    val supportsHealthCheck: Boolean
        get() = this == URL_TEST || this == FALLBACK || this == LOAD_BALANCE || this == SMART

    companion object {
        fun fromWire(wire: String): GroupTypeOption? = when (wire.trim().lowercase().replace("_", "-")) {
            "select", "selector" -> SELECT
            "url-test", "urltest" -> URL_TEST
            "fallback" -> FALLBACK
            "load-balance", "loadbalance" -> LOAD_BALANCE
            "smart" -> SMART
            else -> null
        }
    }
}

internal fun isLegacyRelayGroupType(wire: String?): Boolean =
    wire?.trim().equals("relay", ignoreCase = true)

private enum class GroupEditorSubPage { MAIN, ADD_MEMBERS, PROVIDERS }

private val BUILTIN_POLICIES = listOf("DIRECT", "REJECT", "REJECT-DROP")
private const val DEFAULT_HEALTH_URL = "https://www.gstatic.com/generate_204"
private val LB_STRATEGIES = listOf("consistent-hashing" to "一致性哈希", "round-robin" to "轮询")

/**
 * Surge 6 iOS style Policy Group creator & lossless editor (`proxy-groups:`):
 * - Floating `×` / centered `策略组` / ink-filled `✓` top bar
 * - Borderless `组名称` + `组类型 ↕` card
 * - `策略` member list with red `-` remove buttons, reorder arrows, and green `+ 添加策略…` drill-down
 * - `同时包含` toggles (`包含所有代理策略`, `在策略组页隐藏`, `使用外部代理列表`)
 */
@Composable
fun ProxyGroupEditorScreen(
    originalName: String?,
    editData: ProxyGroupEditData,
    loading: Boolean,
    saving: Boolean,
    saveError: String?,
    onBack: () -> Unit,
    onSave: (originalName: String?, draft: ProxyGroupDraft) -> Unit,
    onDelete: (groupName: String) -> Unit,
) {
    val isEditing = !originalName.isNullOrBlank()
    val haptics = LocalHapticFeedback.current

    var subPage by remember(originalName) { mutableStateOf(GroupEditorSubPage.MAIN) }
    var name by remember(originalName) { mutableStateOf(originalName.orEmpty()) }
    var type by remember(originalName) { mutableStateOf(GroupTypeOption.SELECT) }
    var rawUnknownType by remember(originalName) { mutableStateOf<String?>(null) }
    var url by remember(originalName) { mutableStateOf(DEFAULT_HEALTH_URL) }
    var interval by remember(originalName) { mutableStateOf("300") }
    var tolerance by remember(originalName) { mutableStateOf("50") }
    var strategy by remember(originalName) { mutableStateOf("consistent-hashing") }
    var hidden by remember(originalName) { mutableStateOf(false) }
    var includeAll by remember(originalName) { mutableStateOf(false) }
    var filter by remember(originalName) { mutableStateOf("") }
    var deleteConfirmOpen by remember { mutableStateOf(false) }

    val selectedMembers = remember(originalName) { mutableStateListOf<String>() }
    val selectedProviders = remember(originalName) { mutableStateListOf<String>() }

    BackHandler(enabled = subPage != GroupEditorSubPage.MAIN) {
        subPage = GroupEditorSubPage.MAIN
    }

    LaunchedEffect(editData, loading) {
        if (loading) return@LaunchedEffect
        selectedMembers.clear()
        selectedProviders.clear()
        if (editData.found) {
            name = editData.name
            val parsedType = GroupTypeOption.fromWire(editData.type)
            if (parsedType != null) {
                type = parsedType
                rawUnknownType = null
            } else {
                type = GroupTypeOption.SELECT
                rawUnknownType = editData.type.trim()
            }
            url = editData.url.ifBlank { DEFAULT_HEALTH_URL }
            interval = (editData.interval ?: 300).toString()
            tolerance = (editData.tolerance ?: 50).toString()
            strategy = editData.strategy.ifBlank { "consistent-hashing" }
            hidden = editData.hidden
            includeAll = editData.includeAll
            filter = editData.filter
            selectedMembers.addAll(editData.proxies)
            selectedProviders.addAll(editData.use)
        } else {
            name = ""
            type = GroupTypeOption.SELECT
            rawUnknownType = null
            url = DEFAULT_HEALTH_URL
            interval = "300"
            tolerance = "50"
            strategy = "consistent-hashing"
            hidden = false
            includeAll = false
            filter = ""
        }
    }

    val isUnknownType = rawUnknownType != null
    val isLegacyRelay = isLegacyRelayGroupType(rawUnknownType)
    val needsHealthCheck = !isUnknownType && type.supportsHealthCheck
    val canSave = !loading && !saving && editData.yamlParseError == null &&
        !isLegacyRelay &&
        name.trim().isNotEmpty() &&
        (selectedMembers.isNotEmpty() || selectedProviders.isNotEmpty() || includeAll)

    fun toggleMember(item: String) {
        haptics.tick()
        if (item in selectedMembers) selectedMembers.remove(item) else selectedMembers.add(item)
    }

    fun toggleProvider(item: String) {
        haptics.tick()
        if (item in selectedProviders) selectedProviders.remove(item) else selectedProviders.add(item)
    }

    fun moveMember(from: Int, to: Int) {
        if (from !in selectedMembers.indices || to !in selectedMembers.indices) return
        haptics.tick()
        selectedMembers.add(to, selectedMembers.removeAt(from))
    }

    fun handleSave() {
        val effectiveType = rawUnknownType ?: type.wire
        val draft = ProxyGroupDraft(
            name = name.trim(),
            type = effectiveType,
            proxies = selectedMembers.toList(),
            use = selectedProviders.toList(),
            url = if (needsHealthCheck) url.trim() else "",
            interval = if (needsHealthCheck) interval.toIntOrNull() else null,
            tolerance = if (!isUnknownType && type == GroupTypeOption.URL_TEST) tolerance.toIntOrNull() else null,
            strategy = if (!isUnknownType && type == GroupTypeOption.LOAD_BALANCE) strategy else "",
            hidden = hidden,
            includeAll = includeAll,
            filter = filter.trim(),
        )
        onSave(originalName, draft)
    }

    AnimatedContent(
        targetState = subPage,
        transitionSpec = {
            SurgeMotion.pushPopTransition(push = targetState != GroupEditorSubPage.MAIN)
        },
        label = "groupEditorSubPage",
    ) { page ->
        when (page) {
            GroupEditorSubPage.ADD_MEMBERS -> GroupMembersPickerSubPage(
                availableNodes = editData.availableNodes,
                availableGroups = editData.availableGroups,
                selectedMembers = selectedMembers,
                onToggle = ::toggleMember,
                onSelectAllNodes = {
                    haptics.tick()
                    editData.availableNodes.forEach { n ->
                        if (n !in selectedMembers) selectedMembers.add(n)
                    }
                },
                onBack = { subPage = GroupEditorSubPage.MAIN },
            )

            GroupEditorSubPage.PROVIDERS -> GroupProvidersPickerSubPage(
                availableProviders = editData.availableProviders,
                selectedProviders = selectedProviders,
                onToggle = ::toggleProvider,
                onBack = { subPage = GroupEditorSubPage.MAIN },
            )

            GroupEditorSubPage.MAIN -> {
                SurgeModalFormPage(
                    title = "策略组",
                    onDismiss = onBack,
                    onConfirm = ::handleSave,
                    confirmEnabled = canSave,
                    confirmBusy = saving,
                ) { innerPadding ->
                    if (loading) {
                        Box(Modifier.fillMaxSize().padding(innerPadding)) {
                            EmptyState("正在读取策略组", loading = true)
                        }
                        return@SurgeModalFormPage
                    }

                    LazyColumn(
                        modifier = Modifier.fillMaxSize(),
                        contentPadding = innerPadding,
                        verticalArrangement = Arrangement.spacedBy(20.dp),
                    ) {
                        editData.yamlParseError?.let { error ->
                            item(key = "yaml_error") { YamlErrorBanner(error, onOpenEditor = null) }
                        }

                        if (!saveError.isNullOrBlank()) {
                            item(key = "save_error") {
                                Surface(
                                    shape = ConcordShapes.tile,
                                    color = MaterialTheme.colorScheme.errorContainer.copy(alpha = 0.72f),
                                    border = BorderStroke(0.8.dp, MaterialTheme.colorScheme.error),
                                ) {
                                    Text(
                                        text = saveError,
                                        style = MaterialTheme.typography.bodySmall,
                                        color = MaterialTheme.colorScheme.onErrorContainer,
                                        modifier = Modifier.fillMaxWidth().padding(14.dp),
                                    )
                                }
                            }
                        }

                        if (isLegacyRelay) {
                            item(key = "legacy_relay_notice") {
                                Surface(
                                    shape = ConcordShapes.tile,
                                    color = MaterialTheme.colorScheme.surfaceContainerHigh,
                                    border = BorderStroke(0.8.dp, MaterialTheme.colorScheme.tertiary),
                                ) {
                                    Column(
                                        modifier = Modifier.fillMaxWidth().padding(14.dp),
                                        verticalArrangement = Arrangement.spacedBy(4.dp),
                                    ) {
                                        Text(
                                            text = "链式代理组 (relay) 已被内核移除",
                                            style = MaterialTheme.typography.titleSmall,
                                            fontWeight = FontWeight.SemiBold,
                                            color = MaterialTheme.colorScheme.tertiary,
                                        )
                                        Text(
                                            text = "请改用落地节点的「出口控制 → 通过另一代理连接 (dialer-proxy)」配置前置代理，或将此策略组切换为其他支持的类型 / 删除此组。",
                                            style = MaterialTheme.typography.bodySmall,
                                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                                        )
                                    }
                                }
                            }
                        }

                        // 1. 组名称 & 组类型 (exact Surge 6 iOS card)
                        item(key = "basic") {
                            SurgeCardSurface {
                                SurgeFormTextRow(
                                    label = "组名称",
                                    value = name,
                                    placeholder = "必填",
                                    onValueChange = { name = it },
                                )
                                SurgeIndentedDivider(start = 16.dp, end = 16.dp)
                                if (isLegacyRelay) {
                                    SurgeFormPickerRow<GroupTypeOption?>(
                                        title = "组类型",
                                        subtitle = "当前为已移除的 relay 类型，请选择其他策略组类型以迁移保存。",
                                        selected = null,
                                        options = GroupTypeOption.entries,
                                        optionLabel = { it?.label ?: "relay（已停用）" },
                                        onSelect = { chosen ->
                                            if (chosen != null) {
                                                type = chosen
                                                rawUnknownType = null
                                            }
                                        },
                                    )
                                } else if (rawUnknownType != null) {
                                    SurgeFormNavRow(
                                        title = "组类型",
                                        subtitle = "当前类型不在表单支持列表中，保存时会保留原类型与未展示字段。",
                                        value = rawUnknownType.orEmpty(),
                                        enabled = false,
                                        onClick = {},
                                    )
                                } else {
                                    SurgeFormPickerRow(
                                        title = "组类型",
                                        subtitle = type.summary,
                                        selected = type,
                                        options = GroupTypeOption.entries,
                                        optionLabel = GroupTypeOption::label,
                                        onSelect = { type = it },
                                    )
                                }
                            }
                        }

                        // 2. 策略成员列表
                        item(key = "members") {
                            SurgeInsetGroup(title = "策略") {
                                selectedMembers.forEachIndexed { idx, member ->
                                    GroupSelectedMemberRow(
                                        name = member,
                                        canMoveUp = idx > 0,
                                        canMoveDown = idx < selectedMembers.lastIndex,
                                        onRemove = { toggleMember(member) },
                                        onMoveUp = { moveMember(idx, idx - 1) },
                                        onMoveDown = { moveMember(idx, idx + 1) },
                                    )
                                    SurgeIndentedDivider(start = 52.dp, end = 16.dp)
                                }
                                SurgeFormActionRow(
                                    label = "添加策略…",
                                    plusBadgeColor = MaterialTheme.colorScheme.primary,
                                    onClick = { subPage = GroupEditorSubPage.ADD_MEMBERS },
                                )
                            }
                        }

                        // 3. 测速与调度 (visible when url-test / fallback / load-balance / smart)
                        item(key = "health") {
                            // The card floats: its shadow needs room below, which the disclosure's own clip would cut.
                            AnimatedVisibility(
                                visible = needsHealthCheck,
                                modifier = Modifier.surgeDisclosureClip(),
                                enter = SurgeMotion.disclosureEnter(clip = false),
                                exit = SurgeMotion.disclosureExit(clip = false),
                            ) {
                                SurgeInsetGroup(title = "测速与调度") {
                                    SurgeFormTextRow(
                                        label = "测速 URL",
                                        value = url,
                                        placeholder = DEFAULT_HEALTH_URL,
                                        onValueChange = { url = it },
                                    )
                                    SurgeIndentedDivider(start = 16.dp, end = 16.dp)
                                    SurgeFormTextRow(
                                        label = "测速间隔 (秒)",
                                        value = interval,
                                        placeholder = "300",
                                        keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Number),
                                        onValueChange = { interval = it.filter(Char::isDigit).take(5) },
                                    )
                                    if (type == GroupTypeOption.URL_TEST) {
                                        SurgeIndentedDivider(start = 16.dp, end = 16.dp)
                                        SurgeFormTextRow(
                                            label = "容差 (ms)",
                                            value = tolerance,
                                            placeholder = "50",
                                            keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Number),
                                            onValueChange = { tolerance = it.filter(Char::isDigit).take(4) },
                                        )
                                    }
                                    if (type == GroupTypeOption.LOAD_BALANCE) {
                                        SurgeIndentedDivider(start = 16.dp, end = 16.dp)
                                        SurgeFormPickerRow(
                                            title = "均衡策略",
                                            selected = LB_STRATEGIES.firstOrNull { it.first == strategy } ?: LB_STRATEGIES.first(),
                                            options = LB_STRATEGIES,
                                            optionLabel = { it.second },
                                            onSelect = { strategy = it.first },
                                        )
                                    }
                                }
                            }
                        }

                        // 4. 同时包含 (exact Surge 6 iOS section)
                        item(key = "include") {
                            SurgeInsetGroup(
                                title = "同时包含",
                                footer = "开启「包含所有代理策略」或选择订阅集后，可配合正则筛选动态过滤节点。",
                            ) {
                                SurgeFormSwitchRow(
                                    title = "包含所有代理策略",
                                    subtitle = "配置中定义的所有代理都加入此策略组。",
                                    checked = includeAll,
                                    onCheckedChange = { includeAll = it },
                                )
                                if (editData.availableProviders.isNotEmpty()) {
                                    SurgeIndentedDivider(start = 16.dp, end = 16.dp)
                                    SurgeFormNavRow(
                                        title = "代理订阅集 (use)",
                                        subtitle = "引用外部订阅集提供的代理节点。",
                                        value = if (selectedProviders.isEmpty()) "未选择" else "${selectedProviders.size} 个",
                                        onClick = { subPage = GroupEditorSubPage.PROVIDERS },
                                    )
                                }
                                SurgeIndentedDivider(start = 16.dp, end = 16.dp)
                                SurgeFormSwitchRow(
                                    title = "在策略组页隐藏",
                                    subtitle = "隐藏后仅作为其他策略组或规则的内部目标。",
                                    checked = hidden,
                                    onCheckedChange = { hidden = it },
                                )
                                AnimatedVisibility(
                                    visible = includeAll || selectedProviders.isNotEmpty() || filter.isNotBlank(),
                                    enter = SurgeMotion.disclosureEnter(),
                                    exit = SurgeMotion.disclosureExit(),
                                ) {
                                    Column {
                                        SurgeIndentedDivider(start = 16.dp, end = 16.dp)
                                        SurgeFormTextRow(
                                            label = "正则筛选",
                                            subtitle = "filter（可选）",
                                            value = filter,
                                            placeholder = "香港|HK|🇭🇰",
                                            onValueChange = { filter = it },
                                        )
                                    }
                                }
                            }
                        }

                        // 5. 删除策略组
                        if (isEditing && editData.found) {
                            item(key = "delete") {
                                SurgeCardSurface(onClick = { deleteConfirmOpen = true }, enabled = !saving) {
                                    Text(
                                        text = "删除策略组",
                                        style = MaterialTheme.typography.bodyLarge,
                                        fontWeight = FontWeight.SemiBold,
                                        color = MaterialTheme.colorScheme.error,
                                        textAlign = TextAlign.Center,
                                        modifier = Modifier.fillMaxWidth().padding(vertical = 15.dp),
                                    )
                                }
                            }
                        }
                    }
                }
            }
        }
    }

    if (deleteConfirmOpen && originalName != null) {
        ConfirmDialog(
            title = "删除策略组「$originalName」？",
            text = "将从当前配置移除该策略组，并自动清理其他策略组及分流规则对它的引用。",
            confirm = "删除",
            onDismiss = { deleteConfirmOpen = false },
            onConfirm = { onDelete(originalName) },
        )
    }
}

@Composable
private fun GroupSelectedMemberRow(
    name: String,
    canMoveUp: Boolean,
    canMoveDown: Boolean,
    onRemove: () -> Unit,
    onMoveUp: () -> Unit,
    onMoveDown: () -> Unit,
) {
    Row(
        modifier = Modifier
            .fillMaxWidth()
            .heightIn(min = 50.dp)
            .padding(start = 16.dp, end = 6.dp, top = 6.dp, bottom = 6.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Box(
            contentAlignment = Alignment.Center,
            modifier = Modifier
                .size(22.dp)
                .background(MaterialTheme.colorScheme.error, CircleShape)
                .clickable(onClickLabel = "移除 $name", onClick = onRemove),
        ) {
            Icon(
                imageVector = Icons.Outlined.Remove,
                contentDescription = "移除",
                tint = MaterialTheme.colorScheme.onError,
                modifier = Modifier.size(15.dp),
            )
        }
        Spacer(Modifier.width(14.dp))
        Text(
            text = name,
            style = MaterialTheme.typography.bodyLarge,
            maxLines = 1,
            overflow = TextOverflow.Ellipsis,
            modifier = Modifier.weight(1f),
        )
        if (canMoveUp || canMoveDown) {
            IconButton(onClick = onMoveUp, enabled = canMoveUp, modifier = Modifier.size(34.dp)) {
                Icon(
                    imageVector = Icons.Outlined.ArrowUpward,
                    contentDescription = "上移",
                    tint = if (canMoveUp) MaterialTheme.colorScheme.onSurfaceVariant else MaterialTheme.colorScheme.onSurfaceVariant.copy(alpha = 0.24f),
                    modifier = Modifier.size(16.dp),
                )
            }
            IconButton(onClick = onMoveDown, enabled = canMoveDown, modifier = Modifier.size(34.dp)) {
                Icon(
                    imageVector = Icons.Outlined.ArrowDownward,
                    contentDescription = "下移",
                    tint = if (canMoveDown) MaterialTheme.colorScheme.onSurfaceVariant else MaterialTheme.colorScheme.onSurfaceVariant.copy(alpha = 0.24f),
                    modifier = Modifier.size(16.dp),
                )
            }
        }
    }
}

@Composable
private fun GroupMembersPickerSubPage(
    availableNodes: List<String>,
    availableGroups: List<String>,
    selectedMembers: List<String>,
    onToggle: (String) -> Unit,
    onSelectAllNodes: () -> Unit,
    onBack: () -> Unit,
) {
    var search by remember { mutableStateOf("") }
    val needle = search.trim()
    val filteredGroups = remember(availableGroups, needle) {
        availableGroups.filter { needle.isEmpty() || it.contains(needle, ignoreCase = true) }
    }
    val filteredNodes = remember(availableNodes, needle) {
        availableNodes.filter { needle.isEmpty() || it.contains(needle, ignoreCase = true) }
    }

    SurgeModalFormPage(
        title = "添加策略",
        isSubPage = true,
        onDismiss = onBack,
    ) { innerPadding ->
        LazyColumn(
            modifier = Modifier.fillMaxSize(),
            contentPadding = innerPadding,
            verticalArrangement = Arrangement.spacedBy(20.dp),
        ) {
            if (availableNodes.size + availableGroups.size > 6) {
                item(key = "member_search") {
                    SurgeSearchBar(
                        query = search,
                        placeholder = "搜索节点或策略组",
                        onChange = { search = it },
                    )
                }
            }

            if (needle.isEmpty()) {
                item(key = "builtins") {
                    SurgeInsetGroup(title = "内置策略") {
                        BUILTIN_POLICIES.forEachIndexed { idx, builtin ->
                            val dot = if (builtin == "DIRECT") MaterialTheme.extraColors.direct else MaterialTheme.colorScheme.error
                            SurgeFormCheckRow(
                                title = builtin,
                                leadingDotColor = dot,
                                trailingBadge = if (builtin == "DIRECT") "直连" else "拒绝",
                                selected = builtin in selectedMembers,
                                onClick = { onToggle(builtin) },
                            )
                            if (idx < BUILTIN_POLICIES.lastIndex) SurgeIndentedDivider(start = 16.dp, end = 16.dp)
                        }
                    }
                }
            }

            if (filteredGroups.isNotEmpty()) {
                item(key = "other_groups") {
                    SurgeInsetGroup(title = "其他策略组 (${filteredGroups.size})") {
                        filteredGroups.forEachIndexed { idx, g ->
                            SurgeFormCheckRow(
                                title = g,
                                selected = g in selectedMembers,
                                onClick = { onToggle(g) },
                            )
                            if (idx < filteredGroups.lastIndex) SurgeIndentedDivider(start = 16.dp, end = 16.dp)
                        }
                    }
                }
            }

            if (filteredNodes.isNotEmpty()) {
                item(key = "nodes") {
                    SurgeInsetGroup(title = "代理节点 (${filteredNodes.size})") {
                        if (needle.isEmpty() && availableNodes.size > 1) {
                            SurgeFormActionRow(
                                label = "全选所有节点 (${availableNodes.size})",
                                onClick = onSelectAllNodes,
                            )
                            SurgeIndentedDivider(start = 16.dp, end = 16.dp)
                        }
                        filteredNodes.forEachIndexed { idx, n ->
                            SurgeFormCheckRow(
                                title = n,
                                selected = n in selectedMembers,
                                onClick = { onToggle(n) },
                            )
                            if (idx < filteredNodes.lastIndex) SurgeIndentedDivider(start = 16.dp, end = 16.dp)
                        }
                    }
                }
            }
        }
    }
}

@Composable
private fun GroupProvidersPickerSubPage(
    availableProviders: List<String>,
    selectedProviders: List<String>,
    onToggle: (String) -> Unit,
    onBack: () -> Unit,
) {
    SurgeModalFormPage(
        title = "代理订阅集",
        isSubPage = true,
        onDismiss = onBack,
    ) { innerPadding ->
        LazyColumn(
            modifier = Modifier.fillMaxSize(),
            contentPadding = innerPadding,
            verticalArrangement = Arrangement.spacedBy(20.dp),
        ) {
            item(key = "providers") {
                SurgeInsetGroup(title = "选择要引用的订阅集 (use)") {
                    availableProviders.forEachIndexed { idx, provider ->
                        SurgeFormCheckRow(
                            title = provider,
                            selected = provider in selectedProviders,
                            onClick = { onToggle(provider) },
                        )
                        if (idx < availableProviders.lastIndex) SurgeIndentedDivider(start = 16.dp, end = 16.dp)
                    }
                }
            }
        }
    }
}
