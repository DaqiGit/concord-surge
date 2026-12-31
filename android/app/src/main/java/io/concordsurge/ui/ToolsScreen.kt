package io.concordsurge.ui

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.outlined.Apps
import androidx.compose.material.icons.outlined.CloudSync
import androidx.compose.material.icons.outlined.Dns
import androidx.compose.material.icons.outlined.EditNote
import androidx.compose.material.icons.outlined.Extension
import androidx.compose.material.icons.outlined.FolderCopy
import androidx.compose.material.icons.outlined.Hub
import androidx.compose.material.icons.outlined.MonitorHeart
import androidx.compose.material.icons.outlined.PushPin
import androidx.compose.material.icons.outlined.QueryStats
import androidx.compose.material.icons.outlined.SwapVert
import androidx.compose.material.icons.outlined.Terminal
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import io.concordsurge.shared.model.PerAppConfig
import io.concordsurge.shared.model.PerAppMode
import io.concordsurge.shared.model.PolicyStatsSnapshot
import io.concordsurge.shared.model.TailscaleState
import androidx.compose.runtime.remember
import io.concordsurge.ui.stats.StormRuleMatcher
import io.concordsurge.ui.stats.formatCompactCount
import io.concordsurge.ui.theme.LockSlash
import kotlinx.coroutines.flow.StateFlow

@Composable
fun ToolsScreen(
    state: MainUiState,
    policyStats: StateFlow<PolicyStatsSnapshot>,
    onOpenRequests: () -> Unit,
    onOpenPolicyStats: () -> Unit,
    onOpenDns: () -> Unit,
    onOpenDnsProbe: () -> Unit,
    onOpenTailscale: () -> Unit,
    onOpenLogs: () -> Unit,
    onOpenMitmManager: () -> Unit,
    onOpenModulesManager: () -> Unit,
    onOpenProfilesManager: () -> Unit,
    onOpenRulesManager: () -> Unit,
    onOpenProviders: () -> Unit,
    onOpenPerAppProxy: () -> Unit,
    onOpenEditor: () -> Unit,
) {
    val stats by policyStats.collectAsStateWithLifecycle()
    val perApp = state.settings?.settings?.perApp ?: io.concordsurge.shared.model.PerAppConfig()
    val stormMatcher = remember(state.rulesOverview.yamlRules, state.rulesOverview.temporaryRules, perApp) {
        StormRuleMatcher.from(state.rulesOverview, perApp)
    }
    val hasActiveStorm = remember(stats.storms, stormMatcher) {
        stormMatcher.hasVisibleActiveRejectStorm(stats)
    }
    LazyColumn(
        modifier = Modifier.fillMaxSize(),
        contentPadding = PaddingValues(bottom = ListBottomPadding),
        verticalArrangement = Arrangement.spacedBy(24.dp),
    ) {
        item {
            SurgeLargeHeader(AppTab.TOOLS.label)
            SurgeInsetGroup(title = "当前状态", modifier = Modifier.padding(horizontal = 16.dp)) {
                SurgeGroupedRow(
                    title = "最近请求",
                    icon = Icons.Outlined.SwapVert,
                    onClick = onOpenRequests,
                )
                SurgeGroupedRow(
                    title = "策略使用统计",
                    icon = Icons.Outlined.QueryStats,
                    value = when {
                        hasActiveStorm -> "风暴 ${stats.rejectRecentMinute}/分"
                        stats.rejectHits > 0L -> "拒绝 ${formatCompactCount(stats.rejectHits)}"
                        stats.totalHits > 0L -> "${formatCompactCount(stats.totalHits)} 次"
                        else -> ""
                    },
                    onClick = onOpenPolicyStats,
                )
                SurgeGroupedRow(
                    title = "DNS 设置与查询",
                    icon = Icons.Outlined.Dns,
                    onClick = onOpenDns,
                )
                SurgeGroupedRow(
                    title = "Tailscale",
                    icon = Icons.Outlined.Hub,
                    value = tailscaleBadge(state),
                    onClick = onOpenTailscale,
                )
                SurgeGroupedRow(
                    title = "实时探测",
                    icon = Icons.Outlined.MonitorHeart,
                    onClick = onOpenDnsProbe,
                )
                SurgeGroupedRow(
                    title = "核心日志",
                    icon = Icons.Outlined.Terminal,
                    onClick = onOpenLogs,
                )
                SurgeGroupedRow(
                    title = "MITM 抓包与 CA",
                    icon = LockSlash,
                    value = when {
                        state.status.mitmCapture -> "正在抓包"
                        !state.mitmTrust.caExists -> "证书未生成"
                        state.mitmTrust.trusted -> "证书已信任"
                        else -> "证书未信任"
                    },
                    divider = false,
                    onClick = onOpenMitmManager,
                )
            }
        }
        item {
            SurgeInsetGroup(title = "配置与管理", modifier = Modifier.padding(horizontal = 16.dp)) {
                SurgeGroupedRow(
                    title = "配置与订阅",
                    icon = Icons.Outlined.FolderCopy,
                    value = state.status.profileName,
                    onClick = onOpenProfilesManager,
                )
                SurgeGroupedRow(
                    title = "模块管理",
                    icon = Icons.Outlined.Extension,
                    value = state.mitmModules.modules.size.takeIf { it > 0 }?.let { "$it 个" }.orEmpty(),
                    onClick = onOpenModulesManager,
                )
                SurgeGroupedRow(
                    title = "规则管理",
                    icon = Icons.Outlined.PushPin,
                    value = if (state.rulesOverview.yamlParseError != null) {
                        "无法读取"
                    } else {
                        "${state.rulesOverview.yamlRules.size} 条"
                    },
                    onClick = onOpenRulesManager,
                )
                SurgeGroupedRow(
                    title = "Providers 订阅集",
                    icon = Icons.Outlined.CloudSync,
                    onClick = onOpenProviders,
                )
                SurgeGroupedRow(
                    title = "分应用代理",
                    icon = Icons.Outlined.Apps,
                    value = perAppLabel(state.settings?.settings?.perApp),
                    onClick = onOpenPerAppProxy,
                )
                SurgeGroupedRow(
                    title = "全屏 YAML 编辑",
                    icon = Icons.Outlined.EditNote,
                    divider = false,
                    onClick = onOpenEditor,
                )
            }
        }
    }
}

internal fun perAppLabel(config: PerAppConfig?): String = when (config?.mode) {
    null -> ""
    PerAppMode.ALL -> config.mode.label
    else -> "${config.mode.label} ${config.packages.size} 个"
}

internal fun tailscaleBadge(state: MainUiState): String {
    val ov = state.tailscaleOverview ?: return ""
    if (!ov.config.enable) return "未开启"
    return when (ov.status.state) {
        TailscaleState.RUNNING -> ov.status.ipv4 ?: "已连接"
        else -> ov.status.state.label
    }
}
