package io.concordsurge.ui.mitm

import android.util.Base64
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
import androidx.compose.foundation.text.selection.SelectionContainer
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.outlined.AltRoute
import androidx.compose.material.icons.automirrored.outlined.ListAlt
import androidx.compose.material.icons.outlined.AutoFixHigh
import androidx.compose.material.icons.outlined.ContentCopy
import androidx.compose.material.icons.outlined.DataObject
import androidx.compose.material.icons.outlined.Http
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.platform.LocalClipboardManager
import androidx.compose.ui.text.AnnotatedString
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import io.concordsurge.shared.model.MitmBodyPayload
import io.concordsurge.shared.model.MitmExchangeDetail
import io.concordsurge.ui.EmptyState
import io.concordsurge.ui.Formatters
import io.concordsurge.ui.ListBottomPadding
import io.concordsurge.ui.MiniTag
import io.concordsurge.ui.SurgeCardHeader
import io.concordsurge.ui.SurgeCardSurface
import io.concordsurge.ui.SurgeIndentedDivider
import io.concordsurge.ui.SurgeInsetShape
import io.concordsurge.ui.SurgePillButton
import io.concordsurge.ui.SurgePillSegments
import io.concordsurge.ui.SurgeSecondaryPage
import io.concordsurge.ui.SurgeTints
import io.concordsurge.ui.theme.extraColors
import kotlinx.serialization.json.Json

private const val MAX_BODY_PREVIEW_BYTES = 256 * 1024 // 256 KB preview cap to protect :app PSS

private val TABS = listOf("概览", "请求", "响应")

@Composable
fun HttpExchangeDetailScreen(
    exchangeId: Long,
    detail: MitmExchangeDetail?,
    loading: Boolean,
    requestBody: MitmBodyPayload?,
    responseBody: MitmBodyPayload?,
    bodyLoading: Boolean,
    onBack: () -> Unit,
    onLoadBody: (exchangeId: Long, response: Boolean) -> Unit,
    onCopied: (String) -> Unit,
) {
    var selectedTab by remember { mutableIntStateOf(0) }

    LaunchedEffect(selectedTab, exchangeId) {
        if (selectedTab == 1 && requestBody == null) {
            onLoadBody(exchangeId, false)
        } else if (selectedTab == 2 && responseBody == null) {
            onLoadBody(exchangeId, true)
        }
    }

    SurgeSecondaryPage(
        title = detail?.summary?.host?.ifBlank { "HTTP 交易 #$exchangeId" } ?: "HTTP 交易 #$exchangeId",
        subtitle = detail?.let { "${it.summary.method} · ${it.proto} · #${it.summary.id}" },
        onBack = onBack,
    ) { padding ->
        Column(
            modifier = Modifier
                .fillMaxSize()
                .padding(padding),
        ) {
            SurgePillSegments(
                options = TABS.indices.toList(),
                selected = selectedTab,
                label = TABS::get,
                modifier = Modifier.padding(start = 16.dp, end = 16.dp, bottom = 8.dp),
                onSelect = { selectedTab = it },
            )

            if (loading && detail == null) {
                EmptyState("正在加载交易详情…", loading = true)
                return@Column
            }

            if (detail == null) {
                EmptyState("交易记录已过期", "这条记录已被较新的抓包内容替换。", icon = Icons.Outlined.Http)
                return@Column
            }

            when (selectedTab) {
                0 -> OverviewTab(detail = detail, onCopied = onCopied)
                1 -> HeadersAndBodyTab(
                    headers = detail.requestHeaders,
                    body = requestBody,
                    bodyLoading = bodyLoading,
                    onReloadBody = { onLoadBody(exchangeId, false) },
                    onCopied = onCopied,
                )

                2 -> HeadersAndBodyTab(
                    headers = detail.responseHeaders.orEmpty(),
                    body = responseBody,
                    bodyLoading = bodyLoading,
                    onReloadBody = { onLoadBody(exchangeId, true) },
                    onCopied = onCopied,
                )
            }
        }
    }
}

