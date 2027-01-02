package io.concordsurge.core.observability

import android.content.ContentValues
import android.content.Context
import android.database.sqlite.SQLiteDatabase
import android.database.sqlite.SQLiteOpenHelper
import io.concordsurge.shared.model.UsageDailyPoint
import io.concordsurge.shared.model.UsageRankItem
import io.concordsurge.shared.model.UsageStatsReport
import java.time.Instant
import java.time.ZoneId

/**
 * Composite aggregation key for persisted traffic usage:
 * local calendar day (`dayEpoch`) × `app` × `domain` × `node` × `direct`.
 */
data class UsageKey(
    val dayEpoch: Long,
    val app: String,
    val domain: String,
    val node: String,
    val direct: Boolean,
)

/** One aggregated usage record row stored in SQLite or an in-memory test backend. */
data class UsageRecordRow(
    val dayEpoch: Long,
    val app: String,
    val domain: String,
    val node: String,
    val direct: Boolean,
    val upBytes: Long,
    val downBytes: Long,
    val connections: Long,
) {
    val key: UsageKey
        get() = UsageKey(dayEpoch, app, domain, node, direct)
}

/** Persistence contract shared by [UsageDatabase] (SQLite) and [InMemoryUsageStore] (JVM tests). */
interface UsageStore {
    fun recordBatch(rows: List<UsageRecordRow>, nowDayEpoch: Long)

    /**
     * Atomically records `(coreInstanceId, batchId)` and applies [rows] inside the same
     * transaction. Returns `true` if newly committed, or `false` if this batch was already
     * committed (in which case [rows] are NOT re-applied).
     */
    fun recordBatchIfAbsent(
        coreInstanceId: String,
        batchId: Long,
        rows: List<UsageRecordRow>,
        nowDayEpoch: Long,
    ): Boolean

    fun pruneExpiredIfNeeded(nowDayEpoch: Long)

    fun queryReport(days: Int, nowMs: Long = System.currentTimeMillis(), topLimit: Int = DEFAULT_TOP_LIMIT): UsageStatsReport

    fun clearAll()

    companion object {
        const val DEFAULT_RETENTION_DAYS = 90
        const val DEFAULT_TOP_LIMIT = 50
    }
}

/**
 * Pure JVM helper for local day bucketing, batch pre-aggregation, 90-day retention cutoffs,
 * and report generation across daily trends and app / domain / node rankings.
 */
object UsageAggregator {

    fun dayEpochOf(epochMs: Long, zoneId: ZoneId = ZoneId.systemDefault()): Long {
        val safeMs = if (epochMs > 0L) epochMs else System.currentTimeMillis()
        return Instant.ofEpochMilli(safeMs).atZone(zoneId).toLocalDate().toEpochDay()
    }

    /**
     * Inclusive oldest day kept for [retentionDays] ending on [nowDayEpoch].
     * For example, `retentionDays = 90` retains `[nowDayEpoch - 89, nowDayEpoch]`.
     */
    fun retentionCutoffDay(nowDayEpoch: Long, retentionDays: Int = UsageStore.DEFAULT_RETENTION_DAYS): Long {
        val safeRetention = retentionDays.coerceAtLeast(1)
        return nowDayEpoch - (safeRetention - 1L)
    }

    /** Inclusive start day for a [days]-day query ending on [nowDayEpoch]. */
    fun queryStartDay(nowDayEpoch: Long, days: Int): Long {
        val safeDays = days.coerceIn(1, UsageStore.DEFAULT_RETENTION_DAYS)
        return nowDayEpoch - (safeDays - 1L)
    }

