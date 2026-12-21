// sharedUi/src/commonMain/kotlin/com/varuna/rustify/mcp/McpServer.kt
package com.varuna.rustify.mcp

import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonNull
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.buildJsonArray
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.contentOrNull
import kotlinx.serialization.json.jsonPrimitive
import kotlinx.serialization.json.put

/**
 * One tool an agent can call: its name, what it does in words an agent reads to choose it, the JSON
 * Schema of its arguments, and the call. [run] answers a JSON value (sent back both as text and as
 * structured content) or throws [McpToolError] for a refusal the agent should read.
 */
class McpTool(
    val name: String,
    val description: String,
    val inputSchema: JsonObject,
    val readOnly: Boolean = false,
    val run: suspend (JsonObject) -> JsonElement,
)

/** A tool's refusal in words, answered as a result with `isError` rather than a protocol error. */
class McpToolError(message: String) : Exception(message)

/**
 * The Model Context Protocol's server side (JSON-RPC 2.0), for whatever carries the messages: the
 * desktop's loopback HTTP endpoint and its stdio bridge (docs `serie-4.x/34`). It knows `initialize`,
 * `ping`, `tools/list` and `tools/call`; notifications are taken and answered with nothing.
 *
 * One message in, at most one out: [handle] returns `null` for a notification. Batches were dropped
 * from the protocol in 2025-06-18 and are answered with an error rather than guessed at.
 */
class McpServer(
    private val name: String,
    private val version: String,
    private val tools: List<McpTool>,
    private val instructions: String? = null,
) {
    private val byName = tools.associateBy { it.name }

    suspend fun handle(message: String): String? {
        val parsed = runCatching { json.parseToJsonElement(message) }.getOrNull()
            ?: return error(JsonNull, PARSE_ERROR, "Parse error")
        if (parsed !is JsonObject) return error(JsonNull, INVALID_REQUEST, "Expected one JSON-RPC object")
        val id = parsed["id"]
        val method = (parsed["method"] as? JsonPrimitive)?.contentOrNull
        if (method == null) {
            // A response to something this server never asks (it sends no requests): nothing to say.
            return if (id == null) null else error(id, INVALID_REQUEST, "Missing method")
        }
        if (id == null || id is JsonNull) return null // a notification: initialized, cancelled, …
        val params = parsed["params"] as? JsonObject ?: JsonObject(emptyMap())
        return when (method) {
            "initialize" -> result(id, initialize(params))
            "ping" -> result(id, JsonObject(emptyMap()))
            "tools/list" -> result(id, buildJsonObject { put("tools", toolList()) })
            "tools/call" -> call(id, params)
            else -> error(id, METHOD_NOT_FOUND, "Method not found: $method")
        }
    }

    private fun initialize(params: JsonObject): JsonObject {
        val asked = (params["protocolVersion"] as? JsonPrimitive)?.contentOrNull
        return buildJsonObject {
            put("protocolVersion", if (asked in SUPPORTED_VERSIONS) asked else SUPPORTED_VERSIONS.first())
            put("capabilities", buildJsonObject { put("tools", buildJsonObject { put("listChanged", false) }) })
            put("serverInfo", buildJsonObject {
                put("name", name)
                put("title", "Rustify")
                put("version", version)
            })
            instructions?.let { put("instructions", it) }
        }
    }

    private fun toolList(): JsonArray = buildJsonArray {
        tools.forEach { tool ->
            add(buildJsonObject {
                put("name", tool.name)
                put("description", tool.description)
                put("inputSchema", tool.inputSchema)
                put("annotations", buildJsonObject {
                    put("readOnlyHint", tool.readOnly)
                    put("destructiveHint", false)
                    put("openWorldHint", false)
                })
            })
        }
    }

    private suspend fun call(id: JsonElement, params: JsonObject): String {
        val toolName = params["name"]?.jsonPrimitive?.contentOrNull
            ?: return error(id, INVALID_PARAMS, "tools/call needs a name")
        val tool = byName[toolName] ?: return error(id, INVALID_PARAMS, "Unknown tool: $toolName")
        val args = params["arguments"] as? JsonObject ?: JsonObject(emptyMap())
        val answer = try {
            val value = tool.run(args)
            buildJsonObject {
                put("content", textContent(json.encodeToString(JsonElement.serializer(), value)))
                if (value is JsonObject) put("structuredContent", value)
                put("isError", false)
            }
        } catch (e: McpToolError) {
            failure(e.message ?: "refused")
        } catch (e: kotlinx.coroutines.CancellationException) {
            throw e
        } catch (e: Exception) {
            failure("${tool.name} failed: ${e.message ?: e::class.simpleName}")
        }
        return result(id, answer)
    }

    private fun failure(message: String) = buildJsonObject {
        put("content", textContent(message))
        put("isError", true)
    }

    private fun textContent(text: String) = buildJsonArray {
        add(buildJsonObject {
            put("type", "text")
            put("text", text)
        })
    }

    private fun result(id: JsonElement, value: JsonElement): String = json.encodeToString(
        JsonElement.serializer(),
        buildJsonObject {
            put("jsonrpc", "2.0")
            put("id", id)
            put("result", value)
        },
    )

    private fun error(id: JsonElement, code: Int, message: String): String = json.encodeToString(
        JsonElement.serializer(),
        buildJsonObject {
            put("jsonrpc", "2.0")
            put("id", id)
            put("error", buildJsonObject {
                put("code", code)
                put("message", message)
            })
        },
    )

    companion object {
        /** Newest first: the first is what a client asking for something else is offered. */
        val SUPPORTED_VERSIONS = listOf("2025-06-18", "2025-03-26", "2024-11-05")

        const val PARSE_ERROR = -32700
        const val INVALID_REQUEST = -32600
        const val METHOD_NOT_FOUND = -32601
        const val INVALID_PARAMS = -32602

        private val json = Json { encodeDefaults = true }
    }
}
