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
import androidx.compose.foundation.lazy.items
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
import androidx.compose.runtime.produceState
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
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
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonNull
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive

private const val MAX_BODY_PREVIEW_BYTES = 256 * 1024 // 256 KB text preview cap to protect :app PSS
private const val MAX_IMAGE_BYTES = 4 * 1024 * 1024 // 4 MB raw image decode cap to prevent OOM
private const val MAX_IMAGE_DIMENSION_PX = 1024
internal const val MAX_JSON_TREE_NODES = 600

private val TABS = listOf("概览", "请求", "响应")
private val JSON_VIEW_MODES = listOf("树形", "源码")

internal enum class JsonValueKind {
    OBJECT,
    ARRAY,
    STRING,
    NUMBER_OR_BOOL,
    NULL,
}

internal data class FlattenedJsonNode(
    val path: String,
    val label: String?,
    val depth: Int,
    val kind: JsonValueKind,
    val displayValue: String,
    val expandable: Boolean,
    val expanded: Boolean,
)

internal data class FlattenedJsonTree(
    val rows: List<FlattenedJsonNode>,
    val truncated: Boolean,
)

private fun escapeJsonPointerSegment(token: String): String =
    token.replace("~", "~0").replace("/", "~1")

/**
 * Pure deterministic DFS flattener that builds a bounded flat list of visible JSON rows for
 * `LazyColumn` rendering and immediately stops traversal once [maxNodes] rows are collected.
 *
 * Uses unambiguous RFC 6901-escaped structured paths (`/k:<escapedKey>` for object keys and
 * `/i:<index>` for array elements) so keys like `"a.b"` vs `a.b`, `"a[0]"` vs `a[0]`, `"a/b"`,
 * `"a~1b"`, and `""` can never collide in `expanded` state or `LazyColumn` item keys.
 */
internal fun flattenJsonTree(
    root: JsonElement,
    expanded: Map<String, Boolean>,
    maxNodes: Int = MAX_JSON_TREE_NODES,
): FlattenedJsonTree {
    val limit = maxNodes.coerceAtLeast(1)
    val rows = ArrayList<FlattenedJsonNode>(minOf(limit, 128))
    var truncated = false

    fun visit(path: String, label: String?, element: JsonElement, depth: Int) {
        if (rows.size >= limit) {
            truncated = true
            return
        }
        when (element) {
            is JsonObject -> {
                val isOpen = expanded[path] ?: (depth < 1)
                rows += FlattenedJsonNode(
                    path = path,
                    label = label,
                    depth = depth,
                    kind = JsonValueKind.OBJECT,
                    displayValue = if (isOpen) "{ (${element.size})" else "{… ${element.size} 项}",
                    expandable = true,
                    expanded = isOpen,
                )
                if (isOpen) {
                    for ((k, v) in element.entries) {
                        if (rows.size >= limit) {
                            truncated = true
                            return
                        }
                        visit("$path/k:${escapeJsonPointerSegment(k)}", k, v, depth + 1)
                    }
                }
            }

            is JsonArray -> {
                val isOpen = expanded[path] ?: (depth < 1 && element.size <= 20)
                rows += FlattenedJsonNode(
                    path = path,
                    label = label,
                    depth = depth,
                    kind = JsonValueKind.ARRAY,
                    displayValue = if (isOpen) "[ (${element.size})" else "[… ${element.size} 项]",
                    expandable = true,
                    expanded = isOpen,
                )
                if (isOpen) {
                    for (idx in element.indices) {
                        if (rows.size >= limit) {
                            truncated = true
                            return
                        }
                        visit("$path/i:$idx", "[$idx]", element[idx], depth + 1)
                    }
                }
            }

            is JsonPrimitive -> {
                val kind = when {
                    element is JsonNull -> JsonValueKind.NULL
                    element.isString -> JsonValueKind.STRING
                    else -> JsonValueKind.NUMBER_OR_BOOL
                }
                val displayVal = if (element.isString) {
                    val content = element.content
                    if (content.length > 240) "\"${content.take(240)}…\"" else "\"$content\""
                } else {
                    element.content
                }
                rows += FlattenedJsonNode(
                    path = path,
                    label = label,
                    depth = depth,
                    kind = kind,
                    displayValue = displayVal,
                    expandable = false,
                    expanded = false,
                )
            }
        }
    }

    visit("$", null, root, 0)
    return FlattenedJsonTree(rows = rows, truncated = truncated)
}

