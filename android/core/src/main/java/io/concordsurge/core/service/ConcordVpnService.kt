package io.concordsurge.core.service

import android.app.ActivityManager
import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.content.ComponentCallbacks2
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
import io.concordsurge.core.jni.ConcordPlatformHost
import io.concordsurge.core.runtime.CoreRuntime
import io.concordsurge.shared.model.TrafficSnapshot
import io.concordsurge.shared.model.VpnRunState
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.collectLatest
import kotlinx.coroutines.launch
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
    private var memoryPollJob: Job? = null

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
    }

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        when (intent?.action) {
            ACTION_STOP -> {
                serviceScope.launch { stopTunnelInternal() }
                return START_NOT_STICKY
            }

            ACTION_START, SERVICE_INTERFACE, null -> {
                startForegroundCompat(buildNotification("正在启动 Concord 内核…", null))
                serviceScope.launch { startTunnelInternal() }
                return START_STICKY
            }
        }
        return START_NOT_STICKY
    }

    override fun onRevoke() {
        Log.i(TAG, "VPN permission revoked by system")
        serviceScope.launch { stopTunnelInternal() }
    }

    override fun onDestroy() {
        unregisterNetworkMonitor()
        notificationJob?.cancel()
        memoryPollJob?.cancel()
        serviceScope.cancel()
        super.onDestroy()
    }

    override fun onLowMemory() {
        super.onLowMemory()
        CoreRuntime.setPressureAsync(PRESSURE_RELAY)
        serviceScope.launch { CoreRuntime.releaseMemory() }
    }

    @Suppress("DEPRECATION")
    override fun onTrimMemory(level: Int) {
        super.onTrimMemory(level)
        val pressure = when (level) {
            ComponentCallbacks2.TRIM_MEMORY_RUNNING_MODERATE -> PRESSURE_NO_SCRIPTS
            ComponentCallbacks2.TRIM_MEMORY_RUNNING_LOW,
            ComponentCallbacks2.TRIM_MEMORY_MODERATE -> PRESSURE_NO_BODIES

            ComponentCallbacks2.TRIM_MEMORY_RUNNING_CRITICAL,
            ComponentCallbacks2.TRIM_MEMORY_COMPLETE -> PRESSURE_RELAY

            else -> PRESSURE_NONE
        }
        if (pressure != PRESSURE_NONE) {
            CoreRuntime.setPressureAsync(pressure)
            serviceScope.launch { CoreRuntime.releaseMemory() }
        }
    }

    private suspend fun startTunnelInternal() {
        if (CoreRuntime.status.value.state == VpnRunState.RUNNING) {
            return
        }
        val builder = Builder()
            .setSession("Concord Surge")
            .setMtu(TUN_MTU)
            .addAddress(TUN_IPV4_ADDRESS, TUN_IPV4_PREFIX)
            .addRoute("0.0.0.0", 0)
            .addDnsServer(TUN_DNS_IPV4)
            .setBlocking(false)

        val addresses = mutableListOf("$TUN_IPV4_ADDRESS/$TUN_IPV4_PREFIX")
        val ipv6Added = runCatching {
            builder.addAddress(TUN_IPV6_ADDRESS, TUN_IPV6_PREFIX)
            builder.addRoute("::", 0)
            true
        }.getOrDefault(false)
        if (ipv6Added) {
            addresses.add("$TUN_IPV6_ADDRESS/$TUN_IPV6_PREFIX")
        }

        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
            builder.setMetered(false)
        }
        runCatching { builder.addDisallowedApplication(packageName) }
            .onFailure { Log.w(TAG, "Failed to exclude self package: ${it.message}") }

        val pfd: ParcelFileDescriptor = builder.establish() ?: run {
            Log.e(TAG, "VpnService.Builder.establish() returned null (missing user consent?)")
            stopForeground(STOP_FOREGROUND_REMOVE)
            stopSelf()
            return
        }

        val fd = pfd.detachFd()
        try {
            CoreRuntime.attachTun(
                fd = fd,
                platformHost = platformHost,
                mtu = TUN_MTU,
                addresses = addresses,
                dnsServers = listOf(TUN_DNS_IPV4),
            )
            registerNetworkMonitor()
            startNotificationUpdater()
            startMitmMemoryPoller()
        } catch (t: Throwable) {
            Log.e(TAG, "Failed to attach TUN to Concord: ${t.message}", t)
            runCatching { ParcelFileDescriptor.adoptFd(fd).close() }
            stopForeground(STOP_FOREGROUND_REMOVE)
            stopSelf()
        }
    }

    private suspend fun stopTunnelInternal() {
        unregisterNetworkMonitor()
        notificationJob?.cancel()
        notificationJob = null
        memoryPollJob?.cancel()
        memoryPollJob = null
        runCatching { CoreRuntime.detachTun() }
            .onFailure { Log.w(TAG, "detachTun failed: ${it.message}") }
        stopForeground(STOP_FOREGROUND_REMOVE)
        stopSelf()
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
            CoreRuntime.traffic.collectLatest { snap ->
                val status = CoreRuntime.status.value
                val title = "Concord Surge · ${status.mode.label} · ${status.profileName}"
                manager.notify(NOTIFICATION_ID, buildNotification(title, snap))
            }
        }
    }

    private fun startMitmMemoryPoller() {
        memoryPollJob?.cancel()
        val am = getSystemService<ActivityManager>() ?: return
        val memInfo = ActivityManager.MemoryInfo()
        memoryPollJob = serviceScope.launch {
            CoreRuntime.status.collectLatest { st ->
                while (st.mitmCapture && st.state == VpnRunState.RUNNING) {
                    am.getMemoryInfo(memInfo)
                    val level = when {
                        memInfo.lowMemory -> PRESSURE_NO_BODIES
                        memInfo.availMem < memInfo.threshold * 2 -> PRESSURE_NO_SCRIPTS
                        else -> PRESSURE_NONE
                    }
                    CoreRuntime.setPressureAsync(level)
                    if (level >= PRESSURE_NO_BODIES) {
                        CoreRuntime.releaseMemory()
                    }
                    delay(MEMORY_POLL_INTERVAL_MS)
                }
            }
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
            "正在连接代理内核…"
        }
        return NotificationCompat.Builder(this, CHANNEL_ID)
            .setSmallIcon(android.R.drawable.stat_sys_vp_phone_call)
            .setContentTitle(title)
            .setContentText(contentText)
            .setOngoing(true)
            .setOnlyAlertOnce(true)
            .addAction(0, "断开", stopPending)
            .build()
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
        private const val MEMORY_POLL_INTERVAL_MS = 15_000L
        private const val MAX_UID_CACHE_SIZE = 512

        private const val PRESSURE_NONE = 0
        private const val PRESSURE_NO_SCRIPTS = 1
        private const val PRESSURE_NO_BODIES = 2
        private const val PRESSURE_RELAY = 3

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

        fun stopService(context: Context) {
            val intent = Intent(context, ConcordVpnService::class.java).apply { action = ACTION_STOP }
            context.startService(intent)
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
