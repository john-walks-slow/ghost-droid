package dev.adbgateway.lan

import android.content.Context
import android.net.nsd.NsdManager
import android.net.nsd.NsdServiceInfo
import dev.adbgateway.capabilities.FileTransferHelper
import dev.adbgateway.config.CapabilityId
import dev.adbgateway.config.GatewayConfig
import dev.adbgateway.log.AuditLogStore
import dev.adbgateway.rpc.DeviceRpcDispatcher
import dev.adbgateway.rpc.RpcSurface
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.addJsonObject
import kotlinx.serialization.json.booleanOrNull
import kotlinx.serialization.json.buildJsonArray
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.contentOrNull
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import kotlinx.serialization.json.put
import kotlinx.serialization.json.putJsonObject
import java.io.BufferedInputStream
import java.io.ByteArrayOutputStream
import java.io.File
import java.io.FileInputStream
import java.io.FileOutputStream
import java.net.Inet4Address
import java.net.NetworkInterface
import java.net.ServerSocket
import java.net.Socket
import java.net.SocketException
import java.net.URLDecoder
import java.security.MessageDigest
import java.util.Locale

enum class LanState { STOPPED, STARTING, RUNNING, ERROR }

data class LanEndpointInfo(
    val state: LanState = LanState.STOPPED,
    val ipAddress: String = "",
    val port: Int = 8765,
    val mdnsHost: String = "",
    val mcpUrl: String = "",
    val mdnsUrl: String = "",
    val error: String? = null
)

/**
 * Zero-dependency on-device LAN Direct Streamable HTTP MCP server using ServerSocket + NsdManager.
 */
