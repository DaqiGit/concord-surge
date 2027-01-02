package io.concordsurge.core.controller

import android.content.Context
import android.content.pm.ApplicationInfo
import android.content.pm.PackageManager
import android.net.VpnService
import io.concordsurge.core.config.YamlTailscaleInjector
import io.concordsurge.core.observability.ObservabilityStore
import io.concordsurge.core.rpc.RpcException
import io.concordsurge.core.runtime.CoreRuntime
import io.concordsurge.core.service.ConcordVpnService
import io.concordsurge.shared.model.CONTROLLER_ANY_ADDRESS
import io.concordsurge.shared.model.CoreWarning
import io.concordsurge.shared.model.OperationResult
import io.concordsurge.shared.model.PerAppConfig
import io.concordsurge.shared.model.PerAppMode
import io.concordsurge.shared.model.ProfileHistorySource
import io.concordsurge.shared.model.ProxyMode
import io.concordsurge.shared.model.RequestRecord
import io.concordsurge.shared.model.SUBSCRIPTION_NEEDS_CONFIRMATION
import io.concordsurge.shared.model.TailscalePeer
import io.concordsurge.shared.model.VpnRunState
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.Semaphore
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.sync.withPermit
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeoutOrNull
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonNull
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.intOrNull
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import kotlinx.serialization.json.put
import java.nio.ByteBuffer
import java.nio.charset.CharacterCodingException
import java.time.Instant
import java.util.Base64
import java.util.concurrent.TimeUnit

private const val VPN_TIMEOUT_MILLIS = 30_000L
private const val PARALLEL_DELAY_TESTS = 32
private const val DEFAULT_TEST_URL = "https://www.gstatic.com/generate_204"
private const val BODY_PREVIEW_BYTES = 16 * 1024
private const val MAX_PACKAGE_CACHE_SIZE = 1024
internal const val MAX_EXPORT_WAIT_MS = 30_000L
internal const val MAX_LONG_POLL_WAITERS = 8
private const val EXPORT_DISABLED_MESSAGE =
    "请求增量导出未开启，请在「远程控制」设置中开启「请求增量导出」后重试"
private val MODES = setOf("rule", "global", "direct")
private val CONNECTION_STATES = setOf("active", "closed", "all")

