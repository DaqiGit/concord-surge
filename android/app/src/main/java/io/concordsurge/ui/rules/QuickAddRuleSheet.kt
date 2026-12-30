package io.concordsurge.ui.rules

import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.animateColorAsState
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.core.tween
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.selection.selectable
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.outlined.ContentCopy
import androidx.compose.material.icons.outlined.ExpandMore
import androidx.compose.material.icons.rounded.Check
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.Immutable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.rotate
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalClipboardManager
import androidx.compose.ui.platform.LocalHapticFeedback
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.text.AnnotatedString
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import io.concordsurge.ui.ConcordSheet
import io.concordsurge.ui.ConfirmDialog
import io.concordsurge.ui.MiniTag
import io.concordsurge.ui.SurgeCardSurface
import io.concordsurge.ui.SurgeChevron
import io.concordsurge.ui.SurgeChoiceChip
import io.concordsurge.ui.SurgeFormCheckRow
import io.concordsurge.ui.SurgeIndentedDivider
import io.concordsurge.ui.SurgePillButton
import io.concordsurge.ui.SurgePillSegments
import io.concordsurge.ui.SurgeQuietAction
import io.concordsurge.ui.SurgeSearchBar
import io.concordsurge.ui.pressScale
import io.concordsurge.ui.surgeSeparatorThickness
import io.concordsurge.ui.theme.SurgeHaptics.tick
import io.concordsurge.ui.theme.SurgeMotion
import io.concordsurge.ui.theme.SurgePalette
import io.concordsurge.ui.theme.extraColors
import kotlinx.coroutines.delay

@Immutable
data class QuickRuleTargetContext(
    val host: String? = null,
    val ip: String? = null,
    val process: String? = null,
    val suggestedPolicy: String? = null,
)

private enum class QuickMatchDimension(val label: String) {
    DOMAIN("精确域名"),
    DOMAIN_SUFFIX("域名后缀"),
    PROCESS("按应用"),
    IP_CIDR("目标 IP"),
}

private enum class QuickRuleApplyMode(val label: String, val explanation: String) {
    PERMANENT("永久规则", "写入当前配置顶部，并立即应用"),
    TEMPORARY("临时规则", "不写入配置文件，立即生效；核心重启或重载配置后失效"),
}

private val QUICK_BUILTIN_TARGETS = setOf(
    "DIRECT",
    "REJECT",
    "REJECT-DROP",
    "REJECT-NO-DROP",
    "REJECT-200",
    "REJECT-DICT",
    "REJECT-ARRAY",
    "REJECT-TINYGIF",
    "PASS",
)

private val STANDARD_REJECT_POLICIES = listOf(
    "REJECT" to "立即断开；高频请求时自动升级为静默丢弃",
    "REJECT-NO-DROP" to "始终立即拒绝，不自动降级为静默丢弃",
)

private val MITM_REJECT_POLICIES = listOf(
    "REJECT-200" to "返回 HTTP 200 空正文",
    "REJECT-DICT" to "返回 HTTP 200 空 JSON 对象 {}",
    "REJECT-ARRAY" to "返回 HTTP 200 空 JSON 数组 []",
    "REJECT-TINYGIF" to "返回 HTTP 200 1×1 透明 GIF",
)

private val ADVANCED_REJECT_POLICY_SET = (STANDARD_REJECT_POLICIES + MITM_REJECT_POLICIES)
    .map { it.first }
    .toSet()

private val MULTI_PART_TLDS = setOf(
    "com.cn", "net.cn", "org.cn", "gov.cn", "edu.cn", "ac.cn",
    "co.uk", "org.uk", "ac.uk", "gov.uk",
    "co.jp", "ne.jp", "or.jp", "go.jp", "ac.jp",
    "com.hk", "org.hk", "edu.hk",
    "com.tw", "org.tw", "edu.tw",
    "com.au", "net.au", "org.au",
    "com.sg", "com.br", "co.kr", "co.nz", "co.in",
)

private val IP_LITERAL_REGEX = Regex("""^[\d.:a-fA-F]+$""")

