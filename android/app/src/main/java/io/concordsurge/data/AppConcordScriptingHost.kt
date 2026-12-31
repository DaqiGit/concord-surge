package io.concordsurge.data

import android.content.ComponentName
import android.content.Context
import android.content.Intent
import android.content.ServiceConnection
import android.os.IBinder
import android.os.Looper
import io.concordsurge.MainActivity
import io.concordsurge.core.ipc.CoreIpcService
import io.concordsurge.scripting.host.ConcordPolicyGroupInfo
import io.concordsurge.scripting.host.ConcordScriptingHost
import io.concordsurge.scripting.host.ConcordSnapshot
import io.concordsurge.shared.ipc.ICoreService
import io.concordsurge.shared.model.CoreStatus
import io.concordsurge.shared.model.EngineListener
import io.concordsurge.shared.model.ProxyGroupItem
import io.concordsurge.shared.model.ProxyOverview
import io.concordsurge.shared.model.SharedJson
import io.concordsurge.shared.model.TrafficSnapshot
import io.concordsurge.shared.model.VpnRunState
import kotlinx.serialization.encodeToString
import kotlinx.serialization.json.Json
import java.io.File
import java.util.concurrent.CountDownLatch
import java.util.concurrent.Executor
import java.util.concurrent.Executors
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicBoolean
import java.util.concurrent.atomic.AtomicReference

/**
 * Pure mapper from `:shared` live models into the decoupled [ConcordSnapshot] consumed by `:scripting`.
 */
object ConcordSnapshotMapper {
    private val localProxyServices = setOf("mixed", "http", "listener")

    fun mapPolicyGroups(groups: List<ProxyGroupItem>): List<ConcordPolicyGroupInfo> =
        groups
            .asSequence()
            .filterNot { it.hidden }
            .map { group ->
                ConcordPolicyGroupInfo(
                    name = group.name,
                    selected = group.now,
                    type = group.type,
                    candidates = group.all,
                )
            }
            .toList()

    fun map(
        status: CoreStatus,
        traffic: TrafficSnapshot,
        proxyOverview: ProxyOverview = ProxyOverview(),
        preMappedGroups: List<ConcordPolicyGroupInfo>? = null,
    ): ConcordSnapshot {
        val running = isEngineActive(status)
        val (proxyHost, proxyPort) = if (running) {
            resolveHttpProxyEndpoint(status.internalProxyPort, status.engine.listeners)
        } else {
            null to 0
        }

        val groups = preMappedGroups ?: mapPolicyGroups(proxyOverview.groups)

        return ConcordSnapshot(
            isRunning = running,
            activeProfileName = status.profileName,
            outboundMode = status.mode.wireValue,
            uploadBytes = traffic.totalUp,
            downloadBytes = traffic.totalDown,
            uploadRateBps = if (running) traffic.upBps else 0L,
            downloadRateBps = if (running) traffic.downBps else 0L,
            policyGroups = groups,
            httpProxyHost = proxyHost,
            httpProxyPort = proxyPort,
        )
    }

    fun isEngineActive(status: CoreStatus): Boolean =
        status.state == VpnRunState.RUNNING ||
            status.localProxy == VpnRunState.RUNNING ||
            status.engine.state.equals("running", ignoreCase = true)

    fun resolveHttpProxyEndpoint(
        internalProxyPort: Int,
        listeners: List<EngineListener>,
    ): Pair<String?, Int> {
        if (internalProxyPort in 1..65535) {
            return "127.0.0.1" to internalProxyPort
        }
        val preferred = listeners
            .filter { it.service.lowercase() in localProxyServices }
            .sortedBy {
                when (it.service.lowercase()) {
                    "mixed" -> 0
                    "http" -> 1
                    else -> 2
                }
            }
            .firstOrNull()
            ?: return null to 0

        val rawAddr = preferred.address.trim()
        val port = rawAddr.substringAfterLast(':', "").toIntOrNull()
        if (port == null || port !in 1..65535) return null to 0
        val rawHost = rawAddr.substringBeforeLast(':', "").trim().removeSurrounding("[", "]")
        val host = when {
            rawHost.isBlank() || rawHost == "0.0.0.0" || rawHost == "::" -> "127.0.0.1"
            else -> rawHost
        }
        return host to port
    }
}

/**
 * Lightweight on-disk cache of non-sensitive Concord status summary used when home screen widgets
 * refresh in the background while `MainActivity` is closed.
 */
