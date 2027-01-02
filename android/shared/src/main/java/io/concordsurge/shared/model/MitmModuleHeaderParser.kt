package io.concordsurge.shared.model

import java.net.URI
import java.net.URL

/**
 * Parsed display metadata extracted from a Surge `.sgmodule`, Loon `.plugin` / `.lpx`,
 * Quantumult X snippet, or Stash `.stoverride` YAML file.
 */
data class MitmModuleHeaderMeta(
    val title: String = "",
    val description: String = "",
    val author: String = "",
    /** Raw `#!icon` / YAML `icon` value (may be an image URL, data URI, or SF Symbol name). */
    val icon: String = "",
    /** Resolved downloadable image URL or `data:image/...` URI; empty for SF Symbols or invalid values. */
    val iconUrl: String = "",
    /** Optional `#!icon-color` / YAML `icon-color` hex value (e.g. `#FF3B30`). */
    val iconColor: String = "",
    // --- Package C ---
    val category: String = "",
)

/**
 * Pure-Kotlin parser for Surge / Loon / QX `#!key=value` headers and Stash `.stoverride`
 * top-level YAML metadata fields.
 */
object MitmModuleHeaderParser {
    private const val MAX_HEADER_LINES = 160
    private val DIRECTIVE_LINE = Regex("""^#!\s*([A-Za-z0-9_-]+)\s*[:=]\s*(.*)$""")
    private val SECTION_HEADER = Regex("""^\[[^\]]+]$""")
    private val YAML_TOP_KEY = Regex("""^([A-Za-z0-9_-]+)\s*:\s*(.*)$""")
    private val KNOWN_MODULE_EXTENSIONS = listOf(
        ".sgmodule",
        ".stoverride",
        ".plugin",
        ".snippet",
        ".lpx",
        ".conf",
        ".yaml",
        ".yml",
        ".txt",
        ".qx",
    )
    private val IMAGE_EXTENSIONS = listOf(
        ".png",
        ".jpg",
        ".jpeg",
        ".webp",
        ".gif",
        ".bmp",
        ".ico",
        ".heic",
        ".heif",
        ".avif",
    )

    fun parse(text: String, sourceUrl: String = ""): MitmModuleHeaderMeta {
        val normalized = text.removePrefix("\uFEFF").replace("\r\n", "\n").replace('\r', '\n')
        val directiveMeta = parseDirectiveHeaders(normalized, sourceUrl)
        if (directiveMeta != null) return directiveMeta
        val yamlMeta = parseStashYamlHeaders(normalized, sourceUrl)
        return yamlMeta ?: MitmModuleHeaderMeta()
    }

    /**
     * Derives a human-readable fallback module name from a remote URL (percent-decoding UTF-8
     * path segments and stripping known module extensions case-insensitively).
     */
    fun fallbackNameFromUrl(url: String): String {
        val segment = rawFallbackSegmentFromUrl(url)
        if (segment.isEmpty()) return ""
        val decoded = decodePercentUtf8(segment)
        return stripModuleExtension(decoded).trim()
    }

    /**
     * Matches the legacy un-decoded URL filename derivation used before header-first naming, so
     * previously imported modules can still be recognized as auto-named.
     */
    fun legacyFallbackNameFromUrl(url: String): String {
        return rawFallbackSegmentFromUrl(url)
            .removeSuffix(".sgmodule")
            .removeSuffix(".plugin")
            .removeSuffix(".stoverride")
            .removeSuffix(".txt")
            .trim()
    }

    /**
     * Resolves [rawIcon] into a downloadable HTTP(S) URL or `data:image/...` URI.
     * Returns an empty string for iOS SF Symbol names (e.g. `shield.lefthalf.filled`) or blank text.
     */
    fun resolveDownloadableIconUrl(rawIcon: String, sourceUrl: String = ""): String {
        val cleaned = unquoteScalar(rawIcon).trim()
        if (cleaned.isEmpty()) return ""

        if (cleaned.startsWith("https://", ignoreCase = true) ||
            cleaned.startsWith("http://", ignoreCase = true)
        ) {
            return cleaned
        }

        if (cleaned.startsWith("data:image/", ignoreCase = true)) {
            return cleaned
        }

        // Relative image paths (e.g. `./icon.png`, `/icons/yt.webp`, `icons/app.png`) can be
        // resolved against the module's source URL, while SF Symbols (`tv`, `bolt.fill`) are ignored.
        val cleanBase = sourceUrl.trim()
        if ((cleanBase.startsWith("https://", ignoreCase = true) ||
                cleanBase.startsWith("http://", ignoreCase = true)) &&
            looksLikeRelativeImagePath(cleaned)
        ) {
            return runCatching { URL(URL(cleanBase), cleaned).toString() }.getOrDefault("")
        }

        return ""
    }

