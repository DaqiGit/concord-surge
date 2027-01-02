package io.concordsurge.core.config

import org.snakeyaml.engine.v2.api.ConstructNode
import org.snakeyaml.engine.v2.api.Load
import org.snakeyaml.engine.v2.api.LoadSettings
import org.snakeyaml.engine.v2.api.lowlevel.Compose
import org.snakeyaml.engine.v2.nodes.Node
import org.snakeyaml.engine.v2.nodes.Tag
import org.snakeyaml.engine.v2.resolver.ScalarResolver
import org.snakeyaml.engine.v2.schema.JsonSchema
import org.snakeyaml.engine.v2.schema.Schema
import java.io.Reader
import java.util.concurrent.atomic.AtomicLong

/**
 * Hands [text] to snakeyaml-engine without ever ending a read between the two halves of a
 * surrogate pair, and without ever filling the caller's buffer.
 *
 * The library reads 1025 chars at a time and, when the last one is a high surrogate, stores the
 * missing half *behind* the buffer: an emoji in the wrong place made a valid profile unreadable
 * with an `IndexOutOfBoundsException`.
 */
class SafeYamlReader(private val text: String) : Reader() {
    private var position = 0

    override fun read(cbuf: CharArray, off: Int, len: Int): Int {
        if (len <= 0) return 0
        if (position >= text.length) return -1
        var count = minOf(maxOf(1, len - 1), text.length - position)
        if (count > 1 && Character.isHighSurrogate(text[position + count - 1])) count--
        text.toCharArray(cbuf, off, position, position + count)
        position += count
        return count
    }

    override fun close() = Unit
}

/** A profile that could not be read. The message is made for the user. */
class YamlParseException(message: String, cause: Throwable? = null) : IllegalArgumentException(message, cause)

/** The only way into the YAML parser. */
object SafeYaml {
    // Subscriptions may be 10 MiB; the library stops at 3 MiB unless told otherwise.
    private const val CODE_POINT_LIMIT = 32 * 1024 * 1024

    /** Monotonic counter of full SnakeYAML parses, used by unit benchmarks to verify single-parse paths. */
    internal val parseCount = AtomicLong(0L)

    private val settings = LoadSettings.builder()
        .setCodePointLimit(CODE_POINT_LIMIT)
        .setMaxAliasesForCollections(10_000)
        .setSchema(ProfileSchema)
        .build()

    /** Throws [YamlParseException], and nothing else, for a document that cannot be read. */
    fun load(yaml: String): Any? {
        if (yaml.isEmpty()) return null
        parseCount.incrementAndGet()
        return guarded { Load(settings).loadFromReader(SafeYamlReader(yaml)) }
    }

    /** Composes [yaml] into a SnakeYAML AST [Node] with source marks, or `null` for an empty document. */
    fun compose(yaml: String): Node? = guarded {
        Compose(settings).composeReader(SafeYamlReader(yaml)).orElse(null)
    }

    /**
     * The library fails with more than its own exception type on odd input, and an alias inside its
     * own anchor makes a structure that never ends.
     */
    internal fun <T> guarded(block: () -> T): T = try {
        block()
    } catch (e: YamlParseException) {
        throw e
    } catch (e: RuntimeException) {
        throw YamlParseException("配置 YAML 无法解析：${describe(e)}", e)
    } catch (e: StackOverflowError) {
        throw YamlParseException("配置 YAML 无法解析：嵌套过深，或锚点引用了自己", e)
    }

    /** The reason with its position: `mapping values are not allowed here（第 3 行，第 9 列）`. */
    private fun describe(e: RuntimeException): String {
        val message = e.message.orEmpty()
        val reason = message.lineSequence().map(String::trim)
            .filter { it.isNotEmpty() && !it.startsWith("in reader") }
            .toList()
        val position = POSITION.findAll(message).lastOrNull()?.destructured
            ?.let { (line, column) -> "（第 $line 行，第 $column 列）" }.orEmpty()
        val problem = reason.firstOrNull { it.contains("not ") || it.contains("expected") || it.contains("found") }
            ?: reason.firstOrNull()
            ?: e.javaClass.simpleName
        return problem.take(200) + position
    }

    private val POSITION = Regex("line (\\d+), column (\\d+)")