@Composable
fun HttpExchangeDetailScreen(
    exchangeId: Long,
    detail: MitmExchangeDetail?,
    loading: Boolean,
    requestBody: MitmBodyPayload?,
    responseBody: MitmBodyPayload?,
    requestBodyLoading: Boolean,
    responseBodyLoading: Boolean,
    onBack: () -> Unit,
    onLoadBody: (exchangeId: Long, response: Boolean) -> Unit,
    onCopied: (String) -> Unit,
    // --- Package C ---
    onCreateRewriteFromExchange: (RewriteDraftSeed) -> Unit = {},
) {
    val context = LocalContext.current
    val clipboard = LocalClipboardManager.current
    val haptics = LocalHapticFeedback.current
    val scope = rememberCoroutineScope()
    var selectedTab by remember(exchangeId) { mutableIntStateOf(0) }
    var shareSheetOpen by remember(exchangeId) { mutableStateOf(false) }

    // Strict per-exchangeId guard: never render or export mismatched exchange data.
    val activeDetail = detail?.takeIf { it.summary.id == exchangeId }
    val activeRequestBody = if (activeDetail != null) requestBody else null
    val activeResponseBody = if (activeDetail != null) responseBody else null

    LaunchedEffect(selectedTab, exchangeId) {
        if (selectedTab == 1 && activeRequestBody == null && !requestBodyLoading) {
            onLoadBody(exchangeId, false)
        } else if (selectedTab == 2 && activeResponseBody == null && !responseBodyLoading) {
            onLoadBody(exchangeId, true)
        }
    }

    SurgeSecondaryPage(
        title = activeDetail?.summary?.host?.ifBlank { "HTTP 交易 #$exchangeId" } ?: "HTTP 交易 #$exchangeId",
        subtitle = activeDetail?.let { "${it.summary.method} · ${it.proto} · #${it.summary.id}" },
        onBack = onBack,
        actions = {
            if (activeDetail != null) {
                SurgeCircleButton(
                    icon = Icons.Outlined.Share,
                    contentDescription = "分享与创建规则",
                    onClick = {
                        haptics.tick()
                        if (activeRequestBody == null && !requestBodyLoading && activeDetail.summary.requestSize > 0) {
                            onLoadBody(exchangeId, false)
                        }
                        if (activeResponseBody == null && !responseBodyLoading && activeDetail.summary.responseSize > 0) {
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

            if (loading && activeDetail == null) {
                EmptyState("正在加载交易详情…", loading = true)
                return@Column
            }

            if (activeDetail == null) {
                EmptyState("交易记录已过期", "这条记录已被较新的抓包内容替换。", icon = Icons.Outlined.Http)
                return@Column
            }

            val reqContentType = remember(activeDetail.requestHeaders) {
                activeDetail.requestHeaders.entries
                    .firstOrNull { (k, _) -> k.equals("content-type", ignoreCase = true) }
                    ?.value?.firstOrNull().orEmpty()
            }
            val respContentType = remember(activeDetail.summary.contentType, activeDetail.responseHeaders) {
                activeDetail.summary.contentType.ifBlank {
                    activeDetail.responseHeaders.orEmpty().entries
                        .firstOrNull { (k, _) -> k.equals("content-type", ignoreCase = true) }
                        ?.value?.firstOrNull().orEmpty()
                }
            }

            when (selectedTab) {
                0 -> OverviewTab(detail = activeDetail, onCopied = onCopied)
                1 -> HeadersAndBodyTab(
                    headers = activeDetail.requestHeaders,
                    contentType = reqContentType,
                    body = activeRequestBody,
                    bodyLoading = requestBodyLoading,
                    onReloadBody = { onLoadBody(exchangeId, false) },
                    onCopied = onCopied,
                )

                2 -> HeadersAndBodyTab(
                    headers = activeDetail.responseHeaders.orEmpty(),
                    contentType = respContentType,
                    body = activeResponseBody,
                    bodyLoading = responseBodyLoading,
                    onReloadBody = { onLoadBody(exchangeId, true) },
                    onCopied = onCopied,
                )
            }
        }
    }

    if (shareSheetOpen && activeDetail != null) {
        val snapDetail = activeDetail
        val snapReqBody = activeRequestBody
        val snapRespBody = activeResponseBody
        val waitingForReq = requestBodyLoading && snapDetail.summary.requestSize > 0L
        val waitingForResp = responseBodyLoading && snapDetail.summary.responseSize > 0L
        val waitingForAny = waitingForReq || waitingForResp
        val reqMissingMetaOnly = !waitingForReq && snapDetail.summary.requestSize > 0L && snapReqBody == null
        val respMissingMetaOnly = !waitingForResp && snapDetail.summary.responseSize > 0L && snapRespBody == null

        ConcordSheet(
            title = "导出与创建规则",
            onDismiss = { shareSheetOpen = false },
        ) {
            SheetRow(
                icon = Icons.Outlined.Terminal,
                title = "复制为 cURL",
                summary = when {
                    waitingForReq -> "正在加载请求正文，请稍候…"
                    reqMissingMetaOnly -> "请求正文未保留，将仅导出请求头与 URL"
                    else -> "生成带完整 Headers 与请求体的 POSIX 安全命令"
                },
                enabled = !waitingForReq,
            ) {
                val curl = HttpExportFormatter.formatCurl(snapDetail, snapReqBody)
                clipboard.setText(AnnotatedString(curl))
                onCopied(if (reqMissingMetaOnly) "已复制 cURL（请求正文未保留，仅含元数据）" else "已复制 cURL 命令")
                shareSheetOpen = false
            }
            SheetRow(
                icon = Icons.Outlined.IosShare,
                title = "分享为单条 HAR",
                summary = when {
                    waitingForAny -> "正在加载请求/响应正文，请稍候…"
                    reqMissingMetaOnly || respMissingMetaOnly -> "部分正文未保留，将在 HAR 注释中标明原因"
                    else -> "导出标准 HAR 1.2 文件并通过系统分享发送"
                },
                enabled = !waitingForAny,
            ) {
                shareSheetOpen = false
                val reqOmitted = if (reqMissingMetaOnly) "request body unavailable or evicted" else null
                val respOmitted = if (respMissingMetaOnly) "response body unavailable or evicted" else null
                scope.launch {
                    val har = withContext(Dispatchers.Default) {
                        HttpExportFormatter.formatHar(
                            listOf(
                                HarExchangeInput(
                                    detail = snapDetail,
                                    requestBody = snapReqBody,
                                    responseBody = snapRespBody,
                                    requestBodyOmittedReason = reqOmitted,
                                    responseBodyOmittedReason = respOmitted,
                                ),
                            ),
                        )
                    }
                    HarShareHelper.shareHarTextAsync(context, har, filePrefix = "exchange-${snapDetail.summary.id}")
                        .onSuccess { name -> onCopied("已生成 $name") }
                        .onFailure { err -> onCopied("HAR 分享失败：${err.message}") }
                }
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
                        line = HttpExportFormatter.buildUrlRewriteTemplate(snapDetail),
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
                        line = HttpExportFormatter.buildHeaderRewriteTemplate(snapDetail),
                    ),
                )
            }
            SheetRow(
                icon = Icons.Outlined.Description,
                title = "创建 Map Local",
                summary = when {
                    waitingForResp -> "正在加载响应正文，请稍候…"
                    respMissingMetaOnly -> "响应正文未保留，将生成默认占位模板"
                    else -> "使用当前响应内容生成本地 Mock 映射规则"
                },
                enabled = !waitingForResp,
            ) {
                shareSheetOpen = false
                onCreateRewriteFromExchange(
                    RewriteDraftSeed(
                        section = RewriteSection.MAP_LOCAL,
                        line = HttpExportFormatter.buildMapLocalTemplate(snapDetail, snapRespBody),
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

private sealed interface DecodedBodyState {
    data object Loading : DecodedBodyState
    data class Ready(val preview: DecodedBodyPreview) : DecodedBodyState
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
    var jsonViewMode by remember(body) { mutableIntStateOf(0) }

    // Offload Base64 decoding, image sampling, and JSON parsing to Dispatchers.Default.
    val decodedState by produceState<DecodedBodyState>(
        initialValue = if (body == null) DecodedBodyState.Ready(DecodedBodyPreview(text = "")) else DecodedBodyState.Loading,
        key1 = body,
        key2 = contentType,
    ) {
        value = if (body == null) {
            DecodedBodyState.Ready(DecodedBodyPreview(text = ""))
        } else {
            DecodedBodyState.Loading
            withContext(Dispatchers.Default) {
                DecodedBodyState.Ready(decodeAndFormatBody(body, contentType))
            }
        }
    }

    val decodedPreview = (decodedState as? DecodedBodyState.Ready)?.preview
    val jsonRoot = decodedPreview?.jsonRoot
    val expanded = remember(jsonRoot) { mutableStateMapOf<String, Boolean>("$" to true) }
    var expandVersion by remember(jsonRoot) { mutableIntStateOf(0) }

    // Flatten the JSON tree off the main thread with a deterministic 600-node hard cap.
    val flattenedTree by produceState<FlattenedJsonTree?>(
        initialValue = null,
        key1 = jsonRoot,
        key2 = expandVersion,
    ) {
        value = if (jsonRoot == null) {
            null
        } else {
            val expandedSnapshot = expanded.toMap()
            withContext(Dispatchers.Default) {
                flattenJsonTree(root = jsonRoot, expanded = expandedSnapshot, maxNodes = MAX_JSON_TREE_NODES)
            }
        }
    }

    val showingJsonTree = !bodyLoading && body != null && decodedPreview != null && jsonRoot != null && jsonViewMode == 0

    LazyColumn(
        modifier = Modifier.fillMaxSize(),
        contentPadding = PaddingValues(start = 16.dp, end = 16.dp, top = 8.dp, bottom = ListBottomPadding),
        verticalArrangement = Arrangement.spacedBy(12.dp),
    ) {
        item(key = "headers") {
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

        item(key = "body_header") {
            InspectorCard("Body", Icons.Outlined.DataObject, trailing = {
                val copyText = decodedPreview?.text.orEmpty()
                if (copyText.isNotEmpty()) {
                    SurgeQuietAction("复制正文", icon = Icons.Outlined.ContentCopy, onClick = {
                        clipboard.setText(AnnotatedString(copyText))
                        onCopied("已复制正文 (${Formatters.formatBytes(copyText.length.toLong())})")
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

                    decodedPreview == null -> {
                        Text("正在解析正文…", style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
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
                        } else if (jsonRoot != null) {
                            // 2. JSON view mode switcher (flattened tree rows are emitted below as LazyColumn items)
                            SurgePillSegments(
                                options = JSON_VIEW_MODES.indices.toList(),
                                selected = jsonViewMode,
                                label = JSON_VIEW_MODES::get,
                                modifier = Modifier.padding(bottom = if (jsonViewMode == 1) 10.dp else 2.dp),
                                onSelect = { jsonViewMode = it },
                            )
                            if (jsonViewMode == 1) {
                                SelectionContainer {
                                    Text(
                                        text = highlightJsonText(decodedPreview.text),
                                        style = MaterialTheme.typography.bodySmall,
                                        fontFamily = FontFamily.Monospace,
                                    )
                                }
                            } else if (flattenedTree == null) {
                                Text(
                                    text = "正在构建 JSON 树…",
                                    style = MaterialTheme.typography.bodySmall,
                                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                                )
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

        if (showingJsonTree && flattenedTree != null) {
            val tree = flattenedTree!!
            items(tree.rows, key = { it.path }) { row ->
                Surface(
                    shape = SurgeInsetShape,
                    color = MaterialTheme.colorScheme.surfaceContainer,
                    modifier = Modifier.fillMaxWidth(),
                ) {
                    JsonTreeRowItem(
                        row = row,
                        onToggle = if (row.expandable) {
                            {
                                expanded[row.path] = !row.expanded
                                expandVersion++
                            }
                        } else {
                            null
                        },
                    )
                }
            }
            if (tree.truncated) {
                item(key = "json_truncated") {
                    Text(
                        text = "…已达到树形展示上限（$MAX_JSON_TREE_NODES 项），可切换「源码」查看完整内容",
                        style = MaterialTheme.typography.labelSmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                        modifier = Modifier.padding(horizontal = 4.dp, vertical = 4.dp),
                    )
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
private fun JsonTreeRowItem(
    row: FlattenedJsonNode,
    onToggle: (() -> Unit)?,
) {
    // DESIGN.md §1.1: code categories stay neutral (`onSurface` / `onSurfaceVariant` + weight).
    val keyColor = MaterialTheme.colorScheme.onSurface
    val strColor = MaterialTheme.colorScheme.onSurface
    val numBoolColor = MaterialTheme.colorScheme.onSurfaceVariant
    val mutedColor = MaterialTheme.colorScheme.onSurfaceVariant
    val indentDp = (row.depth.coerceAtMost(8) * 12).dp

    if (row.expandable) {
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .clickable(enabled = onToggle != null) { onToggle?.invoke() }
                .padding(start = 12.dp + indentDp, end = 12.dp, top = 6.dp, bottom = 6.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            Icon(
                imageVector = if (row.expanded) Icons.Outlined.ExpandLess else Icons.Outlined.ExpandMore,
                contentDescription = null,
                tint = mutedColor,
                modifier = Modifier.size(16.dp),
            )
            Spacer(Modifier.width(4.dp))
            Text(
                text = buildAnnotatedString {
                    if (row.label != null) {
                        withStyle(SpanStyle(color = keyColor, fontWeight = FontWeight.SemiBold)) {
                            append(if (row.label.startsWith("[")) row.label else "\"${row.label}\"")
                        }
                        withStyle(SpanStyle(color = mutedColor)) { append(": ") }
                    }
                    withStyle(SpanStyle(color = mutedColor)) { append(row.displayValue) }
                },
                style = MaterialTheme.typography.bodySmall,
                fontFamily = FontFamily.Monospace,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
            )
        }
    } else {
        val valColor = when (row.kind) {
            JsonValueKind.STRING -> strColor
            JsonValueKind.NUMBER_OR_BOOL -> numBoolColor
            else -> mutedColor
        }
        val valWeight = when (row.kind) {
            JsonValueKind.NUMBER_OR_BOOL -> FontWeight.Medium
            else -> FontWeight.Normal
        }
        SelectionContainer {
            Text(
                text = buildAnnotatedString {
                    if (row.label != null) {
                        withStyle(SpanStyle(color = keyColor, fontWeight = FontWeight.SemiBold)) {
                            append(if (row.label.startsWith("[")) row.label else "\"${row.label}\"")
                        }
                        withStyle(SpanStyle(color = mutedColor)) { append(": ") }
                    }
                    withStyle(SpanStyle(color = valColor, fontWeight = valWeight)) { append(row.displayValue) }
                },
                style = MaterialTheme.typography.bodySmall,
                fontFamily = FontFamily.Monospace,
                modifier = Modifier.padding(start = 32.dp + indentDp, end = 12.dp, top = 5.dp, bottom = 5.dp),
            )
        }
    }
}

@Composable
private fun highlightJsonText(raw: String): AnnotatedString {
    // DESIGN.md §1.1: JSON value types use neutral onSurface/onSurfaceVariant + font weight.
    val keyColor = MaterialTheme.colorScheme.onSurface
    val strColor = MaterialTheme.colorScheme.onSurface
    val numBoolColor = MaterialTheme.colorScheme.onSurfaceVariant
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
                                fontWeight = if (isKey) FontWeight.SemiBold else FontWeight.Normal,
                            ),
                        ) {
                            append(raw, start, i)
                        }
                    }

                    c == '-' || c.isDigit() -> {
                        val start = i
                        i++
                        while (i < limit && (raw[i].isDigit() || raw[i] in ".eE+-")) i++
                        withStyle(SpanStyle(color = numBoolColor, fontWeight = FontWeight.Medium)) { append(raw, start, i) }
                    }

                    raw.startsWith("true", i) -> {
                        withStyle(SpanStyle(color = numBoolColor, fontWeight = FontWeight.Medium)) { append("true") }
                        i += 4
                    }

                    raw.startsWith("false", i) -> {
                        withStyle(SpanStyle(color = numBoolColor, fontWeight = FontWeight.Medium)) { append("false") }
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
