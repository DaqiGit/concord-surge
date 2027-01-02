package io.concordsurge.core.service

import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import android.content.pm.ServiceInfo
import android.net.ConnectivityManager
import android.net.LinkProperties
import android.net.Network
import android.net.NetworkCapabilities
import android.net.NetworkRequest
import android.net.VpnService
import android.os.Build
import android.os.ParcelFileDescriptor
import android.os.PowerManager
import android.os.SystemClock
import android.util.Log
import androidx.core.app.NotificationCompat
import androidx.core.content.ContextCompat
import androidx.core.content.getSystemService
import io.concordsurge.core.R
import io.concordsurge.core.jni.ConcordPlatformHost
import io.concordsurge.core.runtime.CoreRuntime
import io.concordsurge.core.settings.PerAppPlan
import io.concordsurge.shared.model.CoreStatus
import io.concordsurge.shared.model.VpnRunState
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.collectLatest
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock

/**
 * Isolated `:core` process VPN service hosting Concord's native engine and TUN interface.
 */
class ConcordVpnService : VpnService() {

    private val serviceScope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
    private val uidPackageCache = object : LinkedHashMap<Int, String>(128, 0.75f, true) {
        override fun removeEldestEntry(eldest: MutableMap.MutableEntry<Int, String>?): Boolean =
            size > MAX_UID_CACHE_SIZE
    }

    private val networks = UnderlyingNetworks<Network>()
    private val linkTracker = NetworkLinkTracker<Network>()
    private val wakeRecovery = WakeRecoveryPolicy()

    @Volatile
    private var networkCallback: ConnectivityManager.NetworkCallback? = null

    /** What the TUN in place was built with; null without one. */
    @Volatile
    private var tunnelIpv6: Boolean? = null

    /** Meteredness applied to the running TUN (API 29+); null without a TUN. */
    @Volatile
    private var tunnelMetered: Boolean? = null

    /** Wall-clock timestamp when the current screen-off / Doze / Light Doze sleep started. */
    @Volatile
    private var sleepStartedAtWallMs: Long? = null

    private var notificationJob: Job? = null

    private val notificationLock = Any()
    @Volatile
    private var lastNotificationTitle: String? = null
    @Volatile
    private var lastNotificationText: String? = null
    private val screenInteractive = MutableStateFlow(true)
    private var screenReceiverRegistered = false

