package io.concordsurge.ui

import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.layout.Arrangement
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
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.Card
import androidx.compose.material3.CardDefaults
import androidx.compose.material3.FilterChip
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import io.concordsurge.shared.model.DnsRecord
import io.concordsurge.shared.model.RequestRecord

@Composable
fun RequestsPreviewScreen(
    state: MainUiState,
    onFilterChange: (String, Boolean) -> Unit,
    onClearHistory: () -> Unit,
) {
    Column(
        modifier = Modifier
            .fillMaxSize()
            .padding(horizontal = 16.dp, vertical = 12.dp),
    ) {
        Row(
            modifier = Modifier.fillMaxWidth(),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(8.dp),
        ) {
            OutlinedTextField(
                value = state.requestQuery,
                onValueChange = { onFilterChange(it, state.requestActiveOnly) },
                placeholder = { Text("过滤域名 / 规则 / 包名 / 节点") },
                singleLine = true,
                modifier = Modifier.weight(1f),
            )
            TextButton(onClick = onClearHistory) {
                Text("清空")
            }
        }
        Spacer(Modifier.height(8.dp))
        Row(
            modifier = Modifier.fillMaxWidth(),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.SpaceBetween,
        ) {
            FilterChip(
                selected = state.requestActiveOnly,
                onClick = { onFilterChange(state.requestQuery, !state.requestActiveOnly) },
                label = { Text("仅活跃 (${state.requestsPage.activeCount})") },
            )
            Text(
                text = "共 ${state.requestsPage.totalCount} 条 (Ring Buffer 上限 2000)",
                style = MaterialTheme.typography.labelSmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
            )
        }
        Spacer(Modifier.height(8.dp))

        if (state.requestsPage.items.isEmpty()) {
            EmptyPlaceholder(
                title = "暂无网络请求记录",
                subtitle = "启动 VPN 后，:core 进程会常驻采集 connection.watch 活跃连接与历史请求。",
            )
        } else {
            LazyColumn(
                verticalArrangement = Arrangement.spacedBy(8.dp),
                contentPadding = PaddingValues(bottom = 16.dp),
            ) {
                items(state.requestsPage.items, key = { it.id }) { item ->
                    RequestRowCard(item)
                }
            }
        }
    }
}

@Composable
private fun RequestRowCard(item: RequestRecord) {
    Card(
        shape = RoundedCornerShape(12.dp),
        colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surfaceContainer),
        border = BorderStroke(1.dp, MaterialTheme.colorScheme.outline.copy(alpha = 0.3f)),
    ) {
        Column(modifier = Modifier.padding(12.dp)) {
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.SpaceBetween,
                verticalAlignment = Alignment.CenterVertically,
            ) {
                Text(
                    text = "${item.displayHost}:${item.destinationPort}",
                    style = MaterialTheme.typography.bodyMedium,
                    fontWeight = FontWeight.Medium,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                    modifier = Modifier.weight(1f),
                )
                val badgeText = when {
                    item.active -> "ACTIVE"
                    item.failure != null -> "FAILED"
                    else -> item.end?.reason?.uppercase() ?: "CLOSED"
                }
                val badgeColor = when {
                    item.active -> MaterialTheme.colorScheme.secondary
                    item.failure != null -> MaterialTheme.colorScheme.error
                    else -> MaterialTheme.colorScheme.onSurfaceVariant
                }
                Surface(
                    shape = RoundedCornerShape(6.dp),
                    color = badgeColor.copy(alpha = 0.16f),
                ) {
                    Text(
                        text = badgeText,
                        style = MaterialTheme.typography.labelSmall,
                        color = badgeColor,
                        modifier = Modifier.padding(horizontal = 6.dp, vertical = 2.dp),
                    )
                }
            }
            Spacer(Modifier.height(4.dp))
            Text(
                text = listOfNotNull(
                    item.network.uppercase(),
                    item.process?.takeIf { it.isNotBlank() },
                    item.rule.takeIf { it.isNotBlank() }?.let { r ->
                        if (item.rulePayload.isNotBlank()) "$r(${item.rulePayload})" else r
                    },
                    item.chains.asReversed().joinToString(" → ").takeIf { it.isNotBlank() },
                ).joinToString(" · "),
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
                maxLines = 2,
                overflow = TextOverflow.Ellipsis,
            )
            Spacer(Modifier.height(4.dp))
            Text(
                text = "↑ ${Formatters.formatBytes(item.upload)}  ↓ ${Formatters.formatBytes(item.download)}",
                style = MaterialTheme.typography.labelSmall,
                fontFamily = FontFamily.Monospace,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
            )
        }
    }
}

