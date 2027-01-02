package io.concordsurge.core.runtime

import android.content.Context
import android.os.Build
import android.os.Debug
import android.system.Os
import android.system.OsConstants
import android.util.Log
import io.concordsurge.core.backup.BackupManager
import io.concordsurge.core.config.LastGoodProfile
import io.concordsurge.core.config.LosslessYamlNodeEditor
import io.concordsurge.core.config.ParsedProfileMetadata
import io.concordsurge.core.config.ProfileHistoryStore
import io.concordsurge.core.config.ProfileMetadataCache
import io.concordsurge.core.config.ProfileStore
import io.concordsurge.core.config.SmartGroupRuntimeRewriter
import io.concordsurge.core.config.SubscriptionBaseStore
import io.concordsurge.core.config.SubscriptionFetcher
import io.concordsurge.core.config.YamlConfigEditor
import io.concordsurge.core.config.YamlDnsEditor
import io.concordsurge.core.config.YamlInternalProxyInjector
import io.concordsurge.core.config.YamlLanConfigEditor
import io.concordsurge.core.config.YamlMemoryGuard
import io.concordsurge.core.config.YamlParseException
import io.concordsurge.core.config.YamlRuleEditor
import io.concordsurge.core.config.YamlTailscaleInjector
import io.concordsurge.core.config.writeAtomically
import io.concordsurge.core.controller.ControllerRuntime
import io.concordsurge.core.controller.ControllerSettings
import kotlinx.coroutines.withContext
import kotlinx.serialization.json.JsonElement
import io.concordsurge.core.controller.TemporaryRules
import io.concordsurge.core.jni.ConcordNative
import io.concordsurge.core.jni.ConcordPlatformHost
import io.concordsurge.core.jni.ConcordTransport
import io.concordsurge.core.logs.LogBuffer
import io.concordsurge.core.mitm.MitmHostOptions
import io.concordsurge.core.mitm.MitmModuleArguments
import io.concordsurge.core.mitm.MitmModuleIconStore
import io.concordsurge.core.mitm.MitmModulePathResolver
import io.concordsurge.core.mitm.MitmModuleViewParser
import io.concordsurge.core.mitm.MitmTrustChecker
import io.concordsurge.core.mitm.MitmTrustStateTracker
import io.concordsurge.core.mitm.YamlRewriteEditor
import io.concordsurge.core.observability.ObservabilityStore
// --- Package B ---
import io.concordsurge.core.observability.UsageBatchParser
import io.concordsurge.core.observability.UsageCollector
import io.concordsurge.core.observability.UsageDatabase
import io.concordsurge.core.rpc.JsonRpcClient
import io.concordsurge.core.rpc.RpcException
import io.concordsurge.core.rpc.StreamHandle
import io.concordsurge.core.service.ConcordVpnService
import io.concordsurge.core.service.LanAddressResolver
import io.concordsurge.core.settings.SettingsStore
import io.concordsurge.shared.model.BackupCreateResult
import io.concordsurge.shared.model.BackupRestoreResult
import io.concordsurge.shared.model.CoreSettings
import io.concordsurge.shared.model.CoreStatus
import io.concordsurge.shared.model.CoreWarning
import io.concordsurge.shared.model.DecodeLinksResult
import io.concordsurge.shared.model.DnsConfigState
import io.concordsurge.shared.model.DnsMode
import io.concordsurge.shared.model.EngineInfo
import io.concordsurge.shared.model.EngineListener
import io.concordsurge.shared.model.Ipv6Mode
import io.concordsurge.shared.model.LanProxyConfig
import io.concordsurge.shared.model.MemoryBudget
import io.concordsurge.shared.model.MemorySnapshot
import io.concordsurge.shared.model.MitmAdvancedUpdateRequest
import io.concordsurge.shared.model.MitmConfigState
import io.concordsurge.shared.model.MitmModuleArgumentsState
import io.concordsurge.shared.model.MitmModuleHeaderMeta
import io.concordsurge.shared.model.MitmModuleHeaderParser
import io.concordsurge.shared.model.MitmModuleItem
import io.concordsurge.shared.model.MitmModuleViewInfo
import io.concordsurge.shared.model.MitmModulesOverview
import io.concordsurge.shared.model.MitmRewriteConfig
import io.concordsurge.shared.model.MitmScriptItem
import io.concordsurge.shared.model.MitmTrustStatus
import io.concordsurge.shared.model.NetworkScriptsOverview
import io.concordsurge.shared.model.NO_LOCAL_PORT
import io.concordsurge.shared.model.NodeEditData
import io.concordsurge.shared.model.NodeReferences
import io.concordsurge.shared.model.OperationResult
import io.concordsurge.shared.model.PendingSubscriptionUpdatePreview
import io.concordsurge.shared.model.PerAppConfig
import io.concordsurge.shared.model.PerAppMode
import io.concordsurge.shared.model.PolicyStatsSnapshot
import io.concordsurge.shared.model.ProfileHistoryDiff
import io.concordsurge.shared.model.ProfileHistoryListResult
import io.concordsurge.shared.model.ProfileHistorySource
import io.concordsurge.shared.model.ProfileItem
import io.concordsurge.shared.model.ProfileListResult
import io.concordsurge.shared.model.ProfileMeta
import io.concordsurge.shared.model.ProviderListResult
import io.concordsurge.shared.model.ProviderType
import io.concordsurge.shared.model.ProxyGroupDraft
import io.concordsurge.shared.model.ProxyGroupEditData
import io.concordsurge.shared.model.ProxyMode
import io.concordsurge.shared.model.ProxyOverview
import io.concordsurge.shared.model.QuicBlockMode
import io.concordsurge.shared.model.RejectDropMode
import io.concordsurge.shared.model.RpcCallResult
import io.concordsurge.shared.model.RulesOverview
import io.concordsurge.shared.model.SettingsState
import io.concordsurge.shared.model.StormMatcherRules
import io.concordsurge.shared.model.SUBSCRIPTION_NEEDS_CONFIRMATION
import io.concordsurge.shared.model.SubscriptionAutoUpdateConfig
import io.concordsurge.shared.model.SubscriptionAutoUpdateMode
import io.concordsurge.shared.model.SubscriptionUsage
import io.concordsurge.shared.model.TailscaleConfig
import io.concordsurge.shared.model.TailscaleOverview
import io.concordsurge.shared.model.TailscalePingResult
import io.concordsurge.shared.model.TailscaleStatus
import io.concordsurge.shared.model.ThemeMode
import io.concordsurge.shared.model.ThemePalette
import io.concordsurge.shared.model.TrafficSnapshot
// --- Package B ---
import io.concordsurge.shared.model.UsageStatsReport
import io.concordsurge.shared.model.VpnRunState
import io.concordsurge.shared.model.WarningLevel
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.getAndUpdate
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
import kotlinx.serialization.json.booleanOrNull
import kotlinx.serialization.json.contentOrNull
import kotlinx.serialization.json.intOrNull
import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import kotlinx.serialization.json.longOrNull
import kotlinx.serialization.json.put
import java.io.File
import java.io.IOException
import java.net.InetSocketAddress
import java.net.Proxy
import java.security.MessageDigest
import java.util.UUID
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.atomic.AtomicBoolean
import java.util.concurrent.atomic.AtomicLong

/**
 * Pure-Kotlin lifecycle lock coordinator separating fast RPC session bring-up ([rpcInitMutex],
 * `<50ms` for `concord_start` + `core.hello` + `core.init`) from slow profile apply ([applyMutex],
 * up to 90s when GeoIP or remote providers download).
 *
 * Lock order invariant: if both locks are acquired, [applyMutex] is ALWAYS acquired before
 * [rpcInitMutex] (and both before `CoreRuntime.watchMutex`).
 */
internal class CoreLifecycleCoordinator(
    private val transport: ConcordTransport,
    private val homeDirProvider: () -> String,
    private val sdkIntProvider: () -> Int,
    private val readBaselineRssBytes: () -> Long = { 0L },
    private val logger: (String) -> Unit = {},
    private val onRpcSessionOpened: suspend (JsonRpcClient) -> Unit = {},
    private val onRpcSessionReset: suspend () -> Unit = {},
) {
    val rpcInitMutex = Mutex()
    val applyMutex = Mutex()

    private val startedCore = AtomicBoolean(false)
    private val initialized = AtomicBoolean(false)

    @Volatile
    var applyAttempted: Boolean = false

    @Volatile
    var configRunning: Boolean = false

    @Volatile
    var baselineRssBytes: Long = 0L
        private set

    @Volatile
    var rpc: JsonRpcClient? = null
        private set

    @Volatile
    var helloInfo: JsonObject? = null
        private set

    fun isStarted(): Boolean = startedCore.get()

    fun isInitialized(): Boolean = initialized.get()

    fun isApplying(): Boolean = applyMutex.isLocked

    /** Lock-free fast path when RPC is open and `core.init` has succeeded (does not wait on `applyMutex`). */
    fun activeInitializedClientOrNull(): JsonRpcClient? =
        rpc?.takeIf { it.isOpen() && initialized.get() }

    /** Lock-free fast path when RPC is open, initialized, and a profile config is running. */
    fun readyClientFastOrNull(): JsonRpcClient? =
        rpc?.takeIf { it.isOpen() && initialized.get() && configRunning }

    /**
     * Starts Concord, opens the JSON-RPC session, and completes `core.hello` + `core.init`.
     * Acquires ONLY [rpcInitMutex] so callers like `getSettingsState()` never block behind a 90s `config.apply`.
     */
    suspend fun ensureRpcInitialized(): JsonRpcClient {
        activeInitializedClientOrNull()?.let { return it }
        return rpcInitMutex.withLock {
            activeInitializedClientOrNull()?.let { return@withLock it }
            val client = ensureRpcSessionLocked()
            if (!initialized.get()) {
                baselineRssBytes = readBaselineRssBytes()
                client.call(
                    "core.init",
                    buildJsonObject {
                        put("home", homeDirProvider())
                        put("sdkInt", sdkIntProvider())
                    },
                )
                initialized.set(true)
                logger("core.init succeeded, baseline RSS ${baselineRssBytes / 1024} KiB")
            }
            client
        }
    }

    private suspend fun ensureRpcSessionLocked(): JsonRpcClient {
        if (startedCore.compareAndSet(false, true)) {
            val rc = transport.start()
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
            transport = transport,
            logger = logger,
        )
        onRpcSessionReset()
        rpc?.close()
        rpc = null
        try {
            helloInfo = client.openAndHello()
        } catch (t: Throwable) {
            client.close()
            throw t
        }
        rpc = client
        onRpcSessionOpened(client)
        logger("core.hello succeeded: ${helloInfo?.get("server")}")
        return client
    }

    /**
     * Lock-free fast path when [configRunning] is true; otherwise acquires [applyMutex] and ensures
     * the startup profile has been applied.
     */
    suspend fun readyClient(
        requireConfig: Boolean = false,
        applyStartupConfig: suspend (JsonRpcClient) -> Unit,
        afterReady: suspend (JsonRpcClient) -> Unit = {},
    ): JsonRpcClient {
        readyClientFastOrNull()?.let { return it }
        return applyMutex.withLock {
            ensureReadyUnderApplyLock(
                requireConfig = requireConfig,
                applyStartupConfig = applyStartupConfig,
                afterReady = afterReady,
            )
        }
    }

    /** Caller MUST already hold [applyMutex]. */
    suspend fun ensureReadyUnderApplyLock(
        requireConfig: Boolean = false,
        applyStartupConfig: suspend (JsonRpcClient) -> Unit,
        afterReady: suspend (JsonRpcClient) -> Unit = {},
    ): JsonRpcClient {
        val client = ensureRpcInitialized()
        if (!configRunning && (requireConfig || !applyAttempted)) {
            applyAttempted = true
            applyStartupConfig(client)
        }
        afterReady(client)
        return client
    }

    fun closeForTest() {
        rpc?.close()
        rpc = null
    }
}

/**
 * In-memory merged state for Concord's `proxy.watch` (`ProxyGroups` snapshot + `ProxyDelta` stream).
 */
internal class ProxyWatchCache {
    private val lock = Any()
    private var hasSnapshot = false
    private var order: List<JsonElement> = emptyList()
    private val groups = LinkedHashMap<String, JsonObject>()
    private val nodes = LinkedHashMap<String, JsonObject>()

    @Volatile
    private var cachedSnapshot: JsonObject? = null

    fun snapshotOrNull(): JsonObject? = cachedSnapshot

    fun applySnapshot(snapshot: JsonElement?): Boolean = synchronized(lock) {
        val obj = snapshot as? JsonObject ?: return false
        order = (obj["order"] as? JsonArray)?.toList().orEmpty()
        groups.clear()
        (obj["groups"] as? JsonArray)?.forEach { elem ->
            val g = elem as? JsonObject ?: return@forEach
            val name = g["name"]?.jsonPrimitive?.contentOrNull ?: return@forEach
            groups[name] = g
        }
        nodes.clear()
        (obj["nodes"] as? JsonArray)?.forEach { elem ->
            val n = elem as? JsonObject ?: return@forEach
            val name = n["name"]?.jsonPrimitive?.contentOrNull ?: return@forEach
            nodes[name] = n
        }
        hasSnapshot = true
        rebuildLocked()
        true
    }

    fun applyDelta(delta: JsonElement?): Boolean = synchronized(lock) {
        if (!hasSnapshot) return false
        val obj = delta as? JsonObject ?: return false
        var changed = false
        (obj["order"] as? JsonArray)?.let {
            order = it.toList()
            changed = true
        }
        (obj["removed"] as? JsonArray)?.forEach { elem ->
            val name = elem.jsonPrimitive.contentOrNull ?: return@forEach
            if (groups.remove(name) != null) changed = true
            if (nodes.remove(name) != null) changed = true
        }
        (obj["groups"] as? JsonArray)?.forEach { elem ->
            val g = elem as? JsonObject ?: return@forEach
            val name = g["name"]?.jsonPrimitive?.contentOrNull ?: return@forEach
            if (groups.put(name, g) != g) changed = true
        }
        (obj["nodes"] as? JsonArray)?.forEach { elem ->
            val n = elem as? JsonObject ?: return@forEach
            val name = n["name"]?.jsonPrimitive?.contentOrNull ?: return@forEach
            if (nodes.put(name, n) != n) changed = true
        }
        if (changed) rebuildLocked()
        changed
    }

    /** Keeps cached group selection in sync immediately after `proxy.select` succeeds. */
    fun updateGroupSelection(groupName: String, proxyName: String) = synchronized(lock) {
        if (!hasSnapshot) return
        val existing = groups[groupName] ?: return
        groups[groupName] = JsonObject(existing + ("now" to JsonPrimitive(proxyName)))
        rebuildLocked()
    }

    fun clear() = synchronized(lock) {
        hasSnapshot = false
        order = emptyList()
        groups.clear()
        nodes.clear()
        cachedSnapshot = null
    }

    private fun rebuildLocked() {
        cachedSnapshot = buildJsonObject {
            put("order", JsonArray(order))
            put("groups", JsonArray(groups.values.toList()))
            put("nodes", JsonArray(nodes.values.toList()))
        }
    }
}

/**
 * Process-wide Concord runtime manager living inside `android:process=":core"`.
 */
object CoreRuntime {
    private const val TAG = "CoreRuntime"
    private const val MAX_WARNINGS = 50
    private val HEX_CHARS = charArrayOf(
        '0', '1', '2', '3', '4', '5', '6', '7',
        '8', '9', 'a', 'b', 'c', 'd', 'e', 'f',
    )

    /** The first apply of a profile may have to download rule sets and geo databases. */
    private const val APPLY_TIMEOUT_MS = 90_000L

    private const val READ_RPC_TIMEOUT_MS = 5_000L

    private const val PROVIDER_TIMEOUT_MS = 60_000L

    /** How long Android may take to deliver a requested start to the VPN service. */
    private const val SERVICE_START_TIMEOUT_MS = 15_000L

    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
    private val rpcGate = RpcLifecycleGate<JsonRpcClient>(JsonRpcClient::isOpen)
    private val lifecycleMutex: Mutex
        get() = rpcGate.lifecycleMutex
    private val watchMutex = Mutex()
    private val json = Json { ignoreUnknownKeys = true }

    private val startedCore = AtomicBoolean(false)
    private val profileMetadataCache = ProfileMetadataCache(maxEntries = 2)
    private val mitmTrustTracker = MitmTrustStateTracker()
    private val networkUpdateDispatcher = NetworkUpdateDispatcher(scope) { dnsServers, interfaceChanged ->
        sendNetworkUpdate(dnsServers, interfaceChanged)
    }
    private val wakeRecoveryLock = Any()
    private var wakeRecoveryJob: Job? = null
    private val rpcReconnectCoordinator = RpcReconnectCoordinator(
        scope = scope,
        shouldReconnect = {
            isStartupRecoveryHealthy() && startedCore.get() && appContext != null && rpcGate.initializedOrNull() == null
        },
        reconnectAttempt = {
            val client = ensureRpcInitialized()
            if (rpc === client && client.isOpen()) {
                syncWatches(client)
            }
            usageCollector?.triggerPendingRecordingRestart(scope)
        },
        logger = { msg -> Log.w(TAG, msg) },
    )

    /** Whether the start-up apply of the active profile was tried, and whether a config is running. */
    @Volatile
    private var applyAttempted = false

    private var configRunning: Boolean
        get() = rpcGate.configRunning
        set(value) {
            rpcGate.configRunning = value
        }

    private val rpc: JsonRpcClient?
        get() = rpcGate.client

    private val initialized: Boolean
        get() = rpcGate.initialized

    @Volatile
    private var internalHttpPort: Int = 0

    @Volatile
    private var internalHttpFaulted: Boolean = false

    private var baselineRssBytes = 0L

    private val watchCoordinator: WatchSubscriptionCoordinator by lazy {
        WatchSubscriptionCoordinator(
            scope = scope,
            observability = observability,
            onCountsUpdated = ::updateCounts,
            onScheduleSync = { releaseMemory -> syncWatchesAsync(releaseMemory = releaseMemory) },
            onResyncResubscribe = { originClient, action ->
                scope.launch {
                    watchMutex.withLock {
                        if (rpcGate.initializedOrNull() !== originClient || !originClient.isOpen()) {
                            return@withLock
                        }
                        action(originClient)
                    }
                }
            },
            log = { msg -> Log.w(TAG, msg) },
        )
    }

    // --- Package C ---
    private val eventsCoordinator: CoreEventsCoordinator by lazy {
        CoreEventsCoordinator(
            scope = scope,
            onResyncResubscribe = { originClient, action ->
                scope.launch {
                    watchMutex.withLock {
                        if (rpcGate.initializedOrNull() !== originClient || !originClient.isOpen()) {
                            return@withLock
                        }
                        action(originClient)
                    }
                }
            },
            notificationPoster = { notificationId, event ->
                appContext?.let { ctx ->
                    CoreEventsCoordinator.postAndroidNotification(ctx, notificationId, event)
                }
            },
            logInfo = { msg -> Log.i(TAG, msg) },
            logWarn = { msg -> Log.w(TAG, msg) },
        )
    }

    @Volatile
    private var appContext: Context? = null

    @Volatile
    private var profileStore: ProfileStore? = null

    @Volatile
    private var profileHistoryStore: ProfileHistoryStore? = null

    @Volatile
    private var subscriptionBaseStore: SubscriptionBaseStore? = null

    @Volatile
    private var subscriptionUpdateCoordinator: SubscriptionUpdateCoordinator? = null

    private val coreWatches = CoreWatchResyncCoordinator { syncWatchesAsync() }

    @Volatile
    private var proxyStream: StreamHandle? = null

    private val proxyWatchCache = ProxyWatchCache()

    /** What the configuration in force asks to listen on. */
    @Volatile
    private var configuredListeners: List<EngineListener> = emptyList()

    @Volatile
    private var allWarnings: List<CoreWarning> = emptyList()

    private val logPageOpen = AtomicBoolean(false)

    @Volatile
    private var helloInfo: JsonObject? = null

    @Volatile
    private var settingsStore: SettingsStore? = null

    private val delayRuns = ConcurrentHashMap<String, StreamHandle>()

    val observability = ObservabilityStore()
    val logs = LogBuffer()

    // --- Package B ---
    @Volatile
    private var usageDatabase: UsageDatabase? = null

    @Volatile
    private var usageCollector: UsageCollector? = null

    @Volatile
    private var coreInstanceId: String = UUID.randomUUID().toString()

    private val _status = MutableStateFlow(CoreStatus())
    val status: StateFlow<CoreStatus> = _status.asStateFlow()

    private val _traffic = MutableStateFlow(TrafficSnapshot())
    val traffic: StateFlow<TrafficSnapshot> = _traffic.asStateFlow()

    private val _counts = MutableStateFlow(ObservabilityStore.Counts(0, 0, 0))
    val counts: StateFlow<ObservabilityStore.Counts> = _counts.asStateFlow()

    private val _tailscaleStatus = MutableStateFlow(TailscaleStatus())
    val tailscaleStatus: StateFlow<TailscaleStatus> = _tailscaleStatus.asStateFlow()

    private val _proxyRevision = MutableStateFlow(0L)
    val proxyRevision: StateFlow<Long> = _proxyRevision.asStateFlow()

    private val startupLock = Any()

    @Volatile
    private var startupGate: StartupRecoveryGate? = null

