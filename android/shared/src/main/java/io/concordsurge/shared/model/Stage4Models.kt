package io.concordsurge.shared.model

import kotlinx.serialization.SerialName
import kotlinx.serialization.Serializable

/** How much memory the core may add on top of what the bare process already occupies. */
@Serializable
enum class MemoryBudget(val megabytes: Int, val label: String, val summary: String) {
    MINIMAL(32, "极致省内存", "抓包只留少量记录，适合长期后台运行"),
    BALANCED(64, "平衡", "日常代理与轻量抓包"),
    CAPTURE(128, "抓包增强", "保留更多抓包记录和更大的正文"),
}

@Serializable
enum class PerAppMode(val label: String, val summary: String) {
    ALL("全部应用", "所有应用的流量都经过 VPN"),
    BYPASS_SELECTED("绕过所选", "所选应用直接联网，其余经过 VPN"),
    ONLY_SELECTED("仅代理所选", "只有所选应用经过 VPN"),
}

@Serializable
data class PerAppConfig(
    val mode: PerAppMode = PerAppMode.ALL,
    val packages: List<String> = emptyList(),
)

@Serializable
enum class DnsMode(val wireValue: String, val label: String) {
    @SerialName("fake-ip")
    FAKE_IP("fake-ip", "Fake-IP"),

    @SerialName("redir-host")
    REDIR_HOST("redir-host", "Redir-Host"),

    @SerialName("normal")
    NORMAL("normal", "Normal"),
    ;

    companion object {
        fun fromWire(raw: String?): DnsMode? =
            entries.firstOrNull { it.wireValue.equals(raw?.trim(), ignoreCase = true) }
    }
}

/** Whether the VPN carries IPv6. */
@Serializable
enum class Ipv6Mode(val label: String, val summary: String) {
    FOLLOW_PROFILE("跟随配置", "使用配置里的 ipv6 字段，没有写时按开启处理"),
    FORCE_ON("强制开启", "忽略配置，始终让 VPN 接管 IPv6"),
    FORCE_OFF("强制关闭", "忽略配置，VPN 不提供 IPv6 地址和路由"),
    ;

    fun resolve(profileValue: Boolean): Boolean = when (this) {
        FOLLOW_PROFILE -> profileValue
        FORCE_ON -> true
        FORCE_OFF -> false
    }
}

/** How TCP `REJECT-DROP` connections are intercepted. */
@Serializable
enum class RejectDropMode(val wireValue: String, val label: String, val summary: String) {
    POST_HANDSHAKE_HOLD(
        "post_handshake_hold",
        "握手后挂起",
        "默认行为，建立连接后静默挂起等待客户端超时，与现有行为完全一致",
    ),
    PRE_CONNECT_DROP(
        "pre_connect_drop",
        "连接前丢弃",
        "仅对无需嗅探、DNS 解析或应用查询即可确定命中 REJECT-DROP 的 TCP 连接直接丢弃 SYN，不确定时自动回退",
    ),
    ;

    companion object {
        fun fromWire(raw: String?): RejectDropMode =
            entries.firstOrNull {
                it.wireValue.equals(raw?.trim(), ignoreCase = true) ||
                    it.name.equals(raw?.trim(), ignoreCase = true)
            } ?: POST_HANDSHAKE_HOLD
    }
}

/** Policy for blocking UDP/443 (QUIC) flows to force fast fallback to TCP. */
@Serializable
enum class QuicBlockMode(val wireValue: String, val label: String, val summary: String) {
    OFF(
        "off",
        "关闭",
        "不额外拦截 QUIC，保留配置内用户规则与 MITM 自动屏蔽",
    ),
    PROXY(
        "proxy",
        "仅代理",
        "仅拦截走代理出站的 UDP 443，快速降级到 TCP；直连、拒绝、DNS 与 Tailscale 放行",
    ),
    ALL(
        "all",
        "全部",
        "拦截所有经代理或 TUN 的 UDP 443（含直连），保留内核自身流量与显式拒绝规则",
    ),
    ;

