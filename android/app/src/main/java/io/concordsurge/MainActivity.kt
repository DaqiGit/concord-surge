package io.concordsurge

import android.Manifest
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
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.imePadding
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.outlined.Add
import androidx.compose.material.icons.outlined.Dashboard
import androidx.compose.material.icons.outlined.Dns
import androidx.compose.material.icons.outlined.Hub
import androidx.compose.material.icons.outlined.MoreHoriz
import androidx.compose.material.icons.outlined.SwapVert
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.NavigationBar
import androidx.compose.material3.NavigationBarItem
import androidx.compose.material3.Scaffold
import androidx.compose.material3.SnackbarHostState
import androidx.compose.material3.Text
import androidx.compose.material3.TopAppBar
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.SideEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveableStateHolder
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.toArgb
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontWeight
import androidx.core.app.NotificationManagerCompat
import androidx.core.content.ContextCompat
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import io.concordsurge.core.tile.VpnConsent
import io.concordsurge.shared.model.VpnConsentDenialKind
import io.concordsurge.shared.model.VpnRunState
import io.concordsurge.ui.AppTab
import io.concordsurge.ui.ConcordSnackbarHost
import io.concordsurge.ui.DashboardScreen
import io.concordsurge.ui.LocalMessages
import io.concordsurge.ui.LocalPortDialog
import io.concordsurge.ui.MainViewModel
import io.concordsurge.ui.MoreScreen
import io.concordsurge.ui.OverlayScreen
import io.concordsurge.ui.dns.DnsProbeDialog
import io.concordsurge.ui.dns.DnsScreen
import io.concordsurge.ui.editor.YamlEditorScreen
import io.concordsurge.ui.logs.LogsScreen
import io.concordsurge.ui.mitm.HttpExchangeDetailScreen
import io.concordsurge.ui.mitm.MitmManagerScreen
import io.concordsurge.ui.profiles.ProfilesScreen
import io.concordsurge.ui.providers.ProvidersScreen
import io.concordsurge.ui.proxies.NodeEditorScreen
import io.concordsurge.ui.proxies.ProxiesScreen
import io.concordsurge.ui.requests.RequestDetailScreen
import io.concordsurge.ui.requests.RequestsScreen
import io.concordsurge.ui.rules.RulesScreen
import io.concordsurge.ui.settings.PerAppProxyScreen
import io.concordsurge.ui.settings.SettingsScreen
import io.concordsurge.ui.theme.ConcordSurgeTheme
import io.concordsurge.ui.theme.isDark
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.map

class MainActivity : ComponentActivity() {