    fun attachContext(context: Context) {
        val app = context.applicationContext
        var recoveredFromBlocked = false
        synchronized(startupLock) {
            if (appContext == null) {
                appContext = app
            }
            val gate = startupGate ?: StartupRecoveryGate(
                recover = { BackupManager.recoverInterruptedRestore(app.filesDir) },
                initStores = {
                    requireProfileStoreInternal()
                    val settings = settings()
                    observability.setLimits(settings.maxRequests, settings.maxDns)
                    observability.setExportEnabled(ControllerSettings.get(app).requestExportEnabled)
                    _status.update {
                        it.copy(
                            profileName = getProfileMeta().name,
                            mitmCapture = settings.mitmCapture,
                        )
                    }
                    MemoryPressureMonitor.start(app, scope)
                    io.concordsurge.core.controller.ControllerRuntime.attach(app)
                },
                onRecoveredWhenInitialized = {
                    reloadDiskStoresAfterRecoveryLocked()
                },
            ).also { startupGate = it }

            val wasBlockedWhileInitialized = gate.initialized && gate.isBlocked
            gate.ensureInitialized()
                .onSuccess {
                    if (wasBlockedWhileInitialized) {
                        recoveredFromBlocked = true
                        _status.update { it.copy(lastError = null) }
                    }
                }
                .onFailure { err ->
                    val detail = err.message ?: "启动恢复未完成备份事务失败"
                    runCatching { Log.e(TAG, "Blocked store initialization due to interrupted restore recovery failure: $detail", err) }
                    reportError("备份恢复异常，已阻止加载配置：$detail")
                }
        }
        if (recoveredFromBlocked) {
            scope.launch {
                lifecycleMutex.withLock {
                    if (!isStartupRecoveryHealthy()) return@withLock
                    val liveClient = rpcGate.initializedOrNull() ?: return@withLock
                    runCatching { reapplyActiveLocked(liveClient) }
                        .onFailure { runCatching { Log.w(TAG, "Reapply after re-attach recovery failed: ${it.message}") } }
                }
            }
        }
    }

    /**
     * Reloads in-memory stores & caches strictly from the recovered disk state and marks the
     * native engine configuration as needing re-application before the recovery gate unblocks.
     */
    private fun reloadDiskStoresAfterRecoveryLocked() {
        if (appContext != null) {
            profileMetadataCache.clear()
            requireProfileStore().reloadFromDisk()
            val settings = requireSettingsStore().reloadFromDiskStrict()
            observability.setLimits(settings.maxRequests, settings.maxDns)
            _status.update {
                it.copy(
                    profileName = getProfileMeta().name,
                    mitmCapture = settings.mitmCapture,
                )
            }
        }
        // Invalidate running-config flag so the live engine must reapply the recovered profile.
        configRunning = false
        applyAttempted = false
    }

    /**
     * Retries a previously failed cold-start or runtime-rollback backup restore recovery.
     * Uses the same [StartupRecoveryGate] cache-reload hook as [attachContext] so disk recovery
     * and in-memory store refresh complete before unblocking, then reapplies active config.
     */
    suspend fun retryInterruptedRestoreRecovery(): OperationResult = lifecycleMutex.withLock {
        val gate = synchronized(startupLock) { startupGate }
            ?: return@withLock OperationResult(ok = true, message = "无需恢复")
        val recovered = synchronized(startupLock) {
            gate.retryRecovery()
        }
        recovered.fold(
            onSuccess = {
                val liveClient = runningRpcOrNull() ?: rpcGate.initializedOrNull()
                if (liveClient != null) {
                    runCatching { reapplyActiveLocked(liveClient) }
                        .onFailure { runCatching { Log.w(TAG, "Reapply after restore recovery retry failed: ${it.message}") } }
                }
                _status.update { it.copy(lastError = null) }
                OperationResult(ok = true, message = "已恢复中断的备份事务并重新加载配置")
            },
            onFailure = { err ->
                val detail = err.message ?: "恢复重试失败"
                reportError("备份恢复异常，已阻止加载配置：$detail")
                OperationResult(ok = false, message = detail)
            },
        )
    }

    fun isStartupRecoveryHealthy(): Boolean = startupGate?.isBlocked != true

    private fun checkStartupRecoveryHealthy() {
        startupGate?.checkHealthy()
    }

    internal fun installStartupGateForTesting(gate: StartupRecoveryGate?) {
        synchronized(startupLock) {
            startupGate = gate
        }
    }

    internal suspend fun installRunningRpcClientForTesting(client: JsonRpcClient?) {
        if (client == null) {
            rpcGate.clearSession()
        } else {
            rpcGate.ensureRpcInitialized { client }
            rpcGate.configRunning = true
        }
    }

    internal fun hasRunningRpcForTesting(): Boolean = runningRpcOrNull() != null

    private fun requireContext(): Context =
        checkNotNull(appContext) { "CoreRuntime.attachContext must be called first" }

    private fun concordHomeDir(): File = File(requireContext().filesDir, "concord").apply { mkdirs() }

    private fun mitmDir(): File = File(concordHomeDir(), "mitm").apply { mkdirs() }

    private fun mitmModulesDir(): File = File(mitmDir(), "modules").apply { mkdirs() }

    private fun mitmIconsDir(): File = MitmModuleIconStore.iconsDirIn(requireContext().filesDir)

    private fun profilesDir(): File = File(concordHomeDir(), "profiles").apply { mkdirs() }

    private fun profilesHistoryDir(): File = File(concordHomeDir(), "profiles_history").apply { mkdirs() }

    private fun profilesRemoteBaseDir(): File = File(concordHomeDir(), "profiles_remote_base").apply { mkdirs() }

    private fun tmpDir(): File = File(concordHomeDir(), "tmp").apply { mkdirs() }

    private fun effectiveProfileFile(): File = File(profilesDir(), "active.effective.yaml")

    private fun lastGoodFile(): File = File(profilesDir(), "last_good.json")

    private fun requireProfileHistoryStore(): ProfileHistoryStore {
        checkStartupRecoveryHealthy()
        val existing = profileHistoryStore
        if (existing != null) return existing
        return synchronized(this) {
            profileHistoryStore ?: ProfileHistoryStore(profilesHistoryDir()).also { profileHistoryStore = it }
        }
    }

    private fun requireSubscriptionBaseStore(): SubscriptionBaseStore {
        checkStartupRecoveryHealthy()
        val existing = subscriptionBaseStore
        if (existing != null) return existing
        return synchronized(this) {
            subscriptionBaseStore ?: SubscriptionBaseStore(profilesRemoteBaseDir()).also { subscriptionBaseStore = it }
        }
    }

    private fun requireProfileStore(): ProfileStore {
        checkStartupRecoveryHealthy()
        return requireProfileStoreInternal()
    }

    private fun requireProfileStoreInternal(): ProfileStore {
        val existing = profileStore
        if (existing != null) return existing
        return synchronized(this) {
            profileStore ?: ProfileStore(
                profilesDir = profilesDir(),
                metadataCache = profileMetadataCache,
                historyStore = requireProfileHistoryStore(),
                subscriptionBaseStore = requireSubscriptionBaseStore(),
            ).also { profileStore = it }
        }
    }

    private fun requireSubscriptionUpdateCoordinator(): SubscriptionUpdateCoordinator {
        val existing = subscriptionUpdateCoordinator
        if (existing != null) return existing
        return synchronized(this) {
            subscriptionUpdateCoordinator ?: SubscriptionUpdateCoordinator(
                profileStore = requireProfileStore(),
                baseStore = requireSubscriptionBaseStore(),
            ).also { subscriptionUpdateCoordinator = it }
        }
    }

    private fun profileHistoryCoordinator(): ProfileHistoryCoordinator = ProfileHistoryCoordinator(
        store = requireProfileStore(),
        historyStore = requireProfileHistoryStore(),
        onHistoryError = { err ->
            // Never log YAML bodies or secrets.
            Log.w(TAG, "profile history archive skipped: ${err.javaClass.simpleName}")
        },
    )

    private fun requireSettingsStore(): SettingsStore {
        checkStartupRecoveryHealthy()
        return settingsStore ?: synchronized(this) {
            settingsStore ?: SettingsStore(SettingsStore.fileIn(requireContext().filesDir)).also { settingsStore = it }
        }
    }

    fun settings(): CoreSettings = requireSettingsStore().get()

    /** The status with live counters, which change far too often to be part of [status] itself. */
    fun statusSnapshot(): CoreStatus {
        val c = observability.counts()
        return _status.value.copy(
            activeConnections = c.activeConnections,
            recentRequestsCount = c.recentRequests,
            recentDnsCount = c.recentDns,
        )
    }

    fun getProfileMeta(): ProfileMeta = requireProfileStore().activeProfileMeta()

    fun readActiveProfileYaml(): String = requireProfileStore().readActiveYaml()

    fun readProfileYaml(profileId: String): String = requireProfileStore().readYaml(profileId)

    internal fun activeProfileMetadata(): ParsedProfileMetadata {
        val store = requireProfileStore()
        val active = store.activeProfile()
        return profileMetadataCache.getOrParse(active.sha256) {
            store.readYaml(active.id)
        }
    }

    fun getMitmConfig(): MitmConfigState = activeProfileMetadata().mitmConfig

    internal fun readMitmConfigFromRoot(root: Map<String, Any?>): MitmConfigState =
        YamlConfigEditor.readMitmConfigFromRoot(root)

    fun getWarnings(): List<CoreWarning> = allWarnings

    // ---- Errors ----

    private val errorCount = AtomicLong()

    private fun CoreStatus.failed(message: String): CoreStatus =
        copy(lastError = message, errorSeq = errorCount.incrementAndGet())

    /** Leaves [message] in the status until something succeeds. */
    fun reportError(message: String) = _status.update { it.failed(message) }

    /** The answer to a failed request. The state of the core itself has nothing wrong with it. */
    fun statusWithError(message: String): CoreStatus = statusSnapshot().failed(message)

    fun listProfiles(): ProfileListResult {
        val (activeId, profiles) = requireProfileStore().listProfiles()
        return ProfileListResult(activeId = activeId, profiles = profiles)
    }

    /** Starts the core and runs the active profile; throws when no configuration could be run. */
    suspend fun ensureConfigRunning(): CoreStatus = lifecycleMutex.withLock {
        ensureReadyLocked(requireConfig = true)
        statusSnapshot()
    }

    suspend fun saveAndApplyProfile(
        name: String,
        yamlContent: String,
        source: ProfileHistorySource = ProfileHistorySource.MANUAL,
    ): CoreStatus =
        lifecycleMutex.withLock {
            val active = requireProfileStore().activeProfile()
            commitProfileLocked(
                profile = active,
                yaml = yamlContent,
                newName = name.trim().ifEmpty { active.name },
                source = source,
            )
            statusSnapshot()
        }

    // ---- Stage 3 Multi-Profile & Subscription Management ----

    suspend fun createBlankProfile(name: String): ProfileListResult = lifecycleMutex.withLock {
        createAndActivateLocked(
            name = name.trim().ifEmpty { "新建配置.yaml" },
            yaml = ProfileStore.blankProfileYaml(),
            sourceUrl = null,
        )
        listProfiles()
    }

    suspend fun importLocalProfile(name: String, yamlContent: String): OperationResult =
        lifecycleMutex.withLock {
            val (created, warnings) = createAndActivateLocked(
                name = name.trim().ifEmpty { "导入配置.yaml" },
                yaml = yamlContent,
                sourceUrl = null,
            )
            OperationResult(ok = true, message = "已导入并应用「${created.name}」", warnings = warnings, data = created.id)
        }

    suspend fun importSubscription(name: String, url: String): OperationResult {
        val cleanUrl = url.trim()
        require(cleanUrl.isNotEmpty()) { "订阅地址不能为空" }
        // Downloads can take a minute. Holding the lifecycle lock would block starting and
        // stopping the VPN for as long.
        val downloaded = downloadThroughActiveProxy(cleanUrl, userAgent())
        return lifecycleMutex.withLock {
            val finalYaml = resolveSubscriptionYamlLocked(ensureReadyLocked(), downloaded.body)
            val derivedName = name.trim().ifEmpty {
                runCatching { java.net.URL(cleanUrl).host.ifBlank { "订阅配置" } }.getOrDefault("订阅配置")
            }
            val (created, warnings) = createAndActivateLocked(
                name = derivedName,
                yaml = finalYaml,
                sourceUrl = cleanUrl,
                subscription = downloaded.usage,
                updateIntervalHours = downloaded.updateIntervalHours,
                webPageUrl = downloaded.webPageUrl,
            )
            runCatching { requireSubscriptionBaseStore().saveBase(created.id, finalYaml) }
                .onFailure { Log.w(TAG, "save initial subscription base warning: ${it.javaClass.simpleName}") }
            OperationResult(ok = true, message = "订阅已导入并生效", warnings = warnings, data = created.id)
        }
    }

    suspend fun updateSubscription(
        profileId: String,
        source: ProfileHistorySource = ProfileHistorySource.SUBSCRIPTION,
        forceBaselineOverwrite: Boolean = false,
        allowPendingStash: Boolean = true,
    ): OperationResult {
        val url = requireNotNull(findProfile(profileId).sourceUrl?.takeIf { it.isNotBlank() }) {
            "该配置没有绑定远程订阅地址"
        }
        val downloaded = downloadThroughActiveProxy(url, userAgent())
        return lifecycleMutex.withLock {
            val finalYaml = resolveSubscriptionYamlLocked(ensureReadyLocked(), downloaded.body)
            // Look it up again: it may have been switched, renamed or deleted during the download.
            val target = findProfile(profileId)
            val result = requireSubscriptionUpdateCoordinator().applyDownloadedUpdate(
                target = target,
                remoteYaml = finalYaml,
                usage = downloaded.usage,
                source = source,
                forceBaselineOverwrite = forceBaselineOverwrite,
                updateIntervalHours = downloaded.updateIntervalHours,
                webPageUrl = downloaded.webPageUrl,
                allowPendingStash = allowPendingStash,
                commit = { profile, yaml, usage, src ->
                    commitProfileLocked(
                        profile = profile,
                        yaml = yaml,
                        subscription = usage,
                        source = src,
                        updateIntervalHours = downloaded.updateIntervalHours,
                        webPageUrl = downloaded.webPageUrl,
                    )
                },
            )
            result
        }
    }

    fun getPendingSubscriptionUpdatePreview(profileId: String): PendingSubscriptionUpdatePreview =
        requireSubscriptionUpdateCoordinator().getPendingPreview(profileId)

    suspend fun confirmSubscriptionUpdate(
        profileId: String,
        source: ProfileHistorySource = ProfileHistorySource.SUBSCRIPTION,
    ): OperationResult = lifecycleMutex.withLock {
        requireSubscriptionUpdateCoordinator().confirmPendingUpdate(
            profileId = profileId,
            source = source,
            commit = { profile, yaml, usage, src ->
                commitProfileLocked(profile, yaml, subscription = usage, source = src)
            },
        )
    }

    fun cancelPendingSubscriptionUpdate(profileId: String) {
        requireSubscriptionUpdateCoordinator().clearPending(profileId)
    }

    private fun userAgent(): String {
        val context = requireContext()
        val version = runCatching { context.packageManager.getPackageInfo(context.packageName, 0).versionName }.getOrNull()
        return SubscriptionFetcher.userAgent(version.orEmpty())
    }

    suspend fun switchProfile(profileId: String): OperationResult = lifecycleMutex.withLock {
        val store = requireProfileStore()
        val target = findProfile(profileId)
        val yaml = store.readYaml(target.id)
        val client = ensureReadyLocked()
        // Apply first: when the profile does not load, the current one stays active and running.
        val warnings = applyProfileLocked(client, target.id, yaml, target.name)
        store.switchActive(profileId)
        inspectProfileLocked(client, target.id, yaml)
        OperationResult(ok = true, message = "已切换到「${target.name}」", warnings = warnings)
    }

    private fun findProfile(profileId: String): ProfileItem =
        requireNotNull(requireProfileStore().listProfiles().second.firstOrNull { it.id == profileId }) { "未找到配置" }

    suspend fun renameProfile(profileId: String, newName: String): ProfileListResult =
        lifecycleMutex.withLock {
            val store = requireProfileStore()
            val updated = store.rename(profileId, newName)
            if (updated.active) {
                _status.update { it.copy(profileName = updated.name) }
            }
            listProfiles()
        }

    suspend fun duplicateProfile(profileId: String): ProfileListResult = lifecycleMutex.withLock {
        requireProfileStore().duplicate(profileId)
        listProfiles()
    }

    suspend fun deleteProfile(profileId: String): OperationResult = lifecycleMutex.withLock {
        ProfileDeletion(requireProfileStore()) { profile, yaml ->
            applyProfileLocked(ensureReadyLocked(), profile.id, yaml, profile.name)
        }.delete(profileId)
    }

    suspend fun saveProfileYamlById(
        profileId: String,
        yamlContent: String,
        source: ProfileHistorySource = ProfileHistorySource.MANUAL,
    ): OperationResult =
        lifecycleMutex.withLock {
            val target = findProfile(profileId)
            val warnings = commitProfileLocked(target, yamlContent, source = source)
            OperationResult(ok = true, message = "已保存「${target.name}」", warnings = warnings)
        }

    // ---- Profile Version History & Rollback ----

    fun listProfileHistory(profileId: String): ProfileHistoryListResult =
        profileHistoryCoordinator().list(profileId)

    fun getProfileHistoryDiff(profileId: String, versionId: String): ProfileHistoryDiff =
        profileHistoryCoordinator().diffAgainstCurrent(profileId, versionId)

    suspend fun rollbackProfileToHistory(profileId: String, versionId: String): OperationResult =
        lifecycleMutex.withLock {
            val client = ensureReadyLocked()
            val coordinator = profileHistoryCoordinator()
            val result = coordinator.rollback(
                profileId = profileId,
                versionId = versionId,
                validate = { yaml -> requireValidLocked(client, yaml) },
                applyIfActive = { profile, yaml, name -> applyProfileLocked(client, profile.id, yaml, name) },
            )
            val resolvedId = profileId.trim().ifEmpty { requireProfileStore().activeProfile().id }
            runCatching { inspectProfileLocked(client, resolvedId, requireProfileStore().readYaml(resolvedId)) }
            result
        }

    // ---- Stage 3 Policy Groups, Delay Testing & Lossless Node CRUD ----

    suspend fun getProxyOverview(): ProxyOverview {
        val store = requireProfileStore()
        val active = store.activeProfile()
        val metadata = profileMetadataCache.getOrParse(active.sha256) { store.readYaml(active.id) }
        val client = runningRpcOrNull()
        val groupsObj = proxyWatchCache.snapshotOrNull()
            ?: client?.let {
                runCatching { it.call("proxy.groups", JsonObject(emptyMap()), READ_RPC_TIMEOUT_MS).jsonObject }.getOrNull()
            }
        val statesObj = client?.let {
            runCatching { it.call("proxy.states", JsonObject(emptyMap()), READ_RPC_TIMEOUT_MS).jsonObject }.getOrNull()
        }
        val savedSelections = if (groupsObj == null) store.getSelections(active.id) else emptyMap()
        return ProxyRpcParser.parseProxyOverview(groupsObj, statesObj, metadata, savedSelections)
    }

    suspend fun selectProxy(groupName: String, proxyName: String): OperationResult {
        return try {
            selectProxyChecked(groupName, proxyName)
            OperationResult(ok = true, message = "已选择 $proxyName")
        } catch (t: Throwable) {
            OperationResult(ok = false, message = t.message ?: "切换节点失败")
        }
    }

    /**
     * Manual policy-group selection shared by the UI and remote controller.
     * Closes stale active connections passing through [groupName] after a confirmed change so
     * long-lived flows switch to the new outbound immediately.
     */
    internal suspend fun selectProxyChecked(groupName: String, proxyName: String): Boolean {
        val client = readyClient()
        val outcome = ProxySelectionCloser.selectAndCloseStale(
            groupName = groupName,
            proxyName = proxyName,
            fetchGroups = {
                val raw = client.call("proxy.groups", JsonObject(emptyMap()), 2_000L).jsonObject
                ProxySelectionCloser.parseGroupSnapshots(raw)
            },
            performSelect = {
                val reply = client.call(
                    "proxy.select",
                    buildJsonObject {
                        put("group", groupName)
                        put("proxy", proxyName)
                    },
                ).jsonObject
                reply["changed"]?.jsonPrimitive?.booleanOrNull
            },
            persistSelection = {
                proxyWatchCache.updateGroupSelection(groupName, proxyName)
                val activeId = requireProfileStore().activeProfile().id
                requireProfileStore().saveSelection(activeId, groupName, proxyName)
            },
            activeConnections = { observability.activeRecords() },
            closeConnectionsBatch = { batch ->
                client.call(
                    "connection.close",
                    buildJsonObject {
                        put("ids", buildJsonArray { batch.forEach { add(JsonPrimitive(it)) } })
                    },
                    READ_RPC_TIMEOUT_MS,
                )
            },
            onCloseFailure = { err ->
                Log.w(TAG, "close stale connections after select failed: ${err.javaClass.simpleName}")
            },
        )
        return outcome.changed
    }

    suspend fun testProxyDelay(proxyName: String, url: String?, timeoutMs: Int): OperationResult {
        return try {
            val client = readyClient()
            val params = buildJsonObject {
                put("proxy", proxyName)
                if (!url.isNullOrBlank()) put("url", url)
                if (timeoutMs > 0) put("timeout", timeoutMs)
            }
            val reply = client.call("delay.test", params, timeoutMs = (timeoutMs.coerceAtLeast(3000) + 5000).toLong()).jsonObject
            val value = reply["value"]?.jsonPrimitive?.intOrNull ?: -2
            OperationResult(ok = true, data = value.toString())
        } catch (t: Throwable) {
            OperationResult(ok = false, message = t.message ?: "测速失败", data = "-2")
        }
    }

    suspend fun startDelayRun(
        runId: String,
        proxies: List<String>,
        url: String?,
        timeoutMs: Int,
        onResult: (String, Int, Boolean) -> Unit,
    ): OperationResult {
        if (proxies.isEmpty()) {
            onResult("", 0, true)
            return OperationResult(ok = true, message = "无待测速节点")
        }
        cancelDelayRun(runId)
        val finished = AtomicBoolean(false)
        fun finish() {
            if (!finished.compareAndSet(false, true)) return
            delayRuns.remove(runId)?.cancel()
            onResult("", 0, true)
        }
        return try {
            val client = readyClient()
            val params = buildJsonObject {
                put("proxies", buildJsonArray { proxies.forEach { add(JsonPrimitive(it)) } })
                if (!url.isNullOrBlank()) put("url", url)
                if (timeoutMs > 0) put("timeout", timeoutMs)
                put("concurrency", proxies.size.coerceIn(1, 16))
            }
            val handle = client.subscribe(
                method = "delay.run",
                params = params,
                initialCredit = 8,
                onEvents = { events, _ ->
                    for (ev in events) {
                        val obj = ev as? JsonObject ?: continue
                        when (val parsed = ProxyRpcParser.parseDelayRunEvent(obj)) {
                            is ProxyRpcParser.DelayRunParsedEvent.Result -> {
                                onResult(parsed.name, parsed.value, false)
                            }

                            ProxyRpcParser.DelayRunParsedEvent.Done -> {
                                finish()
                            }

                            null -> Unit
                        }
                    }
                },
                onResync = { finish() },
            )
            delayRuns[runId] = handle
            // A short run can be over before its handle is stored.
            if (finished.get()) delayRuns.remove(runId)?.cancel()
            OperationResult(ok = true, data = runId)
        } catch (t: Throwable) {
            finish()
            OperationResult(ok = false, message = t.message ?: "启动并发测速失败")
        }
    }

