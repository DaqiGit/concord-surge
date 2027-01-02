package io.concordsurge.ui.mitm

import android.graphics.BitmapFactory
import androidx.compose.animation.AnimatedContent
import androidx.compose.foundation.Canvas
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
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.foundation.text.selection.SelectionContainer
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.outlined.AltRoute
import androidx.compose.material.icons.automirrored.outlined.ListAlt
import androidx.compose.material.icons.outlined.AutoFixHigh
import androidx.compose.material.icons.outlined.Code
import androidx.compose.material.icons.outlined.ContentCopy
import androidx.compose.material.icons.outlined.Cookie
import androidx.compose.material.icons.outlined.DataObject
import androidx.compose.material.icons.outlined.Description
import androidx.compose.material.icons.outlined.ExpandLess
import androidx.compose.material.icons.outlined.ExpandMore
import androidx.compose.material.icons.outlined.Http
import androidx.compose.material.icons.outlined.IosShare
import androidx.compose.material.icons.outlined.Link
import androidx.compose.material.icons.outlined.Search
import androidx.compose.material.icons.outlined.Share
import androidx.compose.material.icons.outlined.Terminal
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateMapOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.produceState
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.geometry.CornerRadius
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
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
import io.concordsurge.ui.SurgeSearchBar
import io.concordsurge.ui.SurgeSecondaryPage
import io.concordsurge.ui.requests.httpMethodColor
import io.concordsurge.ui.requests.httpStatusColor
import io.concordsurge.ui.surgeGroupedRow
import io.concordsurge.ui.theme.LocalReducedMotion
import io.concordsurge.ui.theme.SurgeAlpha
import io.concordsurge.ui.theme.SurgeHaptics.tick
import io.concordsurge.ui.theme.SurgeMotion
import io.concordsurge.ui.theme.syntaxColors
import io.concordsurge.ui.theme.telemetryColors
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonNull
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive

private const val MAX_IMAGE_BYTES = 4 * 1024 * 1024 // 4 MB raw image decode cap to prevent OOM
private const val MAX_IMAGE_DIMENSION_PX = 1024
internal const val MAX_JSON_TREE_NODES = 600

private val TABS = listOf("概览", "请求", "响应")
private val JSON_VIEW_MODES = listOf("格式化", "树形", "原文")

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

private data class DecodedImagePreview(
    val bitmap: ImageBitmap,
    val origWidth: Int,
    val origHeight: Int,
    val sampleSize: Int,
)

private data class DecodedInspectorBody(
    val decoded: DecodedBodyResult,
    val jsonRoot: JsonElement? = null,
    val imagePreview: DecodedImagePreview? = null,
    val extraNote: String = "",
) {
    val combinedNote: String
        get() = listOf(extraNote, decoded.note).filter { it.isNotBlank() }.joinToString(" · ")
}