/** What REST and MCP both answer from, talking in-process directly to [CoreRuntime]. */
internal class ControllerApi(
    private val context: Context,
    private val redactor: ControllerRedactor = ControllerRedactor(),
    private val changeNotifier: ControllerChangeNotifier = ControllerChangeNotifier(context),
) {
    private val appContext = context.applicationContext
    private val packageNames = object : LinkedHashMap<Int, String>(64, 0.75f, true) {
        override fun removeEldestEntry(eldest: MutableMap.MutableEntry<Int, String>?): Boolean =
            size > MAX_PACKAGE_CACHE_SIZE
    }
    private val temporaryRulesLock = Mutex()
    private val vpnLock = Mutex()

    private val vpnRunning: Boolean
        get() = CoreRuntime.status.value.state == VpnRunState.RUNNING

    private fun shouldRedactSecrets(): Boolean = ControllerSettings.get(appContext).redactSecrets

    suspend fun status(@Suppress("UNUSED_PARAMETER") args: ControllerArgs): JsonObject {
        val status = CoreRuntime.statusSnapshot()
        val settings = CoreRuntime.settings()
        val traffic = CoreRuntime.traffic.value
        val activeProfile = runCatching { CoreRuntime.listProfiles().profiles.firstOrNull { it.active } }.getOrNull()
        val metadata = runCatching { CoreRuntime.activeProfileMetadata() }.getOrNull()
        val dnsMode = metadata?.dnsMode?.wireValue
        val mitm = metadata?.mitmConfig ?: runCatching { CoreRuntime.getMitmConfig() }.getOrNull()
        val statsObj = orNull { callRpc("core.stats", requireConfig = false) as? JsonObject }
        val tempCount = orNull { (callRpc("rule.temporary", requireConfig = false) as? JsonObject)?.arrayAt("rules")?.size } ?: 0

        val accessEnable = settings.perApp.mode != PerAppMode.ALL
        val accessMode = when (settings.perApp.mode) {
            PerAppMode.ONLY_SELECTED -> "acceptSelected"
            else -> "rejectSelected"
        }

        val tsCfg = settings.tailscale
        val tsStatus = CoreRuntime.tailscaleStatus.value
        val enumerated = enumerateNetworkAddresses()
        val tsIps = enumerated.tailscaleIps
        val localIps = enumerated.localInterfaces.map { it.address }
        val ctrlCfg = ControllerSettings.get(appContext)
        val tsInbound = YamlTailscaleInjector.effectiveInboundPorts(tsCfg, ctrlCfg)

        return jsonOf(
            "vpnRunning" to (status.state == VpnRunState.RUNNING),
            "coreState" to CoreRuntime.coreStateLabel(),
            "mode" to status.mode.wireValue,
            "currentProfile" to activeProfile?.let { p ->
                jsonOf(
                    "id" to p.id,
                    "label" to p.name,
                    "type" to if (p.sourceUrl.isNullOrBlank()) "file" else "url",
                    "updatedAt" to formatIso(p.updatedAtMs),
                )
            },
            "tun" to jsonOf(
                "enable" to true,
                "bypassPrivateRoute" to true,
                "accessControlEnable" to accessEnable,
                "accessControlMode" to accessMode,
            ),
            "dnsMode" to dnsMode,
            "mitmEnabled" to (mitm?.enable == true || status.mitmCapture),
            "traffic" to jsonOf(
                "up" to traffic.upBps,
                "down" to traffic.downBps,
                "totalUp" to traffic.totalUp,
                "totalDown" to traffic.totalDown,
            ),
            "memoryBytes" to statsObj?.present("rss"),
            "tempRuleCount" to tempCount,
            "controllerVersion" to CONTROLLER_VERSION,
            "requestExportEnabled" to ctrlCfg.requestExportEnabled,
            "localIps" to localIps,
            "tailscaleIps" to tsIps,
            "tailscale" to jsonOf(
                "enabled" to tsCfg.enable,
                "state" to tsStatus.state.wireValue,
                "tailnetName" to tsStatus.tailnetName.takeIf { it.isNotBlank() },
                "hostname" to (tsStatus.own?.displayName(tsStatus.tailnetName)?.takeIf { it.isNotBlank() }
                    ?: tsCfg.hostname.takeIf { it.isNotBlank() }),
                "ips" to tsIps,
                "exitNode" to tsStatus.exitNode.takeIf { it.isNotBlank() },
                "onlinePeers" to tsStatus.onlinePeersCount,
                "totalPeers" to tsStatus.peers.size,
                "inboundTcpPorts" to tsInbound.tcp,
                "inboundUdpPorts" to tsInbound.udp,
                "controllerExposed" to (
                    tsInbound.controllerExposed ||
                        (tsIps.isNotEmpty() && tsStatus.tailscaleIps.isEmpty() && ctrlCfg.bindAddress == CONTROLLER_ANY_ADDRESS)
                    ),
            ),
        )
    }

    suspend fun controlVpn(args: ControllerArgs): JsonObject = vpnLock.withLock {
        val message = when (val action = args.required("action")) {
            "start" -> startVpn()
            "stop" -> stopVpn()
            "toggle" -> if (vpnRunning) stopVpn() else startVpn()
            "restart" -> {
                stopVpn()
                startVpn()
            }
            else -> throw invalidArgument("Unknown action: $action")
        }
        val state = CoreRuntime.status.value.state
        jsonOf(
            "vpnRunning" to (state == VpnRunState.RUNNING),
            "state" to state.name.lowercase(),
            "message" to message,
        )
    }

    private suspend fun startVpn(): String {
        if (vpnRunning) return "Already running"
        if (VpnService.prepare(appContext) != null) {
            throw ControllerException(
                409,
                "vpn_consent_required",
                "Android needs the user to approve the VPN: open Concord Surge on the device and start it once",
            )
        }
        runCatching { ConcordVpnService.startService(appContext) }.onFailure { err ->
            throw ControllerException(500, "vpn_start_failed", err.message ?: "Failed to start VPN service")
        }
        val reached = withTimeoutOrNull(VPN_TIMEOUT_MILLIS) {
            CoreRuntime.status.first { st ->
                st.state == VpnRunState.RUNNING || st.state == VpnRunState.ERROR || st.state == VpnRunState.STOPPED
            }
        }
        if (reached?.state == VpnRunState.RUNNING) return "Started"
        if (reached == null) {
            throw ControllerException(504, "vpn_start_timeout", "The VPN is still starting; check get_status")
        }
        throw ControllerException(
            500,
            "vpn_start_failed",
            reached.lastError?.takeIf { it.isNotBlank() } ?: "The VPN did not start; check get_logs",
        )
    }

    private suspend fun stopVpn(): String {
        if (CoreRuntime.status.value.state == VpnRunState.STOPPED) return "Already stopped"
        ConcordVpnService.requestStop()
        val reached = withTimeoutOrNull(VPN_TIMEOUT_MILLIS) {
            CoreRuntime.status.first { st -> st.state == VpnRunState.STOPPED }
        }
        if (reached != null) return "Stopped"
        throw ControllerException(504, "vpn_stop_timeout", "The VPN is still stopping; check get_status")
    }

    suspend fun setMode(args: ControllerArgs): JsonObject {
        val mode = args.required("mode").lowercase()
        if (mode !in MODES) throw invalidArgument("mode must be one of ${MODES.joinToString()}")
        try {
            CoreRuntime.setMode(ProxyMode.fromWire(mode))
        } catch (e: RpcException) {
            throw mapRpcError(e)
        }
        return jsonOf("mode" to mode)
    }

    suspend fun proxyGroups(args: ControllerArgs): JsonObject {
        val listed = callRpcObject("proxy.groups")
        val wanted = args.text("group")
        val groups = listed.arrayAt("groups")?.mapNotNull { it as? JsonObject }.orEmpty()
            .filter { wanted == null || it.text("name") == wanted }
        if (wanted != null && groups.isEmpty()) throw notFound("group", wanted)
        val generalMode = orNull { callRpcObject("config.general").text("mode") } ?: CoreRuntime.status.value.mode.wireValue
        val base = LinkedHashMap<String, JsonElement>().apply {
            put("mode", jsonValueOf(generalMode))
            put("order", if (wanted == null) listed["order"] ?: JsonArray(emptyList()) else jsonValueOf(listOf(wanted)))
            put("groups", JsonArray(groups))
        }
        if (args.boolean("includeNodes") != true) return JsonObject(base)

        val members = groups.flatMapTo(LinkedHashSet()) { it.arrayAt("all").texts() }
        val states = callRpcObject("proxy.states", jsonOf("names" to members.toList()))
            .arrayAt("proxies")
            ?.mapNotNull { it as? JsonObject }
            ?.associateBy { it.text("name") }
            .orEmpty()
        val nodesMap = LinkedHashMap<String, JsonElement>()
        listed.arrayAt("nodes")?.mapNotNull { it as? JsonObject }?.filter { it.text("name") in members }?.forEach { node ->
            val name = node.text("name") ?: return@forEach
            val merged = LinkedHashMap<String, JsonElement>(node)
            states[name]?.entries?.forEach { (k, v) -> merged[k] = v }
            nodesMap[name] = JsonObject(merged)
        }
        base["nodes"] = JsonObject(nodesMap)
        return JsonObject(base)
    }

    suspend fun selectProxy(args: ControllerArgs): JsonObject {
        val group = args.required("group")
        val proxy = args.required("proxy")
        val changed = try {
            CoreRuntime.selectProxyChecked(group, proxy)
        } catch (e: RpcException) {
            throw mapRpcError(e)
        }
        return jsonOf(
            "group" to group,
            "proxy" to proxy,
            "changed" to changed,
        )
    }

    suspend fun testDelay(args: ControllerArgs): JsonObject {
        val target = args.required("target")
        val timeout = (args.integer("timeoutMs") ?: 5_000).coerceIn(1, 60_000)
        val listed = callRpcObject("proxy.groups")
        val group = listed.arrayAt("groups")?.mapNotNull { it as? JsonObject }?.find { it.text("name") == target }
        val url = args.text("url")
            ?: group?.text("testUrl")?.takeIf { it.isNotBlank() }
            ?: DEFAULT_TEST_URL
        val expected = group?.text("expectedStatus")?.takeIf { it.isNotBlank() && it != "*" }
        val targets = group?.arrayAt("all")?.texts() ?: listOf(target)
        val permits = Semaphore(PARALLEL_DELAY_TESTS)
        val results = coroutineScope {
            targets.map { name ->
                async { permits.withPermit { delayOf(name, url, timeout, expected, single = group == null) } }
            }.awaitAll()
        }
        return jsonOf("target" to target, "url" to url, "results" to results)
    }

    private suspend fun delayOf(name: String, url: String, timeout: Int, expected: String?, single: Boolean): JsonObject {
        val params = LinkedHashMap<String, Any?>().apply {
            put("proxy", name)
            put("url", url)
            put("timeout", timeout)
            if (expected != null) put("expected", expected)
        }
        val value = try {
            callRpcObject("delay.test", jsonMap(params), timeoutMs = timeout + 5_000L)
                .present("value")?.jsonPrimitive?.intOrNull ?: 0
        } catch (error: ControllerException) {
            if (single) throw error
            return jsonOf("name" to name, "delayMs" to null, "ok" to false, "error" to error.message)
        }
        return buildMap<String, Any?> {
            put("name", name)
            put("delayMs", value.takeIf { it > 0 })
            put("ok", value > 0)
            if (value <= 0) put("error", if (value == -1) "timeout" else "failed")
        }.let(::jsonMap)
    }

    suspend fun matchRule(args: ControllerArgs): JsonElement {
        args.required("target")
        val params = args.pick("target", "protocol", "process", "sourceIp", "sni", "httpHost", "userAgent")
        args.integer("port")?.let { params["port"] = JsonPrimitive(it) }
        args.integer("sourcePort")?.let { params["sourcePort"] = JsonPrimitive(it) }
        params["resolve"] = JsonPrimitive(args.boolean("resolve") ?: true)
        params["explain"] = JsonPrimitive(args.boolean("explain") ?: true)
        val process = args.text("process")
        val uid = args.long("uid") ?: process?.takeIf { '.' in it }?.let(::uidOf)?.toLong()
        uid?.let { params["uid"] = JsonPrimitive(it) }
        return callRpc("rule.match", JsonObject(params))
    }

    private fun uidOf(packageName: String): Int? = try {
        appContext.packageManager.getPackageUid(packageName, 0)
    } catch (_: PackageManager.NameNotFoundException) {
        null
    }

    suspend fun temporaryRules(@Suppress("UNUSED_PARAMETER") args: ControllerArgs): JsonObject {
        val rules = callRpcObject("rule.temporary").arrayAt("rules").texts()
        return jsonOf("rules" to rules)
    }

    suspend fun editTemporaryRules(args: ControllerArgs): JsonElement {
        val action = args.required("action")
        val rules = listOfNotNull(args.text("rule")) + rulesOf(args)
        return temporaryRulesLock.withLock {
            val current = callRpcObject("rule.temporary").arrayAt("rules").texts()
            val edited = when (action) {
                "add" -> TemporaryRules.add(current, rules, args.text("policy"))
                "remove" -> TemporaryRules.remove(current, rules)
                "set-policy" -> TemporaryRules.setPolicy(current, args.required("rule"), args.required("policy"))
                "replace" -> {
                    if (!args.has("rules")) throw invalidArgument("rules is required")
                    rulesOf(args).map(TemporaryRules::normalize).distinct()
                }
                "flush" -> emptyList()
                else -> throw invalidArgument("Unknown action: $action")
            }
            callRpc("rule.setTemporary", jsonOf("rules" to edited))
        }
    }

    private fun rulesOf(args: ControllerArgs): List<String> = when (val value = args.json.present("rules")) {
        null -> emptyList()
        is JsonArray -> args.strings("rules").orEmpty()
        else -> listOf(args.required("rules"))
    }

    suspend fun dnsLookup(args: ControllerArgs): JsonElement {
        val name = args.required("name")
        val qtype = args.text("qtype")?.uppercase() ?: "A"
        return callRpc("dns.lookup", jsonOf("name" to name, "qtype" to qtype))
    }

    suspend fun flushDns(args: ControllerArgs): JsonObject {
        val flushFakeIp = args.boolean("flushFakeIp") ?: false
        callRpc("dns.clearCache")
        if (flushFakeIp) callRpc("dns.flushFakeIp")
        return jsonOf("flushedDns" to true, "flushedFakeIp" to flushFakeIp)
    }

    suspend fun geoLookup(args: ControllerArgs): JsonElement {
        val ip = args.required("ip")
        return callRpc("geo.lookup", jsonOf("ip" to ip), requireConfig = false)
    }

    suspend fun httpProbe(args: ControllerArgs): JsonElement {
        args.required("url")
        val timeout = (args.integer("timeoutMs") ?: 5_000).coerceIn(1, 30_000)
        val params = args.pick("url", "proxy", "method")
        args.json.present("headers")?.let { value ->
            val obj = value as? JsonObject
            if (obj == null || !obj.values.all { it is JsonPrimitive }) {
                throw invalidArgument("headers must map names to strings")
            }
            params["headers"] = obj
        }
        params["timeoutMs"] = JsonPrimitive(timeout)
        params["followRedirects"] = JsonPrimitive(args.boolean("followRedirects") ?: false)
        return callRpc("probe.http", JsonObject(params), timeoutMs = timeout + 10_000L)
    }

    suspend fun policyStats(args: ControllerArgs): JsonObject {
        val includeDetails = args.boolean("includeDetails") ?: true
        val snap = CoreRuntime.getPolicyStatsSnapshot(includeDetails = includeDetails)
        fun targetJson(t: io.concordsurge.shared.model.HitTargetItem): JsonObject = buildMap<String, Any?> {
            put("key", t.key)
            t.uid?.let { uid ->
                put("uid", uid)
                packageOf(uid)?.let { put("packageName", it) }
            }
            if (t.policy.isNotBlank()) put("policy", t.policy)
            put("hits", t.hits)
            put("recentMinuteHits", t.recentMinuteHits)
            put("lastHit", formatIso(t.lastHitMs))
        }.let(::jsonMap)

        fun policyJson(p: io.concordsurge.shared.model.PolicyHitItem): JsonObject = buildMap<String, Any?> {
            put("name", p.name)
            put("category", p.category.name.lowercase())
            put("isGroup", p.isGroup)
            put("hits", p.hits)
            put("recentMinuteHits", p.recentMinuteHits)
            put("peakPerMinute", p.peakPerMinute)
            put("activeCount", p.activeCount)
            put("uploadBytes", p.uploadBytes)
            put("downloadBytes", p.downloadBytes)
            put("peakUploadBps", p.peakUploadBps)
            put("peakDownloadBps", p.peakDownloadBps)
            put("lastHit", formatIso(p.lastHitMs))
            if (includeDetails) {
                put("topHosts", p.topHosts.map(::targetJson))
                put("topApps", p.topApps.map(::targetJson))
            }
        }.let(::jsonMap)

        return buildMap<String, Any?> {
            put("since", formatIso(snap.sinceMs))
            put("totalHits", snap.totalHits)
            put("rejectHits", snap.rejectHits)
            put("rejectRecentMinute", snap.rejectRecentMinute)
            put("rejectPeakPerMinute", snap.rejectPeakPerMinute)
            put("directHits", snap.directHits)
            put("proxyHits", snap.proxyHits)
            put("hasActiveStorm", snap.hasActiveStorm)
            put("dnsTotalHits", snap.dnsTotalHits)
            put("dnsRecentMinute", snap.dnsRecentMinute)
            put("dnsPeakPerMinute", snap.dnsPeakPerMinute)
            put("dnsFailedHits", snap.dnsFailedHits)
            put("hasDnsStorm", snap.hasDnsStorm)
            put(
                "storms",
                snap.storms.map { s ->
                    buildMap<String, Any?> {
                        put("policy", s.policy)
                        put("severity", s.severity)
                        put("recentMinuteHits", s.recentMinuteHits)
                        put("peakPerMinute", s.peakPerMinute)
                        put("topHost", s.topHost)
                        put("topHostRecentHits", s.topHostRecentHits)
                        put("topApp", s.topApp)
                        s.topAppUid?.let { uid ->
                            put("topAppUid", uid)
                            packageOf(uid)?.let { put("topAppPackage", it) }
                        }
                        put("topAppRecentHits", s.topAppRecentHits)
                    }
                },
            )
            put("exitPolicies", snap.exitPolicies.map(::policyJson))
            put("groupPolicies", snap.groupPolicies.map(::policyJson))
            if (includeDetails) {
                put("hotRejectTargets", snap.hotRejectTargets.map(::targetJson))
                put("hotRejectApps", snap.hotRejectApps.map(::targetJson))
                put(
                    "hotDnsDomains",
                    snap.hotDnsDomains.map { d ->
                        buildMap<String, Any?> {
                            put("domain", d.domain)
                            put("hits", d.hits)
                            put("recentMinuteHits", d.recentMinuteHits)
                            put("failedHits", d.failedHits)
                            put("cachedHits", d.cachedHits)
                            put("lastHit", formatIso(d.lastHitMs))
                        }
                    },
                )
            }
        }.let(::jsonMap)
    }

    suspend fun connections(args: ControllerArgs): JsonObject {
        val state = args.text("state") ?: "active"
        if (state !in CONNECTION_STATES) throw invalidArgument("state must be active, closed or all")
        val keyword = args.text("keyword")
        val processFilter = args.text("process")
        val ruleFilter = args.text("rule")
        val chainFilter = args.text("chain")
        val failedOnly = args.boolean("failedOnly") ?: false

        val active = CoreRuntime.observability.activeRecords()
        val closed = CoreRuntime.observability.closedRecords()
        val combined = buildList {
            if (state != "closed") addAll(active.asReversed())
            if (state != "active") addAll(closed.asReversed())
        }
        val filtered = combined.filter { rec ->
            matchesConnection(rec, keyword, processFilter, ruleFilter, chainFilter, failedOnly)
        }
        val limit = args.limit(50, 200)
        return jsonOf(
            "totalMatched" to filtered.size,
            "activeCount" to active.size,
            "closedCount" to closed.size,
            "connections" to filtered.take(limit).map(::connectionToJson),
        )
    }

    private fun matchesConnection(
        rec: RequestRecord,
        keyword: String?,
        processFilter: String?,
        ruleFilter: String?,
        chainFilter: String?,
        failedOnly: Boolean,
    ): Boolean {
        if (failedOnly && !rec.isFailed) return false
        var resolvedPkg: String? = null
        var pkgResolved = false
        fun resolvePkg(): String? {
            if (!pkgResolved) {
                resolvedPkg = rec.uid?.let(::packageOf)
                pkgResolved = true
            }
            return resolvedPkg
        }

        if (processFilter != null) {
            val matchedProcess = rec.process?.contains(processFilter, ignoreCase = true) == true ||
                resolvePkg()?.contains(processFilter, ignoreCase = true) == true
            if (!matchedProcess) return false
        }
        if (ruleFilter != null) {
            val matchedRule = rec.rule.contains(ruleFilter, ignoreCase = true) ||
                rec.rulePayload.contains(ruleFilter, ignoreCase = true) ||
                (ruleFilter.contains(',') && "${rec.rule},${rec.rulePayload}".contains(ruleFilter, ignoreCase = true))
            if (!matchedRule) return false
        }
        if (chainFilter != null) {
            if (rec.chains.none { it.contains(chainFilter, ignoreCase = true) }) return false
        }
        if (keyword != null) {
            val matchedField = rec.host?.contains(keyword, ignoreCase = true) == true ||
                rec.sniffHost?.contains(keyword, ignoreCase = true) == true ||
                rec.destinationIp?.contains(keyword, ignoreCase = true) == true ||
                rec.process?.contains(keyword, ignoreCase = true) == true ||
                rec.rule.contains(keyword, ignoreCase = true) ||
                rec.rulePayload.contains(keyword, ignoreCase = true) ||
                rec.chains.any { it.contains(keyword, ignoreCase = true) } ||
                portContains(rec.destinationPort, keyword) ||
                resolvePkg()?.contains(keyword, ignoreCase = true) == true
            if (!matchedField) {
                if (' ' !in keyword) return false
                val hay = listOfNotNull(
                    rec.host,
                    rec.sniffHost,
                    rec.destinationIp,
                    rec.destinationPort.toString(),
                    rec.process,
                    resolvePkg(),
                    rec.rule,
                    rec.rulePayload,
                    rec.chains.joinToString(" "),
                ).joinToString(" ")
                if (!hay.contains(keyword, ignoreCase = true)) return false
            }
        }
        return true
    }

    private fun portContains(port: Int, keyword: String): Boolean {
        if (keyword.isEmpty() || keyword.length > 5) return false
        for (i in keyword.indices) {
            if (keyword[i] !in '0'..'9') return false
        }
        return port.toString().contains(keyword)
    }

    private fun connectionToJson(rec: RequestRecord): JsonObject =
        connectionRecordToJson(rec, packageName = rec.uid?.let(::packageOf))

    suspend fun exportConnections(args: ControllerArgs): JsonObject {
        val enabled = ControllerSettings.get(appContext).requestExportEnabled
        CoreRuntime.observability.setExportEnabled(enabled)
        return exportConnectionsResponse(
            store = CoreRuntime.observability,
            exportEnabled = {
                ControllerSettings.get(appContext).requestExportEnabled &&
                    CoreRuntime.observability.isExportEnabled()
            },
            args = args,
            packageResolver = ::packageOf,
        )
    }

    suspend fun killConnection(args: ControllerArgs): JsonObject {
        val id = args.text("id")
        val keyword = args.text("keyword")
        val process = args.text("process")
        val active = CoreRuntime.observability.activeRecords()
        val ids = when {
            args.boolean("all") == true -> {
                callRpc("connection.close", jsonOf("all" to true))
                active.map { it.id }
            }
            id != null -> {
                val targetId = id.toLongOrNull()?.takeIf { wanted -> active.any { it.id == wanted } }
                    ?: throw notFound("active connection", id)
                callRpc("connection.close", jsonOf("ids" to listOf(targetId)))
                listOf(targetId)
            }
            keyword != null || process != null -> {
                val matched = active.filter { matchesConnection(it, keyword, process, null, null, false) }.map { it.id }
                if (matched.isNotEmpty()) callRpc("connection.close", jsonOf("ids" to matched))
                matched
            }
            else -> throw invalidArgument("Say what to close: id, keyword, process or all")
        }
        return jsonOf("closedIds" to ids.map(Long::toString), "count" to ids.size)
    }

    private fun packageOf(uid: Int): String? {
        synchronized(packageNames) {
            packageNames[uid]?.let { return it.takeIf(String::isNotEmpty) }
        }
        val pkg = runCatching { appContext.packageManager.getPackagesForUid(uid)?.firstOrNull().orEmpty() }.getOrDefault("")
        synchronized(packageNames) {
            packageNames[uid] = pkg
        }
        return pkg.takeIf(String::isNotEmpty)
    }

    suspend fun logs(args: ControllerArgs): JsonObject {
        val levelFilter = args.text("level")
        val keyword = args.text("keyword")
        val page = CoreRuntime.logs.since(0L)
        val filtered = page.items.filter { entry ->
            (levelFilter == null || entry.level.wireValue.equals(levelFilter, ignoreCase = true)) &&
                (keyword == null || entry.text.contains(keyword, ignoreCase = true))
        }
        val returned = filtered.takeLast(args.limit(100, 500))
        return jsonOf(
            "totalBuffered" to page.items.size,
            "returnedCount" to returned.size,
            "logs" to returned.map { rec ->
                jsonOf(
                    "seq" to rec.seq,
                    "time" to formatIso(rec.timeMs),
                    "level" to rec.level.wireValue,
                    "text" to rec.text,
                )
            },
        )
    }

    suspend fun mitmExchanges(args: ControllerArgs): JsonElement {
        val filter = buildMap<String, Any> {
            args.text("host")?.let { put("hosts", listOf(it)) }
            args.text("method")?.let { put("methods", listOf(it)) }
            args.text("status")?.let { put("statuses", listOf(it)) }
            args.text("app")?.let { put("apps", listOf(it)) }
            args.text("keyword")?.let { put("text", it) }
        }
        val result = callRpc(
            "mitm.query",
            jsonOf("filter" to filter, "limit" to args.limit(32, 64)),
            requireConfig = false,
        )
        return if (shouldRedactSecrets()) redactor.redactMitmExchanges(result) else result
    }

    suspend fun mitmExchange(args: ControllerArgs): JsonElement {
        val id = args.required("id").toLongOrNull() ?: throw invalidArgument("id must be an exchange id")
        val exchange = callRpcObject("mitm.exchange", jsonOf("id" to id), requireConfig = false).objectAt("result")
            ?: throw notFound("exchange", id.toString())
        val full = if (args.boolean("includeBody") != true) {
            exchange
        } else {
            val copy = LinkedHashMap<String, JsonElement>(exchange)
            bodyPreview(id, response = false)?.let { copy["requestBody"] = it }
            bodyPreview(id, response = true)?.let { copy["responseBody"] = it }
            JsonObject(copy)
        }
        return if (shouldRedactSecrets()) redactor.redactMitmExchange(full) else full
    }

    private suspend fun bodyPreview(id: Long, response: Boolean): JsonObject? {
        val body = callRpcObject(
            "mitm.body",
            jsonOf("id" to id, "response" to response),
            requireConfig = false,
        ).objectAt("result") ?: return null
        val bytes = Base64.getMimeDecoder().decode(body.text("data").orEmpty())
        return previewOf(bytes, body.flag("truncated") ?: false, body.text("encoding"))
    }

    suspend fun listProfiles(@Suppress("UNUSED_PARAMETER") args: ControllerArgs): JsonObject {
        val list = CoreRuntime.listProfiles()
        val redact = shouldRedactSecrets()
        return jsonOf(
            "activeId" to list.activeId,
            "profiles" to list.profiles.map { p ->
                jsonOf(
                    "id" to p.id,
                    "label" to p.name,
                    "type" to if (p.sourceUrl.isNullOrBlank()) "file" else "url",
                    "current" to p.active,
                    "lastUpdated" to formatIso(p.updatedAtMs),
                    "proxyCount" to p.proxyCount,
                    "groupCount" to p.groupCount,
                    "ruleCount" to p.ruleCount,
                    "urlMasked" to if (redact) redactor.redactUrl(p.sourceUrl.orEmpty()) else p.maskedSourceUrl,
                    "subscription" to p.subscription?.let { sub ->
                        jsonOf(
                            "upload" to sub.upload,
                            "download" to sub.download,
                            "total" to sub.total,
                            "expireAtSec" to sub.expireAtSec,
                        )
                    },
                )
            },
        )
    }

    suspend fun switchProfile(args: ControllerArgs): JsonObject {
        val id = args.required("id")
        val targetName = CoreRuntime.listProfiles().profiles.firstOrNull { it.id == id }?.name.orEmpty()
        val res = runProfileOp { CoreRuntime.switchProfile(id) }
        changeNotifier.notifyPersistentProfileChange(id, targetName.ifBlank { id }, "切换配置")
        return jsonOf(
            "id" to id,
            "message" to res.message,
            "warnings" to warningsToJson(res.warnings),
        )
    }

    suspend fun updateProfile(args: ControllerArgs): JsonObject {
        val id = resolveProfileId(args.text("id"))
        val confirmBaseline = args.boolean("confirmBaseline") ?: false
        val targetName = CoreRuntime.listProfiles().profiles.firstOrNull { it.id == id }?.name.orEmpty()
        val rawResult = try {
            CoreRuntime.updateSubscription(
                profileId = id,
                source = ProfileHistorySource.REMOTE,
                forceBaselineOverwrite = confirmBaseline,
            )
        } catch (e: RpcException) {
            throw mapRpcError(e)
        } catch (e: IllegalArgumentException) {
            throw invalidArgument(e.message ?: "Invalid argument")
        }
        if (!rawResult.ok && rawResult.data == SUBSCRIPTION_NEEDS_CONFIRMATION) {
            throw ControllerException(
                409,
                "confirmation_required",
                "此订阅首次启用智能保留更新且与远端存在差异；请在应用内确认差异后更新，或确认后传 confirm_baseline=true（当前配置会自动保存在历史版本中）",
            )
        }
        if (!rawResult.ok) throw ControllerException(400, "operation_failed", rawResult.message)
        changeNotifier.notifyPersistentProfileChange(id, targetName.ifBlank { id }, "更新订阅")
        return jsonOf(
            "id" to id,
            "message" to rawResult.message,
            "warnings" to warningsToJson(rawResult.warnings),
        )
    }

    suspend fun addProfile(args: ControllerArgs): JsonObject {
        val label = args.text("label")
        val url = args.text("url")
        val content = args.text("content")
        val activate = args.boolean("activate") ?: false
        if ((url == null) == (content == null)) {
            throw invalidArgument("add_profile needs exactly one of url and content")
        }
        if (content != null) {
            redactor.rejectUnknownPlaceholders(content)
        }
        val (created, warnings) = try {
            CoreRuntime.addProfile(label, url, content, activate)
        } catch (e: RpcException) {
            throw mapRpcError(e)
        } catch (e: IllegalArgumentException) {
            throw invalidArgument(e.message ?: "Invalid profile")
        }
        changeNotifier.notifyPersistentProfileChange(created.id, created.name, "新增配置")
        return jsonOf(
            "id" to created.id,
            "label" to created.name,
            "current" to created.active,
            "warnings" to warningsToJson(warnings),
        )
    }

    suspend fun reloadProfile(@Suppress("UNUSED_PARAMETER") args: ControllerArgs): JsonObject {
        val warnings = try {
            CoreRuntime.reloadActiveProfile()
        } catch (e: RpcException) {
            throw mapRpcError(e)
        }
        return jsonOf(
            "reloaded" to true,
            "warnings" to warningsToJson(warnings),
        )
    }

    suspend fun listProfileSections(args: ControllerArgs): JsonObject {
        val profile = findProfileOrThrow(args.text("id"))
        val yaml = CoreRuntime.readProfileYaml(profile.id)
        val (revision, sections) = ProfileSections.listSections(yaml)
        val isUrl = !profile.sourceUrl.isNullOrBlank()
        return jsonOf(
            "id" to profile.id,
            "label" to profile.name,
            "type" to if (isUrl) "url" else "file",
            "revision" to revision,
            "warning" to if (isUrl) "This is a URL subscription; updating it uses three-way merge to preserve direct YAML edits (legacy subscriptions without a baseline require confirmation first)." else null,
            "sections" to sections.map { s ->
                jsonOf(
                    "name" to s.name,
                    "kind" to s.kind,
                    "itemCount" to s.itemCount,
                    "lineCount" to s.lineCount,
                )
            },
        )
    }

    suspend fun getProfileSection(args: ControllerArgs): JsonObject {
        val section = args.required("section")
        val profile = findProfileOrThrow(args.text("id"))
        val offsetLine = (args.integer("offsetLine") ?: 0).coerceAtLeast(0)
        val limitLines = (args.integer("limitLines") ?: 400).coerceIn(1, 50_000)
        val yaml = CoreRuntime.readProfileYaml(profile.id)
        val revision = ProfileSections.revisionOf(yaml)
        val (exists, fullContent) = ProfileSections.extractFullSection(yaml, section)
        val effectiveContent = if (exists && shouldRedactSecrets()) {
            redactor.redactYaml(fullContent)
        } else {
            fullContent
        }
        val read = ProfileSections.paginateSection(
            section = section,
            revision = revision,
            exists = exists,
            fullContent = effectiveContent,
            offsetLine = offsetLine,
            limitLines = limitLines,
        )
        return jsonOf(
            "id" to profile.id,
            "section" to read.section,
            "exists" to read.exists,
            "revision" to read.revision,
            "content" to read.content,
            "offsetLine" to read.offsetLine,
            "limitLines" to read.limitLines,
            "totalLines" to read.totalLines,
            "truncated" to read.truncated,
        )
    }

    suspend fun replaceProfileSection(args: ControllerArgs): JsonObject {
        val section = args.required("section")
        val content = args.string("content") ?: throw invalidArgument("content is required")
        val revision = args.required("revision")
        val profile = findProfileOrThrow(args.text("id"))
        val currentYaml = CoreRuntime.readProfileYaml(profile.id)
        val currentRevision = ProfileSections.revisionOf(currentYaml)
        if (!currentRevision.equals(revision.trim(), ignoreCase = true)) {
            throw ControllerException(
                409,
                "revision_mismatch",
                "Profile changed since it was read (expected $revision, current $currentRevision); read the section again.",
                jsonOf("currentRevision" to currentRevision),
            )
        }
        val restoredContent = redactor.restoreYamlForWrite(
            originalYaml = currentYaml,
            submittedContent = content,
            section = section,
        )
        val updatedYaml = ProfileSections.replaceSection(currentYaml, section, restoredContent, revision)
        val res = runProfileOp {
            CoreRuntime.saveProfileYamlById(profile.id, updatedYaml, source = ProfileHistorySource.REMOTE)
        }
        changeNotifier.notifyPersistentProfileChange(profile.id, profile.name, "修改配置段")
        val newRevision = ProfileSections.revisionOf(updatedYaml)
        return jsonOf(
            "id" to profile.id,
            "section" to section,
            "revision" to newRevision,
            "applied" to profile.active,
            "warnings" to warningsToJson(res.warnings),
        )
    }

    suspend fun validateConfig(args: ControllerArgs): JsonObject {
        val content = args.required("content")
        val raw = try {
            CoreRuntime.validateConfigText(content)
        } catch (e: RpcException) {
            throw mapRpcError(e)
        }
        val issues = raw.arrayAt("issues") ?: JsonArray(emptyList())
        val explicitValid = raw.flag("valid")
        val hasError = issues.any { item ->
            val sev = (item as? JsonObject)?.text("severity")?.lowercase()
            sev == null || sev == "error"
        }
        return jsonOf(
            "valid" to (explicitValid ?: !hasError),
            "issues" to issues,
        )
    }

    suspend fun perAppProxy(args: ControllerArgs): JsonObject {
        val perApp = CoreRuntime.settings().perApp
        val enable = perApp.mode != PerAppMode.ALL
        val mode = when (perApp.mode) {
            PerAppMode.ONLY_SELECTED -> "acceptSelected"
            else -> "rejectSelected"
        }
        val base = LinkedHashMap<String, Any?>().apply {
            put("enable", enable)
            put("mode", mode)
            put("packages", perApp.packages)
        }
        if (args.boolean("listApps") != true) return jsonMap(base)

        val query = args.text("query")?.lowercase()
        val includeSystem = args.boolean("includeSystem") ?: false
        val limit = args.limit(100, 1_000)
        val selected = perApp.packages.toSet()
        val apps = withContext(Dispatchers.IO) {
            val pm = appContext.packageManager
            pm.getInstalledApplications(0)
                .filter { it.packageName != appContext.packageName }
                .map { info ->
                    val isSystem = (info.flags and ApplicationInfo.FLAG_SYSTEM) != 0
                    val label = runCatching { pm.getApplicationLabel(info).toString() }.getOrDefault(info.packageName)
                    Triple(info.packageName, label, isSystem)
                }
                .filter { includeSystem || !it.third }
                .filter { query == null || query in it.first.lowercase() || query in it.second.lowercase() }
                .sortedBy { it.second.lowercase() }
                .take(limit)
        }
        base["installedApps"] = apps.map { (pkg, label, isSys) ->
            mapOf(
                "packageName" to pkg,
                "label" to label,
                "isSystem" to isSys,
                "selected" to (pkg in selected),
            )
        }
        return jsonMap(base)
    }

    suspend fun editPerAppProxy(args: ControllerArgs): JsonObject = vpnLock.withLock {
        val current = CoreRuntime.settings().perApp
        val enableArg = args.boolean("enable")
        val modeArg = args.text("mode")
        val action = args.text("action")
        val packagesArg = args.strings("packages")

        if ((action != null) != (packagesArg != null)) {
            throw invalidArgument("action and packages go together")
        }
        if (enableArg == null && modeArg == null && action == null) {
            throw invalidArgument("give enable, mode, or action with packages")
        }

        val nextMode = when {
            enableArg == false -> PerAppMode.ALL
            modeArg == "acceptSelected" -> PerAppMode.ONLY_SELECTED
            modeArg == "rejectSelected" -> PerAppMode.BYPASS_SELECTED
            modeArg != null -> throw invalidArgument("mode must be acceptSelected or rejectSelected")
            enableArg == true && current.mode == PerAppMode.ALL -> PerAppMode.BYPASS_SELECTED
            else -> current.mode
        }
        val nextPackages = when (action) {
            null -> current.packages
            "add" -> (current.packages + packagesArg!!).distinct()
            "remove" -> current.packages - packagesArg!!.toSet()
            "replace" -> packagesArg!!.distinct()
            else -> throw invalidArgument("action must be add, remove, or replace")
        }
        if (nextMode == PerAppMode.ONLY_SELECTED && nextPackages.isEmpty()) {
            throw invalidArgument("acceptSelected mode requires at least one package")
        }

        val updated = PerAppConfig(mode = nextMode, packages = nextPackages)
        CoreRuntime.savePerAppConfig(updated)
        val restarted = if (vpnRunning) {
            ConcordVpnService.current?.reloadTunnel()
            true
        } else {
            false
        }
        jsonOf(
            "enable" to (updated.mode != PerAppMode.ALL),
            "mode" to if (updated.mode == PerAppMode.ONLY_SELECTED) "acceptSelected" else "rejectSelected",
            "packages" to updated.packages,
            "restartedVpn" to restarted,
        )
    }

    suspend fun listRules(args: ControllerArgs): JsonObject {
        val overview = CoreRuntime.getRulesOverview()
        overview.yamlParseError?.let { throw ControllerException(422, "yaml_parse_error", it) }
        val keyword = args.text("keyword")?.lowercase()
        val limit = args.limit(200, 2000)
        val matched = if (keyword == null) {
            overview.yamlRules
        } else {
            overview.yamlRules.filter { keyword in it.lowercase() }
        }
        return jsonOf(
            "rules" to matched.take(limit),
            "totalCount" to overview.yamlRules.size,
            "matchedCount" to matched.size,
            "activeCount" to overview.activeRules.size,
            "availableTargets" to overview.availableTargets,
        )
    }

    suspend fun editRules(args: ControllerArgs): JsonObject {
        val action = args.required("action")
        val overview = CoreRuntime.getRulesOverview()
        overview.yamlParseError?.let { throw ControllerException(422, "yaml_parse_error", it) }
        val current = overview.yamlRules.toMutableList()
        val updated = when (action) {
            "add" -> {
                val rule = TemporaryRules.normalize(args.required("rule"))
                val atTop = args.boolean("atTop") ?: true
                if (atTop) {
                    current.add(0, rule)
                } else {
                    val matchIdx = current.indexOfFirst { it.startsWith("MATCH,", ignoreCase = true) }
                    if (matchIdx >= 0 && !rule.startsWith("MATCH,", ignoreCase = true)) {
                        current.add(matchIdx, rule)
                    } else {
                        current.add(rule)
                    }
                }
                current
            }
            "remove" -> {
                val rule = TemporaryRules.normalize(args.required("rule"))
                val removed = current.removeAll { TemporaryRules.normalize(it) == rule }
                if (!removed) throw ControllerException(404, "rule_not_found", "No profile rule matches: $rule")
                current
            }
            "replace" -> {
                if (!args.has("rules")) throw invalidArgument("rules is required")
                rulesOf(args).map(TemporaryRules::normalize)
            }
            else -> throw invalidArgument("Unknown action: $action")
        }
        val res = runProfileOp {
            CoreRuntime.saveRulesList(updated, overview.rulesDigest, source = ProfileHistorySource.REMOTE)
        }
        val activeProfile = CoreRuntime.listProfiles().let { list ->
            list.profiles.firstOrNull { it.id == list.activeId }
        }
        if (activeProfile != null) {
            changeNotifier.notifyPersistentProfileChange(activeProfile.id, activeProfile.name, "编辑规则")
        }
        return jsonOf(
            "action" to action,
            "ruleCount" to updated.size,
            "rules" to updated.take(100),
            "warnings" to warningsToJson(res.warnings),
        )
    }

    suspend fun listModules(@Suppress("UNUSED_PARAMETER") args: ControllerArgs): JsonObject {
        val overview = CoreRuntime.listMitmModules()
        overview.yamlParseError?.let { throw ControllerException(422, "yaml_parse_error", it) }
        val redact = shouldRedactSecrets()
        return jsonOf(
            "modules" to overview.modules.map { m ->
                jsonOf(
                    "name" to m.name,
                    "title" to m.displayTitle,
                    "enabled" to m.enabled,
                    "inForce" to m.inForce,
                    "sourceUrl" to if (redact && m.sourceUrl.isNotBlank()) redactor.redactUrl(m.sourceUrl) else m.sourceUrl,
                    "description" to m.description,
                    "author" to m.author,
                    "iconUrl" to m.iconUrl,
                    "problem" to m.problem,
                )
            },
        )
    }

    suspend fun editModule(args: ControllerArgs): JsonObject {
        val action = args.required("action")
        val res = executeControllerModuleAction(mapRpc = ::mapRpcError) {
            when (action) {
                "enable" -> CoreRuntime.setMitmModuleEnabled(args.required("name"), true, source = ProfileHistorySource.REMOTE)
                "disable" -> CoreRuntime.setMitmModuleEnabled(args.required("name"), false, source = ProfileHistorySource.REMOTE)
                "install_url" -> CoreRuntime.installMitmModuleFromUrl(
                    args.required("url"),
                    args.text("name").orEmpty(),
                    source = ProfileHistorySource.REMOTE,
                )
                "install_text" -> CoreRuntime.installMitmModuleText(
                    args.text("name").orEmpty(),
                    args.required("content"),
                    source = ProfileHistorySource.REMOTE,
                )
                "update" -> CoreRuntime.updateMitmModule(args.required("name"), source = ProfileHistorySource.REMOTE)
                "delete" -> CoreRuntime.deleteMitmModule(args.required("name"), source = ProfileHistorySource.REMOTE)
                else -> throw invalidArgument("Unknown action: $action")
            }
        }
        val activeProfile = CoreRuntime.listProfiles().let { list ->
            list.profiles.firstOrNull { it.id == list.activeId }
        }
        if (activeProfile != null) {
            changeNotifier.notifyPersistentProfileChange(activeProfile.id, activeProfile.name, "修改模块")
        }
        val latest = listModules(ControllerArgs(JsonObject(emptyMap())))
        return jsonOf(
            "action" to action,
            "name" to args.text("name"),
            "message" to res.message,
            "modules" to latest["modules"],
        )
    }

    suspend fun tailscaleStatus(args: ControllerArgs): JsonObject {
        val includePeers = args.boolean("includePeers") ?: true
        val onlineOnly = args.boolean("onlineOnly") ?: false
        val overview = CoreRuntime.getTailscaleOverview()
        return tailscaleOverviewToJson(overview, includePeers = includePeers, onlineOnly = onlineOnly)
    }

    suspend fun editTailscale(args: ControllerArgs): JsonObject {
        val keys = listOf(
            "enable",
            "hostname",
            "authKey",
            "controlUrl",
            "ephemeral",
            "acceptRoutes",
            "exitNode",
            "exitNodeAllowLanAccess",
            "dialerProxy",
            "exposeControllerPort",
            "inboundTcpPorts",
            "inboundUdpPorts",
        )
        if (keys.none { args.has(it) }) {
            throw invalidArgument("Give at least one Tailscale setting to update")
        }
        val current = CoreRuntime.settings().tailscale
        val nextDialer = if (args.has("dialerProxy")) {
            val raw = args.string("dialerProxy")?.trim().orEmpty()
            if (raw.equals("DIRECT", ignoreCase = true)) "" else raw
        } else {
            current.dialerProxy
        }
        val updated = current.copy(
            enable = args.boolean("enable") ?: current.enable,
            hostname = if (args.has("hostname")) args.string("hostname")?.trim().orEmpty() else current.hostname,
            authKey = if (args.has("authKey")) args.string("authKey")?.trim().orEmpty() else current.authKey,
            controlUrl = if (args.has("controlUrl")) args.string("controlUrl")?.trim().orEmpty() else current.controlUrl,
            ephemeral = args.boolean("ephemeral") ?: current.ephemeral,
            acceptRoutes = args.boolean("acceptRoutes") ?: current.acceptRoutes,
            exitNode = if (args.has("exitNode")) args.string("exitNode")?.trim().orEmpty() else current.exitNode,
            exitNodeAllowLanAccess = args.boolean("exitNodeAllowLanAccess") ?: current.exitNodeAllowLanAccess,
            dialerProxy = nextDialer,
            exposeControllerPort = args.boolean("exposeControllerPort") ?: current.exposeControllerPort,
            inboundTcpPorts = if (args.has("inboundTcpPorts")) args.integers("inboundTcpPorts")!! else current.inboundTcpPorts,
            inboundUdpPorts = if (args.has("inboundUdpPorts")) args.integers("inboundUdpPorts")!! else current.inboundUdpPorts,
        )
        val res = runProfileOp { CoreRuntime.updateTailscaleConfig(updated) }
        val overview = CoreRuntime.getTailscaleOverview()
        val body = LinkedHashMap<String, JsonElement>(
            tailscaleOverviewToJson(overview, includePeers = false, onlineOnly = false),
        )
        body["message"] = jsonValueOf(res.message)
        body["warnings"] = jsonValueOf(warningsToJson(res.warnings))
        return JsonObject(body)
    }

    suspend fun tailscaleAuth(args: ControllerArgs): JsonObject {
        val action = args.required("action").lowercase()
        val res = try {
            when (action) {
                "login" -> CoreRuntime.tailscaleLogin()
                "logout" -> CoreRuntime.tailscaleLogout()
                else -> throw invalidArgument("action must be login or logout")
            }
        } catch (e: RpcException) {
            throw mapRpcError(e)
        }
        if (!res.ok) throw ControllerException(400, "tailscale_auth_failed", res.message)
        val overview = CoreRuntime.getTailscaleOverview()
        val st = overview.status
        return jsonOf(
            "action" to action,
            "message" to res.message,
            "state" to st.state.wireValue,
            "loginState" to st.loginState.name.lowercase(),
            "loginUrl" to (res.data?.takeIf { it.isNotBlank() } ?: st.loginUrl.takeIf { it.isNotBlank() }),
            "tailscaleIps" to tailscaleAddresses(),
        )
    }

    suspend fun tailscalePing(args: ControllerArgs): JsonObject {
        val target = args.required("target")
        val timeoutMs = (args.integer("timeoutMs") ?: 5_000).coerceIn(500, 30_000)
        val overview = CoreRuntime.getTailscaleOverview()
        val matchedPeer = overview.status.peers.firstOrNull { peer ->
            target in peer.addrs ||
                peer.id == target ||
                peer.name.equals(target, ignoreCase = true) ||
                peer.displayName(overview.status.tailnetName).equals(target, ignoreCase = true) ||
                peer.dnsName.trimEnd('.').equals(target.trimEnd('.'), ignoreCase = true)
        }
        val addr = if (matchedPeer != null && target !in matchedPeer.addrs) {
            matchedPeer.addrs.firstOrNull() ?: target
        } else {
            target
        }
        val res = CoreRuntime.tailscalePing(addr, timeoutMs)
        return jsonOf(
            "target" to target,
            "addr" to res.addr,
            "peerName" to matchedPeer?.displayName(overview.status.tailnetName),
            "ok" to res.ok,
            "latencyUs" to res.latencyUs,
            "latencyMs" to res.latencyMs,
            "path" to res.path.takeIf { it.isNotBlank() },
            "via" to res.via.takeIf { it.isNotBlank() },
            "error" to res.error,
        )
    }

    private fun tailscaleOverviewToJson(
        overview: io.concordsurge.shared.model.TailscaleOverview,
        includePeers: Boolean,
        onlineOnly: Boolean,
    ): JsonObject {
        val cfg = overview.config
        val st = overview.status
        val tsIps = tailscaleAddresses()
        val ctrlCfg = ControllerSettings.get(appContext)
        val exposedViaKernel = tsIps.isNotEmpty() &&
            st.tailscaleIps.isEmpty() &&
            ctrlCfg.bindAddress == CONTROLLER_ANY_ADDRESS
        val peersList = if (onlineOnly) st.peers.filter { it.online } else st.peers

        fun peerJson(peer: TailscalePeer): JsonObject = jsonOf(
            "id" to peer.id,
            "name" to peer.displayName(st.tailnetName),
            "dnsName" to peer.dnsName.trimEnd('.').takeIf { it.isNotBlank() },
            "addrs" to peer.addrs,
            "os" to peer.os.takeIf { it.isNotBlank() },
            "online" to peer.online,
            "exitOption" to peer.exitOption,
            "isCurrentExit" to (st.exitNode.isNotBlank() && st.exitNode == peer.id),
            "routes" to peer.routes,
            "rx" to peer.rx,
            "tx" to peer.tx,
            "lastSeen" to formatIso(peer.lastSeenMs),
            "keyExpiry" to formatIso(peer.keyExpiryMs),
        )

        return buildMap<String, Any?> {
            put("enabled", cfg.enable)
            put("state", st.state.wireValue)
            put("loginState", st.loginState.name.lowercase())
            put("loginUrl", st.loginUrl.takeIf { it.isNotBlank() })
            put("loginError", st.loginError.takeIf { it.isNotBlank() })
            put("error", st.error.takeIf { it.isNotBlank() })
            put("tailnetName", st.tailnetName.takeIf { it.isNotBlank() })
            put("exitNode", st.exitNode.takeIf { it.isNotBlank() })
            put("tailscaleIps", tsIps)
            put("own", st.own?.let(::peerJson))
            put("onlinePeers", st.onlinePeersCount)
            put("totalPeers", st.peers.size)
            put("goMemoryBytes", st.goMemoryBytes)
            put("effectiveInboundTcpPorts", st.effectiveInboundTcpPorts)
            put("effectiveInboundUdpPorts", st.effectiveInboundUdpPorts)
            put("controllerExposed", st.controllerExposed || exposedViaKernel)
            put(
                "config",
                jsonOf(
                    "enable" to cfg.enable,
                    "hostname" to cfg.hostname.takeIf { it.isNotBlank() },
                    "hasAuthKey" to cfg.authKey.isNotBlank(),
                    "controlUrl" to cfg.controlUrl.takeIf { it.isNotBlank() },
                    "ephemeral" to cfg.ephemeral,
                    "acceptRoutes" to cfg.acceptRoutes,
                    "exitNode" to cfg.exitNode.takeIf { it.isNotBlank() },
                    "exitNodeAllowLanAccess" to cfg.exitNodeAllowLanAccess,
                    "dialerProxy" to cfg.dialerProxy.takeIf { it.isNotBlank() },
                    "exposeControllerPort" to cfg.exposeControllerPort,
                    "inboundTcpPorts" to cfg.inboundTcpPorts,
                    "inboundUdpPorts" to cfg.inboundUdpPorts,
                ),
            )
            if (includePeers) {
                put("peers", peersList.map(::peerJson))
            }
        }.let(::jsonMap)
    }

    // ---- Internal Helpers ----

    private fun resolveProfileId(given: String?): String =
        given ?: CoreRuntime.listProfiles().activeId

    private fun findProfileOrThrow(givenId: String?) =
        CoreRuntime.listProfiles().let { list ->
            val wanted = givenId ?: list.activeId
            list.profiles.firstOrNull { it.id == wanted } ?: throw notFound("profile", wanted)
        }

    private suspend fun runProfileOp(block: suspend () -> io.concordsurge.shared.model.OperationResult): io.concordsurge.shared.model.OperationResult =
        try {
            block().also { if (!it.ok) throw ControllerException(400, "operation_failed", it.message) }
        } catch (e: ControllerException) {
            throw e
        } catch (e: RpcException) {
            throw mapRpcError(e)
        } catch (e: IllegalArgumentException) {
            throw invalidArgument(e.message ?: "Invalid argument")
        }

    private suspend fun callRpc(
        method: String,
        params: JsonElement? = null,
        timeoutMs: Long = 15_000L,
        requireConfig: Boolean = true,
    ): JsonElement = try {
        CoreRuntime.callCoreRpc(method, params, timeoutMs, requireConfig)
    } catch (e: RpcException) {
        throw mapRpcError(e)
    }

    private suspend fun callRpcObject(
        method: String,
        params: JsonElement? = null,
        timeoutMs: Long = 15_000L,
        requireConfig: Boolean = true,
    ): JsonObject = callRpc(method, params, timeoutMs, requireConfig).jsonObject

    private fun mapRpcError(error: RpcException): ControllerException = mapControllerRpcError(error)

    private suspend fun <T> orNull(block: suspend () -> T): T? = try {
        block()
    } catch (_: Throwable) {
        null
    }

    private fun warningsToJson(warnings: List<CoreWarning>): List<JsonObject> =
        warnings.map { w -> jsonOf("code" to w.code, "level" to w.level.name.lowercase(), "message" to w.message) }

    private fun formatIso(epochMs: Long): String? =
        formatEpochIso(epochMs)
}

