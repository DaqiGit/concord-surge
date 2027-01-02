package io.concordsurge.core.config

import io.concordsurge.core.config.YamlBlocks.findBlockEnd
import io.concordsurge.core.config.YamlBlocks.findTopLevelKey
import io.concordsurge.core.config.YamlBlocks.isBlankOrComment
import io.concordsurge.core.config.YamlBlocks.leadingSpaces
import io.concordsurge.core.config.YamlBlocks.normalizeLines
import io.concordsurge.core.config.YamlBlocks.valueAfterColon
import io.concordsurge.core.config.YamlBlocks.isKey as isYamlKey
import io.concordsurge.shared.model.DnsMode
import io.concordsurge.shared.model.MitmConfigState
import io.concordsurge.shared.model.MitmModuleItem

/**
 * Surgical line-based YAML editors that preserve comments, key ordering, and unknown
 * node/rule fields when mutating `rules:` or `mitm:` in Clash YAML profiles.
 */
object YamlConfigEditor {

    private val MIXED_PORT_KEYS = setOf("mixed-port")
    private val RULES_KEYS = setOf("rules")

    /** Sets the top-level `mixed-port`. */
    fun setMixedPort(yaml: String, port: Int): String {
        require(port in 1..65535) { "端口必须在 1 到 65535 之间" }
        val before = LosslessYamlNodeEditor.parseRootMapReadOnly(yaml)
        val updated = YamlBlocks.replaceTopLevel(yaml, "mixed-port", listOf("mixed-port: $port"))
        return YamlEditGuard.verifyWithParsedBefore(before, updated, MIXED_PORT_KEYS).yaml
    }

    /** Sets `dns.enhanced-mode`, adding a working `dns` section when the profile has none. */
    fun setDnsMode(yaml: String, mode: DnsMode): String = editSection(yaml, "dns") {
        YamlSections.setScalar(
            yaml = yaml,
            section = "dns",
            key = "enhanced-mode",
            value = mode.wireValue,
            whenAbsent = listOf(
                "dns:",
                "  enable: true",
                "  enhanced-mode: ${mode.wireValue}",
                "  fake-ip-range: 198.18.0.1/16",
                "  nameserver:",
                "    - 223.5.5.5",
                "    - 119.29.29.29",
            ),
        )
    }

    /** Refuses an unreadable profile, and an edit that would touch more than [section]. */
    private fun editSection(yaml: String, section: String, edit: (Map<String, Any?>) -> String): String {
        val before = LosslessYamlNodeEditor.parseRootMapReadOnly(yaml)
        return YamlEditGuard.verifyWithParsedBefore(before, edit(before), setOf(section)).yaml
    }

    /**
     * Prepends [ruleLine] (e.g. `DOMAIN,example.com,DIRECT`) to the top of the top-level
     * `rules:` list. Deduplicates if the exact rule is already first.
     */
    fun prependRuleToYaml(yaml: String, ruleLine: String): String {
        val cleanRule = ruleLine.trim().removePrefix("-").trim()
        require(cleanRule.isNotEmpty()) { "Rule line must not be blank" }
        val beforeRoot = LosslessYamlNodeEditor.parseRootMapReadOnly(yaml)
        val before = YamlRuleEditor.rulesOf(beforeRoot)
        val candidate = insertFirstRule(yaml, cleanRule, before)
        if (candidate == yaml) return yaml
        val verified = YamlEditGuard.verifyWithParsedBefore(beforeRoot, candidate, RULES_KEYS)
        val after = YamlRuleEditor.rulesOf(verified.afterRoot)
        check(after == before || after == listOf(cleanRule) + before) { "规则写入后与预期不一致，已取消保存" }
        return verified.yaml
    }