private fun decodeInspectorBody(body: MitmBodyPayload, contentType: String): DecodedInspectorBody {
    val isImage = contentType.substringBefore(';').trim().lowercase().startsWith("image/")
    if (isImage && body.dataBase64.isNotEmpty()) {
        val rawBytes = HttpInspectorFormatters.decodeBase64(body.dataBase64)
        if (rawBytes != null) {
            if (rawBytes.size <= MAX_IMAGE_BYTES) {
                val img = decodeSafeSampledBitmap(rawBytes)
                if (img != null) {
                    val notes = buildList {
                        if (body.truncated) add("正文过大，只保留了开头部分")
                        if (body.encoding.isNotBlank()) add("未解码编码：${body.encoding}")
                    }.joinToString(" · ")
                    return DecodedInspectorBody(
                        decoded = DecodedBodyResult(
                            rawText = "",
                            formattedText = "",
                            isBinary = true,
                            note = notes,
                            totalBytes = rawBytes.size,
                        ),
                        imagePreview = img,
                    )
                }
            } else {
                val fallback = HttpInspectorFormatters.decodeBody(body)
                return DecodedInspectorBody(
                    decoded = fallback,
                    extraNote = "图片大小 ${Formatters.formatBytes(rawBytes.size.toLong())} 超出预览上限（4 MB）",
                )
            }
        }
    }
    val base = HttpInspectorFormatters.decodeBody(body)
    val jsonRoot = if (base.isJson && !base.isBinary && base.totalBytes <= MAX_BODY_PREVIEW_BYTES) {
        HttpExportFormatter.parseJsonElementOrNull(base.rawText)
            ?.takeIf { it is JsonObject || it is JsonArray }
    } else {
        null
    }
    return DecodedInspectorBody(decoded = base, jsonRoot = jsonRoot)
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
    onCreateRewriteFromExchange: (RewriteDraftSeed) -> Unit = {},
    onClearBodies: () -> Unit = {},
) {
    val context = LocalContext.current
    val clipboard = LocalClipboardManager.current
    val haptics = LocalHapticFeedback.current
    val reducedMotion = LocalReducedMotion.current
    val scope = rememberCoroutineScope()
    var selectedTab by rememberSaveable(exchangeId) { mutableIntStateOf(0) }
    var shareSheetOpen by remember(exchangeId) { mutableStateOf(false) }

    // Free decoded/raw exchange body payloads immediately when leaving this inspector.
    DisposableEffect(exchangeId) {
        onDispose { onClearBodies() }
    }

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

    val reqContentType = remember(activeDetail?.requestHeaders) {
        activeDetail?.requestHeaders.orEmpty().entries
            .firstOrNull { (k, _) -> k.equals("content-type", ignoreCase = true) }
            ?.value?.firstOrNull().orEmpty()
    }
    val respContentType = remember(activeDetail?.summary?.contentType, activeDetail?.responseHeaders) {
        activeDetail?.summary?.contentType?.takeIf { it.isNotBlank() }
            ?: activeDetail?.responseHeaders.orEmpty().entries
                .firstOrNull { (k, _) -> k.equals("content-type", ignoreCase = true) }
                ?.value?.firstOrNull().orEmpty()
    }

    // Off-main-thread decoding (Base64 + UTF-8 + JSON auto-pretty + safe image sampling).
    val decodedRequest by produceState<DecodedInspectorBody?>(
        initialValue = null,
        key1 = activeRequestBody,
        key2 = reqContentType,
    ) {
        value = if (activeRequestBody == null) {
            null
        } else {
            withContext(Dispatchers.Default) { decodeInspectorBody(activeRequestBody, reqContentType) }
        }
    }
    val decodedResponse by produceState<DecodedInspectorBody?>(
        initialValue = null,
        key1 = activeResponseBody,
        key2 = respContentType,
    ) {
        value = if (activeResponseBody == null) {
            null
        } else {
            withContext(Dispatchers.Default) { decodeInspectorBody(activeResponseBody, respContentType) }
        }
    }

    val graphQl by produceState<ParsedGraphQl?>(initialValue = null, activeDetail, decodedRequest) {
        val d = activeDetail
        val rb = decodedRequest?.decoded
        value = if (d == null || rb == null || rb.isBinary || rb.rawText.isEmpty()) {
            null
        } else {
            withContext(Dispatchers.Default) {
                HttpInspectorFormatters.parseGraphQl(d.summary.method, rb.rawText)
            }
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

            AnimatedContent(
                targetState = selectedTab,
                transitionSpec = {
                    if (reducedMotion) SurgeMotion.reducedFade() else SurgeMotion.sectionCrossfade()
                },
                label = "httpExchangeTab",
                modifier = Modifier.weight(1f),
            ) { tab ->
                when (tab) {
                    0 -> OverviewTab(
                        detail = activeDetail,
                        requestBody = activeRequestBody,
                        graphQl = graphQl,
                        onCopied = onCopied,
                    )

                    1 -> HeadersAndBodyTab(
                        isResponse = false,
                        url = activeDetail.summary.url,
                        headers = activeDetail.requestHeaders,
                        body = activeRequestBody,
                        decodedInspector = decodedRequest,
                        graphQl = graphQl,
                        bodyLoading = requestBodyLoading,
                        onReloadBody = { onLoadBody(exchangeId, false) },
                        onCopied = onCopied,
                    )

                    else -> HeadersAndBodyTab(
                        isResponse = true,
                        url = activeDetail.summary.url,
                        headers = activeDetail.responseHeaders.orEmpty(),
                        body = activeResponseBody,
                        decodedInspector = decodedResponse,
                        graphQl = null,
                        bodyLoading = responseBodyLoading,
                        onReloadBody = { onLoadBody(exchangeId, true) },
                        onCopied = onCopied,
                    )
                }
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
    requestBody: MitmBodyPayload?,
    graphQl: ParsedGraphQl?,
    onCopied: (String) -> Unit,
) {
    val clipboard = LocalClipboardManager.current
    val haptics = LocalHapticFeedback.current
    val telemetry = MaterialTheme.telemetryColors
    val s = detail.summary

    val methodText = s.method.ifBlank { "HTTP" }
    val methodColor = httpMethodColor(methodText)
    val statusColor = httpStatusColor(s.status, s.statusClass, s.error)
    val queryParams = remember(s.url) { HttpInspectorFormatters.parseQueryParams(s.url) }

    val ttfbMs = detail.ttfbMs.coerceAtLeast(0L)
    val totalMs = maxOf(s.durationMs.coerceAtLeast(0L), ttfbMs)
    val downloadMs = (totalMs - ttfbMs).coerceAtLeast(0L)

    LazyColumn(
        modifier = Modifier.fillMaxSize(),
        contentPadding = PaddingValues(start = 16.dp, end = 16.dp, top = 8.dp, bottom = ListBottomPadding),
        verticalArrangement = Arrangement.spacedBy(16.dp),
    ) {
        item(key = "summary_metrics", contentType = "overview_metrics") {
            SurgeCardSurface {
                Column(modifier = Modifier.fillMaxWidth().padding(16.dp), verticalArrangement = Arrangement.spacedBy(12.dp)) {
                    Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                        MiniTag(methodText, methodColor)
                        MiniTag(
                            text = if (s.status > 0) "${s.status} ${detail.reason}".trim() else s.statusClass.uppercase(),
                            color = statusColor,
                        )
                        if (s.rewritten) MiniTag("REWRITE", telemetry.encrypted)
                        if (graphQl != null) {
                            MiniTag(
                                text = graphQl.operationName?.let { "GQL · $it" } ?: "GQL",
                                color = telemetry.encrypted,
                            )
                        }
                        Spacer(Modifier.weight(1f))
                        Text(detail.proto, style = MaterialTheme.typography.labelSmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
                    }
                    Row(modifier = Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                        ExchangeMetricTile(
                            label = "TTFB",
                            value = Formatters.formatElapsedMs(ttfbMs),
                            accent = when {
                                ttfbMs >= 400L -> telemetry.critical
                                ttfbMs >= 150L -> telemetry.caution
                                else -> telemetry.dns
                            },
                            modifier = Modifier.weight(1f),
                        )
                        ExchangeMetricTile(
                            label = "总耗时",
                            value = Formatters.formatElapsedMs(totalMs),
                            accent = when {
                                totalMs >= 400L -> telemetry.critical
                                totalMs >= 150L -> telemetry.caution
                                else -> MaterialTheme.colorScheme.onSurface
                            },
                            modifier = Modifier.weight(1f),
                        )
                        ExchangeMetricTile(
                            label = "响应",
                            value = Formatters.formatBytes(s.responseSize),
                            accent = telemetry.flow,
                            modifier = Modifier.weight(1f),
                        )
                    }
                    // Compact 2-bar TTFB vs Download breakdown
                    if (totalMs > 0L) {
                        TtfbVsDownloadBar(
                            ttfbMs = ttfbMs,
                            downloadMs = downloadMs,
                            totalMs = totalMs,
                        )
                    }
                }
            }
        }

        item(key = "request_summary", contentType = "overview_summary") {
            InspectorCard(
                title = "请求摘要",
                icon = Icons.Outlined.Http,
                tint = methodColor,
                trailing = {
                    Row(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                        SurgeQuietAction(
                            text = "复制 cURL",
                            icon = Icons.Outlined.Terminal,
                            tint = telemetry.flow,
                            onClick = {
                                haptics.tick()
                                val curl = HttpExportFormatter.formatCurl(detail, requestBody)
                                clipboard.setText(AnnotatedString(curl))
                                onCopied("已复制 cURL 命令")
                            },
                        )
                        SurgeQuietAction(
                            text = "URL",
                            icon = Icons.Outlined.ContentCopy,
                            onClick = {
                                haptics.tick()
                                clipboard.setText(AnnotatedString(s.url))
                                onCopied("已复制 URL")
                            },
                        )
                    }
                },
            ) {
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

        if (queryParams.isNotEmpty()) {
            item(key = "overview_query_params", contentType = "overview_query") {
                QueryParamsCard(
                    params = queryParams,
                    onCopyParam = { name, value ->
                        haptics.tick()
                        clipboard.setText(AnnotatedString(value.ifEmpty { name }))
                        onCopied("已复制参数 $name")
                    },
                )
            }
        }

        detail.route?.let { route ->
            item(key = "overview_route", contentType = "overview_route") {
                InspectorCard("分流路由", Icons.AutoMirrored.Outlined.AltRoute, tint = telemetry.flow) {
                    MetaLine("命中规则", listOf(route.rule, route.rulePayload).filter { it.isNotBlank() }.joinToString(", ").ifBlank { "—" })
                    MetaLine("策略链", route.chains.asReversed().joinToString(" → ").ifBlank { "—" })
                }
            }
        }

        if (detail.actions.isNotEmpty()) {
            item(key = "overview_actions", contentType = "overview_actions") {
                InspectorCard("改写与脚本动作 (${detail.actions.size})", Icons.Outlined.AutoFixHigh, tint = telemetry.encrypted) {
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
private fun TtfbVsDownloadBar(
    ttfbMs: Long,
    downloadMs: Long,
    totalMs: Long,
) {
    val telemetry = MaterialTheme.telemetryColors
    val trackColor = MaterialTheme.colorScheme.surfaceContainerHigh
    val ttfbColor = when {
        ttfbMs >= 400L -> telemetry.critical
        ttfbMs >= 150L -> telemetry.caution
        else -> telemetry.dns
    }
    val downloadColor = telemetry.flow
    val safeTotal = totalMs.coerceAtLeast(1L)

    Column(verticalArrangement = Arrangement.spacedBy(5.dp)) {
        Canvas(
            modifier = Modifier
                .fillMaxWidth()
                .height(6.dp),
        ) {
            val radius = CornerRadius(size.height / 2f, size.height / 2f)
            drawRoundRect(color = trackColor, size = size, cornerRadius = radius)
            val gap = 2.dp.toPx()
            val ttfbFrac = (ttfbMs.toFloat() / safeTotal.toFloat()).coerceIn(0f, 1f)
            val dlFrac = (downloadMs.toFloat() / safeTotal.toFloat()).coerceIn(0f, 1f)
            if (ttfbMs > 0L && downloadMs > 0L) {
                val availW = (size.width - gap).coerceAtLeast(0f)
                val ttfbW = (availW * ttfbFrac).coerceAtLeast(3.dp.toPx()).coerceAtMost(availW)
                val dlW = (availW - ttfbW).coerceAtLeast(0f)
                drawRoundRect(color = ttfbColor, size = Size(ttfbW, size.height), cornerRadius = radius)
                if (dlW > 0.5f) {
                    drawRoundRect(
                        color = downloadColor,
                        topLeft = Offset(ttfbW + gap, 0f),
                        size = Size(dlW, size.height),
                        cornerRadius = radius,
                    )
                }
            } else if (ttfbMs > 0L) {
                drawRoundRect(color = ttfbColor, size = Size(size.width * ttfbFrac, size.height), cornerRadius = radius)
            } else if (downloadMs > 0L) {
                drawRoundRect(color = downloadColor, size = Size(size.width * dlFrac, size.height), cornerRadius = radius)
            }
        }
        Row(
            modifier = Modifier.fillMaxWidth(),
            horizontalArrangement = Arrangement.SpaceBetween,
        ) {
            Text(
                text = "首包等待 ${Formatters.formatElapsedMs(ttfbMs)}",
                style = MaterialTheme.typography.labelSmall,
                color = ttfbColor,
            )
            Text(
                text = "正文传输 ${Formatters.formatElapsedMs(downloadMs)}",
                style = MaterialTheme.typography.labelSmall,
                color = downloadColor,
            )
        }
    }
}

@Composable
private fun HeadersAndBodyTab(
    isResponse: Boolean,
    url: String,
    headers: Map<String, List<String>>,
    body: MitmBodyPayload?,
    decodedInspector: DecodedInspectorBody?,
    graphQl: ParsedGraphQl?,
    bodyLoading: Boolean,
    onReloadBody: () -> Unit,
    onCopied: (String) -> Unit,
) {
    val clipboard = LocalClipboardManager.current
    val haptics = LocalHapticFeedback.current
    val telemetry = MaterialTheme.telemetryColors
    val syntax = MaterialTheme.syntaxColors
    val matchBg = telemetry.caution.copy(alpha = 0.28f)
    val matchFg = MaterialTheme.colorScheme.onSurface

    val decoded = decodedInspector?.decoded
    val jsonRoot = decodedInspector?.jsonRoot
    val imagePreview = decodedInspector?.imagePreview

    val queryParams = remember(url, isResponse) {
        if (isResponse) emptyList() else HttpInspectorFormatters.parseQueryParams(url)
    }
    val cookies = remember(headers, isResponse) {
        if (isResponse) {
            HttpInspectorFormatters.parseResponseCookies(headers)
        } else {
            HttpInspectorFormatters.parseRequestCookies(headers)
        }
    }

    // 0 = 格式化, 1 = 树形 (only when jsonRoot != null), 2 = 原文
    var jsonViewMode by remember(body) {
        mutableIntStateOf(if (decoded?.autoPrettyApplied == false) 2 else 0)
    }
    LaunchedEffect(decoded?.autoPrettyApplied) {
        if (decoded != null && !decoded.autoPrettyApplied && jsonViewMode == 0) {
            jsonViewMode = 2
        }
    }
    val isTreeMode = jsonRoot != null && jsonViewMode == 1
    val formatEnabled = jsonViewMode == 0

    var bodySearchOpen by remember(body) { mutableStateOf(false) }
    var bodySearch by remember(body) { mutableStateOf("") }

    // Off-main-thread JSON tree flattening when tree mode is active
    val expanded = remember(jsonRoot) { mutableStateMapOf<String, Boolean>("$" to true) }
    var expandVersion by remember(jsonRoot) { mutableIntStateOf(0) }
    val flattenedTree by produceState<FlattenedJsonTree?>(
        initialValue = null,
        key1 = jsonRoot,
        key2 = expandVersion,
        key3 = isTreeMode,
    ) {
        value = if (jsonRoot == null || !isTreeMode) {
            null
        } else {
            val expandedSnapshot = expanded.toMap()
            withContext(Dispatchers.Default) {
                flattenJsonTree(root = jsonRoot, expanded = expandedSnapshot, maxNodes = MAX_JSON_TREE_NODES)
            }
        }
    }

    // Off-main-thread optional pretty-print when toggled on for large (>128 KB) JSON
    val displayText by produceState(initialValue = "", decoded, formatEnabled) {
        val d = decoded
        value = if (d == null) {
            ""
        } else if (!formatEnabled || !d.isJson) {
            d.rawText
        } else if (d.autoPrettyApplied) {
            d.formattedText
        } else {
            withContext(Dispatchers.Default) {
                HttpInspectorFormatters.prettyPrintJsonOrNull(d.rawText) ?: d.rawText
            }
        }
    }

    // Virtualized 40-line body chunks computed off main thread
    val chunks by produceState<List<String>>(initialValue = emptyList(), displayText, isTreeMode) {
        value = if (displayText.isEmpty() || isTreeMode) {
            emptyList()
        } else {
            withContext(Dispatchers.Default) {
                HttpInspectorFormatters.chunkBodyLines(displayText, BODY_CHUNK_LINES)
            }
        }
    }
    val matchCount = remember(chunks, bodySearch) {
        HttpInspectorFormatters.countSearchMatches(chunks, bodySearch)
    }
    val headerEntries = remember(headers) { headers.entries.toList() }

    val showingChunks = !isTreeMode && imagePreview == null && chunks.isNotEmpty()
    val showingTree = isTreeMode && imagePreview == null && flattenedTree != null
    val hasTrailingItems = showingChunks || showingTree

    LazyColumn(
        modifier = Modifier.fillMaxSize(),
        contentPadding = PaddingValues(start = 16.dp, end = 16.dp, top = 8.dp, bottom = ListBottomPadding),
    ) {
        if (queryParams.isNotEmpty()) {
            item(key = "tab_query_params", contentType = "query_params") {
                QueryParamsCard(
                    params = queryParams,
                    onCopyParam = { name, value ->
                        haptics.tick()
                        clipboard.setText(AnnotatedString(value.ifEmpty { name }))
                        onCopied("已复制参数 $name")
                    },
                )
                Spacer(Modifier.height(16.dp))
            }
        }

        if (cookies.isNotEmpty()) {
            item(key = "tab_cookies", contentType = "cookies") {
                CookiesCard(
                    title = if (isResponse) "Set-Cookie (${cookies.size})" else "Cookies (${cookies.size})",
                    cookies = cookies,
                    onCopyCookie = { name, value ->
                        haptics.tick()
                        clipboard.setText(AnnotatedString(value.ifEmpty { name }))
                        onCopied("已复制 Cookie $name")
                    },
                )
                Spacer(Modifier.height(16.dp))
            }
        }

        if (graphQl != null) {
            item(key = "tab_graphql", contentType = "graphql") {
                GraphQlCard(
                    gql = graphQl,
                    onCopy = { label, text ->
                        haptics.tick()
                        clipboard.setText(AnnotatedString(text))
                        onCopied("已复制 $label")
                    },
                )
                Spacer(Modifier.height(16.dp))
            }
        }

        item(key = "headers_card", contentType = "headers") {
            InspectorCard(
                title = "Headers (${headers.size})",
                icon = Icons.AutoMirrored.Outlined.ListAlt,
                trailing = {
                    if (headers.isNotEmpty()) {
                        SurgeQuietAction(
                            text = "复制",
                            icon = Icons.Outlined.ContentCopy,
                            onClick = {
                                haptics.tick()
                                val text = headerEntries.joinToString("\n") { (k, v) -> "$k: ${v.joinToString(", ")}" }
                                clipboard.setText(AnnotatedString(text))
                                onCopied("已复制 ${headers.size} 条 Header")
                            },
                        )
                    }
                },
            ) {
                if (headers.isEmpty()) {
                    Text("无 Header", style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
                } else {
                    SelectionContainer {
                        Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                            headerEntries.forEachIndexed { idx, (name, values) ->
                                Column(verticalArrangement = Arrangement.spacedBy(2.dp)) {
                                    Text(
                                        text = name,
                                        style = MaterialTheme.typography.labelSmall,
                                        fontWeight = FontWeight.SemiBold,
                                        color = syntax.key,
                                    )
                                    Text(
                                        text = values.joinToString(", "),
                                        style = MaterialTheme.typography.bodySmall,
                                        fontFamily = FontFamily.Monospace,
                                    )
                                }
                                if (idx < headerEntries.lastIndex) SurgeIndentedDivider(start = 0.dp, end = 0.dp)
                            }
                        }
                    }
                }
            }
            Spacer(Modifier.height(16.dp))
        }

        // Body header + controls (joined seamlessly with virtualized chunks / tree rows via surgeGroupedRow)
        item(key = "body_header", contentType = "body_header") {
            Column(
                modifier = Modifier.surgeGroupedRow(isFirst = true, isLast = !hasTrailingItems),
            ) {
                SurgeCardHeader(
                    title = when {
                        imagePreview != null -> "Body · 图片"
                        decoded?.isJson == true -> "Body · JSON"
                        else -> "Body"
                    },
                    icon = Icons.Outlined.DataObject,
                    tint = if (decoded?.isJson == true || imagePreview != null) telemetry.flow else Color.Unspecified,
                    trailing = {
                        Row(
                            verticalAlignment = Alignment.CenterVertically,
                            horizontalArrangement = Arrangement.spacedBy(6.dp),
                        ) {
                            if (decoded?.isJson == true && jsonRoot == null) {
                                SurgeQuietAction(
                                    text = if (formatEnabled) "原文" else "格式化",
                                    icon = Icons.Outlined.Code,
                                    onClick = {
                                        haptics.tick()
                                        jsonViewMode = if (formatEnabled) 2 else 0
                                    },
                                )
                            }
                            if (displayText.isNotEmpty() && !isTreeMode) {
                                SurgeQuietAction(
                                    text = if (bodySearchOpen) "收起" else "查找",
                                    icon = Icons.Outlined.Search,
                                    tint = if (bodySearchOpen) MaterialTheme.colorScheme.primary else MaterialTheme.colorScheme.onSurfaceVariant,
                                    onClick = {
                                        bodySearchOpen = !bodySearchOpen
                                        if (!bodySearchOpen) bodySearch = ""
                                    },
                                )
                            }
                            if (displayText.isNotEmpty()) {
                                SurgeQuietAction(
                                    text = "复制",
                                    icon = Icons.Outlined.ContentCopy,
                                    onClick = {
                                        haptics.tick()
                                        clipboard.setText(AnnotatedString(displayText))
                                        onCopied("已复制正文 (${Formatters.formatBytes(displayText.length.toLong())})")
                                    },
                                )
                            }
                        }
                    },
                )
                SurgeIndentedDivider(start = 16.dp)

                if (jsonRoot != null && imagePreview == null) {
                    SurgePillSegments(
                        options = JSON_VIEW_MODES.indices.toList(),
                        selected = jsonViewMode,
                        label = JSON_VIEW_MODES::get,
                        modifier = Modifier.padding(start = 16.dp, end = 16.dp, top = 10.dp, bottom = 4.dp),
                        onSelect = { next ->
                            haptics.tick()
                            jsonViewMode = next
                            if (next == 1) {
                                bodySearchOpen = false
                                bodySearch = ""
                            }
                        },
                    )
                }

                if (bodySearchOpen && displayText.isNotEmpty() && !isTreeMode) {
                    Column(
                        modifier = Modifier.padding(horizontal = 16.dp, vertical = 10.dp),
                        verticalArrangement = Arrangement.spacedBy(6.dp),
                    ) {
                        SurgeSearchBar(
                            query = bodySearch,
                            placeholder = "在正文中查找关键字",
                            onCard = true,
                            onChange = { bodySearch = it },
                        )
                        if (bodySearch.isNotBlank()) {
                            Text(
                                text = if (matchCount > 0) "匹配 $matchCount 处" else "未找到匹配内容",
                                style = MaterialTheme.typography.labelSmall,
                                color = if (matchCount > 0) telemetry.healthy else MaterialTheme.colorScheme.onSurfaceVariant,
                                modifier = Modifier.padding(start = 4.dp),
                            )
                        }
                    }
                }

                val note = decodedInspector?.combinedNote.orEmpty()
                if (note.isNotBlank()) {
                    Surface(
                        shape = SurgeInsetShape,
                        color = telemetry.caution.copy(alpha = SurgeAlpha.Tint),
                        modifier = Modifier
                            .fillMaxWidth()
                            .padding(start = 16.dp, end = 16.dp, top = 10.dp, bottom = if (hasTrailingItems) 4.dp else 12.dp),
                    ) {
                        Text(
                            text = note,
                            style = MaterialTheme.typography.labelSmall,
                            color = telemetry.caution,
                            modifier = Modifier.padding(8.dp),
                        )
                    }
                }

                if (imagePreview != null) {
                    Column(
                        modifier = Modifier
                            .fillMaxWidth()
                            .padding(horizontal = 16.dp, vertical = 12.dp),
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
                } else if (!hasTrailingItems) {
                    Column(modifier = Modifier.padding(horizontal = 16.dp, vertical = 12.dp)) {
                        when {
                            bodyLoading || (body != null && decoded == null) -> Text(
                                text = "正在读取并解析正文…",
                                style = MaterialTheme.typography.bodySmall,
                                color = MaterialTheme.colorScheme.onSurfaceVariant,
                            )

                            body == null -> {
                                Text(
                                    text = "没有正文，或正文已被较新的内容替换。",
                                    style = MaterialTheme.typography.bodySmall,
                                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                                )
                                Spacer(Modifier.height(8.dp))
                                SurgePillButton("重试加载", onReloadBody)
                            }

                            isTreeMode && flattenedTree == null -> Text(
                                text = "正在构建 JSON 树…",
                                style = MaterialTheme.typography.bodySmall,
                                color = MaterialTheme.colorScheme.onSurfaceVariant,
                            )

                            else -> Text(
                                text = "(空正文)",
                                style = MaterialTheme.typography.bodySmall,
                                color = MaterialTheme.colorScheme.onSurfaceVariant,
                            )
                        }
                    }
                }
            }
        }

        // Virtualized collapsible JSON tree rows
        if (showingTree && flattenedTree != null) {
            val tree = flattenedTree!!
            itemsIndexed(
                items = tree.rows,
                key = { _, row -> "json_node:${row.path}" },
                contentType = { _, _ -> "json_tree_row" },
            ) { idx, row ->
                val isLastRow = !tree.truncated && idx == tree.rows.lastIndex
                Column(
                    modifier = Modifier
                        .surgeGroupedRow(isFirst = false, isLast = isLastRow)
                        .padding(
                            top = if (idx == 0) 6.dp else 0.dp,
                            bottom = if (isLastRow) 10.dp else 0.dp,
                        ),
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
                item(key = "json_truncated", contentType = "json_tree_footer") {
                    Column(
                        modifier = Modifier
                            .surgeGroupedRow(isFirst = false, isLast = true)
                            .padding(horizontal = 16.dp, vertical = 10.dp),
                    ) {
                        Text(
                            text = "…已达到树形展示上限（$MAX_JSON_TREE_NODES 项），可切换「格式化」查看完整内容",
                            style = MaterialTheme.typography.labelSmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                        )
                    }
                }
            }
        }

        // Virtualized 40-line syntax-highlighted body chunks
        if (showingChunks) {
            val isJson = decoded?.isJson == true
            itemsIndexed(
                items = chunks,
                key = { idx, _ -> "body_chunk_$idx" },
                contentType = { _, _ -> "body_chunk" },
            ) { idx, chunk ->
                val isLastChunk = idx == chunks.lastIndex
                val highlighted = remember(chunk, syntax, isJson, bodySearch, matchBg, matchFg) {
                    HttpInspectorFormatters.highlightChunk(
                        chunk = chunk,
                        syntax = syntax,
                        isJson = isJson,
                        searchQuery = bodySearch,
                        matchBackground = matchBg,
                        matchForeground = matchFg,
                    )
                }
                Column(
                    modifier = Modifier
                        .surgeGroupedRow(isFirst = false, isLast = isLastChunk)
                        .padding(
                            start = 16.dp,
                            end = 16.dp,
                            top = if (idx == 0) 10.dp else 0.dp,
                            bottom = if (isLastChunk) 14.dp else 0.dp,
                        ),
                ) {
                    SelectionContainer {
                        Text(
                            text = highlighted,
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
private fun JsonTreeRowItem(
    row: FlattenedJsonNode,
    onToggle: (() -> Unit)?,
) {
    val syntax = MaterialTheme.syntaxColors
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
                        withStyle(SpanStyle(color = syntax.key, fontWeight = FontWeight.Medium)) {
                            append(if (row.label.startsWith("[")) row.label else "\"${row.label}\"")
                        }
                        withStyle(SpanStyle(color = syntax.punct)) { append(": ") }
                    }
                    withStyle(SpanStyle(color = syntax.punct)) { append(row.displayValue) }
                },
                style = MaterialTheme.typography.bodySmall,
                fontFamily = FontFamily.Monospace,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
            )
        }
    } else {
        val valColor = when (row.kind) {
            JsonValueKind.STRING -> syntax.string
            JsonValueKind.NUMBER_OR_BOOL -> {
                if (row.displayValue == "true" || row.displayValue == "false") syntax.bool else syntax.number
            }
            JsonValueKind.NULL -> syntax.bool
            else -> mutedColor
        }
        SelectionContainer {
            Text(
                text = buildAnnotatedString {
                    if (row.label != null) {
                        withStyle(SpanStyle(color = syntax.key, fontWeight = FontWeight.Medium)) {
                            append(if (row.label.startsWith("[")) row.label else "\"${row.label}\"")
                        }
                        withStyle(SpanStyle(color = syntax.punct)) { append(": ") }
                    }
                    withStyle(SpanStyle(color = valColor)) { append(row.displayValue) }
                },
                style = MaterialTheme.typography.bodySmall,
                fontFamily = FontFamily.Monospace,
                modifier = Modifier.padding(start = 32.dp + indentDp, end = 12.dp, top = 5.dp, bottom = 5.dp),
            )
        }
    }
}

@Composable
private fun QueryParamsCard(
    params: List<ParsedQueryParam>,
    onCopyParam: (name: String, value: String) -> Unit,
) {
    val telemetry = MaterialTheme.telemetryColors
    val syntax = MaterialTheme.syntaxColors
    InspectorCard("Query 参数 (${params.size})", Icons.Outlined.Link, tint = telemetry.dns) {
        Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
            params.forEachIndexed { idx, p ->
                Row(
                    modifier = Modifier
                        .fillMaxWidth()
                        .clickable { onCopyParam(p.name, p.value) },
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    Column(modifier = Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(2.dp)) {
                        Text(
                            text = p.name,
                            style = MaterialTheme.typography.labelSmall,
                            fontWeight = FontWeight.SemiBold,
                            color = syntax.key,
                        )
                        Text(
                            text = p.value.ifEmpty { "(空)" },
                            style = MaterialTheme.typography.bodySmall,
                            fontFamily = FontFamily.Monospace,
                            color = if (p.value.isEmpty()) MaterialTheme.colorScheme.onSurfaceVariant else MaterialTheme.colorScheme.onSurface,
                        )
                    }
                    Spacer(Modifier.width(8.dp))
                    Icon(
                        imageVector = Icons.Outlined.ContentCopy,
                        contentDescription = "复制参数",
                        tint = MaterialTheme.colorScheme.onSurfaceVariant.copy(alpha = SurgeAlpha.Disabled),
                        modifier = Modifier.size(15.dp),
                    )
                }
                if (idx < params.lastIndex) SurgeIndentedDivider(start = 0.dp, end = 0.dp)
            }
        }
    }
}

@Composable
private fun CookiesCard(
    title: String,
    cookies: List<ParsedCookie>,
    onCopyCookie: (name: String, value: String) -> Unit,
) {
    val telemetry = MaterialTheme.telemetryColors
    val syntax = MaterialTheme.syntaxColors
    InspectorCard(title, Icons.Outlined.Cookie, tint = telemetry.caution) {
        Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
            cookies.forEachIndexed { idx, c ->
                Row(
                    modifier = Modifier
                        .fillMaxWidth()
                        .clickable { onCopyCookie(c.name, c.value) },
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    Column(modifier = Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(2.dp)) {
                        Text(
                            text = c.name,
                            style = MaterialTheme.typography.labelSmall,
                            fontWeight = FontWeight.SemiBold,
                            color = syntax.key,
                        )
                        Text(
                            text = c.value.ifEmpty { "(空)" },
                            style = MaterialTheme.typography.bodySmall,
                            fontFamily = FontFamily.Monospace,
                            maxLines = 3,
                            overflow = TextOverflow.Ellipsis,
                        )
                        if (c.attributes.isNotBlank()) {
                            Text(
                                text = c.attributes,
                                style = MaterialTheme.typography.labelSmall,
                                color = MaterialTheme.colorScheme.onSurfaceVariant,
                            )
                        }
                    }
                    Spacer(Modifier.width(8.dp))
                    Icon(
                        imageVector = Icons.Outlined.ContentCopy,
                        contentDescription = "复制 Cookie",
                        tint = MaterialTheme.colorScheme.onSurfaceVariant.copy(alpha = SurgeAlpha.Disabled),
                        modifier = Modifier.size(15.dp),
                    )
                }
                if (idx < cookies.lastIndex) SurgeIndentedDivider(start = 0.dp, end = 0.dp)
            }
        }
    }
}

@Composable
private fun GraphQlCard(
    gql: ParsedGraphQl,
    onCopy: (label: String, text: String) -> Unit,
) {
    val telemetry = MaterialTheme.telemetryColors
    val syntax = MaterialTheme.syntaxColors
    InspectorCard(
        title = gql.operationName?.let { "GraphQL · $it" } ?: "GraphQL 请求",
        icon = Icons.Outlined.Code,
        tint = telemetry.encrypted,
        trailing = {
            SurgeQuietAction(
                text = "复制 Query",
                icon = Icons.Outlined.ContentCopy,
                tint = telemetry.encrypted,
                onClick = { onCopy("GraphQL Query", gql.query) },
            )
        },
    ) {
        Text("Query", style = MaterialTheme.typography.labelSmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
        Spacer(Modifier.height(4.dp))
        Surface(
            shape = SurgeInsetShape,
            color = MaterialTheme.colorScheme.surfaceContainerHigh,
            modifier = Modifier.fillMaxWidth(),
        ) {
            SelectionContainer {
                Text(
                    text = gql.query,
                    style = MaterialTheme.typography.bodySmall,
                    fontFamily = FontFamily.Monospace,
                    modifier = Modifier.padding(10.dp),
                )
            }
        }
        val vars = gql.variablesJson
        if (!vars.isNullOrBlank()) {
            Spacer(Modifier.height(10.dp))
            Row(
                modifier = Modifier.fillMaxWidth(),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.SpaceBetween,
            ) {
                Text("Variables", style = MaterialTheme.typography.labelSmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
                SurgeQuietAction(
                    text = "复制",
                    icon = Icons.Outlined.ContentCopy,
                    onClick = { onCopy("GraphQL Variables", vars) },
                )
            }
            Spacer(Modifier.height(4.dp))
            val highlightedVars = remember(vars, syntax) {
                HttpInspectorFormatters.highlightChunk(vars, syntax, isJson = true)
            }
            Surface(
                shape = SurgeInsetShape,
                color = MaterialTheme.colorScheme.surfaceContainerHigh,
                modifier = Modifier.fillMaxWidth(),
            ) {
                SelectionContainer {
                    Text(
                        text = highlightedVars,
                        style = MaterialTheme.typography.bodySmall,
                        fontFamily = FontFamily.Monospace,
                        modifier = Modifier.padding(10.dp),
                    )
                }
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
private fun ExchangeMetricTile(
    label: String,
    value: String,
    accent: Color,
    modifier: Modifier = Modifier,
) {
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
                color = accent,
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
