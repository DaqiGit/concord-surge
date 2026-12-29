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
import io.concordsurge.core.config.YamlMemoryGuard
import io.concordsurge.core.config.YamlParseException
import io.concordsurge.core.config.YamlRuleEditor
import io.concordsurge.core.config.writeAtomically
import kotlinx.coroutines.withContext
import io.concordsurge.core.jni.ConcordNative
import io.concordsurge.core.jni.ConcordPlatformHost
import io.concordsurge.core.logs.LogBuffer
import io.concordsurge.core.mitm.MitmHostOptions
import io.concordsurge.core.mitm.MitmTrustChecker
import io.concordsurge.core.observability.ObservabilityStore
import io.concordsurge.core.rpc.JsonRpcClient
import io.concordsurge.core.rpc.RpcException
import io.concordsurge.core.rpc.StreamHandle
import io.concordsurge.core.settings.SettingsStore
import io.concordsurge.shared.model.CoreSettings
import io.concordsurge.shared.model.CoreStatus
import io.concordsurge.shared.model.CoreWarning
import io.concordsurge.shared.model.DecodeLinksResult
import io.concordsurge.shared.model.DnsMode
import io.concordsurge.shared.model.EngineInfo
import io.concordsurge.shared.model.EngineListener
import io.concordsurge.shared.model.Ipv6Mode
import io.concordsurge.shared.model.MemoryBudget
import io.concordsurge.shared.model.MemorySnapshot
import io.concordsurge.shared.model.MitmConfigState
import io.concordsurge.shared.model.MitmModuleItem
import io.concordsurge.shared.model.MitmModulesOverview
import io.concordsurge.shared.model.MitmTrustStatus
import io.concordsurge.shared.model.NO_LOCAL_PORT
import io.concordsurge.shared.model.NodeEditData
import io.concordsurge.shared.model.NodeReferences
import io.concordsurge.shared.model.OperationResult
import io.concordsurge.shared.model.PerAppConfig
import io.concordsurge.shared.model.ProfileItem
import io.concordsurge.shared.model.ProfileListResult
import io.concordsurge.shared.model.ProfileMeta
import io.concordsurge.shared.model.ProviderListResult
import io.concordsurge.shared.model.ProviderType
import io.concordsurge.shared.model.ProxyMode
import io.concordsurge.shared.model.ProxyOverview
import io.concordsurge.shared.model.RpcCallResult
import io.concordsurge.shared.model.RulesOverview
import io.concordsurge.shared.model.SettingsState
import io.concordsurge.shared.model.SubscriptionUsage
import io.concordsurge.shared.model.ThemeMode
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
import java.security.MessageDigest
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.atomic.AtomicBoolean
import java.util.concurrent.atomic.AtomicLong

/**
 * Process-wide Concord runtime manager living inside `android:process=":core"`.
 */
object CoreRuntime {
    private const val TAG = "CoreRuntime"
    private const val MAX_WARNINGS = 50

    /** The first apply of a profile may have to download rule sets and geo databases. */
    private const val APPLY_TIMEOUT_MS = 90_000L

    private const val PROVIDER_TIMEOUT_MS = 60_000L

    /** How long Android may take to deliver a requested start to the VPN service. */
    private const val SERVICE_START_TIMEOUT_MS = 15_000L

    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
    private val lifecycleMutex = Mutex()
    private val json = Json { ignoreUnknownKeys = true }

    private val startedCore = AtomicBoolean(false)
    private val initialized = AtomicBoolean(false)

    /** Whether the start-up apply of the active profile was tried, and whether a config is running. */
    private var applyAttempted = false

    @Volatile
    private var configRunning = false

    private var baselineRssBytes = 0L
    private val uiVisible = AtomicBoolean(false)

    @Volatile
    private var appContext: Context? = null

    @Volatile
    private var profileStore: ProfileStore? = null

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
    private var trafficIntervalMs = 0

    @Volatile
    private var logStream: StreamHandle? = null

    private var logLevel = ""

    @Volatile
    private var engineStream: StreamHandle? = null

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

    private val _status = MutableStateFlow(CoreStatus())
    val status: StateFlow<CoreStatus> = _status.asStateFlow()

    private val _traffic = MutableStateFlow(TrafficSnapshot())
    val traffic: StateFlow<TrafficSnapshot> = _traffic.asStateFlow()

