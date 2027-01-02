package io.concordsurge.core.ipc

import android.app.Service
import android.content.Intent
import android.net.VpnService
import android.os.IBinder
import android.os.RemoteCallbackList
import android.util.Log
import io.concordsurge.core.controller.ControllerRuntime
import io.concordsurge.core.runtime.CoreRuntime
import io.concordsurge.core.service.ConcordVpnService
import io.concordsurge.shared.ipc.ICoreCallback
import io.concordsurge.shared.ipc.ICoreService
import io.concordsurge.shared.ipc.LargeText
import io.concordsurge.shared.model.BackupCreateResult
import io.concordsurge.shared.model.BackupRestoreResult
import io.concordsurge.shared.model.ControllerState
import io.concordsurge.shared.model.CoreStatus
import io.concordsurge.shared.model.DecodeLinksResult
import io.concordsurge.shared.model.DnsConfigState
import io.concordsurge.shared.model.DnsFilterMode
import io.concordsurge.shared.model.DnsMode
import io.concordsurge.shared.model.Ipv6Mode
import io.concordsurge.shared.model.LanProxyConfig
import io.concordsurge.shared.model.MemoryBudget
import io.concordsurge.shared.model.MemorySnapshot
import io.concordsurge.shared.model.MitmAdvancedUpdateRequest
import io.concordsurge.shared.model.MitmConfigState
import io.concordsurge.shared.model.MitmModuleArgumentsState
import io.concordsurge.shared.model.MitmModuleViewInfo
import io.concordsurge.shared.model.MitmModulesOverview
import io.concordsurge.shared.model.MitmRewriteConfig
import io.concordsurge.shared.model.MitmTrustStatus
import io.concordsurge.shared.model.NetworkScriptsOverview
import io.concordsurge.shared.model.NodeEditData
import io.concordsurge.shared.model.OperationResult
import io.concordsurge.shared.model.PendingSubscriptionUpdatePreview
import io.concordsurge.shared.model.PerAppConfig
import io.concordsurge.shared.model.PerAppMode
import io.concordsurge.shared.model.ProfileHistoryDiff
import io.concordsurge.shared.model.ProfileHistoryListResult
import io.concordsurge.shared.model.ProfileListResult
import io.concordsurge.shared.model.ProfileMeta
import io.concordsurge.shared.model.ProviderListResult
import io.concordsurge.shared.model.ProxyGroupEditData
import io.concordsurge.shared.model.ProxyMode
import io.concordsurge.shared.model.ProxyOverview
import io.concordsurge.shared.model.QuicBlockMode
import io.concordsurge.shared.model.RejectDropMode
import io.concordsurge.shared.model.RequestFilterMode
import io.concordsurge.shared.model.RpcCallResult
import io.concordsurge.shared.model.RulesOverview
import io.concordsurge.shared.model.SettingsState
import io.concordsurge.shared.model.SharedJson
import io.concordsurge.shared.model.StormMatcherRules
import io.concordsurge.shared.model.SubscriptionAutoUpdateMode
import io.concordsurge.shared.model.TailscaleConfig
import io.concordsurge.shared.model.TailscaleOverview
import io.concordsurge.shared.model.TailscalePingResult
import io.concordsurge.shared.model.ThemeMode
import io.concordsurge.shared.model.ThemePalette
// --- Package B ---
import io.concordsurge.shared.model.UsageStatsReport
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
import kotlinx.serialization.encodeToString

/**
 * Bound IPC service running inside `android:process=":core"`, exposing control,
 * observability ring-buffer queries, MITM trust sync, lossless YAML node/rule CRUD,
 * multi-profile & subscription management, streaming delay tests, generic JSON-RPC
 * forwarding, and pipe-based large payload streaming to the `:app` UI process.
 */
class CoreIpcService : Service() {

    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
    private val callbacks = RemoteCallbackList<ICoreCallback>()
    private val codec = SharedJson.codec

    /** Answers with the core status; a failure is reported in its `lastError`. */
    private fun statusCall(block: suspend () -> CoreStatus): String = runBlocking(Dispatchers.IO) {
        codec.encodeToString(
            runCatching { block() }.getOrElse { CoreRuntime.statusWithError(describe(it)) },
        )
    }

    /** Binder only carries a handful of exception types; any other one would kill this process. */
    private fun operation(block: suspend () -> OperationResult): String = runBlocking(Dispatchers.IO) {
        codec.encodeToString(
            runCatching { block() }.getOrElse { OperationResult(ok = false, message = describe(it)) },
        )
    }

