package io.concordsurge.ui.providers

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.outlined.CloudOff
import androidx.compose.material.icons.outlined.CloudQueue
import androidx.compose.material.icons.outlined.MonitorHeart
import androidx.compose.material.icons.outlined.Refresh
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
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
import io.concordsurge.ui.ConcordCard
import io.concordsurge.ui.DetailTopBar
import io.concordsurge.ui.EmptyState
import io.concordsurge.ui.Formatters
import io.concordsurge.ui.ListBottomPadding
import io.concordsurge.ui.MiniTag
import io.concordsurge.ui.SectionTitle
import io.concordsurge.ui.SubscriptionUsageView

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
    Scaffold(
        topBar = {
            DetailTopBar(title = "Providers / 订阅集", onBack = onBack) {
                if (providers.isNotEmpty()) {
                    TextButton(onClick = onUpdateAll, enabled = busyWith == null) {
                        Text(if (busyWith == ALL_PROVIDERS) "更新中…" else "全部更新")
                    }
                }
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
                    verticalArrangement = Arrangement.spacedBy(8.dp),
                ) {
                    ProviderType.entries.forEach { type ->
                        val ofType = providers.filter { it.type == type }
                        if (ofType.isEmpty()) return@forEach
                        item(key = "title:$type") {
                            val unit = if (type == ProviderType.RULE) "条规则" else "个节点"
                            SectionTitle(
                                text = "${type.label} ${ofType.size} · 共 ${ofType.sumOf { it.count }} $unit",
                                modifier = Modifier.padding(top = 8.dp),
                            )
                        }
                        items(ofType, key = { "${it.type}:${it.name}" }) { provider ->
                            ProviderCard(provider, busyWith, onUpdate, onHealthCheck)
                        }
                    }
                }
            }
        }
    }
}

@Composable
private fun ProviderCard(
    provider: ProviderItem,
    busyWith: String?,
    onUpdate: (String) -> Unit,
    onHealthCheck: (String) -> Unit,
) {
    val idle = busyWith == null
    val rules = provider.type == ProviderType.RULE
    ConcordCard {
        Row(
            modifier = Modifier.fillMaxWidth().padding(start = 16.dp, end = 4.dp, top = 10.dp, bottom = 10.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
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
                    IconButton(onClick = { onHealthCheck(provider.name) }, enabled = idle) {
                        Icon(Icons.Outlined.MonitorHeart, contentDescription = "健康检查")
                    }
                }
                IconButton(onClick = { onUpdate(provider.name) }, enabled = idle) {
                    Icon(Icons.Outlined.Refresh, contentDescription = "更新")
                }
            }
        }
    }
}
