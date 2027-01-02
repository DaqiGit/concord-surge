package io.concordsurge.core.runtime

import android.content.Context
import android.os.Build
import android.os.Debug
import android.system.Os
import android.system.OsConstants
import android.util.Log
import io.concordsurge.core.config.LastGoodProfile
import io.concordsurge.core.config.LosslessYamlNodeEditor
import io.concordsurge.core.config.ProfileStore
import io.concordsurge.core.config.SubscriptionFetcher
import io.concordsurge.core.config.YamlConfigEditor
import io.concordsurge.core.config.YamlDnsEditor
import io.concordsurge.core.config.YamlInternalProxyInjector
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
import io.concordsurge.core.mitm.MitmModuleIconStore
import io.concordsurge.core.mitm.MitmTrustChecker
import io.concordsurge.core.observability.ObservabilityStore
import io.concordsurge.core.rpc.JsonRpcClient
import io.concordsurge.core.rpc.RpcException
import io.concordsurge.core.rpc.StreamHandle
import io.concordsurge.core.service.ConcordVpnService
import io.concordsurge.core.settings.SettingsStore
import io.concordsurge.shared.model.CoreSettings
import io.concordsurge.shared.model.CoreStatus
import io.concordsurge.shared.model.CoreWarning
import io.concordsurge.shared.model.DecodeLinksResult
import io.concordsurge.shared.model.DnsConfigState
import io.concordsurge.shared.model.DnsMode
import io.concordsurge.shared.model.EngineInfo
import io.concordsurge.shared.model.EngineListener
import io.concordsurge.shared.model.Ipv6Mode
import io.concordsurge.shared.model.MemoryBudget
import io.concordsurge.shared.model.MemorySnapshot
import io.concordsurge.shared.model.MitmConfigState
import io.concordsurge.shared.model.MitmModuleHeaderMeta
import io.concordsurge.shared.model.MitmModuleHeaderParser
import io.concordsurge.shared.model.MitmModuleItem
import io.concordsurge.shared.model.MitmModulesOverview
import io.concordsurge.shared.model.MitmTrustStatus
import io.concordsurge.shared.model.NO_LOCAL_PORT
import io.concordsurge.shared.model.NodeEditData
import io.concordsurge.shared.model.NodeReferences
import io.concordsurge.shared.model.OperationResult
import io.concordsurge.shared.model.PerAppConfig
import io.concordsurge.shared.model.PerAppMode
import io.concordsurge.shared.model.PolicyStatsSnapshot
import io.concordsurge.shared.model.ProfileItem
import io.concordsurge.shared.model.ProfileListResult
import io.concordsurge.shared.model.ProfileMeta
import io.concordsurge.shared.model.ProviderListResult
import io.concordsurge.shared.model.ProviderType
import io.concordsurge.shared.model.ProxyGroupDraft
import io.concordsurge.shared.model.ProxyGroupEditData
import io.concordsurge.shared.model.ProxyMode
import io.concordsurge.shared.model.ProxyOverview
import io.concordsurge.shared.model.RpcCallResult
import io.concordsurge.shared.model.RulesOverview
import io.concordsurge.shared.model.SettingsState
import io.concordsurge.shared.model.SubscriptionUsage
import io.concordsurge.shared.model.TailscaleConfig
import io.concordsurge.shared.model.TailscaleOverview
import io.concordsurge.shared.model.TailscalePingResult
import io.concordsurge.shared.model.TailscaleStatus
import io.concordsurge.shared.model.ThemeMode
import io.concordsurge.shared.model.ThemePalette
import io.concordsurge.shared.model.TrafficSnapshot
import io.concordsurge.shared.model.VpnRunState
import io.concordsurge.shared.model.WarningLevel
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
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

    private const val PROVIDER_TIMEOUT_MS = 60_000L

    /** How long Android may take to deliver a requested start to the VPN service. */
    private const val SERVICE_START_TIMEOUT_MS = 15_000L

    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
    private val watchMutex = Mutex()
    private val json = Json { ignoreUnknownKeys = true }

    private val lifecycle = CoreLifecycleCoordinator(
        transport = ConcordNative,
        homeDirProvider = { concordHomeDir().absolutePath },
        sdkIntProvider = { Build.VERSION.SDK_INT },
        readBaselineRssBytes = ::readRssBytes,
        logger = { msg -> Log.w(TAG, msg) },
        onRpcSessionReset = { resetStreams() },
        onRpcSessionOpened = { client ->
            MemoryPressureMonitor.onRpcSessionOpened()
            // Before anything else, so that the start itself is on record.
            runCatching { ensureLogWatch(client) }.onFailure { Log.w(TAG, "log.watch failed: ${it.message}") }
        },
    )

    private val applyMutex: Mutex
        get() = lifecycle.applyMutex

    @Volatile
    private var internalHttpPort: Int = 0

    @Volatile
    private var internalHttpFaulted: Boolean = false

    private val uiVisible = AtomicBoolean(false)

    @Volatile
    private var appContext: Context? = null

    @Volatile
    private var profileStore: ProfileStore? = null

    @Volatile
    private var connectionStream: StreamHandle? = null

    @Volatile
    private var connectionCountersEnabled: Boolean = false

    @Volatile
    private var connectionBatchMs: Int = 0

    @Volatile
    private var dnsStream: StreamHandle? = null

    @Volatile
    private var dnsBatchMs: Int = 0

    @Volatile
    private var trafficStream: StreamHandle? = null
    private var trafficIntervalMs = 0

    @Volatile
    private var logStream: StreamHandle? = null

    private var logLevel = ""
    private var logBatchMs = 0

    @Volatile
    private var engineStream: StreamHandle? = null

    @Volatile
    private var meshStream: StreamHandle? = null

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
    private var settingsStore: SettingsStore? = null

    private val delayRuns = ConcurrentHashMap<String, StreamHandle>()

    val observability = ObservabilityStore()
    val logs = LogBuffer()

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

    fun attachContext(context: Context) {
        if (appContext == null) {
            val app = context.applicationContext
            appContext = app
            requireProfileStore()
            val settings = settings()
            observability.setLimits(settings.maxRequests, settings.maxDns)
            _status.update { it.copy(profileName = getProfileMeta().name, mitmCapture = settings.mitmCapture) }
            MemoryPressureMonitor.start(app, scope)
            io.concordsurge.core.controller.ControllerRuntime.attach(app)
        }
    }

    private fun requireContext(): Context =
        checkNotNull(appContext) { "CoreRuntime.attachContext must be called first" }

    private fun concordHomeDir(): File = File(requireContext().filesDir, "concord").apply { mkdirs() }

    private fun mitmDir(): File = File(concordHomeDir(), "mitm").apply { mkdirs() }

    private fun mitmModulesDir(): File = File(mitmDir(), "modules").apply { mkdirs() }

    private fun mitmIconsDir(): File = MitmModuleIconStore.iconsDirIn(requireContext().filesDir)

    private fun profilesDir(): File = File(concordHomeDir(), "profiles").apply { mkdirs() }

    private fun tmpDir(): File = File(concordHomeDir(), "tmp").apply { mkdirs() }

    private fun effectiveProfileFile(): File = File(profilesDir(), "active.effective.yaml")

    private fun lastGoodFile(): File = File(profilesDir(), "last_good.json")

    private fun requireProfileStore(): ProfileStore {
        val existing = profileStore
        if (existing != null) return existing
        return synchronized(this) {
            profileStore ?: ProfileStore(profilesDir()).also { profileStore = it }
        }
    }

    private fun requireSettingsStore(): SettingsStore =
        settingsStore ?: synchronized(this) {
            settingsStore ?: SettingsStore(SettingsStore.fileIn(requireContext().filesDir)).also { settingsStore = it }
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

    fun getMitmConfig(): MitmConfigState {
        val yaml = readActiveProfileYaml()
        val root = try {
            LosslessYamlNodeEditor.parseRootMapReadOnly(yaml)
        } catch (e: YamlParseException) {
            return MitmConfigState(yamlParseError = e.message)
        }
        return readMitmConfigFromRoot(root)
    }

    internal fun readMitmConfigFromRoot(root: Map<String, Any?>): MitmConfigState {
        val mitm = root["mitm"] as? Map<*, *> ?: return MitmConfigState()
        val hostnames = (mitm["hostname"] as? List<*>)
            ?.mapNotNull { it?.toString()?.trim()?.takeIf(String::isNotEmpty) }
            .orEmpty()
        return MitmConfigState(
            enable = mitm["enable"]?.toString().equals("true", ignoreCase = true),
            decryptTls = mitm["decrypt-tls"]?.toString().equals("true", ignoreCase = true),
            caFingerprint = mitm["ca-fingerprint"]?.toString()?.trim().orEmpty(),
            hostnames = hostnames,
        )
    }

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
    suspend fun ensureConfigRunning(): CoreStatus = applyMutex.withLock {
        ensureReadyLocked(requireConfig = true)
        statusSnapshot()
    }

    suspend fun saveAndApplyProfile(name: String, yamlContent: String): CoreStatus =
        applyMutex.withLock {
            val active = requireProfileStore().activeProfile()
            commitProfileLocked(
                profile = active,
                yaml = yamlContent,
                newName = name.trim().ifEmpty { active.name },
            )
            statusSnapshot()
        }

    // ---- Stage 3 Multi-Profile & Subscription Management ----

    suspend fun createBlankProfile(name: String): ProfileListResult = applyMutex.withLock {
        createAndActivateLocked(
            name = name.trim().ifEmpty { "新建配置.yaml" },
            yaml = ProfileStore.blankProfileYaml(),
            sourceUrl = null,
        )
        listProfiles()
    }

    suspend fun importLocalProfile(name: String, yamlContent: String): OperationResult =
        applyMutex.withLock {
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
        // Downloads can take a minute. Holding the apply lock would block starting and
        // stopping the VPN for as long.
        val downloaded = downloadThroughActiveProxy(cleanUrl, userAgent())
        return applyMutex.withLock {
            val finalYaml = resolveSubscriptionYamlLocked(ensureReadyLocked(), downloaded.body)
            val derivedName = name.trim().ifEmpty {
                runCatching { java.net.URL(cleanUrl).host.ifBlank { "订阅配置" } }.getOrDefault("订阅配置")
            }
            val (created, warnings) = createAndActivateLocked(derivedName, finalYaml, cleanUrl, downloaded.usage)
            OperationResult(ok = true, message = "订阅已导入并生效", warnings = warnings, data = created.id)
        }
    }

    suspend fun updateSubscription(profileId: String): OperationResult {
        val url = requireNotNull(findProfile(profileId).sourceUrl?.takeIf { it.isNotBlank() }) {
            "该配置没有绑定远程订阅地址"
        }
        val downloaded = downloadThroughActiveProxy(url, userAgent())
        return applyMutex.withLock {
            val finalYaml = resolveSubscriptionYamlLocked(ensureReadyLocked(), downloaded.body)
            // Look it up again: it may have been switched, renamed or deleted during the download.
            val target = findProfile(profileId)
            val warnings = commitProfileLocked(target, finalYaml, subscription = downloaded.usage)
            OperationResult(ok = true, message = "订阅「${target.name}」已更新", warnings = warnings)
        }
    }

    private fun userAgent(): String {
        val context = requireContext()
        val version = runCatching { context.packageManager.getPackageInfo(context.packageName, 0).versionName }.getOrNull()
        return SubscriptionFetcher.userAgent(version.orEmpty())
    }

    suspend fun switchProfile(profileId: String): OperationResult = applyMutex.withLock {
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
        applyMutex.withLock {
            val store = requireProfileStore()
            val updated = store.rename(profileId, newName)
            if (updated.active) {
                _status.update { it.copy(profileName = updated.name) }
            }
            listProfiles()
        }

    suspend fun duplicateProfile(profileId: String): ProfileListResult = applyMutex.withLock {
        requireProfileStore().duplicate(profileId)
        listProfiles()
    }

    suspend fun deleteProfile(profileId: String): OperationResult = applyMutex.withLock {
        ProfileDeletion(requireProfileStore()) { profile, yaml ->
            applyProfileLocked(ensureReadyLocked(), profile.id, yaml, profile.name)
        }.delete(profileId)
    }

    suspend fun saveProfileYamlById(profileId: String, yamlContent: String): OperationResult =
        applyMutex.withLock {
            val target = findProfile(profileId)
            val warnings = commitProfileLocked(target, yamlContent)
            OperationResult(ok = true, message = "已保存「${target.name}」", warnings = warnings)
        }

    // ---- Stage 3 Policy Groups, Delay Testing & Lossless Node CRUD ----

    suspend fun getProxyOverview(): ProxyOverview {
        val yaml = readActiveProfileYaml()
        if (lifecycle.isApplying()) {
            // Avoid stalling up to 90s during cold-start GeoIP / provider downloads.
            return ProxyRpcParser.parseProxyOverview(null, null, yaml)
        }
        val client = readyClient()
        val groupsObj = proxyWatchCache.snapshotOrNull()
            ?: runCatching { client.call("proxy.groups", JsonObject(emptyMap())).jsonObject }.getOrNull()
        val statesObj = runCatching { client.call("proxy.states", JsonObject(emptyMap())).jsonObject }.getOrNull()
        return ProxyRpcParser.parseProxyOverview(groupsObj, statesObj, yaml)
    }

    suspend fun selectProxy(groupName: String, proxyName: String): OperationResult {
        return try {
            val client = readyClient()
            client.call(
                "proxy.select",
                buildJsonObject {
                    put("group", groupName)
                    put("proxy", proxyName)
                },
            )
            proxyWatchCache.updateGroupSelection(groupName, proxyName)
            val activeId = requireProfileStore().activeProfile().id
            requireProfileStore().saveSelection(activeId, groupName, proxyName)
            OperationResult(ok = true, message = "已选择 $proxyName")
        } catch (t: Throwable) {
            OperationResult(ok = false, message = t.message ?: "切换节点失败")
        }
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
        val root = LosslessYamlNodeEditor.parseRootMapReadOnly(readActiveProfileYaml())
        LosslessYamlNodeEditor.getNodeEditData(root, nodeName)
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
    ): OperationResult = applyMutex.withLock {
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
    ): OperationResult = applyMutex.withLock {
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

    suspend fun duplicateNode(nodeName: String): OperationResult = applyMutex.withLock {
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

    suspend fun deleteNode(nodeName: String): OperationResult = applyMutex.withLock {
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
        val root = LosslessYamlNodeEditor.parseRootMapReadOnly(readActiveProfileYaml())
        LosslessYamlNodeEditor.getProxyGroupEditData(root, groupName)
    } catch (e: YamlParseException) {
        ProxyGroupEditData(yamlParseError = e.message)
    }

    suspend fun upsertProxyGroup(originalName: String?, draftJson: String): OperationResult = applyMutex.withLock {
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

    suspend fun deleteProxyGroup(groupName: String): OperationResult = applyMutex.withLock {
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
            val client = readyClient()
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
        applyMutex.withLock {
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
            val client = readyClient()
            val yamlNode = LosslessYamlNodeEditor.extractProxyNodes(readActiveProfileYaml())
                .firstOrNull { it.name == nodeName }
            val proxyJson = if (yamlNode != null) {
                LosslessYamlNodeEditor.toJsonElement(yamlNode.rawMap)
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
        val yaml = readActiveProfileYaml()
        val (ruleListObj, tempRules) = if (lifecycle.isApplying()) {
            null to emptyList()
        } else {
            val client = readyClient()
            val rl = runCatching { client.call("rule.list", JsonObject(emptyMap())).jsonObject }.getOrNull()
            val tempObj = runCatching { client.call("rule.temporary", JsonObject(emptyMap())).jsonObject }.getOrNull()
            val tr = (tempObj?.get("rules") as? JsonArray)
                ?.mapNotNull { it.jsonPrimitive.contentOrNull }
                .orEmpty()
            rl to tr
        }
        val parsed = ProxyRpcParser.parseRulesOverview(ruleListObj, yaml)
            .copy(temporaryRules = tempRules)
        return if (settings().tailscale.enable && YamlTailscaleInjector.BUILTIN_POLICY_NAME !in parsed.availableTargets) {
            parsed.copy(availableTargets = parsed.availableTargets + YamlTailscaleInjector.BUILTIN_POLICY_NAME)
        } else {
            parsed
        }
    }

    /** [baseDigest] is the `rulesDigest` of the overview the edit started from. */
    suspend fun saveRulesList(rules: List<String>, baseDigest: String): OperationResult = applyMutex.withLock {
        val active = requireProfileStore().activeProfile()
        val currentYaml = requireProfileStore().readYaml(active.id)
        val updatedYaml = YamlRuleEditor.replaceRulesIfUnchanged(currentYaml, rules, baseDigest)
        validateAndApplyConfigLocked(active, updatedYaml, "已保存 ${rules.size} 条规则并生效")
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
        val store = requireProfileStore()
        val yaml = store.readYaml(store.activeProfile().id)
        val (parsed, inlineTexts) = try {
            parseMitmModulesFromYamlSingleParse(yaml)
        } catch (e: YamlParseException) {
            return@withContext MitmModulesOverview(yamlParseError = e.message ?: "配置 YAML 无法解析")
        }

        // Overlay live status from Concord RPC if core is ready (never block behind a 90s apply).
        val liveByName = HashMap<String, Pair<Boolean, String?>>()
        if (!lifecycle.isApplying()) {
            runCatching {
                val client = readyClient()
                val res = client.call("mitm.moduleStatus").jsonObject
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

        val iconsDir = mitmIconsDir()
        val enriched = parsed.map { item ->
            val file = if (item.path.isNotBlank()) File(mitmDir(), item.path) else null
            val urlFile = if (file != null) File("${file.absolutePath}.url") else null
            val sourceUrl = if (urlFile != null && urlFile.isFile) urlFile.readText().trim() else ""
            val rawText = when {
                file != null && file.isFile -> runCatching { file.readText() }.getOrNull()
                else -> inlineTexts[item.name]
            }
            val meta = if (!rawText.isNullOrBlank()) {
                MitmModuleHeaderParser.parse(rawText, sourceUrl)
            } else {
                MitmModuleHeaderMeta()
            }
            val customNameFile = if (file != null) File("${file.absolutePath}.customname") else null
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
            )
        }
        MitmModulesOverview(modules = enriched)
    }

    suspend fun installMitmModuleFromUrl(url: String, customName: String = ""): OperationResult = withContext(Dispatchers.IO) {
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
        )
    }

    suspend fun installMitmModuleText(
        name: String,
        text: String,
        sourceUrl: String = "",
        fallbackName: String = "",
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
                        mod.path.startsWith("modules/") &&
                        run {
                            val modFile = File(mitmDir(), mod.path)
                            val modUrl = File("${modFile.absolutePath}.url")
                                .takeIf { it.isFile }
                                ?.let { runCatching { it.readText().trim() }.getOrNull() }
                            val isCustomNamed = File("${modFile.absolutePath}.customname").isFile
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
            val targetFile = File(mitmDir(), relPath)
            targetFile.parentFile?.mkdirs()
            targetFile.writeAtomically((cleanText + "\n").toByteArray(Charsets.UTF_8))

            val urlSidecar = File("${targetFile.absolutePath}.url")
            if (cleanSourceUrl.isNotEmpty()) {
                urlSidecar.writeAtomically(cleanSourceUrl.toByteArray(Charsets.UTF_8))
            } else if (urlSidecar.exists()) {
                urlSidecar.delete()
            }

            val customNameSidecar = File("${targetFile.absolutePath}.customname")
            if (explicitCustomName.isNotEmpty() && explicitCustomName != meta.title) {
                customNameSidecar.writeAtomically("1".toByteArray(Charsets.UTF_8))
            } else if (customNameSidecar.exists()) {
                customNameSidecar.delete()
            }

            if (meta.iconUrl.isNotBlank()) {
                prefetchModuleIcon(meta.iconUrl, forceRefresh = false)
            }

            editActiveProfile { yaml ->
                val current = YamlConfigEditor.parseMitmModules(yaml)
                val updated = current.filterNot { it.name == resolvedName || it.name in replacedNamesSet } + MitmModuleItem(
                    name = resolvedName,
                    path = relPath,
                    enabled = true,
                )
                YamlConfigEditor.updateMitmModulesInYaml(yaml, updated)
            }

            replacedLegacyNames.forEach { legacy ->
                if (legacy.path != relPath && legacy.path.startsWith("modules/")) {
                    val oldFile = File(mitmDir(), legacy.path)
                    runCatching { oldFile.delete() }
                    runCatching { File("${oldFile.absolutePath}.url").delete() }
                    runCatching { File("${oldFile.absolutePath}.customname").delete() }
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

    suspend fun setMitmModuleEnabled(name: String, enabled: Boolean): OperationResult {
        val label = runCatching {
            listMitmModules().modules.firstOrNull { it.name == name }?.displayTitle
        }.getOrNull().orEmpty().ifBlank { name }
        editActiveProfile { yaml ->
            val current = YamlConfigEditor.parseMitmModules(yaml)
            val updated = current.map { if (it.name == name) it.copy(enabled = enabled) else it }
            YamlConfigEditor.updateMitmModulesInYaml(yaml, updated)
        }
        return OperationResult(ok = true, message = if (enabled) "已启用「$label」" else "已停用「$label」")
    }

    suspend fun updateMitmModule(name: String): OperationResult = withContext(Dispatchers.IO) {
        val overview = listMitmModules()
        val item = overview.modules.firstOrNull { it.name == name }
            ?: return@withContext OperationResult(ok = false, message = "未找到模块「$name」")
        var latestTitle = item.displayTitle
        if (item.sourceUrl.isNotBlank()) {
            val download = downloadThroughActiveProxy(item.sourceUrl, "Surge/5", isModule = true)
            val cleanText = download.body.trim()
            if (item.path.isNotBlank()) {
                val targetFile = File(mitmDir(), item.path)
                targetFile.parentFile?.mkdirs()
                targetFile.writeAtomically((cleanText + "\n").toByteArray(Charsets.UTF_8))
                val hasCustomName = File("${targetFile.absolutePath}.customname").isFile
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
            // Re-apply active profile so Concord reloads the updated module text.
            editActiveProfile { it }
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

    suspend fun deleteMitmModule(name: String): OperationResult = withContext(Dispatchers.IO) {
        val overviewBefore = runCatching { listMitmModules() }.getOrNull()
        val existingItem = overviewBefore?.modules?.firstOrNull { it.name == name }
        val existing = existingItem ?: runCatching {
            val store = requireProfileStore()
            YamlConfigEditor.parseMitmModules(store.readYaml(store.activeProfile().id))
                .firstOrNull { it.name == name }
        }.getOrNull()
        val label = existing?.displayTitle?.ifBlank { name } ?: name

        editActiveProfile { yaml ->
            val current = YamlConfigEditor.parseMitmModules(yaml)
            val updated = current.filterNot { it.name == name }
            YamlConfigEditor.updateMitmModulesInYaml(yaml, updated)
        }

        if (existing != null && existing.path.startsWith("modules/")) {
            val file = File(mitmDir(), existing.path)
            runCatching { file.delete() }
            runCatching { File("${file.absolutePath}.url").delete() }
            runCatching { File("${file.absolutePath}.customname").delete() }
        }

        runCatching { pruneUnusedModuleIcons() }
        OperationResult(ok = true, message = "已删除模块「$label」")
    }

    private fun chooseModuleRelPath(resolvedName: String, existing: List<MitmModuleItem>): String {
        existing.firstOrNull { it.name == resolvedName && it.path.startsWith("modules/") }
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
                val file = if (mod.path.isNotBlank()) File(mitmDir(), mod.path) else null
                val urlFile = if (file != null) File("${file.absolutePath}.url") else null
                val sourceUrl = if (urlFile != null && urlFile.isFile) runCatching { urlFile.readText().trim() }.getOrDefault("") else ""
                val rawText = when {
                    file != null && file.isFile -> runCatching { file.readText() }.getOrNull()
                    else -> inlineTexts[mod.name]
                }
                if (!rawText.isNullOrBlank()) {
                    val icon = MitmModuleHeaderParser.parse(rawText, sourceUrl).iconUrl
                    if (icon.isNotBlank()) activeSources += icon
                }
            }
        }
        MitmModuleIconStore.pruneUnusedIcons(mitmIconsDir(), activeSources)
    }

    private suspend fun editActiveProfile(edit: (String) -> String): CoreStatus = applyMutex.withLock {
        val active = requireProfileStore().activeProfile()
        commitProfileLocked(active, edit(requireProfileStore().readYaml(active.id)))
        statusSnapshot()
    }

    suspend fun syncMitmTrust(): MitmTrustStatus = applyMutex.withLock {
        val client = ensureReadyLocked()
        val trust = MitmTrustChecker.probe(client, forceRefresh = true)
        trustedCa = if (trust.trusted) trust.fingerprint.orEmpty() else ""
        runCatching {
            client.call("config.patch", mitmOptions().toPatch())
        }.onFailure { Log.w(TAG, "syncMitmTrust config.patch warning: ${it.message}") }
        _status.update { it.copy(mitmTrusted = trust.trusted) }
        trust
    }

    /** The fingerprint of the current CA while the device trusts it, else empty. */
    @Volatile
    private var trustedCa = ""

    private fun mitmOptions() = MitmHostOptions(capture = _status.value.mitmCapture, trustedCa = trustedCa)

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
    suspend fun startLocalProxy(): OperationResult = applyMutex.withLock {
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
            lifecycle.activeInitializedClientOrNull()?.let { runCatching { stopEngineLocked(it) } }
            throw t
        }
    }

    suspend fun stopLocalProxy(): OperationResult = applyMutex.withLock {
        val client = lifecycle.activeInitializedClientOrNull()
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
        client.call("engine.stop")
        refreshEngine(client)
    }

    suspend fun setMixedPort(port: Int): OperationResult = applyMutex.withLock {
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
    ): CoreStatus = applyMutex.withLock {
        val replacing = _status.value.state == VpnRunState.RUNNING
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
            runCatching { refreshEngine(client) }
            ensureTrafficWatch(client)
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

    suspend fun detachTun(): CoreStatus = applyMutex.withLock {
        if (_status.value.state == VpnRunState.STOPPED) return@withLock statusSnapshot()
        _status.update { it.copy(state = VpnRunState.STOPPING) }
        val client = lifecycle.activeInitializedClientOrNull()
        try {
            if (client != null) {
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

    suspend fun setMode(mode: ProxyMode): CoreStatus = applyMutex.withLock {
        val client = ensureReadyLocked(requireConfig = true)
        client.call("config.patch", buildJsonObject { put("mode", mode.wireValue) })
        // Every later apply starts from the profile's own `mode`, so the choice has to be kept.
        val activeId = requireProfileStore().activeProfile().id
        requireSettingsStore().update { it.copy(modeOverride = mode, modeOverrideProfileId = activeId) }
        _status.update { it.copy(mode = mode, lastError = null) }
        statusSnapshot()
    }

    suspend fun setMitmCapture(enabled: Boolean): CoreStatus = applyMutex.withLock {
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
        val root = runCatching { LosslessYamlNodeEditor.parseRootMapReadOnly(readActiveProfileYaml()) }
        val dns = root.getOrNull()?.get("dns") as? Map<*, *>
        // Only needs `core.hello` (`helloInfo`), NEVER waits for a 90s GeoIP/profile `config.apply`.
        runCatching { lifecycle.ensureRpcInitialized() }
        val server = lifecycle.helloInfo?.get("server") as? JsonObject
        return SettingsState(
            settings = settings(),
            dnsMode = DnsMode.fromWire(dns?.get("enhanced-mode")?.toString()),
            yamlParseError = root.exceptionOrNull()?.message,
            coreVersion = server?.get("version")?.jsonPrimitive?.contentOrNull.orEmpty(),
            coreBuild = server?.get("build")?.jsonPrimitive?.contentOrNull.orEmpty(),
            coreImplementation = server?.get("implementation")?.jsonPrimitive?.contentOrNull.orEmpty(),
        )
    }

    suspend fun setMemoryBudget(budget: MemoryBudget): OperationResult = applyMutex.withLock {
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

    suspend fun setIpv6Mode(mode: Ipv6Mode): OperationResult = applyMutex.withLock {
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

    suspend fun setDnsMode(mode: DnsMode): OperationResult = applyMutex.withLock {
        val active = requireProfileStore().activeProfile()
        val updated = YamlConfigEditor.setDnsMode(requireProfileStore().readYaml(active.id), mode)
        val warnings = commitProfileLocked(active, updated)
        OperationResult(ok = true, message = "DNS 模式已切换为 ${mode.label}", warnings = warnings)
    }

    fun getDnsConfig(): DnsConfigState = YamlDnsEditor.readDnsConfig(readActiveProfileYaml())

    suspend fun updateDnsConfigAndApply(config: DnsConfigState): OperationResult = applyMutex.withLock {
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
        val client = if (lifecycle.isApplying()) null else runCatching { readyClient() }.getOrNull()
        val goBytes = client?.let { c ->
            runCatching {
                (c.call("core.stats", JsonObject(emptyMap())).jsonObject["tailscale"] as? JsonObject)
                    ?.get("goBytes")?.jsonPrimitive?.longOrNull
            }.getOrNull()
        }
        val status = if (client != null) {
            runCatching {
                val obj = client.call(
                    "mesh.status",
                    buildJsonObject { put("network", "tailscale") },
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

        val dialerTargets = runCatching {
            val root = LosslessYamlNodeEditor.parseRootMapReadOnly(readActiveProfileYaml())
            val groups = (root["proxy-groups"] as? List<*>)
                ?.mapNotNull { (it as? Map<*, *>)?.get("name")?.toString()?.trim()?.takeIf(String::isNotEmpty) }
                .orEmpty()
            val nodes = (root["proxies"] as? List<*>)
                ?.mapNotNull { (it as? Map<*, *>)?.get("name")?.toString()?.trim()?.takeIf(String::isNotEmpty) }
                .orEmpty()
            (groups + nodes).distinct().filterNot { it.equals(YamlTailscaleInjector.BUILTIN_POLICY_NAME, ignoreCase = true) }
        }.getOrDefault(emptyList())

        return TailscaleOverview(
            config = cfg,
            status = status,
            availableDialerProxies = dialerTargets,
            controllerPort = ctrlCfg.port,
            controllerLanEnabled = ctrlCfg.enabled && ctrlCfg.isLan,
        )
    }

    suspend fun updateTailscaleConfig(config: TailscaleConfig): OperationResult = applyMutex.withLock {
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
        var loginUrl = ""
        repeat(15) {
            val st = refreshTailscaleStatusLocked(client)
            if (st.loginUrl.isNotBlank()) {
                loginUrl = st.loginUrl
                return@repeat
            }
            if (st.loginError.isNotBlank()) {
                return OperationResult(ok = false, message = "获取 Tailscale 登录链接失败：${st.loginError}")
            }
            delay(200L)
        }
        return OperationResult(
            ok = true,
            message = if (loginUrl.isNotBlank()) "已获取 Tailscale 登录链接" else "正在获取 Tailscale 登录链接…",
            data = loginUrl.takeIf { it.isNotBlank() },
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
            applyMutex.withLock {
                val client = lifecycle.readyClientFastOrNull() ?: return@withLock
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
        val client = lifecycle.rpc ?: return false
        if (!client.isOpen()) return false
        return runCatching {
            client.call("core.releaseMemory")
            true
        }.getOrDefault(false)
    }

    fun setPressureAsync(level: Int) {
        scope.launch {
            val client = lifecycle.rpc ?: return@launch
            if (!client.isOpen()) return@launch
            runCatching {
                client.call("core.setPressure", buildJsonObject { put("level", level.coerceIn(0, 3)) })
            }
        }
    }

    fun updateNetworkAsync(dnsServers: List<String>?, interfaceChanged: Boolean) {
        scope.launch {
            val client = lifecycle.readyClientFastOrNull() ?: return@launch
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
        if (!changed) return
        syncWatchesAsync(releaseMemory = !visible)
        io.concordsurge.core.controller.ControllerRuntime.onUiVisibilityChanged(visible)
    }

    internal fun isUiVisibleNow(): Boolean = uiVisible.get()

    internal fun coreStateLabel(): String = when {
        lifecycle.configRunning -> "configured"
        lifecycle.isInitialized() -> "initialized"
        lifecycle.isStarted() -> "started"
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
            lifecycle.ensureRpcInitialized()
        }
        return client.call(method, params, timeoutMs)
    }

    internal fun persistActiveSelection(groupName: String, proxyName: String) {
        val activeId = requireProfileStore().activeProfile().id
        requireProfileStore().saveSelection(activeId, groupName, proxyName)
    }

    /** Validates arbitrary YAML text via `config.validate` without saving or applying it. */
    internal suspend fun validateConfigText(content: String): JsonObject {
        val client = lifecycle.ensureRpcInitialized()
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
    internal suspend fun reloadActiveProfile(): List<CoreWarning> = applyMutex.withLock {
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
        return applyMutex.withLock {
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
            )
            inspectProfileLocked(client, created.id, yaml)
            created to warnings
        }
    }

    private fun syncWatchesAsync(releaseMemory: Boolean = false) {
        scope.launch {
            val client = lifecycle.activeInitializedClientOrNull() ?: return@launch
            runCatching { syncWatches(client) }
                .onFailure { Log.w(TAG, "Updating subscriptions failed: ${it.message}") }
            // Visibility may have changed again while this waited for the lock.
            if (releaseMemory && !uiVisible.get() && client.isOpen()) {
                runCatching { client.call("core.releaseMemory") }
            }
        }
    }

    private suspend fun resetStreams() = watchMutex.withLock {
        connectionStream = null
        connectionCountersEnabled = false
        connectionBatchMs = 0
        dnsStream = null
        dnsBatchMs = 0
        trafficStream = null
        trafficIntervalMs = 0
        logStream = null
        logLevel = ""
        logBatchMs = 0
        engineStream = null
        meshStream = null
        proxyStream = null
        proxyWatchCache.clear()
    }

    /** Brings every subscription in line with the current state, whatever order changes came in. */
    private suspend fun syncWatches(client: JsonRpcClient) = watchMutex.withLock {
        if (!client.isOpen()) return@withLock
        val visible = uiVisible.get()
        val batchMs = if (visible) 100 else 1_000
        ensureDnsWatchUnderWatchLock(client, maxBatchMs = batchMs)
        // Closed connections still deliver exact final totals with counters=false (per api.json).
        ensureConnectionWatchUnderWatchLock(client, counters = visible, maxBatchMs = batchMs)
        ensureTrafficWatchUnderWatchLock(client)
        ensureLogWatchUnderWatchLock(client)
        ensureMeshWatchUnderWatchLock(client)
        ensureProxyWatchUnderWatchLock(client)
        if (engineStream == null && lifecycle.configRunning) refreshEngineUnderWatchLock(client)
    }

    private suspend fun ensureMeshWatch(client: JsonRpcClient) = watchMutex.withLock {
        ensureMeshWatchUnderWatchLock(client)
    }

    private suspend fun ensureMeshWatchUnderWatchLock(client: JsonRpcClient) {
        if (meshStream != null) return
        fun publish(elem: JsonElement?) {
            val obj = elem as? JsonObject ?: return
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
        meshStream = client.subscribe(
            method = "mesh.watch",
            params = buildJsonObject { put("network", "tailscale") },
            onSnapshot = { publish(it) },
            onEvents = { events, _ -> publish(events.lastOrNull()) },
            onResync = {
                meshStream = null
                syncWatchesAsync()
            },
        )
    }

    private suspend fun ensureProxyWatchUnderWatchLock(client: JsonRpcClient) {
        val wantProxyWatch = uiVisible.get() && lifecycle.configRunning
        if (!wantProxyWatch) {
            proxyStream?.cancel()
            proxyStream = null
            proxyWatchCache.clear()
            return
        }
        if (proxyStream != null) return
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

        val statsObj = lifecycle.activeInitializedClientOrNull()?.let { client ->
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
            val client = readyClient()
            val paramsElem = paramsJson?.takeIf { it.isNotBlank() }?.let { json.parseToJsonElement(it) }
            val result = client.call(method, paramsElem)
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
    ): OperationResult {
        val warnings = commitProfileLocked(active, updatedYaml)
        return OperationResult(ok = true, message = successMessage, warnings = warnings)
    }

    /**
     * Validates [yaml], runs it when [profile] is the active one, and only then writes it to disk:
     * a rejected edit never replaces the last working profile.
     */
    private suspend fun commitProfileLocked(
        profile: ProfileItem,
        yaml: String,
        newName: String = profile.name,
        subscription: SubscriptionUsage? = null,
    ): List<CoreWarning> {
        val client = ensureReadyLocked()
        requireValidLocked(client, yaml)
        val warnings = if (profile.active) applyProfileLocked(client, profile.id, yaml, newName) else emptyList()
        requireProfileStore().updateProfileYaml(
            profileId = profile.id,
            yamlContent = yaml,
            newName = newName,
            subscription = subscription,
        )
        inspectProfileLocked(client, profile.id, yaml)
        return warnings
    }

    private suspend fun createAndActivateLocked(
        name: String,
        yaml: String,
        sourceUrl: String?,
        subscription: SubscriptionUsage? = null,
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
        parsedRoot: Map<String, Any?>? = null,
        settingsSnapshot: CoreSettings = settings(),
    ): String = buildGuardedYaml(
        yaml = yaml,
        memoryBudget = settingsSnapshot.memoryBudget,
        tailscale = if (includeTailscale) settingsSnapshot.tailscale else null,
        internalHttpPort = if (includeInternalProxy) ensureInternalHttpPort() else 0,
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
            if (parsedRoot != null) {
                // Safe to reuse raw parsedRoot: YamlMemoryGuard only modifies `mitm:`,
                // whereas YamlTailscaleInjector only reads `mesh`, `proxies`, and `proxy-groups`.
                YamlTailscaleInjector.applyOverlay(memGuarded, tailscale, parsedRoot)
            } else {
                YamlTailscaleInjector.applyOverlay(memGuarded, tailscale)
            }
        } else {
            memGuarded
        }
        if (internalHttpPort in 1..65535) {
            if (parsedRoot != null) {
                // Safe to reuse raw parsedRoot: earlier stages only touch `mitm:` and `mesh:`,
                // whereas YamlInternalProxyInjector only reads/replaces top-level `listeners:`.
                YamlInternalProxyInjector.applyOverlay(withTs, internalHttpPort, parsedRoot)
            } else {
                YamlInternalProxyInjector.applyOverlay(withTs, internalHttpPort)
            }
        } else {
            withTs
        }
    } catch (_: YamlParseException) {
        yaml
    }

    private suspend fun readyClient(requireConfig: Boolean = false): JsonRpcClient =
        lifecycle.readyClient(
            requireConfig = requireConfig,
            applyStartupConfig = { client -> applyStartupProfileLocked(client, requireConfig) },
            afterReady = { client ->
                runCatching { syncWatches(client) }
                    .onFailure { Log.w(TAG, "Updating subscriptions failed: ${it.message}") }
            },
        )

    /**
     * The single way to a usable client under [applyMutex]: core started, session open, `core.init`
     * done and, once per process, the active profile applied. A failed first apply is retried only
     * when a caller really needs a running configuration ([requireConfig]); the editing screens have
     * to work without one, since that is where a broken profile gets fixed.
     */
    private suspend fun ensureReadyLocked(requireConfig: Boolean = false): JsonRpcClient =
        lifecycle.ensureReadyUnderApplyLock(
            requireConfig = requireConfig,
            applyStartupConfig = { client -> applyStartupProfileLocked(client, requireConfig) },
            afterReady = { client ->
                // Losing a live view is no reason to refuse the operation; the next call tries again.
                runCatching { syncWatches(client) }
                    .onFailure { Log.w(TAG, "Updating subscriptions failed: ${it.message}") }
            },
        )

    private suspend fun applyStartupProfileLocked(client: JsonRpcClient, requireConfig: Boolean) {
        try {
            applyActiveOrLastGoodLocked(client)
        } catch (t: Throwable) {
            if (requireConfig) throw t
            reportError("配置加载失败：${t.message}")
            Log.w(TAG, "Start-up apply failed: ${t.message}")
        }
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
            if (!lifecycle.configRunning) throw e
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
            lifecycle.configRunning = false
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

    /** Subscribing answers with the current state, so this also returns only once it is known. */
    private suspend fun refreshEngine(client: JsonRpcClient) = watchMutex.withLock {
        refreshEngineUnderWatchLock(client)
    }

    private suspend fun refreshEngineUnderWatchLock(client: JsonRpcClient) {
        engineStream?.cancel()
        engineStream = null
        fun publish(event: Any?) {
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
        engineStream = client.subscribe(
            method = "engine.state",
            onSnapshot = { publish(it) },
            onEvents = { events, _ -> publish(events.lastOrNull()) },
            onResync = { engineStream = null },
        )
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
        // Parse once read-only and reuse across overlays, MITM check, process-mode, and listeners.
        val rawRoot = runCatching { LosslessYamlNodeEditor.parseRootMapReadOnly(rawYaml) }.getOrNull()
        val effectiveFile = effectiveProfileFile()
        val effectiveYaml = if (rawRoot != null) {
            guardedYaml(
                yaml = rawYaml,
                includeTailscale = true,
                includeInternalProxy = true,
                parsedRoot = rawRoot,
                settingsSnapshot = settings,
            )
        } else {
            // Unreadable by this app: forward verbatim so Concord reports the exact error.
            rawYaml
        }
        val bytes = effectiveYaml.toByteArray(Charsets.UTF_8)
        effectiveFile.writeBytes(bytes)
        val sha256 = sha256Hex(bytes)

        val mitmCfg = rawRoot?.let(::readMitmConfigFromRoot)
        val needsTlsTrustProbe = mitmCfg != null && mitmCfg.enable && mitmCfg.decryptTls
        val mitmTrustedResult = if (needsTlsTrustProbe) {
            val trust = MitmTrustChecker.probe(client, forceRefresh = false)
            trustedCa = if (trust.trusted) trust.fingerprint.orEmpty() else ""
            trust.trusted
        } else {
            _status.value.mitmTrusted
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
                        put("memoryLimit", YamlMemoryGuard.watchdogLimitBytes(settings.memoryBudget, lifecycle.baselineRssBytes))
                        put("memorySafetyMargin", YamlMemoryGuard.watchdogMarginBytes(settings.memoryBudget))
                    })
                })
            })
        }
        val result = client.call("config.apply", applyParams, APPLY_TIMEOUT_MS).jsonObject
        lifecycle.configRunning = true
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

        EngineParser.processModeOverride(rawRoot)?.let { processMode ->
            runCatching { client.call("config.patch", buildJsonObject { put("findProcessMode", processMode) }) }
                .onFailure { Log.w(TAG, "findProcessMode failed: ${it.message}") }
        }
        // Pass rawRoot (without the injected internal loopback listener) so user-configured
        // listeners remain accurate for local-proxy checks and UI display.
        configuredListeners = EngineParser.configuredListeners(general, rawRoot)
        publishWarnings(warnings)
        _status.update {
            it.copy(
                profileName = profileName,
                mode = mode,
                mitmTrusted = mitmTrustedResult,
                ipv6 = ipv6,
                lastError = null,
            )
        }
        runCatching {
            watchMutex.withLock {
                proxyStream?.cancel()
                proxyStream = null
                proxyWatchCache.clear()
                refreshEngineUnderWatchLock(client)
                ensureProxyWatchUnderWatchLock(client)
            }
        }.onFailure { Log.w(TAG, "engine.state/proxy.watch failed: ${it.message}") }
        return warnings.take(MAX_WARNINGS)
    }

    private suspend fun ensureConnectionWatchUnderWatchLock(
        client: JsonRpcClient,
        counters: Boolean,
        maxBatchMs: Int,
    ) {
        if (connectionStream != null && connectionCountersEnabled == counters && connectionBatchMs == maxBatchMs) return
        connectionStream?.cancel()
        connectionStream = null
        connectionStream = client.subscribe(
            method = "connection.watch",
            params = buildJsonObject {
                put("counters", counters)
                put("maxBatchMs", maxBatchMs)
            },
            onSnapshot = { snapshot ->
                updateCounts(observability.applyConnectionSnapshot(snapshot))
            },
            onEvents = { events, _ ->
                applyConnectionEventBatch(observability, events, ::updateCounts)
            },
            onResync = {
                Log.w(TAG, "connection.watch requested resync; resubscribing")
                scope.launch {
                    watchMutex.withLock {
                        // A newer subscription may already have replaced the one that fell behind.
                        if (lifecycle.rpc !== client || !client.isOpen()) return@withLock
                        connectionStream?.cancel()
                        connectionStream = null
                        val visible = uiVisible.get()
                        val batchMs = if (visible) 100 else 1_000
                        runCatching { ensureConnectionWatchUnderWatchLock(client, counters = visible, maxBatchMs = batchMs) }
                            .onFailure { Log.w(TAG, "Resubscribing failed: ${it.message}") }
                    }
                }
            },
        )
        connectionCountersEnabled = counters
        connectionBatchMs = maxBatchMs
    }

    private suspend fun ensureDnsWatchUnderWatchLock(client: JsonRpcClient, maxBatchMs: Int) {
        if (dnsStream != null && dnsBatchMs == maxBatchMs) return
        dnsStream?.cancel()
        dnsStream = null
        dnsStream = client.subscribe(
            method = "dns.watch",
            params = buildJsonObject { put("maxBatchMs", maxBatchMs) },
            onEvents = { events, _ ->
                updateCounts(observability.appendDnsEntries(events))
            },
        )
        dnsBatchMs = maxBatchMs
    }

    private suspend fun ensureTrafficWatch(client: JsonRpcClient) = watchMutex.withLock {
        ensureTrafficWatchUnderWatchLock(client)
    }

    /** Interval 0 means no subscription: nobody looks at the numbers. */
    private suspend fun ensureTrafficWatchUnderWatchLock(client: JsonRpcClient) {
        val intervalMs = when {
            uiVisible.get() -> 1000
            _status.value.state == VpnRunState.RUNNING || _status.value.localProxy == VpnRunState.RUNNING -> 2000
            else -> 0
        }
        if (intervalMs == trafficIntervalMs && (trafficStream != null || intervalMs == 0)) return
        trafficStream?.cancel()
        trafficStream = null
        trafficIntervalMs = intervalMs
        if (intervalMs == 0) return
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

    private suspend fun ensureLogWatch(client: JsonRpcClient) = watchMutex.withLock {
        ensureLogWatchUnderWatchLock(client)
    }

    private suspend fun ensureLogWatchUnderWatchLock(client: JsonRpcClient) {
        val visible = uiVisible.get()
        val (level, batchMs) = when {
            logPageOpen.get() && visible -> "debug" to 250
            visible -> "info" to 1_000
            else -> "warning" to 5_000
        }
        if (logStream != null && level == logLevel && batchMs == logBatchMs) return
        logStream?.cancel()
        logStream = null
        logLevel = level
        logBatchMs = batchMs
        logStream = client.subscribe(
            method = "log.watch",
            params = buildJsonObject {
                put("level", level)
                // The page filters by itself, so the profile's own `log-level` must not hide lines.
                put("ignoreLogLevel", true)
                put("maxBatchMs", batchMs)
            },
            onEvents = { events, dropped -> logs.append(events, dropped) },
            onResync = {
                logStream = null
                syncWatchesAsync()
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

    internal fun applyConnectionEventBatch(
        store: ObservabilityStore,
        events: List<JsonElement>,
        onCountsUpdated: (ObservabilityStore.Counts) -> Unit,
    ): Boolean {
        if (events.isEmpty()) return false
        val deltas = ArrayList<JsonObject>(events.size)
        for (i in 0 until events.size) {
            val obj = events[i] as? JsonObject ?: continue
            deltas.add(obj)
        }
        if (deltas.isEmpty()) return false
        val changed = store.applyConnectionDeltas(deltas)
        if (changed) {
            onCountsUpdated(store.counts())
        }
        return changed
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
}
