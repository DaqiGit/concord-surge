package io.concordsurge.core.controller

import android.content.ComponentName
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.util.Log
import androidx.core.content.ContextCompat
import io.concordsurge.core.runtime.CoreRuntime
import io.concordsurge.shared.model.ControllerConfig
import io.concordsurge.shared.model.ControllerState
import io.concordsurge.shared.model.ControllerStatus
import io.concordsurge.shared.model.VpnRunState
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.launch
import kotlinx.serialization.json.JsonObject
import java.util.concurrent.atomic.AtomicBoolean

/**
 * Decides whether [ControllerService] runs inside `:core`.
 * Every change to controller settings, UI visibility, or VPN state ends in [reconcile].
 */
internal object ControllerRuntime {
    private const val TAG = "ControllerRuntime"

    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Main.immediate)
    private val launched = AtomicBoolean(false)

    @Volatile
    private var appContext: Context? = null

    private val _status = MutableStateFlow(ControllerStatus())
    val status: StateFlow<ControllerStatus> = _status.asStateFlow()

    @Volatile
    var service: ControllerService? = null

    fun attach(context: Context) {
        val app = context.applicationContext
        appContext = app
        if (launched.compareAndSet(false, true)) {
            scope.launch {
                CoreRuntime.status
                    .map { it.state to it.localProxy }
                    .distinctUntilChanged()
                    .collect { reconcileNow() }
            }
            reconcile()
        }
    }

    fun onUiVisibilityChanged(@Suppress("UNUSED_PARAMETER") visible: Boolean) {
        reconcile()
    }

    fun stateSnapshot(context: Context): ControllerState {
        attach(context)
        val cfg = ControllerSettings.get(context)
        val st = enrichStatus(_status.value)
        return ControllerState(config = cfg, status = st)
    }

    fun updateConfig(context: Context, patch: JsonObject): ControllerState {
        attach(context)
        val updated = ControllerSettings.update(context, patch)
        CoreRuntime.observability.setExportEnabled(updated.requestExportEnabled)
        reconcileNow()
        CoreRuntime.onControllerConfigChangedAsync()
        return stateSnapshot(context)
    }

    fun regenerateToken(context: Context): ControllerState {
        attach(context)
        ControllerSettings.regenerateToken(context)
        return stateSnapshot(context)
    }

    fun report(status: ControllerStatus) {
        _status.value = enrichStatus(status)
    }

    fun refreshAddresses() {
        _status.value = enrichStatus(_status.value)
    }

    private fun enrichStatus(base: ControllerStatus): ControllerStatus {
        val ts = CoreRuntime.tailscaleStatus.value
        val tsIps = tailscaleAddresses()
        val hasKernelTs = tsIps.isNotEmpty() && ts.tailscaleIps.isEmpty()
        val bindAddress = base.bindAddress?.takeIf { it.isNotBlank() }
            ?: appContext?.let { ControllerSettings.get(it).bindAddress }.orEmpty()
        val exposedViaKernel = hasKernelTs && bindAddress == io.concordsurge.shared.model.CONTROLLER_ANY_ADDRESS
        val localIfaces = localNetworkAddresses()
        return base.copy(
            localIps = localIfaces.map { it.address },
            localInterfaces = localIfaces,
            tailscaleIps = tsIps,
            tailscaleState = if (hasKernelTs) "running" else ts.state.wireValue,
            tailscaleControllerExposed = ts.controllerExposed || exposedViaKernel,
        )
    }

    fun shouldRun(config: ControllerConfig): Boolean {
        if (!config.enabled) return false
        val coreStatus = CoreRuntime.status.value
        val activeEngine = coreStatus.state != VpnRunState.STOPPED || coreStatus.localProxy != VpnRunState.STOPPED
        return config.keepAliveInBackground || CoreRuntime.isUiVisibleNow() || activeEngine
    }

    fun reconcile() {
        scope.launch { reconcileNow() }
    }

    fun reconcileNow() {
        val context = appContext ?: return
        val config = ControllerSettings.get(context)
        setBootReceiver(context, config.enabled && config.keepAliveInBackground)
        val running = service
        if (!shouldRun(config)) {
            if (running == null) report(ControllerStatus()) else running.shutDown()
            return
        }
        if (running != null) {
            running.apply(config)
            return
        }
        try {
            ContextCompat.startForegroundService(context, Intent(context, ControllerService::class.java))
        } catch (error: IllegalStateException) {
            Log.w(TAG, "startForegroundService refused: ${error.message}")
            report(
                ControllerStatus(
                    running = false,
                    bindAddress = config.bindAddress,
                    port = config.port,
                    error = error.message,
                    errorCode = "background_start_refused",
                ),
            )
        }
    }

    private fun setBootReceiver(context: Context, enabled: Boolean) {
        runCatching {
            val receiver = ComponentName(context, ControllerBootReceiver::class.java)
            val wanted = if (enabled) {
                PackageManager.COMPONENT_ENABLED_STATE_ENABLED
            } else {
                PackageManager.COMPONENT_ENABLED_STATE_DEFAULT
            }
            if (context.packageManager.getComponentEnabledSetting(receiver) == wanted) return
            context.packageManager.setComponentEnabledSetting(receiver, wanted, PackageManager.DONT_KILL_APP)
        }.onFailure { Log.w(TAG, "setBootReceiver warning: ${it.message}") }
    }
}
