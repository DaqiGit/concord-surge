package io.concordsurge.data

import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonNull
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.buildJsonArray
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.longOrNull
import kotlinx.serialization.json.put

/**
 * Visual severity aligned with `DESIGN.md` §1.1:
 * - [AVAILABLE]: normal state -> neutral ink (`onSurface`)
 * - [RESTRICTED]: partial / originals-only / warning -> amber (`tertiary`)
 * - [BLOCKED]: unsupported region / blocked / failed -> vermilion (`error`)
 * - [UNKNOWN]: unrecognized / pending -> neutral secondary (`onSurfaceVariant`)
 */
enum class ServiceUnlockSeverity {
    AVAILABLE,
    RESTRICTED,
    BLOCKED,
    UNKNOWN,
}

data class ServiceUnlockDefinition(
    val id: String,
    val displayName: String,
    val category: String,
)

data class ServiceUnlockItem(
    val name: String,
    val displayName: String,
    val status: String,
    val statusLabel: String,
    val severity: ServiceUnlockSeverity,
    val region: String? = null,
    val ip: String? = null,
    val delayMs: Long? = null,
    val chains: List<String> = emptyList(),
    val error: String? = null,
    val checkedAt: Long = 0L,
)

object ServiceUnlockCatalog {

    /** All 13 built-in service checkers exposed by Concord's `probe.services` RPC. */
    val ALL_SERVICES: List<ServiceUnlockDefinition> = listOf(
        ServiceUnlockDefinition("chatgpt", "ChatGPT", "AI"),
        ServiceUnlockDefinition("claude", "Claude", "AI"),
        ServiceUnlockDefinition("gemini", "Gemini", "AI"),
        ServiceUnlockDefinition("netflix", "Netflix", "流媒体"),
        ServiceUnlockDefinition("disney-plus", "Disney+", "流媒体"),
        ServiceUnlockDefinition("youtube", "YouTube", "流媒体"),
        ServiceUnlockDefinition("tiktok", "TikTok", "流媒体"),
        ServiceUnlockDefinition("spotify", "Spotify", "流媒体"),
        ServiceUnlockDefinition("prime-video", "Prime Video", "流媒体"),
        ServiceUnlockDefinition("bilibili", "Bilibili", "流媒体"),
        ServiceUnlockDefinition("google", "Google", "常用"),
        ServiceUnlockDefinition("github", "GitHub", "常用"),
        ServiceUnlockDefinition("discord", "Discord", "常用"),
    )

    val DEFAULT_SERVICE_IDS: List<String> = ALL_SERVICES.map { it.id }

    private val byId: Map<String, ServiceUnlockDefinition> = ALL_SERVICES.associateBy { it.id }
    private val orderIndex: Map<String, Int> = ALL_SERVICES.mapIndexed { idx, def -> def.id to idx }.toMap()

    fun displayNameOf(id: String): String =
        byId[id.lowercase()]?.displayName ?: id

    fun orderOf(id: String): Int =
        orderIndex[id.lowercase()] ?: Int.MAX_VALUE
}

object ServiceUnlockParser {

    private val json = Json { ignoreUnknownKeys = true }

    fun buildProbeServicesParams(
        proxy: String,
        names: List<String> = ServiceUnlockCatalog.DEFAULT_SERVICE_IDS,
        timeoutMs: Int = DEFAULT_TIMEOUT_MS,
    ): JsonObject = buildJsonObject {
        put("proxy", proxy.trim())
        put("names", buildJsonArray {
            names.map { it.trim() }.filter { it.isNotEmpty() }.distinct().forEach { add(JsonPrimitive(it)) }
        })
        if (timeoutMs > 0) {
            put("timeout", timeoutMs)
        }
    }