internal fun isIpLiteral(value: String): Boolean {
    val clean = value.trim().removePrefix("[").removeSuffix("]")
    if (clean.isEmpty()) return false
    return IP_LITERAL_REGEX.matches(clean) && (clean.contains('.') || clean.contains(':'))
}

internal fun deriveRootDomain(host: String): String {
    val clean = host.trim().trimEnd('.').lowercase()
    val parts = clean.split('.').filter { it.isNotEmpty() }
    if (parts.size <= 2) return clean
    val lastTwo = "${parts[parts.size - 2]}.${parts[parts.size - 1]}"
    return if (lastTwo in MULTI_PART_TLDS && parts.size >= 3) {
        parts.takeLast(3).joinToString(".")
    } else {
        lastTwo
    }
}

internal fun firstProfileProxyGroup(availableTargets: List<String>): String? =
    availableTargets.firstOrNull { target ->
        val upper = target.trim().uppercase()
        upper.isNotEmpty() && upper !in QUICK_BUILTIN_TARGETS && !upper.equals("GLOBAL", ignoreCase = true)
    } ?: availableTargets.firstOrNull { target ->
        val upper = target.trim().uppercase()
        upper.isNotEmpty() && upper !in QUICK_BUILTIN_TARGETS
    }

internal fun profileProxyGroups(availableTargets: List<String>): List<String> =
    availableTargets
        .map { it.trim() }
        .filter { it.isNotEmpty() && it.uppercase() !in QUICK_BUILTIN_TARGETS }
        .distinct()

/**
 * Formats a comma-separated rule line for multi-line preview:
 * inserts zero-width break opportunities right after commas and converts hyphens in trailing
 * policy/option tokens to non-breaking hyphens so `DIRECT`, `REJECT-DROP`, and `no-resolve`
 * never split mid-word across lines. Clipboard copy always uses the raw [ruleLine].
 */
internal fun formatRuleForDisplay(ruleLine: String): String {
    if (ruleLine.isBlank()) return ""
    val parts = ruleLine.split(',')
    if (parts.size <= 1) return ruleLine
    return parts.mapIndexed { index, token ->
        if (index >= 2) token.replace('-', '\u2011') else token
    }.joinToString(",\u200B")
}