internal class ConcordSnapshotDiskCache(
    private val file: File,
) {
    private val json = Json { ignoreUnknownKeys = true; encodeDefaults = true }
    private val lock = Any()

    fun read(): ConcordSnapshot? = synchronized(lock) {
        if (!file.exists()) return null
        runCatching {
            json.decodeFromString<ConcordSnapshot>(file.readText(Charsets.UTF_8))
        }.getOrNull()
    }

    fun write(snapshot: ConcordSnapshot) = synchronized(lock) {
        runCatching {
            file.parentFile?.mkdirs()
            val tmp = File(file.parentFile, "${file.name}.tmp")
            tmp.writeText(json.encodeToString(snapshot), Charsets.UTF_8)
            if (!tmp.renameTo(file)) {
                file.writeText(tmp.readText(Charsets.UTF_8), Charsets.UTF_8)
                tmp.delete()
            }
        }
    }
}

/**
 * Coalescing asynchronous writer + reference-equality policy-group mapper so 1 Hz foreground
 * traffic updates on the main thread never perform disk I/O or rebuild unchanged group lists.
 */
internal class SnapshotLiveStateCoordinator(
    private val diskCache: ConcordSnapshotDiskCache,
    private val persistExecutor: Executor,
    private val nowMs: () -> Long = System::currentTimeMillis,
    private val persistThrottleMs: Long = 15_000L,
) {
    private val groupLock = Any()
    private var lastRawGroupsRef: List<ProxyGroupItem>? = null
    private var lastMappedGroups: List<ConcordPolicyGroupInfo> = emptyList()

    private val pendingWrite = AtomicReference<ConcordSnapshot?>(null)
    private val writeScheduled = AtomicBoolean(false)

    @Volatile
    private var lastPersistedAtMs: Long = 0L

    @Volatile
    private var lastPersistedKey: String = ""

    @Volatile
    var liveSnapshot: ConcordSnapshot? = null
        private set

    @Volatile
    var liveUpdatedAtMs: Long = 0L
        private set

    fun updateLive(
        status: CoreStatus,
        traffic: TrafficSnapshot,
        proxyOverview: ProxyOverview,
    ): ConcordSnapshot {
        val mappedGroups = mapGroupsCached(proxyOverview.groups)
        val mapped = ConcordSnapshotMapper.map(
            status = status,
            traffic = traffic,
            proxyOverview = proxyOverview,
            preMappedGroups = mappedGroups,
        )
        val now = nowMs()
        liveSnapshot = mapped
        liveUpdatedAtMs = now

        val structuralKey = "${mapped.isRunning}|${mapped.activeProfileName}|${mapped.outboundMode}|${mapped.httpProxyPort}|${mapped.policyGroups.size}"
        if (structuralKey != lastPersistedKey || now - lastPersistedAtMs >= persistThrottleMs) {
            lastPersistedKey = structuralKey
            lastPersistedAtMs = now
            enqueueDiskWrite(mapped)
        }
        return mapped
    }

    fun recordAndPersistAsync(snapshot: ConcordSnapshot) {
        liveSnapshot = snapshot
        liveUpdatedAtMs = nowMs()
        enqueueDiskWrite(snapshot)
    }

    private fun mapGroupsCached(groups: List<ProxyGroupItem>): List<ConcordPolicyGroupInfo> =
        synchronized(groupLock) {
            if (groups === lastRawGroupsRef) {
                return lastMappedGroups
            }
            val mapped = ConcordSnapshotMapper.mapPolicyGroups(groups)
            lastRawGroupsRef = groups
            lastMappedGroups = mapped
            mapped
        }

    private fun enqueueDiskWrite(snapshot: ConcordSnapshot) {
        pendingWrite.set(snapshot)
        if (!writeScheduled.compareAndSet(false, true)) return
        persistExecutor.execute {
            while (true) {
                val latest = pendingWrite.getAndSet(null)
                if (latest != null) {
                    diskCache.write(latest)
                }
                writeScheduled.set(false)
                if (pendingWrite.get() == null || !writeScheduled.compareAndSet(false, true)) {
                    break
                }
            }
        }
    }
}

/**
 * Production `:app` implementation of [ConcordScriptingHost].
 *
 * - Foreground: receives zero-I/O in-memory updates from [io.concordsurge.ui.MainViewModel],
 *   reuses mapped policy-group lists by reference identity, and coalesces disk persistence onto a
 *   single daemon background executor.
 * - Background (when only `ScriptWidgetWorker` wakes `:app`): reads the cached summary and performs
 *   a short, non-starting (`flags = 0`) bind probe to `:core` if it is already running. The
 *   `ServiceConnection.onServiceConnected` callback only stores the binder reference and signals a
 *   latch so all Binder IPC + JSON decoding execute strictly on the caller's background thread.
 */