    companion object {
        fun fromWire(raw: String?): QuicBlockMode =
            entries.firstOrNull {
                it.wireValue.equals(raw?.trim(), ignoreCase = true) ||
                    it.name.equals(raw?.trim(), ignoreCase = true)
            } ?: PROXY
    }
}

@Serializable
enum class ThemeMode(val label: String) { SYSTEM("跟随系统"), DARK("深色"), LIGHT("浅色") }

/** Colour scheme paired with [ThemeMode]; the theme layer resolves each entry to light and dark tokens. */
@Serializable
enum class ThemePalette(val label: String) { TIDE("潮汐"), DOUSHA("豆沙"), MOSS("苔绿"), MIST("雾蓝"), LOTUS("藕荷") }

/** Preferences owned and persisted by the `:core` process. */
@Serializable
data class CoreSettings(
    val memoryBudget: MemoryBudget = MemoryBudget.BALANCED,
    val maxRequests: Int = DEFAULT_HISTORY,
    val maxDns: Int = DEFAULT_HISTORY,
    val perApp: PerAppConfig = PerAppConfig(),
    /** The mode picked in the UI, and the profile it was picked for. */
    val modeOverride: ProxyMode? = null,
    val modeOverrideProfileId: String = "",
    val ipv6Mode: Ipv6Mode = Ipv6Mode.FOLLOW_PROFILE,
    /** Runtime-only option: run `url-test` proxy groups as `smart` without modifying stored YAML. */
    val smartUrlTest: Boolean = false,
    /** How TCP `REJECT-DROP` connections are intercepted (applies to new connections). */
    val rejectDropMode: RejectDropMode = RejectDropMode.POST_HANDSHAKE_HOLD,
    /** Policy for blocking UDP/443 (QUIC) flows without modifying stored YAML. */
    val quicBlockMode: QuicBlockMode = QuicBlockMode.PROXY,
    /** Kept so that capturing goes on after the system killed and restarted `:core`. */
    val mitmCapture: Boolean = false,
    val themeMode: ThemeMode = ThemeMode.SYSTEM,
    val themePalette: ThemePalette = ThemePalette.TIDE,
    val tailscale: TailscaleConfig = TailscaleConfig(),
    // --- Package D ---
    val subscriptionAutoUpdate: SubscriptionAutoUpdateConfig = SubscriptionAutoUpdateConfig(),
) {
    companion object {
        const val DEFAULT_HISTORY = 500
        val HISTORY_CHOICES = listOf(200, 500, 1000, 2000)
    }
}

/** What the settings page shows: the stored preferences plus values read from profile and core. */
@Serializable
data class SettingsState(
    val settings: CoreSettings = CoreSettings(),
    val dnsMode: DnsMode? = null,
    /** Set when the profile text could not be read, which leaves [dnsMode] unknown. */
    val yamlParseError: String? = null,
    val coreVersion: String = "",
    val coreBuild: String = "",
    val coreImplementation: String = "",
    /** Non-null when `:core` failed to query settings; callers MUST NOT treat defaults as user intent. */
    val loadError: String? = null,
)

@Serializable
enum class LogLevel(val wireValue: String, val label: String) {
    DEBUG("debug", "DEBUG"),
    INFO("info", "INFO"),
    WARNING("warning", "WARN"),
    ERROR("error", "ERROR"),
    ;

    companion object {
        fun fromWire(raw: String?): LogLevel =
            entries.firstOrNull { it.wireValue.equals(raw, ignoreCase = true) } ?: INFO
    }
}

@Serializable
data class LogRecord(
    val seq: Long,
    val level: LogLevel,
    val timeMs: Long,
    val text: String,
)

@Serializable
data class LogPage(
    /** Oldest first. */
    val items: List<LogRecord> = emptyList(),
    val lastSeq: Long = 0L,
    val dropped: Long = 0L,
)
