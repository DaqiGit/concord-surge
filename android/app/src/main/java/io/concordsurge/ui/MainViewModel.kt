package io.concordsurge.ui

import android.app.Application
import android.net.Uri
import android.os.PowerManager
import android.os.SystemClock
import android.provider.OpenableColumns
import androidx.compose.runtime.Immutable
import androidx.lifecycle.AndroidViewModel
import androidx.lifecycle.viewModelScope
import io.concordsurge.core.settings.SettingsStore
import io.concordsurge.data.AppInfoCache
import io.concordsurge.data.CaExporter
import io.concordsurge.data.CoreRepository
import io.concordsurge.data.InstalledApp
import io.concordsurge.data.UiPrefs
import io.concordsurge.shared.model.CoreStatus
import io.concordsurge.shared.model.CoreWarning
import io.concordsurge.shared.model.DecodeLinksResult
import io.concordsurge.shared.model.DnsFilterMode
import io.concordsurge.shared.model.DnsMode
import io.concordsurge.shared.model.DnsPage
import io.concordsurge.shared.model.DnsProbeResult
import io.concordsurge.shared.model.DnsRecord
import io.concordsurge.shared.model.Ipv6Mode
import io.concordsurge.shared.model.LogRecord
import io.concordsurge.shared.model.MemoryBudget
import io.concordsurge.shared.model.MemorySnapshot
import io.concordsurge.shared.model.MitmBodyPayload
import io.concordsurge.shared.model.MitmConfigState
import io.concordsurge.shared.model.MitmExchangeDetail
import io.concordsurge.shared.model.MitmExchangeSummary
import io.concordsurge.shared.model.MitmModulesOverview
import io.concordsurge.shared.model.MitmQueryPage
import io.concordsurge.shared.model.MitmTrustStatus
import io.concordsurge.shared.model.NO_LOCAL_PORT
import io.concordsurge.shared.model.NodeEditData
import io.concordsurge.shared.model.NodeReferences
import io.concordsurge.shared.model.OperationResult
import io.concordsurge.shared.model.PerAppConfig
import io.concordsurge.shared.model.ProfileItem
import io.concordsurge.shared.model.ProfileMeta
import io.concordsurge.shared.model.ProviderListResult
import io.concordsurge.shared.model.ProxyMode
import io.concordsurge.shared.model.ProxyOverview
import io.concordsurge.shared.model.RequestFilterMode
import io.concordsurge.shared.model.RequestPage
import io.concordsurge.shared.model.RequestRecord
import io.concordsurge.shared.model.RulesOverview
import io.concordsurge.shared.model.SettingsState
import io.concordsurge.shared.model.ThemeMode
import io.concordsurge.shared.model.TrafficSnapshot
import io.concordsurge.shared.model.VpnConsentDenial
import io.concordsurge.shared.model.VpnRunState
import java.util.UUID
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.collectLatest
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonArray

private const val MAX_LOG_LINES = 500
private const val TRAFFIC_HISTORY_POINTS = 60

const val ALL_PROVIDERS = "*"

enum class AppTab(val label: String) {
    DASHBOARD("首页"),
    CONFIGURE("配置"),
    /** Not a tab: selecting it opens [OverlayScreen.Requests]. */
    REQUESTS("请求"),
    /** Not a tab: selecting it opens [OverlayScreen.DnsManager]. */
    DNS("DNS"),
    PROXIES("代理"),
    TOOLS("工具"),
    MORE("更多"),
}

sealed class OverlayScreen {
    data object None : OverlayScreen()
    data object Requests : OverlayScreen()
    data class RequestDetail(val requestId: Long, val returnTo: OverlayScreen = Requests) : OverlayScreen()
    data object MitmManager : OverlayScreen()
    data object Modules : OverlayScreen()
    data object ProxyConfig : OverlayScreen()
    data object DnsManager : OverlayScreen()
    data class ExchangeDetail(val exchangeId: Long, val returnTo: OverlayScreen) : OverlayScreen()
    data class NodeEditor(
        val originalName: String?,
        val initialYamlMode: Boolean = false,
        val returnTo: OverlayScreen = None,
    ) : OverlayScreen()

    data object RulesManager : OverlayScreen()
    data object ProfilesManager : OverlayScreen()
    data object Providers : OverlayScreen()
    data object PerAppProxy : OverlayScreen()
    data object Logs : OverlayScreen()
    data object Settings : OverlayScreen()
    data class YamlEditor(val returnTo: OverlayScreen) : OverlayScreen()
}

/** The live counters of the core. They change all the time, so they are not part of [MainUiState]. */
@Immutable
data class ActivityCounts(val active: Int = 0, val requests: Int = 0, val dns: Int = 0)

@Immutable
data class MemoryUsage(val appPssKb: Int = 0, val core: MemorySnapshot = MemorySnapshot())

@Immutable
data class TrafficSample(val upBps: Long = 0L, val downBps: Long = 0L)

/** What the full-screen editor starts from. The draft itself never leaves that screen. */
@Immutable
data class EditorSource(
    /** Null for the active profile. */
    val profileId: String?,
    val name: String,
    val yaml: String,
)