    private val viewModel: MainViewModel by viewModels()

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        setContent {
            val themeMode by remember { viewModel.uiState.map { it.themeMode }.distinctUntilChanged() }
                .collectAsStateWithLifecycle(viewModel.uiState.value.themeMode)
            val dark = themeMode.isDark()
            ConcordSurgeTheme(dark = dark) {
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

    override fun onStart() {
        super.onStart()
        viewModel.setUiVisible(true)
        // Either may have been changed in the system settings meanwhile.
        viewModel.setNotificationsEnabled(NotificationManagerCompat.from(this).areNotificationsEnabled())
    }

    override fun onStop() {
        viewModel.setUiVisible(false)
        super.onStop()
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

    fun pickYamlFile() {
        runCatching {
            importYamlLauncher.launch(arrayOf("text/*", "application/x-yaml", "application/yaml", "*/*"))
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

    CompositionLocalProvider(LocalMessages provides messages) {
        Box(
            modifier = Modifier
                .fillMaxSize()
                .background(MaterialTheme.colorScheme.background)
                // Forms need the room above the keyboard; the tabs keep their navigation bar below it.
                .then(if (state.overlay != OverlayScreen.None) Modifier.imePadding() else Modifier),
        ) {
            when (val overlay = state.overlay) {
                is OverlayScreen.RequestDetail -> {
                    val detail = state.detailRequest
                    if (detail != null) {
                        RequestDetailScreen(
                            record = detail,
                            associatedDns = state.detailDns,
                            exchanges = state.detailExchanges,
                            exchangesLoading = state.detailExchangesLoading,
                            appInfoCache = viewModel.appInfoCache,
                            onBack = viewModel::navigateBack,
                            onCloseConnection = viewModel::closeConnection,
                            onAddQuickRule = viewModel::addQuickRule,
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
                        onRecheckTrust = viewModel::recheckMitmTrust,
                        onGenerateCa = viewModel::generateMitmCa,
                        onExportCa = viewModel::exportMitmCa,
                        onSearchGlobalExchanges = viewModel::searchGlobalMitmExchanges,
                        onOpenExchange = viewModel::openExchangeDetail,
                    )
                }

                is OverlayScreen.ExchangeDetail -> {
                    HttpExchangeDetailScreen(
                        exchangeId = overlay.exchangeId,
                        detail = state.exchangeDetail,
                        loading = state.exchangeDetailLoading,
                        requestBody = state.exchangeRequestBody,
                        responseBody = state.exchangeResponseBody,
                        bodyLoading = state.exchangeBodyLoading,
                        onBack = viewModel::navigateBack,
                        onLoadBody = viewModel::loadExchangeBody,
                        onCopied = viewModel::showToast,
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
                        onSavePatch = viewModel::saveNodeFromPatch,
                        onSaveYaml = viewModel::saveNodeFromYaml,
                    )
                }

                OverlayScreen.RulesManager -> {
                    RulesScreen(
                        overview = state.rulesOverview,
                        saving = state.rulesSaving,
                        onBack = viewModel::navigateBack,
                        onSaveRules = viewModel::saveRulesList,
                        onOpenEditor = viewModel::openYamlEditor,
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
                        onRenameProfile = viewModel::renameProfile,
                        onDuplicateProfile = viewModel::duplicateProfile,
                        onDeleteProfile = viewModel::deleteProfile,
                    )
                }

                is OverlayScreen.YamlEditor -> {
                    val source = state.editor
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

                OverlayScreen.Settings -> {
                    SettingsScreen(
                        state = state,
                        onBack = viewModel::navigateBack,
                        onSelectMemoryBudget = viewModel::setMemoryBudget,
                        onSelectDnsMode = viewModel::setDnsMode,
                        onSetHistoryLimits = viewModel::setHistoryLimits,
                        onClearHistory = viewModel::clearHistory,
                        onResetTraffic = viewModel::resetTraffic,
                        onReleaseMemory = viewModel::releaseMemory,
                        onOpenVpnSettings = ::openVpnSettings,
                        onSelectIpv6Mode = viewModel::setIpv6Mode,
                        onSelectTheme = viewModel::setThemeMode,
                        onToggleLocalProxy = viewModel::toggleLocalProxy,
                        onSetLocalPort = viewModel::setLocalPort,
                        onDisableBatteryOptimization = ::disableBatteryOptimization,
                        onOpenAppDetails = ::openAppDetails,
                    )
                }

                OverlayScreen.None -> {
                    Scaffold(
                        topBar = {
                            TopAppBar(
                                title = {
                                    Text(
                                        text = if (state.selectedTab == AppTab.DASHBOARD) "Concord Surge" else state.selectedTab.label,
                                        fontWeight = FontWeight.SemiBold,
                                    )
                                },
                                actions = {
                                    if (state.selectedTab == AppTab.PROXIES) {
                                        IconButton(
                                            onClick = { addNodeOpen = true },
                                            enabled = state.proxyOverview.yamlParseError == null,
                                        ) { Icon(Icons.Outlined.Add, contentDescription = "添加节点") }
                                    }
                                },
                            )
                        },
                        snackbarHost = { ConcordSnackbarHost() },
                        bottomBar = {
                            NavigationBar(containerColor = MaterialTheme.colorScheme.surfaceContainer) {
                                AppTab.entries.forEach { tab ->
                                    val icon = when (tab) {
                                        AppTab.DASHBOARD -> Icons.Outlined.Dashboard
                                        AppTab.REQUESTS -> Icons.Outlined.SwapVert
                                        AppTab.DNS -> Icons.Outlined.Dns
                                        AppTab.PROXIES -> Icons.Outlined.Hub
                                        AppTab.MORE -> Icons.Outlined.MoreHoriz
                                    }
                                    NavigationBarItem(
                                        selected = state.selectedTab == tab,
                                        onClick = { viewModel.selectTab(tab) },
                                        icon = { Icon(icon, contentDescription = tab.label) },
                                        label = { Text(tab.label) },
                                    )
                                }
                            }
                        },
                    ) { innerPadding ->
                        Box(
                            modifier = Modifier
                                .fillMaxSize()
                                .padding(innerPadding),
                        ) {
                            pages.SaveableStateProvider(state.selectedTab.name) {
                                when (state.selectedTab) {
                                    AppTab.DASHBOARD -> DashboardScreen(
                                        state = state,
                                        traffic = viewModel.traffic,
                                        memory = viewModel.memory,
                                        counts = viewModel.counts,
                                        onToggleVpn = ::toggleVpn,
                                        onImportYaml = ::pickYamlFile,
                                        onOpenEditor = viewModel::openYamlEditor,
                                        onOpenProfilesManager = viewModel::openProfilesManager,
                                        onSelectMode = viewModel::setMode,
                                        onReleaseMemory = viewModel::releaseMemory,
                                        onToggleMitmCapture = viewModel::setMitmCapture,
                                        onOpenMitmManager = viewModel::openMitmManager,
                                        onToggleLocalProxy = viewModel::toggleLocalProxy,
                                        onShowAllWarnings = viewModel::showAllWarnings,
                                        onOpenNotificationSettings = ::openNotificationSettings,
                                        onDisableBatteryOptimization = ::disableBatteryOptimization,
                                        onOpenAppDetails = ::openAppDetails,
                                        onDismissBatteryHint = viewModel::dismissBatteryHint,
                                        onJumpToTab = viewModel::selectTab,
                                    )

                                    AppTab.REQUESTS -> RequestsScreen(
                                        state = state,
                                        appInfoCache = viewModel.appInfoCache,
                                        onQueryChange = viewModel::updateRequestQuery,
                                        onFilterModeChange = viewModel::updateRequestFilterMode,
                                        onTogglePause = viewModel::toggleRequestsPaused,
                                        onClearHistory = viewModel::clearHistory,
                                        onSelectRequest = viewModel::openRequestDetail,
                                    )

                                    AppTab.DNS -> DnsScreen(
                                        state = state,
                                        onQueryChange = viewModel::updateDnsQuery,
                                        onFilterModeChange = viewModel::updateDnsFilterMode,
                                        onOpenProbeDialog = viewModel::openDnsProbeDialog,
                                        onClearDnsCache = viewModel::clearDnsCache,
                                        onFlushFakeIp = viewModel::flushFakeIp,
                                        onClearHistory = viewModel::clearHistory,
                                        onDismissHint = viewModel::dismissDnsHint,
                                        onAddQuickRule = viewModel::addQuickRule,
                                        onCopied = viewModel::showToast,
                                    )

                                    AppTab.PROXIES -> ProxiesScreen(
                                        state = state,
                                        addSheetOpen = addNodeOpen,
                                        onAddSheetChange = { addNodeOpen = it },
                                        onOpenProviders = viewModel::openProviders,
                                        onToggleGroup = viewModel::toggleGroup,
                                        onSelectProxy = viewModel::selectProxy,
                                        onTestSingleProxy = viewModel::testSingleProxy,
                                        onRunBatchDelayTest = viewModel::runBatchDelayTest,
                                        onCancelDelayTest = viewModel::cancelDelayTest,
                                        onToggleSortByDelay = viewModel::toggleSortByDelay,
                                        onOpenNodeEditor = viewModel::openNodeEditor,
                                        onDuplicateNode = viewModel::duplicateNode,
                                        onDeleteNode = viewModel::deleteNode,
                                        onLoadNodeReferences = viewModel::loadNodeReferences,
                                        onOpenEditor = viewModel::openYamlEditor,
                                        onEncodeNodeLink = viewModel::encodeNodeShareLink,
                                        onOpenLinkImport = viewModel::openLinkImportDialog,
                                        onCloseLinkImport = viewModel::closeLinkImportDialog,
                                        onDecodeLinks = viewModel::decodeLinks,
                                        onImportDecodedNodes = viewModel::importSelectedDecodedProxies,
                                        onToast = viewModel::showToast,
                                    )

                                    AppTab.MORE -> MoreScreen(
                                        state = state,
                                        onOpenProfilesManager = viewModel::openProfilesManager,
                                        onOpenRulesManager = viewModel::openRulesManager,
                                        onOpenProviders = viewModel::openProviders,
                                        onOpenMitmManager = viewModel::openMitmManager,
                                        onOpenPerAppProxy = viewModel::openPerAppProxy,
                                        onOpenLogs = viewModel::openLogs,
                                        onOpenSettings = viewModel::openSettings,
                                    )
                                }
                            }
                        }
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
    }
}
