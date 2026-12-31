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
import io.concordsurge.shared.model.ProxyOverview
import io.concordsurge.shared.model.SharedJson
import io.concordsurge.shared.model.TrafficSnapshot
import io.concordsurge.shared.model.VpnRunState
import kotlinx.serialization.encodeToString
import kotlinx.serialization.json.Json
import java.io.File
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicReference

/**
 * Pure mapper from `:shared` live models into the decoupled [ConcordSnapshot] consumed by `:scripting`.
 */
object ConcordSnapshotMapper {
    private val localProxyServices = setOf("mixed", "http", "listener")

    fun map(
        status: CoreStatus,
        traffic: TrafficSnapshot,
        proxyOverview: ProxyOverview = ProxyOverview(),
    ): ConcordSnapshot {
        val running = isEngineActive(status)
        val (proxyHost, proxyPort) = if (running) {
            resolveHttpProxyEndpoint(status.internalProxyPort, status.engine.listeners)
        } else {
            null to 0
        }

        val groups = proxyOverview.groups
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
 * Production `:app` implementation of [ConcordScriptingHost].
 *
 * - Foreground: receives zero-overhead in-memory updates from [io.concordsurge.ui.MainViewModel]
 *   and throttles persisting a non-sensitive summary snapshot to `filesDir/scripting/concord_snapshot.json`.
 * - Background (when only `ScriptWidgetWorker` wakes `:app`): reads the cached summary and performs
 *   a short, non-starting (`flags = 0`) bind probe to `:core` if it is already running, then unbinds
 *   immediately (zero persistent background services, zero cold-start of `:core`).
 */
class AppConcordScriptingHost(
    private val appContext: Context,
) : ConcordScriptingHost {

    private val diskCache = ConcordSnapshotDiskCache(
        File(File(appContext.filesDir, "scripting"), "concord_snapshot.json"),
    )

    @Volatile
    private var liveSnapshot: ConcordSnapshot? = null

    @Volatile
    private var liveUpdatedAtMs: Long = 0L

    @Volatile
    private var lastPersistedAtMs: Long = 0L

    @Volatile
    private var lastPersistedKey: String = ""

    fun updateLive(
        status: CoreStatus,
        traffic: TrafficSnapshot,
        proxyOverview: ProxyOverview,
    ) {
        val mapped = ConcordSnapshotMapper.map(status, traffic, proxyOverview)
        val now = System.currentTimeMillis()
        liveSnapshot = mapped
        liveUpdatedAtMs = now

        val structuralKey = "${mapped.isRunning}|${mapped.activeProfileName}|${mapped.outboundMode}|${mapped.httpProxyPort}|${mapped.policyGroups.size}"
        if (structuralKey != lastPersistedKey || now - lastPersistedAtMs >= PERSIST_THROTTLE_MS) {
            lastPersistedKey = structuralKey
            lastPersistedAtMs = now
            diskCache.write(mapped)
        }
    }

    override fun getSnapshot(): ConcordSnapshot {
        val now = System.currentTimeMillis()
        val live = liveSnapshot
        if (live != null && now - liveUpdatedAtMs <= LIVE_FRESH_WINDOW_MS) {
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
            ).copy(policyGroups = cached.policyGroups)
            liveSnapshot = merged
            liveUpdatedAtMs = now
            diskCache.write(merged)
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
     * Binds to `CoreIpcService` with `flags = 0` (never spawns `:core` if stopped), fetches live
     * `CoreStatus` JSON with a 500ms budget, and unbinds immediately.
     */
    private fun probeRunningCoreStatus(): CoreStatus? {
        val latch = CountDownLatch(1)
        val resultStatus = AtomicReference<CoreStatus?>(null)
        val conn = object : ServiceConnection {
            override fun onServiceConnected(name: ComponentName?, binder: IBinder?) {
                runCatching {
                    val svc = ICoreService.Stub.asInterface(binder)
                    val raw = svc?.statusJson
                    if (!raw.isNullOrBlank()) {
                        resultStatus.set(SharedJson.codec.decodeFromString<CoreStatus>(raw))
                    }
                }
                latch.countDown()
            }

            override fun onServiceDisconnected(name: ComponentName?) {
                latch.countDown()
            }
        }

        val bound = runCatching {
            appContext.bindService(Intent(appContext, CoreIpcService::class.java), conn, 0)
        }.getOrDefault(false)

        if (!bound) return null
        return try {
            latch.await(CORE_PROBE_TIMEOUT_MS, TimeUnit.MILLISECONDS)
            resultStatus.get()
        } catch (_: InterruptedException) {
            null
        } finally {
            runCatching { appContext.unbindService(conn) }
        }
    }

    companion object {
        private const val PERSIST_THROTTLE_MS = 15_000L
        private const val LIVE_FRESH_WINDOW_MS = 30_000L
        private const val CORE_PROBE_TIMEOUT_MS = 500L
        const val EXTRA_SCRIPTING_DEEP_LINK = "concord_scripting_deep_link"
    }
}
