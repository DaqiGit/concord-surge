package io.concordsurge.core.config

/** Edits single keys of a top-level mapping while leaving the rest of the document untouched. */
internal object YamlSections {

    /**
     * Rewrites `key: { ... }` as an equivalent block mapping, so line-level edits can be applied.
     * Documents whose section is already in block style are returned unchanged.
     */
    fun expandFlowMapping(yaml: String, key: String): String {
        val lines = YamlBlocks.normalizeLines(yaml)
        val header = YamlBlocks.findTopLevelKey(lines, key)
        if (header == -1 || !YamlBlocks.valueAfterColon(lines[header]).startsWith("{")) return yaml
        val section = LosslessYamlNodeEditor.parseRootMapStrict(yaml)[key]
        val block = LosslessYamlNodeEditor.dumpSection(key, section).split("\n")
        // An empty mapping dumps as `key: {}`; a bare header is its block-style equivalent.
        val expanded = if ((section as? Map<*, *>).isNullOrEmpty()) listOf("$key:") else block
        return YamlBlocks.replaceTopLevel(yaml, key, expanded)
    }

    /**
     * Sets [key] of the top-level [section] to [value]. When the document lacks the section
     * altogether, [whenAbsent] is appended as its complete block instead.
     */
    fun setScalar(
        yaml: String,
        section: String,
        key: String,
        value: String,
        whenAbsent: List<String> = listOf("$section:", "  $key: $value"),
    ): String {
        val lines = YamlBlocks.normalizeLines(expandFlowMapping(yaml, section))
        val header = YamlBlocks.findTopLevelKey(lines, section)
        if (header == -1) return YamlBlocks.replaceTopLevel(yaml, section, whenAbsent)
        if (YamlBlocks.valueAfterColon(lines[header]).let { it == "null" || it == "~" }) {
            lines[header] = "$section:"
        }
        val end = YamlBlocks.findBlockEnd(lines, header)
        val children = (header + 1 until end).filterNot { YamlBlocks.isBlankOrComment(lines[it]) }
        val indent = children.firstOrNull()?.let { YamlBlocks.leadingSpaces(lines[it]) } ?: 2
        val existing = children.firstOrNull {
            YamlBlocks.leadingSpaces(lines[it]) == indent && YamlBlocks.isKey(lines[it].trimStart(), key)
        }
        val line = " ".repeat(indent) + "$key: $value"
        if (existing != null) lines[existing] = line else lines.add(header + 1, line)
        return YamlBlocks.join(lines)
    }
}