    /** Merges duplicate composite keys and drops rows with zero bytes and zero connections. */
    fun mergeRows(rows: Iterable<UsageRecordRow>): List<UsageRecordRow> {
        val acc = LinkedHashMap<UsageKey, MutableCounters>()
        for (row in rows) {
            val up = row.upBytes.coerceAtLeast(0L)
            val down = row.downBytes.coerceAtLeast(0L)
            val conns = row.connections.coerceAtLeast(0L)
            if (up == 0L && down == 0L && conns == 0L) continue
            val normalizedKey = UsageKey(
                dayEpoch = row.dayEpoch,
                app = row.app.trim(),
                domain = row.domain.trim().lowercase(),
                node = row.node.trim(),
                direct = row.direct,
            )
            val c = acc.getOrPut(normalizedKey) { MutableCounters() }
            c.up += up
            c.down += down
            c.connections += conns
        }
        return acc.entries.map { (k, c) ->
            UsageRecordRow(
                dayEpoch = k.dayEpoch,
                app = k.app,
                domain = k.domain,
                node = k.node,
                direct = k.direct,
                upBytes = c.up,
                downBytes = c.down,
                connections = c.connections,
            )
        }
    }

    /** Drops rows older than [retentionDays] relative to [nowDayEpoch]. */
    fun pruneExpired(
        rows: Iterable<UsageRecordRow>,
        nowDayEpoch: Long,
        retentionDays: Int = UsageStore.DEFAULT_RETENTION_DAYS,
    ): List<UsageRecordRow> {
        val cutoff = retentionCutoffDay(nowDayEpoch, retentionDays)
        return rows.filter { it.dayEpoch >= cutoff }
    }

    /**
     * Builds a complete [UsageStatsReport] for the last [days] days ending on `dayEpochOf(nowMs)`,
     * filling empty days in the daily series so trend charts share a continuous time axis.
     */
    fun buildReport(
        rows: Iterable<UsageRecordRow>,
        days: Int,
        nowMs: Long,
        zoneId: ZoneId = ZoneId.systemDefault(),
        topLimit: Int = UsageStore.DEFAULT_TOP_LIMIT,
    ): UsageStatsReport {
        val safeDays = days.coerceIn(1, UsageStore.DEFAULT_RETENTION_DAYS)
        val endDay = dayEpochOf(nowMs, zoneId)
        val startDay = queryStartDay(endDay, safeDays)

        val dailyMap = LinkedHashMap<Long, MutableDaily>(safeDays)
        for (d in startDay..endDay) {
            dailyMap[d] = MutableDaily(d)
        }

        val appMap = HashMap<String, MutableRank>()
        val domainMap = HashMap<String, MutableRank>()
        val nodeMap = HashMap<String, MutableRank>()

        var totalUp = 0L
        var totalDown = 0L
        var proxyBytes = 0L
        var directBytes = 0L
        var totalConnections = 0L

        for (row in rows) {
            if (row.dayEpoch < startDay || row.dayEpoch > endDay) continue
            val up = row.upBytes.coerceAtLeast(0L)
            val down = row.downBytes.coerceAtLeast(0L)
            val conns = row.connections.coerceAtLeast(0L)
            if (up == 0L && down == 0L && conns == 0L) continue
            val bytes = up + down

            totalUp += up
            totalDown += down
            if (row.direct) directBytes += bytes else proxyBytes += bytes
            totalConnections += conns

            dailyMap[row.dayEpoch]?.let { day ->
                if (row.direct) {
                    day.directUp += up
                    day.directDown += down
                } else {
                    day.proxyUp += up
                    day.proxyDown += down
                }
                day.connections += conns
            }

            val appKey = row.app.trim()
            if (appKey.isNotEmpty()) {
                appMap.getOrPut(appKey) { MutableRank(appKey) }.add(up, down, row.direct, conns)
            } else {
                appMap.getOrPut(UNATTRIBUTED_APP_KEY) { MutableRank(UNATTRIBUTED_APP_KEY) }
                    .add(up, down, row.direct, conns)
            }

            val domainKey = row.domain.trim().lowercase()
            if (domainKey.isNotEmpty()) {
                domainMap.getOrPut(domainKey) { MutableRank(domainKey) }.add(up, down, row.direct, conns)
            } else {
                domainMap.getOrPut(UNATTRIBUTED_DOMAIN_KEY) { MutableRank(UNATTRIBUTED_DOMAIN_KEY) }
                    .add(up, down, row.direct, conns)
            }

            val nodeKey = row.node.trim().ifEmpty { if (row.direct) "DIRECT" else UNATTRIBUTED_NODE_KEY }
            nodeMap.getOrPut(nodeKey) { MutableRank(nodeKey) }.add(up, down, row.direct, conns)
        }

        val daily = dailyMap.values.map { d ->
            UsageDailyPoint(
                dayEpoch = d.dayEpoch,
                proxyUpBytes = d.proxyUp,
                proxyDownBytes = d.proxyDown,
                directUpBytes = d.directUp,
                directDownBytes = d.directDown,
                connections = d.connections,
            )
        }

        val limit = topLimit.coerceAtLeast(1)
        return UsageStatsReport(
            days = safeDays,
            generatedAtMs = nowMs,
            totalUpBytes = totalUp,
            totalDownBytes = totalDown,
            proxyBytes = proxyBytes,
            directBytes = directBytes,
            totalConnections = totalConnections,
            daily = daily,
            topApps = toTopRanks(appMap, limit),
            topDomains = toTopRanks(domainMap, limit),
            topNodes = toTopRanks(nodeMap, limit),
        )
    }

