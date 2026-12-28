package io.concordsurge.ui

import android.app.Application
import androidx.lifecycle.AndroidViewModel
import androidx.lifecycle.viewModelScope
import io.concordsurge.data.AppInfoCache
import io.concordsurge.data.CaExporter
import io.concordsurge.data.CoreRepository
import io.concordsurge.shared.model.CoreStatus
import io.concordsurge.shared.model.DnsFilterMode
import io.concordsurge.shared.model.DnsPage
import io.concordsurge.shared.model.DnsProbeResult
import io.concordsurge.shared.model.DnsRecord
import io.concordsurge.shared.model.MemorySnapshot
import io.concordsurge.shared.model.MitmBodyPayload
import io.concordsurge.shared.model.MitmConfigState
import io.concordsurge.shared.model.MitmExchangeDetail
import io.concordsurge.shared.model.MitmExchangeSummary
import io.concordsurge.shared.model.MitmQueryPage
import io.concordsurge.shared.model.MitmTrustStatus
import io.concordsurge.shared.model.ProfileMeta
import io.concordsurge.shared.model.ProxyMode
import io.concordsurge.shared.model.RequestFilterMode
import io.concordsurge.shared.model.RequestPage
import io.concordsurge.shared.model.RequestRecord
import io.concordsurge.shared.model.TrafficSnapshot
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.collectLatest
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive

enum class AppTab(val label: String) {
    DASHBOARD("仪表盘"),
    REQUESTS("请求"),
    DNS("DNS"),
    PROXIES("代理"),
    MORE("更多"),
}

sealed class OverlayScreen {
    data object None : OverlayScreen()
    data class RequestDetail(val requestId: Long) : OverlayScreen()
    data object MitmManager : OverlayScreen()
    data class ExchangeDetail(val exchangeId: Long, val returnTo: OverlayScreen) : OverlayScreen()
}

data class ProxyGroupPreview(
    val name: String,
    val type: String,
    val now: String,
    val all: List<String>,
)

data class MainUiState(
    val selectedTab: AppTab = AppTab.DASHBOARD,
    val overlay: OverlayScreen = OverlayScreen.None,
    val ipcConnected: Boolean = false,
    val status: CoreStatus = CoreStatus(),
    val traffic: TrafficSnapshot = TrafficSnapshot(),
    val memory: MemorySnapshot = MemorySnapshot(),
    val appPssKb: Int = 0,
    val profileMeta: ProfileMeta = ProfileMeta(),

    // Requests screen state
    val requestsPage: RequestPage = RequestPage(),
    val requestQuery: String = "",
    val requestFilterMode: RequestFilterMode = RequestFilterMode.ALL,
    val requestsPaused: Boolean = false,
    val pausedRequestSnapshot: List<RequestRecord> = emptyList(),
    val pausedNewRequests: Int = 0,

    // Request Detail state
    val detailRequest: RequestRecord? = null,
    val detailDns: List<DnsRecord> = emptyList(),
    val detailExchanges: List<MitmExchangeSummary> = emptyList(),
    val detailExchangesLoading: Boolean = false,

    // DNS screen + Probe state
    val dnsPage: DnsPage = DnsPage(),
    val dnsQuery: String = "",
    val dnsFilterMode: DnsFilterMode = DnsFilterMode.ALL,
    val dnsProbeOpen: Boolean = false,
    val dnsProbeInitialDomain: String = "",
    val dnsProbeLoading: Boolean = false,
    val dnsProbeResult: DnsProbeResult? = null,
    val dnsProbeError: String? = null,

    // MITM manager + Global capture + Exchange detail state
    val mitmTrust: MitmTrustStatus = MitmTrustStatus(),
    val mitmConfig: MitmConfigState = MitmConfigState(),
    val mitmSearchText: String = "",
    val mitmSearchMethod: String? = null,
    val mitmSearchStatus: String? = null,
    val mitmSearchKind: String? = null,
    val mitmQueryPage: MitmQueryPage = MitmQueryPage(),
    val mitmGlobalExchanges: List<MitmExchangeSummary> = emptyList(),

    val exchangeDetail: MitmExchangeDetail? = null,
    val exchangeDetailLoading: Boolean = false,
    val exchangeRequestBody: MitmBodyPayload? = null,
    val exchangeResponseBody: MitmBodyPayload? = null,
    val exchangeBodyLoading: Boolean = false,

    // Proxies & YAML editor
    val proxyGroups: List<ProxyGroupPreview> = emptyList(),
    val editorOpen: Boolean = false,
    val editorProfileName: String = "default.yaml",
    val editorYaml: String = "",
    val busyMessage: String? = null,
    val snackbarMessage: String? = null,
)