    private val _counts = MutableStateFlow(ObservabilityStore.Counts(0, 0, 0))
    val counts: StateFlow<ObservabilityStore.Counts> = _counts.asStateFlow()

    fun attachContext(context: Context) {
        if (appContext == null) {
            val app = context.applicationContext
            appContext = app
            requireProfileStore()
            val settings = settings()
            observability.setLimits(settings.maxRequests, settings.maxDns)
            _status.update { it.copy(profileName = getProfileMeta().name, mitmCapture = settings.mitmCapture) }
            MemoryPressureMonitor.start(app, scope)
        }
    }

    private fun requireContext(): Context =
        checkNotNull(appContext) { "CoreRuntime.attachContext must be called first" }

    private fun concordHomeDir(): File = File(requireContext().filesDir, "concord").apply { mkdirs() }

    private fun mitmDir(): File = File(concordHomeDir(), "mitm").apply { mkdirs() }

    private fun mitmModulesDir(): File = File(mitmDir(), "modules").apply { mkdirs() }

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
        LosslessYamlNodeEditor.parseError(yaml)?.let { return MitmConfigState(yamlParseError = it) }
        return YamlConfigEditor.readMitmConfigFromYaml(yaml)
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
    suspend fun ensureConfigRunning(): CoreStatus = lifecycleMutex.withLock {
        ensureReadyLocked(requireConfig = true)
        statusSnapshot()
    }

