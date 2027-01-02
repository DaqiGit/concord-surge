package io.concordsurge.data

import android.content.ComponentName
import android.content.Context
import android.content.Intent
import android.content.ServiceConnection
import android.os.Debug
import android.os.IBinder
import android.os.SystemClock
import android.util.Log
import io.concordsurge.core.ipc.CoreIpcService
import io.concordsurge.core.mitm.MitmModuleViewParser
import io.concordsurge.core.runtime.SubscriptionScheduleManager
import io.concordsurge.data.dns.ProxyDohProbeResponse
import io.concordsurge.shared.ipc.ICoreCallback
import io.concordsurge.shared.ipc.ICoreService
import io.concordsurge.shared.ipc.LargeText
import io.concordsurge.shared.model.BackupCreateResult
import io.concordsurge.shared.model.BackupRestoreResult
import io.concordsurge.shared.model.ControllerAccessMode
import io.concordsurge.shared.model.ControllerState
import io.concordsurge.shared.model.CoreStatus
import io.concordsurge.shared.model.CoreWarning
import io.concordsurge.shared.model.DecodeLinksResult
import io.concordsurge.shared.model.DnsConfigState
import io.concordsurge.shared.model.DnsFilterMode
import io.concordsurge.shared.model.DnsPage
import io.concordsurge.shared.model.DnsProbeRecord
import io.concordsurge.shared.model.DnsProbeResult
import io.concordsurge.shared.model.DnsRecord
import io.concordsurge.shared.model.EngineInfo
import io.concordsurge.shared.model.Ipv6Mode
import io.concordsurge.shared.model.LanProxyConfig
import io.concordsurge.shared.model.LogPage
import io.concordsurge.shared.model.MemoryBudget
import io.concordsurge.shared.model.MemorySnapshot
import io.concordsurge.shared.model.MitmActionInfo
import io.concordsurge.shared.model.MitmAdvancedUpdateRequest
import io.concordsurge.shared.model.MitmBodyPayload
import io.concordsurge.shared.model.MitmConfigState
import io.concordsurge.shared.model.MitmModuleArgumentsState
import io.concordsurge.shared.model.MitmModuleViewInfo
import io.concordsurge.shared.model.MitmModulesOverview
import io.concordsurge.shared.model.MitmExchangeDetail
import io.concordsurge.shared.model.MitmExchangeSummary
import io.concordsurge.shared.model.MitmQueryFacets
import io.concordsurge.shared.model.MitmQueryPage
import io.concordsurge.shared.model.MitmRewriteConfig
import io.concordsurge.shared.model.MitmRouteInfo
import io.concordsurge.shared.model.MitmScriptRunOutput
import io.concordsurge.shared.model.MitmTrustStatus
import io.concordsurge.shared.model.MitmValidateIssue
import io.concordsurge.shared.model.MitmValidateOutput
import io.concordsurge.shared.model.NetworkScriptsOverview
import io.concordsurge.shared.model.NodeEditData
import io.concordsurge.shared.model.NodeReferences
import io.concordsurge.shared.model.OperationResult
import io.concordsurge.shared.model.PendingSubscriptionUpdatePreview
import io.concordsurge.shared.model.PerAppConfig
import io.concordsurge.shared.model.PolicyStatsSnapshot
import io.concordsurge.shared.model.ProfileHistoryDiff
import io.concordsurge.shared.model.ProfileHistoryListResult
import io.concordsurge.shared.model.ProfileListResult
import io.concordsurge.shared.model.ProfileMeta
import io.concordsurge.shared.model.ProviderListResult
import io.concordsurge.shared.model.ProxyGroupDraft
import io.concordsurge.shared.model.ProxyGroupEditData
import io.concordsurge.shared.model.ProxyMode
import io.concordsurge.shared.model.ProxyOverview
import io.concordsurge.shared.model.QuicBlockMode
import io.concordsurge.shared.model.RejectDropMode
import io.concordsurge.shared.model.RequestFilterMode
import io.concordsurge.shared.model.RequestPage
import io.concordsurge.shared.model.SubscriptionAutoUpdateMode
import io.concordsurge.shared.model.RequestRecord
import io.concordsurge.shared.model.RpcCallResult
import io.concordsurge.shared.model.RulesOverview
import io.concordsurge.shared.model.SettingsState
import io.concordsurge.shared.model.SharedJson
import io.concordsurge.shared.model.StormMatcherRules
import io.concordsurge.shared.model.TailscaleConfig
import io.concordsurge.shared.model.TailscaleOverview
import io.concordsurge.shared.model.TailscalePingResult
import io.concordsurge.shared.model.ThemeMode
import io.concordsurge.shared.model.ThemePalette
import io.concordsurge.shared.model.TrafficSnapshot
// --- Package B ---
import io.concordsurge.shared.model.UsageStatsReport
import io.concordsurge.ui.diagnostics.DnsTraceResultModel
import io.concordsurge.ui.diagnostics.RouteMatchRequest
import io.concordsurge.ui.diagnostics.RouteMatchResultModel
import io.concordsurge.ui.diagnostics.RouteTesterParser
import io.concordsurge.shared.model.VpnRunState
import io.concordsurge.ui.ActivityCounts
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.flow.MutableSharedFlow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharedFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asSharedFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import kotlinx.serialization.decodeFromString
import kotlinx.serialization.encodeToString
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonNull
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.booleanOrNull
import kotlinx.serialization.json.buildJsonArray
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.intOrNull
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import kotlinx.serialization.json.longOrNull
import kotlinx.serialization.json.put

data class DelayUpdateEvent(
    val runId: String,
    val proxyName: String,
    val delayMs: Int,
    val done: Boolean,
)

/**
 * Main-process IPC repository communicating with `CoreIpcService` (`android:process=":core"`).
 */
class CoreRepository(private val appContext: Context) {

    private val codec = SharedJson.codec

    @Volatile
    private var service: ICoreService? = null

    private val _connected = MutableStateFlow(false)
    val connected: StateFlow<Boolean> = _connected.asStateFlow()

    private val _status = MutableStateFlow(CoreStatus())
    val status: StateFlow<CoreStatus> = _status.asStateFlow()

    private val _counts = MutableStateFlow(ActivityCounts())
    val counts: StateFlow<ActivityCounts> = _counts.asStateFlow()

    private val _traffic = MutableStateFlow(TrafficSnapshot())
    val traffic: StateFlow<TrafficSnapshot> = _traffic.asStateFlow()

    private val _requestsRevision = MutableStateFlow(0L)
    val requestsRevision: StateFlow<Long> = _requestsRevision.asStateFlow()

    private val _dnsRevision = MutableStateFlow(0L)
    val dnsRevision: StateFlow<Long> = _dnsRevision.asStateFlow()

    private val _statsRevision = MutableStateFlow(0L)
    val statsRevision: StateFlow<Long> = _statsRevision.asStateFlow()

    private val _delayUpdates = MutableSharedFlow<DelayUpdateEvent>(extraBufferCapacity = 4096)
    val delayUpdates: SharedFlow<DelayUpdateEvent> = _delayUpdates.asSharedFlow()

    /** What the user should know about, though they did not ask for it. */
    private val _notices = MutableSharedFlow<String>(extraBufferCapacity = 4)
    val notices: SharedFlow<String> = _notices.asSharedFlow()

    private fun publishStatus(live: CoreStatus): CoreStatus {
        _counts.value = ActivityCounts(live.activeConnections, live.recentRequestsCount, live.recentDnsCount)
        val normalized = if (
            live.activeConnections == 0 &&
            live.recentRequestsCount == 0 &&
            live.recentDnsCount == 0
        ) {
            live
        } else {
            live.copy(activeConnections = 0, recentRequestsCount = 0, recentDnsCount = 0)
        }
        _status.value = normalized
        return live
    }

    private val callback = object : ICoreCallback.Stub() {
        override fun onStatusChanged(statusJson: String?) {
            if (statusJson.isNullOrBlank()) return
            runCatching { codec.decodeFromString<CoreStatus>(statusJson) }
                .onSuccess(::publishStatus)
        }

        override fun onTrafficUpdated(trafficJson: String?) {
            if (trafficJson.isNullOrBlank()) return
            runCatching { codec.decodeFromString<TrafficSnapshot>(trafficJson) }
                .onSuccess { _traffic.value = it }
        }

        override fun onObservabilityChanged(
            activeConnections: Int,
            recentRequests: Int,
            recentDns: Int,
            requestsRevision: Long,
            dnsRevision: Long,
            statsRevision: Long,
        ) {
            _counts.value = ActivityCounts(activeConnections, recentRequests, recentDns)
            _requestsRevision.value = requestsRevision
            _dnsRevision.value = dnsRevision
            _statsRevision.value = statsRevision
        }

        override fun onDelayResult(runId: String?, proxyName: String?, delayMs: Int, done: Boolean) {
            _delayUpdates.tryEmit(
                DelayUpdateEvent(
                    runId = runId.orEmpty(),
                    proxyName = proxyName.orEmpty(),
                    delayMs = delayMs,
                    done = done,
                ),
            )
        }
    }

    private val connection = object : ServiceConnection {
        override fun onServiceConnected(name: ComponentName?, binder: IBinder?) {
            val proxy = ICoreService.Stub.asInterface(binder)
            service = proxy
            _connected.value = true
            scope.launch {
                runCatching {
                    proxy.registerCallback(callback)
                    proxy.setUiVisible(uiVisible)
                }
                recovery.onReconnected()?.let { plan -> recover(plan) }
            }
        }

        override fun onServiceDisconnected(name: ComponentName?) {
            onServiceLost()
        }

        override fun onBindingDied(name: ComponentName?) {
            // Android will not reconnect a dead binding by itself.
            onServiceLost()
            runCatching { appContext.unbindService(this) }
            bind()
        }
    }

    /** The `:core` process died and its VPN with it; stale figures must not look live. */
    private fun onServiceLost() {
        recovery.onLost(_status.value)
        service = null
        _connected.value = false
        _counts.value = ActivityCounts()
        _status.update {
            it.copy(
                state = VpnRunState.STOPPED,
                localProxy = VpnRunState.STOPPED,
                engine = EngineInfo(),
                activeConnections = 0,
                recentRequestsCount = 0,
                recentDnsCount = 0,
                startedAtMs = 0L,
                lastError = null,
                errorSeq = 0L,
            )
        }
        _traffic.value = TrafficSnapshot()
    }

    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
    private val recovery = CoreRecovery(SystemClock::elapsedRealtime)

