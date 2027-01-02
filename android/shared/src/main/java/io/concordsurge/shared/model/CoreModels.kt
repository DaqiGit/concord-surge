package io.concordsurge.shared.model

import kotlinx.serialization.SerialName
import kotlinx.serialization.Serializable
import kotlinx.serialization.json.Json

object SharedJson {
    val codec: Json = Json {
        ignoreUnknownKeys = true
        encodeDefaults = false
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
enum class RequestFilterMode(val label: String) {
    ALL("全部"),
    ACTIVE("活跃"),
    PROXY("代理"),
    DIRECT("直连"),
    REJECT("拒绝"),
    FAILED("失败"),
    MITM("MITM");

    companion object {
        fun fromWire(raw: String?): RequestFilterMode =
            entries.firstOrNull { it.name.equals(raw, ignoreCase = true) } ?: ALL

        /** Wire format for `queryRequestsFilteredJson`: `"MODE"` or `"MODE!EX1,EX2"` (backward compatible). */
        fun encodeFilterSpec(mode: RequestFilterMode, excluded: Set<RequestFilterMode> = emptySet()): String {
            if (excluded.isEmpty()) return mode.name
            val clean = excluded.filter { it != ALL }
            return if (clean.isEmpty()) mode.name else "${mode.name}!${clean.joinToString(",") { it.name }}"
        }

        fun decodeFilterSpec(raw: String?): Pair<RequestFilterMode, Set<RequestFilterMode>> {
            if (raw.isNullOrBlank()) return ALL to emptySet()
            val bang = raw.indexOf('!')
            if (bang < 0) return fromWire(raw) to emptySet()
            val mode = fromWire(raw.substring(0, bang))
            val excluded = raw.substring(bang + 1)
                .split(',')
                .mapNotNull { token ->
                    entries.firstOrNull { it.name.equals(token.trim(), ignoreCase = true) && it != ALL }
                }
                .toSet()
            return mode to excluded
        }
    }
}

@Serializable
enum class DnsFilterMode(val label: String) {
    ALL("全部"),
    UNCACHED("未缓存"),
    FAILED("失败"),
    APP("App 发起");

    companion object {
        fun fromWire(raw: String?): DnsFilterMode =
            entries.firstOrNull { it.name.equals(raw, ignoreCase = true) } ?: ALL
    }
}

@Serializable
data class CoreStatus(
    /** The VPN only; [localProxy] tells about the port-only mode. */
    val state: VpnRunState = VpnRunState.STOPPED,
    val mode: ProxyMode = ProxyMode.RULE,
    val profileName: String = "default.yaml",
    val mitmCapture: Boolean = false,
    val mitmTrusted: Boolean = false,
    val activeConnections: Int = 0,
    val recentRequestsCount: Int = 0,
    val recentDnsCount: Int = 0,
    val startedAtMs: Long = 0L,
    val lastError: String? = null,
    /** Grows with every reported error, so the same message can be shown a second time. */
    val errorSeq: Long = 0L,
    /** The most severe ones first; [warningTotal] counts those left out here as well. */
    val warnings: List<CoreWarning> = emptyList(),
    val warningTotal: Int = 0,
    /** The local proxy mode, which serves the profile's ports without a VPN. */
    val localProxy: VpnRunState = VpnRunState.STOPPED,
    val engine: EngineInfo = EngineInfo(),
    /** Whether IPv6 is on in the configuration in force, after the override in the settings. */
    val ipv6: Boolean = true,
    /** Loopback HTTP proxy port active while the engine is running, for in-app downloads (0 when unavailable). */
    val internalProxyPort: Int = 0,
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
    val mitmCaptureLimitBytes: Long? = null,
    val mitmBodyPoolBytes: Long? = null,
    val mitmBodyPoolLimitBytes: Long? = null,
    val mitmCachedLeaves: Long? = null,
    val tailscaleGoBytes: Long? = null,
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
    val collapsedCount: Int = 1,
    val collapsedSinceMs: Long = 0L,
    val interceptMode: String? = null,
    val synCount: Int? = null,
) {
    val displayHost: String
        get() = sniffHost?.takeIf { it.isNotBlank() }
            ?: host?.takeIf { it.isNotBlank() }
            ?: destinationIp?.takeIf { it.isNotBlank() }
            ?: "unknown"

    val exitNode: String
        get() = chains.firstOrNull().orEmpty()

    val isDirect: Boolean
        get() = exitNode.equals("DIRECT", ignoreCase = true)

    val isReject: Boolean
        get() = exitNode.startsWith("REJECT", ignoreCase = true)

    val isRejectDrop: Boolean
        get() = exitNode.equals("REJECT-DROP", ignoreCase = true)

    val effectiveInterceptMode: String?
        get() = interceptMode?.takeIf { it.isNotBlank() } ?: when {
            isRejectDrop -> "post_handshake_hold"
            isReject -> "reject"
            else -> null
        }

    val isDropping: Boolean
        get() = active && isRejectDrop

    val isEffectiveActive: Boolean
        get() = active && !isDropping

    val isFailed: Boolean
        get() = when {
            // The rule did what it is there for; how the refused client hung up says nothing.
            isReject -> false
            failure != null -> true
            // A UDP flow has no other end than going idle.
            end?.reason == "timeout" -> !network.equals("udp", ignoreCase = true)
            // After bidirectional traffic, a reset is commonly an OS-killed idle keep-alive socket (e.g. SOCK_DESTROY).
            end?.reason == "reset" -> upload <= 0L || download <= 0L
            else -> when (end?.reason) {
                "failed", "error" -> true
                else -> false
            }
        }

    /** When the client connected. Concord sets `start` only once the dial is over. */
    val beganMs: Long
        get() = timing?.accepted?.takeIf { it > 0L && (startMs <= 0L || it < startMs) } ?: startMs

    /** From the client's connect to the end, or to [nowMs] while active; null when unknown. */
    fun durationMs(nowMs: Long): Long? {
        val until = if (active) nowMs else end?.endedAt ?: 0L
        return if (beganMs > 0L && until >= beganMs) until - beganMs else null
    }

    val statusLabel: String
        get() = when {
            isDropping -> "丢弃中"
            active -> "活跃中"
            isReject -> "已拒绝"
            failure != null -> when (failure.kind) {
                "timeout" -> "连接超时"
                "refused" -> "对方拒绝连接"
                "unreachable" -> "网络不可达"
                "dns" -> "DNS 失败"
                "handshake" -> "握手失败"
                else -> "连接失败"
            }
            isFailed -> when (end?.reason) {
                "timeout" -> "已超时"
                "reset" -> "连接被重置"
                "error" -> "异常中断"
                else -> "连接失败"
            }
            end?.reason == "reset" -> "连接被重置"
            end?.reason == "core" -> "已断开"
            else -> "已完成"
        }

    val isProxy: Boolean
        get() = exitNode.isNotBlank() && !isDirect && !isReject

    val isFakeIp: Boolean
        get() = dnsMode.equals("fake-ip", ignoreCase = true)

    val displayProtocol: String
        get() = when {
            network.equals("udp", ignoreCase = true) && destinationPort == 443 -> "QUIC"
            // timing.tls measures the outbound proxy TLS; only decrypted/targetTls indicate MITM client HTTPS.
            mitm -> if (timing?.decrypted != null || timing?.targetTls != null || destinationPort == 443) "HTTPS" else "HTTP"
            network.equals("tcp", ignoreCase = true) && destinationPort == 443 -> "HTTPS"
            network.equals("tcp", ignoreCase = true) && destinationPort == 80 -> "HTTP"
            else -> network.uppercase()
        }

    val totalTrafficBytes: Long
        get() = upload + download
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
) {
    val isFailed: Boolean
        get() = error.isNotBlank() || (rcode.isNotBlank() && !rcode.equals("NOERROR", ignoreCase = true))
}

@Serializable
data class DnsProbeRecord(
    val name: String = "",
    val rtype: Int = 1,
    val ttl: Long = 0L,
    val data: String = "",
)

@Serializable
data class DnsProbeResult(
    val rcode: Int = 0,
    val truncated: Boolean = false,
    val recursionDesired: Boolean = false,
    val recursionAvailable: Boolean = false,
    val authenticData: Boolean = false,
    val checkingDisabled: Boolean = false,
    val answers: List<DnsProbeRecord> = emptyList(),
    val authorities: List<DnsProbeRecord> = emptyList(),
    val additionals: List<DnsProbeRecord> = emptyList(),
)

@Serializable
data class MitmTrustStatus(
    val caExists: Boolean = false,
    val trusted: Boolean = false,
    val subject: String? = null,
    val fingerprint: String? = null,
    val notBefore: String? = null,
    val notAfter: String? = null,
    val pem: String? = null,
    val error: String? = null,
)

@Serializable
data class MitmConfigState(
    val enable: Boolean = false,
    val decryptTls: Boolean = false,
    val caFingerprint: String = "",
    val hostnames: List<String> = emptyList(),
    /** Set when the section could not be read: saving would then write defaults over it. */
    val yamlParseError: String? = null,
    // --- Package C ---
    val h2: Boolean = false,
)

@Serializable
data class MitmModuleItem(
    val name: String = "",
    val title: String = "",
    val path: String = "",
    val enabled: Boolean = true,
    val sourceUrl: String = "",
    val description: String = "",
    val author: String = "",
    val iconUrl: String = "",
    val iconPath: String = "",
    val iconColor: String = "",
    val arguments: Map<String, String> = emptyMap(),
    val inForce: Boolean = false,
    val problem: String? = null,
    val hasInlineText: Boolean = false,
    // --- Package C ---
    val category: String = "",
) {
    val displayTitle: String
        get() = title.ifBlank { name }
}

@Serializable
data class MitmModulesOverview(
    val modules: List<MitmModuleItem> = emptyList(),
    val yamlParseError: String? = null,
)

@Serializable
data class MitmActionInfo(
    val kind: String = "",
    val phase: String = "",
    val detail: String = "",
    val module: String = "",
)

@Serializable
data class MitmRouteInfo(
    val rule: String = "",
    val rulePayload: String = "",
    val chains: List<String> = emptyList(),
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
    val error: String = "",
    val host: String = "",
    val path: String = "",
    val contentType: String = "",
    val statusClass: String = "",
    val kind: String = "",
    val rewritten: Boolean = false,
    val actionKinds: List<String> = emptyList(),
    val answer: String? = null,
    val connectionId: Long? = null,
    val appProcess: String? = null,
    val appUid: Int? = null,
)

@Serializable
data class MitmExchangeDetail(
    val summary: MitmExchangeSummary,
    val connection: String = "",
    val originalUrl: String = "",
    val proto: String = "",
    val reason: String = "",
    val ttfbMs: Long = 0L,
    val requestHeaders: Map<String, List<String>> = emptyMap(),
    val responseHeaders: Map<String, List<String>>? = null,
    val actions: List<MitmActionInfo> = emptyList(),
    val route: MitmRouteInfo? = null,
)

@Serializable
data class MitmBodyPayload(
    val dataBase64: String = "",
    val truncated: Boolean = false,
    val encoding: String = "",
)

@Serializable
data class MitmQueryPage(
    val capturing: Boolean = false,
    val version: Long = 0L,
    val oldest: Long = 0L,
    val held: Long = 0L,
    val matched: Long = 0L,
    val nextBefore: Long? = null,
    val exchanges: List<MitmExchangeSummary> = emptyList(),
    // --- Package C ---
    val facets: MitmQueryFacets? = null,
)

@Serializable
data class ProfileMeta(
    val name: String = "default.yaml",
    val path: String = "",
    val updatedAtMs: Long = 0L,
    val sizeBytes: Long = 0L,
    val sha256: String = "",
    // --- Package D ---
    val updateIntervalHours: Int? = null,
    val webPageUrl: String? = null,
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
