package io.concordsurge.core.controller

import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonNull
import kotlinx.serialization.json.JsonObject

private val protocolVersions = setOf("2024-11-05", "2025-03-26")
private const val LATEST_PROTOCOL = "2025-03-26"

private const val INVALID_REQUEST = -32600
private const val METHOD_NOT_FOUND = -32601
private const val INVALID_PARAMS = -32602

/** The stateless half of MCP's Streamable HTTP: every answer is one JSON body, and no stream is offered. */
internal class ControllerMcp(
    private val tools: List<ControllerTool> = controllerTools,
    private val run: suspend (ControllerTool, ControllerArgs) -> JsonElement,
) {
    /** Null where [message] holds only notifications, which take no answer. */
    suspend fun answer(message: JsonElement): JsonElement? {
        if (message !is JsonArray) return answerOne(message)
        if (message.isEmpty()) return mcpFailure(JsonNull, INVALID_REQUEST, "The batch is empty")
        val answers = message.mapNotNull { answerOne(it) }
        return answers.takeIf { it.isNotEmpty() }?.let(::JsonArray)
    }

    private suspend fun answerOne(message: JsonElement): JsonObject? {
        val request = message as? JsonObject
        val method = request?.text("method")
        if (request == null || method == null) {
            if (request != null && (request.containsKey("result") || request.containsKey("error"))) return null
            return mcpFailure(JsonNull, INVALID_REQUEST, "Not a JSON-RPC 2.0 request")
        }
        val id = request.present("id") ?: return null
        val params = request.objectAt("params") ?: JsonObject(emptyMap())
        return when (method) {
            "initialize" -> success(id, initialize(params))
            "ping" -> success(id, JsonObject(emptyMap()))
            "tools/list" -> success(id, jsonOf("tools" to tools.map(ControllerTool::describe)))
            "tools/call" -> call(id, params)
            else -> mcpFailure(id, METHOD_NOT_FOUND, "Method not found: $method")
        }
    }

    private fun initialize(params: JsonObject): JsonObject = jsonOf(
        "protocolVersion" to (params.text("protocolVersion")?.takeIf(protocolVersions::contains) ?: LATEST_PROTOCOL),
        "capabilities" to mapOf("tools" to emptyMap<String, Any>()),
        "serverInfo" to mapOf("name" to "concord-surge-mcp", "version" to CONTROLLER_VERSION),
        "instructions" to controllerInstructions,
    )

    private suspend fun call(id: JsonElement, params: JsonObject): JsonObject {
        val name = params.text("name")
        val tool = tools.find { it.name == name }
            ?: return mcpFailure(id, INVALID_PARAMS, "Unknown tool: $name")
        val arguments = when (val given = params.present("arguments")) {
            null -> JsonObject(emptyMap())
            is JsonObject -> given
            else -> return mcpFailure(id, INVALID_PARAMS, "arguments must be an object")
        }
        return try {
            success(id, content(run(tool, restArguments(arguments)), isError = false))
        } catch (error: ControllerException) {
            success(id, content(error.toJson(), isError = true))
        }
    }

    private fun content(payload: JsonElement, isError: Boolean): JsonObject = jsonOf(
        "content" to listOf(
            mapOf(
                "type" to "text",
                "text" to prettyControllerJson.encodeToString(JsonElement.serializer(), payload),
            ),
        ),
        "isError" to isError,
    )

    private fun success(id: JsonElement, result: JsonObject): JsonObject =
        jsonOf("jsonrpc" to "2.0", "id" to id, "result" to result)
}

internal fun mcpFailure(id: JsonElement, code: Int, message: String): JsonObject =
    jsonOf("jsonrpc" to "2.0", "id" to id, "error" to mapOf("code" to code, "message" to message))

/** Only the argument names differ from REST; what `headers` or `patch` hold inside keeps its keys. */
internal fun restArguments(arguments: JsonObject): ControllerArgs {
    if (arguments.isEmpty()) return ControllerArgs(arguments)
    val normalized = LinkedHashMap<String, JsonElement>(arguments.size)
    // First insert converted snake_case keys, then overwrite with explicit camelCase keys so camelCase always wins.
    for ((key, value) in arguments.entries) {
        val camel = snakeToCamel(key)
        if (camel != key) {
            normalized.putIfAbsent(camel, value)
        }
    }
    for ((key, value) in arguments.entries) {
        if (snakeToCamel(key) == key) {
            normalized[key] = value
        }
    }
    return ControllerArgs(JsonObject(normalized))
}
