package io.concordsurge.ui.rules

import androidx.activity.compose.BackHandler
import androidx.compose.animation.AnimatedContent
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
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.LazyListScope
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.outlined.AltRoute
import androidx.compose.material.icons.automirrored.outlined.Rule
import androidx.compose.material.icons.outlined.ArrowDownward
import androidx.compose.material.icons.outlined.ArrowUpward
import androidx.compose.material.icons.outlined.Delete
import androidx.compose.material.icons.outlined.Edit
import androidx.compose.material.icons.outlined.MoreVert
import androidx.compose.material.icons.outlined.Science
import androidx.compose.material.icons.outlined.SearchOff
import androidx.compose.material.icons.outlined.VerticalAlignTop
import androidx.compose.material.icons.rounded.Add
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.derivedStateOf
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateListOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.platform.LocalHapticFeedback
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import io.concordsurge.data.RouteHopInfo
import io.concordsurge.data.RuleMatchResult
import io.concordsurge.shared.model.RuleLine
import io.concordsurge.shared.model.RulesOverview
import io.concordsurge.ui.ChipRow
import io.concordsurge.ui.ConcordMenu
import io.concordsurge.ui.ConcordSheet
import io.concordsurge.ui.DiscardChangesDialog
import io.concordsurge.ui.EmptyState
import io.concordsurge.ui.ListBottomPadding
import io.concordsurge.ui.MiniTag
import io.concordsurge.ui.SurgeBottomBar
import io.concordsurge.ui.SurgeCardHeader
import io.concordsurge.ui.SurgeCardSurface
import io.concordsurge.ui.SurgeCircleButton
import io.concordsurge.ui.SurgeFilterPill
import io.concordsurge.ui.SurgeFormCheckRow
import io.concordsurge.ui.SurgeFormMultilineRow
import io.concordsurge.ui.SurgeFormNavRow
import io.concordsurge.ui.SurgeFormSwitchRow
import io.concordsurge.ui.SurgeFormTextRow
import io.concordsurge.ui.SurgeIndentedDivider
import io.concordsurge.ui.SurgeInsetGroup
import io.concordsurge.ui.SurgeInsetShape
import io.concordsurge.ui.SurgeKeyValueRow
import io.concordsurge.ui.SurgeModalFormPage
import io.concordsurge.ui.SurgePillButton
import io.concordsurge.ui.SurgePillSegments
import io.concordsurge.ui.SurgeSearchBar
import io.concordsurge.ui.SurgeSecondaryPage
import io.concordsurge.ui.SurgeTextField
import io.concordsurge.ui.YamlErrorBanner
import io.concordsurge.ui.surgeGroupedRow
import io.concordsurge.ui.theme.LocalReducedMotion
import io.concordsurge.ui.theme.SurgeAlpha
import io.concordsurge.ui.theme.SurgeHaptics.tick
import io.concordsurge.ui.theme.SurgeMotion
import io.concordsurge.ui.theme.SurgeSans
import io.concordsurge.ui.theme.telemetryColors
import kotlinx.coroutines.launch

private enum class RulesPage { EDIT, ACTIVE }

private enum class RuleTargetFilter(val label: String) {
    ALL("全部"),
    PROXY("代理/策略"),
    DIRECT("直连"),
    REJECT("拒绝"),
}

private sealed interface RuleEditorMode {
    data object None : RuleEditorMode
    data object Add : RuleEditorMode
    data class Edit(val index: Int, val raw: String) : RuleEditorMode
}

private enum class RuleEditorSubPage { MAIN, TYPE_PICKER, TARGET_PICKER }

private data class RuleTypeInfo(val type: String, val desc: String)
private data class RuleTypeCategory(val title: String, val items: List<RuleTypeInfo>)

private val RULE_TYPE_CATEGORIES = listOf(
    RuleTypeCategory(
        title = "域名匹配",
        items = listOf(
            RuleTypeInfo("DOMAIN-SUFFIX", "匹配域名及其所有子域名"),
            RuleTypeInfo("DOMAIN", "完整精确匹配单个域名"),
            RuleTypeInfo("DOMAIN-KEYWORD", "域名包含指定关键词即命中"),
            RuleTypeInfo("DOMAIN-WILDCARD", "通配符匹配域名（如 *.example.com）"),
            RuleTypeInfo("DOMAIN-REGEX", "使用正则表达式匹配域名"),
            RuleTypeInfo("GEOSITE", "匹配内置域名分类集（如 cn、google）"),
        ),
    ),
    RuleTypeCategory(
        title = "IP 与地理位置",
        items = listOf(
            RuleTypeInfo("IP-CIDR", "匹配目标 IPv4 地址网段"),
            RuleTypeInfo("IP-CIDR6", "匹配目标 IPv6 地址网段"),
            RuleTypeInfo("GEOIP", "匹配目标 IP 归属国家或地区（如 CN）"),
            RuleTypeInfo("IP-ASN", "匹配目标 IP 自治系统编号 (ASN)"),
            RuleTypeInfo("SRC-IP-CIDR", "匹配来源设备 IP 网段"),
        ),
    ),
    RuleTypeCategory(
        title = "端口、协议与应用",
        items = listOf(
            RuleTypeInfo("DST-PORT", "匹配目标端口号或端口范围"),
            RuleTypeInfo("SRC-PORT", "匹配来源端口号"),
            RuleTypeInfo("NETWORK", "按传输层协议匹配（tcp / udp）"),
            RuleTypeInfo("PROCESS-NAME", "按发起连接的应用包名或进程名匹配"),
            RuleTypeInfo("PROCESS-PATH", "按进程可执行文件路径匹配"),
        ),
    ),
    RuleTypeCategory(
        title = "规则集与复合逻辑",
        items = listOf(
            RuleTypeInfo("RULE-SET", "引用外部规则集名称"),
            RuleTypeInfo("AND", "多个条件同时满足时命中"),
            RuleTypeInfo("OR", "任意一个条件满足时命中"),
            RuleTypeInfo("NOT", "条件不满足时命中"),
            RuleTypeInfo("SUB-RULE", "命中后转入指定子规则组继续判断"),
        ),
    ),
    RuleTypeCategory(
        title = "兜底规则",
        items = listOf(
            RuleTypeInfo("MATCH", "匹配前面所有规则均未命中的其余流量"),
        ),
    ),
)