    private fun insertFirstRule(yaml: String, cleanRule: String, existing: List<String>): String {
        val lines = normalizeLines(yaml)
        val rulesHeaderIndex = findTopLevelKey(lines, "rules")
        val formattedItem = "- ${YamlRuleEditor.formatRuleScalar(cleanRule)}"

        if (rulesHeaderIndex == -1) {
            if (lines.isNotEmpty() && lines.last().isNotBlank()) {
                lines.add("")
            }
            lines.add("rules:")
            lines.add("  $formattedItem")
            return lines.joinToString("\n") + "\n"
        }

        val headerLine = lines[rulesHeaderIndex]
        val inlineValue = valueAfterColon(headerLine)
        if (inlineValue == "[]" || inlineValue == "null" || inlineValue == "~") {
            lines[rulesHeaderIndex] = "rules:"
            lines.add(rulesHeaderIndex + 1, "  $formattedItem")
            return lines.joinToString("\n") + "\n"
        }
        if (inlineValue.startsWith("[")) {
            // Rules contain commas themselves, so a flow list can only be split by a real parser.
            if (existing.firstOrNull().equals(cleanRule, ignoreCase = true)) return yaml
            return YamlBlocks.replaceTopLevel(yaml, "rules", YamlRuleEditor.ruleBlock(listOf(cleanRule) + existing))
        }

        val blockEnd = findBlockEnd(lines, rulesHeaderIndex, parentIndent = 0)
        var firstItemIndex = -1
        var itemIndent = 2
        for (i in (rulesHeaderIndex + 1) until blockEnd) {
            val line = lines[i]
            if (isBlankOrComment(line)) continue
            val trimmed = line.trimStart()
            if (trimmed.startsWith("-")) {
                firstItemIndex = i
                itemIndent = leadingSpaces(line)
                break
            }
        }

        if (firstItemIndex != -1) {
            val existingFirst = unquoteScalar(YamlBlocks.stripComment(lines[firstItemIndex].trimStart().removePrefix("-")))
            if (existingFirst.equals(cleanRule, ignoreCase = true)) {
                return yaml
            }
            lines.add(firstItemIndex, " ".repeat(itemIndent) + formattedItem)
        } else {
            lines.add(rulesHeaderIndex + 1, "  $formattedItem")
        }
        return lines.joinToString("\n") + "\n"
    }

    /**
     * Reads `enable`, `decrypt-tls`, `ca-fingerprint`, and `hostname` from the top-level
     * `mitm:` section of [yaml].
     */
    fun readMitmConfigFromYaml(yaml: String): MitmConfigState {
        val lines = normalizeLines(yaml)
        val mitmIndex = findTopLevelKey(lines, "mitm")
        if (mitmIndex == -1) return MitmConfigState()
        if (valueAfterColon(lines[mitmIndex]).startsWith("{")) {
            return readMitmConfigFromYaml(YamlSections.expandFlowMapping(yaml, "mitm"))
        }

        val mitmEnd = findBlockEnd(lines, mitmIndex, parentIndent = 0)
        var enable = false
        var decryptTls = false
        var h2 = false
        var caFingerprint = ""
        val hostnames = mutableListOf<String>()

        var i = mitmIndex + 1
        while (i < mitmEnd) {
            val line = lines[i]
            if (isBlankOrComment(line)) {
                i++
                continue
            }
            val indent = leadingSpaces(line)
            val trimmed = line.trimStart()
            when {
                isYamlKey(trimmed, "enable") -> {
                    enable = valueAfterColon(trimmed).equals("true", ignoreCase = true)
                    i++
                }

                isYamlKey(trimmed, "decrypt-tls") -> {
                    decryptTls = valueAfterColon(trimmed).equals("true", ignoreCase = true)
                    i++
                }

                // --- Package C ---
                isYamlKey(trimmed, "h2") -> {
                    h2 = valueAfterColon(trimmed).equals("true", ignoreCase = true)
                    i++
                }

                isYamlKey(trimmed, "ca-fingerprint") -> {
                    caFingerprint = unquoteScalar(valueAfterColon(trimmed))
                    i++
                }

                isYamlKey(trimmed, "hostname") -> {
                    val inline = valueAfterColon(trimmed)
                    if (inline.startsWith("[") && inline.endsWith("]")) {
                        val inner = inline.substring(1, inline.length - 1).trim()
                        if (inner.isNotEmpty()) {
                            inner.split(",").map { unquoteScalar(it.trim()) }
                                .filter { it.isNotEmpty() }
                                .forEach(hostnames::add)
                        }
                        i++
                    } else {
                        val listEnd = findBlockEnd(lines, i, parentIndent = indent)
                        for (j in (i + 1) until listEnd) {
                            val itemLine = lines[j]
                            if (isBlankOrComment(itemLine)) continue
                            val itemTrimmed = itemLine.trimStart()
                            if (itemTrimmed.startsWith("-")) {
                                val value = unquoteScalar(YamlBlocks.stripComment(itemTrimmed.removePrefix("-")))
                                if (value.isNotEmpty()) hostnames.add(value)
                            }
                        }
                        i = listEnd
                    }
                }

                else -> {
                    // Skip nested block safely so we don't confuse child keys (e.g. inside modules/limits)
                    val childEnd = findBlockEnd(lines, i, parentIndent = indent)
                    i = maxOf(i + 1, childEnd)
                }
            }
        }

        return MitmConfigState(
            enable = enable,
            decryptTls = decryptTls,
            caFingerprint = caFingerprint,
            hostnames = hostnames,
            h2 = h2,
        )
    }

