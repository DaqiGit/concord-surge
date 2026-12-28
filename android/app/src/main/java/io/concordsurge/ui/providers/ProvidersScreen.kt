package io.concordsurge.ui.providers

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier
import androidx.compose.ui.unit.dp
import io.concordsurge.shared.model.ProviderItem
import io.concordsurge.shared.model.ProviderListResult
import io.concordsurge.shared.model.ProviderType
import io.concordsurge.ui.DetailTopBar
import io.concordsurge.ui.EmptyState
import io.concordsurge.ui.Formatters
import io.concordsurge.ui.SectionCard

@Composable
fun ProvidersScreen(
    result: ProviderListResult?,
    busy: Boolean,
    onBack: () -> Unit,
    onUpdate: (String) -> Unit,
    onUpdateAll: () -> Unit,
    onHealthCheck: (String) -> Unit,
) {
    val providers = result?.providers.orEmpty()
    Scaffold(
        topBar = {
            DetailTopBar(title = "Provider 资源", onBack = onBack) {
                TextButton(onClick = onUpdateAll, enabled = !busy && providers.isNotEmpty()) { Text("全部更新") }
            }
        },
    ) { padding ->
        Column(modifier = Modifier.fillMaxSize().padding(padding)) {
            if (busy) LinearProgressIndicator(modifier = Modifier.fillMaxWidth())
            when {
                result == null -> EmptyState("正在读取 Provider", loading = true)
                result.error != null -> EmptyState("读取失败", result.error.orEmpty())
                providers.isEmpty() -> EmptyState("没有 Provider", "当前配置没有 proxy-providers 或 rule-providers")
                else -> LazyColumn(
                    contentPadding = PaddingValues(16.dp),
                    verticalArrangement = Arrangement.spacedBy(20.dp),
                ) {
                    items(ProviderType.entries.filter { type -> providers.any { it.type == type } }) { type ->
                        SectionCard(title = "${type.label} Provider") {
                            providers.filter { it.type == type }.forEach { ProviderRow(it, busy, onUpdate, onHealthCheck) }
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
    busy: Boolean,
    onUpdate: (String) -> Unit,
    onHealthCheck: (String) -> Unit,
) {
    Column(modifier = Modifier.fillMaxWidth().padding(start = 16.dp, end = 8.dp, top = 12.dp)) {
        Text(provider.name, style = MaterialTheme.typography.bodyLarge)
        val unit = if (provider.type == ProviderType.RULE) "条规则" else "个节点"
        val details = listOfNotNull(
            provider.vehicleType.ifBlank { null },
            "${provider.count} $unit",
            provider.behavior.ifBlank { null },
            provider.updatedAtMs?.let { "更新于 ${Formatters.formatDateTime(it)}" } ?: "尚未加载",
            provider.subscription?.let(Formatters::formatUsage),
        )
        Text(
            text = details.joinToString(" · "),
            style = MaterialTheme.typography.bodySmall,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
        )
        Row {
            TextButton(onClick = { onUpdate(provider.name) }, enabled = !busy) { Text("更新") }
            if (provider.type == ProviderType.PROXY) {
                TextButton(onClick = { onHealthCheck(provider.name) }, enabled = !busy) { Text("健康检查") }
            }
        }
    }
}