internal fun formatEpochIso(epochMs: Long): String? =
    epochMs.takeIf { it > 0L }?.let { Instant.ofEpochMilli(it).toString() }

internal fun connectionRecordToJson(rec: RequestRecord, packageName: String? = null): JsonObject =
    buildMap<String, Any?> {
        put("id", rec.id.toString())
        put("active", rec.active)
        put("start", formatEpochIso(rec.beganMs))
        put("network", rec.network)
        put("sourceIp", rec.sourceIp)
        put("sourcePort", rec.sourcePort)
        put("destinationIp", rec.destinationIp)
        put("destinationPort", rec.destinationPort)
        put("host", rec.host)
        put("sniffHost", rec.sniffHost)
        put("process", rec.process)
        put("uid", rec.uid)
        put("packageName", packageName)
        put("rule", rec.rule)
        put("rulePayload", rec.rulePayload)
        put("chains", rec.chains)
        put("upload", rec.upload)
        put("download", rec.download)
        if (rec.failure != null) {
            put("failure", mapOf("kind" to rec.failure!!.kind, "message" to rec.failure!!.message))
        }
        if (!rec.active && rec.end != null) {
            put("endedAt", formatEpochIso(rec.end!!.endedAt))
            put("endReason", rec.end!!.reason)
        }
        if (rec.collapsedCount > 1) {
            put("collapsedCount", rec.collapsedCount)
            if (rec.collapsedSinceMs > 0L) {
                put("collapsedSince", formatEpochIso(rec.collapsedSinceMs))
            }
        }
        rec.effectiveInterceptMode?.let { put("interceptMode", it) }
        rec.synCount?.let { put("synCount", it) }
    }.let(::jsonMap)

