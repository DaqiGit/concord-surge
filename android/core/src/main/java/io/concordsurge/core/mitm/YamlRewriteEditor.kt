package io.concordsurge.core.mitm

import io.concordsurge.core.config.LosslessYamlNodeEditor
import io.concordsurge.core.config.YamlBlocks
import io.concordsurge.core.config.YamlBlocks.findBlockEnd
import io.concordsurge.core.config.YamlBlocks.findTopLevelKey
import io.concordsurge.core.config.YamlBlocks.isBlankOrComment
import io.concordsurge.core.config.YamlBlocks.leadingSpaces
import io.concordsurge.core.config.YamlBlocks.normalizeLines
import io.concordsurge.core.config.YamlBlocks.valueAfterColon
import io.concordsurge.core.config.YamlEditGuard
import io.concordsurge.core.config.YamlParseException
import io.concordsurge.core.config.YamlSections
import io.concordsurge.shared.model.MitmAdvancedUpdateRequest
import io.concordsurge.shared.model.MitmRewriteConfig

/**
 * Pure-JVM lossless YAML reader & surgical editor for `mitm:` advanced keys:
 * - `mitm.url-rewrite`
 * - `mitm.header-rewrite`
 * - `mitm.body-rewrite`
 * - `mitm.map-local`
 * - `mitm.h2`
 * - `mitm.module-policy`
 * - `mitm.script` (read-only helper for network script listing)
 *
 * Every mutation preserves comments, ordering, and untouched fields both inside `mitm:`
 * and across the rest of the document, and is guarded by [YamlEditGuard].
 */
object YamlRewriteEditor {

    const val KEY_URL_REWRITE = "url-rewrite"
    const val KEY_HEADER_REWRITE = "header-rewrite"
    const val KEY_BODY_REWRITE = "body-rewrite"
    const val KEY_MAP_LOCAL = "map-local"
    const val KEY_H2 = "h2"
    const val KEY_MODULE_POLICY = "module-policy"
    const val KEY_SCRIPT = "script"

    fun readRewriteConfig(yaml: String): MitmRewriteConfig {
        val root = try {
            LosslessYamlNodeEditor.parseRootMapReadOnly(yaml)
        } catch (e: YamlParseException) {
            return MitmRewriteConfig(yamlParseError = e.message ?: "YAML 语法错误")
        }
        return readRewriteConfigFromRoot(root)
    }

    fun readRewriteConfigFromRoot(root: Map<*, *>): MitmRewriteConfig {
        val rawMitm = root["mitm"] as? Map<*, *> ?: return MitmRewriteConfig()
        val mitm = LosslessYamlNodeEditor.expandMergeIfPresent(rawMitm)
        return MitmRewriteConfig(
            h2 = parseBool(mitm[KEY_H2]),
            urlRewrite = readStringList(mitm[KEY_URL_REWRITE]),
            headerRewrite = readStringList(mitm[KEY_HEADER_REWRITE]),
            bodyRewrite = readStringList(mitm[KEY_BODY_REWRITE]),
            mapLocal = readStringList(mitm[KEY_MAP_LOCAL]),
            modulePolicy = readStringMap(mitm[KEY_MODULE_POLICY]),
        )
    }

    fun readH2(yaml: String): Boolean = readRewriteConfig(yaml).h2

    fun readH2FromRoot(root: Map<*, *>): Boolean {
        val rawMitm = root["mitm"] as? Map<*, *> ?: return false
        val mitm = LosslessYamlNodeEditor.expandMergeIfPresent(rawMitm)
        return parseBool(mitm[KEY_H2])
    }

    fun readModulePolicy(yaml: String): Map<String, String> = readRewriteConfig(yaml).modulePolicy

    fun readProfileScriptLines(yaml: String): List<String> {
        val root = runCatching { LosslessYamlNodeEditor.parseRootMapReadOnly(yaml) }.getOrNull()
            ?: return emptyList()
        val rawMitm = root["mitm"] as? Map<*, *> ?: return emptyList()
        val mitm = LosslessYamlNodeEditor.expandMergeIfPresent(rawMitm)
        return readStringList(mitm[KEY_SCRIPT])
    }

