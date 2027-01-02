package io.concordsurge

import android.Manifest
import android.content.ComponentCallbacks2
import android.content.Intent
import android.content.pm.PackageManager
import android.graphics.Color
import android.graphics.drawable.ColorDrawable
import android.net.Uri
import android.os.Build
import android.os.Bundle
import android.provider.Settings
import androidx.activity.ComponentActivity
import androidx.activity.SystemBarStyle
import androidx.activity.compose.BackHandler
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.compose.setContent
import androidx.activity.enableEdgeToEdge
import androidx.activity.result.contract.ActivityResultContracts
import androidx.activity.viewModels
import androidx.compose.animation.AnimatedContent
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.WindowInsetsSides
import androidx.compose.foundation.layout.asPaddingValues
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.imePadding
import androidx.compose.foundation.layout.navigationBars
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.only
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.safeDrawing
import androidx.compose.foundation.layout.windowInsetsPadding
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.outlined.Home
import androidx.compose.material.icons.outlined.MoreHoriz
import androidx.compose.material.icons.outlined.Route
import androidx.compose.material.icons.outlined.Tune
import androidx.compose.material.icons.rounded.Home
import androidx.compose.material.icons.rounded.MoreHoriz
import androidx.compose.material.icons.rounded.Route
import androidx.compose.material.icons.rounded.Tune
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.LocalContentColor
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.SnackbarHostState
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.SideEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.saveable.rememberSaveableStateHolder
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.toArgb
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.unit.dp
import androidx.core.content.ContextCompat
import androidx.core.content.FileProvider
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import io.concordsurge.core.tile.VpnConsent
import io.concordsurge.scripting.host.ScriptingHostRegistry
import io.concordsurge.scripting.storage.ScriptingPaths
import io.concordsurge.scripting.ui.ScriptingManagerScreen
import io.concordsurge.shared.model.VpnConsentDenialKind
import io.concordsurge.shared.model.VpnRunState
import io.concordsurge.ui.AppTab
import io.concordsurge.ui.ConcordSnackbarHost
import io.concordsurge.ui.ConfigureScreen
import io.concordsurge.ui.DashboardScreen
import io.concordsurge.ui.LocalListBottomPadding
import io.concordsurge.ui.LocalMessages
import io.concordsurge.ui.LocalPortDialog
import io.concordsurge.ui.MainViewModel
import io.concordsurge.ui.MoreScreen
import io.concordsurge.ui.OverlayScreen
import io.concordsurge.ui.SurgeBottomBarPadding
import io.concordsurge.ui.SurgeDock
import io.concordsurge.ui.SurgeTab
import io.concordsurge.ui.overlayDepth
import io.concordsurge.ui.dns.DnsProbeDialog
import io.concordsurge.ui.dns.DnsScreen
// --- Package B ---
import io.concordsurge.ui.diagnostics.RouteTesterScreen
import io.concordsurge.ui.stats.TrafficStatsScreen
import io.concordsurge.ui.editor.YamlEditorScreen
import io.concordsurge.ui.logs.LogsScreen
import io.concordsurge.ui.mitm.HttpExchangeDetailScreen
import io.concordsurge.ui.mitm.MitmManagerScreen
import io.concordsurge.ui.mitm.ModuleArgumentsScreen
import io.concordsurge.ui.mitm.ModulesScreen
import io.concordsurge.ui.mitm.NetworkScriptsScreen
import io.concordsurge.ui.mitm.RewriteManagerScreen
import io.concordsurge.ui.profiles.ProfileHistoryDiffScreen
import io.concordsurge.ui.profiles.ProfileHistoryScreen
import io.concordsurge.ui.profiles.ProfilesScreen
import io.concordsurge.ui.profiles.SubscriptionUpdateConfirmScreen
import io.concordsurge.ui.providers.ProvidersScreen
import io.concordsurge.ui.proxies.LinkImportDialog
import io.concordsurge.ui.proxies.NodeEditorScreen
import io.concordsurge.ui.proxies.ProxiesScreen
import io.concordsurge.ui.proxies.ProxyConfigScreen
import io.concordsurge.ui.proxies.ProxyGroupEditorScreen
import io.concordsurge.ui.requests.RequestDetailScreen
import io.concordsurge.ui.requests.RequestsScreen
import io.concordsurge.ui.rules.RulesScreen
import io.concordsurge.ui.settings.AppUpdateScreen
import io.concordsurge.ui.settings.BackupRestoreScreen
import io.concordsurge.ui.settings.ControllerSettingsScreen
import io.concordsurge.ui.settings.PerAppProxyScreen
import io.concordsurge.ui.stats.PolicyStatsScreen
import io.concordsurge.ui.tailscale.TailscaleScreen
import io.concordsurge.ui.theme.ConcordSurgeTheme
import io.concordsurge.ui.theme.LocalReducedMotion
import io.concordsurge.ui.theme.SurgeMotion
import io.concordsurge.ui.theme.isDark

class MainActivity : ComponentActivity() {

