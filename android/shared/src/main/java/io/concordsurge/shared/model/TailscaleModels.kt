package io.concordsurge.shared.model

import kotlinx.serialization.SerialName
import kotlinx.serialization.Serializable

/** App-owned Tailscale (Concord `mesh.tailscale`) settings persisted across profile switches & subscription updates. */
@Serializable
data class TailscaleConfig(
    val enable: Boolean = false,
    val hostname: String = "",
    val authKey: String = "",
    val controlUrl: String = "",
    val ephemeral: Boolean = false,
    val acceptRoutes: Boolean = false,
    val exitNode: String = "",
    val exitNodeAllowLanAccess: Boolean = false,
    val dialerProxy: String = "",
    /** Automatically expose the MCP/CLI controller port over Tailscale when controller binds to 0.0.0.0. */
    val exposeControllerPort: Boolean = true,
    val inboundTcpPorts: List<Int> = emptyList(),
    val inboundUdpPorts: List<Int> = emptyList(),
)

@Serializable
enum class TailscaleState(val wireValue: String, val label: String) {
    @SerialName("starting")
    STARTING("starting", "正在连接"),

    @SerialName("needsLogin")
    NEEDS_LOGIN("needsLogin", "需要登录"),

    @SerialName("needsApproval")
    NEEDS_APPROVAL("needsApproval", "等待批准"),

    @SerialName("running")
    RUNNING("running", "已连接"),

    @SerialName("stopped")
    STOPPED("stopped", "未运行"),

    @SerialName("failed")
    FAILED("failed", "连接失败"),
    ;

    companion object {
        fun fromWire(raw: String?): TailscaleState =
            entries.firstOrNull { it.wireValue.equals(raw?.trim(), ignoreCase = true) } ?: STOPPED
    }
}

@Serializable
enum class TailscaleLoginState {
    IDLE,
    FETCHING,
    READY,
    FAILED,
}

@Serializable
data class TailscalePeer(
    val id: String = "",
    val name: String = "",
    val dnsName: String = "",
    val addrs: List<String> = emptyList(),
    val os: String = "",
    val online: Boolean = false,
    val exitOption: Boolean = false,
    val lastSeenMs: Long = 0L,
    val keyExpiryMs: Long = 0L,
    val routes: List<String> = emptyList(),
    val rx: Long = 0L,
    val tx: Long = 0L,
) {
    fun displayName(tailnetName: String = ""): String {
        if (name.isNotBlank()) return name
        val cleanDns = dnsName.trimEnd('.')
        if (cleanDns.isNotBlank()) {
            val suffix = tailnetName.trim('.').takeIf { it.isNotEmpty() }?.let { ".$it" }
            return if (suffix != null && cleanDns.endsWith(suffix, ignoreCase = true)) {
                cleanDns.dropLast(suffix.length)
            } else {
                cleanDns.substringBefore('.')
            }
        }
        return addrs.firstOrNull() ?: id
    }
}

@Serializable
data class TailscaleStatus(
    val enabled: Boolean = false,
    val state: TailscaleState = TailscaleState.STOPPED,
    val loginState: TailscaleLoginState = TailscaleLoginState.IDLE,
    val loginUrl: String = "",
    val loginError: String = "",
    val error: String = "",
    val tailnetName: String = "",
    val own: TailscalePeer? = null,
    val exitNode: String = "",
    val peers: List<TailscalePeer> = emptyList(),
    val effectiveInboundTcpPorts: List<Int> = emptyList(),
    val effectiveInboundUdpPorts: List<Int> = emptyList(),
    val controllerExposed: Boolean = false,
    val goMemoryBytes: Long? = null,
) {
    val tailscaleIps: List<String>
        get() = own?.addrs.orEmpty()

    val ipv4: String?
        get() = tailscaleIps.firstOrNull { ':' !in it }

    val ipv6: String?
        get() = tailscaleIps.firstOrNull { ':' in it }

    val onlinePeersCount: Int
        get() = peers.count { it.online }
}

@Serializable
data class TailscalePingResult(
    val ok: Boolean = false,
    val addr: String = "",
    val latencyUs: Long = 0L,
    val path: String = "",
    val via: String = "",
    val error: String? = null,
) {
    val latencyMs: Double
        get() = latencyUs / 1000.0
}

@Serializable
data class TailscaleOverview(
    val config: TailscaleConfig = TailscaleConfig(),
    val status: TailscaleStatus = TailscaleStatus(),
    val availableDialerProxies: List<String> = emptyList(),
    val controllerPort: Int = DEFAULT_CONTROLLER_PORT,
    val controllerLanEnabled: Boolean = false,
)