class MainViewModel(application: Application) : AndroidViewModel(application) {

    val repository = CoreRepository(application.applicationContext)
    val appInfoCache = AppInfoCache(application.applicationContext)
    private val json = Json { ignoreUnknownKeys = true }

    private val _uiState = MutableStateFlow(MainUiState())
    val uiState: StateFlow<MainUiState> = _uiState.asStateFlow()

    init {
        repository.bind()

        viewModelScope.launch {
            repository.connected.collect { connected ->
                _uiState.update { it.copy(ipcConnected = connected) }
                if (connected) {
                    refreshAll()
                }
            }
        }

        viewModelScope.launch {
            repository.status.collect { status ->
                _uiState.update { it.copy(status = status) }
            }
        }

        viewModelScope.launch {
            repository.traffic.collect { traffic ->
                _uiState.update { it.copy(traffic = traffic) }
            }
        }

        viewModelScope.launch {
            repository.observabilityTick.collectLatest {
                val cur = _uiState.value
                when (cur.overlay) {
                    is OverlayScreen.RequestDetail -> refreshRequestDetail(cur.overlay.requestId, reloadExchanges = false)
                    OverlayScreen.None -> {
                        if (cur.selectedTab == AppTab.REQUESTS) {
                            if (cur.requestsPaused) {
                                _uiState.update { it.copy(pausedNewRequests = it.pausedNewRequests + 1) }
                            } else {
                                refreshRequests()
                            }
                        } else if (cur.selectedTab == AppTab.DNS) {
                            refreshDns()
                        }
                    }

                    else -> Unit
                }
            }
        }

        // Periodic PSS & budget sampling while UI is alive.
        viewModelScope.launch {
            while (true) {
                refreshMemory()
                delay(3_000L)
            }
        }
    }

    override fun onCleared() {
        repository.unbind()
        super.onCleared()
    }

    fun setUiVisible(visible: Boolean) {
        repository.setUiVisible(visible)
        if (visible) {
            viewModelScope.launch { refreshAll() }
        }
    }

    fun selectTab(tab: AppTab) {
        _uiState.update { it.copy(selectedTab = tab, overlay = OverlayScreen.None) }
        viewModelScope.launch {
            when (tab) {
                AppTab.DASHBOARD -> refreshMemory()
                AppTab.REQUESTS -> if (!_uiState.value.requestsPaused) refreshRequests()
                AppTab.DNS -> refreshDns()
                AppTab.PROXIES -> refreshProxies()
                AppTab.MORE -> refreshMitmState()
            }
        }
    }

    fun navigateBack() {
        val current = _uiState.value.overlay
        when (current) {
            OverlayScreen.None -> Unit
            is OverlayScreen.ExchangeDetail -> _uiState.update {
                it.copy(
                    overlay = current.returnTo,
                    exchangeDetail = null,
                    exchangeRequestBody = null,
                    exchangeResponseBody = null,
                )
            }

            is OverlayScreen.RequestDetail -> _uiState.update {
                it.copy(overlay = OverlayScreen.None, detailRequest = null)
            }

            OverlayScreen.MitmManager -> _uiState.update {
                it.copy(overlay = OverlayScreen.None)
            }
        }
    }

