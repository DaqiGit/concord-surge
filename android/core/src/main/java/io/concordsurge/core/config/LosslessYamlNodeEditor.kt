package io.concordsurge.core.config

import io.concordsurge.shared.model.NodeEditData
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonNull
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.booleanOrNull
import kotlinx.serialization.json.doubleOrNull
import kotlinx.serialization.json.longOrNull
import org.snakeyaml.engine.v2.api.Dump
import org.snakeyaml.engine.v2.api.DumpSettings
import org.snakeyaml.engine.v2.api.Load
import org.snakeyaml.engine.v2.api.LoadSettings
import org.snakeyaml.engine.v2.api.RepresentToNode
import org.snakeyaml.engine.v2.common.FlowStyle
import org.snakeyaml.engine.v2.common.ScalarStyle
import org.snakeyaml.engine.v2.exceptions.YamlEngineException
import org.snakeyaml.engine.v2.nodes.Tag
import org.snakeyaml.engine.v2.representer.StandardRepresenter

/**
 * Lossless YAML SSOT engine for Clash `proxies:` and `proxy-groups:`.
 *
 * - Never deserializes proxy definitions into fixed-schema data classes.
 * - Patches only keys modified by the user onto the original `LinkedHashMap<String, Any?>`,
 *   preserving every unknown or advanced field (`reality-opts`, `dialer-proxy`, `smux`,
 *   `amnezia-wg-option`, `ws-opts`, `obfs-opts`, custom keys, etc.).
 * - Replaces only the `proxies:` and `proxy-groups:` blocks in the source YAML so comments
 *   and untouched sections (`dns:`, `mitm:`, `rules:`, etc.) remain intact.
 */
object LosslessYamlNodeEditor {

    data class YamlProxySummary(
        val name: String,
        val type: String,
        val server: String,
        val port: Int,
        val version: Int?,
        val udp: Boolean,
        val rawMap: LinkedHashMap<String, Any?>,
        val memberGroups: List<String>,
    )

    // Subscriptions may be 10 MiB; the library stops at 3 MiB unless told otherwise.
    private const val CODE_POINT_LIMIT = 32 * 1024 * 1024

    private fun newLoader(): Load = Load(
        LoadSettings.builder()
            .setCodePointLimit(CODE_POINT_LIMIT)
            .setMaxAliasesForCollections(10_000)
            .build(),
    )

    private val dumpSettings: DumpSettings = DumpSettings.builder()
        .setDefaultFlowStyle(FlowStyle.BLOCK)
        .setIndent(2)
        .setIndicatorIndent(2)
        .setIndentWithIndicator(true)
        .setWidth(4096)
        .build()

    private fun newDumper(): Dump = Dump(dumpSettings, ExplicitStringRepresenter(dumpSettings))

    /**
     * snakeyaml-engine follows YAML 1.2's JSON schema and writes strings such as `0123`, `0x1f`,
     * `yes` or `.5` unquoted. Other parsers read those as numbers or booleans, which would silently
     * change passwords and REALITY short ids, so such strings are always written quoted.
     */
    private class ExplicitStringRepresenter(settings: DumpSettings) : StandardRepresenter(settings) {
        init {
            val standard = representers.getValue(String::class.java)
            representers[String::class.java] = RepresentToNode { data ->
                val text = data.toString()
                if (AMBIGUOUS_PLAIN.matches(text)) {
                    representScalar(Tag.STR, text, ScalarStyle.DOUBLE_QUOTED)
                } else {
                    standard.representData(data)
                }
            }
        }
    }

    private val AMBIGUOUS_PLAIN = Regex(
        "[-+]?\\.?[0-9][0-9a-fA-FxXoO_.:+-]*|[-+]?\\.(inf|nan)|~|null|true|false|yes|no|on|off|y|n",
        RegexOption.IGNORE_CASE,
    )

    /** Lenient read for display: an unreadable document yields an empty map. */
    fun parseRootMap(yaml: String): LinkedHashMap<String, Any?> =
        runCatching { parseRootMapStrict(yaml) }.getOrElse { LinkedHashMap() }