    suspend fun saveAndApplyProfile(name: String, yamlContent: String): CoreStatus =
        lifecycleMutex.withLock {
            val active = requireProfileStore().activeProfile()
            commitProfileLocked(
                profile = active,
                yaml = yamlContent,
                newName = name.trim().ifEmpty { active.name },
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
        val downloaded = SubscriptionFetcher.download(cleanUrl, userAgent())
        return lifecycleMutex.withLock {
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
        val downloaded = SubscriptionFetcher.download(url, userAgent())
        return lifecycleMutex.withLock {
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

    suspend fun saveProfileYamlById(profileId: String, yamlContent: String): OperationResult =
        lifecycleMutex.withLock {
            val target = findProfile(profileId)
            val warnings = commitProfileLocked(target, yamlContent)
            OperationResult(ok = true, message = "已保存「${target.name}」", warnings = warnings)
        }

    // ---- Stage 3 Policy Groups, Delay Testing & Lossless Node CRUD ----

    suspend fun getProxyOverview(): ProxyOverview {
        val client = readyClient()
        val groupsObj = runCatching { client.call("proxy.groups", JsonObject(emptyMap())).jsonObject }.getOrNull()
        val statesObj = runCatching { client.call("proxy.states", JsonObject(emptyMap())).jsonObject }.getOrNull()
        return ProxyRpcParser.parseProxyOverview(groupsObj, statesObj, readActiveProfileYaml())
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
        val client = readyClient()
        val ruleListObj = runCatching { client.call("rule.list", JsonObject(emptyMap())).jsonObject }.getOrNull()
        return ProxyRpcParser.parseRulesOverview(ruleListObj, readActiveProfileYaml())
    }

    /** [baseDigest] is the `rulesDigest` of the overview the edit started from. */
    suspend fun saveRulesList(rules: List<String>, baseDigest: String): OperationResult = lifecycleMutex.withLock {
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

    suspend fun updateMitmConfigAndApply(
        enable: Boolean,
        decryptTls: Boolean,
        caFingerprint: String,
        hostnames: List<String>,
    ): CoreStatus = editActiveProfile {
        YamlConfigEditor.updateMitmConfigInYaml(it, enable, decryptTls, caFingerprint, hostnames)
    }

    // ---- Surge / Loon / QX / Stash MITM Modules ----

    suspend fun listMitmModules(): MitmModulesOverview = withContext(Dispatchers.IO) {
        val store = requireProfileStore()
        val yaml = store.readYaml(store.activeProfile().id)
        val parsed = try {
            YamlConfigEditor.parseMitmModules(yaml)
        } catch (e: YamlParseException) {
            return@withContext MitmModulesOverview(yamlParseError = e.message ?: "配置 YAML 无法解析")
        }

        // Overlay live status from Concord RPC if core is ready.
        val liveByName = HashMap<String, Pair<Boolean, String?>>()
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

        val enriched = parsed.map { item ->
            val file = if (item.path.isNotBlank()) File(mitmDir(), item.path) else null
            val meta = if (file != null && file.isFile) parseModuleHeaderMeta(file.readText()) else ModuleHeaderMeta()
            val urlFile = if (file != null) File("${file.absolutePath}.url") else null
            val sourceUrl = if (urlFile != null && urlFile.isFile) urlFile.readText().trim() else ""
            val live = liveByName[item.name]
            item.copy(
                sourceUrl = sourceUrl,
                description = meta.desc,
                author = meta.author,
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
        val download = SubscriptionFetcher.download(trimmedUrl, "Surge/5")
        val fallbackName = trimmedUrl.substringBefore('?').substringBefore('#')
            .substringAfterLast('/')
            .removeSuffix(".sgmodule")
            .removeSuffix(".plugin")
            .removeSuffix(".stoverride")
            .removeSuffix(".txt")
            .trim()
        installMitmModuleText(
            name = customName.trim().ifBlank { fallbackName },
            text = download.body,
            sourceUrl = trimmedUrl,
        )
    }

    suspend fun installMitmModuleText(name: String, text: String, sourceUrl: String = ""): OperationResult =
        withContext(Dispatchers.IO) {
            val cleanText = text.trim()
            require(cleanText.isNotEmpty()) { "模块内容不能为空" }
            val meta = parseModuleHeaderMeta(cleanText)
            val resolvedName = name.trim().ifBlank { meta.name }.ifBlank {
                "module-${Integer.toHexString(cleanText.hashCode())}"
            }
            val safeFile = resolvedName
                .replace(Regex("[^a-zA-Z0-9._\\u4e00-\\u9fa5-]"), "_")
                .take(48)
                .ifBlank { "module" }
            val relPath = "modules/$safeFile.sgmodule"
            val targetFile = File(mitmDir(), relPath)
            targetFile.parentFile?.mkdirs()
            targetFile.writeAtomically((cleanText + "\n").toByteArray(Charsets.UTF_8))
            val urlSidecar = File("${targetFile.absolutePath}.url")
            if (sourceUrl.isNotBlank()) {
                urlSidecar.writeAtomically(sourceUrl.trim().toByteArray(Charsets.UTF_8))
            } else if (urlSidecar.exists()) {
                urlSidecar.delete()
            }

            editActiveProfile { yaml ->
                val current = YamlConfigEditor.parseMitmModules(yaml)
                val updated = current.filterNot { it.name == resolvedName } + MitmModuleItem(
                    name = resolvedName,
                    path = relPath,
                    enabled = true,
                )
                YamlConfigEditor.updateMitmModulesInYaml(yaml, updated)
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
        editActiveProfile { yaml ->
            val current = YamlConfigEditor.parseMitmModules(yaml)
            val updated = current.map { if (it.name == name) it.copy(enabled = enabled) else it }
            YamlConfigEditor.updateMitmModulesInYaml(yaml, updated)
        }
        return OperationResult(ok = true, message = if (enabled) "已启用「$name」" else "已停用「$name」")
    }

    suspend fun updateMitmModule(name: String): OperationResult = withContext(Dispatchers.IO) {
        val overview = listMitmModules()
        val item = overview.modules.firstOrNull { it.name == name }
            ?: return@withContext OperationResult(ok = false, message = "未找到模块「$name」")
        if (item.sourceUrl.isNotBlank()) {
            val download = SubscriptionFetcher.download(item.sourceUrl, "Surge/5")
            if (item.path.isNotBlank()) {
                val targetFile = File(mitmDir(), item.path)
                targetFile.parentFile?.mkdirs()
                targetFile.writeAtomically((download.body.trim() + "\n").toByteArray(Charsets.UTF_8))
            }
            // Re-apply active profile so Concord reloads the updated module text.
            editActiveProfile { it }
        }
        runCatching {
            readyClient().call(
                "mitm.fetchModule",
                buildJsonObject { put("name", name) },
                PROVIDER_TIMEOUT_MS,
            )
        }
        OperationResult(ok = true, message = "已更新模块「$name」")
    }

    suspend fun deleteMitmModule(name: String): OperationResult = withContext(Dispatchers.IO) {
        val existing = runCatching {
            val store = requireProfileStore()
            YamlConfigEditor.parseMitmModules(store.readYaml(store.activeProfile().id))
                .firstOrNull { it.name == name }
        }.getOrNull()

        editActiveProfile { yaml ->
            val current = YamlConfigEditor.parseMitmModules(yaml)
            val updated = current.filterNot { it.name == name }
            YamlConfigEditor.updateMitmModulesInYaml(yaml, updated)
        }

        if (existing != null && existing.path.startsWith("modules/")) {
            val file = File(mitmDir(), existing.path)
            runCatching { file.delete() }
            runCatching { File("${file.absolutePath}.url").delete() }
        }
        OperationResult(ok = true, message = "已删除模块「$name」")
    }

    private data class ModuleHeaderMeta(val name: String = "", val desc: String = "", val author: String = "")

    private fun parseModuleHeaderMeta(text: String): ModuleHeaderMeta {
        var name = ""
        var desc = ""
        var author = ""
        for (raw in text.lineSequence().take(40)) {
            val line = raw.trim()
            if (line.startsWith("#!name=", ignoreCase = true)) {
                name = line.substringAfter('=').trim()
            } else if (line.startsWith("#!desc=", ignoreCase = true)) {
                desc = line.substringAfter('=').trim()
            } else if (line.startsWith("#!author=", ignoreCase = true)) {
                author = line.substringAfter('=').trim()
            } else if (line.startsWith("[") && line.endsWith("]")) {
                break
            }
        }
        return ModuleHeaderMeta(name, desc, author)
    }

    private suspend fun editActiveProfile(edit: (String) -> String): CoreStatus = lifecycleMutex.withLock {
        val active = requireProfileStore().activeProfile()
        commitProfileLocked(active, edit(requireProfileStore().readYaml(active.id)))
        statusSnapshot()
    }

    suspend fun syncMitmTrust(): MitmTrustStatus = lifecycleMutex.withLock {
        val client = ensureReadyLocked()
        val trust = MitmTrustChecker.probe(client)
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
            runCatching { syncWatchesLocked(client) }
            OperationResult(ok = true, message = "本地代理已启动：${serving.joinToString("、") { it.address }}")
        } catch (t: Throwable) {
            _status.update { it.copy(localProxy = VpnRunState.ERROR) }
            rpc?.takeIf { it.isOpen() && initialized.get() }?.let { runCatching { stopEngineLocked(it) } }
            throw t
        }
    }

    suspend fun stopLocalProxy(): OperationResult = lifecycleMutex.withLock {
        val client = rpc?.takeIf { it.isOpen() && initialized.get() }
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
            runCatching { syncWatchesLocked(client) }
            runCatching { client.call("core.releaseMemory") }
        }
        OperationResult(ok = true, message = "本地代理已停止")
    }

    /** Whether the engine runs for the VPN, which then also decides when it stops. */
    private val vpnHoldsEngine: Boolean
        get() = _status.value.state == VpnRunState.RUNNING

    private suspend fun startEngineLocked(client: JsonRpcClient) {
        if (!vpnHoldsEngine) client.call("engine.start", JsonObject(emptyMap()))
        refreshEngineLocked(client)
    }

    /** `engine.stop` would leave the VPN's TUN open with nothing behind it. */
    private suspend fun stopEngineLocked(client: JsonRpcClient) {
        if (vpnHoldsEngine) return
        client.call("engine.stop")
        refreshEngineLocked(client)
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
            runCatching { refreshEngineLocked(client) }
            ensureTrafficWatchLocked(client)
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
        if (_status.value.state == VpnRunState.STOPPED) return@withLock statusSnapshot()
        _status.update { it.copy(state = VpnRunState.STOPPING) }
        val client = rpc?.takeIf { it.isOpen() && initialized.get() }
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
                runCatching { refreshEngineLocked(client) }
            }
            runCatching { syncWatchesLocked(client) }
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
        val root = runCatching { LosslessYamlNodeEditor.parseRootMapStrict(readActiveProfileYaml()) }
        val dns = root.getOrNull()?.get("dns") as? Map<*, *>
        runCatching { readyClient() }
        val server = helloInfo?.get("server") as? JsonObject
        return SettingsState(
            settings = settings(),
            dnsMode = DnsMode.fromWire(dns?.get("enhanced-mode")?.toString()),
            yamlParseError = root.exceptionOrNull()?.message,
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

    fun setHistoryLimits(maxRequests: Int, maxDns: Int): OperationResult {
        val saved = requireSettingsStore().update { it.copy(maxRequests = maxRequests, maxDns = maxDns) }
        updateCounts(observability.setLimits(saved.maxRequests, saved.maxDns))
        return OperationResult(ok = true, message = "历史记录上限已更新")
    }

    fun setThemeMode(mode: ThemeMode): OperationResult {
        requireSettingsStore().update { it.copy(themeMode = mode) }
        return OperationResult(ok = true, message = "外观已设为「${mode.label}」")
    }

    fun savePerAppConfig(config: PerAppConfig): CoreSettings =
        requireSettingsStore().update { it.copy(perApp = config) }

    suspend fun setDnsMode(mode: DnsMode): OperationResult = lifecycleMutex.withLock {
        val active = requireProfileStore().activeProfile()
        val updated = YamlConfigEditor.setDnsMode(requireProfileStore().readYaml(active.id), mode)
        val warnings = commitProfileLocked(active, updated)
        OperationResult(ok = true, message = "DNS 模式已切换为 ${mode.label}", warnings = warnings)
    }

    suspend fun resetTraffic(): OperationResult {
        readyClient().call("traffic.reset")
        _traffic.value = TrafficSnapshot(timestampMs = System.currentTimeMillis())
        return OperationResult(ok = true, message = "流量统计已重置")
    }

    fun clearHistory() = updateCounts(observability.clearHistory())

    /** The log is always recorded; the open log page also gets the debug lines. */
    fun setLogWatch(enabled: Boolean) {
        if (logPageOpen.getAndSet(enabled) != enabled) syncWatchesAsync()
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
            if (!client.isOpen() || !configRunning) return@launch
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
    }

    private fun syncWatchesAsync(releaseMemory: Boolean = false) {
        scope.launch {
            lifecycleMutex.withLock {
                val client = rpc ?: return@withLock
                if (!client.isOpen() || !initialized.get()) return@withLock
                runCatching { syncWatchesLocked(client) }
                    .onFailure { Log.w(TAG, "Updating subscriptions failed: ${it.message}") }
                // Visibility may have changed again while this waited for the lock.
                if (releaseMemory && !uiVisible.get()) {
                    runCatching { client.call("core.releaseMemory") }
                }
            }
        }
    }

    /** Brings every subscription in line with the current state, whatever order changes came in. */
    private suspend fun syncWatchesLocked(client: JsonRpcClient) {
        ensureDnsWatchLocked(client)
        ensureConnectionWatchLocked(client, counters = uiVisible.get())
        ensureTrafficWatchLocked(client)
        ensureLogWatchLocked(client)
        if (engineStream == null && configRunning) refreshEngineLocked(client)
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

    /** A text this app cannot read goes to the core as it is: whether it loads is for the core to say. */
    private fun guardedYaml(yaml: String): String = try {
        YamlMemoryGuard.applyConservativeMitmLimits(yaml, YamlMemoryGuard.limitsFor(settings().memoryBudget))
    } catch (_: YamlParseException) {
        yaml
    }

    private suspend fun readyClient(): JsonRpcClient = lifecycleMutex.withLock { ensureReadyLocked() }

    /**
     * The single way to a usable client: core started, session open, `core.init` done and, once per
     * process, the active profile applied. A failed first apply is retried only when a caller really
     * needs a running configuration ([requireConfig]); the editing screens have to work without one,
     * since that is where a broken profile gets fixed.
     */
    private suspend fun ensureReadyLocked(requireConfig: Boolean = false): JsonRpcClient {
        val client = ensureRpcLocked()
        if (!initialized.get()) {
            baselineRssBytes = readRssBytes()
            client.call(
                "core.init",
                buildJsonObject {
                    put("home", concordHomeDir().absolutePath)
                    put("sdkInt", Build.VERSION.SDK_INT)
                },
            )
            initialized.set(true)
            Log.i(TAG, "core.init succeeded, baseline RSS ${baselineRssBytes / 1024} KiB")
        }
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
        runCatching { syncWatchesLocked(client) }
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

    /** Subscribing answers with the current state, so this also returns only once it is known. */
    private suspend fun refreshEngineLocked(client: JsonRpcClient) {
        engineStream?.cancel()
        engineStream = null
        fun publish(event: Any?) {
            val status = event as? JsonObject ?: return
            val engine: EngineInfo = EngineParser.parseEngine(status, configuredListeners)
            _status.update { it.copy(engine = engine) }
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
        // Subscriptions die with their session.
        connectionStream = null
        dnsStream = null
        trafficStream = null
        logStream = null
        engineStream = null
        rpc?.close()
        rpc = null
        try {
            helloInfo = client.openAndHello()
        } catch (t: Throwable) {
            client.close()
            throw t
        }
        rpc = client
        // Before anything else, so that the start itself is on record.
        runCatching { ensureLogWatchLocked(client) }.onFailure { Log.w(TAG, "log.watch failed: ${it.message}") }
        Log.i(TAG, "core.hello succeeded: ${helloInfo?.get("server")}")
        return client
    }

    private suspend fun applyOnceLocked(
        client: JsonRpcClient,
        profileId: String?,
        rawYaml: String,
        profileName: String,
    ): List<CoreWarning> {
        val effectiveFile = effectiveProfileFile()
        val bytes = guardedYaml(rawYaml).toByteArray(Charsets.UTF_8)
        effectiveFile.writeBytes(bytes)
        val sha256 = sha256Hex(bytes)

        val trust = MitmTrustChecker.probe(client)
        trustedCa = if (trust.trusted) trust.fingerprint.orEmpty() else ""
        val savedSelections = profileId?.let(requireProfileStore()::getSelections).orEmpty()
        val settings = settings()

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
                    put("options", buildJsonObject {
                        mitmOptions().toJson().forEach { (key, value) -> put(key, value) }
                        put("memoryWatchdog", true)
                        put("memoryLimit", YamlMemoryGuard.watchdogLimitBytes(settings.memoryBudget, baselineRssBytes))
                        put("memorySafetyMargin", YamlMemoryGuard.watchdogMarginBytes(settings.memoryBudget))
                    })
                })
            })
        }
        val result = client.call("config.apply", applyParams, APPLY_TIMEOUT_MS).jsonObject
        configRunning = true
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

        val root = runCatching { LosslessYamlNodeEditor.parseRootMapStrict(rawYaml) }.getOrNull()
        EngineParser.processModeOverride(root)?.let { processMode ->
            runCatching { client.call("config.patch", buildJsonObject { put("findProcessMode", processMode) }) }
                .onFailure { Log.w(TAG, "findProcessMode failed: ${it.message}") }
        }
        configuredListeners = EngineParser.configuredListeners(general, root)
        publishWarnings(warnings)
        _status.update {
            it.copy(
                profileName = profileName,
                mode = mode,
                mitmTrusted = trust.trusted,
                ipv6 = ipv6,
                lastError = null,
            )
        }
        runCatching { refreshEngineLocked(client) }.onFailure { Log.w(TAG, "engine.state failed: ${it.message}") }
        return warnings.take(MAX_WARNINGS)
    }

    private suspend fun ensureConnectionWatchLocked(client: JsonRpcClient, counters: Boolean) {
        if (connectionStream != null && connectionCountersEnabled == counters) return
        connectionStream?.cancel()
        connectionStream = null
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
                        // A newer subscription may already have replaced the one that fell behind.
                        if (rpc !== client || !client.isOpen()) return@withLock
                        connectionStream?.cancel()
                        connectionStream = null
                        runCatching { ensureConnectionWatchLocked(client, uiVisible.get()) }
                            .onFailure { Log.w(TAG, "Resubscribing failed: ${it.message}") }
                    }
                }
            },
        )
        connectionCountersEnabled = counters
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

    /** Interval 0 means no subscription: nobody looks at the numbers. */
    private suspend fun ensureTrafficWatchLocked(client: JsonRpcClient) {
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

    private suspend fun ensureLogWatchLocked(client: JsonRpcClient) {
        val level = if (logPageOpen.get() && uiVisible.get()) "debug" else "info"
        if (logStream != null && level == logLevel) return
        logStream?.cancel()
        logStream = null
        logLevel = level
        logStream = client.subscribe(
            method = "log.watch",
            params = buildJsonObject {
                put("level", level)
                // The page filters by itself, so the profile's own `log-level` must not hide lines.
                put("ignoreLogLevel", true)
                put("maxBatchMs", if (level == "debug") 250 else 2_000)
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

    private fun updateCounts(newCounts: ObservabilityStore.Counts) {
        _counts.value = newCounts
    }

    private fun sha256Hex(bytes: ByteArray): String {
        val digest = MessageDigest.getInstance("SHA-256").digest(bytes)
        return digest.joinToString("") { "%02x".format(it) }
    }
}
