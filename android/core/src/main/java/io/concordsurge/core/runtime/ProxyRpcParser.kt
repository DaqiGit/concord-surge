package io.concordsurge.core.runtime

import io.concordsurge.core.config.LosslessYamlNodeEditor
import io.concordsurge.core.config.YamlParseException
import io.concordsurge.core.config.YamlRuleEditor
import io.concordsurge.shared.model.ActiveRuleItem
import io.concordsurge.shared.model.DecodedProxyPreview
import io.concordsurge.shared.model.ProxyGroupItem
import io.concordsurge.shared.model.ProxyNodeItem
import io.concordsurge.shared.model.ProxyOverview
import io.concordsurge.shared.model.RulesOverview
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.booleanOrNull
import kotlinx.serialization.json.contentOrNull
import kotlinx.serialization.json.intOrNull
import kotlinx.serialization.json.jsonPrimitive

/**
 * Pure-Kotlin parsers for Stage 3 Concord JSON-RPC 2.0 payloads (`proxy.groups`, `proxy.states`,
 * `delay.run`, `rule.list`, `convert.decodeLinks`, `validate.proxies`, `config.validate`).
 */
object ProxyRpcParser {

    private val BUILTIN_NODES = setOf("DIRECT", "REJECT", "REJECT-DROP", "PASS", "PASS-RULE", "COMPATIBLE")
    private val BUILTIN_TYPES = setOf("direct", "reject", "rejectdrop", "pass", "compatible")

    sealed interface DelayRunParsedEvent {
        data class Result(val name: String, val url: String, val value: Int) : DelayRunParsedEvent
        data object Done : DelayRunParsedEvent
    }

    fun parseDelayRunEvent(obj: JsonObject): DelayRunParsedEvent? {
        val type = obj["type"]?.jsonPrimitive?.contentOrNull ?: return null
        return when (type) {
            "result" -> {
                val name = obj["name"]?.jsonPrimitive?.contentOrNull ?: return null
                val url = obj["url"]?.jsonPrimitive?.contentOrNull ?: ""
                val value = obj["value"]?.jsonPrimitive?.intOrNull ?: -2
                DelayRunParsedEvent.Result(name = name, url = url, value = value)
            }

            "done" -> DelayRunParsedEvent.Done
            else -> null
        }
    }

