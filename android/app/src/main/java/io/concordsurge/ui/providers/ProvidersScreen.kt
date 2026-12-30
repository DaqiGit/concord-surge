package io.concordsurge.ui.providers

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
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
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.rounded.Rule
import androidx.compose.material.icons.outlined.CloudOff
import androidx.compose.material.icons.outlined.CloudQueue
import androidx.compose.material.icons.outlined.MonitorHeart
import androidx.compose.material.icons.outlined.Refresh
import androidx.compose.material.icons.rounded.Cloud
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import io.concordsurge.shared.model.ProviderItem
import io.concordsurge.shared.model.ProviderListResult
import io.concordsurge.shared.model.ProviderType
import io.concordsurge.ui.ALL_PROVIDERS
import io.concordsurge.ui.EmptyState
import io.concordsurge.ui.Formatters
import io.concordsurge.ui.ListBottomPadding
import io.concordsurge.ui.MiniTag
import io.concordsurge.ui.SubscriptionUsageView
import io.concordsurge.ui.SurgeCircleActionButton
import io.concordsurge.ui.SurgeIndentedDivider
import io.concordsurge.ui.theme.SurgeIcon
import io.concordsurge.ui.SurgePillButton
import io.concordsurge.ui.SurgeRowBadgeIcon
import io.concordsurge.ui.SurgeSecondaryPage
import io.concordsurge.ui.SurgeSectionLabel
import io.concordsurge.ui.SurgeTints
import io.concordsurge.ui.surgeGroupedRow

@Composable
fun ProvidersScreen(
    result: ProviderListResult?,
    busyWith: String?,
    onBack: () -> Unit,
    onUpdate: (String) -> Unit,
    onUpdateAll: () -> Unit,
    onHealthCheck: (String) -> Unit,
) {
    val providers = result?.providers.orEmpty()
    SurgeSecondaryPage(
        title = "Providers 订阅集",
        subtitle = if (providers.isNotEmpty()) "共 ${providers.size} 个订阅集" else null,
        onBack = onBack,
        actions = {
            if (providers.isNotEmpty()) {
                SurgePillButton(
                    text = if (busyWith == ALL_PROVIDERS) "更新中…" else "全部更新",
                    filled = true,
                    onClick = onUpdateAll,
                    enabled = busyWith == null,
                )
            }
        },
    ) { padding ->
        Column(modifier = Modifier.fillMaxSize().padding(padding)) {
            if (busyWith != null) LinearProgressIndicator(modifier = Modifier.fillMaxWidth())
            when {
                result == null -> EmptyState("正在读取 Provider", loading = true)

                result.error != null -> EmptyState("读取失败", result.error.orEmpty(), icon = Icons.Outlined.CloudOff)

                providers.isEmpty() -> EmptyState(
                    title = "当前配置没有 Provider",
                    summary = "配置里的 proxy-providers（代理集）和 rule-providers（规则集）会列在这里，可以单独更新",
                    icon = Icons.Outlined.CloudQueue,
                )

                else -> LazyColumn(
                    contentPadding = PaddingValues(start = 16.dp, end = 16.dp, top = 8.dp, bottom = ListBottomPadding),
                ) {
                    ProviderType.entries.forEach { type ->
                        val ofType = providers.filter { it.type == type }
                        if (ofType.isEmpty()) return@forEach
                        item(key = "title:$type") {
                            val unit = if (type == ProviderType.RULE) "条规则" else "个节点"
                            SurgeSectionLabel(
                                text = "${type.label} ${ofType.size} · 共 ${ofType.sumOf { it.count }} $unit",
                                modifier = Modifier.padding(top = 14.dp),
                            )
                        }
                        itemsIndexed(ofType, key = { _, it -> "${it.type}:${it.name}" }) { index, provider ->
                            Column(Modifier.surgeGroupedRow(index, ofType.size)) {
                                ProviderRow(provider, busyWith, onUpdate, onHealthCheck)
                                if (index < ofType.lastIndex) SurgeIndentedDivider(start = SurgeIcon.containerIndent)
                            }
                        }
                    }
                }
            }
        }
    }
}

@Composable
private fun ProviderRow(
    provider: ProviderItem,
    busyWith: String?,
    onUpdate: (String) -> Unit,
    onHealthCheck: (String) -> Unit,
) {
    val idle = busyWith == null
    val rules = provider.type == ProviderType.RULE
    Row(
        modifier = Modifier.fillMaxWidth().padding(start = 16.dp, end = 10.dp, top = 12.dp, bottom = 12.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        SurgeRowBadgeIcon(
            icon = if (rules) Icons.AutoMirrored.Rounded.Rule else Icons.Rounded.Cloud,
            modifier = Modifier.align(Alignment.Top),
        )
        Spacer(Modifier.width(12.dp))
        Column(modifier = Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(5.dp)) {
            Text(
                text = provider.name,
                style = MaterialTheme.typography.titleSmall,
                fontWeight = FontWeight.SemiBold,
                maxLines = 2,
                overflow = TextOverflow.Ellipsis,
            )
            Row(horizontalArrangement = Arrangement.spacedBy(5.dp)) {
                MiniTag(
                    text = "${provider.count} ${if (rules) "条规则" else "个节点"}",
                    color = if (provider.count == 0) MaterialTheme.colorScheme.tertiary else MaterialTheme.colorScheme.primary,
                )
                listOf(provider.vehicleType, provider.behavior, provider.format).filter { it.isNotBlank() }.forEach {
                    MiniTag(it, MaterialTheme.colorScheme.onSurfaceVariant)
                }
            }
            provider.subscription?.let { SubscriptionUsageView(it) }
            Text(
                text = provider.updatedAtMs?.let { "更新于 ${Formatters.formatDateTime(it)}" } ?: "尚未加载",
                style = MaterialTheme.typography.labelSmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
            )
        }
        if (busyWith == provider.name) {
            Box(Modifier.size(48.dp), contentAlignment = Alignment.Center) {
                CircularProgressIndicator(modifier = Modifier.size(20.dp), strokeWidth = 2.dp)
            }
        } else {
            if (!rules) {
                SurgeCircleActionButton(Icons.Outlined.MonitorHeart, "健康检查", { onHealthCheck(provider.name) }, enabled = idle)
            }
            SurgeCircleActionButton(Icons.Outlined.Refresh, "更新", { onUpdate(provider.name) }, enabled = idle)
        }
    }
}