private val BUILTIN_RULE_TARGETS = listOf(
    "DIRECT" to "直接连接，不经过代理",
    "REJECT" to "拒绝连接并立即断开（高频风暴时自动升级为静默丢弃）",
    "REJECT-DROP" to "静默丢弃数据包，推荐用于广告/统计 SDK 防风暴",
    "REJECT-NO-DROP" to "始终立即拒绝，不自动降级为静默丢弃",
    "REJECT-200" to "MITM 返回 HTTP 200 空正文，欺骗 SDK 停止重试",
    "REJECT-DICT" to "MITM 返回 HTTP 200 空 JSON 对象 {}",
    "REJECT-ARRAY" to "MITM 返回 HTTP 200 空 JSON 数组 []",
    "REJECT-TINYGIF" to "MITM 返回 HTTP 200 1×1 透明 GIF",
)

private fun matchesTargetFilter(target: String, filter: RuleTargetFilter): Boolean = when (filter) {
    RuleTargetFilter.ALL -> true
    RuleTargetFilter.DIRECT -> target.equals("DIRECT", ignoreCase = true)
    RuleTargetFilter.REJECT -> target.startsWith("REJECT", ignoreCase = true)
    RuleTargetFilter.PROXY -> target.isNotBlank() &&
        !target.equals("DIRECT", ignoreCase = true) &&
        !target.startsWith("REJECT", ignoreCase = true)
}