    fun openMitmManager() {
        _uiState.update { it.copy(overlay = OverlayScreen.MitmManager) }
        viewModelScope.launch {
            refreshMitmState()
            refreshMemory()
        }
    }

    fun openRequestDetail(record: RequestRecord) {
        _uiState.update {
            it.copy(
                overlay = OverlayScreen.RequestDetail(record.id),
                detailRequest = record,
                detailDns = emptyList(),
                detailExchanges = emptyList(),
                detailExchangesLoading = true,
            )
        }
        viewModelScope.launch {
            refreshRequestDetail(record.id, reloadExchanges = true)
        }
    }

    fun openExchangeDetail(exchangeId: Long) {
        val returnTo = _uiState.value.overlay
        _uiState.update {
            it.copy(
                overlay = OverlayScreen.ExchangeDetail(exchangeId, returnTo),
                exchangeDetail = null,
                exchangeDetailLoading = true,
                exchangeRequestBody = null,
                exchangeResponseBody = null,
                exchangeBodyLoading = false,
            )
        }
        viewModelScope.launch {
            val res = repository.fetchMitmExchangeDetail(exchangeId)
            _uiState.update {
                it.copy(
                    exchangeDetail = res.getOrNull(),
                    exchangeDetailLoading = false,
                    snackbarMessage = res.exceptionOrNull()?.message ?: it.snackbarMessage,
                )
            }
        }
    }

    fun loadExchangeBody(exchangeId: Long, response: Boolean) {
        viewModelScope.launch {
            _uiState.update { it.copy(exchangeBodyLoading = true) }
            val res = repository.fetchMitmBody(exchangeId, response)
            _uiState.update { state ->
                val payload = res.getOrNull()
                state.copy(
                    exchangeBodyLoading = false,
                    exchangeRequestBody = if (!response) payload else state.exchangeRequestBody,
                    exchangeResponseBody = if (response) payload else state.exchangeResponseBody,
                )
            }
        }
    }

    fun startVpn() {
        viewModelScope.launch {
            _uiState.update { it.copy(busyMessage = "正在启动 VPN…") }
            repository.startVpn()
            refreshMemory()
            _uiState.update { it.copy(busyMessage = null) }
        }
    }

    fun stopVpn() {
        viewModelScope.launch {
            _uiState.update { it.copy(busyMessage = "正在停止 VPN…") }
            repository.stopVpn()
            refreshMemory()
            _uiState.update { it.copy(busyMessage = null) }
        }
    }

    fun setMode(mode: ProxyMode) {
        viewModelScope.launch { repository.setMode(mode) }
    }

    fun setMitmCapture(enabled: Boolean) {
        viewModelScope.launch {
            repository.setMitmCapture(enabled)
            refreshMemory()
        }
    }

    fun releaseMemory() {
        viewModelScope.launch {
            val snap = repository.releaseMemory()
            val appPss = repository.readAppProcessPssKb()
            _uiState.update {
                it.copy(
                    memory = snap ?: it.memory,
                    appPssKb = appPss,
                    snackbarMessage = "已触发核心内存回收",
                )
            }
        }
    }

    fun openYamlEditor() {
        viewModelScope.launch {
            val meta = repository.fetchProfileMeta() ?: _uiState.value.profileMeta
            val content = repository.readActiveProfileYaml()
            _uiState.update {
                it.copy(
                    editorOpen = true,
                    editorProfileName = meta.name,
                    editorYaml = content,
                )
            }
        }
    }

    fun closeYamlEditor() {
        _uiState.update { it.copy(editorOpen = false) }
    }

    fun updateEditorDraft(name: String, yaml: String) {
        _uiState.update { it.copy(editorProfileName = name, editorYaml = yaml) }
    }

