package io.concordsurge.core.runtime

import android.content.Context
import android.os.Build
import android.os.Debug
import android.util.Log
import io.concordsurge.core.config.YamlConfigEditor
import io.concordsurge.core.config.YamlMemoryGuard
import io.concordsurge.core.jni.ConcordNative
import io.concordsurge.core.jni.ConcordPlatformHost
import io.concordsurge.core.mitm.MitmTrustChecker
import io.concordsurge.core.observability.ObservabilityStore
import io.concordsurge.core.rpc.JsonRpcClient
import io.concordsurge.core.rpc.RpcException
import io.concordsurge.core.rpc.StreamHandle
import io.concordsurge.shared.model.CoreStatus
import io.concordsurge.shared.model.CoreWarning
import io.concordsurge.shared.model.MemorySnapshot
import io.concordsurge.shared.model.MitmConfigState
import io.concordsurge.shared.model.MitmTrustStatus
import io.concordsurge.shared.model.ProfileMeta
import io.concordsurge.shared.model.ProxyMode
import io.concordsurge.shared.model.RpcCallResult
import io.concordsurge.shared.model.TrafficSnapshot
import io.concordsurge.shared.model.VpnRunState
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.buildJsonArray
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import kotlinx.serialization.json.longOrNull
import kotlinx.serialization.json.put
import java.io.File
import java.security.MessageDigest
import java.util.concurrent.atomic.AtomicBoolean

/**
 * Process-wide Concord runtime manager living inside `android:process=":core"`.
 */
object CoreRuntime {
    private const val TAG = "CoreRuntime"

    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
    private val lifecycleMutex = Mutex()
    private val json = Json { ignoreUnknownKeys = true }

    private val startedCore = AtomicBoolean(false)
    private val initialized = AtomicBoolean(false)
    private val uiVisible = AtomicBoolean(false)

    @Volatile
    private var appContext: Context? = null

    @Volatile
    private var rpc: JsonRpcClient? = null

    @Volatile
    private var connectionStream: StreamHandle? = null

    @Volatile
    private var connectionCountersEnabled: Boolean = false

    @Volatile
    private var dnsStream: StreamHandle? = null

    @Volatile
    private var trafficStream: StreamHandle? = null

    val observability = ObservabilityStore()

    private val _status = MutableStateFlow(CoreStatus())
    val status: StateFlow<CoreStatus> = _status.asStateFlow()

    private val _traffic = MutableStateFlow(TrafficSnapshot())
    val traffic: StateFlow<TrafficSnapshot> = _traffic.asStateFlow()

    private val _counts = MutableStateFlow(ObservabilityStore.Counts(0, 0, 0))
    val counts: StateFlow<ObservabilityStore.Counts> = _counts.asStateFlow()

    fun attachContext(context: Context) {
        if (appContext == null) {
            appContext = context.applicationContext
            ensureDefaultProfileFile()
        }
    }

    private fun requireContext(): Context =
        checkNotNull(appContext) { "CoreRuntime.attachContext must be called first" }

    private fun concordHomeDir(): File = File(requireContext().filesDir, "concord").apply { mkdirs() }

    private fun profilesDir(): File = File(concordHomeDir(), "profiles").apply { mkdirs() }

    private fun activeProfileFile(): File = File(profilesDir(), "active.yaml")

    private fun profileMetaFile(): File = File(profilesDir(), "active.name")

    private fun effectiveProfileFile(): File = File(profilesDir(), "active.effective.yaml")

    private fun ensureDefaultProfileFile() {
        val file = activeProfileFile()
        if (!file.exists()) {
            file.writeText(YamlMemoryGuard.defaultProfileYaml())
            profileMetaFile().writeText("default.yaml")
        }
    }

    fun getProfileMeta(): ProfileMeta {
        ensureDefaultProfileFile()
        val file = activeProfileFile()
        val name = profileMetaFile().takeIf { it.exists() }?.readText()?.trim()
            ?.takeIf { it.isNotEmpty() } ?: "default.yaml"
        val bytes = file.readBytes()
        return ProfileMeta(
            name = name,
            path = file.absolutePath,
            updatedAtMs = file.lastModified(),
            sizeBytes = bytes.size.toLong(),
            sha256 = sha256Hex(bytes),
        )
    }

    fun readActiveProfileYaml(): String {
        ensureDefaultProfileFile()
        return activeProfileFile().readText()
    }

