package io.concordsurge.ui

import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.outlined.Rule
import androidx.compose.material.icons.outlined.Apps
import androidx.compose.material.icons.outlined.ChevronRight
import androidx.compose.material.icons.outlined.CloudSync
import androidx.compose.material.icons.outlined.FolderCopy
import androidx.compose.material.icons.outlined.Security
import androidx.compose.material.icons.outlined.Settings
import androidx.compose.material.icons.outlined.Terminal
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import io.concordsurge.shared.model.PerAppMode

@Composable
fun MoreScreen(
    state: MainUiState,
    onOpenProfilesManager: () -> Unit,
    onOpenRulesManager: () -> Unit,
    onOpenProviders: () -> Unit,
    onOpenMitmManager: () -> Unit,
    onOpenPerAppProxy: () -> Unit,
    onOpenLogs: () -> Unit,
    onOpenSettings: () -> Unit,
) {
    val settings = state.settings?.settings
    val perApp = settings?.perApp
    LazyColumn(
        modifier = Modifier.fillMaxSize(),
        contentPadding = PaddingValues(16.dp),
        verticalArrangement = Arrangement.spacedBy(20.dp),
    ) {
        item {
            SectionCard(title = "配置") {
                MenuRow(
                    icon = Icons.Outlined.FolderCopy,
                    title = "配置与订阅",
                    summary = state.status.profileName,
                    value = if (state.profiles.isEmpty()) "" else "${state.profiles.size} 份",
                    onClick = onOpenProfilesManager,
                )
                MenuDivider()
                MenuRow(
                    icon = Icons.AutoMirrored.Outlined.Rule,
                    title = "规则管理",
                    summary = "调整分流规则和顺序",
                    value = if (state.rulesOverview.yamlParseError != null) "无法读取" else "${state.rulesOverview.yamlRules.size} 条",
                    onClick = onOpenRulesManager,
                )
                MenuDivider()
                MenuRow(
                    icon = Icons.Outlined.CloudSync,
                    title = "Provider 资源",
                    summary = "更新节点和规则集，检查节点健康",
                    onClick = onOpenProviders,
                )
                MenuDivider()
                MenuRow(
                    icon = Icons.Outlined.Apps,
                    title = "分应用代理",
                    summary = "选择哪些应用经过 VPN",
                    value = when (perApp?.mode) {
                        null -> ""
                        PerAppMode.ALL -> perApp.mode.label
                        else -> "${perApp.mode.label} ${perApp.packages.size} 个"
                    },
                    onClick = onOpenPerAppProxy,
                )
            }
        }
        item {
            SectionCard(title = "诊断") {
                MenuRow(
                    icon = Icons.Outlined.Security,
                    title = "MITM 抓包与 CA",
                    summary = if (state.status.mitmCapture) "正在抓包" else "抓包已关闭",
                    value = when {
                        !state.mitmTrust.caExists -> "证书未生成"
                        state.mitmTrust.trusted -> "证书已信任"
                        else -> "证书未信任"
                    },
                    onClick = onOpenMitmManager,
                )
                MenuDivider()
                MenuRow(
                    icon = Icons.Outlined.Terminal,
                    title = "核心日志",
                    summary = "实时查看、筛选和复制",
                    onClick = onOpenLogs,
                )
            }
        }
        item {
            SectionCard(title = "应用") {
                MenuRow(
                    icon = Icons.Outlined.Settings,
                    title = "系统设置",
                    summary = "内存、DNS、IPv6、历史记录与关于",
                    value = settings?.memoryBudget?.label.orEmpty(),
                    onClick = onOpenSettings,
                )
            }
        }
    }
}

@Composable
private fun MenuDivider() = HorizontalDivider(
    modifier = Modifier.padding(start = 52.dp),
    color = MaterialTheme.colorScheme.outline.copy(alpha = 0.35f),
)

@Composable
private fun MenuRow(
    icon: ImageVector,
    title: String,
    summary: String,
    value: String = "",
    onClick: () -> Unit,
) {
    Row(
        modifier = Modifier
            .fillMaxWidth()
            .clickable(onClick = onClick)
            .padding(horizontal = 16.dp, vertical = 14.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Icon(icon, null, tint = MaterialTheme.colorScheme.primary, modifier = Modifier.size(22.dp))
        Spacer(Modifier.width(14.dp))
        Column(modifier = Modifier.weight(1f)) {
            Text(title, style = MaterialTheme.typography.bodyLarge)
            Text(
                text = summary,
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
            )
        }
        Spacer(Modifier.width(8.dp))
        Text(
            text = value,
            style = MaterialTheme.typography.bodySmall,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
        )
        Icon(Icons.Outlined.ChevronRight, null, tint = MaterialTheme.colorScheme.onSurfaceVariant)
    }
}
