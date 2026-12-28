package dev.adbgateway.lan

import android.content.Context
import android.net.nsd.NsdManager
import android.net.nsd.NsdServiceInfo
import dev.adbgateway.capabilities.FileTransferHelper
import dev.adbgateway.config.CapabilityId
import dev.adbgateway.config.GatewayConfig
import dev.adbgateway.config.GatewayConfigStore
import dev.adbgateway.http.EngineHttpRequest
import dev.adbgateway.http.GhostHttpEngine
import dev.adbgateway.log.AuditLogStore
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.put
import java.io.BufferedInputStream
import java.io.ByteArrayOutputStream
import java.io.File
import java.io.FileInputStream
import java.io.FileOutputStream
import java.net.Inet4Address
import java.net.InetSocketAddress
import java.net.NetworkInterface
import java.net.ServerSocket
import java.net.Socket
import java.net.SocketException
import java.net.URI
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
 * Thin zero-dependency LAN TCP/HTTP + mDNS transport wrapper around [GhostHttpEngine].
 * All MCP Streamable HTTP and REST API v1 protocol logic lives in [GhostHttpEngine] (shared 1:1 with Hub proxy).
 * Always reads live [GatewayConfig] from [configStore] so runtime toggles take effect immediately.
 */
class LanMcpServer(
    private val context: Context,
    private val configStore: GatewayConfigStore,
    private val httpEngine: GhostHttpEngine,
    private val auditLog: AuditLogStore
) {
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
    private val nsdManager by lazy {
        context.getSystemService(Context.NSD_SERVICE) as? NsdManager
    }

    private val _status = MutableStateFlow(LanEndpointInfo())
    val status: StateFlow<LanEndpointInfo> = _status.asStateFlow()

    @Volatile private var serverSocket: ServerSocket? = null
    private var acceptJob: Job? = null
    @Volatile private var registeredListener: NsdManager.RegistrationListener? = null

    fun start(cfg: GatewayConfig = configStore.config.value) {
        stop()
        val port = cfg.lanPort.coerceIn(1024, 65535)
        _status.value = LanEndpointInfo(state = LanState.STARTING, port = port)

        acceptJob = scope.launch {
            try {
                // Set reuseAddress BEFORE bind() so rapid port rebinds never hit BindException
                val ss = ServerSocket().apply {
                    reuseAddress = true
                    bind(InetSocketAddress(port), 32)
                }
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
        if (_status.value.state != LanState.STOPPED) {
            _status.value = LanEndpointInfo(state = LanState.STOPPED)
            auditLog.add("LAN", "Direct MCP stopped")
        }
    }

    private suspend fun handleClient(socket: Socket) {
        socket.use { s ->
            runCatching {
                s.soTimeout = 15_000
                val input = BufferedInputStream(s.getInputStream())
                val output = s.getOutputStream()

                val reqLine = readLineAscii(input, MAX_HEADER_LINE_BYTES) ?: return
                val parts = reqLine.split(" ")
                if (parts.size < 2) return
                val method = parts[0].uppercase(Locale.US)
                val rawTarget = parts[1].trim()
                if (rawTarget.isEmpty() || !rawTarget.startsWith("/")) return
                val path = rawTarget.substringBefore("?")
                val queryString = rawTarget.substringAfter("?", "")

                val headers = mutableMapOf<String, String>()
                var headerCount = 0
                while (headerCount < MAX_HEADER_COUNT) {
                    val line = readLineAscii(input, MAX_HEADER_LINE_BYTES) ?: break
                    if (line.isEmpty()) break
                    headerCount++
                    val idx = line.indexOf(':')
                    if (idx > 0) {
                        val k = line.substring(0, idx).trim().lowercase(Locale.US)
                        val v = line.substring(idx + 1).trim()
                        headers[k] = v
                    }
                }

                // Always read LIVE config so dynamic toggles take effect immediately
                val cfg = configStore.config.value
                val origin = headers["origin"]

                if (method == "OPTIONS" && (path == "/mcp" || path == "/files" || path == "/api/v1" || path.startsWith("/api/v1/"))) {
                    writeResponse(output, 204, "No Content", "text/plain", ByteArray(0), cors = true, origin = origin)
                    return
                }

                // DNS-rebinding protection for local endpoints when a browser Origin header is present
                if (origin != null && !isAllowedLocalOrigin(origin)) {
                    val err = buildJsonObject {
                        put("ok", false)
                        put("error", "FORBIDDEN_ORIGIN")
                        put("message", "Origin not allowed on local LAN endpoint.")
                    }.toString()
                    writeResponse(output, 403, "Forbidden", "application/json; charset=utf-8", err.toByteArray(Charsets.UTF_8), cors = false)
                    return
                }

                // Streaming binary file endpoints (zero-Base64 LAN transfer)
                if (path == "/files" && (method == "PUT" || method == "GET")) {
                    if (!isAuthorized(headers, cfg)) {
                        writeUnauthorized(output, origin)
                        return
                    }
                    s.soTimeout = FILE_STREAM_TIMEOUT_MS
                    if (method == "PUT") {
                        handleFileUpload(input, output, headers, queryString, cfg, origin)
                    } else {
                        handleFileDownload(output, queryString, cfg, origin)
                    }
                    return
                }

                // Public health endpoints do not require Bearer auth; everything else does
                val isPublicHealth = method == "GET" && (path == "/health" || path == "/api/v1/health")
                if (!isPublicHealth && !isAuthorized(headers, cfg)) {
                    writeUnauthorized(output, origin)
                    return
                }

                val bodyBytes = if (method == "POST" || method == "PUT" || method == "PATCH") {
                    readRequestBody(input, headers)
                } else {
                    ByteArray(0)
                }
                val bodyStr = String(bodyBytes, Charsets.UTF_8)

                val engineResp = httpEngine.handle(
                    EngineHttpRequest(
                        method = method,
                        path = path,
                        query = queryString,
                        headers = headers,
                        body = bodyStr,
                        transport = "lan"
                    )
                )
                writeResponse(
                    output = output,
                    status = engineResp.status,
                    reason = engineResp.reason,
                    contentType = engineResp.contentType,
                    body = engineResp.body.toByteArray(Charsets.UTF_8),
                    cors = true,
                    origin = origin,
                    extraHeaders = engineResp.headers
                )
            }
        }
    }

    private fun isAllowedLocalOrigin(origin: String): Boolean {
        val trimmed = origin.trim()
        if (trimmed.isEmpty() || trimmed.equals("null", ignoreCase = true)) return true
        val host = runCatching { URI(trimmed).host?.lowercase(Locale.US) }.getOrNull() ?: return false
        if (host == "localhost" || host == "127.0.0.1" || host == "::1" || host == "[::1]" || host.endsWith(".local")) {
            return true
        }
        // Allow private RFC1918 LAN IPs (10.x, 172.16-31.x, 192.168.x)
        val octets = host.split(".")
        if (octets.size == 4) {
            val a = octets[0].toIntOrNull() ?: return false
            val b = octets[1].toIntOrNull() ?: return false
            if (a == 10) return true
            if (a == 192 && b == 168) return true
            if (a == 172 && b in 16..31) return true
        }
        return false
    }

    private fun isAuthorized(headers: Map<String, String>, cfg: GatewayConfig): Boolean {
        val expectedToken = cfg.lanToken
        val auth = headers["authorization"].orEmpty()
        val providedToken = if (auth.startsWith("Bearer ", ignoreCase = true)) {
            auth.substring(7).trim()
        } else {
            ""
        }
        return expectedToken.isNotBlank() && constantTimeEquals(providedToken, expectedToken)
    }

    private fun writeUnauthorized(output: java.io.OutputStream, origin: String?) {
        val err = buildJsonObject {
            put("ok", false)
            put("error", "UNAUTHORIZED")
            put("message", "Missing or invalid Bearer token")
        }.toString()
        writeResponse(
            output,
            401,
            "Unauthorized",
            "application/json; charset=utf-8",
            err.toByteArray(Charsets.UTF_8),
            cors = true,
            origin = origin,
            extraHeaders = mapOf("WWW-Authenticate" to "Bearer")
        )
    }

    private fun readRequestBody(input: BufferedInputStream, headers: Map<String, String>): ByteArray {
        val transferEncoding = headers["transfer-encoding"].orEmpty().lowercase(Locale.US)
        if (transferEncoding.contains("chunked")) {
            return readChunkedBytes(input, MAX_JSON_BODY_BYTES)
        }
        val contentLength = headers["content-length"]?.toIntOrNull()?.coerceIn(0, MAX_JSON_BODY_BYTES) ?: 0
        return if (contentLength > 0) readExactBytes(input, contentLength) else ByteArray(0)
    }

    private fun readChunkedBytes(input: BufferedInputStream, maxBytes: Int): ByteArray {
        val out = ByteArrayOutputStream()
        while (true) {
            val sizeLine = readLineAscii(input, 128) ?: break
            val chunkSize = sizeLine.substringBefore(';').trim().toIntOrNull(16) ?: break
            if (chunkSize <= 0) {
                // Consume trailing headers / final CRLF
                while (true) {
                    val trailer = readLineAscii(input, 256)
                    if (trailer.isNullOrEmpty()) break
                }
                break
            }
            val allowed = (maxBytes - out.size()).coerceAtLeast(0)
            val toRead = minOf(chunkSize, allowed)
            if (toRead > 0) {
                out.write(readExactBytes(input, toRead))
            }
            if (chunkSize > toRead) {
                // Drain excess bytes if truncated
                readExactBytes(input, chunkSize - toRead)
            }
            // Consume CRLF after chunk data
            readLineAscii(input, 16)
        }
        return out.toByteArray()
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
        cfg: GatewayConfig,
        origin: String?
    ) {
        val filesAllowed = (cfg.lanEnabled && cfg.capabilities.isEnabled(CapabilityId.FILES)) ||
            (cfg.apiServerEnabled && cfg.apiCapabilities.isEnabled(CapabilityId.FILES))
        if (!filesAllowed) {
            val err = buildJsonObject {
                put("ok", false)
                put("error", "CAPABILITY_DISABLED")
                put("capability", CapabilityId.FILES.name)
                put("message", "Capability '${CapabilityId.FILES.displayName}' is currently disabled in GhostDroid settings.")
            }.toString()
            writeResponse(output, 403, "Forbidden", "application/json; charset=utf-8", err.toByteArray(Charsets.UTF_8), cors = true, origin = origin)
            return
        }

        val targetPath = parseQueryParam(queryString, "path")?.trim().orEmpty()
        if (targetPath.isEmpty()) {
            val err = buildJsonObject {
                put("ok", false)
                put("error", "MISSING_PATH")
                put("message", "Missing 'path' query parameter.")
            }.toString()
            writeResponse(output, 400, "Bad Request", "application/json; charset=utf-8", err.toByteArray(Charsets.UTF_8), cors = true, origin = origin)
            return
        }

        val pathErr = FileTransferHelper.validatePath(targetPath, cfg.allowedFileRoots)
        if (pathErr != null) {
            auditLog.add("FILE", "LAN PUT blocked: $targetPath", isError = true)
            writeResponse(output, 403, "Forbidden", "application/json; charset=utf-8", pathErr.toString().toByteArray(Charsets.UTF_8), cors = true, origin = origin)
            return
        }

        val contentLength = headers["content-length"]?.toLongOrNull()
        if (contentLength == null || contentLength < 0L) {
            val err = buildJsonObject {
                put("ok", false)
                put("error", "LENGTH_REQUIRED")
                put("message", "Valid Content-Length header is required for PUT /files.")
            }.toString()
            writeResponse(output, 411, "Length Required", "application/json; charset=utf-8", err.toByteArray(Charsets.UTF_8), cors = true, origin = origin)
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
            writeResponse(output, 500, "Internal Server Error", "application/json; charset=utf-8", err.toByteArray(Charsets.UTF_8), cors = true, origin = origin)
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
                writeResponse(output, 400, "Bad Request", "application/json; charset=utf-8", err.toByteArray(Charsets.UTF_8), cors = true, origin = origin)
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
            writeResponse(output, 200, "OK", "application/json; charset=utf-8", resp.toByteArray(Charsets.UTF_8), cors = true, origin = origin)
        } catch (t: Throwable) {
            runCatching { tmpFile.delete() }
            val msg = t.message ?: t.javaClass.simpleName
            auditLog.add("FILE", "LAN PUT failed ${destFile.path}: $msg", isError = true)
            val err = buildJsonObject {
                put("ok", false)
                put("error", "IO_ERROR")
                put("message", msg)
            }.toString()
            writeResponse(output, 500, "Internal Server Error", "application/json; charset=utf-8", err.toByteArray(Charsets.UTF_8), cors = true, origin = origin)
        }
    }

    private fun handleFileDownload(
        output: java.io.OutputStream,
        queryString: String,
        cfg: GatewayConfig,
        origin: String?
    ) {
        val filesAllowed = (cfg.lanEnabled && cfg.capabilities.isEnabled(CapabilityId.FILES)) ||
            (cfg.apiServerEnabled && cfg.apiCapabilities.isEnabled(CapabilityId.FILES))
        if (!filesAllowed) {
            val err = buildJsonObject {
                put("ok", false)
                put("error", "CAPABILITY_DISABLED")
                put("capability", CapabilityId.FILES.name)
                put("message", "Capability '${CapabilityId.FILES.displayName}' is currently disabled in GhostDroid settings.")
            }.toString()
            writeResponse(output, 403, "Forbidden", "application/json; charset=utf-8", err.toByteArray(Charsets.UTF_8), cors = true, origin = origin)
            return
        }

        val targetPath = parseQueryParam(queryString, "path")?.trim().orEmpty()
        if (targetPath.isEmpty()) {
            val err = buildJsonObject {
                put("ok", false)
                put("error", "MISSING_PATH")
                put("message", "Missing 'path' query parameter.")
            }.toString()
            writeResponse(output, 400, "Bad Request", "application/json; charset=utf-8", err.toByteArray(Charsets.UTF_8), cors = true, origin = origin)
            return
        }

        val pathErr = FileTransferHelper.validatePath(targetPath, cfg.allowedFileRoots)
        if (pathErr != null) {
            auditLog.add("FILE", "LAN GET blocked: $targetPath", isError = true)
            writeResponse(output, 403, "Forbidden", "application/json; charset=utf-8", pathErr.toString().toByteArray(Charsets.UTF_8), cors = true, origin = origin)
            return
        }

        val srcFile = File(FileTransferHelper.canonicalizePath(targetPath))
        if (!srcFile.exists() || !srcFile.isFile) {
            val err = buildJsonObject {
                put("ok", false)
                put("error", "NOT_FOUND")
                put("message", "File not found: ${srcFile.path}")
            }.toString()
            writeResponse(output, 404, "Not Found", "application/json; charset=utf-8", err.toByteArray(Charsets.UTF_8), cors = true, origin = origin)
            return
        }

        if (!srcFile.canRead()) {
            val err = buildJsonObject {
                put("ok", false)
                put("error", "PERMISSION_DENIED")
                put("message", "Cannot read file: ${srcFile.path}")
            }.toString()
            writeResponse(output, 403, "Forbidden", "application/json; charset=utf-8", err.toByteArray(Charsets.UTF_8), cors = true, origin = origin)
            return
        }

        val safeName = srcFile.name.replace("\"", "_").replace("\r", "").replace("\n", "")
        val fileLen = srcFile.length()
        val allowOrigin = origin?.takeIf { it.isNotBlank() } ?: "*"
        val sb = StringBuilder()
        sb.append("HTTP/1.1 200 OK\r\n")
        sb.append("Content-Type: application/octet-stream\r\n")
        sb.append("Content-Length: ").append(fileLen).append("\r\n")
        sb.append("Content-Disposition: attachment; filename=\"").append(safeName).append("\"\r\n")
        sb.append("Access-Control-Allow-Origin: ").append(allowOrigin).append("\r\n")
        sb.append("Access-Control-Allow-Headers: Authorization, Content-Type, Accept, Mcp-Session-Id, X-GhostDroid-Device\r\n")
        sb.append("Access-Control-Expose-Headers: Mcp-Session-Id\r\n")
        sb.append("Access-Control-Allow-Methods: POST, GET, PUT, DELETE, OPTIONS\r\n")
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

    private fun writeResponse(
        output: java.io.OutputStream,
        status: Int,
        reason: String,
        contentType: String,
        body: ByteArray,
        cors: Boolean = false,
        origin: String? = null,
        extraHeaders: Map<String, String> = emptyMap()
    ) {
        val sb = StringBuilder()
        sb.append("HTTP/1.1 ").append(status).append(' ').append(reason).append("\r\n")
        sb.append("Content-Type: ").append(contentType).append("\r\n")
        sb.append("Content-Length: ").append(body.size).append("\r\n")
        if (cors) {
            val allowOrigin = origin?.takeIf { it.isNotBlank() } ?: "*"
            sb.append("Access-Control-Allow-Origin: ").append(allowOrigin).append("\r\n")
            sb.append("Access-Control-Allow-Headers: Authorization, Content-Type, Accept, Mcp-Session-Id, X-GhostDroid-Device\r\n")
            sb.append("Access-Control-Expose-Headers: Mcp-Session-Id\r\n")
            sb.append("Access-Control-Allow-Methods: POST, GET, PUT, DELETE, OPTIONS\r\n")
        }
        extraHeaders.forEach { (k, v) ->
            sb.append(k).append(": ").append(v.replace("\r", "").replace("\n", "")).append("\r\n")
        }
        sb.append("Connection: close\r\n\r\n")
        output.write(sb.toString().toByteArray(Charsets.US_ASCII))
        if (body.isNotEmpty()) output.write(body)
        output.flush()
    }

    private fun readLineAscii(input: BufferedInputStream, maxBytes: Int): String? {
        val buf = ByteArrayOutputStream()
        var b = input.read()
        if (b == -1) return null
        while (b != -1) {
            if (b == '\n'.code) break
            if (b != '\r'.code && buf.size() < maxBytes) buf.write(b)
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
        private const val MAX_JSON_BODY_BYTES = 10 * 1024 * 1024
        private const val MAX_HEADER_COUNT = 64
        private const val MAX_HEADER_LINE_BYTES = 8 * 1024
    }
}