@Composable
fun DnsPreviewScreen(
    state: MainUiState,
    onFilterChange: (String) -> Unit,
    onClearHistory: () -> Unit,
) {
    Column(
        modifier = Modifier
            .fillMaxSize()
            .padding(horizontal = 16.dp, vertical = 12.dp),
    ) {
        Row(
            modifier = Modifier.fillMaxWidth(),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(8.dp),
        ) {
            OutlinedTextField(
                value = state.dnsQuery,
                onValueChange = onFilterChange,
                placeholder = { Text("过滤域名 / 上游 DNS / 应答 IP") },
                singleLine = true,
                modifier = Modifier.weight(1f),
            )
            TextButton(onClick = onClearHistory) {
                Text("清空")
            }
        }
        Spacer(Modifier.height(8.dp))
        Text(
            text = "共 ${state.dnsPage.totalCount} 条 DNS 记录（注：Fake-IP 与本地 hosts 不经上游解析）",
            style = MaterialTheme.typography.labelSmall,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
        )
        Spacer(Modifier.height(8.dp))
        if (state.dnsPage.items.isEmpty()) {
            EmptyPlaceholder(
                title = "暂无 DNS 查询记录",
                subtitle = "内核触发真实上游 DNS 或缓存查询后将实时记录于此。",
            )
        } else {
            LazyColumn(
                verticalArrangement = Arrangement.spacedBy(8.dp),
                contentPadding = PaddingValues(bottom = 16.dp),
            ) {
                items(state.dnsPage.items, key = { "${it.id}-${it.timeMs}-${it.domain}" }) { rec ->
                    DnsRowCard(rec)
                }
            }
        }
    }
}

@Composable
private fun DnsRowCard(rec: DnsRecord) {
    Card(
        shape = RoundedCornerShape(12.dp),
        colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surfaceContainer),
        border = BorderStroke(1.dp, MaterialTheme.colorScheme.outline.copy(alpha = 0.3f)),
    ) {
        Column(modifier = Modifier.padding(12.dp)) {
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.SpaceBetween,
            ) {
                Text(
                    text = "${rec.domain} [${rec.qtype}]",
                    style = MaterialTheme.typography.bodyMedium,
                    fontWeight = FontWeight.Medium,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                    modifier = Modifier.weight(1f),
                )
                Text(
                    text = "${rec.delayMs} ms" + if (rec.cached) " · CACHE" else "",
                    style = MaterialTheme.typography.labelSmall,
                    fontFamily = FontFamily.Monospace,
                    color = MaterialTheme.colorScheme.primary,
                )
            }
            Spacer(Modifier.height(4.dp))
            Text(
                text = rec.error.ifBlank {
                    rec.answers.joinToString(", ").ifBlank { rec.rcode.ifBlank { "NOANSWER" } }
                },
                style = MaterialTheme.typography.bodySmall,
                fontFamily = FontFamily.Monospace,
                color = if (rec.error.isNotBlank()) MaterialTheme.colorScheme.error else MaterialTheme.colorScheme.onSurfaceVariant,
                maxLines = 2,
                overflow = TextOverflow.Ellipsis,
            )
            if (rec.upstream.isNotBlank()) {
                Spacer(Modifier.height(2.dp))
                Text(
                    text = "${rec.initiator} → ${rec.upstream}",
                    style = MaterialTheme.typography.labelSmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
            }
        }
    }
}