@OptIn(ExperimentalLayoutApi::class)
@Composable
fun QuickAddRuleSheet(
    target: QuickRuleTargetContext,
    availableTargets: List<String>,
    mitmEnabled: Boolean,
    onDismiss: () -> Unit,
    onAddPermanentRule: (String) -> Unit,
    onAddTemporaryRule: (String) -> Unit,
    onBypassApp: ((String) -> Unit)? = null,
) {
    val haptics = LocalHapticFeedback.current
    val clipboard = LocalClipboardManager.current

    val cleanHost = remember(target.host) {
        target.host?.trim()?.trimEnd('.')?.takeIf { it.isNotEmpty() && it != "unknown" && !isIpLiteral(it) }
    }
    val rootDomain = remember(cleanHost) { cleanHost?.let(::deriveRootDomain) }
    val cleanIp = remember(target.ip, target.host) {
        val explicit = target.ip?.trim()?.removePrefix("[")?.removeSuffix("]")?.takeIf { it.isNotEmpty() && isIpLiteral(it) }
        explicit ?: target.host?.trim()?.removePrefix("[")?.removeSuffix("]")?.takeIf { it.isNotEmpty() && isIpLiteral(it) }
    }
    val cleanProcess = remember(target.process) {
        target.process?.trim()?.takeIf { it.isNotEmpty() && !it.startsWith("uid:", ignoreCase = true) }
    }
    val bypassablePackage = remember(cleanProcess) {
        cleanProcess?.takeIf { '.' in it }
    }

    val dimensions = remember(cleanHost, cleanProcess, cleanIp) {
        buildList {
            if (cleanHost != null) {
                add(QuickMatchDimension.DOMAIN)
                add(QuickMatchDimension.DOMAIN_SUFFIX)
            }
            if (cleanProcess != null) {
                add(QuickMatchDimension.PROCESS)
            }
            if (cleanIp != null) {
                add(QuickMatchDimension.IP_CIDR)
            }
        }
    }

    var selectedDimension by remember(target) {
        mutableStateOf(dimensions.firstOrNull() ?: QuickMatchDimension.DOMAIN)
    }

    val proxyGroups = remember(availableTargets) { profileProxyGroups(availableTargets) }
    val firstGroup = remember(availableTargets) { firstProfileProxyGroup(availableTargets) }
    val defaultPolicy = remember(target.suggestedPolicy) {
        target.suggestedPolicy?.trim()?.takeIf { it.isNotEmpty() } ?: "REJECT-DROP"
    }
    var selectedPolicy by remember(target) { mutableStateOf(defaultPolicy) }
    var lastSelectedProxyGroup by remember(target, proxyGroups, firstGroup) {
        mutableStateOf(
            proxyGroups.firstOrNull { it.equals(defaultPolicy, ignoreCase = true) } ?: firstGroup,
        )
    }
    var proxyGroupsExpanded by remember(target) { mutableStateOf(false) }
    var proxyGroupQuery by remember(target) { mutableStateOf("") }
    var advancedRejectExpanded by remember(target) {
        mutableStateOf(defaultPolicy.uppercase() in ADVANCED_REJECT_POLICY_SET)
    }
    var applyMode by remember(target) { mutableStateOf(QuickRuleApplyMode.PERMANENT) }
    var copiedPreview by remember { mutableStateOf(false) }
    var bypassConfirmOpen by remember { mutableStateOf(false) }

    LaunchedEffect(copiedPreview) {
        if (copiedPreview) {
            delay(1400)
            copiedPreview = false
        }
    }

    val isRejectDropSelected = selectedPolicy.equals("REJECT-DROP", ignoreCase = true)
    val isDirectSelected = selectedPolicy.equals("DIRECT", ignoreCase = true)
    val isProxyGroupSelected = proxyGroups.any { it.equals(selectedPolicy, ignoreCase = true) }
    val isAdvancedRejectSelected = selectedPolicy.uppercase() in ADVANCED_REJECT_POLICY_SET
    val activeProxyGroup = if (isProxyGroupSelected) selectedPolicy else lastSelectedProxyGroup

    val ruleLine = remember(selectedDimension, cleanHost, rootDomain, cleanProcess, cleanIp, selectedPolicy) {
        when (selectedDimension) {
            QuickMatchDimension.DOMAIN -> cleanHost?.let { "DOMAIN,$it,$selectedPolicy" }
            QuickMatchDimension.DOMAIN_SUFFIX -> (rootDomain ?: cleanHost)?.let { "DOMAIN-SUFFIX,$it,$selectedPolicy" }
            QuickMatchDimension.PROCESS -> cleanProcess?.let { "PROCESS-NAME,$it,$selectedPolicy" }
            QuickMatchDimension.IP_CIDR -> cleanIp?.let { ip ->
                if (ip.contains(':')) "IP-CIDR6,$ip/128,$selectedPolicy,no-resolve"
                else "IP-CIDR,$ip/32,$selectedPolicy,no-resolve"
            }
        }.orEmpty()
    }

    val matchScopeSummary = remember(selectedDimension, cleanHost, rootDomain, cleanProcess, cleanIp) {
        when (selectedDimension) {
            QuickMatchDimension.DOMAIN -> cleanHost?.let { "仅精确匹配 $it" }
            QuickMatchDimension.DOMAIN_SUFFIX -> (rootDomain ?: cleanHost)?.let { "匹配 $it 及其所有子域名" }
            QuickMatchDimension.PROCESS -> cleanProcess?.let { "匹配应用 $it 的全部连接" }
            QuickMatchDimension.IP_CIDR -> cleanIp?.let { "匹配目标 IP $it（不触发 DNS 解析）" }
        }.orEmpty()
    }

    val primaryTargetText = cleanHost ?: cleanProcess ?: cleanIp
    val secondaryTargetText = listOfNotNull(
        cleanProcess?.takeIf { it != primaryTargetText },
        cleanIp?.takeIf { it != primaryTargetText },
    ).joinToString(" · ")

    ConcordSheet(
        title = "快捷添加规则",
        onDismiss = onDismiss,
        skipPartiallyExpanded = true,
    ) {
        Column(
            modifier = Modifier
                .fillMaxWidth()
                .verticalScroll(rememberScrollState())
                .padding(horizontal = 16.dp),
            verticalArrangement = Arrangement.spacedBy(16.dp),
        ) {
            // Target context directly on the sheet canvas (no extra wrapper card)
            if (!primaryTargetText.isNullOrBlank()) {
                Column(
                    modifier = Modifier.padding(horizontal = 4.dp),
                    verticalArrangement = Arrangement.spacedBy(2.dp),
                ) {
                    Text(
                        text = primaryTargetText,
                        style = MaterialTheme.typography.bodyMedium.copy(
                            fontFamily = FontFamily.Monospace,
                            fontWeight = FontWeight.Medium,
                        ),
                        color = MaterialTheme.colorScheme.onSurface.copy(alpha = 0.90f),
                        maxLines = 2,
                        overflow = TextOverflow.Ellipsis,
                    )
                    if (secondaryTargetText.isNotBlank()) {
                        Text(
                            text = secondaryTargetText,
                            style = MaterialTheme.typography.bodySmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis,
                        )
                    }
                }
            }

            // 1. Match Dimension
            if (dimensions.isNotEmpty()) {
                Column(verticalArrangement = Arrangement.spacedBy(4.dp)) {
                    Text(
                        text = "匹配方式",
                        style = MaterialTheme.typography.labelMedium,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                        modifier = Modifier.padding(horizontal = 4.dp),
                    )
                    FlowRow(
                        horizontalArrangement = Arrangement.spacedBy(8.dp),
                        verticalArrangement = Arrangement.spacedBy(0.dp),
                    ) {
                        dimensions.forEach { dim ->
                            SurgeChoiceChip(
                                text = dim.label,
                                selected = selectedDimension == dim,
                                onClick = {
                                    haptics.tick()
                                    selectedDimension = dim
                                },
                            )
                        }
                    }
                    if (matchScopeSummary.isNotBlank()) {
                        Text(
                            text = matchScopeSummary,
                            style = MaterialTheme.typography.bodySmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                            modifier = Modifier.padding(horizontal = 4.dp),
                        )
                    }
                }
            }

            // 2. Target Policy
            Column(verticalArrangement = Arrangement.spacedBy(10.dp)) {
                Text(
                    text = "目标策略",
                    style = MaterialTheme.typography.labelMedium,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                    modifier = Modifier.padding(horizontal = 4.dp),
                )

                // Core 2 or 3 equal-width primary strategies
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.spacedBy(8.dp),
                ) {
                    CorePolicyOptionCard(
                        label = "静默拒绝",
                        selected = isRejectDropSelected,
                        accent = MaterialTheme.colorScheme.error,
                        modifier = Modifier.weight(1f),
                        onClick = {
                            haptics.tick()
                            selectedPolicy = "REJECT-DROP"
                        },
                    )
                    CorePolicyOptionCard(
                        label = "直连",
                        selected = isDirectSelected,
                        accent = MaterialTheme.colorScheme.secondary,
                        modifier = Modifier.weight(1f),
                        onClick = {
                            haptics.tick()
                            selectedPolicy = "DIRECT"
                        },
                    )
                    if (activeProxyGroup != null) {
                        CorePolicyOptionCard(
                            label = "代理",
                            selected = isProxyGroupSelected,
                            accent = MaterialTheme.colorScheme.primary,
                            modifier = Modifier.weight(1f),
                            onClick = {
                                haptics.tick()
                                selectedPolicy = activeProxyGroup
                            },
                        )
                    }
                }

                // Always surface the concrete proxy group when Proxy is selected
                AnimatedVisibility(
                    visible = isProxyGroupSelected && activeProxyGroup != null,
                    enter = SurgeMotion.disclosureEnter(),
                    exit = SurgeMotion.disclosureExit(),
                ) {
                    Row(
                        modifier = Modifier
                            .fillMaxWidth()
                            .padding(horizontal = 4.dp),
                        verticalAlignment = Alignment.CenterVertically,
                    ) {
                        Text(
                            text = "使用策略组：${activeProxyGroup.orEmpty()}",
                            style = MaterialTheme.typography.bodySmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis,
                            modifier = Modifier.weight(1f),
                        )
                        if (proxyGroups.size > 1) {
                            SurgeQuietAction(
                                text = if (proxyGroupsExpanded) "收起" else "更换",
                                onClick = {
                                    haptics.tick()
                                    proxyGroupsExpanded = !proxyGroupsExpanded
                                },
                            )
                        }
                    }
                }

                // Secondary & advanced policy disclosure group (lifted surfaceContainer on sheetBackground)
                SurgeCardSurface {
                    if (proxyGroups.isNotEmpty()) {
                        val proxyChevronRot by animateFloatAsState(
                            targetValue = if (proxyGroupsExpanded) 180f else 0f,
                            animationSpec = tween(200),
                            label = "proxyGroupsChevron",
                        )
                        Row(
                            modifier = Modifier
                                .fillMaxWidth()
                                .heightIn(min = 50.dp)
                                .clickable {
                                    haptics.tick()
                                    proxyGroupsExpanded = !proxyGroupsExpanded
                                }
                                .padding(horizontal = 16.dp, vertical = 12.dp),
                            verticalAlignment = Alignment.CenterVertically,
                        ) {
                            Text(
                                text = "其他策略组",
                                style = MaterialTheme.typography.bodyMedium,
                                fontWeight = FontWeight.Medium,
                                color = MaterialTheme.colorScheme.onSurface,
                                modifier = Modifier.weight(1f),
                            )
                            if (isProxyGroupSelected) {
                                MiniTag(text = selectedPolicy, color = MaterialTheme.colorScheme.primary)
                                Spacer(Modifier.width(8.dp))
                            } else {
                                Text(
                                    text = "${proxyGroups.size} 项",
                                    style = MaterialTheme.typography.labelMedium,
                                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                                )
                                Spacer(Modifier.width(4.dp))
                            }
                            Icon(
                                imageVector = Icons.Outlined.ExpandMore,
                                contentDescription = if (proxyGroupsExpanded) "收起策略组" else "展开策略组",
                                tint = MaterialTheme.colorScheme.onSurfaceVariant,
                                modifier = Modifier.size(18.dp).rotate(proxyChevronRot),
                            )
                        }

                        AnimatedVisibility(
                            visible = proxyGroupsExpanded,
                            enter = SurgeMotion.disclosureEnter(),
                            exit = SurgeMotion.disclosureExit(),
                        ) {
                            val filteredGroups = remember(proxyGroups, proxyGroupQuery) {
                                val q = proxyGroupQuery.trim()
                                if (q.isEmpty()) proxyGroups
                                else proxyGroups.filter { it.contains(q, ignoreCase = true) }
                            }
                            Column(modifier = Modifier.fillMaxWidth()) {
                                SurgeIndentedDivider(start = 16.dp)
                                if (proxyGroups.size > 6) {
                                    SurgeSearchBar(
                                        query = proxyGroupQuery,
                                        placeholder = "搜索策略组",
                                        onChange = { proxyGroupQuery = it },
                                        modifier = Modifier.padding(horizontal = 12.dp, vertical = 10.dp),
                                    )
                                }
                                if (filteredGroups.isEmpty()) {
                                    Text(
                                        text = "未找到匹配的策略组",
                                        style = MaterialTheme.typography.bodySmall,
                                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                                        modifier = Modifier.padding(horizontal = 16.dp, vertical = 12.dp),
                                    )
                                } else {
                                    filteredGroups.forEachIndexed { index, group ->
                                        SurgeFormCheckRow(
                                            title = group,
                                            selected = selectedPolicy.equals(group, ignoreCase = true),
                                            onClick = {
                                                selectedPolicy = group
                                                lastSelectedProxyGroup = group
                                                proxyGroupsExpanded = false
                                            },
                                        )
                                        if (index < filteredGroups.lastIndex) {
                                            SurgeIndentedDivider(start = 16.dp)
                                        }
                                    }
                                }
                            }
                        }
                        SurgeIndentedDivider(start = 16.dp)
                    }

                    // Advanced reject strategies
                    val advChevronRot by animateFloatAsState(
                        targetValue = if (advancedRejectExpanded) 180f else 0f,
                        animationSpec = tween(200),
                        label = "advRejectChevron",
                    )
                    Row(
                        modifier = Modifier
                            .fillMaxWidth()
                            .heightIn(min = 50.dp)
                            .clickable {
                                haptics.tick()
                                advancedRejectExpanded = !advancedRejectExpanded
                            }
                            .padding(horizontal = 16.dp, vertical = 12.dp),
                        verticalAlignment = Alignment.CenterVertically,
                    ) {
                        Text(
                            text = "高级拒绝策略",
                            style = MaterialTheme.typography.bodyMedium,
                            fontWeight = FontWeight.Medium,
                            color = MaterialTheme.colorScheme.onSurface,
                            modifier = Modifier.weight(1f),
                        )
                        if (isAdvancedRejectSelected) {
                            MiniTag(text = selectedPolicy, color = MaterialTheme.colorScheme.error)
                            Spacer(Modifier.width(8.dp))
                        }
                        Icon(
                            imageVector = Icons.Outlined.ExpandMore,
                            contentDescription = if (advancedRejectExpanded) "收起高级拒绝策略" else "展开高级拒绝策略",
                            tint = MaterialTheme.colorScheme.onSurfaceVariant,
                            modifier = Modifier.size(18.dp).rotate(advChevronRot),
                        )
                    }

                    AnimatedVisibility(
                        visible = advancedRejectExpanded,
                        enter = SurgeMotion.disclosureEnter(),
                        exit = SurgeMotion.disclosureExit(),
                    ) {
                        Column(modifier = Modifier.fillMaxWidth()) {
                            SurgeIndentedDivider(start = 16.dp)
                            Text(
                                text = "普通拒绝",
                                style = MaterialTheme.typography.labelMedium,
                                color = MaterialTheme.colorScheme.onSurfaceVariant,
                                modifier = Modifier.padding(start = 16.dp, end = 16.dp, top = 12.dp, bottom = 4.dp),
                            )
                            STANDARD_REJECT_POLICIES.forEachIndexed { idx, (policy, desc) ->
                                SurgeFormCheckRow(
                                    title = policy,
                                    subtitle = desc,
                                    selected = selectedPolicy.equals(policy, ignoreCase = true),
                                    onClick = { selectedPolicy = policy },
                                )
                                if (idx < STANDARD_REJECT_POLICIES.lastIndex) {
                                    SurgeIndentedDivider(start = 16.dp)
                                }
                            }

                            SurgeIndentedDivider(start = 16.dp)
                            Column(
                                modifier = Modifier.padding(horizontal = 16.dp, vertical = 12.dp),
                                verticalArrangement = Arrangement.spacedBy(6.dp),
                            ) {
                                Row(
                                    modifier = Modifier.fillMaxWidth(),
                                    verticalAlignment = Alignment.CenterVertically,
                                    horizontalArrangement = Arrangement.SpaceBetween,
                                ) {
                                    Text(
                                        text = "模拟成功响应",
                                        style = MaterialTheme.typography.labelMedium,
                                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                                    )
                                    Text(
                                        text = if (mitmEnabled) "全局 MITM 已开启" else "全局 MITM 未开启",
                                        style = MaterialTheme.typography.labelSmall,
                                        fontWeight = FontWeight.SemiBold,
                                        color = if (mitmEnabled) SurgePalette.green else MaterialTheme.colorScheme.onSurfaceVariant,
                                    )
                                }
                                FlowRow(
                                    horizontalArrangement = Arrangement.spacedBy(8.dp),
                                    verticalArrangement = Arrangement.spacedBy(0.dp),
                                ) {
                                    MITM_REJECT_POLICIES.forEach { (policy, _) ->
                                        SurgeChoiceChip(
                                            text = policy,
                                            selected = selectedPolicy.equals(policy, ignoreCase = true),
                                            accent = MaterialTheme.colorScheme.error,
                                            onClick = {
                                                haptics.tick()
                                                selectedPolicy = policy
                                            },
                                        )
                                    }
                                }
                                val selectedMitmDesc = MITM_REJECT_POLICIES
                                    .firstOrNull { it.first.equals(selectedPolicy, ignoreCase = true) }
                                    ?.second
                                if (selectedMitmDesc != null) {
                                    Text(
                                        text = "$selectedPolicy：$selectedMitmDesc",
                                        style = MaterialTheme.typography.bodySmall,
                                        color = MaterialTheme.colorScheme.onSurface.copy(alpha = 0.85f),
                                    )
                                }
                                Text(
                                    text = "仅当目标域名实际触发 MITM 解密时返回模拟成功响应；未解密域名将退回普通拒绝。",
                                    style = MaterialTheme.typography.labelSmall,
                                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                                )
                            }
                        }
                    }
                }
            }

            // 3. Apply Mode (short segment labels + clear explanation below)
            Column(verticalArrangement = Arrangement.spacedBy(6.dp)) {
                Text(
                    text = "生效方式",
                    style = MaterialTheme.typography.labelMedium,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                    modifier = Modifier.padding(horizontal = 4.dp),
                )
                SurgePillSegments(
                    options = QuickRuleApplyMode.entries,
                    selected = applyMode,
                    label = QuickRuleApplyMode::label,
                    onSelect = {
                        haptics.tick()
                        applyMode = it
                    },
                )
                Text(
                    text = applyMode.explanation,
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                    modifier = Modifier.padding(horizontal = 4.dp),
                )
            }

            // 4. Rule Preview (14dp inset code plate, comma-aware wrap, never splits policy word)
            Column(verticalArrangement = Arrangement.spacedBy(6.dp)) {
                Row(
                    modifier = Modifier
                        .fillMaxWidth()
                        .padding(start = 4.dp),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.SpaceBetween,
                ) {
                    Text(
                        text = "规则预览",
                        style = MaterialTheme.typography.labelMedium,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                    if (ruleLine.isNotBlank()) {
                        SurgeQuietAction(
                            text = if (copiedPreview) "已复制" else "复制",
                            icon = if (copiedPreview) Icons.Rounded.Check else Icons.Outlined.ContentCopy,
                            tint = if (copiedPreview) MaterialTheme.colorScheme.secondary else MaterialTheme.colorScheme.primary,
                            onClick = {
                                haptics.tick()
                                clipboard.setText(AnnotatedString(ruleLine))
                                copiedPreview = true
                            },
                        )
                    }
                }
                Surface(
                    shape = RoundedCornerShape(14.dp),
                    color = MaterialTheme.colorScheme.surfaceContainerHigh,
                    border = BorderStroke(0.6.dp, MaterialTheme.extraColors.cardBorder),
                    modifier = Modifier.fillMaxWidth(),
                ) {
                    Text(
                        text = if (ruleLine.isBlank()) "无可生成的规则" else formatRuleForDisplay(ruleLine),
                        style = MaterialTheme.typography.bodySmall.copy(
                            fontFamily = FontFamily.Monospace,
                            lineHeight = 19.sp,
                        ),
                        color = if (ruleLine.isBlank()) {
                            MaterialTheme.colorScheme.onSurfaceVariant
                        } else {
                            MaterialTheme.colorScheme.onSurface
                        },
                        modifier = Modifier.padding(horizontal = 14.dp, vertical = 12.dp),
                    )
                }
            }

            // Primary Confirm Button
            SurgePillButton(
                text = "添加并应用",
                filled = true,
                enabled = ruleLine.isNotBlank(),
                modifier = Modifier.fillMaxWidth(),
                onClick = {
                    haptics.tick()
                    if (applyMode == QuickRuleApplyMode.PERMANENT) {
                        onAddPermanentRule(ruleLine)
                    } else {
                        onAddTemporaryRule(ruleLine)
                    }
                    onDismiss()
                },
            )

            // 5. Separated Alternative Action (Per-App VPN Bypass with confirmation)
            if (bypassablePackage != null && onBypassApp != null) {
                Column(verticalArrangement = Arrangement.spacedBy(10.dp)) {
                    Row(
                        modifier = Modifier
                            .fillMaxWidth()
                            .padding(horizontal = 4.dp, vertical = 2.dp),
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(10.dp),
                    ) {
                        HorizontalDivider(
                            modifier = Modifier.weight(1f),
                            thickness = surgeSeparatorThickness(),
                            color = MaterialTheme.extraColors.separator,
                        )
                        Text(
                            text = "其他操作",
                            style = MaterialTheme.typography.labelSmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                        )
                        HorizontalDivider(
                            modifier = Modifier.weight(1f),
                            thickness = surgeSeparatorThickness(),
                            color = MaterialTheme.extraColors.separator,
                        )
                    }

                    SurgeCardSurface(onClick = {
                        haptics.tick()
                        bypassConfirmOpen = true
                    }) {
                        Row(
                            modifier = Modifier
                                .fillMaxWidth()
                                .heightIn(min = 54.dp)
                                .padding(horizontal = 16.dp, vertical = 12.dp),
                            verticalAlignment = Alignment.CenterVertically,
                        ) {
                            Column(
                                modifier = Modifier.weight(1f),
                                verticalArrangement = Arrangement.spacedBy(2.dp),
                            ) {
                                Text(
                                    text = "让此应用绕过 VPN",
                                    style = MaterialTheme.typography.bodyLarge,
                                    color = MaterialTheme.colorScheme.onSurface,
                                    maxLines = 1,
                                    overflow = TextOverflow.Ellipsis,
                                )
                                Text(
                                    text = bypassablePackage,
                                    style = MaterialTheme.typography.bodySmall.copy(fontFamily = FontFamily.Monospace),
                                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                                    maxLines = 1,
                                    overflow = TextOverflow.Ellipsis,
                                )
                            }
                            Spacer(Modifier.width(8.dp))
                            SurgeChevron()
                        }
                    }
                }
            }

            Spacer(Modifier.height(6.dp))
        }
    }

    if (bypassConfirmOpen && bypassablePackage != null && onBypassApp != null) {
        ConfirmDialog(
            title = "让此应用绕过 VPN？",
            text = "$bypassablePackage 的全部流量将绕过 VPN。当前填写的规则不会保存；若 VPN 正在运行，将重新建立连接。",
            confirm = "确认绕过",
            dismiss = "取消",
            destructive = true,
            onDismiss = { bypassConfirmOpen = false },
            onConfirm = {
                bypassConfirmOpen = false
                onBypassApp(bypassablePackage)
                onDismiss()
            },
        )
    }
}