    fun applyProfile(name: String, yamlContent: String) {
        viewModelScope.launch {
            _uiState.update { it.copy(busyMessage = "正在应用配置并热重载…", editorOpen = false) }
            val updated = repository.saveAndApplyProfile(name, yamlContent)
            val meta = repository.fetchProfileMeta()
            refreshProxies()
            refreshMitmState()
            _uiState.update {
                it.copy(
                    profileMeta = meta ?: it.profileMeta,
                    busyMessage = null,
                    snackbarMessage = if (updated?.lastError != null) {
                        "配置加载失败: ${updated.lastError}"
                    } else {
                        "配置已热重载 (${updated?.warnings?.size ?: 0} 条告警)"
                    },
                )
            }
        }
    }

    fun addQuickRule(ruleLine: String) {
        viewModelScope.launch {
            val updated = repository.prependRuleAndApply(ruleLine)
            val msg = if (updated?.lastError != null) {
                "添加规则失败：${updated.lastError}"
            } else {
                "已置顶规则并热重载：$ruleLine"
            }
            _uiState.update { it.copy(snackbarMessage = msg) }
        }
    }

    fun closeConnection(connectionId: Long) {
        viewModelScope.launch {
            val res = repository.closeConnection(connectionId)
            val msg = if (res.ok) "已请求断开连接 #$connectionId" else res.errorMessage ?: "断开失败"
            _uiState.update { it.copy(snackbarMessage = msg) }
            refreshRequestDetail(connectionId, reloadExchanges = false)
            refreshRequests()
        }
    }

    fun updateRequestQuery(query: String) {
        _uiState.update { it.copy(requestQuery = query) }
        if (!_uiState.value.requestsPaused) {
            viewModelScope.launch { refreshRequests() }
        }
    }

    fun updateRequestFilterMode(mode: RequestFilterMode) {
        _uiState.update { it.copy(requestFilterMode = mode) }
        viewModelScope.launch {
            refreshRequests()
            if (_uiState.value.requestsPaused) {
                _uiState.update { it.copy(pausedRequestSnapshot = it.requestsPage.items) }
            }
        }
    }

    fun toggleRequestsPaused() {
        val currentlyPaused = _uiState.value.requestsPaused
        if (!currentlyPaused) {
            _uiState.update {
                it.copy(
                    requestsPaused = true,
                    pausedRequestSnapshot = it.requestsPage.items,
                    pausedNewRequests = 0,
                )
            }
        } else {
            _uiState.update {
                it.copy(
                    requestsPaused = false,
                    pausedNewRequests = 0,
                )
            }
            viewModelScope.launch { refreshRequests() }
        }
    }

    fun updateDnsQuery(query: String) {
        _uiState.update { it.copy(dnsQuery = query) }
        viewModelScope.launch { refreshDns() }
    }

    fun updateDnsFilterMode(mode: DnsFilterMode) {
        _uiState.update { it.copy(dnsFilterMode = mode) }
        viewModelScope.launch { refreshDns() }
    }

    fun openDnsProbeDialog(initialDomain: String) {
        _uiState.update {
            it.copy(
                dnsProbeOpen = true,
                dnsProbeInitialDomain = initialDomain,
                dnsProbeResult = null,
                dnsProbeError = null,
                dnsProbeLoading = false,
            )
        }
    }

    fun closeDnsProbeDialog() {
        _uiState.update { it.copy(dnsProbeOpen = false) }
    }

    fun runDnsProbe(domain: String, qtype: String) {
        viewModelScope.launch {
            _uiState.update { it.copy(dnsProbeLoading = true, dnsProbeError = null) }
            val res = repository.probeDns(domain, qtype)
            _uiState.update {
                it.copy(
                    dnsProbeLoading = false,
                    dnsProbeResult = res.getOrNull(),
                    dnsProbeError = res.exceptionOrNull()?.message,
                )
            }
        }
    }

    fun clearDnsCache() {
        viewModelScope.launch {
            val res = repository.clearDnsCache()
            _uiState.update {
                it.copy(snackbarMessage = if (res.ok) "已清空 DNS 缓存" else res.errorMessage ?: "清空失败")
            }
        }
    }

