package io.concordsurge.ui.diagnostics

import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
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
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.outlined.Rule
import androidx.compose.material.icons.outlined.Apps
import androidx.compose.material.icons.outlined.CheckCircle
import androidx.compose.material.icons.outlined.Close
import androidx.compose.material.icons.outlined.Dns
import androidx.compose.material.icons.outlined.ErrorOutline
import androidx.compose.material.icons.outlined.Hub
import androidx.compose.material.icons.outlined.Info
import androidx.compose.material.icons.outlined.PlayArrow
import androidx.compose.material.icons.outlined.TravelExplore
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableLongStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalHapticFeedback
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import io.concordsurge.data.AppInfoCache
import io.concordsurge.data.AppVisualInfo
import io.concordsurge.data.InstalledApp
import io.concordsurge.data.ProxyConfigLineFormatter
import io.concordsurge.data.ProxyHttpProbeResult
import io.concordsurge.ui.ConcordSheet
import io.concordsurge.ui.EmptyState
import io.concordsurge.ui.ListBottomPadding
import io.concordsurge.ui.MiniTag
import io.concordsurge.ui.SurgeCardHeader
import io.concordsurge.ui.SurgeCardSurface
import io.concordsurge.ui.SurgeChevron
import io.concordsurge.ui.SurgeIndentedDivider
import io.concordsurge.ui.SurgeInsetGroup
import io.concordsurge.ui.SurgeKeyValueRow
import io.concordsurge.ui.SurgePillButton
import io.concordsurge.ui.SurgePillSegments
import io.concordsurge.ui.SurgeQuietAction
import io.concordsurge.ui.SurgeSearchBar
import io.concordsurge.ui.SurgeSecondaryPage
import io.concordsurge.ui.SurgeTextField
import io.concordsurge.ui.rules.QuickAddRuleSheet
import io.concordsurge.ui.rules.QuickRuleTargetContext
import io.concordsurge.ui.theme.ConcordShapes
import io.concordsurge.ui.theme.SurgeHaptics.tick
import io.concordsurge.ui.theme.SurgeRadius
import io.concordsurge.ui.theme.SurgeSpacing
import kotlinx.coroutines.Job
import kotlinx.coroutines.async
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.launch

private data class RouteTestSnapshot(
    val parsed: ParsedRouteTarget,
    val protocol: RouteTestProtocol,
    val process: String?,
)