    private fun toTopRanks(map: Map<String, MutableRank>, limit: Int): List<UsageRankItem> =
        map.values
            .sortedWith(
                compareByDescending<MutableRank> { it.up + it.down }
                    .thenByDescending { it.connections }
                    .thenBy { it.key },
            )
            .take(limit)
            .map { r ->
                UsageRankItem(
                    key = r.key,
                    upBytes = r.up,
                    downBytes = r.down,
                    proxyBytes = r.proxyBytes,
                    directBytes = r.directBytes,
                    connections = r.connections,
                )
            }

    const val UNATTRIBUTED_APP_KEY = ""
    const val UNATTRIBUTED_DOMAIN_KEY = ""
    const val UNATTRIBUTED_NODE_KEY = ""

    private class MutableCounters {
        var up: Long = 0L
        var down: Long = 0L
        var connections: Long = 0L
    }

    private class MutableDaily(val dayEpoch: Long) {
        var proxyUp: Long = 0L
        var proxyDown: Long = 0L
        var directUp: Long = 0L
        var directDown: Long = 0L
        var connections: Long = 0L
    }

    private class MutableRank(val key: String) {
        var up: Long = 0L
        var down: Long = 0L
        var proxyBytes: Long = 0L
        var directBytes: Long = 0L
        var connections: Long = 0L

        fun add(upDelta: Long, downDelta: Long, direct: Boolean, connDelta: Long) {
            up += upDelta
            down += downDelta
            val total = upDelta + downDelta
            if (direct) directBytes += total else proxyBytes += total
            connections += connDelta
        }
    }
}

/**
 * Pure JVM in-memory [UsageStore] implementation sharing the exact same merge, deduplication,
 * retention, and report semantics as [UsageDatabase], used for deterministic JUnit tests.
 */