    private suspend fun recover(plan: CoreRecovery.Plan) {
        Log.w(TAG, "The core process was lost; $plan")
        val what = if (plan.vpn) "VPN " else "本地代理"
        if (plan.giveUp) {
            _notices.tryEmit("核心进程连续异常退出，${what}已停止，请手动启动")
            return
        }
        val restored = (!plan.vpn || startVpn()?.let { it.lastError == null } == true) and
            (!plan.localProxy || startLocalProxy().ok)
        _notices.tryEmit(if (restored) "核心进程曾异常退出，${what}已自动恢复" else "核心进程异常退出，${what}没能自动恢复，请手动启动")
    }

    @Volatile
    private var uiVisible = false

    fun bind() {
        val intent = Intent(appContext, CoreIpcService::class.java)
        appContext.bindService(intent, connection, Context.BIND_AUTO_CREATE)
    }

    fun unbind() {
        val proxy = service
        service = null
        _connected.value = false
        scope.launch {
            if (proxy != null) {
                runCatching {
                    proxy.setUiVisible(false)
                    proxy.unregisterCallback(callback)
                }
            }
            runCatching { appContext.unbindService(connection) }
        }
    }

    fun setUiVisible(visible: Boolean) {
        uiVisible = visible
        val proxy = service ?: return
        scope.launch {
            runCatching { proxy.setUiVisible(uiVisible) }
        }
    }

    /** Walks every mapping of the process, which is far too slow for the main thread. */
    suspend fun readAppProcessPssKb(): Int = withContext(Dispatchers.IO) {
        Debug.MemoryInfo().also(Debug::getMemoryInfo).totalPss
    }

    suspend fun fetchStatus(): CoreStatus? = withContext(Dispatchers.IO) {
        val raw = runCatching { service?.getStatusJson() }.getOrNull() ?: return@withContext null
        runCatching { codec.decodeFromString<CoreStatus>(raw) }.getOrNull()?.let(::publishStatus)
    }

    suspend fun fetchMemorySnapshot(): MemorySnapshot? = withContext(Dispatchers.IO) {
        val raw = runCatching { service?.getMemorySnapshotJson() }.getOrNull() ?: return@withContext null
        runCatching { codec.decodeFromString<MemorySnapshot>(raw) }.getOrNull()
    }

    suspend fun fetchProfileMeta(): ProfileMeta? = withContext(Dispatchers.IO) {
        val raw = runCatching { service?.getProfileMetaJson() }.getOrNull() ?: return@withContext null
        runCatching { codec.decodeFromString<ProfileMeta>(raw) }.getOrNull()
    }

    suspend fun saveAndApplyProfile(name: String, yamlContent: String): CoreStatus? =
        withContext(Dispatchers.IO) {
            val raw = runCatching { service?.saveAndApplyProfile(name, LargeText(yamlContent)) }.getOrNull()
                ?: return@withContext null
            runCatching { codec.decodeFromString<CoreStatus>(raw) }.getOrNull()?.let(::publishStatus)
        }

    // ---- Multi-Profile & Subscription Management ----

    suspend fun listProfiles(): ProfileListResult = withContext(Dispatchers.IO) {
        val raw = runCatching { service?.listProfilesJson()?.value }.getOrNull()
            ?: return@withContext ProfileListResult(error = "核心服务未连接")
        runCatching { codec.decodeFromString<ProfileListResult>(raw) }
            .getOrElse { ProfileListResult(error = it.message) }
    }

    suspend fun createBlankProfile(name: String): ProfileListResult = withContext(Dispatchers.IO) {
        val raw = runCatching { service?.createBlankProfileJson(name) }.getOrNull()
            ?: return@withContext ProfileListResult(error = "核心服务未连接")
        runCatching { codec.decodeFromString<ProfileListResult>(raw) }
            .getOrElse { ProfileListResult(error = it.message) }
    }

    suspend fun importSubscription(name: String, url: String): OperationResult =
        withContext(Dispatchers.IO) {
            decodeOpResult(runCatching { service?.importSubscriptionJson(name, url) }.getOrNull())
        }

    suspend fun updateSubscription(profileId: String): OperationResult =
        withContext(Dispatchers.IO) {
            decodeOpResult(runCatching { service?.updateSubscriptionJson(profileId) }.getOrNull())
        }

    suspend fun getPendingSubscriptionUpdatePreview(profileId: String): PendingSubscriptionUpdatePreview =
        withContext(Dispatchers.IO) {
            val raw = runCatching { service?.getPendingSubscriptionUpdatePreviewJson(profileId)?.value }.getOrNull()
                ?: return@withContext PendingSubscriptionUpdatePreview(profileId = profileId, error = NOT_CONNECTED)
            runCatching { codec.decodeFromString<PendingSubscriptionUpdatePreview>(raw) }
                .getOrElse { PendingSubscriptionUpdatePreview(profileId = profileId, error = it.message ?: "解码失败") }
        }

    suspend fun confirmSubscriptionUpdate(profileId: String): OperationResult =
        withContext(Dispatchers.IO) {
            decodeOpResult(runCatching { service?.confirmSubscriptionUpdateJson(profileId) }.getOrNull())
        }

    suspend fun cancelPendingSubscriptionUpdate(profileId: String) = withContext(Dispatchers.IO) {
        runCatching { service?.cancelPendingSubscriptionUpdate(profileId) }
        Unit
    }

    suspend fun importLocalProfile(name: String, yamlContent: String): OperationResult =
        withContext(Dispatchers.IO) {
            decodeOpResult(runCatching { service?.importLocalProfileJson(name, LargeText(yamlContent)) }.getOrNull())
        }

    suspend fun switchProfile(profileId: String): OperationResult = withContext(Dispatchers.IO) {
        decodeOpResult(runCatching { service?.switchProfileJson(profileId) }.getOrNull())
    }

    suspend fun renameProfile(profileId: String, newName: String): ProfileListResult =
        withContext(Dispatchers.IO) {
            val raw = runCatching { service?.renameProfileJson(profileId, newName) }.getOrNull()
                ?: return@withContext ProfileListResult(error = "核心服务未连接")
            runCatching { codec.decodeFromString<ProfileListResult>(raw) }
                .getOrElse { ProfileListResult(error = it.message) }
        }

    suspend fun duplicateProfile(profileId: String): ProfileListResult = withContext(Dispatchers.IO) {
        val raw = runCatching { service?.duplicateProfileJson(profileId) }.getOrNull()
            ?: return@withContext ProfileListResult(error = "核心服务未连接")
        runCatching { codec.decodeFromString<ProfileListResult>(raw) }
            .getOrElse { ProfileListResult(error = it.message) }
    }

    suspend fun deleteProfile(profileId: String): OperationResult = withContext(Dispatchers.IO) {
        decodeOpResult(runCatching { service?.deleteProfileJson(profileId) }.getOrNull())
    }

    /** The profile's text (the active one's for a blank id), or null when it could not be read. */
    suspend fun readProfileYaml(profileId: String): String? = withContext(Dispatchers.IO) {
        runCatching { service?.readProfileYaml(profileId)?.value }.getOrNull()
    }

    suspend fun saveProfileYamlById(profileId: String, yamlContent: String): OperationResult =
        withContext(Dispatchers.IO) {
            decodeOpResult(runCatching { service?.saveProfileYamlById(profileId, LargeText(yamlContent)) }.getOrNull())
        }

    suspend fun listProfileHistory(profileId: String): ProfileHistoryListResult =
        withContext(Dispatchers.IO) {
            val raw = runCatching { service?.listProfileHistoryJson(profileId)?.value }.getOrNull()
                ?: return@withContext ProfileHistoryListResult(profileId = profileId, error = NOT_CONNECTED)
            runCatching { codec.decodeFromString<ProfileHistoryListResult>(raw) }
                .getOrElse { ProfileHistoryListResult(profileId = profileId, error = it.message ?: "解码失败") }
        }

    suspend fun getProfileHistoryDiff(profileId: String, versionId: String): ProfileHistoryDiff =
        withContext(Dispatchers.IO) {
            val raw = runCatching { service?.getProfileHistoryDiffJson(profileId, versionId)?.value }.getOrNull()
                ?: return@withContext ProfileHistoryDiff(error = NOT_CONNECTED)
            runCatching { codec.decodeFromString<ProfileHistoryDiff>(raw) }
                .getOrElse { ProfileHistoryDiff(error = it.message ?: "解码失败") }
        }

    suspend fun rollbackProfileHistory(profileId: String, versionId: String): OperationResult =
        withContext(Dispatchers.IO) {
            decodeOpResult(runCatching { service?.rollbackProfileHistoryJson(profileId, versionId) }.getOrNull())
        }

    // ---- Policy Groups, Delay Testing & Lossless Node CRUD ----

    suspend fun fetchProxyOverview(): ProxyOverview = withContext(Dispatchers.IO) {
        val raw = runCatching { service?.getProxyOverviewJson()?.value }.getOrNull()
            ?: return@withContext ProxyOverview(yamlParseError = NOT_CONNECTED)
        runCatching { codec.decodeFromString<ProxyOverview>(raw) }
            .getOrElse { ProxyOverview(yamlParseError = it.message ?: "解码失败") }
    }

    suspend fun selectProxy(groupName: String, proxyName: String): OperationResult =
        withContext(Dispatchers.IO) {
            decodeOpResult(runCatching { service?.selectProxyJson(groupName, proxyName) }.getOrNull())
        }

    suspend fun testProxyDelay(
        proxyName: String,
        url: String = "",
        timeoutMs: Int = 5000,
    ): OperationResult = withContext(Dispatchers.IO) {
        decodeOpResult(runCatching { service?.testProxyDelayJson(proxyName, url, timeoutMs) }.getOrNull())
    }

    suspend fun startDelayRun(
        runId: String,
        proxies: List<String>,
        url: String = "",
        timeoutMs: Int = 5000,
    ): OperationResult = withContext(Dispatchers.IO) {
        decodeOpResult(
            runCatching {
                service?.startDelayRun(runId, LargeText(codec.encodeToString(proxies)), url, timeoutMs)
            }.getOrNull(),
        )
    }

    fun cancelDelayRun(runId: String) {
        val proxy = service ?: return
        scope.launch { runCatching { proxy.cancelDelayRun(runId) } }
    }

    suspend fun getNodeEditData(nodeName: String): NodeEditData = withContext(Dispatchers.IO) {
        val raw = runCatching { service?.getNodeEditDataJson(nodeName)?.value }.getOrNull()
            ?: return@withContext NodeEditData(yamlParseError = NOT_CONNECTED)
        runCatching { codec.decodeFromString<NodeEditData>(raw) }
            .getOrElse { NodeEditData(yamlParseError = it.message ?: "解码失败") }
    }

