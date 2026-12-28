package io.concordsurge.data

import android.content.ComponentName
import android.content.Context
import android.content.Intent
import android.content.ServiceConnection
import android.os.Debug
import android.os.IBinder
import android.os.ParcelFileDescriptor
import io.concordsurge.core.ipc.CoreIpcService
import io.concordsurge.shared.ipc.ICoreCallback
import io.concordsurge.shared.ipc.ICoreService
import io.concordsurge.shared.model.CoreStatus
import io.concordsurge.shared.model.DnsPage
import io.concordsurge.shared.model.MemorySnapshot
import io.concordsurge.shared.model.ProfileMeta
import io.concordsurge.shared.model.ProxyMode
import io.concordsurge.shared.model.RequestPage
import io.concordsurge.shared.model.RpcCallResult
import io.concordsurge.shared.model.SharedJson
import io.concordsurge.shared.model.TrafficSnapshot
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.withContext
import kotlinx.serialization.decodeFromString

/**
 * Main-process IPC repository communicating with `CoreIpcService` (`android:process=":core"`).
 * Designed as the stable facade consumed by Stage 1 Dashboard and Stage 2/3 screens.
 */
class CoreRepository(private val appContext: Context) {

    private val codec = SharedJson.codec

    @Volatile
    private var service: ICoreService? = null

    private val _connected = MutableStateFlow(false)
    val connected: StateFlow<Boolean> = _connected.asStateFlow()

    private val _status = MutableStateFlow(CoreStatus())
    val status: StateFlow<CoreStatus> = _status.asStateFlow()

    private val _traffic = MutableStateFlow(TrafficSnapshot())
    val traffic: StateFlow<TrafficSnapshot> = _traffic.asStateFlow()

    private val _observabilityTick = MutableStateFlow(0L)
    val observabilityTick: StateFlow<Long> = _observabilityTick.asStateFlow()

    private val callback = object : ICoreCallback.Stub() {
        override fun onStatusChanged(statusJson: String?) {
            if (statusJson.isNullOrBlank()) return
            runCatching { codec.decodeFromString<CoreStatus>(statusJson) }
                .onSuccess { _status.value = it }
        }

        override fun onTrafficUpdated(trafficJson: String?) {
            if (trafficJson.isNullOrBlank()) return
            runCatching { codec.decodeFromString<TrafficSnapshot>(trafficJson) }
                .onSuccess { _traffic.value = it }
        }

        override fun onObservabilityChanged(activeConnections: Int, recentRequests: Int, recentDns: Int) {
            _status.update {
                it.copy(
                    activeConnections = activeConnections,
                    recentRequestsCount = recentRequests,
                    recentDnsCount = recentDns,
                )
            }
            _observabilityTick.value = System.nanoTime()
        }
    }

    private val connection = object : ServiceConnection {
        override fun onServiceConnected(name: ComponentName?, binder: IBinder?) {
            val proxy = ICoreService.Stub.asInterface(binder)
            service = proxy
            _connected.value = true
            runCatching {
                proxy.registerCallback(callback)
                proxy.setUiVisible(true)
            }
        }

        override fun onServiceDisconnected(name: ComponentName?) {
            service = null
            _connected.value = false
        }
    }

    fun bind() {
        val intent = Intent(appContext, CoreIpcService::class.java)
        appContext.bindService(intent, connection, Context.BIND_AUTO_CREATE)
    }

    fun unbind() {
        val proxy = service
        service = null
        _connected.value = false
        if (proxy != null) {
            runCatching {
                proxy.setUiVisible(false)
                proxy.unregisterCallback(callback)
            }
        }
        runCatching { appContext.unbindService(connection) }
    }

    fun setUiVisible(visible: Boolean) {
        runCatching { service?.setUiVisible(visible) }
    }

    fun readAppProcessPssKb(): Int {
        val info = Debug.MemoryInfo()
        Debug.getMemoryInfo(info)
        return info.totalPss
    }

    suspend fun fetchStatus(): CoreStatus? = withContext(Dispatchers.IO) {
        val raw = runCatching { service?.getStatusJson() }.getOrNull() ?: return@withContext null
        runCatching { codec.decodeFromString<CoreStatus>(raw) }.getOrNull()?.also {
            _status.value = it
        }
    }

    suspend fun fetchMemorySnapshot(): MemorySnapshot? = withContext(Dispatchers.IO) {
        val raw = runCatching { service?.getMemorySnapshotJson() }.getOrNull() ?: return@withContext null
        runCatching { codec.decodeFromString<MemorySnapshot>(raw) }.getOrNull()
    }