@Immutable
data class MainUiState(
    val selectedTab: AppTab = AppTab.DASHBOARD,
    val overlay: OverlayScreen = OverlayScreen.None,
    val ipcConnected: Boolean = false,
    /** Its counters stay at zero here: see [MainViewModel.counts]. */
    val status: CoreStatus = CoreStatus(),
    val themeMode: ThemeMode = ThemeMode.SYSTEM,
    val profileMeta: ProfileMeta = ProfileMeta(),
    /** Every warning, once asked for; the status carries only the first ones. */
    val allWarnings: List<CoreWarning>? = null,

    // Starting the VPN or the local proxy
    val vpnConsentDenial: VpnConsentDenial? = null,
    val notificationsEnabled: Boolean = true,
    /** True until the system says otherwise, so that the hint does not flash up at every start. */
    val batteryUnrestricted: Boolean = true,
    val batteryHintDismissed: Boolean = false,
    val localPortPrompt: Boolean = false,
    val localPortSaving: Boolean = false,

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
    val dnsHintDismissed: Boolean = false,
    val dnsProbeOpen: Boolean = false,
    val dnsProbeInitialDomain: String = "",
    val dnsProbeLoading: Boolean = false,
    val dnsProbeResult: DnsProbeResult? = null,
    val dnsProbeError: String? = null,

    // MITM manager + Modules + Global capture + Exchange detail state
    val mitmTrust: MitmTrustStatus = MitmTrustStatus(),
    val mitmConfig: MitmConfigState = MitmConfigState(),
    val mitmModules: MitmModulesOverview = MitmModulesOverview(),
    val mitmModulesBusy: Boolean = false,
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

    // Proxies, streaming delay tests, node editor, link import
    val proxyOverview: ProxyOverview = ProxyOverview(),
    val proxiesLoaded: Boolean = false,
    val liveDelays: Map<String, Int> = emptyMap(),
    val testingProxies: Set<String> = emptySet(),
    val activeDelayRunId: String? = null,
    val sortByDelay: Boolean = false,

    val nodeEditData: NodeEditData = NodeEditData(),
    val nodeEditLoading: Boolean = false,
    val nodeSaving: Boolean = false,
    val nodeSaveError: String? = null,

    val linkImportOpen: Boolean = false,
    val linkImportLoading: Boolean = false,
    val decodeLinksResult: DecodeLinksResult? = null,

    // Rules manager
    val rulesOverview: RulesOverview = RulesOverview(),
    val rulesSaving: Boolean = false,

    // Proxy and rule providers
    val providers: ProviderListResult? = null,
    /** The provider being updated or checked, [ALL_PROVIDERS] for every one, null when idle. */
    val providerBusy: String? = null,

    // Multi-profile & subscriptions
    val profiles: List<ProfileItem> = emptyList(),
    val activeProfileId: String = "",
    val profilesBusy: Boolean = false,

    // Settings, per-app proxy, core logs
    val settings: SettingsState? = null,
    val settingsBusy: Boolean = false,
    val installedApps: List<InstalledApp>? = null,
    val perAppSaving: Boolean = false,
    val logs: List<LogRecord> = emptyList(),
    val logsDropped: Long = 0L,

    // Full-screen YAML editor
    val editor: EditorSource? = null,
    val editorSaving: Boolean = false,
    val editorError: String? = null,
    val snackbarMessage: String? = null,
)

/**
 * Picks the errors nobody was told about yet. Going by their number, a failure that repeats is
 * announced again, while an error that merely stays in later statuses is not.
 */
internal class UnseenErrors {
    private var lastSeq = 0L

    fun next(status: CoreStatus): String? {
        // A restarted `:core` counts from the beginning again.
        if (status.errorSeq == 0L) lastSeq = 0L
        if (status.errorSeq <= lastSeq) return null
        lastSeq = status.errorSeq
        return status.lastError?.takeIf(String::isNotBlank)
    }
}

class MainViewModel(application: Application) : AndroidViewModel(application) {

    val repository = CoreRepository(application.applicationContext)
    val appInfoCache = AppInfoCache(application.applicationContext)
    private val json = Json { ignoreUnknownKeys = true }

    private val prefs = UiPrefs(application)

    private val _uiState = MutableStateFlow(
        MainUiState(
            // Asking `:core` would take until after the first frame.
            themeMode = SettingsStore(SettingsStore.fileIn(application.filesDir)).get().themeMode,
            batteryHintDismissed = prefs.batteryHintDismissed,
            dnsHintDismissed = prefs.dnsHintDismissed,
        ),
    )
    val uiState: StateFlow<MainUiState> = _uiState.asStateFlow()

    // Whatever ticks by itself has a flow of its own, collected by the card that shows it.
    val traffic: StateFlow<TrafficSnapshot> = repository.traffic

    private val _trafficHistory = MutableStateFlow(List(TRAFFIC_HISTORY_POINTS) { TrafficSample() })
    val trafficHistory: StateFlow<List<TrafficSample>> = _trafficHistory.asStateFlow()

    private val _memory = MutableStateFlow(MemoryUsage())
    val memory: StateFlow<MemoryUsage> = _memory.asStateFlow()

    private val _counts = MutableStateFlow(ActivityCounts())
    val counts: StateFlow<ActivityCounts> = _counts.asStateFlow()

    private var refreshJob: Job? = null
    private var lastObservabilityRefreshMs = 0L

    private val uiVisible = MutableStateFlow(false)

