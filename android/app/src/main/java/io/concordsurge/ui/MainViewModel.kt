package io.concordsurge.ui

import android.app.Application
import androidx.lifecycle.AndroidViewModel
import androidx.lifecycle.viewModelScope
import io.concordsurge.data.CoreRepository
import io.concordsurge.shared.model.CoreStatus
import io.concordsurge.shared.model.DnsPage
import io.concordsurge.shared.model.MemorySnapshot
import io.concordsurge.shared.model.ProfileMeta
import io.concordsurge.shared.model.ProxyMode
import io.concordsurge.shared.model.RequestPage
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
import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive

enum class AppTab(val label: String) {
    DASHBOARD("仪表盘"),
    REQUESTS("请求"),
    DNS("DNS"),
    PROXIES("代理"),
    MORE("更多"),
}

data class ProxyGroupPreview(
    val name: String,
    val type: String,
    val now: String,
    val all: List<String>,
)

data class MainUiState(
    val selectedTab: AppTab = AppTab.DASHBOARD,
    val ipcConnected: Boolean = false,
    val status: CoreStatus = CoreStatus(),
    val traffic: TrafficSnapshot = TrafficSnapshot(),
    val memory: MemorySnapshot = MemorySnapshot(),
    val appPssKb: Int = 0,
    val profileMeta: ProfileMeta = ProfileMeta(),
    val requestsPage: RequestPage = RequestPage(),
    val requestQuery: String = "",
    val requestActiveOnly: Boolean = false,
    val dnsPage: DnsPage = DnsPage(),
    val dnsQuery: String = "",
    val proxyGroups: List<ProxyGroupPreview> = emptyList(),
    val mitmCaSubject: String? = null,
    val mitmCaFingerprint: String? = null,
    val editorOpen: Boolean = false,
    val editorProfileName: String = "default.yaml",
    val editorYaml: String = "",
    val busyMessage: String? = null,
    val snackbarMessage: String? = null,
)

class MainViewModel(application: Application) : AndroidViewModel(application) {

    val repository = CoreRepository(application.applicationContext)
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
                val tab = _uiState.value.selectedTab
                if (tab == AppTab.REQUESTS) {
                    refreshRequests()
                } else if (tab == AppTab.DNS) {
                    refreshDns()
                }
            }
        }

        // Periodic PSS memory sampling while UI is alive.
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
        _uiState.update { it.copy(selectedTab = tab) }
        viewModelScope.launch {
            when (tab) {
                AppTab.DASHBOARD -> refreshMemory()
                AppTab.REQUESTS -> refreshRequests()
                AppTab.DNS -> refreshDns()
                AppTab.PROXIES -> refreshProxies()
                AppTab.MORE -> refreshMitmCertificate()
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
        viewModelScope.launch {
            repository.setMode(mode)
        }
    }

    fun setMitmCapture(enabled: Boolean) {
        viewModelScope.launch {
            repository.setMitmCapture(enabled)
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

    fun updateRequestFilter(query: String, activeOnly: Boolean) {
        _uiState.update { it.copy(requestQuery = query, requestActiveOnly = activeOnly) }
        viewModelScope.launch { refreshRequests() }
    }

    fun updateDnsFilter(query: String) {
        _uiState.update { it.copy(dnsQuery = query) }
        viewModelScope.launch { refreshDns() }
    }

    fun clearHistory() {
        viewModelScope.launch {
            repository.clearObservabilityHistory()
            refreshRequests()
            refreshDns()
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
        refreshMitmCertificate()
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
        val page = repository.queryRequests(
            query = state.requestQuery,
            activeOnly = state.requestActiveOnly,
            limit = 100,
        )
        _uiState.update { it.copy(requestsPage = page) }
    }

    private suspend fun refreshDns() {
        val page = repository.queryDns(query = _uiState.value.dnsQuery, limit = 100)
        _uiState.update { it.copy(dnsPage = page) }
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

    private suspend fun refreshMitmCertificate() {
        val res = repository.invokeRpc("mitm.certificate")
        if (!res.ok || res.resultJson.isNullOrBlank()) return
        runCatching {
            val obj = json.parseToJsonElement(res.resultJson!!).jsonObject
            val cert = obj["certificate"] as? JsonObject
            _uiState.update {
                it.copy(
                    mitmCaSubject = cert?.get("subject")?.jsonPrimitive?.content,
                    mitmCaFingerprint = cert?.get("fingerprint")?.jsonPrimitive?.content,
                )
            }
        }
    }

    private fun jsonString(value: String): String =
        kotlinx.serialization.json.JsonPrimitive(value).toString()
}
