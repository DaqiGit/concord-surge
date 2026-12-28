package io.concordsurge.shared.model

import kotlinx.serialization.Serializable

@Serializable
data class ProfileItem(
    val id: String,
    val name: String,
    val sourceUrl: String? = null,
    val updatedAtMs: Long = 0L,
    val sizeBytes: Long = 0L,
    val sha256: String = "",
    val proxyCount: Int = 0,
    val groupCount: Int = 0,
    val ruleCount: Int = 0,
    val active: Boolean = false,
)

@Serializable
data class ProfileListResult(
    val activeId: String = "",
    val profiles: List<ProfileItem> = emptyList(),
    val error: String? = null,
)

@Serializable
data class ProxyGroupItem(
    val name: String,
    val type: String = "select",
    val now: String = "",
    val all: List<String> = emptyList(),
    val testUrl: String = "",
    val hidden: Boolean = false,
    val icon: String = "",
)

@Serializable
data class ProxyNodeItem(
    val name: String,
    val type: String = "",
    val server: String = "",
    val port: Int = 0,
    val version: Int? = null,
    val udp: Boolean = false,
    val provider: String? = null,
    val alive: Boolean = true,
    val delayMs: Int? = null, // >0 ms, -1 timeout, -2 failed, null untested
    val groups: List<String> = emptyList(),
    val editable: Boolean = true,
) {
    val protocolBadge: String
        get() = when (type.lowercase()) {
            "snell" -> if (version != null && version > 0) "SNELL v$version" else "SNELL"
            "hysteria2" -> "HY2"
            "hysteria" -> "HY1"
            "wireguard" -> "WG"
            "shadowsocks", "ss" -> "SS"
            else -> type.uppercase()
        }
}

@Serializable
data class ProxyOverview(
    val order: List<String> = emptyList(),
    val groups: List<ProxyGroupItem> = emptyList(),
    val nodes: List<ProxyNodeItem> = emptyList(),
    val yamlGroupNames: List<String> = emptyList(),
)

@Serializable
data class NodeEditData(
    val found: Boolean = false,
    val name: String = "",
    val rawYaml: String = "",
    val jsonObject: String = "{}",
    val memberGroups: List<String> = emptyList(),
    val availableGroups: List<String> = emptyList(),
)

@Serializable
data class DecodedProxyPreview(
    val name: String,
    val type: String,
    val server: String = "",
    val port: Int = 0,
    val rawJson: String = "{}",
)

@Serializable
data class DecodeLinksResult(
    val ok: Boolean = true,
    val proxies: List<DecodedProxyPreview> = emptyList(),
    val error: String? = null,
)

@Serializable
data class ActiveRuleItem(
    val index: Int = 0,
    val type: String = "",
    val payload: String = "",
    val target: String = "",
)

@Serializable
data class RulesOverview(
    val activeRules: List<ActiveRuleItem> = emptyList(),
    val yamlRules: List<String> = emptyList(),
    val availableTargets: List<String> = emptyList(),
)

@Serializable
data class OperationResult(
    val ok: Boolean,
    val message: String = "",
    val warnings: List<CoreWarning> = emptyList(),
    val data: String? = null,
)