    suspend fun upsertNodeFromPatch(
        originalName: String?,
        patchJson: String,
        removedKeys: List<String>,
        targetGroups: List<String>,
    ): OperationResult = withContext(Dispatchers.IO) {
        decodeOpResult(
            runCatching {
                service?.upsertNodeFromPatchJson(
                    originalName.orEmpty(),
                    patchJson,
                    removedKeys.toTypedArray(),
                    targetGroups.toTypedArray(),
                )
            }.getOrNull(),
        )
    }

    suspend fun upsertNodeFromYaml(
        originalName: String?,
        nodeYaml: String,
        targetGroups: List<String>,
    ): OperationResult = withContext(Dispatchers.IO) {
        decodeOpResult(
            runCatching {
                service?.upsertNodeFromYamlJson(
                    originalName.orEmpty(),
                    LargeText(nodeYaml),
                    targetGroups.toTypedArray(),
                )
            }.getOrNull(),
        )
    }

    suspend fun duplicateNode(nodeName: String): OperationResult = withContext(Dispatchers.IO) {
        decodeOpResult(runCatching { service?.duplicateNodeJson(nodeName) }.getOrNull())
    }

    /** Null when the profile could not be read. */
    suspend fun getNodeReferences(nodeName: String): NodeReferences? = withContext(Dispatchers.IO) {
        val raw = runCatching { service?.getNodeReferencesJson(nodeName) }.getOrNull() ?: return@withContext null
        runCatching { codec.decodeFromString<NodeReferences>(raw) }.getOrNull()
    }

    suspend fun deleteNode(nodeName: String): OperationResult = withContext(Dispatchers.IO) {
        decodeOpResult(runCatching { service?.deleteNodeJson(nodeName) }.getOrNull())
    }

    suspend fun decodeShareLinks(lines: List<String>): DecodeLinksResult = withContext(Dispatchers.IO) {
        val raw = runCatching { service?.decodeShareLinksJson(LargeText(lines.joinToString("\n")))?.value }.getOrNull()
            ?: return@withContext DecodeLinksResult(ok = false, error = "核心服务未连接")
        runCatching { codec.decodeFromString<DecodeLinksResult>(raw) }
            .getOrElse { DecodeLinksResult(ok = false, error = it.message) }
    }

    suspend fun importDecodedNodes(
        proxiesJsonArray: String,
        targetGroups: List<String>,
    ): OperationResult = withContext(Dispatchers.IO) {
        decodeOpResult(
            runCatching {
                service?.importDecodedNodesJson(LargeText(proxiesJsonArray), targetGroups.toTypedArray())
            }.getOrNull(),
        )
    }

    suspend fun encodeNodeLink(nodeName: String): OperationResult = withContext(Dispatchers.IO) {
        decodeOpResult(runCatching { service?.encodeNodeLinkJson(nodeName) }.getOrNull())
    }

    /**
     * Fetches the proxy's full definition (from local profile YAML or Concord's `proxy.definition`
     * RPC for provider nodes) and formats it as a compact single-line YAML config entry.
     */
    suspend fun fetchProxyConfigLine(nodeName: String): Result<String> = withContext(Dispatchers.IO) {
        val editData = getNodeEditData(nodeName)
        val proxyObj = if (editData.found && editData.jsonObject.isNotBlank() && editData.jsonObject != "{}") {
            runCatching { codec.parseToJsonElement(editData.jsonObject).jsonObject }.getOrNull()
        } else {
            null
        } ?: run {
            val params = buildJsonObject { put("name", nodeName) }.toString()
            val rpc = invokeRpc("proxy.definition", params)
            if (rpc.ok && !rpc.resultJson.isNullOrBlank()) {
                runCatching {
                    codec.parseToJsonElement(rpc.resultJson!!).jsonObject["proxy"] as? JsonObject
                }.getOrNull()
            } else {
                null
            }
        }
        if (proxyObj == null) {
            Result.failure(IllegalStateException("未找到「$nodeName」的代理配置定义"))
        } else {
            Result.success(ProxyConfigLineFormatter.format(proxyObj))
        }
    }

    suspend fun lookupDns(name: String, qtype: String = "A"): Result<ProxyDnsLookupResult> {
        val clean = name.trim()
        if (clean.isEmpty()) return Result.failure(IllegalArgumentException("域名为空"))
        val params = buildJsonObject {
            put("name", clean)
            put("qtype", qtype)
        }.toString()
        val res = invokeRpc("dns.lookup", params)
        if (!res.ok || res.resultJson.isNullOrBlank()) {
            return Result.failure(IllegalStateException(res.errorMessage ?: "DNS 解析失败"))
        }
        return runCatching {
            val obj = codec.parseToJsonElement(res.resultJson!!).jsonObject
            val addresses = (obj["addresses"] as? JsonArray)
                ?.mapNotNull { (it as? JsonPrimitive)?.content?.takeIf(String::isNotBlank) }
                ?: emptyList()
            ProxyDnsLookupResult(
                query = obj["query"]?.jsonPrimitive?.content ?: clean,
                addresses = addresses,
                upstream = (obj["upstream"] as? JsonPrimitive)?.takeIf { it !is JsonNull }?.content,
                cached = obj["cached"]?.jsonPrimitive?.booleanOrNull ?: false,
                hostsHit = obj["hostsHit"]?.jsonPrimitive?.booleanOrNull ?: false,
                delayMs = obj["delayMs"]?.jsonPrimitive?.longOrNull ?: 0L,
                rcode = obj["rcode"]?.jsonPrimitive?.content.orEmpty(),
            )
        }
    }

    suspend fun probeOutboundIp(proxyName: String, timeoutMs: Int = 8000): Result<ProxyOutboundIpResult> {
        val params = buildJsonObject {
            put("proxy", proxyName)
            put("urls", buildJsonArray {
                add(JsonPrimitive("https://api.ipify.org"))
                add(JsonPrimitive("https://1.1.1.1/cdn-cgi/trace"))
                add(JsonPrimitive("https://ifconfig.me/ip"))
            })
            put("timeout", timeoutMs)
        }.toString()
        val res = invokeRpc("probe.outboundIp", params)
        if (!res.ok || res.resultJson.isNullOrBlank()) {
            return Result.failure(IllegalStateException(res.errorMessage ?: "出口 IP 探测失败"))
        }
        return runCatching {
            val obj = codec.parseToJsonElement(res.resultJson!!).jsonObject
            val body = obj["body"]?.jsonPrimitive?.content.orEmpty()
            val error = (obj["error"] as? JsonPrimitive)?.takeIf { it !is JsonNull }?.content?.takeIf(String::isNotBlank)
            val delay = obj["delay"]?.jsonPrimitive?.longOrNull ?: 0L
            val url = obj["url"]?.jsonPrimitive?.content.orEmpty()
            val chains = (obj["chains"] as? JsonArray)
                ?.mapNotNull { (it as? JsonPrimitive)?.content?.takeIf(String::isNotBlank) }
                ?: emptyList()
            val (ip, traceLoc) = ProxyConfigLineFormatter.parseOutboundIpBody(body)

            var countries = listOfNotNull(traceLoc)
            var asn: Long? = null
            var asOrg: String? = null
            if (ip.isNotBlank() && ProxyConfigLineFormatter.isIpLiteral(ip)) {
                val geoParams = buildJsonObject { put("ip", ip) }.toString()
                val geoRes = invokeRpc("geo.lookup", geoParams)
                if (geoRes.ok && !geoRes.resultJson.isNullOrBlank()) {
                    runCatching {
                        val geoObj = codec.parseToJsonElement(geoRes.resultJson!!).jsonObject
                        val codes = (geoObj["countryCodes"] as? JsonArray)
                            ?.mapNotNull { (it as? JsonPrimitive)?.content?.takeIf(String::isNotBlank) }
                            ?: emptyList()
                        if (codes.isNotEmpty()) countries = codes
                        asn = (geoObj["asn"] as? JsonPrimitive)?.takeIf { it !is JsonNull }?.longOrNull
                        asOrg = (geoObj["asOrg"] as? JsonPrimitive)?.takeIf { it !is JsonNull }?.content?.takeIf(String::isNotBlank)
                    }
                }
            }

            ProxyOutboundIpResult(
                ip = ip,
                url = url,
                delayMs = delay,
                chains = chains,
                countryCodes = countries,
                asn = asn,
                asOrg = asOrg,
                error = error,
            )
        }
    }

    suspend fun probeDohThroughProxy(
        url: String,
        proxyName: String,
        timeoutMs: Int = 4000,
    ): ProxyDohProbeResponse {
        val params = buildJsonObject {
            put("url", url)
            put("proxy", proxyName)
            put("method", "GET")
            put("headers", buildJsonObject {
                put("Accept", "application/dns-message")
            })
            put("timeoutMs", timeoutMs.coerceIn(500, 15_000))
            put("followRedirects", false)
        }.toString()
        val res = invokeRpc("probe.http", params)
        if (!res.ok || res.resultJson.isNullOrBlank()) {
            return ProxyDohProbeResponse(
                rpcOk = false,
                rpcErrorKind = res.errorKind,
                rpcErrorMessage = res.errorMessage,
            )
        }
        return runCatching {
            val obj = codec.parseToJsonElement(res.resultJson!!).jsonObject
            val chains = (obj["chains"] as? JsonArray)
                ?.mapNotNull { (it as? JsonPrimitive)?.content?.takeIf(String::isNotBlank) }
                ?: emptyList()
            val contentType = (obj["headers"] as? JsonObject)?.entries
                ?.firstOrNull { (k, _) -> k.equals("content-type", ignoreCase = true) }
                ?.value
                ?.let { (it as? JsonPrimitive)?.content }
            val bodyPreview = (obj["bodyPreview"] as? JsonPrimitive)
                ?.takeIf { it !is JsonNull }
                ?.content
                .orEmpty()
            ProxyDohProbeResponse(
                rpcOk = true,
                status = (obj["status"] as? JsonPrimitive)?.takeIf { it !is JsonNull }?.intOrNull,
                delayMs = (obj["delayMs"] as? JsonPrimitive)?.takeIf { it !is JsonNull }?.longOrNull,
                contentType = contentType,
                bodyNotEmpty = bodyPreview.isNotEmpty(),
                chains = chains,
                errorKind = (obj["errorKind"] as? JsonPrimitive)?.takeIf { it !is JsonNull }?.content?.takeIf(String::isNotBlank),
                error = (obj["error"] as? JsonPrimitive)?.takeIf { it !is JsonNull }?.content?.takeIf(String::isNotBlank),
            )
        }.getOrElse { err ->
            ProxyDohProbeResponse(
                rpcOk = false,
                rpcErrorKind = "decode",
                rpcErrorMessage = err.message ?: "DoH 响应解码失败",
            )
        }
    }