@OptIn(ExperimentalLayoutApi::class)
@Composable
fun ProxiesPreviewScreen(
    state: MainUiState,
    onSelectProxy: (groupName: String, proxyName: String) -> Unit,
) {
    if (state.proxyGroups.isEmpty()) {
        EmptyPlaceholder(
            title = "暂无策略组",
            subtitle = "导入包含 proxy-groups 的 Clash YAML 后，可在此实时切换节点并接入阶段 3 测速与节点编辑器。",
        )
        return
    }
    LazyColumn(
        modifier = Modifier.fillMaxSize(),
        contentPadding = PaddingValues(16.dp),
        verticalArrangement = Arrangement.spacedBy(12.dp),
    ) {
        items(state.proxyGroups, key = { it.name }) { group ->
            Card(
                shape = RoundedCornerShape(14.dp),
                colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surfaceContainer),
                border = BorderStroke(1.dp, MaterialTheme.colorScheme.outline.copy(alpha = 0.35f)),
            ) {
                Column(modifier = Modifier.padding(14.dp)) {
                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        horizontalArrangement = Arrangement.SpaceBetween,
                    ) {
                        Text(
                            text = group.name,
                            style = MaterialTheme.typography.titleSmall,
                            fontWeight = FontWeight.SemiBold,
                        )
                        Text(
                            text = "${group.type} · ${group.now}",
                            style = MaterialTheme.typography.labelSmall,
                            color = MaterialTheme.colorScheme.primary,
                        )
                    }
                    Spacer(Modifier.height(8.dp))
                    FlowRow(
                        horizontalArrangement = Arrangement.spacedBy(8.dp),
                        verticalArrangement = Arrangement.spacedBy(6.dp),
                    ) {
                        group.all.forEach { proxyName ->
                            FilterChip(
                                selected = proxyName == group.now,
                                onClick = { onSelectProxy(group.name, proxyName) },
                                label = { Text(proxyName, maxLines = 1, overflow = TextOverflow.Ellipsis) },
                            )
                        }
                    }
                }
            }
        }
    }
}

@Composable
fun MorePreviewScreen(
    state: MainUiState,
    onReleaseMemory: () -> Unit,
) {
    LazyColumn(
        modifier = Modifier.fillMaxSize(),
        contentPadding = PaddingValues(16.dp),
        verticalArrangement = Arrangement.spacedBy(12.dp),
    ) {
        item {
            Card(
                shape = RoundedCornerShape(14.dp),
                colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surfaceContainer),
                border = BorderStroke(1.dp, MaterialTheme.colorScheme.outline.copy(alpha = 0.35f)),
            ) {
                Column(modifier = Modifier.padding(16.dp)) {
                    Text("MITM CA 证书（阶段 2/3 深度管理入口）", style = MaterialTheme.typography.titleSmall, fontWeight = FontWeight.SemiBold)
                    Spacer(Modifier.height(6.dp))
                    Text(
                        text = state.mitmCaSubject?.let { "当前 CA：$it\n指纹：${state.mitmCaFingerprint.orEmpty()}" }
                            ?: "尚未生成 MITM 根证书（阶段 2 将提供一键生成、导出安装与信任检测）。",
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                }
            }
        }
        item {
            Card(
                shape = RoundedCornerShape(14.dp),
                colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surfaceContainer),
                border = BorderStroke(1.dp, MaterialTheme.colorScheme.outline.copy(alpha = 0.35f)),
            ) {
                Column(modifier = Modifier.padding(16.dp)) {
                    Text("关于 Concord Surge", style = MaterialTheme.typography.titleSmall, fontWeight = FontWeight.SemiBold)
                    Spacer(Modifier.height(6.dp))
                    Text(
                        text = "纯原生 Kotlin + Jetpack Compose + 双进程 :core 隔离架构，底层采用 Concord Rust 内核（GPL-3.0-or-later）。",
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                    Spacer(Modifier.height(8.dp))
                    TextButton(onClick = onReleaseMemory) {
                        Text("立即触发 :core 内存回收 (core.releaseMemory)")
                    }
                }
            }
        }
    }
}

@Composable
private fun EmptyPlaceholder(title: String, subtitle: String) {
    Column(
        modifier = Modifier
            .fillMaxSize()
            .padding(32.dp),
        horizontalAlignment = Alignment.CenterHorizontally,
        verticalArrangement = Arrangement.Center,
    ) {
        Text(
            text = title,
            style = MaterialTheme.typography.titleMedium,
            fontWeight = FontWeight.SemiBold,
        )
        Spacer(Modifier.height(6.dp))
        Text(
            text = subtitle,
            style = MaterialTheme.typography.bodySmall,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
        )
    }
}