class InMemoryUsageStore(
    private val retentionDays: Int = UsageStore.DEFAULT_RETENTION_DAYS,
    private val zoneId: ZoneId = ZoneId.systemDefault(),
) : UsageStore {

    private val lock = Any()
    private val rows = LinkedHashMap<UsageKey, UsageRecordRow>()
    private val committedBatches = LinkedHashMap<Pair<String, Long>, Long>()
    private var lastPrunedDay: Long? = null

    override fun recordBatch(rows: List<UsageRecordRow>, nowDayEpoch: Long) {
        val merged = UsageAggregator.mergeRows(rows)
        val cutoff = UsageAggregator.retentionCutoffDay(nowDayEpoch, retentionDays)
        synchronized(lock) {
            applyMergedRowsLocked(merged, cutoff)
            pruneLocked(nowDayEpoch, cutoff)
        }
    }

    override fun recordBatchIfAbsent(
        coreInstanceId: String,
        batchId: Long,
        rows: List<UsageRecordRow>,
        nowDayEpoch: Long,
    ): Boolean {
        val merged = UsageAggregator.mergeRows(rows)
        val cutoff = UsageAggregator.retentionCutoffDay(nowDayEpoch, retentionDays)
        val dedupKey = coreInstanceId to batchId
        synchronized(lock) {
            if (dedupKey in committedBatches) {
                return false
            }
            committedBatches[dedupKey] = nowDayEpoch
            applyMergedRowsLocked(merged, cutoff)
            pruneLocked(nowDayEpoch, cutoff)
            return true
        }
    }

    override fun pruneExpiredIfNeeded(nowDayEpoch: Long) {
        synchronized(lock) {
            if (lastPrunedDay == nowDayEpoch) return
            val cutoff = UsageAggregator.retentionCutoffDay(nowDayEpoch, retentionDays)
            pruneLocked(nowDayEpoch, cutoff)
        }
    }

    override fun queryReport(days: Int, nowMs: Long, topLimit: Int): UsageStatsReport {
        val endDay = UsageAggregator.dayEpochOf(nowMs, zoneId)
        val snapshot = synchronized(lock) {
            if (lastPrunedDay != endDay) {
                val cutoff = UsageAggregator.retentionCutoffDay(endDay, retentionDays)
                pruneLocked(endDay, cutoff)
            }
            rows.values.toList()
        }
        return UsageAggregator.buildReport(
            rows = snapshot,
            days = days,
            nowMs = nowMs,
            zoneId = zoneId,
            topLimit = topLimit,
        )
    }

    override fun clearAll() {
        synchronized(lock) {
            rows.clear()
            committedBatches.clear()
            lastPrunedDay = null
        }
    }

    fun snapshotRows(): List<UsageRecordRow> = synchronized(lock) { rows.values.toList() }

    fun committedBatchCount(): Int = synchronized(lock) { committedBatches.size }

    private fun applyMergedRowsLocked(merged: List<UsageRecordRow>, cutoff: Long) {
        for (row in merged) {
            if (row.dayEpoch < cutoff) continue
            val existing = this.rows[row.key]
            this.rows[row.key] = if (existing == null) {
                row
            } else {
                existing.copy(
                    upBytes = existing.upBytes + row.upBytes,
                    downBytes = existing.downBytes + row.downBytes,
                    connections = existing.connections + row.connections,
                )
            }
        }
    }

    private fun pruneLocked(nowDayEpoch: Long, cutoff: Long) {
        val it = this.rows.entries.iterator()
        while (it.hasNext()) {
            if (it.next().key.dayEpoch < cutoff) it.remove()
        }
        val batchIt = this.committedBatches.entries.iterator()
        while (batchIt.hasNext()) {
            if (batchIt.next().value < cutoff) batchIt.remove()
        }
        lastPrunedDay = nowDayEpoch
    }
}

/**
 * Zero-dependency SQLite-backed daily traffic ledger persisted in `:core`.
 * Aggregates incoming batches by local calendar day (`day_epoch`) × `app` × `domain` × `node` × `direct`
 * together with a `(core_instance_id, batch_id)` deduplication table inside a single atomic
 * transaction, and prunes records older than [retentionDays] (default 90 days) on write, DB open,
 * and first query of each day.
 */