    suspend fun probeHttpThroughProxy(
        proxyName: String,
        url: String,
        timeoutMs: Int = 8000,
    ): Result<ProxyHttpProbeResult> {
        val cleanUrl = url.trim()
        if (cleanUrl.isEmpty()) return Result.failure(IllegalArgumentException("探测 URL 不能为空"))
        val params = buildJsonObject {
            put("url", cleanUrl)
            put("proxy", proxyName)
            put("method", "GET")
            put("timeoutMs", timeoutMs)
            put("followRedirects", false)
        }.toString()
        val res = invokeRpc("probe.http", params)
        if (!res.ok || res.resultJson.isNullOrBlank()) {
            return Result.failure(IllegalStateException(res.errorMessage ?: "HTTP 探测失败"))
        }
        return runCatching {
            val obj = codec.parseToJsonElement(res.resultJson!!).jsonObject
            val chains = (obj["chains"] as? JsonArray)
                ?.mapNotNull { (it as? JsonPrimitive)?.content?.takeIf(String::isNotBlank) }
                ?: emptyList()
            val headers = buildMap {
                (obj["headers"] as? JsonObject)?.forEach { (k, v) ->
                    (v as? JsonPrimitive)?.content?.let { put(k, it) }
                }
            }
            ProxyHttpProbeResult(
                url = obj["url"]?.jsonPrimitive?.content ?: cleanUrl,
                finalUrl = obj["finalUrl"]?.jsonPrimitive?.content ?: cleanUrl,
                status = (obj["status"] as? JsonPrimitive)?.takeIf { it !is JsonNull }?.intOrNull,
                delayMs = (obj["delayMs"] as? JsonPrimitive)?.takeIf { it !is JsonNull }?.longOrNull,
                chains = chains,
                headers = headers,
                errorKind = (obj["errorKind"] as? JsonPrimitive)?.takeIf { it !is JsonNull }?.content?.takeIf(String::isNotBlank),
                error = (obj["error"] as? JsonPrimitive)?.takeIf { it !is JsonNull }?.content?.takeIf(String::isNotBlank),
            )
        }
    }

    /** Probes streaming / AI service unlock status via Concord's `probe.services` RPC. */
    suspend fun probeServices(
        proxyName: String,
        names: List<String> = emptyList(),
        timeoutMs: Int = 8_000,
    ): Result<ServiceProbeResult> {
        val cleanProxy = proxyName.trim()
        if (cleanProxy.isEmpty()) return Result.failure(IllegalArgumentException("代理名称不能为空"))
        val cleanNames = names.map(String::trim).filter(String::isNotEmpty)
        val params = buildJsonObject {
            put("proxy", cleanProxy)
            put("names", buildJsonArray { cleanNames.forEach { add(JsonPrimitive(it)) } })
            put("timeout", timeoutMs.coerceIn(1_000, 30_000))
        }.toString()
        val res = invokeRpc("probe.services", params)
        if (!res.ok || res.resultJson.isNullOrBlank()) {
            return Result.failure(IllegalStateException(res.errorMessage ?: "流媒体与 AI 解锁探测失败"))
        }
        return runCatching {
            val obj = codec.parseToJsonElement(res.resultJson!!).jsonObject
            ProxyDiagnosticsParser.parseServiceProbeResult(cleanProxy, obj)
        }
    }

    /** Dry-runs Concord's rule engine via `rule.match` to inspect the winning rule and route hops. */
    suspend fun matchRule(
        host: String,
        port: Int = 443,
        network: String = "tcp",
        process: String? = null,
        resolve: Boolean = true,
        explain: Boolean = true,
    ): Result<RuleMatchResult> {
        val cleanTarget = host.trim()
        if (cleanTarget.isEmpty()) return Result.failure(IllegalArgumentException("目标域名或 IP 不能为空"))
        val cleanProto = if (network.equals("udp", ignoreCase = true)) "udp" else "tcp"
        val cleanProcess = process?.trim()?.takeIf(String::isNotEmpty)
        val resolvedUid = withContext(Dispatchers.IO) {
            cleanProcess?.takeIf { '.' in it }?.let { pkg ->
                runCatching { appContext.packageManager.getPackageUid(pkg, 0) }.getOrNull()
            }
        }
        val params = buildJsonObject {
            put("target", cleanTarget)
            put("port", port.coerceIn(0, 65535))
            put("protocol", cleanProto)
            if (cleanProcess != null) put("process", cleanProcess)
            if (resolvedUid != null && resolvedUid >= 0) put("uid", resolvedUid)
            put("resolve", resolve)
            put("explain", explain)
        }.toString()
        val res = invokeRpc("rule.match", params)
        if (!res.ok || res.resultJson.isNullOrBlank()) {
            return Result.failure(IllegalStateException(res.errorMessage ?: "规则匹配测试失败"))
        }
        return runCatching {
            val obj = codec.parseToJsonElement(res.resultJson!!).jsonObject
            ProxyDiagnosticsParser.parseRuleMatchResult(obj, fallbackTarget = cleanTarget)
        }
    }

    /** Resets Concord's network/socket pools (`network.reset`). */
    suspend fun resetNetwork(): RpcCallResult = invokeRpc("network.reset")

    suspend fun getProxyGroupEditData(groupName: String?): ProxyGroupEditData = withContext(Dispatchers.IO) {
        val raw = runCatching { service?.getProxyGroupEditDataJson(groupName.orEmpty())?.value }.getOrNull()
            ?: return@withContext ProxyGroupEditData(yamlParseError = NOT_CONNECTED)
        runCatching { codec.decodeFromString<ProxyGroupEditData>(raw) }
            .getOrElse { ProxyGroupEditData(yamlParseError = it.message ?: "解码失败") }
    }

    suspend fun upsertProxyGroup(originalName: String?, draft: ProxyGroupDraft): OperationResult = withContext(Dispatchers.IO) {
        decodeOpResult(
            runCatching {
                service?.upsertProxyGroupJson(originalName.orEmpty(), LargeText(codec.encodeToString(draft)))
            }.getOrNull(),
        )
    }

    suspend fun deleteProxyGroup(groupName: String): OperationResult = withContext(Dispatchers.IO) {
        decodeOpResult(runCatching { service?.deleteProxyGroupJson(groupName) }.getOrNull())
    }

    // ---- Rules ----

    suspend fun fetchRulesOverview(): RulesOverview = withContext(Dispatchers.IO) {
        val raw = runCatching { service?.getRulesOverviewJson()?.value }.getOrNull()
            ?: return@withContext RulesOverview(yamlParseError = NOT_CONNECTED)
        runCatching { codec.decodeFromString<RulesOverview>(raw) }
            .getOrElse { RulesOverview(yamlParseError = it.message ?: "解码失败") }
    }

    suspend fun fetchStormMatcherRules(): StormMatcherRules = withContext(Dispatchers.IO) {
        val raw = runCatching { service?.getStormMatcherRulesJson()?.value }.getOrNull()
            ?: return@withContext StormMatcherRules()
        runCatching { codec.decodeFromString<StormMatcherRules>(raw) }
            .getOrDefault(StormMatcherRules())
    }

    /** [baseDigest] is the `rulesDigest` of the overview the edit started from. */
    suspend fun saveRulesList(rules: List<String>, baseDigest: String): OperationResult = withContext(Dispatchers.IO) {
        decodeOpResult(
            runCatching { service?.saveRulesListJson(LargeText(codec.encodeToString(rules)), baseDigest) }.getOrNull(),
        )
    }

    // ---- Providers ----

    suspend fun listProviders(): ProviderListResult = withContext(Dispatchers.IO) {
        val raw = runCatching { service?.listProvidersJson()?.value }.getOrNull()
            ?: return@withContext ProviderListResult(error = NOT_CONNECTED)
        runCatching { codec.decodeFromString<ProviderListResult>(raw) }
            .getOrElse { ProviderListResult(error = it.message) }
    }

    suspend fun updateProvider(name: String): OperationResult = withContext(Dispatchers.IO) {
        decodeOpResult(runCatching { service?.updateProviderJson(name) }.getOrNull())
    }

    suspend fun updateAllProviders(): OperationResult = withContext(Dispatchers.IO) {
        decodeOpResult(runCatching { service?.updateAllProvidersJson() }.getOrNull())
    }

    suspend fun healthCheckProvider(name: String): OperationResult = withContext(Dispatchers.IO) {
        decodeOpResult(runCatching { service?.healthCheckProviderJson(name) }.getOrNull())
    }

    // ---- Core control ----

    suspend fun prependRuleAndApply(ruleLine: String): CoreStatus? = withContext(Dispatchers.IO) {
        val raw = runCatching { service?.prependRuleAndApply(ruleLine) }.getOrNull()
            ?: return@withContext null
        runCatching { codec.decodeFromString<CoreStatus>(raw) }.getOrNull()?.let(::publishStatus)
    }

    suspend fun addTemporaryRule(ruleLine: String): OperationResult = withContext(Dispatchers.IO) {
        decodeOpResult(runCatching { service?.addTemporaryRuleJson(ruleLine) }.getOrNull())
    }

    suspend fun bypassAppInPerApp(packageName: String): OperationResult = withContext(Dispatchers.IO) {
        decodeOpResult(runCatching { service?.bypassAppInPerAppJson(packageName) }.getOrNull())
    }

    suspend fun getMitmConfig(): MitmConfigState = withContext(Dispatchers.IO) {
        val raw = runCatching { service?.getMitmConfigJson() }.getOrNull()
            ?: return@withContext MitmConfigState(yamlParseError = NOT_CONNECTED)
        runCatching { codec.decodeFromString<MitmConfigState>(raw) }
            .getOrElse { MitmConfigState(yamlParseError = it.message ?: "解码失败") }
    }

    suspend fun updateMitmConfigAndApply(
        enable: Boolean,
        decryptTls: Boolean,
        caFingerprint: String,
        hostnames: List<String>,
    ): CoreStatus? = withContext(Dispatchers.IO) {
        val raw = runCatching {
            service?.updateMitmConfigAndApply(enable, decryptTls, caFingerprint, hostnames.toTypedArray())
        }.getOrNull() ?: return@withContext null
        runCatching { codec.decodeFromString<CoreStatus>(raw) }.getOrNull()?.let(::publishStatus)
    }

    // ---- Surge / Loon / QX / Stash MITM Modules ----

    suspend fun listMitmModules(): MitmModulesOverview = withContext(Dispatchers.IO) {
        val raw = runCatching { service?.listMitmModulesJson()?.value }.getOrNull()
            ?: return@withContext MitmModulesOverview()
        runCatching { codec.decodeFromString<MitmModulesOverview>(raw) }.getOrDefault(MitmModulesOverview())
    }