internal suspend fun exportConnectionsResponse(
    store: ObservabilityStore,
    exportEnabled: Boolean,
    args: ControllerArgs,
    packageResolver: (Int) -> String? = { null },
    maxLongPollWaiters: Int = MAX_LONG_POLL_WAITERS,
): JsonObject = exportConnectionsResponse(
    store = store,
    exportEnabled = { exportEnabled },
    args = args,
    packageResolver = packageResolver,
    maxLongPollWaiters = maxLongPollWaiters,
)

internal suspend fun exportConnectionsResponse(
    store: ObservabilityStore,
    exportEnabled: () -> Boolean,
    args: ControllerArgs,
    packageResolver: (Int) -> String? = { null },
    maxLongPollWaiters: Int = MAX_LONG_POLL_WAITERS,
): JsonObject {
    if (!exportEnabled()) {
        throw ControllerException(403, "export_disabled", EXPORT_DISABLED_MESSAGE)
    }
    val cursor = args.long("cursor") ?: 0L
    if (cursor < 0L) {
        throw invalidArgument("cursor must be >= 0")
    }
    val rawWaitMs = args.long("waitMs") ?: 0L
    if (rawWaitMs < 0L) {
        throw invalidArgument("waitMs must be >= 0")
    }
    val waitMs = rawWaitMs.coerceAtMost(MAX_EXPORT_WAIT_MS)
    val limit = args.limit(ObservabilityStore.DEFAULT_EXPORT_LIMIT, ObservabilityStore.MAX_EXPORT_LIMIT)
    val expectedInstanceId = args.text("instanceId")

    var read = store.exportClosedConnectionsWithSignal(
        cursor = cursor,
        limit = limit,
        expectedInstanceId = expectedInstanceId,
    )

    if (waitMs > 0L && read.page.items.isEmpty() && !read.page.gap &&
        store.tryAcquireExportWaiter(maxLongPollWaiters)
    ) {
        try {
            val deadlineNs = System.nanoTime() + TimeUnit.MILLISECONDS.toNanos(waitMs)
            while (read.page.items.isEmpty() && !read.page.gap) {
                if (!exportEnabled()) {
                    throw ControllerException(403, "export_disabled", EXPORT_DISABLED_MESSAGE)
                }
                val remainingMs = TimeUnit.NANOSECONDS.toMillis(deadlineNs - System.nanoTime())
                if (remainingMs <= 0L) break
                val woken = store.awaitExportChange(read.changeSignal, remainingMs)
                if (!exportEnabled()) {
                    throw ControllerException(403, "export_disabled", EXPORT_DISABLED_MESSAGE)
                }
                read = store.exportClosedConnectionsWithSignal(
                    cursor = cursor,
                    limit = limit,
                    expectedInstanceId = expectedInstanceId,
                )
                if (!woken) break
            }
        } finally {
            store.releaseExportWaiter()
        }
    }

    val page = read.page
    store.recordExportServed(page.items.size)
    return buildJsonObject {
        put("instanceId", page.instanceId)
        put("cursor", page.cursor)
        put("nextCursor", page.nextCursor)
        put("hasMore", page.hasMore)
        put("gap", page.gap)
        put("gapReason", page.gapReason)
        put("droppedCount", page.droppedCount)
        put("oldestSeq", page.oldestSeq)
        put("latestSeq", page.latestSeq)
        put("bufferedCount", page.bufferedCount)
        put("bufferCapacity", page.bufferCapacity)
        put(
            "connections",
            JsonArray(
                page.items.map { item ->
                    exportConnectionRecordToJson(
                        item = item,
                        packageName = item.record.uid?.let(packageResolver),
                    )
                },
            ),
        )
    }
}

