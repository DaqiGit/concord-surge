package io.concordsurge.core.runtime

import io.concordsurge.shared.model.MemorySnapshot
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.jsonPrimitive
import kotlinx.serialization.json.longOrNull

/**
 * Parses Concord's `core.stats` JSON reply against `native/schema/api.json`.
 *
 * `MitmStats.captureBytes` and `MitmStats.bodyBytes` are `Budget { used, limit }` objects.
 */
object CoreStatsParser {
    data class ParsedStats(
        val rssBytes: Long = 0L,
        val sharedIdleBytes: Long? = null,
        val dnsCacheEntries: Long? = null,
        val mitmCaptureBytes: Long? = null,
        val mitmCaptureLimitBytes: Long? = null,
        val mitmBodyPoolBytes: Long? = null,
        val mitmBodyPoolLimitBytes: Long? = null,
        val mitmCachedLeaves: Long? = null,
        val tailscaleGoBytes: Long? = null,
    )

    fun parse(stats: JsonObject): ParsedStats {
        val rss = stats["rss"]?.jsonPrimitive?.longOrNull ?: 0L
        val sharedIdle = stats["sharedIdleBytes"]?.jsonPrimitive?.longOrNull

        val dnsObj = stats["dns"] as? JsonObject
        val dnsMainCache = dnsObj?.get("mainCache") as? JsonObject
        val dnsCacheEntries = dnsObj?.get("cacheEntries")?.jsonPrimitive?.longOrNull
            ?: dnsMainCache?.get("used")?.jsonPrimitive?.longOrNull

        val mitmObj = stats["mitm"] as? JsonObject
        val captureBudget = mitmObj?.get("captureBytes") as? JsonObject
        val bodyBudget = mitmObj?.get("bodyBytes") as? JsonObject

        val tailscaleObj = stats["tailscale"] as? JsonObject
        val tailscaleGoBytes = tailscaleObj?.get("goBytes")?.jsonPrimitive?.longOrNull

        return ParsedStats(
            rssBytes = rss,
            sharedIdleBytes = sharedIdle,
            dnsCacheEntries = dnsCacheEntries,
            mitmCaptureBytes = captureBudget?.get("used")?.jsonPrimitive?.longOrNull,
            mitmCaptureLimitBytes = captureBudget?.get("limit")?.jsonPrimitive?.longOrNull,
            mitmBodyPoolBytes = bodyBudget?.get("used")?.jsonPrimitive?.longOrNull,
            mitmBodyPoolLimitBytes = bodyBudget?.get("limit")?.jsonPrimitive?.longOrNull,
            mitmCachedLeaves = mitmObj?.get("cachedLeafCount")?.jsonPrimitive?.longOrNull,
            tailscaleGoBytes = tailscaleGoBytes,
        )
    }

    fun toMemorySnapshot(
        stats: JsonObject?,
        corePssKb: Int,
        corePrivateDirtyKb: Int,
        activeConnections: Int,
        timestampMs: Long = System.currentTimeMillis(),
    ): MemorySnapshot {
        val parsed = stats?.let(::parse) ?: ParsedStats()
        return MemorySnapshot(
            corePssKb = corePssKb,
            corePrivateDirtyKb = corePrivateDirtyKb,
            coreRssBytes = parsed.rssBytes,
            sharedIdleBytes = parsed.sharedIdleBytes,
            activeConnections = activeConnections,
            dnsCacheEntries = parsed.dnsCacheEntries,
            mitmCaptureBytes = parsed.mitmCaptureBytes,
            mitmCaptureLimitBytes = parsed.mitmCaptureLimitBytes,
            mitmBodyPoolBytes = parsed.mitmBodyPoolBytes,
            mitmBodyPoolLimitBytes = parsed.mitmBodyPoolLimitBytes,
            mitmCachedLeaves = parsed.mitmCachedLeaves,
            tailscaleGoBytes = parsed.tailscaleGoBytes,
            timestampMs = timestampMs,
        )
    }
}