    fun getMitmConfig(): MitmConfigState =
        YamlConfigEditor.readMitmConfigFromYaml(readActiveProfileYaml())

    suspend fun ensureInitialized(): CoreStatus = lifecycleMutex.withLock {
        ensureDefaultProfileFile()
        val client = ensureRpcLocked()
        if (!initialized.get()) {
            val initParams = buildJsonObject {
                put("home", concordHomeDir().absolutePath)
                put("sdkInt", Build.VERSION.SDK_INT)
            }
            client.call("core.init", initParams)
            initialized.set(true)
            applyProfileLocked(client, activeProfileFile().readText(), getProfileMeta().name)
            ensureDnsWatchLocked(client)
            ensureConnectionWatchLocked(client, counters = uiVisible.get())
            if (uiVisible.get()) {
                ensureTrafficWatchLocked(client, intervalMs = 1000)
            }
        }
        _status.value
    }

    suspend fun saveAndApplyProfile(name: String, yamlContent: String): CoreStatus =
        lifecycleMutex.withLock {
            ensureDefaultProfileFile()
            val cleanName = name.trim().ifEmpty { "custom.yaml" }
            activeProfileFile().writeText(yamlContent)
            profileMetaFile().writeText(cleanName)
            val client = ensureRpcLocked()
            if (!initialized.get()) {
                val initParams = buildJsonObject {
                    put("home", concordHomeDir().absolutePath)
                    put("sdkInt", Build.VERSION.SDK_INT)
                }
                client.call("core.init", initParams)
                initialized.set(true)
            }
            applyProfileLocked(client, yamlContent, cleanName)
            ensureDnsWatchLocked(client)
            ensureConnectionWatchLocked(client, counters = uiVisible.get())
            _status.value
        }

    suspend fun prependRuleAndApply(ruleLine: String): CoreStatus {
        val meta = getProfileMeta()
        val updatedYaml = YamlConfigEditor.prependRuleToYaml(readActiveProfileYaml(), ruleLine)
        return saveAndApplyProfile(meta.name, updatedYaml)
    }

    suspend fun updateMitmConfigAndApply(
        enable: Boolean,
        decryptTls: Boolean,
        caFingerprint: String,
        hostnames: List<String>,
    ): CoreStatus {
        val meta = getProfileMeta()
        val updatedYaml = YamlConfigEditor.updateMitmConfigInYaml(
            yaml = readActiveProfileYaml(),
            enable = enable,
            decryptTls = decryptTls,
            caFingerprint = caFingerprint,
            hostnames = hostnames,
        )
        return saveAndApplyProfile(meta.name, updatedYaml)
    }

    suspend fun syncMitmTrust(): MitmTrustStatus = lifecycleMutex.withLock {
        val client = ensureInitializedClientLocked()
        val trust = MitmTrustChecker.probe(client)
        val trustedFp = if (trust.trusted) trust.fingerprint.orEmpty() else ""
        runCatching {
            client.call(
                "config.patch",
                buildJsonObject {
                    put("options", buildJsonObject {
                        put("mitmTrustedCa", trustedFp)
                    })
                },
            )
        }.onFailure { Log.w(TAG, "syncMitmTrust config.patch warning: ${it.message}") }
        _status.update { it.copy(mitmTrusted = trust.trusted) }
        trust
    }

    suspend fun closeConnection(id: Long): RpcCallResult {
        val params = buildJsonObject {
            put("ids", buildJsonArray { add(JsonPrimitive(id)) })
        }
        return invokeRawRpc("connection.close", params.toString())
    }