    suspend fun fetchProfileMeta(): ProfileMeta? = withContext(Dispatchers.IO) {
        val raw = runCatching { service?.getProfileMetaJson() }.getOrNull() ?: return@withContext null
        runCatching { codec.decodeFromString<ProfileMeta>(raw) }.getOrNull()
    }

    suspend fun readActiveProfileYaml(): String = withContext(Dispatchers.IO) {
        runCatching { service?.readActiveProfileYaml() }.getOrNull().orEmpty()
    }

    suspend fun saveAndApplyProfile(name: String, yamlContent: String): CoreStatus? =
        withContext(Dispatchers.IO) {
            val raw = runCatching { service?.saveAndApplyProfile(name, yamlContent) }.getOrNull()
                ?: return@withContext null
            runCatching { codec.decodeFromString<CoreStatus>(raw) }.getOrNull()?.also {
                _status.value = it
            }
        }

    suspend fun startVpn(): CoreStatus? = withContext(Dispatchers.IO) {
        val raw = runCatching { service?.startVpn() }.getOrNull() ?: return@withContext null
        runCatching { codec.decodeFromString<CoreStatus>(raw) }.getOrNull()?.also {
            _status.value = it
        }
    }

    suspend fun stopVpn(): CoreStatus? = withContext(Dispatchers.IO) {
        val raw = runCatching { service?.stopVpn() }.getOrNull() ?: return@withContext null
        runCatching { codec.decodeFromString<CoreStatus>(raw) }.getOrNull()?.also {
            _status.value = it
        }
    }

    suspend fun setMode(mode: ProxyMode): CoreStatus? = withContext(Dispatchers.IO) {
        val raw = runCatching { service?.setMode(mode.wireValue) }.getOrNull() ?: return@withContext null
        runCatching { codec.decodeFromString<CoreStatus>(raw) }.getOrNull()?.also {
            _status.value = it
        }
    }

    suspend fun setMitmCapture(enabled: Boolean): CoreStatus? = withContext(Dispatchers.IO) {
        val raw = runCatching { service?.setMitmCapture(enabled) }.getOrNull() ?: return@withContext null
        runCatching { codec.decodeFromString<CoreStatus>(raw) }.getOrNull()?.also {
            _status.value = it
        }
    }

    suspend fun releaseMemory(): MemorySnapshot? = withContext(Dispatchers.IO) {
        val raw = runCatching { service?.releaseMemory() }.getOrNull() ?: return@withContext null
        runCatching { codec.decodeFromString<MemorySnapshot>(raw) }.getOrNull()
    }

    suspend fun queryRequests(
        query: String = "",
        activeOnly: Boolean = false,
        limit: Int = 100,
        offset: Int = 0,
    ): RequestPage = withContext(Dispatchers.IO) {
        val raw = runCatching {
            service?.queryRequestsJson(query, activeOnly, limit, offset)
        }.getOrNull() ?: return@withContext RequestPage()
        runCatching { codec.decodeFromString<RequestPage>(raw) }.getOrDefault(RequestPage())
    }

    suspend fun queryDns(
        query: String = "",
        limit: Int = 100,
        offset: Int = 0,
    ): DnsPage = withContext(Dispatchers.IO) {
        val raw = runCatching { service?.queryDnsJson(query, limit, offset) }.getOrNull()
            ?: return@withContext DnsPage()
        runCatching { codec.decodeFromString<DnsPage>(raw) }.getOrDefault(DnsPage())
    }

    suspend fun clearObservabilityHistory() = withContext(Dispatchers.IO) {
        runCatching { service?.clearObservabilityHistory() }
    }

    suspend fun invokeRpc(method: String, paramsJson: String? = null): RpcCallResult =
        withContext(Dispatchers.IO) {
            val raw = runCatching { service?.invokeRpc(method, paramsJson) }.getOrNull()
                ?: return@withContext RpcCallResult(ok = false, errorKind = "disconnected", errorMessage = "Core IPC not connected")
            runCatching { codec.decodeFromString<RpcCallResult>(raw) }
                .getOrElse { RpcCallResult(ok = false, errorKind = "decode", errorMessage = it.message) }
        }

    suspend fun invokeRpcLargePayload(method: String, paramsJson: String? = null): RpcCallResult =
        withContext(Dispatchers.IO) {
            val pfd = runCatching { service?.invokeRpcLargePayload(method, paramsJson) }.getOrNull()
                ?: return@withContext RpcCallResult(ok = false, errorKind = "disconnected", errorMessage = "Core IPC not connected")
            val text = ParcelFileDescriptor.AutoCloseInputStream(pfd).use { input ->
                input.readBytes().toString(Charsets.UTF_8)
            }
            runCatching { codec.decodeFromString<RpcCallResult>(text) }
                .getOrElse { RpcCallResult(ok = false, errorKind = "decode", errorMessage = it.message) }
        }
}
