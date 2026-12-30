package io.concordsurge.ui.rules

import androidx.compose.foundation.clickable
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.outlined.AppShortcut
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.Immutable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalHapticFeedback
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import io.concordsurge.ui.ConcordSheet
import io.concordsurge.ui.MonoText
import io.concordsurge.ui.SurgeChevron
import io.concordsurge.ui.SurgeFilterPill
import io.concordsurge.ui.SurgeInsetGroup
import io.concordsurge.ui.SurgePillButton
import io.concordsurge.ui.SurgePillSegments
import io.concordsurge.ui.theme.SurgeHaptics.tick
import io.concordsurge.ui.theme.SurgePalette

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

private enum class QuickRuleApplyMode(val label: String) {
    PERMANENT("永久规则（置顶）"),
    TEMPORARY("临时规则（立即生效·重启失效）"),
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

private val MITM_REJECT_POLICIES = listOf(
    "REJECT-200" to "HTTP 200 空正文",
    "REJECT-DICT" to "JSON {}",
    "REJECT-ARRAY" to "JSON []",
    "REJECT-TINYGIF" to "1×1 GIF",
)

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
    val defaultPolicy = remember(target.suggestedPolicy, proxyGroups) {
        target.suggestedPolicy?.takeIf { it.isNotBlank() } ?: "REJECT-DROP"
    }
    var selectedPolicy by remember(target) { mutableStateOf(defaultPolicy) }
    var applyMode by remember(target) { mutableStateOf(QuickRuleApplyMode.PERMANENT) }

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

    val sheetTitle = cleanHost ?: cleanProcess ?: cleanIp ?: "快捷添加规则"