@Composable
private fun OverviewTab(
    detail: MitmExchangeDetail,
    onCopied: (String) -> Unit,
) {
    val clipboard = LocalClipboardManager.current
    val s = detail.summary

    val statusColor = when {
        s.error.isNotBlank() || s.statusClass == "failed" -> MaterialTheme.colorScheme.error
        s.status in 200..299 -> MaterialTheme.colorScheme.secondary
        s.status in 300..399 -> MaterialTheme.colorScheme.primary
        s.status in 400..499 -> MaterialTheme.colorScheme.tertiary
        s.status >= 500 -> MaterialTheme.colorScheme.error
        else -> MaterialTheme.colorScheme.onSurfaceVariant
    }

    LazyColumn(
        modifier = Modifier.fillMaxSize(),
        contentPadding = PaddingValues(start = 16.dp, end = 16.dp, top = 8.dp, bottom = ListBottomPadding),
        verticalArrangement = Arrangement.spacedBy(16.dp),
    ) {
        item {
            SurgeCardSurface(glow = statusColor) {
                Column(modifier = Modifier.fillMaxWidth().padding(16.dp), verticalArrangement = Arrangement.spacedBy(12.dp)) {
                    Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                        MiniTag(s.method.ifBlank { "HTTP" }, MaterialTheme.colorScheme.primary)
                        MiniTag(
                            text = if (s.status > 0) "${s.status} ${detail.reason}".trim() else s.statusClass.uppercase(),
                            color = statusColor,
                        )
                        if (s.rewritten) MiniTag("REWRITE", MaterialTheme.extraColors.violet)
                        Spacer(Modifier.weight(1f))
                        Text(detail.proto, style = MaterialTheme.typography.labelSmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
                    }
                    Row(modifier = Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                        ExchangeMetricTile("TTFB", "${detail.ttfbMs} ms", Modifier.weight(1f))
                        ExchangeMetricTile("总耗时", "${s.durationMs} ms", Modifier.weight(1f))
                        ExchangeMetricTile("响应", Formatters.formatBytes(s.responseSize), Modifier.weight(1f))
                    }
                }
            }
        }

        item {
            InspectorCard("请求摘要", Icons.Outlined.Http, SurgeTints.Blue, trailing = {
                SurgePillButton("复制 URL", icon = Icons.Outlined.ContentCopy, onClick = {
                    clipboard.setText(AnnotatedString(s.url))
                    onCopied("已复制 URL")
                })
            }) {
                MetaLine("URL", s.url)
                if (detail.originalUrl.isNotBlank() && detail.originalUrl != s.url) {
                    MetaLine("原始 URL", detail.originalUrl)
                }
                MetaLine("大小", "请求 ${Formatters.formatBytes(s.requestSize)} · 响应 ${Formatters.formatBytes(s.responseSize)}")
                if (s.contentType.isNotBlank()) MetaLine("Content-Type", s.contentType)
                if (!s.appProcess.isNullOrBlank()) MetaLine("应用", s.appProcess!!)
                if (!s.answer.isNullOrBlank()) MetaLine("本地应答", s.answer!!)
                if (s.error.isNotBlank()) MetaLine("错误", s.error)
            }
        }

        detail.route?.let { route ->
            item {
                InspectorCard("分流路由", Icons.AutoMirrored.Outlined.AltRoute, SurgeTints.Green) {
                    MetaLine("命中规则", listOf(route.rule, route.rulePayload).filter { it.isNotBlank() }.joinToString(", ").ifBlank { "—" })
                    MetaLine("策略链", route.chains.asReversed().joinToString(" → ").ifBlank { "—" })
                }
            }
        }

        if (detail.actions.isNotEmpty()) {
            item {
                InspectorCard("改写与脚本动作 (${detail.actions.size})", Icons.Outlined.AutoFixHigh, SurgeTints.Purple) {
                    detail.actions.forEach { act ->
                        Text(
                            text = "• [${act.phase.ifBlank { act.kind }}] ${act.kind}: ${act.detail}" +
                                if (act.module.isNotBlank()) " (${act.module})" else "",
                            style = MaterialTheme.typography.bodySmall,
                            fontFamily = FontFamily.Monospace,
                        )
                    }
                }
            }
        }
    }
}