class AppConcordScriptingHost(
    private val appContext: Context,
    persistExecutor: Executor = defaultPersistExecutor,
) : ConcordScriptingHost {

    private val diskCache = ConcordSnapshotDiskCache(
        File(File(appContext.filesDir, "scripting"), "concord_snapshot.json"),
    )
    private val coordinator = SnapshotLiveStateCoordinator(
        diskCache = diskCache,
        persistExecutor = persistExecutor,
    )

    fun updateLive(
        status: CoreStatus,
        traffic: TrafficSnapshot,
        proxyOverview: ProxyOverview,
    ) {
        coordinator.updateLive(status, traffic, proxyOverview)
    }

    override fun getSnapshot(): ConcordSnapshot {
        val now = System.currentTimeMillis()
        val live = coordinator.liveSnapshot
        if (live != null && now - coordinator.liveUpdatedAtMs <= LIVE_FRESH_WINDOW_MS) {
            return live
        }

        val cached = live ?: diskCache.read() ?: ConcordSnapshot()
        // Never block the main thread with a synchronous IPC probe.
        if (Looper.myLooper() == Looper.getMainLooper()) {
            return cached
        }

        val probedStatus = probeRunningCoreStatus()
        if (probedStatus != null) {
            val merged = ConcordSnapshotMapper.map(
                status = probedStatus,
                traffic = TrafficSnapshot(
                    totalUp = cached.uploadBytes,
                    totalDown = cached.downloadBytes,
                ),
                preMappedGroups = cached.policyGroups,
            )
            coordinator.recordAndPersistAsync(merged)
            return merged
        }

        return cached.copy(
            isRunning = false,
            uploadRateBps = 0L,
            downloadRateBps = 0L,
            httpProxyHost = null,
            httpProxyPort = 0,
        )
    }

    override fun openAppUrl(url: String): Boolean {
        if (!url.startsWith("concordsurge://", ignoreCase = true)) return false
        return runCatching {
            val intent = Intent(appContext, MainActivity::class.java).apply {
                addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_SINGLE_TOP)
                putExtra(EXTRA_SCRIPTING_DEEP_LINK, url)
            }
            appContext.startActivity(intent)
            true
        }.getOrDefault(false)
    }

    /**
     * Binds to `CoreIpcService` with `flags = 0` (never spawns `:core` if stopped).
     * `onServiceConnected` runs on the main thread and ONLY hands off the `ICoreService` proxy;
     * the actual Binder IPC (`statusJson`) and JSON decoding run here on the caller's background
     * thread before unbinding immediately in `finally`.
     */
    private fun probeRunningCoreStatus(): CoreStatus? {
        val latch = CountDownLatch(1)
        val serviceRef = AtomicReference<ICoreService?>(null)
        val conn = object : ServiceConnection {
            override fun onServiceConnected(name: ComponentName?, binder: IBinder?) {
                serviceRef.set(ICoreService.Stub.asInterface(binder))
                latch.countDown()
            }

            override fun onServiceDisconnected(name: ComponentName?) {
                serviceRef.set(null)
                latch.countDown()
            }
        }

        val bound = runCatching {
            appContext.bindService(Intent(appContext, CoreIpcService::class.java), conn, 0)
        }.getOrDefault(false)

        if (!bound) return null
        return try {
            if (!latch.await(CORE_PROBE_TIMEOUT_MS, TimeUnit.MILLISECONDS)) {
                return null
            }
            val svc = serviceRef.get() ?: return null
            val raw = runCatching { svc.statusJson }.getOrNull()
            if (raw.isNullOrBlank()) null else runCatching {
                SharedJson.codec.decodeFromString<CoreStatus>(raw)
            }.getOrNull()
        } catch (_: InterruptedException) {
            Thread.currentThread().interrupt()
            null
        } finally {
            runCatching { appContext.unbindService(conn) }
        }
    }

    companion object {
        private const val LIVE_FRESH_WINDOW_MS = 30_000L
        private const val CORE_PROBE_TIMEOUT_MS = 500L
        const val EXTRA_SCRIPTING_DEEP_LINK = "concord_scripting_deep_link"

        private val defaultPersistExecutor: Executor by lazy {
            Executors.newSingleThreadExecutor { r ->
                Thread(r, "concord-scripting-snapshot-io").apply { isDaemon = true }
            }
        }
    }
}
