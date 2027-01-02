package io.concordsurge.core.runtime

import io.concordsurge.core.rpc.JsonRpcClient
import io.concordsurge.core.rpc.StreamHandle
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.put

/**
 * Manages the four core-level RPC streams (`traffic.watch`, `log.watch`, `engine.state`,
 * `mesh.watch`) with strict `isActive` liveness checks and automatic `$/resync` recovery.
 *
 * Pure-JVM testable against [JsonRpcClient] without Android runtime dependencies.
 */
internal class CoreWatchResyncCoordinator(
    private val onScheduleResync: () -> Unit,
) {
    @Volatile
    var trafficStream: StreamHandle? = null
        private set

    @Volatile
    var trafficIntervalMs: Int = 0
        private set

    @Volatile
    var logStream: StreamHandle? = null
        private set

    @Volatile
    var logLevel: String = ""
        private set

    @Volatile
    var engineStream: StreamHandle? = null
        private set

    @Volatile
    var meshStream: StreamHandle? = null
        private set

    suspend fun ensureTrafficWatchLocked(
        client: JsonRpcClient,
        intervalMs: Int,
        onTrafficObject: (JsonObject) -> Unit,
    ) {
        if (intervalMs == trafficIntervalMs && (trafficStream?.isActive == true || intervalMs == 0)) return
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
                (snapshot as? JsonObject)?.let(onTrafficObject)
            },
            onEvents = { events, _ ->
                (events.lastOrNull() as? JsonObject)?.let(onTrafficObject)
            },
            onResync = {
                trafficStream = null
                trafficIntervalMs = 0
                onScheduleResync()
            },
        )
    }

    suspend fun ensureLogWatchLocked(
        client: JsonRpcClient,
        level: String,
        onLogs: (List<JsonElement>, Int) -> Unit,
    ) {
        if (logStream?.isActive == true && level == logLevel) return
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
            onEvents = onLogs,
            onResync = {
                logStream = null
                logLevel = ""
                onScheduleResync()
            },
        )
    }

    suspend fun refreshEngineLocked(
        client: JsonRpcClient,
        onEngineEvent: (JsonElement?) -> Unit,
    ) {
        engineStream?.cancel()
        engineStream = null
        engineStream = client.subscribe(
            method = "engine.state",
            onSnapshot = { onEngineEvent(it) },
            onEvents = { events, _ -> onEngineEvent(events.lastOrNull()) },
            onResync = {
                engineStream = null
                onScheduleResync()
            },
        )
    }

    suspend fun ensureEngineWatchIfNeededLocked(
        client: JsonRpcClient,
        configRunning: Boolean,
        onEngineEvent: (JsonElement?) -> Unit,
    ) {
        if (engineStream?.isActive != true && configRunning) {
            refreshEngineLocked(client, onEngineEvent)
        }
    }

    suspend fun ensureMeshWatchLocked(
        client: JsonRpcClient,
        onMeshEvent: (JsonElement?) -> Unit,
    ) {
        if (meshStream?.isActive == true) return
        meshStream?.cancel()
        meshStream = null
        meshStream = client.subscribe(
            method = "mesh.watch",
            params = buildJsonObject { put("network", "tailscale") },
            onSnapshot = { onMeshEvent(it) },
            onEvents = { events, _ -> onMeshEvent(events.lastOrNull()) },
            onResync = {
                meshStream = null
                onScheduleResync()
            },
        )
    }

    fun clearAll() {
        runCatching { trafficStream?.cancel() }
        runCatching { logStream?.cancel() }
        runCatching { engineStream?.cancel() }
        runCatching { meshStream?.cancel() }
        trafficStream = null
        trafficIntervalMs = 0
        logStream = null
        logLevel = ""
        engineStream = null
        meshStream = null
    }
}