class UsageDatabase(
    context: Context,
    dbName: String = DB_NAME,
    private val retentionDays: Int = UsageStore.DEFAULT_RETENTION_DAYS,
    private val zoneId: ZoneId = ZoneId.systemDefault(),
    private val nowMs: () -> Long = System::currentTimeMillis,
) : SQLiteOpenHelper(context.applicationContext, dbName, null, DB_VERSION), UsageStore {

    private val dbLock = Any()

    @Volatile
    private var lastPrunedDayCache: Long = Long.MIN_VALUE

    override fun onCreate(db: SQLiteDatabase) {
        createSchema(db)
    }

    override fun onUpgrade(db: SQLiteDatabase, oldVersion: Int, newVersion: Int) {
        if (oldVersion < 2) {
            createDeduplicationAndMetaTables(db)
        }
    }

    override fun onOpen(db: SQLiteDatabase) {
        super.onOpen(db)
        if (!db.isReadOnly) {
            val today = UsageAggregator.dayEpochOf(nowMs(), zoneId)
            runCatching { pruneExpiredIfNeededOnDb(db, today) }
        }
    }

    private fun createSchema(db: SQLiteDatabase) {
        db.execSQL(
            """
            CREATE TABLE IF NOT EXISTS $TABLE_USAGE (
                $COL_DAY INTEGER NOT NULL,
                $COL_APP TEXT NOT NULL,
                $COL_DOMAIN TEXT NOT NULL,
                $COL_NODE TEXT NOT NULL,
                $COL_DIRECT INTEGER NOT NULL,
                $COL_UP INTEGER NOT NULL DEFAULT 0,
                $COL_DOWN INTEGER NOT NULL DEFAULT 0,
                $COL_CONNS INTEGER NOT NULL DEFAULT 0,
                PRIMARY KEY ($COL_DAY, $COL_APP, $COL_DOMAIN, $COL_NODE, $COL_DIRECT)
            )
            """.trimIndent(),
        )
        db.execSQL("CREATE INDEX IF NOT EXISTS idx_usage_daily_day ON $TABLE_USAGE($COL_DAY)")
        createDeduplicationAndMetaTables(db)
    }

    private fun createDeduplicationAndMetaTables(db: SQLiteDatabase) {
        db.execSQL(
            """
            CREATE TABLE IF NOT EXISTS $TABLE_COMMITTED_BATCHES (
                $COL_INSTANCE_ID TEXT NOT NULL,
                $COL_BATCH_ID INTEGER NOT NULL,
                $COL_DAY INTEGER NOT NULL,
                PRIMARY KEY ($COL_INSTANCE_ID, $COL_BATCH_ID)
            )
            """.trimIndent(),
        )
        db.execSQL("CREATE INDEX IF NOT EXISTS idx_usage_batches_day ON $TABLE_COMMITTED_BATCHES($COL_DAY)")
        db.execSQL(
            """
            CREATE TABLE IF NOT EXISTS $TABLE_META (
                $COL_META_KEY TEXT PRIMARY KEY,
                $COL_META_VALUE TEXT NOT NULL
            )
            """.trimIndent(),
        )
    }

    override fun recordBatch(rows: List<UsageRecordRow>, nowDayEpoch: Long) {
        val merged = UsageAggregator.mergeRows(rows)
        val cutoff = UsageAggregator.retentionCutoffDay(nowDayEpoch, retentionDays)
        synchronized(dbLock) {
            val db = writableDatabase
            db.beginTransaction()
            try {
                upsertMergedRows(db, merged, cutoff)
                pruneTablesInTransaction(db, nowDayEpoch, cutoff)
                db.setTransactionSuccessful()
                lastPrunedDayCache = nowDayEpoch
            } finally {
                db.endTransaction()
            }
        }
    }

    override fun recordBatchIfAbsent(
        coreInstanceId: String,
        batchId: Long,
        rows: List<UsageRecordRow>,
        nowDayEpoch: Long,
    ): Boolean {
        val merged = UsageAggregator.mergeRows(rows)
        val cutoff = UsageAggregator.retentionCutoffDay(nowDayEpoch, retentionDays)
        synchronized(dbLock) {
            val db = writableDatabase
            db.beginTransaction()
            try {
                val batchValues = ContentValues(3).apply {
                    put(COL_INSTANCE_ID, coreInstanceId)
                    put(COL_BATCH_ID, batchId)
                    put(COL_DAY, nowDayEpoch)
                }
                val insertedRowId = db.insertWithOnConflict(
                    TABLE_COMMITTED_BATCHES,
                    null,
                    batchValues,
                    SQLiteDatabase.CONFLICT_IGNORE,
                )
                if (insertedRowId == -1L) {
                    db.setTransactionSuccessful()
                    return false
                }
                upsertMergedRows(db, merged, cutoff)
                pruneTablesInTransaction(db, nowDayEpoch, cutoff)
                db.setTransactionSuccessful()
                lastPrunedDayCache = nowDayEpoch
                return true
            } finally {
                db.endTransaction()
            }
        }
    }

    override fun pruneExpiredIfNeeded(nowDayEpoch: Long) {
        if (lastPrunedDayCache == nowDayEpoch) return
        synchronized(dbLock) {
            if (lastPrunedDayCache == nowDayEpoch) return
            pruneExpiredIfNeededOnDb(writableDatabase, nowDayEpoch)
        }
    }

    override fun queryReport(days: Int, nowMs: Long, topLimit: Int): UsageStatsReport {
        val safeDays = days.coerceIn(1, retentionDays)
        val endDay = UsageAggregator.dayEpochOf(nowMs, zoneId)
        val startDay = UsageAggregator.queryStartDay(endDay, safeDays)
        val loaded = ArrayList<UsageRecordRow>(128)
        synchronized(dbLock) {
            if (lastPrunedDayCache != endDay) {
                runCatching { pruneExpiredIfNeededOnDb(writableDatabase, endDay) }
            }
            val db = readableDatabase
            db.query(
                TABLE_USAGE,
                arrayOf(COL_DAY, COL_APP, COL_DOMAIN, COL_NODE, COL_DIRECT, COL_UP, COL_DOWN, COL_CONNS),
                "$COL_DAY >= ? AND $COL_DAY <= ?",
                arrayOf(startDay.toString(), endDay.toString()),
                null,
                null,
                null,
            ).use { cursor ->
                while (cursor.moveToNext()) {
                    loaded.add(
                        UsageRecordRow(
                            dayEpoch = cursor.getLong(0),
                            app = cursor.getString(1).orEmpty(),
                            domain = cursor.getString(2).orEmpty(),
                            node = cursor.getString(3).orEmpty(),
                            direct = cursor.getInt(4) != 0,
                            upBytes = cursor.getLong(5),
                            downBytes = cursor.getLong(6),
                            connections = cursor.getLong(7),
                        ),
                    )
                }
            }
        }
        return UsageAggregator.buildReport(
            rows = loaded,
            days = safeDays,
            nowMs = nowMs,
            zoneId = zoneId,
            topLimit = topLimit,
        )
    }

    override fun clearAll() {
        synchronized(dbLock) {
            val db = writableDatabase
            db.beginTransaction()
            try {
                db.delete(TABLE_USAGE, null, null)
                db.delete(TABLE_COMMITTED_BATCHES, null, null)
                db.delete(TABLE_META, "$COL_META_KEY = ?", arrayOf(META_LAST_PRUNED_DAY))
                db.setTransactionSuccessful()
                lastPrunedDayCache = Long.MIN_VALUE
            } finally {
                db.endTransaction()
            }
        }
    }

    private fun upsertMergedRows(db: SQLiteDatabase, merged: List<UsageRecordRow>, cutoff: Long) {
        if (merged.isEmpty()) return
        val updateStmt = db.compileStatement(
            "UPDATE $TABLE_USAGE SET $COL_UP = $COL_UP + ?, $COL_DOWN = $COL_DOWN + ?, $COL_CONNS = $COL_CONNS + ? " +
                "WHERE $COL_DAY = ? AND $COL_APP = ? AND $COL_DOMAIN = ? AND $COL_NODE = ? AND $COL_DIRECT = ?",
        )
        try {
            for (row in merged) {
                if (row.dayEpoch < cutoff) continue
                val directInt = if (row.direct) 1L else 0L
                updateStmt.clearBindings()
                updateStmt.bindLong(1, row.upBytes)
                updateStmt.bindLong(2, row.downBytes)
                updateStmt.bindLong(3, row.connections)
                updateStmt.bindLong(4, row.dayEpoch)
                updateStmt.bindString(5, row.app)
                updateStmt.bindString(6, row.domain)
                updateStmt.bindString(7, row.node)
                updateStmt.bindLong(8, directInt)
                val updated = updateStmt.executeUpdateDelete()
                if (updated == 0) {
                    val values = ContentValues(8).apply {
                        put(COL_DAY, row.dayEpoch)
                        put(COL_APP, row.app)
                        put(COL_DOMAIN, row.domain)
                        put(COL_NODE, row.node)
                        put(COL_DIRECT, directInt)
                        put(COL_UP, row.upBytes)
                        put(COL_DOWN, row.downBytes)
                        put(COL_CONNS, row.connections)
                    }
                    db.insertOrThrow(TABLE_USAGE, null, values)
                }
            }
        } finally {
            updateStmt.close()
        }
    }

    private fun pruneExpiredIfNeededOnDb(db: SQLiteDatabase, nowDayEpoch: Long) {
        val persistedLast = db.query(
            TABLE_META,
            arrayOf(COL_META_VALUE),
            "$COL_META_KEY = ?",
            arrayOf(META_LAST_PRUNED_DAY),
            null,
            null,
            null,
        ).use { cursor ->
            if (cursor.moveToFirst()) cursor.getString(0)?.toLongOrNull() else null
        }
        if (persistedLast != null && persistedLast >= nowDayEpoch) {
            lastPrunedDayCache = persistedLast
            return
        }
        val cutoff = UsageAggregator.retentionCutoffDay(nowDayEpoch, retentionDays)
        db.beginTransaction()
        try {
            pruneTablesInTransaction(db, nowDayEpoch, cutoff)
            db.setTransactionSuccessful()
            lastPrunedDayCache = nowDayEpoch
        } finally {
            db.endTransaction()
        }
    }

    private fun pruneTablesInTransaction(db: SQLiteDatabase, nowDayEpoch: Long, cutoff: Long) {
        db.delete(TABLE_USAGE, "$COL_DAY < ?", arrayOf(cutoff.toString()))
        db.delete(TABLE_COMMITTED_BATCHES, "$COL_DAY < ?", arrayOf(cutoff.toString()))
        val metaValues = ContentValues(2).apply {
            put(COL_META_KEY, META_LAST_PRUNED_DAY)
            put(COL_META_VALUE, nowDayEpoch.toString())
        }
        db.insertWithOnConflict(TABLE_META, null, metaValues, SQLiteDatabase.CONFLICT_REPLACE)
    }

    companion object {
        private const val DB_NAME = "concord_usage_stats.db"
        private const val DB_VERSION = 2

        private const val TABLE_USAGE = "usage_daily"
        private const val TABLE_COMMITTED_BATCHES = "usage_committed_batches"
        private const val TABLE_META = "usage_meta"

        private const val COL_DAY = "day_epoch"
        private const val COL_APP = "app"
        private const val COL_DOMAIN = "domain"
        private const val COL_NODE = "node"
        private const val COL_DIRECT = "direct"
        private const val COL_UP = "up_bytes"
        private const val COL_DOWN = "down_bytes"
        private const val COL_CONNS = "connections"

        private const val COL_INSTANCE_ID = "core_instance_id"
        private const val COL_BATCH_ID = "batch_id"
        private const val COL_META_KEY = "meta_key"
        private const val COL_META_VALUE = "meta_value"
        private const val META_LAST_PRUNED_DAY = "last_pruned_day"
    }
}