    suspend fun attachTun(
        fd: Int,
        platformHost: ConcordPlatformHost,
        mtu: Int,
        addresses: List<String>,
        dnsServers: List<String>,
        congestionController: String = "bbr",
    ): CoreStatus = lifecycleMutex.withLock {
        _status.update { it.copy(state = VpnRunState.STARTING, lastError = null) }
        val client = ensureRpcLocked()
        if (!initialized.get()) {
            val initParams = buildJsonObject {
                put("home", concordHomeDir().absolutePath)
                put("sdkInt", Build.VERSION.SDK_INT)
            }
            client.call("core.init", initParams)
            initialized.set(true)
            applyProfileLocked(client, activeProfileFile().readText(), getProfileMeta().name)
        }

        val hostResult = ConcordNative.setPlatformHost(platformHost)
        if (hostResult != 0) {
            _status.update { it.copy(state = VpnRunState.ERROR, lastError = "Failed to register PlatformHost") }
            error("concord_set_platform_host returned $hostResult")
        }

        try {
            val handle = ConcordNative.adoptFd(fd)
            if (handle == 0L) {
                error("concord_adopt_fd returned 0 (core not running)")
            }
            val tunParams = buildJsonObject {
                put("source", buildJsonObject {
                    put("kind", "inherited")
                    put("handle", handle)
                })
                put("mtu", mtu)
                put("address", buildJsonArray { addresses.forEach { add(JsonPrimitive(it)) } })
                put("dns", buildJsonArray { dnsServers.forEach { add(JsonPrimitive(it)) } })
                put("congestionController", congestionController)
            }
            client.call("tun.start", tunParams)
            ensureDnsWatchLocked(client)
            ensureConnectionWatchLocked(client, counters = uiVisible.get())
            ensureTrafficWatchLocked(client, intervalMs = if (uiVisible.get()) 1000 else 2000)

            _status.update {
                it.copy(
                    state = VpnRunState.RUNNING,
                    startedAtMs = System.currentTimeMillis(),
                    lastError = null,
                )
            }
        } catch (t: Throwable) {
            ConcordNative.setPlatformHost(null)
            _status.update {
                it.copy(
                    state = VpnRunState.ERROR,
                    lastError = t.message ?: "Failed to start TUN",
                )
            }
            throw t
        }
        _status.value
    }

    suspend fun detachTun(): CoreStatus = lifecycleMutex.withLock {
        _status.update { it.copy(state = VpnRunState.STOPPING) }
        val client = rpc
        try {
            if (client != null && client.isOpen() && initialized.get()) {
                runCatching { client.call("tun.stop") }
                    .onFailure { Log.w(TAG, "tun.stop warning: ${it.message}") }
            }
        } finally {
            ConcordNative.setPlatformHost(null)
            if (!uiVisible.get()) {
                trafficStream?.cancel()
                trafficStream = null
            }
            _traffic.value = TrafficSnapshot(timestampMs = System.currentTimeMillis())
            _status.update {
                it.copy(
                    state = VpnRunState.STOPPED,
                    startedAtMs = 0L,
                )
            }
            runCatching { client?.call("core.releaseMemory") }
        }
        _status.value
    }

    suspend fun setMode(mode: ProxyMode): CoreStatus = lifecycleMutex.withLock {
        val client = ensureInitializedClientLocked()
        client.call(
            "config.patch",
            buildJsonObject { put("mode", mode.wireValue) },
        )
        _status.update { it.copy(mode = mode, lastError = null) }
        _status.value
    }

    suspend fun setMitmCapture(enabled: Boolean): CoreStatus = lifecycleMutex.withLock {
        val client = ensureInitializedClientLocked()
        client.call(
            "config.patch",
            buildJsonObject {
                put("options", buildJsonObject {
                    put("mitmCapture", enabled)
                })
            },
        )
        _status.update { it.copy(mitmCapture = enabled, lastError = null) }
        _status.value
    }

    suspend fun releaseMemory(): Boolean {
        val client = rpc ?: return false
        if (!client.isOpen()) return false
        return runCatching {
            client.call("core.releaseMemory")
            true
        }.getOrDefault(false)
    }

    fun setPressureAsync(level: Int) {
        scope.launch {
            val client = rpc ?: return@launch
            if (!client.isOpen()) return@launch
            runCatching {
                client.call("core.setPressure", buildJsonObject { put("level", level.coerceIn(0, 3)) })
            }
        }
    }

    fun updateNetworkAsync(dnsServers: List<String>?, interfaceChanged: Boolean) {
        scope.launch {
            val client = rpc ?: return@launch
            if (!client.isOpen() || !initialized.get()) return@launch
            runCatching {
                val params = buildJsonObject {
                    if (dnsServers != null) {
                        put("dnsServers", buildJsonArray { dnsServers.forEach { add(JsonPrimitive(it)) } })
                    }
                    put("interfaceChanged", interfaceChanged)
                }
                client.call("network.update", params)
            }.onFailure { Log.w(TAG, "network.update warning: ${it.message}") }
        }
    }

