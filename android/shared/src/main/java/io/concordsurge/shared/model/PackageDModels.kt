package io.concordsurge.shared.model

import kotlinx.serialization.Serializable

/** Background auto-update policy for remote subscriptions. */
@Serializable
enum class SubscriptionAutoUpdateMode(
    val hours: Int?,
    val label: String,
    val summary: String,
) {
    OFF(null, "关闭", "仅手动更新远程订阅"),
    FOLLOW_HEADER(null, "跟随订阅建议", "按订阅响应头 profile-update-interval 更新，缺失时默认 24 小时"),
    EVERY_6H(6, "每 6 小时", "每 6 小时后台安全合并更新一次"),
    EVERY_12H(12, "每 12 小时", "每 12 小时后台安全合并更新一次"),
    EVERY_24H(24, "每 24 小时", "每 24 小时后台安全合并更新一次");

    companion object {
        fun fromWire(raw: String?): SubscriptionAutoUpdateMode =
            entries.firstOrNull { it.name.equals(raw?.trim(), ignoreCase = true) } ?: OFF
    }
}

@Serializable
data class SubscriptionAutoUpdateConfig(
    val enabled: Boolean = false,
    val mode: SubscriptionAutoUpdateMode = SubscriptionAutoUpdateMode.FOLLOW_HEADER,
    val lastRunAtMs: Long = 0L,
    val lastResultSummary: String = "",
)

/** Active profile's LAN proxy sharing configuration plus resolved device LAN IPv4 addresses. */
@Serializable
data class LanProxyConfig(
    val allowLan: Boolean = false,
    val bindAddress: String = "*",
    val username: String = "",
    val password: String = "",
    val lanIps: List<String> = emptyList(),
    val mixedPort: Int = 0,
    val httpPort: Int = 0,
    val socksPort: Int = 0,
    val yamlParseError: String? = null,
) {
    val hasAuth: Boolean
        get() = username.isNotBlank() && password.isNotBlank()

    val effectiveHttpPort: Int
        get() = when {
            mixedPort in 1..65535 -> mixedPort
            httpPort in 1..65535 -> httpPort
            else -> 0
        }

    val effectiveSocksPort: Int
        get() = when {
            mixedPort in 1..65535 -> mixedPort
            socksPort in 1..65535 -> socksPort
            else -> 0
        }
}

/** Result returned by `:core` when creating a full-device backup archive. */
@Serializable
data class BackupCreateResult(
    val ok: Boolean = false,
    val message: String = "",
    val encrypted: Boolean = false,
    val includeCaKey: Boolean = false,
    val entryCount: Int = 0,
    val archiveBytes: Long = 0L,
)

/** Result returned by `:core` when restoring from a full-device backup archive. */
@Serializable
data class BackupRestoreResult(
    val ok: Boolean = false,
    val message: String = "",
    val restoredFileCount: Int = 0,
    val includedCaKey: Boolean = false,
    val uiPrefsJson: String? = null,
    val rollbackSnapshotPath: String? = null,
    val needsPassword: Boolean = false,
)
