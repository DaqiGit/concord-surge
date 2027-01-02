package io.concordsurge.core.controller

import android.content.ComponentName
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.util.Log
import androidx.core.content.ContextCompat
import io.concordsurge.core.runtime.CoreRuntime
import io.concordsurge.shared.model.ControllerConfig
import io.concordsurge.shared.model.ControllerNetworkAddress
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
import java.net.Inet4Address
import java.net.NetworkInterface
import java.util.concurrent.atomic.AtomicBoolean

internal data class EnumeratedNetworkAddresses(
    val localInterfaces: List<ControllerNetworkAddress>,
    val tailscaleIps: List<String>,
)

private fun controllerInterfaceKindPriority(kind: String): Int = when (kind) {
    "wifi" -> 0
    "ethernet" -> 1
    "other" -> 2
    "cellular" -> 3
    else -> 4
}

/**
 * Enumerates `NetworkInterface.getNetworkInterfaces()` in a single kernel netlink pass to collect
 * both LAN IPv4 addresses and Tailscale (CGNAT / ULA) addresses without blocking the main thread.
 */
internal fun enumerateNetworkAddresses(): EnumeratedNetworkAddresses {
    val localSeen = LinkedHashSet<String>()
    val localIfaces = mutableListOf<ControllerNetworkAddress>()
    val tsIps = LinkedHashSet<String>()
    CoreRuntime.tailscaleStatus.value.tailscaleIps
        .map { it.substringBefore('%').trim() }
        .filter { it.isNotEmpty() }
        .forEach(tsIps::add)

    runCatching {
        val ifaces = NetworkInterface.getNetworkInterfaces() ?: return@runCatching
        while (ifaces.hasMoreElements()) {
            val iface = ifaces.nextElement()
            if (!iface.isUp || iface.isLoopback) continue
            val ifaceName = iface.name.orEmpty()
            val allowLocal = !iface.isPointToPoint &&
                !ifaceName.startsWith("tun") &&
                !ifaceName.startsWith("tailscale")
            val kind = if (allowLocal) classifyNetworkInterface(ifaceName) else ""
            val addrs = iface.inetAddresses
            while (addrs.hasMoreElements()) {
                val addr = addrs.nextElement()
                if (isTailscaleIp(addr)) {
                    addr.hostAddress?.substringBefore('%')?.let(tsIps::add)
                } else if (allowLocal && addr is Inet4Address && !addr.isLinkLocalAddress) {
                    val ip = addr.hostAddress ?: continue
                    if (localSeen.add(ip)) {
                        localIfaces += ControllerNetworkAddress(
                            address = ip,
                            interfaceName = ifaceName,
                            kind = kind,
                        )
                    }
                }
            }
        }
    }

    localIfaces.sortWith(
        compareBy<ControllerNetworkAddress>(
            { controllerInterfaceKindPriority(it.kind) },
            { it.interfaceName },
            { it.address },
        ),
    )
    return EnumeratedNetworkAddresses(
        localInterfaces = localIfaces,
        tailscaleIps = tsIps.sortedBy { if (':' in it) 1 else 0 },
    )
}

/**
 * Decides whether [ControllerService] runs inside `:core`.
 * Every change to controller settings, UI visibility, or VPN state ends in [reconcile].
 */
internal object ControllerRuntime {
    private const val TAG = "ControllerRuntime"

    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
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
            CoreRuntime.observability.setExportEnabled(ControllerSettings.get(app).requestExportEnabled)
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
        val enumerated = enumerateNetworkAddresses()
        val tsIps = enumerated.tailscaleIps
        val hasKernelTs = tsIps.isNotEmpty() && ts.tailscaleIps.isEmpty()
        val bindAddress = base.bindAddress?.takeIf { it.isNotBlank() }
            ?: appContext?.let { ControllerSettings.get(it).bindAddress }.orEmpty()
        val exposedViaKernel = hasKernelTs && bindAddress == io.concordsurge.shared.model.CONTROLLER_ANY_ADDRESS
        val localIfaces = enumerated.localInterfaces
        val exportTelemetry = CoreRuntime.observability.exportTelemetry()
        return base.copy(
            localIps = localIfaces.map { it.address },
            localInterfaces = localIfaces,
            tailscaleIps = tsIps,
            tailscaleState = if (hasKernelTs) "running" else ts.state.wireValue,
            tailscaleControllerExposed = ts.controllerExposed || exposedViaKernel,
            exportInstanceId = exportTelemetry.instanceId,
            exportBufferedCount = exportTelemetry.bufferedCount,
            exportBufferCapacity = exportTelemetry.bufferCapacity,
            exportLatestSeq = exportTelemetry.latestSeq,
            exportTotalServed = exportTelemetry.totalServed,
            exportLastPollAtMs = exportTelemetry.lastPollAtMs,
            exportActiveWaiters = exportTelemetry.activeWaiters,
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

    @Synchronized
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
