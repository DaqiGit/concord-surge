package io.concordsurge.core.runtime

import android.content.Context
import android.os.Build
import android.os.Debug
import android.util.Log
import io.concordsurge.core.config.LosslessYamlNodeEditor
import io.concordsurge.core.config.ProfileStore
import io.concordsurge.core.config.SubscriptionFetcher
import io.concordsurge.core.config.YamlConfigEditor
import io.concordsurge.core.config.YamlMemoryGuard
import io.concordsurge.core.config.YamlRuleEditor
import io.concordsurge.core.jni.ConcordNative
import io.concordsurge.core.jni.ConcordPlatformHost
import io.concordsurge.core.mitm.MitmTrustChecker
import io.concordsurge.core.observability.ObservabilityStore
import io.concordsurge.core.rpc.JsonRpcClient
import io.concordsurge.core.rpc.RpcException
import io.concordsurge.core.rpc.StreamHandle
import io.concordsurge.shared.model.CoreStatus
import io.concordsurge.shared.model.CoreWarning
import io.concordsurge.shared.model.DecodeLinksResult
import io.concordsurge.shared.model.MemorySnapshot
import io.concordsurge.shared.model.MitmConfigState
import io.concordsurge.shared.model.MitmTrustStatus
import io.concordsurge.shared.model.NodeEditData
import io.concordsurge.shared.model.OperationResult
import io.concordsurge.shared.model.ProfileItem
import io.concordsurge.shared.model.ProfileListResult
import io.concordsurge.shared.model.ProfileMeta
import io.concordsurge.shared.model.ProxyMode
import io.concordsurge.shared.model.ProxyOverview
import io.concordsurge.shared.model.RpcCallResult
import io.concordsurge.shared.model.RulesOverview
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

    private val delayRuns = ConcurrentHashMap<String, StreamHandle>()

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
            requireProfileStore()
        }
    }

    private fun requireContext(): Context =
        checkNotNull(appContext) { "CoreRuntime.attachContext must be called first" }

    private fun concordHomeDir(): File = File(requireContext().filesDir, "concord").apply { mkdirs() }

    private fun profilesDir(): File = File(concordHomeDir(), "profiles").apply { mkdirs() }

    private fun tmpDir(): File = File(concordHomeDir(), "tmp").apply { mkdirs() }

    private fun effectiveProfileFile(): File = File(profilesDir(), "active.effective.yaml")

    private fun requireProfileStore(): ProfileStore {
        val existing = profileStore
        if (existing != null) return existing
        return synchronized(this) {
            profileStore ?: ProfileStore(profilesDir()).also { profileStore = it }
        }
    }

    fun getProfileMeta(): ProfileMeta = requireProfileStore().activeProfileMeta()

    fun readActiveProfileYaml(): String = requireProfileStore().readActiveYaml()

    fun readProfileYaml(profileId: String): String = requireProfileStore().readYaml(profileId)

    fun getMitmConfig(): MitmConfigState =
        YamlConfigEditor.readMitmConfigFromYaml(readActiveProfileYaml())

    fun listProfiles(): ProfileListResult {
        val (activeId, profiles) = requireProfileStore().listProfiles()
        return ProfileListResult(activeId = activeId, profiles = profiles)
    }

    suspend fun ensureInitialized(): CoreStatus = lifecycleMutex.withLock {
        val store = requireProfileStore()
        val client = ensureRpcLocked()
        if (!initialized.get()) {
            val initParams = buildJsonObject {
                put("home", concordHomeDir().absolutePath)
                put("sdkInt", Build.VERSION.SDK_INT)
            }
            client.call("core.init", initParams)
            initialized.set(true)
            val active = store.activeProfile()
            applyProfileLocked(client, active.id, store.readYaml(active.id), active.name)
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
            val store = requireProfileStore()
            val active = store.activeProfile()
            val updated = store.updateProfileYaml(
                profileId = active.id,
                yamlContent = yamlContent,
                newName = name.trim().ifEmpty { active.name },
            )
            val client = ensureInitializedClientNoApplyLocked()
            applyProfileLocked(client, updated.id, yamlContent, updated.name)
            ensureDnsWatchLocked(client)
            ensureConnectionWatchLocked(client, counters = uiVisible.get())
            _status.value
        }

    // ---- Stage 3 Multi-Profile & Subscription Management ----

    suspend fun createBlankProfile(name: String): ProfileListResult = lifecycleMutex.withLock {
        val store = requireProfileStore()
        val yaml = ProfileStore.blankProfileYaml()
        val created = store.createProfile(
            name = name.trim().ifEmpty { "新建配置.yaml" },
            yamlContent = yaml,
            sourceUrl = null,
            activate = true,
        )
        val client = ensureInitializedClientNoApplyLocked()
        applyProfileLocked(client, created.id, yaml, created.name)
        inspectProfileLocked(client, created.id, yaml)
        listProfiles()
    }

    suspend fun importLocalProfile(name: String, yamlContent: String): OperationResult =
        lifecycleMutex.withLock {
            val store = requireProfileStore()
            val client = ensureInitializedClientNoApplyLocked()
            val issues = validateConfigYamlLocked(client, yamlContent)
            if (issues.isNotEmpty()) {
                return@withLock OperationResult(
                    ok = false,
                    message = "配置校验失败：\n${issues.take(5).joinToString("\n")}",
                )
            }
            val created = store.createProfile(
                name = name.trim().ifEmpty { "导入配置.yaml" },
                yamlContent = yamlContent,
                sourceUrl = null,
                activate = true,
            )
            val warnings = applyProfileLocked(client, created.id, yamlContent, created.name)
            inspectProfileLocked(client, created.id, yamlContent)
            OperationResult(ok = true, message = "已导入并应用「${created.name}」", warnings = warnings, data = created.id)
        }

    suspend fun importSubscription(name: String, url: String): OperationResult =
        lifecycleMutex.withLock {
            val cleanUrl = url.trim()
            if (cleanUrl.isEmpty()) {
                return@withLock OperationResult(ok = false, message = "订阅地址不能为空")
            }
            val raw = try {
                SubscriptionFetcher.download(cleanUrl)
            } catch (t: Throwable) {
                return@withLock OperationResult(ok = false, message = t.message ?: "订阅下载失败")
            }

            val client = ensureInitializedClientNoApplyLocked()
            val finalYaml = try {
                resolveSubscriptionYamlLocked(client, raw)
            } catch (t: Throwable) {
                return@withLock OperationResult(ok = false, message = t.message ?: "订阅解析失败")
            }

            val issues = validateConfigYamlLocked(client, finalYaml)
            if (issues.isNotEmpty()) {
                return@withLock OperationResult(
                    ok = false,
                    message = "订阅配置校验失败：\n${issues.take(5).joinToString("\n")}",
                )
            }

            val store = requireProfileStore()
            val derivedName = name.trim().ifEmpty {
                runCatching { java.net.URL(cleanUrl).host.ifBlank { "订阅配置" } }.getOrDefault("订阅配置")
            }
            val created = store.createProfile(
                name = derivedName,
                yamlContent = finalYaml,
                sourceUrl = cleanUrl,
                activate = true,
            )
            val warnings = applyProfileLocked(client, created.id, finalYaml, created.name)
            inspectProfileLocked(client, created.id, finalYaml)
            OperationResult(ok = true, message = "订阅已导入并生效", warnings = warnings, data = created.id)
        }

    suspend fun updateSubscription(profileId: String): OperationResult = lifecycleMutex.withLock {
        val store = requireProfileStore()
        val (_, profiles) = store.listProfiles()
        val target = profiles.firstOrNull { it.id == profileId }
            ?: return@withLock OperationResult(ok = false, message = "未找到配置")
        val url = target.sourceUrl?.takeIf { it.isNotBlank() }
            ?: return@withLock OperationResult(ok = false, message = "该配置没有绑定远程订阅地址")

        val raw = try {
            SubscriptionFetcher.download(url)
        } catch (t: Throwable) {
            return@withLock OperationResult(ok = false, message = t.message ?: "订阅更新失败")
        }

        val client = ensureInitializedClientNoApplyLocked()
        val finalYaml = try {
            resolveSubscriptionYamlLocked(client, raw)
        } catch (t: Throwable) {
            return@withLock OperationResult(ok = false, message = t.message ?: "订阅解析失败")
        }

        val issues = validateConfigYamlLocked(client, finalYaml)
        if (issues.isNotEmpty()) {
            return@withLock OperationResult(
                ok = false,
                message = "新订阅校验失败，已保留原配置：\n${issues.take(5).joinToString("\n")}",
            )
        }

        val updated = store.updateProfileYaml(profileId, finalYaml)
        inspectProfileLocked(client, updated.id, finalYaml)
        val warnings = if (updated.active) {
            applyProfileLocked(client, updated.id, finalYaml, updated.name)
        } else {
            emptyList()
        }
        OperationResult(ok = true, message = "订阅「${updated.name}」已更新", warnings = warnings)
    }

    suspend fun switchProfile(profileId: String): OperationResult = lifecycleMutex.withLock {
        val store = requireProfileStore()
        val target = try {
            store.switchActive(profileId)
        } catch (t: Throwable) {
            return@withLock OperationResult(ok = false, message = t.message ?: "切换配置失败")
        }
        val yaml = store.readYaml(target.id)
        val client = ensureInitializedClientNoApplyLocked()
        val warnings = applyProfileLocked(client, target.id, yaml, target.name)
        inspectProfileLocked(client, target.id, yaml)
        OperationResult(ok = true, message = "已切换到「${target.name}」", warnings = warnings)
    }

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
        val store = requireProfileStore()
        val wasActive = store.activeProfile().id == profileId
        val nextActiveId = try {
            store.delete(profileId)
        } catch (t: Throwable) {
            return@withLock OperationResult(ok = false, message = t.message ?: "删除失败")
        }
        if (wasActive) {
            val next = store.activeProfile()
            val yaml = store.readYaml(nextActiveId)
            val client = ensureInitializedClientNoApplyLocked()
            val warnings = applyProfileLocked(client, next.id, yaml, next.name)
            return@withLock OperationResult(ok = true, message = "已删除并切换到「${next.name}」", warnings = warnings)
        }
        OperationResult(ok = true, message = "已删除配置")
    }

    suspend fun saveProfileYamlById(profileId: String, yamlContent: String): OperationResult =
        lifecycleMutex.withLock {
            val store = requireProfileStore()
            val client = ensureInitializedClientNoApplyLocked()
            val issues = validateConfigYamlLocked(client, yamlContent)
            if (issues.isNotEmpty()) {
                return@withLock OperationResult(
                    ok = false,
                    message = "配置校验失败：\n${issues.take(5).joinToString("\n")}",
                )
            }
            val updated = store.updateProfileYaml(profileId, yamlContent)
            inspectProfileLocked(client, updated.id, yamlContent)
            val warnings = if (updated.active) {
                applyProfileLocked(client, updated.id, yamlContent, updated.name)
            } else {
                emptyList()
            }
            OperationResult(ok = true, message = "已保存「${updated.name}」", warnings = warnings)
        }

    // ---- Stage 3 Policy Groups, Delay Testing & Lossless Node CRUD ----

    suspend fun getProxyOverview(): ProxyOverview {
        val client = ensureInitializedClientLockedSafe()
        val groupsObj = runCatching { client.call("proxy.groups", JsonObject(emptyMap())).jsonObject }.getOrNull()
        val statesObj = runCatching { client.call("proxy.states", JsonObject(emptyMap())).jsonObject }.getOrNull()
        return ProxyRpcParser.parseProxyOverview(groupsObj, statesObj, readActiveProfileYaml())
    }

    suspend fun selectProxy(groupName: String, proxyName: String): OperationResult {
        return try {
            val client = ensureInitializedClientLockedSafe()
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
            val client = ensureInitializedClientLockedSafe()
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
        return try {
            val client = ensureInitializedClientLockedSafe()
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
                                delayRuns.remove(runId)?.cancel()
                                onResult("", 0, true)
                            }

                            null -> Unit
                        }
                    }
                },
                onResync = {
                    delayRuns.remove(runId)
                    onResult("", 0, true)
                },
            )
            delayRuns[runId] = handle
            OperationResult(ok = true, data = runId)
        } catch (t: Throwable) {
            onResult("", 0, true)
            OperationResult(ok = false, message = t.message ?: "启动并发测速失败")
        }
    }

    fun cancelDelayRun(runId: String) {
        delayRuns.remove(runId)?.cancel()
    }

    fun getNodeEditData(nodeName: String): NodeEditData =
        LosslessYamlNodeEditor.getNodeEditData(readActiveProfileYaml(), nodeName)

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
            val client = ensureInitializedClientLockedSafe()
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
            val client = ensureInitializedClientLockedSafe()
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
        val client = ensureInitializedClientLockedSafe()
        val ruleListObj = runCatching { client.call("rule.list", JsonObject(emptyMap())).jsonObject }.getOrNull()
        val activeRules = ProxyRpcParser.parseActiveRules(ruleListObj)
        val yaml = readActiveProfileYaml()
        val yamlRules = YamlRuleEditor.listRules(yaml)
        val yamlGroups = LosslessYamlNodeEditor.extractGroupNames(yaml)
        val targets = (yamlGroups + listOf("DIRECT", "REJECT", "REJECT-DROP")).distinct()
        return RulesOverview(
            activeRules = activeRules,
            yamlRules = yamlRules,
            availableTargets = targets,
        )
    }

    suspend fun saveRulesList(rules: List<String>): OperationResult = lifecycleMutex.withLock {
        val store = requireProfileStore()
        val active = store.activeProfile()
        val currentYaml = store.readYaml(active.id)
        val updatedYaml = YamlRuleEditor.replaceRules(currentYaml, rules)
        validateAndApplyConfigLocked(active, updatedYaml, "已保存 ${rules.size} 条规则并生效")
    }

    // ---- Stage 2 Helpers ----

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
        val store = requireProfileStore()
        val client = ensureRpcLocked()
        if (!initialized.get()) {
            val initParams = buildJsonObject {
                put("home", concordHomeDir().absolutePath)
                put("sdkInt", Build.VERSION.SDK_INT)
            }
            client.call("core.init", initParams)
            initialized.set(true)
            val active = store.activeProfile()
            applyProfileLocked(client, active.id, store.readYaml(active.id), active.name)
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

    // ---- Internal Locked Helpers ----

    private suspend fun validateAndApplyNodeUpdateLocked(
        active: ProfileItem,
        updatedYaml: String,
        proxiesToValidate: List<LinkedHashMap<String, Any?>>,
        successMessage: String,
    ): OperationResult {
        val client = ensureInitializedClientNoApplyLocked()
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
        val client = ensureInitializedClientNoApplyLocked()
        val configIssues = validateConfigYamlLocked(client, updatedYaml)
        if (configIssues.isNotEmpty()) {
            return OperationResult(
                ok = false,
                message = "配置校验失败：\n${configIssues.take(5).joinToString("\n")}",
            )
        }
        val store = requireProfileStore()
        store.updateProfileYaml(active.id, updatedYaml)
        val warnings = applyProfileLocked(client, active.id, updatedYaml, active.name)
        inspectProfileLocked(client, active.id, updatedYaml)
        return OperationResult(ok = true, message = successMessage, warnings = warnings)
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
        tmpFile.writeText(YamlMemoryGuard.applyConservativeMitmLimits(yamlContent))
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
            val store = requireProfileStore()
            val active = store.activeProfile()
            applyProfileLocked(client, active.id, store.readYaml(active.id), active.name)
        }
        return client
    }

    private suspend fun ensureInitializedClientNoApplyLocked(): JsonRpcClient {
        val client = ensureRpcLocked()
        if (!initialized.get()) {
            val initParams = buildJsonObject {
                put("home", concordHomeDir().absolutePath)
                put("sdkInt", Build.VERSION.SDK_INT)
            }
            client.call("core.init", initParams)
            initialized.set(true)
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
        profileId: String,
        rawYaml: String,
        profileName: String,
    ): List<CoreWarning> {
        val guardedYaml = YamlMemoryGuard.applyConservativeMitmLimits(rawYaml)
        val effectiveFile = effectiveProfileFile()
        val bytes = guardedYaml.toByteArray(Charsets.UTF_8)
        effectiveFile.writeBytes(bytes)
        val sha256 = sha256Hex(bytes)

        val trust = MitmTrustChecker.probe(client)
        val trustedCaFingerprint = if (trust.trusted) trust.fingerprint.orEmpty() else ""
        val savedSelections = requireProfileStore().getSelections(profileId)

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
        return warnings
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
