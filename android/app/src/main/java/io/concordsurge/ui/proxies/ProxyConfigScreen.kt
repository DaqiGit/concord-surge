package io.concordsurge.ui.proxies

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
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.statusBarsPadding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.outlined.Code
import androidx.compose.material.icons.outlined.Link
import androidx.compose.material.icons.outlined.Tune
import androidx.compose.material.icons.rounded.Add
import androidx.compose.material.icons.rounded.Check
import androidx.compose.material.icons.rounded.Close
import androidx.compose.material.icons.rounded.Power
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import io.concordsurge.shared.model.ProxyGroupItem
import io.concordsurge.shared.model.ProxyNodeItem
import io.concordsurge.ui.ConcordSheet
import io.concordsurge.ui.ListBottomPadding
import io.concordsurge.ui.MainUiState
import io.concordsurge.ui.SheetRow
import io.concordsurge.ui.SurgeCardSurface
import io.concordsurge.ui.SurgeChevron
import io.concordsurge.ui.SurgeCircleButton
import io.concordsurge.ui.SurgeIndentedDivider
import io.concordsurge.ui.SurgeInsetGroup
import io.concordsurge.ui.YamlErrorBanner
import io.concordsurge.ui.theme.SurgePalette

/**
 * Surge 6 for iOS "代理" configuration sheet/page (opened from Configure -> Outbound Mode -> 代理):
 * - Top bar: X on left, centered "代理", blue ✓ on right
 * - Hero card: blue plug squircle, "代理" title & subtitle, green "+" "添加代理…" & "导入分享链接…"
 * - Inset-grouped "代理" node list (clean 2-line rows: name + blue protocol & server + >)
 * - Inset-grouped "策略组" list (clean 2-line rows: group name + blue type & count + >)
 */
@Composable
fun ProxyConfigScreen(
    state: MainUiState,
    onBack: () -> Unit,
    onAddNodeManual: () -> Unit,
    onAddNodeYaml: () -> Unit,
    onImportLinks: () -> Unit,
    onEditNode: (String) -> Unit,
    onOpenProviders: () -> Unit,
    onOpenEditor: () -> Unit,
) {
    var addSheetOpen by remember { mutableStateOf(false) }
    val overview = state.proxyOverview
    val editable = overview.yamlParseError == null
    val protocolBlue = Color(0xFF2B7BFF)

    Scaffold(
        containerColor = MaterialTheme.colorScheme.background,
        contentColor = MaterialTheme.colorScheme.onBackground,
        topBar = {
            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .statusBarsPadding()
                    .padding(horizontal = 14.dp, vertical = 8.dp),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                SurgeCircleButton(Icons.Rounded.Close, "关闭", onBack)
                Text(
                    text = "代理",
                    style = MaterialTheme.typography.titleMedium,
                    fontWeight = FontWeight.SemiBold,
                    modifier = Modifier.weight(1f),
                    textAlign = androidx.compose.ui.text.style.TextAlign.Center,
                )
                SurgeCircleButton(Icons.Rounded.Check, "完成", onBack, isPrimary = true)
            }
        },
    ) { padding ->
        LazyColumn(
            modifier = Modifier.fillMaxSize().padding(padding),
            contentPadding = PaddingValues(start = 16.dp, end = 16.dp, top = 4.dp, bottom = ListBottomPadding),
            verticalArrangement = Arrangement.spacedBy(22.dp),
        ) {
            overview.yamlParseError?.let { error ->
                item(key = "yaml_error") {
                    YamlErrorBanner(error, onOpenEditor)
                }
            }

            // Hero card matching Surge 6 iOS (00:06)
            item(key = "hero") {
                SurgeCardSurface {
                    Column(modifier = Modifier.fillMaxWidth().padding(horizontal = 18.dp, vertical = 18.dp)) {
                        Box(
                            contentAlignment = Alignment.Center,
                            modifier = Modifier
                                .size(50.dp)
                                .clip(RoundedCornerShape(13.dp))
                                .background(
                                    Brush.linearGradient(listOf(Color(0xFF5B86FF), Color(0xFF3A52C8))),
                                ),
                        ) {
                            Icon(
                                Icons.Rounded.Power,
                                contentDescription = null,
                                tint = Color.White,
                                modifier = Modifier.size(30.dp),
                            )
                        }
                        Spacer(Modifier.height(14.dp))
                        Text(
                            text = "代理",
                            fontSize = 22.sp,
                            fontWeight = FontWeight.Bold,
                        )
                        Spacer(Modifier.height(4.dp))
                        Text(
                            text = "规则与全局模式可用于转发请求的代理服务器和策略组。",
                            style = MaterialTheme.typography.bodyMedium,
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                        )
                    }
                    SurgeIndentedDivider(start = 18.dp, end = 18.dp)
                    HeroActionRow(
                        label = "添加代理…",
                        enabled = editable,
                        onClick = { addSheetOpen = true },
                    )
                    SurgeIndentedDivider(start = 52.dp, end = 18.dp)
                    HeroActionRow(
                        label = "Providers 订阅集…",
                        enabled = true,
                        onClick = onOpenProviders,
                    )
                }
            }

            // Clean 2-line inset-grouped proxy nodes list (00:20 - 00:24)
            if (overview.nodes.isNotEmpty()) {
                item(key = "nodes") {
                    SurgeInsetGroup(title = "代理") {
                        overview.nodes.forEachIndexed { index, node ->
                            SurgeProxyNodeRow(
                                node = node,
                                protocolColor = protocolBlue,
                                onClick = if (node.editable) ({ onEditNode(node.name) }) else null,
                            )
                            if (index < overview.nodes.lastIndex) {
                                SurgeIndentedDivider(start = 16.dp, end = 16.dp)
                            }
                        }
                    }
                }
            }

            // Clean 2-line inset-grouped policy groups list (00:24 - 00:27)
            if (overview.groups.isNotEmpty()) {
                item(key = "groups") {
                    val groups = overview.groups.filterNot { it.hidden }
                    SurgeInsetGroup(title = "策略组") {
                        groups.forEachIndexed { index, group ->
                            SurgePolicyGroupListRow(
                                group = group,
                                typeColor = protocolBlue,
                                onClick = onOpenEditor,
                            )
                            if (index < groups.lastIndex) {
                                SurgeIndentedDivider(start = 16.dp, end = 16.dp)
                            }
                        }
                    }
                }
            }
        }
    }

    if (addSheetOpen) {
        ConcordSheet(title = "添加代理", onDismiss = { addSheetOpen = false }) {
            SheetRow(
                icon = Icons.Outlined.Tune,
                title = "手动填写",
                summary = "Snell、VLESS、Hysteria2、Trojan、SS、VMess、TUIC、WireGuard、HTTP、SOCKS5",
            ) {
                addSheetOpen = false
                onAddNodeManual()
            }
            SheetRow(
                icon = Icons.Outlined.Link,
                title = "从分享链接导入",
                summary = "粘贴一条或多条代理分享链接自动解析",
            ) {
                addSheetOpen = false
                onImportLinks()
            }
            SheetRow(
                icon = Icons.Outlined.Code,
                title = "粘贴节点 YAML",
                summary = "直接粘贴完整节点配置字段",
            ) {
                addSheetOpen = false
                onAddNodeYaml()
            }
        }
    }
}