    /**
     * Read for edits. Must throw on an unreadable document: treating it as empty would write back
     * `proxies:` and `proxy-groups:` holding nothing but the edited node.
     */
    fun parseRootMapStrict(yaml: String): LinkedHashMap<String, Any?> {
        val loaded = try {
            newLoader().loadFromString(yaml)
        } catch (e: YamlEngineException) {
            throw IllegalArgumentException("配置 YAML 无法解析：${e.message?.lineSequence()?.firstOrNull()}", e)
        }
        if (loaded == null) return LinkedHashMap()
        return deepCopyMap(loaded as? Map<*, *> ?: throw IllegalArgumentException("配置 YAML 顶层必须是映射"))
    }

    internal fun dumpSection(key: String, value: Any?): String =
        newDumper().dumpToString(linkedMapOf(key to value)).trimEnd()

    fun extractProxyNodes(yaml: String): List<YamlProxySummary> {
        val root = parseRootMap(yaml)
        val proxies = extractMapList(root["proxies"])
        val groups = extractMapList(root["proxy-groups"])

        val membershipByNode = HashMap<String, MutableList<String>>()
        for (group in groups) {
            val gName = group["name"]?.toString()?.takeIf { it.isNotBlank() } ?: continue
            val members = (group["proxies"] as? List<*>)?.mapNotNull { it?.toString() } ?: continue
            for (m in members) {
                membershipByNode.getOrPut(m) { mutableListOf() }.add(gName)
            }
        }

        return proxies.mapNotNull { map ->
            val name = map["name"]?.toString()?.takeIf { it.isNotBlank() } ?: return@mapNotNull null
            val type = map["type"]?.toString().orEmpty()
            val server = map["server"]?.toString().orEmpty()
            val port = parseIntFlexible(map["port"]) ?: 0
            val version = parseIntFlexible(map["version"])
            val udp = parseBoolFlexible(map["udp"]) ?: false
            YamlProxySummary(
                name = name,
                type = type,
                server = server,
                port = port,
                version = version,
                udp = udp,
                rawMap = map,
                memberGroups = membershipByNode[name]?.distinct().orEmpty(),
            )
        }
    }

    fun extractGroupNames(yaml: String): List<String> {
        val root = parseRootMap(yaml)
        return extractMapList(root["proxy-groups"])
            .mapNotNull { it["name"]?.toString()?.takeIf { n -> n.isNotBlank() } }
            .distinct()
    }

    fun getNodeEditData(yaml: String, nodeName: String): NodeEditData {
        val allGroups = extractGroupNames(yaml)
        val nodes = extractProxyNodes(yaml)
        val target = nodes.firstOrNull { it.name == nodeName }
            ?: return NodeEditData(found = false, availableGroups = allGroups)
        return NodeEditData(
            found = true,
            name = target.name,
            rawYaml = dumpSingleNodeYaml(target.rawMap),
            jsonObject = toJsonElement(target.rawMap).toString(),
            memberGroups = target.memberGroups,
            availableGroups = allGroups,
        )
    }

    fun parseSingleNodeYaml(nodeYaml: String): LinkedHashMap<String, Any?> {
        val loaded = newLoader().loadFromString(nodeYaml)
        val map = when (loaded) {
            is Map<*, *> -> deepCopyMap(loaded)
            is List<*> -> {
                val first = loaded.firstOrNull() as? Map<*, *>
                    ?: throw IllegalArgumentException("单节点 YAML 必须是 Map 对象")
                deepCopyMap(first)
            }

            else -> throw IllegalArgumentException("无法解析单节点 YAML")
        }
        require(!map["name"]?.toString().isNullOrBlank()) { "节点必须包含非空 name 字段" }
        require(!map["type"]?.toString().isNullOrBlank()) { "节点必须包含非空 type 字段" }
        return map
    }

    fun dumpSingleNodeYaml(nodeMap: Map<String, Any?>): String =
        newDumper().dumpToString(nodeMap).trimEnd() + "\n"

    /**
     * Patches an existing node (preserving all untouched/unknown keys) or creates a new node,
     * syncing renames and selected `proxy-groups` membership cleanly.
     */
    /** Applies form edits to the text of one node; an empty text starts a new node. */
    fun patchNodeYaml(nodeYaml: String, patch: JsonObject, removedKeys: Set<String>): String {
        val node = singleNodeOf(nodeYaml)
        @Suppress("UNCHECKED_CAST")
        mergePatchInPlace(node, fromJsonElement(patch) as? Map<String, Any?> ?: emptyMap(), removedKeys)
        return dumpSingleNodeYaml(node)
    }