    /**
     * Locally updates `enable`, `decrypt-tls`, `ca-fingerprint`, and `hostname` inside
     * top-level `mitm:`, preserving `limits:`, rewrite rules, scripts, modules, comments,
     * and all other sections of the YAML file.
     */
    fun updateMitmConfigInYaml(
        yaml: String,
        enable: Boolean,
        decryptTls: Boolean,
        caFingerprint: String,
        hostnames: List<String>,
    ): String = editSection(yaml, "mitm") { writeMitmConfig(yaml, enable, decryptTls, caFingerprint, hostnames) }

    private fun writeMitmConfig(
        yaml: String,
        enable: Boolean,
        decryptTls: Boolean,
        caFingerprint: String,
        hostnames: List<String>,
    ): String {
        val cleanHosts = hostnames.map { it.trim() }.filter { it.isNotEmpty() }.distinct()
        val cleanFp = caFingerprint.trim()
        val lines = normalizeLines(yaml)
        val mitmIndex = findTopLevelKey(lines, "mitm")

        if (mitmIndex == -1) {
            if (lines.isNotEmpty() && lines.last().isNotBlank()) {
                lines.add("")
            }
            lines.add("mitm:")
            lines.add("  enable: $enable")
            lines.add("  decrypt-tls: $decryptTls")
            if (cleanFp.isNotEmpty()) {
                lines.add("  ca-fingerprint: ${quoteYaml(cleanFp)}")
            }
            appendHostnameBlock(lines, indent = 2, hostnames = cleanHosts)
            return lines.joinToString("\n") + "\n"
        }

        val headerValue = valueAfterColon(lines[mitmIndex])
        if (headerValue.startsWith("{")) {
            return writeMitmConfig(
                yaml = YamlSections.expandFlowMapping(yaml, "mitm"),
                enable = enable,
                decryptTls = decryptTls,
                caFingerprint = caFingerprint,
                hostnames = hostnames,
            )
        }
        if (headerValue == "null" || headerValue == "~") {
            lines[mitmIndex] = "mitm:"
        }

        var mitmEnd = findBlockEnd(lines, mitmIndex, parentIndent = 0)
        var childIndent = 2
        for (i in (mitmIndex + 1) until mitmEnd) {
            val line = lines[i]
            if (isBlankOrComment(line)) continue
            val indent = leadingSpaces(line)
            if (indent > 0) {
                childIndent = indent
                break
            }
        }
        val pad = " ".repeat(childIndent)

        // Helper to replace or insert a single scalar key at childIndent inside mitm:.
        fun upsertScalar(key: String, formattedValue: String?) {
            mitmEnd = findBlockEnd(lines, mitmIndex, parentIndent = 0)
            var foundIdx = -1
            for (i in (mitmIndex + 1) until mitmEnd) {
                val line = lines[i]
                if (isBlankOrComment(line)) continue
                if (leadingSpaces(line) == childIndent && isYamlKey(line.trimStart(), key)) {
                    foundIdx = i
                    break
                }
            }
            if (formattedValue == null) {
                if (foundIdx != -1) {
                    lines.removeAt(foundIdx)
                }
                return
            }
            val newLine = "$pad$key: $formattedValue"
            if (foundIdx != -1) {
                lines[foundIdx] = newLine
            } else {
                lines.add(mitmIndex + 1, newLine)
            }
        }

        // Helper to replace or insert `hostname:` list block inside mitm:.
        fun upsertHostnames() {
            mitmEnd = findBlockEnd(lines, mitmIndex, parentIndent = 0)
            var foundIdx = -1
            for (i in (mitmIndex + 1) until mitmEnd) {
                val line = lines[i]
                if (isBlankOrComment(line)) continue
                if (leadingSpaces(line) == childIndent && isYamlKey(line.trimStart(), "hostname")) {
                    foundIdx = i
                    break
                }
            }
            val block = mutableListOf<String>()
            appendHostnameBlock(block, indent = childIndent, hostnames = cleanHosts)
            if (foundIdx != -1) {
                val hostBlockEnd = findBlockEnd(lines, foundIdx, parentIndent = childIndent)
                for (r in (hostBlockEnd - 1) downTo foundIdx) {
                    lines.removeAt(r)
                }
                lines.addAll(foundIdx, block)
            } else {
                val insertAt = findBlockEnd(lines, mitmIndex, parentIndent = 0)
                lines.addAll(insertAt, block)
            }
        }

        // Insert in reverse order when missing so final order is enable, decrypt-tls, ca-fingerprint.
        upsertScalar("ca-fingerprint", cleanFp.takeIf { it.isNotEmpty() }?.let(::quoteYaml))
        upsertScalar("decrypt-tls", decryptTls.toString())
        upsertScalar("enable", enable.toString())
        upsertHostnames()

        return lines.joinToString("\n") + "\n"
    }