class LanMcpServer(
    private val context: Context,
    private val dispatcher: DeviceRpcDispatcher,
    private val auditLog: AuditLogStore
) {
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
    private val json = Json { ignoreUnknownKeys = true; encodeDefaults = true }
    private val nsdManager by lazy {
        context.getSystemService(Context.NSD_SERVICE) as? NsdManager
    }

    private val _status = MutableStateFlow(LanEndpointInfo())
    val status: StateFlow<LanEndpointInfo> = _status.asStateFlow()

    @Volatile private var serverSocket: ServerSocket? = null
    private var acceptJob: Job? = null
    @Volatile private var activeConfig: GatewayConfig? = null
    @Volatile private var registeredListener: NsdManager.RegistrationListener? = null

    fun start(cfg: GatewayConfig) {
        stop()
        activeConfig = cfg
        val port = cfg.lanPort.coerceIn(1024, 65535)
        _status.value = LanEndpointInfo(state = LanState.STARTING, port = port)

        acceptJob = scope.launch {
            try {
                val ss = ServerSocket(port, 32)
                ss.reuseAddress = true
                serverSocket = ss

                val ip = detectLocalIpv4()
                val mdnsName = cfg.deviceName.ifBlank { "android" }
                val mdnsHost = "$mdnsName.local"
                val mcpUrl = if (ip.isNotBlank()) "http://$ip:$port/mcp" else "http://127.0.0.1:$port/mcp"
                val mdnsUrl = "http://$mdnsHost:$port/mcp"

                _status.value = LanEndpointInfo(
                    state = LanState.RUNNING,
                    ipAddress = ip,
                    port = port,
                    mdnsHost = mdnsHost,
                    mcpUrl = mcpUrl,
                    mdnsUrl = mdnsUrl,
                    error = null
                )
                auditLog.add("LAN", "Direct MCP listening on $mcpUrl")
                registerNsd(mdnsName, port)

                while (isActive && !ss.isClosed) {
                    val socket = try {
                        ss.accept()
                    } catch (_: SocketException) {
                        break
                    }
                    scope.launch { handleClient(socket) }
                }
            } catch (t: Throwable) {
                val msg = t.message ?: t.javaClass.simpleName
                _status.value = LanEndpointInfo(
                    state = LanState.ERROR,
                    port = port,
                    error = msg
                )
                auditLog.add("LAN", "Failed to start: $msg", isError = true)
            }
        }
    }

    fun stop() {
        acceptJob?.cancel()
        acceptJob = null
        unregisterNsd()
        runCatching { serverSocket?.close() }
        serverSocket = null
        activeConfig = null
        if (_status.value.state != LanState.STOPPED) {
            _status.value = LanEndpointInfo(state = LanState.STOPPED)
            auditLog.add("LAN", "Direct MCP stopped")
        }
    }

    fun buildClientConfigSnippet(cfg: GatewayConfig): String {
        val info = _status.value
        val url = info.mcpUrl.ifBlank {
            val ip = detectLocalIpv4().ifBlank { "<phone-ip>" }
            "http://$ip:${cfg.lanPort}/mcp"
        }
        val key = cfg.deviceName.ifBlank { "android" }
        val snippet = buildJsonObject {
            putJsonObject("mcpServers") {
                putJsonObject("ghostdroid-$key") {
                    put("type", "http")
                    put("url", url)
                    putJsonObject("headers") {
                        put("Authorization", "Bearer ${cfg.lanToken}")
                    }
                }
            }
        }
        return Json { prettyPrint = true }.encodeToString(JsonObject.serializer(), snippet)
    }

    fun buildClaudeCodeCommand(cfg: GatewayConfig): String {
        val url = status.value.mcpUrl.ifBlank { "http://<PHONE_IP>:${cfg.lanPort}/mcp" }
        return "claude mcp add --transport http ghostdroid-${cfg.deviceName.ifBlank { "android" }} $url --header \"Authorization: Bearer ${cfg.lanToken}\""
    }

    private suspend fun handleClient(socket: Socket) {
        socket.use { s ->
            runCatching {
                s.soTimeout = 15_000
                val input = BufferedInputStream(s.getInputStream())
                val output = s.getOutputStream()

                val reqLine = readLineAscii(input) ?: return
                val parts = reqLine.split(" ")
                if (parts.size < 2) return
                val method = parts[0].uppercase(Locale.US)
                val rawTarget = parts[1]
                val path = rawTarget.substringBefore("?")
                val queryString = rawTarget.substringAfter("?", "")

                val headers = mutableMapOf<String, String>()
                while (true) {
                    val line = readLineAscii(input) ?: break
                    if (line.isEmpty()) break
                    val idx = line.indexOf(':')
                    if (idx > 0) {
                        val k = line.substring(0, idx).trim().lowercase(Locale.US)
                        val v = line.substring(idx + 1).trim()
                        headers[k] = v
                    }
                }

                val cfg = activeConfig
                when {
                    method == "OPTIONS" && (path == "/mcp" || path == "/files" || path.startsWith("/api/v1/")) -> {
                        writeResponse(output, 204, "No Content", "text/plain", ByteArray(0), cors = true)
                    }
                    method == "GET" && path == "/health" -> {
                        val resp = buildJsonObject {
                            put("ok", true)
                            put("mode", "lan_direct")
                            put("device_name", cfg?.deviceName ?: "android")
                            put("version", "0.8.0")
                            put("api_enabled", cfg?.apiServerEnabled == true)
                            put("mcp_enabled", cfg?.lanEnabled == true && cfg.mcpServerEnabled)
                        }.toString()
                        writeResponse(output, 200, "OK", "application/json; charset=utf-8", resp.toByteArray(Charsets.UTF_8), cors = true)
                    }
                    method == "GET" && path == "/api/v1/health" -> {
                        val resp = buildJsonObject {
                            put("ok", true)
                            put("service", "ghostdroid-lan")
                            put("version", "0.8.0")
                            put("api_enabled", cfg?.apiServerEnabled == true)
                            put("mcp_enabled", cfg?.lanEnabled == true && cfg.mcpServerEnabled)
                        }.toString()
                        writeResponse(output, 200, "OK", "application/json; charset=utf-8", resp.toByteArray(Charsets.UTF_8), cors = true)
                    }
                    method == "GET" && path == "/api/v1/tools" -> {
                        if (!isAuthorized(headers, cfg)) {
                            writeUnauthorized(output)
                            return
                        }
                        if (cfg == null || !cfg.apiServerEnabled) {
                            writeApiDisabled(output)
                            return
                        }
                        val resp = buildJsonObject {
                            put("ok", true)
                            put("tools", dispatcher.listMcpToolDefinitions(RpcSurface.REST_API))
                        }.toString()
                        writeResponse(output, 200, "OK", "application/json; charset=utf-8", resp.toByteArray(Charsets.UTF_8), cors = true)
                    }
                    method == "POST" && path.startsWith("/api/v1/tools/") -> {
                        if (!isAuthorized(headers, cfg)) {
                            writeUnauthorized(output)
                            return
                        }
                        if (cfg == null || !cfg.apiServerEnabled) {
                            writeApiDisabled(output)
                            return
                        }
                        val rawToolName = path.removePrefix("/api/v1/tools/")
                        val toolName = runCatching { URLDecoder.decode(rawToolName, "UTF-8") }.getOrDefault(rawToolName).trim()
                        if (toolName.isEmpty() || toolName.contains('/')) {
                            val err = buildJsonObject {
                                put("ok", false)
                                putJsonObject("error") {
                                    put("code", "INVALID_TOOL_NAME")
                                    put("message", "Invalid tool name in path.")
                                }
                            }.toString()
                            writeResponse(output, 400, "Bad Request", "application/json; charset=utf-8", err.toByteArray(Charsets.UTF_8), cors = true)
                            return
                        }
                        val contentLength = headers["content-length"]?.toIntOrNull()?.coerceIn(0, 10 * 1024 * 1024) ?: 0
                        val bodyBytes = if (contentLength > 0) readExactBytes(input, contentLength) else ByteArray(0)
                        val bodyStr = String(bodyBytes, Charsets.UTF_8)
                        handleRestToolCall(output, toolName, bodyStr)
                    }
                    (method == "POST" || method == "GET" || method == "DELETE") && path == "/mcp" -> {
                        if (cfg == null || !cfg.lanEnabled || !cfg.mcpServerEnabled) {
                            val err = buildJsonObject { put("error", "LAN MCP endpoint is disabled") }.toString()
                            writeResponse(output, 503, "Service Unavailable", "application/json; charset=utf-8", err.toByteArray(Charsets.UTF_8), cors = true)
                            return
                        }
                        if (method != "POST") {
                            val err = buildJsonObject { put("error", "Method Not Allowed") }.toString()
                            writeResponse(output, 405, "Method Not Allowed", "application/json; charset=utf-8", err.toByteArray(Charsets.UTF_8), cors = true)
                            return
                        }
                        if (!isAuthorized(headers, cfg)) {
                            writeUnauthorized(output)
                            return
                        }
                        val contentLength = headers["content-length"]?.toIntOrNull()?.coerceIn(0, 10 * 1024 * 1024) ?: 0
                        val bodyBytes = if (contentLength > 0) readExactBytes(input, contentLength) else ByteArray(0)
                        val bodyStr = String(bodyBytes, Charsets.UTF_8)
                        handleMcpJsonRpc(output, bodyStr)
                    }
                    method == "PUT" && path == "/files" -> {
                        if (!isAuthorized(headers, cfg)) {
                            writeUnauthorized(output)
                            return
                        }
                        s.soTimeout = FILE_STREAM_TIMEOUT_MS
                        handleFileUpload(input, output, headers, queryString, cfg)
                    }
                    method == "GET" && path == "/files" -> {
                        if (!isAuthorized(headers, cfg)) {
                            writeUnauthorized(output)
                            return
                        }
                        s.soTimeout = FILE_STREAM_TIMEOUT_MS
                        handleFileDownload(output, queryString, cfg)
                    }
                    else -> {
                        val err = buildJsonObject { put("error", "Not Found") }.toString()
                        writeResponse(output, 404, "Not Found", "application/json; charset=utf-8", err.toByteArray(Charsets.UTF_8), cors = true)
                    }
                }
            }
        }
    }

    private fun isAuthorized(headers: Map<String, String>, cfg: GatewayConfig?): Boolean {
        val expectedToken = cfg?.lanToken.orEmpty()
        val auth = headers["authorization"].orEmpty()
        val providedToken = if (auth.startsWith("Bearer ", ignoreCase = true)) {
            auth.substring(7).trim()
        } else {
            ""
        }
        return expectedToken.isNotBlank() && constantTimeEquals(providedToken, expectedToken)
    }

    private fun writeUnauthorized(output: java.io.OutputStream) {
        val err = buildJsonObject {
            put("ok", false)
            put("error", "UNAUTHORIZED")
            put("message", "Missing or invalid Bearer token")
        }.toString()
        writeResponse(output, 401, "Unauthorized", "application/json; charset=utf-8", err.toByteArray(Charsets.UTF_8), cors = true)
    }

    private fun writeApiDisabled(output: java.io.OutputStream) {
        val err = buildJsonObject {
            put("ok", false)
            putJsonObject("error") {
                put("code", "API_DISABLED")
                put("message", "REST API server is disabled on device")
            }
        }.toString()
        writeResponse(output, 503, "Service Unavailable", "application/json; charset=utf-8", err.toByteArray(Charsets.UTF_8), cors = true)
    }

    private suspend fun handleRestToolCall(
        output: java.io.OutputStream,
        toolName: String,
        bodyStr: String
    ) {
        val params = if (bodyStr.isBlank()) {
            JsonObject(emptyMap())
        } else {
            runCatching { json.parseToJsonElement(bodyStr).jsonObject }.getOrNull()
        }
        if (params == null) {
            val err = buildJsonObject {
                put("ok", false)
                put("tool", toolName)
                putJsonObject("error") {
                    put("code", "INVALID_JSON")
                    put("message", "Request body must be a valid JSON object.")
                }
            }.toString()
            writeResponse(output, 400, "Bad Request", "application/json; charset=utf-8", err.toByteArray(Charsets.UTF_8), cors = true)
            return
        }

        try {
            val result = dispatcher.dispatch(toolName, params, RpcSurface.REST_API)
            val resultObj = runCatching { result.jsonObject }.getOrNull()
            val isLogicalError = resultObj?.get("ok")?.jsonPrimitive?.booleanOrNull == false
            if (isLogicalError && resultObj != null) {
                val errCode = resultObj["error"]?.jsonPrimitive?.contentOrNull ?: "TOOL_ERROR"
                val errMsg = resultObj["message"]?.jsonPrimitive?.contentOrNull ?: errCode
                val (statusCode, statusReason) = when (errCode) {
                    "CAPABILITY_DISABLED", "API_DISABLED", "HUMAN_TAKEOVER_ACTIVE" -> 403 to "Forbidden"
                    "NOT_FOUND", "UNKNOWN_TOOL" -> 404 to "Not Found"
                    "INVALID_ACTION", "INVALID_PARAMS", "MISSING_PATH", "CONFIRMATION_REQUIRED" -> 400 to "Bad Request"
                    else -> 500 to "Internal Server Error"
                }
                val resp = buildJsonObject {
                    put("ok", false)
                    put("tool", toolName)
                    putJsonObject("error") {
                        put("code", errCode)
                        put("message", errMsg)
                        resultObj["capability"]?.let { put("capability", it) }
                    }
                    put("result", result)
                }.toString()
                writeResponse(output, statusCode, statusReason, "application/json; charset=utf-8", resp.toByteArray(Charsets.UTF_8), cors = true)
            } else {
                val resp = buildJsonObject {
                    put("ok", true)
                    put("tool", toolName)
                    put("result", result)
                }.toString()
                writeResponse(output, 200, "OK", "application/json; charset=utf-8", resp.toByteArray(Charsets.UTF_8), cors = true)
            }
        } catch (t: Throwable) {
            val msg = t.message ?: t.javaClass.simpleName
            val (statusCode, statusReason, errCode) = when {
                t.javaClass.simpleName == "CapabilityDisabledException" -> Triple(403, "Forbidden", "CAPABILITY_DISABLED")
                t.javaClass.simpleName == "ApiDisabledException" -> Triple(403, "Forbidden", "API_DISABLED")
                msg.contains("Unknown RPC method", ignoreCase = true) -> Triple(404, "Not Found", "UNKNOWN_TOOL")
                msg.contains("Missing ", ignoreCase = true) -> Triple(400, "Bad Request", "INVALID_PARAMS")
                else -> Triple(500, "Internal Server Error", "INTERNAL_ERROR")
            }
            val err = buildJsonObject {
                put("ok", false)
                put("tool", toolName)
                putJsonObject("error") {
                    put("code", errCode)
                    put("message", msg)
                }
            }.toString()
            writeResponse(output, statusCode, statusReason, "application/json; charset=utf-8", err.toByteArray(Charsets.UTF_8), cors = true)
        }
    }

    private fun parseQueryParam(queryString: String, name: String): String? {
        if (queryString.isBlank()) return null
        for (pair in queryString.split("&")) {
            val idx = pair.indexOf('=')
            val key = if (idx >= 0) pair.substring(0, idx) else pair
            if (key == name) {
                val rawVal = if (idx >= 0) pair.substring(idx + 1) else ""
                return runCatching { URLDecoder.decode(rawVal, "UTF-8") }.getOrNull()
            }
        }
        return null
    }

    private fun handleFileUpload(
        input: BufferedInputStream,
        output: java.io.OutputStream,
        headers: Map<String, String>,
        queryString: String,
        cfg: GatewayConfig?
    ) {
        val filesAllowed = cfg != null && (
            (cfg.lanEnabled && cfg.capabilities.isEnabled(CapabilityId.FILES)) ||
                (cfg.apiServerEnabled && cfg.apiCapabilities.isEnabled(CapabilityId.FILES))
            )
        if (!filesAllowed) {
            val err = buildJsonObject {
                put("ok", false)
                put("error", "CAPABILITY_DISABLED")
                put("capability", CapabilityId.FILES.name)
                put("message", "Capability '${CapabilityId.FILES.displayName}' is currently disabled in GhostDroid settings.")
            }.toString()
            writeResponse(output, 403, "Forbidden", "application/json; charset=utf-8", err.toByteArray(Charsets.UTF_8), cors = true)
            return
        }

        val targetPath = parseQueryParam(queryString, "path")?.trim().orEmpty()
        if (targetPath.isEmpty()) {
            val err = buildJsonObject {
                put("ok", false)
                put("error", "MISSING_PATH")
                put("message", "Missing 'path' query parameter.")
            }.toString()
            writeResponse(output, 400, "Bad Request", "application/json; charset=utf-8", err.toByteArray(Charsets.UTF_8), cors = true)
            return
        }

        val pathErr = FileTransferHelper.validatePath(targetPath, cfg.allowedFileRoots)
        if (pathErr != null) {
            auditLog.add("FILE", "LAN PUT blocked: $targetPath", isError = true)
            writeResponse(output, 403, "Forbidden", "application/json; charset=utf-8", pathErr.toString().toByteArray(Charsets.UTF_8), cors = true)
            return
        }

        val contentLength = headers["content-length"]?.toLongOrNull()
        if (contentLength == null || contentLength < 0L) {
            val err = buildJsonObject {
                put("ok", false)
                put("error", "LENGTH_REQUIRED")
                put("message", "Valid Content-Length header is required for PUT /files.")
            }.toString()
            writeResponse(output, 411, "Length Required", "application/json; charset=utf-8", err.toByteArray(Charsets.UTF_8), cors = true)
            return
        }

        val destFile = File(FileTransferHelper.canonicalizePath(targetPath))
        val parent = destFile.parentFile
        if (parent != null && !parent.exists() && !parent.mkdirs()) {
            val err = buildJsonObject {
                put("ok", false)
                put("error", "IO_ERROR")
                put("message", "Failed to create parent directory: ${parent.path}")
            }.toString()
            writeResponse(output, 500, "Internal Server Error", "application/json; charset=utf-8", err.toByteArray(Charsets.UTF_8), cors = true)
            return
        }

        val tmpFile = File(parent ?: destFile.parentFile, ".gd_put_${System.currentTimeMillis()}_${destFile.name}")
        var bytesWritten = 0L
        try {
            FileOutputStream(tmpFile).use { fos ->
                val buf = ByteArray(FILE_STREAM_BUFFER_SIZE)
                var remaining = contentLength
                while (remaining > 0L) {
                    val toRead = minOf(buf.size.toLong(), remaining).toInt()
                    val read = input.read(buf, 0, toRead)
                    if (read <= 0) break
                    fos.write(buf, 0, read)
                    remaining -= read
                    bytesWritten += read
                }
                fos.flush()
            }

            if (bytesWritten != contentLength) {
                runCatching { tmpFile.delete() }
                val err = buildJsonObject {
                    put("ok", false)
                    put("error", "INCOMPLETE_UPLOAD")
                    put("message", "Expected $contentLength bytes, received $bytesWritten bytes.")
                }.toString()
                writeResponse(output, 400, "Bad Request", "application/json; charset=utf-8", err.toByteArray(Charsets.UTF_8), cors = true)
                return
            }

            if (!tmpFile.renameTo(destFile)) {
                if (destFile.exists()) destFile.delete()
                if (!tmpFile.renameTo(destFile)) {
                    FileInputStream(tmpFile).use { inp ->
                        FileOutputStream(destFile).use { out ->
                            val buf = ByteArray(FILE_STREAM_BUFFER_SIZE)
                            while (true) {
                                val read = inp.read(buf)
                                if (read == -1) break
                                out.write(buf, 0, read)
                            }
                            out.flush()
                        }
                    }
                    tmpFile.delete()
                }
            }

            auditLog.add("FILE", "LAN PUT ${destFile.path} (${bytesWritten}B)")
            val resp = buildJsonObject {
                put("ok", true)
                put("path", destFile.path)
                put("bytes", bytesWritten)
            }.toString()
            writeResponse(output, 200, "OK", "application/json; charset=utf-8", resp.toByteArray(Charsets.UTF_8), cors = true)
        } catch (t: Throwable) {
            runCatching { tmpFile.delete() }
            val msg = t.message ?: t.javaClass.simpleName
            auditLog.add("FILE", "LAN PUT failed ${destFile.path}: $msg", isError = true)
            val err = buildJsonObject {
                put("ok", false)
                put("error", "IO_ERROR")
                put("message", msg)
            }.toString()
            writeResponse(output, 500, "Internal Server Error", "application/json; charset=utf-8", err.toByteArray(Charsets.UTF_8), cors = true)
        }
    }

    private fun handleFileDownload(
        output: java.io.OutputStream,
        queryString: String,
        cfg: GatewayConfig?
    ) {
        val filesAllowed = cfg != null && (
            (cfg.lanEnabled && cfg.capabilities.isEnabled(CapabilityId.FILES)) ||
                (cfg.apiServerEnabled && cfg.apiCapabilities.isEnabled(CapabilityId.FILES))
            )
        if (!filesAllowed) {
            val err = buildJsonObject {
                put("ok", false)
                put("error", "CAPABILITY_DISABLED")
                put("capability", CapabilityId.FILES.name)
                put("message", "Capability '${CapabilityId.FILES.displayName}' is currently disabled in GhostDroid settings.")
            }.toString()
            writeResponse(output, 403, "Forbidden", "application/json; charset=utf-8", err.toByteArray(Charsets.UTF_8), cors = true)
            return
        }

        val targetPath = parseQueryParam(queryString, "path")?.trim().orEmpty()
        if (targetPath.isEmpty()) {
            val err = buildJsonObject {
                put("ok", false)
                put("error", "MISSING_PATH")
                put("message", "Missing 'path' query parameter.")
            }.toString()
            writeResponse(output, 400, "Bad Request", "application/json; charset=utf-8", err.toByteArray(Charsets.UTF_8), cors = true)
            return
        }

        val pathErr = FileTransferHelper.validatePath(targetPath, cfg.allowedFileRoots)
        if (pathErr != null) {
            auditLog.add("FILE", "LAN GET blocked: $targetPath", isError = true)
            writeResponse(output, 403, "Forbidden", "application/json; charset=utf-8", pathErr.toString().toByteArray(Charsets.UTF_8), cors = true)
            return
        }

        val srcFile = File(FileTransferHelper.canonicalizePath(targetPath))
        if (!srcFile.exists() || !srcFile.isFile) {
            val err = buildJsonObject {
                put("ok", false)
                put("error", "NOT_FOUND")
                put("message", "File not found: ${srcFile.path}")
            }.toString()
            writeResponse(output, 404, "Not Found", "application/json; charset=utf-8", err.toByteArray(Charsets.UTF_8), cors = true)
            return
        }

        if (!srcFile.canRead()) {
            val err = buildJsonObject {
                put("ok", false)
                put("error", "PERMISSION_DENIED")
                put("message", "Cannot read file: ${srcFile.path}")
            }.toString()
            writeResponse(output, 403, "Forbidden", "application/json; charset=utf-8", err.toByteArray(Charsets.UTF_8), cors = true)
            return
        }

        val safeName = srcFile.name.replace("\"", "_").replace("\r", "").replace("\n", "")
        val fileLen = srcFile.length()
        val sb = StringBuilder()
        sb.append("HTTP/1.1 200 OK\r\n")
        sb.append("Content-Type: application/octet-stream\r\n")
        sb.append("Content-Length: ").append(fileLen).append("\r\n")
        sb.append("Content-Disposition: attachment; filename=\"").append(safeName).append("\"\r\n")
        sb.append("Access-Control-Allow-Origin: *\r\n")
        sb.append("Access-Control-Allow-Headers: Authorization, Content-Type, Accept\r\n")
        sb.append("Access-Control-Allow-Methods: POST, GET, PUT, OPTIONS\r\n")
        sb.append("Connection: close\r\n\r\n")
        output.write(sb.toString().toByteArray(Charsets.US_ASCII))

        var bytesSent = 0L
        FileInputStream(srcFile).use { fis ->
            val buf = ByteArray(FILE_STREAM_BUFFER_SIZE)
            while (true) {
                val read = fis.read(buf)
                if (read == -1) break
                output.write(buf, 0, read)
                bytesSent += read
            }
        }
        output.flush()
        auditLog.add("FILE", "LAN GET ${srcFile.path} (${bytesSent}B)")
    }

    private suspend fun handleMcpJsonRpc(output: java.io.OutputStream, bodyStr: String) {
        val reqObj = runCatching { json.parseToJsonElement(bodyStr).jsonObject }.getOrNull()
        if (reqObj == null) {
            val parseErr = jsonRpcError(null, -32700, "Parse error")
            writeResponse(output, 400, "Bad Request", "application/json; charset=utf-8", parseErr.toByteArray(Charsets.UTF_8), cors = true)
            return
        }

        val id = reqObj["id"]
        val method = reqObj["method"]?.jsonPrimitive?.contentOrNull.orEmpty()
        val params = runCatching { reqObj["params"]?.jsonObject }.getOrNull() ?: JsonObject(emptyMap())

        val respBody: String = when (method) {
            "initialize" -> {
                val result = buildJsonObject {
                    put("protocolVersion", "2024-11-05")
                    putJsonObject("capabilities") {
                        putJsonObject("tools") {}
                    }
                    putJsonObject("serverInfo") {
                        put("name", "ghostdroid-lan")
                        put("version", "0.8.0")
                    }
                    put("instructions", MCP_INSTRUCTIONS)
                }
                jsonRpcResult(id, result)
            }
            "notifications/initialized" -> {
                writeResponse(output, 202, "Accepted", "application/json; charset=utf-8", ByteArray(0), cors = true)
                return
            }
            "ping" -> {
                jsonRpcResult(id, JsonObject(emptyMap()))
            }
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
                        val mcpResult = formatToolResultAsMcp(toolName, toolResult)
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

        writeResponse(output, 200, "OK", "application/json; charset=utf-8", respBody.toByteArray(Charsets.UTF_8), cors = true)
    }

    private fun formatToolResultAsMcp(toolName: String, result: JsonElement): JsonObject {
        val obj = runCatching { result.jsonObject }.getOrNull()
        val isErr = obj?.get("ok")?.jsonPrimitive?.booleanOrNull == false

        val content = buildJsonArray {
            if (toolName == "observe" && obj != null) {
                val imgB64 = obj["screenshotBase64"]?.jsonPrimitive?.contentOrNull
                val imgMime = obj["screenshotMime"]?.jsonPrimitive?.contentOrNull ?: "image/webp"
                val metaOnly = buildJsonObject {
                    obj.forEach { (k, v) ->
                        if (k != "screenshotBase64") put(k, v)
                    }
                }
                addJsonObject {
                    put("type", "text")
                    put("text", metaOnly.toString())
                }
                if (!imgB64.isNullOrBlank()) {
                    addJsonObject {
                        put("type", "image")
                        put("data", imgB64)
                        put("mimeType", imgMime)
                    }
                }
            } else if (toolName == "screenshot" && obj != null) {
                val imgB64 = obj["dataBase64"]?.jsonPrimitive?.contentOrNull
                val imgMime = obj["mimeType"]?.jsonPrimitive?.contentOrNull ?: "image/webp"
                val metaOnly = buildJsonObject {
                    obj.forEach { (k, v) ->
                        if (k != "dataBase64") put(k, v)
                    }
                }
                addJsonObject {
                    put("type", "text")
                    put("text", metaOnly.toString())
                }
                if (!imgB64.isNullOrBlank()) {
                    addJsonObject {
                        put("type", "image")
                        put("data", imgB64)
                        put("mimeType", imgMime)
                    }
                }
            } else if (toolName == "camera_capture" && obj != null) {
                val imgB64 = obj["imageBase64"]?.jsonPrimitive?.contentOrNull
                val imgMime = obj["mimeType"]?.jsonPrimitive?.contentOrNull ?: "image/jpeg"
                val metaOnly = buildJsonObject {
                    obj.forEach { (k, v) ->
                        if (k != "imageBase64") put(k, v)
                    }
                }
                addJsonObject {
                    put("type", "text")
                    put("text", metaOnly.toString())
                }
                if (!imgB64.isNullOrBlank()) {
                    addJsonObject {
                        put("type", "image")
                        put("data", imgB64)
                        put("mimeType", imgMime)
                    }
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

    private fun jsonRpcResult(id: JsonElement?, result: JsonElement): String = buildJsonObject {
        put("jsonrpc", "2.0")
        put("id", id ?: JsonPrimitive(0))
        put("result", result)
    }.toString()

    private fun jsonRpcError(id: JsonElement?, code: Int, message: String): String = buildJsonObject {
        put("jsonrpc", "2.0")
        put("id", id ?: JsonPrimitive(0))
        putJsonObject("error") {
            put("code", code)
            put("message", message)
        }
    }.toString()

    private fun writeResponse(
        output: java.io.OutputStream,
        status: Int,
        reason: String,
        contentType: String,
        body: ByteArray,
        cors: Boolean = false
    ) {
        val sb = StringBuilder()
        sb.append("HTTP/1.1 ").append(status).append(' ').append(reason).append("\r\n")
        sb.append("Content-Type: ").append(contentType).append("\r\n")
        sb.append("Content-Length: ").append(body.size).append("\r\n")
        if (cors) {
            sb.append("Access-Control-Allow-Origin: *\r\n")
            sb.append("Access-Control-Allow-Headers: Authorization, Content-Type, Accept\r\n")
            sb.append("Access-Control-Allow-Methods: POST, GET, PUT, DELETE, OPTIONS\r\n")
        }
        sb.append("Connection: close\r\n\r\n")
        output.write(sb.toString().toByteArray(Charsets.US_ASCII))
        if (body.isNotEmpty()) output.write(body)
        output.flush()
    }

    private fun readLineAscii(input: BufferedInputStream): String? {
        val buf = ByteArrayOutputStream()
        var b = input.read()
        if (b == -1) return null
        while (b != -1) {
            if (b == '\n'.code) break
            if (b != '\r'.code) buf.write(b)
            b = input.read()
        }
        return buf.toString("US-ASCII")
    }

    private fun readExactBytes(input: BufferedInputStream, length: Int): ByteArray {
        val out = ByteArray(length)
        var read = 0
        while (read < length) {
            val n = input.read(out, read, length - read)
            if (n <= 0) break
            read += n
        }
        return if (read == length) out else out.copyOf(read)
    }

    private fun constantTimeEquals(a: String, b: String): Boolean {
        val ab = a.toByteArray(Charsets.UTF_8)
        val bb = b.toByteArray(Charsets.UTF_8)
        return MessageDigest.isEqual(ab, bb)
    }

    private fun registerNsd(serviceName: String, port: Int) {
        val mgr = nsdManager ?: return
        val info = NsdServiceInfo().apply {
            this.serviceName = serviceName
            this.serviceType = SERVICE_TYPE
            this.port = port
        }
        val listener = object : NsdManager.RegistrationListener {
            override fun onServiceRegistered(serviceInfo: NsdServiceInfo) {
                auditLog.add("LAN", "mDNS registered: ${serviceInfo.serviceName}.$SERVICE_TYPE")
            }

            override fun onRegistrationFailed(serviceInfo: NsdServiceInfo, errorCode: Int) {
                auditLog.add("LAN", "mDNS registration failed ($errorCode)", isError = true)
            }

            override fun onServiceUnregistered(serviceInfo: NsdServiceInfo) = Unit

            override fun onUnregistrationFailed(serviceInfo: NsdServiceInfo, errorCode: Int) = Unit
        }
        registeredListener = listener
        runCatching { mgr.registerService(info, NsdManager.PROTOCOL_DNS_SD, listener) }
    }

    private fun unregisterNsd() {
        val listener = registeredListener ?: return
        registeredListener = null
        runCatching { nsdManager?.unregisterService(listener) }
    }

    private fun detectLocalIpv4(): String {
        return runCatching {
            val ifaces = NetworkInterface.getNetworkInterfaces() ?: return ""
            var wlanIp: String? = null
            var fallbackIp: String? = null
            while (ifaces.hasMoreElements()) {
                val iface = ifaces.nextElement()
                if (!iface.isUp || iface.isLoopback) continue
                val addrs = iface.inetAddresses
                while (addrs.hasMoreElements()) {
                    val addr = addrs.nextElement()
                    if (addr is Inet4Address && !addr.isLoopbackAddress && addr.isSiteLocalAddress) {
                        val host = addr.hostAddress.orEmpty()
                        if (iface.name.startsWith("wlan", ignoreCase = true)) {
                            wlanIp = host
                        } else if (fallbackIp == null) {
                            fallbackIp = host
                        }
                    }
                }
            }
            wlanIp ?: fallbackIp ?: ""
        }.getOrDefault("")
    }

    companion object {
        private const val SERVICE_TYPE = "_ghostdroid._tcp."
        private const val FILE_STREAM_BUFFER_SIZE = 64 * 1024
        private const val FILE_STREAM_TIMEOUT_MS = 10 * 60 * 1000
        const val MCP_INSTRUCTIONS =
            "GhostDroid v0.7.0 controls a real Android device via Shizuku (UID 2000). Strategy: (1) On Android 16+, prefer app_functions_list / app_functions_call for direct semantic actions; (2) Otherwise use off-screen virtual display by default (display='virtual') with observe + act/type/key/launch/display; (3) Switch to display='main' only when observe reports secureSurface=true or explicitly requested. Unified tools: shell, device_info, notifications (read/wait/reply/clear/post), clipboard (get/set), location_get, sensors (list/read), camera (photo/video), audio (record/stop/status), contacts_search, sms (list/wait/send), calls (log/dial), calendar (list/create/delete), alarm (set/timer). Zero-Base64 files: never pass file bytes through MCP JSON; on LAN use PUT/GET /files?path=... with Bearer auth; on Remote Hub use /blob with file_transfer(action='download'|'upload'|'list'|'stat'|'delete'). REST API mirrors enabled tools at /api/v1/tools and /api/v1/tools/{toolName}. Errors: on CAPABILITY_DISABLED or API_DISABLED, do not bypass via shell—ask the user to enable the corresponding toggle in GhostDroid; on HUMAN_TAKEOVER_ACTIVE, pause mutating actions until takeover ends."
    }
}