    private val viewModel: MainViewModel by viewModels()

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        handleNavigationIntent(intent)
        setContent {
            val theme by viewModel.themeState.collectAsStateWithLifecycle()
            val dark = theme.mode.isDark()
            ConcordSurgeTheme(dark = dark, palette = theme.palette) {
                val canvas = MaterialTheme.colorScheme.background.toArgb()
                SideEffect {
                    val bars = if (dark) {
                        SystemBarStyle.dark(Color.TRANSPARENT)
                    } else {
                        SystemBarStyle.light(Color.TRANSPARENT, Color.TRANSPARENT)
                    }
                    enableEdgeToEdge(statusBarStyle = bars, navigationBarStyle = bars)
                    window.setBackgroundDrawable(ColorDrawable(canvas))
                }
                ConcordSurgeApp(viewModel = viewModel)
            }
        }
    }

    override fun onNewIntent(intent: Intent) {
        super.onNewIntent(intent)
        setIntent(intent)
        handleNavigationIntent(intent)
    }

    private fun handleNavigationIntent(intent: Intent?) {
        val profileId = intent?.getStringExtra(EXTRA_PROFILE_HISTORY_ID)?.trim().orEmpty()
        if (profileId.isNotEmpty()) {
            intent?.removeExtra(EXTRA_PROFILE_HISTORY_ID)
            viewModel.openProfileHistory(profileId = profileId, returnTo = OverlayScreen.None)
        }
    }

    override fun onStart() {
        super.onStart()
        viewModel.setUiVisible(true)
        viewModel.refreshInstallPermissionState()
    }

    override fun onStop() {
        viewModel.setUiVisible(false)
        super.onStop()
    }

    override fun onTrimMemory(level: Int) {
        super.onTrimMemory(level)
        if (level >= ComponentCallbacks2.TRIM_MEMORY_UI_HIDDEN) {
            viewModel.clearExchangeBodies()
        }
        viewModel.onTrimMemory(level)
    }
    companion object {
        /** Intent extra allowing deep-linking directly to a profile's version history screen. */
        const val EXTRA_PROFILE_HISTORY_ID = io.concordsurge.shared.model.EXTRA_PROFILE_HISTORY_ID
    }
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable
private fun ConcordSurgeApp(viewModel: MainViewModel) {
    val state by viewModel.uiState.collectAsStateWithLifecycle()
    val context = LocalContext.current
    val messages = remember { SnackbarHostState() }
    var addNodeOpen by remember { mutableStateOf(false) }

    val requestVpn = rememberVpnConsentRequest(
        onGranted = viewModel::startVpn,
        onDenied = { denial ->
            if (denial.kind == VpnConsentDenialKind.CANCELLED) {
                viewModel.showToast(denial.message)
            } else {
                viewModel.setVpnConsentDenial(denial)
            }
        },
        onUnavailable = { viewModel.showToast("系统没有提供 VPN 授权界面：${it.message}") },
    )

    fun openVpnSettings() {
        runCatching { context.startActivity(Intent(Settings.ACTION_VPN_SETTINGS)) }
            .onFailure { viewModel.showToast("系统没有提供 VPN 设置页面") }
    }

    fun openAppDetails() {
        runCatching {
            context.startActivity(
                Intent(Settings.ACTION_APPLICATION_DETAILS_SETTINGS, Uri.parse("package:${context.packageName}")),
            )
        }.onFailure { viewModel.showToast("无法打开应用详情") }
    }

    fun disableBatteryOptimization() {
        if (state.batteryUnrestricted) {
            viewModel.showToast("电池优化已经关闭")
            return
        }
        // The first asks directly, the second is a list to look the app up in.
        listOf(
            Intent(Settings.ACTION_REQUEST_IGNORE_BATTERY_OPTIMIZATIONS, Uri.parse("package:${context.packageName}")),
            Intent(Settings.ACTION_IGNORE_BATTERY_OPTIMIZATION_SETTINGS),
        ).firstOrNull { runCatching { context.startActivity(it) }.isSuccess } ?: openAppDetails()
    }

    fun openNotificationSettings() {
        runCatching {
            context.startActivity(
                Intent(Settings.ACTION_APP_NOTIFICATION_SETTINGS)
                    .putExtra(Settings.EXTRA_APP_PACKAGE, context.packageName),
            )
        }.onFailure { viewModel.showToast("无法打开通知设置") }
    }

    val notificationPermissionLauncher = rememberLauncherForActivityResult(
        contract = ActivityResultContracts.RequestPermission(),
    ) { granted ->
        // Without it the VPN works all the same; the dashboard keeps a hint about the consequences.
        viewModel.setNotificationsEnabled(granted)
        requestVpn.afterPermissionDialog()
    }

    val importYamlLauncher = rememberLauncherForActivityResult(
        contract = ActivityResultContracts.OpenDocument(),
    ) { uri: Uri? ->
        if (uri != null) viewModel.importProfileFrom(uri)
    }

    val importModuleLauncher = rememberLauncherForActivityResult(
        contract = ActivityResultContracts.OpenDocument(),
    ) { uri: Uri? ->
        if (uri != null) viewModel.importMitmModuleFromUri(uri)
    }

    // --- Package D ---
    var exportProfileId by rememberSaveable { mutableStateOf<String?>(null) }
    val exportProfileYamlLauncher = rememberLauncherForActivityResult(
        contract = ActivityResultContracts.CreateDocument("application/x-yaml"),
    ) { uri: Uri? ->
        val id = exportProfileId
        exportProfileId = null
        if (uri != null) {
            if (id != null) {
                viewModel.exportProfileYamlToUri(id, uri)
            } else {
                viewModel.showToast("导出配置标识已丢失，请重新选择导出")
            }
        }
    }

    fun exportProfileYaml(profileId: String, profileName: String) {
        exportProfileId = profileId
        val defaultName = profileName.trim().ifEmpty { "profile" }
            .let { if (it.endsWith(".yaml", true) || it.endsWith(".yml", true)) it else "$it.yaml" }
        runCatching { exportProfileYamlLauncher.launch(defaultName) }
            .onFailure {
                exportProfileId = null
                viewModel.showToast("系统没有提供文件保存器")
            }
    }

    fun shareProfileYaml(profileId: String, profileName: String) {
        viewModel.prepareProfileShareFile(profileId, profileName) { file ->
            runCatching {
                val uri = FileProvider.getUriForFile(context, "${context.packageName}.fileprovider", file)
                val intent = Intent(Intent.ACTION_SEND).apply {
                    type = "text/yaml"
                    putExtra(Intent.EXTRA_STREAM, uri)
                    putExtra(Intent.EXTRA_SUBJECT, file.name)
                    addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
                }
                context.startActivity(Intent.createChooser(intent, "分享配置 YAML"))
            }.onFailure { viewModel.showToast("无法打开系统分享：${it.message}") }
        }
    }

    fun openExternalUrl(url: String) {
        runCatching {
            context.startActivity(Intent(Intent.ACTION_VIEW, Uri.parse(url)))
        }.onFailure { viewModel.showToast("无法打开链接") }
    }

    fun pickYamlFile() {
        runCatching {
            importYamlLauncher.launch(arrayOf("text/*", "application/x-yaml", "application/yaml", "*/*"))
        }.onFailure { viewModel.showToast("系统没有提供文件选择器") }
    }

    fun pickModuleFile() {
        runCatching {
            importModuleLauncher.launch(arrayOf("text/*", "*/*"))
        }.onFailure { viewModel.showToast("系统没有提供文件选择器") }
    }

    fun toggleVpn() {
        if (state.status.state == VpnRunState.RUNNING) {
            viewModel.stopVpn()
            return
        }
        val needsPermission = Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU &&
            ContextCompat.checkSelfPermission(context, Manifest.permission.POST_NOTIFICATIONS) !=
            PackageManager.PERMISSION_GRANTED
        if (needsPermission) {
            runCatching { notificationPermissionLauncher.launch(Manifest.permission.POST_NOTIFICATIONS) }
                .onFailure { requestVpn.now() }
        } else {
            requestVpn.now()
        }
    }

    LaunchedEffect(state.snackbarMessage) {
        val msg = state.snackbarMessage ?: return@LaunchedEffect
        messages.showSnackbar(msg)
        viewModel.consumeSnackbar(msg)
    }

    BackHandler(enabled = state.overlay != OverlayScreen.None) {
        viewModel.navigateBack()
    }

    // A page opened on top replaces the tabs: they get their scroll position and choices back after it.
    val pages = rememberSaveableStateHolder()

    CompositionLocalProvider(
        LocalMessages provides messages,
        LocalContentColor provides MaterialTheme.colorScheme.onBackground,
    ) {
        Box(
            modifier = Modifier
                .fillMaxSize()
                .background(MaterialTheme.colorScheme.background)
                // Forms need the room above the keyboard; the tabs keep their bar below it.
                .then(if (state.overlay != OverlayScreen.None) Modifier.imePadding() else Modifier),
        ) {
            val reducedMotion = LocalReducedMotion.current
            AnimatedContent(
                targetState = state.overlay,
                transitionSpec = {
                    SurgeMotion.pushPopTransition(
                        push = overlayDepth(targetState) >= overlayDepth(initialState),
                        reducedMotion = reducedMotion,
                    )
                },
                contentKey = { it::class },
                label = "overlayTransition",
            ) { overlay ->
                when (overlay) {
                    OverlayScreen.Requests -> pages.SaveableStateProvider("requests") {
                        RequestsScreen(
                            state = state,
                            appInfoCache = viewModel.appInfoCache,
                            availableTargets = state.rulesOverview.availableTargets,
                            mitmEnabled = state.mitmConfig.enable || state.status.mitmCapture,
                            onQueryChange = viewModel::updateRequestQuery,
                            onFilterModeChange = viewModel::updateRequestFilterMode,
                            onFilterExcludeToggle = viewModel::toggleRequestFilterExcluded,
                            onClearFilters = viewModel::clearRequestFilters,
                            onTogglePause = viewModel::toggleRequestsPaused,
                            onClearHistory = viewModel::clearHistory,
                            // --- Package C ---
                            onCloseConnection = viewModel::closeConnection,
                            onCloseAllConnections = viewModel::closeAllConnections,
                            onCloseConnections = viewModel::closeConnections,
                            onCopied = viewModel::showToast,
                            onSelectRequest = viewModel::openRequestDetail,
                            onAddQuickRule = viewModel::addQuickRule,
                            onAddTemporaryRule = viewModel::addTemporaryRule,
                            onBypassApp = viewModel::bypassApp,
                            onBack = viewModel::navigateBack,
                        )
                    }

                    is OverlayScreen.RequestDetail -> {
                    val detail = keepLast(state.detailRequest, overlay.requestId)
                    if (detail != null) {
                        RequestDetailScreen(
                            record = detail,
                            associatedDns = state.detailDns,
                            exchanges = state.detailExchanges,
                            exchangesLoading = state.detailExchangesLoading,
                            appInfoCache = viewModel.appInfoCache,
                            availableTargets = state.rulesOverview.availableTargets,
                            mitmEnabled = state.mitmConfig.enable || state.status.mitmCapture,
                            // --- Package C ---
                            mitmTrusted = state.status.mitmTrusted || state.mitmTrust.trusted,
                            onEnableMitmForHost = viewModel::enableMitmForHost,
                            onBack = viewModel::navigateBack,
                            onCloseConnection = viewModel::closeConnection,
                            onAddQuickRule = viewModel::addQuickRule,
                            onAddTemporaryRule = viewModel::addTemporaryRule,
                            onBypassApp = viewModel::bypassApp,
                            onProbeDns = viewModel::openDnsProbeDialog,
                            onOpenExchange = viewModel::openExchangeDetail,
                            onCopied = viewModel::showToast,
                        )
                    } else {
                        LaunchedEffect(Unit) { viewModel.navigateBack() }
                    }
                }

                OverlayScreen.MitmManager -> pages.SaveableStateProvider("mitm") {
                    MitmManagerScreen(
                        state = state,
                        memory = viewModel.memory,
                        onBack = viewModel::navigateBack,
                        onToggleCapture = viewModel::setMitmCapture,
                        onSaveMitmConfig = viewModel::saveMitmConfig,
                        // --- Package C ---
                        onToggleH2 = viewModel::setMitmH2,
                        onOpenRewrites = { viewModel.openRewriteManager() },
                        onOpenNetworkScripts = viewModel::openNetworkScripts,
                        onExportFilteredHar = viewModel::exportFilteredMitmHar,
                        onRecheckTrust = viewModel::recheckMitmTrust,
                        onGenerateCa = viewModel::generateMitmCa,
                        onExportCa = viewModel::exportMitmCa,
                        onSearchGlobalExchanges = viewModel::searchGlobalMitmExchanges,
                        onOpenExchange = viewModel::openExchangeDetail,
                    )
                }

                // --- Package C ---
                is OverlayScreen.RewriteManager -> {
                    RewriteManagerScreen(
                        config = state.mitmRewriteConfig,
                        loaded = state.mitmRewriteLoaded,
                        configVersion = state.mitmRewriteConfigVersion,
                        lastSavedVersion = state.mitmRewriteSavedVersion,
                        saving = state.mitmRewriteSaving,
                        validating = state.mitmRewriteValidating,
                        validationOutput = state.mitmRewriteValidation,
                        initialSeed = state.pendingRewriteSeed,
                        onConsumeSeed = viewModel::consumeRewriteSeed,
                        onBack = viewModel::navigateBack,
                        onValidate = viewModel::validateMitmRewrites,
                        onSave = viewModel::saveMitmRewrites,
                        onClearValidation = viewModel::clearMitmRewriteValidation,
                        onOpenEditor = viewModel::openYamlEditor,
                    )
                }

                is OverlayScreen.NetworkScripts -> {
                    NetworkScriptsScreen(
                        overview = state.networkScripts,
                        loading = state.networkScriptsLoading,
                        runningScriptName = state.runningScriptName,
                        lastRunOutput = state.lastScriptRunOutput,
                        onBack = viewModel::navigateBack,
                        onRefresh = viewModel::refreshNetworkScripts,
                        onRunScript = viewModel::runNetworkScript,
                        onClearRunOutput = viewModel::clearScriptRunOutput,
                        onCopied = viewModel::showToast,
                    )
                }

                OverlayScreen.Modules -> {
                    val engineRunning = state.status.state == VpnRunState.RUNNING ||
                        state.status.localProxy == VpnRunState.RUNNING ||
                        state.status.engine.state == "running"
                    val proxyReady = engineRunning &&
                        (state.status.internalProxyPort in 1..65535 || state.status.engine.listeners.isNotEmpty())
                    ModulesScreen(
                        overview = state.mitmModules,
                        busy = state.mitmModulesBusy,
                        iconCache = viewModel.moduleIconCache,
                        proxyActive = proxyReady,
                        moduleArguments = state.moduleArguments,
                        // --- Package C ---
                        moduleView = state.mitmModuleView,
                        moduleViewLoading = state.mitmModuleViewLoading,
                        modulePolicy = state.mitmRewriteConfig.modulePolicy,
                        availablePolicyTargets = state.rulesOverview.availableTargets,
                        pendingConsentModule = state.pendingConsentModule,
                        onBack = viewModel::navigateBack,
                        onInstallFromUrl = viewModel::installMitmModuleFromUrl,
                        onInstallFromText = viewModel::installMitmModuleFromText,
                        onImportLocalFile = ::pickModuleFile,
                        onToggleEnabled = viewModel::requestToggleMitmModule,
                        onConfirmConsentEnable = viewModel::confirmConsentEnableModule,
                        onDismissConsentEnable = viewModel::dismissConsentEnableModule,
                        onUpdateModule = viewModel::updateMitmModule,
                        onDeleteModule = viewModel::deleteMitmModule,
                        onLoadModuleArguments = viewModel::loadMitmModuleArguments,
                        onClearModuleArguments = viewModel::clearMitmModuleArguments,
                        onOpenModuleArguments = viewModel::openMitmModuleArguments,
                        onLoadModuleView = viewModel::loadMitmModuleView,
                        onClearModuleView = viewModel::clearMitmModuleView,
                        onSaveModulePolicy = viewModel::saveModulePolicy,
                        onOpenNetworkScripts = viewModel::openNetworkScripts,
                        onOpenEditor = viewModel::openYamlEditor,
                    )
                }

                is OverlayScreen.ModuleArguments -> {
                    val activeArgs = keepLast(
                        state.moduleArguments?.takeIf { it.moduleName == overlay.moduleName },
                        overlay.moduleName,
                    )
                    ModuleArgumentsScreen(
                        moduleTitle = overlay.moduleTitle,
                        state = activeArgs,
                        loading = state.moduleArgumentsLoading && activeArgs == null,
                        saving = state.moduleArgumentsSaving,
                        saveError = state.moduleArgumentsSaveError,
                        onBack = viewModel::navigateBack,
                        onSave = { values -> viewModel.saveMitmModuleArguments(overlay.moduleName, values) },
                    )
                }

                OverlayScreen.Scripting -> {
                    LaunchedEffect(viewModel.scriptingHost) {
                        ScriptingHostRegistry.register(viewModel.scriptingHost)
                    }
                    ScriptingManagerScreen(
                        host = viewModel.scriptingHost,
                        onBack = viewModel::navigateBack,
                    )
                }

                OverlayScreen.ProxyConfig -> {
                    val rttHistory by viewModel.rttHistory.collectAsStateWithLifecycle()
                    ProxyConfigScreen(
                        state = state,
                        policyStats = viewModel.policyStats,
                        onBack = viewModel::navigateBack,
                        onAddNodeManual = { viewModel.openNodeEditor(null, false) },
                        onEditNode = { viewModel.openNodeEditor(it, false) },
                        onAddGroup = { viewModel.openGroupEditor(null) },
                        onEditGroup = { viewModel.openGroupEditor(it) },
                        onDuplicateNode = viewModel::duplicateNode,
                        onDeleteNode = viewModel::deleteNode,
                        onLoadNodeReferences = viewModel::loadNodeReferences,
                        onCopyNodeConfigLine = viewModel::copyNodeConfigLine,
                        onEncodeNodeLink = viewModel::encodeNodeShareLink,
                        onTestSingleProxy = viewModel::testSingleProxy,
                        onRefreshPolicyStats = viewModel::refreshPolicyStatsNow,
                        onLookupDns = viewModel::lookupDnsForDiagnostics,
                        onProbeOutboundIp = viewModel::probeOutboundIpForDiagnostics,
                        onProbeHttp = viewModel::probeHttpForDiagnostics,
                        // --- Package B ---
                        onProbeServices = viewModel::probeServicesForDiagnostics,
                        onOpenProviders = viewModel::openProviders,
                        onOpenEditor = viewModel::openYamlEditor,
                        onToast = viewModel::showToast,
                        rttHistory = rttHistory,
                    )
                }

                OverlayScreen.DnsManager -> pages.SaveableStateProvider("dns") {
                    DnsScreen(
                        state = state,
                        availableTargets = state.rulesOverview.availableTargets,
                        mitmEnabled = state.mitmConfig.enable || state.status.mitmCapture,
                        onQueryChange = viewModel::updateDnsQuery,
                        onFilterModeChange = viewModel::updateDnsFilterMode,
                        onOpenProbeDialog = viewModel::openDnsProbeDialog,
                        onClearDnsCache = viewModel::clearDnsCache,
                        onFlushFakeIp = viewModel::flushFakeIp,
                        onClearHistory = viewModel::clearHistory,
                        onDismissHint = viewModel::dismissDnsHint,
                        onSaveDnsConfig = viewModel::saveDnsConfig,
                        onTestDnsUpstream = viewModel::testDnsUpstream,
                        onOpenYamlEditor = viewModel::openYamlEditor,
                        onAddQuickRule = viewModel::addQuickRule,
                        onAddTemporaryRule = viewModel::addTemporaryRule,
                        onCopied = viewModel::showToast,
                        onBack = viewModel::navigateBack,
                    )
                }

                is OverlayScreen.ExchangeDetail -> {
                    val detailForId = state.exchangeDetail?.takeIf { it.summary.id == overlay.exchangeId }
                    val matchesId = state.exchangeDetailId == overlay.exchangeId
                    HttpExchangeDetailScreen(
                        exchangeId = overlay.exchangeId,
                        detail = keepLast(detailForId, overlay.exchangeId),
                        loading = if (matchesId) state.exchangeDetailLoading else true,
                        requestBody = keepLast(state.exchangeRequestBody.takeIf { matchesId }, overlay.exchangeId),
                        responseBody = keepLast(state.exchangeResponseBody.takeIf { matchesId }, overlay.exchangeId),
                        requestBodyLoading = if (matchesId) state.exchangeRequestBodyLoading else false,
                        responseBodyLoading = if (matchesId) state.exchangeResponseBodyLoading else false,
                        onBack = viewModel::navigateBack,
                        onLoadBody = viewModel::loadExchangeBody,
                        onCopied = viewModel::showToast,
                        onClearBodies = viewModel::clearExchangeBodies,
                        // --- Package C ---
                        onCreateRewriteFromExchange = { seed -> viewModel.openRewriteManager(seed) },
                    )
                }

                is OverlayScreen.NodeEditor -> {
                    NodeEditorScreen(
                        originalName = overlay.originalName,
                        initialYamlMode = overlay.initialYamlMode,
                        editData = state.nodeEditData,
                        loading = state.nodeEditLoading,
                        saving = state.nodeSaving,
                        saveError = state.nodeSaveError,
                        onBack = viewModel::navigateBack,
                        onImportLinks = viewModel::openLinkImportDialog,
                        onSavePatch = viewModel::saveNodeFromPatch,
                        onSaveYaml = viewModel::saveNodeFromYaml,
                    )
                }

                is OverlayScreen.GroupEditor -> {
                    ProxyGroupEditorScreen(
                        originalName = overlay.originalName,
                        editData = state.groupEditData,
                        loading = state.groupEditLoading,
                        saving = state.groupSaving,
                        saveError = state.groupSaveError,
                        onBack = viewModel::navigateBack,
                        onSave = viewModel::saveProxyGroup,
                        onDelete = viewModel::deleteProxyGroup,
                    )
                }

                OverlayScreen.RulesManager -> {
                    RulesScreen(
                        overview = state.rulesOverview,
                        saving = state.rulesSaving,
                        onBack = viewModel::navigateBack,
                        onSaveRules = viewModel::saveRulesList,
                        // --- Package C ---
                        onAddTemporaryRule = viewModel::addTemporaryRule,
                        onSetTemporaryRules = viewModel::setTemporaryRules,
                        onOpenEditor = viewModel::openYamlEditor,
                        // --- Package B ---
                        onOpenRouteTester = viewModel::openRouteTester,
                    )
                }

                OverlayScreen.Providers -> {
                    ProvidersScreen(
                        result = state.providers,
                        busyWith = state.providerBusy,
                        onBack = viewModel::navigateBack,
                        onUpdate = viewModel::updateProvider,
                        onUpdateAll = viewModel::updateAllProviders,
                        onHealthCheck = viewModel::healthCheckProvider,
                    )
                }

                OverlayScreen.ProfilesManager -> {
                    ProfilesScreen(
                        profiles = state.profiles,
                        busy = state.profilesBusy,
                        onBack = viewModel::navigateBack,
                        onCreateBlank = viewModel::createBlankProfile,
                        onImportSubscription = viewModel::importSubscription,
                        onUpdateSubscription = viewModel::updateSubscription,
                        onImportLocalFile = ::pickYamlFile,
                        onImportPastedYaml = viewModel::importLocalProfile,
                        onSwitchProfile = viewModel::switchProfile,
                        onEditFullYaml = { id, name -> viewModel.openYamlEditorForProfile(id, name) },
                        onOpenHistory = { id, name -> viewModel.openProfileHistory(id, name) },
                        onRenameProfile = viewModel::renameProfile,
                        onDuplicateProfile = viewModel::duplicateProfile,
                        onDeleteProfile = viewModel::deleteProfile,
                        // --- Package D ---
                        autoUpdateConfig = state.settings?.settings?.subscriptionAutoUpdate
                            ?: io.concordsurge.shared.model.SubscriptionAutoUpdateConfig(),
                        onSetAutoUpdate = viewModel::setSubscriptionAutoUpdate,
                        onExportProfileYaml = ::exportProfileYaml,
                        onShareProfileYaml = ::shareProfileYaml,
                        onOpenWebPage = ::openExternalUrl,
                    )
                }

                is OverlayScreen.ProfileHistory -> {
                    val matchedProfile = state.profiles.firstOrNull { it.id == overlay.profileId }
                    val resolvedName = overlay.profileName.ifBlank { matchedProfile?.name.orEmpty() }
                    val inHistoryFlow = state.overlay is OverlayScreen.ProfileHistory ||
                        state.overlay is OverlayScreen.ProfileHistoryDiff
                    val entries = keepLast(
                        state.profileHistoryEntries.takeIf { inHistoryFlow },
                        overlay.profileId,
                    ).orEmpty()
                    ProfileHistoryScreen(
                        profileName = resolvedName,
                        entries = entries,
                        loading = if (inHistoryFlow) state.profileHistoryLoading else false,
                        error = if (inHistoryFlow) state.profileHistoryError else null,
                        onBack = viewModel::navigateBack,
                        onSelectVersion = { entry ->
                            viewModel.openProfileHistoryDiff(
                                profileId = overlay.profileId,
                                profileName = resolvedName,
                                versionId = entry.id,
                            )
                        },
                    )
                }

                is OverlayScreen.ProfileHistoryDiff -> {
                    val matchedProfile = state.profiles.firstOrNull { it.id == overlay.profileId }
                    val resolvedName = overlay.profileName.ifBlank { matchedProfile?.name.orEmpty() }
                    val isSubscription = !matchedProfile?.sourceUrl.isNullOrBlank()
                    ProfileHistoryDiffScreen(
                        profileName = resolvedName,
                        isSubscription = isSubscription,
                        diff = keepLast(state.profileHistoryDiff, "${overlay.profileId}:${overlay.versionId}"),
                        loading = state.profileHistoryDiffLoading,
                        rollingBack = state.profileHistoryRollingBack,
                        onBack = viewModel::navigateBack,
                        onConfirmRollback = { versionId ->
                            viewModel.rollbackProfileHistory(overlay.profileId, versionId)
                        },
                    )
                }

                is OverlayScreen.SubscriptionUpdateConfirm -> {
                    val preview = keepLast(
                        state.pendingSubPreview?.takeIf { it.profileId == overlay.profileId },
                        overlay.profileId,
                    )
                    SubscriptionUpdateConfirmScreen(
                        preview = preview,
                        loading = state.pendingSubLoading && preview == null,
                        confirming = state.pendingSubConfirming,
                        onCancel = { viewModel.cancelPendingSubscriptionUpdate(overlay.profileId) },
                        onConfirm = { viewModel.confirmPendingSubscriptionUpdate(overlay.profileId) },
                    )
                }

                is OverlayScreen.YamlEditor -> {
                    val source = keepLast(state.editor, overlay)
                    if (source != null) {
                        YamlEditorScreen(
                            source = source,
                            saving = state.editorSaving,
                            saveError = state.editorError,
                            onBack = viewModel::navigateBack,
                            onClearError = viewModel::clearEditorError,
                            onSave = viewModel::saveEditorYaml,
                            onMessage = viewModel::showToast,
                        )
                    } else {
                        LaunchedEffect(Unit) { viewModel.navigateBack() }
                    }
                }

                OverlayScreen.PerAppProxy -> {
                    PerAppProxyScreen(
                        saved = state.settings?.settings?.perApp,
                        apps = state.installedApps,
                        saving = state.perAppSaving,
                        vpnRunning = state.status.state == VpnRunState.RUNNING,
                        appInfoCache = viewModel.appInfoCache,
                        onBack = viewModel::navigateBack,
                        onSave = viewModel::savePerAppConfig,
                    )
                }

                OverlayScreen.Logs -> {
                    LogsScreen(
                        logs = state.logs,
                        dropped = state.logsDropped,
                        connected = state.ipcConnected,
                        onBack = viewModel::navigateBack,
                        onClear = viewModel::clearLogs,
                        onCopied = viewModel::showToast,
                    )
                }

                is OverlayScreen.Tailscale -> {
                    TailscaleScreen(
                        state = state,
                        onBack = viewModel::navigateBack,
                        onSaveConfig = viewModel::saveTailscaleConfig,
                        onLogin = viewModel::tailscaleLogin,
                        onLogout = viewModel::tailscaleLogout,
                        onPingPeer = viewModel::pingTailscalePeer,
                        onStartVpn = ::toggleVpn,
                        onOpenControllerSettings = viewModel::openControllerSettings,
                        onToast = viewModel::showToast,
                    )
                }

                is OverlayScreen.ControllerSettings -> {
                    ControllerSettingsScreen(
                        state = state.controllerState,
                        busy = state.controllerBusy,
                        onBack = viewModel::navigateBack,
                        onUpdateConfig = viewModel::updateControllerConfig,
                        onRegenerateToken = viewModel::regenerateControllerToken,
                        onOpenTailscale = viewModel::openTailscale,
                        onToast = viewModel::showToast,
                    )
                }

                is OverlayScreen.AppUpdate -> {
                    AppUpdateScreen(
                        updateState = state.appUpdate,
                        onBack = viewModel::navigateBack,
                        onCheckNow = { viewModel.checkForAppUpdate(silent = false) },
                        onDownloadRelease = viewModel::downloadAppUpdate,
                        onCancelDownload = viewModel::cancelAppUpdateDownload,
                        onInstallReady = viewModel::installReadyApk,
                        onOpenInstallPermission = {
                            runCatching { context.startActivity(viewModel.updateManager.buildInstallPermissionIntent()) }
                                .onFailure { viewModel.showToast("无法打开系统安装权限设置") }
                        },
                        onSaveConfig = viewModel::saveUpdateConfig,
                    )
                }

                // --- Package D ---
                is OverlayScreen.BackupRestore -> {
                    BackupRestoreScreen(
                        busy = state.backupBusy,
                        ipcConnected = state.ipcConnected,
                        lastMessage = state.backupLastMessage,
                        onBack = viewModel::navigateBack,
                        onPrepareExportBackup = viewModel::prepareBackupExport,
                        onCompleteExportBackup = viewModel::completePendingBackupExport,
                        onInspectBackupEncrypted = viewModel::inspectBackupEncrypted,
                        onRestoreBackup = viewModel::restoreFullBackupFromUri,
                        onToast = viewModel::showToast,
                    )
                }

                is OverlayScreen.PolicyStats -> {
                    PolicyStatsScreen(
                        statsFlow = viewModel.policyStats,
                        appInfoCache = viewModel.appInfoCache,
                        availableTargets = state.rulesOverview.availableTargets,
                        rulesOverview = state.rulesOverview,
                        perAppConfig = state.settings?.settings?.perApp ?: io.concordsurge.shared.model.PerAppConfig(),
                        mitmEnabled = state.mitmConfig.enable || state.status.mitmCapture,
                        onBack = viewModel::navigateBack,
                        onResetStats = viewModel::resetPolicyStats,
                        onInspectRequests = viewModel::openRequestsFiltered,
                        onAddPermanentRule = viewModel::addQuickRule,
                        onAddTemporaryRule = viewModel::addTemporaryRule,
                        onBypassApp = viewModel::bypassApp,
                    )
                }

                // --- Package B ---
                is OverlayScreen.RouteTester -> {
                    RouteTesterScreen(
                        installedApps = state.installedApps,
                        appInfoCache = viewModel.appInfoCache,
                        availableTargets = state.rulesOverview.availableTargets,
                        mitmEnabled = state.mitmConfig.enable || state.status.mitmCapture,
                        onBack = viewModel::navigateBack,
                        onMatchRoute = viewModel::matchRouteForTester,
                        onTraceDns = viewModel::traceDnsForTester,
                        onProbeHttp = viewModel::probeHttpForDiagnostics,
                        onAddPermanentRule = viewModel::addQuickRule,
                        onAddTemporaryRule = viewModel::addTemporaryRule,
                        onBypassApp = viewModel::bypassApp,
                    )
                }

                is OverlayScreen.TrafficStats -> {
                    TrafficStatsScreen(
                        report = state.usageReport,
                        selectedRange = state.usageRange,
                        loading = state.usageLoading,
                        appInfoCache = viewModel.appInfoCache,
                        onBack = viewModel::navigateBack,
                        onSelectRange = viewModel::selectUsageRange,
                        onRefresh = { viewModel.refreshUsageStats() },
                        onClearStats = viewModel::clearUsageStats,
                    )
                }

                OverlayScreen.None -> Box(Modifier.fillMaxSize()) {
                    val systemBar = WindowInsets.navigationBars.asPaddingValues().calculateBottomPadding()
                    CompositionLocalProvider(LocalListBottomPadding provides SurgeBottomBarPadding + systemBar) {
                        Box(
                            modifier = Modifier
                                .fillMaxSize()
                                .windowInsetsPadding(
                                    WindowInsets.safeDrawing.only(WindowInsetsSides.Top + WindowInsetsSides.Horizontal),
                                ),
                        ) {
                            pages.SaveableStateProvider(state.selectedTab.name) {
                                when (state.selectedTab) {
                                    AppTab.DASHBOARD -> DashboardScreen(
                                        state = state,
                                        traffic = viewModel.traffic,
                                        trafficHistory = viewModel.trafficHistory,
                                        memory = viewModel.memory,
                                        counts = viewModel.counts,
                                        policyStats = viewModel.policyStats,
                                        onToggleVpn = ::toggleVpn,
                                        onOpenProfilesManager = viewModel::openProfilesManager,
                                        onOpenPolicyStats = viewModel::openPolicyStats,
                                        // --- Package B ---
                                        onOpenTrafficStats = viewModel::openTrafficStats,
                                        onOpenTailscale = viewModel::openTailscale,
                                        onSelectMode = viewModel::setMode,
                                        onReleaseMemory = viewModel::releaseMemory,
                                        onClearDnsCache = viewModel::clearDnsCache,
                                        onShowAllWarnings = viewModel::showAllWarnings,
                                        onOpenNotificationSettings = ::openNotificationSettings,
                                        onDisableBatteryOptimization = ::disableBatteryOptimization,
                                        onOpenAppDetails = ::openAppDetails,
                                        onDismissBatteryHint = viewModel::dismissBatteryHint,
                                        onJumpToTab = viewModel::selectTab,
                                        onSetHomeCardVisible = viewModel::setHomeCardVisible,
                                        onMoveHomeCardUp = viewModel::moveHomeCardUp,
                                        onMoveHomeCardDown = viewModel::moveHomeCardDown,
                                        onResetHomeCardLayout = viewModel::resetHomeCardLayout,
                                    )

                                    AppTab.PROXIES -> {
                                        val rttHistory by viewModel.rttHistory.collectAsStateWithLifecycle()
                                        ProxiesScreen(
                                            state = state,
                                            policyStats = viewModel.policyStats,
                                            addSheetOpen = addNodeOpen,
                                            onAddSheetChange = { addNodeOpen = it },
                                            onOpenPolicyStats = viewModel::openPolicyStats,
                                            onOpenProviders = viewModel::openProviders,
                                            onSelectProxy = viewModel::selectProxy,
                                            onTestSingleProxy = viewModel::testSingleProxy,
                                            onRunBatchDelayTest = viewModel::runBatchDelayTest,
                                            onCancelDelayTest = viewModel::cancelDelayTest,
                                            onToggleSortByDelay = viewModel::toggleSortByDelay,
                                            onOpenNodeEditor = viewModel::openNodeEditor,
                                            onOpenGroupEditor = viewModel::openGroupEditor,
                                            onDuplicateNode = viewModel::duplicateNode,
                                            onDeleteNode = viewModel::deleteNode,
                                            onLoadNodeReferences = viewModel::loadNodeReferences,
                                            onOpenEditor = viewModel::openYamlEditor,
                                            onCopyNodeConfigLine = viewModel::copyNodeConfigLine,
                                            onEncodeNodeLink = viewModel::encodeNodeShareLink,
                                            onRefreshPolicyStats = viewModel::refreshPolicyStatsNow,
                                            onLookupDns = viewModel::lookupDnsForDiagnostics,
                                            onProbeOutboundIp = viewModel::probeOutboundIpForDiagnostics,
                                            onProbeHttp = viewModel::probeHttpForDiagnostics,
                                            // --- Package B ---
                                            onProbeServices = viewModel::probeServicesForDiagnostics,
                                            onOpenLinkImport = viewModel::openLinkImportDialog,
                                            onToast = viewModel::showToast,
                                            rttHistory = rttHistory,
                                        )
                                    }

                                    AppTab.CONFIGURE -> {
                                        val scriptCount = remember(state.overlay) {
                                            runCatching { ScriptingPaths.repository(context).listScripts().size }.getOrDefault(0)
                                        }
                                        ConfigureScreen(
                                            state = state,
                                            onOpenProfilesManager = viewModel::openProfilesManager,
                                            onOpenEditor = viewModel::openYamlEditor,
                                            onImportYaml = ::pickYamlFile,
                                            onOpenProxyConfig = viewModel::openProxyConfig,
                                            onOpenRulesManager = viewModel::openRulesManager,
                                            onOpenProviders = viewModel::openProviders,
                                            onOpenPerAppProxy = viewModel::openPerAppProxy,
                                            onOpenMitmManager = viewModel::openMitmManager,
                                            onOpenModulesManager = viewModel::openModulesManager,
                                            onOpenScripting = viewModel::openScripting,
                                            onToggleLocalProxy = viewModel::toggleLocalProxy,
                                            onSetLocalPort = viewModel::setLocalPort,
                                            scriptCount = scriptCount,
                                            // --- Package D ---
                                            onUpdateLanProxyConfig = viewModel::updateLanProxyConfig,
                                            onToast = viewModel::showToast,
                                        )
                                    }

                                    // Opens as pages of their own, see MainViewModel.selectTab.
                                    AppTab.REQUESTS, AppTab.DNS -> Unit

                                    AppTab.MORE -> MoreScreen(
                                        state = state,
                                        // --- Package B ---
                                        onOpenRouteTester = viewModel::openRouteTester,
                                        onOpenLogs = viewModel::openLogs,
                                        onSelectIpv6Mode = viewModel::setIpv6Mode,
                                        onSelectRejectDropMode = viewModel::setRejectDropMode,
                                        onSelectQuicBlockMode = viewModel::setQuicBlockMode,
                                        onSetSmartUrlTest = viewModel::setSmartUrlTest,
                                        onOpenControllerSettings = viewModel::openControllerSettings,
                                        onOpenVpnSettings = ::openVpnSettings,
                                        onSelectMemoryBudget = viewModel::setMemoryBudget,
                                        onDisableBatteryOptimization = ::disableBatteryOptimization,
                                        onOpenAppDetails = ::openAppDetails,
                                        onSetHistoryLimits = viewModel::setHistoryLimits,
                                        onResetTraffic = viewModel::resetTraffic,
                                        onClearHistory = viewModel::clearHistory,
                                        onSelectTheme = viewModel::setThemeMode,
                                        onSelectPalette = viewModel::setThemePalette,
                                        onOpenNotificationSettings = ::openNotificationSettings,
                                        onOpenAppUpdate = viewModel::openAppUpdate,
                                        // --- Package D ---
                                        onOpenBackupRestore = viewModel::openBackupRestore,
                                    )
                                }
                            }
                        }
                    }
                    SurgeDock(
                        tabs = DockTabItems,
                        selectedIndex = DockTabs.indexOfFirst { it.first == state.selectedTab },
                        onSelect = { viewModel.selectTab(DockTabs[it].first) },
                        modifier = Modifier.align(Alignment.BottomCenter),
                    )
                    ConcordSnackbarHost(
                        modifier = Modifier
                            .align(Alignment.BottomCenter)
                            .navigationBarsPadding()
                            .padding(bottom = 84.dp),
                    )
                }
            }
            }

            if (state.overlay != OverlayScreen.None) {
                ConcordSnackbarHost(
                    modifier = Modifier
                        .align(Alignment.BottomCenter)
                        .navigationBarsPadding(),
                )
            }
        }

        state.vpnConsentDenial?.let { denial ->
            VpnConsentDenialDialog(
                denial = denial,
                onRetry = {
                    viewModel.setVpnConsentDenial(null)
                    requestVpn.afterPermissionDialog()
                },
                onOpenVpnSettings = {
                    viewModel.setVpnConsentDenial(null)
                    openVpnSettings()
                },
                onOpenAppPermissions = {
                    viewModel.setVpnConsentDenial(null)
                    if (!VpnConsent.openAppPermissions(context)) viewModel.showToast("无法打开应用权限设置")
                },
                onDismiss = { viewModel.setVpnConsentDenial(null) },
            )
        }

        if (state.localPortPrompt) {
            LocalPortDialog(
                title = "配置没有本地代理端口",
                confirm = "写入并启动",
                busy = state.localPortSaving,
                onConfirm = viewModel::addLocalPortAndStart,
                onDismiss = viewModel::closeLocalPortPrompt,
            )
        }

        if (state.dnsProbeOpen) {
            DnsProbeDialog(
                initialDomain = state.dnsProbeInitialDomain,
                loading = state.dnsProbeLoading,
                result = state.dnsProbeResult,
                error = state.dnsProbeError,
                onDismiss = viewModel::closeDnsProbeDialog,
                onRunProbe = viewModel::runDnsProbe,
            )
        }

        if (state.linkImportOpen) {
            val overview = state.proxyOverview
            LinkImportDialog(
                availableGroups = overview.yamlGroupNames,
                defaultGroup = overview.groups
                    .firstOrNull { !it.name.equals("GLOBAL", true) && it.type.equals("select", true) }
                    ?.name
                    ?: overview.yamlGroupNames.firstOrNull(),
                loading = state.linkImportLoading,
                result = state.decodeLinksResult,
                onDismiss = viewModel::closeLinkImportDialog,
                onDecode = viewModel::decodeLinks,
                onImport = viewModel::importSelectedDecodedProxies,
            )
        }
    }
}

/**
 * [value], or the last one there was for the same [key]. Going back clears a page's data at once while
 * the page is still sliding out: without this it would blank mid-transition, and a page that leaves
 * when it has no data would go back a second time.
 */
@Composable
private fun <T : Any> keepLast(value: T?, key: Any?): T? {
    val last = remember(key) { mutableStateOf(value) }
    if (value != null) SideEffect { last.value = value }
    return value ?: last.value
}

internal val DockTabs: List<Pair<AppTab, SurgeTab>> = listOf(
    AppTab.DASHBOARD to SurgeTab(AppTab.DASHBOARD.label, Icons.Outlined.Home, Icons.Rounded.Home),
    AppTab.PROXIES to SurgeTab(AppTab.PROXIES.label, Icons.Outlined.Route, Icons.Rounded.Route),
    AppTab.CONFIGURE to SurgeTab(AppTab.CONFIGURE.label, Icons.Outlined.Tune, Icons.Rounded.Tune),
    AppTab.MORE to SurgeTab(AppTab.MORE.label, Icons.Outlined.MoreHoriz, Icons.Rounded.MoreHoriz),
)

private val DockTabItems: List<SurgeTab> = DockTabs.map { it.second }
