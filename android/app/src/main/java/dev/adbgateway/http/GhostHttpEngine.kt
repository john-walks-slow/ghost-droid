package dev.adbgateway.http

import dev.adbgateway.config.GatewayConfig
import dev.adbgateway.log.AuditLogStore
import dev.adbgateway.rpc.DeviceRpcDispatcher
import dev.adbgateway.rpc.RpcSurface
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonNull
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.addJsonObject
import kotlinx.serialization.json.booleanOrNull
import kotlinx.serialization.json.buildJsonArray
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.contentOrNull
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import kotlinx.serialization.json.put
import kotlinx.serialization.json.putJsonObject
import java.net.URLDecoder
import java.util.Locale
import java.util.UUID

data class EngineHttpRequest(
    val method: String,
    val path: String,
    val query: String = "",
    val headers: Map<String, String> = emptyMap(),
    val body: String = "",
    /** "lan" when served directly over local TCP, "hub" when proxied over Reverse WSS. */
    val transport: String = "lan"
)

data class EngineHttpResponse(
    val status: Int,
    val reason: String,
    val contentType: String = "application/json; charset=utf-8",
    val body: String = "",
    val headers: Map<String, String> = emptyMap()
)

/**
 * Single source of truth for GhostDroid's MCP Streamable HTTP (JSON-RPC 2.0) and REST API v1 protocol layer.
 * Used identically by:
 *   1) Direct LAN HTTP server (LanMcpServer)
 *   2) Remote Hub HTTP-over-WSS transparent proxy (WssAgentClient -> Cloudflare/Node Hub)
 *
 * Always reads live GatewayConfig via [configProvider] so toggles (MCP, REST API, capabilities)
 * take effect immediately with zero restart required.
 */