    fun setUiVisible(visible: Boolean) {
        val changed = uiVisible.getAndSet(visible) != visible
        if (!changed && visible) return
        scope.launch {
            lifecycleMutex.withLock {
                val client = rpc ?: return@withLock
                if (!client.isOpen() || !initialized.get()) return@withLock
                if (visible) {
                    ensureConnectionWatchLocked(client, counters = true)
                    ensureTrafficWatchLocked(client, intervalMs = 1000)
                } else {
                    ensureConnectionWatchLocked(client, counters = false)
                    if (_status.value.state == VpnRunState.RUNNING) {
                        ensureTrafficWatchLocked(client, intervalMs = 2000)
                    } else {
                        trafficStream?.cancel()
                        trafficStream = null
                    }
                    runCatching { client.call("core.releaseMemory") }
                }
            }
        }
    }

    suspend fun getMemorySnapshot(): MemorySnapshot {
        val memInfo = Debug.MemoryInfo()
        Debug.getMemoryInfo(memInfo)

        val statsObj = rpc?.takeIf { it.isOpen() && initialized.get() }?.let { client ->
            runCatching {
                client.call("core.stats", JsonObject(emptyMap())).jsonObject
            }.getOrNull()
        }

        return CoreStatsParser.toMemorySnapshot(
            stats = statsObj,
            corePssKb = memInfo.totalPss,
            corePrivateDirtyKb = memInfo.totalPrivateDirty,
            activeConnections = observability.counts().activeConnections,
        )
    }

    suspend fun invokeRawRpc(method: String, paramsJson: String?): RpcCallResult {
        return try {
            val client = ensureInitializedClientLockedSafe()
            val paramsElem = paramsJson?.takeIf { it.isNotBlank() }?.let { json.parseToJsonElement(it) }
            val result = client.call(method, paramsElem)
            RpcCallResult(ok = true, resultJson = result.toString())
        } catch (e: RpcException) {
            RpcCallResult(ok = false, errorKind = e.kind, errorMessage = e.message)
        } catch (t: Throwable) {
            RpcCallResult(ok = false, errorKind = "internal", errorMessage = t.message ?: "RPC failed")
        }
    }

    private suspend fun ensureInitializedClientLockedSafe(): JsonRpcClient {
        ensureInitialized()
        return checkNotNull(rpc) { "RPC client not initialized" }
    }

    private suspend fun ensureInitializedClientLocked(): JsonRpcClient {
        val client = ensureRpcLocked()
        if (!initialized.get()) {
            val initParams = buildJsonObject {
                put("home", concordHomeDir().absolutePath)
                put("sdkInt", Build.VERSION.SDK_INT)
            }
            client.call("core.init", initParams)
            initialized.set(true)
            applyProfileLocked(client, activeProfileFile().readText(), getProfileMeta().name)
        }
        return client
    }

    private suspend fun ensureRpcLocked(): JsonRpcClient {
        if (startedCore.compareAndSet(false, true)) {
            val rc = ConcordNative.start()
            if (rc != 0) {
                startedCore.set(false)
                error("concord_start failed with code $rc")
            }
        }
        val existing = rpc
        if (existing != null && existing.isOpen()) {
            return existing
        }
        val client = JsonRpcClient(
            transport = ConcordNative,
            logger = { msg -> Log.w(TAG, msg) },
        )
        client.openAndHello()
        rpc = client
        return client
    }

    private suspend fun applyProfileLocked(
        client: JsonRpcClient,
        rawYaml: String,
        profileName: String,
    ) {
        val guardedYaml = YamlMemoryGuard.applyConservativeMitmLimits(rawYaml)
        val effectiveFile = effectiveProfileFile()
        val bytes = guardedYaml.toByteArray(Charsets.UTF_8)
        effectiveFile.writeBytes(bytes)
        val sha256 = sha256Hex(bytes)

        // Probe Android CA store before applying so MITM safely degrades when CA is untrusted.
        val trust = MitmTrustChecker.probe(client)
        val trustedCaFingerprint = if (trust.trusted) trust.fingerprint.orEmpty() else ""

        val currentStatus = _status.value
        val applyParams = buildJsonObject {
            put("source", buildJsonObject {
                put("whole", buildJsonObject {
                    put("path", effectiveFile.absolutePath)
                    put("sha256", sha256)
                    put("options", buildJsonObject {
                        put("mitmCapture", currentStatus.mitmCapture)
                        put("mitmTrustedCa", trustedCaFingerprint)
                        put("memoryWatchdog", true)
                        put("memoryLimit", YamlMemoryGuard.DEFAULT_MEMORY_LIMIT_BYTES)
                        put("memorySafetyMargin", YamlMemoryGuard.DEFAULT_MEMORY_SAFETY_MARGIN_BYTES)
                    })
                })
            })
        }
        val result = client.call("config.apply", applyParams).jsonObject
        val warnings = parseWarnings(result["warnings"] as? JsonArray)

        val mode = runCatching {
            val general = client.call("config.general").jsonObject
            ProxyMode.fromWire(general["mode"]?.jsonPrimitive?.content)
        }.getOrDefault(currentStatus.mode)

        _status.update {
            it.copy(
                profileName = profileName,
                mode = mode,
                mitmTrusted = trust.trusted,
                warnings = warnings,
                lastError = null,
            )
        }
    }

