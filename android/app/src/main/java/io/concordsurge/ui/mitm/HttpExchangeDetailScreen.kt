package io.concordsurge.ui.mitm

import android.graphics.BitmapFactory
import android.util.Base64
import androidx.compose.foundation.Image
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.text.selection.SelectionContainer
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.outlined.AltRoute
import androidx.compose.material.icons.automirrored.outlined.ListAlt
import androidx.compose.material.icons.outlined.AutoFixHigh
import androidx.compose.material.icons.outlined.ContentCopy
import androidx.compose.material.icons.outlined.DataObject
import androidx.compose.material.icons.outlined.Description
import androidx.compose.material.icons.outlined.ExpandLess
import androidx.compose.material.icons.outlined.ExpandMore
import androidx.compose.material.icons.outlined.Http
import androidx.compose.material.icons.outlined.IosShare
import androidx.compose.material.icons.outlined.Share
import androidx.compose.material.icons.outlined.Terminal
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateMapOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.ImageBitmap
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalClipboardManager
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalHapticFeedback
import androidx.compose.ui.text.AnnotatedString
import androidx.compose.ui.text.SpanStyle
import androidx.compose.ui.text.buildAnnotatedString
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.text.withStyle
import androidx.compose.ui.unit.dp
import io.concordsurge.shared.model.MitmBodyPayload
import io.concordsurge.shared.model.MitmExchangeDetail
import io.concordsurge.ui.ConcordSheet
import io.concordsurge.ui.EmptyState
import io.concordsurge.ui.Formatters
import io.concordsurge.ui.ListBottomPadding
import io.concordsurge.ui.MiniTag
import io.concordsurge.ui.SheetRow
import io.concordsurge.ui.SurgeCardHeader
import io.concordsurge.ui.SurgeCardSurface
import io.concordsurge.ui.SurgeCircleButton
import io.concordsurge.ui.SurgeIndentedDivider
import io.concordsurge.ui.SurgeInsetShape
import io.concordsurge.ui.SurgePillButton
import io.concordsurge.ui.SurgePillSegments
import io.concordsurge.ui.SurgeQuietAction
import io.concordsurge.ui.SurgeSecondaryPage
import io.concordsurge.ui.theme.SurgeHaptics.tick
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonNull
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive

private const val MAX_BODY_PREVIEW_BYTES = 256 * 1024 // 256 KB text preview cap to protect :app PSS
private const val MAX_IMAGE_BYTES = 4 * 1024 * 1024 // 4 MB raw image decode cap to prevent OOM
private const val MAX_IMAGE_DIMENSION_PX = 1024
private const val MAX_JSON_TREE_NODES = 600