@OptIn(ExperimentalLayoutApi::class)
@Composable
fun RouteTesterScreen(
    installedApps: List<InstalledApp>?,
    appInfoCache: AppInfoCache,
    availableTargets: List<String>,
    mitmEnabled: Boolean,
    onBack: () -> Unit,
    onMatchRoute: suspend (RouteMatchRequest) -> Result<RouteMatchResultModel>,
    onTraceDns: suspend (name: String, qtype: String) -> Result<DnsTraceResultModel>,
    onProbeHttp: suspend (proxyName: String, url: String) -> Result<ProxyHttpProbeResult>,
    onAddPermanentRule: (String) -> Unit,
    onAddTemporaryRule: (String) -> Unit,
    onBypassApp: (String) -> Unit,
) {
    val scope = rememberCoroutineScope()
    val haptics = LocalHapticFeedback.current

    var rawInput by rememberSaveable { mutableStateOf("") }
    var protocol by rememberSaveable { mutableStateOf(RouteTestProtocol.TCP) }
    var selectedPackage by rememberSaveable { mutableStateOf<String?>(null) }
    var selectedAppLabel by rememberSaveable { mutableStateOf<String?>(null) }
    var appPickerOpen by remember { mutableStateOf(false) }

    var testing by remember { mutableStateOf(false) }
    var inputError by remember { mutableStateOf<String?>(null) }
    var testGeneration by remember { mutableLongStateOf(0L) }
    var activeTestJob by remember { mutableStateOf<Job?>(null) }
    var activeHttpJob by remember { mutableStateOf<Job?>(null) }

    var committedSnapshot by remember { mutableStateOf<RouteTestSnapshot?>(null) }
    var routeResult by remember { mutableStateOf<RouteMatchResultModel?>(null) }
    var routeError by remember { mutableStateOf<String?>(null) }
    var dnsResult by remember { mutableStateOf<DnsTraceResultModel?>(null) }
    var dnsError by remember { mutableStateOf<String?>(null) }

    var httpProbing by remember { mutableStateOf(false) }
    var httpResult by remember { mutableStateOf<ProxyHttpProbeResult?>(null) }
    var httpError by remember { mutableStateOf<String?>(null) }

    var quickRuleTarget by remember { mutableStateOf<QuickRuleTargetContext?>(null) }

    var selectedAppVisual by remember(selectedPackage) {
        mutableStateOf(selectedPackage?.let { appInfoCache.getCached(it) })
    }
    LaunchedEffect(selectedPackage) {
        val pkg = selectedPackage
        selectedAppVisual = if (pkg.isNullOrBlank()) null else appInfoCache.load(pkg)
    }

    fun runTest() {
        val parsed = RouteTesterParser.parseTarget(rawInput)
        if (parsed == null) {
            inputError = "请输入有效的域名、IP[:端口] 或 URL"
            return
        }
        // Cancel any previous route test & HTTP probe and advance generation to prevent stale commits.
        activeTestJob?.cancel()
        activeHttpJob?.cancel()
        activeHttpJob = null
        val myGen = testGeneration + 1L
        testGeneration = myGen

        val frozen = RouteTestSnapshot(
            parsed = parsed,
            protocol = protocol,
            process = selectedPackage,
        )
        inputError = null
        committedSnapshot = null
        routeResult = null
        routeError = null
        dnsResult = null
        dnsError = null
        httpProbing = false
        httpResult = null
        httpError = null
        testing = true

        activeTestJob = scope.launch {
            val request = RouteMatchRequest(
                target = frozen.parsed.host,
                port = frozen.parsed.port,
                protocol = frozen.protocol,
                process = frozen.process,
                sni = if (frozen.parsed.scheme == "https" && !ProxyConfigLineFormatter.isIpLiteral(frozen.parsed.host)) frozen.parsed.host else null,
                httpHost = if (frozen.parsed.scheme == "http" && !ProxyConfigLineFormatter.isIpLiteral(frozen.parsed.host)) frozen.parsed.host else null,
                resolve = true,
                explain = true,
            )
            val (routeRes, dnsRes) = coroutineScope {
                val routeDeferred = async { onMatchRoute(request) }
                val dnsDeferred = async { onTraceDns(frozen.parsed.host, "ALL") }
                routeDeferred.await() to dnsDeferred.await()
            }
            if (myGen != testGeneration) return@launch
            committedSnapshot = frozen
            routeRes
                .onSuccess { routeResult = it }
                .onFailure {
                    routeResult = null
                    routeError = it.message ?: "路由匹配失败"
                }
            dnsRes
                .onSuccess { dnsResult = it }
                .onFailure {
                    dnsResult = null
                    dnsError = it.message ?: "DNS 解析溯源失败"
                }
            testing = false
        }
    }

    fun runHttpProbeForResult() {
        if (testing) return
        val snap = committedSnapshot ?: return
        val match = routeResult ?: return
        val outbound = match.finalOutbound.trim()
        if (outbound.isEmpty()) return
        val myGen = testGeneration
        val url = RouteTesterParser.buildProbeUrl(snap.parsed)
        activeHttpJob?.cancel()
        httpProbing = true
        httpResult = null
        httpError = null
        activeHttpJob = scope.launch {
            val res = onProbeHttp(outbound, url)
            if (myGen != testGeneration) return@launch
            res
                .onSuccess { httpResult = it }
                .onFailure { httpError = it.message ?: "HTTP 探测失败" }
            httpProbing = false
        }
    }

    SurgeSecondaryPage(
        title = "路由测试",
        subtitle = "规则匹配与 DNS 解析溯源",
        onBack = onBack,
    ) { padding ->
        LazyColumn(
            modifier = Modifier
                .fillMaxSize()
                .padding(padding),
            contentPadding = PaddingValues(
                start = SurgeSpacing.md,
                end = SurgeSpacing.md,
                top = SurgeSpacing.xs,
                bottom = ListBottomPadding,
            ),
            verticalArrangement = Arrangement.spacedBy(SurgeSpacing.md),
        ) {
            // ---- Input Card ----
            item(key = "input") {
                SurgeCardSurface(modifier = Modifier.fillMaxWidth()) {
                    Column(
                        modifier = Modifier
                            .fillMaxWidth()
                            .padding(SurgeSpacing.cardPadding),
                        verticalArrangement = Arrangement.spacedBy(SurgeSpacing.sm),
                    ) {
                        SurgeTextField(
                            value = rawInput,
                            onValueChange = {
                                rawInput = it
                                if (inputError != null) inputError = null
                            },
                            label = "目标地址",
                            placeholder = "域名、IP[:端口] 或 URL（如 api.openai.com:443）",
                            supportingText = inputError ?: committedSnapshot?.parsed?.let { p ->
                                buildString {
                                    append("解析目标：${p.host}:${p.port}")
                                    p.scheme?.let { append(" · $it") }
                                }
                            },
                            isError = inputError != null,
                            singleLine = true,
                        )

                        SurgePillSegments(
                            options = RouteTestProtocol.entries,
                            selected = protocol,
                            label = { it.label },
                            onSelect = {
                                haptics.tick()
                                protocol = it
                            },
                        )

                        // Optional App Selector Row
                        Row(
                            modifier = Modifier
                                .fillMaxWidth()
                                .clip(ConcordShapes.tile)
                                .background(MaterialTheme.colorScheme.surfaceContainerHigh)
                                .clickable {
                                    haptics.tick()
                                    appPickerOpen = true
                                }
                                .padding(horizontal = 12.dp, vertical = 10.dp),
                            verticalAlignment = Alignment.CenterVertically,
                            horizontalArrangement = Arrangement.spacedBy(10.dp),
                        ) {
                            val visual = selectedAppVisual
                            if (visual?.icon != null) {
                                Image(
                                    bitmap = visual.icon,
                                    contentDescription = null,
                                    modifier = Modifier
                                        .size(24.dp)
                                        .clip(RoundedCornerShape(SurgeRadius.tag)),
                                )
                            } else {
                                Icon(
                                    imageVector = Icons.Outlined.Apps,
                                    contentDescription = null,
                                    tint = MaterialTheme.colorScheme.onSurfaceVariant,
                                    modifier = Modifier.size(20.dp),
                                )
                            }
                            Column(modifier = Modifier.weight(1f)) {
                                Text(
                                    text = selectedAppLabel ?: selectedPackage ?: "可选：按应用测试（匹配 PROCESS 规则）",
                                    style = MaterialTheme.typography.bodyMedium,
                                    color = if (selectedPackage != null) {
                                        MaterialTheme.colorScheme.onSurface
                                    } else {
                                        MaterialTheme.colorScheme.onSurfaceVariant
                                    },
                                    maxLines = 1,
                                    overflow = TextOverflow.Ellipsis,
                                )
                                if (selectedPackage != null && selectedAppLabel != null && selectedAppLabel != selectedPackage) {
                                    Text(
                                        text = selectedPackage!!,
                                        style = MaterialTheme.typography.labelSmall,
                                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                                        maxLines = 1,
                                        overflow = TextOverflow.Ellipsis,
                                    )
                                }
                            }
                            if (selectedPackage != null) {
                                Icon(
                                    imageVector = Icons.Outlined.Close,
                                    contentDescription = "清除应用选择",
                                    tint = MaterialTheme.colorScheme.onSurfaceVariant,
                                    modifier = Modifier
                                        .size(20.dp)
                                        .clickable {
                                            haptics.tick()
                                            selectedPackage = null
                                            selectedAppLabel = null
                                        },
                                )
                            } else {
                                SurgeChevron()
                            }
                        }

                        Row(
                            modifier = Modifier.fillMaxWidth(),
                            horizontalArrangement = Arrangement.End,
                            verticalAlignment = Alignment.CenterVertically,
                        ) {
                            if (testing) {
                                CircularProgressIndicator(
                                    modifier = Modifier.size(16.dp),
                                    strokeWidth = 2.dp,
                                    color = MaterialTheme.colorScheme.primary,
                                )
                                Spacer(Modifier.width(10.dp))
                            }
                            SurgePillButton(
                                text = if (testing) "测试中…" else "开始测试",
                                icon = Icons.Outlined.PlayArrow,
                                filled = true,
                                enabled = !testing && rawInput.isNotBlank(),
                                onClick = {
                                    haptics.tick()
                                    runTest()
                                },
                            )
                        }
                    }
                }
            }

            if (routeError != null) {
                item(key = "route_error") {
                    SurgeCardSurface(modifier = Modifier.fillMaxWidth()) {
                        Row(
                            modifier = Modifier
                                .fillMaxWidth()
                                .padding(SurgeSpacing.cardPadding),
                            verticalAlignment = Alignment.CenterVertically,
                            horizontalArrangement = Arrangement.spacedBy(10.dp),
                        ) {
                            Icon(
                                imageVector = Icons.Outlined.ErrorOutline,
                                contentDescription = null,
                                tint = MaterialTheme.colorScheme.error,
                                modifier = Modifier.size(20.dp),
                            )
                            Text(
                                text = routeError!!,
                                style = MaterialTheme.typography.bodyMedium,
                                color = MaterialTheme.colorScheme.error,
                            )
                        }
                    }
                }
            }

            // ---- 1. DNS Trace ----
            if (dnsResult != null || dnsError != null || routeResult != null) {
                item(key = "dns_trace") {
                    val d = dnsResult
                    val r = routeResult
                    val mergedIps = remember(d, r) {
                        (d?.addresses.orEmpty() + r?.resolvedIps.orEmpty()).distinct()
                    }
                    val fakeIp = d?.fakeIp ?: r?.fakeIp
                    SurgeInsetGroup(title = "DNS 解析溯源") {
                        if (d != null) {
                            val rows = buildList {
                                add(
                                    "解析 IP" to if (mergedIps.isEmpty()) {
                                        "无记录 (${d.rcode.ifBlank { "EMPTY" }})"
                                    } else {
                                        mergedIps.joinToString(", ")
                                    },
                                )
                                fakeIp?.let { add("Fake-IP" to it) }
                                d.reverseHost?.let { add("反向域名" to it) }
                                add("Hosts 命中" to if (d.hostsHit) "是" else "否")
                                d.upstream?.let { add("上游服务器" to it) }
                                add(
                                    "缓存与耗时" to buildString {
                                        append(if (d.cached) "命中缓存" else "实时查询")
                                        append(" · ${d.delayMs} ms")
                                        if (d.rcode.isNotBlank()) append(" · ${d.rcode}")
                                    },
                                )
                            }
                            rows.forEachIndexed { idx, (k, v) ->
                                SurgeKeyValueRow(k, v, last = idx == rows.lastIndex)
                            }
                        } else if (r != null && (mergedIps.isNotEmpty() || fakeIp != null)) {
                            val rows = buildList {
                                if (mergedIps.isNotEmpty()) add("解析 IP" to mergedIps.joinToString(", "))
                                fakeIp?.let { add("Fake-IP" to it) }
                                dnsError?.let { add("DNS 溯源" to it) }
                            }
                            rows.forEachIndexed { idx, (k, v) ->
                                SurgeKeyValueRow(k, v, last = idx == rows.lastIndex)
                            }
                        } else if (dnsError != null) {
                            Row(
                                modifier = Modifier
                                    .fillMaxWidth()
                                    .padding(SurgeSpacing.cardPadding),
                                horizontalArrangement = Arrangement.spacedBy(8.dp),
                                verticalAlignment = Alignment.CenterVertically,
                            ) {
                                Icon(
                                    imageVector = Icons.Outlined.Dns,
                                    contentDescription = null,
                                    tint = MaterialTheme.colorScheme.onSurfaceVariant,
                                    modifier = Modifier.size(18.dp),
                                )
                                Text(
                                    text = dnsError!!,
                                    style = MaterialTheme.typography.bodySmall,
                                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                                )
                            }
                        }
                    }
                }
            }

            // ---- 2. Matched Rule ----
            val match = routeResult
            if (match != null) {
                item(key = "matched_rule") {
                    SurgeInsetGroup(title = "命中规则") {
                        val rule = match.rule
                        if (rule != null) {
                            val rows = buildList {
                                rule.displayIndex?.let { add("序号" to it) }
                                add("规则类型" to rule.type)
                                add("匹配内容" to rule.payload.ifBlank { "其余全部流量" })
                                add("规则策略" to rule.target)
                                add("规则来源" to rule.sourceLabel)
                                add("当前模式" to modeLabel(match.mode))
                            }
                            rows.forEachIndexed { idx, (k, v) ->
                                SurgeKeyValueRow(k, v, last = idx == rows.lastIndex)
                            }
                        } else {
                            SurgeKeyValueRow("匹配状态", if (match.matched) "已匹配" else "未命中显式规则（按当前模式路由）")
                            SurgeKeyValueRow("当前模式", modeLabel(match.mode), last = true)
                        }
                    }
                }

                // ---- 3. Hops ----
                if (match.hops.isNotEmpty()) {
                    item(key = "hops") {
                        SurgeInsetGroup(title = "策略逐跳 (${match.hops.size})") {
                            match.hops.forEachIndexed { idx, hop ->
                                RouteHopRow(
                                    step = idx + 1,
                                    hop = hop,
                                    last = idx == match.hops.lastIndex,
                                )
                            }
                        }
                    }
                }

                // ---- 4. Final Outbound & Chain ----
                item(key = "final_outbound") {
                    SurgeInsetGroup(title = "最终出站与策略链路") {
                        val isReject = match.finalOutbound.startsWith("REJECT", ignoreCase = true)
                        Row(
                            modifier = Modifier
                                .fillMaxWidth()
                                .padding(horizontal = 16.dp, vertical = 12.dp),
                            verticalAlignment = Alignment.CenterVertically,
                            horizontalArrangement = Arrangement.SpaceBetween,
                        ) {
                            Text(
                                text = "最终出站",
                                style = MaterialTheme.typography.bodyMedium,
                                color = MaterialTheme.colorScheme.onSurfaceVariant,
                            )
                            Row(
                                verticalAlignment = Alignment.CenterVertically,
                                horizontalArrangement = Arrangement.spacedBy(6.dp),
                            ) {
                                Text(
                                    text = match.finalOutbound.ifBlank { "--" },
                                    style = MaterialTheme.typography.titleSmall,
                                    fontWeight = FontWeight.SemiBold,
                                    color = if (isReject) {
                                        MaterialTheme.colorScheme.error
                                    } else {
                                        MaterialTheme.colorScheme.onSurface
                                    },
                                )
                                if (match.outboundKind.isNotBlank()) {
                                    MiniTag(match.outboundKind, MaterialTheme.colorScheme.onSurfaceVariant)
                                }
                            }
                        }
                        if (match.chains.isNotEmpty()) {
                            SurgeIndentedDivider(start = 16.dp, end = 16.dp)
                            SurgeKeyValueRow(
                                key = "策略链路",
                                value = match.chains.joinToString(" → "),
                                last = true,
                            )
                        }
                    }
                }

                // ---- 5. Notes ----
                if (match.notes.isNotEmpty()) {
                    item(key = "notes") {
                        SurgeInsetGroup(title = "诊断说明") {
                            match.notes.forEachIndexed { idx, note ->
                                Row(
                                    modifier = Modifier
                                        .fillMaxWidth()
                                        .padding(horizontal = 16.dp, vertical = 10.dp),
                                    horizontalArrangement = Arrangement.spacedBy(8.dp),
                                    verticalAlignment = Alignment.Top,
                                ) {
                                    Icon(
                                        imageVector = Icons.Outlined.Info,
                                        contentDescription = null,
                                        tint = MaterialTheme.colorScheme.onSurfaceVariant,
                                        modifier = Modifier
                                            .padding(top = 2.dp)
                                            .size(16.dp),
                                    )
                                    Text(
                                        text = note,
                                        style = MaterialTheme.typography.bodySmall,
                                        color = MaterialTheme.colorScheme.onSurface,
                                    )
                                }
                                if (idx < match.notes.lastIndex) {
                                    SurgeIndentedDivider(start = 40.dp, end = 16.dp)
                                }
                            }
                        }
                    }
                }

                // ---- 6. Bottom Quiet Actions + Inline HTTP Probe Result ----
                item(key = "actions") {
                    Column(verticalArrangement = Arrangement.spacedBy(SurgeSpacing.sm)) {
                        FlowRow(
                            modifier = Modifier.fillMaxWidth(),
                            horizontalArrangement = Arrangement.spacedBy(SurgeSpacing.xs),
                            verticalArrangement = Arrangement.spacedBy(SurgeSpacing.xs),
                        ) {
                            val canProbe = !testing && committedSnapshot != null &&
                                match.finalOutbound.isNotBlank() &&
                                !match.finalOutbound.startsWith("REJECT", ignoreCase = true)
                            SurgeQuietAction(
                                text = if (httpProbing) "探测中…" else "经此策略做 HTTP 探测",
                                icon = Icons.Outlined.TravelExplore,
                                enabled = canProbe && !httpProbing,
                                onClick = {
                                    haptics.tick()
                                    runHttpProbeForResult()
                                },
                            )
                            SurgeQuietAction(
                                text = "添加规则…",
                                icon = Icons.AutoMirrored.Outlined.Rule,
                                enabled = !testing && committedSnapshot != null,
                                onClick = {
                                    haptics.tick()
                                    val snap = committedSnapshot ?: return@SurgeQuietAction
                                    val firstIp = (dnsResult?.addresses.orEmpty() + match.resolvedIps).firstOrNull()
                                    quickRuleTarget = QuickRuleTargetContext(
                                        host = snap.parsed.host,
                                        ip = firstIp,
                                        process = snap.process,
                                        suggestedPolicy = match.chains.firstOrNull()
                                            ?: match.finalOutbound.takeIf { it.isNotBlank() },
                                    )
                                },
                            )
                        }

                        if (httpProbing || httpResult != null || httpError != null) {
                            SurgeCardSurface(modifier = Modifier.fillMaxWidth()) {
                                Column(
                                    modifier = Modifier
                                        .fillMaxWidth()
                                        .padding(SurgeSpacing.cardPadding),
                                    verticalArrangement = Arrangement.spacedBy(6.dp),
                                ) {
                                    SurgeCardHeader(
                                        title = "HTTP 探测结果",
                                        icon = Icons.Outlined.Hub,
                                        trailing = {
                                            if (httpProbing) {
                                                CircularProgressIndicator(
                                                    modifier = Modifier.size(14.dp),
                                                    strokeWidth = 1.8.dp,
                                                    color = MaterialTheme.colorScheme.primary,
                                                )
                                            }
                                        },
                                    )
                                    when {
                                        httpError != null -> Text(
                                            text = httpError!!,
                                            style = MaterialTheme.typography.bodySmall,
                                            color = MaterialTheme.colorScheme.error,
                                        )

                                        httpResult != null -> {
                                            val h = httpResult!!
                                            if (!h.error.isNullOrBlank()) {
                                                Text(
                                                    text = "${h.errorKind?.let { "[$it] " }.orEmpty()}${h.error}",
                                                    style = MaterialTheme.typography.bodySmall,
                                                    color = MaterialTheme.colorScheme.error,
                                                )
                                            } else {
                                                val ok = (h.status ?: 0) in 200..399
                                                Row(
                                                    verticalAlignment = Alignment.CenterVertically,
                                                    horizontalArrangement = Arrangement.spacedBy(6.dp),
                                                ) {
                                                    Icon(
                                                        imageVector = if (ok) Icons.Outlined.CheckCircle else Icons.Outlined.ErrorOutline,
                                                        contentDescription = null,
                                                        tint = if (ok) {
                                                            MaterialTheme.colorScheme.onSurface
                                                        } else {
                                                            MaterialTheme.colorScheme.tertiary
                                                        },
                                                        modifier = Modifier.size(16.dp),
                                                    )
                                                    val delayColor = latencyColor(h.delayMs?.toInt())
                                                    Text(
                                                        text = buildString {
                                                            append("HTTP ${h.status ?: "--"}")
                                                            h.delayMs?.let { append(" · $it ms") }
                                                        },
                                                        style = MaterialTheme.typography.titleSmall,
                                                        color = if (ok) delayColor else MaterialTheme.colorScheme.tertiary,
                                                    )
                                                }
                                                Text(
                                                    text = h.finalUrl.ifBlank { h.url },
                                                    style = MaterialTheme.typography.bodySmall,
                                                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                                                    maxLines = 2,
                                                    overflow = TextOverflow.Ellipsis,
                                                )
                                                if (h.chains.isNotEmpty()) {
                                                    Text(
                                                        text = "链路：${h.chains.joinToString(" → ")}",
                                                        style = MaterialTheme.typography.bodySmall,
                                                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                                                    )
                                                }
                                            }
                                        }
                                    }
                                }
                            }
                        }
                    }
                }
            } else if (!testing && routeError == null && dnsError == null) {
                item(key = "empty") {
                    EmptyState(
                        title = "输入地址开始测试",
                        summary = "无需真实发起连接，即可查看 DNS 溯源、命中规则、逐跳策略与最终出站",
                        icon = Icons.Outlined.TravelExplore,
                    )
                }
            }
        }
    }

    if (appPickerOpen) {
        RouteTesterAppPickerSheet(
            apps = installedApps,
            selectedPackage = selectedPackage,
            appInfoCache = appInfoCache,
            onSelect = { app ->
                selectedPackage = app?.packageName
                selectedAppLabel = app?.label
                appPickerOpen = false
            },
            onDismiss = { appPickerOpen = false },
        )
    }

    quickRuleTarget?.let { target ->
        QuickAddRuleSheet(
            target = target,
            availableTargets = availableTargets,
            mitmEnabled = mitmEnabled,
            onDismiss = { quickRuleTarget = null },
            onAddPermanentRule = { line ->
                quickRuleTarget = null
                onAddPermanentRule(line)
            },
            onAddTemporaryRule = { line ->
                quickRuleTarget = null
                onAddTemporaryRule(line)
            },
            onBypassApp = { pkg ->
                quickRuleTarget = null
                onBypassApp(pkg)
            },
        )
    }
}