    /** Reads a half-finished node too: name and type are only required when it is saved. */
    fun nodeYamlToJson(nodeYaml: String): JsonObject = toJsonElement(singleNodeOf(nodeYaml)) as JsonObject

    private fun singleNodeOf(nodeYaml: String): LinkedHashMap<String, Any?> {
        if (nodeYaml.isBlank()) return LinkedHashMap()
        return when (val loaded = newLoader().loadFromString(nodeYaml)) {
            null -> LinkedHashMap()
            is Map<*, *> -> deepCopyMap(loaded)
            // Nodes are often pasted together with their list dash.
            is List<*> -> deepCopyMap(loaded.singleOrNull() as? Map<*, *>)
            else -> throw IllegalArgumentException("节点必须是键值映射")
        }
    }

    fun upsertNodeFromPatch(
        yaml: String,
        originalName: String?,
        patch: JsonObject,
        removedKeys: Set<String> = emptySet(),
        targetGroups: List<String>? = null,
    ): Pair<String, LinkedHashMap<String, Any?>> {
        val root = parseRootMapStrict(yaml)
        val proxies = extractMapList(root["proxies"]).toMutableList()
        val groups = extractMapList(root["proxy-groups"]).toMutableList()

        val existingIndex = if (!originalName.isNullOrBlank()) {
            proxies.indexOfFirst { it["name"]?.toString() == originalName }
        } else {
            -1
        }

        val baseMap = if (existingIndex >= 0) {
            deepCopyMap(proxies[existingIndex])
        } else {
            LinkedHashMap()
        }

        @Suppress("UNCHECKED_CAST")
        val patchMap = fromJsonElement(patch) as? Map<String, Any?> ?: emptyMap()
        mergePatchInPlace(baseMap, patchMap, removedKeys)

        val newName = baseMap["name"]?.toString()?.trim().orEmpty()
        require(newName.isNotEmpty()) { "节点名称不能为空" }
        baseMap["name"] = newName
        require(!baseMap["type"]?.toString().isNullOrBlank()) { "节点协议类型不能为空" }

        // Prevent duplicate node names with another node.
        val conflictIdx = proxies.indexOfFirst { it["name"]?.toString() == newName }
        if (conflictIdx >= 0 && conflictIdx != existingIndex) {
            throw IllegalArgumentException("已存在同名节点：$newName")
        }

        if (existingIndex >= 0) {
            proxies[existingIndex] = baseMap
        } else {
            proxies.add(baseMap)
        }

        syncGroupsForUpsert(
            groups = groups,
            oldName = originalName?.takeIf { existingIndex >= 0 },
            newName = newName,
            targetGroups = targetGroups,
        )

        val updatedYaml = writeProxiesAndGroupsBack(yaml, proxies, groups)
        return updatedYaml to baseMap
    }

    fun upsertNodeFromRawYaml(
        yaml: String,
        originalName: String?,
        nodeYaml: String,
        targetGroups: List<String>? = null,
    ): Pair<String, LinkedHashMap<String, Any?>> {
        val parsedNode = parseSingleNodeYaml(nodeYaml)
        val newName = parsedNode["name"]?.toString()?.trim().orEmpty()
        parsedNode["name"] = newName

        val root = parseRootMapStrict(yaml)
        val proxies = extractMapList(root["proxies"]).toMutableList()
        val groups = extractMapList(root["proxy-groups"]).toMutableList()

        val existingIndex = if (!originalName.isNullOrBlank()) {
            proxies.indexOfFirst { it["name"]?.toString() == originalName }
        } else {
            -1
        }
        val conflictIdx = proxies.indexOfFirst { it["name"]?.toString() == newName }
        if (conflictIdx >= 0 && conflictIdx != existingIndex) {
            throw IllegalArgumentException("已存在同名节点：$newName")
        }

        if (existingIndex >= 0) {
            proxies[existingIndex] = parsedNode
        } else {
            proxies.add(parsedNode)
        }

        syncGroupsForUpsert(
            groups = groups,
            oldName = originalName?.takeIf { existingIndex >= 0 },
            newName = newName,
            targetGroups = targetGroups,
        )

        return writeProxiesAndGroupsBack(yaml, proxies, groups) to parsedNode
    }