@Composable
private fun HeroActionRow(label: String, enabled: Boolean, onClick: () -> Unit) {
    Row(
        modifier = Modifier
            .fillMaxWidth()
            .clickable(enabled = enabled, onClick = onClick)
            .padding(horizontal = 18.dp, vertical = 14.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Box(
            contentAlignment = Alignment.Center,
            modifier = Modifier
                .size(22.dp)
                .background(SurgePalette.green, CircleShape),
        ) {
            Icon(Icons.Rounded.Add, contentDescription = null, tint = Color.Black, modifier = Modifier.size(16.dp))
        }
        Spacer(Modifier.width(12.dp))
        Text(
            text = label,
            style = MaterialTheme.typography.bodyLarge,
            color = MaterialTheme.colorScheme.primary,
            fontWeight = FontWeight.Medium,
            modifier = Modifier.weight(1f),
        )
        SurgeChevron()
    }
}

@Composable
private fun SurgeProxyNodeRow(
    node: ProxyNodeItem,
    protocolColor: Color,
    onClick: (() -> Unit)?,
) {
    Row(
        modifier = Modifier
            .fillMaxWidth()
            .then(if (onClick != null) Modifier.clickable(onClick = onClick) else Modifier)
            .padding(horizontal = 16.dp, vertical = 11.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Column(Modifier.weight(1f)) {
            Text(
                text = node.name,
                style = MaterialTheme.typography.bodyLarge,
                fontWeight = FontWeight.Medium,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
            )
            Spacer(Modifier.height(2.dp))
            Row(verticalAlignment = Alignment.CenterVertically) {
                Text(
                    text = node.protocolBadge,
                    style = MaterialTheme.typography.labelMedium,
                    fontWeight = FontWeight.SemiBold,
                    color = protocolColor,
                    maxLines = 1,
                )
                if (node.server.isNotBlank()) {
                    Spacer(Modifier.width(6.dp))
                    Text(
                        text = node.server,
                        style = MaterialTheme.typography.labelMedium,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis,
                    )
                }
            }
        }
        if (onClick != null) {
            Spacer(Modifier.width(8.dp))
            SurgeChevron()
        }
    }
}

@Composable
private fun SurgePolicyGroupListRow(
    group: ProxyGroupItem,
    typeColor: Color,
    onClick: () -> Unit,
) {
    Row(
        modifier = Modifier
            .fillMaxWidth()
            .clickable(onClick = onClick)
            .padding(horizontal = 16.dp, vertical = 11.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Column(Modifier.weight(1f)) {
            Text(
                text = group.name,
                style = MaterialTheme.typography.bodyLarge,
                fontWeight = FontWeight.Medium,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
            )
            Spacer(Modifier.height(2.dp))
            Row(verticalAlignment = Alignment.CenterVertically) {
                Text(
                    text = "${groupTypeLabel(group.type)}策略组",
                    style = MaterialTheme.typography.labelMedium,
                    fontWeight = FontWeight.SemiBold,
                    color = typeColor,
                    maxLines = 1,
                )
                Spacer(Modifier.width(6.dp))
                Text(
                    text = "${group.all.size} 个策略",
                    style = MaterialTheme.typography.labelMedium,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                    maxLines = 1,
                )
            }
        }
        Spacer(Modifier.width(8.dp))
        SurgeChevron()
    }
}
