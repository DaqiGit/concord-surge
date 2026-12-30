package io.concordsurge.core.controller

import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonNull
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.booleanOrNull
import kotlinx.serialization.json.contentOrNull

internal val controllerJson: Json = Json {
    ignoreUnknownKeys = true
    encodeDefaults = true
    explicitNulls = true
}

internal val prettyControllerJson: Json = Json {
    ignoreUnknownKeys = true
    encodeDefaults = true
    explicitNulls = true
    prettyPrint = true
}

/** A failure the caller of the API can act on; anything else is reported as `internal_error`. */
internal class ControllerException(
    val status: Int,
    val code: String,
    message: String,
    val details: JsonElement? = null,
) : Exception(message) {
    fun toJson(): JsonObject = buildMap<String, Any?> {
        put("code", code)
        put("message", message)
        if (details != null) put("details", details)
    }.let(::jsonMap)
}

internal fun invalidArgument(message: String) = ControllerException(400, "invalid_argument", message)

internal fun notFound(entity: String, name: String) = ControllerException(404, "not_found", "No $entity named $name")

internal fun jsonOf(vararg entries: Pair<String, Any?>): JsonObject =
    JsonObject(entries.associate { (key, value) -> key to jsonValueOf(value) })

internal fun jsonMap(map: Map<*, *>): JsonObject =
    JsonObject(map.entries.associate { (key, value) -> key.toString() to jsonValueOf(value) })

internal fun jsonValueOf(value: Any?): JsonElement = when (value) {
    null -> JsonNull
    is JsonElement -> value
    is String -> JsonPrimitive(value)
    is Number -> JsonPrimitive(value)
    is Boolean -> JsonPrimitive(value)
    is Iterable<*> -> JsonArray(value.map(::jsonValueOf))
    is Array<*> -> JsonArray(value.map(::jsonValueOf))
    is Map<*, *> -> jsonMap(value)
    else -> JsonPrimitive(value.toString())
}

internal fun JsonObject.present(key: String): JsonElement? = get(key)?.takeUnless { it is JsonNull }

internal fun JsonObject.text(key: String): String? =
    (present(key) as? JsonPrimitive)?.takeIf { it.isString || it.contentOrNull != null }?.contentOrNull

internal fun JsonObject.objectAt(key: String): JsonObject? = present(key) as? JsonObject

internal fun JsonObject.arrayAt(key: String): JsonArray? = present(key) as? JsonArray

internal fun JsonObject.flag(key: String): Boolean? =
    (present(key) as? JsonPrimitive)?.booleanOrNull

internal fun JsonArray?.texts(): List<String> =
    this?.mapNotNull { item -> (item as? JsonPrimitive)?.contentOrNull }.orEmpty()

/** Arguments by their REST name. A query string only carries text, so numbers and booleans are read from text too. */
internal class ControllerArgs(val json: JsonObject) {
    fun has(key: String): Boolean = json.present(key) != null

    fun string(key: String): String? = json.present(key)?.let { value ->
        if (value !is JsonPrimitive) throw invalidArgument("$key must be a string")
        value.content
    }

    fun text(key: String): String? = string(key)?.takeIf { it.isNotBlank() }

    fun required(key: String): String = text(key) ?: throw invalidArgument("$key is required")

    fun boolean(key: String): Boolean? = string(key)?.let { value ->
        value.lowercase().toBooleanStrictOrNull() ?: throw invalidArgument("$key must be true or false")
    }

    fun integer(key: String): Int? = string(key)?.let { value ->
        value.toBigDecimalOrNull()?.let { runCatching { it.intValueExact() }.getOrNull() }
            ?: throw invalidArgument("$key must be an integer")
    }

    fun long(key: String): Long? = string(key)?.let { value ->
        value.toBigDecimalOrNull()?.let { runCatching { it.longValueExact() }.getOrNull() }
            ?: throw invalidArgument("$key must be an integer")
    }

    fun limit(default: Int, max: Int): Int = (integer("limit") ?: default).coerceIn(1, max)

    fun strings(key: String): List<String>? = json.present(key)?.let { value ->
        when {
            value is JsonArray && value.all { it is JsonPrimitive } -> value.map { (it as JsonPrimitive).content }
            value is JsonPrimitive -> value.content.split(',').map(String::trim).filter(String::isNotEmpty)
            else -> throw invalidArgument("$key must be a list of strings")
        }
    }

    fun integers(key: String): List<Int>? = json.present(key)?.let { value ->
        when {
            value is JsonArray && value.all { it is JsonPrimitive } -> value.map { item ->
                (item as JsonPrimitive).content.toBigDecimalOrNull()
                    ?.let { runCatching { it.intValueExact() }.getOrNull() }
                    ?: throw invalidArgument("$key must contain integers")
            }
            value is JsonPrimitive -> {
                val raw = value.content.trim()
                if (raw.isEmpty()) emptyList()
                else raw.split(',').map(String::trim).filter(String::isNotEmpty).map { token ->
                    token.toIntOrNull() ?: throw invalidArgument("$key must contain integers")
                }
            }
            else -> throw invalidArgument("$key must be a list of integers")
        }
    }

    fun pick(vararg keys: String): MutableMap<String, JsonElement> = LinkedHashMap<String, JsonElement>().also { out ->
        keys.forEach { key -> json.present(key)?.let { out[key] = it } }
    }
}

internal fun snakeToCamel(name: String): String =
    name.split('_').let { parts ->
        parts.first() + parts.drop(1).joinToString("") { part -> part.replaceFirstChar(Char::uppercaseChar) }
    }