    fun cancelDelayRun(runId: String) {
        delayRuns.remove(runId)?.cancel()
    }

    fun getNodeEditData(nodeName: String): NodeEditData = try {
        LosslessYamlNodeEditor.getNodeEditData(readActiveProfileYaml(), nodeName)
    } catch (e: YamlParseException) {
        NodeEditData(yamlParseError = e.message)
    }

    fun getNodeReferences(nodeName: String): NodeReferences =
        LosslessYamlNodeEditor.findReferences(readActiveProfileYaml(), nodeName)

    suspend fun upsertNodeFromPatch(
        originalName: String?,
        patchJson: String,
        removedKeys: List<String>,
        targetGroups: List<String>,
    ): OperationResult = lifecycleMutex.withLock {
        val store = requireProfileStore()
        val active = store.activeProfile()
        val currentYaml = store.readYaml(active.id)
        val patchObj = try {
            json.parseToJsonElement(patchJson).jsonObject
        } catch (t: Throwable) {
            return@withLock OperationResult(ok = false, message = "补丁 JSON 格式无效: ${t.message}")
        }

        val (updatedYaml, updatedNodeMap) = try {
            LosslessYamlNodeEditor.upsertNodeFromPatch(
                yaml = currentYaml,
                originalName = originalName?.takeIf { it.isNotBlank() },
                patch = patchObj,
                removedKeys = removedKeys.toSet(),
                targetGroups = targetGroups,
            )
        } catch (t: Throwable) {
            return@withLock OperationResult(ok = false, message = t.message ?: "节点保存失败")
        }

        validateAndApplyNodeUpdateLocked(active, updatedYaml, listOf(updatedNodeMap), "节点「${updatedNodeMap["name"]}」已保存并生效")
    }

    suspend fun upsertNodeFromYaml(
        originalName: String?,
        nodeYaml: String,
        targetGroups: List<String>,
    ): OperationResult = lifecycleMutex.withLock {
        val store = requireProfileStore()
        val active = store.activeProfile()
        val currentYaml = store.readYaml(active.id)

        val (updatedYaml, updatedNodeMap) = try {
            LosslessYamlNodeEditor.upsertNodeFromRawYaml(
                yaml = currentYaml,
                originalName = originalName?.takeIf { it.isNotBlank() },
                nodeYaml = nodeYaml,
                targetGroups = targetGroups,
            )
        } catch (t: Throwable) {
            return@withLock OperationResult(ok = false, message = t.message ?: "节点 YAML 解析失败")
        }

        validateAndApplyNodeUpdateLocked(active, updatedYaml, listOf(updatedNodeMap), "节点「${updatedNodeMap["name"]}」已保存并生效")
    }

    suspend fun duplicateNode(nodeName: String): OperationResult = lifecycleMutex.withLock {
        val store = requireProfileStore()
        val active = store.activeProfile()
        val currentYaml = store.readYaml(active.id)
        val (updatedYaml, copyName) = try {
            LosslessYamlNodeEditor.duplicateNode(currentYaml, nodeName)
        } catch (t: Throwable) {
            return@withLock OperationResult(ok = false, message = t.message ?: "复制节点失败")
        }
        validateAndApplyConfigLocked(active, updatedYaml, "已复制节点「$copyName」")
    }

    suspend fun deleteNode(nodeName: String): OperationResult = lifecycleMutex.withLock {
        val store = requireProfileStore()
        val active = store.activeProfile()
        val currentYaml = store.readYaml(active.id)
        val updatedYaml = try {
            LosslessYamlNodeEditor.deleteNode(currentYaml, nodeName)
        } catch (t: Throwable) {
            return@withLock OperationResult(ok = false, message = t.message ?: "删除节点失败")
        }
        validateAndApplyConfigLocked(active, updatedYaml, "已删除节点「$nodeName」")
    }

    fun getProxyGroupEditData(groupName: String?): ProxyGroupEditData = try {
        LosslessYamlNodeEditor.getProxyGroupEditData(readActiveProfileYaml(), groupName)
    } catch (e: YamlParseException) {
        ProxyGroupEditData(yamlParseError = e.message)
    }

    suspend fun upsertProxyGroup(originalName: String?, draftJson: String): OperationResult = lifecycleMutex.withLock {
        val store = requireProfileStore()
        val active = store.activeProfile()
        val currentYaml = store.readYaml(active.id)
        val draft = try {
            json.decodeFromString<ProxyGroupDraft>(draftJson)
        } catch (t: Throwable) {
            return@withLock OperationResult(ok = false, message = "策略组数据格式无效：${t.message}")
        }
        val (updatedYaml, updatedGroup) = try {
            LosslessYamlNodeEditor.upsertProxyGroup(
                yaml = currentYaml,
                originalName = originalName?.takeIf { it.isNotBlank() },
                draft = draft,
            )
        } catch (t: Throwable) {
            return@withLock OperationResult(ok = false, message = t.message ?: "策略组保存失败")
        }
        validateAndApplyConfigLocked(active, updatedYaml, "策略组「${updatedGroup["name"]}」已保存并生效")
    }

    suspend fun deleteProxyGroup(groupName: String): OperationResult = lifecycleMutex.withLock {
        val store = requireProfileStore()
        val active = store.activeProfile()
        val currentYaml = store.readYaml(active.id)
        val updatedYaml = try {
            LosslessYamlNodeEditor.deleteProxyGroup(currentYaml, groupName)
        } catch (t: Throwable) {
            return@withLock OperationResult(ok = false, message = t.message ?: "删除策略组失败")
        }
        validateAndApplyConfigLocked(active, updatedYaml, "已删除策略组「$groupName」")
    }

    suspend fun decodeShareLinks(lines: List<String>): DecodeLinksResult {
        val clean = lines.map { it.trim() }.filter { it.isNotEmpty() }
        if (clean.isEmpty()) {
            return DecodeLinksResult(ok = false, error = "请输入至少一条节点分享链接")
        }
        return try {
            val client = ensureRpcInitialized()
            val params = buildJsonObject {
                put("lines", buildJsonArray { clean.forEach { add(JsonPrimitive(it)) } })
            }
            val reply = client.call("convert.decodeLinks", params).jsonObject
            val parsed = ProxyRpcParser.parseDecodedLinks(reply)
            if (parsed.isEmpty()) {
                DecodeLinksResult(ok = false, error = "未解析出有效节点，请检查链接格式")
            } else {
                DecodeLinksResult(ok = true, proxies = parsed)
            }
        } catch (t: Throwable) {
            DecodeLinksResult(ok = false, error = t.message ?: "链接解析失败")
        }
    }

    suspend fun importDecodedNodes(proxiesJsonArray: String, targetGroups: List<String>): OperationResult =
        lifecycleMutex.withLock {
            val maps = try {
                val arr = json.parseToJsonElement(proxiesJsonArray).jsonArray
                arr.mapNotNull { elem ->
                    @Suppress("UNCHECKED_CAST")
                    LosslessYamlNodeEditor.fromJsonElement(elem) as? LinkedHashMap<String, Any?>
                }
            } catch (t: Throwable) {
                return@withLock OperationResult(ok = false, message = "解析待导入节点失败: ${t.message}")
            }
            if (maps.isEmpty()) {
                return@withLock OperationResult(ok = false, message = "没有可导入的节点")
            }
            val store = requireProfileStore()
            val active = store.activeProfile()
            val currentYaml = store.readYaml(active.id)
            val (updatedYaml, addedNames) = LosslessYamlNodeEditor.appendDecodedProxies(
                yaml = currentYaml,
                decodedMaps = maps,
                targetGroups = targetGroups,
            )
            validateAndApplyNodeUpdateLocked(active, updatedYaml, maps, "已导入 ${addedNames.size} 个节点")
        }

    suspend fun encodeNodeLink(nodeName: String): OperationResult {
        return try {
            val yamlNodeMap = runCatching {
                LosslessYamlNodeEditor.extractSingleProxyMap(readActiveProfileYaml(), nodeName)
            }.getOrNull()
            val client = if (yamlNodeMap != null) ensureRpcInitialized() else readyClient()
            val proxyJson = if (yamlNodeMap != null) {
                LosslessYamlNodeEditor.toJsonElement(yamlNodeMap)
            } else {
                val def = client.call(
                    "proxy.definition",
                    buildJsonObject { put("name", nodeName) },
                ).jsonObject
                def["proxy"] ?: return OperationResult(ok = false, message = "未找到节点定义")
            }
            val reply = client.call(
                "convert.encodeLinks",
                buildJsonObject { put("proxies", buildJsonArray { add(proxyJson) }) },
            ).jsonObject
            val link = (reply["links"] as? JsonArray)?.firstOrNull()?.jsonPrimitive?.content.orEmpty()
            if (link.isBlank()) {
                OperationResult(ok = false, message = "当前协议暂不支持导出分享链接")
            } else {
                OperationResult(ok = true, data = link)
            }
        } catch (t: Throwable) {
            OperationResult(ok = false, message = t.message ?: "导出分享链接失败")
        }
    }

    // ---- Stage 3 Rules Overview & CRUD ----

    suspend fun getRulesOverview(): RulesOverview {
        val metadata = activeProfileMetadata()
        val client = runningRpcOrNull()
        val ruleListObj = client?.let {
            runCatching { it.call("rule.list", JsonObject(emptyMap()), READ_RPC_TIMEOUT_MS).jsonObject }.getOrNull()
        }
        val tempObj = client?.let {
            runCatching { it.call("rule.temporary", JsonObject(emptyMap()), READ_RPC_TIMEOUT_MS).jsonObject }.getOrNull()
        }
        val tempRules = (tempObj?.get("rules") as? JsonArray)
            ?.mapNotNull { it.jsonPrimitive.contentOrNull }
            .orEmpty()
        val parsed = ProxyRpcParser.parseRulesOverview(ruleListObj, metadata)
            .copy(temporaryRules = tempRules)
        return if (settings().tailscale.enable && YamlTailscaleInjector.BUILTIN_POLICY_NAME !in parsed.availableTargets) {
            parsed.copy(availableTargets = parsed.availableTargets + YamlTailscaleInjector.BUILTIN_POLICY_NAME)
        } else {
            parsed
        }
    }

    suspend fun getStormMatcherRules(): StormMatcherRules {
        val metadata = activeProfileMetadata()
        val client = runningRpcOrNull()
        val tempObj = client?.let {
            runCatching { it.call("rule.temporary", JsonObject(emptyMap()), READ_RPC_TIMEOUT_MS).jsonObject }.getOrNull()
        }
        val tempRules = (tempObj?.get("rules") as? JsonArray)
            ?.mapNotNull { it.jsonPrimitive.contentOrNull }
            .orEmpty()
        return StormMatcherRules(
            explicitYamlRules = metadata.stormMatcherRules,
            temporaryRules = tempRules,
        )
    }

    /** [baseDigest] is the `rulesDigest` of the overview the edit started from. */
    suspend fun saveRulesList(
        rules: List<String>,
        baseDigest: String,
        source: ProfileHistorySource = ProfileHistorySource.MANUAL,
    ): OperationResult = lifecycleMutex.withLock {
        val active = requireProfileStore().activeProfile()
        val currentYaml = requireProfileStore().readYaml(active.id)
        val updatedYaml = YamlRuleEditor.replaceRulesIfUnchanged(currentYaml, rules, baseDigest)
        validateAndApplyConfigLocked(active, updatedYaml, "已保存 ${rules.size} 条规则并生效", source = source)
    }

    // ---- Providers ----

    suspend fun listProviders(): ProviderListResult =
        ProviderListResult(EngineParser.parseProviders(readyClient().call("provider.list").jsonObject))

    suspend fun updateProvider(name: String): OperationResult {
        callProvider(readyClient(), "provider.update", name)
        return OperationResult(ok = true, message = "「$name」已更新")
    }

    suspend fun updateAllProviders(): OperationResult {
        val client = readyClient()
        val names = EngineParser.parseProviders(client.call("provider.list").jsonObject)
            // An inline provider has nothing to download.
            .filterNot { it.vehicleType.equals("inline", ignoreCase = true) }
            .map { it.name }.distinct()
        if (names.isEmpty()) return OperationResult(ok = true, message = "没有可更新的 Provider")
        val failed = names.mapNotNull { name ->
            try {
                callProvider(client, "provider.update", name)
                null
            } catch (e: RpcException) {
                "$name：${e.message}"
            }
        }
        if (failed.isEmpty()) return OperationResult(ok = true, message = "已更新 ${names.size} 个 Provider")
        return OperationResult(
            ok = false,
            message = "${names.size - failed.size} 个已更新，${failed.size} 个失败：\n${failed.take(5).joinToString("\n")}",
        )
    }

    suspend fun healthCheckProvider(name: String): OperationResult {
        val client = readyClient()
        val provider = EngineParser.parseProviders(client.call("provider.list").jsonObject)
            .firstOrNull { it.name == name && it.type == ProviderType.PROXY }
        requireNotNull(provider) { "没有名为「$name」的节点 Provider" }
        callProvider(client, "provider.healthCheck", name)
        return OperationResult(ok = true, message = "「$name」健康检查完成")
    }

    private suspend fun callProvider(client: JsonRpcClient, method: String, name: String) {
        client.call(method, buildJsonObject { put("name", name) }, PROVIDER_TIMEOUT_MS)
    }

    // ---- Stage 2 Helpers ----

    suspend fun prependRuleAndApply(ruleLine: String): CoreStatus =
        editActiveProfile { YamlConfigEditor.prependRuleToYaml(it, ruleLine) }

    suspend fun addTemporaryRule(ruleLine: String): OperationResult {
        val normalized = TemporaryRules.normalize(ruleLine)
        val currentObj = callCoreRpc("rule.temporary", requireConfig = true) as? JsonObject
        val current = (currentObj?.get("rules") as? JsonArray)
            ?.mapNotNull { it.jsonPrimitive.contentOrNull }
            .orEmpty()
        val edited = TemporaryRules.add(current, listOf(normalized), null)
        callCoreRpc(
            "rule.setTemporary",
            buildJsonObject {
                put("rules", buildJsonArray { edited.forEach { add(JsonPrimitive(it)) } })
            },
            requireConfig = true,
        )
        return OperationResult(ok = true, message = "已添加临时规则（立即生效）：$normalized")
    }

    fun bypassAppInPerApp(packageName: String): OperationResult {
        val pkg = packageName.trim()
        if (pkg.isEmpty()) {
            return OperationResult(ok = false, message = "应用包名不能为空")
        }
        val current = settings().perApp
        val updated = when (current.mode) {
            PerAppMode.ALL -> PerAppConfig(
                mode = PerAppMode.BYPASS_SELECTED,
                packages = listOf(pkg),
            )

            PerAppMode.BYPASS_SELECTED -> {
                if (pkg in current.packages) {
                    return OperationResult(ok = true, message = "$pkg 已在分应用绕过列表中")
                }
                current.copy(packages = (current.packages + pkg).distinct())
            }

            PerAppMode.ONLY_SELECTED -> {
                if (pkg !in current.packages) {
                    return OperationResult(ok = true, message = "$pkg 当前未在代理白名单中")
                }
                val remaining = current.packages.filterNot { it == pkg }
                if (remaining.isEmpty()) {
                    return OperationResult(
                        ok = false,
                        message = "当前为「仅代理所选」且仅剩此应用，无法移除，请先在分应用代理中调整",
                    )
                }
                current.copy(packages = remaining)
            }
        }
        savePerAppConfig(updated)
        val service = ConcordVpnService.current?.takeIf { it.wantsVpn }
        service?.reloadTunnel()
        val suffix = if (service != null) "，正在重建 VPN" else "，下次启动 VPN 时生效"
        return OperationResult(ok = true, message = "已将 $pkg 加入分应用绕过$suffix")
    }

    suspend fun updateMitmConfigAndApply(
        enable: Boolean,
        decryptTls: Boolean,
        caFingerprint: String,
        hostnames: List<String>,
    ): CoreStatus = editActiveProfile {
        YamlConfigEditor.updateMitmConfigInYaml(it, enable, decryptTls, caFingerprint, hostnames)
    }

    // ---- Surge / Loon / QX / Stash MITM Modules ----

    internal fun parseMitmModulesFromYamlSingleParse(
        yaml: String,
    ): Pair<List<MitmModuleItem>, Map<String, String>> {
        val root = LosslessYamlNodeEditor.parseRootMapReadOnly(yaml)
        val modules = YamlConfigEditor.parseMitmModules(root)
        val inlineTexts = if (modules.isEmpty()) {
            emptyMap()
        } else {
            YamlConfigEditor.parseMitmModuleInlineTexts(root)
        }
        return modules to inlineTexts
    }

    suspend fun listMitmModules(): MitmModulesOverview = withContext(Dispatchers.IO) {
        val metadata = activeProfileMetadata()
        metadata.yamlParseError?.let { err ->
            return@withContext MitmModulesOverview(yamlParseError = err)
        }
        val parsed = metadata.mitmModules

        // Overlay live status from Concord RPC if core has a running config (never block on config.apply).
        val liveByName = HashMap<String, Pair<Boolean, String?>>()
        runningRpcOrNull()?.let { client ->
            runCatching {
                val res = client.call("mitm.moduleStatus", timeoutMs = READ_RPC_TIMEOUT_MS).jsonObject
                val arr = res["modules"] as? JsonArray ?: return@runCatching
                arr.forEach { el ->
                    val obj = el as? JsonObject ?: return@forEach
                    val modName = obj["name"]?.jsonPrimitive?.contentOrNull.orEmpty()
                    if (modName.isEmpty()) return@forEach
                    val active = obj["in-force"]?.jsonPrimitive?.booleanOrNull
                        ?: obj["inForce"]?.jsonPrimitive?.booleanOrNull
                        ?: obj["enabled"]?.jsonPrimitive?.booleanOrNull
                        ?: false
                    val problem = obj["problem"]?.let { p ->
                        when (p) {
                            is JsonPrimitive -> p.contentOrNull
                            is JsonObject -> p["detail"]?.jsonPrimitive?.contentOrNull ?: p.toString()
                            else -> null
                        }
                    }?.takeIf { it.isNotBlank() && it != "null" }
                    liveByName[modName] = active to problem
                }
            }
        }

        val inlineTexts = metadata.mitmModuleInlineTexts
        val iconsDir = mitmIconsDir()
        val enriched = parsed.map { item ->
            val resolvedFiles = if (item.path.isNotBlank()) {
                MitmModulePathResolver.resolveModuleFilesOrNull(mitmDir(), item.path)
            } else {
                null
            }
            val file = resolvedFiles?.moduleFile
            val urlFile = resolvedFiles?.urlSidecar
            val sourceUrl = if (urlFile != null && urlFile.isFile) urlFile.readText().trim() else ""
            val rawText = when {
                file != null && file.isFile -> runCatching { file.readText() }.getOrNull()
                item.path.isBlank() -> inlineTexts[item.name]
                else -> null
            }
            val meta = if (!rawText.isNullOrBlank()) {
                MitmModuleHeaderParser.parse(rawText, sourceUrl)
            } else {
                MitmModuleHeaderMeta()
            }
            val customNameFile = resolvedFiles?.customNameSidecar
            val hasCustomName = customNameFile != null && customNameFile.isFile
            val resolvedTitle = if (hasCustomName) item.name else meta.title.ifBlank { item.name }
            val (resolvedIconUrl, resolvedIconPath) = resolveModuleIconFields(iconsDir, meta.iconUrl)
            val live = liveByName[item.name]
            item.copy(
                title = resolvedTitle,
                sourceUrl = sourceUrl,
                description = meta.description,
                author = meta.author,
                iconUrl = resolvedIconUrl,
                iconPath = resolvedIconPath,
                iconColor = meta.iconColor,
                inForce = live?.first ?: item.enabled,
                problem = live?.second,
                // --- Package C ---
                category = meta.category,
            )
        }
        MitmModulesOverview(modules = enriched)
    }

    suspend fun installMitmModuleFromUrl(
        url: String,
        customName: String = "",
        source: ProfileHistorySource = ProfileHistorySource.MANUAL,
    ): OperationResult = withContext(Dispatchers.IO) {
        val trimmedUrl = url.trim()
        require(trimmedUrl.startsWith("http://", true) || trimmedUrl.startsWith("https://", true)) {
            "请输入有效的 http/https 模块链接"
        }
        val download = downloadThroughActiveProxy(trimmedUrl, "Surge/5", isModule = true)
        val fallbackName = MitmModuleHeaderParser.fallbackNameFromUrl(trimmedUrl)
        installMitmModuleText(
            name = customName.trim(),
            text = download.body,
            sourceUrl = trimmedUrl,
            fallbackName = fallbackName,
            source = source,
        )
    }

