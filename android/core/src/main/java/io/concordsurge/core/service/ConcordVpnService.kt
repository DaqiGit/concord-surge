package io.concordsurge.core.service

import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.content.Context
import android.content.Intent
import android.content.pm.ServiceInfo
import android.net.ConnectivityManager
import android.net.LinkProperties
import android.net.Network
import android.net.VpnService
import android.os.Build
import android.os.ParcelFileDescriptor
import android.util.Log
import androidx.core.app.NotificationCompat
import androidx.core.content.getSystemService
import io.concordsurge.core.R
import io.concordsurge.core.jni.ConcordPlatformHost
import io.concordsurge.core.runtime.CoreRuntime
import io.concordsurge.core.settings.PerAppPlan
import io.concordsurge.shared.model.TrafficSnapshot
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
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import java.net.InetAddress
import java.net.InetSocketAddress
import java.net.URI
import java.util.concurrent.ConcurrentHashMap

/**
 * Isolated `:core` process VPN service hosting Concord's native engine and TUN interface.
 */
class ConcordVpnService : VpnService() {

    private val serviceScope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
    private val uidPackageCache = ConcurrentHashMap<Int, String>()

    private var networkCallback: ConnectivityManager.NetworkCallback? = null
    private var notificationJob: Job? = null

    private val connectivityManager: ConnectivityManager? by lazy {
        getSystemService<ConnectivityManager>()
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
            uidPackageCache[uid]?.let { return it }
            if (uidPackageCache.size >= MAX_UID_CACHE_SIZE) {
                uidPackageCache.clear()
            }
            val pkg = runCatching {
                packageManager.getPackagesForUid(uid)?.firstOrNull().orEmpty()
            }.getOrDefault("")
            uidPackageCache[uid] = pkg
            return pkg
        }
    }

    override fun onCreate() {
        super.onCreate()
        CoreRuntime.attachContext(this)
        ensureNotificationChannel()
        current = this
    }

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        lastStartId = startId
        if (intent?.action == ACTION_STOP) {
            request(Target.STOPPED)
            return START_NOT_STICKY
        }
        // ACTION_START, the system's always-on start, or a restart after the process was killed.
        startForegroundCompat(currentNotification())
        request(Target.RUNNING)
        return START_STICKY
    }

    override fun onRevoke() {
        Log.i(TAG, "VPN permission revoked by system")
        request(Target.STOPPED)
    }

    override fun onDestroy() {
        if (current === this) current = null
        unregisterNetworkMonitor()
        serviceScope.cancel()
        // The system can destroy the service without asking it to stop first.
        CoreRuntime.detachTunAsync()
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
    private fun request(wanted: Target, reload: Boolean = false) {
        target = wanted
        serviceScope.launch {
            transitions.withLock {
                val running = CoreRuntime.status.value.state == VpnRunState.RUNNING
                when (target) {
                    Target.RUNNING -> if (!running || reload) startTunnel()
                    Target.STOPPED -> stopTunnel()
                }
            }
        }
    }

    /** Builds a new TUN with the current per-app settings; Android swaps it in for the old one. */
    fun reloadTunnel() {
        if (target == Target.RUNNING) request(Target.RUNNING, reload = true)
    }

    private suspend fun startTunnel() {
        var tun: ParcelFileDescriptor? = null
        try {
            val addresses = mutableListOf("$TUN_IPV4_ADDRESS/$TUN_IPV4_PREFIX")
            val builder = Builder()
                .setSession("Concord Surge")
                .setMtu(TUN_MTU)
                .addAddress(TUN_IPV4_ADDRESS, TUN_IPV4_PREFIX)
                .addRoute("0.0.0.0", 0)
                .addDnsServer(TUN_DNS_IPV4)
                .setBlocking(false)
            val ipv6Added = runCatching {
                builder.addAddress(TUN_IPV6_ADDRESS, TUN_IPV6_PREFIX)
                builder.addRoute("::", 0)
            }.isSuccess
            if (ipv6Added) addresses.add("$TUN_IPV6_ADDRESS/$TUN_IPV6_PREFIX")
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
                builder.setMetered(false)
            }
            applyPerAppPlan(builder)

            // Load the profile before the TUN exists: until Concord reads from it, a TUN swallows
            // all traffic of the device.
            CoreRuntime.ensureConfigRunning()
            tun = checkNotNull(builder.establish()) { "系统未授权 VPN，请在应用内重新授权" }
            val established = tun
            CoreRuntime.attachTun(
                takeFd = established::detachFd,
                platformHost = platformHost,
                mtu = TUN_MTU,
                addresses = addresses,
                dnsServers = listOf(TUN_DNS_IPV4),
            )
            registerNetworkMonitor()
            startNotificationUpdater()
        } catch (e: CancellationException) {
            runCatching { tun?.close() }
            throw e
        } catch (t: Throwable) {
            Log.e(TAG, "Failed to start the VPN: ${t.message}", t)
            // A no-op once Concord has taken the descriptor over.
            runCatching { tun?.close() }
            // On a failed reload the previous TUN may still be attached.
            CoreRuntime.detachTun()
            CoreRuntime.reportStartFailure(t.message ?: "启动 VPN 失败")
            leaveForeground()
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
        unregisterNetworkMonitor()
        runCatching { CoreRuntime.detachTun() }
            .onFailure { Log.w(TAG, "detachTun failed: ${it.message}") }
        leaveForeground()
    }

    private fun leaveForeground() {
        unregisterNetworkMonitor()
        notificationJob?.cancel()
        notificationJob = null
        stopForeground(STOP_FOREGROUND_REMOVE)
        // Does nothing when another start has been delivered in the meantime.
        stopSelfResult(lastStartId)
    }

    private fun registerNetworkMonitor() {
        if (networkCallback != null) return
        val cm = connectivityManager ?: return
        val callback = object : ConnectivityManager.NetworkCallback() {
            override fun onAvailable(network: Network) {
                val dns = cm.getLinkProperties(network)?.extractDnsAddresses()
                CoreRuntime.updateNetworkAsync(dnsServers = dns, interfaceChanged = true)
            }

            override fun onLinkPropertiesChanged(network: Network, linkProperties: LinkProperties) {
                val dns = linkProperties.extractDnsAddresses()
                CoreRuntime.updateNetworkAsync(dnsServers = dns, interfaceChanged = false)
            }
        }
        runCatching {
            cm.registerDefaultNetworkCallback(callback)
            networkCallback = callback
        }.onFailure { Log.w(TAG, "registerDefaultNetworkCallback failed: ${it.message}") }
    }

    private fun unregisterNetworkMonitor() {
        val cb = networkCallback ?: return
        networkCallback = null
        runCatching { connectivityManager?.unregisterNetworkCallback(cb) }
    }

    private fun LinkProperties.extractDnsAddresses(): List<String> =
        dnsServers.mapNotNull { addr ->
            val host = addr.hostAddress?.substringBefore('%') ?: return@mapNotNull null
            if (host.contains(':')) "[$host]:53" else "$host:53"
        }

    private fun startNotificationUpdater() {
        notificationJob?.cancel()
        val manager = getSystemService<NotificationManager>() ?: return
        notificationJob = serviceScope.launch {
            combine(CoreRuntime.traffic, CoreRuntime.status) { _, _ -> }
                .conflate()
                .collect {
                    if (CoreRuntime.status.value.state == VpnRunState.RUNNING) {
                        manager.notify(NOTIFICATION_ID, currentNotification())
                    }
                    delay(NOTIFICATION_INTERVAL_MS)
                }
        }
    }

    private fun currentNotification(): Notification {
        val status = CoreRuntime.status.value
        if (status.state != VpnRunState.RUNNING) return buildNotification("Concord Surge 正在启动", null)
        return buildNotification("${status.profileName} · ${status.mode.label}", CoreRuntime.traffic.value)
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

    private fun buildNotification(title: String, traffic: TrafficSnapshot?): Notification {
        val stopIntent = Intent(this, ConcordVpnService::class.java).apply { action = ACTION_STOP }
        val stopPending = PendingIntent.getService(
            this,
            1,
            stopIntent,
            PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE,
        )
        val contentText = if (traffic != null) {
            "↑ ${formatRate(traffic.upBps)}   ↓ ${formatRate(traffic.downBps)}"
        } else {
            "正在加载配置"
        }
        return NotificationCompat.Builder(this, CHANNEL_ID)
            .setSmallIcon(R.drawable.ic_concord_status)
            .setContentTitle(title)
            .setContentText(contentText)
            .setOngoing(true)
            .setContentIntent(openAppIntent())
            .setOnlyAlertOnce(true)
            .addAction(0, "断开", stopPending)
            .build()
    }

    private fun openAppIntent(): PendingIntent? =
        packageManager.getLaunchIntentForPackage(packageName)?.let {
            PendingIntent.getActivity(this, 2, it, PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE)
        }

    private fun parseSocketAddress(address: String): InetSocketAddress {
        val uri = URI("tcp://$address")
        val host = requireNotNull(uri.host) { "Missing host in $address" }
        require(uri.port >= 0) { "Missing port in $address" }
        return InetSocketAddress(InetAddress.getByName(host), uri.port)
    }

    companion object {
        private const val TAG = "ConcordVpnService"
        private const val CHANNEL_ID = "concord_vpn_status"
        private const val NOTIFICATION_ID = 1001
        private const val NOTIFICATION_INTERVAL_MS = 1_000L
        private const val MAX_UID_CACHE_SIZE = 512

        const val TUN_MTU = 9000
        const val TUN_IPV4_ADDRESS = "172.19.0.1"
        const val TUN_IPV4_PREFIX = 30
        const val TUN_IPV6_ADDRESS = "fdfe:dcba:9876::1"
        const val TUN_IPV6_PREFIX = 126
        const val TUN_DNS_IPV4 = "172.19.0.2"

        const val ACTION_START = "io.concordsurge.core.action.START_VPN"
        const val ACTION_STOP = "io.concordsurge.core.action.STOP_VPN"

        fun startService(context: Context) {
            val intent = Intent(context, ConcordVpnService::class.java).apply { action = ACTION_START }
            context.startForegroundService(intent)
        }

        /** Lives in the same process as every caller, so no intent (and no background limit) is needed. */
        @Volatile
        var current: ConcordVpnService? = null
            private set

        private val transitions = Mutex()

        fun requestStop() {
            current?.request(Target.STOPPED)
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