    ConcordSheet(
        title = "快捷添加规则",
        onDismiss = onDismiss,
    ) {
        Column(
            modifier = Modifier
                .fillMaxWidth()
                .verticalScroll(rememberScrollState())
                .padding(horizontal = 16.dp),
            verticalArrangement = Arrangement.spacedBy(14.dp),
        ) {
            // Target subtitle
            Text(
                text = sheetTitle,
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
            )

            // 1. Match Dimension
            if (dimensions.isNotEmpty()) {
                Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                    Text(
                        text = "匹配维度",
                        style = MaterialTheme.typography.labelMedium,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                    Row(
                        modifier = Modifier
                            .fillMaxWidth()
                            .horizontalScroll(rememberScrollState()),
                        horizontalArrangement = Arrangement.spacedBy(8.dp),
                    ) {
                        dimensions.forEach { dim ->
                            val label = when (dim) {
                                QuickMatchDimension.DOMAIN_SUFFIX ->
                                    if (rootDomain != null && rootDomain != cleanHost) "域名后缀 ($rootDomain)" else dim.label
                                else -> dim.label
                            }
                            SurgeFilterPill(
                                text = label,
                                selected = selectedDimension == dim,
                                onClick = {
                                    haptics.tick()
                                    selectedDimension = dim
                                },
                            )
                        }
                    }
                }
            }

            // 2. Primary Policy Selection
            Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                Text(
                    text = "目标策略",
                    style = MaterialTheme.typography.labelMedium,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
                FlowRow(
                    horizontalArrangement = Arrangement.spacedBy(8.dp),
                    verticalArrangement = Arrangement.spacedBy(8.dp),
                ) {
                    val primaryBuiltins = listOf(
                        "REJECT-DROP" to "REJECT-DROP · 静默防风暴",
                        "DIRECT" to "DIRECT · 直连放行",
                        "REJECT" to "REJECT",
                        "REJECT-NO-DROP" to "REJECT-NO-DROP",
                    )
                    val firstGroup = firstProfileProxyGroup(availableTargets)
                    // Put REJECT-DROP, DIRECT, first proxy group, then REJECT & REJECT-NO-DROP
                    SurgeFilterPill(
                        text = primaryBuiltins[0].second,
                        selected = selectedPolicy.equals("REJECT-DROP", ignoreCase = true),
                        onClick = {
                            haptics.tick()
                            selectedPolicy = "REJECT-DROP"
                        },
                    )
                    SurgeFilterPill(
                        text = primaryBuiltins[1].second,
                        selected = selectedPolicy.equals("DIRECT", ignoreCase = true),
                        onClick = {
                            haptics.tick()
                            selectedPolicy = "DIRECT"
                        },
                    )
                    if (firstGroup != null) {
                        SurgeFilterPill(
                            text = firstGroup,
                            selected = selectedPolicy.equals(firstGroup, ignoreCase = true),
                            onClick = {
                                haptics.tick()
                                selectedPolicy = firstGroup
                            },
                        )
                    }
                    SurgeFilterPill(
                        text = primaryBuiltins[2].second,
                        selected = selectedPolicy.equals("REJECT", ignoreCase = true),
                        onClick = {
                            haptics.tick()
                            selectedPolicy = "REJECT"
                        },
                    )
                    SurgeFilterPill(
                        text = primaryBuiltins[3].second,
                        selected = selectedPolicy.equals("REJECT-NO-DROP", ignoreCase = true),
                        onClick = {
                            haptics.tick()
                            selectedPolicy = "REJECT-NO-DROP"
                        },
                    )
                }

                // Remaining profile proxy groups in a scrollable row
                val firstGroup = firstProfileProxyGroup(availableTargets)
                val otherGroups = remember(proxyGroups, firstGroup) {
                    proxyGroups.filterNot { it.equals(firstGroup, ignoreCase = true) }
                }
                if (otherGroups.isNotEmpty()) {
                    Row(
                        modifier = Modifier
                            .fillMaxWidth()
                            .horizontalScroll(rememberScrollState()),
                        horizontalArrangement = Arrangement.spacedBy(8.dp),
                    ) {
                        otherGroups.forEach { group ->
                            SurgeFilterPill(
                                text = group,
                                selected = selectedPolicy.equals(group, ignoreCase = true),
                                onClick = {
                                    haptics.tick()
                                    selectedPolicy = group
                                },
                            )
                        }
                    }
                }
            }

            // 3. MITM Fake-Success Section
            Column(verticalArrangement = Arrangement.spacedBy(6.dp)) {
                Row(
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(6.dp),
                ) {
                    Text(
                        text = "MITM 假成功响应（防广告 SDK 重试）",
                        style = MaterialTheme.typography.labelMedium,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                    Text(
                        text = if (mitmEnabled) "MITM 已开启" else "MITM 未开启",
                        style = MaterialTheme.typography.labelSmall,
                        fontWeight = FontWeight.SemiBold,
                        color = if (mitmEnabled) SurgePalette.green else MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                }
                Row(
                    modifier = Modifier
                        .fillMaxWidth()
                        .horizontalScroll(rememberScrollState()),
                    horizontalArrangement = Arrangement.spacedBy(8.dp),
                ) {
                    MITM_REJECT_POLICIES.forEach { (policy, _) ->
                        SurgeFilterPill(
                            text = policy,
                            selected = selectedPolicy.equals(policy, ignoreCase = true),
                            onClick = {
                                haptics.tick()
                                selectedPolicy = policy
                            },
                        )
                    }
                }
                Text(
                    text = "已开启 MITM 解密时返回空成功响应；未解密域名将退回普通拒绝",
                    style = MaterialTheme.typography.labelSmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
            }

            // 4. Apply Mode
            SurgePillSegments(
                options = QuickRuleApplyMode.entries,
                selected = applyMode,
                label = QuickRuleApplyMode::label,
                onSelect = {
                    haptics.tick()
                    applyMode = it
                },
            )

            // 5. Live Monospace Rule Preview
            SurgeInsetGroup(title = "规则预览") {
                Column(
                    modifier = Modifier
                        .fillMaxWidth()
                        .padding(horizontal = 14.dp, vertical = 12.dp),
                ) {
                    MonoText(
                        text = ruleLine.ifBlank { "无可生成的规则" },
                        maxLines = 3,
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

            // 6. Optional Quick Bypass Row
            if (bypassablePackage != null && onBypassApp != null) {
                SurgeInsetGroup {
                    Row(
                        modifier = Modifier
                            .fillMaxWidth()
                            .clickable {
                                haptics.tick()
                                onBypassApp(bypassablePackage)
                                onDismiss()
                            }
                            .padding(horizontal = 14.dp, vertical = 12.dp),
                        verticalAlignment = Alignment.CenterVertically,
                    ) {
                        Icon(
                            imageVector = Icons.Outlined.AppShortcut,
                            contentDescription = null,
                            tint = MaterialTheme.colorScheme.primary,
                            modifier = Modifier.size(18.dp),
                        )
                        Spacer(Modifier.width(10.dp))
                        Text(
                            text = "将 $bypassablePackage 加入分应用绕过列表",
                            style = MaterialTheme.typography.bodySmall,
                            fontWeight = FontWeight.Medium,
                            color = MaterialTheme.colorScheme.onSurface,
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis,
                            modifier = Modifier.weight(1f),
                        )
                        Spacer(Modifier.width(6.dp))
                        SurgeChevron()
                    }
                }
            }

            Spacer(Modifier.height(8.dp))
        }
    }
}
