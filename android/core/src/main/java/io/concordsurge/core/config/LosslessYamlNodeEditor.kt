package io.concordsurge.core.config

import io.concordsurge.shared.model.NodeEditData
import io.concordsurge.shared.model.NodeReferences
import io.concordsurge.shared.model.ProxyGroupDraft
import io.concordsurge.shared.model.ProxyGroupEditData
import io.concordsurge.shared.model.RuleLine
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
import org.snakeyaml.engine.v2.api.RepresentToNode
import org.snakeyaml.engine.v2.common.FlowStyle
import org.snakeyaml.engine.v2.common.ScalarStyle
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

    /** Lightweight proxy metadata without retaining raw SnakeYAML AST maps. */
    data class YamlProxyMetadata(
        val name: String,
        val type: String,
        val server: String,
        val port: Int,
        val version: Int?,
        val udp: Boolean,
        val memberGroups: List<String>,
    )

    /** Lightweight proxy-group metadata extracted directly from YAML. */
    data class YamlGroupMetadata(
        val name: String,
        val type: String,
        val proxies: List<String>,
        val testUrl: String,
        val hidden: Boolean,
        val icon: String,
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

    /** Why [yaml] cannot be read, or null when it can. */
    fun parseError(yaml: String): String? = try {
        parseRootMapReadOnly(yaml)
        null
    } catch (e: YamlParseException) {
        e.message
    }

    /**
     * Parses [yaml] as a read-only top-level mapping without deep-copying untouched maps or lists.
     * Still validates structure, rejects cyclic anchors / excessive nesting, normalizes non-String
     * keys, and expands YAML 1.1 merge keys (`<<`). Throws [YamlParseException] on invalid input.
     */
    fun parseRootMapReadOnly(yaml: String): Map<String, Any?> = SafeYaml.guarded {
        when (val loaded = SafeYaml.load(yaml)) {
            null -> emptyMap()
            is Map<*, *> -> normalizeMapInPlace(loaded, ArrayList(8))
            else -> throw YamlParseException("配置 YAML 顶层必须是映射")
        }
    }

    /**
     * Throws [YamlParseException] on an unreadable document. Treating one as empty would show a
     * profile without nodes and rules, and write that back on the next edit.
     * Returns a mutable deep copy with YAML 1.1 merge keys expanded.
     */
    fun parseRootMapStrict(yaml: String): LinkedHashMap<String, Any?> = SafeYaml.guarded {
        when (val loaded = SafeYaml.load(yaml)) {
            null -> LinkedHashMap()
            is Map<*, *> -> deepCopyMap(loaded)
            else -> throw YamlParseException("配置 YAML 顶层必须是映射")
        }
    }

    internal fun dumpSection(key: String, value: Any?): String =
        newDumper().dumpToString(linkedMapOf(key to value)).trimEnd()

    internal fun expandMergeIfPresent(map: Map<*, *>): Map<*, *> {
        if (!map.containsKey(MERGE_KEY)) return map
        return deepCopyMap(map)
    }

    @Suppress("UNCHECKED_CAST")
    private fun normalizeMapInPlace(map: Map<*, *>, ancestors: ArrayList<Any>): Map<String, Any?> {
        if (ancestors.size >= MAX_VALIDATION_DEPTH) {
            throw YamlParseException("配置 YAML 无法解析：嵌套过深，或锚点引用了自己")
        }
        for (i in 0 until ancestors.size) {
            if (ancestors[i] === map) {
                throw YamlParseException("配置 YAML 无法解析：嵌套过深，或锚点引用了自己")
            }
        }
        ancestors.add(map)
        try {
            var needsRebuild = false
            for (k in map.keys) {
                if (k !is String || k == MERGE_KEY) {
                    needsRebuild = true
                    break
                }
            }
            if (!needsRebuild && map is MutableMap<*, *>) {
                val iter = (map as MutableMap<Any?, Any?>).entries.iterator()
                while (iter.hasNext()) {
                    val entry = iter.next()
                    val v = entry.value
                    if (v is Map<*, *> || v is List<*>) {
                        val normalized = normalizeValueInPlace(v, ancestors)
                        if (normalized !== v) {
                            entry.setValue(normalized)
                        }
                    }
                }
                return map as Map<String, Any?>
            }
            val out = LinkedHashMap<String, Any?>(map.size)
            for ((k, v) in map) {
                if (k != null && k != MERGE_KEY) {
                    out[k.toString()] = normalizeValueInPlace(v, ancestors)
                }
            }
            val merged = map[MERGE_KEY] ?: return out
            for (source in if (merged is List<*>) merged else listOf(merged)) {
                val fields = source as? Map<*, *> ?: throw YamlParseException("YAML 合并键 << 引用的不是映射，无法展开")
                for ((k, v) in normalizeMapInPlace(fields, ancestors)) out.putIfAbsent(k, v)
            }
            return out
        } finally {
            ancestors.removeAt(ancestors.lastIndex)
        }
    }

    @Suppress("UNCHECKED_CAST")
    private fun normalizeValueInPlace(value: Any?, ancestors: ArrayList<Any>): Any? =
        when (value) {
            null -> null
            is Map<*, *> -> normalizeMapInPlace(value, ancestors)
            is List<*> -> {
                if (ancestors.size >= MAX_VALIDATION_DEPTH) {
                    throw YamlParseException("配置 YAML 无法解析：嵌套过深，或锚点引用了自己")
                }
                for (i in 0 until ancestors.size) {
                    if (ancestors[i] === value) {
                        throw YamlParseException("配置 YAML 无法解析：嵌套过深，或锚点引用了自己")
                    }
                }
                ancestors.add(value)
                try {
                    if (value is MutableList<*>) {
                        val mutable = value as MutableList<Any?>
                        for (i in 0 until mutable.size) {
                            val elem = mutable[i]
                            if (elem is Map<*, *> || elem is List<*>) {
                                val normalized = normalizeValueInPlace(elem, ancestors)
                                if (normalized !== elem) {
                                    mutable[i] = normalized
                                }
                            }
                        }
                        mutable
                    } else {
                        value.mapTo(ArrayList(value.size)) { normalizeValueInPlace(it, ancestors) }
                    }
                } finally {
                    ancestors.removeAt(ancestors.lastIndex)
                }
            }
            else -> value
        }

    fun extractProxyNodes(yaml: String): List<YamlProxySummary> =
        extractProxyNodes(parseRootMapReadOnly(yaml))

    @Suppress("UNCHECKED_CAST")
    fun extractProxyNodes(root: Map<*, *>): List<YamlProxySummary> {
        val proxies = sectionItemsReadOnly(root, "proxies")
        val groups = sectionItemsReadOnly(root, "proxy-groups")
        val membershipByNode = buildMembershipByNode(groups)

        val out = ArrayList<YamlProxySummary>(proxies.size)
        for (rawEntry in proxies) {
            val map = expandMergeIfPresent(rawEntry)
            val name = map["name"]?.toString()?.takeIf { it.isNotBlank() } ?: continue
            val type = map["type"]?.toString().orEmpty()
            val server = map["server"]?.toString().orEmpty()
            val port = parseIntFlexible(map["port"]) ?: 0
            val version = parseIntFlexible(map["version"])
            val udp = parseBoolFlexible(map["udp"]) ?: false
            val rawMap = if (map is LinkedHashMap<*, *> && !map.containsKey(MERGE_KEY)) {
                map as LinkedHashMap<String, Any?>
            } else {
                deepCopyMap(map)
            }
            out.add(
                YamlProxySummary(
                    name = name,
                    type = type,
                    server = server,
                    port = port,
                    version = version,
                    udp = udp,
                    rawMap = rawMap,
                    memberGroups = membershipByNode[name].orEmpty(),
                ),
            )
        }
        return out
    }

    /** Counts named proxy entries from an already-parsed [root] without building [YamlProxySummary] objects. */
    internal fun countProxyNodes(root: Map<*, *>): Int {
        val proxies = sectionItemsReadOnly(root, "proxies")
        var count = 0
        for (rawMap in proxies) {
            val map = expandMergeIfPresent(rawMap)
            if (!map["name"]?.toString().isNullOrBlank()) count++
        }
        return count
    }

    fun extractProxyMetadata(yaml: String): List<YamlProxyMetadata> =
        extractProxyMetadata(parseRootMapReadOnly(yaml))

    fun extractProxyMetadata(root: Map<*, *>): List<YamlProxyMetadata> {
        val proxies = sectionItemsReadOnly(root, "proxies")
        val groups = sectionItemsReadOnly(root, "proxy-groups")
        val membershipByNode = buildMembershipByNode(groups)

        val out = ArrayList<YamlProxyMetadata>(proxies.size)
        for (rawMap in proxies) {
            val map = expandMergeIfPresent(rawMap)
            val name = map["name"]?.toString()?.takeIf { it.isNotBlank() } ?: continue
            val type = map["type"]?.toString().orEmpty()
            val server = map["server"]?.toString().orEmpty()
            val port = parseIntFlexible(map["port"]) ?: 0
            val version = parseIntFlexible(map["version"])
            val udp = parseBoolFlexible(map["udp"]) ?: false
            out.add(
                YamlProxyMetadata(
                    name = name,
                    type = type,
                    server = server,
                    port = port,
                    version = version,
                    udp = udp,
                    memberGroups = membershipByNode[name].orEmpty(),
                ),
            )
        }
        return out
    }

    fun extractSingleProxyMap(yaml: String, nodeName: String): LinkedHashMap<String, Any?>? {
        val root = parseRootMapReadOnly(yaml)
        val proxies = sectionItemsReadOnly(root, "proxies")
        val target = proxies.firstOrNull { expandMergeIfPresent(it)["name"]?.toString() == nodeName }
            ?: return null
        return deepCopyMap(target)
    }

    private fun buildMembershipByNode(groups: List<Map<*, *>>): HashMap<String, MutableList<String>> {
        val membershipByNode = HashMap<String, MutableList<String>>()
        for (rawGroup in groups) {
            val group = expandMergeIfPresent(rawGroup)
            val gName = group["name"]?.toString()?.takeIf { it.isNotBlank() } ?: continue
            val members = group["proxies"] as? List<*> ?: continue
            for (m in members) {
                val memberName = m?.toString() ?: continue
                val list = membershipByNode.getOrPut(memberName) { ArrayList(2) }
                if (gName !in list) list.add(gName)
            }
        }
        return membershipByNode
    }

    fun extractGroupNames(yaml: String): List<String> =
        extractGroupNames(parseRootMapReadOnly(yaml))

    fun extractGroupNames(root: Map<*, *>): List<String> =
        sectionItemsReadOnly(root, "proxy-groups")
            .mapNotNull { expandMergeIfPresent(it)["name"]?.toString()?.takeIf { n -> n.isNotBlank() } }
            .distinct()

    fun extractGroupMetadata(root: Map<*, *>): List<YamlGroupMetadata> =
        sectionItemsReadOnly(root, "proxy-groups").mapNotNull { rawGroup ->
            val group = expandMergeIfPresent(rawGroup)
            val name = group["name"]?.toString()?.takeIf { it.isNotBlank() } ?: return@mapNotNull null
            YamlGroupMetadata(
                name = name,
                type = normalizeGroupType(group["type"]?.toString()),
                proxies = (group["proxies"] as? List<*>)?.mapNotNull { it?.toString()?.takeIf(String::isNotBlank) }.orEmpty(),
                testUrl = group["url"]?.toString().orEmpty(),
                hidden = parseBoolFlexible(group["hidden"]) ?: false,
                icon = group["icon"]?.toString().orEmpty(),
            )
        }

    fun extractProxyProviderNames(yaml: String): List<String> =
        extractProxyProviderNames(parseRootMapReadOnly(yaml))

    fun extractProxyProviderNames(root: Map<*, *>): List<String> =
        (root["proxy-providers"] as? Map<*, *>)
            ?.keys
            ?.mapNotNull { it?.toString()?.takeIf { n -> n.isNotBlank() } }
            ?.distinct()
            .orEmpty()

    fun getProxyGroupEditData(yaml: String, groupName: String?): ProxyGroupEditData =
        getProxyGroupEditData(parseRootMapReadOnly(yaml), groupName)

    fun getProxyGroupEditData(root: Map<*, *>, groupName: String?): ProxyGroupEditData {
        val proxies = sectionItemsReadOnly(root, "proxies")
        val groups = sectionItemsReadOnly(root, "proxy-groups")
        val availableNodes = proxies.mapNotNull { expandMergeIfPresent(it)["name"]?.toString()?.takeIf(String::isNotBlank) }.distinct()
        val allGroups = groups.mapNotNull { expandMergeIfPresent(it)["name"]?.toString()?.takeIf(String::isNotBlank) }.distinct()
        val availableProviders = extractProxyProviderNames(root)
        val cleanName = groupName?.trim().orEmpty()
        val target = if (cleanName.isNotEmpty()) {
            groups.map(::expandMergeIfPresent).firstOrNull { it["name"]?.toString() == cleanName }
        } else {
            null
        }
        val otherGroups = allGroups.filterNot { it == cleanName }

        if (target == null) {
            return ProxyGroupEditData(
                found = false,
                availableNodes = availableNodes,
                availableGroups = otherGroups,
                availableProviders = availableProviders,
            )
        }
        val normalizedType = normalizeGroupType(target["type"]?.toString())
        return ProxyGroupEditData(
            found = true,
            name = cleanName,
            type = normalizedType,
            proxies = mutableStringList(target["proxies"]),
            use = mutableStringList(target["use"]),
            url = target["url"]?.toString().orEmpty(),
            interval = parseIntFlexible(target["interval"]),
            tolerance = parseIntFlexible(target["tolerance"]),
            strategy = target["strategy"]?.toString().orEmpty(),
            hidden = parseBoolFlexible(target["hidden"]) ?: false,
            includeAll = (parseBoolFlexible(target["include-all"]) ?: false) ||
                (parseBoolFlexible(target["include-all-proxies"]) ?: false),
            filter = target["filter"]?.toString().orEmpty(),
            availableNodes = availableNodes,
            availableGroups = otherGroups,
            availableProviders = availableProviders,
        )
    }

    /**
     * Losslessly creates or updates a Clash `proxy-groups:` entry, preserving unknown keys
     * (`icon`, `exclude-filter`, `expected-status`, `lazy`, etc.) and propagating renames across
     * other groups, `dialer-proxy`, and `rules:`.
     */
    fun upsertProxyGroup(
        yaml: String,
        originalName: String?,
        draft: ProxyGroupDraft,
    ): Pair<String, LinkedHashMap<String, Any?>> {
        val root = parseRootMapReadOnly(yaml)
        val proxies = sectionItems(root, "proxies")
        val groups = sectionItems(root, "proxy-groups")

        val newName = draft.name.trim()
        require(newName.isNotEmpty()) { "策略组名称不能为空" }
        require(newName.uppercase() !in BUILTIN_TARGETS) { "策略组名称不能与内置策略「$newName」重名" }

        val existingIndex = if (!originalName.isNullOrBlank()) {
            groups.indexOfFirst { it["name"]?.toString() == originalName }
        } else {
            -1
        }
        val conflictGroupIdx = groups.indexOfFirst { it["name"]?.toString() == newName }
        if (conflictGroupIdx >= 0 && conflictGroupIdx != existingIndex) {
            throw IllegalArgumentException("已存在同名策略组：$newName")
        }
        if (proxies.any { it["name"]?.toString() == newName }) {
            throw IllegalArgumentException("名称「$newName」已被现有节点使用")
        }

        val normalizedType = normalizeGroupType(draft.type)
        val isKnownType = normalizedType in KNOWN_GROUP_TYPES
        val cleanProxies = draft.proxies.map(String::trim).filter { it.isNotEmpty() && it != newName }.distinct()
        val cleanUse = draft.use.map(String::trim).filter(String::isNotEmpty).distinct()

        val baseMap = if (existingIndex >= 0) deepCopyMap(groups[existingIndex]) else LinkedHashMap()
        val keepsImplicitMembers = draft.includeAll || cleanUse.isNotEmpty() ||
            (parseBoolFlexible(baseMap["include-all-providers"]) == true) ||
            (parseBoolFlexible(baseMap["include-all-proxies"]) == true)
        require(cleanProxies.isNotEmpty() || keepsImplicitMembers) {
            "请至少选择一个成员节点/策略、代理订阅集，或开启「引入全部节点」"
        }

        baseMap["name"] = newName
        baseMap["type"] = normalizedType
        if (cleanProxies.isNotEmpty()) {
            baseMap["proxies"] = cleanProxies.toMutableList()
        } else {
            baseMap.remove("proxies")
        }
        if (cleanUse.isNotEmpty()) {
            baseMap["use"] = cleanUse.toMutableList()
        } else {
            baseMap.remove("use")
        }

        if (isKnownType) {
            val supportsHealthCheck = normalizedType in HEALTH_CHECK_GROUP_TYPES
            if (supportsHealthCheck) {
                val cleanUrl = draft.url.trim().ifBlank { DEFAULT_TEST_URL }
                baseMap["url"] = cleanUrl
                baseMap["interval"] = (draft.interval ?: 300).coerceIn(10, 86400)
            } else {
                baseMap.remove("url")
                baseMap.remove("interval")
            }

            if (normalizedType == "url-test") {
                val tol = draft.tolerance
                if (tol != null && tol >= 0) baseMap["tolerance"] = tol else baseMap.remove("tolerance")
            } else if (normalizedType != "smart") {
                // Keep existing unexposed smart fields (e.g. tolerance, policy-priority, icon, lazy) intact.
                baseMap.remove("tolerance")
            }

            if (normalizedType == "load-balance") {
                val strat = draft.strategy.trim().ifBlank { "consistent-hashing" }
                baseMap["strategy"] = strat
            } else if (normalizedType != "smart") {
                baseMap.remove("strategy")
            }
        }

        if (draft.hidden) baseMap["hidden"] = true else baseMap.remove("hidden")
        if (draft.includeAll) {
            if (parseBoolFlexible(baseMap["include-all-proxies"]) != true) {
                baseMap["include-all"] = true
            }
        } else {
            baseMap.remove("include-all")
            if (isKnownType) {
                baseMap.remove("include-all-proxies")
            }
        }
        val cleanFilter = draft.filter.trim()
        if (cleanFilter.isNotEmpty()) baseMap["filter"] = cleanFilter else baseMap.remove("filter")

        if (existingIndex >= 0) {
            groups[existingIndex] = baseMap
        } else {
            val globalIdx = groups.indexOfFirst { it["name"]?.toString().equals("GLOBAL", ignoreCase = true) }
            if (globalIdx >= 0) groups.add(globalIdx, baseMap) else groups.add(baseMap)
        }

        val oldName = originalName?.takeIf { existingIndex >= 0 }
        if (oldName != null && oldName != newName) {
            for (g in groups) {
                val raw = g["proxies"] as? List<*> ?: continue
                if (raw.none { it?.toString() == oldName }) continue
                g["proxies"] = raw.mapNotNull { it?.toString() }
                    .map { if (it == oldName) newName else it }
                    .distinct()
                    .toMutableList()
            }
        }

        return writeNodeEdit(yaml, root, proxies, groups, renamed(oldName, newName)) to baseMap
    }

    /** Removes a policy group and cleans up any references in other groups or rules. */
    fun deleteProxyGroup(yaml: String, groupName: String): String {
        val root = parseRootMapReadOnly(yaml)
        val proxies = sectionItems(root, "proxies")
        val groups = sectionItems(root, "proxy-groups")

        val removed = groups.removeAll { it["name"]?.toString() == groupName }
        require(removed) { "未找到策略组：$groupName" }

        for (group in groups) {
            val rawMembers = group["proxies"] as? List<*> ?: continue
            if (rawMembers.none { it?.toString() == groupName }) continue
            val members = rawMembers.mapNotNull { it?.toString() }.filterNot { it == groupName }.toMutableList()
            if (members.isEmpty() && !hasOtherMembers(group)) members.add("DIRECT")
            group["proxies"] = members
        }
        val fallback = groups.firstOrNull {
            it["type"]?.toString().equals("select", ignoreCase = true) &&
                !it["name"]?.toString().equals("GLOBAL", ignoreCase = true)
        }?.get("name")?.toString() ?: "DIRECT"
        return writeNodeEdit(yaml, root, proxies, groups, Rename(groupName, dialer = null, target = fallback))
    }

    private val KNOWN_GROUP_TYPES = setOf("select", "url-test", "fallback", "load-balance", "relay", "smart")
    private val HEALTH_CHECK_GROUP_TYPES = setOf("url-test", "fallback", "load-balance", "smart")
    private val OTHER_REFERENCE_SECTIONS = listOf("proxy-providers", "rule-providers", "listeners", "tunnels", "ntp")
    private val IMPLICIT_MEMBER_KEYS = listOf("include-all", "include-all-proxies", "include-all-providers")

    private fun normalizeGroupType(raw: String?): String = when (raw.orEmpty().trim().lowercase().replace("_", "-")) {
        "select", "selector", "" -> "select"
        "url-test", "urltest" -> "url-test"
        "fallback" -> "fallback"
        "load-balance", "loadbalance" -> "load-balance"
        "relay" -> "relay"
        "smart" -> "smart"
        else -> raw.orEmpty().trim()
    }

    private val BUILTIN_TARGETS = setOf("DIRECT", "REJECT", "REJECT-DROP", "PASS", "COMPATIBLE")
    private const val DEFAULT_TEST_URL = "https://www.gstatic.com/generate_204"

    fun getNodeEditData(yaml: String, nodeName: String): NodeEditData =
        getNodeEditData(parseRootMapReadOnly(yaml), nodeName)

    fun getNodeEditData(root: Map<*, *>, nodeName: String): NodeEditData {
        val groups = sectionItemsReadOnly(root, "proxy-groups")
        val allGroups = groups.mapNotNull { expandMergeIfPresent(it)["name"]?.toString()?.takeIf(String::isNotBlank) }.distinct()
        val proxies = sectionItemsReadOnly(root, "proxies")
        val allNodes = proxies
            .mapNotNull { expandMergeIfPresent(it)["name"]?.toString()?.takeIf(String::isNotBlank) }
            .distinct()
            .filterNot { it == nodeName }
        val targetRaw = proxies.firstOrNull { expandMergeIfPresent(it)["name"]?.toString() == nodeName }
            ?: return NodeEditData(found = false, availableGroups = allGroups, availableNodes = allNodes)
        val targetMap = deepCopyMap(targetRaw)
        val membership = buildMembershipByNode(groups)[nodeName].orEmpty()
        return NodeEditData(
            found = true,
            name = nodeName,
            rawYaml = dumpSingleNodeYaml(targetMap),
            jsonObject = toJsonElement(targetMap).toString(),
            memberGroups = membership,
            availableGroups = allGroups,
            availableNodes = allNodes,
        )
    }

    fun parseSingleNodeYaml(nodeYaml: String): LinkedHashMap<String, Any?> {
        val loaded = SafeYaml.load(nodeYaml)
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

    /** Applies form edits to the text of one node; an empty text starts a new node. */
    fun patchNodeYaml(nodeYaml: String, patch: JsonObject, removedKeys: Set<String>): String {
        val node = singleNodeOf(nodeYaml)
        @Suppress("UNCHECKED_CAST")
        applyPatch(node, fromJsonElement(patch) as? Map<String, Any?> ?: emptyMap(), removedKeys)
        return dumpSingleNodeYaml(node)
    }

    /** Reads a half-finished node too: name and type are only required when it is saved. */
    fun nodeYamlToJson(nodeYaml: String): JsonObject = toJsonElement(singleNodeOf(nodeYaml)) as JsonObject

    private fun singleNodeOf(nodeYaml: String): LinkedHashMap<String, Any?> {
        if (nodeYaml.isBlank()) return LinkedHashMap()
        return when (val loaded = SafeYaml.load(nodeYaml)) {
            null -> LinkedHashMap()
            is Map<*, *> -> deepCopyMap(loaded)
            // Nodes are often pasted together with their list dash.
            is List<*> -> deepCopyMap(loaded.singleOrNull() as? Map<*, *>)
            else -> throw IllegalArgumentException("节点必须是键值映射")
        }
    }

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
        val root = parseRootMapReadOnly(yaml)
        val proxies = sectionItems(root, "proxies")
        val groups = sectionItems(root, "proxy-groups")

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
        applyPatch(baseMap, patchMap, removedKeys)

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

        val oldName = originalName?.takeIf { existingIndex >= 0 }
        syncGroupsForUpsert(groups, oldName, newName, targetGroups)
        return writeNodeEdit(yaml, root, proxies, groups, renamed(oldName, newName)) to baseMap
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

        val root = parseRootMapReadOnly(yaml)
        val proxies = sectionItems(root, "proxies")
        val groups = sectionItems(root, "proxy-groups")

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

        val oldName = originalName?.takeIf { existingIndex >= 0 }
        syncGroupsForUpsert(groups, oldName, newName, targetGroups)
        return writeNodeEdit(yaml, root, proxies, groups, renamed(oldName, newName)) to parsedNode
    }

    fun appendDecodedProxies(
        yaml: String,
        decodedMaps: List<LinkedHashMap<String, Any?>>,
        targetGroups: List<String>,
    ): Pair<String, List<String>> {
        val root = parseRootMapReadOnly(yaml)
        val proxies = sectionItems(root, "proxies")
        val groups = sectionItems(root, "proxy-groups")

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

        return writeNodeEdit(yaml, root, proxies, groups) to addedNames
    }

    fun duplicateNode(yaml: String, nodeName: String): Pair<String, String> {
        val root = parseRootMapReadOnly(yaml)
        val proxies = sectionItems(root, "proxies")
        val groups = sectionItems(root, "proxy-groups")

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

        return writeNodeEdit(yaml, root, proxies, groups) to copyName
    }

    /**
     * Removes the node and every reference to it. Rules that named it go to the first group it was
     * a member of; nodes that dialed through it dial directly from then on. [findReferences] tells
     * beforehand what that affects.
     */
    fun deleteNode(yaml: String, nodeName: String): String {
        val root = parseRootMapReadOnly(yaml)
        val proxies = sectionItems(root, "proxies")
        val groups = sectionItems(root, "proxy-groups")
        val fallback = ruleFallback(groups, nodeName)

        val removed = proxies.removeAll { it["name"]?.toString() == nodeName }
        require(removed) { "未找到节点：$nodeName" }

        // Automatically remove dangling references from every proxy-group.
        for (group in groups) {
            val rawMembers = group["proxies"] as? List<*> ?: continue
            if (rawMembers.none { it?.toString() == nodeName }) continue
            val members = rawMembers.mapNotNull { it?.toString() }.filterNot { it == nodeName }.toMutableList()
            if (members.isEmpty()) {
                // Keep group valid for config.apply if it has no `use:` providers.
                if (!hasOtherMembers(group)) members.add("DIRECT")
            }
            group["proxies"] = members
        }
        return writeNodeEdit(yaml, root, proxies, groups, Rename(nodeName, dialer = null, target = fallback))
    }

    fun findReferences(yaml: String, nodeName: String): NodeReferences =
        findReferences(parseRootMapReadOnly(yaml), nodeName)

    fun findReferences(root: Map<*, *>, nodeName: String): NodeReferences {
        val proxies = sectionItemsReadOnly(root, "proxies").map(::expandMergeIfPresent)
        val groups = sectionItemsReadOnly(root, "proxy-groups").map(::expandMergeIfPresent)
        val subRuleMap = subRules(root)
        val subRuleNames = subRuleMap.keys
        val rules = YamlRuleEditor.rulesOf(root) + subRuleMap.values.flatten()
        return NodeReferences(
            groups = groups.filter { containsMember(it["proxies"], nodeName) }.map { it["name"].toString() },
            rules = rules.filter { retarget(it, nodeName, null, subRuleNames) != it },
            dialers = proxies.filter { it["dialer-proxy"]?.toString() == nodeName }.map { it["name"].toString() },
            others = otherReferences(root, nodeName),
            ruleFallback = ruleFallback(groups, nodeName),
        )
    }

    private fun containsMember(raw: Any?, target: String): Boolean {
        val list = raw as? List<*> ?: return false
        for (item in list) {
            if (item?.toString() == target) return true
        }
        return false
    }

    /** Places outside nodes, groups and rules that name an outbound. They are reported, not edited. */
    private fun otherReferences(root: Map<*, *>, nodeName: String): List<String> {
        val found = mutableListOf<String>()
        fun walk(value: Any?, path: String) {
            when (value) {
                is Map<*, *> -> for ((key, child) in value) {
                    val here = "$path.$key"
                    if (key in OUTBOUND_KEYS && child?.toString() == nodeName) found += here else walk(child, here)
                }
                is List<*> -> value.forEachIndexed { i, child -> walk(child, "$path[$i]") }
            }
        }
        for (key in OTHER_REFERENCE_SECTIONS) walk(root[key], key)
        return found
    }

    private val OUTBOUND_KEYS = setOf("proxy", "dialer-proxy")

    private fun ruleFallback(groups: List<Map<*, *>>, nodeName: String): String =
        (
            groups.firstOrNull { containsMember(it["proxies"], nodeName) }
                ?: groups.firstOrNull { it["type"]?.toString().equals("select", ignoreCase = true) }
            )?.get("name")?.toString() ?: "DIRECT"

    /** References to [from] become [dialer] in `dialer-proxy` (null removes it), [target] in rules. */
    private class Rename(val from: String, val dialer: String?, val target: String)

    private fun renamed(oldName: String?, newName: String): Rename? =
        if (oldName == null || oldName == newName) null else Rename(oldName, newName, newName)

    /** [rule] aimed at [to] when it names the node [from]; null marks a hit without a new name. */
    private fun retarget(rule: String, from: String, to: String?, subRuleNames: Set<String>): String {
        if (!rule.contains(from)) return rule
        val line = RuleLine.parse(rule)
        if (line.target != from) return rule
        // The target of a SUB-RULE is a list of rules first, and an outbound only without one.
        if (line.type == "SUB-RULE" && from in subRuleNames) return rule
        return line.withTarget(to ?: "\u0000")
    }

    private fun subRules(root: Map<*, *>): Map<String, List<String>> =
        (root["sub-rules"] as? Map<*, *>).orEmpty().entries.associate { (name, rules) ->
            name.toString() to (rules as? List<*>).orEmpty().map { it.toString() }
        }

    /**
     * Wraps proxies converted from a Base64/URI subscription into a full ready-to-run Clash YAML
     * template with `PROXY` (`select`) and `Auto` (`smart`) groups populated.
     */
    fun buildProfileFromConvertedProxies(
        convertedProxies: List<LinkedHashMap<String, Any?>>,
        templateYaml: String = ProfileStore.blankProfileYaml(),
    ): String {
        val root = parseRootMapReadOnly(templateYaml)
        val groups = sectionItems(root, "proxy-groups")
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
            } else if (
                gType.equals("smart", ignoreCase = true) ||
                gType.equals("url-test", ignoreCase = true) ||
                gType.equals("fallback", ignoreCase = true)
            ) {
                val updated = proxyNames.ifEmpty { listOf("DIRECT") }
                group["proxies"] = updated
            }
        }
        return writeNodeEdit(templateYaml, root, deduped, groups)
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
            IMPLICIT_MEMBER_KEYS.any { parseBoolFlexible(group[it]) == true }

    private fun applyPatch(
        node: LinkedHashMap<String, Any?>,
        patch: Map<String, Any?>,
        removedKeys: Set<String>,
    ) {
        val newType = patch["type"]?.toString()
        val oldType = node["type"]?.toString()
        if (newType != null && !oldType.isNullOrBlank() && !newType.equals(oldType, ignoreCase = true)) {
            NodeProtocols.switchType(node, newType)
        }
        mergePatchInPlace(node, patch, removedKeys)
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

    /** Writes back the sections that really changed; the others keep their comments and anchors. */
    private fun writeNodeEdit(
        originalYaml: String,
        root: Map<String, Any?>,
        proxies: List<LinkedHashMap<String, Any?>>,
        groups: List<LinkedHashMap<String, Any?>>,
        rename: Rename? = null,
    ): String {
        val changed = mutableSetOf<String>()
        var yaml = originalYaml
        fun replace(key: String, lines: List<String>) {
            yaml = YamlBlocks.replaceTopLevel(yaml, key, lines)
            changed += key
        }

        if (rename != null) {
            for (proxy in proxies) {
                if (proxy["dialer-proxy"]?.toString() != rename.from) continue
                if (rename.dialer == null) proxy.remove("dialer-proxy") else proxy["dialer-proxy"] = rename.dialer
            }
            val subRules = subRules(root)
            val rules = YamlRuleEditor.rulesOf(root)
            val newRules = rules.map { retarget(it, rename.from, rename.target, subRules.keys) }
            if (newRules != rules) replace("rules", YamlRuleEditor.ruleBlock(newRules))
            val newSubRules = subRules.mapValues { (_, list) ->
                list.map { retarget(it, rename.from, rename.target, subRules.keys) }
            }
            if (newSubRules != subRules) replace("sub-rules", dumpSection("sub-rules", newSubRules).split("\n"))
        }
        if (proxies != sectionItemsReadOnly(root, "proxies") || "proxies" !in root) {
            replace("proxies", dumpTopLevelSection("proxies", proxies).split("\n"))
        }
        if (groups != sectionItemsReadOnly(root, "proxy-groups") || "proxy-groups" !in root) {
            replace("proxy-groups", dumpTopLevelSection("proxy-groups", groups).split("\n"))
        }
        if (changed.isEmpty()) return originalYaml
        return YamlEditGuard.verifyWithParsedBefore(root, yaml, changed).yaml
    }

    private fun dumpTopLevelSection(key: String, list: List<LinkedHashMap<String, Any?>>): String {
        if (list.isEmpty()) return "$key: []"
        return dumpSection(key, list)
    }

    /** Copies of the items of a list section. An item of another kind must not vanish on the way back. */
    private fun sectionItems(root: Map<*, *>, key: String): MutableList<LinkedHashMap<String, Any?>> {
        val list = when (val raw = root[key]) {
            null -> return mutableListOf()
            is List<*> -> raw
            else -> throw YamlParseException("配置中的 $key 必须是列表")
        }
        return list.mapIndexedTo(ArrayList(list.size)) { i, item ->
            deepCopyMap(item as? Map<*, *> ?: throw YamlParseException("$key 的第 ${i + 1} 项不是键值映射"))
        }
    }

    /** Read-only view of list section items without deep-copying every element. */
    private fun sectionItemsReadOnly(root: Map<*, *>, key: String): List<Map<*, *>> {
        val list = when (val raw = root[key]) {
            null -> return emptyList()
            is List<*> -> raw
            else -> throw YamlParseException("配置中的 $key 必须是列表")
        }
        val out = ArrayList<Map<*, *>>(list.size)
        for (i in list.indices) {
            val item = list[i] as? Map<*, *>
                ?: throw YamlParseException("$key 的第 ${i + 1} 项不是键值映射")
            out.add(item)
        }
        return out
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
        val merged = map[MERGE_KEY] ?: return out
        for (source in if (merged is List<*>) merged else listOf(merged)) {
            val fields = source as? Map<*, *> ?: throw YamlParseException("YAML 合并键 << 引用的不是映射，无法展开")
            for ((k, v) in deepCopyMap(fields)) out.putIfAbsent(k, v)
        }
        return out
    }

    private const val MERGE_KEY = "<<"
    private const val MAX_VALIDATION_DEPTH = 128

    private fun deepCopyValue(value: Any?): Any? =
        when (value) {
            null -> null
            is Map<*, *> -> deepCopyMap(value)
            is List<*> -> value.mapTo(ArrayList(value.size), ::deepCopyValue)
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