    suspend fun installMitmModuleFromUrl(url: String, customName: String = ""): OperationResult = withContext(Dispatchers.IO) {
        decodeOpResult(runCatching { service?.installMitmModuleFromUrlJson(url, customName) }.getOrNull())
    }

    suspend fun readMitmModuleArguments(moduleName: String): MitmModuleArgumentsState = withContext(Dispatchers.IO) {
        val raw = runCatching { service?.readMitmModuleArgumentsJson(moduleName)?.value }.getOrNull()
            ?: return@withContext MitmModuleArgumentsState(moduleName = moduleName, error = NOT_CONNECTED)
        runCatching { codec.decodeFromString<MitmModuleArgumentsState>(raw) }
            .getOrElse { MitmModuleArgumentsState(moduleName = moduleName, error = it.message ?: "解码失败") }
    }

    suspend fun saveMitmModuleArguments(
        moduleName: String,
        arguments: Map<String, String>,
    ): OperationResult = withContext(Dispatchers.IO) {
        decodeOpResult(
            runCatching {
                service?.saveMitmModuleArgumentsJson(moduleName, LargeText(codec.encodeToString(arguments)))
            }.getOrNull(),
        )
    }

    suspend fun installMitmModuleText(name: String, text: String, sourceUrl: String = ""): OperationResult = withContext(Dispatchers.IO) {
        decodeOpResult(runCatching { service?.installMitmModuleTextJson(name, LargeText(text), sourceUrl) }.getOrNull())
    }

    suspend fun setMitmModuleEnabled(
        name: String,
        enabled: Boolean,
        consentSha256: String? = null,
    ): OperationResult = withContext(Dispatchers.IO) {
        decodeOpResult(
            runCatching {
                service?.setMitmModuleEnabledWithConsentJson(name, enabled, consentSha256.orEmpty())
            }.getOrNull(),
        )
    }

    suspend fun updateMitmModule(name: String): OperationResult = withContext(Dispatchers.IO) {
        decodeOpResult(runCatching { service?.updateMitmModuleJson(name) }.getOrNull())
    }

    suspend fun deleteMitmModule(name: String): OperationResult = withContext(Dispatchers.IO) {
        decodeOpResult(runCatching { service?.deleteMitmModuleJson(name) }.getOrNull())
    }

    suspend fun getMitmTrust(forceRefresh: Boolean = false): MitmTrustStatus = withContext(Dispatchers.IO) {
        val raw = runCatching { service?.getMitmTrustJson(forceRefresh) }.getOrNull()
            ?: return@withContext MitmTrustStatus(error = "核心服务未连接")
        runCatching { codec.decodeFromString<MitmTrustStatus>(raw) }
            .getOrElse { MitmTrustStatus(error = it.message) }
    }

    suspend fun syncMitmTrust(): MitmTrustStatus = getMitmTrust(forceRefresh = true)

    /** The status turns to starting at once: the answer takes a moment, and a second tap is quicker. */
    suspend fun startVpn(): CoreStatus? = withContext(Dispatchers.IO) {
        val before = _status.value
        _status.update { it.copy(state = VpnRunState.STARTING, lastError = null) }
        val raw = runCatching { service?.startVpn() }.getOrNull()
        if (raw == null) {
            _status.update { if (it.state == VpnRunState.STARTING) before else it }
            return@withContext null
        }
        runCatching { codec.decodeFromString<CoreStatus>(raw) }.getOrNull()?.let(::publishStatus)
    }

    suspend fun stopVpn(): CoreStatus? = withContext(Dispatchers.IO) {
        val raw = runCatching { service?.stopVpn() }.getOrNull() ?: return@withContext null
        runCatching { codec.decodeFromString<CoreStatus>(raw) }.getOrNull()?.let(::publishStatus)
    }

    suspend fun startLocalProxy(): OperationResult = withContext(Dispatchers.IO) {
        decodeOpResult(runCatching { service?.startLocalProxy() }.getOrNull())
    }

    suspend fun stopLocalProxy(): OperationResult = withContext(Dispatchers.IO) {
        decodeOpResult(runCatching { service?.stopLocalProxy() }.getOrNull())
    }

    suspend fun setMixedPort(port: Int): OperationResult = withContext(Dispatchers.IO) {
        decodeOpResult(runCatching { service?.setMixedPort(port) }.getOrNull())
    }

    /** All warnings; the status only carries the first ones. */
    suspend fun fetchWarnings(): List<CoreWarning>? = withContext(Dispatchers.IO) {
        val raw = runCatching { service?.getWarningsJson()?.value }.getOrNull() ?: return@withContext null
        runCatching { codec.decodeFromString<List<CoreWarning>>(raw) }.getOrNull()
    }

    suspend fun setMode(mode: ProxyMode): CoreStatus? = withContext(Dispatchers.IO) {
        val raw = runCatching { service?.setMode(mode.wireValue) }.getOrNull() ?: return@withContext null
        runCatching { codec.decodeFromString<CoreStatus>(raw) }.getOrNull()?.let(::publishStatus)
    }

    suspend fun setMitmCapture(enabled: Boolean): CoreStatus? = withContext(Dispatchers.IO) {
        val raw = runCatching { service?.setMitmCapture(enabled) }.getOrNull() ?: return@withContext null
        runCatching { codec.decodeFromString<CoreStatus>(raw) }.getOrNull()?.let(::publishStatus)
    }

    suspend fun releaseMemory(): MemorySnapshot? = withContext(Dispatchers.IO) {
        val raw = runCatching { service?.releaseMemory() }.getOrNull() ?: return@withContext null
        runCatching { codec.decodeFromString<MemorySnapshot>(raw) }.getOrNull()
    }

    suspend fun queryRequestsFiltered(
        query: String = "",
        filterMode: RequestFilterMode = RequestFilterMode.ALL,
        excludedModes: Set<RequestFilterMode> = emptySet(),
        limit: Int = 200,
        offset: Int = 0,
    ): RequestPage = withContext(Dispatchers.IO) {
        val filterSpec = RequestFilterMode.encodeFilterSpec(filterMode, excludedModes)
        val raw = runCatching {
            service?.queryRequestsFilteredJson(query, filterSpec, limit, offset)?.value
        }.getOrNull() ?: return@withContext RequestPage()
        runCatching { codec.decodeFromString<RequestPage>(raw) }.getOrDefault(RequestPage())
    }

    suspend fun getRequestById(id: Long): RequestRecord? = withContext(Dispatchers.IO) {
        val raw = runCatching { service?.getRequestByIdJson(id) }.getOrNull()
        if (raw.isNullOrBlank()) return@withContext null
        runCatching { codec.decodeFromString<RequestRecord>(raw) }.getOrNull()
    }

    suspend fun getDnsByIds(ids: List<Long>): List<DnsRecord> = withContext(Dispatchers.IO) {
        if (ids.isEmpty()) return@withContext emptyList()
        val raw = runCatching { service?.getDnsByIdsJson(ids.toLongArray())?.value }.getOrNull()
            ?: return@withContext emptyList()
        runCatching { codec.decodeFromString<List<DnsRecord>>(raw) }.getOrDefault(emptyList())
    }

    suspend fun queryDnsFiltered(
        query: String = "",
        filterMode: DnsFilterMode = DnsFilterMode.ALL,
        limit: Int = 200,
        offset: Int = 0,
    ): DnsPage = withContext(Dispatchers.IO) {
        val raw = runCatching {
            service?.queryDnsFilteredJson(query, filterMode.name, limit, offset)?.value
        }.getOrNull() ?: return@withContext DnsPage()
        runCatching { codec.decodeFromString<DnsPage>(raw) }.getOrDefault(DnsPage())
    }

    suspend fun closeConnection(id: Long): RpcCallResult = withContext(Dispatchers.IO) {
        val raw = runCatching { service?.closeConnection(id) }.getOrNull()
            ?: return@withContext RpcCallResult(ok = false, errorKind = "disconnected", errorMessage = "核心服务未连接")
        runCatching { codec.decodeFromString<RpcCallResult>(raw) }
            .getOrElse { RpcCallResult(ok = false, errorKind = "decode", errorMessage = it.message) }
    }

    suspend fun clearObservabilityHistory(): OperationResult = withContext(Dispatchers.IO) {
        val svc = service
        clearObservabilityHistoryWith(svc?.let { { it.clearObservabilityHistory() } })
    }

    suspend fun probeDns(domain: String, qtype: String = "A"): Result<DnsProbeResult> {
        val params = buildJsonObject {
            put("name", domain.trim())
            put("qtype", qtype)
        }.toString()
        val res = invokeRpc("dns.query", params)
        if (!res.ok || res.resultJson.isNullOrBlank()) {
            return Result.failure(IllegalStateException(res.errorMessage ?: "DNS query failed"))
        }
        return runCatching {
            val obj = codec.parseToJsonElement(res.resultJson!!).jsonObject
            DnsProbeResult(
                rcode = obj["rcode"]?.jsonPrimitive?.intOrNull ?: 0,
                truncated = obj["truncated"]?.jsonPrimitive?.booleanOrNull ?: false,
                recursionDesired = obj["recursionDesired"]?.jsonPrimitive?.booleanOrNull ?: false,
                recursionAvailable = obj["recursionAvailable"]?.jsonPrimitive?.booleanOrNull ?: false,
                authenticData = obj["authenticData"]?.jsonPrimitive?.booleanOrNull ?: false,
                checkingDisabled = obj["checkingDisabled"]?.jsonPrimitive?.booleanOrNull ?: false,
                answers = parseDnsProbeRecords(obj["answers"] as? JsonArray),
                authorities = parseDnsProbeRecords(obj["authorities"] as? JsonArray),
                additionals = parseDnsProbeRecords(obj["additionals"] as? JsonArray),
            )
        }
    }

    suspend fun clearDnsCache(): RpcCallResult = invokeRpc("dns.clearCache")

    suspend fun flushFakeIp(): RpcCallResult = invokeRpc("dns.flushFakeIp")

    suspend fun generateMitmCertificate(): Result<MitmTrustStatus> {
        val res = invokeRpc("mitm.generateCertificate")
        if (!res.ok) {
            return Result.failure(IllegalStateException(res.errorMessage ?: "Failed to generate CA"))
        }
        val trust = syncMitmTrust()
        return Result.success(trust)
    }