    /**
     * Reads `enable`, `decrypt-tls`, `ca-fingerprint`, and `hostname` from a pre-parsed YAML root.
     */
    fun readMitmConfigFromRoot(root: Map<*, *>): MitmConfigState {
        val rawMitm = root["mitm"] as? Map<*, *> ?: return MitmConfigState()
        val mitm = LosslessYamlNodeEditor.expandMergeIfPresent(rawMitm)
        val enable = parseBoolScalar(mitm["enable"])
        val decryptTls = parseBoolScalar(mitm["decrypt-tls"])
        val h2 = parseBoolScalar(mitm["h2"])
        val caFingerprint = mitm["ca-fingerprint"]?.toString()?.trim().orEmpty()
        val hostnames = (mitm["hostname"] as? List<*>)
            ?.mapNotNull { it?.toString()?.trim()?.takeIf(String::isNotEmpty) }
            .orEmpty()
        return MitmConfigState(
            enable = enable,
            decryptTls = decryptTls,
            caFingerprint = caFingerprint,
            hostnames = hostnames,
            h2 = h2,
        )
    }

    private fun parseBoolScalar(raw: Any?): Boolean = when (raw) {
        is Boolean -> raw
        else -> raw?.toString()?.trim().equals("true", ignoreCase = true)
    }

    /**
     * Reads `mitm.modules` from [yaml] via [SafeYaml]. Returns an empty list if absent.
     * Throws [YamlParseException] if the document is not valid YAML.
     */
    fun parseMitmModules(yaml: String): List<MitmModuleItem> =
        parseMitmModules(LosslessYamlNodeEditor.parseRootMapReadOnly(yaml))

