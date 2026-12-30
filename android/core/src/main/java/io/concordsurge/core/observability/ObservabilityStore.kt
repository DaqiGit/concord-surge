package io.concordsurge.core.observability

import io.concordsurge.shared.model.ConnectionEndInfo
import io.concordsurge.shared.model.ConnectionFailureInfo
import io.concordsurge.shared.model.ConnectionTiming
import io.concordsurge.shared.model.CoreSettings
import io.concordsurge.shared.model.DnsFilterMode
import io.concordsurge.shared.model.DnsPage
import io.concordsurge.shared.model.DnsRecord
import io.concordsurge.shared.model.PolicyStatsSnapshot
import io.concordsurge.shared.model.RequestFilterMode
import io.concordsurge.shared.model.RequestPage
import io.concordsurge.shared.model.RequestRecord
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.booleanOrNull
import kotlinx.serialization.json.intOrNull
import kotlinx.serialization.json.jsonPrimitive
import kotlinx.serialization.json.longOrNull

/**
 * Bounded in-memory ring buffer maintained inside the `:core` process to store both active
 * connections and closed request/DNS history (since Concord itself does not retain history).
 */
class ObservabilityStore(
    private var maxRequests: Int = CoreSettings.DEFAULT_HISTORY,
    private var maxDns: Int = CoreSettings.DEFAULT_HISTORY,
) {
    private val lock = Any()

    // Active connections keyed by Concord's monotonic connection id.
    private val active = LinkedHashMap<Long, RequestRecord>()

    // Last timestamp (ms) we observed a traffic counter sample for each active connection.
    private val lastCounterSampleMs = HashMap<Long, Long>()

    // Closed historical requests ordered oldest -> newest, capped at maxRequests.
    private val closedHistory = ArrayDeque<RequestRecord>()

    // DNS query entries ordered oldest -> newest, capped at maxDns.
    private val dnsHistory = ArrayDeque<DnsRecord>()

    // Unbounded session counters + 60s rolling storm detector per policy / host / app.
    private val policyStats = PolicyStatsTracker()

    data class Counts(
        val activeConnections: Int,
        val recentRequests: Int,
        val recentDns: Int,
        /** Moves with every change: once the rings are full the sizes alone stand still. */
        val revision: Long = 0L,
    )

    private var revision = 0L

    fun counts(): Counts = synchronized(lock) { countsLocked() }

    fun activeRecords(): List<RequestRecord> = synchronized(lock) { active.values.toList() }

    fun closedRecords(): List<RequestRecord> = synchronized(lock) { closedHistory.toList() }

    fun policyStatsSnapshot(): PolicyStatsSnapshot = synchronized(lock) {
        policyStats.snapshot(active.values)
    }

    fun resetPolicyStats(): Counts = synchronized(lock) {
        policyStats.reset()
        changedLocked()
    }

    fun setLimits(maxRequests: Int, maxDns: Int): Counts = synchronized(lock) {
        this.maxRequests = maxRequests
        this.maxDns = maxDns
        evictClosedLocked()
        evictDnsLocked()
        changedLocked()
    }

    fun applyConnectionSnapshot(snapshot: JsonElement?): Counts = synchronized(lock) {
        val previous = LinkedHashMap(active)
        active.clear()
        val now = System.currentTimeMillis()
        val connections = (snapshot as? JsonObject)?.get("connections") as? JsonArray
        if (connections != null) {
            for (item in connections) {
                val obj = item as? JsonObject ?: continue
                val record = parseConnectionInfo(obj, isActive = true) ?: continue
                val prev = previous[record.id]
                active[record.id] = record
                policyStats.recordOpened(record)
                if (prev != null) {
                    val deltaUp = (record.upload - prev.upload).coerceAtLeast(0L)
                    val deltaDown = (record.download - prev.download).coerceAtLeast(0L)
                    val prevAt = lastCounterSampleMs[record.id] ?: prev.beganMs.takeIf { it > 0L } ?: now
                    if (deltaUp > 0L || deltaDown > 0L) {
                        policyStats.recordTrafficDelta(record, deltaUp, deltaDown, (now - prevAt).coerceAtLeast(1_000L), prevAt)
                    }
                } else if (record.upload > 0L || record.download > 0L) {
                    val began = record.beganMs.takeIf { it > 0L } ?: now
                    policyStats.recordTrafficDelta(record, record.upload, record.download, (now - began).coerceAtLeast(1_000L), began)
                }
                lastCounterSampleMs[record.id] = now
            }
        }
        // Connections that ended while nobody was subscribed belong in the history.
        for ((id, record) in previous) {
            if (id in active) continue
            lastCounterSampleMs.remove(id)
            val closedRecord = record.copy(active = false, end = record.end ?: ConnectionEndInfo(endedAt = now))
            closedHistory.addLast(closedRecord)
            policyStats.recordClosed(closedRecord)
        }
        evictClosedLocked()
        changedLocked()
    }

    /**
     * Applies a Concord `ConnectionDelta` following the exact ordering contract in `schema/api.json`:
     * 1. `opened` (replaces existing entry if repeated)
     * 2. `counters` (updates upload/download totals)
     * 3. `ended` (attaches end reason / timestamp / message)
     * 4. `closed` (moves entry from active table into bounded history ring buffer)
     */
    fun applyConnectionDelta(deltaObj: JsonObject): Counts = synchronized(lock) {
        val now = System.currentTimeMillis()
        val opened = deltaObj["opened"] as? JsonArray
        if (opened != null) {
            for (elem in opened) {
                val obj = elem as? JsonObject ?: continue
                val rec = parseConnectionInfo(obj, isActive = true) ?: continue
                active[rec.id] = rec
                lastCounterSampleMs[rec.id] = rec.beganMs.takeIf { it > 0L } ?: now
                policyStats.recordOpened(rec)
                if (rec.upload > 0L || rec.download > 0L) {
                    val began = rec.beganMs.takeIf { it > 0L } ?: now
                    val elapsed = (now - began).coerceAtLeast(1_000L)
                    policyStats.recordTrafficDelta(rec, rec.upload, rec.download, elapsed, began)
                    lastCounterSampleMs[rec.id] = now
                }
            }
        }

        val counters = deltaObj["counters"] as? JsonArray
        if (counters != null) {
            for (elem in counters) {
                val obj = elem as? JsonObject ?: continue
                val id = obj.long("id") ?: continue
                val up = obj.long("upload") ?: 0L
                val down = obj.long("download") ?: 0L
                val existing = active[id] ?: continue
                val deltaUp = (up - existing.upload).coerceAtLeast(0L)
                val deltaDown = (down - existing.download).coerceAtLeast(0L)
                val prevAt = lastCounterSampleMs[id] ?: existing.beganMs.takeIf { it > 0L } ?: now
                val elapsedMs = (now - prevAt).coerceAtLeast(1_000L)
                val updated = existing.copy(upload = up, download = down)
                active[id] = updated
                if (deltaUp > 0L || deltaDown > 0L) {
                    policyStats.recordTrafficDelta(updated, deltaUp, deltaDown, elapsedMs, prevAt)
                    lastCounterSampleMs[id] = now
                }
            }
        }

        val endedById = HashMap<Long, ConnectionEndInfo>()
        val ended = deltaObj["ended"] as? JsonArray
        if (ended != null) {
            for (elem in ended) {
                val obj = elem as? JsonObject ?: continue
                val id = obj.long("id") ?: continue
                endedById[id] = ConnectionEndInfo(
                    reason = obj.str("reason") ?: "finished",
                    endedAt = obj.long("endedAt") ?: 0L,
                    message = obj.str("message") ?: "",
                )
            }
        }

        val closed = deltaObj["closed"] as? JsonArray
        if (closed != null) {
            for (elem in closed) {
                val id = elem.jsonPrimitive.longOrNull ?: continue
                val rec = active.remove(id) ?: continue
                lastCounterSampleMs.remove(id)
                val endInfo = endedById[id] ?: rec.end ?: ConnectionEndInfo(
                    reason = if (rec.failure != null) "failed" else "finished",
                    endedAt = now,
                )
                val closedRecord = rec.copy(active = false, end = endInfo)
                closedHistory.addLast(closedRecord)
                policyStats.recordClosed(closedRecord)
            }
            evictClosedLocked()
        }

        changedLocked()
    }

    fun appendDnsEntries(entries: List<JsonElement>): Counts = synchronized(lock) {
        for (elem in entries) {
            val obj = elem as? JsonObject ?: continue
            val rec = parseDnsEntry(obj) ?: continue
            dnsHistory.addLast(rec)
            policyStats.recordDns(rec)
        }
        evictDnsLocked()
        changedLocked()
    }

    fun getRequestById(id: Long): RequestRecord? = synchronized(lock) {
        active[id]?.let { return it }
        for (i in closedHistory.indices.reversed()) {
            val rec = closedHistory[i]
            if (rec.id == id) return rec
        }
        null
    }

    fun getDnsByIds(ids: LongArray): List<DnsRecord> = synchronized(lock) {
        if (ids.isEmpty()) return emptyList()
        val wanted = ids.toHashSet()
        val found = HashMap<Long, DnsRecord>(wanted.size)
        for (i in dnsHistory.indices.reversed()) {
            val rec = dnsHistory[i]
            if (rec.id in wanted) {
                found[rec.id] = rec
                if (found.size == wanted.size) break
            }
        }
        buildList {
            for (id in ids) {
                found[id]?.let(::add)
            }
        }
    }

    fun queryRequests(
        query: String = "",
        activeOnly: Boolean = false,
        limit: Int = 100,
        offset: Int = 0,
    ): RequestPage = queryRequestsFiltered(
        query = query,
        filterMode = if (activeOnly) RequestFilterMode.ACTIVE else RequestFilterMode.ALL,
        limit = limit,
        offset = offset,
    )

    fun queryRequestsFiltered(
        query: String = "",
        filterMode: RequestFilterMode = RequestFilterMode.ALL,
        limit: Int = 100,
        offset: Int = 0,
    ): RequestPage = synchronized(lock) {
        val needle = query.trim().lowercase()
        val combined = ArrayList<RequestRecord>(
            if (filterMode == RequestFilterMode.ACTIVE) active.size else active.size + closedHistory.size,
        )
        combined.addAll(active.values)
        if (filterMode != RequestFilterMode.ACTIVE) combined.addAll(closedHistory)
        // Newest first by id, which Concord counts up. Neither a snapshot nor the order in which
        // connections end says anything about when they began, and a row should not jump on ending.
        combined.sortByDescending { it.id }
        val filtered = combined.filter { rec ->
            matchesFilterMode(rec, filterMode) && (needle.isEmpty() || matchesRequest(rec, needle))
        }
        val safeOffset = offset.coerceAtLeast(0).coerceAtMost(filtered.size)
        val safeLimit = limit.coerceIn(1, 500)
        val end = (safeOffset + safeLimit).coerceAtMost(filtered.size)
        RequestPage(
            items = filtered.subList(safeOffset, end),
            activeCount = active.size,
            totalCount = filtered.size,
        )
    }

    fun queryDns(
        query: String = "",
        limit: Int = 100,
        offset: Int = 0,
    ): DnsPage = queryDnsFiltered(
        query = query,
        filterMode = DnsFilterMode.ALL,
        limit = limit,
        offset = offset,
    )

    fun queryDnsFiltered(
        query: String = "",
        filterMode: DnsFilterMode = DnsFilterMode.ALL,
        limit: Int = 100,
        offset: Int = 0,
    ): DnsPage = synchronized(lock) {
        val needle = query.trim().lowercase()
        val reversed = ArrayList<DnsRecord>(dnsHistory.size)
        for (i in dnsHistory.indices.reversed()) {
            val rec = dnsHistory[i]
            if (matchesDnsFilterMode(rec, filterMode) && (needle.isEmpty() || matchesDns(rec, needle))) {
                reversed.add(rec)
            }
        }
        val safeOffset = offset.coerceAtLeast(0).coerceAtMost(reversed.size)
        val safeLimit = limit.coerceIn(1, 500)
        val end = (safeOffset + safeLimit).coerceAtMost(reversed.size)
        DnsPage(
            items = reversed.subList(safeOffset, end),
            totalCount = reversed.size,
        )
    }

    fun clearHistory(): Counts = synchronized(lock) {
        closedHistory.clear()
        dnsHistory.clear()
        changedLocked()
    }

    private fun evictDnsLocked() {
        while (dnsHistory.size > maxDns) dnsHistory.removeFirst()
    }

    private fun evictClosedLocked() {
        val allowedClosed = (maxRequests - active.size).coerceAtLeast(0)
        while (closedHistory.size > allowedClosed) {
            closedHistory.removeFirst()
        }
    }

    private fun changedLocked(): Counts {
        revision++
        return countsLocked()
    }

    private fun countsLocked(): Counts = Counts(
        activeConnections = active.size,
        recentRequests = active.size + closedHistory.size,
        recentDns = dnsHistory.size,
        revision = revision,
    )

    private fun matchesFilterMode(rec: RequestRecord, mode: RequestFilterMode): Boolean =
        when (mode) {
            RequestFilterMode.ALL -> true
            RequestFilterMode.ACTIVE -> rec.active
            RequestFilterMode.PROXY -> rec.isProxy
            RequestFilterMode.DIRECT -> rec.isDirect
            RequestFilterMode.REJECT -> rec.isReject
            RequestFilterMode.FAILED -> rec.isFailed
            RequestFilterMode.MITM -> rec.mitm
        }

    private fun matchesDnsFilterMode(rec: DnsRecord, mode: DnsFilterMode): Boolean =
        when (mode) {
            DnsFilterMode.ALL -> true
            DnsFilterMode.UNCACHED -> !rec.cached
            DnsFilterMode.FAILED -> rec.isFailed
            DnsFilterMode.APP -> rec.initiator.equals("app", ignoreCase = true)
        }

    private fun matchesRequest(rec: RequestRecord, needle: String): Boolean {
        if (rec.displayHost.lowercase().contains(needle)) return true
        if (rec.host?.lowercase()?.contains(needle) == true) return true
        if (rec.sniffHost?.lowercase()?.contains(needle) == true) return true
        if (rec.destinationIp?.lowercase()?.contains(needle) == true) return true
        if (rec.process?.lowercase()?.contains(needle) == true) return true
        if (rec.rule.lowercase().contains(needle)) return true
        if (rec.rulePayload.lowercase().contains(needle)) return true
        if (rec.chains.any { it.lowercase().contains(needle) }) return true
        if (rec.failure?.kind?.lowercase()?.contains(needle) == true) return true
        if (rec.failure?.message?.lowercase()?.contains(needle) == true) return true
        if (rec.end?.reason?.lowercase()?.contains(needle) == true) return true
        if (rec.end?.message?.lowercase()?.contains(needle) == true) return true
        return false
    }

    private fun matchesDns(rec: DnsRecord, needle: String): Boolean {
        if (rec.domain.lowercase().contains(needle)) return true
        if (rec.qtype.lowercase().contains(needle)) return true
        if (rec.initiator.lowercase().contains(needle)) return true
        if (rec.upstream.lowercase().contains(needle)) return true
        if (rec.rcode.lowercase().contains(needle)) return true
        if (rec.error.lowercase().contains(needle)) return true
        if (rec.answers.any { it.lowercase().contains(needle) }) return true
        return false
    }

    companion object {

        fun parseConnectionInfo(obj: JsonObject, isActive: Boolean): RequestRecord? {
            val id = obj.long("id") ?: return null
            val failureObj = obj["failure"] as? JsonObject
            val failure = failureObj?.let {
                ConnectionFailureInfo(
                    kind = it.str("kind") ?: "other",
                    message = it.str("message") ?: "",
                )
            }
            val timingObj = obj["timing"] as? JsonObject
            val timing = timingObj?.let {
                ConnectionTiming(
                    accepted = it.long("accepted") ?: 0L,
                    dnsStart = it.long("dnsStart"),
                    dnsEnd = it.long("dnsEnd"),
                    routed = it.long("routed"),
                    dialStart = it.long("dialStart"),
                    connected = it.long("connected"),
                    tls = it.long("tls"),
                    dialEnd = it.long("dialEnd"),
                    targetTls = it.long("targetTls"),
                    decrypted = it.long("decrypted"),
                )
            }
            return RequestRecord(
                id = id,
                startMs = obj.long("start") ?: 0L,
                network = obj.str("network") ?: "tcp",
                sourceIp = obj.str("sourceIp") ?: "",
                sourcePort = obj.int("sourcePort") ?: 0,
                destinationIp = obj.str("destinationIp"),
                destinationPort = obj.int("destinationPort") ?: 0,
                host = obj.str("host"),
                sniffHost = obj.str("sniffHost"),
                inboundType = obj.str("inboundType") ?: "tun",
                dnsMode = obj.str("dnsMode"),
                uid = obj.int("uid"),
                process = obj.str("process"),
                chains = obj.stringList("chains"),
                providerChains = obj.stringList("providerChains"),
                rule = obj.str("rule") ?: "",
                rulePayload = obj.str("rulePayload") ?: "",
                ruleIndex = obj.int("ruleIndex"),
                upload = obj.long("upload") ?: 0L,
                download = obj.long("download") ?: 0L,
                mitm = obj.bool("mitm") ?: false,
                mitmRefused = obj.bool("mitmRefused") ?: false,
                active = isActive,
                timing = timing,
                failure = failure,
                dnsQueries = obj.longList("dnsQueries"),
            )
        }

        fun parseDnsEntry(obj: JsonObject): DnsRecord? {
            val domain = obj.str("domain") ?: return null
            return DnsRecord(
                id = obj.long("id") ?: 0L,
                domain = domain,
                qtype = obj.str("type") ?: "A",
                initiator = obj.str("initiator") ?: "app",
                upstream = obj.str("upstream") ?: "",
                cached = obj.bool("cached") ?: false,
                answers = obj.stringList("answers"),
                rcode = obj.str("rcode") ?: "",
                error = obj.str("error") ?: "",
                delayMs = obj.long("delay") ?: 0L,
                timeMs = obj.long("time") ?: 0L,
            )
        }

        private fun JsonObject.str(key: String): String? =
            this[key]?.let { el ->
                if (el is kotlinx.serialization.json.JsonNull) null else el.jsonPrimitive.content
            }

        private fun JsonObject.int(key: String): Int? =
            this[key]?.let { el ->
                if (el is kotlinx.serialization.json.JsonNull) null else el.jsonPrimitive.intOrNull
            }

        private fun JsonObject.long(key: String): Long? =
            this[key]?.let { el ->
                if (el is kotlinx.serialization.json.JsonNull) null else el.jsonPrimitive.longOrNull
            }

        private fun JsonObject.bool(key: String): Boolean? =
            this[key]?.let { el ->
                if (el is kotlinx.serialization.json.JsonNull) null else el.jsonPrimitive.booleanOrNull
            }

        private fun JsonObject.stringList(key: String): List<String> =
            (this[key] as? JsonArray)?.mapNotNull {
                runCatching { it.jsonPrimitive.content }.getOrNull()
            } ?: emptyList()

        private fun JsonObject.longList(key: String): List<Long> =
            (this[key] as? JsonArray)?.mapNotNull { it.jsonPrimitive.longOrNull } ?: emptyList()
    }
}