    fun parseProxyOverview(
        groupsJson: JsonObject?,
        statesJson: JsonObject?,
        activeYaml: String,
    ): ProxyOverview {
        val parsedRoot = runCatching { LosslessYamlNodeEditor.parseRootMapReadOnly(activeYaml) }
        val root = parsedRoot.getOrNull()
        val parsedNodes = if (root != null) {
            runCatching { LosslessYamlNodeEditor.extractProxyNodes(root) }
        } else {
            Result.failure(parsedRoot.exceptionOrNull() ?: YamlParseException("配置 YAML 无法解析"))
        }
        val yamlNodes = parsedNodes.getOrDefault(emptyList())
        val yamlByName = yamlNodes.associateBy { it.name }
        val yamlGroupNames = if (root != null) {
            runCatching { LosslessYamlNodeEditor.extractGroupNames(root) }.getOrDefault(emptyList())
        } else {
            emptyList()
        }

        // Parse proxy.states history into latest delay + alive status.
        val stateByName = HashMap<String, Pair<Boolean, Int?>>()
        val statesArr = statesJson?.get("proxies") as? JsonArray
        statesArr?.forEach { elem ->
            val obj = elem as? JsonObject ?: return@forEach
            val name = obj["name"]?.jsonPrimitive?.contentOrNull ?: return@forEach
            val alive = obj["alive"]?.jsonPrimitive?.booleanOrNull ?: true
            val history = obj["history"] as? JsonArray
            val lastDelay = (history?.lastOrNull() as? JsonObject)
                ?.get("delay")?.jsonPrimitive?.intOrNull
                ?.let { raw -> if (raw <= 0) -1 else raw }
            stateByName[name] = alive to lastDelay
        }

        // Parse proxy.groups.
        val order = (groupsJson?.get("order") as? JsonArray)
            ?.mapNotNull { it.jsonPrimitive.content.takeIf(String::isNotBlank) }
            .orEmpty()

        val rawGroups = (groupsJson?.get("groups") as? JsonArray)?.mapNotNull { elem ->
            val obj = elem as? JsonObject ?: return@mapNotNull null
            val name = obj["name"]?.jsonPrimitive?.contentOrNull ?: return@mapNotNull null
            ProxyGroupItem(
                name = name,
                type = obj["type"]?.jsonPrimitive?.contentOrNull ?: "select",
                now = obj["now"]?.jsonPrimitive?.contentOrNull.orEmpty(),
                all = (obj["all"] as? JsonArray)
                    ?.mapNotNull { it.jsonPrimitive.content.takeIf(String::isNotBlank) }
                    .orEmpty(),
                testUrl = obj["testUrl"]?.jsonPrimitive?.contentOrNull.orEmpty(),
                hidden = obj["hidden"]?.jsonPrimitive?.booleanOrNull ?: false,
                icon = obj["icon"]?.jsonPrimitive?.contentOrNull.orEmpty(),
            )
        }.orEmpty()

        // Order groups according to `order`, putting non-GLOBAL user groups first if GLOBAL exists.
        val groupByName = rawGroups.associateBy { it.name }
        val orderedGroups = buildList {
            val seen = HashSet<String>()
            for (name in order) {
                val g = groupByName[name] ?: continue
                if (seen.add(name)) add(g)
            }
            for (g in rawGroups) {
                if (seen.add(g.name)) add(g)
            }
        }
        val groupNameSet = orderedGroups.map { it.name }.toSet()

        // Membership from runtime groups (fallback to YAML groups if runtime empty).
        val runtimeMembership = HashMap<String, MutableList<String>>()
        for (g in orderedGroups) {
            if (g.name.equals("GLOBAL", ignoreCase = true)) continue
            for (member in g.all) {
                runtimeMembership.getOrPut(member) { mutableListOf() }.add(g.name)
            }
        }

        // Build unified node list: preserve YAML order first, then append provider/runtime-only nodes.
        val runtimeNodesByName = HashMap<String, Pair<String, String?>>()
        (groupsJson?.get("nodes") as? JsonArray)?.forEach { elem ->
            val obj = elem as? JsonObject ?: return@forEach
            val name = obj["name"]?.jsonPrimitive?.contentOrNull ?: return@forEach
            val type = obj["type"]?.jsonPrimitive?.contentOrNull.orEmpty()
            val provider = obj["provider"]?.jsonPrimitive?.contentOrNull?.takeIf { it.isNotBlank() && it != "null" }
            runtimeNodesByName[name] = type to provider
        }

        val mergedNodes = mutableListOf<ProxyNodeItem>()
        val seenNodes = HashSet<String>()

        for (y in yamlNodes) {
            if (!seenNodes.add(y.name)) continue
            val runtimeState = stateByName[y.name]
            val runtimeInfo = runtimeNodesByName[y.name]
            val groups = (y.memberGroups.ifEmpty { runtimeMembership[y.name].orEmpty() }).distinct()
            mergedNodes.add(
                ProxyNodeItem(
                    name = y.name,
                    type = y.type.ifBlank { runtimeInfo?.first.orEmpty() },
                    server = y.server,
                    port = y.port,
                    version = y.version,
                    udp = y.udp,
                    provider = runtimeInfo?.second,
                    alive = runtimeState?.first ?: true,
                    delayMs = runtimeState?.second,
                    groups = groups,
                    editable = true,
                ),
            )
        }

        for ((name, info) in runtimeNodesByName) {
            if (name in BUILTIN_NODES || name in groupNameSet || !seenNodes.add(name)) continue
            val (type, provider) = info
            if (type.lowercase() in BUILTIN_TYPES) continue
            val runtimeState = stateByName[name]
            val yamlFallback = yamlByName[name]
            mergedNodes.add(
                ProxyNodeItem(
                    name = name,
                    type = type,
                    server = yamlFallback?.server.orEmpty(),
                    port = yamlFallback?.port ?: 0,
                    version = yamlFallback?.version,
                    udp = yamlFallback?.udp ?: false,
                    provider = provider,
                    alive = runtimeState?.first ?: true,
                    delayMs = runtimeState?.second,
                    groups = runtimeMembership[name]?.distinct().orEmpty(),
                    editable = yamlFallback != null,
                ),
            )
        }

        return ProxyOverview(
            order = order,
            groups = orderedGroups,
            nodes = mergedNodes,
            yamlGroupNames = yamlGroupNames,
            yamlParseError = parsedNodes.exceptionOrNull()?.let { it.message ?: "配置 YAML 无法解析" },
        )
    }