    private fun profileList(block: suspend () -> ProfileListResult): String = runBlocking(Dispatchers.IO) {
        codec.encodeToString(runCatching { block() }.getOrElse { ProfileListResult(error = describe(it)) })
    }

    private inline fun <reified T> query(fallback: T, crossinline block: suspend () -> T): String =
        runBlocking(Dispatchers.IO) {
            codec.encodeToString(
                runCatching { block() }.getOrElse {
                    Log.w(TAG, "IPC query failed: ${it.message}")
                    fallback
                },
            )
        }

    private fun describe(error: Throwable): String {
        Log.w(TAG, "IPC operation failed", error)
        return error.message?.takeIf { it.isNotBlank() } ?: error.javaClass.simpleName
    }

    private val binder = object : ICoreService.Stub() {
        override fun registerCallback(callback: ICoreCallback?) {
            callback ?: return
            callbacks.register(callback)
            val counts = CoreRuntime.counts.value
            runCatching {
                callback.onStatusChanged(codec.encodeToString(CoreRuntime.statusSnapshot()))
                callback.onTrafficUpdated(codec.encodeToString(CoreRuntime.traffic.value))
                callback.onObservabilityChanged(
                    counts.activeConnections,
                    counts.recentRequests,
                    counts.recentDns,
                    counts.requestsRevision,
                    counts.dnsRevision,
                    counts.statsRevision,
                )
            }
        }

        override fun unregisterCallback(callback: ICoreCallback?) {
            if (callback != null) callbacks.unregister(callback)
        }

        override fun setUiVisible(visible: Boolean) {
            CoreRuntime.setUiVisible(visible)
            if (visible && callbacks.registeredCallbackCount > 0) {
                scope.launch { pushForegroundSnapshot() }
            }
        }

        override fun getStatusJson(): String = codec.encodeToString(CoreRuntime.statusSnapshot())

        override fun getMemorySnapshotJson(): String = query(MemorySnapshot()) { CoreRuntime.getMemorySnapshot() }

        override fun startVpn(): String = statusCall {
            check(VpnService.prepare(this@CoreIpcService) == null) { "尚未授权 VPN" }
            ConcordVpnService.startService(this@CoreIpcService)
            CoreRuntime.statusSnapshot()
        }

        override fun startLocalProxy(): String = operation {
            val result = CoreRuntime.startLocalProxy()
            if (result.ok) {
                runCatching { ConcordVpnService.holdLocalProxy(this@CoreIpcService) }.onFailure {
                    CoreRuntime.stopLocalProxy()
                    throw it
                }
            }
            result
        }

        override fun stopLocalProxy(): String = operation {
            CoreRuntime.stopLocalProxy().also { ConcordVpnService.releaseIfIdle() }
        }

        override fun setMixedPort(port: Int): String = operation { CoreRuntime.setMixedPort(port) }

        override fun getWarningsJson() = LargeText(codec.encodeToString(CoreRuntime.getWarnings()))

        override fun stopVpn(): String = statusCall {
            ConcordVpnService.requestStop()
            CoreRuntime.statusSnapshot()
        }

        override fun getProfileMetaJson(): String = query(ProfileMeta()) { CoreRuntime.getProfileMeta() }

        override fun saveAndApplyProfile(name: String, yamlContent: LargeText): String =
            statusCall { CoreRuntime.saveAndApplyProfile(name, yamlContent.value) }

        override fun setMode(mode: String): String = statusCall { CoreRuntime.setMode(ProxyMode.fromWire(mode)) }

        override fun setMitmCapture(enabled: Boolean): String = statusCall { CoreRuntime.setMitmCapture(enabled) }

        override fun releaseMemory(): String = query(MemorySnapshot()) {
            CoreRuntime.releaseMemory()
            CoreRuntime.getMemorySnapshot()
        }

        override fun queryRequestsFilteredJson(query: String?, filterMode: String?, limit: Int, offset: Int): LargeText {
            val (mode, excluded) = RequestFilterMode.decodeFilterSpec(filterMode)
            return LargeText(
                codec.encodeToString(
                    CoreRuntime.observability.queryRequestsFiltered(
                        query = query.orEmpty(),
                        filterMode = mode,
                        excludedModes = excluded,
                        limit = limit,
                        offset = offset,
                    ),
                ),
            )
        }

        override fun getRequestByIdJson(id: Long): String =
            CoreRuntime.observability.getRequestById(id)?.let { codec.encodeToString(it) }.orEmpty()

        override fun getDnsByIdsJson(ids: LongArray?) =
            LargeText(codec.encodeToString(CoreRuntime.observability.getDnsByIds(ids ?: LongArray(0))))

        override fun queryDnsFilteredJson(query: String?, filterMode: String?, limit: Int, offset: Int) =
            LargeText(
                codec.encodeToString(
                    CoreRuntime.observability.queryDnsFiltered(
                        query = query.orEmpty(),
                        filterMode = DnsFilterMode.fromWire(filterMode),
                        limit = limit,
                        offset = offset,
                    ),
                ),
            )

        override fun closeConnection(id: Long): String =
            query(RpcCallResult(ok = false)) { CoreRuntime.closeConnection(id) }

        override fun clearObservabilityHistory() = CoreRuntime.clearHistory()

        override fun getPolicyStatsJson() =
            LargeText(codec.encodeToString(CoreRuntime.getPolicyStatsSnapshot(includeDetails = true)))

        override fun getPolicyStatsSummaryJson() =
            LargeText(codec.encodeToString(CoreRuntime.getPolicyStatsSnapshot(includeDetails = false)))

        override fun resetPolicyStats() = CoreRuntime.resetPolicyStats()

        override fun syncMitmTrustJson(): String = getMitmTrustJson(true)

        override fun getMitmTrustJson(forceRefresh: Boolean): String = runBlocking(Dispatchers.IO) {
            codec.encodeToString(
                runCatching { CoreRuntime.syncMitmTrust(forceRefresh = forceRefresh) }
                    .getOrElse { MitmTrustStatus(error = describe(it)) },
            )
        }

        override fun getStormMatcherRulesJson() = LargeText(
            query(StormMatcherRules()) { CoreRuntime.getStormMatcherRules() },
        )

        override fun prependRuleAndApply(ruleLine: String?): String =
            statusCall { CoreRuntime.prependRuleAndApply(ruleLine.orEmpty()) }

        override fun addTemporaryRuleJson(ruleLine: String?): String =
            operation { CoreRuntime.addTemporaryRule(ruleLine.orEmpty()) }

        override fun bypassAppInPerAppJson(packageName: String?): String =
            operation { CoreRuntime.bypassAppInPerApp(packageName.orEmpty()) }

        override fun getMitmConfigJson(): String = query(MitmConfigState()) { CoreRuntime.getMitmConfig() }

        override fun updateMitmConfigAndApply(
            enable: Boolean,
            decryptTls: Boolean,
            caFingerprint: String?,
            hostnames: Array<out String>?,
        ): String = statusCall {
            CoreRuntime.updateMitmConfigAndApply(
                enable = enable,
                decryptTls = decryptTls,
                caFingerprint = caFingerprint.orEmpty(),
                hostnames = hostnames?.toList().orEmpty(),
            )
        }

        override fun listMitmModulesJson() = LargeText(query(MitmModulesOverview()) { CoreRuntime.listMitmModules() })

        override fun installMitmModuleFromUrlJson(url: String?, customName: String?): String =
            operation { CoreRuntime.installMitmModuleFromUrl(url.orEmpty(), customName.orEmpty()) }

        override fun installMitmModuleTextJson(name: String?, text: LargeText, sourceUrl: String?): String =
            operation { CoreRuntime.installMitmModuleText(name.orEmpty(), text.value, sourceUrl.orEmpty()) }

        override fun setMitmModuleEnabledJson(name: String?, enabled: Boolean): String =
            operation { CoreRuntime.setMitmModuleEnabled(name.orEmpty(), enabled) }

        override fun updateMitmModuleJson(name: String?): String =
            operation { CoreRuntime.updateMitmModule(name.orEmpty()) }

        override fun deleteMitmModuleJson(name: String?): String =
            operation { CoreRuntime.deleteMitmModule(name.orEmpty()) }

        override fun readMitmModuleArgumentsJson(moduleName: String?): LargeText = LargeText(
            runBlocking(Dispatchers.IO) {
                val target = moduleName.orEmpty()
                codec.encodeToString(
                    runCatching { CoreRuntime.readMitmModuleArguments(target) }
                        .getOrElse { MitmModuleArgumentsState(moduleName = target, error = describe(it)) },
                )
            },
        )

        override fun saveMitmModuleArgumentsJson(moduleName: String?, argumentsJson: LargeText): String =
            operation {
                val args = codec.decodeFromString<Map<String, String>>(argumentsJson.value)
                CoreRuntime.saveMitmModuleArguments(moduleName.orEmpty(), args)
            }

        // ---- Profiles and subscriptions ----

        override fun listProfilesJson() = LargeText(profileList { CoreRuntime.listProfiles() })

        override fun createBlankProfileJson(name: String?): String =
            profileList { CoreRuntime.createBlankProfile(name.orEmpty()) }

        override fun importSubscriptionJson(name: String?, url: String?): String =
            operation { CoreRuntime.importSubscription(name.orEmpty(), url.orEmpty()) }

        override fun updateSubscriptionJson(profileId: String?): String =
            operation { CoreRuntime.updateSubscription(profileId.orEmpty()) }

        override fun getPendingSubscriptionUpdatePreviewJson(profileId: String?): LargeText = LargeText(
            runBlocking(Dispatchers.IO) {
                val target = profileId.orEmpty()
                codec.encodeToString(
                    runCatching { CoreRuntime.getPendingSubscriptionUpdatePreview(target) }
                        .getOrElse { PendingSubscriptionUpdatePreview(profileId = target, error = describe(it)) },
                )
            },
        )

        override fun confirmSubscriptionUpdateJson(profileId: String?): String =
            operation { CoreRuntime.confirmSubscriptionUpdate(profileId.orEmpty()) }

        override fun cancelPendingSubscriptionUpdate(profileId: String?) {
            CoreRuntime.cancelPendingSubscriptionUpdate(profileId.orEmpty())
        }

        override fun importLocalProfileJson(name: String?, yamlContent: LargeText): String =
            operation { CoreRuntime.importLocalProfile(name.orEmpty(), yamlContent.value) }

        override fun switchProfileJson(profileId: String?): String =
            operation { CoreRuntime.switchProfile(profileId.orEmpty()) }

        override fun renameProfileJson(profileId: String?, newName: String?): String =
            profileList { CoreRuntime.renameProfile(profileId.orEmpty(), newName.orEmpty()) }

        override fun duplicateProfileJson(profileId: String?): String =
            profileList { CoreRuntime.duplicateProfile(profileId.orEmpty()) }

        override fun deleteProfileJson(profileId: String?): String =
            operation { CoreRuntime.deleteProfile(profileId.orEmpty()) }

        /** `null` tells the caller that reading failed, so it cannot save an empty file over it. */
        override fun readProfileYaml(profileId: String?): LargeText? = runCatching {
            LargeText(
                if (profileId.isNullOrBlank()) {
                    CoreRuntime.readActiveProfileYaml()
                } else {
                    CoreRuntime.readProfileYaml(profileId)
                },
            )
        }.onFailure(::describe).getOrNull()

        override fun saveProfileYamlById(profileId: String?, yamlContent: LargeText): String =
            operation { CoreRuntime.saveProfileYamlById(profileId.orEmpty(), yamlContent.value) }

        override fun listProfileHistoryJson(profileId: String?): LargeText = LargeText(
            runBlocking(Dispatchers.IO) {
                codec.encodeToString(
                    runCatching { CoreRuntime.listProfileHistory(profileId.orEmpty()) }
                        .getOrElse { ProfileHistoryListResult(profileId = profileId.orEmpty(), error = describe(it)) },
                )
            },
        )

        override fun getProfileHistoryDiffJson(profileId: String?, versionId: String?): LargeText = LargeText(
            runBlocking(Dispatchers.IO) {
                codec.encodeToString(
                    runCatching { CoreRuntime.getProfileHistoryDiff(profileId.orEmpty(), versionId.orEmpty()) }
                        .getOrElse { ProfileHistoryDiff(error = describe(it)) },
                )
            },
        )

        override fun rollbackProfileHistoryJson(profileId: String?, versionId: String?): String =
            operation { CoreRuntime.rollbackProfileToHistory(profileId.orEmpty(), versionId.orEmpty()) }

        // ---- Policy groups, nodes, links and delay tests ----

        override fun getProxyOverviewJson() = LargeText(query(ProxyOverview()) { CoreRuntime.getProxyOverview() })

        override fun selectProxyJson(groupName: String?, proxyName: String?): String =
            operation { CoreRuntime.selectProxy(groupName.orEmpty(), proxyName.orEmpty()) }

        override fun testProxyDelayJson(proxyName: String?, url: String?, timeoutMs: Int): String =
            operation { CoreRuntime.testProxyDelay(proxyName.orEmpty(), url, timeoutMs) }

        override fun startDelayRun(runId: String?, proxiesJson: LargeText, url: String?, timeoutMs: Int): String =
            operation {
                val id = runId.orEmpty()
                CoreRuntime.startDelayRun(
                    runId = id,
                    proxies = codec.decodeFromString<List<String>>(proxiesJson.value),
                    url = url,
                    timeoutMs = timeoutMs,
                    onResult = { name, delay, done -> broadcast { it.onDelayResult(id, name, delay, done) } },
                )
            }

        override fun cancelDelayRun(runId: String?) = CoreRuntime.cancelDelayRun(runId.orEmpty())

        override fun getNodeEditDataJson(nodeName: String?) =
            LargeText(query(NodeEditData()) { CoreRuntime.getNodeEditData(nodeName.orEmpty()) })

        override fun upsertNodeFromPatchJson(
            originalName: String?,
            patchJson: String?,
            removedKeys: Array<out String>?,
            targetGroups: Array<out String>?,
        ): String = operation {
            CoreRuntime.upsertNodeFromPatch(
                originalName = originalName,
                patchJson = patchJson.orEmpty(),
                removedKeys = removedKeys?.toList().orEmpty(),
                targetGroups = targetGroups?.toList().orEmpty(),
            )
        }

        override fun upsertNodeFromYamlJson(
            originalName: String?,
            nodeYaml: LargeText,
            targetGroups: Array<out String>?,
        ): String = operation {
            CoreRuntime.upsertNodeFromYaml(originalName, nodeYaml.value, targetGroups?.toList().orEmpty())
        }

        override fun duplicateNodeJson(nodeName: String?): String =
            operation { CoreRuntime.duplicateNode(nodeName.orEmpty()) }

        /** `null` tells the caller that the profile could not be read. */
        override fun getNodeReferencesJson(nodeName: String?): String? =
            runCatching { codec.encodeToString(CoreRuntime.getNodeReferences(nodeName.orEmpty())) }
                .onFailure(::describe).getOrNull()

        override fun deleteNodeJson(nodeName: String?): String =
            operation { CoreRuntime.deleteNode(nodeName.orEmpty()) }

        override fun decodeShareLinksJson(lines: LargeText) = LargeText(
            query(DecodeLinksResult(ok = false, error = "链接解析失败")) {
                CoreRuntime.decodeShareLinks(lines.value.lines())
            },
        )

        override fun importDecodedNodesJson(proxiesJsonArray: LargeText, targetGroups: Array<out String>?): String =
            operation { CoreRuntime.importDecodedNodes(proxiesJsonArray.value, targetGroups?.toList().orEmpty()) }

        override fun encodeNodeLinkJson(nodeName: String?): String =
            operation { CoreRuntime.encodeNodeLink(nodeName.orEmpty()) }

        override fun getProxyGroupEditDataJson(groupName: String?) =
            LargeText(query(ProxyGroupEditData()) { CoreRuntime.getProxyGroupEditData(groupName) })

        override fun upsertProxyGroupJson(originalName: String?, draftJson: LargeText): String =
            operation { CoreRuntime.upsertProxyGroup(originalName, draftJson.value) }

        override fun deleteProxyGroupJson(groupName: String?): String =
            operation { CoreRuntime.deleteProxyGroup(groupName.orEmpty()) }

        // ---- Rules ----

        override fun getRulesOverviewJson() = LargeText(
            // Without a digest nothing can be saved on top of an overview that failed to load.
            query(RulesOverview(yamlParseError = "规则读取失败，请稍后重试")) { CoreRuntime.getRulesOverview() },
        )

        override fun saveRulesListJson(rulesJson: LargeText, baseDigest: String?): String = operation {
            CoreRuntime.saveRulesList(codec.decodeFromString<List<String>>(rulesJson.value), baseDigest.orEmpty())
        }

        // ---- Providers ----

        override fun listProvidersJson() = LargeText(
            runBlocking(Dispatchers.IO) {
                codec.encodeToString(
                    runCatching { CoreRuntime.listProviders() }.getOrElse { ProviderListResult(error = describe(it)) },
                )
            },
        )

        override fun updateProviderJson(name: String?): String =
            operation { CoreRuntime.updateProvider(name.orEmpty()) }

        override fun updateAllProvidersJson(): String = operation { CoreRuntime.updateAllProviders() }

        override fun healthCheckProviderJson(name: String?): String =
            operation { CoreRuntime.healthCheckProvider(name.orEmpty()) }

        // ---- Generic JSON-RPC ----

        override fun invokeRpc(method: String, paramsJson: String?) =
            LargeText(query(RpcCallResult(ok = false)) { CoreRuntime.invokeRawRpc(method, paramsJson) })

        // ---- Settings, per-app proxy and logs ----

        override fun getSettingsJson(): String = runBlocking(Dispatchers.IO) {
            codec.encodeToString(
                runCatching { CoreRuntime.getSettingsState() }
                    .getOrElse { SettingsState(loadError = describe(it)) },
            )
        }

        override fun setMemoryBudget(budget: String): String =
            operation { CoreRuntime.setMemoryBudget(MemoryBudget.valueOf(budget)) }

        override fun setHistoryLimits(maxRequests: Int, maxDns: Int): String =
            operation { CoreRuntime.setHistoryLimits(maxRequests, maxDns) }

        override fun setPerAppConfig(configJson: LargeText): String = operation {
            val config = codec.decodeFromString<PerAppConfig>(configJson.value)
            require(config.mode != PerAppMode.ONLY_SELECTED || config.packages.any { it != packageName }) {
                "「仅代理所选」至少要选择一个应用"
            }
            val changed = CoreRuntime.settings().perApp != CoreRuntime.savePerAppConfig(config).perApp
            // The service also lives for the local proxy alone, which has no tunnel to rebuild.
            val service = ConcordVpnService.current?.takeIf { it.wantsVpn }
            if (changed) service?.reloadTunnel()
            OperationResult(
                ok = true,
                message = if (service != null) "分应用设置已保存，正在重建 VPN" else "分应用设置已保存，下次启动 VPN 时生效",
            )
        }

        override fun setDnsMode(mode: String): String = operation {
            CoreRuntime.setDnsMode(requireNotNull(DnsMode.fromWire(mode)) { "未知的 DNS 模式：$mode" })
        }

        override fun setIpv6Mode(mode: String): String =
            operation { CoreRuntime.setIpv6Mode(Ipv6Mode.valueOf(mode)) }

        override fun setSmartUrlTest(enabled: Boolean): String =
            operation { CoreRuntime.setSmartUrlTest(enabled) }

        override fun setRejectDropMode(mode: String): String =
            operation { CoreRuntime.setRejectDropMode(RejectDropMode.fromWire(mode)) }

        override fun setQuicBlockMode(mode: String): String =
            operation { CoreRuntime.setQuicBlockMode(QuicBlockMode.fromWire(mode)) }

        override fun setThemeMode(mode: String): String =
            operation { CoreRuntime.setThemeMode(ThemeMode.valueOf(mode)) }

        override fun setThemePalette(palette: String): String =
            operation { CoreRuntime.setThemePalette(ThemePalette.valueOf(palette)) }

        override fun resetTraffic(): String = operation { CoreRuntime.resetTraffic() }

        override fun setLogWatch(enabled: Boolean) = CoreRuntime.setLogWatch(enabled)

        override fun queryLogsJson(afterSeq: Long) =
            LargeText(codec.encodeToString(CoreRuntime.logs.since(afterSeq)))

        override fun clearLogs() = CoreRuntime.logs.clear()

        override fun getControllerStateJson(): String = query(ControllerState()) {
            ControllerRuntime.stateSnapshot(this@CoreIpcService)
        }

        override fun updateControllerConfigJson(patchJson: String?): String = query(ControllerState()) {
            val obj = patchJson?.takeIf { it.isNotBlank() }?.let {
                codec.parseToJsonElement(it) as? kotlinx.serialization.json.JsonObject
            } ?: kotlinx.serialization.json.JsonObject(emptyMap())
            ControllerRuntime.updateConfig(this@CoreIpcService, obj)
        }

        override fun regenerateControllerTokenJson(): String = query(ControllerState()) {
            ControllerRuntime.regenerateToken(this@CoreIpcService)
        }

        override fun getDnsConfigJson() = LargeText(
            query(DnsConfigState(yamlParseError = "DNS 配置读取失败")) { CoreRuntime.getDnsConfig() },
        )

        override fun updateDnsConfigJson(configJson: LargeText): String = operation {
            CoreRuntime.updateDnsConfigAndApply(codec.decodeFromString<DnsConfigState>(configJson.value))
        }

        override fun getTailscaleOverviewJson() = LargeText(
            query(TailscaleOverview()) { CoreRuntime.getTailscaleOverview() },
        )

        override fun updateTailscaleConfigJson(configJson: LargeText): String = operation {
            CoreRuntime.updateTailscaleConfig(codec.decodeFromString<TailscaleConfig>(configJson.value))
        }

        override fun tailscaleLoginJson(): String = operation { CoreRuntime.tailscaleLogin() }

        override fun tailscaleLogoutJson(): String = operation { CoreRuntime.tailscaleLogout() }

        override fun tailscalePingJson(addr: String?, timeoutMs: Int): String = query(
            TailscalePingResult(ok = false, addr = addr.orEmpty(), error = "Ping 失败"),
        ) {
            CoreRuntime.tailscalePing(addr.orEmpty(), timeoutMs)
        }

        // --- Package B ---
        override fun queryUsageStatsJson(days: Int) = LargeText(
            query(UsageStatsReport(days = days, error = "流量统计读取失败")) {
                CoreRuntime.queryUsageStats(days)
            },
        )

        override fun clearUsageStatsJson(): String = operation {
            CoreRuntime.clearUsageStats()
        }

        // --- Package C ---
        override fun getMitmAdvancedConfigJson(): LargeText = LargeText(
            query(MitmRewriteConfig(yamlParseError = "读取 MITM 高级配置失败")) {
                CoreRuntime.getMitmAdvancedConfig()
            },
        )

        override fun saveMitmAdvancedConfigJson(updateJson: LargeText): String = operation {
            val req = codec.decodeFromString<MitmAdvancedUpdateRequest>(updateJson.value)
            CoreRuntime.saveMitmAdvancedConfig(req)
        }

        override fun readMitmModuleViewJson(moduleName: String?): LargeText = LargeText(
            runBlocking(Dispatchers.IO) {
                val target = moduleName.orEmpty()
                codec.encodeToString(
                    runCatching { CoreRuntime.readMitmModuleView(target) }
                        .getOrElse { MitmModuleViewInfo(moduleName = target, error = describe(it)) },
                )
            },
        )

        override fun listNetworkScriptsJson(): LargeText = LargeText(
            runBlocking(Dispatchers.IO) {
                codec.encodeToString(
                    runCatching { CoreRuntime.listNetworkScripts() }
                        .getOrElse { NetworkScriptsOverview(error = describe(it)) },
                )
            },
        )

        // --- Package D ---

        override fun setSubscriptionAutoUpdateJson(enabled: Boolean, mode: String?): String =
            operation {
                CoreRuntime.setSubscriptionAutoUpdate(
                    enabled = enabled,
                    mode = SubscriptionAutoUpdateMode.fromWire(mode),
                )
            }

        override fun runAutoSubscriptionUpdatesJson(forceAllDue: Boolean): String =
            operation { CoreRuntime.runAutoSubscriptionUpdates(forceAllDue = forceAllDue) }

        override fun getLanProxyConfigJson(): String = query(
            LanProxyConfig(yamlParseError = "局域网配置读取失败"),
        ) {
            CoreRuntime.getLanProxyConfig()
        }

        override fun updateLanProxyConfigJson(
            allowLan: Boolean,
            bindAddress: String?,
            username: String?,
            password: String?,
        ): String = operation {
            CoreRuntime.updateLanProxyConfig(
                allowLan = allowLan,
                bindAddress = bindAddress.orEmpty(),
                username = username.orEmpty(),
                password = password.orEmpty(),
            )
        }

        override fun createBackupToFileJson(
            destPath: String?,
            password: String?,
            includeCaKey: Boolean,
            uiPrefsJson: LargeText?,
        ): String = runBlocking(Dispatchers.IO) {
            codec.encodeToString(
                runCatching {
                    CoreRuntime.createBackupToFile(
                        destPath = destPath.orEmpty(),
                        password = password?.takeIf { it.isNotEmpty() },
                        includeCaKey = includeCaKey,
                        uiPrefsJson = uiPrefsJson?.value?.takeIf { it.isNotBlank() },
                    )
                }.getOrElse {
                    BackupCreateResult(ok = false, message = describe(it))
                },
            )
        }

        override fun restoreBackupFromFileJson(srcPath: String?, password: String?): LargeText =
            restoreBackupFromFileWithOptionsJson(srcPath, password, false)

        override fun restoreBackupFromFileWithOptionsJson(
            srcPath: String?,
            password: String?,
            restoreCaKey: Boolean,
        ): LargeText = LargeText(
            runBlocking(Dispatchers.IO) {
                codec.encodeToString(
                    runCatching {
                        CoreRuntime.restoreBackupFromFile(
                            srcPath = srcPath.orEmpty(),
                            password = password?.takeIf { it.isNotEmpty() },
                            restoreCaKey = restoreCaKey,
                        )
                    }.getOrElse {
                        BackupRestoreResult(ok = false, message = describe(it))
                    },
                )
            },
        )

        override fun setMitmModuleEnabledWithConsentJson(
            name: String?,
            enabled: Boolean,
            consentSha256: String?,
        ): String = operation {
            CoreRuntime.setMitmModuleEnabled(
                name = name.orEmpty(),
                enabled = enabled,
                consentSha256 = consentSha256?.takeIf { it.isNotBlank() },
            )
        }
    }