@Composable
private fun HeadersAndBodyTab(
    headers: Map<String, List<String>>,
    body: MitmBodyPayload?,
    bodyLoading: Boolean,
    onReloadBody: () -> Unit,
    onCopied: (String) -> Unit,
) {
    val clipboard = LocalClipboardManager.current
    val decodedPreview = remember(body) { decodeAndFormatBody(body) }

    LazyColumn(
        modifier = Modifier.fillMaxSize(),
        contentPadding = PaddingValues(start = 16.dp, end = 16.dp, top = 8.dp, bottom = ListBottomPadding),
        verticalArrangement = Arrangement.spacedBy(16.dp),
    ) {
        item {
            InspectorCard("Headers (${headers.size})", Icons.AutoMirrored.Outlined.ListAlt, SurgeTints.Orange) {
                if (headers.isEmpty()) {
                    Text("无 Header", style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
                } else {
                    SelectionContainer {
                        Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                            val entries = headers.entries.toList()
                            entries.forEachIndexed { idx, (name, values) ->
                                Column(verticalArrangement = Arrangement.spacedBy(2.dp)) {
                                    Text(
                                        text = name,
                                        style = MaterialTheme.typography.labelSmall,
                                        fontWeight = FontWeight.SemiBold,
                                        color = MaterialTheme.colorScheme.primary,
                                    )
                                    Text(
                                        text = values.joinToString(", "),
                                        style = MaterialTheme.typography.bodySmall,
                                        fontFamily = FontFamily.Monospace,
                                    )
                                }
                                if (idx < entries.lastIndex) SurgeIndentedDivider(start = 0.dp, end = 0.dp)
                            }
                        }
                    }
                }
            }
        }

        item {
            InspectorCard("Body", Icons.Outlined.DataObject, SurgeTints.Teal, trailing = {
                if (decodedPreview.text.isNotEmpty()) {
                    SurgePillButton("复制正文", icon = Icons.Outlined.ContentCopy, onClick = {
                        clipboard.setText(AnnotatedString(decodedPreview.text))
                        onCopied("已复制正文 (${Formatters.formatBytes(decodedPreview.text.length.toLong())})")
                    })
                }
            }) {
                when {
                    bodyLoading -> Text("正在通过管道读取正文…", style = MaterialTheme.typography.bodySmall)
                    body == null -> {
                        Text(
                            text = "没有正文，或正文已被较新的内容替换。",
                            style = MaterialTheme.typography.bodySmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                        )
                        Spacer(Modifier.height(6.dp))
                        SurgePillButton("重试加载", onReloadBody)
                    }

                    else -> {
                        if (decodedPreview.note.isNotBlank()) {
                            Surface(
                                shape = SurgeInsetShape,
                                color = MaterialTheme.colorScheme.tertiary.copy(alpha = 0.14f),
                                modifier = Modifier
                                    .fillMaxWidth()
                                    .padding(bottom = 8.dp),
                            ) {
                                Text(
                                    text = decodedPreview.note,
                                    style = MaterialTheme.typography.labelSmall,
                                    color = MaterialTheme.colorScheme.tertiary,
                                    modifier = Modifier.padding(8.dp),
                                )
                            }
                        }
                        if (decodedPreview.text.isEmpty()) {
                            Text("(空正文)", style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
                        } else {
                            SelectionContainer {
                                Text(
                                    text = decodedPreview.text,
                                    style = MaterialTheme.typography.bodySmall,
                                    fontFamily = FontFamily.Monospace,
                                )
                            }
                        }
                    }
                }
            }
        }
    }
}

private data class DecodedBodyPreview(
    val text: String,
    val note: String = "",
)

private val prettyJson = Json { prettyPrint = true }

private fun decodeAndFormatBody(body: MitmBodyPayload?): DecodedBodyPreview {
    if (body == null || body.dataBase64.isEmpty()) return DecodedBodyPreview(text = "")
    val rawBytes = runCatching { Base64.decode(body.dataBase64, Base64.DEFAULT) }
        .getOrElse { return DecodedBodyPreview(text = "", note = "Base64 解码失败") }

    val previewTruncated = rawBytes.size > MAX_BODY_PREVIEW_BYTES
    val slice = if (previewTruncated) rawBytes.copyOf(MAX_BODY_PREVIEW_BYTES) else rawBytes

    val notes = mutableListOf<String>()
    if (body.truncated) notes.add("正文过大，只保留了开头部分")
    if (previewTruncated) notes.add("正文共 ${Formatters.formatBytes(rawBytes.size.toLong())}，已截断至 256 KB 预览")
    if (body.encoding.isNotBlank()) notes.add("未解码编码：${body.encoding}")

    val isBinary = slice.take(512).count { b ->
        val u = b.toInt() and 0xFF
        u == 0 || (u < 0x09) || (u in 0x0E..0x1F)
    } > 12

    if (isBinary) {
        val hexPreview = slice.take(256).joinToString(" ") { "%02X".format(it) }
        notes.add("二进制内容 (${Formatters.formatBytes(rawBytes.size.toLong())})，显示前 256 B 十六进制")
        return DecodedBodyPreview(text = hexPreview, note = notes.joinToString(" · "))
    }

    val text = slice.toString(Charsets.UTF_8)
    val trimmed = text.trim()
    val formatted = if (!previewTruncated && (trimmed.startsWith("{") || trimmed.startsWith("["))) {
        runCatching {
            val parsed = Json.parseToJsonElement(trimmed)
            prettyJson.encodeToString(kotlinx.serialization.json.JsonElement.serializer(), parsed)
        }.getOrDefault(text)
    } else {
        text
    }
    return DecodedBodyPreview(text = formatted, note = notes.joinToString(" · "))
}

@Composable
private fun InspectorCard(
    title: String,
    icon: ImageVector,
    tint: Color,
    trailing: @Composable () -> Unit = {},
    content: @Composable () -> Unit,
) {
    SurgeCardSurface {
        SurgeCardHeader(title, icon, tint, trailing)
        SurgeIndentedDivider(start = 16.dp)
        Column(modifier = Modifier.padding(horizontal = 16.dp, vertical = 12.dp)) { content() }
    }
}

@Composable
private fun ExchangeMetricTile(label: String, value: String, modifier: Modifier = Modifier) {
    Surface(
        shape = SurgeInsetShape,
        color = MaterialTheme.colorScheme.surfaceContainerHigh,
        modifier = modifier,
    ) {
        Column(modifier = Modifier.padding(horizontal = 10.dp, vertical = 8.dp)) {
            Text(label, style = MaterialTheme.typography.labelSmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
            Spacer(Modifier.height(2.dp))
            Text(
                text = value,
                style = MaterialTheme.typography.titleSmall.copy(fontFeatureSettings = "tnum"),
                fontWeight = FontWeight.Bold,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
            )
        }
    }
}

@Composable
private fun MetaLine(label: String, value: String) {
    Column(modifier = Modifier.padding(vertical = 4.dp)) {
        Text(label, style = MaterialTheme.typography.labelSmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
        SelectionContainer {
            Text(value, style = MaterialTheme.typography.bodySmall, fontFamily = FontFamily.Monospace)
        }
    }
}