    /**
     * Strips known module filename extensions (`.sgmodule`, `.plugin`, `.lpx`, `.stoverride`, etc.)
     * case-insensitively.
     */
    fun stripModuleExtension(fileName: String): String {
        var result = fileName.trim()
        val lower = result.lowercase()
        for (ext in KNOWN_MODULE_EXTENSIONS) {
            if (lower.endsWith(ext) && result.length > ext.length) {
                result = result.dropLast(ext.length)
                break
            }
        }
        return result.trim()
    }

    private fun parseDirectiveHeaders(normalized: String, sourceUrl: String): MitmModuleHeaderMeta? {
        var title = ""
        var titleFromName = false
        var description = ""
        var descFromDesc = false
        var author = ""
        var icon = ""
        var iconUrl = ""
        var iconColor = ""
        var category = ""
        var sawDirective = false

        var lineCount = 0
        for (rawLine in normalized.lineSequence()) {
            if (lineCount++ >= MAX_HEADER_LINES) break
            val line = rawLine.trim()
            if (line.isEmpty()) continue
            if (SECTION_HEADER.matches(line)) break

            val match = DIRECTIVE_LINE.matchEntire(line)
            if (match != null) {
                sawDirective = true
                val key = match.groupValues[1].lowercase()
                val rawValue = match.groupValues[2].trim()
                val value = unquoteScalar(rawValue).trim()
                when (key) {
                    "name" -> if (value.isNotEmpty()) {
                        title = value
                        titleFromName = true
                    }
                    "title" -> if (!titleFromName && title.isEmpty() && value.isNotEmpty()) {
                        title = value
                    }
                    "desc" -> if (value.isNotEmpty()) {
                        description = unescapeLineBreaks(value)
                        descFromDesc = true
                    }
                    "description" -> if (!descFromDesc && description.isEmpty() && value.isNotEmpty()) {
                        description = unescapeLineBreaks(value)
                    }
                    "author" -> if (author.isEmpty() && value.isNotEmpty()) {
                        author = value
                    }
                    "icon", "icon-url", "icon_url" -> if (value.isNotEmpty()) {
                        val resolved = resolveDownloadableIconUrl(value, sourceUrl)
                        if (icon.isEmpty()) icon = value
                        if (iconUrl.isEmpty() && resolved.isNotEmpty()) {
                            icon = value
                            iconUrl = resolved
                        }
                    }
                    "icon-color", "icon_color", "icon-tint", "icon_tint" -> if (iconColor.isEmpty() && value.isNotEmpty()) {
                        iconColor = value
                    }
                    "category" -> if (category.isEmpty() && value.isNotEmpty()) {
                        category = value
                    }
                }
                continue
            }

            // Regular `#` or `//` comment lines may appear between directives; non-comment content
            // means the header section has ended.
            if (line.startsWith("#") || line.startsWith("//")) continue
            break
        }

        if (!sawDirective) return null
        return MitmModuleHeaderMeta(
            title = title,
            description = description,
            author = author,
            icon = icon,
            iconUrl = iconUrl,
            iconColor = iconColor,
            category = category,
        )
    }