    fun flushFakeIp() {
        viewModelScope.launch {
            val res = repository.flushFakeIp()
            _uiState.update {
                it.copy(snackbarMessage = if (res.ok) "已清空 Fake-IP 映射" else res.errorMessage ?: "清空失败")
            }
        }
    }

    fun clearHistory() {
        viewModelScope.launch {
            repository.clearObservabilityHistory()
            refreshRequests()
            refreshDns()
            _uiState.update { it.copy(pausedRequestSnapshot = emptyList(), pausedNewRequests = 0) }
        }
    }

    fun saveMitmConfig(enable: Boolean, decryptTls: Boolean, caFingerprint: String, hostnames: List<String>) {
        viewModelScope.launch {
            val updated = repository.updateMitmConfigAndApply(enable, decryptTls, caFingerprint, hostnames)
            refreshMitmState()
            _uiState.update {
                it.copy(
                    snackbarMessage = if (updated?.lastError != null) {
                        "MITM 配置失败：${updated.lastError}"
                    } else {
                        "MITM 配置已保存并热重载"
                    },
                )
            }
        }
    }

    fun recheckMitmTrust() {
        viewModelScope.launch {
            val trust = repository.syncMitmTrust()
            _uiState.update {
                it.copy(
                    mitmTrust = trust,
                    snackbarMessage = when {
                        !trust.caExists -> "尚未生成 CA 证书"
                        trust.trusted -> "检测通过：系统已信任当前 MITM CA"
                        else -> "未检测到系统信任当前 CA（HTTPS 解密将保持安全直通）"
                    },
                )
            }
        }
    }

    fun generateMitmCa() {
        viewModelScope.launch {
            val res = repository.generateMitmCertificate()
            res.onSuccess { trust ->
                _uiState.update {
                    it.copy(
                        mitmTrust = trust,
                        snackbarMessage = "已生成新 MITM CA，请导出并安装至系统安全设置",
                    )
                }
            }.onFailure { err ->
                _uiState.update { it.copy(snackbarMessage = "生成 CA 失败：${err.message}") }
            }
        }
    }

    fun exportMitmCa() {
        viewModelScope.launch {
            val pem = _uiState.value.mitmTrust.pem
                ?: repository.syncMitmTrust().also { t -> _uiState.update { it.copy(mitmTrust = t) } }.pem
            if (pem.isNullOrBlank()) {
                _uiState.update { it.copy(snackbarMessage = "请先生成 CA 证书") }
                return@launch
            }
            val exported = CaExporter.exportToDownloads(getApplication(), pem)
            _uiState.update {
                it.copy(
                    snackbarMessage = exported.fold(
                        onSuccess = { path -> "已导出证书至 $path" },
                        onFailure = { err -> "导出失败：${err.message}" },
                    ),
                )
            }
        }
    }

    fun searchGlobalMitmExchanges(
        text: String,
        method: String?,
        status: String?,
        kind: String?,
        before: Long?,
    ) {
        _uiState.update {
            it.copy(
                mitmSearchText = text,
                mitmSearchMethod = method,
                mitmSearchStatus = status,
                mitmSearchKind = kind,
            )
        }
        viewModelScope.launch {
            val res = repository.queryMitmExchanges(
                text = text,
                methods = listOfNotNull(method),
                statuses = listOfNotNull(status),
                kinds = listOfNotNull(kind),
                before = before,
                limit = 64,
            )
            res.onSuccess { page ->
                _uiState.update { cur ->
                    val merged = if (before == null) {
                        page.exchanges
                    } else {
                        (cur.mitmGlobalExchanges + page.exchanges).distinctBy { it.id }
                    }
                    cur.copy(mitmQueryPage = page, mitmGlobalExchanges = merged)
                }
            }.onFailure { err ->
                _uiState.update { it.copy(snackbarMessage = err.message ?: "查询 MITM 抓包失败") }
            }
        }
    }