    init {
        repository.bind()

        viewModelScope.launch {
            repository.connected.collect { connected ->
                // A test that was running when the connection broke never reports its end.
                _uiState.update {
                    it.copy(ipcConnected = connected, activeDelayRunId = null, testingProxies = emptySet())
                }
                if (connected) startRefresh()
            }
        }

        viewModelScope.launch {
            repository.status.collect { live ->
                _counts.value =
                    ActivityCounts(live.activeConnections, live.recentRequestsCount, live.recentDnsCount)
                val status = live.copy(activeConnections = 0, recentRequestsCount = 0, recentDnsCount = 0)
                _uiState.update {
                    val sameWarnings = status.warnings == it.status.warnings && status.warningTotal == it.status.warningTotal
                    it.copy(status = status, allWarnings = it.allWarnings.takeIf { sameWarnings })
                }
            }
        }

        viewModelScope.launch {
            repository.notices.collect { text -> _uiState.update { it.copy(snackbarMessage = text) } }
        }

        viewModelScope.launch {
            repository.traffic.collect { snap ->
                _trafficHistory.update { list ->
                    ArrayList<TrafficSample>(TRAFFIC_HISTORY_POINTS).apply {
                        val drop = (list.size + 1 - TRAFFIC_HISTORY_POINTS).coerceAtLeast(0)
                        for (i in drop until list.size) add(list[i])
                        add(TrafficSample(snap.upBps, snap.downBps))
                    }
                }
            }
        }

        // Coalesce bursty delay test callbacks into 80 ms batches to avoid recomposition storms.
        viewModelScope.launch {
            val pendingDelays = LinkedHashMap<String, Int>()
            val finishedProxies = HashSet<String>()
            var flushJob: Job? = null

            fun flush(done: Boolean) {
                if (pendingDelays.isEmpty() && finishedProxies.isEmpty() && !done) return
                val delaysCopy = if (pendingDelays.isEmpty()) emptyMap() else LinkedHashMap(pendingDelays)
                val doneProxies = if (finishedProxies.isEmpty()) emptySet() else HashSet(finishedProxies)
                pendingDelays.clear()
                finishedProxies.clear()
                _uiState.update { cur ->
                    if (done) {
                        cur.copy(
                            liveDelays = if (delaysCopy.isEmpty()) cur.liveDelays else cur.liveDelays + delaysCopy,
                            activeDelayRunId = null,
                            testingProxies = emptySet(),
                        )
                    } else {
                        cur.copy(
                            liveDelays = cur.liveDelays + delaysCopy,
                            testingProxies = cur.testingProxies - doneProxies,
                        )
                    }
                }
            }

            repository.delayUpdates.collect { ev ->
                val activeRun = _uiState.value.activeDelayRunId
                if (activeRun != null && ev.runId != activeRun) return@collect
                if (ev.done) {
                    flushJob?.cancel()
                    flushJob = null
                    flush(done = true)
                } else {
                    pendingDelays[ev.proxyName] = ev.delayMs
                    finishedProxies.add(ev.proxyName)
                    if (flushJob == null) {
                        flushJob = viewModelScope.launch {
                            delay(80L)
                            flushJob = null
                            flush(done = false)
                        }
                    }
                }
            }
        }

        // Throttle observability refreshes to at most 4 Hz under burst traffic to keep Binder IPC calm.
        viewModelScope.launch {
            repository.observabilityTick.collect {
                val cur = _uiState.value
                val needsRefresh = when (cur.overlay) {
                    is OverlayScreen.RequestDetail,
                    OverlayScreen.Requests,
                    OverlayScreen.DnsManager,
                    -> true
                    else -> false
                }
                if (!needsRefresh) return@collect

                if (cur.overlay == OverlayScreen.Requests && cur.requestsPaused) {
                    _uiState.update { it.copy(pausedNewRequests = it.pausedNewRequests + 1) }
                    return@collect
                }

                val now = SystemClock.elapsedRealtime()
                val waitMs = 250L - (now - lastObservabilityRefreshMs)
                if (waitMs > 0L) delay(waitMs)
                lastObservabilityRefreshMs = SystemClock.elapsedRealtime()

                when (val overlay = _uiState.value.overlay) {
                    is OverlayScreen.RequestDetail -> refreshRequestDetail(overlay.requestId, reloadExchanges = false)
                    OverlayScreen.Requests -> if (!_uiState.value.requestsPaused) refreshRequests()
                    OverlayScreen.DnsManager -> refreshDns()
                    else -> Unit
                }
            }
        }

        // Sampling PSS is not free, so it only runs while the dashboard is on screen.
        viewModelScope.launch {
            combine(uiVisible, uiState) { visible, state ->
                visible && state.overlay == OverlayScreen.None && state.selectedTab == AppTab.DASHBOARD
            }.distinctUntilChanged().collectLatest { showing ->
                while (showing) {
                    refreshMemory()
                    delay(8_000L)
                }
            }
        }

        viewModelScope.launch {
            combine(uiVisible, uiState) { visible, state ->
                visible && state.ipcConnected && state.overlay == OverlayScreen.Logs
            }.distinctUntilChanged().collectLatest { showing ->
                if (!showing) return@collectLatest
                try {
                    repository.setLogWatch(true)
                    while (true) {
                        pullLogs()
                        delay(700L)
                    }
                } finally {
                    withContext(NonCancellable) { repository.setLogWatch(false) }
                }
            }
        }

        // A start fails asynchronously in `:core`, long after the request has returned.
        viewModelScope.launch {
            val unseen = UnseenErrors()
            repository.status.collect { status -> unseen.next(status)?.let(::showToast) }
        }
    }

    override fun onCleared() {
        _uiState.value.activeDelayRunId?.let(repository::cancelDelayRun)
        repository.unbind()
        super.onCleared()
    }

    fun setUiVisible(visible: Boolean) {
        uiVisible.value = visible
        repository.setUiVisible(visible)
        if (visible) {
            val power = getApplication<Application>().getSystemService(PowerManager::class.java)
            val unrestricted = power.isIgnoringBatteryOptimizations(getApplication<Application>().packageName)
            _uiState.update { it.copy(batteryUnrestricted = unrestricted) }
            // Before the connection stands, the collector above does it.
            if (repository.connected.value) startRefresh()
        }
    }

    fun selectTab(tab: AppTab) {
        if (tab == AppTab.DNS) {
            openDnsManager()
            return
        }
        if (tab == AppTab.REQUESTS) {
            openRequests()
            return
        }
        _uiState.update { it.copy(selectedTab = tab, overlay = OverlayScreen.None) }
        viewModelScope.launch {
            when (tab) {
                // The memory figures are sampled by the loop that runs while this tab is shown.
                AppTab.DASHBOARD -> inParallel(::refreshProfiles, ::refreshMitmState, ::refreshRules)
                AppTab.CONFIGURE -> inParallel(::refreshProfiles, ::refreshSettings, ::refreshMitmState, ::refreshRules, ::refreshMitmModules)

                AppTab.REQUESTS, AppTab.DNS -> Unit
                AppTab.PROXIES -> refreshProxies()
                AppTab.TOOLS, AppTab.MORE -> inParallel(::refreshSettings, ::refreshMitmState, ::refreshProfiles, ::refreshRules)
            }
        }
    }

