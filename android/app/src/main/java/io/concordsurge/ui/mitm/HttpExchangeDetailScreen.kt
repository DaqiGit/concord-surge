package io.concordsurge.ui.mitm

import androidx.compose.animation.AnimatedContent
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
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
import androidx.compose.material.icons.outlined.Http
import androidx.compose.material.icons.outlined.Link
import androidx.compose.material.icons.outlined.Search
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
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.produceState
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.CornerRadius
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.platform.LocalClipboardManager
import androidx.compose.ui.platform.LocalHapticFeedback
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
import kotlinx.coroutines.withContext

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
    onClearBodies: () -> Unit = {},
) {
    var selectedTab by rememberSaveable(exchangeId) { mutableIntStateOf(0) }
    val reducedMotion = LocalReducedMotion.current

    // Free decoded/raw exchange body payloads immediately when leaving this inspector.
    DisposableEffect(exchangeId) {
        onDispose { onClearBodies() }
    }

    LaunchedEffect(selectedTab, exchangeId) {
        if (selectedTab == 1 && requestBody == null) {
            onLoadBody(exchangeId, false)
        } else if (selectedTab == 2 && responseBody == null) {
            onLoadBody(exchangeId, true)
        }
    }

    // Decode request body off main thread once available (shared by cURL + GraphQL badge + Request tab).
    val decodedRequestBody by produceState<DecodedBodyResult?>(initialValue = null, requestBody) {
        value = if (requestBody == null) {
            null
        } else {
            withContext(Dispatchers.Default) { HttpInspectorFormatters.decodeBody(requestBody) }
        }
    }
    val decodedResponseBody by produceState<DecodedBodyResult?>(initialValue = null, responseBody) {
        value = if (responseBody == null) {
            null
        } else {
            withContext(Dispatchers.Default) { HttpInspectorFormatters.decodeBody(responseBody) }
        }
    }

    val graphQl by produceState<ParsedGraphQl?>(initialValue = null, detail, decodedRequestBody) {
        val d = detail
        val rb = decodedRequestBody
        value = if (d == null || rb == null || rb.isBinary || rb.rawText.isEmpty()) {
            null
        } else {
            withContext(Dispatchers.Default) {
                HttpInspectorFormatters.parseGraphQl(d.summary.method, rb.rawText)
            }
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
                        detail = detail,
                        requestBodyText = decodedRequestBody?.takeIf { !it.isBinary }?.rawText,
                        graphQl = graphQl,
                        onCopied = onCopied,
                    )

                    1 -> HeadersAndBodyTab(
                        isResponse = false,
                        url = detail.summary.url,
                        headers = detail.requestHeaders,
                        body = requestBody,
                        decoded = decodedRequestBody,
                        graphQl = graphQl,
                        bodyLoading = bodyLoading,
                        onReloadBody = { onLoadBody(exchangeId, false) },
                        onCopied = onCopied,
                    )

                    else -> HeadersAndBodyTab(
                        isResponse = true,
                        url = detail.summary.url,
                        headers = detail.responseHeaders.orEmpty(),
                        body = responseBody,
                        decoded = decodedResponseBody,
                        graphQl = null,
                        bodyLoading = bodyLoading,
                        onReloadBody = { onLoadBody(exchangeId, true) },
                        onCopied = onCopied,
                    )
                }
            }
        }
    }
}

@Composable
private fun OverviewTab(
    detail: MitmExchangeDetail,
    requestBodyText: String?,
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
                                val curl = HttpInspectorFormatters.buildCurlCommand(detail, requestBodyText)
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
    decoded: DecodedBodyResult?,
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

    var formatEnabled by remember(body) { mutableStateOf(decoded?.autoPrettyApplied ?: true) }
    LaunchedEffect(decoded?.autoPrettyApplied) {
        if (decoded != null) formatEnabled = decoded.autoPrettyApplied
    }
    var bodySearchOpen by remember(body) { mutableStateOf(false) }
    var bodySearch by remember(body) { mutableStateOf("") }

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
    val chunks by produceState<List<String>>(initialValue = emptyList(), displayText) {
        value = if (displayText.isEmpty()) {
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

        // Body header + controls (joined seamlessly with virtualized chunks via surgeGroupedRow)
        val hasChunks = chunks.isNotEmpty()
        item(key = "body_header", contentType = "body_header") {
            Column(
                modifier = Modifier.surgeGroupedRow(isFirst = true, isLast = !hasChunks),
            ) {
                SurgeCardHeader(
                    title = if (decoded?.isJson == true) "Body · JSON" else "Body",
                    icon = Icons.Outlined.DataObject,
                    tint = if (decoded?.isJson == true) telemetry.flow else Color.Unspecified,
                    trailing = {
                        Row(
                            verticalAlignment = Alignment.CenterVertically,
                            horizontalArrangement = Arrangement.spacedBy(6.dp),
                        ) {
                            if (decoded?.isJson == true) {
                                SurgeQuietAction(
                                    text = if (formatEnabled) "原文" else "格式化",
                                    icon = Icons.Outlined.Code,
                                    onClick = {
                                        haptics.tick()
                                        formatEnabled = !formatEnabled
                                    },
                                )
                            }
                            if (displayText.isNotEmpty()) {
                                SurgeQuietAction(
                                    text = if (bodySearchOpen) "收起" else "查找",
                                    icon = Icons.Outlined.Search,
                                    tint = if (bodySearchOpen) MaterialTheme.colorScheme.primary else MaterialTheme.colorScheme.onSurfaceVariant,
                                    onClick = {
                                        bodySearchOpen = !bodySearchOpen
                                        if (!bodySearchOpen) bodySearch = ""
                                    },
                                )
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

                if (bodySearchOpen && displayText.isNotEmpty()) {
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

                val note = decoded?.note.orEmpty()
                if (note.isNotBlank()) {
                    Surface(
                        shape = SurgeInsetShape,
                        color = telemetry.caution.copy(alpha = SurgeAlpha.Tint),
                        modifier = Modifier
                            .fillMaxWidth()
                            .padding(start = 16.dp, end = 16.dp, top = 10.dp, bottom = if (hasChunks) 4.dp else 12.dp),
                    ) {
                        Text(
                            text = note,
                            style = MaterialTheme.typography.labelSmall,
                            color = telemetry.caution,
                            modifier = Modifier.padding(8.dp),
                        )
                    }
                }

                if (!hasChunks) {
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

        // Virtualized 40-line syntax-highlighted body chunks
        if (hasChunks) {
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