    /**
     * YAML 1.2's JSON schema, except that `12e4` stays text. It is far more likely a REALITY short
     * id than a number, and as a number it would be written back as `120000.0`.
     */
    private object ProfileSchema : Schema {
        private val json = JsonSchema()
        private val cachedResolver: ScalarResolver = run {
            val resolver = json.scalarResolver
            ScalarResolver { value, implicit ->
                val tag = resolver.resolve(value, implicit)
                if (tag == Tag.FLOAT && '.' !in value) Tag.STR else tag
            }
        }

        override fun getScalarResolver(): ScalarResolver = cachedResolver

        override fun getSchemaTagConstructors(): Map<Tag, ConstructNode> = json.schemaTagConstructors
    }
}

private val HEX_LOWER = charArrayOf('0', '1', '2', '3', '4', '5', '6', '7', '8', '9', 'a', 'b', 'c', 'd', 'e', 'f')

internal fun bytesToHexLower(bytes: ByteArray): String {
    val chars = CharArray(bytes.size * 2)
    for (i in bytes.indices) {
        val v = bytes[i].toInt() and 0xFF
        chars[i * 2] = HEX_LOWER[v ushr 4]
        chars[i * 2 + 1] = HEX_LOWER[v and 0x0F]
    }
    return String(chars)
}

/**
 * Zero-allocation single-pass scan checking whether [yaml] is a plain block-style top-level
 * mapping without an existing top-level [key] (plain or quoted), document-end markers, or
 * top-level merge/complex keys, so a new top-level block can be safely appended without invoking
 * SnakeYAML.
 */
internal fun canAppendTopLevelSectionWithoutParsing(yaml: String, key: String): Boolean {
    val len = yaml.length
    if (len == 0 || yaml[0] == '\uFEFF') return false
    var sawContent = false
    var lineStart = 0
    while (lineStart < len) {
        val nl = yaml.indexOf('\n', lineStart)
        val rawEnd = if (nl < 0) len else nl
        // Classic CR-only line endings fall back to the full parser/normalizer.
        for (k in lineStart until rawEnd) {
            if (yaml[k] == '\r' && k != rawEnd - 1) return false
        }
        val lineEnd = if (rawEnd > lineStart && yaml[rawEnd - 1] == '\r') rawEnd - 1 else rawEnd

        var firstNonWs = lineStart
        while (firstNonWs < lineEnd && (yaml[firstNonWs] == ' ' || yaml[firstNonWs] == '\t')) {
            firstNonWs++
        }
        if (firstNonWs < lineEnd && yaml[firstNonWs] != '#') {
            if (firstNonWs == lineStart) {
                if (yaml[lineStart] == '%') return false
                if (matchesDocumentMarker(yaml, lineStart, lineEnd, "...")) return false
                if (matchesDocumentMarker(yaml, lineStart, lineEnd, "---")) {
                    if (sawContent) return false
                    var after = lineStart + 3
                    while (after < lineEnd && (yaml[after] == ' ' || yaml[after] == '\t')) after++
                    if (after < lineEnd && yaml[after] != '#') return false
                    lineStart = if (nl < 0) len else nl + 1
                    continue
                }
            }
            if (!sawContent) {
                sawContent = true
                val first = yaml[firstNonWs]
                if (
                    firstNonWs > lineStart ||
                    first == '{' || first == '[' || first == '-' ||
                    first == '"' || first == '\'' ||
                    first == '|' || first == '>' ||
                    first == '&' || first == '*' || first == '!' ||
                    first == '?' || first == '@' || first == '`'
                ) {
                    return false
                }
                if (!hasUnquotedMappingColon(yaml, lineStart, lineEnd)) {
                    return false
                }
            }
            if (firstNonWs == lineStart) {
                val ch = yaml[lineStart]
                if (ch == '?' || matchesTopLevelKey(yaml, lineStart, lineEnd, "<<")) return false
                if (matchesTopLevelKey(yaml, lineStart, lineEnd, key)) return false
                if ((ch == '"' || ch == '\'') && matchesQuotedTopLevelKey(yaml, lineStart, lineEnd, key, ch)) {
                    return false
                }
            }
        }
        lineStart = if (nl < 0) len else nl + 1
    }
    return sawContent
}