    private fun parseStashYamlHeaders(normalized: String, sourceUrl: String): MitmModuleHeaderMeta? {
        val lines = normalized.split('\n')
        // Bail out immediately if the file uses INI section headers (`[MITM]`, `[Script]`, ...).
        for (i in 0 until minOf(lines.size, MAX_HEADER_LINES)) {
            if (SECTION_HEADER.matches(lines[i].trim())) return null
        }

        var title = ""
        var titleFromName = false
        var description = ""
        var descFromDesc = false
        var author = ""
        var icon = ""
        var iconUrl = ""
        var iconColor = ""
        var category = ""
        var sawYamlKey = false

        var i = 0
        val limit = minOf(lines.size, MAX_HEADER_LINES)
        while (i < limit) {
            val line = lines[i]
            val trimmed = line.trim()
            if (trimmed.isEmpty() || trimmed.startsWith("#") || trimmed == "---") {
                i++
                continue
            }
            // Only inspect top-level (zero-indentation) keys.
            if (line[0] == ' ' || line[0] == '\t') {
                i++
                continue
            }
            val match = YAML_TOP_KEY.matchEntire(trimmed)
            if (match == null) {
                i++
                continue
            }
            sawYamlKey = true
            val key = match.groupValues[1].lowercase()
            val rawRest = match.groupValues[2].trim()

            val value = if (rawRest == "|" || rawRest == "|-" || rawRest == "|+" ||
                rawRest == ">" || rawRest == ">-" || rawRest == ">+"
            ) {
                val folded = rawRest.startsWith(">")
                val blockLines = mutableListOf<String>()
                var j = i + 1
                var blockIndent = -1
                while (j < lines.size) {
                    val next = lines[j]
                    if (next.isBlank()) {
                        blockLines += ""
                        j++
                        continue
                    }
                    val indent = next.indexOfFirst { it != ' ' && it != '\t' }
                    if (indent <= 0) break
                    if (blockIndent < 0) blockIndent = indent
                    blockLines += next.drop(minOf(blockIndent, indent))
                    j++
                }
                i = j - 1
                val joined = if (folded) {
                    blockLines.joinToString(" ") { it.trim() }.replace(Regex("""\s+"""), " ")
                } else {
                    blockLines.joinToString("\n")
                }
                joined.trim()
            } else {
                unquoteYamlScalar(rawRest).trim()
            }

            when (key) {
                "name" -> if (value.isNotEmpty()) {
                    title = value
                    titleFromName = true
                }
                "title" -> if (!titleFromName && title.isEmpty() && value.isNotEmpty()) {
                    title = value
                }
                "desc" -> if (value.isNotEmpty()) {
                    description = value
                    descFromDesc = true
                }
                "description" -> if (!descFromDesc && description.isEmpty() && value.isNotEmpty()) {
                    description = value
                }
                "author" -> if (author.isEmpty() && value.isNotEmpty()) {
                    author = value
                }
                "icon", "icon-url", "icon_url" -> if (value.isNotEmpty()) {
                    val resolved = resolveDownloadableIconUrl(value, sourceUrl)
                    if (icon.isEmpty()) icon = value
                    if (iconUrl.isEmpty() && resolved.isNotEmpty()) {
                        icon = value
                        iconUrl = resolved
                    }
                }
                "icon-color", "icon_color", "icon-tint", "icon_tint" -> if (iconColor.isEmpty() && value.isNotEmpty()) {
                    iconColor = value
                }
                "category" -> if (category.isEmpty() && value.isNotEmpty()) {
                    category = value
                }
            }
            i++
        }

        if (!sawYamlKey) return null
        if (title.isEmpty() && description.isEmpty() && author.isEmpty() && icon.isEmpty() && iconColor.isEmpty() && category.isEmpty()) {
            return null
        }
        return MitmModuleHeaderMeta(
            title = title,
            description = description,
            author = author,
            icon = icon,
            iconUrl = iconUrl,
            iconColor = iconColor,
            category = category,
        )
    }

    private fun looksLikeRelativeImagePath(value: String): Boolean {
        if (value.startsWith("./") || value.startsWith("../") || value.startsWith("/")) {
            return true
        }
        val pathPart = value.substringBefore('?').substringBefore('#').lowercase()
        return IMAGE_EXTENSIONS.any { pathPart.endsWith(it) }
    }

    private fun rawFallbackSegmentFromUrl(url: String): String {
        val trimmed = url.trim()
        if (trimmed.isEmpty()) return ""
        val path = runCatching { URI(trimmed).rawPath }.getOrNull()
            ?: trimmed.substringBefore('?').substringBefore('#')
        val withoutTrailingSlash = path.trimEnd('/')
        if (withoutTrailingSlash.isEmpty()) return ""
        return withoutTrailingSlash.substringAfterLast('/').trim()
    }

