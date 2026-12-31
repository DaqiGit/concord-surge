package io.concordsurge.core.runtime

import io.concordsurge.shared.model.RequestRecord
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.contentOrNull
import kotlinx.serialization.json.jsonPrimitive

/** Lightweight snapshot of a policy group's current selection from `proxy.groups`. */
internal data class GroupSnapshot(
    val name: String,
    val type: String,
    val now: String,
)

internal data class SelectAndCloseOutcome(
    val changed: Boolean,
    val attemptedCloseCount: Int,
    val closedCount: Int,
)

/**
 * Pure-JVM selector and coordinator that identifies and batch-closes stale active connections
 * after a manual policy-group switch (`CoreRuntime.selectProxy` / `ControllerApi.selectProxy`).
 *
 * Automatic core-side group switches (`url-test` / `fallback` / `smart`) never invoke this path.
 */
internal object ProxySelectionCloser {

    const val CLOSE_BATCH_SIZE = 200

    /** Group types without a single deterministic outbound exit node. */
    private val NON_DETERMINISTIC_GROUP_TYPES = setOf(
        "load-balance",
        "smart",
        "relay",
    )

    fun parseGroupSnapshots(groupsJson: JsonObject?): Map<String, GroupSnapshot> {
        val arr = groupsJson?.get("groups") as? JsonArray ?: return emptyMap()
        val out = LinkedHashMap<String, GroupSnapshot>(arr.size)
        for (elem in arr) {
            val obj = elem as? JsonObject ?: continue
            val name = obj["name"]?.jsonPrimitive?.contentOrNull?.takeIf { it.isNotBlank() } ?: continue
            val type = obj["type"]?.jsonPrimitive?.contentOrNull.orEmpty()
            val now = obj["now"]?.jsonPrimitive?.contentOrNull.orEmpty()
            out[name] = GroupSnapshot(name = name, type = type, now = now)
        }
        return out
    }

    /**
     * Walks `now` pointers from [target] through [groups] to resolve the final concrete exit node.
     *
     * Returns `null` when [target] is blank, enters a cycle, or lands on a group type without a
     * single deterministic exit (`load-balance`, `smart`, `relay`) or an empty `now`.
     */
    fun resolveFinalExit(
        target: String,
        groups: Map<String, GroupSnapshot>,
    ): String? {
        if (target.isBlank()) return null
        val visited = HashSet<String>()
        var current = target
        while (true) {
            val group = groups[current] ?: return current
            if (!visited.add(current)) return null
            if (group.type.trim().lowercase() in NON_DETERMINISTIC_GROUP_TYPES) return null
            if (group.now.isBlank()) return null
            current = group.now
        }
    }

    /**
     * Returns IDs of active connections affected by switching [groupName] to [newProxyName].
     *
     * - Returns empty when the pick did not change (`rpcChanged == false` or `previous == newProxyName`).
     * - Skips closed connections and `isDropping` (`REJECT-DROP`) connections.
     * - Only considers connections whose `chains` contain [groupName] (naturally covering nested groups
     *   while leaving `DIRECT` and unrelated groups untouched).
     * - Keeps connections whose `exitNode` already equals the resolved final exit of [newProxyName].
     */
    fun findAffectedConnectionIds(
        groupName: String,
        newProxyName: String,
        groupsBefore: Map<String, GroupSnapshot>,
        activeConnections: List<RequestRecord>,
        rpcChanged: Boolean? = null,
    ): List<Long> {
        if (groupName.isBlank()) return emptyList()
        if (rpcChanged == false) return emptyList()

        val previousSelection = groupsBefore[groupName]?.now?.takeIf { it.isNotBlank() }
        if (previousSelection != null && previousSelection == newProxyName) {
            return emptyList()
        }

        val groupsAfter = LinkedHashMap<String, GroupSnapshot>(groupsBefore.size + 1).apply {
            putAll(groupsBefore)
            val existing = groupsBefore[groupName]
            put(
                groupName,
                existing?.copy(now = newProxyName) ?: GroupSnapshot(groupName, "select", newProxyName),
            )
        }
        val resolvedNewExit = resolveFinalExit(newProxyName, groupsAfter)

        val ids = LinkedHashSet<Long>()
        for (rec in activeConnections) {
            if (!rec.isEffectiveActive) continue
            if (groupName !in rec.chains) continue
            if (resolvedNewExit != null && rec.exitNode == resolvedNewExit) continue
            ids += rec.id
        }
        return ids.toList()
    }

    /**
     * Runs the full manual-selection flow: snapshot groups -> `proxy.select` -> persist pick ->
     * batch-close stale connections. Close failures are reported via [onCloseFailure] and never
     * fail an already-succeeded selection.
     */
    suspend fun selectAndCloseStale(
        groupName: String,
        proxyName: String,
        fetchGroups: suspend () -> Map<String, GroupSnapshot>,
        performSelect: suspend () -> Boolean?,
        persistSelection: () -> Unit,
        activeConnections: () -> List<RequestRecord>,
        closeConnectionsBatch: suspend (List<Long>) -> Unit,
        onCloseFailure: (Throwable) -> Unit = {},
        batchSize: Int = CLOSE_BATCH_SIZE,
    ): SelectAndCloseOutcome {
        val groupsBefore = runCatching { fetchGroups() }.getOrDefault(emptyMap())
        val rpcChanged = performSelect()
        persistSelection()

        val idsToClose = findAffectedConnectionIds(
            groupName = groupName,
            newProxyName = proxyName,
            groupsBefore = groupsBefore,
            activeConnections = activeConnections(),
            rpcChanged = rpcChanged,
        )
        var closedCount = 0
        if (idsToClose.isNotEmpty()) {
            val safeBatch = batchSize.coerceAtLeast(1)
            for (batch in idsToClose.chunked(safeBatch)) {
                val res = runCatching { closeConnectionsBatch(batch) }
                if (res.isSuccess) {
                    closedCount += batch.size
                } else {
                    onCloseFailure(res.exceptionOrNull() ?: IllegalStateException("connection.close failed"))
                }
            }
        }
        val changed = rpcChanged ?: (groupsBefore[groupName]?.now != proxyName)
        return SelectAndCloseOutcome(
            changed = changed,
            attemptedCloseCount = idsToClose.size,
            closedCount = closedCount,
        )
    }
}