    fun parseProbeServicesResult(jsonText: String): List<ServiceUnlockItem> {
        val obj = json.parseToJsonElement(jsonText).jsonObject
        val items = (obj["items"] as? JsonArray).orEmpty().mapNotNull { el ->
            val item = el as? JsonObject ?: return@mapNotNull null
            val name = item.str("name")?.takeIf { it.isNotBlank() } ?: return@mapNotNull null
            val status = item.str("status").orEmpty()
            val error = item.str("error")?.takeIf { it.isNotBlank() }
            val (label, severity) = classifyStatus(status, error)
            val delay = item.long("delay")?.takeIf { it > 0L }
            val chains = (item["chains"] as? JsonArray).orEmpty().mapNotNull { c ->
                (c as? JsonPrimitive)?.takeIf { it !is JsonNull }?.content?.takeIf { it.isNotBlank() }
            }
            ServiceUnlockItem(
                name = name,
                displayName = ServiceUnlockCatalog.displayNameOf(name),
                status = status,
                statusLabel = label,
                severity = severity,
                region = item.str("region")?.takeIf { it.isNotBlank() },
                ip = item.str("ip")?.takeIf { it.isNotBlank() },
                delayMs = delay,
                chains = chains,
                error = error,
                checkedAt = item.long("checkedAt") ?: 0L,
            )
        }
        return items.sortedWith(
            compareBy<ServiceUnlockItem> { ServiceUnlockCatalog.orderOf(it.name) }
                .thenBy { it.name },
        )
    }

    fun classifyStatus(rawStatus: String, error: String? = null): Pair<String, ServiceUnlockSeverity> {
        val normalized = rawStatus.trim().lowercase().replace('_', '-')
        if (normalized.isEmpty()) {
            return if (!error.isNullOrBlank()) {
                "检测失败" to ServiceUnlockSeverity.BLOCKED
            } else {
                "未知" to ServiceUnlockSeverity.UNKNOWN
            }
        }
        return when (normalized) {
            "available", "ok", "unlocked", "full", "yes" ->
                "可用" to ServiceUnlockSeverity.AVAILABLE

            "originals-only", "originals", "netflix-originals" ->
                "仅自制剧" to ServiceUnlockSeverity.RESTRICTED

            "web-only" ->
                "仅网页可用" to ServiceUnlockSeverity.RESTRICTED

            "app-only" ->
                "仅客户端可用" to ServiceUnlockSeverity.RESTRICTED

            "limited", "restricted", "partial" ->
                "受限" to ServiceUnlockSeverity.RESTRICTED

            "captcha", "challenge", "human-verification" ->
                "需验证" to ServiceUnlockSeverity.RESTRICTED

            "rate-limited", "too-many-requests" ->
                "请求限流" to ServiceUnlockSeverity.RESTRICTED

            "unsupported-region", "region-locked", "geo-blocked", "not-available", "unavailable", "no" ->
                "不支持地区" to ServiceUnlockSeverity.BLOCKED

            "disallowed-isp", "isp-blocked", "datacenter-blocked", "vpn-blocked" ->
                "IP 受限" to ServiceUnlockSeverity.BLOCKED

            "blocked", "banned", "forbidden", "denied" ->
                "已封锁" to ServiceUnlockSeverity.BLOCKED

            "timeout", "timed-out" ->
                "超时" to ServiceUnlockSeverity.BLOCKED

            "failed", "error", "network-error", "dns-error", "connect-error" ->
                "检测失败" to ServiceUnlockSeverity.BLOCKED

            "unknown", "pending" ->
                "未知" to ServiceUnlockSeverity.UNKNOWN

            else -> when {
                normalized.contains("original") || normalized.contains("limit") ||
                    normalized.contains("restrict") || normalized.contains("only") ||
                    normalized.contains("captcha") || normalized.contains("challenge") ->
                    rawStatus to ServiceUnlockSeverity.RESTRICTED

                normalized.contains("block") || normalized.contains("fail") ||
                    normalized.contains("error") || normalized.contains("timeout") ||
                    normalized.contains("disallow") || normalized.contains("unsupport") ||
                    normalized.contains("ban") || normalized.contains("deny") ->
                    rawStatus to ServiceUnlockSeverity.BLOCKED

                normalized.contains("avail") || normalized.contains("unlock") ->
                    rawStatus to ServiceUnlockSeverity.AVAILABLE

                else -> rawStatus to ServiceUnlockSeverity.UNKNOWN
            }
        }
    }

    private fun JsonObject.str(key: String): String? =
        (this[key] as? JsonPrimitive)?.takeIf { it !is JsonNull }?.content

    private fun JsonObject.long(key: String): Long? =
        (this[key] as? JsonPrimitive)?.takeIf { it !is JsonNull }?.longOrNull

    const val DEFAULT_TIMEOUT_MS = 15_000
}