    fun updateRewritesInYaml(
        yaml: String,
        urlRewrite: List<String>,
        headerRewrite: List<String>,
        bodyRewrite: List<String>,
        mapLocal: List<String>,
    ): String = applyUpdate(
        yaml = yaml,
        update = MitmAdvancedUpdateRequest(
            urlRewrite = urlRewrite,
            headerRewrite = headerRewrite,
            bodyRewrite = bodyRewrite,
            mapLocal = mapLocal,
        ),
    )

    fun updateH2InYaml(yaml: String, h2: Boolean): String =
        applyUpdate(yaml = yaml, update = MitmAdvancedUpdateRequest(h2 = h2))

    fun updateModulePolicyInYaml(yaml: String, modulePolicy: Map<String, String>): String =
        applyUpdate(yaml = yaml, update = MitmAdvancedUpdateRequest(modulePolicy = modulePolicy))

    /**
     * Applies any subset of fields specified in [update] to top-level `mitm:`,
     * leaving unspecified keys untouched and verifying the result via [YamlEditGuard].
     */
    fun applyUpdate(yaml: String, update: MitmAdvancedUpdateRequest): String {
        LosslessYamlNodeEditor.parseRootMapReadOnly(yaml)
        val updated = writeAdvancedMitmKeys(yaml, update)
        return YamlEditGuard.verify(yaml, updated, setOf("mitm"))
    }