    /** The rules in force are shown even when the profile's own list cannot be read. */
    fun parseRulesOverview(ruleListJson: JsonObject?, activeYaml: String): RulesOverview {
        val activeRules = parseActiveRules(ruleListJson)
        return try {
            val root = LosslessYamlNodeEditor.parseRootMapReadOnly(activeYaml)
            val yamlRules = YamlRuleEditor.listRules(root)
            RulesOverview(
                activeRules = activeRules,
                yamlRules = yamlRules,
                availableTargets = (LosslessYamlNodeEditor.extractGroupNames(root) + RULE_TARGETS).distinct(),
                rulesDigest = YamlRuleEditor.digest(yamlRules),
            )
        } catch (e: YamlParseException) {
            RulesOverview(activeRules = activeRules, yamlParseError = e.message ?: "配置 YAML 无法解析")
        }
    }

    private val RULE_TARGETS = listOf("DIRECT", "REJECT", "REJECT-DROP")

    fun parseActiveRules(ruleListJson: JsonObject?): List<ActiveRuleItem> {
        val arr = ruleListJson?.get("rules") as? JsonArray ?: return emptyList()
        return arr.mapIndexedNotNull { idx, elem ->
            val obj = elem as? JsonObject ?: return@mapIndexedNotNull null
            ActiveRuleItem(
                index = idx,
                type = obj["type"]?.jsonPrimitive?.contentOrNull.orEmpty(),
                payload = obj["payload"]?.jsonPrimitive?.contentOrNull.orEmpty(),
                target = obj["target"]?.jsonPrimitive?.contentOrNull.orEmpty(),
            )
        }
    }

    fun parseDecodedLinks(decodedJson: JsonObject?): List<DecodedProxyPreview> {
        val results = decodedJson?.get("results") as? JsonArray ?: return emptyList()
        val out = mutableListOf<DecodedProxyPreview>()
        for (lineResult in results) {
            val proxiesInLine = lineResult as? JsonArray ?: continue
            for (elem in proxiesInLine) {
                val obj = elem as? JsonObject ?: continue
                val name = obj["name"]?.jsonPrimitive?.contentOrNull?.trim().orEmpty().ifEmpty { "Imported Node" }
                val type = obj["type"]?.jsonPrimitive?.contentOrNull.orEmpty()
                val server = obj["server"]?.jsonPrimitive?.contentOrNull.orEmpty()
                val port = obj["port"]?.jsonPrimitive?.intOrNull
                    ?: obj["port"]?.jsonPrimitive?.contentOrNull?.toIntOrNull()
                    ?: 0
                out.add(
                    DecodedProxyPreview(
                        name = name,
                        type = type,
                        server = server,
                        port = port,
                        rawJson = obj.toString(),
                    ),
                )
            }
        }
        return out
    }

    fun parseValidationIssues(issuesJson: JsonObject?, indexed: Boolean = false): List<String> {
        val arr = issuesJson?.get("issues") as? JsonArray ?: return emptyList()
        return arr.mapNotNull { elem ->
            val obj = elem as? JsonObject ?: return@mapNotNull null
            val message = obj["message"]?.jsonPrimitive?.contentOrNull ?: return@mapNotNull null
            if (indexed) {
                val idx = obj["index"]?.jsonPrimitive?.intOrNull
                if (idx != null) "#${idx + 1}: $message" else message
            } else {
                val path = obj["path"]?.jsonPrimitive?.contentOrNull?.takeIf { it.isNotBlank() && it != "null" }
                val line = obj["line"]?.jsonPrimitive?.intOrNull
                buildString {
                    if (line != null && line > 0) append("L$line ")
                    if (path != null) append("[$path] ")
                    append(message)
                }
            }
        }
    }
}
