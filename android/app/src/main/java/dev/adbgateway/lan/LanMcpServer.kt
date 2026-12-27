package dev.adbgateway.lan

import android.content.Context
import android.net.nsd.NsdManager
import android.net.nsd.NsdServiceInfo
import dev.adbgateway.config.GatewayConfig
import dev.adbgateway.log.AuditLogStore
import dev.adbgateway.rpc.DeviceRpcDispatcher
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
import java.net.Inet4Address
import java.net.NetworkInterface
import java.net.ServerSocket
import java.net.Socket
import java.net.SocketException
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
                val path = parts[1].substringBefore("?")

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

                val contentLength = headers["content-length"]?.toIntOrNull()?.coerceIn(0, 10 * 1024 * 1024) ?: 0
                val bodyBytes = if (contentLength > 0) readExactBytes(input, contentLength) else ByteArray(0)
                val bodyStr = String(bodyBytes, Charsets.UTF_8)

                val cfg = activeConfig
                when {
                    method == "OPTIONS" && path == "/mcp" -> {
                        writeResponse(output, 204, "No Content", "text/plain", ByteArray(0), cors = true)
                    }
                    method == "GET" && path == "/health" -> {
                        val resp = buildJsonObject {
                            put("ok", true)
                            put("mode", "lan_direct")
                            put("device_name", cfg?.deviceName ?: "android")
                            put("version", "0.4.0")
                        }.toString()
                        writeResponse(output, 200, "OK", "application/json; charset=utf-8", resp.toByteArray(Charsets.UTF_8), cors = true)
                    }
                    method == "POST" && path == "/mcp" -> {
                        val expectedToken = cfg?.lanToken.orEmpty()
                        val auth = headers["authorization"].orEmpty()
                        val providedToken = if (auth.startsWith("Bearer ", ignoreCase = true)) {
                            auth.substring(7).trim()
                        } else {
                            ""
                        }
                        if (expectedToken.isBlank() || !constantTimeEquals(providedToken, expectedToken)) {
                            val err = buildJsonObject {
                                put("ok", false)
                                put("error", "UNAUTHORIZED")
                                put("message", "Missing or invalid Bearer token")
                            }.toString()
                            writeResponse(output, 401, "Unauthorized", "application/json; charset=utf-8", err.toByteArray(Charsets.UTF_8), cors = true)
                            return
                        }
                        handleMcpJsonRpc(output, bodyStr)
                    }
                    else -> {
                        val err = buildJsonObject { put("error", "Not Found") }.toString()
                        writeResponse(output, 404, "Not Found", "application/json; charset=utf-8", err.toByteArray(Charsets.UTF_8), cors = true)
                    }
                }
            }
        }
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
                        put("version", "0.5.1")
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
                    put("tools", dispatcher.listMcpToolDefinitions())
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
                        val toolResult = dispatcher.dispatch(toolName, args)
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
            sb.append("Access-Control-Allow-Methods: POST, GET, OPTIONS\r\n")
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
        const val MCP_INSTRUCTIONS =
            "GhostDroid controls a real Android device via Shizuku (UID 2000). Follow a 3-tier strategy: (1) On Android 16+, check app_functions_list first and prefer app_functions_call for direct semantic actions; (2) Otherwise use off-screen virtual display by default (display='virtual') with observe + act/type/key/launch so the user's main screen stays undisturbed, even while locked; (3) Switch to display='main' only when observe reports secureSurface=true or the user explicitly asks. Error recovery: if a tool returns CAPABILITY_DISABLED, do not bypass via shell—tell the user which capability toggle to enable in GhostDroid Settings; if HUMAN_TAKEOVER_ACTIVE is returned, pause mutating actions until the user hands control back."
    }
}