internal fun exportConnectionRecordToJson(
    item: ObservabilityStore.ExportConnectionRecord,
    packageName: String? = null,
): JsonObject {
    val rec = item.record
    val beganMs = rec.beganMs
    val endedAtMs = rec.end?.endedAt ?: 0L
    val failure = rec.failure
    return buildJsonObject {
        put("seq", item.seq)
        put("id", rec.id.toString())
        put("start", formatEpochIso(beganMs))
        put("startMs", beganMs)
        put("endedAt", formatEpochIso(endedAtMs))
        put("endedAtMs", endedAtMs)
        put("durationMs", rec.durationMs(endedAtMs))
        put("network", rec.network)
        put("protocol", rec.displayProtocol)
        put("inboundType", rec.inboundType)
        put("sourceIp", rec.sourceIp)
        put("sourcePort", rec.sourcePort)
        put("destinationIp", rec.destinationIp)
        put("destinationPort", rec.destinationPort)
        put("host", rec.host)
        put("sniffHost", rec.sniffHost)
        put("displayHost", rec.displayHost)
        put("dnsMode", rec.dnsMode)
        put("process", rec.process)
        put("uid", rec.uid)
        put("packageName", packageName)
        put("rule", rec.rule)
        put("rulePayload", rec.rulePayload)
        put("ruleIndex", rec.ruleIndex)
        put("chains", JsonArray(rec.chains.map(::JsonPrimitive)))
        put("exitNode", rec.exitNode)
        put("upload", rec.upload)
        put("download", rec.download)
        put("mitm", rec.mitm)
        put(
            "failure",
            if (failure != null) {
                buildJsonObject {
                    put("kind", failure.kind)
                    put("message", failure.message)
                }
            } else {
                JsonNull
            },
        )
        put("endReason", rec.end?.reason)
        put("endMessage", rec.end?.message?.takeIf { it.isNotBlank() })
        put("interceptMode", rec.effectiveInterceptMode)
        put("synCount", rec.synCount)
    }
}