    fun appendDecodedProxies(
        yaml: String,
        decodedMaps: List<LinkedHashMap<String, Any?>>,
        targetGroups: List<String>,
    ): Pair<String, List<String>> {
        val root = parseRootMapStrict(yaml)
        val proxies = extractMapList(root["proxies"]).toMutableList()
        val groups = extractMapList(root["proxy-groups"]).toMutableList()

        val usedNames = proxies.mapNotNull { it["name"]?.toString() }.toMutableSet()
        val addedNames = mutableListOf<String>()

        for (raw in decodedMaps) {
            val copy = deepCopyMap(raw)
            val baseName = copy["name"]?.toString()?.trim()?.ifEmpty { "Node" } ?: "Node"
            val unique = uniqueName(baseName, usedNames)
            copy["name"] = unique
            usedNames.add(unique)
            proxies.add(copy)
            addedNames.add(unique)

            if (targetGroups.isNotEmpty()) {
                for (group in groups) {
                    val gName = group["name"]?.toString() ?: continue
                    if (gName in targetGroups) {
                        val list = mutableStringList(group["proxies"])
                        if (unique !in list) list.add(unique)
                        group["proxies"] = list
                    }
                }
            }
        }

        return writeProxiesAndGroupsBack(yaml, proxies, groups) to addedNames
    }

    fun duplicateNode(yaml: String, nodeName: String): Pair<String, String> {
        val root = parseRootMapStrict(yaml)
        val proxies = extractMapList(root["proxies"]).toMutableList()
        val groups = extractMapList(root["proxy-groups"]).toMutableList()

        val idx = proxies.indexOfFirst { it["name"]?.toString() == nodeName }
        require(idx >= 0) { "未找到节点：$nodeName" }

        val usedNames = proxies.mapNotNull { it["name"]?.toString() }.toMutableSet()
        val copyName = uniqueName("$nodeName (Copy)", usedNames)
        val copied = deepCopyMap(proxies[idx])
        copied["name"] = copyName
        proxies.add(idx + 1, copied)

        // Add duplicate right beside original in any group referencing original.
        for (group in groups) {
            val members = mutableStringList(group["proxies"])
            val pos = members.indexOf(nodeName)
            if (pos >= 0 && copyName !in members) {
                members.add(pos + 1, copyName)
                group["proxies"] = members
            }
        }

        return writeProxiesAndGroupsBack(yaml, proxies, groups) to copyName
    }

    fun deleteNode(yaml: String, nodeName: String): String {
        val root = parseRootMapStrict(yaml)
        val proxies = extractMapList(root["proxies"]).toMutableList()
        val groups = extractMapList(root["proxy-groups"]).toMutableList()

        val removed = proxies.removeAll { it["name"]?.toString() == nodeName }
        require(removed) { "未找到节点：$nodeName" }

        // Automatically remove dangling references from every proxy-group.
        for (group in groups) {
            val rawMembers = group["proxies"] as? List<*> ?: continue
            val members = rawMembers.mapNotNull { it?.toString() }.filterNot { it == nodeName }.toMutableList()
            if (members.isEmpty()) {
                // Keep group valid for config.apply if it has no `use:` providers.
                if (!hasOtherMembers(group)) members.add("DIRECT")
            }
            group["proxies"] = members
        }

        return writeProxiesAndGroupsBack(yaml, proxies, groups)
    }