    fun openRequests() {
        _uiState.update { it.copy(overlay = OverlayScreen.Requests) }
        viewModelScope.launch {
            if (!_uiState.value.requestsPaused) refreshRequests()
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
                it.copy(overlay = current.returnTo, detailRequest = null)
            }

            is OverlayScreen.NodeEditor -> _uiState.update {
                it.copy(overlay = current.returnTo, nodeSaveError = null)
            }

            is OverlayScreen.YamlEditor -> _uiState.update {
                it.copy(overlay = current.returnTo, editor = null, editorError = null)
            }

            OverlayScreen.Requests,
            OverlayScreen.MitmManager,
            OverlayScreen.Modules,
            OverlayScreen.ProxyConfig,
            OverlayScreen.DnsManager,
            OverlayScreen.RulesManager,
            OverlayScreen.ProfilesManager,
            OverlayScreen.Providers,
            OverlayScreen.PerAppProxy,
            OverlayScreen.Logs,
            OverlayScreen.Settings,
            -> _uiState.update {
                it.copy(overlay = OverlayScreen.None)
            }
        }
    }

    fun openMitmManager() {
        _uiState.update { it.copy(overlay = OverlayScreen.MitmManager) }
        viewModelScope.launch { inParallel(::refreshMitmState, ::refreshMemory) }
    }

    fun openModulesManager() {
        _uiState.update { it.copy(overlay = OverlayScreen.Modules) }
        viewModelScope.launch { refreshMitmModules() }
    }

    fun openProxyConfig() {
        _uiState.update { it.copy(overlay = OverlayScreen.ProxyConfig) }
        viewModelScope.launch { refreshProxies() }
    }

    private suspend fun refreshMitmModules() {
        val overview = repository.listMitmModules()
        _uiState.update { it.copy(mitmModules = overview) }
    }

    private fun runModuleAction(op: suspend () -> OperationResult) {
        viewModelScope.launch {
            _uiState.update { it.copy(mitmModulesBusy = true) }
            val res = op()
            inParallel(::refreshMitmModules, ::refreshMitmState)
            _uiState.update { it.copy(mitmModulesBusy = false, snackbarMessage = res.message) }
        }
    }

    fun installMitmModuleFromUrl(url: String, customName: String) =
        runModuleAction { repository.installMitmModuleFromUrl(url, customName) }

    fun installMitmModuleFromText(name: String, text: String) =
        runModuleAction { repository.installMitmModuleText(name, text) }

    fun importMitmModuleFromUri(uri: Uri) {
        viewModelScope.launch {
            _uiState.update { it.copy(mitmModulesBusy = true) }
            val (name, text) = withContext(Dispatchers.IO) {
                val resolver = getApplication<Application>().contentResolver
                val displayName = resolver.query(uri, arrayOf(OpenableColumns.DISPLAY_NAME), null, null, null)?.use { c ->
                    if (c.moveToFirst()) c.getString(0) else null
                }.orEmpty()
                    .removeSuffix(".sgmodule")
                    .removeSuffix(".plugin")
                    .removeSuffix(".stoverride")
                    .removeSuffix(".txt")
                val body = resolver.openInputStream(uri)?.bufferedReader()?.use { it.readText() }.orEmpty()
                displayName to body
            }
            if (text.isBlank()) {
                _uiState.update { it.copy(mitmModulesBusy = false, snackbarMessage = "所选模块文件为空") }
                return@launch
            }
            val res = repository.installMitmModuleText(name, text)
            inParallel(::refreshMitmModules, ::refreshMitmState)
            _uiState.update { it.copy(mitmModulesBusy = false, snackbarMessage = res.message) }
        }
    }

    fun setMitmModuleEnabled(name: String, enabled: Boolean) =
        runModuleAction { repository.setMitmModuleEnabled(name, enabled) }

    fun updateMitmModule(name: String) =
        runModuleAction { repository.updateMitmModule(name) }

    fun deleteMitmModule(name: String) =
        runModuleAction { repository.deleteMitmModule(name) }

    fun openDnsManager() {
        _uiState.update { it.copy(overlay = OverlayScreen.DnsManager) }
        viewModelScope.launch { refreshDns() }
    }

    fun openRulesManager() {
        _uiState.update { it.copy(overlay = OverlayScreen.RulesManager) }
        viewModelScope.launch { refreshRules() }
    }

    fun openProfilesManager() {
        _uiState.update { it.copy(overlay = OverlayScreen.ProfilesManager) }
        viewModelScope.launch { refreshProfiles() }
    }

    fun openProviders() {
        _uiState.update { it.copy(overlay = OverlayScreen.Providers, providers = null) }
        viewModelScope.launch { refreshProviders() }
    }

    private suspend fun refreshProviders() {
        val res = repository.listProviders()
        _uiState.update { it.copy(providers = res) }
    }

    private fun changeProviders(target: String, operation: suspend () -> OperationResult) {
        viewModelScope.launch {
            _uiState.update { it.copy(providerBusy = target) }
            val res = operation()
            inParallel(::refreshProviders, ::refreshProxies)
            _uiState.update { it.copy(providerBusy = null, snackbarMessage = res.message) }
        }
    }

    fun updateProvider(name: String) = changeProviders(name) { repository.updateProvider(name) }

    fun updateAllProviders() = changeProviders(ALL_PROVIDERS) { repository.updateAllProviders() }

    fun healthCheckProvider(name: String) = changeProviders(name) { repository.healthCheckProvider(name) }

    fun showAllWarnings() {
        viewModelScope.launch {
            val all = repository.fetchWarnings()
            if (all == null) showToast("读取告警失败") else _uiState.update { it.copy(allWarnings = all) }
        }
    }

    fun openSettings() {
        _uiState.update { it.copy(overlay = OverlayScreen.Settings) }
        viewModelScope.launch { refreshSettings() }
    }

    fun openLogs() {
        _uiState.update { it.copy(overlay = OverlayScreen.Logs) }
    }

    fun openPerAppProxy() {
        _uiState.update { it.copy(overlay = OverlayScreen.PerAppProxy) }
        viewModelScope.launch {
            refreshSettings()
            val apps = appInfoCache.listInstalled()
            _uiState.update { it.copy(installedApps = apps) }
        }
    }

    // ---- Settings, per-app proxy and logs ----

    private fun changeSetting(operation: suspend () -> OperationResult) {
        viewModelScope.launch {
            _uiState.update { it.copy(settingsBusy = true) }
            val res = operation()
            refreshSettings()
            _uiState.update { it.copy(settingsBusy = false, snackbarMessage = res.message) }
        }
    }

    fun setMemoryBudget(budget: MemoryBudget) = changeSetting { repository.setMemoryBudget(budget) }

    fun setDnsMode(mode: DnsMode) = changeSetting { repository.setDnsMode(mode) }

    fun setIpv6Mode(mode: Ipv6Mode) = changeSetting { repository.setIpv6Mode(mode) }

    fun setThemeMode(mode: ThemeMode) {
        // At once: waiting for `:core` would make the switch feel stuck.
        _uiState.update { it.copy(themeMode = mode) }
        viewModelScope.launch {
            val res = repository.setThemeMode(mode)
            if (!res.ok) showToast(res.message.ifBlank { "外观设置没有保存" })
            refreshSettings()
        }
    }

    fun setLocalPort(port: Int) = changeSetting { repository.setMixedPort(port) }

    fun setHistoryLimits(maxRequests: Int, maxDns: Int) =
        changeSetting { repository.setHistoryLimits(maxRequests, maxDns) }

    fun resetTraffic() = changeSetting { repository.resetTraffic() }

    fun savePerAppConfig(config: PerAppConfig) {
        viewModelScope.launch {
            _uiState.update { it.copy(perAppSaving = true) }
            val res = repository.setPerAppConfig(config)
            refreshSettings()
            _uiState.update { it.copy(perAppSaving = false, snackbarMessage = res.message) }
        }
    }

    fun clearLogs() {
        viewModelScope.launch {
            repository.clearLogs()
            _uiState.update { it.copy(logs = emptyList(), logsDropped = 0L) }
        }
    }

    private suspend fun pullLogs() {
        val last = _uiState.value.logs.lastOrNull()?.seq ?: 0L
        val page = repository.fetchLogs(last) ?: return
        // A restarted core counts from the beginning again.
        val restarted = page.lastSeq < last
        if (page.items.isEmpty() && !restarted && page.dropped == _uiState.value.logsDropped) return
        _uiState.update {
            it.copy(
                logs = ((if (restarted) emptyList() else it.logs) + page.items).takeLast(MAX_LOG_LINES),
                logsDropped = page.dropped,
            )
        }
    }

    private suspend fun refreshSettings() {
        val loaded = repository.fetchSettings() ?: return
        _uiState.update { it.copy(settings = loaded, themeMode = loaded.settings.themeMode) }
    }

    fun openNodeEditor(originalName: String?, initialYamlMode: Boolean = false) {
        val returnTo = _uiState.value.overlay
        _uiState.update {
            it.copy(
                overlay = OverlayScreen.NodeEditor(originalName, initialYamlMode, returnTo = returnTo),
                nodeEditLoading = true,
                nodeSaveError = null,
                nodeEditData = NodeEditData(
                    availableGroups = it.proxyOverview.yamlGroupNames,
                ),
            )
        }
        viewModelScope.launch {
            val data = if (originalName.isNullOrBlank()) {
                val overview = repository.fetchProxyOverview()
                val defaultGroup = overview.groups
                    .firstOrNull { !it.name.equals("GLOBAL", true) && it.type.equals("select", true) }
                    ?.name
                    ?: overview.yamlGroupNames.firstOrNull()
                NodeEditData(
                    found = false,
                    memberGroups = listOfNotNull(defaultGroup),
                    availableGroups = overview.yamlGroupNames,
                    yamlParseError = overview.yamlParseError,
                )
            } else {
                repository.getNodeEditData(originalName)
            }
            _uiState.update {
                it.copy(
                    nodeEditData = data,
                    nodeEditLoading = false,
                )
            }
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
                    snackbarMessage = when {
                        res.isFailure -> "正文加载失败：${res.exceptionOrNull()?.message}"
                        payload == null -> "这条记录的正文已被清理或未保留"
                        else -> state.snackbarMessage
                    },
                )
            }
        }
    }

    // ---- Policy Groups, Delay Testing & Lossless Node CRUD ----

    fun toggleSortByDelay() {
        _uiState.update { it.copy(sortByDelay = !it.sortByDelay) }
    }

    fun selectProxy(groupName: String, proxyName: String) {
        viewModelScope.launch {
            val res = repository.selectProxy(groupName, proxyName)
            if (res.ok) {
                refreshProxies()
            } else {
                _uiState.update { it.copy(snackbarMessage = res.message.ifBlank { "切换节点失败" }) }
            }
        }
    }

    fun testSingleProxy(proxyName: String, testUrl: String = "") {
        viewModelScope.launch {
            _uiState.update { it.copy(testingProxies = it.testingProxies + proxyName) }
            val res = repository.testProxyDelay(proxyName, url = testUrl, timeoutMs = 5000)
            val delayVal = res.data?.toIntOrNull() ?: -2
            _uiState.update {
                it.copy(
                    liveDelays = it.liveDelays + (proxyName to delayVal),
                    testingProxies = it.testingProxies - proxyName,
                )
            }
        }
    }

    fun runBatchDelayTest(proxies: List<String>, testUrl: String = "") {
        val clean = proxies.filterNot { it in setOf("DIRECT", "REJECT", "REJECT-DROP", "PASS") }.distinct()
        if (clean.isEmpty()) return
        viewModelScope.launch {
            _uiState.value.activeDelayRunId?.let(repository::cancelDelayRun)
            val runId = "delay-${UUID.randomUUID().toString().take(8)}"
            _uiState.update {
                it.copy(
                    activeDelayRunId = runId,
                    testingProxies = clean.toSet(),
                )
            }
            val res = repository.startDelayRun(runId, clean, url = testUrl, timeoutMs = 5000)
            if (!res.ok) {
                _uiState.update {
                    it.copy(
                        activeDelayRunId = null,
                        testingProxies = emptySet(),
                        snackbarMessage = res.message.ifBlank { "并发测速启动失败" },
                    )
                }
            }
        }
    }

    fun cancelDelayTest() {
        _uiState.value.activeDelayRunId?.let(repository::cancelDelayRun)
        _uiState.update { it.copy(activeDelayRunId = null, testingProxies = emptySet()) }
    }

    fun saveNodeFromPatch(
        originalName: String?,
        patchJson: String,
        removedKeys: List<String>,
        targetGroups: List<String>,
    ) {
        viewModelScope.launch {
            _uiState.update { it.copy(nodeSaving = true, nodeSaveError = null) }
            val res = repository.upsertNodeFromPatch(originalName, patchJson, removedKeys, targetGroups)
            if (res.ok) {
                refreshProxies()
                refreshProfiles()
                _uiState.update {
                    it.copy(
                        nodeSaving = false,
                        overlay = OverlayScreen.None,
                        snackbarMessage = res.message,
                    )
                }
            } else {
                _uiState.update {
                    it.copy(nodeSaving = false, nodeSaveError = res.message)
                }
            }
        }
    }

    fun saveNodeFromYaml(
        originalName: String?,
        nodeYaml: String,
        targetGroups: List<String>,
    ) {
        viewModelScope.launch {
            _uiState.update { it.copy(nodeSaving = true, nodeSaveError = null) }
            val res = repository.upsertNodeFromYaml(originalName, nodeYaml, targetGroups)
            if (res.ok) {
                refreshProxies()
                refreshProfiles()
                _uiState.update {
                    it.copy(
                        nodeSaving = false,
                        overlay = OverlayScreen.None,
                        snackbarMessage = res.message,
                    )
                }
            } else {
                _uiState.update {
                    it.copy(nodeSaving = false, nodeSaveError = res.message)
                }
            }
        }
    }

    fun duplicateNode(nodeName: String) {
        viewModelScope.launch {
            val res = repository.duplicateNode(nodeName)
            if (res.ok) {
                refreshProxies()
                refreshProfiles()
            }
            _uiState.update { it.copy(snackbarMessage = res.message) }
        }
    }

    /** Hands over what deleting the node would touch, or null when the profile could not be read. */
    fun loadNodeReferences(nodeName: String, onLoaded: (NodeReferences?) -> Unit) {
        viewModelScope.launch { onLoaded(repository.getNodeReferences(nodeName)) }
    }

    fun deleteNode(nodeName: String) {
        viewModelScope.launch {
            val res = repository.deleteNode(nodeName)
            if (res.ok) {
                refreshProxies()
                refreshProfiles()
            }
            _uiState.update { it.copy(snackbarMessage = res.message) }
        }
    }

    fun encodeNodeShareLink(nodeName: String, onEncoded: (String) -> Unit) {
        viewModelScope.launch {
            val res = repository.encodeNodeLink(nodeName)
            if (res.ok && !res.data.isNullOrBlank()) {
                onEncoded(res.data!!)
            } else {
                _uiState.update { it.copy(snackbarMessage = res.message.ifBlank { "导出链接失败" }) }
            }
        }
    }

    fun openLinkImportDialog() {
        _uiState.update {
            it.copy(
                linkImportOpen = true,
                decodeLinksResult = null,
                linkImportLoading = false,
            )
        }
    }

    fun closeLinkImportDialog() {
        _uiState.update { it.copy(linkImportOpen = false, decodeLinksResult = null) }
    }

    fun decodeLinks(rawText: String) {
        val lines = rawText.lineSequence().map { it.trim() }.filter { it.isNotEmpty() }.toList()
        viewModelScope.launch {
            _uiState.update { it.copy(linkImportLoading = true) }
            val res = repository.decodeShareLinks(lines)
            _uiState.update { it.copy(linkImportLoading = false, decodeLinksResult = res) }
        }
    }

    fun importSelectedDecodedProxies(rawJsonObjects: List<String>, targetGroups: List<String>) {
        viewModelScope.launch {
            val elements = rawJsonObjects.mapNotNull {
                runCatching { json.parseToJsonElement(it) }.getOrNull()
            }
            val arrJson = JsonArray(elements).toString()
            val res = repository.importDecodedNodes(arrJson, targetGroups)
            if (res.ok) {
                refreshProxies()
                refreshProfiles()
                _uiState.update {
                    it.copy(
                        linkImportOpen = false,
                        decodeLinksResult = null,
                        snackbarMessage = res.message,
                    )
                }
            } else {
                _uiState.update { it.copy(snackbarMessage = res.message) }
            }
        }
    }

    // ---- Rules ----

    fun saveRulesList(rules: List<String>, baseDigest: String) {
        viewModelScope.launch {
            _uiState.update { it.copy(rulesSaving = true) }
            val res = repository.saveRulesList(rules, baseDigest)
            if (res.ok) {
                refreshRules()
                refreshProfiles()
            }
            _uiState.update {
                it.copy(
                    rulesSaving = false,
                    snackbarMessage = res.message,
                )
            }
        }
    }

    // ---- Profiles & Subscriptions ----

    fun createBlankProfile(name: String) {
        viewModelScope.launch {
            _uiState.update { it.copy(profilesBusy = true) }
            val res = repository.createBlankProfile(name)
            refreshAfterProfileChange()
            _uiState.update {
                it.copy(
                    profiles = res.profiles.ifEmpty { it.profiles },
                    activeProfileId = res.activeId.ifEmpty { it.activeProfileId },
                    profilesBusy = false,
                    snackbarMessage = res.error ?: "已新建并应用配置",
                )
            }
        }
    }

    fun importSubscription(name: String, url: String) {
        viewModelScope.launch {
            _uiState.update { it.copy(profilesBusy = true) }
            val res = repository.importSubscription(name, url)
            refreshAfterProfileChange()
            _uiState.update {
                it.copy(
                    profilesBusy = false,
                    snackbarMessage = res.message,
                )
            }
        }
    }

    fun updateSubscription(profileId: String) {
        viewModelScope.launch {
            _uiState.update { it.copy(profilesBusy = true) }
            val res = repository.updateSubscription(profileId)
            refreshAfterProfileChange()
            _uiState.update {
                it.copy(
                    profilesBusy = false,
                    snackbarMessage = res.message,
                )
            }
        }
    }

    fun importLocalProfile(name: String, yamlContent: String) {
        viewModelScope.launch {
            _uiState.update { it.copy(profilesBusy = true) }
            val res = repository.importLocalProfile(name, yamlContent)
            refreshAfterProfileChange()
            _uiState.update {
                it.copy(
                    profilesBusy = false,
                    snackbarMessage = res.message,
                )
            }
        }
    }

    fun switchProfile(profileId: String) {
        viewModelScope.launch {
            _uiState.update { it.copy(profilesBusy = true) }
            val res = repository.switchProfile(profileId)
            refreshAfterProfileChange()
            _uiState.update {
                it.copy(
                    profilesBusy = false,
                    snackbarMessage = res.message,
                )
            }
        }
    }

    fun renameProfile(profileId: String, newName: String) {
        viewModelScope.launch {
            val res = repository.renameProfile(profileId, newName)
            refreshProfiles()
            _uiState.update {
                it.copy(snackbarMessage = res.error ?: "已重命名配置")
            }
        }
    }

    fun duplicateProfile(profileId: String) {
        viewModelScope.launch {
            val res = repository.duplicateProfile(profileId)
            refreshProfiles()
            _uiState.update {
                it.copy(snackbarMessage = res.error ?: "已复制配置")
            }
        }
    }

    fun deleteProfile(profileId: String) {
        viewModelScope.launch {
            _uiState.update { it.copy(profilesBusy = true) }
            val res = repository.deleteProfile(profileId)
            refreshAfterProfileChange()
            _uiState.update {
                it.copy(
                    profilesBusy = false,
                    snackbarMessage = res.message,
                )
            }
        }
    }

    fun openYamlEditorForProfile(profileId: String?, profileName: String? = null) {
        viewModelScope.launch {
            val id = profileId?.takeIf { it.isNotBlank() }
            val name = profileName ?: repository.fetchProfileMeta()?.name ?: _uiState.value.profileMeta.name
            val content = repository.readProfileYaml(id.orEmpty())
            if (content == null) {
                showToast("读取配置失败，请稍后重试")
                return@launch
            }
            _uiState.update {
                if (it.overlay is OverlayScreen.YamlEditor) return@update it
                it.copy(
                    overlay = OverlayScreen.YamlEditor(returnTo = it.overlay),
                    editor = EditorSource(id, name, content),
                    editorError = null,
                )
            }
        }
    }

    fun openYamlEditor() = openYamlEditorForProfile(null)

    fun clearEditorError() {
        _uiState.update { it.copy(editorError = null) }
    }

    fun saveEditorYaml(yaml: String) {
        val source = _uiState.value.editor ?: return
        viewModelScope.launch {
            _uiState.update { it.copy(editorSaving = true, editorError = null) }
            val (ok, message) = if (source.profileId == null) {
                val updated = repository.saveAndApplyProfile(source.name, yaml)
                val error = if (updated == null) "核心服务未连接" else updated.lastError
                (error == null) to (error ?: "配置已保存并生效")
            } else {
                val res = repository.saveProfileYamlById(source.profileId, yaml)
                res.ok to res.message
            }
            _uiState.update { it.copy(editorSaving = false, editorError = message.takeIf { !ok }) }
            // A rejected profile keeps the editor open: closing it would throw the draft away.
            if (ok) {
                if (_uiState.value.overlay is OverlayScreen.YamlEditor) navigateBack()
                showToast(message)
            }
            refreshAfterProfileChange()
        }
    }

    // ---- Controls ----

    /** Runs a core call that answers with the status, and says so when it failed. */
    private suspend fun reportFailure(call: suspend () -> CoreStatus?) {
        val status = call()
        val error = if (status == null) "核心服务未连接" else status.lastError
        if (!error.isNullOrBlank()) showToast(error)
    }

    fun startVpn() {
        val state = _uiState.value.status.state
        if (state != VpnRunState.STOPPED && state != VpnRunState.ERROR) return
        viewModelScope.launch { reportFailure { repository.startVpn() } }
    }

    fun setVpnConsentDenial(denial: VpnConsentDenial?) {
        _uiState.update { it.copy(vpnConsentDenial = denial) }
    }

    fun dismissBatteryHint() {
        prefs.batteryHintDismissed = true
        _uiState.update { it.copy(batteryHintDismissed = true) }
    }

    fun dismissDnsHint() {
        prefs.dnsHintDismissed = true
        _uiState.update { it.copy(dnsHintDismissed = true) }
    }

    fun setNotificationsEnabled(enabled: Boolean) {
        _uiState.update { it.copy(notificationsEnabled = enabled) }
    }

    fun toggleLocalProxy(enabled: Boolean) {
        viewModelScope.launch {
            if (enabled) startLocalProxy() else showToast(repository.stopLocalProxy().message)
        }
    }

    private suspend fun startLocalProxy() {
        val res = repository.startLocalProxy()
        if (res.data == NO_LOCAL_PORT) {
            _uiState.update { it.copy(localPortPrompt = true) }
        } else {
            showToast(res.message)
        }
    }

    fun closeLocalPortPrompt() {
        _uiState.update { it.copy(localPortPrompt = false) }
    }

    fun addLocalPortAndStart(port: Int) {
        viewModelScope.launch {
            _uiState.update { it.copy(localPortSaving = true) }
            val res = repository.setMixedPort(port)
            _uiState.update { it.copy(localPortSaving = false, localPortPrompt = false) }
            if (res.ok) startLocalProxy() else showToast(res.message)
        }
    }

    fun stopVpn() {
        viewModelScope.launch { reportFailure { repository.stopVpn() } }
    }

    fun setMode(mode: ProxyMode) {
        viewModelScope.launch { reportFailure { repository.setMode(mode) } }
    }

    fun setMitmCapture(enabled: Boolean) {
        viewModelScope.launch {
            reportFailure { repository.setMitmCapture(enabled) }
            refreshMemory()
        }
    }

    fun releaseMemory() {
        viewModelScope.launch {
            val snap = repository.releaseMemory()
            val appPss = repository.readAppProcessPssKb()
            _memory.update { MemoryUsage(appPss, snap ?: it.core) }
            showToast(if (snap == null) "核心服务未连接" else "已释放核心内存")
        }
    }

    /** Reads the picked file off the main thread; an import always creates a profile of its own. */
    fun importProfileFrom(uri: Uri) {
        viewModelScope.launch {
            val resolver = getApplication<Application>().contentResolver
            val (name, text) = withContext(Dispatchers.IO) {
                val name = runCatching {
                    resolver.query(uri, arrayOf(OpenableColumns.DISPLAY_NAME), null, null, null)?.use { cursor ->
                        if (cursor.moveToFirst()) cursor.getString(0) else null
                    }
                }.getOrNull()
                name to runCatching {
                    resolver.openInputStream(uri)?.bufferedReader()?.use { it.readText() }
                }.getOrNull()
            }
            if (text.isNullOrBlank()) {
                showToast("无法读取该文件，或文件为空")
            } else {
                importLocalProfile(name ?: "导入配置.yaml", text)
            }
        }
    }

    fun addQuickRule(ruleLine: String) {
        viewModelScope.launch {
            val updated = repository.prependRuleAndApply(ruleLine)
            refreshRules()
            val error = if (updated == null) "核心服务未连接" else updated.lastError
            val msg = if (error != null) "添加规则失败：$error" else "已添加规则并生效：$ruleLine"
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
            showToast("历史记录已清空")
            refreshRequests()
            refreshDns()
            _uiState.update { it.copy(pausedRequestSnapshot = emptyList(), pausedNewRequests = 0) }
        }
    }

    fun saveMitmConfig(enable: Boolean, decryptTls: Boolean, caFingerprint: String, hostnames: List<String>) {
        viewModelScope.launch {
            val updated = repository.updateMitmConfigAndApply(enable, decryptTls, caFingerprint, hostnames)
            refreshMitmState()
            val error = if (updated == null) "核心服务未连接" else updated.lastError
            showToast(if (error != null) "MITM 配置失败：$error" else "MITM 配置已保存并生效")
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
                // A profile that still names the replaced CA would never decrypt again.
                val config = _uiState.value.mitmConfig
                val fingerprint = trust.fingerprint.orEmpty()
                if (config.yamlParseError == null && config.caFingerprint.isNotBlank() &&
                    fingerprint.isNotBlank() && config.caFingerprint != fingerprint
                ) {
                    reportFailure {
                        repository.updateMitmConfigAndApply(config.enable, config.decryptTls, fingerprint, config.hostnames)
                    }
                    refreshMitmState()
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

    fun showToast(message: String) {
        _uiState.update { it.copy(snackbarMessage = message) }
    }

    /** Leaves a newer message alone that came in while [shown] was on its way out. */
    fun consumeSnackbar(shown: String) {
        _uiState.update { if (it.snackbarMessage == shown) it.copy(snackbarMessage = null) else it }
    }

    /** Every call goes to `:core` over Binder and waits there, so one after the other adds up. */
    private suspend fun inParallel(vararg calls: suspend () -> Unit) = coroutineScope {
        calls.map { async { it() } }.awaitAll()
        Unit
    }

    private suspend fun refreshAfterProfileChange() =
        inParallel(::refreshProfileMeta, ::refreshProfiles, ::refreshProxies, ::refreshRules, ::refreshMitmState)

    /** Becoming visible and getting connected happen together at a start; one refresh is enough. */
    private fun startRefresh() {
        if (refreshJob?.isActive == true) return
        refreshJob = viewModelScope.launch {
            inParallel(
                { repository.fetchStatus() },
                ::refreshProfileMeta,
                ::refreshProfiles,
                ::refreshSettings,
                ::refreshRequests,
                ::refreshDns,
                ::refreshProxies,
                ::refreshRules,
                ::refreshMitmState,
            )
        }
    }

    private suspend fun refreshProfileMeta() {
        val meta = repository.fetchProfileMeta() ?: return
        _uiState.update { it.copy(profileMeta = meta) }
    }

    private suspend fun refreshMemory() {
        val appPss = repository.readAppProcessPssKb()
        val core = repository.fetchMemorySnapshot()
        _memory.update { MemoryUsage(appPss, core ?: it.core) }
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
        val overview = repository.fetchProxyOverview()
        _uiState.update { cur ->
            val seededDelays = buildMap {
                putAll(cur.liveDelays)
                // The core's history is newer than what was shown last, unless a test is running.
                if (cur.activeDelayRunId == null) {
                    overview.nodes.forEach { n -> n.delayMs?.let { d -> put(n.name, d) } }
                }
            }
            cur.copy(proxyOverview = overview, proxiesLoaded = true, liveDelays = seededDelays)
        }
    }

    private suspend fun refreshRules() {
        val overview = repository.fetchRulesOverview()
        _uiState.update { it.copy(rulesOverview = overview) }
    }

    private suspend fun refreshProfiles() {
        val res = repository.listProfiles()
        if (res.profiles.isNotEmpty()) {
            _uiState.update {
                it.copy(
                    profiles = res.profiles,
                    activeProfileId = res.activeId,
                )
            }
        }
    }
}
