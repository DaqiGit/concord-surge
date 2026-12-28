package io.concordsurge.shared.model

import kotlinx.serialization.SerialName
import kotlinx.serialization.Serializable
import kotlinx.serialization.json.Json

object SharedJson {
    val codec: Json = Json {
        ignoreUnknownKeys = true
        encodeDefaults = true
        explicitNulls = false
    }
}

@Serializable
enum class ProxyMode(val wireValue: String, val label: String) {
    @SerialName("rule")
    RULE("rule", "规则"),

    @SerialName("global")
    GLOBAL("global", "全局"),

    @SerialName("direct")
    DIRECT("direct", "直连");

    companion object {
        fun fromWire(raw: String?): ProxyMode =
            entries.firstOrNull { it.wireValue.equals(raw, ignoreCase = true) } ?: RULE
    }
}

@Serializable
enum class VpnRunState {
    STOPPED,
    STARTING,
    RUNNING,
    STOPPING,
    ERROR,
}

@Serializable
data class CoreWarning(
    val code: String = "",
    val message: String = "",
    val path: String = "",
    val detail: String = "",
)

@Serializable
data class CoreStatus(
    val state: VpnRunState = VpnRunState.STOPPED,
    val mode: ProxyMode = ProxyMode.RULE,
    val profileName: String = "default.yaml",
    val mitmCapture: Boolean = false,
    val activeConnections: Int = 0,
    val recentRequestsCount: Int = 0,
    val recentDnsCount: Int = 0,
    val startedAtMs: Long = 0L,
    val lastError: String? = null,
    val warnings: List<CoreWarning> = emptyList(),
)

@Serializable
data class TrafficSnapshot(
    val upBps: Long = 0L,
    val downBps: Long = 0L,
    val totalUp: Long = 0L,
    val totalDown: Long = 0L,
    val timestampMs: Long = 0L,
)

@Serializable
data class MemorySnapshot(
    val corePssKb: Int = 0,
    val corePrivateDirtyKb: Int = 0,
    val coreRssBytes: Long = 0L,
    val sharedIdleBytes: Long? = null,
    val activeConnections: Int = 0,
    val dnsCacheEntries: Long? = null,
    val mitmCaptureBytes: Long? = null,
    val mitmBodyPoolBytes: Long? = null,
    val timestampMs: Long = 0L,
)

@Serializable
data class ConnectionTiming(
    val accepted: Long = 0L,
    val dnsStart: Long? = null,
    val dnsEnd: Long? = null,
    val routed: Long? = null,
    val dialStart: Long? = null,
    val connected: Long? = null,
    val tls: Long? = null,
    val dialEnd: Long? = null,
    val targetTls: Long? = null,
    val decrypted: Long? = null,
)

@Serializable
data class ConnectionFailureInfo(
    val kind: String = "other",
    val message: String = "",
)

@Serializable
data class ConnectionEndInfo(
    val reason: String = "finished",
    val endedAt: Long = 0L,
    val message: String = "",
)

@Serializable
data class RequestRecord(
    val id: Long,
    val startMs: Long,
    val network: String = "tcp",
    val sourceIp: String = "",
    val sourcePort: Int = 0,
    val destinationIp: String? = null,
    val destinationPort: Int = 0,
    val host: String? = null,
    val sniffHost: String? = null,
    val inboundType: String = "tun",
    val dnsMode: String? = null,
    val uid: Int? = null,
    val process: String? = null,
    val chains: List<String> = emptyList(),
    val providerChains: List<String> = emptyList(),
    val rule: String = "",
    val rulePayload: String = "",
    val ruleIndex: Int? = null,
    val upload: Long = 0L,
    val download: Long = 0L,
    val mitm: Boolean = false,
    val mitmRefused: Boolean = false,
    val active: Boolean = true,
    val timing: ConnectionTiming? = null,
    val failure: ConnectionFailureInfo? = null,
    val end: ConnectionEndInfo? = null,
    val dnsQueries: List<Long> = emptyList(),
) {
    val displayHost: String
        get() = sniffHost?.takeIf { it.isNotBlank() }
            ?: host?.takeIf { it.isNotBlank() }
            ?: destinationIp?.takeIf { it.isNotBlank() }
            ?: "unknown"

    val exitNode: String
        get() = chains.firstOrNull().orEmpty()
}

@Serializable
data class DnsRecord(
    val id: Long = 0L,
    val domain: String = "",
    val qtype: String = "A",
    val initiator: String = "app",
    val upstream: String = "",
    val cached: Boolean = false,
    val answers: List<String> = emptyList(),
    val rcode: String = "",
    val error: String = "",
    val delayMs: Long = 0L,
    val timeMs: Long = 0L,
)

@Serializable
data class MitmExchangeSummary(
    val id: Long = 0L,
    val start: String = "",
    val pending: Boolean = false,
    val durationMs: Long = 0L,
    val method: String = "",
    val url: String = "",
    val status: Int = 0,
    val requestSize: Long = 0L,
    val responseSize: Long = 0L,
    val host: String = "",
    val path: String = "",
    val contentType: String = "",
    val statusClass: String = "",
    val kind: String = "",
    val rewritten: Boolean = false,
    val connectionId: Long? = null,
    val app: String? = null,
)

@Serializable
data class ProfileMeta(
    val name: String = "default.yaml",
    val path: String = "",
    val updatedAtMs: Long = 0L,
    val sizeBytes: Long = 0L,
    val sha256: String = "",
)

@Serializable
data class RequestPage(
    val items: List<RequestRecord> = emptyList(),
    val activeCount: Int = 0,
    val totalCount: Int = 0,
)

@Serializable
data class DnsPage(
    val items: List<DnsRecord> = emptyList(),
    val totalCount: Int = 0,
)

@Serializable
data class RpcCallResult(
    val ok: Boolean,
    val resultJson: String? = null,
    val errorKind: String? = null,
    val errorMessage: String? = null,
)