    /**
     * Wraps proxies converted from a Base64/URI subscription into a full ready-to-run Clash YAML
     * template with `PROXY` (`select`) and `Auto` (`url-test`) groups populated.
     */
    fun buildProfileFromConvertedProxies(
        convertedProxies: List<LinkedHashMap<String, Any?>>,
        templateYaml: String = ProfileStore.blankProfileYaml(),
    ): String {
        val root = parseRootMapStrict(templateYaml)
        val groups = extractMapList(root["proxy-groups"]).toMutableList()
        val deduped = mutableListOf<LinkedHashMap<String, Any?>>()
        val usedNames = mutableSetOf<String>()

        for (proxy in convertedProxies) {
            val copy = deepCopyMap(proxy)
            val rawName = copy["name"]?.toString()?.trim()?.ifEmpty { "Node" } ?: "Node"
            val name = uniqueName(rawName, usedNames)
            usedNames.add(name)
            copy["name"] = name
            deduped.add(copy)
        }

        val proxyNames = deduped.mapNotNull { it["name"]?.toString() }
        for (group in groups) {
            val gName = group["name"]?.toString().orEmpty()
            val gType = group["type"]?.toString().orEmpty()
            val members = mutableStringList(group["proxies"])
            if (gName.equals("PROXY", ignoreCase = true) || gType.equals("select", ignoreCase = true)) {
                proxyNames.forEach { n -> if (n !in members) members.add(n) }
                group["proxies"] = members
            } else if (gType.equals("url-test", ignoreCase = true) || gType.equals("fallback", ignoreCase = true)) {
                val updated = proxyNames.ifEmpty { listOf("DIRECT") }
                group["proxies"] = updated
            }
        }
        return writeProxiesAndGroupsBack(templateYaml, deduped, groups)
    }

    private fun syncGroupsForUpsert(
        groups: MutableList<LinkedHashMap<String, Any?>>,
        oldName: String?,
        newName: String,
        targetGroups: List<String>?,
    ) {
        // 1. Rename existing references across all groups when node is renamed.
        if (oldName != null && oldName != newName) {
            for (group in groups) {
                val raw = group["proxies"] as? List<*> ?: continue
                val renamed = raw.mapNotNull { it?.toString() }
                    .map { if (it == oldName) newName else it }
                    .distinct()
                    .toMutableList()
                group["proxies"] = renamed
            }
        }

        // 2. Sync explicit targetGroups selection if provided.
        if (targetGroups != null) {
            val targetSet = targetGroups.toSet()
            for (group in groups) {
                val gName = group["name"]?.toString() ?: continue
                val members = mutableStringList(group["proxies"])
                val inTarget = gName in targetSet
                // Groups whose membership does not change are left exactly as written.
                if (inTarget == (newName in members)) continue
                if (inTarget) {
                    members.add(newName)
                } else {
                    members.removeAll { it == newName }
                    if (members.isEmpty() && !hasOtherMembers(group)) members.add("DIRECT")
                }
                group["proxies"] = members
            }
        }
    }

    /** Whether [group] gets members from providers or `include-all*` rather than `proxies:`. */
    private fun hasOtherMembers(group: Map<String, Any?>): Boolean =
        (group["use"] as? List<*>)?.isNotEmpty() == true ||
            listOf("include-all", "include-all-proxies", "include-all-providers")
                .any { parseBoolFlexible(group[it]) == true }

    private fun mergePatchInPlace(
        target: LinkedHashMap<String, Any?>,
        patch: Map<String, Any?>,
        removedKeys: Set<String>,
    ) {
        for (path in removedKeys) {
            removeDottedPath(target, path)
        }
        for ((key, value) in patch) {
            if (value == null) {
                target.remove(key)
            } else if (value is Map<*, *> && target[key] is Map<*, *>) {
                val existingChild = deepCopyMap(target[key] as Map<*, *>)
                @Suppress("UNCHECKED_CAST")
                mergePatchInPlace(existingChild, value as Map<String, Any?>, emptySet())
                target[key] = existingChild
            } else {
                target[key] = deepCopyValue(value)
            }
        }
    }

    @Suppress("UNCHECKED_CAST")
    private fun removeDottedPath(root: MutableMap<String, Any?>, dottedPath: String) {
        val parts = dottedPath.split('.').filter { it.isNotEmpty() }
        if (parts.isEmpty()) return
        if (parts.size == 1) {
            root.remove(parts[0])
            return
        }
        var current: MutableMap<String, Any?> = root
        for (i in 0 until parts.lastIndex) {
            val next = current[parts[i]] as? MutableMap<String, Any?> ?: return
            current = next
        }
        current.remove(parts.last())
        // Clean empty nested map if it was emptied out.
        if (current.isEmpty() && parts.size == 2) {
            root.remove(parts[0])
        }
    }