@Composable
private fun RouteHopRow(
    step: Int,
    hop: RouteHopInfo,
    last: Boolean,
) {
    Column(modifier = Modifier.fillMaxWidth()) {
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .padding(horizontal = 16.dp, vertical = 10.dp),
            verticalAlignment = Alignment.Top,
            horizontalArrangement = Arrangement.spacedBy(10.dp),
        ) {
            Text(
                text = "$step",
                style = MaterialTheme.typography.labelMedium,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
                modifier = Modifier.padding(top = 2.dp),
            )
            Column(modifier = Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(4.dp)) {
                Row(
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(6.dp),
                ) {
                    Text(
                        text = hop.name,
                        style = MaterialTheme.typography.bodyMedium,
                        fontWeight = FontWeight.Medium,
                        color = MaterialTheme.colorScheme.onSurface,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis,
                    )
                    if (hop.kind.isNotBlank()) {
                        MiniTag(hop.kind, MaterialTheme.colorScheme.onSurfaceVariant)
                    }
                }
                if (!hop.picked.isNullOrBlank()) {
                    Text(
                        text = "选择 → ${hop.picked}",
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurface,
                    )
                }
                if (hop.reason.isNotBlank()) {
                    Text(
                        text = hop.reason,
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                }
            }
            hop.delayMs?.let { ms ->
                Text(
                    text = "$ms ms",
                    style = MaterialTheme.typography.labelMedium,
                    color = latencyColor(ms),
                )
            }
        }
        if (!last) {
            SurgeIndentedDivider(start = 36.dp, end = 16.dp)
        }
    }
}