    suspend fun fetchConnectionExchanges(connectionId: Long): Result<List<MitmExchangeSummary>> {
        val params = buildJsonObject { put("connection", connectionId) }.toString()
        val res = invokeRpc("mitm.exchanges", params)
        if (!res.ok || res.resultJson.isNullOrBlank()) {
            return Result.failure(IllegalStateException(res.errorMessage ?: "Failed to load exchanges"))
        }
        return runCatching {
            val obj = codec.parseToJsonElement(res.resultJson!!).jsonObject
            val listObj = obj["result"] as? JsonObject ?: return@runCatching emptyList()
            val arr = listObj["exchanges"] as? JsonArray ?: return@runCatching emptyList()
            arr.mapNotNull { (it as? JsonObject)?.let(::parseMitmExchangeSummary) }
        }
    }

    suspend fun queryMitmExchanges(
        text: String = "",
        methods: List<String> = emptyList(),
        statuses: List<String> = emptyList(),
        kinds: List<String> = emptyList(),
        // --- Package C ---
        hosts: List<String> = emptyList(),
        apps: List<String> = emptyList(),
        rewritten: Boolean? = null,
        slowMs: Long? = null,
        includeFacets: Boolean = true,
        before: Long? = null,
        limit: Int = 64,
    ): Result<MitmQueryPage> {
        val filterObj = buildJsonObject {
            if (text.isNotBlank()) put("text", text.trim())
            if (methods.isNotEmpty()) put("methods", buildJsonArray { methods.forEach { add(JsonPrimitive(it)) } })
            if (statuses.isNotEmpty()) put("statuses", buildJsonArray { statuses.forEach { add(JsonPrimitive(it)) } })
            if (kinds.isNotEmpty()) put("kinds", buildJsonArray { kinds.forEach { add(JsonPrimitive(it)) } })
            if (hosts.isNotEmpty()) put("hosts", buildJsonArray { hosts.forEach { add(JsonPrimitive(it)) } })
            if (apps.isNotEmpty()) put("apps", buildJsonArray { apps.forEach { add(JsonPrimitive(it)) } })
            if (rewritten != null) put("rewritten", rewritten)
            if (slowMs != null && slowMs > 0L) put("slowMs", slowMs)
        }
        val params = buildJsonObject {
            put("filter", filterObj)
            put("limit", limit.coerceIn(1, 64))
            if (includeFacets) put("facets", true)
            if (before != null) put("before", before)
        }.toString()
        val res = invokeRpc("mitm.query", params)
        if (!res.ok || res.resultJson.isNullOrBlank()) {
            return Result.failure(IllegalStateException(res.errorMessage ?: "mitm.query failed"))
        }
        return runCatching {
            val obj = codec.parseToJsonElement(res.resultJson!!).jsonObject
            val exchanges = (obj["exchanges"] as? JsonArray)
                ?.mapNotNull { (it as? JsonObject)?.let(::parseMitmExchangeSummary) }
                ?: emptyList()
            val facets = (obj["facets"] as? JsonObject)?.let { f ->
                fun parseCounts(key: String): Map<String, Long> =
                    (f[key] as? JsonObject)?.entries?.mapNotNull { (k, v) ->
                        (v as? JsonPrimitive)?.longOrNull?.let { k to it }
                    }?.toMap() ?: emptyMap()
                MitmQueryFacets(
                    statuses = parseCounts("status"),
                    methods = parseCounts("method"),
                    kinds = parseCounts("kind"),
                    apps = parseCounts("app"),
                )
            }
            MitmQueryPage(
                capturing = obj["capturing"]?.jsonPrimitive?.booleanOrNull ?: false,
                version = obj["version"]?.jsonPrimitive?.longOrNull ?: 0L,
                oldest = obj["oldest"]?.jsonPrimitive?.longOrNull ?: 0L,
                held = obj["held"]?.jsonPrimitive?.longOrNull ?: 0L,
                matched = obj["matched"]?.jsonPrimitive?.longOrNull ?: 0L,
                nextBefore = obj["next"]?.let { if (it is JsonNull) null else it.jsonPrimitive.longOrNull },
                exchanges = exchanges,
                facets = facets,
            )
        }
    }

    // --- Package C ---

    suspend fun getMitmAdvancedConfig(): MitmRewriteConfig = withContext(Dispatchers.IO) {
        val raw = runCatching { service?.getMitmAdvancedConfigJson()?.value }.getOrNull()
            ?: return@withContext MitmRewriteConfig(yamlParseError = NOT_CONNECTED)
        runCatching { codec.decodeFromString<MitmRewriteConfig>(raw) }
            .getOrElse { MitmRewriteConfig(yamlParseError = it.message ?: "解码失败") }
    }

    suspend fun saveMitmAdvancedConfig(update: MitmAdvancedUpdateRequest): OperationResult =
        withContext(Dispatchers.IO) {
            decodeOpResult(
                runCatching {
                    service?.saveMitmAdvancedConfigJson(LargeText(codec.encodeToString(update)))
                }.getOrNull(),
            )
        }

    suspend fun readMitmModuleView(moduleName: String): MitmModuleViewInfo = withContext(Dispatchers.IO) {
        val raw = runCatching { service?.readMitmModuleViewJson(moduleName)?.value }.getOrNull()
            ?: return@withContext MitmModuleViewInfo(moduleName = moduleName, error = NOT_CONNECTED)
        runCatching { codec.decodeFromString<MitmModuleViewInfo>(raw) }
            .getOrElse { MitmModuleViewInfo(moduleName = moduleName, error = it.message ?: "解码失败") }
    }

    suspend fun listNetworkScripts(): NetworkScriptsOverview = withContext(Dispatchers.IO) {
        val raw = runCatching { service?.listNetworkScriptsJson()?.value }.getOrNull()
            ?: return@withContext NetworkScriptsOverview(error = NOT_CONNECTED)
        runCatching { codec.decodeFromString<NetworkScriptsOverview>(raw) }
            .getOrElse { NetworkScriptsOverview(error = it.message ?: "解码失败") }
    }

    suspend fun runNetworkScript(name: String): MitmScriptRunOutput {
        val startMs = SystemClock.elapsedRealtime()
        val params = buildJsonObject { put("name", name) }.toString()
        val res = invokeRpc("mitm.runScript", params)
        val elapsedMs = (SystemClock.elapsedRealtime() - startMs).coerceAtLeast(0L)
        if (!res.ok || res.resultJson.isNullOrBlank()) {
            return MitmScriptRunOutput(
                ok = false,
                name = name,
                elapsedMs = elapsedMs,
                error = res.errorMessage ?: "脚本运行失败",
            )
        }
        return runCatching {
            val root = codec.parseToJsonElement(res.resultJson!!).jsonObject
            val outObj = (root["result"] as? JsonObject) ?: root
            val logs = (outObj["logs"] as? JsonArray)?.mapNotNull {
                runCatching { it.jsonPrimitive.content }.getOrNull()
            } ?: emptyList()
            val doneResult = outObj.str("result")
            val scriptError = outObj.str("error")
            MitmScriptRunOutput(
                ok = scriptError.isNullOrBlank(),
                name = name,
                elapsedMs = elapsedMs,
                logs = logs,
                result = doneResult,
                error = scriptError,
            )
        }.getOrElse { err ->
            MitmScriptRunOutput(
                ok = false,
                name = name,
                elapsedMs = elapsedMs,
                error = err.message ?: "解析脚本输出失败",
            )
        }
    }

    suspend fun validateMitmRewrites(
        urlRewrite: List<String>,
        headerRewrite: List<String>,
        bodyRewrite: List<String>,
        mapLocal: List<String>,
    ): MitmValidateOutput {
        val configObj = buildJsonObject {
            if (urlRewrite.isNotEmpty()) put("url-rewrite", buildJsonArray { urlRewrite.forEach { add(JsonPrimitive(it)) } })
            if (headerRewrite.isNotEmpty()) put("header-rewrite", buildJsonArray { headerRewrite.forEach { add(JsonPrimitive(it)) } })
            if (bodyRewrite.isNotEmpty()) put("body-rewrite", buildJsonArray { bodyRewrite.forEach { add(JsonPrimitive(it)) } })
            if (mapLocal.isNotEmpty()) put("map-local", buildJsonArray { mapLocal.forEach { add(JsonPrimitive(it)) } })
        }
        val params = buildJsonObject { put("config", configObj) }.toString()
        val res = invokeRpc("mitm.validate", params)
        if (!res.ok || res.resultJson.isNullOrBlank()) {
            return MitmValidateOutput(error = res.errorMessage ?: "校验调用失败")
        }
        return runCatching {
            val root = codec.parseToJsonElement(res.resultJson!!).jsonObject
            MitmModuleViewParser.parseValidateResult(root)
        }.getOrElse { err ->
            MitmValidateOutput(error = err.message ?: "校验结果解析失败")
        }
    }

    suspend fun closeAllConnections(): RpcCallResult =
        invokeRpc("connection.close", buildJsonObject { put("all", true) }.toString())

    suspend fun closeConnections(ids: List<Long>): RpcCallResult {
        val distinct = ids.distinct()
        if (distinct.isEmpty()) return RpcCallResult(ok = true)
        val params = buildJsonObject {
            put("ids", buildJsonArray { distinct.forEach { add(JsonPrimitive(it)) } })
        }.toString()
        return invokeRpc("connection.close", params)
    }

    suspend fun setTemporaryRules(rules: List<String>): OperationResult {
        val params = buildJsonObject {
            put("rules", buildJsonArray { rules.forEach { add(JsonPrimitive(it)) } })
        }.toString()
        val res = invokeRpc("rule.setTemporary", params)
        return if (res.ok) {
            OperationResult(ok = true, message = if (rules.isEmpty()) "已清空全部临时规则" else "临时规则已更新（共 ${rules.size} 条）")
        } else {
            OperationResult(ok = false, message = res.errorMessage ?: "更新临时规则失败")
        }
    }

    suspend fun fetchMitmExchangeDetail(exchangeId: Long): Result<MitmExchangeDetail?> {
        val params = buildJsonObject { put("id", exchangeId) }.toString()
        val res = invokeRpc("mitm.exchange", params)
        if (!res.ok || res.resultJson.isNullOrBlank()) {
            return Result.failure(IllegalStateException(res.errorMessage ?: "mitm.exchange failed"))
        }
        return runCatching {
            val root = codec.parseToJsonElement(res.resultJson!!).jsonObject
            val item = root["result"] as? JsonObject ?: return@runCatching null
            val summary = parseMitmExchangeSummary(item)
            val actions = (item["actions"] as? JsonArray)?.mapNotNull { el ->
                val a = el as? JsonObject ?: return@mapNotNull null
                MitmActionInfo(
                    kind = a.str("kind").orEmpty(),
                    phase = a.str("phase").orEmpty(),
                    detail = a.str("detail").orEmpty(),
                    module = a.str("module").orEmpty(),
                )
            } ?: emptyList()
            val route = (item["route"] as? JsonObject)?.let { r ->
                MitmRouteInfo(
                    rule = r.str("rule").orEmpty(),
                    rulePayload = r.str("rule-payload").orEmpty(),
                    chains = (r["chains"] as? JsonArray)?.mapNotNull {
                        runCatching { it.jsonPrimitive.content }.getOrNull()
                    } ?: emptyList(),
                )
            }
            MitmExchangeDetail(
                summary = summary,
                connection = item.str("connection").orEmpty(),
                originalUrl = item.str("original-url").orEmpty(),
                proto = item.str("proto").orEmpty(),
                reason = item.str("reason").orEmpty(),
                ttfbMs = item.long("ttfb") ?: 0L,
                requestHeaders = parseHeaderMap(item["request-header"] as? JsonObject),
                responseHeaders = (item["response-header"] as? JsonObject)?.let(::parseHeaderMap),
                actions = actions,
                route = route,
            )
        }
    }

