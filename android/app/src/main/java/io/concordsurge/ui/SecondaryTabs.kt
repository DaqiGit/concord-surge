package io.concordsurge.ui

import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.outlined.ChevronRight
import androidx.compose.material.icons.outlined.FolderCopy
import androidx.compose.material.icons.outlined.Rule
import androidx.compose.material.icons.outlined.Security
import androidx.compose.material.icons.outlined.Settings
import androidx.compose.material.icons.outlined.Terminal
import androidx.compose.material3.Card
import androidx.compose.material3.CardDefaults
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import io.concordsurge.ui.requests.MiniTag

@Composable
fun MorePreviewScreen(
    state: MainUiState,
    onOpenProfilesManager: () -> Unit,
    onOpenRulesManager: () -> Unit,
    onOpenMitmManager: () -> Unit,
    onReleaseMemory: () -> Unit,
    onShowPlaceholder: (String) -> Unit,
) {
    val trust = state.mitmTrust
    LazyColumn(
        modifier = Modifier.fillMaxSize(),
        contentPadding = PaddingValues(16.dp),
        verticalArrangement = Arrangement.spacedBy(10.dp),
    ) {
        item {
            MoreMenuCard(
                icon = Icons.Outlined.FolderCopy,
                title = "配置与订阅管理",
                subtitle = "当前：${state.status.profileName} · 共 ${state.profiles.size.coerceAtLeast(1)} 份配置（支持远程订阅/空白模板）",
                badgeText = "${state.profiles.size.coerceAtLeast(1)} 份",
                badgeColor = MaterialTheme.colorScheme.primary,
                onClick = onOpenProfilesManager,
            )
        }
        item {
            MoreMenuCard(
                icon = Icons.Outlined.Rule,
                title = "规则管理",
                subtitle = "查看生效规则（rule.list）并编辑、增删与调整 YAML 分流规则顺序",
                badgeText = "${state.rulesOverview.yamlRules.size} 条",
                badgeColor = MaterialTheme.colorScheme.secondary,
                onClick = onOpenRulesManager,
            )
        }
        item {
            MoreMenuCard(
                icon = Icons.Outlined.Security,
                title = "MITM 抓包与 CA 证书管理",
                subtitle = trust.subject?.let { "$it · 抓包 ${if (state.status.mitmCapture) "开启" else "关闭"}" }
                    ?: "生成/导出根证书、配置 MITM Hostname、搜索全局 HTTP 抓包",
                badgeText = when {
                    !trust.caExists -> "未生成"
                    trust.trusted -> "已信任"
                    else -> "未信任"
                },
                badgeColor = if (trust.trusted) MaterialTheme.colorScheme.secondary else MaterialTheme.colorScheme.tertiary,
                onClick = onOpenMitmManager,
            )
        }
        item {
            MoreMenuCard(
                icon = Icons.Outlined.Settings,
                title = "系统设置与分应用代理",
                subtitle = "分应用白/黑名单、TUN 参数与内存告警策略（阶段 4 接入）",
                badgeText = "阶段 4",
                badgeColor = MaterialTheme.colorScheme.onSurfaceVariant,
                onClick = { onShowPlaceholder("系统设置与分应用代理将在阶段 4 完整开放") },
            )
        }
        item {
            MoreMenuCard(
                icon = Icons.Outlined.Terminal,
                title = "内核运行日志",
                subtitle = "实时查看 Concord Rust 内核日志流（阶段 4 接入）",
                badgeText = "阶段 4",
                badgeColor = MaterialTheme.colorScheme.onSurfaceVariant,
                onClick = { onShowPlaceholder("内核运行日志查看器将在阶段 4 开放") },
            )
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
private fun MoreMenuCard(
    icon: ImageVector,
    title: String,
    subtitle: String,
    badgeText: String,
    badgeColor: androidx.compose.ui.graphics.Color,
    onClick: () -> Unit,
) {
    Card(
        shape = RoundedCornerShape(14.dp),
        colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surfaceContainer),
        border = BorderStroke(1.dp, MaterialTheme.colorScheme.outline.copy(alpha = 0.35f)),
        modifier = Modifier.clickable(onClick = onClick),
    ) {
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .padding(16.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            Icon(icon, null, tint = MaterialTheme.colorScheme.primary)
            Spacer(Modifier.width(12.dp))
            Column(modifier = Modifier.weight(1f)) {
                Row(verticalAlignment = Alignment.CenterVertically) {
                    Text(
                        text = title,
                        style = MaterialTheme.typography.titleSmall,
                        fontWeight = FontWeight.SemiBold,
                    )
                    Spacer(Modifier.width(8.dp))
                    MiniTag(text = badgeText, color = badgeColor)
                }
                Spacer(Modifier.height(4.dp))
                Text(
                    text = subtitle,
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                    maxLines = 2,
                    overflow = TextOverflow.Ellipsis,
                )
            }
            Icon(Icons.Outlined.ChevronRight, null, tint = MaterialTheme.colorScheme.onSurfaceVariant)
        }
    }
}