    private suspend fun ensureConnectionWatchLocked(client: JsonRpcClient, counters: Boolean) {
        if (connectionStream != null && connectionCountersEnabled == counters) return
        connectionStream?.cancel()
        connectionStream = null
        connectionCountersEnabled = counters
        connectionStream = client.subscribe(
            method = "connection.watch",
            params = buildJsonObject { put("counters", counters) },
            onSnapshot = { snapshot ->
                updateCounts(observability.applyConnectionSnapshot(snapshot))
            },
            onEvents = { events, _ ->
                var latest = observability.counts()
                for (event in events) {
                    val obj = event as? JsonObject ?: continue
                    latest = observability.applyConnectionDelta(obj)
                }
                updateCounts(latest)
            },
            onResync = {
                Log.w(TAG, "connection.watch requested resync; resubscribing")
                scope.launch {
                    lifecycleMutex.withLock {
                        connectionStream = null
                        val activeClient = rpc ?: return@withLock
                        if (activeClient.isOpen()) {
                            runCatching { ensureConnectionWatchLocked(activeClient, uiVisible.get()) }
                        }
                    }
                }
            },
        )
    }

    private suspend fun ensureDnsWatchLocked(client: JsonRpcClient) {
        if (dnsStream != null) return
        dnsStream = client.subscribe(
            method = "dns.watch",
            params = JsonObject(emptyMap()),
            onEvents = { events, _ ->
                updateCounts(observability.appendDnsEntries(events))
            },
        )
    }

    private suspend fun ensureTrafficWatchLocked(client: JsonRpcClient, intervalMs: Int) {
        trafficStream?.cancel()
        trafficStream = null
        trafficStream = client.subscribe(
            method = "traffic.watch",
            params = buildJsonObject {
                put("intervalMs", intervalMs)
                put("changesOnly", true)
            },
            onSnapshot = { snapshot ->
                (snapshot as? JsonObject)?.let(::publishTraffic)
            },
            onEvents = { events, _ ->
                (events.lastOrNull() as? JsonObject)?.let(::publishTraffic)
            },
        )
    }

    private fun publishTraffic(obj: JsonObject) {
        _traffic.value = TrafficSnapshot(
            upBps = obj["up"]?.jsonPrimitive?.longOrNull ?: 0L,
            downBps = obj["down"]?.jsonPrimitive?.longOrNull ?: 0L,
            totalUp = obj["totalUp"]?.jsonPrimitive?.longOrNull ?: 0L,
            totalDown = obj["totalDown"]?.jsonPrimitive?.longOrNull ?: 0L,
            timestampMs = System.currentTimeMillis(),
        )
    }

    private fun updateCounts(newCounts: ObservabilityStore.Counts) {
        _counts.value = newCounts
        _status.update {
            it.copy(
                activeConnections = newCounts.activeConnections,
                recentRequestsCount = newCounts.recentRequests,
                recentDnsCount = newCounts.recentDns,
            )
        }
    }

    private fun parseWarnings(arr: JsonArray?): List<CoreWarning> {
        if (arr == null) return emptyList()
        return arr.mapNotNull { elem ->
            val obj = elem as? JsonObject ?: return@mapNotNull null
            CoreWarning(
                code = obj["code"]?.jsonPrimitive?.content ?: "",
                message = obj["message"]?.jsonPrimitive?.content ?: obj.toString(),
                path = obj["path"]?.jsonPrimitive?.content ?: "",
                detail = obj["detail"]?.jsonPrimitive?.content ?: "",
            )
        }
    }

    private fun sha256Hex(bytes: ByteArray): String {
        val digest = MessageDigest.getInstance("SHA-256").digest(bytes)
        return digest.joinToString("") { "%02x".format(it) }
    }
}