internal fun previewOf(bytes: ByteArray, truncated: Boolean, encoding: String? = null): JsonObject {
    val text = utf8Prefix(bytes, BODY_PREVIEW_BYTES)
    return buildMap<String, Any?> {
        put("format", if (text != null) "utf-8" else "base64")
        put("data", text ?: Base64.getEncoder().encodeToString(bytes.copyOf(minOf(bytes.size, BODY_PREVIEW_BYTES))))
        put("size", bytes.size)
        put("truncated", truncated || bytes.size > BODY_PREVIEW_BYTES)
        if (encoding != null) put("encoding", encoding)
    }.let(::jsonMap)
}

/** Null where the bytes are not UTF-8 text; a cut never splits a character. */
private fun utf8Prefix(bytes: ByteArray, limit: Int): String? {
    var end = minOf(bytes.size, limit)
    if (end < bytes.size) {
        while (end > 0 && bytes[end].toInt() and 0xC0 == 0x80) end--
    }
    return try {
        Charsets.UTF_8.newDecoder().decode(ByteBuffer.wrap(bytes, 0, end)).toString().takeIf { '\u0000' !in it }
    } catch (_: CharacterCodingException) {
        null
    }
}

internal fun mapControllerRpcError(error: RpcException): ControllerException {
    val status = when (error.kind) {
        "invalid_field", "invalid_argument", "invalid_params" -> 400
        "not_found" -> 404
        "conflict" -> 409
        "timeout" -> 504
        else -> 500
    }
    return ControllerException(status, error.kind ?: "rpc_error", error.message ?: error.toString())
}

internal suspend fun executeControllerModuleAction(
    mapRpc: (RpcException) -> ControllerException = ::mapControllerRpcError,
    block: suspend () -> OperationResult,
): OperationResult {
    val res = try {
        block()
    } catch (e: IllegalArgumentException) {
        throw invalidArgument(e.message ?: "Invalid module arguments")
    } catch (e: SecurityException) {
        throw invalidArgument(e.message ?: "Invalid module path")
    } catch (e: RpcException) {
        throw mapRpc(e)
    }
    if (!res.ok) throw ControllerException(400, "module_operation_failed", res.message)
    return res
}