class GhostHttpEngine(
    private val configProvider: () -> GatewayConfig,
    private val dispatcher: DeviceRpcDispatcher,
    private val appVersion: String,
    private val auditLog: AuditLogStore? = null
) {
    private val json = Json { ignoreUnknownKeys = true; encodeDefaults = true }

    suspend fun handle(req: EngineHttpRequest): EngineHttpResponse {
        val method = req.method.uppercase(Locale.US)
        val path = req.path.substringBefore("?")
        val cfg = configProvider()
        val isLan = req.transport == "lan"

        return when {
            method == "OPTIONS" && (path == "/mcp" || path == "/files" || path == "/api/v1" || path.startsWith("/api/v1/")) -> {
                EngineHttpResponse(status = 204, reason = "No Content", contentType = "text/plain", body = "")
            }

            method == "GET" && path == "/health" -> {
                val body = buildJsonObject {
                    put("ok", true)
                    put("mode", if (isLan) "lan_direct" else "hub_proxy")
                    put("device_name", cfg.deviceName.ifBlank { "android" })
                    put("version", appVersion)
                    put("api_enabled", cfg.apiServerEnabled)
                    put("mcp_enabled", cfg.mcpServerEnabled && (!isLan || cfg.lanEnabled))
                }.toString()
                jsonResponse(200, "OK", body)
            }

            method == "GET" && path == "/api/v1/health" -> {
                val body = buildJsonObject {
                    put("ok", true)
                    put("service", if (isLan) "ghostdroid-lan" else "ghostdroid-device")
                    put("device", cfg.deviceName.ifBlank { "android" })
                    put("version", appVersion)
                    put("api_enabled", cfg.apiServerEnabled)
                    put("mcp_enabled", cfg.mcpServerEnabled && (!isLan || cfg.lanEnabled))
                }.toString()
                jsonResponse(200, "OK", body)
            }

            method == "GET" && path == "/api/v1/tools" -> {
                if (!cfg.apiServerEnabled) return apiDisabledResponse()
                val body = buildJsonObject {
                    put("ok", true)
                    put("device", cfg.deviceName.ifBlank { "android" })
                    put("tools", dispatcher.listMcpToolDefinitions(RpcSurface.REST_API))
                }.toString()
                jsonResponse(200, "OK", body)
            }

            method == "POST" && path.startsWith("/api/v1/tools/") -> {
                if (!cfg.apiServerEnabled) return apiDisabledResponse()
                val rawTool = path.removePrefix("/api/v1/tools/")
                val toolName = runCatching { URLDecoder.decode(rawTool, "UTF-8") }.getOrDefault(rawTool).trim()
                if (toolName.isEmpty() || toolName.contains('/')) {
                    return restError(400, "Bad Request", "INVALID_TOOL_NAME", "Invalid tool name in path.")
                }
                handleRestToolCall(cfg, toolName, req.body)
            }

            (method == "POST" || method == "GET" || method == "DELETE") && path == "/mcp" -> {
                val mcpAllowed = cfg.mcpServerEnabled && (!isLan || cfg.lanEnabled)
                if (!mcpAllowed) {
                    val body = buildJsonObject {
                        put("error", "MCP endpoint is disabled in GhostDroid settings")
                        put("code", "MCP_DISABLED")
                    }.toString()
                    return jsonResponse(503, "Service Unavailable", body)
                }
                val sessionId = req.headers.entries
                    .firstOrNull { it.key.equals("mcp-session-id", ignoreCase = true) }
                    ?.value?.takeIf { it.isNotBlank() }
                    ?: UUID.randomUUID().toString()
                val mcpHeaders = mapOf("Mcp-Session-Id" to sessionId)

                when (method) {
                    "DELETE" -> EngineHttpResponse(
                        status = 204,
                        reason = "No Content",
                        contentType = "text/plain",
                        body = "",
                        headers = mcpHeaders
                    )
                    "GET" -> jsonResponse(
                        405,
                        "Method Not Allowed",
                        buildJsonObject { put("error", "Use POST /mcp for JSON-RPC requests") }.toString(),
                        headers = mcpHeaders
                    )
                    else -> handleMcpJsonRpc(req.body, mcpHeaders)
                }
            }

            else -> restError(404, "Not Found", "NOT_FOUND", "Endpoint not found: $method $path")
        }
    }

    private suspend fun handleRestToolCall(cfg: GatewayConfig, toolName: String, bodyStr: String): EngineHttpResponse {
        val params = if (bodyStr.isBlank()) {
            JsonObject(emptyMap())
        } else {
            val parsed = runCatching { json.parseToJsonElement(bodyStr) }.getOrNull()
            val obj = runCatching { parsed?.jsonObject }.getOrNull()
            if (obj == null) {
                return restError(400, "Bad Request", "INVALID_JSON", "Request body must be a JSON object.")
            }
            obj
        }

        return try {
            val result = dispatcher.dispatch(toolName, params, RpcSurface.REST_API)
            val resultObj = runCatching { result.jsonObject }.getOrNull()
            if (resultObj?.get("ok")?.jsonPrimitive?.booleanOrNull == false) {
                val errCode = resultObj["error"]?.jsonPrimitive?.contentOrNull ?: "TOOL_ERROR"
                val errMsg = resultObj["message"]?.jsonPrimitive?.contentOrNull ?: errCode
                val (status, reason) = mapErrorCodeToHttp(errCode)
                return restError(status, reason, errCode, errMsg)
            }
            val resp = buildJsonObject {
                put("ok", true)
                put("device", cfg.deviceName.ifBlank { "android" })
                put("tool", toolName)
                put("result", result)
            }.toString()
            jsonResponse(200, "OK", resp)
        } catch (t: Throwable) {
            auditLog?.add("ERR", "REST $toolName: ${t.message}", isError = true)
            val errCode = classifyThrowable(t)
            val (status, reason) = mapErrorCodeToHttp(errCode)
            restError(status, reason, errCode, t.message ?: t.javaClass.simpleName)
        }
    }

    private suspend fun handleMcpJsonRpc(bodyStr: String, mcpHeaders: Map<String, String>): EngineHttpResponse {
        val reqObj = runCatching { json.parseToJsonElement(bodyStr).jsonObject }.getOrNull()
            ?: return jsonResponse(
                400,
                "Bad Request",
                jsonRpcError(JsonNull, -32700, "Parse error"),
                headers = mcpHeaders
            )

        val id = reqObj["id"]
        val method = reqObj["method"]?.jsonPrimitive?.contentOrNull.orEmpty()
        val params = runCatching { reqObj["params"]?.jsonObject }.getOrNull() ?: JsonObject(emptyMap())

        // All JSON-RPC notifications (no id, or notifications/*) return 202 Accepted per MCP Streamable HTTP
        if (method.startsWith("notifications/") && (id == null || id is JsonNull)) {
            return EngineHttpResponse(
                status = 202,
                reason = "Accepted",
                contentType = "application/json; charset=utf-8",
                body = "",
                headers = mcpHeaders
            )
        }

        val respBody: String = when (method) {
            "initialize" -> {
                val requestedVersion = params["protocolVersion"]?.jsonPrimitive?.contentOrNull
                val negotiated = if (requestedVersion != null && requestedVersion in SUPPORTED_PROTOCOL_VERSIONS) {
                    requestedVersion
                } else {
                    DEFAULT_PROTOCOL_VERSION
                }
                val result = buildJsonObject {
                    put("protocolVersion", negotiated)
                    putJsonObject("capabilities") {
                        putJsonObject("tools") {}
                    }
                    putJsonObject("serverInfo") {
                        put("name", "ghostdroid")
                        put("version", appVersion)
                    }
                    put("instructions", MCP_INSTRUCTIONS)
                }
                jsonRpcResult(id, result)
            }

            "ping" -> jsonRpcResult(id, JsonObject(emptyMap()))

            "tools/list" -> {
                val result = buildJsonObject {
                    put("tools", dispatcher.listMcpToolDefinitions(RpcSurface.MCP))
                }
                jsonRpcResult(id, result)
            }

            "tools/call" -> {
                val toolName = params["name"]?.jsonPrimitive?.contentOrNull.orEmpty()
                val args = runCatching { params["arguments"]?.jsonObject }.getOrNull() ?: JsonObject(emptyMap())
                if (toolName.isBlank()) {
                    jsonRpcError(id, -32602, "Missing tool name")
                } else {
                    try {
                        val toolResult = dispatcher.dispatch(toolName, args, RpcSurface.MCP)
                        val mcpResult = formatToolResultAsMcp(toolResult)
                        jsonRpcResult(id, mcpResult)
                    } catch (t: Throwable) {
                        val errResult = buildJsonObject {
                            put("isError", true)
                            put("content", buildJsonArray {
                                addJsonObject {
                                    put("type", "text")
                                    put("text", t.message ?: t.javaClass.simpleName)
                                }
                            })
                        }
                        jsonRpcResult(id, errResult)
                    }
                }
            }

            else -> jsonRpcError(id, -32601, "Method not found: $method")
        }

        return jsonResponse(200, "OK", respBody, headers = mcpHeaders)
    }

    /**
     * Unified native MCP image-block unpacker across ALL tools (observe, screenshot, camera, etc.).
     * Extracts screenshotBase64 / dataBase64 / base64 / imageBase64 into a native MCP image content block
     * while keeping compact metadata in the text block.
     */
    internal fun formatToolResultAsMcp(result: JsonElement): JsonObject {
        val obj = runCatching { result.jsonObject }.getOrNull()
        val isErr = obj?.get("ok")?.jsonPrimitive?.booleanOrNull == false

        var imgB64: String? = null
        var imgMime = "image/webp"
        var stripKey: String? = null
        var stripMimeKey: String? = null

        if (obj != null) {
            when {
                !obj["screenshotBase64"]?.jsonPrimitive?.contentOrNull.isNullOrBlank() -> {
                    imgB64 = obj["screenshotBase64"]!!.jsonPrimitive.contentOrNull
                    imgMime = obj["screenshotMime"]?.jsonPrimitive?.contentOrNull ?: "image/webp"
                    stripKey = "screenshotBase64"
                    stripMimeKey = "screenshotMime"
                }
                !obj["dataBase64"]?.jsonPrimitive?.contentOrNull.isNullOrBlank() -> {
                    imgB64 = obj["dataBase64"]!!.jsonPrimitive.contentOrNull
                    imgMime = obj["mimeType"]?.jsonPrimitive?.contentOrNull ?: "image/webp"
                    stripKey = "dataBase64"
                }
                !obj["base64"]?.jsonPrimitive?.contentOrNull.isNullOrBlank() -> {
                    imgB64 = obj["base64"]!!.jsonPrimitive.contentOrNull
                    imgMime = obj["mime_type"]?.jsonPrimitive?.contentOrNull
                        ?: obj["mimeType"]?.jsonPrimitive?.contentOrNull
                        ?: "image/jpeg"
                    stripKey = "base64"
                }
                !obj["imageBase64"]?.jsonPrimitive?.contentOrNull.isNullOrBlank() -> {
                    imgB64 = obj["imageBase64"]!!.jsonPrimitive.contentOrNull
                    imgMime = obj["mimeType"]?.jsonPrimitive?.contentOrNull ?: "image/jpeg"
                    stripKey = "imageBase64"
                }
            }
        }

        val content = buildJsonArray {
            if (obj != null && stripKey != null) {
                val metaOnly = buildJsonObject {
                    obj.forEach { (k, v) ->
                        if (k != stripKey && k != stripMimeKey) put(k, v)
                    }
                }
                addJsonObject {
                    put("type", "text")
                    put("text", metaOnly.toString())
                }
                addJsonObject {
                    put("type", "image")
                    put("data", imgB64!!)
                    put("mimeType", imgMime)
                }
            } else {
                addJsonObject {
                    put("type", "text")
                    put("text", result.toString())
                }
            }
        }

        return buildJsonObject {
            put("content", content)
            put("isError", isErr)
        }
    }

    private fun classifyThrowable(t: Throwable): String {
        val msg = t.message.orEmpty()
        return when (t.javaClass.simpleName) {
            "ApiDisabledException" -> "API_DISABLED"
            "CapabilityDisabledException" -> "CAPABILITY_DISABLED"
            else -> when {
                msg.contains("API_DISABLED", ignoreCase = true) -> "API_DISABLED"
                msg.contains("CAPABILITY_DISABLED", ignoreCase = true) -> "CAPABILITY_DISABLED"
                msg.contains("Unknown RPC method", ignoreCase = true) ||
                    msg.contains("UNKNOWN_TOOL", ignoreCase = true) -> "UNKNOWN_TOOL"
                msg.contains("INVALID_PARAMS", ignoreCase = true) -> "INVALID_PARAMS"
                else -> "TOOL_ERROR"
            }
        }
    }

    private fun mapErrorCodeToHttp(code: String): Pair<Int, String> = when (code.uppercase(Locale.US)) {
        "API_DISABLED", "MCP_DISABLED" -> 503 to "Service Unavailable"
        "CAPABILITY_DISABLED", "PERMISSION_MISSING" -> 403 to "Forbidden"
        "UNKNOWN_TOOL", "NOT_FOUND" -> 404 to "Not Found"
        "INVALID_PARAMS", "INVALID_JSON", "INVALID_TOOL_NAME" -> 400 to "Bad Request"
        "TIMEOUT" -> 504 to "Gateway Timeout"
        else -> 422 to "Unprocessable Entity"
    }

    private fun apiDisabledResponse(): EngineHttpResponse = restError(
        503,
        "Service Unavailable",
        "API_DISABLED",
        "REST API server is disabled in GhostDroid settings."
    )

    private fun restError(status: Int, reason: String, code: String, message: String): EngineHttpResponse {
        val body = buildJsonObject {
            put("ok", false)
            putJsonObject("error") {
                put("code", code)
                put("message", message)
            }
        }.toString()
        return jsonResponse(status, reason, body)
    }

    private fun jsonResponse(
        status: Int,
        reason: String,
        body: String,
        headers: Map<String, String> = emptyMap()
    ): EngineHttpResponse = EngineHttpResponse(
        status = status,
        reason = reason,
        contentType = "application/json; charset=utf-8",
        body = body,
        headers = headers
    )

    private fun jsonRpcResult(id: JsonElement?, result: JsonElement): String = buildJsonObject {
        put("jsonrpc", "2.0")
        put("id", id ?: JsonNull)
        put("result", result)
    }.toString()

    private fun jsonRpcError(id: JsonElement?, code: Int, message: String): String = buildJsonObject {
        put("jsonrpc", "2.0")
        put("id", id ?: JsonNull)
        putJsonObject("error") {
            put("code", code)
            put("message", message)
        }
    }.toString()

    companion object {
        val SUPPORTED_PROTOCOL_VERSIONS = listOf("2025-06-18", "2025-03-26", "2024-11-05")
        const val DEFAULT_PROTOCOL_VERSION = "2025-03-26"
        const val MCP_INSTRUCTIONS =
            "GhostDroid v0.9.0 controls a real Android device via Shizuku (UID 2000). Follow a 3-tier strategy: (1) On Android 16+, check app_functions_list first and prefer app_functions_call for direct semantic actions; (2) Otherwise use off-screen virtual display by default (display='virtual') with observe + act/type/key/launch/display (actions return post-action snapshotId, uiDiff & nodes automatically under returnObservation='auto', and support type='batch' for multi-step chunks—no redundant observe needed after every action) so the user's main screen stays undisturbed; (3) Switch to display='main' only when observe reports secureSurface=true or explicitly requested. Unified tools (identical across LAN Direct and Remote Hub): UI (observe, act, type, key, launch, display), Media & Sensors (camera, audio, sensors), Comms & PIM (notifications, sms [list|wait|send], calls, calendar, alarm, contacts_search, clipboard, location_get), Files & System (file_transfer, shell, device_info, app_functions_list, app_functions_call). Zero-Base64 files: never pass large file bytes through MCP JSON; on LAN use PUT/GET /files?path=... with Bearer auth; on Remote Hub use /blob with file_transfer(action='download'|'upload'|'list'|'stat'|'delete'). Errors: on CAPABILITY_DISABLED or API_DISABLED, do not bypass via shell—tell the user which toggle to enable in GhostDroid; on HUMAN_TAKEOVER_ACTIVE, pause mutating actions until control is handed back."
    }
}