@Composable
private fun RouteTesterAppPickerSheet(
    apps: List<InstalledApp>?,
    selectedPackage: String?,
    appInfoCache: AppInfoCache,
    onSelect: (InstalledApp?) -> Unit,
    onDismiss: () -> Unit,
) {
    var query by remember { mutableStateOf("") }
    val haptics = LocalHapticFeedback.current
    val filtered = remember(apps, query) {
        val needle = query.trim()
        val list = apps.orEmpty()
        if (needle.isEmpty()) {
            list
        } else {
            list.filter {
                it.label.contains(needle, ignoreCase = true) ||
                    it.packageName.contains(needle, ignoreCase = true)
            }
        }
    }

    ConcordSheet(title = "选择应用", skipPartiallyExpanded = true, onDismiss = onDismiss) {
        Column(
            modifier = Modifier
                .fillMaxWidth()
                .heightIn(max = 520.dp)
                .padding(horizontal = 16.dp),
            verticalArrangement = Arrangement.spacedBy(10.dp),
        ) {
            SurgeSearchBar(
                query = query,
                placeholder = "搜索应用名称或包名",
                onChange = { query = it },
            )
            if (selectedPackage != null) {
                SurgeQuietAction(
                    text = "清除已选应用",
                    icon = Icons.Outlined.Close,
                    onClick = {
                        haptics.tick()
                        onSelect(null)
                    },
                )
            }
            if (apps == null) {
                Box(
                    modifier = Modifier
                        .fillMaxWidth()
                        .height(160.dp),
                    contentAlignment = Alignment.Center,
                ) {
                    CircularProgressIndicator(
                        modifier = Modifier.size(22.dp),
                        strokeWidth = 2.dp,
                        color = MaterialTheme.colorScheme.primary,
                    )
                }
            } else if (filtered.isEmpty()) {
                EmptyState(title = "未找到匹配应用", summary = "尝试更换关键词")
            } else {
                LazyColumn(
                    modifier = Modifier.fillMaxWidth(),
                    contentPadding = PaddingValues(bottom = 24.dp),
                ) {
                    itemsIndexed(filtered, key = { _, app -> app.packageName }) { idx, app ->
                        AppPickerRow(
                            app = app,
                            selected = app.packageName == selectedPackage,
                            appInfoCache = appInfoCache,
                            onClick = {
                                haptics.tick()
                                onSelect(app)
                            },
                        )
                        if (idx < filtered.lastIndex) {
                            SurgeIndentedDivider(start = 52.dp, end = 8.dp)
                        }
                    }
                }
            }
        }
    }
}

