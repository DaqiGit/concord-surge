package io.concordsurge.core.ipc

import android.app.Service
import android.content.Intent
import android.os.IBinder
import android.os.ParcelFileDescriptor
import android.os.RemoteCallbackList
import android.util.Log
import io.concordsurge.core.runtime.CoreRuntime
import io.concordsurge.core.service.ConcordVpnService
import io.concordsurge.shared.ipc.ICoreCallback
import io.concordsurge.shared.ipc.ICoreService
import io.concordsurge.shared.model.DecodeLinksResult
import io.concordsurge.shared.model.DnsFilterMode
import io.concordsurge.shared.model.MitmTrustStatus
import io.concordsurge.shared.model.NodeEditData
import io.concordsurge.shared.model.OperationResult
import io.concordsurge.shared.model.ProfileListResult
import io.concordsurge.shared.model.ProxyMode
import io.concordsurge.shared.model.ProxyOverview
import io.concordsurge.shared.model.RequestFilterMode
import io.concordsurge.shared.model.RpcCallResult
import io.concordsurge.shared.model.RulesOverview
import io.concordsurge.shared.model.SharedJson
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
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

    private val binder = object : ICoreService.Stub() {
        override fun registerCallback(callback: ICoreCallback?) {
            if (callback != null) {
                callbacks.register(callback)
                runCatching {
                    callback.onStatusChanged(codec.encodeToString(CoreRuntime.status.value))
                    callback.onTrafficUpdated(codec.encodeToString(CoreRuntime.traffic.value))
                    val c = CoreRuntime.observability.counts()
                    callback.onObservabilityChanged(c.activeConnections, c.recentRequests, c.recentDns)
                }
            }
        }

        override fun unregisterCallback(callback: ICoreCallback?) {
            if (callback != null) {
                callbacks.unregister(callback)
            }
        }

        override fun setUiVisible(visible: Boolean) {
            CoreRuntime.setUiVisible(visible)
        }

        override fun getStatusJson(): String = codec.encodeToString(CoreRuntime.status.value)

        override fun getMemorySnapshotJson(): String = runBlocking(Dispatchers.IO) {
            codec.encodeToString(CoreRuntime.getMemorySnapshot())
        }

        override fun getTrafficSnapshotJson(): String = codec.encodeToString(CoreRuntime.traffic.value)

        override fun startVpn(): String = runBlocking(Dispatchers.IO) {
            runCatching {
                CoreRuntime.ensureInitialized()
                ConcordVpnService.startService(this@CoreIpcService)
                codec.encodeToString(CoreRuntime.status.value)
            }.getOrElse { err ->
                codec.encodeToString(
                    CoreRuntime.status.value.copy(lastError = err.message ?: "Failed to start VPN"),
                )
            }
        }

        override fun stopVpn(): String = runBlocking(Dispatchers.IO) {
            ConcordVpnService.stopService(this@CoreIpcService)
            runCatching { CoreRuntime.detachTun() }
            codec.encodeToString(CoreRuntime.status.value)
        }

        override fun getProfileMetaJson(): String = codec.encodeToString(CoreRuntime.getProfileMeta())

        override fun readActiveProfileYaml(): String = CoreRuntime.readActiveProfileYaml()

        override fun saveAndApplyProfile(name: String, yamlContent: String): String =
            runBlocking(Dispatchers.IO) {
                runCatching {
                    val status = CoreRuntime.saveAndApplyProfile(name, yamlContent)
                    codec.encodeToString(status)
                }.getOrElse { err ->
                    codec.encodeToString(
                        CoreRuntime.status.value.copy(lastError = err.message ?: "Apply failed"),
                    )
                }
            }

        override fun setMode(mode: String): String = runBlocking(Dispatchers.IO) {
            runCatching {
                val updated = CoreRuntime.setMode(ProxyMode.fromWire(mode))
                codec.encodeToString(updated)
            }.getOrElse { err ->
                codec.encodeToString(
                    CoreRuntime.status.value.copy(lastError = err.message ?: "Mode switch failed"),
                )
            }
        }

        override fun setMitmCapture(enabled: Boolean): String = runBlocking(Dispatchers.IO) {
            runCatching {
                val updated = CoreRuntime.setMitmCapture(enabled)
                codec.encodeToString(updated)
            }.getOrElse { err ->
                codec.encodeToString(
                    CoreRuntime.status.value.copy(lastError = err.message ?: "MITM capture toggle failed"),
                )
            }
        }

        override fun releaseMemory(): String = runBlocking(Dispatchers.IO) {
            CoreRuntime.releaseMemory()
            codec.encodeToString(CoreRuntime.getMemorySnapshot())
        }

        override fun queryRequestsJson(
            query: String?,
            activeOnly: Boolean,
            limit: Int,
            offset: Int,
        ): String {
            val page = CoreRuntime.observability.queryRequests(
                query = query.orEmpty(),
                activeOnly = activeOnly,
                limit = limit,
                offset = offset,
            )
            return codec.encodeToString(page)
        }

        override fun queryRequestsFilteredJson(
            query: String?,
            filterMode: String?,
            limit: Int,
            offset: Int,
        ): String {
            val page = CoreRuntime.observability.queryRequestsFiltered(
                query = query.orEmpty(),
                filterMode = RequestFilterMode.fromWire(filterMode),
                limit = limit,
                offset = offset,
            )
            return codec.encodeToString(page)
        }

        override fun getRequestByIdJson(id: Long): String {
            val record = CoreRuntime.observability.getRequestById(id) ?: return ""
            return codec.encodeToString(record)
        }

        override fun getDnsByIdsJson(ids: LongArray?): String {
            val records = CoreRuntime.observability.getDnsByIds(ids ?: LongArray(0))
            return codec.encodeToString(records)
        }

        override fun queryDnsJson(query: String?, limit: Int, offset: Int): String {
            val page = CoreRuntime.observability.queryDns(
                query = query.orEmpty(),
                limit = limit,
                offset = offset,
            )
            return codec.encodeToString(page)
        }

        override fun queryDnsFilteredJson(
            query: String?,
            filterMode: String?,
            limit: Int,
            offset: Int,
        ): String {
            val page = CoreRuntime.observability.queryDnsFiltered(
                query = query.orEmpty(),
                filterMode = DnsFilterMode.fromWire(filterMode),
                limit = limit,
                offset = offset,
            )
            return codec.encodeToString(page)
        }

        override fun closeConnection(id: Long): String = runBlocking(Dispatchers.IO) {
            codec.encodeToString(CoreRuntime.closeConnection(id))
        }

        override fun clearObservabilityHistory() {
            val counts = CoreRuntime.observability.clearHistory()
            broadcastObservability(counts.activeConnections, counts.recentRequests, counts.recentDns)
        }

        override fun syncMitmTrustJson(): String = runBlocking(Dispatchers.IO) {
            val trust = runCatching { CoreRuntime.syncMitmTrust() }
                .getOrElse { MitmTrustStatus(error = it.message ?: "Trust check failed") }
            codec.encodeToString(trust)
        }

        override fun prependRuleAndApply(ruleLine: String?): String = runBlocking(Dispatchers.IO) {
            runCatching {
                val status = CoreRuntime.prependRuleAndApply(ruleLine.orEmpty())
                codec.encodeToString(status)
            }.getOrElse { err ->
                codec.encodeToString(
                    CoreRuntime.status.value.copy(lastError = err.message ?: "Prepend rule failed"),
                )
            }
        }

        override fun getMitmConfigJson(): String = codec.encodeToString(CoreRuntime.getMitmConfig())

        override fun updateMitmConfigAndApply(
            enable: Boolean,
            decryptTls: Boolean,
            caFingerprint: String?,
            hostnames: Array<out String>?,
        ): String = runBlocking(Dispatchers.IO) {
            runCatching {
                val status = CoreRuntime.updateMitmConfigAndApply(
                    enable = enable,
                    decryptTls = decryptTls,
                    caFingerprint = caFingerprint.orEmpty(),
                    hostnames = hostnames?.toList().orEmpty(),
                )
                codec.encodeToString(status)
            }.getOrElse { err ->
                codec.encodeToString(
                    CoreRuntime.status.value.copy(lastError = err.message ?: "MITM config update failed"),
                )
            }
        }

        // ---- Stage 3: Multi-Profile & Subscriptions ----

        override fun listProfilesJson(): String = codec.encodeToString(CoreRuntime.listProfiles())

        override fun createBlankProfileJson(name: String?): String = runBlocking(Dispatchers.IO) {
            runCatching {
                codec.encodeToString(CoreRuntime.createBlankProfile(name.orEmpty()))
            }.getOrElse { err ->
                codec.encodeToString(ProfileListResult(error = err.message ?: "创建失败"))
            }
        }

        override fun importSubscriptionJson(name: String?, url: String?): String =
            runBlocking(Dispatchers.IO) {
                val res = runCatching {
                    CoreRuntime.importSubscription(name.orEmpty(), url.orEmpty())
                }.getOrElse { OperationResult(ok = false, message = it.message ?: "导入订阅失败") }
                codec.encodeToString(res)
            }

        override fun updateSubscriptionJson(profileId: String?): String =
            runBlocking(Dispatchers.IO) {
                val res = runCatching {
                    CoreRuntime.updateSubscription(profileId.orEmpty())
                }.getOrElse { OperationResult(ok = false, message = it.message ?: "更新订阅失败") }
                codec.encodeToString(res)
            }

        override fun importLocalProfileJson(name: String?, yamlContent: String?): String =
            runBlocking(Dispatchers.IO) {
                val res = runCatching {
                    CoreRuntime.importLocalProfile(name.orEmpty(), yamlContent.orEmpty())
                }.getOrElse { OperationResult(ok = false, message = it.message ?: "导入配置失败") }
                codec.encodeToString(res)
            }

        override fun switchProfileJson(profileId: String?): String = runBlocking(Dispatchers.IO) {
            val res = runCatching {
                CoreRuntime.switchProfile(profileId.orEmpty())
            }.getOrElse { OperationResult(ok = false, message = it.message ?: "切换配置失败") }
            codec.encodeToString(res)
        }

        override fun renameProfileJson(profileId: String?, newName: String?): String =
            runBlocking(Dispatchers.IO) {
                runCatching {
                    codec.encodeToString(CoreRuntime.renameProfile(profileId.orEmpty(), newName.orEmpty()))
                }.getOrElse { err ->
                    codec.encodeToString(ProfileListResult(error = err.message ?: "重命名失败"))
                }
            }

        override fun duplicateProfileJson(profileId: String?): String = runBlocking(Dispatchers.IO) {
            runCatching {
                codec.encodeToString(CoreRuntime.duplicateProfile(profileId.orEmpty()))
            }.getOrElse { err ->
                codec.encodeToString(ProfileListResult(error = err.message ?: "复制配置失败"))
            }
        }

        override fun deleteProfileJson(profileId: String?): String = runBlocking(Dispatchers.IO) {
            val res = runCatching {
                CoreRuntime.deleteProfile(profileId.orEmpty())
            }.getOrElse { OperationResult(ok = false, message = it.message ?: "删除配置失败") }
            codec.encodeToString(res)
        }

        override fun readProfileYamlPipe(profileId: String?): ParcelFileDescriptor {
            val pipe = ParcelFileDescriptor.createPipe()
            val readEnd = pipe[0]
            val writeEnd = pipe[1]
            scope.launch {
                ParcelFileDescriptor.AutoCloseOutputStream(writeEnd).use { out ->
                    val yaml = runCatching {
                        val id = profileId?.takeIf { it.isNotBlank() }
                        if (id == null) CoreRuntime.readActiveProfileYaml() else CoreRuntime.readProfileYaml(id)
                    }.getOrDefault("")
                    out.write(yaml.toByteArray(Charsets.UTF_8))
                    out.flush()
                }
            }
            return readEnd
        }

        override fun saveProfileYamlById(profileId: String?, yamlContent: String?): String =
            runBlocking(Dispatchers.IO) {
                val res = runCatching {
                    CoreRuntime.saveProfileYamlById(profileId.orEmpty(), yamlContent.orEmpty())
                }.getOrElse { OperationResult(ok = false, message = it.message ?: "保存配置失败") }
                codec.encodeToString(res)
            }

        // ---- Stage 3: Policy Groups, Nodes, Links & Streaming Delay Tests ----

        override fun getProxyOverviewJson(): String = runBlocking(Dispatchers.IO) {
            val overview = runCatching { CoreRuntime.getProxyOverview() }
                .getOrElse { ProxyOverview() }
            codec.encodeToString(overview)
        }

        override fun selectProxyJson(groupName: String?, proxyName: String?): String =
            runBlocking(Dispatchers.IO) {
                val res = CoreRuntime.selectProxy(groupName.orEmpty(), proxyName.orEmpty())
                codec.encodeToString(res)
            }

        override fun testProxyDelayJson(proxyName: String?, url: String?, timeoutMs: Int): String =
            runBlocking(Dispatchers.IO) {
                val res = CoreRuntime.testProxyDelay(proxyName.orEmpty(), url, timeoutMs)
                codec.encodeToString(res)
            }

        override fun startDelayRun(
            runId: String?,
            proxies: Array<out String>?,
            url: String?,
            timeoutMs: Int,
        ): String = runBlocking(Dispatchers.IO) {
            val id = runId?.takeIf { it.isNotBlank() } ?: "run-${System.currentTimeMillis()}"
            val res = CoreRuntime.startDelayRun(
                runId = id,
                proxies = proxies?.toList().orEmpty(),
                url = url,
                timeoutMs = timeoutMs,
                onResult = { proxyName, delayMs, done ->
                    broadcast { it.onDelayResult(id, proxyName, delayMs, done) }
                },
            )
            codec.encodeToString(res)
        }

        override fun cancelDelayRun(runId: String?) {
            if (!runId.isNullOrBlank()) {
                CoreRuntime.cancelDelayRun(runId)
            }
        }

        override fun getNodeEditDataJson(nodeName: String?): String = runCatching {
            codec.encodeToString(CoreRuntime.getNodeEditData(nodeName.orEmpty()))
        }.getOrElse { codec.encodeToString(NodeEditData()) }

        override fun upsertNodeFromPatchJson(
            originalName: String?,
            patchJson: String?,
            removedKeys: Array<out String>?,
            targetGroups: Array<out String>?,
        ): String = runBlocking(Dispatchers.IO) {
            val res = CoreRuntime.upsertNodeFromPatch(
                originalName = originalName,
                patchJson = patchJson.orEmpty(),
                removedKeys = removedKeys?.toList().orEmpty(),
                targetGroups = targetGroups?.toList().orEmpty(),
            )
            codec.encodeToString(res)
        }

        override fun upsertNodeFromYamlJson(
            originalName: String?,
            nodeYaml: String?,
            targetGroups: Array<out String>?,
        ): String = runBlocking(Dispatchers.IO) {
            val res = CoreRuntime.upsertNodeFromYaml(
                originalName = originalName,
                nodeYaml = nodeYaml.orEmpty(),
                targetGroups = targetGroups?.toList().orEmpty(),
            )
            codec.encodeToString(res)
        }

        override fun duplicateNodeJson(nodeName: String?): String = runBlocking(Dispatchers.IO) {
            codec.encodeToString(CoreRuntime.duplicateNode(nodeName.orEmpty()))
        }

        override fun deleteNodeJson(nodeName: String?): String = runBlocking(Dispatchers.IO) {
            codec.encodeToString(CoreRuntime.deleteNode(nodeName.orEmpty()))
        }

        override fun decodeShareLinksJson(lines: Array<out String>?): String =
            runBlocking(Dispatchers.IO) {
                val res = runCatching { CoreRuntime.decodeShareLinks(lines?.toList().orEmpty()) }
                    .getOrElse { DecodeLinksResult(ok = false, error = it.message ?: "解析失败") }
                codec.encodeToString(res)
            }

        override fun importDecodedNodesJson(
            proxiesJsonArray: String?,
            targetGroups: Array<out String>?,
        ): String = runBlocking(Dispatchers.IO) {
            val res = CoreRuntime.importDecodedNodes(
                proxiesJsonArray = proxiesJsonArray.orEmpty(),
                targetGroups = targetGroups?.toList().orEmpty(),
            )
            codec.encodeToString(res)
        }

        override fun encodeNodeLinkJson(nodeName: String?): String = runBlocking(Dispatchers.IO) {
            codec.encodeToString(CoreRuntime.encodeNodeLink(nodeName.orEmpty()))
        }

        // ---- Stage 3: Rules ----

        override fun getRulesOverviewJson(): String = runBlocking(Dispatchers.IO) {
            val overview = runCatching { CoreRuntime.getRulesOverview() }
                .getOrElse { RulesOverview() }
            codec.encodeToString(overview)
        }

        override fun saveRulesListJson(rules: Array<out String>?): String =
            runBlocking(Dispatchers.IO) {
                val res = CoreRuntime.saveRulesList(rules?.toList().orEmpty())
                codec.encodeToString(res)
            }

        // ---- Generic JSON-RPC ----

        override fun invokeRpc(method: String, paramsJson: String?): String =
            runBlocking(Dispatchers.IO) {
                val result = CoreRuntime.invokeRawRpc(method, paramsJson)
                codec.encodeToString(result)
            }

        override fun invokeRpcLargePayload(method: String, paramsJson: String?): ParcelFileDescriptor {
            val pipe = ParcelFileDescriptor.createPipe()
            val readEnd = pipe[0]
            val writeEnd = pipe[1]
            scope.launch {
                ParcelFileDescriptor.AutoCloseOutputStream(writeEnd).use { out ->
                    val result = runCatching {
                        CoreRuntime.invokeRawRpc(method, paramsJson)
                    }.getOrElse { err ->
                        RpcCallResult(ok = false, errorKind = "internal", errorMessage = err.message)
                    }
                    out.write(codec.encodeToString(result).toByteArray(Charsets.UTF_8))
                    out.flush()
                }
            }
            return readEnd
        }
    }

    override fun onCreate() {
        super.onCreate()
        CoreRuntime.attachContext(this)
        scope.launch {
            runCatching { CoreRuntime.ensureInitialized() }
                .onFailure { Log.w(TAG, "Initial core warmup warning: ${it.message}") }
        }
        scope.launch {
            CoreRuntime.status.collect { st ->
                val payload = codec.encodeToString(st)
                broadcast { it.onStatusChanged(payload) }
            }
        }
        scope.launch {
            CoreRuntime.traffic.collect { snap ->
                val payload = codec.encodeToString(snap)
                broadcast { it.onTrafficUpdated(payload) }
            }
        }
        scope.launch {
            CoreRuntime.counts.collect { c ->
                broadcastObservability(c.activeConnections, c.recentRequests, c.recentDns)
            }
        }
    }

    override fun onBind(intent: Intent?): IBinder = binder

    override fun onUnbind(intent: Intent?): Boolean {
        CoreRuntime.setUiVisible(false)
        return super.onUnbind(intent)
    }

    override fun onDestroy() {
        CoreRuntime.setUiVisible(false)
        callbacks.kill()
        scope.cancel()
        super.onDestroy()
    }

    private fun broadcastObservability(active: Int, recent: Int, dns: Int) {
        broadcast { it.onObservabilityChanged(active, recent, dns) }
    }

    private inline fun broadcast(action: (ICoreCallback) -> Unit) {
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
    }
}