    fun selectProxy(groupName: String, proxyName: String) {
        viewModelScope.launch {
            val params = """{"group":${jsonString(groupName)},"proxy":${jsonString(proxyName)}}"""
            val res = repository.invokeRpc("proxy.select", params)
            if (res.ok) {
                refreshProxies()
            } else {
                _uiState.update { it.copy(snackbarMessage = res.errorMessage ?: "切换节点失败") }
            }
        }
    }

    fun showToast(message: String) {
        _uiState.update { it.copy(snackbarMessage = message) }
    }

    fun consumeSnackbar() {
        _uiState.update { it.copy(snackbarMessage = null) }
    }

    private suspend fun refreshAll() {
        repository.fetchStatus()
        val meta = repository.fetchProfileMeta()
        if (meta != null) {
            _uiState.update { it.copy(profileMeta = meta) }
        }
        refreshMemory()
        refreshRequests()
        refreshDns()
        refreshProxies()
        refreshMitmState()
    }

    private suspend fun refreshMemory() {
        val appPss = repository.readAppProcessPssKb()
        val coreMem = repository.fetchMemorySnapshot()
        _uiState.update {
            it.copy(
                appPssKb = appPss,
                memory = coreMem ?: it.memory,
            )
        }
    }

    private suspend fun refreshRequests() {
        val state = _uiState.value
        val page = repository.queryRequestsFiltered(
            query = state.requestQuery,
            filterMode = state.requestFilterMode,
            limit = 200,
        )
        _uiState.update { it.copy(requestsPage = page) }
    }

    private suspend fun refreshRequestDetail(requestId: Long, reloadExchanges: Boolean) {
        val rec = repository.getRequestById(requestId)
        if (rec != null) {
            val dnsList = repository.getDnsByIds(rec.dnsQueries)
            _uiState.update { it.copy(detailRequest = rec, detailDns = dnsList) }
        }
        if (reloadExchanges) {
            val exRes = repository.fetchConnectionExchanges(requestId)
            _uiState.update {
                it.copy(
                    detailExchanges = exRes.getOrDefault(emptyList()),
                    detailExchangesLoading = false,
                )
            }
        }
    }

    private suspend fun refreshDns() {
        val state = _uiState.value
        val page = repository.queryDnsFiltered(
            query = state.dnsQuery,
            filterMode = state.dnsFilterMode,
            limit = 200,
        )
        _uiState.update { it.copy(dnsPage = page) }
    }

    private suspend fun refreshMitmState() {
        val trust = repository.syncMitmTrust()
        val cfg = repository.getMitmConfig()
        _uiState.update { it.copy(mitmTrust = trust, mitmConfig = cfg) }
    }

    private suspend fun refreshProxies() {
        val res = repository.invokeRpc("proxy.groups")
        if (!res.ok || res.resultJson.isNullOrBlank()) return
        val groups = runCatching {
            val obj = json.parseToJsonElement(res.resultJson!!).jsonObject
            val arr = obj["groups"] as? JsonArray ?: return@runCatching emptyList()
            arr.mapNotNull { elem ->
                val g = elem as? JsonObject ?: return@mapNotNull null
                val name = g["name"]?.jsonPrimitive?.content ?: return@mapNotNull null
                val type = g["type"]?.jsonPrimitive?.content ?: "select"
                val now = g["now"]?.jsonPrimitive?.content ?: ""
                val all = (g["all"] as? JsonArray)?.mapNotNull {
                    runCatching { it.jsonPrimitive.content }.getOrNull()
                } ?: emptyList()
                ProxyGroupPreview(name = name, type = type, now = now, all = all)
            }
        }.getOrDefault(emptyList())
        _uiState.update { it.copy(proxyGroups = groups) }
    }

    private fun jsonString(value: String): String =
        kotlinx.serialization.json.JsonPrimitive(value).toString()
}