    override fun onCreate() {
        super.onCreate()
        CoreRuntime.attachContext(this)
        if (CoreRuntime.isStartupRecoveryHealthy()) {
            scope.launch {
                runCatching { CoreRuntime.ensureConfigRunning() }
                    .onFailure { CoreRuntime.reportError("配置加载失败：${describe(it)}") }
            }
        }
        scope.launch {
            CoreRuntime.status.collect {
                if (callbacks.registeredCallbackCount == 0) return@collect
                val payload = codec.encodeToString(CoreRuntime.statusSnapshot())
                broadcast { it.onStatusChanged(payload) }
            }
        }
        scope.launch {
            CoreRuntime.traffic.collect { snap ->
                // Skip JSON serialization and Binder wakeups while UI is backgrounded or detached.
                if (!CoreRuntime.isUiVisibleNow() || callbacks.registeredCallbackCount == 0) return@collect
                val payload = codec.encodeToString(snap)
                broadcast { it.onTrafficUpdated(payload) }
            }
        }
        scope.launch {
            CoreRuntime.counts.collect { c ->
                // Keep counting in `:core` while backgrounded, but avoid waking the UI process
                // over Binder until it returns to the foreground.
                if (CoreRuntime.isUiVisibleNow() && callbacks.registeredCallbackCount > 0) {
                    broadcast {
                        it.onObservabilityChanged(
                            c.activeConnections,
                            c.recentRequests,
                            c.recentDns,
                            c.requestsRevision,
                            c.dnsRevision,
                            c.statsRevision,
                        )
                    }
                }
                // Busy devices open dozens of connections a second; the state flow keeps the latest.
                delay(OBSERVABILITY_INTERVAL_MS)
            }
        }
    }

