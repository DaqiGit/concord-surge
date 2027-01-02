package io.concordsurge.ui

import android.app.Application
import android.net.Uri
import android.os.PowerManager
import android.os.SystemClock
import android.provider.OpenableColumns
import androidx.compose.runtime.Immutable
import androidx.core.app.NotificationManagerCompat
import androidx.lifecycle.AndroidViewModel
import androidx.lifecycle.viewModelScope
import io.concordsurge.ConcordSurgeApplication
import io.concordsurge.core.backup.BackupManager
import io.concordsurge.core.runtime.EngineParser
import io.concordsurge.core.settings.SettingsStore
import io.concordsurge.shared.model.LanProxyConfig
import io.concordsurge.shared.model.SubscriptionAutoUpdateMode
import java.io.File
import java.io.IOException
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale
import io.concordsurge.data.AppConcordScriptingHost
import io.concordsurge.data.AppInfoCache
import io.concordsurge.scripting.host.ScriptingHostRegistry
import io.concordsurge.data.CaExporter
import io.concordsurge.data.CoreRepository
import io.concordsurge.data.HomeCardId
import io.concordsurge.data.HomeCardLayout
import io.concordsurge.data.InstalledApp
import io.concordsurge.data.ModuleIconCache
import io.concordsurge.data.RuleMatchResult
import io.concordsurge.data.ServiceProbeResult
import io.concordsurge.data.UiPrefs
import io.concordsurge.data.dns.AndroidSystemDnsResolver
import io.concordsurge.data.dns.DefaultDnsUpstreamTester
import io.concordsurge.data.dns.DnsUpstreamTestState
import io.concordsurge.data.update.AppUpdateManager
import io.concordsurge.data.update.AppUpdateUiState
import io.concordsurge.data.update.UpdateCheckState
import io.concordsurge.data.update.UpdateConfig
import io.concordsurge.data.update.UpdateDownloadState
import io.concordsurge.data.update.UpdatePrefs
import io.concordsurge.data.update.UpdateReleaseInfo
import io.concordsurge.shared.model.ControllerAccessMode
import io.concordsurge.shared.model.ControllerState
import io.concordsurge.shared.model.CoreStatus
import io.concordsurge.shared.model.CoreWarning
import io.concordsurge.shared.model.DecodeLinksResult
import io.concordsurge.shared.model.DnsConfigState
import io.concordsurge.shared.model.DnsFilterMode
import io.concordsurge.shared.model.DnsPage
import io.concordsurge.shared.model.DnsProbeResult
import io.concordsurge.shared.model.DnsRecord
import io.concordsurge.shared.model.Ipv6Mode
import io.concordsurge.shared.model.LogRecord
import io.concordsurge.shared.model.MemoryBudget
import io.concordsurge.shared.model.MemorySnapshot
import io.concordsurge.shared.model.MitmAdvancedUpdateRequest
import io.concordsurge.shared.model.MitmBodyPayload
import io.concordsurge.shared.model.MitmConfigState
import io.concordsurge.shared.model.MitmExchangeDetail
import io.concordsurge.shared.model.MitmExchangeSummary
import io.concordsurge.shared.model.MitmModuleArgumentsState
import io.concordsurge.shared.model.MitmModuleHeaderParser
import io.concordsurge.shared.model.MitmModuleItem
import io.concordsurge.shared.model.MitmModuleViewInfo
import io.concordsurge.shared.model.MitmModulesOverview
import io.concordsurge.shared.model.MitmQueryPage
import io.concordsurge.shared.model.MitmRewriteConfig
import io.concordsurge.shared.model.MitmScriptRunOutput
import io.concordsurge.shared.model.MitmTrustStatus
import io.concordsurge.shared.model.MitmValidateOutput
import io.concordsurge.shared.model.NetworkScriptsOverview
import io.concordsurge.ui.mitm.HarExchangeInput
import io.concordsurge.ui.mitm.HarShareHelper
import io.concordsurge.ui.mitm.HttpExportFormatter
import io.concordsurge.ui.mitm.RewriteDraftSeed
import io.concordsurge.shared.model.NO_LOCAL_PORT
import io.concordsurge.shared.model.NodeEditData
import io.concordsurge.shared.model.NodeReferences
import io.concordsurge.shared.model.OperationResult
import io.concordsurge.shared.model.PendingSubscriptionUpdatePreview
import io.concordsurge.shared.model.PerAppConfig
import io.concordsurge.shared.model.PolicyStatsSnapshot
import io.concordsurge.shared.model.ProfileHistoryDiff
import io.concordsurge.shared.model.ProfileHistoryEntry
import io.concordsurge.shared.model.ProfileItem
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
import io.concordsurge.shared.model.RequestRecord
import io.concordsurge.shared.model.RulesOverview
import io.concordsurge.shared.model.SUBSCRIPTION_NEEDS_CONFIRMATION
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
import io.concordsurge.shared.model.UsageRange
import io.concordsurge.shared.model.UsageStatsReport
import io.concordsurge.ui.diagnostics.RouteMatchRequest
import io.concordsurge.shared.model.VpnConsentDenial
import io.concordsurge.shared.model.VpnRunState
import io.concordsurge.ui.stats.StormRuleMatcher
import java.util.UUID
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.delay
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.collectLatest
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.drop
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.flow.updateAndGet
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import kotlinx.serialization.json.JsonArray

private const val MAX_LOG_LINES = 500
private const val TRAFFIC_HISTORY_POINTS = 60
private const val MAX_RTT_HISTORY_SAMPLES = 5
private const val MAX_RTT_HISTORY_NODES = 512
private const val MAX_HAR_BATCH_ENTRIES = 50
private const val MAX_HAR_TOTAL_BODY_BYTES = 16L * 1024L * 1024L // 16 MiB body budget
private const val MAX_HAR_SINGLE_REQ_BODY_BYTES = 262_144L
private const val MAX_HAR_SINGLE_RESP_BODY_BYTES = 524_288L

const val ALL_PROVIDERS = "*"

@Immutable
data class PendingConsentModule(
    val module: MitmModuleItem,
    val contentSha256: String,
)

/**
 * Short-lived in-memory export parameters frozen before launching SAF `CreateDocument`.
 * Never persisted to `SavedStateHandle` or `Bundle` to avoid writing plaintext passwords.
 */
internal data class PendingBackupExportRequest(
    val encrypt: Boolean,
    val password: String?,
    val includeCaKey: Boolean,
)

enum class AppTab(val label: String) {
    DASHBOARD("首页"),
    CONFIGURE("配置"),
    /** Not a tab: selecting it opens [OverlayScreen.Requests]. */
    REQUESTS("请求"),
    /** Not a tab: selecting it opens [OverlayScreen.DnsManager]. */
    DNS("DNS"),
    PROXIES("代理"),
    MORE("更多"),
}

sealed class OverlayScreen {
    data object None : OverlayScreen()
    data object Requests : OverlayScreen()
    data class RequestDetail(val requestId: Long, val returnTo: OverlayScreen = Requests) : OverlayScreen()
    data object MitmManager : OverlayScreen()
    data object Modules : OverlayScreen()
    data class ModuleArguments(
        val moduleName: String,
        val moduleTitle: String,
        val returnTo: OverlayScreen = Modules,
    ) : OverlayScreen()
    data object Scripting : OverlayScreen()
    data object ProxyConfig : OverlayScreen()
    data object DnsManager : OverlayScreen()
    data class ExchangeDetail(val exchangeId: Long, val returnTo: OverlayScreen) : OverlayScreen()
    data class NodeEditor(
        val originalName: String?,
        val initialYamlMode: Boolean = false,
        val returnTo: OverlayScreen = None,
    ) : OverlayScreen()

    data class GroupEditor(
        val originalName: String?,
        val returnTo: OverlayScreen = None,
    ) : OverlayScreen()

    data object RulesManager : OverlayScreen()
    data object ProfilesManager : OverlayScreen()
    data class ProfileHistory(
        val profileId: String,
        val profileName: String = "",
        val returnTo: OverlayScreen = ProfilesManager,
    ) : OverlayScreen()

    data class ProfileHistoryDiff(
        val profileId: String,
        val profileName: String = "",
        val versionId: String,
        val returnTo: OverlayScreen,
    ) : OverlayScreen()

    data class SubscriptionUpdateConfirm(
        val profileId: String,
        val returnTo: OverlayScreen = ProfilesManager,
    ) : OverlayScreen()

    data object Providers : OverlayScreen()
    data object PerAppProxy : OverlayScreen()
    data object Logs : OverlayScreen()
    data class PolicyStats(val returnTo: OverlayScreen = None) : OverlayScreen()
    data class ControllerSettings(val returnTo: OverlayScreen = None) : OverlayScreen()
    data class Tailscale(val returnTo: OverlayScreen = None) : OverlayScreen()
    data class AppUpdate(val returnTo: OverlayScreen = None) : OverlayScreen()
    data class YamlEditor(val returnTo: OverlayScreen) : OverlayScreen()
    // --- Package B ---
    data class RouteTester(val returnTo: OverlayScreen = None) : OverlayScreen()
    data class TrafficStats(val returnTo: OverlayScreen = None) : OverlayScreen()
    // --- Package C ---
    data class RewriteManager(val returnTo: OverlayScreen = MitmManager) : OverlayScreen()
    data class NetworkScripts(val returnTo: OverlayScreen = MitmManager) : OverlayScreen()
    // --- Package D ---
    data class BackupRestore(val returnTo: OverlayScreen = None) : OverlayScreen()
}

internal fun overlayDepth(overlay: OverlayScreen): Int = when (overlay) {
    OverlayScreen.None -> 0
    is OverlayScreen.RequestDetail -> 1 + overlayDepth(overlay.returnTo)
    is OverlayScreen.ExchangeDetail -> 1 + overlayDepth(overlay.returnTo)
    is OverlayScreen.NodeEditor -> 1 + overlayDepth(overlay.returnTo)
    is OverlayScreen.GroupEditor -> 1 + overlayDepth(overlay.returnTo)
    is OverlayScreen.PolicyStats -> 1 + overlayDepth(overlay.returnTo)
    is OverlayScreen.ControllerSettings -> 1 + overlayDepth(overlay.returnTo)
    is OverlayScreen.Tailscale -> 1 + overlayDepth(overlay.returnTo)
    is OverlayScreen.AppUpdate -> 1 + overlayDepth(overlay.returnTo)
    is OverlayScreen.YamlEditor -> 1 + overlayDepth(overlay.returnTo)
    is OverlayScreen.ProfileHistory -> 1 + overlayDepth(overlay.returnTo)
    is OverlayScreen.ProfileHistoryDiff -> 1 + overlayDepth(overlay.returnTo)
    is OverlayScreen.SubscriptionUpdateConfirm -> 1 + overlayDepth(overlay.returnTo)
    is OverlayScreen.ModuleArguments -> 1 + overlayDepth(overlay.returnTo)
    // --- Package B ---
    is OverlayScreen.RouteTester -> 1 + overlayDepth(overlay.returnTo)
    is OverlayScreen.TrafficStats -> 1 + overlayDepth(overlay.returnTo)
    // --- Package C ---
    is OverlayScreen.RewriteManager -> 1 + overlayDepth(overlay.returnTo)
    is OverlayScreen.NetworkScripts -> 1 + overlayDepth(overlay.returnTo)
    // --- Package D ---
    is OverlayScreen.BackupRestore -> 1 + overlayDepth(overlay.returnTo)
    else -> 1
}

/** The live counters of the core. They change all the time, so they are not part of [MainUiState]. */
@Immutable
data class ActivityCounts(val active: Int = 0, val requests: Int = 0, val dns: Int = 0)

/** Lightweight navigation & IPC state for polling loops and root Chrome collectors. */
@Immutable
data class NavUiState(
    val selectedTab: AppTab = AppTab.DASHBOARD,
    val overlay: OverlayScreen = OverlayScreen.None,
    val ipcConnected: Boolean = false,
)

