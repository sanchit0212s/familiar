package dev.familiar.core

import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonNull
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.buildJsonArray
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.contentOrNull
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import kotlinx.serialization.json.put
import kotlinx.serialization.json.putJsonArray
import kotlinx.serialization.json.putJsonObject
import java.util.Base64

/** What a tool hands back: text, and optionally one image. */
class ToolResult(
    val text: String,
    val image: ByteArray? = null,
    val imageMime: String = "image/jpeg",
    val isError: Boolean = false,
)

class ToolDef(
    val name: String,
    val description: String,
    val schema: JsonObject,
    /** True when the tool only looks and never changes anything on the phone. */
    val readOnly: Boolean,
    val run: (JsonObject) -> ToolResult,
)

/**
 * A minimal MCP server: JSON-RPC in, JSON-RPC out, no sessions and no streaming.
 * It is transport-free; the HTTP server and the relay client both feed it strings.
 */
class McpServer(
    private val name: String,
    private val version: String,
    private val instructions: String,
    private val tools: List<ToolDef>,
    /** Asked before every tool call; a non-null answer refuses the call with that message. */
    private val gate: () -> String? = { null },
    /**
     * Told the moment a tool is about to run: name and arguments. Not called for a call the
     * gate refused. Every start is followed by exactly one observer call for the same tool.
     */
    private val start: (String, JsonObject) -> Unit = { _, _ -> },
    /** Told about every tool call after it ran: name, arguments, whether it failed, milliseconds taken. */
    private val observer: (String, JsonObject, Boolean, Long) -> Unit = { _, _, _, _ -> },
) {
    private val byName = tools.associateBy { it.name }

    /** Tools change one shared phone, so they run one at a time. */
    private val toolLock = Any()

    /** Returns the response body, or null when nothing is owed (notifications). */
    fun handle(body: String): String? {
        val parsed = try {
            Json.parseToJsonElement(body)
        } catch (e: Exception) {
            return error(JsonNull, -32700, "Parse error").toString()
        }
        if (parsed is JsonArray) {
            val replies = parsed.mapNotNull { handleOne(it) }
            return if (replies.isEmpty()) null else JsonArray(replies).toString()
        }
        return handleOne(parsed)?.toString()
    }

    private fun handleOne(message: JsonElement): JsonObject? {
        val obj = message as? JsonObject ?: return error(JsonNull, -32600, "Invalid request")
        val id = obj["id"]
        val method = (obj["method"] as? JsonPrimitive)?.contentOrNull
        if (method == null) {
            // A response to something we never asked: nothing to say.
            return if (id == null) null else error(id, -32600, "Invalid request")
        }
        if (id == null || id is JsonNull) return null // notification
        val params = obj["params"] as? JsonObject ?: JsonObject(emptyMap())
        return try {
            when (method) {
                "initialize" -> result(id, initialize(params))
                "ping" -> result(id, JsonObject(emptyMap()))
                "tools/list" -> result(id, listTools())
                "tools/call" -> result(id, callTool(params))
                "resources/list" -> result(id, buildJsonObject { putJsonArray("resources") {} })
                "prompts/list" -> result(id, buildJsonObject { putJsonArray("prompts") {} })
                else -> error(id, -32601, "Method not found: $method")
            }
        } catch (e: IllegalArgumentException) {
            error(id, -32602, e.message ?: "Invalid params")
        } catch (e: Exception) {
            error(id, -32603, e.message ?: e.javaClass.simpleName)
        }
    }

    private fun initialize(params: JsonObject): JsonObject {
        val asked = (params["protocolVersion"] as? JsonPrimitive)?.contentOrNull
        val agreed = if (asked != null && asked in SUPPORTED_VERSIONS) asked else SUPPORTED_VERSIONS.first()
        return buildJsonObject {
            put("protocolVersion", agreed)
            putJsonObject("capabilities") { putJsonObject("tools") { put("listChanged", false) } }
            putJsonObject("serverInfo") {
                put("name", name)
                put("version", version)
            }
            put("instructions", instructions)
        }
    }

    private fun listTools(): JsonObject = buildJsonObject {
        putJsonArray("tools") {
            for (tool in tools) {
                add(buildJsonObject {
                    put("name", tool.name)
                    put("description", tool.description)
                    put("inputSchema", tool.schema)
                    putJsonObject("annotations") {
                        put("readOnlyHint", tool.readOnly)
                        put("destructiveHint", !tool.readOnly)
                        put("openWorldHint", true)
                    }
                })
            }
        }
    }

    private fun callTool(params: JsonObject): JsonObject {
        val toolName = (params["name"] as? JsonPrimitive)?.contentOrNull
            ?: throw IllegalArgumentException("tools/call needs a name")
        val tool = byName[toolName] ?: throw IllegalArgumentException("Unknown tool: $toolName")
        val args = params["arguments"] as? JsonObject ?: JsonObject(emptyMap())
        val started = System.nanoTime()
        val refusal = gate()
        val outcome = if (refusal != null) ToolResult(refusal, isError = true) else try {
            synchronized(toolLock) {
                // Inside the lock, so "started" means running now, not queued behind another tool.
                try { start(toolName, args) } catch (_: Throwable) {}
                tool.run(args)
            }
        } catch (e: Throwable) {
            // Tool failures go back as results the model can read and react to.
            ToolResult(e.message ?: e.javaClass.simpleName, isError = true)
        }
        try { observer(toolName, args, outcome.isError, (System.nanoTime() - started) / 1_000_000) } catch (_: Throwable) {}
        return buildJsonObject {
            put("content", buildJsonArray {
                if (outcome.text.isNotEmpty() || outcome.image == null) {
                    add(buildJsonObject {
                        put("type", "text")
                        put("text", outcome.text)
                    })
                }
                if (outcome.image != null) {
                    add(buildJsonObject {
                        put("type", "image")
                        put("data", Base64.getEncoder().encodeToString(outcome.image))
                        put("mimeType", outcome.imageMime)
                    })
                }
            })
            put("isError", outcome.isError)
        }
    }

    private fun result(id: JsonElement, value: JsonObject) = buildJsonObject {
        put("jsonrpc", "2.0")
        put("id", id)
        put("result", value)
    }

    private fun error(id: JsonElement, code: Int, message: String) = buildJsonObject {
        put("jsonrpc", "2.0")
        put("id", id)
        putJsonObject("error") {
            put("code", code)
            put("message", message)
        }
    }

    companion object {
        /** Newest first; the first entry is offered when a client asks for one we do not know. */
        val SUPPORTED_VERSIONS = listOf("2025-11-25", "2025-06-18", "2025-03-26", "2024-11-05")
    }
}

// Small helpers for reading tool arguments.

fun JsonObject.str(key: String): String? = (this[key] as? JsonPrimitive)?.contentOrNull

fun JsonObject.need(key: String): String = str(key) ?: throw IllegalArgumentException("Missing argument: $key")

fun JsonObject.int(key: String): Int? = (this[key] as? JsonPrimitive)?.contentOrNull?.toDoubleOrNull()?.toInt()

fun JsonObject.bool(key: String, default: Boolean = false): Boolean =
    (this[key] as? JsonPrimitive)?.contentOrNull?.toBooleanStrictOrNull() ?: default

fun JsonObject.obj(key: String): JsonObject? = this[key] as? JsonObject

/** Reads an [x, y] pair. */
fun JsonObject.point(key: String): Pair<Int, Int>? {
    val array = this[key] as? JsonArray ?: return null
    if (array.size != 2) throw IllegalArgumentException("$key must be [x, y]")
    return array[0].jsonPrimitive.content.toDouble().toInt() to array[1].jsonPrimitive.content.toDouble().toInt()
}

@Suppress("unused")
internal fun JsonElement.asObject(): JsonObject = jsonObject
