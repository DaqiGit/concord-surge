package io.concordsurge

import android.Manifest
import android.app.Activity
import android.content.Intent
import android.content.pm.PackageManager
import android.graphics.Color
import android.net.Uri
import android.net.VpnService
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
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.outlined.Dashboard
import androidx.compose.material.icons.outlined.Dns
import androidx.compose.material.icons.outlined.Hub
import androidx.compose.material.icons.outlined.MoreHoriz
import androidx.compose.material.icons.outlined.SwapVert
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.Icon
import androidx.compose.material3.NavigationBar
import androidx.compose.material3.NavigationBarItem
import androidx.compose.material3.Scaffold
import androidx.compose.material3.SnackbarHost
import androidx.compose.material3.SnackbarHostState
import androidx.compose.material3.Text
import androidx.compose.material3.TopAppBar
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontWeight
import androidx.core.app.NotificationManagerCompat
import androidx.core.content.ContextCompat
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import io.concordsurge.shared.model.VpnRunState
import io.concordsurge.ui.AppTab
import io.concordsurge.ui.DashboardScreen
import io.concordsurge.ui.LocalPortDialog
import io.concordsurge.ui.MainViewModel
import io.concordsurge.ui.MoreScreen
import io.concordsurge.ui.OverlayScreen
import io.concordsurge.ui.VpnConsentDeniedDialog
import io.concordsurge.ui.YamlEditorDialog
import io.concordsurge.ui.dns.DnsProbeDialog
import io.concordsurge.ui.dns.DnsScreen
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

class MainActivity : ComponentActivity() {

    private val viewModel: MainViewModel by viewModels()

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        val bars = SystemBarStyle.dark(Color.TRANSPARENT)
        enableEdgeToEdge(statusBarStyle = bars, navigationBarStyle = bars)
        setContent {
            ConcordSurgeTheme {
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
    val snackbarHostState = remember { SnackbarHostState() }

    val vpnPermissionLauncher = rememberLauncherForActivityResult(
        contract = ActivityResultContracts.StartActivityForResult(),
    ) { result ->
        // Another app's always-on VPN makes Android answer "cancelled" without asking anybody.
        if (result.resultCode == Activity.RESULT_OK) viewModel.startVpn() else viewModel.setVpnConsentDenied(true)
    }

    fun requestVpn() {
        runCatching {
            val consent = VpnService.prepare(context)
            if (consent != null) vpnPermissionLauncher.launch(consent) else viewModel.startVpn()
        }.onFailure { viewModel.showToast("系统没有提供 VPN 授权界面：${it.message}") }
    }

    fun openVpnSettings() {
        runCatching { context.startActivity(Intent(Settings.ACTION_VPN_SETTINGS)) }
            .onFailure { viewModel.showToast("系统没有提供 VPN 设置页面") }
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
        requestVpn()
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
                .onFailure { requestVpn() }
        } else {
            requestVpn()
        }
    }

    LaunchedEffect(state.snackbarMessage) {
        val msg = state.snackbarMessage ?: return@LaunchedEffect
        snackbarHostState.showSnackbar(msg)
        viewModel.consumeSnackbar()
    }

    BackHandler(enabled = state.overlay != OverlayScreen.None) {
        viewModel.navigateBack()
    }

    Box(modifier = Modifier.fillMaxSize()) {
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

            OverlayScreen.MitmManager -> {
                MitmManagerScreen(
                    state = state,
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
                    busy = state.providersBusy,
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
                        )
                    },
                    snackbarHost = { SnackbarHost(snackbarHostState) },
                    bottomBar = {
                        NavigationBar {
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
                        when (state.selectedTab) {
                            AppTab.DASHBOARD -> DashboardScreen(
                                state = state,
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
                                onAddQuickRule = viewModel::addQuickRule,
                                onCopied = viewModel::showToast,
                            )

                            AppTab.PROXIES -> ProxiesScreen(
                                state = state,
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

        if (state.overlay != OverlayScreen.None) {
            SnackbarHost(
                hostState = snackbarHostState,
                modifier = Modifier
                    .align(Alignment.BottomCenter)
                    .navigationBarsPadding(),
            )
        }
    }

    if (state.vpnConsentDenied) {
        VpnConsentDeniedDialog(
            onOpenVpnSettings = {
                viewModel.setVpnConsentDenied(false)
                openVpnSettings()
            },
            onDismiss = { viewModel.setVpnConsentDenied(false) },
        )
    }

    if (state.localPortPrompt) {
        LocalPortDialog(
            busy = state.localPortSaving,
            onConfirm = viewModel::addLocalPortAndStart,
            onDismiss = viewModel::closeLocalPortPrompt,
        )
    }

    if (state.editorOpen) {
        YamlEditorDialog(
            profileName = state.editorProfileName,
            yamlContent = state.editorYaml,
            error = state.editorError,
            saving = state.busyMessage != null,
            onDraftChange = viewModel::updateEditorDraft,
            onDismiss = viewModel::closeYamlEditor,
            onApply = viewModel::saveEditorYaml,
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
