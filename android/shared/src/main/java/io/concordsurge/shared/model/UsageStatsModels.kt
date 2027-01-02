package io.concordsurge.shared.model

import kotlinx.serialization.Serializable

@Serializable
enum class UsageRange(val days: Int, val label: String) {
    TODAY(1, "今天"),
    WEEK(7, "7 天"),
    MONTH(30, "30 天"),
}

@Serializable
enum class UsageDimension(val label: String) {
    APP("应用"),
    DOMAIN("域名"),
    NODE("节点"),
}

@Serializable
data class UsageDailyPoint(
    /** Local calendar day as days since 1970-01-01 (`LocalDate.toEpochDay()`). */
    val dayEpoch: Long,
    val proxyUpBytes: Long = 0L,
    val proxyDownBytes: Long = 0L,
    val directUpBytes: Long = 0L,
    val directDownBytes: Long = 0L,
    val connections: Long = 0L,
) {
    val proxyBytes: Long
        get() = proxyUpBytes + proxyDownBytes

    val directBytes: Long
        get() = directUpBytes + directDownBytes

    val totalUpBytes: Long
        get() = proxyUpBytes + directUpBytes

    val totalDownBytes: Long
        get() = proxyDownBytes + directDownBytes

    val totalBytes: Long
        get() = proxyBytes + directBytes
}

@Serializable
data class UsageRankItem(
    val key: String,
    val upBytes: Long = 0L,
    val downBytes: Long = 0L,
    val proxyBytes: Long = 0L,
    val directBytes: Long = 0L,
    val connections: Long = 0L,
) {
    val totalBytes: Long
        get() = upBytes + downBytes
}

@Serializable
data class UsageStatsReport(
    val days: Int = 1,
    val generatedAtMs: Long = 0L,
    val totalUpBytes: Long = 0L,
    val totalDownBytes: Long = 0L,
    val proxyBytes: Long = 0L,
    val directBytes: Long = 0L,
    val totalConnections: Long = 0L,
    val daily: List<UsageDailyPoint> = emptyList(),
    val topApps: List<UsageRankItem> = emptyList(),
    val topDomains: List<UsageRankItem> = emptyList(),
    val topNodes: List<UsageRankItem> = emptyList(),
    val error: String? = null,
) {
    val totalBytes: Long
        get() = totalUpBytes + totalDownBytes
}
