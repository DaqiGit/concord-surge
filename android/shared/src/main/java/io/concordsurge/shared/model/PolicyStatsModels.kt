package io.concordsurge.shared.model

import kotlinx.serialization.Serializable

@Serializable
enum class PolicyCategory {
    REJECT,
    DIRECT,
    PROXY,
}

@Serializable
data class HitTargetItem(
    val key: String,
    val uid: Int? = null,
    val policy: String = "",
    val hits: Long = 0L,
    val recentMinuteHits: Int = 0,
    val lastHitMs: Long = 0L,
)

@Serializable
data class PolicyHitItem(
    val name: String,
    val category: PolicyCategory = PolicyCategory.PROXY,
    val isGroup: Boolean = false,
    val hits: Long = 0L,
    val recentMinuteHits: Int = 0,
    val peakPerMinute: Int = 0,
    val activeCount: Int = 0,
    val uploadBytes: Long = 0L,
    val downloadBytes: Long = 0L,
    val peakUploadBps: Long = 0L,
    val peakDownloadBps: Long = 0L,
    val lastHitMs: Long = 0L,
    val topHosts: List<HitTargetItem> = emptyList(),
    val topApps: List<HitTargetItem> = emptyList(),
) {
    val totalBytes: Long
        get() = uploadBytes + downloadBytes
}

@Serializable
data class StormAlert(
    val policy: String,
    val recentMinuteHits: Int = 0,
    val peakPerMinute: Int = 0,
    val topHost: String? = null,
    val topHostRecentHits: Int = 0,
    val topApp: String? = null,
    val topAppUid: Int? = null,
    val topAppRecentHits: Int = 0,
    /** "high" (active >= 60/min), "medium" (active >= 20/min), or "peak" (recent historical peak >= 30/min). */
    val severity: String = "medium",
)

@Serializable
data class DnsStormTarget(
    val domain: String,
    val hits: Long = 0L,
    val recentMinuteHits: Int = 0,
    val failedHits: Long = 0L,
    val cachedHits: Long = 0L,
    val lastHitMs: Long = 0L,
)

@Serializable
data class PolicyStatsSnapshot(
    val sinceMs: Long = 0L,
    val totalHits: Long = 0L,
    val rejectHits: Long = 0L,
    val rejectRecentMinute: Int = 0,
    val rejectPeakPerMinute: Int = 0,
    val directHits: Long = 0L,
    val proxyHits: Long = 0L,
    val exitPolicies: List<PolicyHitItem> = emptyList(),
    val groupPolicies: List<PolicyHitItem> = emptyList(),
    val hotRejectTargets: List<HitTargetItem> = emptyList(),
    val hotRejectApps: List<HitTargetItem> = emptyList(),
    val storms: List<StormAlert> = emptyList(),
    val dnsTotalHits: Long = 0L,
    val dnsRecentMinute: Int = 0,
    val dnsPeakPerMinute: Int = 0,
    val dnsFailedHits: Long = 0L,
    val hotDnsDomains: List<DnsStormTarget> = emptyList(),
) {
    val hasActiveStorm: Boolean
        get() = storms.any { it.severity == "high" || it.severity == "medium" }

    val hasDnsStorm: Boolean
        get() = dnsRecentMinute >= 60 || hotDnsDomains.any { it.recentMinuteHits >= 20 }
}
