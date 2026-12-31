package io.concordsurge.core.controller

import io.concordsurge.core.config.LosslessYamlNodeEditor
import io.concordsurge.core.config.YamlBlocks
import java.security.MessageDigest

internal data class SectionSummary(
    val name: String,
    val kind: String,
    val itemCount: Int?,
    val lineCount: Int,
)

internal data class SectionReadResult(
    val section: String,
    val exists: Boolean,
    val revision: String,
    val content: String,
    val offsetLine: Int,
    val limitLines: Int,
    val totalLines: Int,
    val truncated: Boolean,
)

/**
 * Line-preserving top-level YAML section reader/writer with optimistic revision concurrency,
 * backing `list_profile_sections`, `get_profile_section`, and `replace_profile_section`.
 */
internal object ProfileSections {

    private val TOP_KEY_REGEX = Regex("""^([A-Za-z0-9_.-]+)\s*:""")

    fun revisionOf(yaml: String): String {
        val digest = MessageDigest.getInstance("SHA-256").digest(yaml.toByteArray(Charsets.UTF_8))
        return digest.joinToString("") { "%02x".format(it) }.take(16)
    }

    fun listSections(yaml: String): Pair<String, List<SectionSummary>> {
        val revision = revisionOf(yaml)
        val lines = YamlBlocks.normalizeLines(yaml)
        val parsedRoot = runCatching { LosslessYamlNodeEditor.parseRootMapReadOnly(yaml) }.getOrNull()
        val summaries = mutableListOf<SectionSummary>()
        var i = 0
        while (i < lines.size) {
            val line = lines[i]
            if (YamlBlocks.isBlankOrComment(line) || YamlBlocks.leadingSpaces(line) > 0) {
                i++
                continue
            }
            val match = TOP_KEY_REGEX.find(line)
            if (match == null) {
                i++
                continue
            }
            val name = match.groupValues[1]
            val end = YamlBlocks.findBlockEnd(lines, i)
            val parsedVal = parsedRoot?.get(name)
            val (kind, count) = when (parsedVal) {
                is List<*> -> "list" to parsedVal.size
                is Map<*, *> -> "map" to parsedVal.size
                null -> "null" to null
                else -> "scalar" to null
            }
            summaries += SectionSummary(
                name = name,
                kind = kind,
                itemCount = count,
                lineCount = (end - i).coerceAtLeast(1),
            )
            i = end
        }
        return revision to summaries
    }

    fun extractFullSection(yaml: String, section: String): Pair<Boolean, String> {
        val cleanSection = section.trim()
        val lines = YamlBlocks.normalizeLines(yaml)
        val sectionLines: List<String>? = if (cleanSection.equals("ALL", ignoreCase = true)) {
            lines
        } else {
            val header = YamlBlocks.findTopLevelKey(lines, cleanSection)
            if (header == -1) null else lines.subList(header, YamlBlocks.findBlockEnd(lines, header)).toList()
        }
        if (sectionLines == null) return false to ""
        val content = if (sectionLines.isEmpty()) "" else sectionLines.joinToString("\n") + "\n"
        return true to content
    }

    fun paginateSection(
        section: String,
        revision: String,
        exists: Boolean,
        fullContent: String,
        offsetLine: Int,
        limitLines: Int,
    ): SectionReadResult {
        val cleanSection = section.trim()
        if (!exists) {
            return SectionReadResult(
                section = cleanSection,
                exists = false,
                revision = revision,
                content = "",
                offsetLine = offsetLine,
                limitLines = limitLines,
                totalLines = 0,
                truncated = false,
            )
        }
        val sectionLines = YamlBlocks.normalizeLines(fullContent)
        val total = sectionLines.size
        val start = offsetLine.coerceIn(0, total)
        val end = (start + limitLines).coerceAtMost(total)
        val slice = sectionLines.subList(start, end)
        return SectionReadResult(
            section = cleanSection,
            exists = true,
            revision = revision,
            content = if (slice.isEmpty()) "" else slice.joinToString("\n") + "\n",
            offsetLine = start,
            limitLines = limitLines,
            totalLines = total,
            truncated = end < total,
        )
    }

    fun getSection(yaml: String, section: String, offsetLine: Int, limitLines: Int): SectionReadResult {
        val revision = revisionOf(yaml)
        val (exists, fullContent) = extractFullSection(yaml, section)
        return paginateSection(section, revision, exists, fullContent, offsetLine, limitLines)
    }

    fun replaceSection(yaml: String, section: String, content: String, expectedRevision: String): String {
        val currentRevision = revisionOf(yaml)
        if (!currentRevision.equals(expectedRevision.trim(), ignoreCase = true)) {
            throw ControllerException(
                409,
                "revision_mismatch",
                "Profile changed since it was read (expected $expectedRevision, current $currentRevision); read the section again.",
                jsonOf("currentRevision" to currentRevision),
            )
        }
        val cleanSection = section.trim()
        if (cleanSection.isEmpty()) throw invalidArgument("section must not be empty")
        if (cleanSection.equals("ALL", ignoreCase = true)) {
            if (content.isBlank()) throw invalidArgument("content cannot be empty when section is ALL")
            return if (content.endsWith("\n")) content else "$content\n"
        }

        val lines = YamlBlocks.normalizeLines(yaml)
        val header = YamlBlocks.findTopLevelKey(lines, cleanSection)
        if (content.isBlank()) {
            if (header == -1) return yaml
            lines.subList(header, YamlBlocks.findBlockEnd(lines, header)).clear()
            return if (lines.isEmpty()) "\n" else YamlBlocks.join(lines)
        }

        val blockLines = YamlBlocks.normalizeLines(content)
        val firstContentLine = blockLines.firstOrNull { !YamlBlocks.isBlankOrComment(it) }
            ?: throw invalidArgument("content has no YAML lines")
        if (!YamlBlocks.isKey(firstContentLine, cleanSection)) {
            throw invalidArgument("content must start with top-level key '$cleanSection:'")
        }
        return YamlBlocks.replaceTopLevel(yaml, cleanSection, blockLines)
    }
}