    private fun writeProxiesAndGroupsBack(
        originalYaml: String,
        proxies: List<LinkedHashMap<String, Any?>>,
        groups: List<LinkedHashMap<String, Any?>>,
    ): String {
        val withProxies = YamlBlocks.replaceTopLevel(
            originalYaml,
            "proxies",
            dumpTopLevelSection("proxies", proxies).split("\n"),
        )
        return YamlBlocks.replaceTopLevel(
            withProxies,
            "proxy-groups",
            dumpTopLevelSection("proxy-groups", groups).split("\n"),
        )
    }

    private fun dumpTopLevelSection(key: String, list: List<LinkedHashMap<String, Any?>>): String {
        if (list.isEmpty()) return "$key: []"
        return dumpSection(key, list)
    }


    private fun extractMapList(raw: Any?): List<LinkedHashMap<String, Any?>> {
        val list = raw as? List<*> ?: return emptyList()
        return list.mapNotNull { item ->
            (item as? Map<*, *>)?.let(::deepCopyMap)
        }
    }

    private fun mutableStringList(raw: Any?): MutableList<String> =
        (raw as? List<*>)?.mapNotNull { it?.toString() }?.toMutableList() ?: mutableListOf()

    private fun uniqueName(base: String, used: Set<String>): String {
        if (base !in used) return base
        var n = 2
        while ("$base #$n" in used) {
            n++
        }
        return "$base #$n"
    }

    fun deepCopyMap(map: Map<*, *>?): LinkedHashMap<String, Any?> {
        val out = LinkedHashMap<String, Any?>()
        if (map == null) return out
        for ((k, v) in map) {
            if (k != null && k != MERGE_KEY) {
                out[k.toString()] = deepCopyValue(v)
            }
        }
        // YAML 1.1 merge keys (`<<: *base`): Clash profiles use them and the parser leaves them as
        // is. Expand them, since a merge key does not survive being written back.
        val merged = map[MERGE_KEY]
        for (source in if (merged is List<*>) merged else listOf(merged)) {
            for ((k, v) in deepCopyMap(source as? Map<*, *>)) out.putIfAbsent(k, v)
        }
        return out
    }

    private const val MERGE_KEY = "<<"

    private fun deepCopyValue(value: Any?): Any? =
        when (value) {
            null -> null
            is Map<*, *> -> deepCopyMap(value)
            is List<*> -> value.map(::deepCopyValue).toMutableList()
            else -> value
        }

    fun toJsonElement(value: Any?): JsonElement =
        when (value) {
            null -> JsonNull
            is Boolean -> JsonPrimitive(value)
            is Int -> JsonPrimitive(value)
            is Long -> JsonPrimitive(value)
            is Float -> JsonPrimitive(value)
            is Double -> JsonPrimitive(value)
            is Number -> JsonPrimitive(value.toDouble())
            is String -> JsonPrimitive(value)
            is Map<*, *> -> JsonObject(
                buildMap {
                    for ((k, v) in value) {
                        if (k != null) put(k.toString(), toJsonElement(v))
                    }
                },
            )

            is List<*> -> JsonArray(value.map(::toJsonElement))
            else -> JsonPrimitive(value.toString())
        }

    fun fromJsonElement(element: JsonElement): Any? =
        when (element) {
            is JsonNull -> null
            is JsonPrimitive -> {
                if (element.isString) {
                    element.content
                } else {
                    element.booleanOrNull
                        ?: element.longOrNull?.let { l -> if (l in Int.MIN_VALUE..Int.MAX_VALUE) l.toInt() else l }
                        ?: element.doubleOrNull
                        ?: element.content
                }
            }

            is JsonObject -> LinkedHashMap<String, Any?>().apply {
                for ((k, v) in element) {
                    put(k, fromJsonElement(v))
                }
            }

            is JsonArray -> element.map(::fromJsonElement).toMutableList()
        }

    private fun parseIntFlexible(value: Any?): Int? =
        when (value) {
            is Number -> value.toInt()
            is String -> value.trim().toIntOrNull()
            else -> null
        }

    private fun parseBoolFlexible(value: Any?): Boolean? =
        when (value) {
            is Boolean -> value
            is String -> value.trim().lowercase().let { if (it == "true") true else if (it == "false") false else null }
            else -> null
        }
}