@Composable
fun RulesScreen(
    overview: RulesOverview,
    saving: Boolean,
    onBack: () -> Unit,
    onSaveRules: (rules: List<String>, baseDigest: String) -> Unit,
    onOpenEditor: () -> Unit,
    onMatchRule: (suspend (host: String, port: Int, network: String, process: String?) -> Result<RuleMatchResult>)? = null,
) {
    var page by rememberSaveable { mutableStateOf(RulesPage.EDIT) }
    var query by rememberSaveable { mutableStateOf("") }
    var targetFilter by rememberSaveable { mutableStateOf(RuleTargetFilter.ALL) }
    var matcherSheetOpen by rememberSaveable { mutableStateOf(false) }
    val reducedMotion = LocalReducedMotion.current
    val parseError = overview.yamlParseError
    val editable = parseError == null && !saving

    val draftRules = remember { mutableStateListOf<String>().apply { addAll(overview.yamlRules) } }
    LaunchedEffect(overview.yamlRules, parseError) {
        if (parseError != null || draftRules.toList() == overview.yamlRules) return@LaunchedEffect
        draftRules.clear()
        draftRules.addAll(overview.yamlRules)
    }
    val dirty by remember(overview.yamlRules, parseError) {
        derivedStateOf { parseError == null && draftRules.toList() != overview.yamlRules }
    }

    fun save() = onSaveRules(draftRules.toList(), overview.rulesDigest)
    fun move(from: Int, to: Int) = draftRules.add(to, draftRules.removeAt(from))

    var editorMode by remember { mutableStateOf<RuleEditorMode>(RuleEditorMode.None) }
    var confirmLeave by remember { mutableStateOf(false) }
    BackHandler(enabled = dirty && editorMode == RuleEditorMode.None) { confirmLeave = true }

    AnimatedContent(
        targetState = editorMode,
        transitionSpec = {
            SurgeMotion.pushPopTransition(push = targetState != RuleEditorMode.None, reducedMotion = reducedMotion)
        },
        contentKey = { it::class },
        label = "rulesEditorTransition",
    ) { mode ->
        when (mode) {
            RuleEditorMode.None -> {
                SurgeSecondaryPage(
                    title = "分流规则",
                    subtitle = "共 ${draftRules.size} 条配置规则 · ${overview.activeRules.size} 条已生效",
                    onBack = { if (dirty) confirmLeave = true else onBack() },
                    actions = {
                        if (onMatchRule != null) {
                            SurgeCircleButton(
                                icon = Icons.Outlined.Science,
                                contentDescription = "规则测试",
                                tint = MaterialTheme.telemetryColors.flow,
                                onClick = { matcherSheetOpen = true },
                            )
                        }
                        SurgeCircleButton(
                            icon = Icons.Rounded.Add,
                            contentDescription = "添加规则",
                            onClick = { editorMode = RuleEditorMode.Add },
                            isPrimary = true,
                            enabled = editable,
                        )
                    },
                    bottomBar = {
                        if (dirty) {
                            SurgeBottomBar(Modifier.navigationBarsPadding()) {
                                Box(Modifier.size(8.dp).background(MaterialTheme.telemetryColors.caution, CircleShape))
                                Spacer(Modifier.width(8.dp))
                                Text(
                                    text = "有未保存的规则修改",
                                    style = MaterialTheme.typography.bodySmall,
                                    color = MaterialTheme.telemetryColors.caution,
                                    modifier = Modifier.weight(1f),
                                )
                                SurgePillButton(
                                    text = "还原",
                                    tint = MaterialTheme.colorScheme.onSurfaceVariant,
                                    enabled = !saving,
                                    onClick = {
                                        draftRules.clear()
                                        draftRules.addAll(overview.yamlRules)
                                    },
                                )
                                Spacer(Modifier.width(8.dp))
                                SurgePillButton(if (saving) "校验中…" else "保存生效", ::save, filled = true, enabled = !saving)
                            }
                        }
                    },
                ) { innerPadding ->
                    Column(modifier = Modifier.fillMaxSize().padding(innerPadding)) {
                        SurgePillSegments(
                            options = RulesPage.entries,
                            selected = page,
                            label = { if (it == RulesPage.EDIT) "可编辑 ${draftRules.size}" else "已生效 ${overview.activeRules.size}" },
                            modifier = Modifier.padding(start = 16.dp, end = 16.dp, top = 6.dp),
                            onSelect = { page = it },
                        )
                        SurgeSearchBar(
                            query = query,
                            placeholder = "搜索规则类型、内容或策略",
                            modifier = Modifier.padding(start = 16.dp, end = 16.dp, top = 10.dp, bottom = 2.dp),
                            onChange = { query = it },
                        )
                        ChipRow(Modifier.padding(bottom = 4.dp)) {
                            RuleTargetFilter.entries.forEach { f ->
                                SurgeFilterPill(f.label, targetFilter == f) { targetFilter = f }
                            }
                        }
                        if (parseError != null) {
                            YamlErrorBanner(parseError, onOpenEditor, Modifier.padding(start = 16.dp, end = 16.dp, bottom = 8.dp))
                        }

                        val needle = query.trim()
                        val isFiltered = needle.isNotEmpty() || targetFilter != RuleTargetFilter.ALL
                        AnimatedContent(
                            targetState = page,
                            transitionSpec = {
                                if (reducedMotion) SurgeMotion.reducedFade() else SurgeMotion.sectionCrossfade()
                            },
                            label = "rulesTabContent",
                            modifier = Modifier.weight(1f),
                        ) { activeTab ->
                            if (activeTab == RulesPage.EDIT) {
                                val lines = draftRules.withIndex().filter { (_, raw) ->
                                    val parsed = RuleLine.parse(raw)
                                    matchesTargetFilter(parsed.target, targetFilter) &&
                                        (needle.isEmpty() || raw.contains(needle, ignoreCase = true))
                                }
                                if (lines.isEmpty()) {
                                    when {
                                        parseError != null -> EmptyState("规则没有读出来", "可以在「已生效」查看正在使用的规则")
                                        draftRules.isEmpty() -> EmptyState("暂无规则", "点右上角 + 添加规则", icon = Icons.AutoMirrored.Outlined.Rule)
                                        else -> NoMatch {
                                            query = ""
                                            targetFilter = RuleTargetFilter.ALL
                                        }
                                    }
                                } else {
                                    RuleList {
                                        itemsIndexed(
                                            items = lines,
                                            key = { _, it -> "${it.index}:${it.value}" },
                                            contentType = { _, _ -> "editable_rule" },
                                        ) { position, (index, line) ->
                                            val rule = remember(line) { RuleLine.parse(line) }
                                            RuleRow(
                                                isFirst = position == 0,
                                                isLast = position == lines.lastIndex,
                                                index = index,
                                                type = rule.type,
                                                payload = rule.payload,
                                                target = rule.target,
                                                params = rule.params,
                                                onClick = if (editable) ({ editorMode = RuleEditorMode.Edit(index, line) }) else null,
                                            ) {
                                                RuleMenu(
                                                    enabled = editable,
                                                    canMoveUp = !isFiltered && index > 0,
                                                    canMoveDown = !isFiltered && index < draftRules.lastIndex,
                                                    onMoveUp = { move(index, index - 1) },
                                                    onMoveDown = { move(index, index + 1) },
                                                    onMoveToTop = { move(index, 0) },
                                                    onEdit = { editorMode = RuleEditorMode.Edit(index, line) },
                                                    onDelete = { draftRules.removeAt(index) },
                                                )
                                            }
                                        }
                                    }
                                }
                            } else {
                                val active = remember(overview.activeRules, needle, targetFilter) {
                                    overview.activeRules.filter { rule ->
                                        matchesTargetFilter(rule.target, targetFilter) &&
                                            (
                                                needle.isEmpty() ||
                                                    listOf(rule.type, rule.payload, rule.target).any { it.contains(needle, ignoreCase = true) }
                                                )
                                    }
                                }
                                when {
                                    active.isNotEmpty() -> RuleList {
                                        itemsIndexed(
                                            items = active,
                                            key = { _, it -> "${it.index}:${it.type}:${it.payload}" },
                                            contentType = { _, _ -> "active_rule" },
                                        ) { position, rule ->
                                            RuleRow(
                                                isFirst = position == 0,
                                                isLast = position == active.lastIndex,
                                                index = rule.index,
                                                type = rule.type,
                                                payload = rule.payload,
                                                target = rule.target,
                                                params = emptyList(),
                                                onClick = null,
                                            )
                                        }
                                    }

                                    !isFiltered -> EmptyState("暂无生效规则", icon = Icons.AutoMirrored.Outlined.Rule)
                                    else -> NoMatch {
                                        query = ""
                                        targetFilter = RuleTargetFilter.ALL
                                    }
                                }
                            }
                        }
                    }
                }
            }

            RuleEditorMode.Add -> {
                RuleEditorPage(
                    title = "添加规则",
                    initialRule = null,
                    availableTargets = overview.availableTargets.ifEmpty { listOf("PROXY", "DIRECT", "REJECT") },
                    showPositionOption = true,
                    onDismiss = { editorMode = RuleEditorMode.None },
                    onConfirm = { line, atTop ->
                        editorMode = RuleEditorMode.None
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

            is RuleEditorMode.Edit -> {
                RuleEditorPage(
                    title = "编辑规则 #${mode.index + 1}",
                    initialRule = mode.raw,
                    availableTargets = overview.availableTargets.ifEmpty { listOf("PROXY", "DIRECT", "REJECT") },
                    showPositionOption = false,
                    onDismiss = { editorMode = RuleEditorMode.None },
                    onConfirm = { line, _ ->
                        editorMode = RuleEditorMode.None
                        if (mode.index in draftRules.indices) {
                            draftRules[mode.index] = line
                            save()
                        }
                    },
                )
            }
        }
    }

    if (matcherSheetOpen && onMatchRule != null) {
        RuleMatchTesterSheet(
            onDismiss = { matcherSheetOpen = false },
            onMatchRule = onMatchRule,
        )
    }

    if (confirmLeave) DiscardChangesDialog(onDismiss = { confirmLeave = false }, onDiscard = onBack)
}

@Composable
private fun RuleMatchTesterSheet(
    onDismiss: () -> Unit,
    onMatchRule: suspend (host: String, port: Int, network: String, process: String?) -> Result<RuleMatchResult>,
) {
    val scope = rememberCoroutineScope()
    val haptics = LocalHapticFeedback.current
    val telemetry = MaterialTheme.telemetryColors

    var host by rememberSaveable { mutableStateOf("") }
    var portText by rememberSaveable { mutableStateOf("443") }
    var network by rememberSaveable { mutableStateOf("tcp") }
    var process by rememberSaveable { mutableStateOf("") }
    var loading by remember { mutableStateOf(false) }
    var result by remember { mutableStateOf<RuleMatchResult?>(null) }
    var error by remember { mutableStateOf<String?>(null) }

    val parsedPort = portText.toIntOrNull()?.takeIf { it in 1..65535 } ?: 443
    val canRun = !loading && host.trim().isNotEmpty()

    fun runMatch() {
        val cleanHost = host.trim()
        if (cleanHost.isEmpty() || loading) return
        haptics.tick()
        loading = true
        error = null
        scope.launch {
            onMatchRule(cleanHost, parsedPort, network, process.trim().ifBlank { null })
                .onSuccess { res ->
                    result = res
                    error = null
                }
                .onFailure { err ->
                    error = err.message ?: "规则测试失败"
                }
            loading = false
        }
    }

    ConcordSheet(
        title = "规则测试",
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
            SurgeInsetGroup(footer = "在核心引擎中模拟一次真实分流，不产生外部连接。") {
                Column(
                    modifier = Modifier.padding(14.dp),
                    verticalArrangement = Arrangement.spacedBy(12.dp),
                ) {
                    SurgeTextField(
                        value = host,
                        onValueChange = { host = it },
                        label = "目标域名或 IP",
                        placeholder = "api.github.com 或 1.1.1.1",
                        monospace = true,
                    )
                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        horizontalArrangement = Arrangement.spacedBy(10.dp),
                        verticalAlignment = Alignment.Bottom,
                    ) {
                        SurgeTextField(
                            value = portText,
                            onValueChange = { portText = it.filter(Char::isDigit).take(5) },
                            label = "端口",
                            placeholder = "443",
                            monospace = true,
                            keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Number),
                            modifier = Modifier.width(110.dp),
                        )
                        Column(modifier = Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(5.dp)) {
                            Text(
                                text = "协议",
                                style = MaterialTheme.typography.labelMedium,
                                color = MaterialTheme.colorScheme.onSurfaceVariant,
                                modifier = Modifier.padding(start = 4.dp),
                            )
                            SurgePillSegments(
                                options = listOf("tcp", "udp"),
                                selected = network,
                                label = { it.uppercase() },
                                onSelect = { network = it },
                            )
                        }
                    }
                    SurgeTextField(
                        value = process,
                        onValueChange = { process = it },
                        label = "来源应用包名（可选）",
                        placeholder = "例如 com.android.chrome",
                        monospace = true,
                    )
                    SurgePillButton(
                        text = if (loading) "匹配中…" else "运行规则测试",
                        icon = Icons.Outlined.Science,
                        filled = true,
                        enabled = canRun,
                        modifier = Modifier.fillMaxWidth(),
                        onClick = ::runMatch,
                    )
                }
            }

            if (!error.isNullOrBlank()) {
                Surface(
                    shape = SurgeInsetShape,
                    color = telemetry.critical.copy(alpha = SurgeAlpha.Tint),
                    modifier = Modifier.fillMaxWidth(),
                ) {
                    Text(
                        text = error!!,
                        style = MaterialTheme.typography.bodySmall,
                        color = telemetry.critical,
                        modifier = Modifier.padding(12.dp),
                    )
                }
            }

            result?.let { res ->
                RuleMatchResultCard(res = res)
            }
        }
    }
}