    private fun decodePercentUtf8(raw: String): String {
        if ('%' !in raw) return raw
        val bytes = ByteArray(raw.length)
        var outLen = 0
        var i = 0
        while (i < raw.length) {
            if (raw[i] == '%' && i + 2 < raw.length) {
                val hi = raw[i + 1].digitToIntOrNull(16)
                val lo = raw[i + 2].digitToIntOrNull(16)
                if (hi != null && lo != null) {
                    bytes[outLen++] = ((hi shl 4) or lo).toByte()
                    i += 3
                    continue
                }
            }
            val chBytes = raw[i].toString().toByteArray(Charsets.UTF_8)
            val needed = outLen + chBytes.size
            if (needed > bytes.size) {
                // Rare expansion fallback: decode the whole string via char-by-char buffer.
                return decodePercentUtf8Slow(raw)
            }
            System.arraycopy(chBytes, 0, bytes, outLen, chBytes.size)
            outLen += chBytes.size
            i++
        }
        return String(bytes, 0, outLen, Charsets.UTF_8)
    }

    private fun decodePercentUtf8Slow(raw: String): String {
        val out = java.io.ByteArrayOutputStream(raw.length * 2)
        var i = 0
        while (i < raw.length) {
            if (raw[i] == '%' && i + 2 < raw.length) {
                val hi = raw[i + 1].digitToIntOrNull(16)
                val lo = raw[i + 2].digitToIntOrNull(16)
                if (hi != null && lo != null) {
                    out.write((hi shl 4) or lo)
                    i += 3
                    continue
                }
            }
            out.write(raw[i].toString().toByteArray(Charsets.UTF_8))
            i++
        }
        return out.toString(Charsets.UTF_8.name())
    }

    private fun unescapeLineBreaks(value: String): String =
        value.replace("\\r\\n", "\n").replace("\\n", "\n")

    private fun unquoteScalar(raw: String): String {
        val trimmed = raw.trim()
        if (trimmed.length < 2) return trimmed
        if (trimmed.startsWith("\"") && trimmed.endsWith("\"")) {
            val inner = trimmed.substring(1, trimmed.length - 1)
            // Only unquote if there isn't an unescaped quote closing the string earlier.
            if (!containsUnescapedQuote(inner)) {
                return inner.replace("\\\"", "\"").replace("\\\\", "\\")
            }
        }
        if (trimmed.startsWith("'") && trimmed.endsWith("'")) {
            val inner = trimmed.substring(1, trimmed.length - 1)
            if (!inner.contains('\'')) {
                return inner
            }
        }
        return trimmed
    }

    private fun unquoteYamlScalar(raw: String): String {
        val trimmed = raw.trim()
        if (trimmed.isEmpty()) return ""
        if (trimmed.startsWith("\"")) {
            val end = findClosingDoubleQuote(trimmed)
            if (end > 0) {
                return trimmed.substring(1, end)
                    .replace("\\n", "\n")
                    .replace("\\\"", "\"")
                    .replace("\\\\", "\\")
            }
        }
        if (trimmed.startsWith("'")) {
            val end = findClosingSingleQuote(trimmed)
            if (end > 0) {
                return trimmed.substring(1, end).replace("''", "'")
            }
        }
        // Strip inline `# comment` only when preceded by whitespace (preserving `#` in URLs/colors).
        val commentIdx = findYamlInlineComment(trimmed)
        return (if (commentIdx >= 0) trimmed.substring(0, commentIdx) else trimmed).trim()
    }

    private fun containsUnescapedQuote(text: String): Boolean {
        var escaped = false
        for (c in text) {
            if (escaped) {
                escaped = false
            } else if (c == '\\') {
                escaped = true
            } else if (c == '"') {
                return true
            }
        }
        return false
    }

    private fun findClosingDoubleQuote(text: String): Int {
        var escaped = false
        for (i in 1 until text.length) {
            val c = text[i]
            if (escaped) {
                escaped = false
            } else if (c == '\\') {
                escaped = true
            } else if (c == '"') {
                return i
            }
        }
        return -1
    }

    private fun findClosingSingleQuote(text: String): Int {
        var i = 1
        while (i < text.length) {
            if (text[i] == '\'') {
                if (i + 1 < text.length && text[i + 1] == '\'') {
                    i += 2
                    continue
                }
                return i
            }
            i++
        }
        return -1
    }

    private fun findYamlInlineComment(text: String): Int {
        for (i in 1 until text.length) {
            if (text[i] == '#' && text[i - 1].isWhitespace()) return i
        }
        return -1
    }
}
