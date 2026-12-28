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
import org.snakeyaml.engine.v2.common.FlowStyle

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

    private fun newLoader(): Load = Load(LoadSettings.builder().build())

    private fun newDumper(): Dump = Dump(
        DumpSettings.builder()
            .setDefaultFlowStyle(FlowStyle.BLOCK)
            .setIndent(2)
            .setIndicatorIndent(2)
            .setIndentWithIndicator(true)
            .setWidth(4096)
            .build(),
    )

    fun parseRootMap(yaml: String): LinkedHashMap<String, Any?> {
        val loaded = runCatching { newLoader().loadFromString(yaml) }.getOrNull()
        return deepCopyMap(loaded as? Map<*, *>)
    }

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
    fun upsertNodeFromPatch(
        yaml: String,
        originalName: String?,
        patch: JsonObject,
        removedKeys: Set<String> = emptySet(),
        targetGroups: List<String>? = null,
    ): Pair<String, LinkedHashMap<String, Any?>> {
        val root = parseRootMap(yaml)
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

        val root = parseRootMap(yaml)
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
        val root = parseRootMap(yaml)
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
        val root = parseRootMap(yaml)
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
        val root = parseRootMap(yaml)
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
                val hasProviders = (group["use"] as? List<*>)?.isNotEmpty() == true
                if (!hasProviders) {
                    members.add("DIRECT")
                }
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
        val root = parseRootMap(templateYaml)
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
                if (inTarget) {
                    if (newName !in members) members.add(newName)
                } else if (oldName != null || newName in members) {
                    members.removeAll { it == newName }
                    if (members.isEmpty()) {
                        val hasProviders = (group["use"] as? List<*>)?.isNotEmpty() == true
                        if (!hasProviders) members.add("DIRECT")
                    }
                }
                group["proxies"] = members
            }
        }
    }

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
        val proxiesBlock = dumpTopLevelSection("proxies", proxies)
        val groupsBlock = dumpTopLevelSection("proxy-groups", groups)
        var result = replaceTopLevelBlock(originalYaml, "proxies", proxiesBlock)
        result = replaceTopLevelBlock(result, "proxy-groups", groupsBlock)
        return result
    }

    private fun dumpTopLevelSection(key: String, list: List<LinkedHashMap<String, Any?>>): String {
        if (list.isEmpty()) return "$key: []"
        val map = LinkedHashMap<String, Any?>().apply { put(key, list) }
        return newDumper().dumpToString(map).trimEnd()
    }

    private fun replaceTopLevelBlock(yaml: String, key: String, replacementBlock: String): String {
        val normalized = yaml.replace("\r\n", "\n").replace("\r", "\n")
        val lines = normalized.split("\n").toMutableList()
        if (normalized.endsWith("\n") && lines.isNotEmpty() && lines.last().isEmpty()) {
            lines.removeAt(lines.lastIndex)
        }

        val headerIdx = lines.indexOfFirst { line ->
            !line.startsWith(" ") && !line.startsWith("\t") && isYamlKey(line, key)
        }
        val blockLines = replacementBlock.split("\n")

        if (headerIdx == -1) {
            if (lines.isNotEmpty() && lines.last().isNotBlank()) {
                lines.add("")
            }
            lines.addAll(blockLines)
            return lines.joinToString("\n") + "\n"
        }

        val blockEnd = findBlockEnd(lines, headerIdx)
        for (i in (blockEnd - 1) downTo headerIdx) {
            lines.removeAt(i)
        }
        lines.addAll(headerIdx, blockLines)
        return lines.joinToString("\n") + "\n"
    }

    private fun findBlockEnd(lines: List<String>, headerIndex: Int): Int {
        var idx = headerIndex + 1
        var lastContent = idx
        while (idx < lines.size) {
            val line = lines[idx]
            val trimmed = line.trim()
            if (trimmed.isEmpty() || trimmed.startsWith("#")) {
                idx++
                continue
            }
            if (!line.startsWith(" ") && !line.startsWith("\t")) {
                break
            }
            idx++
            lastContent = idx
        }
        return lastContent
    }

    private fun isYamlKey(line: String, key: String): Boolean {
        if (!line.startsWith("$key:")) return false
        val rest = line.substring(key.length + 1)
        return rest.isEmpty() || rest.first().isWhitespace() || rest.first() == '#'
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
            if (k != null) {
                out[k.toString()] = deepCopyValue(v)
            }
        }
        return out
    }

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