    suspend fun installMitmModuleText(
        name: String,
        text: String,
        sourceUrl: String = "",
        fallbackName: String = "",
        source: ProfileHistorySource = ProfileHistorySource.MANUAL,
    ): OperationResult =
        withContext(Dispatchers.IO) {
            val cleanText = text.trim()
            require(cleanText.isNotEmpty()) { "模块内容不能为空" }
            val cleanSourceUrl = sourceUrl.trim()
            val meta = MitmModuleHeaderParser.parse(cleanText, cleanSourceUrl)
            val explicitCustomName = name.trim()
            val resolvedName = explicitCustomName
                .ifBlank { meta.title }
                .ifBlank { fallbackName.trim() }
                .ifBlank { "module-${Integer.toHexString(cleanText.hashCode())}" }

            val existingModules = runCatching {
                val store = requireProfileStore()
                YamlConfigEditor.parseMitmModules(store.readYaml(store.activeProfile().id))
            }.getOrDefault(emptyList())
            val replacedLegacyNames = if (cleanSourceUrl.isNotEmpty() && explicitCustomName.isEmpty()) {
                existingModules.filter { mod ->
                    mod.name != resolvedName &&
                        mod.path.isNotBlank() &&
                        run {
                            val resolved = MitmModulePathResolver.resolveModuleFilesOrNull(mitmDir(), mod.path)
                                ?: return@run false
                            val modUrl = resolved.urlSidecar
                                .takeIf { it.isFile }
                                ?.let { runCatching { it.readText().trim() }.getOrNull() }
                            val isCustomNamed = resolved.customNameSidecar.isFile
                            !isCustomNamed && modUrl == cleanSourceUrl
                        }
                }
            } else {
                emptyList()
            }
            val replacedNamesSet = replacedLegacyNames.mapTo(HashSet()) { it.name }
            val relPath = chooseModuleRelPath(
                resolvedName = resolvedName,
                existing = existingModules.filterNot { it.name in replacedNamesSet },
            )
            val resolvedTarget = try {
                val initialResolved = MitmModulePathResolver.resolveModuleFiles(mitmDir(), relPath)
                initialResolved.moduleFile.parentFile?.mkdirs()
                // Re-verify canonical path after creating parent directories in case of symlink races.
                MitmModulePathResolver.resolveModuleFiles(mitmDir(), relPath)
            } catch (err: SecurityException) {
                return@withContext OperationResult(ok = false, message = err.message ?: "非法模块路径")
            }
            resolvedTarget.moduleFile.writeAtomically((cleanText + "\n").toByteArray(Charsets.UTF_8))

            val urlSidecar = resolvedTarget.urlSidecar
            if (cleanSourceUrl.isNotEmpty()) {
                urlSidecar.writeAtomically(cleanSourceUrl.toByteArray(Charsets.UTF_8))
            } else if (urlSidecar.exists()) {
                urlSidecar.delete()
            }

            val customNameSidecar = resolvedTarget.customNameSidecar
            if (explicitCustomName.isNotEmpty() && explicitCustomName != meta.title) {
                customNameSidecar.writeAtomically("1".toByteArray(Charsets.UTF_8))
            } else if (customNameSidecar.exists()) {
                customNameSidecar.delete()
            }

            if (meta.iconUrl.isNotBlank()) {
                prefetchModuleIcon(meta.iconUrl, forceRefresh = false)
            }

            val previousArgs = existingModules.firstOrNull { it.name == resolvedName }?.arguments
                ?.takeIf { it.isNotEmpty() }
                ?: replacedLegacyNames.firstOrNull { it.arguments.isNotEmpty() }?.arguments
                ?: emptyMap()
            val reconciledArgs = if (previousArgs.isNotEmpty()) {
                readModuleArgumentsSpecsOrNull(cleanText)
                    ?.let { MitmModuleArguments.reconcileArguments(it.specs, previousArgs) }
                    ?: previousArgs
            } else {
                emptyMap()
            }

            editActiveProfile(source = source) { yaml ->
                val current = YamlConfigEditor.parseMitmModules(yaml)
                val updated = current.filterNot { it.name == resolvedName || it.name in replacedNamesSet } + MitmModuleItem(
                    name = resolvedName,
                    path = relPath,
                    enabled = true,
                    arguments = reconciledArgs,
                )
                YamlConfigEditor.updateMitmModulesInYaml(yaml, updated)
            }

            replacedLegacyNames.forEach { legacy ->
                if (legacy.path != relPath && legacy.path.isNotBlank()) {
                    val resolvedOld = MitmModulePathResolver.resolveModuleFilesOrNull(mitmDir(), legacy.path)
                    if (resolvedOld != null) {
                        runCatching { resolvedOld.moduleFile.delete() }
                        runCatching { resolvedOld.urlSidecar.delete() }
                        runCatching { resolvedOld.customNameSidecar.delete() }
                    }
                }
            }

            // Trigger Concord to fetch any remote JS scripts/resources referenced inside the module.
            runCatching {
                readyClient().call(
                    "mitm.fetchModule",
                    buildJsonObject { put("name", resolvedName) },
                    PROVIDER_TIMEOUT_MS,
                )
            }

            OperationResult(ok = true, message = "已安装模块「$resolvedName」")
        }

    suspend fun setMitmModuleEnabled(
        name: String,
        enabled: Boolean,
        source: ProfileHistorySource = ProfileHistorySource.MANUAL,
        consentSha256: String? = null,
    ): OperationResult {
        val label = runCatching {
            listMitmModules().modules.firstOrNull { it.name == name }?.displayTitle
        }.getOrNull().orEmpty().ifBlank { name }
        if (enabled) {
            val view = readMitmModuleView(name)
            if (view.error != null || view.contentSha256.isBlank()) {
                return OperationResult(
                    ok = false,
                    message = "无法验证模块「$label」权限（${view.error ?: "读取模块详情失败"}），已拒绝启用，请重试",
                )
            }
            if (view.asksConsent) {
                val supplied = consentSha256?.trim().orEmpty()
                if (supplied.isEmpty() || supplied != view.contentSha256) {
                    return OperationResult(
                        ok = false,
                        message = "高权限模块「$label」需要明确确认授权后才能启用",
                    )
                }
            }
        }
        editActiveProfile(source = source) { yaml ->
            val current = YamlConfigEditor.parseMitmModules(yaml)
            val updated = current.map { if (it.name == name) it.copy(enabled = enabled) else it }
            YamlConfigEditor.updateMitmModulesInYaml(yaml, updated)
        }
        return OperationResult(ok = true, message = if (enabled) "已启用「$label」" else "已停用「$label」")
    }

    suspend fun updateMitmModule(
        name: String,
        source: ProfileHistorySource = ProfileHistorySource.MANUAL,
    ): OperationResult = withContext(Dispatchers.IO) {
        val overview = listMitmModules()
        val item = overview.modules.firstOrNull { it.name == name }
            ?: return@withContext OperationResult(ok = false, message = "未找到模块「$name」")
        // Validate module path upfront before downloading or touching any file (even if .url wasn't read).
        val preValidated = if (item.path.isNotBlank()) {
            try {
                MitmModulePathResolver.resolveModuleFiles(mitmDir(), item.path)
            } catch (err: SecurityException) {
                return@withContext OperationResult(ok = false, message = err.message ?: "非法模块路径")
            }
        } else {
            null
        }
        var latestTitle = item.displayTitle
        if (item.sourceUrl.isNotBlank()) {
            val download = downloadThroughActiveProxy(item.sourceUrl, "Surge/5", isModule = true)
            val cleanText = download.body.trim()
            if (preValidated != null) {
                val verified = try {
                    preValidated.moduleFile.parentFile?.mkdirs()
                    MitmModulePathResolver.resolveModuleFiles(mitmDir(), item.path)
                } catch (err: SecurityException) {
                    return@withContext OperationResult(ok = false, message = err.message ?: "非法模块路径")
                }
                verified.moduleFile.writeAtomically((cleanText + "\n").toByteArray(Charsets.UTF_8))
                val hasCustomName = verified.customNameSidecar.isFile
                val meta = MitmModuleHeaderParser.parse(cleanText, item.sourceUrl)
                if (!hasCustomName && meta.title.isNotBlank()) latestTitle = meta.title
                if (meta.iconUrl.isNotBlank()) {
                    prefetchModuleIcon(meta.iconUrl, forceRefresh = true)
                }
            } else {
                val meta = MitmModuleHeaderParser.parse(cleanText, item.sourceUrl)
                if (meta.title.isNotBlank()) latestTitle = meta.title
                if (meta.iconUrl.isNotBlank()) {
                    prefetchModuleIcon(meta.iconUrl, forceRefresh = true)
                }
            }
            val reconciledArgs = if (item.arguments.isNotEmpty()) {
                readModuleArgumentsSpecsOrNull(cleanText)
                    ?.let { MitmModuleArguments.reconcileArguments(it.specs, item.arguments) }
                    ?: item.arguments
            } else {
                item.arguments
            }
            // Re-apply active profile so Concord reloads the updated module text and reconciled arguments.
            editActiveProfile(source = source) { yaml ->
                if (reconciledArgs == item.arguments) {
                    yaml
                } else {
                    val current = YamlConfigEditor.parseMitmModules(yaml)
                    val updated = current.map { if (it.name == name) it.copy(arguments = reconciledArgs) else it }
                    YamlConfigEditor.updateMitmModulesInYaml(yaml, updated)
                }
            }
        } else if (item.iconUrl.isNotBlank()) {
            prefetchModuleIcon(item.iconUrl, forceRefresh = true)
        }
        runCatching {
            readyClient().call(
                "mitm.fetchModule",
                buildJsonObject { put("name", name) },
                PROVIDER_TIMEOUT_MS,
            )
        }
        OperationResult(ok = true, message = "已更新模块「$latestTitle」")
    }

    suspend fun deleteMitmModule(
        name: String,
        source: ProfileHistorySource = ProfileHistorySource.MANUAL,
    ): OperationResult = withContext(Dispatchers.IO) {
        val overviewBefore = runCatching { listMitmModules() }.getOrNull()
        val existingItem = overviewBefore?.modules?.firstOrNull { it.name == name }
        val existing = existingItem ?: runCatching {
            val store = requireProfileStore()
            YamlConfigEditor.parseMitmModules(store.readYaml(store.activeProfile().id))
                .firstOrNull { it.name == name }
        }.getOrNull()
        val label = existing?.displayTitle?.ifBlank { name } ?: name

        val result = MitmModulePathResolver.executeModuleDeletion(
            mitmDir = mitmDir(),
            name = name,
            label = label,
            existingPath = existing?.path.orEmpty(),
        ) { edit ->
            editActiveProfile(source = source, edit = edit)
        }

        runCatching { pruneUnusedModuleIcons() }
        result
    }

    suspend fun readMitmModuleArguments(name: String): MitmModuleArgumentsState = withContext(Dispatchers.IO) {
        val loaded = try {
            loadModuleEntryAndText(name)
        } catch (err: SecurityException) {
            return@withContext MitmModuleArgumentsState(
                moduleName = name,
                error = err.message ?: "非法模块路径",
            )
        }
            ?: return@withContext MitmModuleArgumentsState(
                moduleName = name,
                error = "未找到模块或模块内容不可读",
            )
        val (item, rawText) = loaded
        runCatching {
            val view = ensureRpcInitialized().call(
                "mitm.readModule",
                buildJsonObject { put("text", rawText) },
                READ_RPC_TIMEOUT_MS,
            ).jsonObject
            val parsed = MitmModuleArguments.parseReadModuleResponse(view)
            MitmModuleArgumentsState(
                moduleName = item.name,
                specs = parsed.specs,
                currentValues = item.arguments,
                argumentsDesc = parsed.argumentsDesc,
            )
        }.getOrElse { err ->
            MitmModuleArgumentsState(
                moduleName = item.name,
                currentValues = item.arguments,
                error = err.message ?: "读取模块参数失败",
            )
        }
    }

    suspend fun saveMitmModuleArguments(
        name: String,
        arguments: Map<String, String>,
        source: ProfileHistorySource = ProfileHistorySource.MANUAL,
    ): OperationResult = withContext(Dispatchers.IO) {
        val loaded = try {
            loadModuleEntryAndText(name)
        } catch (err: SecurityException) {
            return@withContext OperationResult(ok = false, message = err.message ?: "非法模块路径")
        }
        val (item, rawText) = loaded
            ?: return@withContext OperationResult(ok = false, message = "未找到模块「$name」")
        val view = ensureRpcInitialized().call(
            "mitm.readModule",
            buildJsonObject { put("text", rawText) },
            READ_RPC_TIMEOUT_MS,
        ).jsonObject
        val parsed = MitmModuleArguments.parseReadModuleResponse(view)
        val overrides = MitmModuleArguments.buildOverridesToSave(parsed.specs, arguments)
        val label = runCatching {
            listMitmModules().modules.firstOrNull { it.name == name }?.displayTitle
        }.getOrNull().orEmpty().ifBlank { item.name }

        editActiveProfile(source = source) { yaml ->
            val current = YamlConfigEditor.parseMitmModules(yaml)
            val updated = current.map { if (it.name == item.name) it.copy(arguments = overrides) else it }
            YamlConfigEditor.updateMitmModulesInYaml(yaml, updated)
        }
        OperationResult(ok = true, message = "已保存「$label」的参数并生效")
    }

    private fun loadModuleEntryAndText(name: String): Pair<MitmModuleItem, String>? {
        val store = requireProfileStore()
        val yaml = runCatching { store.readYaml(store.activeProfile().id) }.getOrNull() ?: return null
        val (modules, inlineTexts) = runCatching { parseMitmModulesFromYamlSingleParse(yaml) }.getOrNull() ?: return null
        val item = modules.firstOrNull { it.name == name } ?: return null
        val rawText = if (item.path.isNotBlank()) {
            val file = MitmModulePathResolver.resolveModuleFiles(mitmDir(), item.path).moduleFile
            if (file.isFile) runCatching { file.readText() }.getOrNull() else null
        } else {
            inlineTexts[name]
        }
        return rawText?.takeIf { it.isNotBlank() }?.let { item to it }
    }

    // --- Package C ---

    fun getMitmAdvancedConfig(): MitmRewriteConfig =
        YamlRewriteEditor.readRewriteConfig(readActiveProfileYaml())

    suspend fun saveMitmAdvancedConfig(
        update: MitmAdvancedUpdateRequest,
        source: ProfileHistorySource = ProfileHistorySource.MANUAL,
    ): OperationResult {
        editActiveProfile(source = source) { yaml ->
            YamlRewriteEditor.applyUpdate(yaml, update)
        }
        return OperationResult(ok = true, message = "MITM 高级配置已保存并生效")
    }

    suspend fun readMitmModuleView(name: String): MitmModuleViewInfo = withContext(Dispatchers.IO) {
        val loaded = try {
            loadModuleEntryAndText(name)
        } catch (err: SecurityException) {
            return@withContext MitmModuleViewInfo(
                moduleName = name,
                error = err.message ?: "非法模块路径",
            )
        }
            ?: return@withContext MitmModuleViewInfo(
                moduleName = name,
                error = "未找到模块或模块内容不可读",
            )
        val (item, rawText) = loaded
        val contentSha = buildModuleConsentDigest(item.name, rawText, item.arguments)
        val liveStatusObj = runningRpcOrNull()?.let { client ->
            runCatching {
                val res = client.call("mitm.moduleStatus", timeoutMs = READ_RPC_TIMEOUT_MS).jsonObject
                (res["modules"] as? JsonArray)
                    ?.mapNotNull { it as? JsonObject }
                    ?.firstOrNull { it["name"]?.jsonPrimitive?.contentOrNull == item.name }
            }.getOrNull()
        }
        runCatching {
            val params = buildJsonObject {
                put("text", rawText)
                if (item.arguments.isNotEmpty()) {
                    put("arguments", buildJsonObject {
                        item.arguments.forEach { (k, v) -> put(k, v) }
                    })
                }
            }
            val view = ensureRpcInitialized().call("mitm.readModule", params, READ_RPC_TIMEOUT_MS).jsonObject
            val label = runCatching {
                MitmModuleHeaderParser.parse(rawText).title.ifBlank { item.name }
            }.getOrDefault(item.name)
            val parsed = MitmModuleViewParser.parseModuleView(
                moduleName = item.name,
                viewObj = view,
                statusObj = liveStatusObj,
                sourceLabel = label,
            )
            if (parsed.error != null) {
                parsed.copy(enabled = item.enabled, contentSha256 = "")
            } else {
                parsed.copy(enabled = item.enabled, contentSha256 = contentSha)
            }
        }.getOrElse { err ->
            MitmModuleViewInfo(
                moduleName = item.name,
                enabled = item.enabled,
                contentSha256 = "",
                error = err.message ?: "读取模块详情失败",
            )
        }
    }

    suspend fun listNetworkScripts(): NetworkScriptsOverview = withContext(Dispatchers.IO) {
        val yaml = runCatching { readActiveProfileYaml() }.getOrElse { err ->
            return@withContext NetworkScriptsOverview(error = err.message ?: "无法读取当前配置")
        }
        val profileName = runCatching { getProfileMeta().name }.getOrDefault("当前配置")
        val scripts = mutableListOf<MitmScriptItem>()

        // 1. Profile-level `mitm.script`
        val profileLines = YamlRewriteEditor.readProfileScriptLines(yaml)
        if (profileLines.isNotEmpty()) {
            val parsedProfileScripts = runCatching {
                val validateParams = buildJsonObject {
                    put("config", buildJsonObject {
                        put("script", buildJsonArray { profileLines.forEach { add(JsonPrimitive(it)) } })
                    })
                }
                val res = ensureRpcInitialized().call("mitm.validate", validateParams, READ_RPC_TIMEOUT_MS).jsonObject
                MitmModuleViewParser.parseScriptsFromValidateViews(res, source = profileName)
            }.getOrElse {
                MitmModuleViewParser.parseFallbackScriptLines(profileLines, source = profileName)
            }
            scripts.addAll(parsedProfileScripts)
        }

        // 2. Enabled modules' scripts via `mitm.readModule`
        val overview = runCatching { listMitmModules() }.getOrNull()
        val enabledModules = overview?.modules?.filter { it.enabled }.orEmpty()
        for (mod in enabledModules) {
            val view = readMitmModuleView(mod.name)
            if (view.error == null && view.scripts.isNotEmpty()) {
                scripts.addAll(
                    view.scripts.map { s ->
                        s.copy(source = mod.displayTitle, sourceModule = mod.name)
                    },
                )
            }
        }
        NetworkScriptsOverview(scripts = scripts)
    }

    private suspend fun readModuleArgumentsSpecsOrNull(rawText: String): MitmModuleArguments.ParsedModuleArguments? =
        runCatching {
            val view = ensureRpcInitialized().call(
                "mitm.readModule",
                buildJsonObject { put("text", rawText) },
                READ_RPC_TIMEOUT_MS,
            ).jsonObject
            MitmModuleArguments.parseReadModuleResponse(view)
        }.getOrNull()

    private fun chooseModuleRelPath(resolvedName: String, existing: List<MitmModuleItem>): String {
        existing.firstOrNull {
            it.name == resolvedName &&
                it.path.isNotBlank() &&
                MitmModulePathResolver.resolveModuleFilesOrNull(mitmDir(), it.path) != null
        }
            ?.path
            ?.takeIf { it.isNotBlank() }
            ?.let { return it }

        val base = resolvedName
            .replace(Regex("[^a-zA-Z0-9._\\u4e00-\\u9fa5-]"), "_")
            .replace(Regex("_+"), "_")
            .trim('_', '.')
            .take(48)
            .ifBlank { "module" }
        val candidate = "modules/$base.sgmodule"
        val occupiedByOther = existing.any { it.name != resolvedName && it.path == candidate }
        if (!occupiedByOther) return candidate
        val suffix = sha256Hex(resolvedName.toByteArray(Charsets.UTF_8)).take(8)
        return "modules/${base.take(39)}-$suffix.sgmodule"
    }

    private fun resolveModuleIconFields(iconsDir: File, iconSource: String): Pair<String, String> {
        if (iconSource.isBlank()) return "" to ""
        if (MitmModuleIconStore.isDataImageUri(iconSource)) {
            val cached = runCatching { MitmModuleIconStore.ensureDataUriCached(iconsDir, iconSource) }.getOrNull()
            return "" to cached?.absolutePath.orEmpty()
        }
        if (MitmModuleIconStore.isHttpUrl(iconSource)) {
            val cached = MitmModuleIconStore.iconFileForSource(iconsDir, iconSource)
                .takeIf { it.isFile && it.length() > 0L }
            return iconSource to cached?.absolutePath.orEmpty()
        }
        return "" to ""
    }

    private fun prefetchModuleIcon(iconSource: String, forceRefresh: Boolean): File? {
        val iconsDir = mitmIconsDir()
        if (MitmModuleIconStore.isDataImageUri(iconSource)) {
            return runCatching { MitmModuleIconStore.ensureDataUriCached(iconsDir, iconSource) }.getOrNull()
        }
        if (!MitmModuleIconStore.isHttpUrl(iconSource)) return null
        val existing = MitmModuleIconStore.iconFileForSource(iconsDir, iconSource)
        if (!forceRefresh && existing.isFile && existing.length() > 0L) return existing
        return runCatching {
            val download = SubscriptionFetcher.downloadBytes(
                urlString = iconSource,
                userAgent = "Surge/5",
                proxies = activeDownloadProxies(),
                maxBytes = MitmModuleIconStore.MAX_ICON_BYTES,
                connectTimeoutMs = MitmModuleIconStore.ICON_CONNECT_TIMEOUT_MS,
                readTimeoutMs = MitmModuleIconStore.ICON_READ_TIMEOUT_MS,
                accept = "image/*,*/*;q=0.8",
            )
            MitmModuleIconStore.saveIfValid(iconsDir, iconSource, download.bytes)
        }.onFailure { err ->
            Log.w(TAG, "prefetchModuleIcon warning ($iconSource): ${err.message}")
        }.getOrNull()
    }