    private fun pushForegroundSnapshot() {
        if (!CoreRuntime.isUiVisibleNow() || callbacks.registeredCallbackCount == 0) return
        val statusPayload = codec.encodeToString(CoreRuntime.statusSnapshot())
        val trafficPayload = codec.encodeToString(CoreRuntime.traffic.value)
        val counts = CoreRuntime.counts.value
        broadcast { cb ->
            cb.onStatusChanged(statusPayload)
            cb.onTrafficUpdated(trafficPayload)
            cb.onObservabilityChanged(
                counts.activeConnections,
                counts.recentRequests,
                counts.recentDns,
                counts.requestsRevision,
                counts.dnsRevision,
                counts.statsRevision,
            )
        }
    }

    override fun onBind(intent: Intent?): IBinder = binder

    override fun onUnbind(intent: Intent?): Boolean {
        CoreRuntime.setLogWatch(false)
        CoreRuntime.setUiVisible(false)
        return super.onUnbind(intent)
    }

    override fun onDestroy() {
        CoreRuntime.setUiVisible(false)
        callbacks.kill()
        scope.cancel()
        super.onDestroy()
    }

    /** `beginBroadcast` must not be nested or overlap, and several coroutines broadcast. */
    private fun broadcast(action: (ICoreCallback) -> Unit) = synchronized(callbacks) {
        val count = callbacks.beginBroadcast()
        try {
            for (i in 0 until count) {
                runCatching { action(callbacks.getBroadcastItem(i)) }
            }
        } finally {
            callbacks.finishBroadcast()
        }
    }

    companion object {
        private const val TAG = "CoreIpcService"
        private const val OBSERVABILITY_INTERVAL_MS = 300L
    }
}
