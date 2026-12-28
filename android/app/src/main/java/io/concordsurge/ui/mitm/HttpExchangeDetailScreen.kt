package io.concordsurge.ui.mitm

import android.util.Base64
import androidx.compose.foundation.BorderStroke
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
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.selection.SelectionContainer
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.outlined.ArrowBack
import androidx.compose.material.icons.outlined.ContentCopy
import androidx.compose.material3.Card
import androidx.compose.material3.CardDefaults
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.FilledTonalButton
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Surface
import androidx.compose.material3.Tab
import androidx.compose.material3.TabRow
import androidx.compose.material3.Text
import androidx.compose.material3.TopAppBar
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalClipboardManager
import androidx.compose.ui.text.AnnotatedString
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import io.concordsurge.shared.model.MitmBodyPayload
import io.concordsurge.shared.model.MitmExchangeDetail
import io.concordsurge.ui.Formatters
import kotlinx.serialization.json.Json

private const val MAX_BODY_PREVIEW_BYTES = 256 * 1024 // 256 KB preview cap to protect :app PSS

@OptIn(ExperimentalMaterial3Api::class)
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

    Scaffold(
        topBar = {
            TopAppBar(
                title = {
                    Text(
                        text = detail?.let { "${it.summary.method} ${it.summary.host}" } ?: "HTTP 交易 #$exchangeId",
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis,
                        fontWeight = FontWeight.SemiBold,
                    )
                },
                navigationIcon = {
                    IconButton(onClick = onBack) {
                        Icon(Icons.AutoMirrored.Outlined.ArrowBack, "返回")
                    }
                },
            )
        },
    ) { padding ->
        Column(
            modifier = Modifier
                .fillMaxSize()
                .padding(padding),
        ) {
            TabRow(selectedTabIndex = selectedTab) {
                Tab(selected = selectedTab == 0, onClick = { selectedTab = 0 }, text = { Text("概览") })
                Tab(selected = selectedTab == 1, onClick = { selectedTab = 1 }, text = { Text("请求") })
                Tab(selected = selectedTab == 2, onClick = { selectedTab = 2 }, text = { Text("响应") })
            }

            if (loading && detail == null) {
                Box(Modifier.fillMaxSize(), contentAlignment = Alignment.Center) {
                    Text("正在加载交易详情…", style = MaterialTheme.typography.bodySmall)
                }
                return@Column
            }

            if (detail == null) {
                Box(Modifier.fillMaxSize(), contentAlignment = Alignment.Center) {
                    Text("该交易已从捕获池中淘汰或不可用。", style = MaterialTheme.typography.bodySmall)
                }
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

    LazyColumn(
        modifier = Modifier.fillMaxSize(),
        contentPadding = PaddingValues(16.dp),
        verticalArrangement = Arrangement.spacedBy(12.dp),
    ) {
        item {
            InspectorCard {
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.SpaceBetween,
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    Text("请求摘要", style = MaterialTheme.typography.titleSmall, fontWeight = FontWeight.SemiBold)
                    FilledTonalButton(
                        onClick = {
                            clipboard.setText(AnnotatedString(s.url))
                            onCopied("已复制 URL")
                        },
                        contentPadding = PaddingValues(horizontal = 10.dp, vertical = 4.dp),
                    ) {
                        Icon(Icons.Outlined.ContentCopy, null, Modifier.size(14.dp))
                        Spacer(Modifier.width(4.dp))
                        Text("复制 URL", style = MaterialTheme.typography.labelSmall)
                    }
                }
                Spacer(Modifier.height(8.dp))
                MetaLine("URL", s.url)
                if (detail.originalUrl.isNotBlank() && detail.originalUrl != s.url) {
                    MetaLine("原始 URL", detail.originalUrl)
                }
                MetaLine("方法 / 协议", "${s.method} · ${detail.proto}")
                MetaLine("状态", if (s.status > 0) "${s.status} ${detail.reason}".trim() else s.statusClass)
                MetaLine("TTFB / 总耗时", "${detail.ttfbMs} ms / ${s.durationMs} ms")
                MetaLine("大小", "Req ${Formatters.formatBytes(s.requestSize)} · Resp ${Formatters.formatBytes(s.responseSize)}")
                if (s.contentType.isNotBlank()) MetaLine("Content-Type", s.contentType)
                if (!s.appProcess.isNullOrBlank()) MetaLine("应用", s.appProcess!!)
                if (!s.answer.isNullOrBlank()) MetaLine("本地应答", s.answer!!)
                if (s.error.isNotBlank()) MetaLine("错误", s.error)
            }
        }

        detail.route?.let { route ->
            item {
                InspectorCard {
                    Text("分流路由", style = MaterialTheme.typography.titleSmall, fontWeight = FontWeight.SemiBold)
                    Spacer(Modifier.height(6.dp))
                    MetaLine("命中规则", listOf(route.rule, route.rulePayload).filter { it.isNotBlank() }.joinToString(", ").ifBlank { "—" })
                    MetaLine("策略链", route.chains.asReversed().joinToString(" → ").ifBlank { "—" })
                }
            }
        }

        if (detail.actions.isNotEmpty()) {
            item {
                InspectorCard {
                    Text("改写与脚本动作 (${detail.actions.size})", style = MaterialTheme.typography.titleSmall, fontWeight = FontWeight.SemiBold)
                    Spacer(Modifier.height(6.dp))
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
        contentPadding = PaddingValues(16.dp),
        verticalArrangement = Arrangement.spacedBy(12.dp),
    ) {
        item {
            InspectorCard {
                Text("Headers (${headers.size})", style = MaterialTheme.typography.titleSmall, fontWeight = FontWeight.SemiBold)
                Spacer(Modifier.height(6.dp))
                if (headers.isEmpty()) {
                    Text("无 Header", style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
                } else {
                    SelectionContainer {
                        Column(verticalArrangement = Arrangement.spacedBy(4.dp)) {
                            headers.forEach { (name, values) ->
                                Text(
                                    text = "$name: ${values.joinToString(", ")}",
                                    style = MaterialTheme.typography.bodySmall,
                                    fontFamily = FontFamily.Monospace,
                                )
                            }
                        }
                    }
                }
            }
        }

        item {
            InspectorCard {
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.SpaceBetween,
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    Text("Body", style = MaterialTheme.typography.titleSmall, fontWeight = FontWeight.SemiBold)
                    if (decodedPreview.text.isNotEmpty()) {
                        FilledTonalButton(
                            onClick = {
                                clipboard.setText(AnnotatedString(decodedPreview.text))
                                onCopied("已复制正文 (${Formatters.formatBytes(decodedPreview.text.length.toLong())})")
                            },
                            contentPadding = PaddingValues(horizontal = 10.dp, vertical = 4.dp),
                        ) {
                            Icon(Icons.Outlined.ContentCopy, null, Modifier.size(14.dp))
                            Spacer(Modifier.width(4.dp))
                            Text("复制正文", style = MaterialTheme.typography.labelSmall)
                        }
                    }
                }
                Spacer(Modifier.height(6.dp))
                when {
                    bodyLoading -> Text("正在通过管道读取正文…", style = MaterialTheme.typography.bodySmall)
                    body == null -> {
                        Text(
                            text = "无可用正文（可能为空或已被捕获池回收）。",
                            style = MaterialTheme.typography.bodySmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                        )
                        Spacer(Modifier.height(6.dp))
                        FilledTonalButton(onClick = onReloadBody) { Text("重试加载") }
                    }

                    else -> {
                        if (decodedPreview.note.isNotBlank()) {
                            Surface(
                                shape = RoundedCornerShape(6.dp),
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
    if (body.truncated) notes.add("内核捕获已按 body-limit 截断")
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
private fun InspectorCard(content: @Composable () -> Unit) {
    Card(
        shape = RoundedCornerShape(14.dp),
        colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surfaceContainer),
        border = BorderStroke(1.dp, MaterialTheme.colorScheme.outline.copy(alpha = 0.35f)),
    ) {
        Column(modifier = Modifier.padding(14.dp)) {
            content()
        }
    }
}

@Composable
private fun MetaLine(label: String, value: String) {
    Column(modifier = Modifier.padding(vertical = 2.dp)) {
        Text(label, style = MaterialTheme.typography.labelSmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
        SelectionContainer {
            Text(value, style = MaterialTheme.typography.bodySmall, fontFamily = FontFamily.Monospace)
        }
    }
}
