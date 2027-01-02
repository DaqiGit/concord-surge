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
    val subscription: SubscriptionUsage? = null,
    /** Why the editors cannot read this profile; the counts mean nothing then. */
    val yamlParseError: String? = null,
    // --- Package D ---
    val updateIntervalHours: Int? = null,
    val webPageUrl: String? = null,
) {
    /** Subscription URLs carry an access token, so lists show nothing but scheme and host. */
    val maskedSourceUrl: String
        get() = maskSubscriptionUrl(sourceUrl.orEmpty())
}

/** What a provider says in the `Subscription-Userinfo` header; null for what it left out. */
@Serializable
data class SubscriptionUsage(
    val upload: Long? = null,
    val download: Long? = null,
    val total: Long? = null,
    /** Unix seconds. */
    val expireAtSec: Long? = null,
) {
    val used: Long
        get() = (upload ?: 0L) + (download ?: 0L)
}

fun maskSubscriptionUrl(url: String): String {
    val scheme = url.trim().substringBefore("://", "")
    if (scheme.isEmpty()) return if (url.isBlank()) "" else "***"
    val authority = url.trim().substringAfter("://").takeWhile { it != '/' && it != '?' && it != '#' }
    return "$scheme://${authority.substringAfterLast('@')}"
}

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
    /** Set when the profile text could not be read: no node is editable then. */
    val yamlParseError: String? = null,
)

@Serializable
data class NodeEditData(
    val found: Boolean = false,
    val name: String = "",
    val rawYaml: String = "",
    val jsonObject: String = "{}",
    val memberGroups: List<String> = emptyList(),
    val availableGroups: List<String> = emptyList(),
    val availableNodes: List<String> = emptyList(),
    val yamlParseError: String? = null,
)

@Serializable
data class ProxyGroupEditData(
    val found: Boolean = false,
    val name: String = "",
    val type: String = "select",
    val proxies: List<String> = emptyList(),
    val use: List<String> = emptyList(),
    val url: String = "",
    val interval: Int? = null,
    val tolerance: Int? = null,
    val strategy: String = "",
    val hidden: Boolean = false,
    val includeAll: Boolean = false,
    val filter: String = "",
    val availableNodes: List<String> = emptyList(),
    val availableGroups: List<String> = emptyList(),
    val availableProviders: List<String> = emptyList(),
    val yamlParseError: String? = null,
)

@Serializable
data class ProxyGroupDraft(
    val name: String,
    val type: String = "select",
    val proxies: List<String> = emptyList(),
    val use: List<String> = emptyList(),
    val url: String = "",
    val interval: Int? = null,
    val tolerance: Int? = null,
    val strategy: String = "",
    val hidden: Boolean = false,
    val includeAll: Boolean = false,
    val filter: String = "",
)

/** Everything in a profile that names a node and is touched when the node goes away. */
@Serializable
data class NodeReferences(
    val groups: List<String> = emptyList(),
    val rules: List<String> = emptyList(),
    val dialers: List<String> = emptyList(),
    /** Paths the editor does not change by itself, such as `rule-providers.ads.proxy`. */
    val others: List<String> = emptyList(),
    /** The target that rules naming the node get when it is deleted. */
    val ruleFallback: String = "",
) {
    val isEmpty: Boolean
        get() = groups.isEmpty() && rules.isEmpty() && dialers.isEmpty() && others.isEmpty()
}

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
    val temporaryRules: List<String> = emptyList(),
    val availableTargets: List<String> = emptyList(),
    /** Set when the profile text could not be read. Empty [yamlRules] then means unknown, not none. */
    val yamlParseError: String? = null,
    /** Identifies [yamlRules]; a save has to name the list it started from. */
    val rulesDigest: String = "",
)

/**
 * Lightweight subset of rules needed by `StormRuleMatcher` (`DOMAIN`, `DOMAIN-SUFFIX`,
 * `PROCESS-NAME`, `IP-CIDR`, `IP-CIDR6` plus live `temporaryRules`), avoiding full rule-list
 * IPC transfers on Dashboard refreshes.
 */
@Serializable
data class StormMatcherRules(
    val explicitYamlRules: List<String> = emptyList(),
    val temporaryRules: List<String> = emptyList(),
)

@Serializable
data class OperationResult(
    val ok: Boolean,
    val message: String = "",
    val warnings: List<CoreWarning> = emptyList(),
    val data: String? = null,
)