internal fun appendTopLevelBlock(yaml: String, block: String): String {
    val endsWithNewline = yaml.endsWith('\n')
    val contentEnd = if (endsWithNewline) yaml.length - 1 else yaml.length
    val lastNewline = yaml.lastIndexOf('\n', contentEnd - 1)
    var lastLineBlank = true
    for (i in (lastNewline + 1) until contentEnd) {
        val c = yaml[i]
        if (c != ' ' && c != '\t' && c != '\r') {
            lastLineBlank = false
            break
        }
    }
    val extra = (if (endsWithNewline) 0 else 1) + (if (lastLineBlank) 0 else 1) + block.length + 1
    return buildString(yaml.length + extra) {
        append(yaml)
        if (!endsWithNewline) append('\n')
        if (!lastLineBlank) append('\n')
        append(block)
        append('\n')
    }
}

/**
 * Replaces a top-level [key] block (matching both plain `key:` and quoted `"key":` / `'key':`
 * headers), or appends it when [key] is absent from [parsedRoot]. If [key] is present in
 * [parsedRoot] without a replaceable block header (for example, inside a flow-style root mapping
 * or top-level merge), returns [yaml] unchanged so duplicate keys are never emitted.
 */
internal fun replaceTopLevelSectionSafe(
    yaml: String,
    key: String,
    block: List<String>,
    parsedRoot: Map<String, Any?>,
): String {
    val lines = YamlBlocks.normalizeLines(yaml)
    var header = YamlBlocks.findTopLevelKey(lines, key)
    if (header == -1) {
        header = lines.indexOfFirst { line ->
            line.isNotEmpty() &&
                (
                    matchesTopLevelKey(line, 0, line.length, key) ||
                        ((line[0] == '"' || line[0] == '\'') && matchesQuotedTopLevelKey(line, 0, line.length, key, line[0]))
                    )
        }
    }
    if (header == -1) {
        if (key in parsedRoot) return yaml
        if (lines.isNotEmpty() && lines.last().isNotBlank()) lines.add("")
        lines.addAll(block)
    } else {
        lines.subList(header, YamlBlocks.findBlockEnd(lines, header)).clear()
        lines.addAll(header, block)
    }
    return YamlBlocks.join(lines)
}

/** True when `[start, end)` begins with an unquoted mapping key followed by `:` at EOL or before whitespace. */
private fun hasUnquotedMappingColon(yaml: String, start: Int, end: Int): Boolean {
    var i = start
    while (i < end) {
        val c = yaml[i]
        if (c == '#') return false
        if (c == ':') {
            if (i == start) return false
            val next = i + 1
            if (next == end || yaml[next] == ' ' || yaml[next] == '\t') return true
        }
        i++
    }
    return false
}

private fun matchesDocumentMarker(yaml: String, start: Int, end: Int, marker: String): Boolean {
    if (end - start < 3 || !yaml.regionMatches(start, marker, 0, 3)) return false
    if (end - start == 3) return true
    val next = yaml[start + 3]
    return next == ' ' || next == '\t' || next == '#'
}

private fun matchesTopLevelKey(yaml: String, start: Int, end: Int, key: String): Boolean {
    val afterKey = start + key.length
    if (afterKey >= end || !yaml.regionMatches(start, key, 0, key.length)) return false
    var pos = afterKey
    while (pos < end && (yaml[pos] == ' ' || yaml[pos] == '\t')) pos++
    if (pos >= end || yaml[pos] != ':') return false
    val afterColon = pos + 1
    return afterColon == end || yaml[afterColon].isWhitespace()
}

private fun matchesQuotedTopLevelKey(yaml: String, start: Int, end: Int, key: String, quote: Char): Boolean {
    val closeQuote = start + 1 + key.length
    if (closeQuote + 1 >= end) return false
    if (yaml[start] != quote || yaml[closeQuote] != quote) return false
    if (!yaml.regionMatches(start + 1, key, 0, key.length)) return false
    var pos = closeQuote + 1
    while (pos < end && (yaml[pos] == ' ' || yaml[pos] == '\t')) pos++
    if (pos >= end || yaml[pos] != ':') return false
    val afterColon = pos + 1
    return afterColon == end || yaml[afterColon].isWhitespace()
}