    private val screenStateReceiver = object : BroadcastReceiver() {
        override fun onReceive(context: Context?, intent: Intent?) {
            val nowMs = SystemClock.elapsedRealtime()
            val wallNowMs = System.currentTimeMillis()
            when (intent?.action) {
                Intent.ACTION_SCREEN_ON -> {
                    screenInteractive.value = true
                    val sleepStart = sleepStartedAtWallMs
                    sleepStartedAtWallMs = null
                    if (wakeRecovery.onScreenOn(nowMs)) {
                        triggerWakeNetworkRecovery(staleConnectionBeforeMs = sleepStart)
                    }
                }
                Intent.ACTION_SCREEN_OFF -> {
                    screenInteractive.value = false
                    if (sleepStartedAtWallMs == null) sleepStartedAtWallMs = wallNowMs
                    wakeRecovery.onScreenOff(nowMs)
                }
                PowerManager.ACTION_DEVICE_IDLE_MODE_CHANGED -> {
                    val idle = powerManager?.isDeviceIdleMode == true
                    if (idle) {
                        if (sleepStartedAtWallMs == null) sleepStartedAtWallMs = wallNowMs
                    }
                    if (wakeRecovery.onDeviceIdleChanged(idle, nowMs)) {
                        val sleepStart = sleepStartedAtWallMs
                        sleepStartedAtWallMs = null
                        triggerWakeNetworkRecovery(staleConnectionBeforeMs = sleepStart)
                    }
                }
                PowerManager.ACTION_DEVICE_LIGHT_IDLE_MODE_CHANGED -> {
                    if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
                        val lightIdle = powerManager?.isDeviceLightIdleMode == true
                        if (lightIdle) {
                            if (sleepStartedAtWallMs == null) sleepStartedAtWallMs = wallNowMs
                        }
                        if (wakeRecovery.onDeviceLightIdleChanged(lightIdle, nowMs)) {
                            val sleepStart = sleepStartedAtWallMs
                            sleepStartedAtWallMs = null
                            triggerWakeNetworkRecovery(staleConnectionBeforeMs = sleepStart)
                        }
                    }
                }
            }
        }
    }

    private val stopPending: PendingIntent by lazy {
        val stopIntent = Intent(this, ConcordVpnService::class.java).apply { action = ACTION_STOP }
        PendingIntent.getService(
            this,
            1,
            stopIntent,
            PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE,
        )
    }

    private val openAppPending: PendingIntent? by lazy {
        packageManager.getLaunchIntentForPackage(packageName)?.let {
            PendingIntent.getActivity(this, 2, it, PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE)
        }
    }

    private val notificationBuilder: NotificationCompat.Builder by lazy {
        NotificationCompat.Builder(this, CHANNEL_ID)
            .setSmallIcon(R.drawable.ic_concord_status)
            .setOngoing(true)
            .setContentIntent(openAppPending)
            .setOnlyAlertOnce(true)
            .addAction(0, "断开", stopPending)
    }

    private val connectivityManager: ConnectivityManager? by lazy {
        getSystemService<ConnectivityManager>()
    }

    private val powerManager: PowerManager? by lazy {
        getSystemService<PowerManager>()
    }

    private val platformHost = object : ConcordPlatformHost {
        override fun protect(fd: Int): Boolean =
            runCatching { this@ConcordVpnService.protect(fd) }.getOrDefault(false)

        override fun resolveUid(protocol: Int, source: String, target: String): Int {
            if (Build.VERSION.SDK_INT < Build.VERSION_CODES.Q) {
                return -1
            }
            return runCatching {
                val src = SocketAddressParser.parse(source)
                val dst = SocketAddressParser.parse(target)
                connectivityManager?.getConnectionOwnerUid(protocol, src, dst) ?: -1
            }.getOrDefault(-1)
        }

        override fun resolvePackage(uid: Int): String {
            if (uid < 0) return ""
            synchronized(uidPackageCache) {
                uidPackageCache[uid]?.let { return it }
            }
            val pkg = runCatching {
                packageManager.getPackagesForUid(uid)?.firstOrNull().orEmpty()
            }.getOrDefault("")
            synchronized(uidPackageCache) {
                uidPackageCache[uid] = pkg
            }
            return pkg
        }
    }

    override fun onCreate() {
        super.onCreate()
        CoreRuntime.attachContext(this)
        ensureNotificationChannel()
        current = this
        serviceScope.launch {
            // Another profile, or the setting, may turn IPv6 on or off under a running tunnel.
            CoreRuntime.status.map { it.ipv6 }.distinctUntilChanged().collect { ipv6 ->
                if (tunnelIpv6 != null && tunnelIpv6 != ipv6) reloadTunnel()
            }
        }
    }

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        lastStartId = startId
        if (intent?.action == ACTION_STOP) {
            request(Target.STOPPED, stopLocalProxy = true)
            return START_NOT_STICKY
        }
        if (intent?.action == ACTION_LOCAL_PROXY) {
            startForegroundCompat(currentNotification())
            holdLocalProxy()
            // A null intent after a restart means the VPN, so this wish has to be delivered again.
            return if (wantsVpn) START_STICKY else START_REDELIVER_INTENT
        }
        // ACTION_START, the system's always-on start, or a restart after the process was killed.
        startForegroundCompat(currentNotification())
        CoreRuntime.markStarting()
        CoreRuntime.onServiceReached()
        request(Target.RUNNING)
        return START_STICKY
    }

    override fun onRevoke() {
        Log.i(TAG, "VPN permission revoked by system")
        request(Target.STOPPED, reason = "VPN 已被其他代理应用接管或系统撤销")
    }

    override fun onDestroy() {
        if (current === this) current = null
        unregisterScreenReceiver()
        unregisterNetworkMonitor()
        serviceScope.cancel()
        // The system can destroy the service without asking it to stop first.
        CoreRuntime.shutDownAsync()
        super.onDestroy()
    }

    private enum class Target { RUNNING, STOPPED }

    @Volatile
    private var target = Target.STOPPED

    @Volatile
    private var lastStartId = 0

    /**
     * Start, stop and reload can arrive in quick succession from the tile, the notification, the UI
     * and the system. Each one only records what is wanted; the work is done one at a time and looks
     * at the latest wish, so they can neither overlap nor finish in the wrong order.
     */
    private fun request(
        wanted: Target,
        reload: Boolean = false,
        stopLocalProxy: Boolean = false,
        reason: String? = null,
    ) {
        target = wanted
        serviceScope.launch {
            transitions.withLock {
                val running = CoreRuntime.status.value.state == VpnRunState.RUNNING
                when (target) {
                    Target.RUNNING -> if (!running || reload) startTunnel()
                    Target.STOPPED -> {
                        if (stopLocalProxy) {
                            runCatching { CoreRuntime.stopLocalProxy() }
                                .onFailure { Log.w(TAG, "stopLocalProxy failed: ${it.message}") }
                        }
                        stopTunnel()
                        // Last, or stopping would clear it.
                        if (reason != null) CoreRuntime.reportError(reason)
                    }
                }
            }
        }
    }

    val wantsVpn: Boolean
        get() = target == Target.RUNNING

    /** Keeps the process in the foreground for the local ports, and opens them after a restart. */
    private fun holdLocalProxy() {
        serviceScope.launch {
            transitions.withLock {
                val failure = runCatching { CoreRuntime.startLocalProxy() }
                    .fold({ if (it.ok) null else it.message }, { it.message ?: "启动本地代理失败" })
                if (failure != null) {
                    CoreRuntime.reportError(failure)
                    leaveForegroundIfIdle()
                } else {
                    registerNetworkMonitor()
                    startNotificationUpdater()
                }
            }
        }
    }

    private fun releaseIfIdle() {
        serviceScope.launch { transitions.withLock { leaveForegroundIfIdle() } }
    }

    /** Builds a new TUN with the current per-app settings; Android swaps it in for the old one. */
    fun reloadTunnel() {
        if (target == Target.RUNNING) request(Target.RUNNING, reload = true)
    }

    private suspend fun startTunnel() {
        var tun: ParcelFileDescriptor? = null
        try {
            // Load the profile before the TUN exists: until Concord reads from it, a TUN swallows
            // all traffic of the device. It also decides about IPv6.
            val ipv6 = CoreRuntime.ensureConfigRunning().ipv6
            val plan = TunPlan.of(ipv6)
            val initialMetered = resolveInitialMetered()
            val builder = Builder()
                .setSession("Concord Surge")
                .setMtu(TUN_MTU)
                .addDnsServer(TUN_DNS_IPV4)
                .setBlocking(false)
            plan.addresses.forEach { builder.addAddress(it.address, it.length) }
            plan.routes.forEach { builder.addRoute(it.address, it.length) }
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
                builder.setMetered(initialMetered)
            }
            applyPerAppPlan(builder)

            tun = checkNotNull(builder.establish()) { "系统未授权 VPN，请在应用内重新授权" }
            val established = tun
            CoreRuntime.attachTun(
                takeFd = established::detachFd,
                platformHost = platformHost,
                mtu = TUN_MTU,
                addresses = plan.addresses.map { it.toString() },
                dnsServers = listOf(TUN_DNS_IPV4),
            )
            tunnelIpv6 = ipv6
            tunnelMetered = initialMetered
            registerNetworkMonitor()
            applyUnderlyingNetworks()
            startNotificationUpdater()
        } catch (e: CancellationException) {
            runCatching { tun?.close() }
            throw e
        } catch (t: Throwable) {
            Log.e(TAG, "Failed to start the VPN: ${t.message}", t)
            // A no-op once Concord has taken the descriptor over.
            runCatching { tun?.close() }
            // On a failed reload the previous TUN may still be attached.
            target = Target.STOPPED
            tunnelIpv6 = null
            tunnelMetered = null
            CoreRuntime.detachTun()
            CoreRuntime.reportStartFailure(t.message ?: "启动 VPN 失败")
            leaveForegroundIfIdle()
        }
    }

    private fun resolveInitialMetered(): Boolean {
        if (networks.best != null) return networks.isBestMetered
        val cm = connectivityManager ?: return false
        val active = runCatching { cm.activeNetwork }.getOrNull() ?: return false
        val caps = runCatching { cm.getNetworkCapabilities(active) }.getOrNull() ?: return false
        if (!caps.hasCapability(NetworkCapabilities.NET_CAPABILITY_NOT_VPN)) return false
        return !caps.hasCapability(NetworkCapabilities.NET_CAPABILITY_NOT_METERED)
    }

    private fun applyPerAppPlan(builder: Builder) {
        val plan = PerAppPlan.resolve(
            config = CoreRuntime.settings().perApp,
            ownPackage = packageName,
            isInstalled = { pkg -> runCatching { packageManager.getApplicationInfo(pkg, 0) }.isSuccess },
        )
        when (plan) {
            is PerAppPlan.Disallow -> plan.packages.forEach(builder::addDisallowedApplication)
            is PerAppPlan.Allow -> plan.packages.forEach(builder::addAllowedApplication)
            PerAppPlan.NothingSelected -> error("分应用代理设为「仅代理所选」，但没有选中任何已安装的应用")
        }
    }

    private suspend fun stopTunnel() {
        tunnelIpv6 = null
        tunnelMetered = null
        runCatching { CoreRuntime.detachTun() }
            .onFailure { Log.w(TAG, "detachTun failed: ${it.message}") }
        leaveForegroundIfIdle()
    }

    /** Neither the VPN nor the local proxy may lose the service while the other one still runs. */
    private fun leaveForegroundIfIdle() {
        if (target == Target.RUNNING) return
        if (CoreRuntime.status.value.localProxy == VpnRunState.RUNNING) {
            startNotificationUpdater()
            return
        }
        unregisterNetworkMonitor()
        unregisterScreenReceiver()
        notificationJob?.cancel()
        notificationJob = null
        synchronized(notificationLock) {
            lastNotificationTitle = null
            lastNotificationText = null
        }
        stopForeground(STOP_FOREGROUND_REMOVE)
        // Does nothing when another start has been delivered in the meantime.
        stopSelfResult(lastStartId)
    }

    /**
     * Follows the physical network. The default network would be this very VPN whenever this app is
     * not excluded from it.
     */
    private fun registerNetworkMonitor() {
        if (networkCallback != null) return
        val cm = connectivityManager ?: return
        val callback = object : ConnectivityManager.NetworkCallback() {
            override fun onAvailable(network: Network) {
                val initialInfo = runCatching { cm.getNetworkCapabilities(network)?.toInfo() }.getOrNull()
                networks.available(network, exclusive = false, initialInfo = initialInfo)
                onNetworksChanged()
            }

            override fun onCapabilitiesChanged(network: Network, capabilities: NetworkCapabilities) {
                if (networks.update(network, capabilities.toInfo())) onNetworksChanged()
            }

            override fun onLinkPropertiesChanged(network: Network, linkProperties: LinkProperties) {
                if (network != networks.best) return
                val dns = NetworkLinkTracker.extractRoutableDnsServers(linkProperties.dnsServers)
                val ips = NetworkLinkTracker.extractRoutableLocalIps(linkProperties.linkAddresses.map { it.address })
                linkTracker.onLinkPropertiesChanged(network, dns, ips)?.let { decision ->
                    CoreRuntime.updateNetworkAsync(decision.dnsServers, interfaceChanged = decision.interfaceChanged)
                }
            }

            override fun onLost(network: Network) {
                networks.lost(network)
                onNetworksChanged()
            }

            private fun onNetworksChanged() {
                if (networkCallback !== this) return
                applyUnderlyingNetworks()
                val best = networks.best
                if (best == null) {
                    linkTracker.reset()
                    return
                }
                val lp = runCatching { cm.getLinkProperties(best) }.getOrNull()
                val dns = lp?.let { NetworkLinkTracker.extractRoutableDnsServers(it.dnsServers) }.orEmpty()
                val ips = lp?.let { NetworkLinkTracker.extractRoutableLocalIps(it.linkAddresses.map { la -> la.address }) }.orEmpty()
                linkTracker.onBestNetworkChanged(best, dns, ips)?.let { decision ->
                    // When onAvailable arrives before DHCP/LinkProperties settle, debounce briefly so
                    // an immediate onLinkPropertiesChanged coalesces into one single network.update.
                    val debounceMs = if (dns.isEmpty() || ips.isEmpty()) LINK_SETTLE_DEBOUNCE_MS else 0L
                    CoreRuntime.updateNetworkAsync(
                        dnsServers = decision.dnsServers,
                        interfaceChanged = decision.interfaceChanged,
                        debounceMs = debounceMs,
                    )
                }
            }
        }
        val request = NetworkRequest.Builder()
            .addCapability(NetworkCapabilities.NET_CAPABILITY_INTERNET)
            .addCapability(NetworkCapabilities.NET_CAPABILITY_NOT_VPN)
            .build()
        networks.clear()
        linkTracker.reset()
        networkCallback = callback
        runCatching {
            // Track every physical internet network (including Android 12+) so validated cellular
            // remains available if Wi-Fi loses NET_CAPABILITY_VALIDATED (fake-connected Wi-Fi).
            cm.registerNetworkCallback(request, callback)
        }.onFailure {
            networkCallback = null
            Log.w(TAG, "Watching the network failed: ${it.message}")
        }
    }

    /** Tells Android what the VPN runs on: it derives metering, validation and "connected" from it. */
    private fun applyUnderlyingNetworks() {
        if (tunnelIpv6 == null) return
        val ranked = networks.ranked
        // Before the first report nothing is known, which is not the same as being offline.
        if (ranked.isEmpty() && !hadNetwork) return
        hadNetwork = true
        runCatching { setUnderlyingNetworks(ranked.toTypedArray()) }
            .onFailure { Log.w(TAG, "setUnderlyingNetworks failed: ${it.message}") }
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q && ranked.isNotEmpty()) {
            val desiredMetered = networks.isBestMetered
            val currentMetered = tunnelMetered
            if (currentMetered != null && currentMetered != desiredMetered) {
                tunnelMetered = desiredMetered
                reloadTunnel()
            }
        }
    }

    @Volatile
    private var hadNetwork = false

    private fun NetworkCapabilities.toInfo() = UnderlyingNetworks.Info(
        validated = hasCapability(NetworkCapabilities.NET_CAPABILITY_VALIDATED),
        transport = when {
            hasTransport(NetworkCapabilities.TRANSPORT_ETHERNET) -> UnderlyingNetworks.Transport.ETHERNET
            hasTransport(NetworkCapabilities.TRANSPORT_WIFI) -> UnderlyingNetworks.Transport.WIFI
            hasTransport(NetworkCapabilities.TRANSPORT_CELLULAR) -> UnderlyingNetworks.Transport.CELLULAR
            else -> UnderlyingNetworks.Transport.OTHER
        },
        metered = !hasCapability(NetworkCapabilities.NET_CAPABILITY_NOT_METERED),
    )

    private fun unregisterNetworkMonitor() {
        val cb = networkCallback ?: return
        networkCallback = null
        hadNetwork = false
        networks.clear()
        linkTracker.reset()
        runCatching { connectivityManager?.unregisterNetworkCallback(cb) }
    }

    private fun triggerWakeNetworkRecovery(staleConnectionBeforeMs: Long? = null) {
        val status = CoreRuntime.status.value
        if (status.state != VpnRunState.RUNNING && status.localProxy != VpnRunState.RUNNING) return
        val best = networks.best
        val dns = best?.let { net ->
            runCatching { connectivityManager?.getLinkProperties(net) }.getOrNull()
                ?.let { NetworkLinkTracker.extractRoutableDnsServers(it.dnsServers) }
                ?.takeIf { it.isNotEmpty() }
        }
        CoreRuntime.triggerWakeRecoveryAsync(
            dnsServers = dns,
            staleConnectionBeforeMs = staleConnectionBeforeMs,
        )
    }

    private fun registerScreenReceiver() {
        val interactive = powerManager?.isInteractive ?: true
        val idle = powerManager?.isDeviceIdleMode == true
        val lightIdle = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
            powerManager?.isDeviceLightIdleMode == true
        } else {
            false
        }
        screenInteractive.value = interactive
        sleepStartedAtWallMs = if (!interactive || idle || lightIdle) System.currentTimeMillis() else null
        wakeRecovery.reset(
            isInteractive = interactive,
            isDeviceIdle = idle,
            nowMs = SystemClock.elapsedRealtime(),
            isDeviceLightIdle = lightIdle,
        )
        if (screenReceiverRegistered) return
        val filter = IntentFilter().apply {
            addAction(Intent.ACTION_SCREEN_ON)
            addAction(Intent.ACTION_SCREEN_OFF)
            addAction(PowerManager.ACTION_DEVICE_IDLE_MODE_CHANGED)
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
                addAction(PowerManager.ACTION_DEVICE_LIGHT_IDLE_MODE_CHANGED)
            }
        }
        runCatching {
            ContextCompat.registerReceiver(
                this,
                screenStateReceiver,
                filter,
                ContextCompat.RECEIVER_NOT_EXPORTED,
            )
            screenReceiverRegistered = true
        }.onFailure { Log.w(TAG, "Registering screen receiver failed: ${it.message}") }
    }

    private fun unregisterScreenReceiver() {
        if (!screenReceiverRegistered) return
        screenReceiverRegistered = false
        runCatching { unregisterReceiver(screenStateReceiver) }
    }

    private fun startNotificationUpdater() {
        notificationJob?.cancel()
        val manager = getSystemService<NotificationManager>() ?: return
        registerScreenReceiver()
        notificationJob = serviceScope.launch {
            // Mode, profile, VPN or local-proxy transitions always update the notification immediately.
            launch {
                CoreRuntime.status
                    .map { Triple(it.state, it.localProxy, it.mode) to it.profileName }
                    .distinctUntilChanged()
                    .collect {
                        notifyIfActive(manager)
                    }
            }
            // Periodic speed updates pause while the screen is off and refresh once upon wake.
            launch {
                screenInteractive.collectLatest { interactive ->
                    if (!interactive) return@collectLatest
                    CoreRuntime.traffic.collect {
                        notifyIfActive(manager, requireInteractive = true)
                        delay(NOTIFICATION_INTERVAL_MS)
                    }
                }
            }
        }
    }

    private fun notifyIfActive(manager: NotificationManager, requireInteractive: Boolean = false) {
        if (requireInteractive && powerManager?.isInteractive == false) return
        val status = CoreRuntime.status.value
        if (status.state != VpnRunState.RUNNING && status.localProxy != VpnRunState.RUNNING) return
        val (title, text) = currentNotificationContent(status)
        val notification = synchronized(notificationLock) {
            if (title == lastNotificationTitle && text == lastNotificationText) return
            lastNotificationTitle = title
            lastNotificationText = text
            notificationBuilder
                .setContentTitle(title)
                .setContentText(text)
                .build()
        }
        manager.notify(NOTIFICATION_ID, notification)
    }

    private fun currentNotificationContent(status: CoreStatus): Pair<String, String> {
        if (status.state != VpnRunState.RUNNING) {
            if (status.localProxy != VpnRunState.RUNNING || target == Target.RUNNING) {
                return "Concord Surge 正在启动" to "正在加载配置"
            }
            val traffic = CoreRuntime.traffic.value
            return "本地代理 · ${status.profileName}" to "↑ ${formatRate(traffic.upBps)}   ↓ ${formatRate(traffic.downBps)}"
        }
        val traffic = CoreRuntime.traffic.value
        return "${status.profileName} · ${status.mode.label}" to "↑ ${formatRate(traffic.upBps)}   ↓ ${formatRate(traffic.downBps)}"
    }

    private fun currentNotification(): Notification {
        val (title, text) = currentNotificationContent(CoreRuntime.status.value)
        return synchronized(notificationLock) {
            lastNotificationTitle = title
            lastNotificationText = text
            notificationBuilder
                .setContentTitle(title)
                .setContentText(text)
                .build()
        }
    }

    private fun ensureNotificationChannel() {
        val manager = getSystemService<NotificationManager>() ?: return
        val channel = NotificationChannel(
            CHANNEL_ID,
            "Concord VPN 服务",
            NotificationManager.IMPORTANCE_LOW,
        ).apply {
            description = "显示代理运行状态与实时网速"
            setShowBadge(false)
        }
        manager.createNotificationChannel(channel)
    }

    private fun startForegroundCompat(notification: Notification) {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.UPSIDE_DOWN_CAKE) {
            startForeground(
                NOTIFICATION_ID,
                notification,
                ServiceInfo.FOREGROUND_SERVICE_TYPE_SPECIAL_USE,
            )
        } else {
            startForeground(NOTIFICATION_ID, notification)
        }
    }

    companion object {
        private const val TAG = "ConcordVpnService"
        private const val CHANNEL_ID = "concord_vpn_status"
        private const val NOTIFICATION_ID = 1001
        private const val NOTIFICATION_INTERVAL_MS = 2_000L
        private const val MAX_UID_CACHE_SIZE = 1024
        private const val LINK_SETTLE_DEBOUNCE_MS = 150L

        const val TUN_MTU = 9000
        const val TUN_DNS_IPV4 = "172.19.0.2"

        const val ACTION_START = "io.concordsurge.core.action.START_VPN"
        const val ACTION_STOP = "io.concordsurge.core.action.STOP_VPN"

        private const val ACTION_LOCAL_PROXY = "io.concordsurge.core.action.LOCAL_PROXY"

        /** Does nothing when the VPN is already on or on its way. */
        fun startService(context: Context) {
            if (!CoreRuntime.markStarting()) return
            val intent = Intent(context, ConcordVpnService::class.java).apply { action = ACTION_START }
            try {
                context.startForegroundService(intent)
            } catch (t: Throwable) {
                CoreRuntime.reportStartFailure("系统拒绝启动 VPN 服务：${t.message}")
                throw t
            }
        }

        fun holdLocalProxy(context: Context) {
            context.startForegroundService(
                Intent(context, ConcordVpnService::class.java).apply { action = ACTION_LOCAL_PROXY },
            )
        }

        /** After the local proxy stopped. */
        fun releaseIfIdle() {
            current?.releaseIfIdle()
        }

        /** Lives in the same process as every caller, so no intent (and no background limit) is needed. */
        @Volatile
        var current: ConcordVpnService? = null
            private set

        private val transitions = Mutex()

        fun requestStop() {
            val service = current
            // Without a service nothing would ever end a start that got stuck on its way there.
            if (service != null) service.request(Target.STOPPED) else CoreRuntime.shutDownAsync()
        }

        private fun formatRate(bps: Long): String {
            if (bps < 1024L) return "$bps B/s"
            val kb = bps / 1024.0
            if (kb < 1024.0) return "%.1f KB/s".format(kb)
            val mb = kb / 1024.0
            return "%.2f MB/s".format(mb)
        }
    }
}