    private fun writeAdvancedMitmKeys(yaml: String, update: MitmAdvancedUpdateRequest): String {
        val hasAnyNonEmptyAddition = (update.h2 != null) ||
            !update.urlRewrite.isNullOrEmpty() ||
            !update.headerRewrite.isNullOrEmpty() ||
            !update.bodyRewrite.isNullOrEmpty() ||
            !update.mapLocal.isNullOrEmpty() ||
            !update.modulePolicy.isNullOrEmpty()

        val lines = normalizeLines(yaml)
        var mitmIndex = findTopLevelKey(lines, "mitm")
        if (mitmIndex == -1) {
            if (!hasAnyNonEmptyAddition) return YamlBlocks.join(lines)
            if (lines.isNotEmpty() && lines.last().isNotBlank()) lines.add("")
            lines.add("mitm:")
            mitmIndex = lines.lastIndex
        } else {
            val headerVal = valueAfterColon(lines[mitmIndex])
            if (headerVal.startsWith("{")) {
                return writeAdvancedMitmKeys(YamlSections.expandFlowMapping(yaml, "mitm"), update)
            }
            if (headerVal == "null" || headerVal == "~") {
                lines[mitmIndex] = "mitm:"
            }
        }

        val initialEnd = findBlockEnd(lines, mitmIndex, parentIndent = 0)
        var childIndent = 2
        for (i in (mitmIndex + 1) until initialEnd) {
            val line = lines[i]
            if (isBlankOrComment(line)) continue
            val indent = leadingSpaces(line)
            if (indent > 0) {
                childIndent = indent
                break
            }
        }
        val pad = " ".repeat(childIndent)

        fun findChildKey(key: String): Int {
            val end = findBlockEnd(lines, mitmIndex, parentIndent = 0)
            for (i in (mitmIndex + 1) until end) {
                val line = lines[i]
                if (isBlankOrComment(line)) continue
                if (leadingSpaces(line) == childIndent && YamlBlocks.isKey(line.trimStart(), key)) {
                    return i
                }
            }
            return -1
        }

        fun upsertScalar(key: String, formattedValue: String) {
            val idx = findChildKey(key)
            val newLine = "$pad$key: $formattedValue"
            if (idx != -1) {
                val blockEnd = findBlockEnd(lines, idx, parentIndent = childIndent)
                for (r in (blockEnd - 1) downTo idx) lines.removeAt(r)
                lines.add(idx, newLine)
            } else {
                // Place `h2` near `decrypt-tls` / `enable` if present, otherwise at start of `mitm:`.
                val anchor = findChildKey("decrypt-tls").takeIf { it != -1 }
                    ?: findChildKey("enable").takeIf { it != -1 }
                    ?: mitmIndex
                lines.add(anchor + 1, newLine)
            }
        }

        fun upsertStringList(key: String, rawValues: List<String>) {
            val clean = rawValues.map { it.trim() }.filter { it.isNotEmpty() }
            val idx = findChildKey(key)
            if (clean.isEmpty()) {
                if (idx != -1) {
                    val blockEnd = findBlockEnd(lines, idx, parentIndent = childIndent)
                    for (r in (blockEnd - 1) downTo idx) lines.removeAt(r)
                }
                return
            }
            val itemPad = " ".repeat(childIndent + 2)
            val block = ArrayList<String>(clean.size + 1)
            block.add("$pad$key:")
            for (item in clean) {
                block.add("$itemPad- ${quoteYaml(item)}")
            }
            if (idx != -1) {
                val blockEnd = findBlockEnd(lines, idx, parentIndent = childIndent)
                for (r in (blockEnd - 1) downTo idx) lines.removeAt(r)
                lines.addAll(idx, block)
            } else {
                val insertAt = findBlockEnd(lines, mitmIndex, parentIndent = 0)
                lines.addAll(insertAt, block)
            }
        }

        fun upsertStringMap(key: String, rawMap: Map<String, String>) {
            val clean = LinkedHashMap<String, String>()
            rawMap.forEach { (k, v) ->
                val ck = k.trim()
                val cv = v.trim()
                if (ck.isNotEmpty() && cv.isNotEmpty()) clean[ck] = cv
            }
            val idx = findChildKey(key)
            if (clean.isEmpty()) {
                if (idx != -1) {
                    val blockEnd = findBlockEnd(lines, idx, parentIndent = childIndent)
                    for (r in (blockEnd - 1) downTo idx) lines.removeAt(r)
                }
                return
            }
            val entryPad = " ".repeat(childIndent + 2)
            val block = ArrayList<String>(clean.size + 1)
            block.add("$pad$key:")
            clean.forEach { (k, v) ->
                block.add("$entryPad${quoteYaml(k)}: ${quoteYaml(v)}")
            }
            if (idx != -1) {
                val blockEnd = findBlockEnd(lines, idx, parentIndent = childIndent)
                for (r in (blockEnd - 1) downTo idx) lines.removeAt(r)
                lines.addAll(idx, block)
            } else {
                val insertAt = findBlockEnd(lines, mitmIndex, parentIndent = 0)
                lines.addAll(insertAt, block)
            }
        }

        update.h2?.let { upsertScalar(KEY_H2, it.toString()) }
        update.urlRewrite?.let { upsertStringList(KEY_URL_REWRITE, it) }
        update.headerRewrite?.let { upsertStringList(KEY_HEADER_REWRITE, it) }
        update.bodyRewrite?.let { upsertStringList(KEY_BODY_REWRITE, it) }
        update.mapLocal?.let { upsertStringList(KEY_MAP_LOCAL, it) }
        update.modulePolicy?.let { upsertStringMap(KEY_MODULE_POLICY, it) }

        // If `mitm:` was left completely empty (e.g. only keys were removed), keep `mitm: {}` valid.
        val finalEnd = findBlockEnd(lines, mitmIndex, parentIndent = 0)
        val hasChild = (mitmIndex + 1 until finalEnd).any { !isBlankOrComment(lines[it]) }
        if (!hasChild && lines[mitmIndex].trim() == "mitm:") {
            lines[mitmIndex] = "mitm: {}"
        }

        return YamlBlocks.join(lines)
    }

    private fun parseBool(raw: Any?): Boolean = when (raw) {
        is Boolean -> raw
        else -> raw?.toString()?.trim().equals("true", ignoreCase = true)
    }

    private fun readStringList(raw: Any?): List<String> = when (raw) {
        is List<*> -> raw.mapNotNull { it?.toString()?.trim()?.takeIf(String::isNotEmpty) }
        is String -> raw.trim().takeIf(String::isNotEmpty)?.let(::listOf) ?: emptyList()
        else -> emptyList()
    }

    private fun readStringMap(raw: Any?): Map<String, String> {
        val map = raw as? Map<*, *> ?: return emptyMap()
        val out = LinkedHashMap<String, String>()
        map.forEach { (k, v) ->
            val key = k?.toString()?.trim().orEmpty()
            val value = v?.toString()?.trim().orEmpty()
            if (key.isNotEmpty() && value.isNotEmpty()) {
                out[key] = value
            }
        }
        return out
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
}