    private fun pruneUnusedModuleIcons() {
        val store = requireProfileStore()
        val activeSources = LinkedHashSet<String>()
        val (_, profiles) = store.listProfiles()
        for (profile in profiles) {
            val yaml = runCatching { store.readYaml(profile.id) }.getOrNull() ?: continue
            val (modules, inlineTexts) = runCatching { parseMitmModulesFromYamlSingleParse(yaml) }.getOrNull() ?: continue
            if (modules.isEmpty()) continue
            for (mod in modules) {
                val resolved = if (mod.path.isNotBlank()) {
                    MitmModulePathResolver.resolveModuleFilesOrNull(mitmDir(), mod.path)
                } else {
                    null
                }
                val file = resolved?.moduleFile
                val urlFile = resolved?.urlSidecar
                val sourceUrl = if (urlFile != null && urlFile.isFile) runCatching { urlFile.readText().trim() }.getOrDefault("") else ""
                val rawText = when {
                    file != null && file.isFile -> runCatching { file.readText() }.getOrNull()
                    mod.path.isBlank() -> inlineTexts[mod.name]
                    else -> null
                }
                if (!rawText.isNullOrBlank()) {
                    val icon = MitmModuleHeaderParser.parse(rawText, sourceUrl).iconUrl
                    if (icon.isNotBlank()) activeSources += icon
                }
            }
        }
        MitmModuleIconStore.pruneUnusedIcons(mitmIconsDir(), activeSources)
    }

    private suspend fun editActiveProfile(
        source: ProfileHistorySource = ProfileHistorySource.MANUAL,
        edit: (String) -> String,
    ): CoreStatus = lifecycleMutex.withLock {
        val active = requireProfileStore().activeProfile()
        commitProfileLocked(active, edit(requireProfileStore().readYaml(active.id)), source = source)
        statusSnapshot()
    }

    suspend fun syncMitmTrust(forceRefresh: Boolean = true): MitmTrustStatus {
        val trust = mitmTrustTracker.sync(
            forceRefresh = forceRefresh,
            probe = {
                val client = ensureRpcInitialized()
                MitmTrustChecker.probe(client, forceRefresh = forceRefresh)
            },
            canPatch = { runningRpcOrNull() != null },
            patchTrustedCa = { nextCa ->
                val client = runningRpcOrNull() ?: return@sync
                runCatching {
                    client.call(
                        "config.patch",
                        MitmHostOptions(capture = _status.value.mitmCapture, trustedCa = nextCa).toPatch(),
                    )
                }.onFailure { Log.w(TAG, "syncMitmTrust config.patch warning: ${it.message}") }
            },
        )
        if (_status.value.mitmTrusted != trust.trusted) {
            _status.update { it.copy(mitmTrusted = trust.trusted) }
        }
        return trust
    }

    private fun mitmOptions() = MitmHostOptions(
        capture = _status.value.mitmCapture,
        trustedCa = mitmTrustTracker.trustedCa,
    )

    suspend fun closeConnection(id: Long): RpcCallResult {
        val params = buildJsonObject {
            put("ids", buildJsonArray { add(JsonPrimitive(id)) })
        }
        return invokeRawRpc("connection.close", params.toString())
    }

    // ---- VPN and local proxy ----

    /**
     * Shows a start as soon as it was asked for, so that nobody asks twice while Android brings the
     * service up. Returns false when the VPN is already on or on its way.
     */
    fun markStarting(): Boolean {
        val before = _status.getAndUpdate {
            if (it.state.isIdle) it.copy(state = VpnRunState.STARTING, lastError = null) else it
        }
        if (!before.state.isIdle) return false
        serviceReached = false
        scope.launch {
            delay(SERVICE_START_TIMEOUT_MS)
            if (!serviceReached && _status.value.state == VpnRunState.STARTING) {
                reportStartFailure("系统没有启动 VPN 服务，请重试或检查应用的自启动与后台限制")
            }
        }
        return true
    }

    private val VpnRunState.isIdle: Boolean
        get() = this == VpnRunState.STOPPED || this == VpnRunState.ERROR

    @Volatile
    private var serviceReached = false

    /** The start asked for with [markStarting] has arrived; from here on it reports its own outcome. */
    fun onServiceReached() {
        serviceReached = true
    }

    /**
     * Runs the engine for its local ports alone. With the VPN on it runs anyway, and only the wish
     * to go on after the VPN stops is recorded.
     */
    suspend fun startLocalProxy(): OperationResult = lifecycleMutex.withLock {
        if (_status.value.localProxy == VpnRunState.RUNNING) return@withLock OperationResult(ok = true)
        _status.update { it.copy(localProxy = VpnRunState.STARTING, lastError = null) }
        try {
            val client = ensureReadyLocked(requireConfig = true)
            val wanted = EngineParser.proxyListeners(configuredListeners)
            if (wanted.isEmpty()) {
                _status.update { it.copy(localProxy = VpnRunState.STOPPED) }
                return@withLock OperationResult(
                    ok = false,
                    message = "当前配置没有本地代理端口（mixed-port、port、socks-port 或 listeners）",
                    data = NO_LOCAL_PORT,
                )
            }
            startEngineLocked(client)
            val engine = _status.value.engine
            val serving = EngineParser.proxyListeners(engine.listeners)
            check(serving.isNotEmpty()) {
                engine.faults.firstOrNull()?.let { "${it.title}：${it.reasonText}" } ?: "本地端口没有启动"
            }
            _status.update { it.copy(localProxy = VpnRunState.RUNNING) }
            runCatching { syncWatches(client) }
            OperationResult(ok = true, message = "本地代理已启动：${serving.joinToString("、") { it.address }}")
        } catch (t: Throwable) {
            _status.update { it.copy(localProxy = VpnRunState.ERROR) }
            rpc?.takeIf { it.isOpen() && initialized }?.let { runCatching { stopEngineLocked(it) } }
            throw t
        }
    }

    suspend fun stopLocalProxy(): OperationResult = lifecycleMutex.withLock {
        val client = rpc?.takeIf { it.isOpen() && initialized }
        if (client != null) {
            _status.update { it.copy(localProxy = VpnRunState.STOPPING) }
            try {
                stopEngineLocked(client)
            } catch (t: Throwable) {
                _status.update { it.copy(localProxy = VpnRunState.RUNNING) }
                throw t
            }
        }
        _status.update { it.copy(localProxy = VpnRunState.STOPPED) }
        if (client != null) {
            runCatching { syncWatches(client) }
            runCatching { client.call("core.releaseMemory") }
        }
        OperationResult(ok = true, message = "本地代理已停止")
    }

    /** Whether the engine runs for the VPN, which then also decides when it stops. */
    private val vpnHoldsEngine: Boolean
        get() = _status.value.state == VpnRunState.RUNNING

    private suspend fun startEngineLocked(client: JsonRpcClient) {
        if (!vpnHoldsEngine) client.call("engine.start", JsonObject(emptyMap()))
        refreshEngine(client)
    }

    /** `engine.stop` would leave the VPN's TUN open with nothing behind it. */
    private suspend fun stopEngineLocked(client: JsonRpcClient) {
        if (vpnHoldsEngine) return
        // --- Package B ---
        flushUsageBeforeStop()
        client.call("engine.stop")
        refreshEngine(client)
    }

    suspend fun setMixedPort(port: Int): OperationResult = lifecycleMutex.withLock {
        val active = requireProfileStore().activeProfile()
        val updated = YamlConfigEditor.setMixedPort(requireProfileStore().readYaml(active.id), port)
        val warnings = commitProfileLocked(active, updated)
        OperationResult(ok = true, message = "已在配置中写入 mixed-port: $port", warnings = warnings)
    }

    /**
     * Hands the TUN device to Concord. [takeFd] detaches the descriptor from its owner and is only
     * called at the moment Concord takes it over: until then the caller still has to close it, and
     * from then on it must not (Concord closes it even when adopting fails).
     */
    suspend fun attachTun(
        takeFd: () -> Int,
        platformHost: ConcordPlatformHost,
        mtu: Int,
        addresses: List<String>,
        dnsServers: List<String>,
        congestionController: String = "bbr",
    ): CoreStatus = lifecycleMutex.withLock {
        val replacing = _status.value.state == VpnRunState.RUNNING
        val wasEngineRunningWithoutVpn = !replacing &&
            (_status.value.localProxy == VpnRunState.RUNNING || _status.value.engine.running)
        val startedAt = _status.value.startedAtMs
        _status.update { it.copy(state = VpnRunState.STARTING, lastError = null) }
        try {
            val client = ensureReadyLocked(requireConfig = true)
            if (replacing) client.call("tun.stop")
            val hostResult = ConcordNative.setPlatformHost(platformHost)
            check(hostResult == 0) { "concord_set_platform_host returned $hostResult" }
            val handle = ConcordNative.adoptFd(takeFd())
            check(handle != 0L) { "concord_adopt_fd returned 0 (core not running)" }
            client.call(
                "tun.start",
                buildJsonObject {
                    put("source", buildJsonObject {
                        put("kind", "inherited")
                        put("handle", handle)
                    })
                    put("mtu", mtu)
                    put("address", buildJsonArray { addresses.forEach { add(JsonPrimitive(it)) } })
                    put("dns", buildJsonArray { dnsServers.forEach { add(JsonPrimitive(it)) } })
                    put("congestionController", congestionController)
                },
            )
            _status.update {
                it.copy(
                    state = VpnRunState.RUNNING,
                    startedAtMs = if (replacing) startedAt else System.currentTimeMillis(),
                    lastError = null,
                )
            }
            // When transitioning from LocalProxy -> VPN (or with Tailscale enabled), explicitly
            // trigger interfaceChanged=true so tsnet/Go sockets created prior to VpnService.protect
            // are recreated cleanly through the active protect() callback without looping into TUN.
            if (wasEngineRunningWithoutVpn || settings().tailscale.enable) {
                updateNetworkAsync(dnsServers = null, interfaceChanged = true)
            }
            runCatching { refreshEngine(client) }
            ensureTrafficWatch(client)
            // --- Package B ---
            syncUsageCollectorState()
        } catch (t: Throwable) {
            ConcordNative.setPlatformHost(null)
            // The service cleans up and then reports the failure, once.
            _status.update { it.copy(state = VpnRunState.ERROR, startedAtMs = 0L) }
            throw t
        }
        statusSnapshot()
    }

    /** Records a start that failed before Concord was involved, so the UI can say why. */
    fun reportStartFailure(message: String) {
        _status.update { it.copy(state = VpnRunState.ERROR, startedAtMs = 0L).failed(message) }
    }

    /** For a service that goes away: nothing may keep running without one. */
    fun shutDownAsync() {
        scope.launch {
            runCatching { detachTun() }.onFailure { Log.w(TAG, "detachTun: ${it.message}") }
            if (_status.value.localProxy != VpnRunState.STOPPED) {
                runCatching { stopLocalProxy() }.onFailure { Log.w(TAG, "stopLocalProxy: ${it.message}") }
            }
        }
    }

    suspend fun detachTun(): CoreStatus = lifecycleMutex.withLock {
        cancelWakeRecovery()
        if (_status.value.state == VpnRunState.STOPPED) return@withLock statusSnapshot()
        _status.update { it.copy(state = VpnRunState.STOPPING) }
        val client = rpc?.takeIf { it.isOpen() && initialized }
        try {
            if (client != null) {
                // --- Package B ---
                flushUsageBeforeStop()
                // Stops the engine and its listeners too, so no port stays open after the VPN.
                runCatching { client.call("tun.stop") }
                    .onFailure { Log.w(TAG, "tun.stop warning: ${it.message}") }
            }
        } finally {
            ConcordNative.setPlatformHost(null)
            _traffic.value = TrafficSnapshot(timestampMs = System.currentTimeMillis())
            // Keep a start failure readable: tearing down after it is not a new event.
            _status.update { it.copy(state = VpnRunState.STOPPED, startedAtMs = 0L) }
        }
        if (client != null) {
            if (_status.value.localProxy == VpnRunState.RUNNING) {
                runCatching { startEngineLocked(client) }.onFailure { error ->
                    _status.update {
                        it.copy(localProxy = VpnRunState.ERROR).failed("VPN 已停止，但本地代理没能继续：${error.message}")
                    }
                }
            } else {
                runCatching { refreshEngine(client) }
            }
            runCatching { syncWatches(client) }
            runCatching { client.call("core.releaseMemory") }
        }
        statusSnapshot()
    }

    suspend fun setMode(mode: ProxyMode): CoreStatus = lifecycleMutex.withLock {
        val client = ensureReadyLocked(requireConfig = true)
        client.call("config.patch", buildJsonObject { put("mode", mode.wireValue) })
        // Every later apply starts from the profile's own `mode`, so the choice has to be kept.
        val activeId = requireProfileStore().activeProfile().id
        requireSettingsStore().update { it.copy(modeOverride = mode, modeOverrideProfileId = activeId) }
        _status.update { it.copy(mode = mode, lastError = null) }
        statusSnapshot()
    }

    suspend fun setMitmCapture(enabled: Boolean): CoreStatus = lifecycleMutex.withLock {
        val client = ensureReadyLocked(requireConfig = true)
        client.call(
            "config.patch",
            mitmOptions().copy(capture = enabled).toPatch(),
        )
        requireSettingsStore().update { it.copy(mitmCapture = enabled) }
        _status.update { it.copy(mitmCapture = enabled, lastError = null) }
        statusSnapshot()
    }

    // ---- Settings, logs and traffic ----

    suspend fun getSettingsState(): SettingsState {
        val metadata = activeProfileMetadata()
        if (helloInfo == null) {
            runCatching { ensureRpcInitialized() }
        }
        val server = helloInfo?.get("server") as? JsonObject
        return SettingsState(
            settings = settings(),
            dnsMode = metadata.dnsMode,
            yamlParseError = metadata.yamlParseError,
            coreVersion = server?.get("version")?.jsonPrimitive?.contentOrNull.orEmpty(),
            coreBuild = server?.get("build")?.jsonPrimitive?.contentOrNull.orEmpty(),
            coreImplementation = server?.get("implementation")?.jsonPrimitive?.contentOrNull.orEmpty(),
        )
    }

    suspend fun setMemoryBudget(budget: MemoryBudget): OperationResult = lifecycleMutex.withLock {
        val previous = settings().memoryBudget
        requireSettingsStore().update { it.copy(memoryBudget = budget) }
        try {
            reapplyActiveLocked(ensureReadyLocked())
        } catch (t: Throwable) {
            requireSettingsStore().update { it.copy(memoryBudget = previous) }
            throw t
        }
        OperationResult(ok = true, message = "内存预设已切换为「${budget.label}」")
    }

    suspend fun setIpv6Mode(mode: Ipv6Mode): OperationResult = lifecycleMutex.withLock {
        val previous = settings().ipv6Mode
        requireSettingsStore().update { it.copy(ipv6Mode = mode) }
        try {
            // The running VPN follows `status.ipv6` by itself.
            reapplyActiveLocked(ensureReadyLocked())
        } catch (t: Throwable) {
            requireSettingsStore().update { it.copy(ipv6Mode = previous) }
            throw t
        }
        OperationResult(ok = true, message = "IPv6 已设为「${mode.label}」")
    }

    suspend fun setSmartUrlTest(enabled: Boolean): OperationResult = lifecycleMutex.withLock {
        val previous = settings().smartUrlTest
        if (previous == enabled) {
            return OperationResult(
                ok = true,
                message = if (enabled) "自动测速组已设为智能选路" else "自动测速组已恢复默认测速",
            )
        }
        requireSettingsStore().update { it.copy(smartUrlTest = enabled) }
        if (configRunning) {
            try {
                // Re-applies only the ephemeral runtime copy; never touches stored profile YAML or history.
                reapplyActiveLocked(ensureReadyLocked())
            } catch (t: Throwable) {
                requireSettingsStore().update { it.copy(smartUrlTest = previous) }
                throw t
            }
        }
        OperationResult(
            ok = true,
            message = if (enabled) "已开启自动测速组改用智能选路" else "已关闭自动测速组改用智能选路",
        )
    }

    suspend fun setRejectDropMode(mode: RejectDropMode): OperationResult = lifecycleMutex.withLock {
        val previous = settings().rejectDropMode
        requireSettingsStore().update { it.copy(rejectDropMode = mode) }
        if (previous != mode && configRunning) {
            val client = runningRpcOrNull()
            if (client != null) {
                try {
                    val patch = buildJsonObject {
                        put(
                            "options",
                            buildJsonObject {
                                mitmOptions().toJson().forEach { (key, value) -> put(key, value) }
                                put("rejectDropPreConnect", mode == RejectDropMode.PRE_CONNECT_DROP)
                            },
                        )
                    }
                    client.call("config.patch", patch)
                } catch (t: Throwable) {
                    requireSettingsStore().update { it.copy(rejectDropMode = previous) }
                    throw t
                }
            }
        }
        OperationResult(
            ok = true,
            message = "REJECT-DROP 拦截方式已设为「${mode.label}」（对新连接生效）",
        )
    }

    suspend fun setQuicBlockMode(mode: QuicBlockMode): OperationResult = lifecycleMutex.withLock {
        val previous = settings().quicBlockMode
        requireSettingsStore().update { it.copy(quicBlockMode = mode) }
        if (previous != mode && configRunning) {
            val client = runningRpcOrNull()
            if (client != null) {
                try {
                    val patch = buildJsonObject {
                        put(
                            "options",
                            buildJsonObject {
                                mitmOptions().toJson().forEach { (key, value) -> put(key, value) }
                                put("quicBlock", mode.wireValue)
                            },
                        )
                    }
                    client.call("config.patch", patch)
                } catch (t: Throwable) {
                    requireSettingsStore().update { it.copy(quicBlockMode = previous) }
                    throw t
                }
            }
        }
        OperationResult(
            ok = true,
            message = "屏蔽 QUIC 已设为「${mode.label}」",
        )
    }

    fun setHistoryLimits(maxRequests: Int, maxDns: Int): OperationResult {
        val saved = requireSettingsStore().update { it.copy(maxRequests = maxRequests, maxDns = maxDns) }
        updateCounts(observability.setLimits(saved.maxRequests, saved.maxDns))
        return OperationResult(ok = true, message = "历史记录上限已更新")
    }

    fun setThemeMode(mode: ThemeMode): OperationResult {
        requireSettingsStore().update { it.copy(themeMode = mode) }
        return OperationResult(ok = true, message = "外观已设为「${mode.label}」")
    }

    fun setThemePalette(palette: ThemePalette): OperationResult {
        requireSettingsStore().update { it.copy(themePalette = palette) }
        return OperationResult(ok = true, message = "配色已设为「${palette.label}」")
    }

    fun savePerAppConfig(config: PerAppConfig): CoreSettings =
        requireSettingsStore().update { it.copy(perApp = config) }

    suspend fun setDnsMode(mode: DnsMode): OperationResult = lifecycleMutex.withLock {
        val active = requireProfileStore().activeProfile()
        val updated = YamlConfigEditor.setDnsMode(requireProfileStore().readYaml(active.id), mode)
        val warnings = commitProfileLocked(active, updated)
        OperationResult(ok = true, message = "DNS 模式已切换为 ${mode.label}", warnings = warnings)
    }

    fun getDnsConfig(): DnsConfigState = YamlDnsEditor.readDnsConfig(readActiveProfileYaml())

    suspend fun updateDnsConfigAndApply(config: DnsConfigState): OperationResult = lifecycleMutex.withLock {
        val active = requireProfileStore().activeProfile()
        val currentYaml = requireProfileStore().readYaml(active.id)
        val updated = YamlDnsEditor.updateDnsConfigInYaml(currentYaml, config)
        val warnings = commitProfileLocked(active, updated)
        OperationResult(ok = true, message = "DNS 配置已保存并生效", warnings = warnings)
    }

    // ---- Tailscale (Concord mesh.tailscale) ----

    suspend fun getTailscaleOverview(): TailscaleOverview {
        val cfg = settings().tailscale
        val ctrlCfg = ControllerSettings.get(requireContext())
        val effective = YamlTailscaleInjector.effectiveInboundPorts(cfg, ctrlCfg)
        val client = runningRpcOrNull()
        val goBytes = client?.let { c ->
            runCatching {
                (c.call("core.stats", JsonObject(emptyMap()), READ_RPC_TIMEOUT_MS).jsonObject["tailscale"] as? JsonObject)
                    ?.get("goBytes")?.jsonPrimitive?.longOrNull
            }.getOrNull()
        }
        val status = if (client != null) {
            runCatching {
                val obj = client.call(
                    "mesh.status",
                    buildJsonObject { put("network", "tailscale") },
                    timeoutMs = READ_RPC_TIMEOUT_MS,
                ).jsonObject
                MeshStatusParser.parseStatus(
                    obj = obj,
                    enabled = cfg.enable,
                    effectiveInboundTcpPorts = effective.tcp,
                    effectiveInboundUdpPorts = effective.udp,
                    controllerExposed = effective.controllerExposed,
                    goMemoryBytes = goBytes,
                ).also(::publishTailscaleStatus)
            }.getOrElse { _tailscaleStatus.value }
        } else {
            _tailscaleStatus.value.copy(
                enabled = cfg.enable,
                effectiveInboundTcpPorts = effective.tcp,
                effectiveInboundUdpPorts = effective.udp,
                controllerExposed = effective.controllerExposed,
                goMemoryBytes = goBytes,
            )
        }

        val dialerTargets = activeProfileMetadata().dialerTargets

        return TailscaleOverview(
            config = cfg,
            status = status,
            availableDialerProxies = dialerTargets,
            controllerPort = ctrlCfg.port,
            controllerLanEnabled = ctrlCfg.enabled && ctrlCfg.isLan,
        )
    }

    suspend fun updateTailscaleConfig(config: TailscaleConfig): OperationResult = lifecycleMutex.withLock {
        YamlTailscaleInjector.validate(config)
        val previous = settings().tailscale
        requireSettingsStore().update { it.copy(tailscale = config) }
        val warnings = try {
            val client = ensureReadyLocked(requireConfig = false)
            val w = reapplyActiveLocked(client)
            runCatching { ensureMeshWatch(client) }
            runCatching { refreshTailscaleStatusLocked(client) }
            w
        } catch (t: Throwable) {
            requireSettingsStore().update { it.copy(tailscale = previous) }
            throw t
        }
        val msg = when {
            !previous.enable && config.enable ->
                if (_status.value.state == VpnRunState.RUNNING || _status.value.localProxy == VpnRunState.RUNNING) {
                    "Tailscale 已启用，正在连接"
                } else {
                    "Tailscale 已启用，启动 VPN 或本地代理后将自动连接"
                }
            previous.enable && !config.enable -> "Tailscale 已关闭"
            else -> "Tailscale 配置已更新并生效"
        }
        OperationResult(ok = true, message = msg, warnings = warnings)
    }