    fun parseMitmModules(root: Map<*, *>): List<MitmModuleItem> {
        val rawMitm = root["mitm"] as? Map<*, *> ?: return emptyList()
        val mitm = LosslessYamlNodeEditor.expandMergeIfPresent(rawMitm)
        val rawModules = mitm["modules"] as? List<*> ?: return emptyList()
        return rawModules.mapNotNull { entry ->
            val rawMap = entry as? Map<*, *> ?: return@mapNotNull null
            val map = LosslessYamlNodeEditor.expandMergeIfPresent(rawMap)
            val name = map["name"]?.toString()?.trim().orEmpty()
            if (name.isEmpty()) return@mapNotNull null
            val path = map["path"]?.toString()?.trim().orEmpty()
            val text = map["text"]?.toString()
            val enabled = (map["enabled"] as? Boolean) ?: (map["enabled"]?.toString()?.lowercase() != "false")
            val args = (map["arguments"] as? Map<*, *>)
                ?.entries
                ?.associate { (k, v) -> k.toString() to (v?.toString() ?: "") }
                ?: emptyMap()
            MitmModuleItem(
                name = name,
                path = path,
                enabled = enabled,
                arguments = args,
                hasInlineText = !text.isNullOrBlank(),
            )
        }
    }

    /**
     * Reads inline `text:` payloads from `mitm.modules` keyed by module name, so header metadata
     * (`#!name`, `#!desc`, `#!icon`, etc.) can also be parsed for inline modules.
     */
    fun parseMitmModuleInlineTexts(yaml: String): Map<String, String> =
        parseMitmModuleInlineTexts(LosslessYamlNodeEditor.parseRootMapReadOnly(yaml))

    fun parseMitmModuleInlineTexts(root: Map<*, *>): Map<String, String> {
        val rawMitm = root["mitm"] as? Map<*, *> ?: return emptyMap()
        val mitm = LosslessYamlNodeEditor.expandMergeIfPresent(rawMitm)
        val rawModules = mitm["modules"] as? List<*> ?: return emptyList<Pair<String, String>>().toMap()
        val out = LinkedHashMap<String, String>()
        for (entry in rawModules) {
            val rawMap = entry as? Map<*, *> ?: continue
            val map = LosslessYamlNodeEditor.expandMergeIfPresent(rawMap)
            val name = map["name"]?.toString()?.trim().orEmpty()
            val text = map["text"]?.toString()
            if (name.isNotEmpty() && !text.isNullOrBlank()) {
                out[name] = text
            }
        }
        return out
    }

    /**
     * Updates the `modules:` list inside top-level `mitm:`, preserving all other `mitm:` keys
     * (`enable`, `decrypt-tls`, `ca-fingerprint`, `hostname`, `limits`, etc.), comments, and
     * any inline `text:` or `attachments:` fields on untouched modules.
     */
    fun updateMitmModulesInYaml(
        yaml: String,
        modules: List<MitmModuleItem>,
    ): String = editSection(yaml, "mitm") { beforeRoot -> writeMitmModules(yaml, modules, beforeRoot) }

