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
    ;

    companion object {
        fun fromWire(raw: String?): DnsMode? =
            entries.firstOrNull { it.wireValue.equals(raw?.trim(), ignoreCase = true) }
    }
}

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
) {
    companion object {
        const val DEFAULT_HISTORY = 1000
        val HISTORY_CHOICES = listOf(200, 500, 1000, 2000)
    }
}

/** What the settings page shows: the stored preferences plus values read from profile and core. */
@Serializable
data class SettingsState(
    val settings: CoreSettings = CoreSettings(),
    val dnsMode: DnsMode? = null,
    val coreVersion: String = "",
    val coreBuild: String = "",
    val coreImplementation: String = "",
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
