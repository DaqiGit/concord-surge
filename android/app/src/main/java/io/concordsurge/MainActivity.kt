package io.concordsurge

import android.Manifest
import android.app.Activity
import android.content.pm.PackageManager
import android.net.Uri
import android.net.VpnService
import android.os.Build
import android.os.Bundle
import android.provider.OpenableColumns
import androidx.activity.ComponentActivity
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.compose.setContent
import androidx.activity.enableEdgeToEdge
import androidx.activity.result.contract.ActivityResultContracts
import androidx.activity.viewModels
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxSize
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
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontWeight
import androidx.core.content.ContextCompat
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import io.concordsurge.shared.model.VpnRunState
import io.concordsurge.ui.AppTab
import io.concordsurge.ui.DashboardScreen
import io.concordsurge.ui.DnsPreviewScreen
import io.concordsurge.ui.MainViewModel
import io.concordsurge.ui.MorePreviewScreen
import io.concordsurge.ui.ProxiesPreviewScreen
import io.concordsurge.ui.RequestsPreviewScreen
import io.concordsurge.ui.YamlEditorDialog
import io.concordsurge.ui.theme.ConcordSurgeTheme

class MainActivity : ComponentActivity() {

    private val viewModel: MainViewModel by viewModels()

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        enableEdgeToEdge()
        setContent {
            ConcordSurgeTheme(darkTheme = true) {
                ConcordSurgeApp(viewModel = viewModel)
            }
        }
    }

    override fun onStart() {
        super.onStart()
        viewModel.setUiVisible(true)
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
        if (result.resultCode == Activity.RESULT_OK) {
            viewModel.startVpn()
        }
    }

    val notificationPermissionLauncher = rememberLauncherForActivityResult(
        contract = ActivityResultContracts.RequestPermission(),
    ) { _ ->
        val prepareIntent = VpnService.prepare(context)
        if (prepareIntent != null) {
            vpnPermissionLauncher.launch(prepareIntent)
        } else {
            viewModel.startVpn()
        }
    }

    val importYamlLauncher = rememberLauncherForActivityResult(
        contract = ActivityResultContracts.OpenDocument(),
    ) { uri: Uri? ->
        if (uri != null) {
            val text = runCatching {
                context.contentResolver.openInputStream(uri)?.bufferedReader()?.use { it.readText() }
            }.getOrNull()
            if (!text.isNullOrBlank()) {
                val fileName = resolveDisplayName(context, uri) ?: "imported.yaml"
                viewModel.applyProfile(fileName, text)
            }
        }
    }

    LaunchedEffect(state.snackbarMessage) {
        val msg = state.snackbarMessage ?: return@LaunchedEffect
        snackbarHostState.showSnackbar(msg)
        viewModel.consumeSnackbar()
    }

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
                    onToggleVpn = {
                        if (state.status.state == VpnRunState.RUNNING) {
                            viewModel.stopVpn()
                        } else {
                            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU &&
                                ContextCompat.checkSelfPermission(
                                    context,
                                    Manifest.permission.POST_NOTIFICATIONS,
                                ) != PackageManager.PERMISSION_GRANTED
                            ) {
                                notificationPermissionLauncher.launch(Manifest.permission.POST_NOTIFICATIONS)
                            } else {
                                val prepareIntent = VpnService.prepare(context)
                                if (prepareIntent != null) {
                                    vpnPermissionLauncher.launch(prepareIntent)
                                } else {
                                    viewModel.startVpn()
                                }
                            }
                        }
                    },
                    onImportYaml = {
                        importYamlLauncher.launch(
                            arrayOf("text/*", "application/x-yaml", "application/yaml", "*/*"),
                        )
                    },
                    onOpenEditor = viewModel::openYamlEditor,
                    onSelectMode = viewModel::setMode,
                    onReleaseMemory = viewModel::releaseMemory,
                    onToggleMitmCapture = viewModel::setMitmCapture,
                    onJumpToTab = viewModel::selectTab,
                )

                AppTab.REQUESTS -> RequestsPreviewScreen(
                    state = state,
                    onFilterChange = viewModel::updateRequestFilter,
                    onClearHistory = viewModel::clearHistory,
                )

                AppTab.DNS -> DnsPreviewScreen(
                    state = state,
                    onFilterChange = viewModel::updateDnsFilter,
                    onClearHistory = viewModel::clearHistory,
                )

                AppTab.PROXIES -> ProxiesPreviewScreen(
                    state = state,
                    onSelectProxy = viewModel::selectProxy,
                )

                AppTab.MORE -> MorePreviewScreen(
                    state = state,
                    onReleaseMemory = viewModel::releaseMemory,
                )
            }
        }
    }

    if (state.editorOpen) {
        YamlEditorDialog(
            profileName = state.editorProfileName,
            yamlContent = state.editorYaml,
            onDraftChange = viewModel::updateEditorDraft,
            onDismiss = viewModel::closeYamlEditor,
            onApply = { viewModel.applyProfile(state.editorProfileName, state.editorYaml) },
        )
    }
}

private fun resolveDisplayName(context: android.content.Context, uri: Uri): String? {
    return runCatching {
        context.contentResolver.query(uri, arrayOf(OpenableColumns.DISPLAY_NAME), null, null, null)
            ?.use { cursor ->
                if (cursor.moveToFirst()) cursor.getString(0) else null
            }
    }.getOrNull()
}