    suspend fun tailscaleLogin(): OperationResult {
        val client = readyClient()
        client.call("mesh.login", buildJsonObject { put("network", "tailscale") })
        // Give Concord a brief moment to fetch the interactive auth URL.
        return pollTailscaleLoginResult(
            fetchStatus = { refreshTailscaleStatusLocked(client) },
        )
    }

    suspend fun tailscaleLogout(): OperationResult {
        val client = readyClient()
        client.call("mesh.logout", buildJsonObject { put("network", "tailscale") })
        runCatching { refreshTailscaleStatusLocked(client) }
        return OperationResult(ok = true, message = "已退出 Tailscale 登录")
    }

    suspend fun tailscalePing(addr: String, timeoutMs: Int = 5_000): TailscalePingResult {
        val cleanAddr = addr.trim()
        if (cleanAddr.isEmpty()) return TailscalePingResult(ok = false, error = "目标地址不能为空")
        val clamped = timeoutMs.coerceIn(500, 30_000)
        return try {
            val client = readyClient()
            val reply = client.call(
                "mesh.ping",
                buildJsonObject {
                    put("network", "tailscale")
                    put("addr", cleanAddr)
                    put("timeoutMs", clamped)
                },
                timeoutMs = clamped + 5_000L,
            ).jsonObject
            MeshStatusParser.parsePing(cleanAddr, reply)
        } catch (t: Throwable) {
            TailscalePingResult(ok = false, addr = cleanAddr, error = t.message ?: "Ping 失败")
        }
    }

    /** Re-applies `tailscaleInbound` when controller bind/port/enabled changes while Tailscale is enabled. */
    internal fun onControllerConfigChangedAsync() {
        val ts = settings().tailscale
        if (!ts.enable || !ts.exposeControllerPort) return
        scope.launch {
            lifecycleMutex.withLock {
                val client = runningRpcOrNull() ?: return@withLock
                runCatching { reapplyActiveLocked(client) }
                    .onFailure { Log.w(TAG, "Re-applying tailscaleInbound after controller change failed: ${it.message}") }
                runCatching { refreshTailscaleStatusLocked(client) }
            }
        }
    }

    private suspend fun refreshTailscaleStatusLocked(client: JsonRpcClient): TailscaleStatus {
        val cfg = settings().tailscale
        val effective = YamlTailscaleInjector.effectiveInboundPorts(cfg, ControllerSettings.get(requireContext()))
        val obj = client.call("mesh.status", buildJsonObject { put("network", "tailscale") }).jsonObject
        return MeshStatusParser.parseStatus(
            obj = obj,
            enabled = cfg.enable,
            effectiveInboundTcpPorts = effective.tcp,
            effectiveInboundUdpPorts = effective.udp,
            controllerExposed = effective.controllerExposed,
            goMemoryBytes = _tailscaleStatus.value.goMemoryBytes,
        ).also(::publishTailscaleStatus)
    }

    private fun publishTailscaleStatus(next: TailscaleStatus) {
        val prev = _tailscaleStatus.value
        _tailscaleStatus.value = next
        if (prev.tailscaleIps != next.tailscaleIps || prev.controllerExposed != next.controllerExposed || prev.state != next.state) {
            ControllerRuntime.refreshAddresses()
        }
    }

    suspend fun resetTraffic(): OperationResult {
        readyClient().call("traffic.reset")
        _traffic.value = TrafficSnapshot(timestampMs = System.currentTimeMillis())
        return OperationResult(ok = true, message = "流量统计已重置")
    }

    fun clearHistory() = updateCounts(observability.clearHistory())

    fun getPolicyStatsSnapshot(includeDetails: Boolean = true): PolicyStatsSnapshot =
        observability.policyStatsSnapshot(includeDetails = includeDetails)

    fun resetPolicyStats() = updateCounts(observability.resetPolicyStats())

    /** The log is always recorded; the open log page also gets the debug lines. */
    fun setLogWatch(enabled: Boolean) {
        if (logPageOpen.getAndSet(enabled) != enabled) syncWatchesAsync()
    }

    suspend fun releaseMemory(): Boolean {
        profileMetadataCache.clear()
        val client = rpc ?: return false
        if (!client.isOpen()) return false
        return runCatching {
            client.call("core.releaseMemory")
            true
        }.getOrDefault(false)
    }

    fun setPressureAsync(level: Int) {
        if (level >= 2) {
            profileMetadataCache.clear()
        }
        scope.launch {
            val client = rpc ?: return@launch
            if (!client.isOpen()) return@launch
            runCatching {
                client.call("core.setPressure", buildJsonObject { put("level", level.coerceIn(0, 3)) })
            }
        }
    }

    fun updateNetworkAsync(
        dnsServers: List<String>?,
        interfaceChanged: Boolean,
        debounceMs: Long = 0L,
    ) {
        if (interfaceChanged) {
            cancelWakeRecovery()
        }
        networkUpdateDispatcher.enqueue(dnsServers, interfaceChanged, debounceMs = debounceMs)
    }

    /**
     * Gentle screen-wake / Doze-exit recovery: calls `network.reset`, probes up to 3 active proxy
     * nodes, closes pre-sleep stale connections prone to NAT half-open stalls when
     * [staleConnectionBeforeMs] is supplied, and escalates to full `network.update(interfaceChanged = true)`
     * only if `network.reset` fails or all probed nodes fail twice. Cancelled immediately on any
     * real network switch.
     */
    fun triggerWakeRecoveryAsync(
        dnsServers: List<String>?,
        staleConnectionBeforeMs: Long? = null,
    ) {
        synchronized(wakeRecoveryLock) {
            wakeRecoveryJob?.cancel()
            wakeRecoveryJob = scope.launch {
                val client = runningRpcOrNull() ?: return@launch
                WakeRecoveryCoordinator.recover(
                    dnsServers = dnsServers,
                    resetNetwork = {
                        client.call("network.reset", JsonObject(emptyMap()), READ_RPC_TIMEOUT_MS)
                    },
                    syncDnsOnly = { dns ->
                        networkUpdateDispatcher.enqueue(dns, interfaceChanged = false)
                    },
                    triggerFullReset = { dns ->
                        networkUpdateDispatcher.enqueue(dns, interfaceChanged = true)
                    },
                    activeRecords = { observability.activeRecords() },
                    probeProxy = { proxyName ->
                        val params = buildJsonObject {
                            put("proxy", proxyName)
                            put("url", WakeRecoveryCoordinator.PROBE_URL)
                            put("timeout", WakeRecoveryCoordinator.PROBE_TIMEOUT_MS)
                        }
                        val reply = client.call(
                            "delay.test",
                            params,
                            timeoutMs = WakeRecoveryCoordinator.PROBE_TIMEOUT_MS + 2_000L,
                        ).jsonObject
                        val delayVal = reply["value"]?.jsonPrimitive?.intOrNull ?: -2
                        delayVal > 0
                    },
                    closeConnectionsBatch = { batch ->
                        client.call(
                            "connection.close",
                            buildJsonObject {
                                put("ids", buildJsonArray { batch.forEach { add(JsonPrimitive(it)) } })
                            },
                            READ_RPC_TIMEOUT_MS,
                        )
                    },
                    onWarning = { msg, err ->
                        Log.w(TAG, "$msg: ${err.javaClass.simpleName}")
                    },
                    staleConnectionBeforeMs = staleConnectionBeforeMs,
                )
            }
        }
    }

    private fun cancelWakeRecovery() {
        synchronized(wakeRecoveryLock) {
            wakeRecoveryJob?.cancel()
            wakeRecoveryJob = null
        }
    }

    private suspend fun sendNetworkUpdate(dnsServers: List<String>?, interfaceChanged: Boolean) {
        val client = runningRpcOrNull() ?: return
        runCatching {
            val params = buildJsonObject {
                if (!dnsServers.isNullOrEmpty()) {
                    put("dnsServers", buildJsonArray { dnsServers.forEach { add(JsonPrimitive(it)) } })
                }
                put("interfaceChanged", interfaceChanged)
            }
            client.call("network.update", params)
        }.onFailure { Log.w(TAG, "network.update warning: ${it.message}") }
    }

    fun setUiVisible(visible: Boolean) {
        if (!watchCoordinator.setUiVisible(visible)) return
        io.concordsurge.core.controller.ControllerRuntime.onUiVisibilityChanged(visible)
    }

    internal fun isUiVisibleNow(): Boolean = watchCoordinator.isUiVisibleNow()

    internal fun coreStateLabel(): String = when {
        configRunning -> "configured"
        initialized -> "initialized"
        startedCore.get() -> "started"
        else -> "stopped"
    }

    /** Direct typed RPC call for the in-process HTTP/MCP controller. */
    internal suspend fun callCoreRpc(
        method: String,
        params: JsonElement? = null,
        timeoutMs: Long = 15_000L,
        requireConfig: Boolean = true,
    ): JsonElement {
        val client = if (requireConfig) {
            readyClient(requireConfig = true)
        } else {
            ensureRpcInitialized()
        }
        return client.call(method, params, timeoutMs)
    }

    internal fun persistActiveSelection(groupName: String, proxyName: String) {
        proxyWatchCache.updateGroupSelection(groupName, proxyName)
        val activeId = requireProfileStore().activeProfile().id
        requireProfileStore().saveSelection(activeId, groupName, proxyName)
    }

    /** Validates arbitrary YAML text via `config.validate` without saving or applying it. */
    internal suspend fun validateConfigText(content: String): JsonObject {
        val client = ensureRpcInitialized()
        val tmpFile = File.createTempFile("validate-ctrl-", ".yaml", tmpDir())
        return try {
            tmpFile.writeText(content)
            client.call(
                "config.validate",
                buildJsonObject { put("profile", buildJsonObject { put("path", tmpFile.absolutePath) }) },
            ).jsonObject
        } finally {
            runCatching { tmpFile.delete() }
        }
    }

    /** Re-applies the active profile without re-downloading it. */
    internal suspend fun reloadActiveProfile(): List<CoreWarning> = lifecycleMutex.withLock {
        val client = ensureReadyLocked(requireConfig = false)
        reapplyActiveLocked(client)
    }

    /** Adds a profile from URL or YAML content, optionally activating it right away. */
    internal suspend fun addProfile(
        label: String?,
        url: String?,
        content: String?,
        activate: Boolean,
    ): Pair<ProfileItem, List<CoreWarning>> {
        val cleanUrl = url?.trim()?.takeIf { it.isNotEmpty() }
        val cleanContent = content?.takeIf { it.isNotBlank() }
        require((cleanUrl != null) != (cleanContent != null)) { "必须且只能提供 url 或 content 其中之一" }
        val downloaded = if (cleanUrl != null) downloadThroughActiveProxy(cleanUrl, userAgent()) else null
        return lifecycleMutex.withLock {
            val client = ensureReadyLocked(requireConfig = false)
            val yaml = if (downloaded != null) {
                resolveSubscriptionYamlLocked(client, downloaded.body)
            } else {
                cleanContent!!
            }
            requireValidLocked(client, yaml)
            val derivedName = label?.trim()?.takeIf { it.isNotEmpty() } ?: if (cleanUrl != null) {
                runCatching { java.net.URL(cleanUrl).host.ifBlank { "订阅配置" } }.getOrDefault("订阅配置")
            } else {
                "导入配置.yaml"
            }
            val warnings = if (activate) {
                applyProfileLocked(client, profileId = null, rawYaml = yaml, profileName = derivedName)
            } else {
                emptyList()
            }
            val created = requireProfileStore().createProfile(
                name = derivedName,
                yamlContent = yaml,
                sourceUrl = cleanUrl,
                activate = activate,
                subscription = downloaded?.usage,
                updateIntervalHours = downloaded?.updateIntervalHours,
                webPageUrl = downloaded?.webPageUrl,
            )
            if (cleanUrl != null) {
                runCatching { requireSubscriptionBaseStore().saveBase(created.id, yaml) }
                    .onFailure { Log.w(TAG, "save initial remote base warning: ${it.javaClass.simpleName}") }
            }
            inspectProfileLocked(client, created.id, yaml)
            created to warnings
        }
    }

    private fun syncWatchesAsync(releaseMemory: Boolean = false) {
        scope.launch {
            val client = rpcGate.initializedOrNull() ?: return@launch
            runCatching { syncWatches(client) }
                .onFailure { Log.w(TAG, "Updating subscriptions failed: ${it.message}") }
            // Visibility may have changed again while this waited for the lock.
            if (releaseMemory && !watchCoordinator.isUiVisibleNow() && client.isOpen()) {
                runCatching { client.call("core.releaseMemory") }
            }
        }
    }

    private suspend fun resetStreams(): Unit = watchMutex.withLock {
        watchCoordinator.resetSession()
        // --- Package C ---
        eventsCoordinator.resetSession()
        // --- Package D ---
        coreWatches.clearAll()
        runCatching { proxyStream?.cancel() }
        proxyStream = null
        proxyWatchCache.clear()
    }

    /** Brings every subscription in line with the current state, whatever order changes came in. */
    private suspend fun syncWatches(client: JsonRpcClient): Unit = watchMutex.withLock {
        if (!client.isOpen()) return@withLock
        watchCoordinator.syncLocked(client)
        ensureTrafficWatchUnderWatchLock(client)
        ensureLogWatchUnderWatchLock(client)
        ensureMeshWatchUnderWatchLock(client)
        ensureProxyWatchUnderWatchLock(client)
        // --- Package B ---
        syncUsageCollectorState()
        // --- Package C ---
        runCatching { eventsCoordinator.syncLocked(client) }
            .onFailure { Log.w(TAG, "events.watch sync failed: ${it.message}") }
        // --- Package D ---
        coreWatches.ensureEngineWatchIfNeededLocked(client, configRunning, ::publishEngineEvent)
    }

    private suspend fun ensureMeshWatch(client: JsonRpcClient) = watchMutex.withLock {
        ensureMeshWatchUnderWatchLock(client)
    }

    private suspend fun ensureMeshWatchUnderWatchLock(client: JsonRpcClient) {
        coreWatches.ensureMeshWatchLocked(client) { elem ->
            val obj = elem as? JsonObject ?: return@ensureMeshWatchLocked
            val cfg = settings().tailscale
            val effective = YamlTailscaleInjector.effectiveInboundPorts(cfg, ControllerSettings.get(requireContext()))
            publishTailscaleStatus(
                MeshStatusParser.parseStatus(
                    obj = obj,
                    enabled = cfg.enable,
                    effectiveInboundTcpPorts = effective.tcp,
                    effectiveInboundUdpPorts = effective.udp,
                    controllerExposed = effective.controllerExposed,
                    goMemoryBytes = _tailscaleStatus.value.goMemoryBytes,
                ),
            )
        }
    }

    private suspend fun ensureProxyWatchUnderWatchLock(client: JsonRpcClient) {
        val wantProxyWatch = watchCoordinator.isEffectiveForegroundNow() && configRunning
        if (!wantProxyWatch) {
            proxyStream?.cancel()
            proxyStream = null
            proxyWatchCache.clear()
            return
        }
        if (proxyStream?.isActive == true) return
        proxyStream?.cancel()
        proxyStream = null
        proxyStream = client.subscribe(
            method = "proxy.watch",
            params = buildJsonObject { put("maxBatchMs", 250) },
            onSnapshot = { snapshot ->
                if (proxyWatchCache.applySnapshot(snapshot)) {
                    _proxyRevision.update { it + 1L }
                }
            },
            onEvents = { events, _ ->
                var changed = false
                for (event in events) {
                    if (proxyWatchCache.applyDelta(event)) changed = true
                }
                if (changed) _proxyRevision.update { it + 1L }
            },
            onResync = {
                proxyStream = null
                proxyWatchCache.clear()
                syncWatchesAsync()
            },
        )
    }