    suspend fun fetchMitmBody(exchangeId: Long, response: Boolean): Result<MitmBodyPayload?> {
        val params = buildJsonObject {
            put("id", exchangeId)
            put("response", response)
        }.toString()
        val res = invokeRpc("mitm.body", params)
        if (!res.ok || res.resultJson.isNullOrBlank()) {
            return Result.failure(IllegalStateException(res.errorMessage ?: "mitm.body failed"))
        }
        return runCatching {
            val root = codec.parseToJsonElement(res.resultJson!!).jsonObject
            val bodyObj = root["result"] as? JsonObject ?: return@runCatching null
            MitmBodyPayload(
                dataBase64 = bodyObj.str("data").orEmpty(),
                truncated = bodyObj.bool("truncated") ?: false,
                encoding = bodyObj.str("encoding").orEmpty(),
            )
        }
    }

    suspend fun invokeRpc(method: String, paramsJson: String? = null): RpcCallResult =
        withContext(Dispatchers.IO) {
            val raw = runCatching { service?.invokeRpc(method, paramsJson)?.value }.getOrNull()
                ?: return@withContext RpcCallResult(ok = false, errorKind = "disconnected", errorMessage = "核心服务未连接")
            runCatching { codec.decodeFromString<RpcCallResult>(raw) }
                .getOrElse { RpcCallResult(ok = false, errorKind = "decode", errorMessage = it.message) }
        }

    // ---- Settings, per-app proxy and logs ----

    suspend fun fetchSettings(): SettingsState? = withContext(Dispatchers.IO) {
        val raw = runCatching { service?.getSettingsJson() }.getOrNull() ?: return@withContext null
        runCatching { codec.decodeFromString<SettingsState>(raw) }.getOrNull()
    }

    suspend fun setMemoryBudget(budget: MemoryBudget): OperationResult = withContext(Dispatchers.IO) {
        decodeOpResult(runCatching { service?.setMemoryBudget(budget.name) }.getOrNull())
    }

    suspend fun setHistoryLimits(maxRequests: Int, maxDns: Int): OperationResult = withContext(Dispatchers.IO) {
        decodeOpResult(runCatching { service?.setHistoryLimits(maxRequests, maxDns) }.getOrNull())
    }

    suspend fun setPerAppConfig(config: PerAppConfig): OperationResult = withContext(Dispatchers.IO) {
        decodeOpResult(
            runCatching { service?.setPerAppConfig(LargeText(codec.encodeToString(config))) }.getOrNull(),
        )
    }

    suspend fun setIpv6Mode(mode: Ipv6Mode): OperationResult = withContext(Dispatchers.IO) {
        decodeOpResult(runCatching { service?.setIpv6Mode(mode.name) }.getOrNull())
    }

    suspend fun setSmartUrlTest(enabled: Boolean): OperationResult = withContext(Dispatchers.IO) {
        decodeOpResult(runCatching { service?.setSmartUrlTest(enabled) }.getOrNull())
    }

    suspend fun setRejectDropMode(mode: RejectDropMode): OperationResult = withContext(Dispatchers.IO) {
        decodeOpResult(runCatching { service?.setRejectDropMode(mode.wireValue) }.getOrNull())
    }

    suspend fun setQuicBlockMode(mode: QuicBlockMode): OperationResult = withContext(Dispatchers.IO) {
        decodeOpResult(runCatching { service?.setQuicBlockMode(mode.wireValue) }.getOrNull())
    }

    suspend fun setThemeMode(mode: ThemeMode): OperationResult = withContext(Dispatchers.IO) {
        decodeOpResult(runCatching { service?.setThemeMode(mode.name) }.getOrNull())
    }

    suspend fun setThemePalette(palette: ThemePalette): OperationResult = withContext(Dispatchers.IO) {
        decodeOpResult(runCatching { service?.setThemePalette(palette.name) }.getOrNull())
    }

    suspend fun resetTraffic(): OperationResult = withContext(Dispatchers.IO) {
        decodeOpResult(runCatching { service?.resetTraffic() }.getOrNull())
    }

    suspend fun setLogWatch(enabled: Boolean) = withContext(Dispatchers.IO) {
        runCatching { service?.setLogWatch(enabled) }
        Unit
    }

    suspend fun fetchLogs(afterSeq: Long): LogPage? = withContext(Dispatchers.IO) {
        val raw = runCatching { service?.queryLogsJson(afterSeq)?.value }.getOrNull() ?: return@withContext null
        runCatching { codec.decodeFromString<LogPage>(raw) }.getOrNull()
    }

    suspend fun clearLogs() = withContext(Dispatchers.IO) {
        runCatching { service?.clearLogs() }
        Unit
    }

    suspend fun fetchPolicyStats(includeDetails: Boolean = true): PolicyStatsSnapshot? = withContext(Dispatchers.IO) {
        val raw = runCatching {
            val rpc = if (includeDetails) service?.getPolicyStatsJson() else service?.getPolicyStatsSummaryJson()
            rpc?.value
        }.getOrNull() ?: return@withContext null
        runCatching { codec.decodeFromString<PolicyStatsSnapshot>(raw) }.getOrNull()
    }

    suspend fun resetPolicyStats() = withContext(Dispatchers.IO) {
        runCatching { service?.resetPolicyStats() }
        Unit
    }

    // ---- Remote HTTP / MCP Controller ----

    suspend fun fetchControllerState(): ControllerState? = withContext(Dispatchers.IO) {
        val raw = runCatching { service?.getControllerStateJson() }.getOrNull() ?: return@withContext null
        runCatching { codec.decodeFromString<ControllerState>(raw) }.getOrNull()
    }

    suspend fun updateControllerConfig(
        enabled: Boolean? = null,
        bindAddress: String? = null,
        port: Int? = null,
        keepAliveInBackground: Boolean? = null,
        accessMode: ControllerAccessMode? = null,
        redactSecrets: Boolean? = null,
        requestExportEnabled: Boolean? = null,
    ): Result<ControllerState> = withContext(Dispatchers.IO) {
        val patch = buildJsonObject {
            enabled?.let { put("enabled", it) }
            bindAddress?.let { put("bindAddress", it) }
            port?.let { put("port", it) }
            keepAliveInBackground?.let { put("keepAliveInBackground", it) }
            accessMode?.let { put("accessMode", it.wireValue) }
            redactSecrets?.let { put("redactSecrets", it) }
            requestExportEnabled?.let { put("requestExportEnabled", it) }
        }
        val raw = runCatching { service?.updateControllerConfigJson(patch.toString()) }.getOrNull()
            ?: return@withContext Result.failure(IllegalStateException(NOT_CONNECTED))
        runCatching { codec.decodeFromString<ControllerState>(raw) }
    }

    suspend fun regenerateControllerToken(): Result<ControllerState> = withContext(Dispatchers.IO) {
        val raw = runCatching { service?.regenerateControllerTokenJson() }.getOrNull()
            ?: return@withContext Result.failure(IllegalStateException(NOT_CONNECTED))
        runCatching { codec.decodeFromString<ControllerState>(raw) }
    }

    // ---- DNS Full Config Editor ----

    suspend fun fetchDnsConfig(): DnsConfigState = withContext(Dispatchers.IO) {
        val raw = runCatching { service?.getDnsConfigJson()?.value }.getOrNull()
            ?: return@withContext DnsConfigState(yamlParseError = NOT_CONNECTED)
        runCatching { codec.decodeFromString<DnsConfigState>(raw) }
            .getOrElse { DnsConfigState(yamlParseError = it.message ?: "解码失败") }
    }

    suspend fun saveDnsConfig(config: DnsConfigState): OperationResult = withContext(Dispatchers.IO) {
        decodeOpResult(
            runCatching { service?.updateDnsConfigJson(LargeText(codec.encodeToString(config))) }.getOrNull(),
        )
    }

    // ---- Tailscale ----

    suspend fun fetchTailscaleOverview(): TailscaleOverview? = withContext(Dispatchers.IO) {
        val raw = runCatching { service?.getTailscaleOverviewJson()?.value }.getOrNull() ?: return@withContext null
        runCatching { codec.decodeFromString<TailscaleOverview>(raw) }.getOrNull()
    }

    suspend fun updateTailscaleConfig(config: TailscaleConfig): OperationResult = withContext(Dispatchers.IO) {
        decodeOpResult(
            runCatching { service?.updateTailscaleConfigJson(LargeText(codec.encodeToString(config))) }.getOrNull(),
        )
    }

    suspend fun tailscaleLogin(): OperationResult = withContext(Dispatchers.IO) {
        decodeOpResult(runCatching { service?.tailscaleLoginJson() }.getOrNull())
    }

    suspend fun tailscaleLogout(): OperationResult = withContext(Dispatchers.IO) {
        decodeOpResult(runCatching { service?.tailscaleLogoutJson() }.getOrNull())
    }

    suspend fun tailscalePing(addr: String, timeoutMs: Int = 5_000): TailscalePingResult = withContext(Dispatchers.IO) {
        val raw = runCatching { service?.tailscalePingJson(addr, timeoutMs) }.getOrNull()
            ?: return@withContext TailscalePingResult(ok = false, addr = addr, error = NOT_CONNECTED)
        runCatching { codec.decodeFromString<TailscalePingResult>(raw) }
            .getOrElse { TailscalePingResult(ok = false, addr = addr, error = it.message ?: "解码失败") }
    }

    // --- Package B ---
    suspend fun matchRoute(request: RouteMatchRequest): Result<RouteMatchResultModel> = withContext(Dispatchers.IO) {
        val resolvedUid = request.uid ?: request.process
            ?.trim()
            ?.takeIf { '.' in it }
            ?.let { pkg ->
                runCatching { appContext.packageManager.getPackageUid(pkg, 0).toLong() }.getOrNull()
            }
        val params = RouteTesterParser.buildRuleMatchParams(request.copy(uid = resolvedUid)).toString()
        val res = invokeRpc("rule.match", params)
        if (!res.ok || res.resultJson.isNullOrBlank()) {
            return@withContext Result.failure(IllegalStateException(res.errorMessage ?: "路由匹配测试失败"))
        }
        runCatching { RouteTesterParser.parseRuleMatchResult(res.resultJson!!) }
    }