@Composable
private fun AppPickerRow(
    app: InstalledApp,
    selected: Boolean,
    appInfoCache: AppInfoCache,
    onClick: () -> Unit,
) {
    var visual by remember(app.packageName) { mutableStateOf(appInfoCache.getCached(app.packageName)) }
    LaunchedEffect(app.packageName) {
        if (visual == null) visual = appInfoCache.load(app.packageName)
    }
    Row(
        modifier = Modifier
            .fillMaxWidth()
            .clip(ConcordShapes.tile)
            .clickable(onClick = onClick)
            .padding(horizontal = 8.dp, vertical = 10.dp),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(12.dp),
    ) {
        val icon = visual?.icon
        if (icon != null) {
            Image(
                bitmap = icon,
                contentDescription = null,
                modifier = Modifier
                    .size(32.dp)
                    .clip(RoundedCornerShape(SurgeRadius.tag)),
            )
        } else {
            Box(
                modifier = Modifier
                    .size(32.dp)
                    .clip(RoundedCornerShape(SurgeRadius.tag))
                    .background(MaterialTheme.colorScheme.surfaceContainerHigh),
                contentAlignment = Alignment.Center,
            ) {
                Icon(
                    imageVector = Icons.Outlined.Apps,
                    contentDescription = null,
                    tint = MaterialTheme.colorScheme.onSurfaceVariant,
                    modifier = Modifier.size(18.dp),
                )
            }
        }
        Column(modifier = Modifier.weight(1f)) {
            Text(
                text = app.label,
                style = MaterialTheme.typography.bodyMedium,
                fontWeight = if (selected) FontWeight.SemiBold else FontWeight.Normal,
                color = MaterialTheme.colorScheme.onSurface,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
            )
            Text(
                text = app.packageName,
                style = MaterialTheme.typography.labelSmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
            )
        }
        if (selected) {
            MiniTag("已选", MaterialTheme.colorScheme.primary)
        }
    }
}

private fun modeLabel(mode: String): String = when (mode.lowercase()) {
    "rule" -> "规则模式"
    "global" -> "全局代理"
    "direct" -> "直连模式"
    else -> mode.ifBlank { "--" }
}

/** DESIGN.md §1.1 latency ramp: <150ms neutral, 150-400ms amber, >400ms vermilion. */
@Composable
private fun latencyColor(delayMs: Int?): Color = when {
    delayMs == null || delayMs <= 0 -> MaterialTheme.colorScheme.onSurface
    delayMs < 150 -> MaterialTheme.colorScheme.onSurface
    delayMs <= 400 -> MaterialTheme.colorScheme.tertiary
    else -> MaterialTheme.colorScheme.error
}