    suspend fun getMemorySnapshot(): MemorySnapshot {
        val memInfo = Debug.MemoryInfo()
        Debug.getMemoryInfo(memInfo)

        val statsObj = rpcGate.initializedOrNull()?.let { client ->
            runCatching {
                client.call("core.stats", JsonObject(emptyMap()), READ_RPC_TIMEOUT_MS).jsonObject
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
            checkStartupRecoveryHealthy()
            val client = if (method == "mitm.generateCertificate") ensureRpcInitialized() else readyClient()
            val paramsElem = paramsJson?.takeIf { it.isNotBlank() }?.let { json.parseToJsonElement(it) }
            val result = client.call(method, paramsElem)
            if (method == "mitm.generateCertificate") {
                mitmTrustTracker.invalidateCache()
                MitmTrustChecker.clearCache()
            }
            RpcCallResult(ok = true, resultJson = result.toString())
        } catch (e: RpcException) {
            RpcCallResult(ok = false, errorKind = e.kind, errorMessage = e.message)
        } catch (t: Throwable) {
            RpcCallResult(ok = false, errorKind = "internal", errorMessage = t.message ?: "RPC failed")
        }
    }

    // ---- Internal Locked Helpers ----

    private suspend fun validateAndApplyNodeUpdateLocked(
        active: ProfileItem,
        updatedYaml: String,
        proxiesToValidate: List<LinkedHashMap<String, Any?>>,
        successMessage: String,
    ): OperationResult {
        val client = ensureReadyLocked()
        val proxyIssues = validateProxiesLocked(client, proxiesToValidate)
        if (proxyIssues.isNotEmpty()) {
            return OperationResult(
                ok = false,
                message = "节点参数校验失败：\n${proxyIssues.take(5).joinToString("\n")}",
            )
        }
        return validateAndApplyConfigLocked(active, updatedYaml, successMessage)
    }

    private suspend fun validateAndApplyConfigLocked(
        active: ProfileItem,
        updatedYaml: String,
        successMessage: String,
        source: ProfileHistorySource = ProfileHistorySource.MANUAL,
    ): OperationResult {
        val warnings = commitProfileLocked(active, updatedYaml, source = source)
        return OperationResult(ok = true, message = successMessage, warnings = warnings)
    }

    /**
     * Validates [yaml], runs it when [profile] is the active one, and only then writes it to disk:
     * a rejected edit never replaces the last working profile. Archives the overwritten snapshot
     * into [ProfileHistoryStore] under [source].
     */
    private suspend fun commitProfileLocked(
        profile: ProfileItem,
        yaml: String,
        newName: String = profile.name,
        subscription: SubscriptionUsage? = null,
        source: ProfileHistorySource = ProfileHistorySource.MANUAL,
        updateIntervalHours: Int? = null,
        webPageUrl: String? = null,
    ): List<CoreWarning> {
        val client = ensureReadyLocked()
        val warnings = profileHistoryCoordinator().commit(
            profile = profile,
            yaml = yaml,
            newName = newName,
            subscription = subscription,
            source = source,
            validate = { candidate -> requireValidLocked(client, candidate) },
            applyIfActive = { target, candidate, name -> applyProfileLocked(client, target.id, candidate, name) },
        )
        if (updateIntervalHours != null || !webPageUrl.isNullOrBlank()) {
            requireProfileStore().updateSubscriptionMetadata(
                profileId = profile.id,
                subscription = subscription,
                updateIntervalHours = updateIntervalHours,
                webPageUrl = webPageUrl,
            )
        }
        inspectProfileLocked(client, profile.id, yaml)
        return warnings
    }

    private suspend fun createAndActivateLocked(
        name: String,
        yaml: String,
        sourceUrl: String?,
        subscription: SubscriptionUsage? = null,
        updateIntervalHours: Int? = null,
        webPageUrl: String? = null,
    ): Pair<ProfileItem, List<CoreWarning>> {
        val client = ensureReadyLocked()
        requireValidLocked(client, yaml)
        val warnings = applyProfileLocked(client, profileId = null, rawYaml = yaml, profileName = name)
        val created = requireProfileStore().createProfile(
            name = name,
            yamlContent = yaml,
            sourceUrl = sourceUrl,
            activate = true,
            subscription = subscription,
            updateIntervalHours = updateIntervalHours,
            webPageUrl = webPageUrl,
        )
        inspectProfileLocked(client, created.id, yaml)
        return created to warnings
    }

    private suspend fun requireValidLocked(client: JsonRpcClient, yaml: String) {
        val issues = validateConfigYamlLocked(client, yaml)
        require(issues.isEmpty()) { "配置校验失败：\n${issues.take(5).joinToString("\n")}" }
    }

    private suspend fun validateProxiesLocked(
        client: JsonRpcClient,
        proxies: List<LinkedHashMap<String, Any?>>,
    ): List<String> {
        val params = buildJsonObject {
            put("proxies", buildJsonArray {
                proxies.forEach { add(LosslessYamlNodeEditor.toJsonElement(it)) }
            })
        }
        return runCatching {
            val reply = client.call("validate.proxies", params).jsonObject
            ProxyRpcParser.parseValidationIssues(reply, indexed = true)
        }.getOrElse { err ->
            listOf(err.message ?: "validate.proxies 调用失败")
        }
    }

    private suspend fun validateConfigYamlLocked(
        client: JsonRpcClient,
        yamlContent: String,
    ): List<String> {
        val tmpFile = File(tmpDir(), "validate.yaml")
        tmpFile.writeText(guardedYaml(yamlContent))
        val params = buildJsonObject {
            put("profile", buildJsonObject { put("path", tmpFile.absolutePath) })
        }
        return runCatching {
            val reply = client.call("config.validate", params).jsonObject
            ProxyRpcParser.parseValidationIssues(reply, indexed = false)
        }.getOrElse { err ->
            listOf(err.message ?: "config.validate 调用失败")
        }
    }

    private suspend fun resolveSubscriptionYamlLocked(
        client: JsonRpcClient,
        rawContent: String,
    ): String {
        if (SubscriptionFetcher.looksLikeFullClashYaml(rawContent)) {
            return rawContent
        }
        val tmpFile = File(tmpDir(), "subscription.raw.txt")
        tmpFile.writeText(rawContent)
        val params = buildJsonObject {
            put("profile", buildJsonObject { put("path", tmpFile.absolutePath) })
        }
        val reply = client.call("convert.subscription", params).jsonObject
        val proxiesArr = reply["proxies"] as? JsonArray
            ?: throw IllegalStateException("订阅转换未返回节点列表")
        val proxyMaps = proxiesArr.mapNotNull { elem ->
            @Suppress("UNCHECKED_CAST")
            LosslessYamlNodeEditor.fromJsonElement(elem) as? LinkedHashMap<String, Any?>
        }
        require(proxyMaps.isNotEmpty()) { "订阅中未解析到任何有效节点" }
        return LosslessYamlNodeEditor.buildProfileFromConvertedProxies(proxyMaps)
    }

    private suspend fun inspectProfileLocked(
        client: JsonRpcClient,
        profileId: String,
        yamlContent: String,
    ) {
        val tmpFile = File(tmpDir(), "inspect.yaml")
        tmpFile.writeText(yamlContent)
        runCatching {
            val reply = client.call(
                "profile.inspect",
                buildJsonObject {
                    put("profile", buildJsonObject { put("path", tmpFile.absolutePath) })
                },
            ).jsonObject
            val proxies = reply["proxies"]?.jsonPrimitive?.intOrNull
                ?: reply["proxies"]?.jsonPrimitive?.longOrNull?.toInt()
                ?: 0
            val groups = reply["proxyGroups"]?.jsonPrimitive?.intOrNull
                ?: reply["proxyGroups"]?.jsonPrimitive?.longOrNull?.toInt()
                ?: 0
            val rules = reply["rules"]?.jsonPrimitive?.intOrNull
                ?: reply["rules"]?.jsonPrimitive?.longOrNull?.toInt()
                ?: 0
            requireProfileStore().updateInspectCounts(profileId, proxies, groups, rules)
        }.onFailure { Log.w(TAG, "profile.inspect warning: ${it.message}") }
    }

    /**
     * Downloads a remote subscription or MITM module URL, routing through Concord's local loopback
     * proxy whenever the VPN or local proxy engine is running (because Android excludes this app
     * from its own VPN TUN). Automatically falls back to a direct connection on transport error.
     */
    private fun downloadThroughActiveProxy(
        url: String,
        userAgent: String,
        isModule: Boolean = false,
    ): SubscriptionFetcher.Download {
        val proxies = activeDownloadProxies()
        return try {
            SubscriptionFetcher.download(url, userAgent, proxies)
        } catch (err: IOException) {
            if (isModule && proxies.isEmpty()) {
                val detail = err.message?.takeIf { it.isNotBlank() } ?: err.javaClass.simpleName
                throw IOException("模块下载失败（$detail），若链接位于 GitHub 或海外服务器请先开启 VPN 后重试", err)
            }
            throw err
        }
    }

    private fun activeDownloadProxies(): List<Proxy> {
        val st = _status.value
        val running = st.engine.state == "running" ||
            st.state == VpnRunState.RUNNING ||
            st.localProxy == VpnRunState.RUNNING
        if (!running) return emptyList()
        val out = mutableListOf<Proxy>()
        val internalPort = internalHttpPort
        if (internalPort in 1..65535 && !internalHttpFaulted) {
            out += Proxy(Proxy.Type.HTTP, InetSocketAddress("127.0.0.1", internalPort))
        }
        st.engine.listeners
            .sortedBy {
                when (it.service.lowercase()) {
                    "mixed" -> 0
                    "http" -> 1
                    "socks" -> 2
                    else -> 3
                }
            }
            .mapNotNull(EngineParser::localProxyFromListener)
            .forEach { proxy -> if (proxy !in out) out += proxy }
        return out
    }

    private fun ensureInternalHttpPort(): Int {
        if (internalHttpPort !in 1..65535 || internalHttpFaulted) {
            internalHttpPort = YamlInternalProxyInjector.pickFreeLoopbackPort()
            internalHttpFaulted = false
        }
        return internalHttpPort
    }

    /** A text this app cannot read goes to the core as it is: whether it loads is for the core to say. */
    private fun guardedYaml(
        yaml: String,
        includeTailscale: Boolean = false,
        includeInternalProxy: Boolean = false,
        parsedRoot: Map<*, *>? = null,
        settingsSnapshot: CoreSettings = settings(),
    ): String = applyRuntimeGuards(
        yaml = yaml,
        settings = settingsSnapshot,
        includeTailscale = includeTailscale,
        includeInternalProxy = includeInternalProxy,
        internalProxyPort = if (includeInternalProxy) ensureInternalHttpPort() else null,
        parsedRoot = parsedRoot,
    )

    internal fun buildGuardedYaml(
        yaml: String,
        memoryBudget: MemoryBudget,
        tailscale: TailscaleConfig? = null,
        internalHttpPort: Int = 0,
        parsedRoot: Map<String, Any?>? = null,
    ): String = try {
        val memGuarded = YamlMemoryGuard.applyConservativeMitmLimits(yaml, YamlMemoryGuard.limitsFor(memoryBudget))
        val withTs = if (tailscale != null && tailscale.enable) {
            YamlTailscaleInjector.applyOverlay(memGuarded, tailscale, parsedRoot = parsedRoot)
        } else {
            memGuarded
        }
        if (internalHttpPort in 1..65535) {
            YamlInternalProxyInjector.applyOverlay(withTs, internalHttpPort, parsedRoot = parsedRoot)
        } else {
            withTs
        }
    } catch (_: YamlParseException) {
        yaml
    }

    internal fun applyRuntimeGuards(
        yaml: String,
        settings: CoreSettings,
        includeTailscale: Boolean = false,
        includeInternalProxy: Boolean = false,
        internalProxyPort: Int? = null,
        parsedRoot: Map<*, *>? = null,
    ): String = try {
        val root = parsedRoot ?: if (settings.smartUrlTest) {
            LosslessYamlNodeEditor.parseRootMapReadOnly(yaml)
        } else {
            null
        }
        val memGuarded = YamlMemoryGuard.applyConservativeMitmLimits(yaml, YamlMemoryGuard.limitsFor(settings.memoryBudget))
        val withSmart = if (settings.smartUrlTest) {
            SmartGroupRuntimeRewriter.rewriteUrlTestToSmart(memGuarded, parsedRoot = root)
        } else {
            memGuarded
        }
        val withTs = if (includeTailscale) {
            YamlTailscaleInjector.applyOverlay(withSmart, settings.tailscale, parsedRoot = root)
        } else {
            withSmart
        }
        if (includeInternalProxy && internalProxyPort != null) {
            YamlInternalProxyInjector.applyOverlay(withTs, internalProxyPort, parsedRoot = root)
        } else {
            withTs
        }
    } catch (_: YamlParseException) {
        yaml
    }

    private fun runningRpcOrNull(): JsonRpcClient? = rpcGate.runningOrNull()

    private suspend fun ensureRpcInitialized(): JsonRpcClient {
        checkStartupRecoveryHealthy()
        return rpcGate.ensureRpcInitialized { existing ->
        checkStartupRecoveryHealthy()
        if (startedCore.compareAndSet(false, true)) {
            val rc = ConcordNative.start()
            if (rc != 0) {
                startedCore.set(false)
                error("concord_start failed with code $rc")
            }
            val nextInstanceId = UUID.randomUUID().toString()
            coreInstanceId = nextInstanceId
            usageCollector?.onCoreInstanceStarted(nextInstanceId)
        }
        val client = if (existing != null && existing.isOpen()) {
            existing
        } else {
            // Subscriptions and cached MITM patch state die with their session.
            resetStreams()
            mitmTrustTracker.resetSession()
            existing?.close()

            lateinit var created: JsonRpcClient
            created = JsonRpcClient(
                transport = ConcordNative,
                logger = { msg -> Log.w(TAG, msg) },
                onSessionClosed = { onRpcSessionUnexpectedlyClosed(created) },
            )
            try {
                helloInfo = created.openAndHello()
            } catch (t: Throwable) {
                created.close()
                throw t
            }
            MemoryPressureMonitor.onRpcSessionOpened()
            // Before anything else, so that the start itself is on record.
            runCatching { ensureLogWatch(created) }.onFailure { Log.w(TAG, "log.watch failed: ${it.message}") }
            Log.i(TAG, "core.hello succeeded: ${helloInfo?.get("server")}")
            created
        }

        baselineRssBytes = readRssBytes()
        client.call(
            "core.init",
            buildJsonObject {
                put("home", concordHomeDir().absolutePath)
                put("sdkInt", Build.VERSION.SDK_INT)
            },
        )
        Log.i(TAG, "core.init succeeded, baseline RSS ${baselineRssBytes / 1024} KiB")
        client
        }
    }

    private fun onRpcSessionUnexpectedlyClosed(lostClient: JsonRpcClient) {
        if (!rpcGate.clearIfSame(lostClient)) return
        Log.w(TAG, "Concord RPC session closed unexpectedly; scheduling reconnect")
        watchCoordinator.resetSession()
        // --- Package C ---
        eventsCoordinator.resetSession()
        // --- Package D ---
        coreWatches.clearAll()
        runCatching { proxyStream?.cancel() }
        proxyStream = null
        proxyWatchCache.clear()
        mitmTrustTracker.resetSession()
        // Note: ordinary RPC reconnect must NOT reset usageCollector batch deduplication
        // because Concord shares one usage ledger across RPC sessions for the Core instance.
        rpcReconnectCoordinator.onUnexpectedDisconnect()
    }

    internal suspend fun readyClient(requireConfig: Boolean = false): JsonRpcClient {
        checkStartupRecoveryHealthy()
        runningRpcOrNull()?.let { return it }
        return lifecycleMutex.withLock { ensureReadyLocked(requireConfig = requireConfig) }
    }

    /**
     * The single way to a usable client: core started, session open, `core.init` done and, once per
     * process, the active profile applied. A failed first apply is retried only when a caller really
     * needs a running configuration ([requireConfig]); the editing screens have to work without one,
     * since that is where a broken profile gets fixed.
     */
    private suspend fun ensureReadyLocked(requireConfig: Boolean = false): JsonRpcClient {
        checkStartupRecoveryHealthy()
        val client = ensureRpcInitialized()
        if (!configRunning && (requireConfig || !applyAttempted)) {
            applyAttempted = true
            try {
                applyActiveOrLastGoodLocked(client)
            } catch (t: Throwable) {
                if (requireConfig) throw t
                reportError("配置加载失败：${t.message}")
                Log.w(TAG, "Start-up apply failed: ${t.message}")
            }
        }
        // Losing a live view is no reason to refuse the operation; the next call tries again.
        runCatching { syncWatches(client) }
            .onFailure { Log.w(TAG, "Updating subscriptions failed: ${it.message}") }
        return client
    }

    private suspend fun reapplyActiveLocked(client: JsonRpcClient): List<CoreWarning> {
        val store = requireProfileStore()
        val active = store.activeProfile()
        return applyProfileLocked(client, active.id, store.readYaml(active.id), active.name)
    }

    /**
     * Runs the active profile. When it no longer loads (say an edited file or a missing resource),
     * the last good one stays in force, so an always-on VPN still comes up with its rules.
     */
    private suspend fun applyActiveOrLastGoodLocked(client: JsonRpcClient) {
        try {
            reapplyActiveLocked(client)
        } catch (e: RpcException) {
            if (!configRunning) throw e
            publishWarnings(
                listOf(CoreWarning(code = "last_good", message = e.message.orEmpty(), level = WarningLevel.ERROR)) + allWarnings,
            )
        }
    }

    /**
     * Applies a profile and, when Concord rejects it, goes back to the last good one before
     * rethrowing: a failed apply alone would leave the VPN on Concord's empty default.
     */
    private suspend fun applyProfileLocked(
        client: JsonRpcClient,
        profileId: String?,
        rawYaml: String,
        profileName: String,
    ): List<CoreWarning> {
        try {
            val warnings = applyOnceLocked(client, profileId, rawYaml, profileName)
            runCatching { LastGoodProfile(profileId, profileName, rawYaml).save(lastGoodFile()) }
                .onFailure { Log.w(TAG, "Saving the last good profile failed: ${it.message}") }
            return warnings
        } catch (e: RpcException) {
            Log.w(TAG, "config.apply failed: ${e.kind} ${e.message}")
            configRunning = false
            val good = LastGoodProfile.fallbackFor(lastGoodFile(), rawYaml)
            if (good != null) {
                runCatching { applyOnceLocked(client, good.profileId, good.yaml, good.name) }
                    .onSuccess { Log.i(TAG, "Went back to the last good profile") }
                    .onFailure { Log.w(TAG, "The last good profile failed too: ${it.message}") }
            }
            throw e
        }
    }

    private suspend fun readGeneral(client: JsonRpcClient): JsonObject? = try {
        client.call("config.general").jsonObject
    } catch (_: RpcException) {
        null
    }

    private fun publishWarnings(warnings: List<CoreWarning>) {
        allWarnings = warnings
        // A profile with thousands of outdated keys must not blow up every status broadcast.
        _status.update { it.copy(warnings = warnings.take(MAX_WARNINGS), warningTotal = warnings.size) }
    }

    private fun publishEngineEvent(event: JsonElement?) {
        val status = event as? JsonObject ?: return
        val engine: EngineInfo = EngineParser.parseEngine(status, configuredListeners)
        val faulted = EngineParser.isInternalListenerFaulted(status)
        internalHttpFaulted = faulted
        val liveHttpPort = if (engine.state == "running") {
            internalHttpPort.takeIf { it in 1..65535 && !faulted }
                ?: engine.listeners
                    .firstOrNull { it.service.equals("mixed", true) || it.service.equals("http", true) }
                    ?.let(EngineParser::localProxyFromListener)
                    ?.let { (it.address() as? InetSocketAddress)?.port }
                ?: 0
        } else {
            0
        }
        _status.update { it.copy(engine = engine, internalProxyPort = liveHttpPort) }
    }

    /** Subscribing answers with the current state, so this also returns only once it is known. */
    private suspend fun refreshEngine(client: JsonRpcClient) = watchMutex.withLock {
        coreWatches.refreshEngineLocked(client, ::publishEngineEvent)
    }

    private fun readRssBytes(): Long = runCatching {
        val pages = File("/proc/self/statm").readText().split(' ')[1].toLong()
        pages * Os.sysconf(OsConstants._SC_PAGESIZE)
    }.getOrDefault(0L)

    private suspend fun applyOnceLocked(
        client: JsonRpcClient,
        profileId: String?,
        rawYaml: String,
        profileName: String,
    ): List<CoreWarning> {
        val settings = settings()
        val parsedRoot = runCatching { LosslessYamlNodeEditor.parseRootMapReadOnly(rawYaml) }.getOrNull()
        val rawSha256 = sha256Hex(rawYaml.toByteArray(Charsets.UTF_8))
        val metadata = if (parsedRoot != null) {
            ProfileMetadataCache.fromRoot(parsedRoot, rawSha256).also(profileMetadataCache::put)
        } else {
            profileMetadataCache.parseAndCache(rawYaml, rawSha256)
        }

        val effectiveFile = effectiveProfileFile()
        val effectiveYaml = if (parsedRoot != null) {
            guardedYaml(
                yaml = rawYaml,
                includeTailscale = true,
                includeInternalProxy = true,
                parsedRoot = parsedRoot,
                settingsSnapshot = settings,
            )
        } else {
            // Unreadable by this app: forward verbatim so Concord reports the exact error.
            rawYaml
        }
        val bytes = effectiveYaml.toByteArray(Charsets.UTF_8)
        effectiveFile.writeBytes(bytes)
        val sha256 = sha256Hex(bytes)

        val mitmCfg = metadata.mitmConfig
        val needsTlsTrustProbe = mitmCfg.enable && mitmCfg.decryptTls
        val trust = if (needsTlsTrustProbe) {
            MitmTrustChecker.probe(client, forceRefresh = false).also {
                mitmTrustTracker.recordAppliedTrust(it, appliedToCore = false)
            }
        } else {
            null
        }
        val savedSelections = profileId?.let(requireProfileStore()::getSelections).orEmpty()
        val effectiveInbound = YamlTailscaleInjector.effectiveInboundPorts(
            tailscale = settings.tailscale,
            controller = ControllerSettings.get(requireContext()),
        )

        val currentStatus = _status.value
        val applyParams = buildJsonObject {
            put("source", buildJsonObject {
                put("whole", buildJsonObject {
                    put("path", effectiveFile.absolutePath)
                    put("sha256", sha256)
                    if (savedSelections.isNotEmpty()) {
                        put("selection", buildJsonObject {
                            savedSelections.forEach { (group, proxy) -> put(group, proxy) }
                        })
                    }
                    if (effectiveInbound.tcp.isNotEmpty() || effectiveInbound.udp.isNotEmpty()) {
                        put("tailscaleInbound", buildJsonObject {
                            put("tcp", buildJsonArray { effectiveInbound.tcp.forEach { add(JsonPrimitive(it)) } })
                            put("udp", buildJsonArray { effectiveInbound.udp.forEach { add(JsonPrimitive(it)) } })
                        })
                    }
                    put("options", buildJsonObject {
                        mitmOptions().toJson().forEach { (key, value) -> put(key, value) }
                        put("memoryWatchdog", true)
                        put("memoryReportOnly", false)
                        put(
                            "memoryLimit",
                            YamlMemoryGuard.enforcedWatchdogLimitBytes(
                                budget = settings.memoryBudget,
                                baselineRssBytes = baselineRssBytes,
                                tailscaleEnabled = settings.tailscale.enable,
                            ),
                        )
                        put("memorySafetyMargin", YamlMemoryGuard.watchdogMarginBytes(settings.memoryBudget))
                        put("rejectDropPreConnect", settings.rejectDropMode == RejectDropMode.PRE_CONNECT_DROP)
                        put("quicBlock", settings.quicBlockMode.wireValue)
                    })
                })
            })
        }
        val result = client.call("config.apply", applyParams, APPLY_TIMEOUT_MS).jsonObject
        configRunning = true
        if (trust != null) {
            mitmTrustTracker.recordAppliedTrust(trust, appliedToCore = true)
        }
        val warnings = EngineParser.parseWarnings(result["warnings"] as? JsonArray)
        Log.i(TAG, "config.apply succeeded with ${warnings.size} warnings")

        val override = settings.modeOverride?.takeIf { settings.modeOverrideProfileId == profileId }
        val general = readGeneral(client)
        var mode = general?.get("mode")?.jsonPrimitive?.contentOrNull?.let(ProxyMode::fromWire) ?: currentStatus.mode
        if (override != null && override != mode) {
            client.call("config.patch", buildJsonObject { put("mode", override.wireValue) })
            mode = override
        }
        val profileIpv6 = general?.get("ipv6")?.jsonPrimitive?.booleanOrNull ?: true
        val ipv6 = settings.ipv6Mode.resolve(profileIpv6)
        if (ipv6 != profileIpv6) client.call("config.patch", buildJsonObject { put("ipv6", ipv6) })

        metadata.processModeOverride?.let { processMode ->
            runCatching { client.call("config.patch", buildJsonObject { put("findProcessMode", processMode) }) }
                .onFailure { Log.w(TAG, "findProcessMode failed: ${it.message}") }
        }
        configuredListeners = EngineParser.configuredListenersFromMetadata(general, metadata)
        publishWarnings(warnings)
        _status.update {
            it.copy(
                profileName = profileName,
                mode = mode,
                mitmTrusted = trust?.trusted ?: it.mitmTrusted,
                ipv6 = ipv6,
                lastError = null,
            )
        }
        runCatching {
            watchMutex.withLock {
                proxyStream?.cancel()
                proxyStream = null
                proxyWatchCache.clear()
                coreWatches.refreshEngineLocked(client, ::publishEngineEvent)
                ensureProxyWatchUnderWatchLock(client)
            }
        }.onFailure { Log.w(TAG, "engine.state/proxy.watch failed: ${it.message}") }
        return warnings.take(MAX_WARNINGS)
    }

    private suspend fun ensureTrafficWatch(client: JsonRpcClient) = watchMutex.withLock {
        ensureTrafficWatchUnderWatchLock(client)
    }

    /** Interval 0 means no subscription: nobody looks at the numbers. */
    private suspend fun ensureTrafficWatchUnderWatchLock(client: JsonRpcClient) {
        val intervalMs = when {
            watchCoordinator.isEffectiveForegroundNow() -> 1000
            _status.value.state == VpnRunState.RUNNING || _status.value.localProxy == VpnRunState.RUNNING -> 2000
            else -> 0
        }
        coreWatches.ensureTrafficWatchLocked(client, intervalMs, ::publishTraffic)
    }

    private suspend fun ensureLogWatch(client: JsonRpcClient) = watchMutex.withLock {
        ensureLogWatchUnderWatchLock(client)
    }

    private suspend fun ensureLogWatchUnderWatchLock(client: JsonRpcClient) {
        val visible = watchCoordinator.isEffectiveForegroundNow()
        val level = when {
            logPageOpen.get() && visible -> "debug"
            visible -> "info"
            else -> "warning"
        }
        coreWatches.ensureLogWatchLocked(client, level) { events, dropped -> logs.append(events, dropped) }
    }

    internal fun applyConnectionEventBatch(
        store: ObservabilityStore,
        events: List<JsonElement>,
        onCountsUpdated: (ObservabilityStore.Counts) -> Unit,
    ): Boolean {
        if (events.isEmpty()) return false
        val updated = store.applyConnectionDeltasIfChanged(events) ?: return false
        onCountsUpdated(updated)
        return true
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
    }

    internal fun sha256Hex(bytes: ByteArray): String {
        val digest = MessageDigest.getInstance("SHA-256").digest(bytes)
        val out = CharArray(digest.size * 2)
        for (i in digest.indices) {
            val v = digest[i].toInt() and 0xFF
            out[i * 2] = HEX_CHARS[v ushr 4]
            out[i * 2 + 1] = HEX_CHARS[v and 0x0F]
        }
        return String(out)
    }

    /**
     * Binds consent digest to module identity, raw module text, and effective module arguments
     * so editing module arguments invalidates any prior high-privilege approval.
     */
    private fun buildModuleConsentDigest(
        moduleName: String,
        rawText: String,
        arguments: Map<String, String>,
    ): String {
        val material = buildString(rawText.length + 128) {
            append("name=").append(moduleName).append('\u0000')
            arguments.entries.sortedBy { it.key }.forEach { (k, v) ->
                append(k).append('=').append(v).append('\u0000')
            }
            append('\u0000').append(rawText)
        }
        return sha256Hex(material.toByteArray(Charsets.UTF_8))
    }

    // --- Package B ---
    private fun requireUsageDatabase(): UsageDatabase {
        usageDatabase?.let { return it }
        return synchronized(this) {
            usageDatabase ?: UsageDatabase(requireContext()).also { usageDatabase = it }
        }
    }

    private fun requireUsageCollector(): UsageCollector {
        usageCollector?.let { return it }
        return synchronized(this) {
            usageCollector ?: UsageCollector(
                takeBatch = {
                    val client = runningRpcOrNull() ?: return@UsageCollector null
                    UsageBatchParser.parse(client.call("usage.take"))
                },
                ackBatch = { id ->
                    val client = runningRpcOrNull()
                        ?: throw IllegalStateException("Core RPC not running during usage.ack")
                    client.call("usage.ack", buildJsonObject { put("id", id) })
                },
                store = requireUsageDatabase(),
                stopUsageRecording = {
                    val client = rpcGate.initializedOrNull()
                    io.concordsurge.core.observability.stopUsageRecordingForCoreBoundary(
                        rpcAvailable = client != null,
                        nativeCoreInitialized = startedCore.get(),
                        vpnOrProxyRunning = _status.value.state == VpnRunState.RUNNING ||
                            _status.value.localProxy == VpnRunState.RUNNING,
                        callUsageStop = { client!!.call("usage.stop") },
                    )
                },
                isRecordingActive = {
                    _status.value.state == VpnRunState.RUNNING ||
                        _status.value.localProxy == VpnRunState.RUNNING
                },
                retryScope = scope,
                onWarning = { msg -> Log.w(TAG, msg) },
                initialCoreInstanceId = coreInstanceId,
            ).also { usageCollector = it }
        }
    }

    private fun syncUsageCollectorState() {
        if (appContext == null) return
        val active = _status.value.state == VpnRunState.RUNNING ||
            _status.value.localProxy == VpnRunState.RUNNING
        val collector = requireUsageCollector()
        if (active) {
            collector.startPeriodic(scope)
            collector.triggerPendingRecordingRestart(scope)
        } else {
            collector.stopPeriodic()
        }
    }

    private suspend fun flushUsageBeforeStop() {
        if (appContext == null) return
        runCatching { requireUsageCollector().flushBeforeStop() }
            .onFailure { Log.w(TAG, "flushUsageBeforeStop failed: ${it.message}") }
    }

    suspend fun queryUsageStats(days: Int): UsageStatsReport {
        val db = requireUsageDatabase()
        if (runningRpcOrNull() != null &&
            (_status.value.state == VpnRunState.RUNNING || _status.value.localProxy == VpnRunState.RUNNING)
        ) {
            runCatching { requireUsageCollector().collectOnce() }
                .onFailure { Log.w(TAG, "On-demand usage.take failed: ${it.message}") }
        }
        return db.queryReport(days = days.coerceIn(1, 90))
    }

    suspend fun clearUsageStats(): OperationResult = try {
        when (requireUsageCollector().clearAllSerialized()) {
            io.concordsurge.core.observability.UsageClearResult.Cleared ->
                OperationResult(ok = true, message = "流量统计已清空")
            is io.concordsurge.core.observability.UsageClearResult.ClearedRestartPending ->
                OperationResult(
                    ok = true,
                    message = "流量统计已清空，计量恢复将在后台自动重试",
                    data = "RESTART_PENDING",
                )
        }
    } catch (err: Throwable) {
        runCatching { Log.w(TAG, "clearUsageStats failed: ${err.message}") }
        OperationResult(
            ok = false,
            message = "清空流量统计失败：${err.message ?: "无法重置核心计量边界"}",
        )
    }

    // --- Package D ---

    fun setSubscriptionAutoUpdate(
        enabled: Boolean,
        mode: SubscriptionAutoUpdateMode,
    ): OperationResult {
        val effectiveEnabled = enabled && mode != SubscriptionAutoUpdateMode.OFF
        val effectiveMode = if (effectiveEnabled) mode else SubscriptionAutoUpdateMode.OFF
        requireSettingsStore().update { current ->
            current.copy(
                subscriptionAutoUpdate = current.subscriptionAutoUpdate.copy(
                    enabled = effectiveEnabled,
                    mode = effectiveMode,
                ),
            )
        }
        val msg = if (effectiveEnabled) {
            "已开启订阅自动更新（${effectiveMode.label}）"
        } else {
            "已关闭订阅自动更新"
        }
        return OperationResult(ok = true, message = msg)
    }

    suspend fun runAutoSubscriptionUpdates(forceAllDue: Boolean = false): OperationResult {
        val cfg = settings().subscriptionAutoUpdate
        if (!forceAllDue && (!cfg.enabled || cfg.mode == SubscriptionAutoUpdateMode.OFF)) {
            return OperationResult(
                ok = true,
                message = "订阅自动更新已关闭",
                data = SubscriptionAutoUpdateWorker.DISABLED_STATUS,
            )
        }
        val nowMs = System.currentTimeMillis()
        val remoteProfiles = requireProfileStore().listProfiles().second
            .filter { !it.sourceUrl.isNullOrBlank() }
        val dueProfiles = if (forceAllDue) {
            remoteProfiles
        } else {
            remoteProfiles.filter { SubscriptionScheduleManager.isProfileDueForUpdate(it, cfg, nowMs) }
        }
        if (dueProfiles.isEmpty()) {
            val summary = if (remoteProfiles.isEmpty()) "无远程订阅" else "暂无到期订阅"
            recordAutoUpdateOutcome(nowMs, summary)
            return OperationResult(ok = true, message = summary)
        }

        var updatedCount = 0
        var skippedConfirmCount = 0
        var failedCount = 0
        for (profile in dueProfiles) {
            // Never overwrite legacy subscriptions without baseline in the background.
            val res = runCatching {
                updateSubscription(
                    profileId = profile.id,
                    source = ProfileHistorySource.SUBSCRIPTION,
                    forceBaselineOverwrite = false,
                    allowPendingStash = false,
                )
            }.getOrElse { err ->
                Log.w(TAG, "Auto subscription update failed for ${profile.name}: ${err.message}")
                OperationResult(ok = false, message = err.message ?: "更新失败")
            }
            when {
                res.ok -> updatedCount++
                res.data == SUBSCRIPTION_NEEDS_CONFIRMATION -> skippedConfirmCount++
                else -> failedCount++
            }
        }

        val summary = buildString {
            val parts = mutableListOf<String>()
            if (updatedCount > 0) parts += "已更新 $updatedCount 个"
            if (skippedConfirmCount > 0) parts += "跳过 $skippedConfirmCount 个需确认"
            if (failedCount > 0) parts += "失败 $failedCount 个"
            append(parts.joinToString(" · ").ifEmpty { "已完成检查" })
        }
        recordAutoUpdateOutcome(nowMs, summary)
        val allFailed = updatedCount == 0 && skippedConfirmCount == 0 && failedCount > 0
        return OperationResult(
            ok = !allFailed,
            message = summary,
            data = if (allFailed) SubscriptionAutoUpdateWorker.RETRYABLE_FAILURE else null,
        )
    }

    private fun recordAutoUpdateOutcome(timestampMs: Long, summary: String) {
        requireSettingsStore().update { current ->
            current.copy(
                subscriptionAutoUpdate = current.subscriptionAutoUpdate.copy(
                    lastRunAtMs = timestampMs,
                    lastResultSummary = summary,
                ),
            )
        }
    }

    fun getLanProxyConfig(): LanProxyConfig {
        val yaml = runCatching { requireProfileStore().readActiveYaml() }.getOrElse {
            return LanProxyConfig(yamlParseError = it.message ?: "读取配置失败")
        }
        val parsed = YamlLanConfigEditor.read(yaml)
        val lanIps = LanAddressResolver.resolveActiveLanIpv4Addresses()
        val liveListeners = _status.value.engine.listeners
        val liveMixed = liveListeners.firstOrNull { it.service.equals("mixed", true) }
            ?.address?.substringAfterLast(':')?.toIntOrNull()
        val liveHttp = liveListeners.firstOrNull { it.service.equals("http", true) }
            ?.address?.substringAfterLast(':')?.toIntOrNull()
        val liveSocks = liveListeners.firstOrNull { it.service.equals("socks", true) }
            ?.address?.substringAfterLast(':')?.toIntOrNull()
        return parsed.copy(
            lanIps = lanIps,
            mixedPort = liveMixed ?: parsed.mixedPort,
            httpPort = liveHttp ?: parsed.httpPort,
            socksPort = liveSocks ?: parsed.socksPort,
        )
    }

    suspend fun updateLanProxyConfig(
        allowLan: Boolean,
        bindAddress: String,
        username: String,
        password: String,
    ): OperationResult = lifecycleMutex.withLock {
        val active = requireProfileStore().activeProfile()
        val currentYaml = requireProfileStore().readYaml(active.id)
        val cleanBind = bindAddress.trim().ifEmpty { "*" }
        val cleanUser = username.trim()
        val updatedYaml = YamlLanConfigEditor.write(
            yaml = currentYaml,
            allowLan = allowLan,
            bindAddress = cleanBind,
            username = cleanUser,
            password = password,
        )

        val client = ensureReadyLocked(requireConfig = false)
        requireValidLocked(client, updatedYaml)

        if (configRunning) {
            val authList = YamlLanConfigEditor.readAuthenticationEntries(updatedYaml)
            val patch = buildJsonObject {
                put("allowLan", allowLan)
                if (allowLan) put("bindAddress", cleanBind)
                put("authentication", buildJsonArray { authList.forEach { add(JsonPrimitive(it)) } })
            }
            client.call("config.patch", patch)
            val general = readGeneral(client)
            val metadata = profileMetadataCache.parseAndCache(
                updatedYaml,
                sha256Hex(updatedYaml.toByteArray(Charsets.UTF_8)),
            )
            configuredListeners = EngineParser.configuredListenersFromMetadata(general, metadata)
            runCatching { refreshEngine(client) }
        }

        // Persist back to active profile YAML cleanly and archive previous revision.
        requireProfileHistoryStore().recordBeforeOverwrite(
            profileId = active.id,
            previousYaml = currentYaml,
            newYaml = updatedYaml,
            source = ProfileHistorySource.MANUAL,
        )
        requireProfileStore().updateProfileYaml(active.id, updatedYaml)
        val msg = if (allowLan) "已开启局域网代理共享" else "已关闭局域网代理共享"
        OperationResult(ok = true, message = msg)
    }

    suspend fun createBackupToFile(
        destPath: String,
        password: String?,
        includeCaKey: Boolean,
        uiPrefsJson: String?,
    ): BackupCreateResult = lifecycleMutex.withLock {
        checkStartupRecoveryHealthy()
        val ctx = requireContext()
        val destFile = File(destPath)
        val appVersion = runCatching {
            ctx.packageManager.getPackageInfo(ctx.packageName, 0).versionName.orEmpty()
        }.getOrDefault("")
        val outcome = BackupManager.createBackupToFile(
            filesDir = ctx.filesDir,
            destFile = destFile,
            password = password,
            includeCaKey = includeCaKey,
            uiPrefsJson = uiPrefsJson,
            appVersion = appVersion,
        )
        BackupCreateResult(
            ok = true,
            message = if (outcome.encrypted) "已生成加密备份（${outcome.entryCount} 个文件）" else "已生成备份（${outcome.entryCount} 个文件）",
            encrypted = outcome.encrypted,
            includeCaKey = outcome.includeCaKey,
            entryCount = outcome.entryCount,
            archiveBytes = outcome.archiveBytes,
        )
    }

    suspend fun restoreBackupFromFile(
        srcPath: String,
        password: String?,
        restoreCaKey: Boolean = false,
    ): BackupRestoreResult = lifecycleMutex.withLock {
        try {
            checkStartupRecoveryHealthy()
        } catch (blocked: Throwable) {
            return@withLock BackupRestoreResult(
                ok = false,
                message = blocked.message ?: "上次备份恢复异常未解决，已阻止再次恢复",
            )
        }
        val ctx = requireContext()
        val srcFile = File(srcPath)
        if (!srcFile.isFile) {
            return@withLock BackupRestoreResult(ok = false, message = "备份文件不存在")
        }
        val fileLen = srcFile.length()
        if (fileLen <= 0L) {
            return@withLock BackupRestoreResult(ok = false, message = "备份文件为空")
        }
        if (fileLen > BackupManager.MAX_ARCHIVE_BYTES) {
            return@withLock BackupRestoreResult(
                ok = false,
                message = "备份文件超过上限（${BackupManager.MAX_ARCHIVE_BYTES / (1024 * 1024)} MiB）",
            )
        }
        if (BackupManager.isEncryptedBackupFile(srcFile) && password.isNullOrEmpty()) {
            return@withLock BackupRestoreResult(
                ok = false,
                message = "该备份已加密，请输入解密密码",
                needsPassword = true,
            )
        }
        val pending = try {
            BackupManager.beginRestoreFromFile(
                filesDir = ctx.filesDir,
                archiveFile = srcFile,
                password = password,
                restoreCaKey = restoreCaKey,
                createRollbackSnapshot = true,
            )
        } catch (err: Throwable) {
            return@withLock handleBeginRestoreFailure(err)
        }

        finalizePendingRestoreLocked(
            pending = pending,
            reloadAndReapply = {
                profileMetadataCache.clear()
                requireProfileStore().reloadFromDisk()
                val restoredSettings = requireSettingsStore().reloadFromDiskStrict()
                observability.setLimits(restoredSettings.maxRequests, restoredSettings.maxDns)
                _status.update {
                    it.copy(
                        profileName = getProfileMeta().name,
                        mitmCapture = restoredSettings.mitmCapture,
                    )
                }
                val client = ensureReadyLocked(requireConfig = false)
                reapplyActiveLocked(client)
            },
            reloadAfterRollback = {
                profileMetadataCache.clear()
                requireProfileStore().reloadFromDisk()
                val prevSettings = requireSettingsStore().reloadFromDisk()
                observability.setLimits(prevSettings.maxRequests, prevSettings.maxDns)
                _status.update {
                    it.copy(
                        profileName = getProfileMeta().name,
                        mitmCapture = prevSettings.mitmCapture,
                    )
                }
                runningRpcOrNull()?.let { liveClient ->
                    reapplyActiveLocked(liveClient)
                }
            },
        )
    }

    /**
     * Completes a staged [BackupManager.PendingRestore] inside `lifecycleMutex`:
     * - Runs [reloadAndReapply] and durably persists `COMMITTED` inside the rollback-protected scope.
     * - If rollback fails, immediately transitions [startupGate] into the blocked state and returns
     *   failure WITHOUT reloading or reapplying potentially mixed-state disk files.
     * - Only post-`COMMITTED` cleanup stays outside rollback.
     */
    internal suspend fun finalizePendingRestoreLocked(
        pending: BackupManager.PendingRestore,
        reloadAndReapply: suspend () -> Unit,
        reloadAfterRollback: suspend () -> Unit,
    ): BackupRestoreResult {
        try {
            reloadAndReapply()
            pending.markCommitted()
        } catch (reloadOrCommitErr: Throwable) {
            if (!pending.isCommitted) {
                val rollbackErr = runCatching { pending.rollback() }.exceptionOrNull()
                if (rollbackErr != null) {
                    val blockReason = "备份回滚失败，已阻止后续配置写入与启动：${rollbackErr.message ?: rollbackErr.javaClass.simpleName}"
                    startupGate?.markBlocked(blockReason)
                    reportError(blockReason)
                    val msg = "恢复后配置重载或提交失败，且回滚出现异常（${rollbackErr.message}），已阻断后续配置修改，请重试恢复。原始错误：${reloadOrCommitErr.message ?: "未知错误"}"
                    return BackupRestoreResult(ok = false, message = msg)
                }
                // Rollback succeeded cleanly: reload stores & live engine back to the pre-restore state.
                runCatching { reloadAfterRollback() }
                val msg = "恢复后配置重载或提交失败，已自动回滚到恢复前状态：${reloadOrCommitErr.message ?: "未知错误"}"
                return BackupRestoreResult(ok = false, message = msg)
            }
            // COMMITTED was already durably persisted; never roll back.
            runCatching { Log.w(TAG, "Non-fatal error after durable COMMITTED: ${reloadOrCommitErr.message}") }
        }

        // Post-COMMITTED cleanup of .old backups/temp CA dir: failure is non-fatal and deferred to next startup.
        runCatching { pending.cleanupAfterCommit() }
            .onFailure { runCatching { Log.w(TAG, "Post-commit backup cleanup deferred to next startup: ${it.message}") } }

        val outcome = pending.outcome
        val msg = buildString {
            append("已恢复 ${outcome.restoredFileCount} 个文件并重新加载配置")
            if (outcome.includedCaKey) append("（含 MITM CA 凭据）")
        }
        return BackupRestoreResult(
            ok = true,
            message = msg,
            restoredFileCount = outcome.restoredFileCount,
            includedCaKey = outcome.includedCaKey,
            uiPrefsJson = outcome.uiPrefsJson,
            rollbackSnapshotPath = outcome.rollbackSnapshotFile?.absolutePath,
        )
    }

    /**
     * Unified error handler for [BackupManager.beginRestoreFromFile]:
     * if apply failed AND its internal rollback also failed ([BackupManager.RestoreRollbackFailedException]),
     * immediately marks [startupGate] blocked so subsequent writes and native RPCs are refused.
     */
    internal fun handleBeginRestoreFailure(err: Throwable): BackupRestoreResult {
        if (err is BackupManager.BackupDecryptionException) {
            return BackupRestoreResult(
                ok = false,
                message = err.message ?: "密码错误或备份文件已损坏",
                needsPassword = true,
            )
        }
        val rbFailure = BackupManager.findRollbackFailure(err)
        if (rbFailure != null) {
            val blockReason = "备份应用与回滚均失败，已阻止后续配置写入与启动：${rbFailure.rollbackCause.message ?: rbFailure.rollbackCause.javaClass.simpleName}"
            startupGate?.markBlocked(blockReason)
            reportError(blockReason)
            return BackupRestoreResult(
                ok = false,
                message = rbFailure.message ?: blockReason,
            )
        }
        return BackupRestoreResult(
            ok = false,
            message = err.message ?: "恢复备份失败",
        )
    }
}

/**
 * Pure-JVM recovery gate covering both cold-start interrupted restore recovery AND runtime
 * rollback failures. While blocked ([isBlocked] == true), store initialization, config/credential
 * reads & writes, native Core initialization, and mutating RPCs are refused until [retryRecovery]
 * or re-attach completes BOTH disk recovery AND in-memory cache reload.
 */
internal class StartupRecoveryGate(
    private val recover: () -> Boolean,
    private val initStores: () -> Unit,
    private val onRecoveredWhenInitialized: (() -> Unit)? = null,
) {
    private val recoveringOnCurrentThread = ThreadLocal<Boolean>()

    @Volatile
    var restoreRecoveryError: String? = null
        private set

    @Volatile
    var initialized: Boolean = false
        private set

    val isBlocked: Boolean
        get() = restoreRecoveryError != null

    @Synchronized
    fun markBlocked(error: Throwable) {
        val msg = error.message?.takeIf { it.isNotBlank() } ?: error.javaClass.simpleName
        restoreRecoveryError = msg
    }

    @Synchronized
    fun markBlocked(message: String) {
        restoreRecoveryError = message.ifBlank { "备份恢复异常" }
    }

    @Synchronized
    fun ensureInitialized(): Result<Unit> {
        if (initialized && !isBlocked) return Result.success(Unit)
        return runRecoveryAndInit(onRecoveredOverride = null)
    }

    @Synchronized
    fun retryRecovery(onRecoveredWhenAlreadyInitialized: (() -> Unit)? = null): Result<Unit> {
        if (initialized && !isBlocked) return Result.success(Unit)
        return runRecoveryAndInit(onRecoveredOverride = onRecoveredWhenAlreadyInitialized)
    }

    fun checkHealthy() {
        if (recoveringOnCurrentThread.get() == true) return
        val err = restoreRecoveryError
        if (err != null) {
            throw IllegalStateException("上次备份恢复异常未解决，已阻止读写配置与启动核心：$err")
        }
    }

    private fun runRecoveryAndInit(onRecoveredOverride: (() -> Unit)?): Result<Unit> {
        recoveringOnCurrentThread.set(true)
        return try {
            recover()
            if (!initialized) {
                initStores()
                initialized = true
            } else {
                onRecoveredWhenInitialized?.invoke()
                onRecoveredOverride?.invoke()
            }
            // Publish healthy state ONLY after both disk recovery AND cache reload succeed.
            restoreRecoveryError = null
            Result.success(Unit)
        } catch (err: Throwable) {
            restoreRecoveryError = err.message?.takeIf { it.isNotBlank() } ?: err.javaClass.simpleName
            Result.failure(err)
        } finally {
            recoveringOnCurrentThread.remove()
        }
    }
}

internal suspend fun pollTailscaleLoginResult(
    maxAttempts: Int = 15,
    pollDelayMs: Long = 200L,
    sleep: suspend (Long) -> Unit = { delay(it) },
    fetchStatus: suspend () -> TailscaleStatus,
): OperationResult {
    var loginUrl = ""
    for (attempt in 0 until maxAttempts) {
        val st = fetchStatus()
        if (st.loginUrl.isNotBlank()) {
            loginUrl = st.loginUrl
            break
        }
        if (st.loginError.isNotBlank()) {
            return OperationResult(ok = false, message = "获取 Tailscale 登录链接失败：${st.loginError}")
        }
        if (attempt + 1 < maxAttempts) {
            sleep(pollDelayMs)
        }
    }
    return OperationResult(
        ok = true,
        message = if (loginUrl.isNotBlank()) "已获取 Tailscale 登录链接" else "正在获取 Tailscale 登录链接…",
        data = loginUrl.takeIf { it.isNotBlank() },
    )
}
