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
import android.os.Handler
import android.os.Looper
import android.os.ParcelFileDescriptor
import android.os.PowerManager
import android.util.Log
import androidx.core.app.NotificationCompat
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
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.conflate
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import java.net.InetSocketAddress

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

    @Volatile
    private var networkCallback: ConnectivityManager.NetworkCallback? = null

    /** What the TUN in place was built with; null without one. */
    @Volatile
    private var tunnelIpv6: Boolean? = null
    private var notificationJob: Job? = null

    @Volatile
    private var cachedStopPendingIntent: PendingIntent? = null

    @Volatile
    private var cachedOpenAppPendingIntent: PendingIntent? = null

    @Volatile
    private var lastNotificationTitle: String? = null

    @Volatile
    private var lastNotificationText: String? = null

    private var screenOnReceiver: BroadcastReceiver? = null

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
                val src = parseSocketAddress(source)
                val dst = parseSocketAddress(target)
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
        cachedStopPendingIntent = buildStopPendingIntent()
        cachedOpenAppPendingIntent = buildOpenAppIntent()
        registerScreenOnReceiver()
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
        unregisterScreenOnReceiver()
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
            val builder = Builder()
                .setSession("Concord Surge")
                .setMtu(TUN_MTU)
                .addDnsServer(TUN_DNS_IPV4)
                .setBlocking(false)
            plan.addresses.forEach { builder.addAddress(it.address, it.length) }
            plan.routes.forEach { builder.addRoute(it.address, it.length) }
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
                builder.setMetered(false)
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
            CoreRuntime.detachTun()
            CoreRuntime.reportStartFailure(t.message ?: "启动 VPN 失败")
            leaveForegroundIfIdle()
        }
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
        notificationJob?.cancel()
        notificationJob = null
        lastNotificationTitle = null
        lastNotificationText = null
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
        val exclusive = Build.VERSION.SDK_INT >= Build.VERSION_CODES.S
        val callback = object : ConnectivityManager.NetworkCallback() {
            private var reported: Network? = null

            override fun onAvailable(network: Network) {
                networks.available(network, exclusive)
                onNetworksChanged()
            }

            override fun onCapabilitiesChanged(network: Network, capabilities: NetworkCapabilities) {
                if (networks.update(network, capabilities.toInfo())) onNetworksChanged()
            }

            override fun onLinkPropertiesChanged(network: Network, linkProperties: LinkProperties) {
                if (network != networks.best) return
                CoreRuntime.updateNetworkAsync(linkProperties.extractDnsAddresses(), interfaceChanged = false)
            }

            override fun onLost(network: Network) {
                networks.lost(network)
                onNetworksChanged()
            }

            private fun onNetworksChanged() {
                if (networkCallback !== this) return
                applyUnderlyingNetworks()
                val best = networks.best
                if (best == reported) return
                reported = best
                if (best == null) return
                val dns = cm.getLinkProperties(best)?.extractDnsAddresses()
                CoreRuntime.updateNetworkAsync(dnsServers = dns, interfaceChanged = true)
            }
        }
        val request = NetworkRequest.Builder()
            .addCapability(NetworkCapabilities.NET_CAPABILITY_INTERNET)
            .addCapability(NetworkCapabilities.NET_CAPABILITY_NOT_VPN)
            .build()
        networks.clear()
        networkCallback = callback
        runCatching {
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) {
                cm.registerBestMatchingNetworkCallback(request, callback, Handler(Looper.getMainLooper()))
            } else {
                cm.registerNetworkCallback(request, callback)
            }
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
    )

    private fun unregisterNetworkMonitor() {
        val cb = networkCallback ?: return
        networkCallback = null
        hadNetwork = false
        networks.clear()
        runCatching { connectivityManager?.unregisterNetworkCallback(cb) }
    }

    private fun LinkProperties.extractDnsAddresses(): List<String> =
        dnsServers.mapNotNull { addr ->
            val host = addr.hostAddress?.substringBefore('%') ?: return@mapNotNull null
            if (host.contains(':')) "[$host]:53" else "$host:53"
        }

    private fun registerScreenOnReceiver() {
        val receiver = object : BroadcastReceiver() {
            override fun onReceive(context: Context?, intent: Intent?) {
                if (intent?.action != Intent.ACTION_SCREEN_ON) return
                serviceScope.launch { refreshNotificationIfChanged() }
            }
        }
        screenOnReceiver = receiver
        val filter = IntentFilter(Intent.ACTION_SCREEN_ON)
        runCatching {
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
                registerReceiver(receiver, filter, RECEIVER_NOT_EXPORTED)
            } else {
                registerReceiver(receiver, filter)
            }
        }.onFailure {
            screenOnReceiver = null
            Log.w(TAG, "registerScreenOnReceiver failed: ${it.message}")
        }
    }

    private fun unregisterScreenOnReceiver() {
        val receiver = screenOnReceiver ?: return
        screenOnReceiver = null
        runCatching { unregisterReceiver(receiver) }
    }

    private fun refreshNotificationIfChanged(manager: NotificationManager? = getSystemService<NotificationManager>()) {
        if (manager == null) return
        if (powerManager?.isInteractive == false) return
        val status = CoreRuntime.status.value
        if (status.state != VpnRunState.RUNNING && status.localProxy != VpnRunState.RUNNING) return
        val (title, text) = currentNotificationContent(status)
        if (title == lastNotificationTitle && text == lastNotificationText) return
        lastNotificationTitle = title
        lastNotificationText = text
        manager.notify(NOTIFICATION_ID, buildNotification(title, text))
    }

    private fun startNotificationUpdater() {
        notificationJob?.cancel()
        val manager = getSystemService<NotificationManager>() ?: return
        notificationJob = serviceScope.launch {
            combine(CoreRuntime.traffic, CoreRuntime.status) { _, _ -> }
                .conflate()
                .collect {
                    refreshNotificationIfChanged(manager)
                    delay(NOTIFICATION_INTERVAL_MS)
                }
        }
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
        lastNotificationTitle = title
        lastNotificationText = text
        return buildNotification(title, text)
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

    private fun buildNotification(title: String, contentText: String): Notification {
        val stopPending = cachedStopPendingIntent ?: buildStopPendingIntent().also { cachedStopPendingIntent = it }
        val openPending = cachedOpenAppPendingIntent ?: buildOpenAppIntent()?.also { cachedOpenAppPendingIntent = it }
        return NotificationCompat.Builder(this, CHANNEL_ID)
            .setSmallIcon(R.drawable.ic_concord_status)
            .setContentTitle(title)
            .setContentText(contentText)
            .setOngoing(true)
            .setContentIntent(openPending)
            .setOnlyAlertOnce(true)
            .addAction(0, "断开", stopPending)
            .build()
    }

    private fun buildStopPendingIntent(): PendingIntent {
        val stopIntent = Intent(this, ConcordVpnService::class.java).apply { action = ACTION_STOP }
        return PendingIntent.getService(
            this,
            1,
            stopIntent,
            PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE,
        )
    }

    private fun buildOpenAppIntent(): PendingIntent? =
        packageManager.getLaunchIntentForPackage(packageName)?.let {
            PendingIntent.getActivity(this, 2, it, PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE)
        }

    private fun parseSocketAddress(address: String): InetSocketAddress =
        SocketAddressParser.parse(address)

    companion object {
        private const val TAG = "ConcordVpnService"
        private const val CHANNEL_ID = "concord_vpn_status"
        private const val NOTIFICATION_ID = 1001
        private const val NOTIFICATION_INTERVAL_MS = 2_000L
        private const val MAX_UID_CACHE_SIZE = 1024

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