    suspend fun traceDnsLookup(name: String, qtype: String = "ALL"): Result<DnsTraceResultModel> = withContext(Dispatchers.IO) {
        val clean = name.trim()
        if (clean.isEmpty()) return@withContext Result.failure(IllegalArgumentException("域名为空"))
        val params = RouteTesterParser.buildDnsLookupParams(clean, qtype).toString()
        val res = invokeRpc("dns.lookup", params)
        if (!res.ok || res.resultJson.isNullOrBlank()) {
            return@withContext Result.failure(IllegalStateException(res.errorMessage ?: "DNS 解析溯源失败"))
        }
        runCatching { RouteTesterParser.parseDnsLookupResult(res.resultJson!!) }
    }

    suspend fun probeServicesThroughProxy(
        proxyName: String,
        names: List<String> = ServiceUnlockCatalog.DEFAULT_SERVICE_IDS,
        timeoutMs: Int = ServiceUnlockParser.DEFAULT_TIMEOUT_MS,
    ): Result<List<ServiceUnlockItem>> = withContext(Dispatchers.IO) {
        val params = ServiceUnlockParser.buildProbeServicesParams(proxyName, names, timeoutMs).toString()
        val res = invokeRpc("probe.services", params)
        if (!res.ok || res.resultJson.isNullOrBlank()) {
            return@withContext Result.failure(IllegalStateException(res.errorMessage ?: "服务解锁检测失败"))
        }
        runCatching { ServiceUnlockParser.parseProbeServicesResult(res.resultJson!!) }
    }

    suspend fun fetchUsageStats(days: Int): UsageStatsReport = withContext(Dispatchers.IO) {
        val raw = runCatching { service?.queryUsageStatsJson(days)?.value }.getOrNull()
            ?: return@withContext UsageStatsReport(days = days, error = NOT_CONNECTED)
        runCatching { codec.decodeFromString<UsageStatsReport>(raw) }
            .getOrElse { UsageStatsReport(days = days, error = it.message ?: "解码失败") }
    }

    suspend fun clearUsageStats(): OperationResult = withContext(Dispatchers.IO) {
        decodeOpResult(runCatching { service?.clearUsageStatsJson() }.getOrNull())
    }

    private companion object {
        const val TAG = "CoreRepository"
        const val NOT_CONNECTED = "核心服务未连接"
    }

    private fun decodeOpResult(raw: String?): OperationResult {
        if (raw.isNullOrBlank()) {
            return OperationResult(ok = false, message = "核心服务未连接")
        }
        return runCatching { codec.decodeFromString<OperationResult>(raw) }
            .getOrElse { OperationResult(ok = false, message = it.message ?: "解码失败") }
    }

    private fun parseDnsProbeRecords(arr: JsonArray?): List<DnsProbeRecord> {
        if (arr == null) return emptyList()
        return arr.mapNotNull { el ->
            val obj = el as? JsonObject ?: return@mapNotNull null
            DnsProbeRecord(
                name = obj.str("name").orEmpty(),
                rtype = obj.int("rtype") ?: 1,
                ttl = obj.long("ttl") ?: 0L,
                data = obj.str("data").orEmpty(),
            )
        }
    }

    private fun parseMitmExchangeSummary(obj: JsonObject): MitmExchangeSummary {
        val appObj = obj["app"] as? JsonObject
        val actionKinds = (obj["action-kinds"] as? JsonArray)?.mapNotNull {
            runCatching { it.jsonPrimitive.content }.getOrNull()
        } ?: emptyList()
        return MitmExchangeSummary(
            id = obj.long("id") ?: 0L,
            start = obj.str("start").orEmpty(),
            pending = obj.bool("pending") ?: false,
            durationMs = obj.long("duration") ?: 0L,
            method = obj.str("method").orEmpty(),
            url = obj.str("url").orEmpty(),
            status = obj.int("status") ?: 0,
            requestSize = obj.long("request-size") ?: 0L,
            responseSize = obj.long("response-size") ?: 0L,
            error = obj.str("error").orEmpty(),
            host = obj.str("host").orEmpty(),
            path = obj.str("path").orEmpty(),
            contentType = obj.str("content-type").orEmpty(),
            statusClass = obj.str("status-class").orEmpty(),
            kind = obj.str("kind").orEmpty(),
            rewritten = obj.bool("rewritten") ?: false,
            actionKinds = actionKinds,
            answer = obj.str("answer"),
            connectionId = obj.long("connection-id"),
            appProcess = appObj?.str("process"),
            appUid = appObj?.int("uid"),
        )
    }

    private fun parseHeaderMap(obj: JsonObject?): Map<String, List<String>> {
        if (obj == null) return emptyMap()
        val result = LinkedHashMap<String, List<String>>()
        for ((k, v) in obj) {
            val values = (v as? JsonArray)?.mapNotNull {
                runCatching { it.jsonPrimitive.content }.getOrNull()
            } ?: emptyList()
            result[k] = values
        }
        return result
    }

    private fun JsonObject.str(key: String): String? =
        this[key]?.let { if (it is JsonNull) null else it.jsonPrimitive.content }

    private fun JsonObject.int(key: String): Int? =
        this[key]?.let { if (it is JsonNull) null else it.jsonPrimitive.intOrNull }

    private fun JsonObject.long(key: String): Long? =
        this[key]?.let { if (it is JsonNull) null else it.jsonPrimitive.longOrNull }

    private fun JsonObject.bool(key: String): Boolean? =
        this[key]?.let { if (it is JsonNull) null else it.jsonPrimitive.booleanOrNull }

    // --- Package D ---

    /**
     * Synchronizes WorkManager periodic subscription updates in the **main process** (never `:core`)
     * and awaits the asynchronous WorkManager operation result.
     */
    suspend fun syncSubscriptionSchedule(
        config: io.concordsurge.shared.model.SubscriptionAutoUpdateConfig,
        profiles: List<io.concordsurge.shared.model.ProfileItem>,
    ): Result<Int?> = SubscriptionScheduleManager.syncSchedule(appContext, config, profiles)

    suspend fun setSubscriptionAutoUpdate(
        enabled: Boolean,
        mode: SubscriptionAutoUpdateMode,
        profiles: List<io.concordsurge.shared.model.ProfileItem>? = null,
    ): OperationResult = withContext(Dispatchers.IO) {
        val coreRes = decodeOpResult(
            runCatching { service?.setSubscriptionAutoUpdateJson(enabled, mode.name) }.getOrNull(),
        )
        if (!coreRes.ok) return@withContext coreRes
        val effectiveProfiles = profiles ?: listProfiles().profiles
        val effectiveEnabled = enabled && mode != SubscriptionAutoUpdateMode.OFF
        val effectiveMode = if (effectiveEnabled) mode else SubscriptionAutoUpdateMode.OFF
        val scheduleRes = syncSubscriptionSchedule(
            config = io.concordsurge.shared.model.SubscriptionAutoUpdateConfig(
                enabled = effectiveEnabled,
                mode = effectiveMode,
            ),
            profiles = effectiveProfiles,
        )
        scheduleRes.fold(
            onSuccess = { coreRes },
            onFailure = { err ->
                OperationResult(
                    ok = false,
                    message = "后台自动更新调度失败：${err.message ?: "WorkManager 不可用"}",
                )
            },
        )
    }

    suspend fun runAutoSubscriptionUpdates(forceAllDue: Boolean = false): OperationResult =
        withContext(Dispatchers.IO) {
            decodeOpResult(
                runCatching { service?.runAutoSubscriptionUpdatesJson(forceAllDue) }.getOrNull(),
            )
        }

    suspend fun fetchLanProxyConfig(): LanProxyConfig = withContext(Dispatchers.IO) {
        val raw = runCatching { service?.getLanProxyConfigJson() }.getOrNull()
            ?: return@withContext LanProxyConfig(yamlParseError = NOT_CONNECTED)
        runCatching { codec.decodeFromString<LanProxyConfig>(raw) }
            .getOrElse { LanProxyConfig(yamlParseError = it.message ?: "解码失败") }
    }

    suspend fun updateLanProxyConfig(
        allowLan: Boolean,
        bindAddress: String,
        username: String,
        password: String,
    ): OperationResult = withContext(Dispatchers.IO) {
        decodeOpResult(
            runCatching {
                service?.updateLanProxyConfigJson(allowLan, bindAddress, username, password)
            }.getOrNull(),
        )
    }

    suspend fun createBackupToFile(
        destPath: String,
        password: String?,
        includeCaKey: Boolean,
        uiPrefsJson: String?,
    ): BackupCreateResult = withContext(Dispatchers.IO) {
        val raw = runCatching {
            service?.createBackupToFileJson(
                destPath,
                password.orEmpty(),
                includeCaKey,
                LargeText(uiPrefsJson.orEmpty()),
            )
        }.getOrNull() ?: return@withContext BackupCreateResult(ok = false, message = NOT_CONNECTED)
        runCatching { codec.decodeFromString<BackupCreateResult>(raw) }
            .getOrElse { BackupCreateResult(ok = false, message = it.message ?: "备份解码失败") }
    }

    suspend fun restoreBackupFromFile(
        srcPath: String,
        password: String?,
        restoreCaKey: Boolean = false,
    ): BackupRestoreResult = withContext(Dispatchers.IO) {
        val raw = runCatching {
            service?.restoreBackupFromFileWithOptionsJson(srcPath, password.orEmpty(), restoreCaKey)?.value
        }.getOrNull() ?: return@withContext BackupRestoreResult(ok = false, message = NOT_CONNECTED)
        runCatching { codec.decodeFromString<BackupRestoreResult>(raw) }
            .getOrElse { BackupRestoreResult(ok = false, message = it.message ?: "恢复解码失败") }
    }
}

internal fun clearObservabilityHistoryWith(clearCall: (() -> Unit)?): OperationResult {
    if (clearCall == null) {
        return OperationResult(ok = false, message = "核心服务未连接")
    }
    return runCatching { clearCall() }.fold(
        onSuccess = { OperationResult(ok = true, message = "历史记录已清空") },
        onFailure = { err ->
            val detail = err.message?.takeIf { it.isNotBlank() }
            OperationResult(
                ok = false,
                message = if (detail != null) "清空历史记录失败：$detail" else "清空历史记录失败",
            )
        },
    )
}
