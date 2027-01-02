package io.concordsurge.shared.model

import kotlinx.serialization.Serializable

/**
 * Package C models for MITM Rewrite / Map Local / HTTP/2 / module-policy,
 * full `mitm.readModule` view, network scripts (`mitm.runScript`), and `mitm.query` facets.
 */

@Serializable
data class MitmRewriteConfig(
    val h2: Boolean = false,
    val urlRewrite: List<String> = emptyList(),
    val headerRewrite: List<String> = emptyList(),
    val bodyRewrite: List<String> = emptyList(),
    val mapLocal: List<String> = emptyList(),
    val modulePolicy: Map<String, String> = emptyMap(),
    val yamlParseError: String? = null,
) {
    val totalRuleCount: Int
        get() = urlRewrite.size + headerRewrite.size + bodyRewrite.size + mapLocal.size
}

/**
 * Partial update payload for `saveMitmAdvancedConfigJson`, allowing each screen
 * to mutate only the subset of `mitm:` keys it owns without clobbering others.
 */
@Serializable
data class MitmAdvancedUpdateRequest(
    val h2: Boolean? = null,
    val urlRewrite: List<String>? = null,
    val headerRewrite: List<String>? = null,
    val bodyRewrite: List<String>? = null,
    val mapLocal: List<String>? = null,
    val modulePolicy: Map<String, String>? = null,
)

@Serializable
data class MitmValidateIssue(
    val section: String = "",
    val index: Int = 0,
    val kind: String = "",
    val message: String = "",
)

@Serializable
data class MitmValidateOutput(
    val issues: List<MitmValidateIssue> = emptyList(),
    val error: String? = null,
) {
    val isValid: Boolean
        get() = error == null && issues.isEmpty()
}

@Serializable
enum class MitmScriptKind(val wireValue: String, val label: String, val canRunManually: Boolean) {
    HTTP_REQUEST("httpRequest", "http-request", false),
    HTTP_RESPONSE("httpResponse", "http-response", false),
    CRON("cron", "cron", true),
    EVENT("event", "event", true),
    GENERIC("generic", "generic", true),
    RULE("rule", "rule", false),
    DNS("dns", "dns", false);

    companion object {
        fun fromWire(raw: String?): MitmScriptKind = when (raw?.trim()?.lowercase()) {
            "httprequest", "http-request" -> HTTP_REQUEST
            "httpresponse", "http-response" -> HTTP_RESPONSE
            "cron" -> CRON
            "event", "network-changed" -> EVENT
            "generic" -> GENERIC
            "rule" -> RULE
            "dns" -> DNS
            else -> GENERIC
        }
    }
}

@Serializable
data class MitmScriptItem(
    val name: String = "",
    val kind: MitmScriptKind = MitmScriptKind.GENERIC,
    /** Human-readable source label: module title or profile name. */
    val source: String = "",
    /** Non-null when declared inside an enabled module; null for profile-level scripts. */
    val sourceModule: String? = null,
    val path: String = "",
    val pattern: String? = null,
    val requestHead: String? = null,
    val responseHead: String? = null,
    val cronexp: String? = null,
    val event: String? = null,
    val requiresBody: Boolean = false,
    val binaryBody: Boolean = false,
    val maxSize: Long? = null,
    val timeoutMs: Long = 0L,
)

@Serializable
data class NetworkScriptsOverview(
    val scripts: List<MitmScriptItem> = emptyList(),
    val error: String? = null,
)

@Serializable
data class MitmScriptRunOutput(
    val ok: Boolean = true,
    val name: String = "",
    val elapsedMs: Long = 0L,
    val logs: List<String> = emptyList(),
    val result: String? = null,
    val error: String? = null,
)

@Serializable
data class MitmModuleRuleInfo(
    val line: Int = 0,
    val rule: String = "",
    val policy: String = "",
    val noResolve: Boolean = false,
    val extendedMatching: Boolean = false,
)

@Serializable
data class MitmModuleRewriteEntry(
    val section: String = "",
    val index: Int = 0,
    val summary: String = "",
)

@Serializable
data class MitmModuleIgnoredInfo(
    val line: Int = 0,
    val text: String = "",
    val reason: String = "",
    val reasonLabel: String = "",
    val detail: String? = null,
)

@Serializable
data class MitmModuleResourceInfo(
    val url: String = "",
    val kind: String = "",
    val state: String = "unknown",
    val file: String? = null,
    val error: String? = null,
)

@Serializable
data class MitmModuleViewInfo(
    val moduleName: String = "",
    val format: String = "",
    val category: String = "",
    val author: String = "",
    val homepage: String = "",
    val system: String = "",
    val requirement: String = "",
    val argumentsDesc: String = "",
    val offReason: String? = null,
    val asksConsent: Boolean = false,
    val enabled: Boolean = true,
    val inForce: Boolean = false,
    val problem: String? = null,
    val hostnames: List<String> = emptyList(),
    val rules: List<MitmModuleRuleInfo> = emptyList(),
    val rewrites: List<MitmModuleRewriteEntry> = emptyList(),
    val scripts: List<MitmScriptItem> = emptyList(),
    val ignored: List<MitmModuleIgnoredInfo> = emptyList(),
    val issues: List<MitmValidateIssue> = emptyList(),
    val resources: List<MitmModuleResourceInfo> = emptyList(),
    val refusedRules: List<String> = emptyList(),
    val contentSha256: String = "",
    val error: String? = null,
)

@Serializable
data class MitmQueryFacets(
    val statuses: Map<String, Long> = emptyMap(),
    val methods: Map<String, Long> = emptyMap(),
    val kinds: Map<String, Long> = emptyMap(),
    val apps: Map<String, Long> = emptyMap(),
)

@Serializable
data class CoreEventRecord(
    val type: String = "",
    val title: String = "",
    val detail: String = "",
    val timestampMs: Long = 0L,
)