/** Isolated theme state so [MainActivity] never wakes on unrelated [MainUiState] ticks. */
@Immutable
data class ThemeUiState(
    val mode: ThemeMode = ThemeMode.SYSTEM,
    val palette: ThemePalette = ThemePalette.TIDE,
)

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
    val themePalette: ThemePalette = ThemePalette.TIDE,
    val profileMeta: ProfileMeta = ProfileMeta(),
    /** Every warning, once asked for; the status carries only the first ones. */
    val allWarnings: List<CoreWarning>? = null,

    // Starting the VPN or the local proxy
    val vpnConsentDenial: VpnConsentDenial? = null,
    val notificationsEnabled: Boolean = true,
    /** True until the system says otherwise, so that the hint does not flash up at every start. */
    val batteryUnrestricted: Boolean = true,
    val batteryHintDismissed: Boolean = false,
    val homeCardLayout: HomeCardLayout = HomeCardLayout.Default,
    val localPortPrompt: Boolean = false,
    val localPortSaving: Boolean = false,

    // Requests screen state
    val requestsPage: RequestPage = RequestPage(),
    val requestQuery: String = "",
    val requestFilterMode: RequestFilterMode = RequestFilterMode.ALL,
    val requestExcludedModes: Set<RequestFilterMode> = emptySet(),
    val requestsPaused: Boolean = false,
    val pausedRequestSnapshot: List<RequestRecord> = emptyList(),
    val pausedNewRequests: Int = 0,

    // Request Detail state
    val detailRequest: RequestRecord? = null,
    val detailDns: List<DnsRecord> = emptyList(),
    val detailExchanges: List<MitmExchangeSummary> = emptyList(),
    val detailExchangesLoading: Boolean = false,

    // DNS screen + Config Editor + Probe state
    val dnsPage: DnsPage = DnsPage(),
    val dnsQuery: String = "",
    val dnsFilterMode: DnsFilterMode = DnsFilterMode.ALL,
    val dnsHintDismissed: Boolean = false,
    val dnsConfig: DnsConfigState = DnsConfigState(),
    val dnsConfigLoading: Boolean = false,
    val dnsConfigSaving: Boolean = false,
    val dnsConfigError: String? = null,
    val dnsProbeOpen: Boolean = false,
    val dnsProbeInitialDomain: String = "",
    val dnsProbeLoading: Boolean = false,
    val dnsProbeResult: DnsProbeResult? = null,
    val dnsProbeError: String? = null,

    // Tailscale state
    val tailscaleOverview: TailscaleOverview? = null,
    val tailscaleBusy: Boolean = false,
    val tailscaleLoginLoading: Boolean = false,
    val tailscalePingResults: Map<String, TailscalePingResult> = emptyMap(),
    val tailscalePingingAddrs: Set<String> = emptySet(),

    // MITM manager + Modules + Global capture + Exchange detail state
    val mitmTrust: MitmTrustStatus = MitmTrustStatus(),
    val mitmConfig: MitmConfigState = MitmConfigState(),
    val mitmModules: MitmModulesOverview = MitmModulesOverview(),
    val mitmModulesBusy: Boolean = false,
    // On-demand module arguments (loaded when inspecting module detail/form, cleared on exit)
    val moduleArguments: MitmModuleArgumentsState? = null,
    val moduleArgumentsLoading: Boolean = false,
    val moduleArgumentsSaving: Boolean = false,
    val moduleArgumentsSaveError: String? = null,
    val mitmSearchText: String = "",
    val mitmSearchMethod: String? = null,
    val mitmSearchStatus: String? = null,
    val mitmSearchKind: String? = null,
    // --- Package C ---
    val mitmSearchHost: String? = null,
    val mitmSearchApp: String? = null,
    val mitmSearchRewritten: Boolean? = null,
    val mitmSearchSlowMs: Long? = null,
    val mitmSearchLoading: Boolean = false,
    val mitmSearchGeneration: Long = 0L,
    val mitmSearchSucceededGeneration: Long = 0L,
    val mitmSearchError: String? = null,
    val mitmHarExporting: Boolean = false,
    val mitmRewriteConfig: MitmRewriteConfig = MitmRewriteConfig(),
    val mitmRewriteLoaded: Boolean = false,
    val mitmRewriteConfigVersion: Long = 0L,
    val mitmRewriteSavedVersion: Long = 0L,
    val mitmRewriteSaving: Boolean = false,
    val mitmRewriteValidating: Boolean = false,
    val mitmRewriteValidation: MitmValidateOutput? = null,
    val pendingRewriteSeed: RewriteDraftSeed? = null,
    val mitmModuleView: MitmModuleViewInfo? = null,
    val mitmModuleViewLoading: Boolean = false,
    val pendingConsentModule: PendingConsentModule? = null,
    val networkScripts: NetworkScriptsOverview = NetworkScriptsOverview(),
    val networkScriptsLoading: Boolean = false,
    val runningScriptName: String? = null,
    val lastScriptRunOutput: MitmScriptRunOutput? = null,
    val mitmQueryPage: MitmQueryPage = MitmQueryPage(),
    val mitmGlobalExchanges: List<MitmExchangeSummary> = emptyList(),

    val exchangeDetailId: Long? = null,
    val exchangeDetail: MitmExchangeDetail? = null,
    val exchangeDetailLoading: Boolean = false,
    val exchangeRequestBody: MitmBodyPayload? = null,
    val exchangeResponseBody: MitmBodyPayload? = null,
    val exchangeRequestBodyLoading: Boolean = false,
    val exchangeResponseBodyLoading: Boolean = false,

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

    val groupEditData: ProxyGroupEditData = ProxyGroupEditData(),
    val groupEditLoading: Boolean = false,
    val groupSaving: Boolean = false,
    val groupSaveError: String? = null,

    val linkImportOpen: Boolean = false,
    val linkImportLoading: Boolean = false,
    val decodeLinksResult: DecodeLinksResult? = null,

    // Rules manager
    val rulesOverview: RulesOverview = RulesOverview(),
    val stormMatcherRules: StormMatcherRules = StormMatcherRules(),
    val rulesSaving: Boolean = false,

    // Proxy and rule providers
    val providers: ProviderListResult? = null,
    /** The provider being updated or checked, [ALL_PROVIDERS] for every one, null when idle. */
    val providerBusy: String? = null,

    // Multi-profile & subscriptions
    val profiles: List<ProfileItem> = emptyList(),
    val activeProfileId: String = "",
    val profilesBusy: Boolean = false,

    // Profile version history (loaded strictly on-demand, cleared on exit)
    val profileHistoryEntries: List<ProfileHistoryEntry> = emptyList(),
    val profileHistoryLoading: Boolean = false,
    val profileHistoryError: String? = null,
    val profileHistoryDiff: ProfileHistoryDiff? = null,
    val profileHistoryDiffLoading: Boolean = false,
    val profileHistoryRollingBack: Boolean = false,

    // Legacy subscription first-time diff confirmation (loaded on-demand, cleared on confirm/cancel)
    val pendingSubPreview: PendingSubscriptionUpdatePreview? = null,
    val pendingSubLoading: Boolean = false,
    val pendingSubConfirming: Boolean = false,

    // Settings, per-app proxy, core logs, remote controller
    val settings: SettingsState? = null,
    val settingsBusy: Boolean = false,
    val controllerState: ControllerState? = null,
    val controllerBusy: Boolean = false,
    val appUpdate: AppUpdateUiState = AppUpdateUiState(),
    val installedApps: List<InstalledApp>? = null,
    val perAppSaving: Boolean = false,
    val logs: List<LogRecord> = emptyList(),
    val logsDropped: Long = 0L,

    // Full-screen YAML editor
    val editor: EditorSource? = null,
    val editorSaving: Boolean = false,
    val editorError: String? = null,
    // --- Package B ---
    val usageRange: UsageRange = UsageRange.TODAY,
    val usageReport: UsageStatsReport = UsageStatsReport(),
    val usageLoading: Boolean = false,
    val snackbarMessage: String? = null,

    // --- Package D ---
    val lanProxyConfig: LanProxyConfig = LanProxyConfig(),
    val lanProxyBusy: Boolean = false,
    val backupBusy: Boolean = false,
    val backupLastMessage: String? = null,
) {
    /** Only allow HAR export when the latest filter query succeeded and is not in flight. */
    val canExportFilteredMitmHar: Boolean
        get() = !mitmHarExporting &&
            !mitmSearchLoading &&
            mitmSearchError == null &&
            mitmSearchGeneration == mitmSearchSucceededGeneration &&
            mitmGlobalExchanges.isNotEmpty()
}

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
    val moduleIconCache = ModuleIconCache(
        context = application.applicationContext,
        proxiesProvider = ::activeIconProxies,
    )
    private val dnsUpstreamTester = DefaultDnsUpstreamTester(
        systemDnsResolver = AndroidSystemDnsResolver(application.applicationContext),
        proxyDohProber = repository::probeDohThroughProxy,
    )

    private val prefs = UiPrefs(application)
    private val updatePrefs = UpdatePrefs(application)

    private val initialThemeMode = prefs.themeMode
    private val initialThemePalette = prefs.themePalette

    private val _uiState = MutableStateFlow(
        MainUiState(
            // Lightweight SharedPreferences mirror avoids blocking frame 1 on SettingsStore JSON I/O.
            themeMode = initialThemeMode,
            themePalette = initialThemePalette,
            batteryHintDismissed = prefs.batteryHintDismissed,
            dnsHintDismissed = prefs.dnsHintDismissed,
            homeCardLayout = prefs.homeCardLayout,
        ),
    )
    val uiState: StateFlow<MainUiState> = _uiState.asStateFlow()

    private val _navState = MutableStateFlow(NavUiState())
    val navState: StateFlow<NavUiState> = _navState.asStateFlow()

    private val _themeState = MutableStateFlow(ThemeUiState(initialThemeMode, initialThemePalette))
    val themeState: StateFlow<ThemeUiState> = _themeState.asStateFlow()

    val scriptingHost: AppConcordScriptingHost =
        (application as? ConcordSurgeApplication)?.scriptingHost
            ?: AppConcordScriptingHost(application).also { ScriptingHostRegistry.register(it) }

    val updateManager = AppUpdateManager(
        context = application,
        proxyProvider = {
            _uiState.value.status.internalProxyPort.takeIf { it in 1..65535 }?.let { port ->
                java.net.Proxy(java.net.Proxy.Type.HTTP, java.net.InetSocketAddress("127.0.0.1", port))
            }
        },
    )

    // Whatever ticks by itself has a flow of its own, collected by the card that shows it.
    val traffic: StateFlow<TrafficSnapshot> = repository.traffic

    private val _trafficHistory = MutableStateFlow(List(TRAFFIC_HISTORY_POINTS) { TrafficSample() })
    val trafficHistory: StateFlow<List<TrafficSample>> = _trafficHistory.asStateFlow()

    private val _memory = MutableStateFlow(MemoryUsage())
    val memory: StateFlow<MemoryUsage> = _memory.asStateFlow()

    val counts: StateFlow<ActivityCounts> = repository.counts

    private val _policyStats = MutableStateFlow(PolicyStatsSnapshot())
    val policyStats: StateFlow<PolicyStatsSnapshot> = _policyStats.asStateFlow()

    private val _rttHistory = MutableStateFlow<Map<String, List<Int>>>(emptyMap())
    val rttHistory: StateFlow<Map<String, List<Int>>> = _rttHistory.asStateFlow()

    private var refreshJob: Job? = null
    private var updateCheckJob: Job? = null
    private var updateDownloadJob: Job? = null
    private val requestSearchController = DebouncedSearchController(viewModelScope, ObservabilityRefreshPolicy.SEARCH_DEBOUNCE_MS)
    private val dnsSearchController = DebouncedSearchController(viewModelScope, ObservabilityRefreshPolicy.SEARCH_DEBOUNCE_MS)
    private val mitmSearchController = DebouncedSearchController(viewModelScope, ObservabilityRefreshPolicy.SEARCH_DEBOUNCE_MS)
    private var pendingInstallAfterPerm: String? = null
    private var lastRequestsRefreshMs = 0L
    private var lastDnsRefreshMs = 0L
    private var lastPolicyStatsRefreshMs = 0L
    private var pausedLastRevision = 0L
    private var pausedBaseRecentCount = 0
    private var themeMutatedByUser = false
    private var updateConfigSavedByUser = false

    private val uiVisible = MutableStateFlow(false)

    private inline fun updateNavUi(transform: (MainUiState) -> MainUiState): MainUiState =
        _uiState.updateAndGet(transform).also(::syncFocusedStates)

    private fun syncFocusedStates(next: MainUiState) {
        val curNav = _navState.value
        if (curNav.selectedTab != next.selectedTab ||
            curNav.overlay != next.overlay ||
            curNav.ipcConnected != next.ipcConnected
        ) {
            _navState.value = NavUiState(
                selectedTab = next.selectedTab,
                overlay = next.overlay,
                ipcConnected = next.ipcConnected,
            )
        }
        val curTheme = _themeState.value
        if (curTheme.mode != next.themeMode || curTheme.palette != next.themePalette) {
            _themeState.value = ThemeUiState(mode = next.themeMode, palette = next.themePalette)
        }
    }

    init {
        repository.bind()

        viewModelScope.launch {
            repository.connected.collect { connected ->
                // A test that was running when the connection broke never reports its end.
                updateNavUi {
                    it.copy(ipcConnected = connected, activeDelayRunId = null, testingProxies = emptySet())
                }
                if (connected) startRefresh()
            }
        }

        viewModelScope.launch {
            repository.status.collect { status ->
                _uiState.update {
                    val sameWarnings = status.warnings == it.status.warnings && status.warningTotal == it.status.warningTotal
                    it.copy(status = status, allWarnings = it.allWarnings.takeIf { sameWarnings })
                }
                syncScriptingHost()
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
                syncScriptingHost()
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
                if (delaysCopy.isNotEmpty()) {
                    _rttHistory.update { appendRttSamples(it, delaysCopy) }
                }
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

        // Request updates only refresh Requests / RequestDetail (never DNS), and pause while backgrounded.
        viewModelScope.launch {
            repository.requestsRevision.drop(1).collect { rev ->
                val cur = _uiState.value
                when (
                    val action = ObservabilityRefreshPolicy.decideRequestsTick(
                        uiVisible = uiVisible.value,
                        overlay = cur.overlay,
                        requestsPaused = cur.requestsPaused,
                    )
                ) {
                    ObservabilityRefreshAction.None -> return@collect
                    ObservabilityRefreshAction.IncrementPausedRequests -> {
                        val prevRev = pausedLastRevision
                        pausedLastRevision = rev
                        val currentRecent = counts.value.requests
                        _uiState.update { state ->
                            state.copy(
                                pausedNewRequests = ObservabilityRefreshPolicy.computePausedNewRequests(
                                    currentPausedCount = state.pausedNewRequests,
                                    previousRevision = prevRev,
                                    currentRevision = rev,
                                    baseRecentCount = pausedBaseRecentCount,
                                    currentRecentCount = currentRecent,
                                ),
                            )
                        }
                        return@collect
                    }
                    ObservabilityRefreshAction.RefreshRequests,
                    is ObservabilityRefreshAction.RefreshRequestDetail,
                    -> {
                        val now = SystemClock.elapsedRealtime()
                        val waitMs = ObservabilityRefreshPolicy.ACTIVE_OVERLAY_INTERVAL_MS - (now - lastRequestsRefreshMs)
                        if (waitMs > 0L) delay(waitMs)
                        if (!uiVisible.value) return@collect
                        lastRequestsRefreshMs = SystemClock.elapsedRealtime()
                        when (val latestOverlay = _uiState.value.overlay) {
                            OverlayScreen.Requests -> if (!_uiState.value.requestsPaused) refreshRequests()
                            is OverlayScreen.RequestDetail -> refreshRequestDetail(latestOverlay.requestId, reloadExchanges = false)
                            else -> Unit
                        }
                    }
                    else -> Unit
                }
            }
        }

        // DNS updates only refresh DnsManager (never Requests), and pause while backgrounded.
        viewModelScope.launch {
            repository.dnsRevision.drop(1).collect {
                val cur = _uiState.value
                if (
                    ObservabilityRefreshPolicy.decideDnsTick(
                        uiVisible = uiVisible.value,
                        overlay = cur.overlay,
                    ) != ObservabilityRefreshAction.RefreshDns
                ) {
                    return@collect
                }
                val now = SystemClock.elapsedRealtime()
                val waitMs = ObservabilityRefreshPolicy.ACTIVE_OVERLAY_INTERVAL_MS - (now - lastDnsRefreshMs)
                if (waitMs > 0L) delay(waitMs)
                if (!uiVisible.value) return@collect
                lastDnsRefreshMs = SystemClock.elapsedRealtime()
                if (_uiState.value.overlay == OverlayScreen.DnsManager) refreshDns()
            }
        }

        // Policy stats use lightweight summary on tabs/proxy config and full details only on PolicyStats.
        viewModelScope.launch {
            repository.statsRevision.drop(1).collect {
                val cur = _navState.value
                val action = ObservabilityRefreshPolicy.decideStatsTick(
                    uiVisible = uiVisible.value,
                    overlay = cur.overlay,
                    selectedTab = cur.selectedTab,
                ) as? ObservabilityRefreshAction.RefreshPolicyStats ?: return@collect

                val now = SystemClock.elapsedRealtime()
                val waitMs = action.minIntervalMs - (now - lastPolicyStatsRefreshMs)
                if (waitMs > 0L) delay(waitMs)
                if (!uiVisible.value) return@collect
                lastPolicyStatsRefreshMs = SystemClock.elapsedRealtime()

                val latest = _navState.value
                val latestAction = ObservabilityRefreshPolicy.decideStatsTick(
                    uiVisible = uiVisible.value,
                    overlay = latest.overlay,
                    selectedTab = latest.selectedTab,
                ) as? ObservabilityRefreshAction.RefreshPolicyStats ?: return@collect
                refreshPolicyStats(detailed = latestAction.detailed)
            }
        }

        // Keep 60-second storm rate counters decaying smoothly while PolicyStats is open.
        viewModelScope.launch {
            combine(uiVisible, navState) { visible, nav ->
                visible && nav.ipcConnected && nav.overlay is OverlayScreen.PolicyStats
            }.distinctUntilChanged().collectLatest { showing ->
                while (showing) {
                    val now = SystemClock.elapsedRealtime()
                    if (ObservabilityRefreshPolicy.shouldRunPolicyStatsDecayPoll(now, lastPolicyStatsRefreshMs)) {
                        lastPolicyStatsRefreshMs = now
                        refreshPolicyStats(detailed = true)
                    }
                    delay(ObservabilityRefreshPolicy.POLICY_STATS_DECAY_POLL_MS)
                }
            }
        }

        // Poll Tailscale status while Tailscale or ControllerSettings page is on screen so login URL & IP update live.
        viewModelScope.launch {
            combine(uiVisible, navState) { visible, nav ->
                visible && nav.ipcConnected &&
                    (nav.overlay is OverlayScreen.Tailscale || nav.overlay is OverlayScreen.ControllerSettings)
            }.distinctUntilChanged().collectLatest { showing ->
                while (showing) {
                    val ov = _navState.value.overlay
                    if (ov is OverlayScreen.Tailscale) {
                        refreshTailscale()
                    } else if (ov is OverlayScreen.ControllerSettings) {
                        refreshControllerState()
                    }
                    delay(2_000L)
                }
            }
        }

        // Sampling PSS is not free, so it only runs while the dashboard is on screen.
        viewModelScope.launch {
            combine(uiVisible, navState) { visible, nav ->
                visible && nav.overlay == OverlayScreen.None && nav.selectedTab == AppTab.DASHBOARD
            }.distinctUntilChanged().collectLatest { showing ->
                while (showing) {
                    refreshMemory()
                    delay(8_000L)
                }
            }
        }

        viewModelScope.launch {
            combine(uiVisible, navState) { visible, nav ->
                visible && nav.ipcConnected && nav.overlay == OverlayScreen.Logs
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

        // Hydrate UpdateConfig & legacy SettingsStore theme off the main thread, then run silent update check.
        viewModelScope.launch {
            val (loadedUpdateConfig, migratedTheme) = withContext(Dispatchers.IO) {
                val updateCfg = updatePrefs.load()
                val themePair = if (!prefs.hasCachedTheme) {
                    val saved = SettingsStore(SettingsStore.fileIn(application.filesDir)).get()
                    prefs.cacheTheme(saved.themeMode, saved.themePalette)
                    saved.themeMode to saved.themePalette
                } else {
                    null
                }
                updateCfg to themePair
            }
            updateNavUi { cur ->
                val nextMode = if (migratedTheme != null && !themeMutatedByUser) migratedTheme.first else cur.themeMode
                val nextPalette = if (migratedTheme != null && !themeMutatedByUser) migratedTheme.second else cur.themePalette
                cur.copy(
                    themeMode = nextMode,
                    themePalette = nextPalette,
                    appUpdate = if (!updateConfigSavedByUser) {
                        cur.appUpdate.copy(config = loadedUpdateConfig)
                    } else {
                        cur.appUpdate
                    },
                )
            }
            val cfg = _uiState.value.appUpdate.config
            val cooldownMs = 6L * 60 * 60 * 1000
            if (cfg.autoCheckOnLaunch && System.currentTimeMillis() - cfg.lastCheckedMs >= cooldownMs) {
                delay(3_500L)
                checkForAppUpdate(silent = true)
            }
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
            refreshSystemStates()
            // Before the connection stands, the collector above does it.
            if (repository.connected.value) startRefresh()
        } else {
            // Drop off-screen UI caches promptly when backgrounded so the UI process stays lean.
            trimUiCaches(aggressive = false)
        }
    }

    private fun refreshSystemStates() {
        val app = getApplication<Application>()
        val power = app.getSystemService(PowerManager::class.java)
        val unrestricted = power?.isIgnoringBatteryOptimizations(app.packageName) ?: true
        val notifications = NotificationManagerCompat.from(app).areNotificationsEnabled()
        _uiState.update {
            it.copy(
                batteryUnrestricted = unrestricted,
                notificationsEnabled = notifications,
            )
        }
    }

    fun onTrimMemory(level: Int) {
        @Suppress("DEPRECATION")
        val aggressive = level >= android.content.ComponentCallbacks2.TRIM_MEMORY_BACKGROUND ||
            level == android.content.ComponentCallbacks2.TRIM_MEMORY_RUNNING_LOW ||
            level == android.content.ComponentCallbacks2.TRIM_MEMORY_RUNNING_CRITICAL
        if (aggressive || level >= android.content.ComponentCallbacks2.TRIM_MEMORY_UI_HIDDEN) {
            trimUiCaches(aggressive = aggressive)
        }
    }

    fun clearExchangeBodies() {
        _uiState.update { cur ->
            if (cur.exchangeRequestBody == null && cur.exchangeResponseBody == null) {
                cur
            } else {
                cur.copy(exchangeRequestBody = null, exchangeResponseBody = null)
            }
        }
    }

    private fun trimUiCaches(aggressive: Boolean) {
        if (aggressive) {
            appInfoCache.evictAll()
            moduleIconCache.evictAll()
        } else {
            appInfoCache.trimToBytes(AppInfoCache.BACKGROUND_TRIM_BYTES)
            moduleIconCache.trimToBytes(ModuleIconCache.BACKGROUND_TRIM_BYTES)
        }
        _uiState.update { cur ->
            val ov = cur.overlay
            cur.copy(
                allWarnings = null,
                // --- Package B ---
                installedApps = if (ov == OverlayScreen.PerAppProxy || ov is OverlayScreen.RouteTester) cur.installedApps else null,
                requestsPage = if (ov == OverlayScreen.Requests || cur.requestsPaused) cur.requestsPage else RequestPage(),
                dnsPage = if (ov == OverlayScreen.DnsManager) cur.dnsPage else DnsPage(),
                logs = if (ov == OverlayScreen.Logs) cur.logs else emptyList(),
                mitmGlobalExchanges = if (ov == OverlayScreen.MitmManager) cur.mitmGlobalExchanges else emptyList(),
                mitmQueryPage = if (ov == OverlayScreen.MitmManager) cur.mitmQueryPage else MitmQueryPage(),
                detailRequest = if (ov is OverlayScreen.RequestDetail) cur.detailRequest else null,
                detailDns = if (ov is OverlayScreen.RequestDetail) cur.detailDns else emptyList(),
                detailExchanges = if (ov is OverlayScreen.RequestDetail) cur.detailExchanges else emptyList(),
                exchangeDetail = if (ov is OverlayScreen.ExchangeDetail) cur.exchangeDetail else null,
                exchangeRequestBody = null,
                exchangeResponseBody = null,
                providers = if (ov == OverlayScreen.Providers) cur.providers else null,
                pendingSubPreview = if (ov is OverlayScreen.SubscriptionUpdateConfirm) cur.pendingSubPreview else null,
            )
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
        updateNavUi { it.copy(selectedTab = tab, overlay = OverlayScreen.None) }
        if (tab == AppTab.MORE) {
            refreshSystemStates()
        }
        viewModelScope.launch {
            when (tab) {
                // The memory figures are sampled by the loop that runs while this tab is shown.
                AppTab.DASHBOARD -> inParallel(
                    { refreshMitmState(forceTrustCheck = false) },
                    ::refreshPolicyStatsSummary,
                    ::refreshTailscale,
                )
                AppTab.CONFIGURE -> inParallel(
                    ::refreshProfiles,
                    ::refreshSettings,
                    { refreshMitmState(forceTrustCheck = false) },
                    ::refreshMitmModules,
                    ::refreshProviders,
                    ::refreshLanProxyConfig,
                )

                AppTab.REQUESTS, AppTab.DNS -> Unit
                AppTab.PROXIES -> inParallel(::refreshProxies, ::refreshPolicyStatsSummary)
                AppTab.MORE -> inParallel(::refreshSettings, ::refreshControllerState)
            }
        }
    }

    fun openRequests() {
        updateNavUi { it.copy(overlay = OverlayScreen.Requests) }
        viewModelScope.launch {
            if (!_uiState.value.requestsPaused) refreshRequests()
            if (_uiState.value.rulesOverview.availableTargets.isEmpty()) refreshRules()
        }
    }

    fun navigateBack() {
        val current = _uiState.value.overlay
        when (current) {
            OverlayScreen.None -> Unit
            is OverlayScreen.ExchangeDetail -> {
                cancelExchangeDetailJobs()
                updateNavUi {
                    it.copy(
                        overlay = current.returnTo,
                        exchangeDetailId = null,
                        exchangeDetail = null,
                        exchangeDetailLoading = false,
                        exchangeRequestBody = null,
                        exchangeResponseBody = null,
                        exchangeRequestBodyLoading = false,
                        exchangeResponseBodyLoading = false,
                    )
                }
            }

            is OverlayScreen.RequestDetail -> updateNavUi {
                it.copy(overlay = current.returnTo, detailRequest = null)
            }

            is OverlayScreen.NodeEditor -> updateNavUi {
                it.copy(overlay = current.returnTo, nodeSaveError = null)
            }

            is OverlayScreen.GroupEditor -> updateNavUi {
                it.copy(overlay = current.returnTo, groupSaveError = null)
            }

            is OverlayScreen.ControllerSettings -> updateNavUi {
                it.copy(overlay = current.returnTo)
            }

            is OverlayScreen.Tailscale -> updateNavUi {
                it.copy(overlay = current.returnTo)
            }

            is OverlayScreen.PolicyStats -> updateNavUi {
                it.copy(overlay = current.returnTo)
            }

            // --- Package B ---
            is OverlayScreen.RouteTester -> updateNavUi {
                it.copy(overlay = current.returnTo)
            }

            is OverlayScreen.TrafficStats -> updateNavUi {
                it.copy(overlay = current.returnTo)
            }

            is OverlayScreen.AppUpdate -> updateNavUi {
                it.copy(overlay = current.returnTo)
            }

            // --- Package D ---
            is OverlayScreen.BackupRestore -> updateNavUi {
                it.copy(overlay = current.returnTo, backupLastMessage = null)
            }

            is OverlayScreen.YamlEditor -> updateNavUi {
                it.copy(overlay = current.returnTo, editor = null, editorError = null)
            }

            is OverlayScreen.ProfileHistoryDiff -> updateNavUi {
                it.copy(
                    overlay = current.returnTo,
                    profileHistoryDiff = null,
                    profileHistoryDiffLoading = false,
                    profileHistoryRollingBack = false,
                )
            }

            is OverlayScreen.ProfileHistory -> updateNavUi {
                it.copy(
                    overlay = current.returnTo,
                    profileHistoryEntries = emptyList(),
                    profileHistoryLoading = false,
                    profileHistoryError = null,
                    profileHistoryDiff = null,
                    profileHistoryDiffLoading = false,
                    profileHistoryRollingBack = false,
                )
            }

            is OverlayScreen.SubscriptionUpdateConfirm -> {
                updateNavUi {
                    it.copy(
                        overlay = current.returnTo,
                        pendingSubPreview = null,
                        pendingSubLoading = false,
                        pendingSubConfirming = false,
                    )
                }
                viewModelScope.launch { repository.cancelPendingSubscriptionUpdate(current.profileId) }
            }

            is OverlayScreen.ModuleArguments -> updateNavUi {
                it.copy(
                    overlay = current.returnTo,
                    moduleArguments = null,
                    moduleArgumentsLoading = false,
                    moduleArgumentsSaving = false,
                    moduleArgumentsSaveError = null,
                )
            }

            OverlayScreen.Modules -> updateNavUi {
                it.copy(
                    overlay = OverlayScreen.None,
                    moduleArguments = null,
                    moduleArgumentsLoading = false,
                    moduleArgumentsSaving = false,
                    moduleArgumentsSaveError = null,
                    mitmModuleView = null,
                    mitmModuleViewLoading = false,
                    pendingConsentModule = null,
                )
            }

            // --- Package C ---
            is OverlayScreen.RewriteManager -> updateNavUi {
                it.copy(
                    overlay = current.returnTo,
                    mitmRewriteValidation = null,
                    pendingRewriteSeed = null,
                )
            }

            is OverlayScreen.NetworkScripts -> updateNavUi {
                it.copy(
                    overlay = current.returnTo,
                    lastScriptRunOutput = null,
                )
            }

            OverlayScreen.Requests,
            OverlayScreen.MitmManager,
            OverlayScreen.Scripting,
            OverlayScreen.ProxyConfig,
            OverlayScreen.DnsManager,
            OverlayScreen.RulesManager,
            OverlayScreen.ProfilesManager,
            OverlayScreen.Providers,
            OverlayScreen.PerAppProxy,
            OverlayScreen.Logs,
            -> updateNavUi {
                it.copy(overlay = OverlayScreen.None)
            }
        }
    }

    fun openMitmManager() {
        updateNavUi { it.copy(overlay = OverlayScreen.MitmManager) }
        viewModelScope.launch {
            inParallel({ refreshMitmState(forceTrustCheck = true) }, ::refreshMemory, ::refreshMitmAdvancedConfig)
        }
    }

    fun openModulesManager() {
        updateNavUi { it.copy(overlay = OverlayScreen.Modules) }
        viewModelScope.launch {
            inParallel(::refreshMitmModules, ::refreshMitmAdvancedConfig, ::refreshRules)
        }
    }

    fun openScripting() {
        syncScriptingHost()
        updateNavUi { it.copy(overlay = OverlayScreen.Scripting) }
    }

    private fun syncScriptingHost() {
        val current = _uiState.value
        scriptingHost.updateLive(
            status = current.status,
            traffic = repository.traffic.value,
            proxyOverview = current.proxyOverview,
        )
    }

    fun openProxyConfig() {
        updateNavUi { it.copy(overlay = OverlayScreen.ProxyConfig) }
        viewModelScope.launch { inParallel(::refreshProxies, ::refreshPolicyStatsSummary) }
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
            val (displayName, text) = withContext(Dispatchers.IO) {
                val resolver = getApplication<Application>().contentResolver
                val rawDisplayName = resolver.query(uri, arrayOf(OpenableColumns.DISPLAY_NAME), null, null, null)?.use { c ->
                    if (c.moveToFirst()) c.getString(0) else null
                }.orEmpty()
                val cleanedName = MitmModuleHeaderParser.stripModuleExtension(rawDisplayName)
                val body = resolver.openInputStream(uri)?.bufferedReader()?.use { it.readText() }.orEmpty()
                cleanedName to body
            }
            if (text.isBlank()) {
                _uiState.update { it.copy(mitmModulesBusy = false, snackbarMessage = "所选模块文件为空") }
                return@launch
            }
            // Prefer the module's own header title (`#!name` / YAML `name`); fall back to filename only when absent.
            val parsedTitle = MitmModuleHeaderParser.parse(text).title
            val installName = if (parsedTitle.isNotBlank()) "" else displayName
            val res = repository.installMitmModuleText(installName, text)
            inParallel(::refreshMitmModules, ::refreshMitmState)
            _uiState.update { it.copy(mitmModulesBusy = false, snackbarMessage = res.message) }
        }
    }

    fun setMitmModuleEnabled(name: String, enabled: Boolean, consentSha256: String? = null) =
        runModuleAction { repository.setMitmModuleEnabled(name, enabled, consentSha256) }

    fun updateMitmModule(name: String) =
        runModuleAction {
            val previous = _uiState.value.mitmModules.modules.firstOrNull { it.name == name }
            val res = repository.updateMitmModule(name)
            if (previous != null) {
                moduleIconCache.invalidate(previous.iconPath, previous.iconUrl)
            }
            res
        }

    fun deleteMitmModule(name: String) =
        runModuleAction {
            val previous = _uiState.value.mitmModules.modules.firstOrNull { it.name == name }
            val res = repository.deleteMitmModule(name)
            if (previous != null) {
                moduleIconCache.invalidate(previous.iconPath, previous.iconUrl)
            }
            res
        }

    private var moduleArgumentsLoadJob: Job? = null

    fun loadMitmModuleArguments(moduleName: String) {
        val cleanName = moduleName.trim()
        if (cleanName.isEmpty()) return
        moduleArgumentsLoadJob?.cancel()
        _uiState.update {
            it.copy(
                moduleArguments = it.moduleArguments?.takeIf { cur -> cur.moduleName == cleanName },
                moduleArgumentsLoading = true,
                moduleArgumentsSaveError = null,
            )
        }
        moduleArgumentsLoadJob = viewModelScope.launch {
            val loaded = repository.readMitmModuleArguments(cleanName)
            _uiState.update { state ->
                val ov = state.overlay
                if (ov !is OverlayScreen.Modules && (ov !is OverlayScreen.ModuleArguments || ov.moduleName != cleanName)) {
                    return@update state
                }
                state.copy(
                    moduleArguments = loaded,
                    moduleArgumentsLoading = false,
                )
            }
        }
    }

    fun clearMitmModuleArguments() {
        moduleArgumentsLoadJob?.cancel()
        _uiState.update {
            it.copy(
                moduleArguments = null,
                moduleArgumentsLoading = false,
                moduleArgumentsSaveError = null,
            )
        }
    }

    fun openMitmModuleArguments(moduleName: String, moduleTitle: String) {
        val returnTo = _uiState.value.overlay
        val alreadyLoaded = _uiState.value.moduleArguments?.moduleName == moduleName &&
            _uiState.value.moduleArguments?.error == null
        updateNavUi {
            it.copy(
                overlay = OverlayScreen.ModuleArguments(
                    moduleName = moduleName,
                    moduleTitle = moduleTitle,
                    returnTo = returnTo,
                ),
                moduleArgumentsLoading = !alreadyLoaded,
                moduleArgumentsSaving = false,
                moduleArgumentsSaveError = null,
            )
        }
        if (!alreadyLoaded) {
            loadMitmModuleArguments(moduleName)
        }
    }

    fun saveMitmModuleArguments(moduleName: String, arguments: Map<String, String>) {
        viewModelScope.launch {
            _uiState.update { it.copy(moduleArgumentsSaving = true, moduleArgumentsSaveError = null) }
            val res = repository.saveMitmModuleArguments(moduleName, arguments)
            if (res.ok) {
                inParallel(::refreshMitmModules, ::refreshMitmState, ::refreshProfiles)
                updateNavUi { state ->
                    val back = (state.overlay as? OverlayScreen.ModuleArguments)?.returnTo ?: OverlayScreen.Modules
                    state.copy(
                        overlay = back,
                        moduleArguments = null,
                        moduleArgumentsLoading = false,
                        moduleArgumentsSaving = false,
                        moduleArgumentsSaveError = null,
                        snackbarMessage = res.message.ifBlank { "模块参数已保存并生效" },
                    )
                }
            } else {
                _uiState.update {
                    it.copy(
                        moduleArgumentsSaving = false,
                        moduleArgumentsSaveError = res.message.ifBlank { "保存模块参数失败" },
                    )
                }
            }
        }
    }

    private fun activeIconProxies(): List<java.net.Proxy> {
        val st = _uiState.value.status
        val running = st.engine.state == "running" ||
            st.state == VpnRunState.RUNNING ||
            st.localProxy == VpnRunState.RUNNING
        if (!running) return emptyList()
        val out = mutableListOf<java.net.Proxy>()
        st.internalProxyPort.takeIf { it in 1..65535 }?.let { port ->
            out += java.net.Proxy(java.net.Proxy.Type.HTTP, java.net.InetSocketAddress("127.0.0.1", port))
        }
        st.engine.listeners
            .sortedBy {
                when (it.service.lowercase()) {
                    "mixed" -> 0
                    "http" -> 1
                    "socks" -> 2
                    else -> 3
                }
            }
            .mapNotNull(EngineParser::localProxyFromListener)
            .forEach { proxy -> if (proxy !in out) out += proxy }
        return out
    }

    fun openDnsManager() {
        updateNavUi { it.copy(overlay = OverlayScreen.DnsManager, dnsConfigLoading = true, dnsConfigError = null) }
        viewModelScope.launch {
            inParallel(::refreshDns, ::refreshDnsConfig)
            if (_uiState.value.rulesOverview.availableTargets.isEmpty()) refreshRules()
        }
    }

    suspend fun refreshDnsConfig() {
        val cfg = repository.fetchDnsConfig()
        _uiState.update { it.copy(dnsConfig = cfg, dnsConfigLoading = false) }
    }

    suspend fun testDnsUpstream(upstream: String): DnsUpstreamTestState =
        dnsUpstreamTester.test(upstream)

    fun saveDnsConfig(config: DnsConfigState) {
        viewModelScope.launch {
            _uiState.update { it.copy(dnsConfigSaving = true, dnsConfigError = null) }
            val res = repository.saveDnsConfig(config)
            if (res.ok) {
                inParallel(::refreshDnsConfig, ::refreshSettings)
                _uiState.update {
                    it.copy(
                        dnsConfigSaving = false,
                        dnsConfigError = null,
                        snackbarMessage = res.message.ifBlank { "DNS 配置已保存并生效" },
                    )
                }
            } else {
                _uiState.update {
                    it.copy(
                        dnsConfigSaving = false,
                        dnsConfigError = res.message.ifBlank { "保存 DNS 配置失败" },
                    )
                }
            }
        }
    }

    fun openTailscale() {
        val returnTo = _uiState.value.overlay
        updateNavUi { it.copy(overlay = OverlayScreen.Tailscale(returnTo = returnTo)) }
        viewModelScope.launch { refreshTailscale() }
    }

    private suspend fun refreshTailscale() {
        val overview = repository.fetchTailscaleOverview() ?: return
        _uiState.update { it.copy(tailscaleOverview = overview) }
    }

    fun saveTailscaleConfig(config: TailscaleConfig) {
        viewModelScope.launch {
            _uiState.update { it.copy(tailscaleBusy = true) }
            val res = repository.updateTailscaleConfig(config)
            inParallel(::refreshTailscale, ::refreshSettings, ::refreshControllerState, ::refreshRules)
            _uiState.update {
                it.copy(
                    tailscaleBusy = false,
                    snackbarMessage = res.message.ifBlank { if (res.ok) "Tailscale 配置已更新" else "更新 Tailscale 失败" },
                )
            }
        }
    }

    fun tailscaleLogin(onLoginUrlReady: (String) -> Unit = {}) {
        viewModelScope.launch {
            _uiState.update { it.copy(tailscaleLoginLoading = true) }
            val res = repository.tailscaleLogin()
            refreshTailscale()
            _uiState.update {
                it.copy(
                    tailscaleLoginLoading = false,
                    snackbarMessage = res.message,
                )
            }
            val url = res.data?.takeIf { it.isNotBlank() }
                ?: _uiState.value.tailscaleOverview?.status?.loginUrl?.takeIf { it.isNotBlank() }
            if (url != null) onLoginUrlReady(url)
        }
    }

    fun tailscaleLogout() {
        viewModelScope.launch {
            _uiState.update { it.copy(tailscaleBusy = true) }
            val res = repository.tailscaleLogout()
            inParallel(::refreshTailscale, ::refreshControllerState)
            _uiState.update {
                it.copy(
                    tailscaleBusy = false,
                    snackbarMessage = res.message,
                )
            }
        }
    }

    fun pingTailscalePeer(addr: String) {
        val clean = addr.trim()
        if (clean.isEmpty() || clean in _uiState.value.tailscalePingingAddrs) return
        viewModelScope.launch {
            _uiState.update { it.copy(tailscalePingingAddrs = it.tailscalePingingAddrs + clean) }
            val res = repository.tailscalePing(clean)
            _uiState.update {
                it.copy(
                    tailscalePingingAddrs = it.tailscalePingingAddrs - clean,
                    tailscalePingResults = it.tailscalePingResults + (clean to res),
                )
            }
        }
    }

    fun openRulesManager() {
        updateNavUi { it.copy(overlay = OverlayScreen.RulesManager) }
        viewModelScope.launch { refreshRules() }
    }

    fun openProfilesManager() {
        updateNavUi { it.copy(overlay = OverlayScreen.ProfilesManager) }
        viewModelScope.launch { inParallel(::refreshProfiles, ::refreshSettings) }
    }

    /**
     * Opens version history for [profileId]. Can be invoked from `ProfilesScreen` or directly by
     * `profileId` (e.g. notification deep link in Wave 1 Task 4).
     */
    fun openProfileHistory(
        profileId: String,
        profileName: String = "",
        returnTo: OverlayScreen = _uiState.value.overlay,
    ) {
        val cleanId = profileId.trim()
        val resolvedName = profileName.ifBlank {
            _uiState.value.profiles.firstOrNull { it.id == cleanId }?.name.orEmpty()
        }
        updateNavUi {
            it.copy(
                overlay = OverlayScreen.ProfileHistory(
                    profileId = cleanId,
                    profileName = resolvedName,
                    returnTo = returnTo,
                ),
                profileHistoryEntries = emptyList(),
                profileHistoryLoading = true,
                profileHistoryError = null,
                profileHistoryDiff = null,
                profileHistoryDiffLoading = false,
            )
        }
        viewModelScope.launch {
            if (_uiState.value.profiles.isEmpty() && _uiState.value.ipcConnected) {
                refreshProfiles()
            }
            if (_uiState.value.ipcConnected) {
                loadProfileHistory(cleanId)
            }
        }
    }

    private suspend fun loadProfileHistory(profileId: String) {
        val res = repository.listProfileHistory(profileId)
        updateNavUi { state ->
            val current = state.overlay as? OverlayScreen.ProfileHistory
            if (current == null || current.profileId != profileId) return@updateNavUi state
            val resolvedName = current.profileName.ifBlank {
                state.profiles.firstOrNull { it.id == res.profileId || it.id == profileId }?.name.orEmpty()
            }
            state.copy(
                overlay = if (resolvedName != current.profileName) current.copy(profileName = resolvedName) else current,
                profileHistoryEntries = res.entries,
                profileHistoryLoading = false,
                profileHistoryError = res.error,
            )
        }
    }

    fun openProfileHistoryDiff(profileId: String, profileName: String, versionId: String) {
        val returnTo = _uiState.value.overlay
        updateNavUi {
            it.copy(
                overlay = OverlayScreen.ProfileHistoryDiff(
                    profileId = profileId,
                    profileName = profileName,
                    versionId = versionId,
                    returnTo = returnTo,
                ),
                profileHistoryDiff = null,
                profileHistoryDiffLoading = true,
                profileHistoryRollingBack = false,
            )
        }
        viewModelScope.launch {
            if (_uiState.value.ipcConnected) {
                loadProfileHistoryDiff(profileId, versionId)
            }
        }
    }

    private suspend fun loadProfileHistoryDiff(profileId: String, versionId: String) {
        val diff = repository.getProfileHistoryDiff(profileId, versionId)
        _uiState.update { state ->
            val current = state.overlay as? OverlayScreen.ProfileHistoryDiff
            if (current == null || current.profileId != profileId || current.versionId != versionId) {
                return@update state
            }
            state.copy(
                profileHistoryDiff = diff,
                profileHistoryDiffLoading = false,
            )
        }
    }

    fun rollbackProfileHistory(profileId: String, versionId: String) {
        viewModelScope.launch {
            _uiState.update { it.copy(profileHistoryRollingBack = true) }
            val res = repository.rollbackProfileHistory(profileId, versionId)
            if (res.ok) {
                refreshAfterProfileChange()
                val backOverlay = (_uiState.value.overlay as? OverlayScreen.ProfileHistoryDiff)?.returnTo
                updateNavUi { state ->
                    state.copy(
                        overlay = backOverlay ?: state.overlay,
                        profileHistoryDiff = null,
                        profileHistoryDiffLoading = false,
                        profileHistoryRollingBack = false,
                        profileHistoryLoading = backOverlay is OverlayScreen.ProfileHistory,
                        snackbarMessage = res.message.ifBlank { "已恢复到所选历史版本" },
                    )
                }
                if (backOverlay is OverlayScreen.ProfileHistory) {
                    loadProfileHistory(backOverlay.profileId)
                }
            } else {
                _uiState.update {
                    it.copy(
                        profileHistoryRollingBack = false,
                        snackbarMessage = res.message.ifBlank { "恢复历史版本失败" },
                    )
                }
            }
        }
    }

    fun openProviders() {
        updateNavUi { it.copy(overlay = OverlayScreen.Providers, providers = null) }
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

    fun openControllerSettings() {
        val returnTo = _uiState.value.overlay
        updateNavUi { it.copy(overlay = OverlayScreen.ControllerSettings(returnTo = returnTo)) }
        viewModelScope.launch { refreshControllerState() }
    }

    fun openAppUpdate() {
        val returnTo = _uiState.value.overlay
        updateNavUi {
            it.copy(
                overlay = OverlayScreen.AppUpdate(returnTo = returnTo),
                appUpdate = it.appUpdate.copy(
                    needsInstallPermission = it.appUpdate.needsInstallPermission && !updateManager.canInstallPackages(),
                ),
            )
        }
        if (_uiState.value.appUpdate.checkState is UpdateCheckState.Idle) {
            checkForAppUpdate(silent = false)
        }
    }

    fun saveUpdateConfig(config: UpdateConfig) {
        updateConfigSavedByUser = true
        val saved = updatePrefs.save(config)
        _uiState.update {
            it.copy(
                appUpdate = it.appUpdate.copy(
                    config = saved,
                    checkState = UpdateCheckState.Idle,
                    downloadState = UpdateDownloadState.Idle,
                ),
            )
        }
        showToast("更新源配置已保存")
    }

    fun checkForAppUpdate(silent: Boolean = false) {
        if (updateCheckJob?.isActive == true) return
        val config = _uiState.value.appUpdate.config
        if (!silent) {
            _uiState.update {
                it.copy(appUpdate = it.appUpdate.copy(checkState = UpdateCheckState.Checking))
            }
        }
        updateCheckJob = viewModelScope.launch {
            val now = System.currentTimeMillis()
            runCatching { updateManager.checkForUpdate(config) }
                .onSuccess { res ->
                    updatePrefs.recordChecked(now)
                    val updatedConfig = config.copy(lastCheckedMs = now)
                    val nextCheck = when (res) {
                        is AppUpdateManager.CheckResult.UpdateAvailable ->
                            UpdateCheckState.UpdateAvailable(res.release, now)
                        is AppUpdateManager.CheckResult.UpToDate ->
                            UpdateCheckState.UpToDate(now, res.latest)
                    }
                    _uiState.update {
                        it.copy(
                            appUpdate = it.appUpdate.copy(
                                config = updatedConfig,
                                checkState = nextCheck,
                            ),
                        )
                    }
                }
                .onFailure { err ->
                    if (!silent) {
                        _uiState.update {
                            it.copy(
                                appUpdate = it.appUpdate.copy(
                                    checkState = UpdateCheckState.Error(
                                        message = err.message?.takeIf { m -> m.isNotBlank() } ?: "检查更新失败",
                                        checkedAtMs = now,
                                    ),
                                ),
                            )
                        }
                    }
                }
        }
    }

    fun downloadAppUpdate(release: UpdateReleaseInfo) {
        if (updateDownloadJob?.isActive == true) return
        val config = _uiState.value.appUpdate.config
        _uiState.update {
            it.copy(
                appUpdate = it.appUpdate.copy(
                    downloadState = UpdateDownloadState.Downloading(release, 0L, release.apkSizeBytes),
                    needsInstallPermission = false,
                ),
            )
        }
        updateDownloadJob = viewModelScope.launch {
            runCatching {
                updateManager.downloadAndVerify(
                    release = release,
                    config = config,
                    onProgress = { read, total ->
                        _uiState.update {
                            it.copy(
                                appUpdate = it.appUpdate.copy(
                                    downloadState = UpdateDownloadState.Downloading(release, read, total),
                                ),
                            )
                        }
                    },
                    onVerifying = {
                        _uiState.update {
                            it.copy(
                                appUpdate = it.appUpdate.copy(
                                    downloadState = UpdateDownloadState.Verifying(release),
                                ),
                            )
                        }
                    },
                )
            }.onSuccess { ready ->
                _uiState.update {
                    it.copy(appUpdate = it.appUpdate.copy(downloadState = ready))
                }
                installReadyApk(ready.filePath)
            }.onFailure { err ->
                if (err is kotlinx.coroutines.CancellationException) {
                    _uiState.update {
                        it.copy(appUpdate = it.appUpdate.copy(downloadState = UpdateDownloadState.Idle))
                    }
                    showToast("已取消下载")
                } else {
                    _uiState.update {
                        it.copy(
                            appUpdate = it.appUpdate.copy(
                                downloadState = UpdateDownloadState.Error(
                                    err.message?.takeIf { m -> m.isNotBlank() } ?: "下载或校验失败",
                                ),
                            ),
                        )
                    }
                }
            }
        }
    }

    fun cancelAppUpdateDownload() {
        updateDownloadJob?.cancel()
        updateDownloadJob = null
    }

    fun installReadyApk(filePath: String) {
        when (val res = updateManager.launchInstaller(filePath)) {
            AppUpdateManager.InstallLaunchResult.Launched -> {
                pendingInstallAfterPerm = null
                _uiState.update { it.copy(appUpdate = it.appUpdate.copy(needsInstallPermission = false)) }
            }
            AppUpdateManager.InstallLaunchResult.PermissionRequired -> {
                pendingInstallAfterPerm = filePath
                _uiState.update { it.copy(appUpdate = it.appUpdate.copy(needsInstallPermission = true)) }
                showToast("请先开启「允许安装未知应用」权限")
            }
            is AppUpdateManager.InstallLaunchResult.Failed -> {
                showToast(res.message)
            }
        }
    }

    fun refreshInstallPermissionState() {
        val granted = updateManager.canInstallPackages()
        if (granted && _uiState.value.appUpdate.needsInstallPermission) {
            _uiState.update { it.copy(appUpdate = it.appUpdate.copy(needsInstallPermission = false)) }
            pendingInstallAfterPerm?.let { path ->
                pendingInstallAfterPerm = null
                installReadyApk(path)
            }
        }
    }

    fun openPolicyStats() {
        val returnTo = _uiState.value.overlay
        updateNavUi { it.copy(overlay = OverlayScreen.PolicyStats(returnTo = returnTo)) }
        viewModelScope.launch {
            inParallel({ refreshPolicyStats(detailed = true) }, ::refreshRules)
        }
    }

    fun openRequestsFiltered(query: String, filterMode: RequestFilterMode) {
        requestSearchController.cancel()
        updateNavUi {
            it.copy(
                overlay = OverlayScreen.Requests,
                requestQuery = query,
                requestFilterMode = filterMode,
                requestsPaused = false,
                pausedNewRequests = 0,
            )
        }
        viewModelScope.launch { refreshRequests() }
    }

    fun resetPolicyStats() {
        viewModelScope.launch {
            repository.resetPolicyStats()
            refreshPolicyStats(detailed = ObservabilityRefreshPolicy.needsDetailedPolicyStats(_uiState.value.overlay))
            showToast("策略使用统计已重置")
        }
    }

    private suspend fun refreshPolicyStatsSummary() {
        refreshPolicyStats(detailed = false)
    }

    private suspend fun refreshPolicyStats(detailed: Boolean = true) {
        val snap = repository.fetchPolicyStats(includeDetails = detailed) ?: return
        if (!detailed && snap.storms.isNotEmpty()) {
            refreshStormMatcherRules()
        }
        _policyStats.value = snap
    }

    private suspend fun refreshStormMatcherRules() {
        val rules = repository.fetchStormMatcherRules()
        _uiState.update { it.copy(stormMatcherRules = rules) }
    }

    fun updateControllerConfig(
        enabled: Boolean? = null,
        bindAddress: String? = null,
        port: Int? = null,
        keepAliveInBackground: Boolean? = null,
        accessMode: ControllerAccessMode? = null,
        redactSecrets: Boolean? = null,
        requestExportEnabled: Boolean? = null,
    ) {
        viewModelScope.launch {
            _uiState.update { it.copy(controllerBusy = true) }
            val res = repository.updateControllerConfig(
                enabled = enabled,
                bindAddress = bindAddress,
                port = port,
                keepAliveInBackground = keepAliveInBackground,
                accessMode = accessMode,
                redactSecrets = redactSecrets,
                requestExportEnabled = requestExportEnabled,
            )
            res.onSuccess { st ->
                _uiState.update { it.copy(controllerState = st) }
            }.onFailure { err ->
                _uiState.update { it.copy(snackbarMessage = err.message ?: "更新控制器配置失败") }
            }
            // Wait briefly for ControllerService foreground start & socket bind to report live state.
            delay(180L)
            refreshControllerState()
            _uiState.update { it.copy(controllerBusy = false) }
        }
    }

    fun setControllerRequestExportEnabled(enabled: Boolean) {
        updateControllerConfig(requestExportEnabled = enabled)
    }

    fun regenerateControllerToken() {
        viewModelScope.launch {
            _uiState.update { it.copy(controllerBusy = true) }
            val res = repository.regenerateControllerToken()
            res.onSuccess { st ->
                _uiState.update { it.copy(controllerState = st, snackbarMessage = "已重新生成访问令牌") }
            }.onFailure { err ->
                _uiState.update { it.copy(snackbarMessage = err.message ?: "重新生成令牌失败") }
            }
            _uiState.update { it.copy(controllerBusy = false) }
        }
    }

    private suspend fun refreshControllerState() {
        val loaded = repository.fetchControllerState() ?: return
        _uiState.update { it.copy(controllerState = loaded) }
    }

    fun openLogs() {
        updateNavUi { it.copy(overlay = OverlayScreen.Logs) }
    }

    fun openPerAppProxy() {
        updateNavUi { it.copy(overlay = OverlayScreen.PerAppProxy) }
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

    fun setIpv6Mode(mode: Ipv6Mode) = changeSetting { repository.setIpv6Mode(mode) }

    fun setRejectDropMode(mode: RejectDropMode) = changeSetting { repository.setRejectDropMode(mode) }

    fun setQuicBlockMode(mode: QuicBlockMode) = changeSetting { repository.setQuicBlockMode(mode) }

    fun setSmartUrlTest(enabled: Boolean) {
        viewModelScope.launch {
            _uiState.update { it.copy(settingsBusy = true) }
            val res = repository.setSmartUrlTest(enabled)
            inParallel(::refreshSettings, ::refreshProxies)
            _uiState.update { it.copy(settingsBusy = false, snackbarMessage = res.message) }
        }
    }

    fun setThemeMode(mode: ThemeMode) {
        // At once: waiting for `:core` would make the switch feel stuck.
        themeMutatedByUser = true
        prefs.themeMode = mode
        updateNavUi { it.copy(themeMode = mode) }
        viewModelScope.launch {
            val res = repository.setThemeMode(mode)
            if (!res.ok) showToast(res.message.ifBlank { "外观设置没有保存" })
            refreshSettings()
        }
    }

    fun setThemePalette(palette: ThemePalette) {
        // At once: waiting for `:core` would make the picker feel stuck.
        themeMutatedByUser = true
        prefs.themePalette = palette
        updateNavUi { it.copy(themePalette = palette) }
        viewModelScope.launch {
            val res = repository.setThemePalette(palette)
            if (!res.ok) showToast(res.message.ifBlank { "配色设置没有保存" })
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
        if (loaded.loadError != null) {
            // Never overwrite UI settings or trigger WorkManager schedule sync with fallback defaults.
            return
        }
        prefs.cacheTheme(loaded.settings.themeMode, loaded.settings.themePalette)
        updateNavUi {
            it.copy(
                settings = loaded,
                themeMode = loaded.settings.themeMode,
                themePalette = loaded.settings.themePalette,
            )
        }
        syncSubscriptionScheduleIfReady()
    }

    fun openNodeEditor(originalName: String?, initialYamlMode: Boolean = false) {
        val returnTo = _uiState.value.overlay
        updateNavUi {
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

    fun openGroupEditor(originalName: String?) {
        val returnTo = _uiState.value.overlay
        updateNavUi {
            it.copy(
                overlay = OverlayScreen.GroupEditor(originalName, returnTo = returnTo),
                groupEditLoading = true,
                groupSaveError = null,
                groupEditData = ProxyGroupEditData(),
            )
        }
        viewModelScope.launch {
            val data = repository.getProxyGroupEditData(originalName)
            _uiState.update {
                it.copy(
                    groupEditData = data,
                    groupEditLoading = false,
                )
            }
        }
    }

    fun saveProxyGroup(originalName: String?, draft: ProxyGroupDraft) {
        viewModelScope.launch {
            _uiState.update { it.copy(groupSaving = true, groupSaveError = null) }
            val res = repository.upsertProxyGroup(originalName, draft)
            if (res.ok) {
                inParallel(::refreshProxies, ::refreshProfiles, ::refreshRules)
                updateNavUi { state ->
                    val back = (state.overlay as? OverlayScreen.GroupEditor)?.returnTo ?: OverlayScreen.None
                    state.copy(
                        groupSaving = false,
                        overlay = back,
                        snackbarMessage = res.message,
                    )
                }
            } else {
                _uiState.update {
                    it.copy(groupSaving = false, groupSaveError = res.message)
                }
            }
        }
    }

    fun deleteProxyGroup(groupName: String) {
        viewModelScope.launch {
            _uiState.update { it.copy(groupSaving = true, groupSaveError = null) }
            val res = repository.deleteProxyGroup(groupName)
            if (res.ok) {
                inParallel(::refreshProxies, ::refreshProfiles, ::refreshRules)
                updateNavUi { state ->
                    val back = (state.overlay as? OverlayScreen.GroupEditor)?.returnTo ?: OverlayScreen.None
                    state.copy(
                        groupSaving = false,
                        overlay = back,
                        snackbarMessage = res.message,
                    )
                }
            } else {
                _uiState.update {
                    it.copy(groupSaving = false, groupSaveError = res.message)
                }
            }
        }
    }

    fun openRequestDetail(record: RequestRecord) {
        updateNavUi {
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

    private var exchangeDetailJob: Job? = null
    private var exchangeRequestBodyJob: Job? = null
    private var exchangeResponseBodyJob: Job? = null

    private fun cancelExchangeDetailJobs() {
        exchangeDetailJob?.cancel()
        exchangeDetailJob = null
        exchangeRequestBodyJob?.cancel()
        exchangeRequestBodyJob = null
        exchangeResponseBodyJob?.cancel()
        exchangeResponseBodyJob = null
    }

    fun openExchangeDetail(exchangeId: Long) {
        cancelExchangeDetailJobs()
        val returnTo = _uiState.value.overlay
        updateNavUi {
            it.copy(
                overlay = OverlayScreen.ExchangeDetail(exchangeId, returnTo),
                exchangeDetailId = exchangeId,
                exchangeDetail = null,
                exchangeDetailLoading = true,
                exchangeRequestBody = null,
                exchangeResponseBody = null,
                exchangeRequestBodyLoading = false,
                exchangeResponseBodyLoading = false,
            )
        }
        exchangeDetailJob = viewModelScope.launch {
            val res = repository.fetchMitmExchangeDetail(exchangeId)
            _uiState.update { state ->
                if (state.exchangeDetailId != exchangeId) return@update state
                val fetched = res.getOrNull()?.takeIf { it.summary.id == exchangeId }
                state.copy(
                    exchangeDetail = fetched,
                    exchangeDetailLoading = false,
                    snackbarMessage = res.exceptionOrNull()?.message ?: state.snackbarMessage,
                )
            }
        }
    }

    fun loadExchangeBody(exchangeId: Long, response: Boolean) {
        if (_uiState.value.exchangeDetailId != exchangeId) return
        val job = viewModelScope.launch {
            _uiState.update { state ->
                if (state.exchangeDetailId != exchangeId) return@update state
                if (response) {
                    state.copy(exchangeResponseBodyLoading = true)
                } else {
                    state.copy(exchangeRequestBodyLoading = true)
                }
            }
            val res = repository.fetchMitmBody(exchangeId, response)
            _uiState.update { state ->
                if (state.exchangeDetailId != exchangeId) return@update state
                val payload = res.getOrNull()
                state.copy(
                    exchangeRequestBodyLoading = if (!response) false else state.exchangeRequestBodyLoading,
                    exchangeResponseBodyLoading = if (response) false else state.exchangeResponseBodyLoading,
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
        if (response) {
            exchangeResponseBodyJob?.cancel()
            exchangeResponseBodyJob = job
        } else {
            exchangeRequestBodyJob?.cancel()
            exchangeRequestBodyJob = job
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
            _rttHistory.update { appendRttSamples(it, mapOf(proxyName to delayVal)) }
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
                updateNavUi { state ->
                    val back = (state.overlay as? OverlayScreen.NodeEditor)?.returnTo ?: OverlayScreen.None
                    state.copy(
                        nodeSaving = false,
                        overlay = back,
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
                updateNavUi { state ->
                    val back = (state.overlay as? OverlayScreen.NodeEditor)?.returnTo ?: OverlayScreen.None
                    state.copy(
                        nodeSaving = false,
                        overlay = back,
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

    fun copyNodeConfigLine(nodeName: String, onLoaded: (String) -> Unit) {
        viewModelScope.launch {
            repository.fetchProxyConfigLine(nodeName)
                .onSuccess(onLoaded)
                .onFailure { err ->
                    _uiState.update { it.copy(snackbarMessage = err.message ?: "无法读取节点配置行") }
                }
        }
    }

    fun refreshPolicyStatsNow() {
        viewModelScope.launch {
            refreshPolicyStats(detailed = ObservabilityRefreshPolicy.needsDetailedPolicyStats(_uiState.value.overlay))
        }
    }

    suspend fun lookupDnsForDiagnostics(host: String) = repository.lookupDns(host)

    suspend fun probeOutboundIpForDiagnostics(proxyName: String) = repository.probeOutboundIp(proxyName)

    suspend fun probeHttpForDiagnostics(proxyName: String, url: String) =
        repository.probeHttpThroughProxy(proxyName, url)

    // --- Package B ---
    suspend fun probeServicesForDiagnostics(proxyName: String) =
        repository.probeServicesThroughProxy(proxyName)

    suspend fun probeServices(
        proxyName: String,
        names: List<String> = emptyList(),
        timeoutMs: Int = 8_000,
    ): Result<ServiceProbeResult> = repository.probeServices(proxyName, names, timeoutMs)

    suspend fun matchRule(
        host: String,
        port: Int = 443,
        network: String = "tcp",
        process: String? = null,
        resolve: Boolean = true,
        explain: Boolean = true,
    ): Result<RuleMatchResult> = repository.matchRule(host, port, network, process, resolve, explain)

    fun resetNetwork() {
        viewModelScope.launch {
            val res = repository.resetNetwork()
            val msg = if (res.ok) "已重置网络与连接池" else res.errorMessage ?: "重置网络失败"
            showToast(msg)
        }
    }

    fun openRouteTester() {
        val returnTo = _uiState.value.overlay
        updateNavUi { it.copy(overlay = OverlayScreen.RouteTester(returnTo = returnTo)) }
        viewModelScope.launch {
            if (_uiState.value.rulesOverview.availableTargets.isEmpty()) refreshRules()
            if (_uiState.value.installedApps == null) {
                val apps = appInfoCache.listInstalled()
                _uiState.update { it.copy(installedApps = apps) }
            }
        }
    }

    suspend fun matchRouteForTester(request: RouteMatchRequest) = repository.matchRoute(request)

    suspend fun traceDnsForTester(name: String, qtype: String = "ALL") = repository.traceDnsLookup(name, qtype)

    private var usageStatsJob: Job? = null
    private var usageStatsRequestSeq: Long = 0L

    fun openTrafficStats() {
        val returnTo = _uiState.value.overlay
        updateNavUi { it.copy(overlay = OverlayScreen.TrafficStats(returnTo = returnTo)) }
        refreshUsageStats()
    }

    fun selectUsageRange(range: UsageRange) {
        _uiState.update { it.copy(usageRange = range) }
        refreshUsageStats(range)
    }

    fun refreshUsageStats(range: UsageRange = _uiState.value.usageRange) {
        usageStatsJob?.cancel()
        val seq = ++usageStatsRequestSeq
        _uiState.update { it.copy(usageLoading = true) }
        usageStatsJob = viewModelScope.launch {
            val report = repository.fetchUsageStats(range.days)
            if (seq != usageStatsRequestSeq) return@launch
            _uiState.update { cur ->
                if (seq != usageStatsRequestSeq) return@update cur
                cur.copy(usageReport = report, usageLoading = false)
            }
        }
    }

    fun clearUsageStats() {
        usageStatsJob?.cancel()
        val seq = ++usageStatsRequestSeq
        _uiState.update { it.copy(usageLoading = true) }
        usageStatsJob = viewModelScope.launch {
            val res = repository.clearUsageStats()
            val activeRange = _uiState.value.usageRange
            val report = repository.fetchUsageStats(activeRange.days)
            if (seq != usageStatsRequestSeq) return@launch
            _uiState.update { cur ->
                if (seq != usageStatsRequestSeq) return@update cur
                cur.copy(
                    usageReport = report,
                    usageLoading = false,
                    snackbarMessage = res.message,
                )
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
                runCatching { SharedJson.codec.parseToJsonElement(it) }.getOrNull()
            }
            val arrJson = JsonArray(elements).toString()
            val res = repository.importDecodedNodes(arrJson, targetGroups)
            if (res.ok) {
                refreshProxies()
                refreshProfiles()
                val closeNewNodeEditor = _uiState.value.overlay.let {
                    it is OverlayScreen.NodeEditor && it.originalName == null
                }
                _uiState.update {
                    it.copy(
                        linkImportOpen = false,
                        decodeLinksResult = null,
                        snackbarMessage = res.message,
                    )
                }
                if (closeNewNodeEditor) navigateBack()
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
            if (!res.ok && res.data == SUBSCRIPTION_NEEDS_CONFIRMATION) {
                val returnTo = _uiState.value.overlay
                updateNavUi {
                    it.copy(
                        profilesBusy = false,
                        overlay = OverlayScreen.SubscriptionUpdateConfirm(
                            profileId = profileId,
                            returnTo = returnTo,
                        ),
                        pendingSubPreview = null,
                        pendingSubLoading = true,
                        pendingSubConfirming = false,
                    )
                }
                val preview = repository.getPendingSubscriptionUpdatePreview(profileId)
                _uiState.update { state ->
                    val ov = state.overlay
                    if (ov !is OverlayScreen.SubscriptionUpdateConfirm || ov.profileId != profileId) {
                        return@update state
                    }
                    state.copy(
                        pendingSubPreview = preview,
                        pendingSubLoading = false,
                    )
                }
                return@launch
            }
            refreshAfterProfileChange()
            _uiState.update {
                it.copy(
                    profilesBusy = false,
                    snackbarMessage = res.message,
                )
            }
        }
    }

    fun confirmPendingSubscriptionUpdate(profileId: String) {
        viewModelScope.launch {
            _uiState.update { it.copy(pendingSubConfirming = true) }
            val res = repository.confirmSubscriptionUpdate(profileId)
            refreshAfterProfileChange()
            updateNavUi { state ->
                val nextOverlay = (state.overlay as? OverlayScreen.SubscriptionUpdateConfirm)?.returnTo
                    ?: state.overlay
                state.copy(
                    overlay = if (res.ok) nextOverlay else state.overlay,
                    pendingSubPreview = if (res.ok) null else state.pendingSubPreview,
                    pendingSubLoading = false,
                    pendingSubConfirming = false,
                    snackbarMessage = res.message,
                )
            }
        }
    }

    fun cancelPendingSubscriptionUpdate(profileId: String) {
        val current = _uiState.value.overlay
        if (current is OverlayScreen.SubscriptionUpdateConfirm && current.profileId == profileId) {
            navigateBack()
        } else {
            _uiState.update {
                it.copy(
                    pendingSubPreview = null,
                    pendingSubLoading = false,
                    pendingSubConfirming = false,
                )
            }
            viewModelScope.launch { repository.cancelPendingSubscriptionUpdate(profileId) }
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
            updateNavUi {
                if (it.overlay is OverlayScreen.YamlEditor) return@updateNavUi it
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

    fun setHomeCardVisible(card: HomeCardId, visible: Boolean) = updateHomeCardLayout {
        it.setVisible(card, visible)
    }

    fun moveHomeCardUp(card: HomeCardId) = updateHomeCardLayout {
        it.moveUp(card)
    }

    fun moveHomeCardDown(card: HomeCardId) = updateHomeCardLayout {
        it.moveDown(card)
    }

    fun resetHomeCardLayout() = updateHomeCardLayout {
        HomeCardLayout.Default
    }

    private fun updateHomeCardLayout(transform: (HomeCardLayout) -> HomeCardLayout) {
        updateHomeCardLayoutState(_uiState, transform)?.let { prefs.homeCardLayout = it }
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
            trimUiCaches(aggressive = true)
            val snap = repository.releaseMemory()
            val appPss = repository.readAppProcessPssKb()
            _memory.update { MemoryUsage(appPss, snap ?: it.core) }
            showToast(if (snap == null) "核心服务未连接" else "已释放核心与界面缓存内存")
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

    fun addTemporaryRule(ruleLine: String) {
        viewModelScope.launch {
            val res = repository.addTemporaryRule(ruleLine)
            if (res.ok) refreshRules()
            val msg = if (res.ok) res.message else "添加临时规则失败：${res.message}"
            _uiState.update { it.copy(snackbarMessage = msg) }
        }
    }

    fun bypassApp(packageName: String) {
        viewModelScope.launch {
            val res = repository.bypassAppInPerApp(packageName)
            refreshSettings()
            _uiState.update { it.copy(snackbarMessage = res.message) }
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
        if (_uiState.value.requestsPaused) {
            requestSearchController.cancel()
        } else {
            requestSearchController.submit(immediate = query.isEmpty()) { refreshRequests() }
        }
    }

    fun updateRequestFilterMode(mode: RequestFilterMode) {
        _uiState.update { cur ->
            val next = io.concordsurge.ui.requests.applyFilterClick(
                io.concordsurge.ui.requests.RequestFilterState(cur.requestFilterMode, cur.requestExcludedModes),
                mode,
            )
            cur.copy(requestFilterMode = next.mode, requestExcludedModes = next.excluded)
        }
        requestSearchController.submit(immediate = true) {
            refreshRequests()
            if (_uiState.value.requestsPaused) {
                _uiState.update { it.copy(pausedRequestSnapshot = it.requestsPage.items) }
            }
        }
    }

    fun toggleRequestFilterExcluded(mode: RequestFilterMode) {
        _uiState.update { cur ->
            val next = io.concordsurge.ui.requests.applyFilterLongPress(
                io.concordsurge.ui.requests.RequestFilterState(cur.requestFilterMode, cur.requestExcludedModes),
                mode,
            )
            cur.copy(requestFilterMode = next.mode, requestExcludedModes = next.excluded)
        }
        requestSearchController.submit(immediate = true) {
            refreshRequests()
            if (_uiState.value.requestsPaused) {
                _uiState.update { it.copy(pausedRequestSnapshot = it.requestsPage.items) }
            }
        }
    }

    fun clearRequestFilters() {
        _uiState.update {
            it.copy(
                requestQuery = "",
                requestFilterMode = RequestFilterMode.ALL,
                requestExcludedModes = emptySet(),
            )
        }
        requestSearchController.submit(immediate = true) {
            refreshRequests()
            if (_uiState.value.requestsPaused) {
                _uiState.update { it.copy(pausedRequestSnapshot = it.requestsPage.items) }
            }
        }
    }

    fun toggleRequestsPaused() {
        val currentlyPaused = _uiState.value.requestsPaused
        if (!currentlyPaused) {
            requestSearchController.cancel()
            pausedLastRevision = repository.requestsRevision.value
            pausedBaseRecentCount = counts.value.requests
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
            requestSearchController.submit(immediate = true) { refreshRequests() }
        }
    }

    fun updateDnsQuery(query: String) {
        _uiState.update { it.copy(dnsQuery = query) }
        dnsSearchController.submit(immediate = query.isEmpty()) { refreshDns() }
    }

    fun updateDnsFilterMode(mode: DnsFilterMode) {
        _uiState.update { it.copy(dnsFilterMode = mode) }
        dnsSearchController.submit(immediate = true) { refreshDns() }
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
            val res = repository.clearObservabilityHistory()
            showToast(res.message)
            if (res.ok) {
                refreshRequests()
                refreshDns()
                _uiState.update { it.copy(pausedRequestSnapshot = emptyList(), pausedNewRequests = 0) }
            }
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
                ?: repository.getMitmTrust(forceRefresh = false).also { t -> _uiState.update { it.copy(mitmTrust = t) } }.pem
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
        host: String? = null,
        app: String? = null,
        rewritten: Boolean? = null,
        slowMs: Long? = null,
        before: Long? = null,
    ) {
        val curSnap = _uiState.value
        if (before != null && !canAcceptMitmPagination(curSnap, before)) {
            return
        }
        val prevText = curSnap.mitmSearchText
        val immediate = before != null || text.isEmpty() || text == prevText
        var nextGen = 0L
        _uiState.update { cur ->
            val updated = applyMitmSearchStart(
                cur = cur,
                text = text,
                method = method,
                status = status,
                kind = kind,
                host = host,
                app = app,
                rewritten = rewritten,
                slowMs = slowMs,
                before = before,
            )
            nextGen = updated.mitmSearchGeneration
            updated
        }
        val queryGen = nextGen
        mitmSearchController.submit(immediate = immediate) {
            val res = repository.queryMitmExchanges(
                text = text,
                methods = listOfNotNull(method),
                statuses = listOfNotNull(status),
                kinds = listOfNotNull(kind),
                hosts = listOfNotNull(host?.trim()?.takeIf(String::isNotEmpty)),
                apps = listOfNotNull(app?.trim()?.takeIf(String::isNotEmpty)),
                rewritten = rewritten,
                slowMs = slowMs,
                includeFacets = true,
                before = before,
                limit = 64,
            )
            val latest = _uiState.value
            if (latest.mitmSearchGeneration != queryGen) {
                return@submit
            }
            res.onSuccess { page ->
                _uiState.update { cur ->
                    if (cur.mitmSearchGeneration != queryGen) return@update cur
                    val merged = if (before == null) {
                        page.exchanges
                    } else {
                        (cur.mitmGlobalExchanges + page.exchanges).distinctBy { it.id }
                    }
                    cur.copy(
                        mitmQueryPage = page,
                        mitmGlobalExchanges = merged,
                        mitmSearchLoading = false,
                        mitmSearchSucceededGeneration = queryGen,
                        mitmSearchError = null,
                    )
                }
            }.onFailure { err ->
                val errMsg = err.message ?: "查询 MITM 抓包失败"
                _uiState.update { cur ->
                    if (cur.mitmSearchGeneration != queryGen) return@update cur
                    cur.copy(
                        mitmGlobalExchanges = if (before == null) emptyList() else cur.mitmGlobalExchanges,
                        mitmSearchLoading = false,
                        mitmSearchError = errMsg,
                        snackbarMessage = errMsg,
                    )
                }
            }
        }
    }

    // --- Package C: Rewrites, H2, Module Policy, Module View / Consent, Network Scripts, Batch Close, HAR, Temp Rules ---

    private var moduleViewLoadJob: Job? = null

    private suspend fun refreshMitmAdvancedConfig() {
        refreshMitmAdvancedConfigInternal(markAsSaved = false)
    }

    private suspend fun refreshMitmAdvancedConfigInternal(markAsSaved: Boolean) {
        val cfg = repository.getMitmAdvancedConfig()
        _uiState.update { cur ->
            val nextVer = cur.mitmRewriteConfigVersion + 1L
            cur.copy(
                mitmRewriteConfig = cfg,
                mitmRewriteLoaded = true,
                mitmRewriteConfigVersion = nextVer,
                mitmRewriteSavedVersion = if (markAsSaved) nextVer else cur.mitmRewriteSavedVersion,
            )
        }
    }

    fun openRewriteManager(seed: RewriteDraftSeed? = null) {
        val returnTo = _uiState.value.overlay
        updateNavUi {
            it.copy(
                overlay = OverlayScreen.RewriteManager(returnTo = returnTo),
                mitmRewriteLoaded = false,
                mitmRewriteValidation = null,
                pendingRewriteSeed = seed,
            )
        }
        viewModelScope.launch { refreshMitmAdvancedConfig() }
    }

    fun consumeRewriteSeed() {
        _uiState.update { it.copy(pendingRewriteSeed = null) }
    }

    fun validateMitmRewrites(
        urlRewrite: List<String>,
        headerRewrite: List<String>,
        bodyRewrite: List<String>,
        mapLocal: List<String>,
    ) {
        viewModelScope.launch {
            _uiState.update { it.copy(mitmRewriteValidating = true) }
            val result = repository.validateMitmRewrites(urlRewrite, headerRewrite, bodyRewrite, mapLocal)
            _uiState.update {
                it.copy(
                    mitmRewriteValidating = false,
                    mitmRewriteValidation = result,
                )
            }
        }
    }

    fun clearMitmRewriteValidation() {
        _uiState.update { it.copy(mitmRewriteValidation = null) }
    }

    fun saveMitmRewrites(
        urlRewrite: List<String>,
        headerRewrite: List<String>,
        bodyRewrite: List<String>,
        mapLocal: List<String>,
    ) {
        if (!_uiState.value.mitmRewriteLoaded) {
            showToast("重写配置尚未加载完成，无法保存")
            return
        }
        viewModelScope.launch {
            _uiState.update { it.copy(mitmRewriteSaving = true) }
            val validation = repository.validateMitmRewrites(urlRewrite, headerRewrite, bodyRewrite, mapLocal)
            if (!validation.isValid) {
                val msg = when {
                    !validation.error.isNullOrBlank() -> "校验通信失败（${validation.error}），已保留草稿，请重试"
                    else -> "发现 ${validation.issues.size} 处语法问题，已保留草稿，请修正后再保存"
                }
                _uiState.update {
                    it.copy(
                        mitmRewriteSaving = false,
                        mitmRewriteValidation = validation,
                        snackbarMessage = msg,
                    )
                }
                return@launch
            }
            val res = repository.saveMitmAdvancedConfig(
                MitmAdvancedUpdateRequest(
                    urlRewrite = urlRewrite,
                    headerRewrite = headerRewrite,
                    bodyRewrite = bodyRewrite,
                    mapLocal = mapLocal,
                ),
            )
            if (res.ok) {
                inParallel({ refreshMitmAdvancedConfigInternal(markAsSaved = true) }, ::refreshMitmState, ::refreshProfiles)
            }
            _uiState.update {
                it.copy(
                    mitmRewriteSaving = false,
                    mitmRewriteValidation = if (res.ok) null else it.mitmRewriteValidation,
                    snackbarMessage = res.message.ifBlank { if (res.ok) "重写与本地映射已保存并生效" else "保存失败" },
                )
            }
        }
    }

    fun setMitmH2(enabled: Boolean) {
        viewModelScope.launch {
            val res = repository.saveMitmAdvancedConfig(MitmAdvancedUpdateRequest(h2 = enabled))
            inParallel(::refreshMitmAdvancedConfig, ::refreshMitmState)
            showToast(if (res.ok) (if (enabled) "已启用 HTTP/2 解密" else "已关闭 HTTP/2 解密") else res.message)
        }
    }

    fun saveModulePolicy(policy: Map<String, String>) {
        viewModelScope.launch {
            _uiState.update { it.copy(mitmModulesBusy = true) }
            val res = repository.saveMitmAdvancedConfig(MitmAdvancedUpdateRequest(modulePolicy = policy))
            inParallel(::refreshMitmAdvancedConfig, ::refreshMitmModules)
            _uiState.update {
                it.copy(
                    mitmModulesBusy = false,
                    snackbarMessage = if (res.ok) "模块策略映射已保存并生效" else res.message,
                )
            }
        }
    }

    fun loadMitmModuleView(moduleName: String) {
        val clean = moduleName.trim()
        if (clean.isEmpty()) return
        moduleViewLoadJob?.cancel()
        _uiState.update {
            it.copy(
                mitmModuleView = it.mitmModuleView?.takeIf { cur -> cur.moduleName == clean },
                mitmModuleViewLoading = true,
            )
        }
        moduleViewLoadJob = viewModelScope.launch {
            val loaded = repository.readMitmModuleView(clean)
            _uiState.update { state ->
                if (state.overlay != OverlayScreen.Modules) return@update state
                state.copy(mitmModuleView = loaded, mitmModuleViewLoading = false)
            }
        }
    }

    fun clearMitmModuleView() {
        moduleViewLoadJob?.cancel()
        _uiState.update { it.copy(mitmModuleView = null, mitmModuleViewLoading = false) }
    }

    fun requestToggleMitmModule(name: String, enabled: Boolean) {
        if (!enabled) {
            setMitmModuleEnabled(name, false)
            return
        }
        viewModelScope.launch {
            val targetMod = _uiState.value.mitmModules.modules.firstOrNull { it.name == name }
            if (targetMod == null) {
                showToast("未找到模块「$name」，请刷新列表后重试")
                return@launch
            }
            val view = repository.readMitmModuleView(name)
            // Fail-closed: refuse enabling when permission check fails or module identity mismatches.
            if (view.error != null || view.moduleName != name || view.contentSha256.isBlank()) {
                showToast("无法读取模块权限信息（${view.error ?: "模块身份不匹配"}），已拒绝启用，请重试")
                return@launch
            }
            if (view.asksConsent) {
                _uiState.update {
                    it.copy(
                        pendingConsentModule = PendingConsentModule(
                            module = targetMod,
                            contentSha256 = view.contentSha256,
                        ),
                    )
                }
            } else {
                setMitmModuleEnabled(name, true, consentSha256 = view.contentSha256)
            }
        }
    }

    fun confirmConsentEnableModule(name: String, expectedSha256: String) {
        val consumed = consumePendingModuleConsent(_uiState, name, expectedSha256)
        if (consumed == null) {
            showToast("模块授权确认已失效，请重新尝试启用")
            return
        }
        setMitmModuleEnabled(consumed.module.name, true, consentSha256 = consumed.contentSha256)
    }

    fun dismissConsentEnableModule() {
        dismissPendingModuleConsent(_uiState)
    }

    fun openNetworkScripts() {
        val returnTo = _uiState.value.overlay
        updateNavUi {
            it.copy(
                overlay = OverlayScreen.NetworkScripts(returnTo = returnTo),
                networkScriptsLoading = true,
                lastScriptRunOutput = null,
            )
        }
        viewModelScope.launch { refreshNetworkScripts() }
    }

    fun refreshNetworkScripts() {
        viewModelScope.launch {
            _uiState.update { it.copy(networkScriptsLoading = true) }
            val overview = repository.listNetworkScripts()
            _uiState.update {
                it.copy(
                    networkScripts = overview,
                    networkScriptsLoading = false,
                )
            }
        }
    }

    fun runNetworkScript(name: String) {
        if (_uiState.value.runningScriptName != null) return
        viewModelScope.launch {
            _uiState.update { it.copy(runningScriptName = name) }
            val output = repository.runNetworkScript(name)
            _uiState.update {
                it.copy(
                    runningScriptName = null,
                    lastScriptRunOutput = output,
                )
            }
        }
    }

    fun clearScriptRunOutput() {
        _uiState.update { it.copy(lastScriptRunOutput = null) }
    }

    fun enableMitmForHost(host: String) {
        val strippedScheme = host.trim()
            .removePrefix("https://")
            .removePrefix("http://")
            .substringBefore('/')
            .trim()
        val cleanHost = when {
            strippedScheme.startsWith("[") -> strippedScheme.substringAfter("[").substringBefore("]")
            strippedScheme.count { it == ':' } == 1 -> strippedScheme.substringBefore(':')
            else -> strippedScheme
        }.trim()
        if (cleanHost.isEmpty()) return
        viewModelScope.launch {
            val cfg = repository.getMitmConfig()
            if (cfg.yamlParseError != null) {
                showToast("无法修改 MITM 配置：${cfg.yamlParseError}")
                return@launch
            }
            val trust = _uiState.value.mitmTrust.takeIf { it.caExists } ?: repository.syncMitmTrust()
            val fp = trust.fingerprint.orEmpty().ifBlank { cfg.caFingerprint }
            val updatedHosts = buildList {
                cfg.hostnames.filterNotTo(this) { it.equals("-$cleanHost", ignoreCase = true) }
                if (none { it.equals(cleanHost, ignoreCase = true) }) {
                    add(cleanHost)
                }
            }
            val status = repository.updateMitmConfigAndApply(
                enable = true,
                decryptTls = true,
                caFingerprint = fp,
                hostnames = updatedHosts,
            )
            if (status != null && status.lastError.isNullOrBlank() && !_uiState.value.status.mitmCapture) {
                repository.setMitmCapture(true)
            }
            refreshMitmState()
            val error = if (status == null) "核心服务未连接" else status.lastError
            showToast(if (error != null) "启用 MITM 失败：$error" else "已为 $cleanHost 启用 MITM 抓包")
        }
    }

    fun closeAllConnections() {
        viewModelScope.launch {
            val res = repository.closeAllConnections()
            showToast(if (res.ok) "已请求断开全部活跃连接" else res.errorMessage ?: "断开全部连接失败")
            refreshRequests()
        }
    }

    fun closeConnections(ids: List<Long>) {
        val clean = ids.distinct()
        if (clean.isEmpty()) return
        viewModelScope.launch {
            val res = repository.closeConnections(clean)
            showToast(if (res.ok) "已请求断开 ${clean.size} 条活跃连接" else res.errorMessage ?: "批量断开失败")
            refreshRequests()
        }
    }

    fun setTemporaryRules(rules: List<String>) {
        viewModelScope.launch {
            val res = repository.setTemporaryRules(rules)
            if (res.ok) refreshRules()
            showToast(res.message)
        }
    }

    fun exportFilteredMitmHar() {
        val snap = _uiState.value
        if (snap.mitmHarExporting) return
        if (snap.mitmSearchLoading) {
            showToast("正在更新筛选结果，请稍候再导出")
            return
        }
        if (snap.mitmSearchError != null || snap.mitmSearchGeneration != snap.mitmSearchSucceededGeneration) {
            showToast("当前筛选查询未成功，已禁止导出过期结果，请重试筛选")
            return
        }
        val queryGen = snap.mitmSearchGeneration
        val totalMatched = snap.mitmGlobalExchanges.size
        val targets = snap.mitmGlobalExchanges.take(MAX_HAR_BATCH_ENTRIES)
        if (targets.isEmpty()) {
            showToast("当前筛选结果为空")
            return
        }
        val truncatedByCount = totalMatched > targets.size
        viewModelScope.launch {
            _uiState.update { it.copy(mitmHarExporting = true) }
            try {
                var writtenCount = 0
                var budgetExhaustedCount = 0
                val shareRes = HarShareHelper.shareHarStreaming(
                    context = getApplication(),
                    filePrefix = "mitm-capture-${targets.size}",
                ) { writer ->
                    HttpExportFormatter.HarStreamWriter(writer).use { harWriter ->
                        var remainingBodyBudget = MAX_HAR_TOTAL_BODY_BYTES
                        for (ex in targets) {
                            currentCoroutineContext().ensureActive()
                            val detail = repository.fetchMitmExchangeDetail(ex.id).getOrNull() ?: continue

                            var reqBody: MitmBodyPayload? = null
                            var reqOmitted: String? = null
                            if (detail.summary.requestSize > 0L) {
                                when {
                                    detail.summary.requestSize > MAX_HAR_SINGLE_REQ_BODY_BYTES -> {
                                        reqOmitted = "request body omitted: exceeds ${MAX_HAR_SINGLE_REQ_BODY_BYTES / 1024} KiB per-entry cap (${detail.summary.requestSize} B)"
                                    }
                                    detail.summary.requestSize > remainingBodyBudget -> {
                                        budgetExhaustedCount++
                                        reqOmitted = "request body omitted: exceeded 16 MiB batch export budget"
                                    }
                                    else -> {
                                        val fetched = repository.fetchMitmBody(ex.id, response = false)
                                        reqBody = fetched.getOrNull()
                                        if (reqBody != null) {
                                            remainingBodyBudget = (remainingBodyBudget - detail.summary.requestSize).coerceAtLeast(0L)
                                        } else {
                                            reqOmitted = fetched.exceptionOrNull()?.message
                                                ?.let { "request body read failed: $it" }
                                                ?: "request body unavailable or evicted"
                                        }
                                    }
                                }
                            }

                            var respBody: MitmBodyPayload? = null
                            var respOmitted: String? = null
                            if (detail.summary.responseSize > 0L) {
                                when {
                                    detail.summary.responseSize > MAX_HAR_SINGLE_RESP_BODY_BYTES -> {
                                        respOmitted = "response body omitted: exceeds ${MAX_HAR_SINGLE_RESP_BODY_BYTES / 1024} KiB per-entry cap (${detail.summary.responseSize} B)"
                                    }
                                    detail.summary.responseSize > remainingBodyBudget -> {
                                        budgetExhaustedCount++
                                        respOmitted = "response body omitted: exceeded 16 MiB batch export budget"
                                    }
                                    else -> {
                                        val fetched = repository.fetchMitmBody(ex.id, response = true)
                                        respBody = fetched.getOrNull()
                                        if (respBody != null) {
                                            remainingBodyBudget = (remainingBodyBudget - detail.summary.responseSize).coerceAtLeast(0L)
                                        } else {
                                            respOmitted = fetched.exceptionOrNull()?.message
                                                ?.let { "response body read failed: $it" }
                                                ?: "response body unavailable or evicted"
                                        }
                                    }
                                }
                            }

                            harWriter.writeEntry(
                                HarExchangeInput(
                                    detail = detail,
                                    requestBody = reqBody,
                                    responseBody = respBody,
                                    requestBodyOmittedReason = reqOmitted,
                                    responseBodyOmittedReason = respOmitted,
                                ),
                            )
                        }
                        writtenCount = harWriter.count
                        if (writtenCount == 0) {
                            throw IOException("抓包记录已过期，无法导出 HAR")
                        }
                    }
                }
                shareRes
                    .onSuccess { name ->
                        val notes = buildList {
                            if (truncatedByCount) add("已按上限截取前 $MAX_HAR_BATCH_ENTRIES 条")
                            if (budgetExhaustedCount > 0) add("部分正文超出 16 MiB 预算已记入注释")
                            if (_uiState.value.mitmSearchGeneration != queryGen) add("基于导出触发时的筛选快照")
                        }
                        val suffix = if (notes.isNotEmpty()) "（${notes.joinToString("，")}）" else ""
                        showToast("已导出 $writtenCount 条记录至 $name$suffix")
                    }
                    .onFailure { err -> showToast("导出 HAR 失败：${err.message}") }
            } finally {
                _uiState.update { it.copy(mitmHarExporting = false) }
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

    private suspend fun refreshAfterProfileChange() {
        _uiState.update { it.copy(providers = null) }
        val ov = _uiState.value.overlay
        val needsFullRules = ov == OverlayScreen.RulesManager || ov is OverlayScreen.PolicyStats
        inParallel(
            ::refreshProfileMeta,
            ::refreshProfiles,
            ::refreshProxies,
            if (needsFullRules) ::refreshRules else ::refreshStormMatcherRules,
            { refreshMitmState(forceTrustCheck = false) },
            ::refreshProviders,
        )
    }

    /** Becoming visible and getting connected happen together at a start; fetch only what's needed on screen. */
    private fun startRefresh() {
        if (refreshJob?.isActive == true) return
        refreshJob = viewModelScope.launch {
            val cur = _uiState.value
            val tasks = buildList<suspend () -> Unit> {
                add { repository.fetchStatus() }
                add(::refreshProfileMeta)
                add(::refreshSettings)
                add(::refreshControllerState)
                add(::refreshTailscale)
                when (val ov = cur.overlay) {
                    OverlayScreen.Requests -> {
                        if (!cur.requestsPaused) add(::refreshRequests)
                        add(::refreshRules)
                    }
                    is OverlayScreen.RequestDetail -> {
                        add { refreshRequestDetail(ov.requestId, reloadExchanges = false) }
                    }
                    OverlayScreen.DnsManager -> {
                        add(::refreshDns)
                        add(::refreshDnsConfig)
                        add(::refreshRules)
                    }
                    OverlayScreen.MitmManager -> add { refreshMitmState(forceTrustCheck = true) }
                    OverlayScreen.Modules -> add(::refreshMitmModules)
                    OverlayScreen.RulesManager -> add(::refreshRules)
                    OverlayScreen.ProfilesManager -> add(::refreshProfiles)
                    is OverlayScreen.ProfileHistory -> {
                        add(::refreshProfiles)
                        add { loadProfileHistory(ov.profileId) }
                    }
                    is OverlayScreen.ProfileHistoryDiff -> {
                        add(::refreshProfiles)
                        add { loadProfileHistoryDiff(ov.profileId, ov.versionId) }
                    }
                    OverlayScreen.ProxyConfig -> {
                        add(::refreshProxies)
                        add(::refreshPolicyStatsSummary)
                    }
                    OverlayScreen.Providers -> add(::refreshProviders)
                    is OverlayScreen.PolicyStats -> {
                        add { refreshPolicyStats(detailed = true) }
                        add(::refreshRules)
                    }
                    OverlayScreen.None -> when (cur.selectedTab) {
                        AppTab.DASHBOARD -> {
                            add { refreshMitmState(forceTrustCheck = false) }
                            add(::refreshPolicyStatsSummary)
                        }
                        AppTab.CONFIGURE -> {
                            add(::refreshProfiles)
                            add { refreshMitmState(forceTrustCheck = false) }
                            add(::refreshMitmModules)
                            add(::refreshProviders)
                            add(::refreshLanProxyConfig)
                        }
                        AppTab.PROXIES -> {
                            add(::refreshProxies)
                            add(::refreshPolicyStatsSummary)
                        }
                        AppTab.MORE, AppTab.REQUESTS, AppTab.DNS -> Unit
                    }
                    else -> Unit
                }
            }
            inParallel(*tasks.toTypedArray())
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
        val expectedQuery = state.requestQuery
        val expectedMode = state.requestFilterMode
        val expectedExcluded = state.requestExcludedModes
        val page = repository.queryRequestsFiltered(
            query = expectedQuery,
            filterMode = expectedMode,
            excludedModes = expectedExcluded,
            limit = 200,
        )
        _uiState.update { cur ->
            if (cur.requestQuery != expectedQuery ||
                cur.requestFilterMode != expectedMode ||
                cur.requestExcludedModes != expectedExcluded
            ) {
                cur
            } else {
                cur.copy(requestsPage = page)
            }
        }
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
        val expectedQuery = state.dnsQuery
        val expectedMode = state.dnsFilterMode
        val page = repository.queryDnsFiltered(
            query = expectedQuery,
            filterMode = expectedMode,
            limit = 200,
        )
        _uiState.update { cur ->
            if (cur.dnsQuery != expectedQuery || cur.dnsFilterMode != expectedMode) {
                cur
            } else {
                cur.copy(dnsPage = page)
            }
        }
    }

    private suspend fun refreshMitmState(forceTrustCheck: Boolean = false) {
        val trust = repository.getMitmTrust(forceRefresh = forceTrustCheck)
        val cfg = repository.getMitmConfig()
        _uiState.update { it.copy(mitmTrust = trust, mitmConfig = cfg) }
    }

    private suspend fun refreshProxies() {
        val overview = repository.fetchProxyOverview()
        val initialSeed = buildMap<String, Int> {
            overview.nodes.forEach { n -> n.delayMs?.let { d -> put(n.name, d) } }
        }
        if (initialSeed.isNotEmpty()) {
            _rttHistory.update { cur ->
                val missing = initialSeed.filterKeys { it !in cur }
                if (missing.isEmpty()) cur else appendRttSamples(cur, missing)
            }
        }
        _uiState.update { cur ->
            val seededDelays = buildMap {
                putAll(cur.liveDelays)
                // The core's history is newer than what was shown last, unless a test is running.
                if (cur.activeDelayRunId == null) {
                    putAll(initialSeed)
                }
            }
            cur.copy(proxyOverview = overview, proxiesLoaded = true, liveDelays = seededDelays)
        }
    }

    private suspend fun refreshRules() {
        val overview = repository.fetchRulesOverview()
        val stormRules = StormRuleMatcher.toStormMatcherRules(overview)
        _uiState.update { it.copy(rulesOverview = overview, stormMatcherRules = stormRules) }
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
            syncSubscriptionScheduleIfReady()
        }
    }

    private var scheduleSyncJob: Job? = null

    private fun syncSubscriptionScheduleIfReady() {
        val cur = _uiState.value
        val settingsState = cur.settings ?: return
        if (!shouldSyncSubscriptionSchedule(settingsState, cur.profiles)) return
        val cfg = settingsState.settings.subscriptionAutoUpdate
        val profiles = cur.profiles
        scheduleSyncJob?.cancel()
        scheduleSyncJob = viewModelScope.launch {
            val result = repository.syncSubscriptionSchedule(cfg, profiles)
            result.onFailure { err ->
                showToast("后台订阅自动更新调度失败：${err.message ?: "WorkManager 不可用"}")
            }
        }
    }

    // --- Package D ---

    // Frozen short-lived backup export request held strictly in ViewModel RAM (never SavedStateHandle/Bundle).
    private var pendingBackupExport: PendingBackupExportRequest? = null

    fun openBackupRestore() {
        val returnTo = _uiState.value.overlay
        updateNavUi {
            it.copy(
                overlay = OverlayScreen.BackupRestore(returnTo = returnTo),
                backupLastMessage = null,
            )
        }
    }

    fun setSubscriptionAutoUpdate(enabled: Boolean, mode: SubscriptionAutoUpdateMode) {
        viewModelScope.launch {
            _uiState.update { it.copy(settingsBusy = true) }
            val res = repository.setSubscriptionAutoUpdate(
                enabled = enabled,
                mode = mode,
                profiles = _uiState.value.profiles.takeIf { it.isNotEmpty() },
            )
            refreshSettings()
            _uiState.update { it.copy(settingsBusy = false, snackbarMessage = res.message) }
        }
    }

    fun exportProfileYamlToUri(profileId: String, uri: Uri) {
        viewModelScope.launch {
            _uiState.update { it.copy(profilesBusy = true) }
            val yaml = repository.readProfileYaml(profileId)
            if (yaml == null) {
                _uiState.update { it.copy(profilesBusy = false, snackbarMessage = "读取配置内容失败") }
                return@launch
            }
            val result = withContext(Dispatchers.IO) {
                runCatching {
                    val out = getApplication<Application>().contentResolver.openOutputStream(uri)
                        ?: error("无法写入目标文件")
                    out.use { it.write(yaml.toByteArray(Charsets.UTF_8)) }
                }
            }
            _uiState.update {
                it.copy(
                    profilesBusy = false,
                    snackbarMessage = result.fold(
                        onSuccess = { "配置 YAML 已导出" },
                        onFailure = { "导出失败：${it.message}" },
                    ),
                )
            }
        }
    }

    fun prepareProfileShareFile(
        profileId: String,
        profileName: String,
        onReady: (File) -> Unit,
    ) {
        viewModelScope.launch {
            val yaml = repository.readProfileYaml(profileId)
            if (yaml == null) {
                showToast("读取配置内容失败")
                return@launch
            }
            val fileResult = withContext(Dispatchers.IO) {
                runCatching {
                    val dir = File(getApplication<Application>().cacheDir, "shared_profiles").apply { mkdirs() }
                    val safeName = profileName
                        .replace(Regex("[^A-Za-z0-9._\\-\\u4E00-\\u9FA5 ]"), "_")
                        .trim()
                        .ifEmpty { "profile" }
                        .let { if (it.endsWith(".yaml", true) || it.endsWith(".yml", true)) it else "$it.yaml" }
                    val file = File(dir, safeName)
                    file.writeText(yaml, Charsets.UTF_8)
                    file
                }
            }
            fileResult.onSuccess(onReady).onFailure { showToast("准备分享文件失败：${it.message}") }
        }
    }

    fun refreshLanProxyConfigAsync() {
        viewModelScope.launch { refreshLanProxyConfig() }
    }

    private suspend fun refreshLanProxyConfig() {
        val cfg = repository.fetchLanProxyConfig()
        _uiState.update { it.copy(lanProxyConfig = cfg) }
    }

    fun updateLanProxyConfig(
        allowLan: Boolean,
        bindAddress: String = _uiState.value.lanProxyConfig.bindAddress.ifBlank { "*" },
        username: String = _uiState.value.lanProxyConfig.username,
        password: String = _uiState.value.lanProxyConfig.password,
    ) {
        viewModelScope.launch {
            _uiState.update { it.copy(lanProxyBusy = true) }
            val res = repository.updateLanProxyConfig(
                allowLan = allowLan,
                bindAddress = bindAddress,
                username = username,
                password = password,
            )
            refreshLanProxyConfig()
            _uiState.update {
                it.copy(
                    lanProxyBusy = false,
                    snackbarMessage = res.message.ifBlank { if (res.ok) "局域网配置已更新" else "更新局域网配置失败" },
                )
            }
        }
    }

    /**
     * Freezes export parameters in ViewModel memory before launching SAF `CreateDocument`.
     * Returns the suggested filename when valid, or null if validation fails.
     */
    fun prepareBackupExport(
        encrypt: Boolean,
        password: String?,
        includeCaKey: Boolean,
    ): String? {
        val effectiveEncrypt = encrypt || includeCaKey
        val cleanPwd = password?.takeIf { it.isNotEmpty() }
        if (effectiveEncrypt && cleanPwd == null) {
            showToast(if (includeCaKey) "包含 CA 私钥时必须设置加密密码" else "加密备份密码不能为空")
            return null
        }
        pendingBackupExport = PendingBackupExportRequest(
            encrypt = effectiveEncrypt,
            password = if (effectiveEncrypt) cleanPwd else null,
            includeCaKey = includeCaKey,
        )
        val stamp = SimpleDateFormat("yyyyMMdd-HHmm", Locale.US).format(Date())
        val ext = if (effectiveEncrypt) "csbk" else "zip"
        return "ConcordSurge-backup-$stamp.$ext"
    }

    /**
     * Completes a previously frozen SAF export. If the Activity was recreated while SAF was open
     * and the in-memory request is missing, aborts instead of downgrading to plaintext.
     */
    fun completePendingBackupExport(uri: Uri?) {
        val req = pendingBackupExport
        pendingBackupExport = null
        if (uri == null) return
        if (req == null) {
            val msg = "导出参数已丢失，请重新输入密码后再导出备份"
            _uiState.update { it.copy(backupLastMessage = msg, snackbarMessage = msg) }
            return
        }
        if ((req.encrypt || req.includeCaKey) && req.password.isNullOrEmpty()) {
            val msg = "加密导出密码缺失，已中止导出，请重新输入密码"
            _uiState.update { it.copy(backupLastMessage = msg, snackbarMessage = msg) }
            return
        }
        exportFullBackupToUri(
            uri = uri,
            password = if (req.encrypt) req.password else null,
            includeCaKey = req.includeCaKey,
        )
    }

    fun exportFullBackupToUri(
        uri: Uri,
        password: String?,
        includeCaKey: Boolean,
    ) {
        viewModelScope.launch {
            _uiState.update { it.copy(backupBusy = true, backupLastMessage = null) }
            val stagedFile = File(getApplication<Application>().cacheDir, "backup_export_${System.currentTimeMillis()}.tmp")
            try {
                val uiPrefsJson = prefs.exportSnapshotJson()
                val res = repository.createBackupToFile(
                    destPath = stagedFile.absolutePath,
                    password = password,
                    includeCaKey = includeCaKey,
                    uiPrefsJson = uiPrefsJson,
                )
                if (!res.ok) {
                    _uiState.update {
                        it.copy(backupBusy = false, backupLastMessage = res.message, snackbarMessage = res.message)
                    }
                    return@launch
                }
                val copyRes = withContext(Dispatchers.IO) {
                    runCatching {
                        val out = getApplication<Application>().contentResolver.openOutputStream(uri)
                            ?: error("无法写入目标备份文件")
                        out.use { os -> stagedFile.inputStream().use { it.copyTo(os) } }
                    }
                }
                val msg = copyRes.fold(
                    onSuccess = { res.message },
                    onFailure = { "写出备份文件失败：${it.message}" },
                )
                _uiState.update {
                    it.copy(backupBusy = false, backupLastMessage = msg, snackbarMessage = msg)
                }
            } finally {
                runCatching { stagedFile.delete() }
            }
        }
    }

    fun inspectBackupEncrypted(uri: Uri, onResult: (encrypted: Boolean, error: String?) -> Unit) {
        viewModelScope.launch {
            val res = withContext(Dispatchers.IO) {
                runCatching {
                    val stream = getApplication<Application>().contentResolver.openInputStream(uri)
                        ?: error("无法读取备份文件")
                    val header = ByteArray(64)
                    val totalRead = stream.use { ins ->
                        var offset = 0
                        while (offset < header.size) {
                            val n = ins.read(header, offset, header.size - offset)
                            if (n < 0) break
                            offset += n
                        }
                        offset
                    }
                    val slice = header.copyOf(totalRead)
                    when {
                        BackupManager.isEncryptedBackup(slice) -> true
                        BackupManager.isPlainZip(slice) -> false
                        else -> error("无法识别的备份文件格式")
                    }
                }
            }
            res.fold(
                onSuccess = { onResult(it, null) },
                onFailure = { onResult(false, it.message ?: "读取备份文件失败") },
            )
        }
    }

    fun restoreFullBackupFromUri(uri: Uri, password: String?, restoreCaKey: Boolean = false) {
        viewModelScope.launch {
            _uiState.update { it.copy(backupBusy = true, backupLastMessage = null) }
            val cacheDir = getApplication<Application>().cacheDir
            val stagedFile = File(cacheDir, "backup_restore_${System.currentTimeMillis()}.tmp")
            try {
                val copied = withContext(Dispatchers.IO) {
                    runCatching {
                        val maxBytes = BackupManager.MAX_ARCHIVE_BYTES
                        val usable = cacheDir.usableSpace
                        if (usable in 1L until (4L * 1024L * 1024L)) {
                            throw IOException("设备可用缓存空间不足，无法暂存备份文件")
                        }
                        val input = getApplication<Application>().contentResolver.openInputStream(uri)
                            ?: error("无法读取备份文件")
                        input.use { ins ->
                            stagedFile.outputStream().use { fos ->
                                val buf = ByteArray(16 * 1024)
                                var total = 0L
                                while (true) {
                                    currentCoroutineContext().ensureActive()
                                    val read = ins.read(buf)
                                    if (read < 0) break
                                    total += read
                                    if (total > maxBytes) {
                                        throw IOException("备份文件超过上限（${maxBytes / (1024 * 1024)} MiB），已中止读取")
                                    }
                                    fos.write(buf, 0, read)
                                }
                                if (total == 0L) {
                                    throw IOException("所选备份文件为空")
                                }
                            }
                        }
                    }
                }
                if (copied.isFailure) {
                    val msg = "读取备份失败：${copied.exceptionOrNull()?.message}"
                    _uiState.update { it.copy(backupBusy = false, backupLastMessage = msg, snackbarMessage = msg) }
                    return@launch
                }
                val res = repository.restoreBackupFromFile(
                    srcPath = stagedFile.absolutePath,
                    password = password,
                    restoreCaKey = restoreCaKey,
                )
                if (res.ok) {
                    res.uiPrefsJson?.let { uiJson ->
                        prefs.importSnapshotJson(uiJson)
                        _uiState.update {
                            it.copy(
                                batteryHintDismissed = prefs.batteryHintDismissed,
                                dnsHintDismissed = prefs.dnsHintDismissed,
                                homeCardLayout = prefs.homeCardLayout,
                            )
                        }
                    }
                    inParallel(
                        ::refreshAfterProfileChange,
                        ::refreshSettings,
                        ::refreshRules,
                        ::refreshMitmModules,
                        ::refreshMitmAdvancedConfig,
                        ::refreshLanProxyConfig,
                    )
                    syncSubscriptionScheduleIfReady()
                }
                _uiState.update {
                    it.copy(
                        backupBusy = false,
                        backupLastMessage = res.message,
                        snackbarMessage = res.message,
                    )
                }
            } finally {
                runCatching { stagedFile.delete() }
            }
        }
    }
}

internal fun appendRttSamples(
    current: Map<String, List<Int>>,
    samples: Map<String, Int>,
    maxSamples: Int = MAX_RTT_HISTORY_SAMPLES,
    maxNodes: Int = MAX_RTT_HISTORY_NODES,
): Map<String, List<Int>> {
    if (samples.isEmpty() || maxSamples <= 0) return current
    val next = LinkedHashMap<String, List<Int>>(current.size + samples.size)
    next.putAll(current)
    for ((name, delayMs) in samples) {
        if (name.isBlank()) continue
        val prev = next.remove(name)
        val updated = if (prev == null) {
            listOf(delayMs)
        } else if (prev.size < maxSamples) {
            ArrayList<Int>(prev.size + 1).apply {
                addAll(prev)
                add(delayMs)
            }
        } else {
            ArrayList<Int>(maxSamples).apply {
                val start = prev.size - maxSamples + 1
                for (i in start until prev.size) add(prev[i])
                add(delayMs)
            }
        }
        next[name] = updated
    }
    while (next.size > maxNodes) {
        val eldestKey = next.keys.firstOrNull() ?: break
        next.remove(eldestKey)
    }
    return next
}

internal fun shouldSyncSubscriptionSchedule(
    settingsState: SettingsState?,
    profiles: List<ProfileItem>,
): Boolean = settingsState != null && settingsState.loadError == null && profiles.isNotEmpty()

internal fun canAcceptMitmPagination(
    state: MainUiState,
    before: Long?,
): Boolean {
    if (before == null) return true
    return !state.mitmSearchLoading &&
        state.mitmSearchError == null &&
        state.mitmSearchGeneration == state.mitmSearchSucceededGeneration &&
        before == state.mitmQueryPage.nextBefore
}

internal fun applyMitmSearchStart(
    cur: MainUiState,
    text: String,
    method: String?,
    status: String?,
    kind: String?,
    host: String?,
    app: String?,
    rewritten: Boolean?,
    slowMs: Long?,
    before: Long?,
): MainUiState {
    val nextGen = cur.mitmSearchGeneration + 1L
    return cur.copy(
        mitmSearchText = text,
        mitmSearchMethod = method,
        mitmSearchStatus = status,
        mitmSearchKind = kind,
        mitmSearchHost = host,
        mitmSearchApp = app,
        mitmSearchRewritten = rewritten,
        mitmSearchSlowMs = slowMs,
        mitmSearchLoading = true,
        mitmSearchGeneration = nextGen,
        mitmSearchError = null,
        // Immediately drop stale pagination cursor & rows when starting a fresh filter query.
        mitmQueryPage = if (before == null) MitmQueryPage() else cur.mitmQueryPage,
        mitmGlobalExchanges = if (before == null) emptyList() else cur.mitmGlobalExchanges,
    )
}

internal fun consumePendingModuleConsent(
    stateFlow: MutableStateFlow<MainUiState>,
    name: String,
    expectedSha256: String,
): PendingConsentModule? {
    var matched: PendingConsentModule? = null
    stateFlow.update { cur ->
        val pending = cur.pendingConsentModule
        matched = if (pending != null && pending.module.name == name && pending.contentSha256 == expectedSha256) {
            pending
        } else {
            null
        }
        if (pending == null) cur else cur.copy(pendingConsentModule = null)
    }
    return matched
}

internal fun dismissPendingModuleConsent(stateFlow: MutableStateFlow<MainUiState>) {
    stateFlow.update { cur ->
        if (cur.pendingConsentModule == null) cur else cur.copy(pendingConsentModule = null)
    }
}

internal inline fun updateHomeCardLayoutState(
    stateFlow: MutableStateFlow<MainUiState>,
    transform: (HomeCardLayout) -> HomeCardLayout,
): HomeCardLayout? {
    var updated: HomeCardLayout? = null
    stateFlow.update { cur ->
        updated = null
        val next = transform(cur.homeCardLayout)
        if (next == cur.homeCardLayout) {
            cur
        } else {
            updated = next
            cur.copy(homeCardLayout = next)
        }
    }
    return updated
}