@Composable
private fun RuleMatchResultCard(res: RuleMatchResult) {
    val telemetry = MaterialTheme.telemetryColors
    val outboundColor = targetColor(res.finalOutbound)
    val matchBadgeColor = if (res.matched) telemetry.healthy else telemetry.caution

    SurgeCardSurface {
        SurgeCardHeader(
            title = "匹配结果",
            icon = Icons.AutoMirrored.Outlined.AltRoute,
            tint = outboundColor,
            trailing = {
                Row(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                    if (res.mode.isNotBlank()) {
                        MiniTag(res.mode.uppercase(), MaterialTheme.colorScheme.onSurfaceVariant)
                    }
                    MiniTag(if (res.matched) "已命中" else "兜底", matchBadgeColor)
                }
            },
        )
        SurgeIndentedDivider(start = 16.dp)

        // Final outbound + matched rule summary
        Column(
            modifier = Modifier.padding(horizontal = 16.dp, vertical = 12.dp),
            verticalArrangement = Arrangement.spacedBy(10.dp),
        ) {
            Row(
                modifier = Modifier.fillMaxWidth(),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.SpaceBetween,
            ) {
                Text(
                    text = "最终出口",
                    style = MaterialTheme.typography.bodyMedium,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
                Row(
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(6.dp),
                ) {
                    if (res.outboundKind.isNotBlank()) {
                        MiniTag(res.outboundKind, MaterialTheme.colorScheme.onSurfaceVariant)
                    }
                    MiniTag(res.finalOutbound.ifBlank { "—" }, outboundColor)
                }
            }

            res.rule?.let { matched ->
                Surface(
                    shape = SurgeInsetShape,
                    color = MaterialTheme.colorScheme.surfaceContainerHigh,
                    modifier = Modifier.fillMaxWidth(),
                ) {
                    Column(
                        modifier = Modifier.padding(12.dp),
                        verticalArrangement = Arrangement.spacedBy(6.dp),
                    ) {
                        Row(
                            verticalAlignment = Alignment.CenterVertically,
                            horizontalArrangement = Arrangement.spacedBy(6.dp),
                        ) {
                            MiniTag(matched.type.ifBlank { "RULE" }, telemetry.flow)
                            matched.index?.let { idx ->
                                MiniTag("#${idx + 1}", MaterialTheme.colorScheme.onSurfaceVariant)
                            }
                            if (matched.source.isNotBlank()) {
                                MiniTag(matched.source, telemetry.encrypted)
                            }
                            Spacer(Modifier.weight(1f))
                            if (matched.target.isNotBlank()) {
                                MiniTag(matched.target, targetColor(matched.target))
                            }
                        }
                        if (matched.payload.isNotBlank()) {
                            Text(
                                text = matched.payload,
                                style = MaterialTheme.typography.bodySmall,
                                fontFamily = FontFamily.Monospace,
                            )
                        }
                    }
                }
            }
        }

        // DNS / Fake-IP resolution details
        if (!res.fakeIp.isNullOrBlank() || res.resolvedIps.isNotEmpty()) {
            SurgeIndentedDivider(start = 16.dp)
            if (!res.fakeIp.isNullOrBlank()) {
                SurgeKeyValueRow("Fake-IP", res.fakeIp, last = res.resolvedIps.isEmpty())
            }
            if (res.resolvedIps.isNotEmpty()) {
                SurgeKeyValueRow("解析 IP", res.resolvedIps.joinToString(", "), last = true)
            }
        }

        // Hop-by-hop routing chain
        if (res.hops.isNotEmpty() || res.chains.isNotEmpty()) {
            SurgeIndentedDivider(start = 16.dp)
            Column(
                modifier = Modifier.padding(horizontal = 16.dp, vertical = 12.dp),
                verticalArrangement = Arrangement.spacedBy(8.dp),
            ) {
                Text(
                    text = "路由跳点链路",
                    style = MaterialTheme.typography.labelMedium,
                    fontWeight = FontWeight.SemiBold,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
                if (res.hops.isNotEmpty()) {
                    res.hops.forEachIndexed { idx, hop ->
                        RouteHopStepRow(step = idx + 1, hop = hop)
                    }
                } else {
                    Text(
                        text = res.chains.joinToString(" → "),
                        style = MaterialTheme.typography.bodySmall,
                        fontFamily = FontFamily.Monospace,
                    )
                }
            }
        }

        if (res.notes.isNotEmpty()) {
            SurgeIndentedDivider(start = 16.dp)
            Column(
                modifier = Modifier.padding(horizontal = 16.dp, vertical = 10.dp),
                verticalArrangement = Arrangement.spacedBy(4.dp),
            ) {
                res.notes.forEach { note ->
                    Text(
                        text = "• $note",
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                }
            }
        }
    }
}

@Composable
private fun RouteHopStepRow(step: Int, hop: RouteHopInfo) {
    val telemetry = MaterialTheme.telemetryColors
    val hopColor = targetColor(hop.name)
    val delayColor = when (val d = hop.delayMs) {
        null -> MaterialTheme.colorScheme.onSurfaceVariant
        in Int.MIN_VALUE..0 -> telemetry.critical
        in 1..149 -> telemetry.healthy
        in 150..400 -> telemetry.caution
        else -> telemetry.critical
    }
    Surface(
        shape = SurgeInsetShape,
        color = MaterialTheme.colorScheme.surfaceContainerHigh,
        modifier = Modifier.fillMaxWidth(),
    ) {
        Row(
            modifier = Modifier.padding(horizontal = 10.dp, vertical = 8.dp),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(8.dp),
        ) {
            Box(
                contentAlignment = Alignment.Center,
                modifier = Modifier
                    .size(20.dp)
                    .clip(CircleShape)
                    .background(hopColor.copy(alpha = SurgeAlpha.Tint)),
            ) {
                Text(
                    text = step.toString(),
                    style = MaterialTheme.typography.labelSmall,
                    fontWeight = FontWeight.SemiBold,
                    color = hopColor,
                )
            }
            Column(modifier = Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(2.dp)) {
                Row(
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(6.dp),
                ) {
                    Text(
                        text = hop.name,
                        style = MaterialTheme.typography.bodySmall,
                        fontWeight = FontWeight.SemiBold,
                        color = MaterialTheme.colorScheme.onSurface,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis,
                        modifier = Modifier.weight(1f, fill = false),
                    )
                    if (hop.kind.isNotBlank()) {
                        MiniTag(hop.kind, MaterialTheme.colorScheme.onSurfaceVariant)
                    }
                }
                val sub = buildString {
                    if (!hop.picked.isNullOrBlank()) append("→ ${hop.picked}")
                    if (hop.reason.isNotBlank()) {
                        if (isNotEmpty()) append(" · ")
                        append(hop.reason)
                    }
                }
                if (sub.isNotEmpty()) {
                    Text(
                        text = sub,
                        style = MaterialTheme.typography.labelSmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                        maxLines = 2,
                        overflow = TextOverflow.Ellipsis,
                    )
                }
            }
            hop.delayMs?.let { d ->
                Text(
                    text = if (d > 0) "$d ms" else "超时",
                    style = MaterialTheme.typography.labelSmall,
                    fontWeight = FontWeight.SemiBold,
                    color = delayColor,
                )
            }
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
    isFirst: Boolean,
    isLast: Boolean,
    index: Int,
    type: String,
    payload: String,
    target: String,
    params: List<String>,
    onClick: (() -> Unit)?,
    actions: @Composable () -> Unit = {},
) {
    Column(Modifier.surgeGroupedRow(isFirst = isFirst, isLast = isLast)) {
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
                modifier = Modifier.weight(1f).padding(vertical = 11.dp),
                verticalArrangement = Arrangement.spacedBy(5.dp),
            ) {
                if (payload.isBlank()) {
                    Text("其余全部流量", style = MaterialTheme.typography.bodyMedium)
                } else {
                    Text(payload, style = MaterialTheme.typography.bodyMedium, maxLines = 2, overflow = TextOverflow.Ellipsis)
                }
                Row(
                    horizontalArrangement = Arrangement.spacedBy(5.dp),
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    MiniTag(type, MaterialTheme.colorScheme.onSurfaceVariant)
                    params.forEach { MiniTag(it, MaterialTheme.colorScheme.onSurfaceVariant) }
                }
            }
            if (target.isNotBlank()) {
                Spacer(Modifier.width(8.dp))
                MiniTag(target, targetColor(target), Modifier.widthIn(max = 110.dp))
            }
            actions()
            Spacer(Modifier.width(if (onClick != null) 4.dp else 12.dp))
        }
        if (!isLast) SurgeIndentedDivider(start = 48.dp)
    }
}

@Composable
private fun targetColor(target: String): Color {
    val telemetry = MaterialTheme.telemetryColors
    return when {
        target.equals("DIRECT", ignoreCase = true) -> telemetry.direct
        target.startsWith("REJECT", ignoreCase = true) -> telemetry.critical
        else -> telemetry.flow
    }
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

/**
 * Full-screen Surge 6 iOS style Add / Edit Rule modal form page:
 * - Floating `×` / centered title / ink-filled `✓` top bar
 * - Borderless iOS inset-grouped rows with categorized `规则类型` & `目标策略` drill-down pickers
 * - Live generated rule line preview card
 */
@Composable
private fun RuleEditorPage(
    title: String,
    initialRule: String?,
    availableTargets: List<String>,
    showPositionOption: Boolean,
    onDismiss: () -> Unit,
    onConfirm: (ruleLine: String, atTop: Boolean) -> Unit,
) {
    val reducedMotion = LocalReducedMotion.current
    val parsed = remember(initialRule) { initialRule?.let(RuleLine::parse) }
    var subPage by remember(initialRule) { mutableStateOf(RuleEditorSubPage.MAIN) }
    var type by remember(initialRule) { mutableStateOf(parsed?.type ?: "DOMAIN-SUFFIX") }
    var payload by remember(initialRule) { mutableStateOf(parsed?.payload.orEmpty()) }
    var target by remember(initialRule) {
        mutableStateOf(parsed?.target?.ifBlank { null } ?: availableTargets.firstOrNull().orEmpty())
    }
    var params by remember(initialRule) { mutableStateOf(parsed?.params.orEmpty()) }
    var text by remember(initialRule) { mutableStateOf(initialRule.takeIf { parsed?.textOnly == true }) }
    var atTop by remember { mutableStateOf(true) }

    val isMatch = type.equals("MATCH", ignoreCase = true)
    val targets = remember(parsed, availableTargets) {
        (availableTargets + listOfNotNull(parsed?.target?.ifBlank { null })).distinct()
    }
    val line = text?.trim() ?: RuleLine.format(type, payload, target, params)
    val valid = if (text != null) {
        RuleLine.parse(line).let { it.type.isNotEmpty() && it.target.isNotEmpty() }
    } else {
        target.isNotBlank() && (isMatch || payload.isNotBlank())
    }

    BackHandler {
        if (subPage != RuleEditorSubPage.MAIN) {
            subPage = RuleEditorSubPage.MAIN
        } else {
            onDismiss()
        }
    }

    AnimatedContent(
        targetState = subPage,
        transitionSpec = {
            SurgeMotion.pushPopTransition(push = targetState != RuleEditorSubPage.MAIN, reducedMotion = reducedMotion)
        },
        label = "ruleEditorSubPage",
    ) { page ->
        when (page) {
            RuleEditorSubPage.TYPE_PICKER -> RuleTypePickerSubPage(
                selected = type,
                extraType = parsed?.type,
                onBack = { subPage = RuleEditorSubPage.MAIN },
                onSelect = { chosen ->
                    type = chosen
                    text = if (RuleLine.isComposite(chosen)) RuleLine.template(chosen, target.ifBlank { "DIRECT" }) else null
                    if (!RuleLine.takesNoResolve(chosen)) params = params - "no-resolve"
                    if (!RuleLine.takesParams(chosen)) params = emptyList()
                    subPage = RuleEditorSubPage.MAIN
                },
            )

            RuleEditorSubPage.TARGET_PICKER -> RuleTargetPickerSubPage(
                selected = target,
                targets = targets,
                onBack = { subPage = RuleEditorSubPage.MAIN },
                onSelect = { chosen ->
                    target = chosen
                    subPage = RuleEditorSubPage.MAIN
                },
            )

            RuleEditorSubPage.MAIN -> {
                SurgeModalFormPage(
                    title = title,
                    onDismiss = onDismiss,
                    onConfirm = { onConfirm(line, atTop) },
                    confirmEnabled = valid,
                ) { innerPadding ->
                    LazyColumn(
                        modifier = Modifier.fillMaxSize(),
                        contentPadding = innerPadding,
                        verticalArrangement = Arrangement.spacedBy(20.dp),
                    ) {
                        item(key = "rule_spec", contentType = "editor_group") {
                            val currentText = text
                            val footer = if (currentText != null) {
                                "${compositeHelp(RuleLine.parse(currentText).type)}。保存时由核心自动校验。"
                            } else {
                                ruleTypeHint(type)
                            }
                            SurgeInsetGroup(title = "规则配置", footer = footer) {
                                if (parsed?.textOnly != true) {
                                    SurgeFormNavRow(
                                        title = "规则类型",
                                        value = type,
                                        valueColor = MaterialTheme.colorScheme.primary,
                                        onClick = { subPage = RuleEditorSubPage.TYPE_PICKER },
                                    )
                                    SurgeIndentedDivider(start = 16.dp, end = 16.dp)
                                }

                                if (currentText != null) {
                                    SurgeFormMultilineRow(
                                        value = currentText,
                                        onValueChange = { text = it.replace("\n", "") },
                                        placeholder = "AND,((DOMAIN,example.com),(NETWORK,udp)),DIRECT",
                                        minLines = 3,
                                        maxLines = 6,
                                    )
                                } else if (isMatch) {
                                    Text(
                                        text = "兜底规则：匹配前面所有规则均未命中的其余全部流量。",
                                        style = MaterialTheme.typography.bodyMedium,
                                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                                        modifier = Modifier.padding(horizontal = 16.dp, vertical = 14.dp),
                                    )
                                } else {
                                    SurgeFormTextRow(
                                        label = rulePayloadLabel(type),
                                        value = payload,
                                        placeholder = rulePayloadPlaceholder(type),
                                        keyboardOptions = rulePayloadKeyboard(type),
                                        onValueChange = { payload = it },
                                    )
                                }
                            }
                        }

                        if (text == null) {
                            item(key = "rule_target", contentType = "editor_group") {
                                SurgeInsetGroup(title = "目标策略") {
                                    SurgeFormNavRow(
                                        title = "策略",
                                        value = target.ifBlank { "请选择" },
                                        valueColor = if (target.isBlank()) {
                                            MaterialTheme.colorScheme.onSurfaceVariant
                                        } else {
                                            targetColor(target)
                                        },
                                        valueDotColor = target.takeIf { it.isNotBlank() }?.let { targetColor(it) },
                                        onClick = { subPage = RuleEditorSubPage.TARGET_PICKER },
                                    )
                                }
                            }
                        }

                        val takesNoResolve = text == null && RuleLine.takesNoResolve(type)
                        val preservedParams = if (text == null) params - "no-resolve" else emptyList()
                        if (takesNoResolve || showPositionOption || preservedParams.isNotEmpty()) {
                            item(key = "rule_options", contentType = "editor_group") {
                                SurgeInsetGroup(
                                    title = "选项",
                                    footer = preservedParams.takeIf { it.isNotEmpty() }?.let {
                                        "将保留原有附加参数：${it.joinToString(", ")}"
                                    },
                                ) {
                                    if (takesNoResolve) {
                                        SurgeFormSwitchRow(
                                            title = "不解析域名 (no-resolve)",
                                            subtitle = "目标是域名时不为此条规则触发 DNS 解析",
                                            checked = "no-resolve" in params,
                                            onCheckedChange = {
                                                params = if (it) params + "no-resolve" else params - "no-resolve"
                                            },
                                        )
                                        if (showPositionOption) {
                                            SurgeIndentedDivider(start = 16.dp, end = 16.dp)
                                        }
                                    }
                                    if (showPositionOption) {
                                        SurgeFormSwitchRow(
                                            title = "插入到规则顶部",
                                            subtitle = "以最高优先级优先匹配；关闭则插入在 MATCH 之前",
                                            checked = atTop,
                                            onCheckedChange = { atTop = it },
                                        )
                                    }
                                }
                            }
                        }

                        item(key = "rule_preview", contentType = "editor_preview") {
                            SurgeInsetGroup(title = "规则预览") {
                                Column(
                                    modifier = Modifier
                                        .fillMaxWidth()
                                        .padding(horizontal = 16.dp, vertical = 14.dp),
                                ) {
                                    Text(
                                        text = if (valid) line else "请填写${rulePayloadLabel(type)}并选择目标策略",
                                        style = MaterialTheme.typography.bodyMedium.copy(
                                            fontFamily = if (valid) FontFamily.Monospace else SurgeSans,
                                            lineHeight = 20.sp,
                                        ),
                                        color = if (valid) {
                                            MaterialTheme.colorScheme.onSurface
                                        } else {
                                            MaterialTheme.colorScheme.onSurfaceVariant.copy(alpha = SurgeAlpha.Secondary)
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
}

@Composable
private fun RuleTypePickerSubPage(
    selected: String,
    extraType: String?,
    onBack: () -> Unit,
    onSelect: (String) -> Unit,
) {
    val knownTypes = remember { RULE_TYPE_CATEGORIES.flatMap { it.items }.map { it.type.uppercase() }.toSet() }
    val customType = extraType?.takeIf { it.isNotBlank() && it.uppercase() !in knownTypes }

    SurgeModalFormPage(
        title = "规则类型",
        isSubPage = true,
        onDismiss = onBack,
    ) { innerPadding ->
        LazyColumn(
            modifier = Modifier.fillMaxSize(),
            contentPadding = innerPadding,
            verticalArrangement = Arrangement.spacedBy(20.dp),
        ) {
            RULE_TYPE_CATEGORIES.forEach { category ->
                item(key = category.title, contentType = "type_category") {
                    SurgeInsetGroup(title = category.title) {
                        category.items.forEachIndexed { idx, item ->
                            SurgeFormCheckRow(
                                title = item.type,
                                subtitle = item.desc,
                                selected = selected.equals(item.type, ignoreCase = true),
                                onClick = { onSelect(item.type) },
                            )
                            if (idx < category.items.lastIndex) SurgeIndentedDivider(start = 16.dp, end = 16.dp)
                        }
                    }
                }
            }
            if (customType != null) {
                item(key = "custom_type", contentType = "type_category") {
                    SurgeInsetGroup(title = "当前配置类型") {
                        SurgeFormCheckRow(
                            title = customType,
                            selected = selected.equals(customType, ignoreCase = true),
                            onClick = { onSelect(customType) },
                        )
                    }
                }
            }
        }
    }
}

@Composable
private fun RuleTargetPickerSubPage(
    selected: String,
    targets: List<String>,
    onBack: () -> Unit,
    onSelect: (String) -> Unit,
) {
    var search by remember { mutableStateOf("") }
    val builtinNames = remember { BUILTIN_RULE_TARGETS.map { it.first }.toSet() }
    val needle = search.trim()
    val filteredBuiltins = remember(needle) {
        BUILTIN_RULE_TARGETS.filter { (name, desc) ->
            needle.isEmpty() || name.contains(needle, ignoreCase = true) || desc.contains(needle, ignoreCase = true)
        }
    }
    val customTargets = remember(targets, needle) {
        targets
            .filterNot { it.uppercase() in builtinNames }
            .filter { needle.isEmpty() || it.contains(needle, ignoreCase = true) }
    }

    SurgeModalFormPage(
        title = "目标策略",
        isSubPage = true,
        onDismiss = onBack,
    ) { innerPadding ->
        LazyColumn(
            modifier = Modifier.fillMaxSize(),
            contentPadding = innerPadding,
            verticalArrangement = Arrangement.spacedBy(20.dp),
        ) {
            if (targets.size > 8) {
                item(key = "target_search", contentType = "search") {
                    SurgeSearchBar(
                        query = search,
                        placeholder = "搜索策略组或节点",
                        onChange = { search = it },
                    )
                }
            }

            if (filteredBuiltins.isNotEmpty()) {
                item(key = "builtin_targets", contentType = "target_group") {
                    SurgeInsetGroup(title = "内置策略") {
                        filteredBuiltins.forEachIndexed { idx, (name, desc) ->
                            SurgeFormCheckRow(
                                title = name,
                                subtitle = desc,
                                leadingDotColor = targetColor(name),
                                selected = selected.equals(name, ignoreCase = true),
                                onClick = { onSelect(name) },
                            )
                            if (idx < filteredBuiltins.lastIndex) SurgeIndentedDivider(start = 16.dp, end = 16.dp)
                        }
                    }
                }
            }

            if (customTargets.isNotEmpty()) {
                item(key = "custom_targets", contentType = "target_group") {
                    SurgeInsetGroup(title = "策略组与节点 (${customTargets.size})") {
                        customTargets.forEachIndexed { idx, tgt ->
                            SurgeFormCheckRow(
                                title = tgt,
                                selected = selected == tgt,
                                onClick = { onSelect(tgt) },
                            )
                            if (idx < customTargets.lastIndex) SurgeIndentedDivider(start = 16.dp, end = 16.dp)
                        }
                    }
                }
            }
        }
    }
}

private fun compositeHelp(type: String): String = when (type.uppercase()) {
    "AND" -> "括号里的条件全部满足才命中：AND,((条件一),(条件二)),策略"
    "OR" -> "括号里的条件满足任意一个就命中：OR,((条件一),(条件二)),策略"
    "NOT" -> "括号里的条件不满足时命中，只能写一个：NOT,((条件)),策略"
    "SUB-RULE" -> "满足条件后转到一组子规则：SUB-RULE,(条件),子规则名称"
    else -> "这条规则含有逗号或引号，只能作为整行文本编辑"
}

private fun rulePayloadLabel(type: String): String = when (type.uppercase()) {
    "DOMAIN" -> "完整域名"
    "DOMAIN-SUFFIX" -> "域名后缀"
    "DOMAIN-KEYWORD" -> "域名关键词"
    "DOMAIN-WILDCARD" -> "通配符域名"
    "DOMAIN-REGEX" -> "正则表达式"
    "GEOSITE" -> "域名分类集"
    "IP-CIDR", "SRC-IP-CIDR" -> "IPv4 网段"
    "IP-CIDR6" -> "IPv6 网段"
    "GEOIP" -> "国家 / 地区代码"
    "IP-ASN" -> "ASN 编号"
    "DST-PORT", "SRC-PORT" -> "端口号"
    "NETWORK" -> "传输协议"
    "PROCESS-NAME" -> "进程 / 包名"
    "PROCESS-PATH" -> "进程路径"
    "RULE-SET" -> "规则集名称"
    else -> "匹配内容"
}

private fun rulePayloadPlaceholder(type: String): String = when (type.uppercase()) {
    "DOMAIN" -> "www.example.com"
    "DOMAIN-SUFFIX" -> "example.com"
    "DOMAIN-KEYWORD" -> "google"
    "DOMAIN-WILDCARD" -> "*.example.com"
    "DOMAIN-REGEX" -> "^.*\\.example\\.com$"
    "GEOSITE" -> "cn / google / openai"
    "IP-CIDR", "SRC-IP-CIDR" -> "192.168.0.0/16"
    "IP-CIDR6" -> "2001:db8::/32"
    "GEOIP" -> "CN / US / PRIVATE"
    "IP-ASN" -> "13335"
    "DST-PORT", "SRC-PORT" -> "443 或 8000-9000"
    "NETWORK" -> "tcp / udp"
    "PROCESS-NAME" -> "com.example.app"
    "PROCESS-PATH" -> "/system/bin/..."
    "RULE-SET" -> "direct / proxy / ads"
    else -> "必填"
}

private fun rulePayloadKeyboard(type: String): KeyboardOptions = when (type.uppercase()) {
    "IP-ASN" -> KeyboardOptions(keyboardType = KeyboardType.Number)
    else -> KeyboardOptions.Default
}

private fun ruleTypeHint(type: String): String = when (type.uppercase()) {
    "DOMAIN-SUFFIX" -> "匹配该域名及所有子域名（例如填 google.com 会匹配 www.google.com）。"
    "DOMAIN" -> "仅精确匹配完全一致的域名，不包含子域名。"
    "DOMAIN-KEYWORD" -> "只要域名中包含该关键词就会命中。"
    "IP-CIDR", "IP-CIDR6" -> "使用 CIDR 格式匹配目标 IP 网段，如 192.168.0.0/16。"
    "GEOIP" -> "填写两位 ISO 国家/地区代码（如 CN、US、HK）或 PRIVATE。"
    "DST-PORT", "SRC-PORT" -> "支持单个端口（443）或端口区间（8000-9000）。"
    "PROCESS-NAME" -> "在 Android 上通常填写应用包名（如 com.telegram.messenger）。"
    "MATCH" -> "建议放在规则列表最底部，作为兜底转发策略。"
    else -> "规则按从上到下的顺序依次匹配，命中第一条后立即生效。"
}
