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

    private val settings = LoadSettings.builder()
        .setCodePointLimit(CODE_POINT_LIMIT)
        .setMaxAliasesForCollections(10_000)
        .setSchema(ProfileSchema)
        .build()

    /** Throws [YamlParseException], and nothing else, for a document that cannot be read. */
    fun load(yaml: String): Any? = guarded { Load(settings).loadFromReader(SafeYamlReader(yaml)) }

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

        override fun getScalarResolver(): ScalarResolver {
            val resolver = json.scalarResolver
            return ScalarResolver { value, implicit ->
                val tag = resolver.resolve(value, implicit)
                if (tag == Tag.FLOAT && '.' !in value) Tag.STR else tag
            }
        }

        override fun getSchemaTagConstructors(): Map<Tag, ConstructNode> = json.schemaTagConstructors
    }
}