    private fun writeMitmModules(
        yaml: String,
        modules: List<MitmModuleItem>,
        beforeRoot: Map<String, Any?>,
    ): String {
        // Preserve any raw `text` / `attachments` on existing entries that are still present.
        val existingRawByName: Map<String, Map<*, *>> = run {
            val mitm = (beforeRoot["mitm"] as? Map<*, *>)?.let(LosslessYamlNodeEditor::expandMergeIfPresent)
                ?: return@run emptyMap()
            val list = mitm["modules"] as? List<*> ?: return@run emptyMap()
            val byName = HashMap<String, Map<*, *>>(list.size)
            for (item in list) {
                val m = (item as? Map<*, *>)?.let(LosslessYamlNodeEditor::expandMergeIfPresent) ?: continue
                val name = m["name"]?.toString()?.trim()?.takeIf { it.isNotEmpty() } ?: continue
                byName[name] = m
            }
            byName
        }

        val lines = normalizeLines(yaml)
        var mitmIndex = findTopLevelKey(lines, "mitm")

        if (mitmIndex == -1) {
            if (modules.isEmpty()) return lines.joinToString("\n") + "\n"
            if (lines.isNotEmpty() && lines.last().isNotBlank()) lines.add("")
            lines.add("mitm:")
            mitmIndex = lines.lastIndex
        } else {
            val headerValue = valueAfterColon(lines[mitmIndex])
            if (headerValue.startsWith("{")) {
                return writeMitmModules(YamlSections.expandFlowMapping(yaml, "mitm"), modules, beforeRoot)
            }
            if (headerValue == "null" || headerValue == "~") {
                lines[mitmIndex] = "mitm:"
            }
        }

        val mitmEnd = findBlockEnd(lines, mitmIndex, parentIndent = 0)
        var childIndent = 2
        for (i in (mitmIndex + 1) until mitmEnd) {
            val line = lines[i]
            if (isBlankOrComment(line)) continue
            val indent = leadingSpaces(line)
            if (indent > 0) {
                childIndent = indent
                break
            }
        }

        var foundIdx = -1
        for (i in (mitmIndex + 1) until mitmEnd) {
            val line = lines[i]
            if (isBlankOrComment(line)) continue
            if (leadingSpaces(line) == childIndent && isYamlKey(line.trimStart(), "modules")) {
                foundIdx = i
                break
            }
        }

        // Preserve leading comment lines right before each `- name:` entry inside `mitm.modules`.
        val preservedItemComments = LinkedHashMap<String, List<String>>()
        if (foundIdx != -1) {
            val blockEnd = findBlockEnd(lines, foundIdx, parentIndent = childIndent)
            val pendingComments = mutableListOf<String>()
            for (i in (foundIdx + 1) until blockEnd) {
                val line = lines[i]
                val trimmed = line.trimStart()
                when {
                    trimmed.startsWith("#") -> pendingComments += line
                    trimmed.isEmpty() -> Unit
                    trimmed.startsWith("-") && leadingSpaces(line) == childIndent + 2 -> {
                        val afterDash = trimmed.removePrefix("-").trimStart()
                        val itemName = if (isYamlKey(afterDash, "name")) {
                            unquoteScalar(YamlBlocks.stripComment(valueAfterColon(afterDash)))
                        } else {
                            ""
                        }
                        if (itemName.isNotEmpty() && pendingComments.isNotEmpty()) {
                            preservedItemComments[itemName] = pendingComments.toList()
                        }
                        pendingComments.clear()
                    }
                    else -> pendingComments.clear()
                }
            }
        }

        val block = mutableListOf<String>()
        val pad = " ".repeat(childIndent)
        if (modules.isEmpty()) {
            if (foundIdx != -1) {
                val blockEnd = findBlockEnd(lines, foundIdx, parentIndent = childIndent)
                for (r in (blockEnd - 1) downTo foundIdx) lines.removeAt(r)
            }
            return lines.joinToString("\n") + "\n"
        }

        block.add("${pad}modules:")
        val itemPad = " ".repeat(childIndent + 2)
        val fieldPad = " ".repeat(childIndent + 4)
        val mapPad = " ".repeat(childIndent + 6)
        modules.forEach { mod ->
            preservedItemComments[mod.name]?.let(block::addAll)
            block.add("$itemPad- name: ${quoteYaml(mod.name)}")
            if (mod.path.isNotBlank()) {
                block.add("${fieldPad}path: ${quoteYaml(mod.path)}")
            } else {
                val rawText = existingRawByName[mod.name]?.get("text")?.toString()
                if (!rawText.isNullOrBlank()) {
                    val normalizedText = rawText.replace("\r\n", "\n")
                    val hasTrailingNewline = normalizedText.endsWith("\n")
                    val body = if (hasTrailingNewline) normalizedText.dropLast(1) else normalizedText
                    block.add("${fieldPad}text: ${if (hasTrailingNewline) "|" else "|-"}")
                    body.split("\n").forEach { line ->
                        block.add("$mapPad$line")
                    }
                }
            }
            block.add("${fieldPad}enabled: ${mod.enabled}")
            if (mod.arguments.isNotEmpty()) {
                block.add("${fieldPad}arguments:")
                mod.arguments.forEach { (k, v) ->
                    block.add("$mapPad${quoteYaml(k)}: ${quoteYaml(v)}")
                }
            }
            val rawAttachments = existingRawByName[mod.name]?.get("attachments") as? Map<*, *>
            if (!rawAttachments.isNullOrEmpty()) {
                block.add("${fieldPad}attachments:")
                rawAttachments.forEach { (k, v) ->
                    block.add("$mapPad${quoteYaml(k.toString())}: ${quoteYaml(v?.toString().orEmpty())}")
                }
            }
            val existingMap = existingRawByName[mod.name]
            if (existingMap != null) {
                val handledKeys = setOf("name", "path", "text", "enabled", "arguments", "attachments")
                existingMap.forEach { (rawKey, rawVal) ->
                    val keyStr = rawKey?.toString() ?: return@forEach
                    if (keyStr in handledKeys || rawVal == null) return@forEach
                    when (rawVal) {
                        is Map<*, *> -> if (rawVal.isNotEmpty()) {
                            block.add("$fieldPad$keyStr:")
                            rawVal.forEach { (mk, mv) ->
                                block.add("$mapPad${quoteYaml(mk.toString())}: ${quoteYaml(mv?.toString().orEmpty())}")
                            }
                        }
                        is List<*> -> if (rawVal.isNotEmpty()) {
                            block.add("$fieldPad$keyStr:")
                            rawVal.forEach { item ->
                                block.add("$mapPad- ${quoteYaml(item?.toString().orEmpty())}")
                            }
                        }
                        is Boolean, is Number -> block.add("$fieldPad$keyStr: $rawVal")
                        else -> block.add("$fieldPad$keyStr: ${quoteYaml(rawVal.toString())}")
                    }
                }
            }
        }

        if (foundIdx != -1) {
            val blockEnd = findBlockEnd(lines, foundIdx, parentIndent = childIndent)
            for (r in (blockEnd - 1) downTo foundIdx) lines.removeAt(r)
            lines.addAll(foundIdx, block)
        } else {
            lines.addAll(mitmEnd, block)
        }

        return lines.joinToString("\n") + "\n"
    }

    private fun appendHostnameBlock(target: MutableList<String>, indent: Int, hostnames: List<String>) {
        val pad = " ".repeat(indent)
        if (hostnames.isEmpty()) {
            target.add("${pad}hostname: []")
        } else {
            target.add("${pad}hostname:")
            val itemPad = " ".repeat(indent + 2)
            hostnames.forEach { host ->
                target.add("$itemPad- ${quoteYaml(host)}")
            }
        }
    }

    private fun quoteYaml(text: String): String {
        val escaped = text
            .replace("\\", "\\\\")
            .replace("\"", "\\\"")
            .replace("\n", "\\n")
            .replace("\r", "\\r")
            .replace("\t", "\\t")
        return "\"$escaped\""
    }

    private fun unquoteScalar(raw: String): String {
        val trimmed = raw.trim()
        if (trimmed.length >= 2) {
            if ((trimmed.startsWith("\"") && trimmed.endsWith("\"")) ||
                (trimmed.startsWith("'") && trimmed.endsWith("'"))
            ) {
                return trimmed.substring(1, trimmed.length - 1)
            }
        }
        return trimmed
    }
}