private val TABS = listOf("概览", "请求", "响应")
private val JSON_VIEW_MODES = listOf("树形", "源码")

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
    // --- Package C ---
    onCreateRewriteFromExchange: (RewriteDraftSeed) -> Unit = {},
) {
    val context = LocalContext.current
    val clipboard = LocalClipboardManager.current
    val haptics = LocalHapticFeedback.current
    var selectedTab by remember { mutableIntStateOf(0) }
    var shareSheetOpen by remember { mutableStateOf(false) }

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
        actions = {
            if (detail != null) {
                SurgeCircleButton(
                    icon = Icons.Outlined.Share,
                    contentDescription = "分享与创建规则",
                    onClick = {
                        haptics.tick()
                        if (requestBody == null && detail.summary.requestSize > 0) {
                            onLoadBody(exchangeId, false)
                        }
                        if (responseBody == null && detail.summary.responseSize > 0) {
                            onLoadBody(exchangeId, true)
                        }
                        shareSheetOpen = true
                    },
                )
            }
        },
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

            val reqContentType = remember(detail.requestHeaders) {
                detail.requestHeaders.entries
                    .firstOrNull { (k, _) -> k.equals("content-type", ignoreCase = true) }
                    ?.value?.firstOrNull().orEmpty()
            }
            val respContentType = remember(detail.summary.contentType, detail.responseHeaders) {
                detail.summary.contentType.ifBlank {
                    detail.responseHeaders.orEmpty().entries
                        .firstOrNull { (k, _) -> k.equals("content-type", ignoreCase = true) }
                        ?.value?.firstOrNull().orEmpty()
                }
            }

            when (selectedTab) {
                0 -> OverviewTab(detail = detail, onCopied = onCopied)
                1 -> HeadersAndBodyTab(
                    headers = detail.requestHeaders,
                    contentType = reqContentType,
                    body = requestBody,
                    bodyLoading = bodyLoading,
                    onReloadBody = { onLoadBody(exchangeId, false) },
                    onCopied = onCopied,
                )

                2 -> HeadersAndBodyTab(
                    headers = detail.responseHeaders.orEmpty(),
                    contentType = respContentType,
                    body = responseBody,
                    bodyLoading = bodyLoading,
                    onReloadBody = { onLoadBody(exchangeId, true) },
                    onCopied = onCopied,
                )
            }
        }
    }

    if (shareSheetOpen && detail != null) {
        ConcordSheet(
            title = "导出与创建规则",
            onDismiss = { shareSheetOpen = false },
        ) {
            SheetRow(
                icon = Icons.Outlined.Terminal,
                title = "复制为 cURL",
                summary = "生成带完整 Headers 与请求体的单引号转义命令",
            ) {
                val curl = HttpExportFormatter.formatCurl(detail, requestBody)
                clipboard.setText(AnnotatedString(curl))
                onCopied("已复制 cURL 命令")
                shareSheetOpen = false
            }
            SheetRow(
                icon = Icons.Outlined.IosShare,
                title = "分享为单条 HAR",
                summary = "导出标准 HAR 1.2 文件并通过系统分享发送",
            ) {
                shareSheetOpen = false
                val har = HttpExportFormatter.formatHar(
                    listOf(HarExchangeInput(detail = detail, requestBody = requestBody, responseBody = responseBody)),
                )
                HarShareHelper.shareHarText(context, har, filePrefix = "exchange-${detail.summary.id}")
                    .onSuccess { name -> onCopied("已生成 $name") }
                    .onFailure { err -> onCopied("HAR 分享失败：${err.message}") }
            }
            SheetRow(
                icon = Icons.Outlined.AutoFixHigh,
                title = "创建 URL 重写",
                summary = "基于当前请求 URL 生成重写规则模板",
            ) {
                shareSheetOpen = false
                onCreateRewriteFromExchange(
                    RewriteDraftSeed(
                        section = RewriteSection.URL_REWRITE,
                        line = HttpExportFormatter.buildUrlRewriteTemplate(detail),
                    ),
                )
            }
            SheetRow(
                icon = Icons.AutoMirrored.Outlined.ListAlt,
                title = "创建 Header 重写",
                summary = "基于当前请求 URL 生成请求/响应头改写模板",
            ) {
                shareSheetOpen = false
                onCreateRewriteFromExchange(
                    RewriteDraftSeed(
                        section = RewriteSection.HEADER_REWRITE,
                        line = HttpExportFormatter.buildHeaderRewriteTemplate(detail),
                    ),
                )
            }
            SheetRow(
                icon = Icons.Outlined.Description,
                title = "创建 Map Local",
                summary = "使用当前响应内容生成本地 Mock 映射规则",
            ) {
                shareSheetOpen = false
                onCreateRewriteFromExchange(
                    RewriteDraftSeed(
                        section = RewriteSection.MAP_LOCAL,
                        line = HttpExportFormatter.buildMapLocalTemplate(detail, responseBody),
                    ),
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
        s.status in 200..399 -> MaterialTheme.colorScheme.onSurface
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
            SurgeCardSurface {
                Column(modifier = Modifier.fillMaxWidth().padding(16.dp), verticalArrangement = Arrangement.spacedBy(12.dp)) {
                    Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                        MiniTag(s.method.ifBlank { "HTTP" }, MaterialTheme.colorScheme.onSurface)
                        MiniTag(
                            text = if (s.status > 0) "${s.status} ${detail.reason}".trim() else s.statusClass.uppercase(),
                            color = statusColor,
                        )
                        if (s.rewritten) MiniTag("REWRITE", MaterialTheme.colorScheme.onSurfaceVariant)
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
            InspectorCard("请求摘要", Icons.Outlined.Http, trailing = {
                SurgeQuietAction("复制 URL", icon = Icons.Outlined.ContentCopy, onClick = {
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
                InspectorCard("分流路由", Icons.AutoMirrored.Outlined.AltRoute) {
                    MetaLine("命中规则", listOf(route.rule, route.rulePayload).filter { it.isNotBlank() }.joinToString(", ").ifBlank { "—" })
                    MetaLine("策略链", route.chains.asReversed().joinToString(" → ").ifBlank { "—" })
                }
            }
        }

        if (detail.actions.isNotEmpty()) {
            item {
                InspectorCard("改写与脚本动作 (${detail.actions.size})", Icons.Outlined.AutoFixHigh) {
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
    contentType: String,
    body: MitmBodyPayload?,
    bodyLoading: Boolean,
    onReloadBody: () -> Unit,
    onCopied: (String) -> Unit,
) {
    val clipboard = LocalClipboardManager.current
    val decodedPreview = remember(body, contentType) { decodeAndFormatBody(body, contentType) }
    var jsonViewMode by remember(body) { mutableIntStateOf(0) }

    LazyColumn(
        modifier = Modifier.fillMaxSize(),
        contentPadding = PaddingValues(start = 16.dp, end = 16.dp, top = 8.dp, bottom = ListBottomPadding),
        verticalArrangement = Arrangement.spacedBy(16.dp),
    ) {
        item {
            InspectorCard("Headers (${headers.size})", Icons.AutoMirrored.Outlined.ListAlt) {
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
                                        color = MaterialTheme.colorScheme.onSurfaceVariant,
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
            InspectorCard("Body", Icons.Outlined.DataObject, trailing = {
                if (decodedPreview.text.isNotEmpty()) {
                    SurgeQuietAction("复制正文", icon = Icons.Outlined.ContentCopy, onClick = {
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
                                color = MaterialTheme.colorScheme.surfaceContainerHigh,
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

                        // 1. Safe Bitmap preview for `image/*`
                        val imagePreview = decodedPreview.imagePreview
                        if (imagePreview != null) {
                            Column(
                                modifier = Modifier.fillMaxWidth(),
                                verticalArrangement = Arrangement.spacedBy(8.dp),
                            ) {
                                Text(
                                    text = "图片预览 · ${imagePreview.origWidth} × ${imagePreview.origHeight} px" +
                                        if (imagePreview.sampleSize > 1) "（缩放 1/${imagePreview.sampleSize}）" else "",
                                    style = MaterialTheme.typography.labelSmall,
                                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                                )
                                Surface(
                                    shape = SurgeInsetShape,
                                    color = MaterialTheme.colorScheme.surfaceContainerHigh,
                                    modifier = Modifier.fillMaxWidth(),
                                ) {
                                    Image(
                                        bitmap = imagePreview.bitmap,
                                        contentDescription = "响应图片预览",
                                        contentScale = ContentScale.Fit,
                                        modifier = Modifier
                                            .fillMaxWidth()
                                            .heightIn(min = 100.dp, max = 360.dp)
                                            .clip(SurgeInsetShape)
                                            .padding(8.dp),
                                    )
                                }
                            }
                        } else if (decodedPreview.jsonRoot != null) {
                            // 2. JSON collapsible tree / highlighted source view
                            SurgePillSegments(
                                options = JSON_VIEW_MODES.indices.toList(),
                                selected = jsonViewMode,
                                label = JSON_VIEW_MODES::get,
                                modifier = Modifier.padding(bottom = 10.dp),
                                onSelect = { jsonViewMode = it },
                            )
                            if (jsonViewMode == 0) {
                                JsonTreeView(root = decodedPreview.jsonRoot)
                            } else {
                                SelectionContainer {
                                    Text(
                                        text = highlightJsonText(decodedPreview.text),
                                        style = MaterialTheme.typography.bodySmall,
                                        fontFamily = FontFamily.Monospace,
                                    )
                                }
                            }
                        } else if (decodedPreview.text.isEmpty()) {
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

private data class DecodedImagePreview(
    val bitmap: ImageBitmap,
    val origWidth: Int,
    val origHeight: Int,
    val sampleSize: Int,
)

private data class DecodedBodyPreview(
    val text: String,
    val note: String = "",
    val jsonRoot: JsonElement? = null,
    val imagePreview: DecodedImagePreview? = null,
)

private val prettyJson = Json { prettyPrint = true }

private fun decodeAndFormatBody(body: MitmBodyPayload?, contentType: String): DecodedBodyPreview {
    if (body == null || body.dataBase64.isEmpty()) return DecodedBodyPreview(text = "")
    val rawBytes = runCatching { Base64.decode(body.dataBase64, Base64.DEFAULT) }
        .getOrElse { return DecodedBodyPreview(text = "", note = "Base64 解码失败") }

    val notes = mutableListOf<String>()
    if (body.truncated) notes.add("正文过大，只保留了开头部分")
    if (body.encoding.isNotBlank()) notes.add("未解码编码：${body.encoding}")

    val isImage = contentType.substringBefore(';').trim().lowercase().startsWith("image/")
    if (isImage) {
        if (rawBytes.size <= MAX_IMAGE_BYTES) {
            val decoded = decodeSafeSampledBitmap(rawBytes)
            if (decoded != null) {
                return DecodedBodyPreview(
                    text = "",
                    note = notes.joinToString(" · "),
                    imagePreview = decoded,
                )
            }
        } else {
            notes.add("图片大小 ${Formatters.formatBytes(rawBytes.size.toLong())} 超出预览上限（4 MB）")
        }
    }

    val previewTruncated = rawBytes.size > MAX_BODY_PREVIEW_BYTES
    val slice = if (previewTruncated) rawBytes.copyOf(MAX_BODY_PREVIEW_BYTES) else rawBytes
    if (previewTruncated) notes.add("正文共 ${Formatters.formatBytes(rawBytes.size.toLong())}，已截断至 256 KB 预览")

    val isBinary = HttpExportFormatter.looksBinary(slice)
    if (isBinary) {
        val hexPreview = slice.take(256).joinToString(" ") { "%02X".format(it) }
        notes.add("二进制内容 (${Formatters.formatBytes(rawBytes.size.toLong())})，显示前 256 B 十六进制")
        return DecodedBodyPreview(text = hexPreview, note = notes.joinToString(" · "))
    }

    val text = slice.toString(Charsets.UTF_8)
    val parsedJson = if (!previewTruncated) HttpExportFormatter.parseJsonElementOrNull(text) else null
    val formatted = if (parsedJson != null) {
        runCatching {
            prettyJson.encodeToString(JsonElement.serializer(), parsedJson)
        }.getOrDefault(text)
    } else {
        text
    }
    return DecodedBodyPreview(
        text = formatted,
        note = notes.joinToString(" · "),
        jsonRoot = parsedJson?.takeIf { it is JsonObject || it is JsonArray },
    )
}

/** Two-pass `BitmapFactory` decode with power-of-two `inSampleSize` cap to avoid OOM in `:app`. */
private fun decodeSafeSampledBitmap(bytes: ByteArray): DecodedImagePreview? = runCatching {
    val bounds = BitmapFactory.Options().apply { inJustDecodeBounds = true }
    BitmapFactory.decodeByteArray(bytes, 0, bytes.size, bounds)
    val origW = bounds.outWidth
    val origH = bounds.outHeight
    if (origW <= 0 || origH <= 0) return null

    var sample = 1
    while (origW / sample > MAX_IMAGE_DIMENSION_PX || origH / sample > MAX_IMAGE_DIMENSION_PX) {
        sample *= 2
    }
    val opts = BitmapFactory.Options().apply {
        inSampleSize = sample
        inPreferredConfig = android.graphics.Bitmap.Config.RGB_565
    }
    val bmp = BitmapFactory.decodeByteArray(bytes, 0, bytes.size, opts) ?: return null
    DecodedImagePreview(
        bitmap = bmp.asImageBitmap(),
        origWidth = origW,
        origHeight = origH,
        sampleSize = sample,
    )
}.getOrNull()

@Composable
private fun JsonTreeView(root: JsonElement) {
    val expanded = remember(root) { mutableStateMapOf<String, Boolean>("$" to true) }
    val counter = remember { intArrayOf(0) }
    counter[0] = 0
    Column(verticalArrangement = Arrangement.spacedBy(2.dp)) {
        JsonTreeNode(
            path = "$",
            label = null,
            element = root,
            depth = 0,
            expanded = expanded,
            nodeCounter = counter,
        )
        if (counter[0] >= MAX_JSON_TREE_NODES) {
            Text(
                text = "…节点过多，已折叠其余部分，可切换「源码」查看完整内容",
                style = MaterialTheme.typography.labelSmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
                modifier = Modifier.padding(top = 6.dp),
            )
        }
    }
}

@Composable
private fun JsonTreeNode(
    path: String,
    label: String?,
    element: JsonElement,
    depth: Int,
    expanded: MutableMap<String, Boolean>,
    nodeCounter: IntArray,
) {
    if (nodeCounter[0] >= MAX_JSON_TREE_NODES) return
    nodeCounter[0]++

    val indentDp = (depth.coerceAtMost(8) * 12).dp
    val keyColor = MaterialTheme.colorScheme.primary
    val strColor = MaterialTheme.colorScheme.secondary
    val numBoolColor = MaterialTheme.colorScheme.tertiary
    val mutedColor = MaterialTheme.colorScheme.onSurfaceVariant

    when (element) {
        is JsonObject -> {
            val isOpen = expanded[path] ?: (depth < 1)
            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .clickable { expanded[path] = !isOpen }
                    .padding(start = indentDp, top = 2.dp, bottom = 2.dp),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                Icon(
                    imageVector = if (isOpen) Icons.Outlined.ExpandLess else Icons.Outlined.ExpandMore,
                    contentDescription = null,
                    tint = mutedColor,
                    modifier = Modifier.size(16.dp),
                )
                Spacer(Modifier.width(4.dp))
                Text(
                    text = buildAnnotatedString {
                        if (label != null) {
                            withStyle(SpanStyle(color = keyColor, fontWeight = FontWeight.Medium)) {
                                append("\"$label\"")
                            }
                            withStyle(SpanStyle(color = mutedColor)) { append(": ") }
                        }
                        withStyle(SpanStyle(color = mutedColor)) {
                            append(if (isOpen) "{ (${element.size})" else "{… ${element.size} 项}")
                        }
                    },
                    style = MaterialTheme.typography.bodySmall,
                    fontFamily = FontFamily.Monospace,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                )
            }
            if (isOpen) {
                element.entries.forEach { (k, v) ->
                    JsonTreeNode(
                        path = "$path.$k",
                        label = k,
                        element = v,
                        depth = depth + 1,
                        expanded = expanded,
                        nodeCounter = nodeCounter,
                    )
                }
            }
        }

        is JsonArray -> {
            val isOpen = expanded[path] ?: (depth < 1 && element.size <= 20)
            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .clickable { expanded[path] = !isOpen }
                    .padding(start = indentDp, top = 2.dp, bottom = 2.dp),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                Icon(
                    imageVector = if (isOpen) Icons.Outlined.ExpandLess else Icons.Outlined.ExpandMore,
                    contentDescription = null,
                    tint = mutedColor,
                    modifier = Modifier.size(16.dp),
                )
                Spacer(Modifier.width(4.dp))
                Text(
                    text = buildAnnotatedString {
                        if (label != null) {
                            withStyle(SpanStyle(color = keyColor, fontWeight = FontWeight.Medium)) {
                                append("\"$label\"")
                            }
                            withStyle(SpanStyle(color = mutedColor)) { append(": ") }
                        }
                        withStyle(SpanStyle(color = mutedColor)) {
                            append(if (isOpen) "[ (${element.size})" else "[… ${element.size} 项]")
                        }
                    },
                    style = MaterialTheme.typography.bodySmall,
                    fontFamily = FontFamily.Monospace,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                )
            }
            if (isOpen) {
                element.forEachIndexed { idx, item ->
                    JsonTreeNode(
                        path = "$path[$idx]",
                        label = "[$idx]",
                        element = item,
                        depth = depth + 1,
                        expanded = expanded,
                        nodeCounter = nodeCounter,
                    )
                }
            }
        }

        is JsonPrimitive -> {
            val valColor = when {
                element is JsonNull -> mutedColor
                element.isString -> strColor
                else -> numBoolColor
            }
            val displayVal = if (element.isString) {
                val content = element.content
                if (content.length > 240) "\"${content.take(240)}…\"" else "\"$content\""
            } else {
                element.content
            }
            SelectionContainer {
                Text(
                    text = buildAnnotatedString {
                        if (label != null) {
                            withStyle(SpanStyle(color = keyColor, fontWeight = FontWeight.Medium)) {
                                append(if (label.startsWith("[")) label else "\"$label\"")
                            }
                            withStyle(SpanStyle(color = mutedColor)) { append(": ") }
                        }
                        withStyle(SpanStyle(color = valColor)) { append(displayVal) }
                    },
                    style = MaterialTheme.typography.bodySmall,
                    fontFamily = FontFamily.Monospace,
                    modifier = Modifier.padding(start = indentDp + 20.dp, top = 1.dp, bottom = 1.dp),
                )
            }
        }
    }
}

@Composable
private fun highlightJsonText(raw: String): AnnotatedString {
    val keyColor = MaterialTheme.colorScheme.primary
    val strColor = MaterialTheme.colorScheme.secondary
    val numBoolColor = MaterialTheme.colorScheme.tertiary
    val mutedColor = MaterialTheme.colorScheme.onSurfaceVariant
    val limit = minOf(raw.length, 32_768)
    return remember(raw, keyColor, strColor, numBoolColor, mutedColor) {
        buildAnnotatedString {
            var i = 0
            while (i < limit) {
                val c = raw[i]
                when {
                    c == '"' -> {
                        val start = i
                        i++
                        var escaped = false
                        while (i < limit) {
                            val ch = raw[i]
                            if (escaped) {
                                escaped = false
                            } else if (ch == '\\') {
                                escaped = true
                            } else if (ch == '"') {
                                i++
                                break
                            }
                            i++
                        }
                        var look = i
                        while (look < limit && raw[look].isWhitespace()) look++
                        val isKey = look < limit && raw[look] == ':'
                        withStyle(
                            SpanStyle(
                                color = if (isKey) keyColor else strColor,
                                fontWeight = if (isKey) FontWeight.Medium else FontWeight.Normal,
                            ),
                        ) {
                            append(raw, start, i)
                        }
                    }

                    c == '-' || c.isDigit() -> {
                        val start = i
                        i++
                        while (i < limit && (raw[i].isDigit() || raw[i] in ".eE+-")) i++
                        withStyle(SpanStyle(color = numBoolColor)) { append(raw, start, i) }
                    }

                    raw.startsWith("true", i) -> {
                        withStyle(SpanStyle(color = numBoolColor)) { append("true") }
                        i += 4
                    }

                    raw.startsWith("false", i) -> {
                        withStyle(SpanStyle(color = numBoolColor)) { append("false") }
                        i += 5
                    }

                    raw.startsWith("null", i) -> {
                        withStyle(SpanStyle(color = mutedColor)) { append("null") }
                        i += 4
                    }

                    else -> {
                        append(c)
                        i++
                    }
                }
            }
            if (limit < raw.length) {
                append(raw, limit, raw.length)
            }
        }
    }
}

@Composable
private fun InspectorCard(
    title: String,
    icon: ImageVector,
    tint: Color = Color.Unspecified,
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
                fontWeight = FontWeight.SemiBold,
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