@Composable
private fun CorePolicyOptionCard(
    label: String,
    selected: Boolean,
    accent: Color,
    modifier: Modifier = Modifier,
    onClick: () -> Unit,
) {
    val interaction = remember { MutableInteractionSource() }
    val bg by animateColorAsState(
        if (selected) accent.copy(alpha = 0.16f) else MaterialTheme.colorScheme.surfaceContainerHigh,
        label = "corePolicyBg",
    )
    val fg by animateColorAsState(
        if (selected) accent else MaterialTheme.colorScheme.onSurface,
        label = "corePolicyFg",
    )
    val border by animateColorAsState(
        if (selected) accent.copy(alpha = 0.55f) else MaterialTheme.extraColors.cardBorder,
        label = "corePolicyBorder",
    )
    Row(
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.Center,
        modifier = modifier
            .heightIn(min = 48.dp)
            .pressScale(interaction, pressedScale = 0.96f)
            .clip(RoundedCornerShape(14.dp))
            .background(bg)
            .border(BorderStroke(if (selected) 1.dp else 0.6.dp, border), RoundedCornerShape(14.dp))
            .selectable(
                selected = selected,
                interactionSource = interaction,
                indication = null,
                role = Role.RadioButton,
                onClick = onClick,
            )
            .padding(horizontal = 10.dp, vertical = 12.dp),
    ) {
        if (selected) {
            Icon(
                imageVector = Icons.Rounded.Check,
                contentDescription = null,
                tint = fg,
                modifier = Modifier.size(15.dp),
            )
            Spacer(Modifier.width(4.dp))
        }
        Text(
            text = label,
            style = MaterialTheme.typography.labelLarge,
            fontWeight = if (selected) FontWeight.SemiBold else FontWeight.Medium,
            color = fg,
            maxLines = 1,
            overflow = TextOverflow.Ellipsis,
        )
    }
}
